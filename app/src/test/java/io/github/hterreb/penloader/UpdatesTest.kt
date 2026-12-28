package io.github.hterreb.penloader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException
import java.text.Normalizer

class UpdatesTest {
    private fun cf(url: String, name: String, id: Long? = null, date: String? = null) =
        CatalogFile(url, name, id, date, 100)

    private fun entry(vararg files: CatalogFile, page: String = "1") =
        CatalogEntry(page, "t", emptyList(), "c", files.toList())

    private fun pen(name: String, id: Long? = 1, date: String? = "20200101", size: Long = 100) =
        PenFile(name, size, id?.let { GmeHeader(it, date) })

    private fun remote(id: Long? = 1, date: String? = "20200101", size: Long = 100) =
        RemoteGme(id?.let { GmeHeader(it, date) }, size)

    private fun status(local: PenFile, remote: RemoteGme) = decideStatus(local, remote)

    // decision table
    @Test fun remoteNewer() = assertEquals(Status.UPDATE_AVAILABLE, status(pen("a.gme"), remote(date = "20210101")))
    @Test fun remoteNewerSameSize() = assertEquals(Status.UPDATE_AVAILABLE, status(pen("a.gme"), remote(date = "20200102", size = 100)))
    @Test fun remoteOlderDifferentSize() = assertEquals(Status.UP_TO_DATE, status(pen("a.gme"), remote(date = "19990101", size = 5)))
    @Test fun equalDatesDifferentSize() = assertEquals(Status.UPDATE_AVAILABLE, status(pen("a.gme"), remote(size = 5)))
    @Test fun equalDatesSameSize() = assertEquals(Status.UP_TO_DATE, status(pen("a.gme"), remote()))
    @Test fun localDateMissingDifferentSize() = assertEquals(Status.UPDATE_AVAILABLE, status(pen("a.gme", date = null), remote(size = 5)))
    @Test fun remoteDateMissingDifferentSize() = assertEquals(Status.UPDATE_AVAILABLE, status(pen("a.gme"), remote(date = null, size = 5)))
    @Test fun dateMissingSameSize() = assertEquals(Status.UP_TO_DATE, status(pen("a.gme", date = null), remote()))
    @Test fun remoteHeaderUnreadableDifferentSize() = assertEquals(Status.UPDATE_AVAILABLE, status(pen("a.gme"), remote(id = null, size = 5)))
    @Test fun localHeaderUnreadableSameSize() = assertEquals(Status.UP_TO_DATE, status(pen("a.gme", id = null), remote()))
    @Test fun liveIdMismatchBeatsNewerDate() = assertEquals(Status.NAME_ID_MISMATCH, status(pen("a.gme"), remote(id = 2, date = "20300101", size = 5)))

    @Test fun otherTypeWithDifferentSizeIsNeverAnUpdate() {
        assertEquals(Status.OTHER_SIZE, status(pen("track01.mp3", id = null), remote(id = null, size = 5)))
        assertEquals(Status.UP_TO_DATE, status(pen("track01.mp3", id = null), remote(id = null)))
    }

    // step 1
    @Test fun idMatchOne() {
        val e = entry(cf("http://x/z.gme", "z.gme", 7))
        assertEquals(Match.Found(e, e.files[0]), matchPenFile(pen("WN.gme", id = 7), listOf(e)))
    }

    @Test fun idMatchSeveralOneNewest() {
        val old = cf("http://x/o.gme", "o.gme", 7, "20100101")
        val new = cf("http://x/n.gme", "n.gme", 7, "20250101")
        val e = entry(old, new)
        assertEquals(Match.Found(e, new), matchPenFile(pen("WN.gme", id = 7), listOf(e)))
    }

    @Test fun idMatchSeveralNoneNewest() {
        val e = entry(cf("http://x/o.gme", "o.gme", 7, "20100101"), cf("http://x/p.gme", "p.gme", 7, "20110101"))
        assertEquals(Match.SeveralMatches, matchPenFile(pen("WN.gme", id = 7), listOf(e)))
    }

    @Test fun idMatchSeveralAllNewer() {
        val e = entry(cf("http://x/o.gme", "o.gme", 7, "20250101"), cf("http://x/p.gme", "p.gme", 7, "20260101"))
        assertEquals(Match.SeveralMatches, matchPenFile(pen("WN.gme", id = 7), listOf(e)))
    }

    @Test fun noMatch() {
        val e = entry(cf("http://x/o.gme", "o.gme", 8))
        assertEquals(Match.NotInCatalog, matchPenFile(pen("WN.gme", id = 7), listOf(e)))
    }

    @Test fun noMatchWithoutPenId() {
        val e = entry(cf("http://x/o.gme", "o.gme", 8))
        assertEquals(Match.NotInCatalog, matchPenFile(pen("WN.gme", id = null), listOf(e)))
    }

    @Test fun sameUrlOnTwoPagesCountsOnce() {
        val f = cf("http://x/o.gme", "o.gme", 7, "20100101")
        val m = matchPenFile(pen("WN.gme", id = 7), listOf(entry(f, page = "1"), entry(f, page = "2")))
        assertTrue(m is Match.Found)
    }

