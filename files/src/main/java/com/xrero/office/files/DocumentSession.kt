package com.xrero.office.files

import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.util.Log
import androidx.annotation.WorkerThread
import java.io.FileInputStream
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import java.util.Collections

/** The one-time notice of plan S11 (iOS ImportedCopyNotice): edits now go to a copy in the Xrero Office folder. */
data class CopyNotice(val copy: FileRef, val reason: Reason) {
    enum class Reason {
        /** The source can only be read (WhatsApp, Gmail, a read grant): the first edit made a copy. */
        READ_ONLY_SOURCE,

        /** Writing the original failed or did not read back the same: the edits were saved in a copy instead. */
        SAVE_FAILED,
    }

    fun title(context: Context): String = context.getString(
        if (reason == Reason.READ_ONLY_SOURCE) R.string.files_copy_notice_title else R.string.files_save_fallback_title,
    )

    fun detail(context: Context): String = context.getString(
        if (reason == Reason.READ_ONLY_SOURCE) R.string.files_copy_notice_detail else R.string.files_save_fallback_detail,
    )

    fun actionLabel(context: Context): String = context.getString(R.string.files_show_in_files)

    /** Opens the system Files app at the Xrero Office folder. false when no app can show it. */
    fun showInFiles(context: Context): Boolean = XreroFiles.showInFiles(context)
}

sealed class SaveResult {
    /** Written where the document lives, read back and compared. */
    data class Saved(val ref: FileRef) : SaveResult()

    /** Written to a new copy in the Xrero Office folder; [notice] is set the first time the user must be told. */
    data class SavedAsCopy(val ref: FileRef, val notice: CopyNotice?) : SaveResult()

    /** Nothing was written (the editor still holds the document: it can be shared or saved again). */
    data class Failed(val error: Throwable) : SaveResult()
}

/**
 * One document open in the editor: where its bytes come from and where every save goes (iOS OpenDocumentModel +
 * IncomingFiles, plan S11).
 *
 * - OWN: saved in place (temp file + rename, read back).
 * - ORIGINAL: saved in place through the provider ("rwt", else "wt"), then read back and compared; when that fails the
 *   bytes are saved as a copy in the Xrero Office folder and the user is told ([CopyNotice.Reason.SAVE_FAILED]).
 *   F-050: the file's current bytes are journalled first ([SaveJournal], filesDir/xr-journal) and written back when
 *   the write fails; a save the app did not live to finish is repaired at the next open ([openInput]).
 * - READ_ONLY: never written. On the first edit ([noteEdited], or the first save) the source is copied into the Xrero
 *   Office folder ("Report.docx", "Report 2.docx"... never replacing a file) and every later save goes to the copy;
 *   the notice is returned once.
 *
 * The editor calls [openInput] to load, [noteEdited] on the engine's first "modified", [save] with the bytes the
 * converter wrote, and [close] when it leaves. All file work must run off the main thread. Thread-safe.
 */
class DocumentSession(context: Context, initial: FileRef) {
    private val app = context.applicationContext

    @Volatile
    var ref: FileRef = initial
        private set

    private var noticeGiven = false
    private var closed = false

    /** F-050: the next open found an interrupted save; its edits were kept as this copy (told on the first edit). */
    private var recovered: CopyNotice? = null

    init {
        openKeys.add(initial.key)
        RecentFiles.get(app).add(initial)
        Log.i(TAG, "session open ${initial.origin} ${initial.format.ext} place=${initial.place}")
    }

    val name: String get() = ref.name
    val format: OfficeFormat get() = ref.format
    val origin: Origin get() = ref.origin

    /** The document's bytes, to load into the editor (the caller closes the stream). */
    @WorkerThread
    fun openInput(): InputStream {
        val r = ref
        if (r.origin == Origin.ORIGINAL && r.uri != null) recoverInterruptedSave(r)
        r.file?.let { return FileInputStream(it) }
        r.staged?.let { return FileInputStream(it) }
        val uri = r.uri ?: throw FileNotFoundException("no source")
        return app.contentResolver.openInputStream(uri) ?: throw FileNotFoundException("no stream for ${uri.authority}")
    }

