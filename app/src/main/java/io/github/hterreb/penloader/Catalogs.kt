package io.github.hterreb.penloader

import java.io.IOException
import java.net.URL
import java.util.Locale
import java.util.stream.Collectors

/** File types that the app lists, copies and deletes. It never changes other files on the pen. */
val PEN_EXTENSIONS = setOf("gme", "kii", "ouf", "mp3", "wav", "ogg", "bnl", "ap4")

fun isPenFile(name: String): Boolean =
    !name.startsWith(".") && name.substringAfterLast('.', "").lowercase(Locale.ROOT) in PEN_EXTENSIONS

fun isZip(name: String): Boolean = name.endsWith(".zip", ignoreCase = true)

/** Some pens read a file type only from a folder of its own. The app uses this folder when it is on the pen, else the root. */
val PEN_FOLDERS = mapOf("kii" to "book", "ap4" to "AP4")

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

/**
 * The list of catalogs, one per line: the address, then "unsupported" when the app cannot read this catalog yet.
 * It is not in the app or in this repository.
 */
const val CATALOG_LIST_URL = "https://pen.chaser.page/catalogs.txt"

/** A catalog of the list: [label] is the title of its page, read live, or the host name when the page does not load. */
data class ListedCatalog(val address: String, val label: String, val supported: Boolean = true)

/** Blocks. Loads the list and then, at the same time, the title of each page in it. Lines without a usable address are ignored. */
fun loadCatalogList(getText: (String) -> String = ::httpGetText): List<ListedCatalog> =
    getText(CATALOG_LIST_URL).lines().mapNotNull { line ->
        val words = line.trim().split(Regex("\\s+"))
        normalizeAddress(words[0])?.let { ListedCatalog(it, URL(it).host, words.getOrNull(1) != "unsupported") }
    }.distinctBy { it.address }.parallelStream().map { c ->
        val title = try { pageTitle(getText(c.address)) } catch (e: IOException) { null }
        if (title == null) c else c.copy(label = title)
    }.collect(Collectors.toList())
