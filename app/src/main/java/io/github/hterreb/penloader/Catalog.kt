package io.github.hterreb.penloader

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.MalformedURLException
import java.net.URL
import java.net.URLDecoder
import java.text.Normalizer
import java.util.Locale

/** [filename] is the URL basename, URL-decoded and NFC. [productId] is null when there is no .gme header. */
data class CatalogFile(val url: String, val filename: String, val productId: Long?, val date: String?, val size: Long?)

/**
 * [pageId] is the address of the sub-page, or the file address for a file that the catalog page links directly.
 * [title] has no "<one word> Audio<letters> " prefix. [resolved] is false until the sub-page was read. A resolved entry
 * without files is empty and is not shown.
 */
data class CatalogEntry(
    val pageId: String,
    val title: String,
    val articleNumbers: List<String>,
    val category: String,
    val files: List<CatalogFile>,
    val resolved: Boolean = true,
)

/** The crawl result is too small, so the old cache stays (SPEC section 6). */
class CatalogStructureException : IOException("Catalog structure changed, refresh failed")

private const val STALE_MILLIS = 7L * 24 * 60 * 60 * 1000

/**
 * The background fill writes the cache after this many resolved pages. One write of the whole file (about 100 KB)
 * for every page would be many needless writes. A killed app loses at most this many pages and reads them again.
 */
