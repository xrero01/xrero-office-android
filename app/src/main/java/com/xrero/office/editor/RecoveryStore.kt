package com.xrero.office.editor

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest

/**
 * F-002: the unsaved edits of one open document, on disk, so that they outlive the process. The app can be ended at
 * any moment after it leaves the screen (a Recents swipe ends it ~16 ms after onDestroy, the low-memory killer, "kill
 * 1 s after Home"), and a full save takes 1.6 - 2.5 s and blocks the editor's input while it runs - so when the screen
 * loses the front the page hands over its own document bytes (Editor.bin from asc_nativeGetFile3, no conversion:
 * a few ms) and they are kept here. The editor opened on the same document again reopens them (EditorEngine.load,
 * xr-bridge-android.js cfg.restore) instead of the older file; a save that wrote everything they hold removes them.
 *
 *   filesDir/xr-recovery/<id>/doc-<n>.bin    the editor's bytes (a new name each time: the old one stays valid until
 *                                            the meta names the new one)
 *                         media/<m-...>      the document's pictures (the routes' /media/ map), written once
 *                         meta.json          written LAST (tmp + rename; every file is flushed to the storage only
 *                                            after it - a kill in the flush keeps the new snapshot): {v, keys, name,
 *                                            savedAt, seq, bin, binSize, media:[{name, file}], stamp:[length, lastModified] | null}
 *
 * The keys name the document the way an editor is opened again after the process died ("file:<absolute path>" from
 * the intent's file, "uri:<content uri>"); the stamp is the file's length + time when the snapshot was taken (or when
 * this app's own save wrote the file after it): a snapshot whose file changed since (another app, a restore from a
 * backup) is stale and dropped. Snapshots older than [MAX_AGE_MS] are dropped. A content:// document has no stamp.
 *
 * Every method runs on the engine's single IO thread, in the order the page made the snapshots and saves
 * ([EditorEngine] numbers them: "capture order").
 */
internal class RecoveryStore(base: File, private val keys: List<String>) {

    class Stamp(val length: Long, val modified: Long)

    /** a snapshot found for reopening */
    class Found(val bin: File, val binSize: Long, val media: Map<String, ByteArray>, val savedAt: Long)

    private val root = File(base, DIR)
    private var home = File(root, id(keys.first()))

    /** the capture order of the snapshot on disk (0 = reopened from a snapshot), -1 = none from this editor */
    private var order = -1L

    /**
     * The snapshot of this document, when there is a complete one whose file is unchanged since ([stamp] = the file
     * now; null for a content:// document). Stale, broken and old snapshots are removed here. [notes] gets one line
     * per thing done, for the editor log.
     */
    fun find(stamp: Stamp?, isFile: Boolean, now: Long, notes: MutableList<String>): Found? {
        val dirs = root.listFiles()?.filter { it.isDirectory } ?: return null
        var found: Found? = null
        for (dir in dirs) {
            val meta = readMeta(dir)
            val savedAt = meta?.optLong("savedAt", 0L) ?: 0L
            if (meta == null || now - savedAt > MAX_AGE_MS || savedAt > now + MAX_AGE_MS) {
                // no meta = an unfinished first write; a month old = nobody comes back for it
                if (meta != null || dir.lastModified() < now - MAX_AGE_MS) {
                    dir.deleteRecursively()
                    notes += "recovery: removed ${if (meta == null) "an unfinished" else "an old"} snapshot (${dir.name})"
                }
                continue
            }
            if (found != null || !names(meta).any { it in keys }) continue
            val why = unusable(dir, meta, stamp, isFile)
            if (why != null) {
                dir.deleteRecursively()
                notes += "recovery: snapshot not reopened, $why"
                continue
            }
            val list = meta.optJSONArray("media") ?: JSONArray()
            val media = LinkedHashMap<String, ByteArray>()
            for (i in 0 until list.length()) {
                val m = list.optJSONObject(i) ?: continue
                media[m.optString("name")] = File(File(dir, MEDIA), m.optString("file")).readBytes()
            }
            home = dir
            found = Found(File(dir, meta.optString("bin")), meta.optLong("binSize"), media, savedAt)
        }
        return found
    }

