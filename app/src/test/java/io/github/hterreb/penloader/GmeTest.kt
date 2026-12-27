package io.github.hterreb.penloader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

private fun hex(s: String): ByteArray = ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }

/** Real first 128 bytes of the live files, fetched 2026-12-27 with Range: bytes=0-127. */
val WELTATLAS_HEAD = hex(
    "00020000717608008b2300006d0708006f0708002d0000008b520800270000003143484f4d50544543482044415441" +
        "20464f524d415420436f70795269676874203230303920566572322e31302e303930313230313931303138000000" +
        "000000a1bb0800000000000000000000000000007f5208000000000000000000000000"
)
val WELTKARTE_HEAD = hex(
    "00020000451e02008b2300007513020077130200390000008d1302005e0000003143484f4d50544543482044415441" +
        "20464f524d415420436f70795269676874203230303920566572322e31302e3039303132303134313130354745524d" +
        "414edd32020000000000000000000000000000811302000000000000000000000000"
)

class GmeTest {
    @Test fun fixturesAre128Bytes() {
        assertEquals(GME_HEADER_BYTES, WELTATLAS_HEAD.size)
        assertEquals(GME_HEADER_BYTES, WELTKARTE_HEAD.size)
    }

    @Test fun weltatlas() = assertEquals(GmeHeader(45, "20191018"), parseGmeHeader(WELTATLAS_HEAD))

    @Test fun weltkarteWithLanguageString() = assertEquals(GmeHeader(57, "20141105"), parseGmeHeader(WELTKARTE_HEAD))

    @Test fun tooShort() {
        assertNull(parseGmeHeader(ByteArray(0)))
        assertNull(parseGmeHeader(WELTATLAS_HEAD.copyOf(0x20)))
    }

    @Test fun badMagic() {
        val b = WELTATLAS_HEAD.copyOf()
        b[0x21] = 'X'.code.toByte()
        assertNull(parseGmeHeader(b))
    }

    @Test fun corruptLengthByteDoesNotCrash() {
        val b = WELTATLAS_HEAD.copyOf()
        b[0x20] = 0xFF.toByte()
        assertNull(parseGmeHeader(b))
        b[0x20] = 3
        assertNull(parseGmeHeader(b))
    }

    @Test fun truncatedBeforeDateGivesNullDate() {
        val h = parseGmeHeader(WELTATLAS_HEAD.copyOf(0x21 + 49 + 4))
        assertNotNull(h)
        assertEquals(45L, h!!.productId)
        assertNull(h.date)
    }

    @Test fun nonDigitDateGivesNullDate() {
        val b = WELTATLAS_HEAD.copyOf()
        b[0x21 + 49] = 'x'.code.toByte()
        assertNull(parseGmeHeader(b)!!.date)
    }

    @Test fun productIdAbove31BitsStaysPositive() {
        val b = WELTATLAS_HEAD.copyOf()
        b[0x17] = 0xFF.toByte()
        assertEquals(0xFF00002DL, parseGmeHeader(b)!!.productId)
    }
}
