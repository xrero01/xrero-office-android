package com.xrero.office.files

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Process
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.util.Log

/**
 * Grants on other apps' files: what a content URI is, whether the app may read or write it, and keeping that access.
 *
 * - A grant marked persistable (the system picker, some file managers) is persisted: it survives reboot and backs a
 *   Recent row. Android keeps at most 512 (128 before API 30); Recent holds 20, and rows that leave Recent release
 *   theirs ([RecentFiles]).
 * - Any other grant ends with the activity that received it. The receiving activity re-grants it to the app itself
 *   ([selfGrant]): that grant lasts until reboot, so the account wall and the editor can still read the file after
 *   the hand-over activity has finished. When even that fails, the bytes are staged ([Inbox]) before it finishes.
 */
object UriAccess {
    private const val TAG = "XR files"

    data class Info(
        val name: String?,
        val size: Long?,
        val mime: String?,
        /** DocumentsContract.Document.COLUMN_FLAGS for document URIs, else null. */
        val docFlags: Int?,
        val lastModified: Long?,
    ) {
        val supportsWrite: Boolean? get() = docFlags?.let { it and DocumentsContract.Document.FLAG_SUPPORTS_WRITE != 0 }
        val supportsThumbnail: Boolean
            get() = docFlags?.let { it and DocumentsContract.Document.FLAG_SUPPORTS_THUMBNAIL != 0 } ?: false
    }

    /** Name, size and type of a content URI; fields the provider does not give are null. Never throws. */
    fun info(context: Context, uri: Uri): Info {
        val cr = context.contentResolver
        var name: String? = null
        var size: Long? = null
        try {
            cr.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val n = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (n >= 0 && !c.isNull(n)) name = c.getString(n)
                    val s = c.getColumnIndex(OpenableColumns.SIZE)
                    if (s >= 0 && !c.isNull(s)) size = c.getLong(s)
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "query failed for ${uri.authority}: $e")
        }
        var flags: Int? = null
        var modified: Long? = null
        if (isDocumentUri(context, uri)) {
            try {
                cr.query(
                    uri,
                    arrayOf(DocumentsContract.Document.COLUMN_FLAGS, DocumentsContract.Document.COLUMN_LAST_MODIFIED),
                    null, null, null,
                )?.use { c ->
                    if (c.moveToFirst()) {
                        val f = c.getColumnIndex(DocumentsContract.Document.COLUMN_FLAGS)
                        if (f >= 0 && !c.isNull(f)) flags = c.getInt(f)
                        val m = c.getColumnIndex(DocumentsContract.Document.COLUMN_LAST_MODIFIED)
                        if (m >= 0 && !c.isNull(m)) modified = c.getLong(m)
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "document query failed for ${uri.authority}: $e")
            }
        }
        val mime = try { cr.getType(uri) } catch (e: Exception) { null }
        return Info(name, size, mime, flags, modified)
    }

    fun isDocumentUri(context: Context, uri: Uri): Boolean =
        try { DocumentsContract.isDocumentUri(context, uri) } catch (e: Exception) { false }

    /** The app holds a grant for `uri` (persisted, self-granted or still owned by an activity). */
    fun hasGrant(context: Context, uri: Uri, write: Boolean): Boolean {
        val pid = Process.myPid()
        val uid = Process.myUid()
        val r = if (write) {
            context.checkUriPermission(uri, pid, uid, Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        } else {
            context.checkUriPermission(uri, pid, uid, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        return r == PackageManager.PERMISSION_GRANTED
    }

    /**
     * The app can still read `uri`: a grant, or a provider that needs none. Decided by a cheap metadata query, never by
     * opening the file (a cloud provider would start a download).
     */
    fun canRead(context: Context, uri: Uri): Boolean {
        if (hasGrant(context, uri, write = false)) return true
        return try {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { true } ?: false
        } catch (e: Exception) {
            false
        }
    }

    /** The persisted permission held for `uri`: (read, write), or null when none is. */
    fun persisted(context: Context, uri: Uri): Pair<Boolean, Boolean>? =
        context.contentResolver.persistedUriPermissions.firstOrNull { it.uri == uri }?.let { it.isReadPermission to it.isWritePermission }

    /**
     * Persists the grant an intent carried, when it is persistable. Returns (persisted, writable): write is asked for
     * first and dropped when the provider only granted read. null: nothing could be persisted.
     */
    fun persist(context: Context, uri: Uri, intentFlags: Int): Pair<Boolean, Boolean>? {
        if (intentFlags and Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION == 0) return null
        val read = intentFlags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0
        val write = intentFlags and Intent.FLAG_GRANT_WRITE_URI_PERMISSION != 0
        if (!read && !write) return null
        val cr = context.contentResolver
        if (write) {
            try {
                cr.takePersistableUriPermission(
                    uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                )
                return true to true
            } catch (e: SecurityException) {
                Log.w(TAG, "persist rw failed for ${uri.authority}: $e")
            }
        }
        run {
            try {
                cr.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                return true to false
            } catch (e: SecurityException) {
                Log.w(TAG, "persist r failed for ${uri.authority}: $e")
            }
        }
        return null
    }

    /**
     * Re-grants a grant the receiving activity holds to the app itself, so it outlives that activity (until reboot or
     * [revokeSelf]). Returns false when the provider does not allow it.
     */
    fun selfGrant(context: Context, uri: Uri, write: Boolean): Boolean {
        return try {
            if (write) {
                context.grantUriPermission(
                    context.packageName, uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                )
            } else {
                context.grantUriPermission(context.packageName, uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            hasGrant(context, uri, write)
        } catch (e: SecurityException) {
            Log.w(TAG, "self-grant failed for ${uri.authority}: $e")
            false
        }
    }

    /** Gives back a persisted permission (a row left Recent). Never throws. */
    fun release(context: Context, uri: Uri) {
        val held = persisted(context, uri) ?: return
        val cr = context.contentResolver
        try {
            when {
                held.first && held.second -> cr.releasePersistableUriPermission(
                    uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                )
                held.second -> cr.releasePersistableUriPermission(uri, Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                else -> cr.releasePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            Log.i(TAG, "released persisted grant for ${uri.authority}")
        } catch (e: Exception) {
            Log.w(TAG, "release failed for ${uri.authority}: $e")
        }
    }

    /** Ends a self-grant (a transient row left Recent). Never throws. */
    fun revokeSelf(context: Context, uri: Uri) {
        try {
            context.revokeUriPermission(
                context.packageName, uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
            )
        } catch (e: Exception) {
            Log.w(TAG, "revoke failed for ${uri.authority}: $e")
        }
    }

    /** The authority belongs to this app (its FileProvider, DocumentsProvider or any other provider). */
    fun isOwnAuthority(context: Context, authority: String?): Boolean {
        if (authority.isNullOrEmpty()) return false
        if (authority == XreroDocumentsProvider.authority(context) || authority == ShareOut.authority(context)) return true
        return try {
            context.packageManager.resolveContentProvider(authority, 0)?.packageName == context.packageName
        } catch (e: Exception) {
            false
        }
    }

    /** The label of the app behind a content authority ("Drive", "Downloads"...), for "where" lines. */
    fun sourceLabel(context: Context, authority: String?): String? {
        if (authority.isNullOrEmpty()) return null
        return try {
            val pm = context.packageManager
            val info = pm.resolveContentProvider(authority, 0) ?: return null
            info.applicationInfo.loadLabel(pm).toString()
        } catch (e: Exception) {
            null
        }
    }
}
