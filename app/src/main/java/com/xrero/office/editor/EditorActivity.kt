package com.xrero.office.editor

import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.inputmethod.InputMethodManager
import android.view.KeyEvent
import android.view.MotionEvent
import android.webkit.WebView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import com.xrero.office.BuildConfig
import com.xrero.office.MainActivity
import com.xrero.office.R
import com.xrero.office.ShortcutRouter
import com.xrero.office.account.AccountSheet
import com.xrero.office.account.DeleteAccountDialog
import com.xrero.office.design.XreroTheme
import com.xrero.office.webview.WebViewGate
import com.xrero.office.webview.WebViewUpdateScreen
import com.xrero.office.editor.chrome.DocFileInfo
import com.xrero.office.editor.chrome.DocKind
import com.xrero.office.editor.chrome.EditorChrome
import com.xrero.office.editor.chrome.EditorChromeHost
import com.xrero.office.editor.chrome.EditorChromeSession
import com.xrero.office.editor.chrome.ReadingMemory
import com.xrero.office.editor.chrome.ReadingModel
import com.xrero.office.editor.chrome.bridge.CopyNoticeText
import com.xrero.office.editor.chrome.bridge.SaveOutcome
import com.xrero.office.editor.chrome.rememberEditorChromeSession
import com.xrero.office.files.CopyNotice
import com.xrero.office.files.DocumentSession
import com.xrero.office.files.FileRef
import com.xrero.office.files.OfficeFormats
import com.xrero.office.files.Origin
import com.xrero.office.files.RecentFiles
import com.xrero.office.files.SaveResult
import com.xrero.office.files.ShareOut
import com.xrero.office.files.UriAccess
import com.xrero.office.files.XreroFiles
import com.xrero.office.perf.PerfTrace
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
import java.util.concurrent.Executors

