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
fun matchPenFile(file: PenFile, catalog: List<CatalogEntry>): Match = TODO("T3")

/** SPEC section 7, step 3. A live product ID that differs from the pen file gives NAME_ID_MISMATCH. */
fun decideStatus(local: PenFile, remote: RemoteGme): Status = TODO("T3")

/** Steps 1 to 3 for one file. Blocks. [fetch] is a parameter only so that tests need no network. */
fun checkPenFile(
    file: PenFile,
    catalog: List<CatalogEntry>,
    fetch: (String) -> RemoteGme = ::fetchRemoteGme,
): Status = TODO("T3")
