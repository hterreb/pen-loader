package io.github.hterreb.penloader

import java.io.File

/** Live state of a .gme file on the server. [header] is null when the bytes are not a GME header. */
data class RemoteGme(val header: GmeHeader?, val size: Long)

// All functions block. Call them on Dispatchers.IO. All throw IOException on failure.

/** GET as UTF-8 text. Neutral User-Agent, 30 s timeouts, one retry. */
fun httpGetText(url: String): String = TODO("T1")

/** One `Range: bytes=0-127` request. The size comes from Content-Range. */
fun fetchRemoteGme(url: String): RemoteGme = TODO("T1")

/**
 * Downloads to `dir/<filename>.part` and verifies byte count and magic (SPEC section 4, steps 1 and 2).
 * On any failure it deletes the part file and throws. [onProgress] gets (bytes done, bytes total).
 */
fun downloadGme(url: String, dir: File, filename: String, onProgress: (Long, Long) -> Unit): File = TODO("T1")
