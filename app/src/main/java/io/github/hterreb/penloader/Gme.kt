package io.github.hterreb.penloader

/** The first bytes of a .gme file that hold everything the app needs (SPEC section 2). */
const val GME_HEADER_BYTES = 128

/** [date] is `YYYYMMDD`, or null when the header has no readable date. */
data class GmeHeader(val productId: Long, val date: String?)

/** Returns null when [bytes] is too short or does not have the CHOMPTECH magic. */
fun parseGmeHeader(bytes: ByteArray): GmeHeader? = TODO("T1")
