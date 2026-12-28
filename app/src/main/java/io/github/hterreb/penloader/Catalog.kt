package io.github.hterreb.penloader

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.URLDecoder
import java.text.Normalizer
import java.util.Locale
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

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

private const val API = "https://service.example.org/@api/deki/pages"
private const val ROOT_ID = "1779"
private const val STALE_MILLIS = 7L * 24 * 60 * 60 * 1000
private val GME_URL = Regex("""https?://[^"'\s<>]+?\.gme""")
private val PREFIX = Regex("""^audiopen\S*\s+Audio\w*\s+""", RegexOption.IGNORE_CASE)
private val FIVE_DIGITS = Regex("""(?<!\d)\d{5}(?!\d)""")

/** [getText], [fetchGme] and [parallelism] are test seams. */
class Catalog(
    private val cacheFile: File,
    private val getText: (String) -> String = ::httpGetText,
    private val fetchGme: (String) -> RemoteGme = ::fetchRemoteGme,
    private val parallelism: Int = 4,
) {
    /** The cached entries, or an empty list when there is no readable cache. */
    fun load(): List<CatalogEntry> = read() ?: emptyList()

    /** True when there is no cache or it is older than 7 days. */
    fun isStale(nowMillis: Long = System.currentTimeMillis()): Boolean =
        read() == null || nowMillis - cacheFile.lastModified() > STALE_MILLIS

    /** Blocks. Crawls the catalog at [address], saves and returns it. On an exception the old cache is untouched. */
    fun refresh(address: String, onProgress: (done: Int, total: Int) -> Unit = { _, _ -> }): List<CatalogEntry> {
        val oldEntries = load()
        val oldFiles = oldEntries.flatMap { it.files }.associateBy { it.url }
        val entries = crawl(oldFiles, onProgress)
        val old = oldEntries.size
        if (entries.isEmpty() || entries.size * 2 < old) throw CatalogStructureException()
        val tmp = File(cacheFile.path + ".tmp")
        tmp.writeText(toJson(entries).toString())
        if (!tmp.renameTo(cacheFile)) {
            cacheFile.delete()
            if (!tmp.renameTo(cacheFile)) throw IOException("Cannot write catalog cache")
        }
        return entries
    }

    private fun read(): List<CatalogEntry>? = try {
        if (!cacheFile.isFile) null else fromJson(JSONArray(cacheFile.readText()))
    } catch (e: Exception) {
        null
    }

    private class Node(val id: String, val title: String, val hasSub: Boolean, val category: String)

    private fun crawl(oldFiles: Map<String, CatalogFile>, onProgress: (Int, Int) -> Unit): List<CatalogEntry> {
        val pool = Executors.newFixedThreadPool(parallelism)
        try {
            // Request failures propagate: invokeAll + Future.get rethrow them as ExecutionException.
            fun <T, R> par(items: List<T>, f: (T) -> R): List<R> =
                pool.invokeAll(items.map { Callable { f(it) } }).map {
                    try {
                        it.get()
                    } catch (e: java.util.concurrent.ExecutionException) {
                        throw (e.cause as? IOException) ?: IOException(e.cause)
                    }
                }

            val leaves = ArrayList<Node>()
            val seen = HashSet<String>().apply { add(ROOT_ID) }
            var level = children(ROOT_ID, null).filter { seen.add(it.id) }
            while (level.isNotEmpty()) {
                leaves += level.filter { !it.hasSub }
                val next = par(level.filter { it.hasSub }) { children(it.id, it.category) }
                level = next.flatten().filter { seen.add(it.id) }
            }
            val done = AtomicInteger()
            onProgress(0, leaves.size)
            val pages = par(leaves) { n ->
                val urls = extractUrls(getText("$API/${n.id}/contents?format=html&dream.out.format=json"))
                onProgress(done.incrementAndGet(), leaves.size)
                n to urls
            }.filter { it.second.isNotEmpty() }
            val unique = pages.flatMap { it.second }.distinct()
            val total = leaves.size + unique.size
            onProgress(done.get(), total)
            val failed = AtomicInteger()
            val headers = unique.zip(par(unique) { url ->
                val r = try { fetchGme(url) } catch (e: Exception) { failed.incrementAndGet(); null }
                onProgress(done.incrementAndGet(), total)
                r
            }).toMap()
            if (failed.get() * 10 > unique.size) {
                throw IOException("Catalog refresh failed: ${failed.get()} of ${unique.size} file header requests failed")
            }
            return pages.map { (n, urls) ->
                CatalogEntry(
                    n.id, cleanTitle(n.title), articleNumbers(n.title), n.category,
                    urls.map { u ->
                        val r = headers[u]
                        val o = oldFiles[u]
                        if (r == null && o != null) o.copy(filename = filenameFromUrl(u))
                        else CatalogFile(u, filenameFromUrl(u), r?.header?.productId, r?.header?.date, r?.size)
                    // One page can link the same file under two URLs. Keep one, or the match is ambiguous.
                    }.distinctBy { if (it.productId == null) it.url else it.copy(url = "") },
                )
            }
        } finally {
            pool.shutdownNow()
        }
    }

    /** The subpages of [id]. [category] is null at the root level, where each page is its own category. */
    private fun children(id: String, category: String?): List<Node> {
        val page = JSONObject(getText("$API/$id/subpages?dream.out.format=json&limit=all")).opt("page.subpage")
        val list = when (page) {
            is JSONObject -> listOf(page)
            is JSONArray -> (0 until page.length()).map { page.getJSONObject(it) }
            else -> emptyList()
        }
        return list.map {
            val title = it.getString("title")
            Node(it.getString("@id"), title, it.optString("@subpages") == "true", category ?: title)
        }
    }
}

