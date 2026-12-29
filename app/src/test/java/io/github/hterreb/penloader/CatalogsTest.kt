package io.github.hterreb.penloader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CatalogsTest {
    @Test fun normalizeAddsAndUpgradesScheme() {
        assertEquals("https://example.org", normalizeAddress("example.org"))
        assertEquals("https://example.org/audio?x=1", normalizeAddress("  example.org/audio?x=1 \n"))
        assertEquals("https://example.org/a", normalizeAddress("http://example.org/a"))
        assertEquals("https://example.org/a", normalizeAddress("HTTP://example.org/a"))
        assertEquals("https://www.example.org/a", normalizeAddress("https://www.example.org/a"))
        assertEquals("https://example.org:8080/a", normalizeAddress("example.org:8080/a"))
    }

    @Test fun normalizeRejectsBadInput() {
        for (bad in listOf("", "   ", "ftp://example.org", "mailto:a@example.org", "javascript:alert(1)", "file:///sdcard/x",
            "localhost", "https://", "exa mple.org", "http://example", "https://exa mple.org/x", "user@example.org", "...")) {
            assertNull(bad, normalizeAddress(bad))
        }
    }

    @Test fun penFileExtensions() {
        assertTrue(isPenFile("A.GME"))
        assertTrue(isPenFile("b.mp3"))
        assertFalse(isPenFile(".hidden.gme"))
        assertFalse(isPenFile("doc.pdf"))
        assertFalse(isPenFile("gme"))
    }

    @Test fun catalogListGivesLiveTitles() {
        val pages = mapOf(
            CATALOG_LIST_URL to "# comment\n\nhttps://example.org/audio\r\nhttps://example.org/audio\nftp://x.org\nhttps://down.example.net/a unsupported\n",
            "https://example.org/audio" to "<html><title>\n Story&reg; Audio </title>",
        )
        assertEquals(
            listOf(ListedCatalog("https://example.org/audio", "Story\u00ae Audio"), ListedCatalog("https://down.example.net/a", "down.example.net", supported = false)),
            loadCatalogList { pages[it] ?: throw java.io.IOException("down") },
        )
    }
}