    /**
     * The engine reported the first edit. A READ_ONLY source is copied into the Xrero Office folder now, so the user's
     * work has a home before the first save; the notice comes back the first time (null afterwards, and for files
     * that are saved in place). Never throws: a failed copy is retried by the next save.
     */
    @WorkerThread
    @Synchronized
    fun noteEdited(): CopyNotice? {
        recovered?.let { recovered = null; if (!noticeGiven) { noticeGiven = true; return it } }
        if (ref.origin != Origin.READ_ONLY) return null
        return try {
            val bytes = openInput().use { it.readBytes() }
            promote(bytes)
            takeNotice(CopyNotice.Reason.READ_ONLY_SOURCE)
        } catch (e: Exception) {
            Log.w(TAG, "copy on first edit failed: $e")
            null
        } catch (e: OutOfMemoryError) {
            Log.w(TAG, "copy on first edit failed: $e")
            null
        }
    }

    /** Saves what the editor wrote (the document's own format). */
    @WorkerThread
    @Synchronized
    fun save(bytes: ByteArray): SaveResult {
        val r = ref
        return try {
            when (r.origin) {
                Origin.OWN -> {
                    XreroDocuments.writeAtomically(r.file ?: throw IOException("no file"), bytes)
                    XreroDocuments.notifyChanged(app)
                    SaveResult.Saved(r)
                }
                Origin.ORIGINAL -> try {
                    val uri = r.uri ?: throw IOException("no uri")
                    journal(app).save(r.key, target(app, uri), bytes)
                    SaveResult.Saved(r)
                } catch (e: Exception) {
                    Log.w(TAG, "save in place failed (${r.place}): $e")
                    promote(bytes)
                    journal(app).editsKept(r.key)
                    SaveResult.SavedAsCopy(ref, takeNotice(CopyNotice.Reason.SAVE_FAILED))
                }
                Origin.READ_ONLY -> {
                    promote(bytes)
                    SaveResult.SavedAsCopy(ref, takeNotice(CopyNotice.Reason.READ_ONLY_SOURCE))
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "save failed: $e")
            SaveResult.Failed(e)
        } catch (e: OutOfMemoryError) {
            // F-060: an Error, not an Exception: on the editor's IO thread it would end the app. The editor keeps the
            // edits and says the save failed, as for any other failed save.
            Log.e(TAG, "save failed: $e")
            SaveResult.Failed(e)
        }
    }

    /**
     * F-050: a save of this file that the app did not live to finish (journal left in filesDir/xr-journal). The
     * original is written back when the file is empty, not a whole document or cut short; the edits of that save are
     * kept as a new Xrero Office copy (listed in Recent; the user is told on the first edit). Never throws, also not
     * an OutOfMemoryError (F-060: the files are streamed, never held in memory).
     */
    @Synchronized
    private fun recoverInterruptedSave(r: FileRef) {
        try {
            val j = journal(app)
            if (!j.has(r.key)) return
            val rec = j.recover(r.key, target(app, r.uri!!)) { SaveJournal.looksWhole(r.format.ext, it) } ?: return
            Log.w(TAG, "interrupted save of ${r.place} found: ${rec.reason}")
            val edits = rec.edits ?: return
            val file = XreroDocuments.createFrom(app, r.name, r.format, edits, XreroFiles.defaultBase(app, r.kind))
            edits.delete()
            val key = XreroDocuments.keyFor(app, file) ?: return
            val copy = FileRef(key = key, name = file.name, format = r.format, origin = Origin.OWN, file = file)
            RecentFiles.get(app).add(copy, behindFirst = true)
            XreroDocuments.notifyChanged(app)
            recovered = CopyNotice(copy, CopyNotice.Reason.SAVE_FAILED)
        } catch (e: Exception) {
            Log.w(TAG, "interrupted-save recovery failed: $e")
        } catch (e: OutOfMemoryError) {
            Log.w(TAG, "interrupted-save recovery failed: $e")   // F-060: the open goes on with the file as it is
        }
    }

    /** The editor left: the document is no longer open here (its Recent row keeps it). */
    @Synchronized
    fun close() {
        if (closed) return
        closed = true
        openKeys.remove(ref.key)
        ref.staged?.parentFile?.let { if (Inbox.isInbox(app, it)) it.deleteRecursively() }
        RecentFiles.get(app).releaseUnused()
    }

    /** Writes `bytes` as a new file in the Xrero Office folder and makes it the document from now on. */
    private fun promote(bytes: ByteArray) {
        val old = ref
        val file = XreroDocuments.create(app, old.name, old.format, bytes, XreroFiles.defaultBase(app, old.kind))
        val key = XreroDocuments.keyFor(app, file) ?: throw IOException("copy outside the folder")
        val copy = FileRef(key = key, name = file.name, format = old.format, origin = Origin.OWN, file = file)
        ref = copy
        openKeys.remove(old.key)
        openKeys.add(key)
        Thumbnails.moveCaptured(app, old.key, key)
        RecentFiles.get(app).replace(old.key, copy)
        old.staged?.parentFile?.let { if (Inbox.isInbox(app, it)) it.deleteRecursively() }
        Log.i(TAG, "copy in Xrero Office: .${file.extension} (${bytes.size} B), was ${old.origin}")   // F-024: no name
    }

    private fun takeNotice(reason: CopyNotice.Reason): CopyNotice? {
        if (noticeGiven) return null
        noticeGiven = true
        return CopyNotice(ref, reason)
    }

    companion object {
        private const val TAG = "XR files"

        /** Keys of documents open in an editor now: their grants are never released. */
        private val openKeys: MutableSet<String> = Collections.synchronizedSet(HashSet())

        fun isOpen(key: String) = openKeys.contains(key)

        /** F-050: journals of saves over other apps' files (filesDir/xr-journal). */
        fun journal(context: Context) = SaveJournal(java.io.File(context.applicationContext.filesDir, "xr-journal"))

        /**
         * The user's file behind [uri] as a [SaveJournal.Target]: read, and the verified truncating write. F-060: the
         * journal streams it ([SaveJournal.Target.open], [SaveJournal.Target.writeFile]), never reading it whole.
         */
        fun target(context: Context, uri: Uri) = object : SaveJournal.Target {
            override fun read(): ByteArray = open().use { it.readBytes() }

            override fun open(): InputStream = context.contentResolver.openInputStream(uri)
                ?: throw IOException("no stream for ${uri.authority}")

            override fun write(bytes: ByteArray) = writeVerified(context, uri, bytes)

            override fun writeFile(file: java.io.File) = writeVerifiedFrom(context, uri, file)
        }

        /**
         * Writes `bytes` into another app's file and reads them back ("rwt", else "wt": a plain "w" never truncates,
         * so a shorter document would keep the old tail). Throws when the provider refuses or the bytes differ.
         */
        @WorkerThread
        fun writeVerified(context: Context, uri: Uri, bytes: ByteArray) {
            val cr = context.contentResolver
            val pfd = openTruncating(context, uri)
            ParcelFileDescriptor.AutoCloseOutputStream(pfd).use { out ->
                out.write(bytes)
                out.flush()
                try { pfd.fileDescriptor.sync() } catch (_: Exception) { /* a pipe: the read-back decides */ }
            }
            VerifiedWrite.verify(bytes) { cr.openInputStream(uri) }
        }

        /**
         * F-060: [writeVerified] of the bytes of [src], streamed (the original written back by [SaveJournal]): the
         * read-back is compared by size and SHA-256, never held in memory.
         */
        @WorkerThread
        fun writeVerifiedFrom(context: Context, uri: Uri, src: java.io.File) {
            val cr = context.contentResolver
            val pfd = openTruncating(context, uri)
            ParcelFileDescriptor.AutoCloseOutputStream(pfd).use { out ->
                FileInputStream(src).use { it.copyTo(out, 64 * 1024) }
                out.flush()
                try { pfd.fileDescriptor.sync() } catch (_: Exception) { /* a pipe: the read-back decides */ }
            }
            val (wantSize, wantHash) = FileInputStream(src).use { VerifiedWrite.digest(it) }
            val (size, hash) = (cr.openInputStream(uri) ?: throw IOException("no input stream for verify")).use { VerifiedWrite.digest(it) }
            if (size != wantSize || !hash.contentEquals(wantHash)) throw VerifiedWrite.Mismatch(wantSize.toInt(), size)
        }

        /** "rwt", else "wt": a plain "w" never truncates, so a shorter document would keep the old tail. */
        private fun openTruncating(context: Context, uri: Uri): ParcelFileDescriptor {
            val cr = context.contentResolver
            var opened: ParcelFileDescriptor? = null
            var lastError: Exception? = null
            for (mode in arrayOf("rwt", "wt")) {
                try {
                    opened = cr.openFileDescriptor(uri, mode)
                    if (opened != null) break
                } catch (e: FileNotFoundException) {
                    lastError = e
                } catch (e: IllegalArgumentException) {
                    lastError = e
                } catch (e: UnsupportedOperationException) {
                    lastError = e
                }
            }
            return opened ?: throw IOException("provider refused writing", lastError)
        }
    }
}

/** Save As / Export through the system "save to" screen (ACTION_CREATE_DOCUMENT): see [CreateOfficeDocument]. */
object SafSave {
    private const val TAG = "XR files"

