package io.github.hterreb.penloader

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.MalformedURLException
import java.net.URL
import java.net.URLDecoder
import java.net.URLEncoder
import java.text.Normalizer
import java.util.Locale
import java.util.concurrent.Callable
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/** [filename] is the URL basename, URL-decoded and NFC. [productId] is null when there is no .gme header. */
data class CatalogFile(val url: String, val filename: String, val productId: Long?, val date: String?, val size: Long?)

/** [title] has no "<one word> Audio<letters> " prefix. */
data class CatalogEntry(
    val pageId: String,
    val title: String,
    val articleNumbers: List<String>,
    val category: String,
    val files: List<CatalogFile>,
)

/** The crawl result is empty or too small, so the old cache stays (SPEC section 6). */
class CatalogStructureException : IOException("Catalog structure changed, refresh failed")

private const val STALE_MILLIS = 7L * 24 * 60 * 60 * 1000
private val FILE_URL = Regex("""https?://[^"'\s<>]+?\.(?:${PEN_EXTENSIONS.joinToString("|")})(?![A-Za-z0-9])""", RegexOption.IGNORE_CASE)
private val PREFIX = Regex("""^\S+\s+Audio\p{L}*\s+""", RegexOption.IGNORE_CASE)
private val FIVE_DIGITS = Regex("""(?<!\d)\d{5}(?!\d)""")
private val ANCHOR = Regex("""<a\s[^>]*?href\s*=\s*(?:"([^"]*)"|'([^']*)')[^>]*>(.*?)</a>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
private val BASE = Regex("""<base\s[^>]*?href\s*=\s*(?:"([^"]*)"|'([^']*)')""", RegexOption.IGNORE_CASE)
private val TITLE = Regex("""<title[^>]*>(.*?)</title>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
private val GENERIC_TEXT = setOf("download", "hier", "here", "herunterladen", "link", "click here", "hier klicken")

/** [getText], [fetchGme] and [parallelism] are test seams. */
class Catalog(
    private val cacheFile: File,
    private val getText: (String) -> String = ::httpGetText,
    private val fetchGme: (String) -> RemoteGme = ::fetchRemoteGme,
    private val parallelism: Int = 4,
) {
    private class Cache(val address: String, val entries: List<CatalogEntry>)

    /** The cached entries, or an empty list when there is no readable cache. They belong to [address]. */
    fun load(): List<CatalogEntry> = read()?.entries ?: emptyList()

    /** The address of the cached catalog, or null when there is no readable cache. */
    val address: String? get() = read()?.address

    /** True when there is no cache or it is older than 7 days. */
    fun isStale(nowMillis: Long = System.currentTimeMillis()): Boolean =
        read() == null || nowMillis - cacheFile.lastModified() > STALE_MILLIS

    /**
     * Blocks. Reads the catalog at [address] (a MindTouch portal page or a plain web page), saves and returns it.
     * On an exception the old cache and its address are untouched. Entries of another address do not count as old.
     */
    fun refresh(address: String, onProgress: (done: Int, total: Int) -> Unit = { _, _ -> }): List<CatalogEntry> {
        val cache = read()
        val oldEntries = if (cache != null && cache.address == address) cache.entries else emptyList()
        val oldFiles = oldEntries.flatMap { it.files }.associateBy { it.url }
        val entries = crawl(address, oldFiles, onProgress)
        if (entries.isEmpty() || entries.size * 2 < oldEntries.size) throw CatalogStructureException()
        val tmp = File(cacheFile.path + ".tmp")
        tmp.writeText(JSONObject().put("address", address).put("entries", toJson(entries)).toString())
        if (!tmp.renameTo(cacheFile)) {
            cacheFile.delete()
            if (!tmp.renameTo(cacheFile)) throw IOException("Cannot write catalog cache")
        }
        return entries
    }

    private fun read(): Cache? = try {
        // The old format was a bare JSON array. JSONObject() throws on it, so it counts as no cache.
        if (!cacheFile.isFile) null else JSONObject(cacheFile.readText()).let { Cache(it.getString("address"), fromJson(it.getJSONArray("entries"))) }
    } catch (e: Exception) {
        null
    }

    private class Node(val id: String, val title: String, val hasSub: Boolean, val category: String)

    // Request failures propagate: invokeAll + Future.get rethrow them as ExecutionException.
    private fun <T, R> ExecutorService.par(items: List<T>, f: (T) -> R): List<R> =
        invokeAll(items.map { Callable { f(it) } }).map {
            try {
                it.get()
            } catch (e: java.util.concurrent.ExecutionException) {
                throw (e.cause as? IOException) ?: IOException(e.cause)
            }
        }

    private fun crawl(address: String, oldFiles: Map<String, CatalogFile>, onProgress: (Int, Int) -> Unit): List<CatalogEntry> {
        val pool = Executors.newFixedThreadPool(parallelism)
        try {
            val done = AtomicInteger()
            val portal = portalRoot(address)
            val pages: List<Pair<Node, List<String>>>
            val fetches: Int
            if (portal != null) {
                val (api, rootId) = portal
                val leaves = ArrayList<Node>()
                val seen = HashSet<String>().apply { add(rootId) }
                var level = children(api, rootId, null).filter { seen.add(it.id) }
                while (level.isNotEmpty()) {
                    leaves += level.filter { !it.hasSub }
                    val next = pool.par(level.filter { it.hasSub }) { children(api, it.id, it.category) }
                    level = next.flatten().filter { seen.add(it.id) }
                }
                onProgress(0, leaves.size)
                pages = pool.par(leaves) { n ->
                    val urls = extractUrls(getText("$api/${n.id}/contents?format=html&dream.out.format=json"))
                    onProgress(done.incrementAndGet(), leaves.size)
                    n to urls
                }.filter { it.second.isNotEmpty() }
                fetches = leaves.size
            } else {
                pages = plainPage(address)
                if (pages.isEmpty()) throw IOException("No audio files found at this address")
                fetches = done.incrementAndGet()
            }
            val unique = pages.flatMap { it.second }.distinct()
            val total = fetches + unique.size
            onProgress(done.get(), total)
            val failed = AtomicInteger()
            val headers = unique.zip(pool.par(unique) { url ->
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

    /**
     * The API base and the root page id when [address] is a MindTouch portal page, else null.
     * Only a clear "not a portal" answer (HTTP 4xx, not JSON, no id) gives null. Network failures propagate.
     */
    private fun portalRoot(address: String): Pair<String, String>? {
        val url = URL(address)
        val api = "https://${url.authority}/@api/deki/pages"
        Regex("/@api/deki/pages/(\\d+)").find(url.path)?.let { return api to it.groupValues[1] }
        val path = try { URLDecoder.decode(url.path.replace("+", "%2B"), "UTF-8") } catch (e: IllegalArgumentException) { url.path }
        // The portal wants the path encoded twice, so that the slashes stay inside one URL segment.
        val once = URLEncoder.encode(path.trim('/'), "UTF-8").replace("+", "%20")
        val text = try {
            getText("$api/=${URLEncoder.encode(once, "UTF-8")}?dream.out.format=json")
        } catch (e: HttpStatusException) {
            if (e.code in 400..499 && e.code != 408 && e.code != 429) return null else throw e
        }
        val id = try { JSONObject(text).optString("@id") } catch (e: JSONException) { return null }
        return if (id.isEmpty()) null else api to id
    }

    /**
     * The files that [address] links directly, one entry per file. Category is the page title.
     * ponytail: only this one page. Linked pages are not crawled.
     */
    private fun plainPage(address: String): List<Pair<Node, List<String>>> {
        val html = getText(address)
        val self = URL(address)
        val base = BASE.find(html)?.let { m ->
            try { URL(self, unescapeHtml((m.groups[1] ?: m.groups[2])!!.value.trim())) } catch (e: MalformedURLException) { null }
        } ?: self
        val category = TITLE.find(html)?.let { tidy(plainText(it.groupValues[1])) }?.takeIf { it.isNotEmpty() } ?: self.host
        val links = ArrayList<Pair<String, String>>()
        for (m in ANCHOR.findAll(html)) {
            val href = unescapeHtml((m.groups[1] ?: m.groups[2])!!.value.trim())
            val url = try { URL(base, href) } catch (e: MalformedURLException) { continue }
            if (url.protocol != "http" && url.protocol != "https") continue
            val u = https(unwrapSafeLink(url.toString()))
            if (isPenFile(filenameFromUrl(u))) links += u to tidy(plainText(m.groupValues[3]))
        }
        return links.groupBy({ it.first }, { it.second }).map { (u, texts) ->
            val text = texts.firstOrNull { it.lowercase(Locale.ROOT) !in GENERIC_TEXT && it.isNotEmpty() }
            val title = text ?: filenameFromUrl(u).substringBeforeLast('.').replace('_', ' ').let(::tidy)
            Node(u, title, false, category) to listOf(u)
        }
    }

    /** The subpages of [id]. [category] is null at the root level, where each page is its own category. */
    private fun children(api: String, id: String, category: String?): List<Node> {
        val page = JSONObject(getText("$api/$id/subpages?dream.out.format=json&limit=all")).opt("page.subpage")
        val list = when (page) {
            is JSONObject -> listOf(page)
            is JSONArray -> (0 until page.length()).map { page.getJSONObject(it) }
            else -> emptyList()
        }
        return list.map {
            val title = it.getString("title")
            Node(it.getString("@id"), title, it.optString("@subpages") == "true", category ?: cleanTitle(title))
        }
    }
}

private fun plainText(html: String) = unescapeHtml(html.replace(Regex("<[^>]*>"), " "))

private fun tidy(s: String) = s.replace('\u00a0', ' ').replace(Regex("\\s+"), " ").trim()

private fun https(url: String) = if (url.startsWith("http://", ignoreCase = true)) "https://" + url.substring(7) else url

/** Drops the "<word> Audio... " prefix and each word with a trademark sign: the title needs only the book. */
internal fun cleanTitle(raw: String): String = tidy(tidy(raw).replace(PREFIX, "").replace(Regex("""\S+[®™]"""), ""))

internal fun articleNumbers(title: String): List<String> = FIVE_DIGITS.findAll(title).map { it.value }.distinct().toList()

/** All pen file URLs of a contents response (raw JSON text), unescaped, Safe Links unwrapped, https, without duplicates. */
internal fun extractUrls(json: String): List<String> {
    val text = Regex("""\\u([0-9a-fA-F]{4})""").replace(json.replace("\\/", "/")) { it.groupValues[1].toInt(16).toChar().toString() }
    return FILE_URL.findAll(text).map { https(unwrapSafeLink(unescapeHtml(it.value))) }.distinct().toList()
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

/** URL basename, percent-decoded as UTF-8 (a literal + stays +), NFC. It never holds a slash, also not from %2F: it becomes a file name. */
internal fun filenameFromUrl(url: String): String {
    val base = url.substringBefore('#').substringBefore('?').substringAfterLast('/')
    val decoded = try { URLDecoder.decode(base.replace("+", "%2B"), "UTF-8") } catch (e: IllegalArgumentException) { base }
    return Normalizer.normalize(decoded.substringAfterLast('/'), Normalizer.Form.NFC)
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
