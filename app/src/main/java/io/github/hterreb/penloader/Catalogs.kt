package io.github.hterreb.penloader

import java.util.Locale

/** A catalog that the user can choose. [address] is the web page that lists the audio files. */
data class CatalogSource(val name: String, val note: String, val address: String)

/** The only place in the project that names publishers. The first entry is shown first. */
val KNOWN_CATALOGS: List<CatalogSource> = emptyList()

/** File types that the app lists, copies and deletes. It never changes other files on the pen. */
val PEN_EXTENSIONS = setOf("gme", "kii", "ouf", "mp3", "wav", "ogg", "bnl", "ap4")

fun isPenFile(name: String): Boolean =
    !name.startsWith(".") && name.substringAfterLast('.', "").lowercase(Locale.ROOT) in PEN_EXTENSIONS

/** The https address for user input such as "example.org/audio", or null when it is not a usable address. */
fun normalizeAddress(input: String): String? {
    val s = input.trim()
    val rest = when {
        s.startsWith("http://", ignoreCase = true) -> s.substring(7)
        s.startsWith("https://", ignoreCase = true) -> s.substring(8)
        // "example.org:8080" has a colon, but no scheme.
        Regex("^[A-Za-z][A-Za-z0-9+.-]*:(?!\\d)").containsMatchIn(s) -> return null
        else -> s
    }
    if (rest.any { it.isWhitespace() }) return null
    val host = rest.substringBefore('/').substringBefore('?').substringBefore('#').substringBefore(':')
    if (!Regex("[\\p{L}\\p{N}-]+(\\.[\\p{L}\\p{N}-]+)+").matches(host)) return null
    return "https://$rest"
}