    private fun unusable(dir: File, meta: JSONObject, stamp: Stamp?, isFile: Boolean): String? {
        val bin = File(dir, meta.optString("bin"))
        if (!bin.isFile || bin.length() != meta.optLong("binSize", -1L)) return "its bytes are incomplete"
        val list = meta.optJSONArray("media") ?: JSONArray()
        for (i in 0 until list.length()) {
            val m = list.optJSONObject(i) ?: return "a picture entry is unreadable"
            if (!File(File(dir, MEDIA), m.optString("file")).isFile) return "a picture is missing"
        }
        val was = meta.optJSONArray("stamp")
        if (isFile) {
            if (stamp == null) return "the document file is gone"
            if (was == null || was.optLong(0) != stamp.length || was.optLong(1) != stamp.modified) {
                return "the document file changed since (stale)"
            }
        }
        return null
    }

    /** The editor reopened the snapshot it found: until a save writes the file, that snapshot is the newest state. */
    fun reopened() {
        order = 0
    }

    /**
     * Keeps [bin] (the page's own bytes, capture [captureOrder]) with the document's pictures, replacing the previous
     * snapshot only once the new one is complete.
     */
    fun write(captureOrder: Long, name: String, bin: ByteArray, media: Map<String, ByteArray>, stamp: Stamp?) {
        home.mkdirs()
        val old = readMeta(home)
        val seq = (old?.optInt("seq", 0) ?: 0) + 1
        val binName = "doc-$seq.bin"
        // F-002 part 2b (round 8, repair 1): every file is written and renamed into place FIRST, the meta last, and only
        // then flushed to the storage. A process killed after the meta's rename keeps the new snapshot: write() hands
        // the bytes to the kernel, which keeps them when the process ends. The flush (fsync, 238 - 988 ms on the CI
        // tablet while the app leaves the screen, diag run 50053306779) only guards against a power cut; done first,
        // as before, a kill ~1 s after Home came in the middle of it and found no meta naming the new bytes (tablet
        // run 50047357941: doc-1.bin.tmp complete, typed text lost). After a power cut in between, find() checks the
        // bytes' size against the meta and drops an incomplete snapshot; the document opens from its file.
        val written = ArrayList<File>()
        written += writeFully(File(home, binName), bin)
        val mediaDir = File(home, MEDIA)
        val list = JSONArray()
        val kept = HashSet<String>()
        for ((k, v) in media) {
            val file = "m-" + id(k).take(32)
            val f = File(mediaDir, file)
            if (!f.isFile || f.length() != v.size.toLong()) {
                mediaDir.mkdirs()
                written += writeFully(f, v)
            }
            kept += file
            list.put(JSONObject().put("name", k).put("file", file))
        }
        val meta = JSONObject()
            .put("v", 1)
            .put("keys", JSONArray(keys))
            .put("name", name)
            .put("savedAt", System.currentTimeMillis())
            .put("seq", seq)
            .put("bin", binName)
            .put("binSize", bin.size.toLong())
            .put("media", list)
            .put("stamp", stamp?.let { JSONArray().put(it.length).put(it.modified) } ?: JSONObject.NULL)
        written += writeFully(File(home, META), meta.toString().toByteArray(Charsets.UTF_8))
        for (f in written) FileOutputStream(f, true).use { flushToStorage(it) }
        // only now the previous bytes and pictures no longer named go: the meta on disk always names complete files
        home.listFiles()?.forEach { if (it.isFile && it.name.startsWith("doc-") && it.name != binName) it.delete() }
        mediaDir.listFiles()?.forEach { if (it.name !in kept) it.delete() }
        order = captureOrder
    }

