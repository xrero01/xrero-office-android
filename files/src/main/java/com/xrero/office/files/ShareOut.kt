package com.xrero.office.files

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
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
 * and cache/xr-share (copies of what the editor holds, written per share).
 */
object ShareOut {
    private const val SHARE_DIR = "xr-share"

    fun authority(context: Context) = context.packageName + ".fileprovider"

    /** A content URI for a file in the Xrero Office folder or in the share cache. */
    fun uriFor(context: Context, file: File): Uri = FileProvider.getUriForFile(context, authority(context), file)

    /** The share sheet for a file of the app (own folder or share cache). */
    fun chooserFor(context: Context, file: File, format: OfficeFormat, title: CharSequence): Intent =
        chooser(uriFor(context, file), file.name, format.mime, title)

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
        val root = File(context.cacheDir, SHARE_DIR)
        root.listFiles()?.forEach { old ->
            if (System.currentTimeMillis() - old.lastModified() > 60L * 60 * 1000) old.deleteRecursively()
        }
        val folder = File(root, UUID.randomUUID().toString())
        if (!folder.mkdirs()) throw IOException("cannot create share folder")
        val clean = FileNames.withExtension(FileNames.clean(name, format.ext), format)
        val file = File(folder, clean)
        XreroDocuments.writeAtomically(file, bytes)
        return file
    }

    fun chooser(uri: Uri, name: String, mime: String, title: CharSequence): Intent {
        val send = Intent(Intent.ACTION_SEND).apply {
            type = mime
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_TITLE, name)
            clipData = ClipData.newRawUri(name, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        return Intent.createChooser(send, title).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
}

/** The app's FileProvider for shared documents (own class: no clash with another FileProvider in the app). */
class XreroFileProvider : FileProvider()
