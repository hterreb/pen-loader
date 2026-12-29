package io.github.hterreb.penloader

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.CancellationException
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class HttpTest {
    @get:Rule val tmp = TemporaryFolder()
    private lateinit var server: HttpServer
    private lateinit var base: String
    private val userAgents = mutableListOf<String?>()

    /** A fake .gme file: the real Weltatlas header, padded to 5000 bytes. */
    private val gme = WELTATLAS_HEAD.copyOf(5000)

    private fun HttpExchange.reply(code: Int, body: ByteArray, vararg h: Pair<String, String>) {
        h.forEach { responseHeaders.add(it.first, it.second) }
        sendResponseHeaders(code, if (body.isEmpty() && code != 200) -1 else body.size.toLong())
        if (body.isNotEmpty()) responseBody.use { it.write(body) } else close()
    }

    /** A ZIP archive with a manual, a system file of a Mac, and an audio file in a folder. */
    private val zip = java.io.ByteArrayOutputStream().also { out ->
        java.util.zip.ZipOutputStream(out).use { z ->
            for ((n, size) in listOf("Gu\u00eda.pdf" to 300, "__MACOSX/a b/._1 Farm.kii" to 20, "a b/1 Farm.kii" to 70_000)) {
                z.putNextEntry(java.util.zip.ZipEntry(n)); z.write(ByteArray(size) { (it * 7).toByte() }); z.closeEntry()
            }
        }
    }.toByteArray()

    @Before fun start() {
        server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
        server.createContext("/") { ex ->
            userAgents.add(ex.requestHeaders.getFirst("User-Agent"))
            val path = ex.requestURI.rawPath
            when (path) {
                "/good", "/with%20space/a%20b.gme" -> ex.reply(200, gme)
                "/text" -> ex.reply(200, "Gr\u00fc\u00dfe".toByteArray())
                "/short" -> { // promises 5000 bytes, sends 100, then closes
                    ex.sendResponseHeaders(200, 5000)
                    try { ex.responseBody.write(gme, 0, 100); ex.responseBody.flush() } catch (_: IOException) {}
                    ex.close()
                }
                "/badmagic" -> ex.reply(200, ByteArray(5000) { 7 })
                "/chunked" -> { ex.sendResponseHeaders(200, 0); ex.responseBody.use { it.write(gme) } }
                "/redirect" -> ex.reply(302, ByteArray(0), "Location" to "/good")
                "/range.gme" -> {
                    val r = ex.requestHeaders.getFirst("Range")
                    if (r == "bytes=0-127") ex.reply(206, gme.copyOf(128), "Content-Range" to "bytes 0-127/5000")
                    else ex.reply(400, ByteArray(0))
                }
                "/range-bad" -> ex.reply(206, gme.copyOf(128), "Content-Range" to "bytes 0-127/*")
                "/range-ignored.gme" -> ex.reply(200, gme) // server answers 200 with the full body
                "/range-nomagic.gme" -> ex.reply(206, ByteArray(128), "Content-Range" to "bytes 0-127/42")
                "/books.zip" -> {
                    val r = ex.requestHeaders.getFirst("Range")?.let { Regex("bytes=(\\d+)-(\\d+)").matchEntire(it) }
                    if (r == null) ex.reply(200, zip) else {
                        val (from, to) = r.destructured.toList().map { it.toInt() }.let { it[0] to minOf(it[1], zip.size - 1) }
                        ex.reply(206, zip.copyOfRange(from, to + 1), "Content-Range" to "bytes $from-$to/${zip.size}")
                    }
                }
                "/zip" -> ex.reply(200, ByteArray(10), "Content-Type" to "application/zip")
                "/a.mp3" -> ex.reply(200, ByteArray(3000) { 7 }) // no GME magic, Range ignored
                "/r.MP3" -> ex.reply(206, ByteArray(128), "Content-Range" to "bytes 0-127/9000")
                else -> ex.reply(404, ByteArray(0))
            }
        }
        server.start()
        base = "http://127.0.0.1:${server.address.port}"
    }

    @After fun stop() = server.stop(0)

    private fun parts() = tmp.root.listFiles()!!.filter { it.name.endsWith(".part") }

    @Test fun getTextAndUserAgent() {
        assertEquals("Gr\u00fc\u00dfe", httpGetText("$base/text"))
        assertEquals("PenLoader/1.2", userAgents.last())
    }

    @Test fun getTextRefusesWhatIsNotAPage() {
        assertThrows(NotAPageException::class.java) { httpGetText("$base/zip") }
        assertEquals(1, userAgents.size) // no retry
        assertEquals("abc", readPage("abc".byteInputStream(), "u", max = 3))
        assertThrows(NotAPageException::class.java) { readPage("abcd".byteInputStream(), "u", max = 3) }
    }

    @Test fun getText404Throws() {
        try { httpGetText("$base/nope"); fail() } catch (_: IOException) {}
        assertEquals(2, userAgents.size) // one retry
    }

    @Test fun downloadGood() {
        val progress = mutableListOf<Pair<Long, Long>>()
        val f = downloadGme("$base/good", tmp.root, "x.gme") { d, t -> progress.add(d to t) }
        assertEquals("x.gme.part", f.name)
        assertEquals(5000L, f.length())
        assertTrue(f.readBytes().contentEquals(gme))
        assertEquals(5000L to 5000L, progress.last())
    }

    @Test fun fileInZipIsListedAndUnpacked() {
        val f = fetchZipFiles("$base/books.zip").single() // not the manual, not the system file
        assertEquals("1 Farm.kii" to 70_000L, f.filename to f.size)
        assertEquals(RemoteGme(null, 70_000), fetchRemoteGme(f.url))
        val part = downloadGme(f.url, tmp.root, f.filename) { _, _ -> }
        assertTrue(part.readBytes().contentEquals(ByteArray(70_000) { (it * 7).toByte() }))
        assertEquals(listOf("1 Farm.kii.part"), parts().map { it.name }) // the archive is deleted
        assertEquals(emptyList<CatalogFile>(), fetchZipFiles("$base/range-nomagic.gme").toList())
        assertThrows(HttpStatusException::class.java) { fetchRemoteGme("$base/books.zip#gone.kii") }
    }

    @Test fun downloadFollowsRedirect() {
        assertEquals(5000L, downloadGme("$base/redirect", tmp.root, "x.gme") { _, _ -> }.length())
    }

    @Test fun downloadUrlWithRawSpaceAndUmlaut() {
        assertEquals(5000L, downloadGme("$base/with space/a b.gme", tmp.root, "x.gme") { _, _ -> }.length())
        // An umlaut is sent UTF-8 escaped, so the server answers 404 instead of the client failing on the URL.
        try { downloadGme("$base/m\u00fc.gme", tmp.root, "y.gme") { _, _ -> }; fail() }
        catch (e: IOException) { assertTrue(e.message!!.contains("404")) }
    }

    @Test fun downloadShortBodyFailsAndDeletesPart() {
        try { downloadGme("$base/short", tmp.root, "x.gme") { _, _ -> }; fail() } catch (_: IOException) {}
        assertTrue(parts().isEmpty())
    }

    @Test fun downloadWrongMagicFailsAndDeletesPart() {
        try { downloadGme("$base/badmagic", tmp.root, "x.gme") { _, _ -> }; fail() }
        catch (e: IOException) { assertTrue(e.message!!.contains("magic")) }
        assertTrue(parts().isEmpty())
    }

    @Test fun download404() {
        try { downloadGme("$base/nope", tmp.root, "x.gme") { _, _ -> }; fail() } catch (_: IOException) {}
        assertTrue(parts().isEmpty())
    }

    @Test fun downloadWithoutContentLengthFails() {
        try { downloadGme("$base/chunked", tmp.root, "x.gme") { _, _ -> }; fail() } catch (_: IOException) {}
        assertTrue(parts().isEmpty())
    }

    @Test fun cancellationFromProgressDeletesPart() {
        try { downloadGme("$base/good", tmp.root, "x.gme") { _, _ -> throw CancellationException() }; fail() }
        catch (_: CancellationException) {}
        assertTrue(parts().isEmpty())
    }

    @Test fun badFileNamesRejected() {
        for (n in listOf("../x.gme", "a/b.gme", "a\\b.gme", "..", "")) {
            try { downloadGme("$base/good", tmp.root, n) { _, _ -> }; fail(n) } catch (_: IOException) {}
        }
        assertEquals(0, userAgents.size) // rejected before any request
        assertFalse(File(tmp.root.parentFile, "x.gme.part").exists())
    }

    @Test fun fetchRemoteGmeRange() {
        val r = fetchRemoteGme("$base/range.gme")
        assertEquals(GmeHeader(45, "20191018"), r.header)
        assertEquals(5000L, r.size)
    }

    @Test fun fetchRemoteGmeServerIgnoresRange() {
        val r = fetchRemoteGme("$base/range-ignored.gme")
        assertEquals(5000L, r.size)
        assertEquals(45L, r.header!!.productId)
    }

    @Test fun fetchRemoteGmeNoParseableTotalThrows() {
        try { fetchRemoteGme("$base/range-bad"); fail() } catch (_: IOException) {}
    }

    @Test fun fetchRemoteGmeNoMagicGivesNullHeader() {
        val r = fetchRemoteGme("$base/range-nomagic.gme")
        assertNull(r.header)
        assertEquals(42L, r.size)
    }

    @Test fun fetchRemoteGme404Throws() {
        try { fetchRemoteGme("$base/nope"); fail() } catch (_: IOException) {}
    }

    @Test fun fetchRemoteGmeOtherFileTypeHasNoHeader() {
        val ignored = fetchRemoteGme("$base/a.mp3?v=1")
        assertNull(ignored.header)
        assertEquals(3000L, ignored.size)
        val ranged = fetchRemoteGme("$base/r.MP3")
        assertNull(ranged.header)
        assertEquals(9000L, ranged.size)
    }

    @Test fun downloadOtherFileTypeSkipsMagicCheck() {
        val f = downloadGme("$base/a.mp3", tmp.root, "a.mp3") { _, _ -> }
        assertEquals(3000L, f.length())
        assertEquals(1, parts().size)
    }

    @Test fun statusErrorsCarryTheCode() {
        try { httpGetText("$base/nope"); fail() } catch (e: HttpStatusException) { assertEquals(404, e.code) }
    }
}
