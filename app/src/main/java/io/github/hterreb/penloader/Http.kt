package io.github.hterreb.penloader

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL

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
fun fetchRemoteGme(url: String): RemoteGme = withRetry {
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
