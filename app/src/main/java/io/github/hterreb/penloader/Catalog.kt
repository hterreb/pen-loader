package io.github.hterreb.penloader

import java.io.File
import java.io.IOException

/** [filename] is the URL basename, URL-decoded and NFC. [productId] is null when the header cannot be read. */
data class CatalogFile(val url: String, val filename: String, val productId: Long?, val date: String?, val size: Long?)

/** [title] has no "audiopen® Audiodatei " prefix. */
data class CatalogEntry(
    val pageId: String,
    val title: String,
    val articleNumbers: List<String>,
    val category: String,
    val files: List<CatalogFile>,
)

/** The crawl result is empty or too small, so the old cache stays (SPEC section 6). */
class CatalogStructureException : IOException("Catalog structure changed, refresh failed")

class Catalog(private val cacheFile: File) {
    /** The cached entries, or an empty list when there is no readable cache. */
    fun load(): List<CatalogEntry> = TODO("T2")

    /** True when there is no cache or it is older than 7 days. */
    fun isStale(nowMillis: Long = System.currentTimeMillis()): Boolean = TODO("T2")

    /** Blocks. Crawls, saves and returns the catalog. On an exception the old cache is untouched. */
    fun refresh(onProgress: (done: Int, total: Int) -> Unit = { _, _ -> }): List<CatalogEntry> = TODO("T2")
}

/** Search by title or article number. Ignores case and folds German characters (SPEC section 5.2). */
fun searchCatalog(entries: List<CatalogEntry>, query: String): List<CatalogEntry> = TODO("T2")

/** The comparison key for file names: NFC and lower case. */
fun filenameKey(name: String): String = TODO("T2")