/**
 * One open document (plan 2.2 / 9.5 E: iOS EditorScreen + EditorWebView): the engine's WebView inside the native
 * editor chrome (module :editor-chrome - top bar with Back, title, Undo / Redo and the save state, the ⋮ menu with
 * Export ▸ in the formats x2t writes, the Aa sheet, the kind's bars), all of it behind the account wall: when no
 * account is signed in the wall covers the editor (plan 8.5, iOS 21.0.1), and the document is saved first.
 *
 * Opened by [AppEditorLauncher] with a files-layer session ([EXTRA_SESSION]: where the bytes come from and where every
 * save goes - in place, or into a copy in "Xrero Office" for a read-only source), or directly with an app file
 * ([EXTRA_FILE], files/Documents/...) or a content:// document (intent data) - the engine tests' way in. When Android
 * ended the process while the editor was in the background, the session is rebuilt from its record ([SessionMemory]:
 * the document it writes to now, i.e. the copy once one was made), put back under the same token; only when no record
 * can be read does the intent's own file / URI open, and a content:// one then only as read-only (edits go to a copy,
 * a notice says so). The manifest declares configChanges for everything that would recreate the
 * activity except the language, so rotating, folding, resizing or switching dark mode never reloads the editor (a
 * reload loses undo and the selection; plan 2.3). F-002 - the process may be ended within milliseconds of the screen
 * leaving the front: when it loses the front (top-resumed lost: Overview / Recents, another window; at ON_PAUSE when
 * that did not come first) the unsaved edits are kept on disk as a snapshot of the editor's own bytes
 * (EditorEngine.snapshot: no conversion, the editor's input never blocked - the user may still see the editor and come
 * straight back), and the next editor of the document reopens them after a process death; the document itself is
 * saved from ON_PAUSE (F-002 part 2b: ON_STOP came too late for a process ended ~1 s after Home; ON_STOP still asks,
 * after it, if the document changed meanwhile), on Back, and before the page reopens in the other language. A save
 * that still runs when Android destroys the activity keeps the page until it wrote the file, and a save asked for
 * meanwhile runs after it (EditorEngine.destroy).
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
    /** this screen's background work, safe after onDestroy (a save may end after the activity is gone) */
    private val work = ActivityWork(Executors.newSingleThreadExecutor(), { main.post(it) }, { !isDestroyed }) { Log.i(TAG, it) }
    private val memory by lazy { SessionMemory(applicationContext) }
    private var scope: CoroutineScope? = null

    /** the editor finishes: its session record is gone, a late copy must not write it again */
    @Volatile
    private var leaving = false

    /** Back / Close is leaving (the chrome saved first): the pause / stop of that finish snapshot and save nothing more */
    private var exiting = false

    /** the snapshot of this leave was asked at top-resumed lost (ON_PAUSE does not serialize the document again) */
    private var leaveSnapshotAsked = false

    /** a notice for the first screen (the document came back read-only after the process was ended) */
    private var pendingNotice: String? = null

    /** the files layer's session of this document (null on the direct ways in) and its token */
    private var docSession: DocumentSession? = null
    private var token: String? = null
    private var chrome: EditorChromeSession? = null

    /** the chrome's session of this document (tests: the save problem dialog, the keyboard direction) */
    val chromeSession: EditorChromeSession? get() = chrome

    /** how the screen is drawn now: right-to-left, dark (tests: Arabic stays right-to-left after a rotation) */
    @Volatile
    var layoutRtl: Boolean? = null
        private set

    @Volatile
    var darkUi: Boolean? = null
        private set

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
        PerfTrace.editorCreated(this)
        services = MainActivity.services(this)
        if (savedInstanceState == null) {
            TestSession.fromIntent(intent)?.let { services.account.startLocalSession(it.name, it.email) }
        }
        token = intent.getStringExtra(EXTRA_SESSION)
        docSession = token?.let { t -> EditorSessions.get(t) ?: restoreSession(t, savedInstanceState) }
        token?.let { t -> docSession?.let { memory.remember(t, it.ref) } }
        val doc = documentOf(intent)
        if (doc == null) {
            Toast.makeText(this, R.string.xr_editor_cannot_open, Toast.LENGTH_LONG).show()
            token?.let { t ->
                memory.forget(t)
                EditorSessions.remove(t)?.let { s -> work.io("close the session") { s.close() } }
            }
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

        // Android System WebView first (plan 2.3, docs/webview/WEBVIEW-GATE.md): too old, turned off or missing -> the
        // update screen behind the account wall, and no WebView is loaded; the screen reopens this activity by itself
        // once the WebView passes. Checked after the intent and the saved state above, so the gated screen keeps the
        // page language, the new-file stamp and the session for the editor that opens later, and its Back leaves as
        // the editor's does (an untouched new blank goes, the session closes in onDestroy).
        val language = AppLanguage.controller(this)
        if (WebViewGate.holdEditor(this, onBack = { leave() }, frame = { content ->
                val dark = isSystemInDarkTheme()
                XreroTheme(darkTheme = dark) {
                    // how the gated screen is drawn, as the editor screen reports it below (EditorRtlTest: an Arabic
                    // app on an English Android 10-12 phone stays right-to-left on this screen after a rotation and
                    // dark mode - API 29's WebView 74 always shows this screen)
                    val dir = LocalLayoutDirection.current
                    SideEffect {
                        layoutRtl = dir == LayoutDirection.Rtl
                        darkUi = dark
                    }
                    AccountGate(services, language) { content() }
                }
            })
        ) return

        val forceBase64 = BuildConfig.DEBUG && intent.getBooleanExtra(EXTRA_FORCE_BASE64, false)
        val e = EditorEngine(this, doc, lang, forceBase64)
        e.pickImage = { done ->
            pickDone = done
            photoPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
        }
        // a re-created editor of the same files-layer session waits for this one's save (EditorEngine.start)
        token?.let { e.saveKey = "session:$it" }
        // F-011: the document takes the window's focus as its page loads (a keyboard's keys then reach it, not the bar)
        e.onPageStage = { stage -> focusEditorView("the page is $stage") }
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
        val host = Host(doc)
        setContent {
            val dark = isSystemInDarkTheme()
            XreroTheme(darkTheme = dark) {
                val dir = LocalLayoutDirection.current
                SideEffect {
                    layoutRtl = dir == LayoutDirection.Rtl
                    darkUi = dark
                }
                // the chrome's session lives with the activity, also while the wall covers the editor
                val session = rememberEditorChromeSession(bridge, kind, doc.name, lang, reading, fileId)
                SideEffect { chrome = session }
                LaunchedEffect(session) { pendingNotice?.let { session.notify(it); pendingNotice = null } }
                AccountGate(services, language) {
                    Box(Modifier.fillMaxSize()) {
                        if (editorStarted) {
                            EditorChrome(session, host, onBack = { back(e) }) { m -> EditorView(e, m) }
                        } else {
                            // the gate passed but the engine still cannot run here (the WebView changed in between):
                            // the gate's own screen, from what the engine saw - one screen, one set of texts
                            val status = e.support.gateStatus()
                            WebViewUpdateScreen(status, onUpdate = { WebViewGate.openStore(this@EditorActivity, status) }, onBack = { leave() })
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
     * the swipe, ~0.7 s before the kill) - a snapshot of the unsaved edits goes to disk now (no save: the user may come
     * straight back, and a save blocks the editor's input while it runs).
     */
    override fun onTopResumedActivityChanged(isTopResumedActivity: Boolean) {
        super.onTopResumedActivityChanged(isTopResumedActivity)
        if (isTopResumedActivity) {
            leaveSnapshotAsked = false
        } else {
            snapshot("top resumed lost")
            leaveSnapshotAsked = true
        }
    }

    /**
     * ON_PAUSE: Home, another app, the lock screen - 0.35 - 0.7 s before ON_STOP (F-002 part 2b: engine run
     * 49258713718 +362 ms, stress 49146802420 +699 ms), and a process ended about 1 s after Home had not started its
     * ON_STOP save ("file while away: 0/40 typed words"). The save starts HERE; ON_STOP's call then only queues one
     * more if the document changed meanwhile. A paused editor takes no input, and a key typed after a quick return
     * while the save runs is held and replayed by the page (xr-android-input.js fix 4). The snapshot asked ~60 ms
     * earlier at top-resumed lost is not asked again: a second serialization of the whole document put the save
     * behind it (stress logcat: two "sent 245938", 400 ms apart). Not while the photo picker of this editor is open
     * (the page waits for that picture) and not for a configuration change (the activity is not leaving).
     */
    override fun onPause() {
        main.removeCallbacks(keyboardPoll)
        if (!isChangingConfigurations) {
            if (!leaveSnapshotAsked) snapshot("pause")
            if (pickDone == null) saveInBackground("pause")
        }
        super.onPause()
    }

    override fun onStop() {
        saveInBackground("stop")             // plan 2.2: Lifecycle ON_STOP -> save, if the document changed
        engine?.visible = false
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        leaveSnapshotAsked = false
        keyboardSeen = false
        main.postDelayed(keyboardPoll, KEYBOARD_POLL_MS)
    }

    /**
     * The screen left the front but may still be seen (Overview, a window beside it): the unsaved edits go to disk as
     * a snapshot - never a save at top-resumed lost, the user may type on at once (the save starts at ON_PAUSE).
     */
    private fun snapshot(why: String) {
        if (exiting) return
        engine?.snapshot(why)
    }

    /** The document is saved now if it changed; never after Back's own save. */
    private fun saveInBackground(why: String) {
        if (exiting) return
        engine?.saveInBackground(why)
    }

    // ---- F-011 diagnostics (debug builds): the last key events this window saw, written to the editor log when the
    // editor closes itself - with the code path that asked for it - so a run where it left "by itself" says why
    private val keyTrail = ArrayDeque<String>()

    // RestrictedApi: androidx.core's ComponentActivity marks its own override library-internal; this one records the
    // event, may move the focus to the editor first (F-011), and hands the event on to it unchanged (Activity.
    // dispatchKeyEvent is public platform API)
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
        keyToEditor(event)
        return super.dispatchKeyEvent(event)
    }

    // ---- F-011: a keyboard's keys go to the document, never to the top bar's Back button --------------------------

    private val keyRouter = KeyRouter()

    /**
     * Before a key is dispatched: when the window's focus is not on the editor's WebView (nobody tapped the page yet,
     * Android put its default focus on the top bar, the WebView was swapped after a renderer loss) and the key is the
     * document's ([KeyRouting]), the WebView takes the focus first and gets the key. A text field keeps its keys; a
     * control the user reached with Tab / the arrows keeps Space / Enter (keyboard access to the bar).
     */
    private fun keyToEditor(event: KeyEvent) {
        val w = editorWebView() ?: return
        if (w.hasFocus()) {                      // the usual case, every key while typing: nothing to do
            keyRouter.movedToEditor()
            return
        }
        val focused = currentFocus
        if (focused != null && focused.onCheckIsTextEditor()) return     // a text field keeps its keys
        val kind = KeyRouting.kind(event.keyCode, event.isPrintingKey, event.unicodeChar)
        if (!keyRouter.toEditor(kind, event.action == KeyEvent.ACTION_DOWN, editorFocused = false)) return
        if (w.requestFocus()) {
            keyRouter.movedToEditor()
            engine?.log("focus: the editor's - a ${KeyEvent.keyCodeToString(event.keyCode).removePrefix("KEYCODE_")} key " +
                "came while the focus was on ${focused?.javaClass?.simpleName ?: "nothing"}")
        }
    }

    /**
     * The editor's WebView takes the window's focus, as a tap on the page gives it: a keyboard's keys then go to the
     * document from the first one. Called when the window gets the focus (the first time too: the page is still
     * loading) and when a page has its document and is shown (each load: the first open, a pre-warmed page, a renderer
     * recovery) - as early as possible, because each focus move restarts the keyboard's input connection and Gboard
     * drops the hardware keys it handles while that happens (run 47876738955: the first word typed right after "ready").
     * Not while the window lacks the focus, a text field has it, or the user is moving through the top bar with the
     * keyboard. It shows no keyboard: the on-screen keyboard still comes only with a tap on the page (iOS: the same).
     */
    private fun focusEditorView(why: String) {
        val w = editorWebView() ?: return
        if (w.hasFocus() || !hasWindowFocus() || keyRouter.chromeByKeyboard) return
        val focused = currentFocus
        if (focused != null && focused.onCheckIsTextEditor()) return
        if (w.requestFocus()) {
            keyRouter.movedToEditor()
            engine?.log("focus: the editor's ($why; it was on ${focused?.javaClass?.simpleName ?: "nothing"})")
        }
    }

    /**
     * The editor's WebView while the document is what the window shows and its keys belong to: not behind the
     * account wall, About & Licences, the account sheet, the too-large screen or a slide show.
     */
    private fun editorWebView(): WebView? {
        if (!editorStarted || page != null || accountSheet || deletingAccount) return null
        if (!services.account.signedIn.value) return null
        val c = chrome ?: return null
        if (c.tooLarge || c.slides.presenting) return null
        val w = engine?.web ?: return null
        return w.takeIf { it.isAttachedToWindow && it.isShown }
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        keyRouter.touched()
        return super.dispatchTouchEvent(ev)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        // posted: after the framework has told the input method about the window's focus (never at a forward
        // navigation's first focus: that would show the keyboard by itself)
        if (hasFocus) main.post { if (!isFinishing) focusEditorView("the window has the focus") }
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
        docSession?.let { outState.putString(STATE_REF, SessionRecord.of(it.ref).encode()) }
    }

    override fun onDestroy() {
        scope?.cancel()
        main.removeCallbacks(keyboardPoll)
        var session: DocumentSession? = null
        if (isFinishing) {
            leaving = true
            discardUntouchedNewFile()
            val t = token
            session = t?.let { EditorSessions.remove(it) }
            if (t != null) memory.forget(t)
        }
        // a save that still runs keeps the page (and the session it writes through) until it wrote the file; only
        // then is the session closed and this screen's background work ended (a close under the save lost it, F-002)
        val s = session
        val closed = {
            if (s != null) work.io("close the session") { s.close() }
            work.close()
        }
        val e = engine
        if (e != null) e.destroy(closed) else closed()
        super.onDestroy()
    }

    /**
     * Android ended the process while this editor was in the background: its session went with it. Rebuilt from the
     * record (the preferences one is newest: a copy made while Android took the saved state is in it), else from
     * the saved state; else the intent's own app file; else - last resort - the intent's content:// document, opened
     * READ-ONLY (edits go to a copy in "Xrero Office"; the original is never written) with a notice.
     */
    private fun restoreSession(token: String, state: Bundle?): DocumentSession? {
        val app = applicationContext
        val records = listOfNotNull(memory.recall(token), SessionRecord.decode(state?.getString(STATE_REF)))
        var ref = records.firstNotNullOfOrNull { SessionMemory.rebuild(app, it) }
        if (ref == null) {
            ref = intent.getStringExtra(EXTRA_FILE)?.let { path ->
                File(path).takeIf { it.isFile }?.let { XreroFiles.ownRef(app, it) }
            }
        }
        if (ref == null) {
            ref = intent.data?.takeIf { it.scheme == "content" && UriAccess.canRead(app, it) }?.let { uri ->
                val name = intent.getStringExtra(EXTRA_TITLE) ?: UriAccess.info(app, uri).name
                val format = OfficeFormats.detect(name, null)
                if (name == null || format == null) null
                else FileRef(key = uri.toString(), name = name, format = format, origin = Origin.READ_ONLY, uri = uri, place = uri.authority.orEmpty())
            }?.also { pendingNotice = getString(R.string.xr_editor_reopened_read_only) }
        }
        val r = ref ?: run {
            Log.w(TAG, "session $token is gone and could not be rebuilt")
            return null
        }
        Log.i(TAG, "session rebuilt after the process ended: ${r.origin} ${r.format.ext}")
        return DocumentSession(app, r).also { EditorSessions.restore(token, it) }
    }

    /**
     * Back (the system's, predictive): an open menu or dialog of the page closes first (window.__xrBack); otherwise
     * the chrome saves if changed and leaves - only once the save really ended well, else the editor stays open with
     * the save problem dialog.
     */
    private fun back(e: EditorEngine) {
        val close = { chrome?.close { leave() } ?: leave() }
        if (!e.ready) {
            close()
            return
        }
        e.call("return window.__xrBack ? __xrBack() : 'none';") { r, _ ->
            if (r == "closed") Log.i(TAG, "back: closed the page's menu / dialog") else close()
        }
    }

    // ---- keyboard language -> paragraph direction (plan C1, iOS currentInputModeDidChange) -------------------------

    /** the keyboard's language when it was last looked at (while the keyboard is up) */
    private var keyboardTag: String? = null
    private var keyboardSeen = false

    /**
     * Android tells apps nothing when the keyboard's language changes (Gboard's globe key, Samsung's space-bar swipe):
     * while the keyboard is up the current subtype is read every [KEYBOARD_POLL_MS] (one cheap system call, never per
     * keystroke); a change reaches the chrome, which changes the direction of an EMPTY paragraph only.
     */
    private val keyboardPoll: Runnable = object : Runnable {
        override fun run() {
            try {
                checkKeyboardLanguage()
            } catch (e: RuntimeException) {
                Log.w(TAG, "keyboard language: $e")
            }
            main.postDelayed(this, KEYBOARD_POLL_MS)
        }
    }

    private fun checkKeyboardLanguage() {
        val c = chrome ?: return
        if (!c.imeVisible) {
            keyboardSeen = false                 // the next keyboard starts a new observation
            return
        }
        val tag = keyboardLanguage()
        if (!keyboardSeen) {
            // the language the keyboard came up in is not a change: the document's own direction stays
            keyboardSeen = true
            keyboardTag = tag
            return
        }
        if (tag == keyboardTag) return
        keyboardTag = tag
        c.keyboardLanguageChanged(tag, composing = false)
    }

    /** The current keyboard's language ("ar", "en-US"); null when it names none (emoji, voice, a test keyboard). */
    @Suppress("DEPRECATION")
    private fun keyboardLanguage(): String? {
        val sub = getSystemService(InputMethodManager::class.java)?.currentInputMethodSubtype ?: return null
        return sub.languageTag.takeIf { it.isNotEmpty() } ?: sub.locale.takeIf { it.isNotEmpty() }?.replace('_', '-')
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
        exiting = true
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
            Log.i(TAG, "untouched new file removed: .${f.extension}")   // F-024: never the name in a release log
            val key = docSession?.ref?.key
            if (key != null) {
                val app = applicationContext
                work.io("forget the removed file") { RecentFiles.get(app).remove(key) }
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

        override fun write(bytes: ByteArray): SaveOutcome.SavedElsewhere? = when (val r = session.save(bytes)) {
            is SaveResult.Saved -> {
                work.ui("file facts") { refreshFacts() }
                null
            }
            is SaveResult.SavedAsCopy -> {
                rememberRef(r.ref)                   // now, on this thread: the process may end before the main thread runs
                work.ui("copy made") { copyMade(r.ref, r.notice) }
                // the engine hands this to whoever waits for the save: Back shows the notice BEFORE leaving
                SaveOutcome.SavedElsewhere(
                    r.notice?.let { n -> CopyNoticeText(n.title(this@EditorActivity), n.detail(this@EditorActivity), r.ref.name) },
                )
            }
            is SaveResult.Failed -> throw IOException(r.error.message ?: r.error.toString())
        }
    }

    /** The session's document moved (a copy): its record follows, unless the editor is finishing. Any thread. */
    private fun rememberRef(ref: FileRef) {
        val t = token ?: return
        if (!leaving) memory.remember(t, ref)
    }

    /** The edits now live in a copy in "Xrero Office": the title follows, Home's Recent lists it, the notice once. */
    private fun copyMade(ref: FileRef, notice: CopyNotice?) {
        edited = true
        val c = chrome
        if (c != null && c.fileName != ref.name) c.fileRenamed(ref.name)
        // while Back / Close is on its way out the chrome tells it in a dialog before leaving (a snackbar would go with
        // the screen); otherwise the snackbar, once
        if (notice != null && c?.leavingInProgress != true) c?.notify(notice.title(this))
        AppEditorLauncher.homeFile(ref)?.let { services.files.touch(it) }
        refreshFacts()
    }

    private fun refreshFacts() {
        val app = applicationContext
        val doc = engine?.document ?: return
        val session = docSession
        work.io("file facts") {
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
            val queued = work.io("share") {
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
                work.ui("share") {
                    if (intent != null) startSafely(intent)
                    else chrome?.notify(getString(com.xrero.office.ui.R.string.xr_file_share_failed))
                }
            }
            if (!queued) chrome?.notify(getString(com.xrero.office.ui.R.string.xr_file_share_failed))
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

        /** The copy notice's Show in Files: the system Files app at "Xrero Office" (where the copy is). */
        override fun showInFiles(): Boolean = XreroFiles.showInFiles(this@EditorActivity)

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
            work.io("copy on the first edit") {
                val notice = session.noteEdited()
                rememberRef(session.ref)
                if (notice != null) work.ui("copy made") { copyMade(notice.copy, notice) }
            }
        }

        /** An Export ▸ / Save As copy (directly in cacheDir/xr-export, checked by the chrome) in the share sheet. */
        override fun shareExport(file: File) {
            val app = applicationContext
            val title = file.name
            work.io("share a copy") {
                val intent = ShareOut.chooserForExport(app, file.path, title)
                work.ui("share a copy") {
                    if (intent != null) startSafely(intent)
                    else chrome?.notify(getString(com.xrero.office.editor.chrome.R.string.xrc_export_failed))
                }
            }
        }

        override fun fileInfo(): DocFileInfo? = facts

        /** Typed Arabic signatures in Amiri, the editors' own file (loaded once, when the Sign sheet first asks). */
        override fun arabicSignatureTypeface(): Typeface? = signatureFace
    }

    private val signatureFace: Typeface? by lazy { SignatureFont.load(assets) }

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
        private const val STATE_REF = "xr.editor.ref"

        /** how often the keyboard's language is looked at while the keyboard is up */
        private const val KEYBOARD_POLL_MS = 700L

        fun intent(context: Context, file: File, lang: String? = null): Intent =
            Intent(context, EditorActivity::class.java).putExtra(EXTRA_FILE, file.absolutePath).apply {
                if (lang != null) putExtra(EXTRA_LANG, lang)
            }
    }
}
