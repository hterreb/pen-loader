package io.github.hterreb.penloader

import org.junit.Assert.assertEquals
import org.junit.Test

class SearchTest {
    @Test fun searchUrlEncodesText() {
        assertEquals("https://duckduckgo.com/?q=audio+files+%C3%A4%26x", searchUrl(" audio files \u00e4&x "))
    }

    @Test fun defaultTextByLanguage() {
        assertEquals("audio pen audio files download", defaultSearchText(false))
        assertEquals("H\u00f6rstift Audiodateien Download", defaultSearchText(true))
    }

    @Test fun searchEnginePagesStay() {
        assertEquals(SearchNav.Stay, searchNavigation("https://duckduckgo.com/?q=a"))
        assertEquals(SearchNav.Stay, searchNavigation("https://duckduckgo.com/html/?q=a"))
        assertEquals(SearchNav.Stay, searchNavigation("https://html.duckduckgo.com/html/?q=a"))
    }

    @Test fun redirectLinkGivesTargetAddress() {
        val link = "https://duckduckgo.com/l/?uddg=https%3A%2F%2Fwww.example.org%2Faudio%3Fa%3D1&rut=abc"
        assertEquals(SearchNav.Pick("https://www.example.org/audio?a=1"), searchNavigation(link))
        assertEquals(SearchNav.Pick("https://example.org/x"), searchNavigation("https://duckduckgo.com/l/?uddg=http%3A%2F%2Fexample.org%2Fx"))
    }

    @Test fun otherAddressesAreTaken() {
        assertEquals(SearchNav.Pick("https://example.org/a"), searchNavigation("http://example.org/a"))
        assertEquals(SearchNav.Pick("https://notduckduckgo.com/a"), searchNavigation("https://notduckduckgo.com/a"))
    }

    @Test fun badLinksAreBlocked() {
        assertEquals(SearchNav.Block, searchNavigation("intent://x#Intent;end"))
        assertEquals(SearchNav.Block, searchNavigation("file:///sdcard/x"))
        assertEquals(SearchNav.Block, searchNavigation("not a url"))
        assertEquals(SearchNav.Block, searchNavigation("https://duckduckgo.com/l/?rut=abc"))
        assertEquals(SearchNav.Block, searchNavigation("https://duckduckgo.com/l/?uddg=https%3A%2F%2Fduckduckgo.com%2Fx"))
        assertEquals(SearchNav.Block, searchNavigation("https://duckduckgo.com/l/?uddg=javascript%3Aalert(1)"))
    }
}
