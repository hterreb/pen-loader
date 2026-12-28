package io.github.hterreb.penloader

import java.util.Locale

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
