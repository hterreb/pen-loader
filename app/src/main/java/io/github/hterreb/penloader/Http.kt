package io.github.hterreb.penloader

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipFile

/** Live state of a .gme file on the server. [header] is null when the bytes are not a GME header. */
data class RemoteGme(val header: GmeHeader?, val size: Long)

/** An HTTP answer other than the expected one. [code] lets callers tell "not found" from a network failure. */
class HttpStatusException(val code: Int, url: String) : IOException("HTTP $code for $url")

/** The answer is not a web page: another content type, or too large for one. */
class NotAPageException(url: String) : IOException("Not a web page: $url")

// All functions block. Call them on Dispatchers.IO. All throw IOException on failure.

private const val USER_AGENT = "PenLoader/1.2"
private const val TIMEOUT_MS = 30_000
private const val MAX_REDIRECTS = 5
private const val MAX_PAGE_BYTES = 4 * 1024 * 1024 // a link can lead to a huge file, which must not fill the memory

/** Portal URLs can hold raw spaces or non-ASCII characters. Escape those, keep existing %xx. */
private fun escapeUrl(url: String): String {
    val sb = StringBuilder()
    var i = 0
    while (i < url.length) {
        val cp = url.codePointAt(i)
        i += Character.charCount(cp)
        if (cp in 0x21..0x7E) sb.appendCodePoint(cp)
        else for (b in String(Character.toChars(cp)).toByteArray(Charsets.UTF_8)) sb.append("%%%02X".format(b.toInt() and 0xFF))
    }
    return sb.toString()
}

/** Opens [url] and follows redirects by hand, because HttpURLConnection does not cross http and https. */
private fun open(url: String, headers: Map<String, String>): HttpURLConnection {
    var target = URL(escapeUrl(url))
    repeat(MAX_REDIRECTS + 1) {
        val c = target.openConnection() as? HttpURLConnection ?: throw IOException("Not an HTTP URL: $url")
        c.instanceFollowRedirects = false
        c.connectTimeout = TIMEOUT_MS
        c.readTimeout = TIMEOUT_MS
        c.setRequestProperty("User-Agent", USER_AGENT)
        headers.forEach { (k, v) -> c.setRequestProperty(k, v) }
        val code = c.responseCode
        val loc = c.getHeaderField("Location")
        if (code in intArrayOf(301, 302, 303, 307, 308) && loc != null) {
            c.disconnect()
            target = URL(target, escapeUrl(loc))
        } else return c
    }
    throw IOException("Too many redirects: $url")
}

/** One retry for IOException. Used for GETs only. */
private fun <T> withRetry(block: () -> T): T = try { block() } catch (e: NotAPageException) { throw e } catch (e: IOException) { block() }

private fun readUpTo(input: InputStream, max: Int): ByteArray {
    val buf = ByteArray(max)
    var n = 0
    while (n < max) {
        val r = input.read(buf, n, max - n)
        if (r < 0) break
        n += r
    }
    return buf.copyOf(n)
}

/** GET of a web page as UTF-8 text, at most [MAX_PAGE_BYTES]. Neutral User-Agent, 30 s timeouts, one retry. */
fun httpGetText(url: String): String = withRetry {
    val c = open(url, mapOf("Accept-Encoding" to "identity"))
    try {
        if (c.responseCode != 200) throw HttpStatusException(c.responseCode, url)
        val type = c.contentType
        if (type != null && !type.startsWith("text/", ignoreCase = true) && !type.startsWith("application/xhtml", ignoreCase = true)) throw NotAPageException(url)
        c.inputStream.use { readPage(it, url) }
    } finally {
        c.disconnect()
    }
}

/** Reads [input] as UTF-8. Throws when it holds more than [max] bytes. */
internal fun readPage(input: InputStream, url: String, max: Int = MAX_PAGE_BYTES): String {
    val out = ByteArrayOutputStream()
    val buf = ByteArray(64 * 1024)
    while (true) {
        val n = input.read(buf)
        if (n < 0) return String(out.toByteArray(), Charsets.UTF_8)
        out.write(buf, 0, n)
        if (out.size() > max) throw NotAPageException(url)
    }
}

private fun isGmeUrl(url: String) = url.substringBefore('#').substringBefore('?').endsWith(".gme", ignoreCase = true)

/** One `Range: bytes=0-127` request. The size comes from Content-Range or Content-Length. Other file types have no header. */
fun fetchRemoteGme(url: String): RemoteGme = if ('#' in url) zipItemSize(url) else withRetry {
    val c = open(url, mapOf("Range" to "bytes=0-${GME_HEADER_BYTES - 1}", "Accept-Encoding" to "identity"))
    try {
        val size = when (c.responseCode) {
            206 -> c.getHeaderField("Content-Range")?.let { Regex("/(\\d+)\\s*$").find(it) }
                ?.groupValues?.get(1)?.toLongOrNull()
            200 -> c.getHeaderFieldLong("Content-Length", -1).takeIf { it >= 0 }
            else -> throw HttpStatusException(c.responseCode, url)
        } ?: throw IOException("No size known for $url")
        if (!isGmeUrl(url)) return@withRetry RemoteGme(null, size)
        // On 200 the server ignored Range. Read only the first bytes, never the whole body.
        val bytes = c.inputStream.use { readUpTo(it, GME_HEADER_BYTES) }
        RemoteGme(parseGmeHeader(bytes), size)
    } finally {
        c.disconnect()
    }
}

private const val ZIP_TAIL_BYTES = 64 * 1024

/** A file in a ZIP archive: its path in the archive and its unpacked size. */
internal data class ZipItem(val path: String, val size: Long)

