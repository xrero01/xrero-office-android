package com.xrero.office.files

import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.annotation.WorkerThread
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.File
import java.io.IOException

/**
 * Recently opened files (iOS RecentFiles), newest first, at most [LIMIT].
 *
 * Other apps' files are reopened through the URI permission the app keeps for them: a persisted one (system picker,
 * persistable grants: survives reboot) or a self-grant (ends at reboot). A row whose file or access is gone leaves the
 * list at the next [refresh]. A row that leaves the list gives its permission back, unless the document is open.
 * Stored in no-backup storage: grants are not restored on another device, so restored rows could never reopen.
 */
class RecentFiles private constructor(context: Context) {
    private val app = context.applicationContext
    private val store = File(app.noBackupFilesDir, "xr-recents.txt")
    private val _items = MutableStateFlow(load())

    /** The rows, newest first (observe from Home). */
    val items: StateFlow<List<RecentItem>> = _items

    /** Lists `ref` first (or right after the first row: a copy made from the open document). */
    @Synchronized
    fun add(ref: FileRef, behindFirst: Boolean = false) {
        if (ref.staged != null) return             // an app-private copy of a source the app cannot reopen
        val list = _items.value.filter { it.key != ref.key }.toMutableList()
        list.add(if (behindFirst) minOf(1, list.size) else 0, ref.toRecent())
        commit(list)
    }

    /** The open document now lives elsewhere (copy on first edit, rename): its row points there, same position. */
    @Synchronized
    fun replace(oldKey: String, ref: FileRef) {
        val list = _items.value.toMutableList()
        val i = list.indexOfFirst { it.key == oldKey }
        val row = ref.toRecent(list.getOrNull(i)?.openedAt ?: System.currentTimeMillis())
        if (i < 0) {
            list.removeAll { it.key == ref.key }
            list.add(0, row)
        } else {
            list[i] = row
            val dup = list.withIndex().filter { it.value.key == ref.key && it.index != i }.map { it.index }
            dup.reversed().forEach { list.removeAt(it) }
        }
        commit(list, gone = listOfNotNull(oldKey.takeIf { k -> list.none { it.key == k } }))
    }

    /** "Remove from Recent": the file itself is not touched. */
    @Synchronized
    fun remove(key: String) {
        val list = _items.value.filter { it.key != key }
        commit(list, gone = listOf(key))
    }

    /** A file of the Xrero Office folder was renamed in the system Files app. */
    @Synchronized
    fun renamedOwn(oldKey: String, newKey: String, newName: String) {
        val list = _items.value.map { if (it.key == oldKey) it.copy(key = newKey, name = newName) else it }
        commit(list)
    }

    /**
     * Drops rows whose file is gone or can no longer be read (a deleted file, a revoked grant, a self-grant after a
     * reboot), and gives back persisted permissions no row needs. Cheap: metadata queries only.
     */
    @WorkerThread
    @Synchronized
    fun refresh(): List<RecentItem> {
        val list = _items.value
        val keep = list.filter { accessible(it) }
        val gone = list.filter { it !in keep }.map { it.key }
        if (gone.isNotEmpty()) Log.i(TAG, "recent: ${gone.size} row(s) no longer reachable")
        commit(keep, gone = gone)
        releaseUnused()
        return keep
    }

    /** The row's file as a document to open, or null when it is gone or unreachable. */
    @WorkerThread
    fun resolve(item: RecentItem): FileRef? {
        if (item.isOwn) {
            val f = XreroDocuments.fileForKey(app, item.key) ?: return null
            return if (f.isFile) XreroFiles.ownRef(app, f) else null
        }
        val uri = Uri.parse(item.key)
        if (!UriAccess.canRead(app, uri)) return null
        val held = UriAccess.persisted(app, uri)
        val canWrite = item.writable && (held?.second == true || UriAccess.hasGrant(app, uri, write = true))
        val info = UriAccess.info(app, uri)
        val format = OfficeFormats.detect(info.name ?: item.name, info.mime ?: item.mime) ?: return null
        val name = info.name?.let {
            FileNames.withExtension(FileNames.clean(it, XreroFiles.defaultBase(app, format.kind)), format)
        } ?: item.name
        return FileRef(
            key = item.key, name = name, format = format,
            origin = if (canWrite) Origin.ORIGINAL else Origin.READ_ONLY,
            uri = uri, persisted = held != null, place = item.place,
        )
    }

    /**
     * Persisted permissions not backing a row or an open document go back (Android caps them at 512). One persisted
     * in the last minute is left alone: it belongs to a file being handed over right now.
     */
    @Synchronized
    fun releaseUnused() {
        val keys = _items.value.map { it.key }.toHashSet()
        val recent = System.currentTimeMillis() - 60_000
        for (p in app.contentResolver.persistedUriPermissions) {
            val k = p.uri.toString()
            if (k !in keys && !DocumentSession.isOpen(k) && p.persistedTime < recent) UriAccess.release(app, p.uri)
        }
    }

    private fun accessible(item: RecentItem): Boolean {
        if (item.isOwn) return XreroDocuments.fileForKey(app, item.key)?.isFile == true
        return UriAccess.canRead(app, Uri.parse(item.key))
    }

    private fun commit(list: List<RecentItem>, gone: List<String> = emptyList()) {
        val kept = list.take(LIMIT)
        val dropped = gone + list.drop(LIMIT).map { it.key }
        _items.value = kept
        save(kept)
        val keptKeys = kept.map { it.key }.toHashSet()
        for (k in dropped.distinct()) {
            if (k in keptKeys || DocumentSession.isOpen(k) || k.startsWith(RecentItem.OWN_PREFIX)) continue
            val uri = Uri.parse(k)
            UriAccess.release(app, uri)
            UriAccess.revokeSelf(app, uri)
            Thumbnails.forgetCaptured(app, k)
        }
    }

    private fun load(): List<RecentItem> = try {
        if (store.isFile) RecentCodec.decode(store.readText(Charsets.UTF_8)) else emptyList()
    } catch (e: IOException) {
        Log.w(TAG, "recent list unreadable: $e")
        emptyList()
    }

    private fun save(list: List<RecentItem>) {
        try {
            XreroDocuments.writeAtomically(store, RecentCodec.encode(list).toByteArray(Charsets.UTF_8))
        } catch (e: IOException) {
            Log.w(TAG, "recent list not saved: $e")
        }
    }

    companion object {
        private const val TAG = "XR files"
        const val LIMIT = 20

        @Volatile
        private var instance: RecentFiles? = null

        fun get(context: Context): RecentFiles =
            instance ?: synchronized(this) { instance ?: RecentFiles(context).also { instance = it } }

        /** A new instance read from disk, as after a process restart (tests: "reboot simulation"). */
        fun reloadFromDisk(context: Context): RecentFiles = synchronized(this) {
            RecentFiles(context).also { instance = it }
        }
    }
}
