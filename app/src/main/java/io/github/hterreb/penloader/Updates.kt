package io.github.hterreb.penloader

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
    NAME_ID_MISMATCH("Name/ID mismatch"),
    SEVERAL_MATCHES("Several matches"),
}

/** SPEC section 7, step 1. */
fun matchPenFile(file: PenFile, catalog: List<CatalogEntry>): Match {
    val pairs = catalog.flatMap { e -> e.files.map { e to it } }.distinctBy { it.second.url }
    val key = filenameKey(file.name)
    val byName = pairs.filter { filenameKey(it.second.filename) == key }
    val id = file.header?.productId
    // Several URLs with the same basename: we cannot tell which book is meant, so never pick one.
    if (byName.size > 1) return Match.SeveralMatches
    byName.singleOrNull()?.let { (e, f) ->
        return if (id != null && f.productId != null && f.productId != id) Match.NameIdMismatch else Match.Found(e, f)
    }
    if (id == null) return Match.NotInCatalog
    val byId = pairs.filter { it.second.productId == id }
    val pick = when (byId.size) {
        0 -> return Match.NotInCatalog
        1 -> byId
        else -> {
            val local = file.header?.date
            byId.filter { local != null && it.second.date.let { d -> d != null && d >= local } }
        }
    }
    return pick.singleOrNull()?.let { Match.Found(it.first, it.second) } ?: Match.SeveralMatches
}

/** SPEC section 7, step 3. A live product ID that differs from the pen file gives NAME_ID_MISMATCH. */
fun decideStatus(local: PenFile, remote: RemoteGme): Status {
    val lh = local.header
    val rh = remote.header
    if (lh != null && rh != null && lh.productId != rh.productId) return Status.NAME_ID_MISMATCH
    val ld = lh?.date
    val rd = rh?.date
    return when {
        ld != null && rd != null && rd > ld -> Status.UPDATE_AVAILABLE
        (ld == null || rd == null || rd == ld) && remote.size != local.size -> Status.UPDATE_AVAILABLE
        else -> Status.UP_TO_DATE
    }
}

/** Steps 1 to 3 for one file. Blocks. [fetch] is a parameter only so that tests need no network. */
fun checkPenFile(
    file: PenFile,
    catalog: List<CatalogEntry>,
    fetch: (String) -> RemoteGme = ::fetchRemoteGme,
): Status = when (val m = matchPenFile(file, catalog)) {
    is Match.Found -> decideStatus(file, fetch(m.file.url))
    Match.NotInCatalog -> Status.NOT_IN_CATALOG
    Match.NameIdMismatch -> Status.NAME_ID_MISMATCH
    Match.SeveralMatches -> Status.SEVERAL_MATCHES
}
