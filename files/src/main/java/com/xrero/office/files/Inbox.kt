package com.xrero.office.files

import android.content.Context
import android.net.Uri
import android.util.Log
import java.io.File
import java.io.IOException
import java.util.UUID

/**
 * App-private copies of handed-over files whose grant could not be kept (the Android form of the iOS Inbox). Read
 * instead of the source; never shown in "Xrero Office" and never edited: a READ_ONLY file is copied into the folder
 * on its first edit. Old entries are removed at start.
 */
object Inbox {
    private const val TAG = "XR files"
    private const val FOLDER = "xr-inbox"
    private const val KEEP_MS = 24L * 60 * 60 * 1000

    fun dir(context: Context): File = File(context.noBackupFilesDir, FOLDER)

    /** Copies `uri` into a fresh inbox folder under `name`; throws when it cannot be read completely. */
    fun stage(context: Context, uri: Uri, name: String, expectedSize: Long?): File {
        val folder = File(dir(context), UUID.randomUUID().toString())
        if (!folder.mkdirs()) throw IOException("cannot create inbox folder")
        val dest = File(folder, name)
        try {
            val input = context.contentResolver.openInputStream(uri) ?: throw IOException("no stream")
            val copied = input.use { i -> dest.outputStream().use { o -> i.copyTo(o, 64 * 1024) } }
            if (expectedSize != null && expectedSize >= 0 && copied != expectedSize) {
                throw IOException("short copy: $copied of $expectedSize bytes")
            }
            Log.i(TAG, "staged ${uri.authority} -> inbox ($copied B)")
            return dest
        } catch (e: Exception) {
            folder.deleteRecursively()
            throw if (e is IOException) e else IOException(e)
        }
    }

    fun isInbox(context: Context, file: File): Boolean = try {
        file.canonicalPath.startsWith(dir(context).canonicalPath + File.separator)
    } catch (e: IOException) {
        false
    }

    /** Removes inbox entries older than a day (a read-only file looked at yesterday is not needed any more). */
    fun prune(context: Context, now: Long = System.currentTimeMillis()) {
        val entries = dir(context).listFiles() ?: return
        for (e in entries) {
            if (now - e.lastModified() > KEEP_MS) e.deleteRecursively()
        }
    }
}
