package io.github.hterreb.penloader

import java.net.URLEncoder

sealed interface Match {
    data class Found(val entry: CatalogEntry, val file: CatalogFile) : Match
    data object NotInCatalog : Match
    data object NameIdMismatch : Match
    data object SeveralMatches : Match
}

enum class Status(val label: String) {
    UPDATE_AVAILABLE("Update available"),
    UP_TO_DATE("Up to date"),
    NOT_IN_CATALOG("Not in catalog"),
    NOT_FOUND_YET("Not found yet"),
    NAME_ID_MISMATCH("Name/ID mismatch"),
    OTHER_SIZE("Same name, other size"),
    SEVERAL_MATCHES("Several matches"),
}

/** One candidate: Found. Several: Found only if exactly one has a date >= the local date. */
private fun pick(c: List<Pair<CatalogEntry, CatalogFile>>, localDate: String?): Match {
    val p = if (c.size == 1) c else c.filter { localDate != null && it.second.date.let { d -> d != null && d >= localDate } }
    return p.singleOrNull()?.let { Match.Found(it.first, it.second) } ?: Match.SeveralMatches
}

/** SPEC section 7, step 1. */
fun matchPenFile(file: PenFile, catalog: List<CatalogEntry>): Match {
    val pairs = catalog.flatMap { e -> e.files.map { e to it } }.distinctBy { it.second.url }
    val key = filenameKey(file.name)
    val byName = pairs.filter { filenameKey(it.second.filename) == key }
    val id = file.header?.productId
    val date = file.header?.date
    if (byName.size > 1) {
        // Same basename under several URLs: only the exact product ID may choose one. If no ID fits, never pick
        // a book: NameIdMismatch when every candidate has a known, different ID, else SeveralMatches.
        if (id == null) return Match.SeveralMatches
        val same = byName.filter { it.second.productId == id }
        return when {
            same.isNotEmpty() -> pick(same, date)
            byName.all { it.second.productId != null } -> Match.NameIdMismatch
            else -> Match.SeveralMatches
        }
    }
    byName.singleOrNull()?.let { (e, f) ->
        return if (id != null && f.productId != null && f.productId != id) Match.NameIdMismatch else Match.Found(e, f)
    }
    if (id == null) return Match.NotInCatalog
    val byId = pairs.filter { it.second.productId == id }
    return if (byId.isEmpty()) Match.NotInCatalog else pick(byId, date)
}

/**
 * SPEC section 7, step 3. A live product ID that differs from the pen file gives NAME_ID_MISMATCH.
 * Only a .gme file has an ID. For another type the same name can be a different recording of the user, so a different
 * size is never an update.
 */
fun decideStatus(local: PenFile, remote: RemoteGme): Status {
    val lh = local.header
    val rh = remote.header
    if (lh != null && rh != null && lh.productId != rh.productId) return Status.NAME_ID_MISMATCH
    val ld = lh?.date
    val rd = rh?.date
    return when {
        ld != null && rd != null && rd > ld -> Status.UPDATE_AVAILABLE
        (ld == null || rd == null || rd == ld) && remote.size != local.size -> if (isGmeName(local.name)) Status.UPDATE_AVAILABLE else Status.OTHER_SIZE
        else -> Status.UP_TO_DATE
    }
}

/** Runs [op] on [file]. On HTTP 404 it resolves [entry] again once and runs [op] on the file with the same name. */
fun <T> with404Retry(entry: CatalogEntry, file: CatalogFile, resolve: (CatalogEntry) -> CatalogEntry, op: (CatalogFile) -> T): T =
    try {
        op(file)
    } catch (e: HttpStatusException) {
        if (e.code != 404) throw e
        val again = resolve(entry).files.firstOrNull { filenameKey(it.filename) == filenameKey(file.filename) } ?: throw e
        op(again)
    }

private const val MAX_PROBES = 5

/**
 * Some catalog pages are not read yet, so a pen file can have no match only for now. Asks the folders of the known
 * file addresses (distinct, at most [MAX_PROBES]) for the file name, one Range request each. A hit has the same product
 * ID (.gme) or the same name (other types). Only "not found" answers are skipped, a network failure propagates.
 * ponytail: a server that answers 200 for a missing file counts as a hit for a type without header.
 */
fun probePenFile(file: PenFile, catalog: List<CatalogEntry>, fetch: (String) -> RemoteGme = ::fetchRemoteGme): Pair<CatalogFile, RemoteGme>? {
    val name = URLEncoder.encode(file.name, "UTF-8").replace("+", "%20")
    for (dir in catalog.flatMap { it.files }.map { it.url.substringBeforeLast('/') }.distinct().take(MAX_PROBES)) {
        val url = "$dir/$name"
        val r = try { fetch(url) } catch (e: HttpStatusException) { continue }
        val id = file.header?.productId
        if (isGmeName(file.name) && (r.header == null || id == null || r.header.productId != id)) continue
        return CatalogFile(url, file.name, r.header?.productId, r.header?.date, r.size) to r
    }
    return null
}

private fun isGmeName(name: String) = name.endsWith(".gme", ignoreCase = true)

/**
 * Steps 1 to 3 for one file. Blocks. [fetch] is a parameter only so that tests need no network.
 * [resolve] reads a catalog page again after a 404. [onFound] gets the match when a probe found the file.
 */
fun checkPenFile(
    file: PenFile,
    catalog: List<CatalogEntry>,
    resolve: (CatalogEntry) -> CatalogEntry = { it },
    onFound: (Match.Found) -> Unit = {},
    fetch: (String) -> RemoteGme = ::fetchRemoteGme,
): Status = when (val m = matchPenFile(file, catalog)) {
    is Match.Found -> decideStatus(file, with404Retry(m.entry, m.file, resolve) { fetch(it.url) })
    Match.NotInCatalog ->
        if (catalog.all { it.resolved }) Status.NOT_IN_CATALOG
        else probePenFile(file, catalog, fetch)?.let { (f, r) ->
            onFound(Match.Found(CatalogEntry(f.url, file.name, emptyList(), "", listOf(f)), f))
            decideStatus(file, r)
        } ?: Status.NOT_FOUND_YET
    Match.NameIdMismatch -> Status.NAME_ID_MISMATCH
    Match.SeveralMatches -> Status.SEVERAL_MATCHES
}
