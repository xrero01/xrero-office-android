package com.xrero.office.files

import android.content.ClipData
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import androidx.annotation.WorkerThread
import androidx.core.content.FileProvider
import java.io.File
import java.io.IOException
import java.util.UUID

/**
 * Sending a document to another app (the share sheet: Gmail, WhatsApp, Drive, Nearby Share...).
 *
 * Files leave the app only as content URIs of its own FileProvider ([XreroFileProvider]), read-only, granted to the
 * one app the user picks. Nothing is shared as a file:// path. Paths the FileProvider serves: the Xrero Office folder
 * and cache/xr-share (copies of what the editor holds, written per share). The share sheet never lists Xrero Office
 * itself (its own share intents are refused by [IncomingFileActivity]).
 */
object ShareOut {
    private const val TAG = "XR files"
    private const val SHARE_DIR = "xr-share"
    /** Where the editor writes Export ▸ copies (EditorEngine.export; iOS tmp/xr-export). Not served by the FileProvider. */
    const val EXPORT_DIR = "xr-export"
    private const val KEEP_MS = 60L * 60 * 1000

    fun authority(context: Context) = context.packageName + ".fileprovider"

    /** A content URI for a file in the Xrero Office folder or in the share cache. */
    fun uriFor(context: Context, file: File): Uri = FileProvider.getUriForFile(context, authority(context), file)

    /** The share sheet for a file of the app (own folder or share cache). */
    fun chooserFor(context: Context, file: File, format: OfficeFormat, title: CharSequence): Intent =
        chooser(context, uriFor(context, file), file.name, format.mime, title)

    /**
     * The share sheet for an Export ▸ copy, from the path of the editor's "export" event. Only a file directly inside
     * cache/xr-export is taken, checked on canonical paths (no "..", no link out of it): a script in the page can send
     * any event, so no other path may reach the share sheet (iOS EditorScreen 'export'). The copy is moved into a fresh
     * share-cache folder (cache/xr-export is not served) and leaves cache/xr-export. Null when the path is refused or
     * the copy cannot be moved (the caller says "Couldn't export"). Old leftovers of both folders are removed.
     */
    @WorkerThread
    fun chooserForExport(context: Context, path: String, title: CharSequence): Intent? {
        val dir = File(context.cacheDir, EXPORT_DIR)
        prune(dir)
        val file = exportCopy(context, path)
        if (file == null) {
            Log.w(TAG, "export share refused: not a copy in cache/$EXPORT_DIR")
            return null
        }
        val format = OfficeFormats.byExt(FileNames.extension(file.name))
        if (format == null) {
            Log.w(TAG, "export share refused: .${FileNames.extension(file.name)} is not a format the editor writes")
            return null
        }
        var target: File? = null
        return try {
            val t = newShareFile(context, file.name, format).also { target = it }
            if (!file.renameTo(t)) {                    // same cache folder: a rename; else copy, then drop the original
                file.inputStream().use { i -> t.outputStream().use { o -> i.copyTo(o) } }
                file.delete()
            }
            chooserFor(context, t, format, title)
        } catch (e: Exception) {
            Log.w(TAG, "export share failed: $e")
            target?.parentFile?.deleteRecursively()
            null
        }
    }

    /** The file at `path` when it is a file directly inside cache/xr-export (canonical paths), else null. */
    private fun exportCopy(context: Context, path: String): File? = try {
        val dir = File(context.cacheDir, EXPORT_DIR).canonicalFile
        val f = File(path).canonicalFile
        if (path.isNotEmpty() && f.parentFile == dir && f.isFile) f else null
    } catch (e: IOException) {
        null
    } catch (e: SecurityException) {
        null
    }

    /**
     * The share sheet for the bytes the editor holds (the document as last saved, or an exported copy): written to a
     * fresh folder in the share cache under `name`, then shared from there. Old share copies are removed first.
     */
    @WorkerThread
    fun chooserForBytes(context: Context, name: String, format: OfficeFormat, bytes: ByteArray, title: CharSequence): Intent {
        val file = stage(context, name, format, bytes)
        return chooserFor(context, file, format, title)
    }

    /** What the share sheet should send for an open document: its own file, or a copy of its source. */
    @WorkerThread
    fun chooserForSession(context: Context, session: DocumentSession, title: CharSequence): Intent {
        val ref = session.ref
        val own = ref.file
        if (own != null) return chooserFor(context, own, ref.format, title)
        val bytes = session.openInput().use { it.readBytes() }
        return chooserForBytes(context, ref.name, ref.format, bytes, title)
    }

    @WorkerThread
    fun stage(context: Context, name: String, format: OfficeFormat, bytes: ByteArray): File {
        val file = newShareFile(context, name, format)
        XreroDocuments.writeAtomically(file, bytes)
        return file
    }

    /** A free place for `name` in a fresh share-cache folder (share copies older than an hour are removed first). */
    private fun newShareFile(context: Context, name: String, format: OfficeFormat): File {
        val root = File(context.cacheDir, SHARE_DIR)
        prune(root)
        val folder = File(root, UUID.randomUUID().toString())
        if (!folder.mkdirs()) throw IOException("cannot create share folder")
        val clean = FileNames.withExtension(FileNames.clean(name, format.ext), format)
        return File(folder, clean)
    }

    private fun prune(dir: File) {
        val now = System.currentTimeMillis()
        dir.listFiles()?.forEach { old -> if (now - old.lastModified() > KEEP_MS) old.deleteRecursively() }
    }

    /** The share sheet for one content URI; this app's own hand-over activity is left out of the targets. */
    fun chooser(context: Context, uri: Uri, name: String, mime: String, title: CharSequence): Intent {
        val send = Intent(Intent.ACTION_SEND).apply {
            type = mime
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_TITLE, name)
            clipData = ClipData.newRawUri(name, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        return Intent.createChooser(send, title)
            .putExtra(Intent.EXTRA_EXCLUDE_COMPONENTS, arrayOf(ComponentName(context, IncomingFileActivity::class.java)))
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
}

/** The app's FileProvider for shared documents (own class: no clash with another FileProvider in the app). */
class XreroFileProvider : FileProvider()