    /**
     * Writes a copy the editor converted (`bytes`, in `format`) to the place the user picked, keeps access to it and
     * lists it in Recent right after the open document. The open document itself is unchanged (iOS "Save a copy as").
     * A copy in a format the app does not open (.odt, .rtf, templates...: [OfficeFormats.openable]) is written but not
     * listed: a tap on its row could not open it.
     */
    @WorkerThread
    fun writeCopy(context: Context, picked: PickedDocument, format: OfficeFormat, bytes: ByteArray): SaveResult {
        val app = context.applicationContext
        return try {
            val uri = picked.uri
            val own = XreroDocumentsProvider.fileForUri(app, uri)
            val ref = if (own != null) {
                XreroDocuments.writeAtomically(own, bytes)
                XreroDocuments.notifyChanged(app)
                val key = XreroDocuments.keyFor(app, own) ?: throw IOException("not in the folder")
                FileRef(key = key, name = own.name, format = format, origin = Origin.OWN, file = own.canonicalFile)
            } else {
                val kept = UriAccess.persist(app, uri, picked.flags)
                if (kept == null) UriAccess.selfGrant(app, uri, write = true)
                DocumentSession.writeVerified(app, uri, bytes)
                val info = UriAccess.info(app, uri)
                val name = FileNames.withExtension(
                    FileNames.clean(info.name ?: uri.lastPathSegment.orEmpty(), XreroFiles.defaultBase(app, format.kind)),
                    format,
                )
                FileRef(
                    key = uri.toString(), name = name, format = format, origin = Origin.ORIGINAL, uri = uri,
                    persisted = kept?.first == true, place = uri.authority.orEmpty(),
                )
            }
            if (format in OfficeFormats.openable) RecentFiles.get(app).add(ref, behindFirst = true)
            Log.i(TAG, "saved a copy as .${format.ext} at ${ref.place}")
            SaveResult.Saved(ref)
        } catch (e: Exception) {
            Log.e(TAG, "save a copy failed: $e")
            SaveResult.Failed(e)
        }
    }

    /** The folder the "save to" screen opens in: Xrero Office. */
    fun initialLocation(context: Context): Uri =
        DocumentsContract.buildDocumentUri(XreroDocumentsProvider.authority(context), XreroDocumentsProvider.ROOT_DOC_ID)
}
