package io.github.hterreb.penloader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException

class CatalogTest {
    private val ROOT = "https://h/cat"
    @get:Rule val tmp = TemporaryFolder()

    private fun entry(id: String, title: String) = CatalogEntry(id, title, articleNumbers(title), "Buecher", emptyList())

    @Test fun titleCleanup() {
        assertEquals("Der Stift 00801/00036", cleanTitle("Example® Der Stift 00801/00036"))
        assertEquals("Mein großer Weltatlas 49287", cleanTitle("Example® Audiodatei Mein großer Weltatlas 49287"))
        assertEquals("Adventskalender Mandelmann 00562 und 00037", cleanTitle("Example® Audiodatei Adventskalender\u00a0Mandelmann 00562 und 00037"))
        assertEquals("Weihnachtsbäckerei 00738", cleanTitle("Example® Audioatei Weihnachtsbäckerei 00738"))
        assertEquals("Plain Title", cleanTitle("Plain Title"))
    }

    @Test fun articleNumbersParsing() {
        assertEquals(listOf("49176", "49232"), articleNumbers("Example® Audiodatei X 49176 und 49232"))
        assertEquals(listOf("00840"), articleNumbers("Y 00840"))
        assertEquals(emptyList<String>(), articleNumbers("Z 123456 und 1234"))
    }

    @Test fun safeLinksAreUnwrapped() {
        val wrapped = "https://eur01.safelinks.protection.outlook.com/?url=https%3A%2F%2Fcdn.example.org%2Fa%2FB%20c.gme&data=05%7C01"
        assertEquals("https://cdn.example.org/a/B c.gme", unwrapSafeLink(wrapped))
    }

    @Test fun filenameDecoding() {
        assertEquals("WWW Weltatlas.gme", filenameFromUrl("https://cdn.x.de/p/WWW%20Weltatlas.gme?v=1"))
        assertEquals("a+b.gme", filenameFromUrl("https://cdn.x.de/a+b.gme"))
        assertEquals("evil.gme", filenameFromUrl("https://cdn.x.de/..%2F..%2Fevil.gme"))
        val nfc = "Gro\u00dfer B\u00e4r.gme"
        assertEquals(nfc, filenameFromUrl("https://cdn.x.de/Gro%C3%9Fer%20Ba%CC%88r.gme"))
        assertEquals(filenameKey(nfc), filenameKey("GRO\u00dfER BA\u0308R.GME"))
    }

    @Test fun searchFoldingAndWords() {
        val all = listOf(entry("1", "Mein großer Weltatlas 49287"), entry("2", "Bärenstark 12345"), entry("3", "Öl und Wasser"))
        assertEquals(listOf("1"), searchCatalog(all, "grosser weltatlas").map { it.pageId })
        assertEquals(listOf("1"), searchCatalog(all, "WELTATLAS GROSSER").map { it.pageId })
        assertEquals(listOf("2"), searchCatalog(all, "baerenstark").map { it.pageId })
        assertEquals(listOf("2"), searchCatalog(all, "Ba\u0308renstark").map { it.pageId })
        assertEquals(listOf("3"), searchCatalog(all, "oel").map { it.pageId })
        assertEquals(listOf("2"), searchCatalog(all, "12345").map { it.pageId })
        assertEquals(emptyList<String>(), searchCatalog(all, "weltatlas 12345").map { it.pageId })
        assertEquals(3, searchCatalog(all, "  ").size)
    }

    private val hdr = RemoteGme(GmeHeader(45, "20191018"), 1000)

    private fun catalog(name: String = "c.json", text: (String) -> String, gme: (String) -> RemoteGme = { hdr }) =
        Catalog(tmp.root.resolve(name), text, gme)

    private fun a(path: String, text: String) = """<a href="$path">$text</a>"""

    /** Nested: /cat/A is a parent of /cat/A/one. Links come twice, once with empty text, with entities in the text. */
    private val page = """<html><head><title>Audio &amp; Books</title></head><body>
        ${a("/cat/A", "Group&nbsp;A")}
        ${a("/cat/A/one", "Example&reg; Audiodatei Gro&szlig;er Weltatlas 49287")} ${a("/cat/A/one", "")}
        ${a("/cat/A/two#top", "Zwei 11111")} ${a("/cat/A/two", "")}
        ${a("/cat/B", "Eins 22222")} ${a("/cat/", "self")} ${a("/cat", "self2")}
        ${a("/other/x", "elsewhere")} ${a("https://other.example.org/cat/y", "other host")} ${a("mailto:a@b.de", "mail")}
        ${a("/files/direct%20one.mp3", "Direct")} ${a("doc.pdf", "manual")}</body></html>"""

