package io.github.hterreb.penloader

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.system.Os
import java.io.File
import java.io.FileInputStream
import java.io.FileNotFoundException
import java.io.FileOutputStream
import java.io.IOException
import java.text.Normalizer
import java.util.Locale
import java.util.concurrent.CancellationException

/** A file of a supported type in the pen root or in its folder of [PEN_FOLDERS]. [header] is null when the first 128 bytes are not a GME header. */
data class PenFile(val name: String, val size: Long, val header: GmeHeader?)

/** True for `<name>.<ext>.tmp` with a supported ext: the temporary copy of an interrupted install. */
internal fun isLeftover(name: String): Boolean =
    name.lowercase(Locale.ROOT).endsWith(".tmp") && isPenFile(name.dropLast(4))

/** The name of the folder in [PEN_FOLDERS] for the file [name] or its temporary copy, or null. */
internal fun penFolder(name: String): String? = PEN_FOLDERS[name.lowercase(Locale.ROOT).removeSuffix(".tmp").substringAfterLast('.', "")]

/** All pen access goes through the Storage Access Framework. All functions block; failures throw IOException. */
class Pen(private val context: Context) {
    private val resolver get() = context.contentResolver
    private val prefs get() = context.getSharedPreferences("pen", Context.MODE_PRIVATE)

    /** A child of a folder: document id, real name on the pen, size, directory flag. */
    private class Child(val docId: String, val name: String, val size: Long, val isDir: Boolean)

    private fun treeUri(): Uri =
        prefs.getString(KEY_TREE, null)?.let(Uri::parse) ?: throw IOException("No pen selected.")

