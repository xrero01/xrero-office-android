package com.xrero.office.editor

import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.KeyEvent
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import com.xrero.office.BuildConfig
import com.xrero.office.MainActivity
import com.xrero.office.R
import com.xrero.office.ShortcutRouter
import com.xrero.office.account.AccountSheet
import com.xrero.office.account.DeleteAccountDialog
import com.xrero.office.bridge.WebViewSupport
import com.xrero.office.design.XreroTheme
import com.xrero.office.editor.chrome.DocFileInfo
import com.xrero.office.editor.chrome.DocKind
import com.xrero.office.editor.chrome.EditorChrome
import com.xrero.office.editor.chrome.EditorChromeHost
import com.xrero.office.editor.chrome.EditorChromeSession
import com.xrero.office.editor.chrome.ReadingMemory
import com.xrero.office.editor.chrome.ReadingModel
import com.xrero.office.editor.chrome.rememberEditorChromeSession
import com.xrero.office.files.CopyNotice
import com.xrero.office.files.DocumentSession
import com.xrero.office.files.FileRef
import com.xrero.office.files.OfficeFormats
import com.xrero.office.files.RecentFiles
import com.xrero.office.files.SaveResult
import com.xrero.office.files.ShareOut
import com.xrero.office.files.UriAccess
import com.xrero.office.files.XreroFiles
import com.xrero.office.settings.AboutScreen
import com.xrero.office.settings.AppLanguage
import com.xrero.office.settings.LanguageChoice
import com.xrero.office.settings.LicenceTextScreen
import com.xrero.office.settings.Links
import com.xrero.office.settings.Notices
import com.xrero.office.settings.NoticesScreen
import com.xrero.office.shell.AccountGate
import com.xrero.office.shell.AppServices
import com.xrero.office.shell.Routes
import com.xrero.office.testsession.TestSession
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException

/**
 * One open document (plan 2.2 / 9.5 E: iOS EditorScreen + EditorWebView): the engine's WebView inside the native
 * editor chrome (module :editor-chrome - top bar with Back, title, Undo / Redo and the save state, the ⋮ menu with
 * Export ▸ in the formats x2t writes, the Aa sheet, the kind's bars), all of it behind the account wall: when no
 * account is signed in the wall covers the editor (plan 8.5, iOS 21.0.1), and the document is saved first.
 *
 * Opened by [AppEditorLauncher] with a files-layer session ([EXTRA_SESSION]: where the bytes come from and where every
 * save goes - in place, or into a copy in "Xrero Office" for a read-only source), or directly with an app file
 * ([EXTRA_FILE], files/Documents/...) or a content:// document (intent data) - the engine tests' way in, and the way
 * back after the process was ended. The manifest declares configChanges for everything that would recreate the
 * activity except the language, so rotating, folding, resizing or switching dark mode never reloads the editor (a
 * reload loses undo and the selection; plan 2.3). F-002 - the process may be ended within milliseconds of the screen
 * leaving the front: when it loses the front (top-resumed lost: Overview / Recents, another window) and at ON_PAUSE
 * the unsaved edits are kept on disk as a snapshot of the editor's own bytes (EditorEngine.snapshot: no conversion,
 * the editor's input never blocked - the user may still see the editor and come straight back), and the next editor
 * of the document reopens them after a process death; the document itself is saved at ON_STOP, on Back, and before
 * the page reopens in the other language. A save that still runs when Android destroys the activity keeps the page
 * until it wrote the file, and a save asked for meanwhile runs after it (EditorEngine.destroy).
 */
class EditorActivity : ComponentActivity() {

    /** the open document's engine; null when the intent named nothing this app can open */
    var engine: EditorEngine? = null
        private set

    /** false when Android System WebView is too old: the screen asks for an update instead */
    var editorStarted = false
        private set

    private lateinit var services: AppServices
    private val main = Handler(Looper.getMainLooper())
    private val io: ExecutorService = Executors.newSingleThreadExecutor()
    private var scope: CoroutineScope? = null

    /** Back / Close is leaving (the chrome saved first): the pause / stop of that finish saves nothing more */
    private var leaving = false

    /** the files layer's session of this document (null on the direct ways in) and its token */
    private var docSession: DocumentSession? = null
    private var token: String? = null
    private var chrome: EditorChromeSession? = null

    /** "en" | "ar": the editor page's language; [switchingTo] = the language the page reopens in */
    private var lang = "en"
    private var switchingTo: String? = null

