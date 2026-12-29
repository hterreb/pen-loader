package io.github.hterreb.penloader

import java.net.MalformedURLException
import java.net.URL
import java.net.URLEncoder

private const val SEARCH_HOST = "search.brave.com"

/**
 * The query when the user typed no text. It is German for every phone language: an English query finds sound effects
 * of ballpoint pens. ponytail: the search engine decides the order of the results. If the order changes, change this.
 */
private const val DEFAULT_SEARCH = "H\u00f6rstift Serviceportal Audiodateien Download gme"

/** The address of the result page of the search engine for [text], or for the default query when [text] is blank. */
fun searchUrl(text: String) = "https://$SEARCH_HOST/search?q=" + URLEncoder.encode(text.trim().ifEmpty { DEFAULT_SEARCH }, "UTF-8")

/** What the search WebView does with a main-frame navigation. */
sealed interface SearchNav {
    /** The page belongs to the search engine. The WebView loads it. */
    data object Stay : SearchNav
    /** The WebView does not load it. */
    data object Block : SearchNav
    /** The user chose a result: close the WebView and load [address] as the catalog. */
    data class Pick(val address: String) : SearchNav
}

/** Classifies [url]. A result link of the search engine is its own redirect address: it stays, and its target is the pick. */
fun searchNavigation(url: String): SearchNav {
    val u = try { URL(url) } catch (e: MalformedURLException) { return SearchNav.Block }
    if (u.protocol != "http" && u.protocol != "https") return SearchNav.Block
    if (u.host.equals(SEARCH_HOST, ignoreCase = true)) return SearchNav.Stay
    return normalizeAddress(url)?.let { SearchNav.Pick(it) } ?: SearchNav.Block
}
