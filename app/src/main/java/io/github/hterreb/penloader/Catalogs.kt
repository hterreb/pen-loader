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
fun normalizeAddress(input: String): String? = TODO("T11")
