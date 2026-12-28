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
    @get:Rule val tmp = TemporaryFolder()

    private fun entry(id: String, title: String) = CatalogEntry(id, title, articleNumbers(title), "Buecher", emptyList())

    @Test fun titleCleanup() {
        assertEquals("Mein großer Weltatlas 49287", cleanTitle("audiopen® Audiodatei Mein großer Weltatlas 49287"))
        assertEquals("Adventskalender Mandelmann 00562 und 00037", cleanTitle("audiopen® Audiodatei Adventskalender\u00a0Mandelmann 00562 und 00037"))
        assertEquals("Weihnachtsbäckerei 00738", cleanTitle("audiopen® Audioatei Weihnachtsbäckerei 00738"))
    }

    @Test fun articleNumbersParsing() {
        assertEquals(listOf("49176", "49232"), articleNumbers("audiopen® Audiodatei X 49176 und 49232"))
        assertEquals(listOf("00840"), articleNumbers("Y 00840"))
        assertEquals(emptyList<String>(), articleNumbers("Z 123456 und 1234"))
    }

    @Test fun safeLinksAndUrlExtraction() {
        val wrapped = "https://eur01.safelinks.protection.outlook.com/?url=https%3A%2F%2Fcdn.example.org%2Fa%2FB%20c.gme&amp;data=05%7C01"
        assertEquals("https://cdn.example.org/a/B c.gme", unwrapSafeLink(unescapeForTest(wrapped)))
        val json = """{"body":["<a href=\"https:\/\/cdn.example.org\/x\/A.gme\">1</a> <a href=\"https:\/\/cdn.example.org\/x\/A.gme\">2</a> <a href=\"$wrapped\">3</a>"]}"""
        assertEquals(
            listOf("https://cdn.example.org/x/A.gme", "https://cdn.example.org/a/B c.gme"),
            extractUrls(json),
        )
        assertEquals(emptyList<String>(), extractUrls("""{"body":["no link"]}"""))
    }

    private fun unescapeForTest(s: String) = s.replace("&amp;", "&")

    @Test fun filenameDecoding() {
        assertEquals("WWW Weltatlas.gme", filenameFromUrl("https://cdn.x.de/p/WWW%20Weltatlas.gme?v=1"))
        assertEquals("a+b.gme", filenameFromUrl("https://cdn.x.de/a+b.gme"))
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

    private fun sub(id: String, title: String, hasSub: Boolean) =
        """{"@id":"$id","title":"$title","@subpages":"$hasSub"}"""

    /** Root has two categories: one with a single subpage (object), one with two (array). */
    private fun fakeText(url: String): String = when {
        url.contains("/1779/subpages") -> """{"page.subpage":[${sub("10", "Cat A", true)},${sub("20", "Cat B", true)}]}"""
        url.contains("/10/subpages") -> """{"page.subpage":${sub("11", "audiopen® Audiodatei Eins 11111", false)}}"""
        url.contains("/20/subpages") -> """{"page.subpage":[${sub("21", "audiopen® Audiodatei Zwei 22222", false)},${sub("22", "audiopen® Audiodatei Leer 33333", false)}]}"""
        url.contains("/11/contents") -> """{"body":["<a href=\"https:\/\/h\/a%20b.gme\">x</a>"]}"""
        url.contains("/21/contents") -> """{"body":["<a href=\"https:\/\/h\/c.gme\">x</a><a href=\"https:\/\/h\/d.gme\">y</a>"]}"""
        url.contains("/22/contents") -> """{"body":["nothing"]}"""
        else -> throw IOException("unexpected $url")
    }

    private val hdr = RemoteGme(GmeHeader(45, "20191018"), 1000)

    private fun catalog(name: String = "c.json", text: (String) -> String = ::fakeText, gme: (String) -> RemoteGme = { hdr }) =
        Catalog(tmp.root.resolve(name), text, gme)

    @Test fun crawlHandlesObjectArrayAndNoLinkPages() {
        val progress = java.util.Collections.synchronizedList(ArrayList<Pair<Int, Int>>())
        val result = catalog(gme = { if (it.endsWith("d.gme")) RemoteGme(null, 5) else hdr })
            .refresh("") { d, t -> progress += d to t }
        assertEquals(listOf("11", "21"), result.map { it.pageId })
        assertEquals(listOf("Cat A", "Cat B"), result.map { it.category })
        assertEquals("Eins 11111", result[0].title)
        assertEquals(listOf("a b.gme"), result[0].files.map { it.filename })
        assertEquals(45L, result[1].files[0].productId)
        assertNull(result[1].files[1].productId)
        assertEquals(5L, result[1].files[1].size)
        assertEquals(6 to 6, progress.maxByOrNull { it.first }) // 3 leaves + 3 unique files
    }

    @Test fun listFailureFailsRefreshAndKeepsCache() {
        val c = catalog()
        val first = c.refresh("")
        val failing = catalog(text = { if (it.contains("/21/contents")) throw IOException("boom") else fakeText(it) })
        assertThrows(IOException::class.java) { failing.refresh("") }
        assertEquals(first, c.load())
    }

    @Test fun fiftyPercentRule() {
        val file = tmp.root.resolve("c.json")
        val big = (101..110).map { sub("$it", "audiopen® Audiodatei T$it 1000$it", false) }
        val bigText = { u: String ->
            when {
                u.contains("/1779/subpages") -> """{"page.subpage":[${sub("10", "C", true)}]}"""
                u.contains("/10/subpages") -> """{"page.subpage":[${big.joinToString(",")}]}"""
                else -> """{"body":["https:\/\/h\/f${u.substringAfter("pages/").substringBefore("/")}.gme"]}"""
            }
        }
        assertEquals(10, Catalog(file, bigText, { hdr }).refresh("").size)
        val before = file.readText()
        val small = { u: String ->
            if (u.contains("/10/subpages")) """{"page.subpage":[${big.take(4).joinToString(",")}]}""" else bigText(u)
        }
        assertThrows(CatalogStructureException::class.java) { Catalog(file, small, { hdr }).refresh("") }
        assertEquals(before, file.readText())
        val half = { u: String ->
            if (u.contains("/10/subpages")) """{"page.subpage":[${big.take(5).joinToString(",")}]}""" else bigText(u)
        }
        assertEquals(5, Catalog(file, half, { hdr }).refresh("").size)
        val empty = { u: String -> if (u.contains("/1779/")) """{"@count":"0"}""" else bigText(u) }
        assertThrows(CatalogStructureException::class.java) { Catalog(tmp.root.resolve("new.json"), empty, { hdr }).refresh("") }
    }

    @Test fun cacheRoundTripWithNulls() {
        val c = catalog()
        assertTrue(c.isStale())
        c.refresh("")
        assertTrue(!c.isStale())
        val entries = listOf(
            CatalogEntry("1", "T", listOf("12345"), "Cat", listOf(CatalogFile("u", "f.gme", null, null, null), CatalogFile("u2", "g.gme", 7, "20200101", 9))),
        )
        val file = tmp.root.resolve("rt.json")
        file.writeText(
            org.json.JSONArray().put(
                org.json.JSONObject().put("pageId", "1").put("title", "T").put("category", "Cat")
                    .put("articleNumbers", org.json.JSONArray(listOf("12345")))
                    .put("files", org.json.JSONArray()
                        .put(org.json.JSONObject().put("url", "u").put("filename", "f.gme").put("productId", org.json.JSONObject.NULL).put("date", org.json.JSONObject.NULL).put("size", org.json.JSONObject.NULL))
                        .put(org.json.JSONObject().put("url", "u2").put("filename", "g.gme").put("productId", 7).put("date", "20200101").put("size", 9))),
            ).toString(),
        )
        assertEquals(entries, Catalog(file).load())
        // A refresh writes the same format and loads back equal.
        val r = catalog("r.json").refresh("")
        assertEquals(r, catalog("r.json").load())
    }

    @Test fun corruptCacheIsEmptyAndStale() {
        val file = tmp.root.resolve("bad.json")
        file.writeText("{not json")
        val c = Catalog(file)
        assertEquals(emptyList<CatalogEntry>(), c.load())
        assertTrue(c.isStale())
        assertTrue(catalog("bad.json").let { file.writeText("[{\"x\":1}]"); it.isStale() })
    }

    @Test fun staleAfterSevenDays() {
        val c = catalog()
        c.refresh("")
        val now = System.currentTimeMillis()
        assertTrue(!c.isStale(now + 6L * 86_400_000))
        assertTrue(c.isStale(now + 8L * 86_400_000))
    }

    @Test fun headerFailureKeepsOldValuesAndTooManyFailuresThrow() {
        val c = catalog()
        val first = c.refresh("")
        val flaky = catalog(gme = { throw IOException("x") })
        // 3 of 3 failed: more than 10 %.
        assertThrows(IOException::class.java) { flaky.refresh("") }
        assertEquals(first, c.load())
        // 1 of 20 failed: old values stay.
        val n = 20
        val text = { u: String ->
            when {
                u.contains("/1779/subpages") -> """{"page.subpage":[${sub("10", "C", true)}]}"""
                u.contains("/10/subpages") -> """{"page.subpage":[${(1..n).joinToString(",") { sub("${100 + it}", "audiopen® Audiodatei T$it 1000$it", false) }}]}"""
                else -> """{"body":["https:\/\/h\/f${u.substringAfter("pages/").substringBefore("/")}.gme"]}"""
            }
        }
        val file = tmp.root.resolve("flaky.json")
        Catalog(file, text, { hdr }).refresh("")
        val r = Catalog(file, text, { if (it.endsWith("f105.gme")) throw IOException("x") else RemoteGme(GmeHeader(9, "20250101"), 5) }).refresh("")
        val kept = r.first { it.pageId == "105" }.files[0]
        assertEquals(45L, kept.productId)
        assertEquals(1000L, kept.size)
        assertEquals(9L, r.first { it.pageId == "106" }.files[0].productId)
    }

    @Test fun malformedPercentAndUnicodeEscapes() {
        assertEquals("100%.gme", filenameFromUrl("https://h/100%.gme"))
        assertEquals(listOf("https://h/Gro\u00dfe.gme"), extractUrls("""{"b":"https:\/\/h\/Gro&szlig;e.gme"}"""))
        assertEquals(listOf("https://h/a&b.gme"), extractUrls("""{"b":"https:\/\/h\/a\u0026b.gme"}"""))
        assertEquals(listOf("https://h/\u00fc.gme"), extractUrls("""{"b":"https:\/\/h\/\u00fc.gme"}"""))
    }

    @Test fun crawlSkipsCycles() {
        val text = { u: String ->
            when {
                u.contains("/1779/subpages") -> """{"page.subpage":${sub("10", "A", true)}}"""
                u.contains("/10/subpages") -> """{"page.subpage":[${sub("10", "A", true)},${sub("11", "audiopen® Audiodatei X 11111", false)}]}"""
                else -> """{"body":["https:\/\/h\/x.gme"]}"""
            }
        }
        assertEquals(listOf("11"), Catalog(tmp.root.resolve("cy.json"), text, { hdr }).refresh("").map { it.pageId })
    }

    @Test fun samePageTwinsBecomeOneFile() {
        val text = { u: String ->
            if (u.contains("/1779/subpages")) """{"page.subpage":${sub("11", "audiopen® Audiodatei X 11111", false)}}"""
            else """{"body":["https:\/\/h\/a\/x.gme https:\/\/h\/b\/x.gme https:\/\/h\/b\/y.gme"]}"""
        }
        val files = Catalog(tmp.root.resolve("tw.json"), text, { hdr }).refresh("").single().files
        assertEquals(listOf("https://h/a/x.gme", "https://h/b/y.gme"), files.map { it.url })
    }
}