    /**
     * This app's save of capture [captureOrder] wrote the document file (now [stamp]): a snapshot taken before that
     * capture holds nothing the file does not - it goes; a later one keeps the edits made since, and the file's new
     * stamp. Returns a line for the editor log, or null.
     */
    fun afterSave(captureOrder: Long, stamp: Stamp?): String? {
        if (order < 0) return null
        if (captureOrder > order) {
            remove()
            return "recovery: snapshot removed, the file holds everything it held"
        }
        val meta = readMeta(home) ?: return null
        meta.put("stamp", stamp?.let { JSONArray().put(it.length).put(it.modified) } ?: JSONObject.NULL)
        val m = writeFully(File(home, META), meta.toString().toByteArray(Charsets.UTF_8))
        FileOutputStream(m, true).use { flushToStorage(it) }
        return "recovery: snapshot kept (edits made after the save began), stamped with the file as written"
    }

    /** No unsaved edits any more (the page says the document equals its file): the snapshot goes. */
    fun remove() {
        if (home.exists()) home.deleteRecursively()
        order = -1
    }

    private fun readMeta(dir: File): JSONObject? {
        val f = File(dir, META)
        if (!f.isFile) return null
        return try {
            JSONObject(f.readText(Charsets.UTF_8))
        } catch (e: JSONException) {
            null
        } catch (e: IOException) {
            null
        }
    }

    private fun names(meta: JSONObject): List<String> {
        val a = meta.optJSONArray("keys") ?: return emptyList()
        return (0 until a.length()).map { a.optString(it) }
    }

    companion object {
        const val DIR = "xr-recovery"
        private const val META = "meta.json"
        private const val MEDIA = "media"
        /** a snapshot nobody reopened within 30 days is removed */
        const val MAX_AGE_MS = 30L * 24 * 60 * 60 * 1000

        /**
         * Whether an editor keeps snapshots of a document at all: a Word document, a spreadsheet or a presentation that
         * is a FILE (the app's own documents, the direct ways in). A file's length + time tell whether it changed since
         * a snapshot ([find] drops a stale one); a content:// document has no such stamp, so its snapshot could
         * silently bring an old version back over a newer one made elsewhere (a cloud document edited on another
         * device) and the next ON_STOP save would write it there. Spreadsheets and presentations since F-002 part 2b
         * (round 7): the page's snapshot and reopen path is the same for the three editors (Editor.bin XLSY / PPTY,
         * asc_nativeGetFile3, xr-bridge-android.js cfg.restore), proven by LifecycleKillTest b5 / b6 - before, their
         * edits not yet written by the ON_STOP save were lost when the process ended ~1 s after Home. PDFs and
         * content:// documents keep the ON_STOP save alone, as before.
         */
        fun eligible(file: File?, kind: OfficeKind): Boolean = file != null && kind != OfficeKind.PDF

        /** the names an editor of [doc] is found by again after the process died (none: no snapshots for it) */
        fun keysOf(doc: EditorDocument): List<String> =
            listOfNotNull(doc.file?.let { "file:" + it.absolutePath }, doc.uri?.let { "uri:$it" })

        fun stampOf(f: File): Stamp? = if (f.isFile) Stamp(f.length(), f.lastModified()) else null

        private fun id(key: String): String =
            MessageDigest.getInstance("SHA-256").digest(key.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }.take(40)

        /** the flush of a written file to the storage (fsync); replaced by unit tests to end the "process" there */
        @Volatile
        internal var flushToStorage: (FileOutputStream) -> Unit = { it.fd.sync() }

        /**
         * [bytes] into [f] through a temporary file renamed over it; returns [f]. Not flushed to the storage here:
         * [write] flushes every file once all of them are in place (see there).
         */
        private fun writeFully(f: File, bytes: ByteArray): File {
            val tmp = File(f.parentFile, f.name + ".tmp")
            FileOutputStream(tmp).use { out ->
                out.write(bytes)
                out.flush()
            }
            if (!tmp.renameTo(f)) {
                f.delete()
                if (!tmp.renameTo(f)) throw IOException("cannot rename ${tmp.name}")
            }
            return f
        }
    }
}