private const val SAVE_EVERY = 10
private val PREFIX = Regex("""^\S+\s+Audio\p{L}*\s+""", RegexOption.IGNORE_CASE)
private val FIVE_DIGITS = Regex("""(?<!\d)\d{5}(?!\d)""")
private val ANCHOR = Regex("""<a\s[^>]*?href\s*=\s*(?:"([^"]*)"|'([^']*)')[^>]*>(.*?)</a>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
private val BASE = Regex("""<base\s[^>]*?href\s*=\s*(?:"([^"]*)"|'([^']*)')""", RegexOption.IGNORE_CASE)
private val TITLE = Regex("""<title[^>]*>(.*?)</title>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
private val PAGE_NUMBER = Regex("""(?<=[?&]page=)\d+""")
private const val MAX_LIST_PAGES = 50
private val BUTTON_TEXT = Regex("""\s*\bJetzt (?:downloaden|herunterladen)\b.*$""", RegexOption.IGNORE_CASE)
private val GENERIC_TEXT = setOf("download", "hier", "here", "herunterladen", "link", "click here", "hier klicken", "st\u00e1hnout")

/** [getText], [fetchGme] and [fetchZip] are test seams. */
class Catalog(
    private val cacheFile: File,
    private val getText: (String) -> String = ::httpGetText,
    private val fetchGme: (String) -> RemoteGme = ::fetchRemoteGme,
    private val listPageGapMs: Long = 1000,
    private val fetchZip: (String) -> List<CatalogFile> = ::fetchZipFiles,
) {
    private class Cache(val address: String, val entries: List<CatalogEntry>)

    private val lock = Any()
    private var mem: Cache? = null // the newest state. The file can be up to SAVE_EVERY pages behind.
    private var unsaved = 0

    private fun state(): Cache? = synchronized(lock) { mem ?: read().also { mem = it } }

    /** The cached entries, or an empty list when there is no readable cache. They belong to [address]. */
    fun load(): List<CatalogEntry> = state()?.entries ?: emptyList()

    /** The address of the cached catalog, or null when there is no readable cache. */
    val address: String? get() = state()?.address

    /** True when there is no cache or it is older than 7 days. */
    fun isStale(nowMillis: Long = System.currentTimeMillis()): Boolean =
        state() == null || nowMillis - cacheFile.lastModified() > STALE_MILLIS

    /** The entries whose sub-page was not read yet. */
    fun unresolved(): List<CatalogEntry> = load().filter { !it.resolved }

    /**
     * Blocks. Reads the HTML page at [address] and its other list pages. Sub-pages and direct file links become entries.
     * Entries that are still there keep their known files. On an exception the old cache and its address are
     * untouched. Entries of another address do not count as old.
     */
    fun refresh(address: String): List<CatalogEntry> {
        val old = state()?.takeIf { it.address == address }?.entries ?: emptyList()
        val known = old.associateBy { it.pageId }
        val entries = crawl(address).map { e -> known[e.pageId]?.let { e.copy(files = it.files, resolved = it.resolved) } ?: e }
        if (entries.size * 2 < old.size) throw CatalogStructureException()
        synchronized(lock) { write(Cache(address, entries)) }
        return entries
    }

    /**
     * Blocks. Reads the sub-page of [entry] (one request) or the file list of its ZIP archive, reads size and header of each file, and stores the result.
     * An entry without files is stored as empty, also when its link is dead or is not a web page: a later try would
     * give the same answer. Any other failure throws and leaves the entry unresolved.
     * [flush] false is for the background fill: the file is written only every [SAVE_EVERY] pages.
     */
    fun resolve(entry: CatalogEntry, flush: Boolean = true): CatalogEntry {
        val zip = isZip(filenameFromUrl(entry.pageId))
        val urls = if (zip) emptyList() else if (isPenFile(filenameFromUrl(entry.pageId))) listOf(entry.pageId)
        else anchors(entry.pageId, pageText(entry.pageId)).map { it.first }.filter { isPenFile(filenameFromUrl(it)) }.distinct()
        val files = if (zip) zipFiles(entry.pageId) else urls.mapNotNull { u ->
            try {
                fetchGme(u).let { CatalogFile(u, filenameFromUrl(u), it.header?.productId, it.header?.date, it.size) }
            } catch (e: HttpStatusException) {
                if (e.code == 404) null else throw e // a dead link is dropped, another failure is tried again later
            }
        // One page can link the same file under two URLs. Keep one, or the match is ambiguous.
        }.distinctBy { if (it.productId == null) it.url else it.copy(url = "") }
        val done = entry.copy(files = files, resolved = true)
        synchronized(lock) {
            val c = state()
            if (c != null && c.entries.any { it.pageId == entry.pageId }) {
                val next = Cache(c.address, c.entries.map { if (it.pageId == entry.pageId) done else it })
                if (flush || unsaved + 1 >= SAVE_EVERY) write(next) else { mem = next; unsaved++ }
            }
        }
        return done
    }

    private fun zipFiles(url: String): List<CatalogFile> = try {
        fetchZip(url)
    } catch (e: HttpStatusException) {
        if (e.code == 404) emptyList() else throw e
    }

    private fun pageText(url: String): String = try {
        getText(url)
    } catch (e: NotAPageException) {
        ""
    } catch (e: HttpStatusException) {
        if (e.code == 404) "" else throw e
    }

    /** Writes the newest state to the file when it is behind. */
    fun flush() = synchronized(lock) { if (unsaved > 0) mem?.let(::write) }

    // Atomic: a temp file and a rename, so that a kill never leaves half a cache.
    private fun write(c: Cache) {
        val tmp = File(cacheFile.path + ".tmp")
        tmp.writeText(JSONObject().put("address", c.address).put("entries", toJson(c.entries)).toString())
        if (!tmp.renameTo(cacheFile)) {
            cacheFile.delete()
            if (!tmp.renameTo(cacheFile)) throw IOException("Cannot write catalog cache")
        }
        mem = c
        unsaved = 0
    }

    private fun read(): Cache? = try {
        // The old format was a bare JSON array. JSONObject() throws on it, so it counts as no cache.
        if (!cacheFile.isFile) null else JSONObject(cacheFile.readText()).let { Cache(it.getString("address"), fromJson(it.getJSONArray("entries"))) }
    } catch (e: Exception) {
        null
    }

    private fun crawl(address: String): List<CatalogEntry> {
        val html = getText(address)
        val self = URL(address)
        val category = pageTitle(html) ?: self.host
        val first = anchors(address, html)
        val links = first + otherPages(self, first.map { it.first }).flatMap { Thread.sleep(listPageGapMs); anchors(it, getText(it)) }
        val direct = links.filter { isPenFile(filenameFromUrl(it.first)) || isZip(filenameFromUrl(it.first)) }.groupBy({ it.first }, { it.second.replace(BUTTON_TEXT, "") }).map { (u, texts) ->
            val text = texts.firstOrNull { it.lowercase(Locale.ROOT) !in GENERIC_TEXT && it.isNotEmpty() }
            val title = text ?: filenameFromUrl(u).substringBeforeLast('.').replace('_', ' ').let(::tidy)
            // The files in a ZIP archive are known when the entry is resolved.
            val files = if (isZip(filenameFromUrl(u))) emptyList() else listOf(CatalogFile(u, filenameFromUrl(u), null, null, null))
            CatalogEntry(u, title, emptyList(), category, files, resolved = false)
        }
        val subs = subPages(self, links.filter { !isPenFile(filenameFromUrl(it.first)) && !isZip(filenameFromUrl(it.first)) }, category)
        if (direct.isEmpty() && subs.isEmpty()) throw IOException("No audio files found at this address")
        return direct + subs
    }
}

/**
 * The links of [html] as (absolute https address without fragment, cleaned text). Uses the base element.
 * Safe Links are unwrapped. Links that are not http or https are dropped.
 */
private fun anchors(address: String, html: String): List<Pair<String, String>> {
    val self = URL(address)
    val base = BASE.find(html)?.let { m ->
        try { URL(self, unescapeHtml((m.groups[1] ?: m.groups[2])!!.value.trim())) } catch (e: MalformedURLException) { null }
    } ?: self
    val out = ArrayList<Pair<String, String>>()
    for (m in ANCHOR.findAll(html)) {
        val href = unescapeHtml((m.groups[1] ?: m.groups[2])!!.value.trim())
        val url = try { URL(base, href) } catch (e: MalformedURLException) { continue }
        if (url.protocol != "http" && url.protocol != "https") continue
        out += https(unwrapSafeLink(url.toString())).substringBefore('#') to tidy(plainText(m.groupValues[3]))
    }
    return out
}

/**
 * The other pages of a list that is split into pages: the links in [links] to the same path with "page=<number>" in the
 * query. A list often links only the next and the last pages, so all numbers up to the highest one count.
 */
private fun otherPages(self: URL, links: List<String>): List<String> {
    val paged = links.filter { u ->
        val url = try { URL(u) } catch (e: MalformedURLException) { return@filter false }
        url.host.equals(self.host, ignoreCase = true) && url.path == self.path && PAGE_NUMBER.containsMatchIn(u)
    }
    fun number(u: String) = PAGE_NUMBER.find(u)!!.value.toIntOrNull() ?: 0
    val last = paged.maxByOrNull(::number) ?: return emptyList()
    return (2..minOf(number(last), MAX_LIST_PAGES)).map { PAGE_NUMBER.replace(last, it.toString()) }
}

/**
 * Sub-pages: links on the host of [self] with a path below the path of [self], and no other such link below them.
 * The category is the title of the nearest parent link, else [pageTitle].
 * ponytail: a page whose sub-pages are not below its own path gives no entries. The depth is not limited.
 */
private fun subPages(self: URL, links: List<Pair<String, String>>, pageTitle: String): List<CatalogEntry> {
    val root = self.path.trimEnd('/')
    val text = LinkedHashMap<String, String>() // address -> first non-empty text: a page links most sub-pages twice
    for ((u, t) in links) {
        val url = try { URL(u) } catch (e: MalformedURLException) { continue }
        if (!url.host.equals(self.host, ignoreCase = true) || !url.path.startsWith("$root/") || url.path.length <= root.length + 1) continue
        if (text[u].isNullOrEmpty()) text[u] = t
    }
    val path = text.keys.associateWith { URL(it).path.trimEnd('/') }
    return text.filter { (u, _) -> path.values.none { it != path[u] && it.startsWith(path[u] + "/") } }.map { (u, t) ->
        val parent = path.filter { (pu, p) -> pu != u && path[u]!!.startsWith("$p/") }.maxByOrNull { it.value.length }
        val name = t.ifEmpty { filenameFromUrl(u).substringBeforeLast('.').replace('_', ' ') }
        val cat = parent?.let { cleanTitle(text[it.key]!!) }?.takeIf { it.isNotEmpty() } ?: pageTitle
        CatalogEntry(u, cleanTitle(name), articleNumbers(name), cat, emptyList(), resolved = false)
    }
}

/** The text of the title element, or null when there is none. */
internal fun pageTitle(html: String): String? = TITLE.find(html)?.let { tidy(plainText(it.groupValues[1])) }?.takeIf { it.isNotEmpty() }

private fun plainText(html: String) = unescapeHtml(html.replace(Regex("<[^>]*>"), " "))

private fun tidy(s: String) = s.replace('\u00a0', ' ').replace(Regex("\\s+"), " ").trim()

private fun https(url: String) = if (url.startsWith("http://", ignoreCase = true)) "https://" + url.substring(7) else url

/** Drops the "<word> Audio... " prefix and each word with a trademark sign: the title needs only the book. */
internal fun cleanTitle(raw: String): String = tidy(tidy(raw).replace(PREFIX, "").replace(Regex("""\S+[®™]"""), ""))

internal fun articleNumbers(title: String): List<String> = FIVE_DIGITS.findAll(title).map { it.value }.distinct().toList()

private val NAMED = mapOf(
    "szlig" to "\u00df", "auml" to "\u00e4", "ouml" to "\u00f6", "uuml" to "\u00fc",
    "Auml" to "\u00c4", "Ouml" to "\u00d6", "Uuml" to "\u00dc", "nbsp" to "\u00a0",
    "reg" to "\u00ae", "trade" to "\u2122", "ndash" to "\u2013", "mdash" to "\u2014",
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
            v.startsWith("#") -> (if (v[1] == 'x') v.substring(2).toIntOrNull(16) else v.substring(1).toIntOrNull())
                ?.takeIf(Character::isValidCodePoint)?.let { cp -> String(Character.toChars(cp)) } ?: it.value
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
        put("pageId", e.pageId).put("title", e.title).put("category", e.category).put("resolved", e.resolved)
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
        e.optBoolean("resolved", true),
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