/**
 * Reads the list of files at the end of a ZIP archive. [tail] holds the last bytes of the archive, [total] is its size.
 * Null when this is no ZIP archive, or its list is longer than [tail].
 */
internal fun zipItems(tail: ByteArray, total: Long): List<ZipItem>? = try {
    val b = ByteBuffer.wrap(tail).order(ByteOrder.LITTLE_ENDIAN)
    fun u16(at: Int) = b.getShort(at).toInt() and 0xFFFF
    fun u32(at: Int) = b.getInt(at).toLong() and 0xFFFFFFFFL
    val end = (tail.size - 22 downTo 0).first { b.getInt(it) == 0x06054b50 }
    var p = Math.toIntExact(u32(end + 16) - (total - tail.size))
    List(u16(end + 10)) {
        require(b.getInt(p) == 0x02014b50)
        val name = String(tail, p + 46, u16(p + 28), if (u16(p + 8) and 0x800 != 0) Charsets.UTF_8 else Charsets.ISO_8859_1)
        ZipItem(name, u32(p + 24)).also { p += 46 + u16(p + 28) + u16(p + 30) + u16(p + 32) }
    }
} catch (e: RuntimeException) {
    null
}

/** Two small Range requests, not the whole archive. */
private fun zipDirectory(url: String): List<ZipItem> {
    val total = fetchRemoteGme(url).size
    val tail = withRetry {
        val c = open(url, mapOf("Range" to "bytes=${maxOf(0, total - ZIP_TAIL_BYTES)}-${total - 1}", "Accept-Encoding" to "identity"))
        try {
            if (c.responseCode != 206) throw HttpStatusException(c.responseCode, url)
            c.inputStream.use { readUpTo(it, ZIP_TAIL_BYTES) }
        } finally {
            c.disconnect()
        }
    }
    return zipItems(tail, total) ?: emptyList()
}

/** The pen files in the ZIP archive at [url]. The address of each is "<archive>#<encoded path>". Empty when there are none. */
fun fetchZipFiles(url: String): List<CatalogFile> = zipDirectory(url)
    .filter { isPenFile(it.path.substringAfterLast('/')) }
    .map { CatalogFile("$url#${URLEncoder.encode(it.path, "UTF-8")}", it.path.substringAfterLast('/'), null, null, it.size) }

private fun zipPath(url: String) = URLDecoder.decode(url.substringAfter('#'), "UTF-8")

private fun zipItemSize(url: String): RemoteGme {
    val path = zipPath(url)
    val item = zipDirectory(url.substringBefore('#')).firstOrNull { it.path == path } ?: throw HttpStatusException(404, url)
    return RemoteGme(null, item.size)
}

/**
 * Downloads the archive of [url] and unpacks one file of it to [part].
 * ponytail: each file of an archive downloads the archive again. Keep it in the cache if that is too slow.
 */
private fun downloadZipItem(url: String, dir: File, part: File, onProgress: (Long, Long) -> Unit) {
    val zip = downloadGme(url.substringBefore('#'), dir, "archive.zip", onProgress)
    try {
        ZipFile(zip, Charsets.ISO_8859_1).use { z ->
            val e = z.getEntry(zipPath(url)) ?: throw IOException("The archive does not hold ${zipPath(url)}")
            var done = 0L
            z.getInputStream(e).use { input ->
                part.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        done += n
                        if (done > e.size) break // more than the archive says: do not fill the phone
                        out.write(buf, 0, n)
                        onProgress(e.size, e.size) // this also stops on Cancel
                    }
                }
            }
            if (done != e.size) throw IOException("Unpacking gave $done of ${e.size} bytes")
        }
    } finally {
        zip.delete()
    }
}

private fun downloadTo(url: String, part: File, onProgress: (Long, Long) -> Unit) {
    val c = open(url, mapOf("Accept-Encoding" to "identity"))
    try {
        if (c.responseCode != 200) throw HttpStatusException(c.responseCode, url)
        val total = c.getHeaderFieldLong("Content-Length", -1)
        if (total < 0) throw IOException("No Content-Length for $url")
        var done = 0L
        c.inputStream.use { input ->
            part.outputStream().use { out ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    done += n
                    onProgress(done, total)
                }
            }
        }
        if (done != total) throw IOException("Size mismatch: got $done of $total bytes")
    } finally {
        c.disconnect()
    }
}

/**
 * Downloads to `dir/<filename>.part` and verifies byte count, and the magic for a .gme (SPEC section 4, steps 1 and 2).
 * On any failure it deletes the part file and throws. [onProgress] gets (bytes done, bytes total).
 * Returns the verified `.part` file.
 */
fun downloadGme(url: String, dir: File, filename: String, onProgress: (Long, Long) -> Unit): File {
    if (filename.isEmpty() || filename == "." || filename == ".." ||
        filename.any { it == '/' || it == '\\' || it == '\u0000' }
    ) throw IOException("Bad file name: $filename")
    val part = File(dir, "$filename.part")
    try {
        if ('#' in url) downloadZipItem(url, dir, part, onProgress) else downloadTo(url, part, onProgress)
        if (filename.endsWith(".gme", ignoreCase = true)) {
            val head = part.inputStream().use { readUpTo(it, 0x21 + 9) }
            if (head.size < 0x21 + 9 || String(head, 0x21, 9, Charsets.US_ASCII) != "CHOMPTECH") {
                throw IOException("Not a GME file (bad magic)")
            }
        }
        return part
    } catch (t: Throwable) {
        part.delete()
        throw t
    }
}