    private fun rootUri(tree: Uri): Uri =
        DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))

    private fun docUri(tree: Uri, docId: String): Uri = DocumentsContract.buildDocumentUriUsingTree(tree, docId)

    /**
     * Runs [block] and turns every runtime failure of a provider call into an IOException.
     * CancellationException is an IllegalStateException, so it must be passed on first.
     */
    private inline fun <T> io(what: String, block: () -> T): T = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: FileNotFoundException) {
        throw IOException("$what: file or pen not found (${e.message}). Is the pen still connected?", e)
    } catch (e: IOException) {
        throw e
    } catch (e: SecurityException) {
        throw IOException("$what: permission to the pen was lost. Select the pen again.", e)
    } catch (e: RuntimeException) {
        throw IOException("$what: ${e.javaClass.simpleName}: ${e.message}", e)
    }

    private fun norm(s: String) = Normalizer.normalize(s, Normalizer.Form.NFC).lowercase(Locale.ROOT)

    /** The document id of the folder for [name], when the pen has it. [root] holds the children of the root. */
    private fun folderId(root: List<Child>, name: String): String? =
        penFolder(name)?.let { f -> root.firstOrNull { it.isDir && norm(it.name) == norm(f) }?.docId }

    /** The files of the pen: first each folder of [PEN_FOLDERS] with the files that belong there, then the root. */
    private fun files(tree: Uri, root: List<Child> = children(tree)): List<Child> =
        PEN_FOLDERS.keys.flatMap { ext ->
            folderId(root, "x.$ext")?.let { id -> children(tree, id).filter { penFolder(it.name) == PEN_FOLDERS[ext] } } ?: emptyList()
        }.plus(root).filter { !it.isDir }

    /** One query for all children of the folder [id]. */
    private fun children(tree: Uri, id: String = DocumentsContract.getTreeDocumentId(tree)): List<Child> = io("Reading the pen") {
        val uri = DocumentsContract.buildChildDocumentsUriUsingTree(tree, id)
        val cols = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_SIZE, Document.COLUMN_MIME_TYPE)
        val out = ArrayList<Child>()
        (resolver.query(uri, cols, null, null, null) ?: throw IOException("Reading the pen: the provider returned no data."))
            .use { c ->
                while (c.moveToNext()) {
                    val name = c.getString(1) ?: continue
                    out += Child(c.getString(0), name, if (c.isNull(2)) -1L else c.getLong(2), c.getString(3) == Document.MIME_TYPE_DIR)
                }
            }
        out
    }

    /** Case-insensitive, NFC/NFD tolerant match (FAT is case-insensitive). */
    private fun find(list: List<Child>, name: String): Child? = list.firstOrNull { norm(it.name) == norm(name) }

    /** Keeps the permission and the tree URI for the next start. */
    fun select(treeUri: Uri) {
        io("Selecting the pen") {
            val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            resolver.takePersistableUriPermission(treeUri, flags)
            val old = prefs.getString(KEY_TREE, null)?.let(Uri::parse)
            prefs.edit().putString(KEY_TREE, treeUri.toString()).commit()
            if (old != null && old != treeUri) {
                try { resolver.releasePersistableUriPermission(old, flags) } catch (_: RuntimeException) { /* already gone */ }
            }
        }
    }

    /** True when the stored tree URI exists and is writable. Never throws. */
    fun isConnected(): Boolean = try {
        val tree = prefs.getString(KEY_TREE, null)?.let(Uri::parse)
        if (tree == null) false
        else if (resolver.persistedUriPermissions.none { it.uri == tree && it.isReadPermission && it.isWritePermission }) false
        else resolver.query(rootUri(tree), arrayOf(Document.COLUMN_FLAGS, Document.COLUMN_MIME_TYPE), null, null, null)?.use { c ->
            c.moveToFirst() && c.getString(1) == Document.MIME_TYPE_DIR &&
                (c.getInt(0) and Document.FLAG_DIR_SUPPORTS_CREATE) != 0
        } ?: false
    } catch (e: Exception) {
        false
    }

    /**
     * Deletes `*.<ext>.tmp` files that an interrupted copy left. Call it on each connect.
     * One exception: a verified copy whose rename is pending (the old file is already deleted) is renamed, not deleted.
     */
    fun deleteLeftovers(): Unit = synchronized(LOCK) { deleteLeftoversLocked() }

    private fun deleteLeftoversLocked() {
        val tree = treeUri()
        val pending = prefs.getString(KEY_PENDING, null)?.split("|", limit = 3)?.takeIf { it.size == 3 }
        val list = files(tree)
        val failed = ArrayList<String>()
        for (c in list) {
            if (!isLeftover(c.name)) continue
            try {
                val target = c.name.dropLast(4)
                if (pending != null && norm(pending[0]) == norm(c.name) && pending[1].toLongOrNull() == c.size &&
                    find(list, target) == null
                ) {
                    val renamed = io("Finishing the rename of ${c.name}") {
                        DocumentsContract.renameDocument(resolver, docUri(tree, c.docId), pending[2])
                    }
                    if (renamed == null || displayName(renamed) != pending[2]) {
                        throw IOException("Finishing the rename of ${c.name} failed. The complete file stays on the pen as \"${c.name}\".")
                    }
                } else {
                    deleteChild(tree, c)
                }
            } catch (e: IOException) {
                failed += c.name
            }
        }
        if (failed.isEmpty()) prefs.edit().remove(KEY_PENDING).commit()
        else throw IOException("Could not delete or finish leftover files on the pen: ${failed.joinToString()}.")
    }

    private fun deleteChild(tree: Uri, c: Child) {
        val ok = io("Deleting ${c.name}") { DocumentsContract.deleteDocument(resolver, docUri(tree, c.docId)) }
        if (!ok) throw IOException("Deleting ${c.name}: the pen refused to delete the file.")
    }

    /**
     * Null when the free space cannot be read. The roots URI (COLUMN_AVAILABLE_BYTES) needs MANAGE_DOCUMENTS,
     * which an app cannot get, so this opens the root directory and calls fstatvfs on the descriptor.
     */
    fun freeBytes(): Long? = try {
        val tree = treeUri()
        resolver.openFileDescriptor(rootUri(tree), "r")?.use { pfd ->
            val st = Os.fstatvfs(pfd.fileDescriptor)
            (st.f_bavail * st.f_frsize).takeIf { it >= 0 }
        }
    } catch (e: Exception) {
        null
    }

    fun list(): List<PenFile> {
        val tree = treeUri()
        return files(tree)
            .filter { isPenFile(it.name) }.distinctBy { norm(it.name) }
            .map { PenFile(it.name, it.size, readHeader(tree, it)) }
    }

    /** Reads exactly the first 128 bytes. Any failure gives null, the file stays in the list. */
    private fun readHeader(tree: Uri, c: Child): GmeHeader? = try {
        resolver.openInputStream(docUri(tree, c.docId))?.use { ins ->
            val buf = ByteArray(GME_HEADER_BYTES)
            var n = 0
            while (n < buf.size) {
                val r = ins.read(buf, n, buf.size - n)
                if (r < 0) break
                n += r
            }
            if (n == buf.size) parseGmeHeader(buf) else null
        }
    } catch (e: Exception) {
        null
    }

    /** [name] must pass isPenFile. Copies [source] to `<name>.tmp`, checks the size, then replaces `<name>` (SPEC section 4, steps 3 and 4). */
    fun install(source: File, name: String, onProgress: (Long, Long) -> Unit): Unit =
        synchronized(LOCK) { installLocked(source, name, onProgress) }

    private fun installLocked(source: File, name: String, onProgress: (Long, Long) -> Unit) {
        if (!isPenFile(name)) throw IOException("\"$name\" is not a supported file type. Nothing was changed.")
        val tree = treeUri()
        val root = children(tree)
        val folder = folderId(root, name)?.let { docUri(tree, it) } ?: rootUri(tree)
        val total = source.length()
        val before = files(tree, root)
        val old = find(before, name)
        val target = old?.name ?: name // keep the name the pen file has
        val tmpName = "$target.tmp"

        // Remove an old tmp of an earlier try.
        find(before, tmpName)?.let { deleteChild(tree, it) }

        val tmpUri = io("Creating $tmpName") {
            DocumentsContract.createDocument(resolver, folder, "application/octet-stream", tmpName)
        } ?: throw IOException("Creating $tmpName: the pen refused to create the file.")

        try {
            val created = displayName(tmpUri)
            if (created != tmpName) throw IOException("The pen named the temporary file \"$created\" and not \"$tmpName\". Nothing was changed.")

            io("Copying to the pen") {
                (resolver.openFileDescriptor(tmpUri, "wt") ?: throw IOException("The pen would not open $tmpName for writing.")).use { pfd ->
                    FileInputStream(source).use { ins ->
                        val out = FileOutputStream(pfd.fileDescriptor)
                        val buf = ByteArray(256 * 1024)
                        var done = 0L
                        onProgress(0, total)
                        while (true) {
                            val n = ins.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                            done += n
                            onProgress(done, total)
                        }
                        out.flush()
                        out.fd.sync()
                    }
                }
            }

            val onPen = io("Checking the copy") { querySize(tmpUri) }
            if (onPen != total) throw IOException("The copy on the pen has $onPen bytes, expected $total. The old file was not changed.")
        } catch (e: Throwable) {
            // Before the delete of the old file: remove the tmp, the old file is intact.
            try { DocumentsContract.deleteDocument(resolver, tmpUri) } catch (_: Exception) { }
            throw e
        }

        // Point of no return: the copy is verified. Store the pending rename first, so that
        // deleteLeftovers() finishes it instead of deleting the only complete copy.
        prefs.edit().putString(KEY_PENDING, "$tmpName|$total|$target").commit()
        if (old != null) {
            try {
                // Last check: the tmp must still be there with the verified size.
                val now = io("Checking the copy") { querySize(tmpUri) }
                if (now != total) throw IOException("The copy on the pen changed or vanished (size $now, expected $total). The old file was not changed.")
                deleteChild(tree, old)
            } catch (e: Throwable) {
                // Keep the pending entry unless the tmp is really gone: the old file may be gone too, and
                // deleteLeftovers() only renames when the target is missing, so keeping it is harmless.
                val tmpGone = try { DocumentsContract.deleteDocument(resolver, tmpUri) } catch (_: Exception) { false }
                if (tmpGone) prefs.edit().remove(KEY_PENDING).commit()
                throw e
            }
        }
        val renamed = try {
            io("Renaming $tmpName") { DocumentsContract.renameDocument(resolver, tmpUri, target) }
        } catch (e: IOException) {
            throw IOException("The old file \"$target\" was deleted, but renaming the new copy failed. The new file is complete on the pen as \"$tmpName\". Reconnect the pen: the app finishes the rename then. (${e.message})", e)
        }
        val finalName = try { renamed?.let(::displayName) } catch (e: IOException) { null }
        if (finalName != target) {
            throw IOException("The old file \"$target\" was deleted, but the rename gave \"${finalName ?: "?"}\". The new file is complete on the pen; check its name.")
        }
        prefs.edit().remove(KEY_PENDING).commit()
    }

    private fun displayName(uri: Uri): String? = io("Reading a file name") {
        resolver.query(uri, arrayOf(Document.COLUMN_DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    }

    private fun querySize(uri: Uri): Long = io("Reading a file size") {
        resolver.query(uri, arrayOf(Document.COLUMN_SIZE), null, null, null)?.use { c ->
            if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else -1L
        } ?: -1L
    }

    fun delete(name: String): Unit = synchronized(LOCK) { deleteLocked(name) }

    private fun deleteLocked(name: String) {
        val tree = treeUri()
        val c = find(files(tree), name) ?: return // already gone
        deleteChild(tree, c)
    }

    private companion object {
        /** One lock for all Pen instances: a second instance must not delete the tmp of a running install. */
        val LOCK = Any()
        const val KEY_TREE = "tree_uri"
        const val KEY_PENDING = "pending_rename"
    }
}