    @Test fun nameMatchDifferentIdIsMismatchWithoutIdFallthrough() {
        val e = entry(cf("http://x/a.gme", "a.gme", 8), cf("http://x/b.gme", "b.gme", 7, "20250101"))
        assertEquals(Match.NameIdMismatch, matchPenFile(pen("a.gme", id = 7), listOf(e)))
    }

    @Test fun nameMatchWithoutCatalogIdFound() {
        val e = entry(cf("http://x/a.gme", "a.gme", null))
        assertEquals(Match.Found(e, e.files[0]), matchPenFile(pen("a.gme", id = 7), listOf(e)))
    }

    @Test fun nameMatchWithoutPenIdFound() {
        val e = entry(cf("http://x/a.gme", "a.gme", 8))
        assertEquals(Match.Found(e, e.files[0]), matchPenFile(pen("a.gme", id = null), listOf(e)))
    }

    @Test fun nameMatchIgnoresCaseAndNormalization() {
        val nfc = Normalizer.normalize("Stra\u00dfe \u00f6.gme", Normalizer.Form.NFC)
        val nfd = Normalizer.normalize("STRA\u00dfE \u00d6.GME", Normalizer.Form.NFD)
        val e = entry(cf("http://x/s.gme", nfc, 7))
        assertTrue(matchPenFile(pen(nfd, id = 7), listOf(e)) is Match.Found)
    }

    private fun dup(vararg f: CatalogFile) = listOf(entry(*f))

    @Test fun sameBasenameOneIdMatchIsFound() {
        val l = dup(cf("http://a/x.gme", "x.gme", 7), cf("http://b/x.gme", "x.gme", 8))
        assertEquals(Match.Found(l[0], l[0].files[0]), matchPenFile(pen("x.gme", id = 7), l))
    }

    @Test fun sameBasenameSeveralIdMatchesOneNewest() {
        val l = dup(cf("http://a/x.gme", "x.gme", 7, "20100101"), cf("http://b/x.gme", "x.gme", 7, "20250101"), cf("http://c/x.gme", "x.gme", 8))
        assertEquals(Match.Found(l[0], l[0].files[1]), matchPenFile(pen("x.gme", id = 7), l))
    }

    @Test fun sameBasenameSeveralIdMatchesNoneNewest() {
        val l = dup(cf("http://a/x.gme", "x.gme", 7, "20100101"), cf("http://b/x.gme", "x.gme", 7, "20110101"))
        assertEquals(Match.SeveralMatches, matchPenFile(pen("x.gme", id = 7), l))
    }

    @Test fun sameBasenameAllIdsDifferentIsMismatch() {
        val l = dup(cf("http://a/x.gme", "x.gme", 8), cf("http://b/x.gme", "x.gme", 9))
        assertEquals(Match.NameIdMismatch, matchPenFile(pen("x.gme", id = 7), l))
    }

    @Test fun sameBasenameUnknownCatalogIdIsSeveral() {
        val l = dup(cf("http://a/x.gme", "x.gme", 8), cf("http://b/x.gme", "x.gme", null))
        assertEquals(Match.SeveralMatches, matchPenFile(pen("x.gme", id = 7), l))
    }

    @Test fun sameBasenameUnknownPenIdIsSeveral() {
        val l = dup(cf("http://a/x.gme", "x.gme", 7), cf("http://b/x.gme", "x.gme", 8))
        assertEquals(Match.SeveralMatches, matchPenFile(pen("x.gme", id = null), l))
    }

    // checkPenFile
    @Test fun noFetchWithoutMatch() {
        val e = entry(cf("http://x/o.gme", "o.gme", 8))
        val s = checkPenFile(pen("WN.gme", id = 7), listOf(e)) { fail("fetch called"); remote() }
        assertEquals(Status.NOT_IN_CATALOG, s)
        assertEquals(Status.NAME_ID_MISMATCH, checkPenFile(pen("o.gme", id = 7), listOf(e)) { fail("fetch called"); remote() })
    }

    @Test fun fetchesLiveUrlAndDecides() {
        val e = entry(cf("http://x/a.gme", "a.gme", 1, "20200101"))
        var url = ""
        val s = checkPenFile(pen("a.gme"), listOf(e)) { url = it; remote(date = "20210101") }
        assertEquals("http://x/a.gme", url)
        assertEquals(Status.UPDATE_AVAILABLE, s)
    }

    @Test fun fetchIoExceptionPropagates() {
        val e = entry(cf("http://x/a.gme", "a.gme", 1))
        try {
            checkPenFile(pen("a.gme"), listOf(e)) { throw IOException("down") }
            fail("no exception")
        } catch (ex: IOException) {
            assertEquals("down", ex.message)
        }
    }
}

class UpdatesProbeTest {
    private fun cf(url: String, name: String) = CatalogFile(url, name, 1, "20200101", 100)
    private val open = CatalogEntry("p", "t", emptyList(), "c", listOf(cf("https://h/a/x.gme", "x.gme"), cf("https://h/a/y.gme", "y.gme"), cf("https://h/b/z.gme", "z.gme")), resolved = false)
    private val pen = PenFile("My Book.gme", 100, GmeHeader(7, "20200101"))

