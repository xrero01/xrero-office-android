package com.xrero.office.home

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Process
import android.provider.OpenableColumns
import android.util.Log
import androidx.core.content.FileProvider
import com.xrero.office.templates.GalleryTemplate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.Locale

/**
 * The self-contained [HomeFiles] of this branch.
 *
 * * The app's own folder is `files/Documents` (the files layer shows it as the "Xrero Office" root of the system
 *   picker). New files and template copies are written there atomically (temp file + rename).
 * * Blanks and templates are read from the editors asset pack (`web/templates/...`, scripts/assemble_web.sh): the
 *   Arabic blanks are Xrero's right-to-left ones (Cairo, ar-AE).
 * * Recent lives in no-backup storage (a restored list could never reopen another app's file), newest first, at
 *   most [LIMIT] rows. Picked files keep a persisted URI permission; a row that leaves the list gives it back. A file
 *   opened with "Open with" from another app keeps its row while the app still holds its grant (until a reboot).
 */
class LocalHomeFiles(
    context: Context,
    /** Reads a bundled file under `web/` (the asset pack); tests read the repo's own copies. */
    private val assets: (String) -> InputStream = { path -> context.applicationContext.assets.open(path) },
    private val clock: () -> Long = System::currentTimeMillis,
) : HomeFiles {
    private val app = context.applicationContext
    private val folder = File(app.filesDir, FOLDER)
    private val store = File(app.noBackupFilesDir, "xr-home-recents.json")
    private val lock = Any()
    private val items = MutableStateFlow(load())

    override val recents: StateFlow<List<RecentEntry>> = items
    override val canShowInFiles: Boolean = false

    /** The app's own documents folder. */
    fun documentsFolder(): File = folder.also { if (!it.isDirectory) it.mkdirs() }

    override suspend fun createBlank(kind: FileKind, arabic: Boolean, baseName: String): OpenableFile? =
        withContext(Dispatchers.IO) {
            val path = "web/templates/${if (arabic) "ar" else "en"}/new.${kind.ext}"
            create(path, baseName, kind)
        }

    override suspend fun createFromTemplate(template: GalleryTemplate, lang: String): OpenableFile? =
        withContext(Dispatchers.IO) {
            create("web/templates/" + template.file(lang), template.name(lang), template.kind)
        }

    private fun create(assetPath: String, baseName: String, kind: FileKind): OpenableFile? {
        val bytes = try {
            assets(assetPath).use { it.readBytes() }
        } catch (e: IOException) {
            Log.w(TAG, "no bundled file $assetPath: $e")
            return null
        }
        if (bytes.isEmpty()) return null
        return try {
            val file = synchronized(lock) {
                val f = freeFile(documentsFolder(), cleanBase(baseName, kind), kind.ext)
                writeAtomically(f, bytes)
                f
            }
            Log.i(TAG, "created .${file.extension} (${bytes.size} B)")   // F-024: never the name in a release log
            OpenableFile(Uri.fromFile(file), file.name, kind)
        } catch (e: IOException) {
            Log.w(TAG, "create failed: $e")
            null
        }
    }

    override suspend fun accept(uri: Uri): OpenableFile? = withContext(Dispatchers.IO) {
        val resolver = app.contentResolver
        val rw = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        try {
            resolver.takePersistableUriPermission(uri, rw)
        } catch (e: SecurityException) {
            try {
                resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } catch (e2: SecurityException) {
                Log.i(TAG, "no persistable grant for a picked file (it opens this time only)")
            }
        }
        var name: String? = null
        try {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst() && !c.isNull(0)) name = c.getString(0)
            }
        } catch (e: RuntimeException) {
            Log.w(TAG, "picked file name unreadable: $e")
        }
        val mime = try { resolver.getType(uri) } catch (e: RuntimeException) { null }
        val kind = FileKind.of(name, mime)
        if (kind == null) {
            Log.i(TAG, "picked file of an unsupported type ($mime)")
            return@withContext null
        }
        val display = name?.takeIf { it.isNotBlank() } ?: ("document." + kind.ext)
        OpenableFile(uri, display, kind)
    }

    override suspend fun resolve(entry: RecentEntry): OpenableFile? = withContext(Dispatchers.IO) {
        if (entry.own) {
            val f = File(documentsFolder(), entry.key.removePrefix(OWN))
            return@withContext if (f.isFile) OpenableFile(Uri.fromFile(f), f.name, entry.kind) else null
        }
        val uri = Uri.parse(entry.key)
        val readable = try {
            app.contentResolver.openFileDescriptor(uri, "r")?.use { true } ?: false
        } catch (e: Exception) {
            false
        }
        if (readable) OpenableFile(uri, entry.name, entry.kind) else null
    }

    override fun touch(file: OpenableFile) {
        val own = file.uri.scheme == "file"
        val key = if (own) OWN + (file.uri.lastPathSegment ?: file.name) else file.uri.toString()
        synchronized(lock) {
            val list = items.value.filter { it.key != key }.toMutableList()
            list.add(0, RecentEntry(key, file.name, file.kind, clock(), own))
            commit(list)
        }
    }

    override fun remove(entry: RecentEntry): Int = synchronized(lock) {
        val list = items.value.toMutableList()
        val i = list.indexOfFirst { it.key == entry.key }
        if (i >= 0) {
            list.removeAt(i)
            // Undo may bring the row back: its permission is given back only at the next change of the list
            if (!entry.own) removedPending += entry.key
            commit(list, releaseDropped = false)
        }
        i
    }

    override fun restore(entry: RecentEntry, index: Int) {
        synchronized(lock) {
            removedPending -= entry.key
            val list = items.value.filter { it.key != entry.key }.toMutableList()
            list.add(index.coerceIn(0, list.size), entry)
            commit(list)
        }
    }

    override suspend fun refresh() = withContext(Dispatchers.IO) {
        val held = try {
            app.contentResolver.persistedUriPermissions.map { it.uri.toString() }.toHashSet()
        } catch (e: RuntimeException) {
            emptySet()
        }
        // asked outside the lock: a held-grant row asks its provider once (an IPC), never while touch / remove wait
        val asked = items.value
        val gone = asked.filterNot { e ->
            if (e.own) File(documentsFolder(), e.key.removePrefix(OWN)).isFile
            else e.key in held || (granted(e.key) && !providerSaysGone(e.key))
        }.map { it.key }.toHashSet()
        synchronized(lock) {
            // only rows found unreachable leave; a row touched meanwhile was not asked about and stays
            val keep = items.value.filter { e -> e.key !in gone || asked.none { it === e } }
            if (keep.size != items.value.size) {
                Log.i(TAG, "recent: ${items.value.size - keep.size} row(s) no longer reachable")
                commit(keep)
            }
        }
    }

    override fun shareIntent(entry: RecentEntry): Intent? {
        val uri = if (entry.own) {
            val f = File(documentsFolder(), entry.key.removePrefix(OWN))
            if (!f.isFile) return null
            try {
                FileProvider.getUriForFile(app, app.packageName + AUTHORITY_SUFFIX, f)
            } catch (e: IllegalArgumentException) {
                Log.w(TAG, "share: $e")
                return null
            }
        } else {
            Uri.parse(entry.key)
        }
        val send = Intent(Intent.ACTION_SEND)
            .setType(entry.kind.mime)
            .putExtra(Intent.EXTRA_STREAM, uri)
            .putExtra(Intent.EXTRA_TITLE, entry.name)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        send.clipData = ClipData.newUri(app.contentResolver, entry.name, uri)
        return Intent.createChooser(send, null).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }

    override fun showInFiles(context: Context, entry: RecentEntry): Boolean = false

    // ---- plumbing

    /**
     * The app still holds a grant to read another app's file that has no persisted permission: a file handed over with
     * "Open with" (Downloads, the Files app, WhatsApp...), whose grant was not persistable and which the files layer
     * re-granted to the app itself (XreroFiles.accept). That grant lasts until a reboot or a force-stop, or until the
     * files layer gives it back (its row left its Recent, or the document moved to a copy); the files layer's Recent
     * keeps its own row of the file by the same grant (RecentFiles / UriAccess.canRead). Never opens the file.
     */
    private fun granted(key: String): Boolean = try {
        app.checkUriPermission(Uri.parse(key), Process.myPid(), Process.myUid(), Intent.FLAG_GRANT_READ_URI_PERMISSION) ==
            PackageManager.PERMISSION_GRANTED
    } catch (e: RuntimeException) {
        false
    }

    /**
     * The provider of a held-grant row answers that it no longer has the file: an empty result for the row. That
     * grant check also says "granted" for every URI of an exported provider that asks for no read permission, so
     * without this a file the other app deleted stayed in Recent and could not be opened. Only a clear "no such row"
     * counts: no answer (null), an error or a provider that cannot be reached keep the row, as before. Asks for the
     * name only, never opens the file.
     */
    private fun providerSaysGone(key: String): Boolean = try {
        app.contentResolver.query(Uri.parse(key), arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { it.count == 0 } ?: false
    } catch (e: Exception) {
        false
    }

    /** Picked files removed from Recent whose permission is kept until Undo is no longer possible. */
    private val removedPending = mutableSetOf<String>()

    private fun commit(list: List<RecentEntry>, releaseDropped: Boolean = true) {
        val kept = list.take(LIMIT)
        val keptKeys = kept.map { it.key }.toHashSet()
        val dropped = items.value.filter { !it.own && it.key !in keptKeys }.map { it.key }
        items.value = kept
        save(kept)
        if (!releaseDropped) return
        // a picked file that left the list gives its persisted permission back (Android caps them at 512)
        val release = (dropped + removedPending).filter { it !in keptKeys }.toSet()
        removedPending.clear()
        for (key in release) {
            try {
                app.contentResolver.releasePersistableUriPermission(
                    Uri.parse(key),
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                )
            } catch (e: SecurityException) {
                // only a read grant was held, or none: nothing to give back
            }
        }
    }

    private fun load(): List<RecentEntry> = try {
        if (!store.isFile) {
            emptyList()
        } else {
            val arr = JSONArray(store.readText(Charsets.UTF_8))
            (0 until arr.length()).mapNotNull { i ->
                val o = arr.optJSONObject(i) ?: return@mapNotNull null
                val kind = FileKind.byId(o.optString("kind")) ?: return@mapNotNull null
                RecentEntry(o.optString("key"), o.optString("name"), kind, o.optLong("openedAt"), o.optBoolean("own"))
                    .takeIf { it.key.isNotEmpty() && it.name.isNotEmpty() }
            }
        }
    } catch (e: Exception) {
        Log.w(TAG, "recent list unreadable: $e")
        emptyList()
    }

    private fun save(list: List<RecentEntry>) {
        val arr = JSONArray()
        for (e in list) {
            arr.put(
                JSONObject().put("key", e.key).put("name", e.name).put("kind", e.kind.id)
                    .put("openedAt", e.openedAt).put("own", e.own),
            )
        }
        try {
            store.parentFile?.mkdirs()
            writeAtomically(store, arr.toString().toByteArray(Charsets.UTF_8))
        } catch (e: IOException) {
            Log.w(TAG, "recent list not saved: $e")
        }
    }

    companion object {
        private const val TAG = "XR home"
        const val FOLDER = "Documents"
        const val LIMIT = 20
        private const val OWN = "own:"
        /** The FileProvider authority of the ui module's manifest: `${applicationId}.ui.files`. */
        const val AUTHORITY_SUFFIX = ".ui.files"

        @Volatile
        private var instance: LocalHomeFiles? = null

        /** The app's one Recent list and folder. */
        fun get(context: Context): LocalHomeFiles =
            instance ?: synchronized(this) { instance ?: LocalHomeFiles(context).also { instance = it } }

        /** "<base>.<ext>", or "<base> 2.<ext>", "<base> 3.<ext>"... when taken (case-insensitive). */
        fun freeFile(folder: File, base: String, ext: String): File {
            val taken = (folder.list() ?: emptyArray()).map { it.lowercase(Locale.ROOT) }.toHashSet()
            var name = "$base.$ext"
            var n = 2
            while (name.lowercase(Locale.ROOT) in taken) {
                name = "$base $n.$ext"
                n++
            }
            return File(folder, name)
        }

        /** A file name base without path separators or characters other apps' pickers refuse. */
        fun cleanBase(base: String, kind: FileKind): String {
            val cleaned = base.replace(Regex("[\\\\/:*?\"<>|\\u0000-\\u001F]"), " ").trim().trimEnd('.')
            return cleaned.ifEmpty { kind.id }.take(120)
        }

        fun writeAtomically(target: File, bytes: ByteArray) {
            val parent = target.parentFile ?: throw IOException("no folder for $target")
            val tmp = File(parent, ".${target.name}.tmp")
            tmp.outputStream().use { out ->
                out.write(bytes)
                out.fd.sync()
            }
            if (!tmp.renameTo(target)) {
                tmp.delete()
                throw IOException("rename failed: ${target.name}")
            }
        }
    }
}
