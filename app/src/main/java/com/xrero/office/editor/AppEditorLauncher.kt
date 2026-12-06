package com.xrero.office.editor

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.widget.Toast
import com.xrero.office.R
import com.xrero.office.files.DocumentSession
import com.xrero.office.files.FileRef
import com.xrero.office.files.OpenRequest
import com.xrero.office.files.RecentFiles
import com.xrero.office.files.RecentItem
import com.xrero.office.files.XreroFiles
import com.xrero.office.home.EditorLauncher
import com.xrero.office.home.EditorRequest
import com.xrero.office.home.FileKind
import com.xrero.office.home.OpenOrigin
import com.xrero.office.home.OpenableFile
import com.xrero.office.shell.AppServices
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * The open documents' files-layer sessions ([DocumentSession]: where the bytes come from, where every save goes,
 * copy-on-first-edit), handed to [EditorActivity] by a token in its intent. A session lives from the hand-over until
 * the editor finishes (a language switch re-creates the activity and finds it again by the same token). When Android
 * ended the process meanwhile, the editor rebuilds it from its SessionMemory record and puts it back here.
 */
internal object EditorSessions {
    private val open = ConcurrentHashMap<String, DocumentSession>()

    fun put(session: DocumentSession): String = UUID.randomUUID().toString().also { open[it] = session }

    fun get(token: String): DocumentSession? = open[token]

    fun remove(token: String): DocumentSession? = open.remove(token)

    /** After the process was ended: the session rebuilt by the editor (SessionMemory), again under its token. */
    fun restore(token: String, session: DocumentSession) {
        open[token] = session
    }
}

/**
 * The editor launcher of the app (plan 2.2): every way into an editor ends here, and only while an account is signed
 * in (the wall of plan 8 / iOS 21.0.1 in front of all of them):
 *  - Home (behind the wall): a create tile, a gallery template, Browse / Open a PDF, a Recent row ([open]);
 *  - the files layer's queue (Open with / Share from another app), delivered only while signed in ([openRequest]);
 *  - the Home screen shortcuts (ShortcutRouter: held until signed in, then made in Home like a create tile).
 *
 * Each request becomes a files-layer [FileRef] and [DocumentSession] (worker thread: provider queries and the Recent
 * file), then [EditorActivity] opens with the session's token.
 */
object AppEditorLauncher : EditorLauncher {
    private const val TAG = "XrEditor"
    private val main = Handler(Looper.getMainLooper())

    /** The last request from Home (instrumented tests). */
    @Volatile
    var last: EditorRequest? = null
        private set

    /** The last request of the files layer (instrumented tests). */
    @Volatile
    var lastFromFiles: OpenRequest? = null
        private set

    override fun open(context: Context, request: EditorRequest) {
        last = request
        val app = context.applicationContext
        Thread({
            val opened = try {
                refFor(app, request)?.let { ref -> ref to EditorSessions.put(DocumentSession(app, ref)) }
            } catch (e: Exception) {
                Log.w(TAG, "open from Home failed: $e")
                null
            }
            main.post {
                if (opened == null) {
                    Toast.makeText(app, R.string.xr_editor_cannot_open, Toast.LENGTH_LONG).show()
                } else {
                    start(
                        context, opened.second, opened.first,
                        lang = if (request.arabic) "ar" else "en",
                        reading = request.readingView,
                        newFile = request.origin == OpenOrigin.NEW_BLANK,
                    )
                }
            }
        }, "xr-open").start()
    }

    /**
     * A request of the files layer (XreroFiles queue: Open with / Share from another app ...), on the main thread and
     * only while signed in. It is listed in Home's Recent too, then opened like a Recent row.
     */
    fun openRequest(context: Context, request: OpenRequest, services: AppServices) {
        lastFromFiles = request
        val app = context.applicationContext
        val arabic = context.resources.configuration.locales[0].language == "ar"
        val reading = services.settings.readingView.value && request.source != OpenRequest.Source.NEW
        Thread({
            val token = try {
                // the extra files of a multi-file Share first, so the one that opens is on top
                for (r in request.others.asReversed() + request.file) homeFile(r)?.let { services.files.touch(it) }
                EditorSessions.put(DocumentSession(app, request.file))
            } catch (e: Exception) {
                Log.w(TAG, "open request failed: $e")
                null
            }
            main.post {
                if (token == null) {
                    Toast.makeText(app, R.string.xr_editor_cannot_open, Toast.LENGTH_LONG).show()
                } else {
                    start(context, token, request.file, lang = if (arabic) "ar" else "en", reading = reading, newFile = false)
                }
            }
        }, "xr-open-in").start()
    }

    /** Home's Recent row for a files-layer document; null for an app-private copy that cannot be reopened later. */
    fun homeFile(ref: FileRef): OpenableFile? {
        if (ref.staged != null) return null
        val uri = ref.file?.let { Uri.fromFile(it) } ?: ref.uri ?: return null
        val kind = FileKind.of(ref.name, ref.mime) ?: return null
        return OpenableFile(uri, ref.name, kind)
    }

    /** Home's request as a files-layer document: the app's own folder in place, another app's file with its grant. */
    private fun refFor(app: Context, request: EditorRequest): FileRef? = when (request.uri.scheme) {
        "file" -> request.uri.path?.let { XreroFiles.ownRef(app, File(it)) }
        "content" -> RecentFiles.get(app).resolve(
            RecentItem(
                key = request.uri.toString(), name = request.name, mime = request.kind.mime,
                openedAt = System.currentTimeMillis(), place = request.uri.authority.orEmpty(),
                persisted = false, writable = true,
            ),
        )
        else -> null
    }

    private fun start(context: Context, token: String, ref: FileRef, lang: String, reading: Boolean, newFile: Boolean) {
        val i = Intent(context, EditorActivity::class.java)
            .putExtra(EditorActivity.EXTRA_SESSION, token)
            .putExtra(EditorActivity.EXTRA_TITLE, ref.name)
            .putExtra(EditorActivity.EXTRA_LANG, lang)
            .putExtra(EditorActivity.EXTRA_READING, reading)
            .putExtra(EditorActivity.EXTRA_NEW_FILE, newFile)
        // the same document again if the process was ended meanwhile (the session is then gone)
        val file = ref.file
        if (file != null) i.putExtra(EditorActivity.EXTRA_FILE, file.absolutePath) else i.data = ref.uri
        if (context !is Activity) i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            context.startActivity(i)
        } catch (e: Exception) {
            Log.w(TAG, "editor not started: $e")
            EditorSessions.remove(token)?.close()
        }
    }
}
