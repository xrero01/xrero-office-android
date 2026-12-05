package com.xrero.office.fixtures

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import java.io.File
import java.io.FileNotFoundException

/**
 * Documents of the "other app", at content://com.xrero.office.fixtures.provider/<area>/<name>:
 *  - ro/<name>: read-only (like a WhatsApp or Gmail attachment): any write mode is refused;
 *  - rw/<name>: writable (like a file manager's document), stored in this app's files/rw.
 * Files are made from [Fixtures] on first use. query() answers DISPLAY_NAME and SIZE only, as most apps do.
 */
class FixtureProvider : ContentProvider() {
    override fun onCreate() = true

    private fun fileFor(uri: Uri): Pair<File, Boolean> {
        val seg = uri.pathSegments
        if (seg.size != 2 || seg[1].contains("..") || seg[1].contains('/')) throw FileNotFoundException(uri.toString())
        val writable = when (seg[0]) {
            "ro" -> false
            "rw" -> true
            else -> throw FileNotFoundException(uri.toString())
        }
        val dir = File(context!!.filesDir, seg[0]).also { it.mkdirs() }
        val f = File(dir, seg[1])
        if (!f.exists()) f.writeBytes(Fixtures.bytesFor(seg[1]))
        return f to writable
    }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor {
        val (f, _) = fileFor(uri)
        val cols = projection ?: arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        val c = MatrixCursor(cols)
        c.addRow(cols.map { col ->
            when (col) {
                OpenableColumns.DISPLAY_NAME -> f.name
                OpenableColumns.SIZE -> f.length()
                else -> null
            }
        })
        return c
    }

    override fun getType(uri: Uri): String = Fixtures.mimeOf(uri.lastPathSegment ?: "")

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        val (f, writable) = fileFor(uri)
        if (mode != "r" && !writable) throw SecurityException("read-only document")
        return ParcelFileDescriptor.open(f, ParcelFileDescriptor.parseMode(mode))
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0
}