    @Test fun probesDistinctFoldersWithEncodedName() {
        val seen = ArrayList<String>()
        val s = checkPenFile(pen, listOf(open)) { seen += it; throw HttpStatusException(404, it) }
        assertEquals(listOf("https://h/a/My%20Book.gme", "https://h/b/My%20Book.gme"), seen)
        assertEquals(Status.NOT_FOUND_YET, s)
    }

    @Test fun probeIsCappedAtFive() {
        val many = CatalogEntry("p", "t", emptyList(), "c", (1..9).map { cf("https://h/$it/x.gme", "x$it.gme") }, resolved = false)
        var n = 0
        checkPenFile(pen, listOf(many)) { n++; throw HttpStatusException(404, it) }
        assertEquals(5, n)
    }

    @Test fun probeHitWithSameProductIdIsFound() {
        var found: Match.Found? = null
        val s = checkPenFile(pen, listOf(open), { it }, { found = it }) {
            if (it.contains("/b/")) RemoteGme(GmeHeader(7, "20210101"), 100) else throw HttpStatusException(404, it)
        }
        assertEquals(Status.UPDATE_AVAILABLE, s)
        assertEquals("https://h/b/My%20Book.gme", found!!.file.url)
    }

    @Test fun probeHitWithOtherIdIsNoHit() {
        assertEquals(Status.NOT_FOUND_YET, checkPenFile(pen, listOf(open)) { RemoteGme(GmeHeader(8, "20210101"), 100) })
    }

    @Test fun otherTypeHitsByName() {
        val s = checkPenFile(PenFile("s.mp3", 5, null), listOf(open)) { RemoteGme(null, 5) }
        assertEquals(Status.UP_TO_DATE, s)
    }

    @Test fun allResolvedStaysNotInCatalog() {
        val done = open.copy(resolved = true)
        assertEquals(Status.NOT_IN_CATALOG, checkPenFile(pen, listOf(done)) { fail("fetch called"); RemoteGme(null, 1) })
    }

    @Test fun networkFailureInProbePropagates() {
        try { checkPenFile(pen, listOf(open)) { throw IOException("down") }; fail("no exception") } catch (e: IOException) { assertEquals("down", e.message) }
    }

    @Test fun notFoundResolvesEntryOnceAndRetries() {
        val old = CatalogEntry("p", "t", emptyList(), "c", listOf(CatalogFile("https://h/old/a.gme", "a.gme", 1, "20200101", 100)))
        val fresh = old.copy(files = listOf(CatalogFile("https://h/new/a.gme", "a.gme", 1, "20200101", 100)))
        var resolves = 0
        val s = checkPenFile(PenFile("a.gme", 100, GmeHeader(1, "20200101")), listOf(old), { resolves++; fresh }) {
            if (it.contains("/old/")) throw HttpStatusException(404, it) else RemoteGme(GmeHeader(1, "20220101"), 100)
        }
        assertEquals(Status.UPDATE_AVAILABLE, s)
        assertEquals(1, resolves)
        // Still 404 after the retry: the error stays.
        try {
            checkPenFile(PenFile("a.gme", 100, GmeHeader(1, "20200101")), listOf(old), { old }) { throw HttpStatusException(404, it) }
            fail("no exception")
        } catch (e: HttpStatusException) { assertEquals(404, e.code) }
        // Other codes do not resolve.
        try {
            checkPenFile(PenFile("a.gme", 100, GmeHeader(1, "20200101")), listOf(old), { fail("resolved"); old }) { throw HttpStatusException(500, it) }
            fail("no exception")
        } catch (e: HttpStatusException) { assertEquals(500, e.code) }
    }
}


class UpdatesNoHeaderTest {
    private fun cf(url: String, name: String, id: Long? = null) = CatalogFile(url, name, id, "20200101", 100)
    private fun e(vararg f: CatalogFile) = CatalogEntry("1", "t", emptyList(), "c", f.toList())

    @Test fun noHeaderMatchesByName() {
        val en = e(cf("http://x/a.gme", "a.gme", 5))
        assertEquals(Match.Found(en, en.files[0]), matchPenFile(PenFile("A.GME", 100, null), listOf(en)))
    }

    @Test fun noHeaderNoNameMatchIsNotInCatalog() =
        assertEquals(Match.NotInCatalog, matchPenFile(PenFile("song.mp3", 100, null), listOf(e(cf("http://x/a.gme", "a.gme", 5)))))

    @Test fun noHeaderSameSizeIsUpToDate() =
        assertEquals(Status.UP_TO_DATE, decideStatus(PenFile("a.gme", 100, null), RemoteGme(GmeHeader(5, "20200101"), 100)))

    @Test fun noHeaderOtherSizeIsUpdate() =
        assertEquals(Status.UPDATE_AVAILABLE, decideStatus(PenFile("a.gme", 90, null), RemoteGme(GmeHeader(5, "20200101"), 100)))
}