    /** a new blank (Home's create tile, a shortcut): removed again when it is closed untouched (plan M4, iOS) */
    private var newFile = false
    private var edited = false
    private var newFileStamp: LongArray? = null

    /** Document info's file facts, refreshed after the open and each save (never read on the main thread's IO) */
    @Volatile
    private var facts: DocFileInfo? = null

    // the in-editor account sheet and About & Licences (the ⋮ menu's Account / About, the page's own account entries)
    private var accountSheet by mutableStateOf(false)
    private var deletingAccount by mutableStateOf(false)
    private var page by mutableStateOf<String?>(null)

    private var pickDone: ((Uri?) -> Unit)? = null
    private val photoPicker = registerForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        val done = pickDone
        pickDone = null
        done?.invoke(uri)
    }

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(AppLanguage.wrap(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        services = MainActivity.services(this)
        if (savedInstanceState == null) {
            TestSession.fromIntent(intent)?.let { services.account.startLocalSession(it.name, it.email) }
        }
        token = intent.getStringExtra(EXTRA_SESSION)
        docSession = token?.let { EditorSessions.get(it) }
        val doc = documentOf(intent)
        if (doc == null) {
            Toast.makeText(this, R.string.xr_editor_cannot_open, Toast.LENGTH_LONG).show()
            token?.let { EditorSessions.remove(it) }?.let { s -> background("close the session") { s.close() } }
            finish()
            return
        }
        lang = savedInstanceState?.getString(STATE_LANG)
            ?: intent.getStringExtra(EXTRA_LANG)?.takeIf { it == "ar" || it == "en" }
            ?: if (resources.configuration.locales[0].language == "ar") "ar" else "en"
        newFile = intent.getBooleanExtra(EXTRA_NEW_FILE, false)
        edited = savedInstanceState?.getBoolean(STATE_EDITED) ?: false
        if (newFile) {
            newFileStamp = savedInstanceState?.getLongArray(STATE_STAMP)
                ?: currentFile(doc)?.let { longArrayOf(it.length(), it.lastModified()) }
        }

        val forceBase64 = BuildConfig.DEBUG && intent.getBooleanExtra(EXTRA_FORCE_BASE64, false)
        val e = EditorEngine(this, doc, lang, forceBase64)
        e.pickImage = { done ->
            pickDone = done
            photoPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
        }
        // a re-created editor of the same files-layer session waits for this one's save (EditorEngine.start)
        token?.let { e.saveKey = "session:$it" }
        engine = e
        val bridge = EngineEditorBridge(e)          // before start(): it sees the first page load
        editorStarted = e.start()
        refreshFacts()

        val kind = DocKind.forExtension(doc.kind.extension) ?: DocKind.WORD
        val fileId = (currentFile(doc)?.let { Uri.fromFile(it) } ?: doc.uri)?.toString()
        val savedReading = savedInstanceState?.takeIf { it.containsKey(STATE_READING) }?.getBoolean(STATE_READING)
        val reading = if (savedReading != null) {
            ReadingModel(available = kind.hasReadingView, reading = savedReading)
        } else {
            // Home asks for reading view for a Recent / picked file when the setting is on; new files open for editing
            val wanted = intent.getBooleanExtra(EXTRA_READING, false)
            ReadingModel.forOpening(
                kind, isNew = !wanted, settingOn = true,
                remembered = if (wanted && fileId != null) ReadingMemory(this).reading(fileId) else null,
            )
        }
        val language = AppLanguage.controller(this)
        val host = Host(doc)
        setContent {
            XreroTheme {
                // the chrome's session lives with the activity, also while the wall covers the editor
                val session = rememberEditorChromeSession(bridge, kind, doc.name, lang, reading, fileId)
                SideEffect { chrome = session }
                AccountGate(services, language) {
                    Box(Modifier.fillMaxSize()) {
                        if (editorStarted) {
                            EditorChrome(session, host) { m -> EditorView(e, m) }
                        } else {
                            UpdateWebViewScreen(e.support.versionName.ifEmpty { "?" }, onUpdate = { openPlay(e.support) }, onBack = { finish() })
                        }
                        AccountAndAbout()
                    }
                }
            }
        }

        // signed out (the sheet, the page's own Sign out, an account that went away): the document is saved, the wall
        // covers it. Signed in again with a document waiting behind the wall: this one closes for it.
        val s = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        scope = s
        s.launch {
            var was = services.account.signedIn.value
            services.account.signedIn.collect { now ->
                if (was != now) engine?.log("account: signed ${if (now) "in" else "out"} (t=${SystemClock.elapsedRealtime()})")
                if (was && !now) {
                    accountSheet = false
                    deletingAccount = false
                    page = null
                    e.hideKeyboard()
                    if (e.ready) e.requestSave(onlyIfModified = true)
                }
                if (!was && now) closeForWaitingRequest()
                was = now
            }
        }
    }

    override fun onStart() {
        super.onStart()
        engine?.visible = true
        closeForWaitingRequest()
    }

    /**
     * Overview (Recents) opened, or another window took the focus: from here the task can be swiped away and the
     * process ended within milliseconds of the next callback (F-002: the onPause of a Recents swipe comes only with
     * the swipe, ~0.7 s before the kill) - the save starts now.
     */
    override fun onTopResumedActivityChanged(isTopResumedActivity: Boolean) {
        super.onTopResumedActivityChanged(isTopResumedActivity)
        if (!isTopResumedActivity) snapshot("top resumed lost")
    }

    /** ON_PAUSE: Home, another app, the lock screen. ~1 s earlier than ON_STOP (F-002: "kill 1 s after Home"). */
    override fun onPause() {
        if (!isChangingConfigurations) snapshot("pause")
        super.onPause()
    }

    override fun onStop() {
        saveInBackground("stop")             // plan 2.2: Lifecycle ON_STOP -> save, if the document changed
        engine?.visible = false
        super.onStop()
    }

    /**
     * The screen left the front but may still be seen (Overview, a window beside it, Home on its way to ON_STOP): the
     * unsaved edits go to disk as a snapshot - never a save here, a save blocks the editor's input while it runs.
     */
    private fun snapshot(why: String) {
        if (leaving) return
        engine?.snapshot(why)
    }

    /** The document is saved now if it changed; never after Back's own save. */
    private fun saveInBackground(why: String) {
        if (leaving) return
        engine?.saveInBackground(why)
    }

    // ---- F-011 diagnostics (debug builds): the last key events this window saw, written to the editor log when the
    // editor closes itself - with the code path that asked for it - so a run where it left "by itself" says why
    private val keyTrail = ArrayDeque<String>()

    // RestrictedApi: androidx.core's ComponentActivity marks its own override library-internal; this one only records
    // the event and hands it on to it unchanged (Activity.dispatchKeyEvent is public platform API)
    @SuppressLint("RestrictedApi")
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (BuildConfig.DEBUG) {
            if (keyTrail.size >= KEY_TRAIL) keyTrail.removeFirst()
            // eventTime +ms it waited until dispatched here, the key, and the view that had the focus then (run
            // 47643565157: the close came from a key dispatched here, not from Back - which key, to which view)
            keyTrail.addLast("${event.eventTime}+${SystemClock.uptimeMillis() - event.eventTime}:" +
                "${if (event.action == KeyEvent.ACTION_DOWN) "d" else "u"}" +
                "${KeyEvent.keyCodeToString(event.keyCode).removePrefix("KEYCODE_")}" +
                (if (event.deviceId < 0) "(virtual)" else "") + (if (event.isCanceled) "(canceled)" else "") +
                "@" + (currentFocus?.javaClass?.simpleName ?: "none"))
        }
        return super.dispatchKeyEvent(event)
    }

    /** debug builds: why the editor is closing, in the editor log (F-011) */
    private fun closeDiagnostics(what: String) {
        if (!BuildConfig.DEBUG) return
        val e = engine ?: return
        e.log("$what (t=${SystemClock.elapsedRealtime()}): " + callers())
        e.log("keys (last ${keyTrail.size}, uptime ms): " + keyTrail.joinToString(" "))
        e.log("focus now: ${currentFocus?.javaClass?.simpleName ?: "none"}, in touch mode: ${window.decorView.isInTouchMode}")
    }

    /** the app's own frames of the current call (and the activity library's: Back), innermost first */
    private fun callers(): String = Throwable().stackTrace.drop(2)
        .filter { it.className.startsWith("com.xrero") || it.className.startsWith("androidx.activity") }
        .take(10).joinToString(" < ") { "${it.className.substringAfterLast('.')}.${it.methodName}:${it.lineNumber}" }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        engine?.onConfigurationChanged()     // light / dark without a reload
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(STATE_LANG, switchingTo ?: lang)
        outState.putBoolean(STATE_EDITED, edited)
        newFileStamp?.let { outState.putLongArray(STATE_STAMP, it) }
        chrome?.let { outState.putBoolean(STATE_READING, it.reading.reading) }
    }

    override fun onDestroy() {
        scope?.cancel()
        val s = if (isFinishing) {
            discardUntouchedNewFile()
            token?.let { EditorSessions.remove(it) }
        } else {
            null
        }
        // a save that still runs keeps the page (and the session it writes through) until it wrote the file; only
        // then is the session closed and this screen's IO thread ended (a close under the save lost it, F-002)
        val closed = {
            if (s != null) background("close the session") { s.close() }
            io.shutdown()
        }
        val e = engine
        if (e != null) e.destroy(closed) else closed()
        super.onDestroy()
    }

    /** Runs [block] on this screen's IO thread; skipped (never a crash) once the screen is gone. */
    private fun background(what: String, block: () -> Unit): Boolean = try {
        if (io.isShutdown) throw RejectedExecutionException("shut down")
        io.execute(block)
        true
    } catch (e: RejectedExecutionException) {
        Log.i(TAG, "$what: skipped, the editor has closed")
        false
    }

    /** Runs [block] on the main thread while the screen is still there (a save may end after it was destroyed). */
    private fun onScreen(block: () -> Unit) {
        main.post { if (!isDestroyed) block() }
    }

    /**
     * Another document waits (Open with / Share from another app, a Home screen shortcut) while an account is signed
     * in: this one is saved if it changed and closed, and Home opens the new one (iOS: the newest request wins).
     */
    private fun closeForWaitingRequest() {
        if (isFinishing || !services.account.signedIn.value) return
        if (XreroFiles.held == null && ShortcutRouter.pending.value == null) return
        Log.i(TAG, "a new document waits: closing this one")
        closeDiagnostics("close for a waiting document (held=${XreroFiles.held != null}, shortcut=${ShortcutRouter.pending.value != null})")
        val c = chrome
        if (c != null) c.close { leave() } else leave()
    }

    /** Back to the documents (the chrome saved first): an untouched new file goes away with the editor. */
    private fun leave() {
        if (isFinishing) return
        closeDiagnostics("leave")
        leaving = true
        discardUntouchedNewFile()
        finish()
    }

    private fun currentFile(doc: EditorDocument? = engine?.document): File? = docSession?.ref?.file ?: doc?.file

    /** A new blank nobody typed in is removed (plan M4, iOS): only when it is still byte for byte as it was made. */
    private fun discardUntouchedNewFile() {
        if (!newFile || edited) return
        val f = currentFile() ?: return
        val stamp = newFileStamp ?: return
        if (!f.isFile || f.length() != stamp[0] || f.lastModified() != stamp[1]) return
        newFile = false
        if (f.delete()) {
            Log.i(TAG, "untouched new file removed: ${f.name}")
            val key = docSession?.ref?.key
            if (key != null) {
                val app = applicationContext
                background("forget the removed file") { RecentFiles.get(app).remove(key) }
            }
        }
    }

    private fun documentOf(i: Intent): EditorDocument? {
        val title = i.getStringExtra(EXTRA_TITLE)
        docSession?.let { s ->
            val ref = s.ref
            return EditorDocument.ofStore(title ?: ref.name, SessionStore(s), ref.file, ref.uri)
        }
        val path = i.getStringExtra(EXTRA_FILE)
        if (path != null) {
            val f = File(path)
            // by path: only the app's own files
            if (!f.canonicalPath.startsWith(filesDir.canonicalPath + File.separator) || !f.isFile) return null
            return EditorDocument.ofFile(f, title)
        }
        val uri = i.data ?: return null
        return if (uri.scheme == "content") EditorDocument.ofUri(this, uri, title) else null
    }

    /** Saves go through the files layer: in place, or (a read-only source, a failed write) into a copy. Engine IO thread. */
    private inner class SessionStore(private val session: DocumentSession) : DocumentStore {
        override fun open(): InputStream = session.openInput()

        override fun write(bytes: ByteArray) {
            when (val r = session.save(bytes)) {
                is SaveResult.Saved -> onScreen { refreshFacts() }
                // Home's Recent lists the copy even when the screen went away while the save ran
                is SaveResult.SavedAsCopy -> main.post { if (isDestroyed) touchHome(r.ref) else copyMade(r.ref, r.notice) }
                is SaveResult.Failed -> throw IOException(r.error.message ?: r.error.toString())
            }
        }
    }

    /** The edits now live in a copy in "Xrero Office": the title follows, Home's Recent lists it, the notice once. */
    private fun copyMade(ref: FileRef, notice: CopyNotice?) {
        edited = true
        val c = chrome
        if (c != null && c.fileName != ref.name) c.fileRenamed(ref.name)
        if (notice != null) c?.notify(notice.title(this))
        touchHome(ref)
        refreshFacts()
    }

    private fun touchHome(ref: FileRef) {
        AppEditorLauncher.homeFile(ref)?.let { services.files.touch(it) }
    }

    private fun refreshFacts() {
        val app = applicationContext
        val doc = engine?.document ?: return
        val session = docSession
        background("file facts") {
            facts = try {
                val ref = session?.ref
                val file = ref?.file ?: doc.file
                val uri = ref?.uri ?: doc.uri
                val name = ref?.name ?: doc.name
                when {
                    file != null && file.isFile -> DocFileInfo(
                        name, file.length(), app.getString(com.xrero.office.files.R.string.files_root_title), file.lastModified(),
                    )
                    uri != null -> {
                        val info = UriAccess.info(app, uri)
                        DocFileInfo(
                            name, info.size ?: 0L,
                            UriAccess.sourceLabel(app, uri.authority) ?: uri.authority, info.lastModified,
                        )
                    }
                    else -> null
                }
            } catch (e: Exception) {
                Log.w(TAG, "file facts: $e")
                null
            }
        }
    }

    private fun startSafely(intent: Intent) {
        try {
            startActivity(intent)
        } catch (e: ActivityNotFoundException) {
            chrome?.notify(getString(com.xrero.office.ui.R.string.xr_file_share_failed))
        }
    }

    /** What the chrome asks of the app around it (EditorChromeHost), on the main thread. */
    private inner class Host(private val doc: EditorDocument) : EditorChromeHost {
        override fun leave() = this@EditorActivity.leave()

        /** The file as last saved (the chrome saved it first) in the share sheet. */
        override fun shareDocument() {
            val app = applicationContext
            val session = docSession
            val title = chrome?.fileName ?: doc.name
            background("share") {
                val intent = try {
                    if (session != null) {
                        ShareOut.chooserForSession(app, session, title)
                    } else {
                        doc.file?.let { f -> OfficeFormats.byExt(f.extension)?.let { ShareOut.chooserFor(app, f, it, title) } }
                            ?: doc.uri?.let { uri ->
                                Intent.createChooser(
                                    Intent(Intent.ACTION_SEND).setType(doc.kind.mime).putExtra(Intent.EXTRA_STREAM, uri)
                                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),
                                    title,
                                )
                            }
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "share: $e")
                    null
                }
                onScreen {
                    if (intent != null) startSafely(intent)
                    else chrome?.notify(getString(com.xrero.office.ui.R.string.xr_file_share_failed))
                }
            }
        }

        override fun openAccount() {
            if (services.account.signedIn.value) accountSheet = true
        }

        /** The page's own Sign out: saved first, then signed out - the wall covers the editor (iOS). */
        override fun signOut() {
            val e = engine
            if (e == null || !e.ready) {
                services.account.signOut()
                return
            }
            e.hideKeyboard()
            var done = false
            val out = { if (!done) { done = true; services.account.signOut() } }
            e.requestSave(onlyIfModified = true) { out() }
            main.postDelayed({ out() }, 10_000)
        }

        override fun openAbout() {
            page = Routes.ABOUT
        }

        /** The per-app language, then the page reopens in it (the chrome saved first). */
        override fun switchLanguage(lang: String) {
            switchingTo = lang
            val before = resources.configuration.locales[0].language
            AppLanguage.set(this@EditorActivity, if (lang == "ar") LanguageChoice.ARABIC else LanguageChoice.ENGLISH)
            // Android 13+ re-creates the activity when the language really changes; below that set() does it
            if (Build.VERSION.SDK_INT >= 33 && before == lang) recreate()
        }

        /** The first edit (again after each save): an untouched new file is kept; a read-only source is copied now. */
        override fun onFirstEdit() {
            edited = true
            val session = docSession ?: return
            background("note the edit") {
                val notice = session.noteEdited() ?: return@background
                main.post { if (isDestroyed) touchHome(notice.copy) else copyMade(notice.copy, notice) }
            }
        }

        /** An Export ▸ / Save As copy (directly in cacheDir/xr-export, checked by the chrome) in the share sheet. */
        override fun shareExport(file: File) {
            val app = applicationContext
            val title = file.name
            background("share the export") {
                val intent = ShareOut.chooserForExport(app, file.path, title)
                onScreen {
                    if (intent != null) startSafely(intent)
                    else chrome?.notify(getString(com.xrero.office.editor.chrome.R.string.xrc_export_failed))
                }
            }
        }

        override fun fileInfo(): DocFileInfo? = facts
    }

    /** The account sheet and About & Licences over the editor (iOS: the same sheets from the editor's menu). */
    @androidx.compose.runtime.Composable
    private fun AccountAndAbout() {
        val context = LocalContext.current
        val state by services.account.state.collectAsState()
        val info = state.info
        page?.let { top ->
            BackHandler { page = popPage(top) }
            when {
                top == Routes.ABOUT -> AboutScreen(
                    info = services.info, outside = services.outside,
                    onDone = { page = null }, onNotices = { page = Routes.NOTICES },
                )
                top == Routes.NOTICES -> NoticesScreen(onBack = { page = Routes.ABOUT }, onOpen = { page = Routes.LICENCE + it.id })
                else -> {
                    val id = top.removePrefix(Routes.LICENCE)
                    LicenceTextScreen(Notices.all.firstOrNull { it.id == id } ?: Notices.all.first(), onBack = { page = Routes.NOTICES })
                }
            }
        }
        if (accountSheet && info != null) {
            AccountSheet(
                account = services.account,
                info = info,
                onDismiss = { accountSheet = false },
                onPrivacy = { services.outside.openWeb(context, Links.PRIVACY) },
                onAbout = {
                    accountSheet = false
                    page = Routes.ABOUT
                },
                onDelete = {
                    accountSheet = false
                    deletingAccount = true
                },
            )
        }
        if (deletingAccount && info != null) {
            DeleteAccountDialog(
                account = services.account,
                onDismiss = {
                    deletingAccount = false
                    accountSheet = true
                },
            )
        }
    }

    private fun popPage(top: String): String? = when {
        top == Routes.ABOUT -> null
        top == Routes.NOTICES -> Routes.ABOUT
        else -> Routes.NOTICES
    }

    private fun openPlay(s: WebViewSupport) {
        val pkg = if (s.packageName == "com.google.android.webview" || s.packageName == "com.android.chrome") s.packageName
        else WebViewSupport.PLAY_WEBVIEW
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=$pkg")))
        } catch (e: ActivityNotFoundException) {
            try {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://play.google.com/store/apps/details?id=$pkg")))
            } catch (e2: ActivityNotFoundException) {
                Toast.makeText(this, s.describe(), Toast.LENGTH_LONG).show()
            }
        }
    }

    companion object {
        private const val TAG = "XrEditor"
        /** key events kept for the close diagnostics (debug builds) */
        private const val KEY_TRAIL = 24

        /** absolute path of an app file (files/...) to open */
        const val EXTRA_FILE = "com.xrero.office.extra.FILE"
        /** the name shown and used for Save As copies (default: the file's own name) */
        const val EXTRA_TITLE = "com.xrero.office.extra.TITLE"
        /** "en" | "ar": the editor's language (default: the app's language) */
        const val EXTRA_LANG = "com.xrero.office.extra.LANG"
        /** debug builds only: send saved bytes as base64 chunks even when ArrayBuffer messages work (M1 measurement) */
        const val EXTRA_FORCE_BASE64 = "com.xrero.office.extra.FORCE_BASE64"
        /** the files-layer session's token (AppEditorLauncher) */
        const val EXTRA_SESSION = "com.xrero.office.extra.SESSION"
        /** open in reading view (Home: a Recent / picked file with the "Open files in reading view" setting on) */
        const val EXTRA_READING = "com.xrero.office.extra.READING"
        /** a new blank: removed again when it is closed untouched */
        const val EXTRA_NEW_FILE = "com.xrero.office.extra.NEW_FILE"

        private const val STATE_LANG = "xr.editor.lang"
        private const val STATE_EDITED = "xr.editor.edited"
        private const val STATE_STAMP = "xr.editor.stamp"
        private const val STATE_READING = "xr.editor.reading"

        fun intent(context: Context, file: File, lang: String? = null): Intent =
            Intent(context, EditorActivity::class.java).putExtra(EXTRA_FILE, file.absolutePath).apply {
                if (lang != null) putExtra(EXTRA_LANG, lang)
            }
    }
}
