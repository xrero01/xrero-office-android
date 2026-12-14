package com.xrero.office.files

import android.content.Context
import android.provider.DocumentsContract
import android.util.Log
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

/**
 * The app's own documents folder, `files/Documents`: the Android form of "On My iPhone > Xrero Office". It is shown in
 * the system Files app and in every picker as the root "Xrero Office" ([XreroDocumentsProvider]).
 *
 * New files, templates, scans and copies of read-only sources live here. Every write goes through [writeAtomically]
 * (temp file + fsync + rename, then read back), and every change tells the provider so open pickers refresh.
 */
object XreroDocuments {
    const val FOLDER = "Documents"
    private const val TAG = "XR files"

    fun dir(context: Context): File = File(context.filesDir, FOLDER).also { if (!it.isDirectory) it.mkdirs() }

    /** The canonical folder; every path handed out or accepted is checked against it. */
    fun root(context: Context): File = dir(context).canonicalFile

    /** `file` lies inside the Xrero Office folder (after resolving `..` and links). */
    fun isOwn(context: Context, file: File): Boolean {
        val root = root(context).path
        val p = try { file.canonicalPath } catch (e: IOException) { return false }
        return p == root || p.startsWith(root + File.separator)
    }

    /** The path below the folder ("Report.docx", "Letters/Report.docx"); null outside it. */
    fun relativePath(context: Context, file: File): String? {
        if (!isOwn(context, file)) return null
        val root = root(context).path
        val p = file.canonicalPath
        return if (p == root) "" else p.substring(root.length + 1)
    }

    /** A path below the folder as a file, or null when it would leave the folder. */
    fun fileFor(context: Context, relative: String): File? {
        val f = File(root(context), relative)
        return if (isOwn(context, f)) f else null
    }

    fun keyFor(context: Context, file: File): String? = relativePath(context, file)?.let { RecentItem.OWN_PREFIX + it }

    fun fileForKey(context: Context, key: String): File? =
        if (key.startsWith(RecentItem.OWN_PREFIX)) fileFor(context, key.removePrefix(RecentItem.OWN_PREFIX)) else null

    /** A free file for `name` in the folder (or in `folder` below it): "Report.docx", "Report 2.docx"... */
    fun freeFile(context: Context, name: String, folder: File = root(context)): File {
        // case-insensitive: a picker on FAT/exFAT media or a cloud provider may fold case
        val taken = (folder.list() ?: emptyArray()).map { it.lowercase() }.toHashSet()
        val free = FileNames.free(name) { it.lowercase() in taken }
        return File(folder, free)
    }

    /**
     * Creates a new file in the folder from `bytes` (a blank, a template, a scan, a copy). The name is cleaned and never
     * replaces an existing file. Returns the file written.
     */
    fun create(context: Context, name: String, format: OfficeFormat, bytes: ByteArray, fallbackBase: String): File {
        val clean = FileNames.withExtension(FileNames.clean(name, fallbackBase), format)
        synchronized(this) {
            val f = freeFile(context, clean)
            writeAtomically(f, bytes)
            Log.i(TAG, "created .${f.extension} (${bytes.size} B)")   // F-024: never the name in a release log
            notifyChanged(context)
            return f
        }
    }

    /**
     * [create] from the bytes of the file [src], streamed (F-060: the edits of an interrupted save, which may be too
     * large to hold in memory at open). [src] is left as it is.
     */
    fun createFrom(context: Context, name: String, format: OfficeFormat, src: File, fallbackBase: String): File {
        val clean = FileNames.withExtension(FileNames.clean(name, fallbackBase), format)
        synchronized(this) {
            val f = freeFile(context, clean)
            copyAtomically(src, f)
            Log.i(TAG, "created .${f.extension} (${f.length()} B)")   // F-024: never the name in a release log
            notifyChanged(context)
            return f
        }
    }

    /** [writeAtomically] of the bytes of [src], streamed; compared by size and SHA-256 after the rename. */
    private fun copyAtomically(src: File, target: File) {
        val parent = target.parentFile ?: throw IOException("no parent for $target")
        if (!parent.isDirectory && !parent.mkdirs()) throw IOException("cannot create $parent")
        val tmp = File(parent, ".${target.name}.xr-tmp")
        try {
            src.inputStream().use { input ->
                FileOutputStream(tmp).use { out ->
                    input.copyTo(out, 64 * 1024)
                    out.flush()
                    out.fd.sync()
                }
            }
            if (!tmp.renameTo(target)) throw IOException("rename failed for ${target.name}")
        } finally {
            if (tmp.exists()) tmp.delete()
        }
        val (wantSize, wantHash) = src.inputStream().use { VerifiedWrite.digest(it) }
        val (size, hash) = target.inputStream().use { VerifiedWrite.digest(it) }
        if (size != wantSize || !hash.contentEquals(wantHash)) throw VerifiedWrite.Mismatch(wantSize.toInt(), size)
    }

    /**
     * Writes `bytes` to `target` without ever leaving a half-written file: a hidden temp file in the same folder,
     * fsync, rename over the target, then read back and compared (throws [VerifiedWrite.Mismatch]).
     */
    fun writeAtomically(target: File, bytes: ByteArray) {
        val parent = target.parentFile ?: throw IOException("no parent for $target")
        if (!parent.isDirectory && !parent.mkdirs()) throw IOException("cannot create $parent")
        val tmp = File(parent, ".${target.name}.xr-tmp")
        try {
            FileOutputStream(tmp).use { out ->
                out.write(bytes)
                out.flush()
                out.fd.sync()
            }
            if (!tmp.renameTo(target)) throw IOException("rename failed for ${target.name}")
        } finally {
            if (tmp.exists()) tmp.delete()
        }
        VerifiedWrite.verify(bytes) { target.inputStream() }
    }

    /** Tells the system Files app and open pickers that the folder changed. */
    fun notifyChanged(context: Context) {
        val authority = XreroDocumentsProvider.authority(context)
        try {
            context.contentResolver.notifyChange(
                DocumentsContract.buildChildDocumentsUri(authority, XreroDocumentsProvider.ROOT_DOC_ID), null,
            )
            context.contentResolver.notifyChange(DocumentsContract.buildRootsUri(authority), null)
        } catch (e: Exception) {
            Log.w(TAG, "notifyChange failed: $e")
        }
    }
}
