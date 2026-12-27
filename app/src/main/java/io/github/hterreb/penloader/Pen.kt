package io.github.hterreb.penloader

import android.content.Context
import android.net.Uri
import java.io.File

/** A `*.gme` file in the pen root. [header] is null when the first 128 bytes are not a GME header. */
data class PenFile(val name: String, val size: Long, val header: GmeHeader?)

/** All pen access goes through the Storage Access Framework. All functions block; failures throw IOException. */
class Pen(private val context: Context) {
    /** Keeps the permission and the tree URI for the next start. */
    fun select(treeUri: Uri): Unit = TODO("T4")

    /** True when the stored tree URI exists and is writable. Never throws. */
    fun isConnected(): Boolean = TODO("T4")

    /** Deletes `*.gme.tmp` files that an interrupted copy left in the root. Call it on each connect. */
    fun deleteLeftovers(): Unit = TODO("T4")

    /** Null when the free space cannot be read. */
    fun freeBytes(): Long? = TODO("T4")

    fun list(): List<PenFile> = TODO("T4")

    /** Copies [source] to `<name>.tmp`, checks the size, then replaces `<name>` (SPEC section 4, steps 3 and 4). */
    fun install(source: File, name: String, onProgress: (Long, Long) -> Unit): Unit = TODO("T4")

    fun delete(name: String): Unit = TODO("T4")
}