    @Test fun refreshSendsOneRequestAndFindsSubPagesAndFiles() {
        val seen = ArrayList<String>()
        val r = catalog(text = { seen += it; page }, gme = { throw AssertionError("no header request in refresh") }).refresh(ROOT)
        assertEquals(listOf(ROOT), seen)
        assertEquals(
            listOf("https://h/files/direct%20one.mp3", "https://h/cat/A/one", "https://h/cat/A/two", "https://h/cat/B"),
            r.map { it.pageId },
        )
        val one = r.first { it.pageId.endsWith("/one") }
        assertEquals("Gro\u00dfer Weltatlas 49287", one.title)
        assertEquals(listOf("49287"), one.articleNumbers)
        assertEquals("Group A", one.category) // the title of the parent link
        assertEquals("Zwei 11111", r.first { it.pageId.endsWith("/two") }.title) // text of the twin that has text, fragment dropped
        assertEquals("Audio & Books", r.first { it.pageId.endsWith("/B") }.category) // no parent link: the page title
        assertTrue(r.filter { it.pageId.startsWith("https://h/cat") }.none { it.resolved || it.files.isNotEmpty() })
        val d = r[0]
        assertEquals("Direct", d.title)
        assertEquals("direct one.mp3", d.files.single().filename)
        // The parent link A is not a leaf: it is no entry.
        assertTrue(r.none { it.pageId.endsWith("/A") })
    }

    @Test fun pageWithoutFilesOrSubPagesThrows() {
        val e = assertThrows(IOException::class.java) { catalog(text = { a("doc.pdf", "x") }).refresh(ROOT) }
        assertEquals("No audio files found at this address", e.message)
    }

    private val subPage = """<a href="/f/a%20b.gme">x</a> <a href="/f/a%20b.gme">y</a> <a href="/f/c.mp3">z</a> <a href="/f/c.mp3">z</a> <a href="/f/gone.gme">g</a> <a href="/x.pdf">p</a>"""

    @Test fun resolveReadsPageAndHeadersAndStoresResult() {
        val c = catalog(text = { if (it == "https://h/cat/A/one") subPage else page }, gme = { if (it.endsWith("gone.gme")) throw HttpStatusException(404, it) else hdr })
        val e = c.refresh(ROOT).first { it.pageId.endsWith("/one") }
        val r = c.resolve(e)
        assertTrue(r.resolved)
        assertEquals(listOf("a b.gme", "c.mp3"), r.files.map { it.filename })
        assertEquals(45L, r.files[0].productId)
        assertEquals(r, catalog(text = { page }).load().first { it.pageId == e.pageId }) // saved in the file
        assertEquals(1, c.unresolved().count { it.pageId == "https://h/cat/A/two" })
    }

    @Test fun entryWithoutFilesIsRememberedAsEmpty() {
        val c = catalog(text = { if (it.endsWith("/two")) "<p>none</p>" else page })
        val e = c.refresh(ROOT).first { it.pageId.endsWith("/two") }
        val r = c.resolve(e)
        assertTrue(r.resolved && r.files.isEmpty())
        assertTrue(c.unresolved().none { it.pageId == e.pageId })
    }

    @Test fun deadOrBinaryLinkIsRememberedAsEmpty() {
        for (x in listOf(NotAPageException("u"), HttpStatusException(404, "u"))) {
            val c = catalog(text = { if (it.endsWith("/two")) throw x else page })
            assertTrue(c.resolve(c.refresh(ROOT).first { it.pageId.endsWith("/two") }).files.isEmpty())
            assertTrue(c.unresolved().none { it.pageId.endsWith("/two") })
        }
    }

    @Test fun badEntityDoesNotBreakThePage() {
        val c = catalog(text = { a("/files/x.mp3", "A &#99999999999; &#x1F43B; &#xZZ;") })
        assertEquals("A &#99999999999; \uD83D\uDC3B &#xZZ;", c.refresh(ROOT).single().title)
    }

