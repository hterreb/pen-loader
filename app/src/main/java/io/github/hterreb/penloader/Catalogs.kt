package io.github.hterreb.penloader

import java.io.IOException
import java.net.URL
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

/** The list of catalog addresses, one per line. It is not in the app or in this repository. */
const val CATALOG_LIST_URL = "https://pen.chaser.page/catalogs.txt"

/** The usable addresses in [text]. Blank lines and lines that start with # are ignored. */
fun catalogAddresses(text: String): List<String> =
    text.lines().filter { !it.trim().startsWith("#") }.mapNotNull(::normalizeAddress).distinct()

/** A catalog of the list: [label] is the title of its page, read live, or the host name when the page does not load. */
data class ListedCatalog(val address: String, val label: String)

/** Blocks. Loads the list and then the title of each page in it. */
fun loadCatalogList(getText: (String) -> String = ::httpGetText): List<ListedCatalog> =
    catalogAddresses(getText(CATALOG_LIST_URL)).map { a ->
        val title = try { pageTitle(getText(a)) } catch (e: IOException) { null }
        ListedCatalog(a, title ?: URL(a).host)
    }