internal fun cleanTitle(raw: String): String =
    raw.replace('\u00a0', ' ').replace(Regex("\\s+"), " ").trim().replace(PREFIX, "")

internal fun articleNumbers(title: String): List<String> = FIVE_DIGITS.findAll(title).map { it.value }.distinct().toList()

/** All .gme URLs of a contents response (raw JSON text), unescaped, Safe Links unwrapped, without duplicates. */
internal fun extractUrls(json: String): List<String> {
    val text = Regex("""\\u([0-9a-fA-F]{4})""").replace(json.replace("\\/", "/")) { it.groupValues[1].toInt(16).toChar().toString() }
    return GME_URL.findAll(text).map { unwrapSafeLink(unescapeHtml(it.value)) }.distinct().toList()
}

private val NAMED = mapOf(
    "szlig" to "\u00df", "auml" to "\u00e4", "ouml" to "\u00f6", "uuml" to "\u00fc",
    "Auml" to "\u00c4", "Ouml" to "\u00d6", "Uuml" to "\u00dc", "nbsp" to "\u00a0",
)

private fun unescapeHtml(s: String): String =
    Regex("&(#\\d+|#x[0-9a-fA-F]+|[a-zA-Z]+);").replace(s) {
        val v = it.groupValues[1]
        when {
            v == "amp" -> "&"
            v == "quot" -> "\""
            v == "apos" -> "'"
            v == "lt" -> "<"
            v == "gt" -> ">"
            v.startsWith("#x") -> v.substring(2).toInt(16).toChar().toString()
            v.startsWith("#") -> v.substring(1).toInt().toChar().toString()
            else -> NAMED[v] ?: it.value
        }
    }

internal fun unwrapSafeLink(url: String): String {
    val host = url.substringAfter("://").substringBefore('/').substringBefore('?').lowercase(Locale.ROOT)
    if (!host.endsWith("safelinks.protection.outlook.com")) return url
    val wrapped = url.substringAfter('?', "").split('&').firstOrNull { it.startsWith("url=") } ?: return url
    return URLDecoder.decode(wrapped.substring(4), "UTF-8")
}

/** URL basename, percent-decoded as UTF-8 (a literal + stays +), NFC. */
internal fun filenameFromUrl(url: String): String {
    val base = url.substringBefore('#').substringBefore('?').substringAfterLast('/')
    val decoded = try { URLDecoder.decode(base.replace("+", "%2B"), "UTF-8") } catch (e: IllegalArgumentException) { base }
    return Normalizer.normalize(decoded, Normalizer.Form.NFC)
}

private fun toJson(entries: List<CatalogEntry>) = JSONArray().apply {
    for (e in entries) put(JSONObject().apply {
        put("pageId", e.pageId).put("title", e.title).put("category", e.category)
        put("articleNumbers", JSONArray(e.articleNumbers))
        put("files", JSONArray().apply {
            for (f in e.files) put(JSONObject().apply {
                put("url", f.url).put("filename", f.filename)
                put("productId", f.productId ?: JSONObject.NULL)
                put("date", f.date ?: JSONObject.NULL)
                put("size", f.size ?: JSONObject.NULL)
            })
        })
    })
}

private fun fromJson(a: JSONArray) = (0 until a.length()).map { i ->
    val e = a.getJSONObject(i)
    val nums = e.getJSONArray("articleNumbers")
    val files = e.getJSONArray("files")
    CatalogEntry(
        e.getString("pageId"), e.getString("title"), (0 until nums.length()).map { nums.getString(it) },
        e.getString("category"),
        (0 until files.length()).map {
            val f = files.getJSONObject(it)
            CatalogFile(
                f.getString("url"), f.getString("filename"),
                if (f.isNull("productId")) null else f.getLong("productId"),
                if (f.isNull("date")) null else f.getString("date"),
                if (f.isNull("size")) null else f.getLong("size"),
            )
        },
    )
}

/** Search by title or article number. Ignores case and folds German characters (SPEC section 5.2). */
fun searchCatalog(entries: List<CatalogEntry>, query: String): List<CatalogEntry> {
    val words = fold(query).split(Regex("\\s+")).filter { it.isNotEmpty() }
    if (words.isEmpty()) return entries
    return entries.filter { e ->
        val hay = fold(e.title + " " + e.articleNumbers.joinToString(" "))
        words.all { hay.contains(it) }
    }
}

private fun fold(s: String): String =
    Normalizer.normalize(s, Normalizer.Form.NFC).lowercase(Locale.ROOT)
        .replace("\u00e4", "ae").replace("\u00f6", "oe").replace("\u00fc", "ue").replace("\u00df", "ss")

/** The comparison key for file names: NFC and lower case. */
fun filenameKey(name: String): String = Normalizer.normalize(name, Normalizer.Form.NFC).lowercase(Locale.ROOT)
