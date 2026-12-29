package io.github.hterreb.penloader

import org.junit.Assert.assertEquals
import org.junit.Test

class SearchTest {
    @Test fun searchUrlEncodesText() {
        assertEquals("https://search.brave.com/search?q=audio+files+%C3%A4%26x", searchUrl(" audio files \u00e4&x "))
    }

    @Test fun blankTextGivesTheDefaultQuery() {
        assertEquals("https://search.brave.com/search?q=H%C3%B6rstift+Serviceportal+Audiodateien+Download+gme", searchUrl(" "))
    }

    @Test fun searchEnginePagesAndRedirectLinksStay() {
        assertEquals(SearchNav.Stay, searchNavigation("https://search.brave.com/search?q=a"))
        assertEquals(SearchNav.Stay, searchNavigation("https://search.brave.com/go/v1/Abc_1"))
    }

    @Test fun otherAddressesAreTaken() {
        assertEquals(SearchNav.Pick("https://example.org/a"), searchNavigation("http://example.org/a"))
        assertEquals(SearchNav.Pick("https://notsearch.brave.com/a"), searchNavigation("https://notsearch.brave.com/a"))
    }

    @Test fun badLinksAreBlocked() {
        assertEquals(SearchNav.Block, searchNavigation("intent://x#Intent;end"))
        assertEquals(SearchNav.Block, searchNavigation("file:///sdcard/x"))
        assertEquals(SearchNav.Block, searchNavigation("not a url"))
    }
}
