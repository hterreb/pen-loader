package io.github.hterreb.penloader

/** The first bytes of a .gme file that hold everything the app needs (SPEC section 2). */
const val GME_HEADER_BYTES = 128

/** [date] is `YYYYMMDD`, or null when the header has no readable date. */
data class GmeHeader(val productId: Long, val date: String?)

private const val MAGIC = "CHOMPTECH"
private const val LEN_OFFSET = 0x20

/** Returns null when [bytes] is too short or does not have the CHOMPTECH magic. */
fun parseGmeHeader(bytes: ByteArray): GmeHeader? {
    if (bytes.size < LEN_OFFSET + 1) return null
    val len = bytes[LEN_OFFSET].toInt() and 0xFF
    val strStart = LEN_OFFSET + 1
    val strEnd = strStart + len
    if (len < MAGIC.length || strEnd > bytes.size) return null
    if (String(bytes, strStart, MAGIC.length, Charsets.US_ASCII) != MAGIC) return null
    var id = 0L
    for (i in 3 downTo 0) id = (id shl 8) or (bytes[0x14 + i].toLong() and 0xFF)
    val date = if (strEnd + 8 <= bytes.size) {
        String(bytes, strEnd, 8, Charsets.US_ASCII).takeIf { d -> d.all { it in '0'..'9' } }
    } else null
    return GmeHeader(id, date)
}