    @Test fun resolveFailureLeavesEntryUnresolved() {
        val c = catalog(text = { if (it.endsWith("/two")) throw IOException("down") else page })
        val e = c.refresh(ROOT).first { it.pageId.endsWith("/two") }
        assertThrows(IOException::class.java) { c.resolve(e) }
        assertTrue(c.unresolved().any { it.pageId == e.pageId })
        val h = catalog(text = { subPage }, gme = { throw HttpStatusException(503, it) })
        assertThrows(HttpStatusException::class.java) { h.resolve(e) }
    }

    @Test fun backgroundResolveWritesFileOnlyEveryTenPagesAndOnFlush() {
        val links = (1..25).joinToString { a("/cat/p$it", "T$it 1000$it") }
        val file = tmp.root.resolve("many.json")
        val c = Catalog(file, { if (it == ROOT) links else subPage }, { hdr })
        val entries = c.refresh(ROOT)
        val first = file.readText()
        entries.take(9).forEach { c.resolve(it, flush = false) }
        assertEquals(first, file.readText())
        c.resolve(entries[9], flush = false) // the tenth
        assertEquals(10, Catalog(file).load().count { it.resolved })
        c.resolve(entries[10], flush = false)
        assertEquals(10, Catalog(file).load().count { it.resolved })
        c.flush()
        assertEquals(11, Catalog(file).load().count { it.resolved })
    }

    @Test fun refreshKeepsKnownFilesOfEntriesThatAreStillThere() {
        val c = catalog(text = { if (it == ROOT) page else subPage })
        val e = c.refresh(ROOT).first { it.pageId.endsWith("/one") }
        val done = c.resolve(e)
        val again = c.refresh(ROOT)
        assertEquals(done, again.first { it.pageId == e.pageId })
        assertEquals(done, catalog(text = { page }).load().first { it.pageId == e.pageId })
        // An entry that left the page is gone, a new one is unresolved.
        val changed = catalog(text = { a("/cat/A/one", "Eins 11111") + a("/cat/N", "Neu 33333") }).refresh(ROOT)
        assertEquals(listOf(true, false), changed.map { it.resolved })
        assertEquals(done.files, changed[0].files)
    }

    @Test fun fiftyPercentRule() {
        val file = tmp.root.resolve("c.json")
        val big = (1..10).joinToString { a("/cat/p$it", "T$it 1000$it") }
        assertEquals(10, Catalog(file, { big }, { hdr }).refresh(ROOT).size)
        val before = file.readText()
        val small = (1..4).joinToString { a("/cat/p$it", "T$it 1000$it") }
        assertThrows(CatalogStructureException::class.java) { Catalog(file, { small }, { hdr }).refresh(ROOT) }
        assertEquals(before, file.readText())
        val half = (1..5).joinToString { a("/cat/p$it", "T$it 1000$it") }
        assertEquals(5, Catalog(file, { half }, { hdr }).refresh(ROOT).size)
    }

    @Test fun cacheRoundTripWithNulls() {
        val file = tmp.root.resolve("rt.json")
        file.writeText(
            org.json.JSONObject().put("address", ROOT).put("entries", org.json.JSONArray().put(
                org.json.JSONObject().put("pageId", "1").put("title", "T").put("category", "Cat").put("resolved", false)
                    .put("articleNumbers", org.json.JSONArray(listOf("12345")))
                    .put("files", org.json.JSONArray()
                        .put(org.json.JSONObject().put("url", "u").put("filename", "f.gme").put("productId", org.json.JSONObject.NULL).put("date", org.json.JSONObject.NULL).put("size", org.json.JSONObject.NULL))
                        .put(org.json.JSONObject().put("url", "u2").put("filename", "g.gme").put("productId", 7).put("date", "20200101").put("size", 9))),
            )).toString(),
        )
        val expected = listOf(
            CatalogEntry("1", "T", listOf("12345"), "Cat", listOf(CatalogFile("u", "f.gme", null, null, null), CatalogFile("u2", "g.gme", 7, "20200101", 9)), resolved = false),
        )
        assertEquals(expected, Catalog(file).load())
        assertEquals(ROOT, Catalog(file).address)
        val r = catalog("r.json", { page }).refresh(ROOT)
        assertEquals(r, catalog("r.json", { page }).load())
    }

