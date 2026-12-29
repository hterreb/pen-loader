package io.github.hterreb.penloader

import java.net.MalformedURLException
import java.net.URL
import java.net.URLDecoder
import java.net.URLEncoder

private const val SEARCH_HOST = "duckduckgo.com"

/**
 * The query when the user typed no text. It is German for every phone language: an English query finds sound effects
 * of ballpoint pens. ponytail: the search engine decides the order of the results. If the order changes, change this.
 */
private const val DEFAULT_SEARCH = "H\u00f6rstift Serviceportal Audiodateien Download gme"

/** The address of the result page of the search engine for [text], or for the default query when [text] is blank. */
fun searchUrl(text: String) = "https://$SEARCH_HOST/?q=" + URLEncoder.encode(text.trim().ifEmpty { DEFAULT_SEARCH }, "UTF-8")

/** What the search WebView does with a main-frame navigation. */
sealed interface SearchNav {
    /** The page belongs to the search engine. The WebView loads it. */
    data object Stay : SearchNav
    /** The WebView does not load it. */
    data object Block : SearchNav
    /** The user chose a result: close the WebView and load [address] as the catalog. */
    data class Pick(val address: String) : SearchNav
}

private fun isSearchHost(host: String) = host.equals(SEARCH_HOST, true) || host.endsWith(".$SEARCH_HOST", true)

/** Classifies [url]. A result link of the search engine (`/l/?uddg=<address>`) is replaced by its target address. */
fun searchNavigation(url: String): SearchNav {
    val u = try { URL(url) } catch (e: MalformedURLException) { return SearchNav.Block }
    if (u.protocol != "http" && u.protocol != "https") return SearchNav.Block
    if (!isSearchHost(u.host)) return SearchNav.Pick(normalizeAddress(url) ?: return SearchNav.Block)
    val target = if (u.path.startsWith("/l/")) {
        u.query?.split('&')?.firstOrNull { it.startsWith("uddg=") }?.let {
            try { URLDecoder.decode(it.substring(5), "UTF-8") } catch (e: IllegalArgumentException) { null }
        }
    } else null
    // ponytail: a redirect link that points to the search engine itself, or to no web address, is not followed.
    if (target == null) return if (u.path.startsWith("/l/")) SearchNav.Block else SearchNav.Stay
    val t = try { URL(target) } catch (e: MalformedURLException) { return SearchNav.Block }
    return if (isSearchHost(t.host)) SearchNav.Block else searchNavigation(target)
}
