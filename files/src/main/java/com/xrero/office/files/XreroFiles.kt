package com.xrero.office.files

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.provider.DocumentsContract
import android.util.Log
import androidx.annotation.MainThread
import androidx.annotation.WorkerThread
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.io.File

/** Opens editors for the files layer (implemented by the editor / Home code: feat/engine, feat/ui). */
fun interface DocumentLauncher {
    /** Called on the main thread, only when signed in: open `request.file` in the editor (see [DocumentSession]). */
    fun open(request: OpenRequest)
}

/**
 * The files layer's entry points (port of iOS DocumentOpener + IncomingFiles).
 *
 * Wiring (Application.onCreate):  XreroFiles.install(this, accountGate)
 * Home, while it is shown:        XreroFiles.attachLauncher(launcher) / detachLauncher(launcher)
 *
 * Every way a document opens (Open in / Share from another app, Browse, Recent, a new file) becomes an [OpenRequest]
 * that waits behind the account wall: it is delivered to the launcher only while signed in; the newest request
 * replaces an older waiting one (iOS: "one request per window, the newest wins").
 */
object XreroFiles {
    private const val TAG = "XR files"

    @Volatile
    private var gate: AccountGate = AccountGate.Closed
    private val queue = OpenQueue<OpenRequest> { gate.signedIn.value }
    private val main = Handler(Looper.getMainLooper())
    private var gateJob: Job? = null
    private val scope by lazy { CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate) }

    @Volatile
    private var launcher: DocumentLauncher? = null
    private val sink: (OpenRequest) -> Unit = { r -> deliver(r) }

    /** The request waiting behind the wall (or for Home), if any. */
    val held: OpenRequest? get() = queue.held

    /** Call once from Application.onCreate with the account's gate. Safe to call again (tests). */
    fun install(context: Context, accountGate: AccountGate) {
        val app = context.applicationContext
        gate = accountGate
        gateJob?.cancel()
        gateJob = scope.launch {
            accountGate.signedIn.collect { signedIn ->
                Log.i(TAG, "account gate ${if (signedIn) "open" else "closed"}")
                queue.gateChanged()
            }
        }
        Thread {
            try {
                Inbox.prune(app)
                RecentFiles.get(app).refresh()
            } catch (e: Exception) {
                Log.w(TAG, "start-up tidy failed: $e")
            }
        }.start()
    }

    @MainThread
    fun attachLauncher(l: DocumentLauncher) {
        launcher = l
        queue.attach(sink)
    }

    @MainThread
    fun detachLauncher(l: DocumentLauncher) {
        if (launcher === l) {
            launcher = null
            queue.detach(sink)
        }
    }

    /** Drops the waiting request (sign-out: nothing a previous user asked for opens for the next one). */
    fun clearHeld(): OpenRequest? = queue.clear()

    /** Queues a request (delivered at once when signed in and Home is up). Any thread. */
    fun submit(request: OpenRequest) {
        Log.i(TAG, "request ${request.source} ${request.file.origin} .${request.file.format.ext} (+${request.others.size})")
        queue.submit(request)
    }

    private fun deliver(r: OpenRequest) {
        main.post {
            val l = launcher
            if (l == null || !gate.signedIn.value) {
                queue.submit(r)               // Home left or the account went meanwhile: wait again
            } else {
                l.open(r)
            }
        }
    }

    // ---- entry points --------------------------------------------------------------------------------------------

    /**
     * Another app handed files over (IncomingFileActivity). Keeps access to each one before the handing-over activity
     * finishes, lists extra files in Recent and queues the first one. Returns how many files were accepted.
     */
    @WorkerThread
    fun acceptIntent(context: Context, intent: Intent): Int {
        val source = IncomingIntents.source(intent) ?: return 0
        val items = IncomingIntents.items(intent)
        val refs = items.mapNotNull { item ->
            if (!IncomingIntents.accepted(item)) {
                Log.w(TAG, "refused ${item.uri.scheme} URI from $source")
                null
            } else {
                try {
                    accept(context, item, intent.flags, source)
                } catch (e: Exception) {
                    Log.w(TAG, "could not accept a file from $source: $e")
                    null
                }
            }
        }
        if (refs.isEmpty()) return 0
        // listed in Recent at once (the first one on top): a kept grant always backs a row, so nothing gives it back
        // while the request waits behind the wall
        val recents = RecentFiles.get(context)
        refs.asReversed().forEach { recents.add(it) }
        submit(OpenRequest(refs.first(), refs.drop(1), source))
        return refs.size
    }

    /** Browse / Open a PDF returned a file ([OpenOfficeDocument]): keeps access and queues it. false: not openable. */
    @WorkerThread
    fun openPicked(context: Context, picked: PickedDocument): Boolean {
        val ref = try {
            accept(context, IncomingIntents.Item(picked.uri, null), picked.flags, OpenRequest.Source.PICKER)
        } catch (e: Exception) {
            Log.w(TAG, "picked file not accepted: $e")
            null
        } ?: return false
        RecentFiles.get(context).add(ref)
        submit(OpenRequest(ref, source = OpenRequest.Source.PICKER))
        return true
    }

    /** A Recent row was tapped. false: the file is gone or unreachable (the row is dropped). */
    @WorkerThread
    fun openRecent(context: Context, item: RecentItem): Boolean {
        val recents = RecentFiles.get(context)
        val ref = recents.resolve(item)
        if (ref == null) {
            recents.remove(item.key)
            return false
        }
        submit(OpenRequest(ref, source = OpenRequest.Source.RECENT))
        return true
    }

    /** A file the app just made in its folder (a blank, a template, a scan). */
    fun openOwn(context: Context, file: File, source: OpenRequest.Source = OpenRequest.Source.NEW): Boolean {
        val ref = ownRef(context, file) ?: return false
        submit(OpenRequest(ref, source = source))
        return true
    }

    // ---- helpers -------------------------------------------------------------------------------------------------

    /** A document of the Xrero Office folder, or null when `file` is outside it or not an openable format. */
    fun ownRef(context: Context, file: File): FileRef? {
        val key = XreroDocuments.keyFor(context, file) ?: return null
        val format = OfficeFormats.detect(file.name, null) ?: return null
        return FileRef(key = key, name = file.name, format = format, origin = Origin.OWN, file = file.canonicalFile)
    }

    /** The localized base name for a file without one ("Document" / «مستند»). */
    fun defaultBase(context: Context, kind: OfficeKind): String = context.getString(
        when (kind) {
            OfficeKind.WORD -> R.string.files_default_name_word
            OfficeKind.CELL -> R.string.files_default_name_cell
            OfficeKind.SLIDE -> R.string.files_default_name_slide
            OfficeKind.PDF -> R.string.files_default_name_pdf
        },
    )

    /** Opens the system Files app at the Xrero Office folder ("Show in Files"). false when nothing can show it. */
    fun showInFiles(context: Context): Boolean {
        val root = XreroDocumentsProvider.rootDocumentUri(context)
        val attempts = listOf(
            Intent(Intent.ACTION_VIEW).setDataAndType(root, DocumentsContract.Document.MIME_TYPE_DIR),
            Intent(Intent.ACTION_VIEW).setDataAndType(
                DocumentsContract.buildRootUri(XreroDocumentsProvider.authority(context), XreroDocumentsProvider.ROOT_ID),
                DocumentsContract.Root.MIME_TYPE_ITEM,
            ),
        )
        for (i in attempts) {
            try {
                context.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION))
                return true
            } catch (e: ActivityNotFoundException) {
                continue
            } catch (e: SecurityException) {
                continue
            }
        }
        return false
    }

    /**
     * One handed-over file: how the app may use it, and access kept beyond the handing-over activity.
     *
     * - This app's own "Xrero Office" URI (a tap in the Files app): the file itself, saved in place.
     * - Any other URI of this app: refused (no app may make this app read its own private providers).
     * - A persistable grant: persisted (reopens from Recent after reboot).
     * - Any other grant: re-granted to the app itself until reboot; when the provider refuses that, the bytes are
     *   staged in the private inbox now, while the grant still holds.
     * - Written in place only with a write grant, from VIEW / EDIT / the picker, on a document the provider says is
     *   writable. SEND is never written back: a shared attachment is a copy by nature.
     */
    @WorkerThread
    internal fun accept(context: Context, item: IncomingIntents.Item, flags: Int, source: OpenRequest.Source): FileRef? {
        val uri = item.uri
        XreroDocumentsProvider.fileForUri(context, uri)?.let { f -> return if (f.isFile) ownRef(context, f) else null }
        if (UriAccess.isOwnAuthority(context, uri.authority)) {
            Log.w(TAG, "refused a URI of this app's own provider ${uri.authority}")
            return null
        }
        val info = UriAccess.info(context, uri)
        val format = OfficeFormats.detect(info.name, info.mime ?: item.mimeHint)
            ?: OfficeFormats.detect(null, item.mimeHint)
            ?: run {
                Log.w(TAG, "not an openable format: type=${info.mime ?: item.mimeHint}")
                return null
            }
        val rawName = info.name ?: uri.lastPathSegment?.substringAfterLast('/') ?: ""
        val name = FileNames.withExtension(FileNames.clean(rawName, defaultBase(context, format.kind)), format)

        val inPlaceSource = source == OpenRequest.Source.VIEW || source == OpenRequest.Source.EDIT ||
            source == OpenRequest.Source.PICKER
        val wantWrite = inPlaceSource && (flags and Intent.FLAG_GRANT_WRITE_URI_PERMISSION != 0) && info.supportsWrite != false

        var persisted = false
        var writable = false
        var staged: File? = null
        val kept = UriAccess.persist(context, uri, flags)
        if (kept != null) {
            persisted = true
            writable = wantWrite && kept.second
        } else if (UriAccess.selfGrant(context, uri, wantWrite)) {
            writable = wantWrite
        } else if (wantWrite && UriAccess.selfGrant(context, uri, false)) {
            writable = false
        } else {
            // the grant this activity holds ends with it: read the bytes now
            staged = Inbox.stage(context, uri, name, info.size)
        }
        val origin = if (writable) Origin.ORIGINAL else Origin.READ_ONLY
        Log.i(TAG, "accepted .${format.ext} from $source: $origin persisted=$persisted staged=${staged != null}")
        return FileRef(
            key = uri.toString(), name = name, format = format, origin = origin, uri = uri, staged = staged,
            persisted = persisted, place = uri.authority.orEmpty(),
        )
    }
}