    @Test fun corruptCacheIsEmptyAndStale() {
        val file = tmp.root.resolve("bad.json")
        file.writeText("{not json")
        val c = Catalog(file)
        assertEquals(emptyList<CatalogEntry>(), c.load())
        assertTrue(c.isStale())
        assertTrue(Catalog(file).let { file.writeText("{\"address\":\"a\",\"entries\":[{\"x\":1}]}"); it.isStale() })
    }

    @Test fun staleAfterSevenDays() {
        val c = catalog(text = { page })
        assertTrue(c.isStale())
        c.refresh(ROOT)
        assertTrue(!c.isStale())
        val now = System.currentTimeMillis()
        assertTrue(!c.isStale(now + 6L * 86_400_000))
        assertTrue(c.isStale(now + 8L * 86_400_000))
    }

    @Test fun malformedPercentInFileName() {
        assertEquals("100%.gme", filenameFromUrl("https://h/100%.gme"))
    }

    @Test fun addressChangeIgnoresOldEntries() {
        val file = tmp.root.resolve("ac.json")
        val big = (1..10).joinToString { a("/cat/p$it", "T$it 1000$it") }
        assertEquals(10, Catalog(file, { big }, { hdr }).refresh(ROOT).size)
        val c = Catalog(file, { a("/other/a.mp3", "A") }, { RemoteGme(null, 3) })
        assertEquals(1, c.refresh("https://other.example.org/x").size)
        assertEquals("https://other.example.org/x", c.address)
        assertEquals(1, c.load().size)
    }

    @Test fun failedRefreshKeepsOldCatalog() {
        val file = tmp.root.resolve("keep.json")
        val c = catalog("keep.json", { page })
        val first = c.refresh(ROOT)
        val before = file.readText()
        assertThrows(IOException::class.java) { Catalog(file, { throw IOException("down") }, { hdr }).refresh("https://new.example.org/x") }
        assertThrows(IOException::class.java) { Catalog(file, { "<p>none</p>" }, { hdr }).refresh("https://new.example.org/x") }
        assertEquals(before, file.readText())
        assertEquals(ROOT, c.address)
        assertEquals(first, c.load())
    }

    @Test fun oldCacheFormatCountsAsNoCache() {
        val file = tmp.root.resolve("old.json")
        file.writeText("""[{"pageId":"1","title":"T","category":"C","articleNumbers":[],"files":[]}]""")
        val c = Catalog(file)
        assertNull(c.address)
        assertEquals(emptyList<CatalogEntry>(), c.load())
        assertTrue(c.isStale())
    }

    @Test fun listWithPagesIsReadCompletely() {
        val root = "https://example.org/files"
        fun page(n: Int) = "<title>Files</title><a href='https://cdn.example.net/book_$n.bnl'>St\u00e1hnout</a>" +
            "<a href='/files?page=2'>2</a><a href='/files?page=4'>4</a><a href='/other?page=9'>9</a>"
        val asked = mutableListOf<String>()
        val c = Catalog(tmp.root.resolve("paged.json"), { u -> asked += u; page(u.substringAfter("page=", "1").toInt()) }, listPageGapMs = 0)
        assertEquals(listOf("book 1", "book 2", "book 3", "book 4"), c.refresh(root).map { it.title })
        assertEquals(listOf(root, "$root?page=2", "$root?page=3", "$root?page=4"), asked)
    }

    @Test fun zipLinksShowTheAudioFilesInTheArchive() {
        val html = "<title>Files</title><a href='/dl/1.zip'>Book One <b>Jetzt downloaden</b> Neu</a><a href='/dl/2.zip'>Manual</a>"
        val c = Catalog(tmp.root.resolve("zip.json"), { html }, listPageGapMs = 0, fetchZip = { u ->
            if (u.endsWith("1.zip")) listOf(CatalogFile("$u#1.kii", "1.kii", null, null, 9)) else emptyList()
        })
        val (book, manual) = c.refresh("https://example.org/files")
        assertEquals("Book One" to emptyList<CatalogFile>(), book.title to book.files)
        assertEquals(listOf("1.kii"), c.resolve(book).files.map { it.filename })
        assertEquals(emptyList<CatalogFile>(), c.resolve(manual).files) // resolved and empty: not shown
    }
}
