package com.xrero.office.editor

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.Choreographer
import android.view.KeyCharacterMap
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.inputmethod.InputMethodManager
import android.webkit.ConsoleMessage
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.compose.runtime.mutableStateOf
import androidx.webkit.ScriptHandler
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.xrero.office.BuildConfig
import com.xrero.office.bridge.AssetRoutes
import com.xrero.office.bridge.ClipboardPlan
import com.xrero.office.bridge.HostBridge
import com.xrero.office.bridge.WebViewSupport
import com.xrero.office.editor.chrome.bridge.SaveOutcome
import com.xrero.office.perf.PerfTrace
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.security.SecureRandom
import java.util.concurrent.ExecutorService
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** One command or log line from the editor page (iOS `parent.onCommand(cmd, param)`). */
data class EngineEvent(val cmd: String, val param: String = "")

/** "the last saved version is back on screen" (iOS RecoveryNotice): shown once, after a renderer loss. */
data class RecoveryNotice(val edited: Boolean, val at: Long = SystemClock.elapsedRealtime())

/**
 * One open document in the ONLYOFFICE 21.0 web editors: the WebView, its routes ([AssetRoutes]), the bridge
 * ([HostBridge] + web-android/xr-bridge-android.js) and the editor's life (load, save, renderer loss). The Android form
 * of iOS EditorWebView.Coordinator + EditorController (app/XreroOffice/Editor/EditorWebView.swift).
 *
 * Main thread only, except where noted. Native code reaches the editor only through [call] (on a tap, never per
 * keystroke); the editor reaches the app only through the bridge.
 */
class EditorEngine(
    private val activity: ComponentActivity,
    val document: EditorDocument,
    val lang: String,
    private val forceBase64: Boolean = false,
) : HostBridge.Host {

    /** The screen shows this; after a renderer loss the engine swaps a new WebView in (the old one is dead). */
    val container = FrameLayout(activity)
    var web: WebView? = null
        private set

    val support: WebViewSupport = WebViewSupport.check(activity)

    // ---- what the screen and the native controls read
    private val _state = MutableStateFlow<Map<String, Any?>>(emptyMap())
    /** xr-host.js's coalesced state ("hub" diffs merged): canUndo, modified, saved, bold, direction, title, ... */
    val state: StateFlow<Map<String, Any?>> = _state
    private val _events = MutableSharedFlow<EngineEvent>(extraBufferCapacity = 512)
    /** every ui command except "state", and every log line as EngineEvent("log", line) */
    val events: SharedFlow<EngineEvent> = _events
    /** the document ended the renderer twice within a minute: the screen offers Share / Back instead */
    val tooLarge = mutableStateOf(false)
    /** the last saved version was reopened after a renderer loss (the screen shows it for a moment) */
    val notice = mutableStateOf<RecoveryNotice?>(null)

    /**
     * The native editor chrome's feed (EngineEditorBridge), main thread: every "state" diff exactly as the page sent
     * it (O(changed keys) to apply), and null when a new page starts loading (the state starts again).
     */
    var stateDiffs: ((String?) -> Unit)? = null
    /** The native editor chrome's feed: every event of [events], as it is emitted (main thread). */
    var eventSink: ((EngineEvent) -> Unit)? = null

    /**
     * "ready" arrived for the current page: the document is on screen and can be typed in (xr-bridge-android.js sends
     * it once the page shows the document, F-017; the engine's own content-ready comes first, as "loaded")
     */
    var ready = false
        private set
    /** ms from loadUrl to the first "ready" of the current page; -1 while loading */
    var openMs = -1L
        private set
    /** ms from loadUrl to "loaded" (the engine has the document, before it is laid out and drawn); -1 before */
    var loadedMs = -1L
        private set
    /** pages loaded since the engine started (1 = the first open; recoveries and watchdog reloads add one) */
    var loads = 0
        private set
    /** the bridge transport the page uses: "arraybuffer" or "base64" */
    val transport: String get() = if (binary) "arraybuffer" else "base64"
    /** the activity is started (renderer losses in the background are not the document's fault, as on iOS) */
    var visible = false
    /** the first page was a pre-warmed one ([EditorWarmup], finding F-014): loaded behind Home, taken over here */
    var adopted = false
        private set

    private val main = Handler(Looper.getMainLooper())

    /**
     * The document's writes, exports and pictures, one at a time. NEVER shut down (F-029): the page can still send a
     * save after the activity was destroyed - Back saves, then onStop asks for another save, and its bytes arrive
     * after onDestroy - and that save is the user's document, so it is written, not refused. A shut-down executor
     * threw RejectedExecutionException inside the WebView's message callback there: the app process ended (a FATAL
     * EXCEPTION on WebView 124+, a Chromium JNI abort on WebView 109 / 113). The thread ends by itself after
     * [IO_IDLE_S] idle seconds, so a closed editor keeps no thread.
     */
    private val io: ExecutorService = ThreadPoolExecutor(1, 1, IO_IDLE_S, TimeUnit.SECONDS, LinkedBlockingQueue<Runnable>()) { r ->
        Thread(r, "xr-editor-io")
    }.apply { allowCoreThreadTimeOut(true) }

    /** the activity destroyed this engine: what the page still sends is answered, nothing new is shown */
    @Volatile private var closed = false
    private val routes = AssetRoutes(activity.assets) { kind, token -> ioOpen(kind, token) }
    private val bridge = HostBridge(this)
    private val binary = !forceBase64 && support.arrayBuffer
    private val scripts = ArrayList<ScriptHandler>()
    private val logLines = ArrayList<String>()

    @Volatile private var openToken = ""
    private val picks = java.util.concurrent.ConcurrentHashMap<String, Pair<String, ByteArray>>()
    private var staged: Triple<String, ByteArray, Long>? = null

    private var loadStarted = 0L
    private var reloads = 0
    private var edited = false
    private var terminations = listOf<Long>()
    private var pendingRecovery: RecoveryNotice? = null
    /** whoever waits for the save in progress (requestSave): each gets its outcome once, when that save ends */
    private val saveWaiters = ArrayList<(SaveOutcome) -> Unit>()
    /** when the app's own write last failed (the page then also ends that save with code 2: one notice, not two) */
    private var writeFailedAt = 0L
    private var loadedTheme = ""
    private var themeInFlight = ""
    private val watchdog = Runnable {
        if (!ready && reloads < 2 && web != null) {
            reloads++
            if (restoredUnsaved) {
                // the page took the reopened edits and never became ready: they are not offered again (a snapshot
                // the editor cannot open would stop every later open of the document for 40 s)
                log("recovery: the editor did not open the reopened edits - they are removed, the last saved version opens")
                recovery?.let { s -> background("recovery") { s.remove() } }
            }
            log("editor not ready after 40 s - reloading ($reloads)")
            load(keepReloadCount = true)
        }
    }

    // ---- saves in flight (F-002): a save started when the app leaves the screen must reach the file even when the
    // activity is destroyed under it (Don't keep activities, a language switch), and a reopened editor of the same
    // document must read the file only after that save wrote it
    /** a save of the page is running: from its "save start" log line (or the page's 'ok' to [requestSave]) to its end */
    private var saveRunning = false
    /** [requestSave] calls the page has not answered yet */
    private var saveAsked = 0
    /** saves the page ended ('save-end'): a late 'ok' of a save that already ended does not start a "running" one */
    private var saveEnds = 0
    /** Save As copies waiting for the user's format (their 'save-end' 1 does not end a save of the document) */
    private var saveAsOpen = 0

    /** a save asked for while another ran; [done] = the caller's (null: a background save, or its screen is gone) */
    private class Queued(val onlyIfModified: Boolean, val done: ((SaveOutcome) -> Unit)?)
    /**
     * Saves asked for while one ran: one save of the page at a time. When it ended they run as ONE save (an edit made
     * meanwhile is in it) - also after the activity was destroyed, while the page is still kept for the running save.
     */
    private val saveQueue = ArrayList<Queued>()
    /** this engine holds [saveKey] in [PendingSaves] (a save is asked for or runs) */
    private var pendingHeld = false
    private var afterDestroy: (() -> Unit)? = null
    /** the delay [saveTimeout] was posted with (the log names it) */
    private var saveTimeoutMs = SAVE_STUCK_MS
    private val saveTimeout = Runnable {
        val after = saveTimeoutMs
        log("save: no end after ${after / 1000.0} s - treated as ended")
        saveAsked = 0
        saveRunning = false
        // whoever waits keeps waiting for the write (the chrome's "Still saving" lets the user choose, as before); the
        // page is free again for the saves asked for meanwhile, and a closing screen closes
        saveStateChanged()
    }
    private val destroyTimeout = Runnable {
        log("closing: the save did not end in ${DESTROY_GRACE_MS / 1000} s - the page closes now")
        finishDestroy()
    }

    /**
     * The document's name in [PendingSaves]: its file / URI, or - set by the activity before [start] - the files
     * layer's session, so the next editor of the same document waits for this one's save.
     */
    var saveKey: String = document.file?.absolutePath ?: document.uri?.toString() ?: document.name

    // ---- F-002 round 2: the unsaved edits on disk ([RecoveryStore]) - a snapshot of the page's own bytes when the
    // screen loses the front (no save there: a save blocks the editor's input while it runs), reopened by the next
    // editor of the document after the process died. Only for a Word document that is a FILE ([RecoveryStore.eligible]:
    // its length + time tell whether the file changed since the snapshot; a content:// document has no such stamp, so
    // a snapshot of it could silently bring an old version back over a newer one made elsewhere). Every other document
    // keeps the ON_STOP save alone, as before.
    private val recovery: RecoveryStore? = RecoveryStore.keysOf(document)
        .takeIf { it.isNotEmpty() && RecoveryStore.eligible(document.file, document.kind) }
        ?.let { RecoveryStore(activity.filesDir, it) }
    /** the order in which the page captured its document for a save ("save start") or a snapshot (main thread) */
    private var captureSeq = 0L
    /** the capture order of the page's latest "save start" */
    private var saveCapture = 0L
    /** the snapshot this editor reopens (set before the first page load; the page fetches it once) */
    @Volatile private var restore: RecoveryStore.Found? = null
    @Volatile private var recoverToken = ""
    /** the page shows a reopened snapshot that no save has written yet: "unmodified" is not true of the file */
    private var restoredUnsaved = false
    /** documents written by this editor (the log line says which one: the save frequency) */
    private var saves = 0

    init {
        EditorWarmup.editorOpened()
    }

    /**
     * Opens the document (call once, when the screen is set up). False when this WebView cannot run the editor. A
     * pre-warmed page made for this editor ([EditorWarmup]: Word, same language, theme, layout, transport) is taken
     * over instead of loading a new one.
     */
    fun start(): Boolean {
        log(support.describe())
        if (!support.usable) return false
        if (PendingSaves.busy(saveKey)) {
            // the editor this one replaces (Android re-created the activity) is still writing the document: the page
            // reads the file once that save ended - never the version before it
            log("the previous editor of this document is still saving: opening when that save ended")
            PendingSaves.whenIdle(saveKey, DESTROY_GRACE_MS) {
                log("previous save ended: opening")
                if (!destroyed) openWithUnsavedEdits()
            }
        } else {
            openWithUnsavedEdits()
        }
        return true
    }

    /**
     * F-002: the first page, after a look for this document's unsaved edits on disk (IO thread, a few ms): a snapshot
     * left by an editor whose process died opens instead of the older file - silently, the text is simply there
     * again; the user's next save puts it into the file.
     */
    private fun openWithUnsavedEdits() {
        val store = recovery
        if (store == null) {
            openFirstPage()
            return
        }
        val file = document.file
        val queued = background("recovery") {
            val notes = ArrayList<String>()
            val found = try {
                store.find(file?.let { RecoveryStore.stampOf(it) }, file != null, System.currentTimeMillis(), notes)
            } catch (e: Exception) {
                notes += "recovery: look-up failed: $e"
                null
            }
            main.post {
                notes.forEach { log(it) }
                if (destroyed) return@post
                if (found != null) {
                    restore = found
                    val ago = (System.currentTimeMillis() - found.savedAt) / 1000
                    log("recovery: unsaved edits of $ago s ago found (${found.binSize} bytes, ${found.media.size} pictures): reopening them")
                }
                openFirstPage()
            }
        }
        if (!queued) openFirstPage()
    }

    /**
     * The first page: a pre-warmed one made for this editor ([EditorWarmup]: Word, same language, theme, layout,
     * transport) is taken over - not for reopened edits, the warm page opens the FILE - else a new one loads.
     */
    private fun openFirstPage() {
        if (restore == null) {
            val warm = EditorWarmup.take(activity, document, lang, binary)
            if (warm != null) {
                adopt(warm)
                return
            }
            log("no pre-warmed page (" + EditorWarmup.lastLog.ifEmpty { "none started in this process" } + ")")
        }
        createWebView()
        load()
        primeDrawingSoon()
    }

    // ------------------------------------------------------------------------------------------------ the WebView

    // F-014 round 3: a new page stays OFF the window until the engine has the document. Every frame of a WebView in the
    // window is composited and rasterised by the app's RenderThread (on the CI emulator in software, -gpu
    // swiftshader_indirect) on the same CPUs as the page's own boot (web-apps + 29 MB of sdk-all.js, the conversion,
    // the layout), and the boot is redrawn as it goes. A WebView that is not attached to a window draws no frame, while
    // its page runs at full speed (Chromium counts it as visible: no timer throttling - the pre-warmed page behind Home
    // boots that way; an INVISIBLE WebView in the window would be hidden, and throttled). So the page is laid out at the
    // editor area's size off the window and joins it when the engine has the document ("loaded"): drawn once, complete
    // (ColdOpenTest#offScreenUntilLoaded). Until then the area shows the page's own background colour under the
    // chrome's "Opening..." - not web-apps' skeleton. It joins earlier when the page reports an open failure or an
    // engine error (its own message may be on it), when the page has said nothing for [OFFSCREEN_QUIET_MS] (every line
    // of its log is progress: xr-host ready, the document asked for, converted ...), and at the latest [OFFSCREEN_MAX_MS]
    // after the page was made. A fixed 10 s was too short on a slow host: build 47979983559 (API 36 phone), a cold
    // presentation asked for its document at 9.05 s and the engine had it at 15.4 s, but the page joined the window by
    // the 10 s fallback (ColdOpenTest#slide failed) - main's own cold slide open takes up to 16.5 s on that leg.
    /** the editor WebView while it is kept off the window; null once it is in the window (or there is none) */
    private var offScreen: WebView? = null
    private var offScreenFrom = 0L
    private val onScreenAnyway = Runnable {
        val since = SystemClock.elapsedRealtime() - offScreenFrom
        showOnScreen(if (since >= OFFSCREEN_MAX_MS - 100) "the engine had no document ${OFFSCREEN_MAX_MS / 1000} s after the load"
                     else "the engine had no document and the page said nothing for ${OFFSCREEN_QUIET_MS / 1000} s")
    }

    /** (re)arms the off-window fallback: [OFFSCREEN_QUIET_MS] from now, never later than [OFFSCREEN_MAX_MS] after the page was made */
    private fun armOnScreenAnyway() {
        main.removeCallbacks(onScreenAnyway)
        val now = SystemClock.elapsedRealtime()
        val at = minOf(now + OFFSCREEN_QUIET_MS, offScreenFrom + OFFSCREEN_MAX_MS)
        main.postDelayed(onScreenAnyway, maxOf(0L, at - now))
    }

    init {
        // the page off the window keeps the editor area's size (it lays out as it will be shown: no re-layout then)
        container.addOnLayoutChangeListener { _, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom ->
            val w = offScreen
            if (w != null && (right - left != oldRight - oldLeft || bottom - top != oldBottom - oldTop)) sizeOffScreen(w)
        }
    }

    private fun createWebView(): WebView {
        // before the constructor, as before configure() existed: this call starts Chromium's provider, so
        // XR.editor.webview keeps timing the constructor alone (run 47656330490: +118-137 ms there when it came after)
        WebView.setWebContentsDebuggingEnabled(BuildConfig.DEBUG)
        val w = PerfTrace.webView { WebView(activity) }
        configure(w, theme())
        // plan 2.3 / risk 2: the renderer is important while the editor is on screen; off the window it works for the
        // screen too, so it is not waived there (as the pre-warmed page); [showOnScreen] sets the editor's own policy
        w.setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false)
        w.webViewClient = client
        w.webChromeClient = chrome
        if (!bridge.install(w)) log("bridge: WEB_MESSAGE_LISTENER missing")
        container.setBackgroundColor(pageBackground(theme()))
        web = w
        offScreen = w
        sizeOffScreen(w)
        offScreenFrom = SystemClock.elapsedRealtime()
        armOnScreenAnyway()
        return w
    }

    /** the off-window page at the editor area's size (before the area's first layout: the window's content, the display) */
    private fun sizeOffScreen(w: WebView) {
        val content = activity.window?.peekDecorView()?.findViewById<View>(android.R.id.content)
        val metrics = activity.resources.displayMetrics
        val (width, height) = when {
            container.width > 0 && container.height > 0 -> container.width to container.height
            content != null && content.width > 0 && content.height > 0 -> content.width to content.height
            else -> metrics.widthPixels to metrics.heightPixels
        }
        if (w.width == width && w.height == height) return
        w.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
        w.layout(0, 0, width, height)
    }

    /**
     * The off-window page joins the window (once). The log line gives [why], the time since the load and the size the
     * page was laid out at off the window, read BEFORE it joins (ColdOpenTest#offScreenUntilLoaded: it must be the
     * editor area's size - the document is not laid out again when it shows).
     */
    private fun showOnScreen(why: String) {
        main.removeCallbacks(onScreenAnyway)
        val w = offScreen ?: return
        offScreen = null
        if (w !== web || destroyed) return
        val laidOut = "${w.width}x${w.height}"
        val area = "${container.width}x${container.height}"
        dropPrimer()
        w.setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, true)
        container.addView(w, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        log("on screen: $why (${SystemClock.elapsedRealtime() - loadStarted} ms after the load; laid out $laidOut off the window, editor area $area)")
    }

    // F-014 round 5: the drawing primer. The first frame a WebView draws in this process costs 1.3-1.9 s on the CI
    // emulator whatever the page shows (software GL: the in-process GPU thread, its GL context and shaders start then).
    // perf-fix 47979988201, 2 GB head rows, the first DrawFrame after the page joined the window at 'loaded': 1531-1595
    // ms for a NEW, empty document, 1772-1868 ms for 50 pages - most of it does not depend on the content, and with the
    // page off the window until 'loaded' (round 3) all of it came after the engine had the document, inside 'ready'.
    // So while the editor page boots off the window, a small static page in the editor's own background colour (no
    // script, no bridge, not focusable, hidden from accessibility, under the real page's place) is put in the editor
    // area right after the screen's first frame and drawn once: the drawing start-up runs on the RenderThread / GPU
    // thread while the page's boot runs on the renderer's main thread (single-threaded JS: the other CPU was mostly idle
    // then, round 2's investigation). It leaves when the page joins the window. The area looks as before (the page
    // background under the chrome's "Opening..."). Cold opens only: the pre-warmed page's path is not touched.
    private var primer: WebView? = null
    private var primerAsked = false

    /** starts the primer after the screen's next frame (it must not hold that frame back), [PRIMER_LATEST_MS] at the latest */
    private fun primeDrawingSoon() {
        if (offScreen == null || primerAsked) return
        val go = Runnable { startPrimer() }
        container.viewTreeObserver.addOnPreDrawListener(object : ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                if (container.viewTreeObserver.isAlive) container.viewTreeObserver.removeOnPreDrawListener(this)
                main.post(go)                    // after this traversal and its frame
                return true
            }
        })
        main.postDelayed(go, PRIMER_LATEST_MS)
    }

    private fun startPrimer() {
        if (primerAsked || destroyed || offScreen == null) return
        primerAsked = true
        val t0 = SystemClock.elapsedRealtime()
        val p = try {
            WebView(activity)
        } catch (t: Throwable) {
            log("drawing primer: none (${t.javaClass.simpleName})")
            return
        }
        val bg = pageBackground(theme())
        val css = "#" + Integer.toHexString(bg and 0xFFFFFF).padStart(6, '0')   // not String.format: Arabic digits
        p.setBackgroundColor(bg)
        p.isFocusable = false
        p.isFocusableInTouchMode = false
        p.isClickable = false
        p.isLongClickable = false
        p.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        p.settings.javaScriptEnabled = false
        p.settings.allowFileAccess = false
        p.settings.allowContentAccess = false
        // text in the background colour: drawn (Latin and Arabic glyphs), not seen
        p.loadDataWithBaseURL(null, "<!DOCTYPE html><html><head><meta name=\"viewport\" content=\"width=device-width\"></head>" +
            "<body style=\"margin:0;background:$css;color:$css;font:16px sans-serif\">Xrero Office \u0645\u0631\u062D\u0628\u0627</body></html>",
            "text/html", "utf-8", null)
        container.addView(p, 0, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        primer = p
        log("drawing primer: in the window ${t0 - loadStarted} ms after the load (made in ${SystemClock.elapsedRealtime() - t0} ms)")
        // ready to draw -> the next frame draws it; the frame after that starts once that draw is done (a WebView's
        // draw holds the UI thread until the RenderThread has finished it)
        p.postVisualStateCallback(1, object : WebView.VisualStateCallback() {
            override fun onComplete(requestId: Long) {
                if (primer !== p) return
                Choreographer.getInstance().postFrameCallback {
                    Choreographer.getInstance().postFrameCallback {
                        val now = SystemClock.elapsedRealtime()
                        if (primer === p) log("drawing primer: drawn ${now - loadStarted} ms after the load (${now - t0} ms after it was made)")
                    }
                }
            }
        })
    }

    /** the primer leaves (the page joins the window, or the editor closes) */
    private fun dropPrimer() {
        val p = primer ?: return
        primer = null
        container.removeView(p)
        main.post { p.destroy() }                // not in the way of the page's own first frame
    }

    /**
     * Takes over a pre-warmed page ([EditorWarmup.take]): its WebView joins this screen with this engine's clients and
     * renderer policy, its bridge's host hands everything to this engine (the page's events and log so far first), its
     * document-start scripts become this engine's (a reload or a renderer recovery loads a normal page), and the page
     * gets this document: its name and its /xr-io/open route with a new token. From here it is the normal open: the
     * 40 s watchdog, "loaded", "ready" (XR.editor.load / XR.editor.loaded start here).
     */
    private fun adopt(warm: EditorWarmup.Warm) {
        val w = warm.web
        w.webViewClient = client
        w.webChromeClient = chrome
        w.setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, true)
        container.addView(w, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        web = w
        adopted = true
        removeScripts()
        scripts += warm.scripts
        reloads = 0
        ready = false
        edited = false
        openMs = -1
        loadedMs = -1
        loads++
        _state.value = emptyMap()
        stateDiffs?.invoke(null)
        routes.media.clear()
        picks.clear()
        openToken = token()
        loadedTheme = warm.key.theme
        themeInFlight = ""
        log("load #$loads: ${document.kind.doctype} '${document.name}' lang=$lang theme=$loadedTheme layout=${warm.key.layout} " +
            "(window ${activity.resources.configuration.screenWidthDp} dp) bridge=$transport - the pre-warmed page " +
            "(started ${SystemClock.elapsedRealtime() - warm.startedAt} ms ago, ${warm.host.stage()})")
        main.removeCallbacks(watchdog)
        main.postDelayed(watchdog, WATCHDOG_MS)
        loadStarted = SystemClock.elapsedRealtime()
        PerfTrace.pageLoad()
        warm.host.adopt(this, JSONObject().put("title", document.name).put("open", "${AssetRoutes.ORIGIN}/xr-io/open/$openToken"))
    }

    private fun destroyWebView(w: WebView) {
        dropPrimer()
        if (offScreen === w) {
            offScreen = null
            main.removeCallbacks(onScreenAnyway)
        }
        container.removeView(w)
        w.destroy()
        if (web === w) web = null
    }

    private val client = object : WebViewClient() {
        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
            routes.intercept(request.url)

        // the page never leaves the app's own host (a document's links are M4: opened outside, after a question)
        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
            val u = request.url
            if (ownNavigation(u)) return false
            log("navigation refused: ${u.scheme}://${u.host}")
            return true
        }

        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
            rendererGone(view, detail.didCrash())
            return true                          // handled: the app goes on (never the system's "app has stopped")
        }
    }

    private val chrome = object : WebChromeClient() {
        override fun onConsoleMessage(m: ConsoleMessage): Boolean {
            if (m.messageLevel() == ConsoleMessage.MessageLevel.ERROR) {
                val where = (m.sourceId() ?: "").substringAfterLast('/')
                log("console: " + (m.message() ?: "").take(400) + " @ " + where + ":" + m.lineNumber())
            }
            return true
        }
    }

    /**
     * Loads the editor page for [document]: the bridge config + xr-bridge-android.js and xr-host.js at document start
     * in every frame of the app's origin, then xr-editor.html with doctype / title / lang / theme / layout. The layout
     * (plan S6 / 9.8) is chosen here from the WINDOW width and kept for the page's life: a later resize never reloads.
     */
    fun load(keepReloadCount: Boolean = false) {
        val w = web ?: return
        if (!keepReloadCount) reloads = 0
        ready = false
        edited = false
        openMs = -1
        loadedMs = -1
        loads++
        _state.value = emptyMap()
        stateDiffs?.invoke(null)
        routes.media.clear()
        picks.clear()
        openToken = token()
        restoredUnsaved = false                  // set again by the page's 'restored' when it opens a snapshot
        val r = restore
        recoverToken = if (r != null) token() else ""
        if (r != null) routes.media.putAll(r.media)
        loadedTheme = theme()
        themeInFlight = ""
        removeScripts()
        if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            val rules = setOf(AssetRoutes.ORIGIN)
            scripts += WebViewCompat.addDocumentStartJavaScript(w, bridgeScript(), rules)
            scripts += WebViewCompat.addDocumentStartJavaScript(w, hostScript, rules)
            // the Android keyboard layer (web-android/xr-android-input.js, feat/ime): after xr-host.js, same origin
            // rule; it installs itself in the editor frames only (Word) and does nothing in any other frame
            inputScript?.let { scripts += WebViewCompat.addDocumentStartJavaScript(w, it, rules) }
                ?: log("android input layer: web/xr-android-input.js missing - NOT loaded")
        }
        val layout = layoutOf(activity)
        val url = pageUrl(document.kind.doctype, document.name, lang, loadedTheme, layout)
        log("load #$loads: ${document.kind.doctype} '${document.name}' lang=$lang theme=$loadedTheme layout=$layout " +
            "(window ${activity.resources.configuration.screenWidthDp} dp) bridge=$transport")
        main.removeCallbacks(watchdog)
        main.postDelayed(watchdog, WATCHDOG_MS)
        loadStarted = SystemClock.elapsedRealtime()
        PerfTrace.pageLoad()
        w.loadUrl(url)
    }

    private fun removeScripts() {
        if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            for (s in scripts) s.remove()
        }
        scripts.clear()
    }

    private val hostScript: String get() = EditorEngine.hostScript(activity)
    private val inputScript: String? get() = EditorEngine.inputScript(activity)

    /** window.XreroHost for every frame: the config line + web-android/xr-bridge-android.js */
    private fun bridgeScript(): String {
        val cfg = hostConfig(lang, document.name, loadedTheme, binary).put("open", "${AssetRoutes.ORIGIN}/xr-io/open/$openToken")
        val r = restore
        if (r != null && recoverToken.isNotEmpty()) {
            // F-002: the page opens the snapshot's own bytes (and its pictures) instead of the file
            cfg.put("restore", JSONObject().put("bin", "${AssetRoutes.ORIGIN}/xr-io/recover/$recoverToken")
                .put("media", JSONArray(r.media.keys.toList())))
        }
        return EditorEngine.bridgeScript(activity, cfg)
    }

    private fun theme() = themeOf(activity)

    private fun token(): String {
        val b = ByteArray(16)
        SecureRandom().nextBytes(b)
        return b.joinToString("") { "%02x".format(it) }
    }

    // ------------------------------------------------------------------------------------------- bytes to the page

    /** /xr-io/<kind>/<token> (WebView IO thread): the open document, streamed; a picked picture (once). */
    private fun ioOpen(kind: String, token: String): Pair<String, InputStream>? = when (kind) {
        "open" -> if (token == openToken) {
            val delay = if (BuildConfig.DEBUG) debugOpenDelayMs else 0L
            if (delay > 0) Thread.sleep(delay)          // debug builds only (CI): a slow provider - the page is still opening
            document.kind.mime to document.open(activity.contentResolver)
        } else {
            null
        }
        "pick" -> picks.remove(token)?.let { it.first to ByteArrayInputStream(it.second) }
        "recover" -> restore?.takeIf { token.isNotEmpty() && token == recoverToken }?.let { "application/octet-stream" to it.bin.inputStream() }
        else -> null
    }

    // ------------------------------------------------------------------------------------------- bridge commands

    override fun save(name: String, bytes: ByteArray, done: (String?) -> Unit) {
        val t0 = SystemClock.elapsedRealtime()
        val delay = if (BuildConfig.DEBUG) debugWriteDelayMs else 0L
        val capture = saveCapture
        val store = recovery
        val file = document.file
        val queued = background("save") {
            if (delay > 0) Thread.sleep(delay)          // debug builds only (CI): a slow storage
            var elsewhere: SaveOutcome.SavedElsewhere? = null
            val err = try {
                elsewhere = document.write(activity.contentResolver, bytes)
                null
            } catch (e: Exception) {
                e.message ?: e.toString()
            }
            // F-002: a snapshot older than what was just written goes; a newer one stays (same IO thread, in order)
            val note = if (err == null && store != null) {
                try { store.afterSave(capture, file?.let { RecoveryStore.stampOf(it) }) } catch (e: Exception) { "recovery: $e" }
            } else {
                null
            }
            main.post {
                // always answered, also after the editor closed (F-029, CloseCrashTest a): HostBridge's answer to a
                // page that is gone is safe, and the page's last save must hear that it reached the document
                done(err)
                val ms = SystemClock.elapsedRealtime() - t0
                if (err == null) {
                    saves++
                    restoredUnsaved = false
                    log(
                        (if (elsewhere != null) "saved to a copy in Xrero Office (not the file that was opened): " else "saved to the document: ") +
                            "${bytes.size} bytes, written and read back in $ms ms (save $saves of this editor)",
                    )
                    note?.let { log(it) }
                    emit("saved", bytes.size.toString())
                    // whoever waits (Back) hears where the edits went: a copy must be told before the editor leaves
                    endSave(elsewhere ?: SaveOutcome.Saved)
                } else {
                    log("save failed: $err")
                    writeFailedAt = SystemClock.elapsedRealtime()
                    emit("save-failed", err)
                    endSave(SaveOutcome.Failed(err))
                }
                written()
            }
        }
        if (!queued) done(CLOSED)
    }

    override fun export(name: String, bytes: ByteArray, done: (String?) -> Unit) {
        val queued = background("export") {
            val dir = File(activity.cacheDir, "xr-export").apply { mkdirs() }
            val out = File(dir, name.substringAfterLast('/').ifEmpty { "export" })
            val err = try {
                out.writeBytes(bytes)
                null
            } catch (e: Exception) {
                e.message ?: e.toString()
            }
            main.post {
                done(err)
                if (err == null) emit("export", out.path) else emit("export-failed", err)
            }
        }
        if (!queued) done(CLOSED)
    }

    override fun media(name: String, bytes: ByteArray) {
        routes.media[name] = bytes
    }

    /**
     * The page's snapshot of the unsaved edits ([snapshot]): kept on disk with the document's pictures, on the IO
     * thread in the order the page captured it relative to its saves. [done]: null = kept.
     */
    override fun snapshot(name: String, bytes: ByteArray, done: (String?) -> Unit) {
        val store = recovery
        if (store == null) {
            done("no snapshots for this document")
            return
        }
        val order = ++captureSeq
        val media = HashMap(routes.media)
        val file = document.file
        val t0 = SystemClock.elapsedRealtime()
        val queued = background("snapshot") {
            val err = try {
                store.write(order, name, bytes, media, file?.let { RecoveryStore.stampOf(it) })
                null
            } catch (e: Exception) {
                e.message ?: e.toString()
            }
            main.post {
                done(err)
                log(if (err == null) "snapshot kept: ${bytes.size} bytes, ${media.size} pictures, in ${SystemClock.elapsedRealtime() - t0} ms"
                    else "snapshot not kept: $err")
            }
        }
        if (!queued) done(CLOSED)
    }

    /** Set by the screen: shows the system photo picker and calls back with the chosen picture (null = cancelled). */
    var pickImage: ((done: (Uri?) -> Unit) -> Unit)? = null

    override fun pick(filter: String, done: (JSONObject?) -> Unit) {
        val s = staged
        staged = null
        if (s != null && SystemClock.elapsedRealtime() - s.third < 10_000) {   // the PDF bar's picture (iOS PDFStagedPick)
            done(pickAnswer(s.first, mimeOf(s.first), s.second))
            return
        }
        val picker = pickImage
        if (picker == null || closed) {
            if (closed) log("picture: none, the editor has closed")   // the picker of a destroyed screen cannot start
            done(null)
            return
        }
        picker.invoke { uri ->
            if (uri == null) {
                done(null)
            } else {
                val queued = background("picture") {
                    val got = try { readPicture(uri) } catch (e: Exception) { null }
                    main.post { done(got?.let { pickAnswer(it.first, mimeOf(it.first), it.second) }) }
                }
                if (!queued) done(null)
            }
        }
    }

    private fun pickAnswer(name: String, mime: String, bytes: ByteArray): JSONObject {
        val t = token()
        picks[t] = mime to bytes
        return JSONObject().put("name", name).put("url", "${AssetRoutes.ORIGIN}/xr-io/pick/$t")
    }

    /** a picture the document can hold: PNG / JPEG / GIF / WebP as they are, anything else (HEIC ...) as JPEG */
    private fun readPicture(uri: Uri): Pair<String, ByteArray> {
        val cr = activity.contentResolver
        val type = cr.getType(uri).orEmpty()
        val bytes = cr.openInputStream(uri)?.use { it.readBytes() } ?: error("cannot read")
        val ext = when (type) { "image/png" -> "png"; "image/jpeg" -> "jpg"; "image/gif" -> "gif"; "image/webp" -> "webp"; else -> "" }
        if (ext.isNotEmpty()) return "image.$ext" to bytes
        val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: error("not a picture")
        val out = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.JPEG, 90, out)
        return "image.jpg" to out.toByteArray()
    }

    private fun mimeOf(name: String) = when (name.substringAfterLast('.').lowercase()) {
        "png" -> "image/png"; "gif" -> "image/gif"; "webp" -> "image/webp"; else -> "image/jpeg"
    }

    override fun ui(c: String, p: String) {
        when (c) {
            "state" -> {                         // at most one diff per frame while typing: O(changed keys)
                applyState(p)
                stateDiffs?.invoke(p)
                return
            }
            "modified" -> edited = p == "1"
            "save-end" -> {                      // the page ended a save (xr-bridge-android.js EndSave wrapper)
                saveEnded(p)
                return
            }
            "restored" -> {                      // the page opened the snapshot's bytes (xr-bridge-android.js)
                restoredUnsaved = true
                restore = null
                recovery?.let { s -> background("recovery") { s.reopened() } }
                log("recovery: the unsaved edits are back on screen ($p bytes); the next save writes them")
                return
            }
            "restore-failed" -> {                // the snapshot could not be read: the file opened instead
                restore = null
                log("recovery: the snapshot could not be reopened ($p) - the last saved version opened")
                return
            }
            "close" -> log("page command: close (t=${SystemClock.elapsedRealtime()})")   // F-011 diagnostics
            // the engine has the document (xr-host.js content-ready): the page is alive, so the watchdog stops; the
            // bridge sends "ready" once the document is laid out and drawn (or says in the log why it gave up waiting)
            "loaded" -> {
                main.removeCallbacks(watchdog)
                if (loadedMs < 0) {
                    loadedMs = SystemClock.elapsedRealtime() - loadStarted
                    log("loaded in $loadedMs ms (load #$loads)")
                    PerfTrace.editorLoaded()
                }
                showOnScreen("the engine has the document")
                return
            }
            "ready" -> {
                showOnScreen("ready")            // a page that never said "loaded"
                ready = true
                if (restore != null) {
                    restore = null
                    log("recovery: the page did not take the snapshot - the last saved version opened")
                }
                main.removeCallbacks(watchdog)
                if (openMs < 0) {
                    openMs = SystemClock.elapsedRealtime() - loadStarted
                    log("ready in $openMs ms (load #$loads)")
                    PerfTrace.editorReady()
                }
                syncTheme()
            }
            "copied" -> {
                copied(p)
                return
            }
            "paste" -> {
                paste()
                return
            }
            // "saveas": the native chrome shows the format list and answers __xrSaveAs(ext) ('' = cancelled)
        }
        emit(c, p)
        val r = pendingRecovery
        if (c == "ready" && r != null) {        // the reopened document is on screen again
            pendingRecovery = null
            val ms = SystemClock.elapsedRealtime() - r.at
            log("recovered: last saved version back on screen in $ms ms")
            notice.value = RecoveryNotice(r.edited)
            emit("recovered", if (r.edited) "edited" else "")
        }
    }

    override fun log(m: String) {
        // xr-host.js LocalFileSave: every save of the page (also the user's own Save) starts with this line; a Save As
        // then waits for the user's format - the document itself is not being written while it waits
        if (m.startsWith("save start")) {
            saveCapture = ++captureSeq           // the page captures its document right after this line
            if (!saveRunning) {
                saveRunning = true
                saveStateChanged()
            }
        } else if (m.startsWith("save as: asking for a format")) {
            saveAsOpen++
            if (saveRunning) {
                saveRunning = false
                saveStateChanged()
            }
        }
        if (logLines.size >= MAX_LOG) logLines.subList(0, MAX_LOG / 10).clear()
        logLines += m
        if (BuildConfig.DEBUG) Log.i(TAG, m)
        val e = EngineEvent("log", m)
        _events.tryEmit(e)
        eventSink?.invoke(e)
        // the page's message about it may be on screen (xr-host.js: LocalStartOpen's 'open failed', asc_onError)
        if (offScreen != null && (m.startsWith("open failed") || m.startsWith("engine error"))) showOnScreen("the page said: " + m.take(80))
        else if (offScreen != null && !m.startsWith("drawing primer")) armOnScreenAnyway()   // the page is working: OFFSCREEN_QUIET_MS more
    }

    /** the editor log so far (main thread) */
    fun logSnapshot(): List<String> = ArrayList(logLines)

    private fun emit(c: String, p: String) {
        val e = EngineEvent(c, p)
        _events.tryEmit(e)
        eventSink?.invoke(e)
    }

    private fun applyState(json: String) {
        val o = try { JSONObject(json) } catch (e: JSONException) { return }
        val m = HashMap(_state.value)
        val keys = o.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            val v = o.opt(k)
            m[k] = if (v == JSONObject.NULL) null else v
        }
        _state.value = m
    }

    // ------------------------------------------------------------------------------------------- calls into the page

    /**
     * Runs [body] - the body of a JavaScript function, ending in `return <value>` when a result is wanted - inside the
     * editor's IFRAME realm (window.__xrApi, Asc.editor and the __xr* hooks of xr-host.js live there), exactly like iOS
     * Coordinator.call. [done] gets the value (String, Number, Boolean, JSONObject / JSONArray, or null) or an error:
     * "no editor", "no editor frame", "error: <JS exception>". On a tap, never per keystroke.
     */
    fun call(body: String, done: ((Any?, String?) -> Unit)? = null) {
        val w = web
        if (w == null || tooLarge.value) {
            done?.invoke(null, "no editor")
            return
        }
        val src = JSONArray().put(body).toString()
        val js = "(function(){var f=document.querySelector('iframe');var w=f&&f.contentWindow;" +
            "if(!w||!w.Function)return {e:'no editor frame'};" +
            "try{var v=(new w.Function($src[0])).call(w);return {v:(v===undefined?null:v)};}" +
            "catch(e){return {e:'error: '+(e&&e.message||e)};}})()"
        w.evaluateJavascript(js) { result ->
            if (done == null) return@evaluateJavascript
            val o = try { JSONObject(result ?: "null") } catch (e: JSONException) { null }
            when {
                o == null -> done(null, "js error: ${result?.take(200)}")
                o.has("e") -> done(null, o.optString("e"))
                else -> done(o.opt("v").let { if (it == JSONObject.NULL) null else it }, null)
            }
        }
    }

    /**
     * The shell's save entry point (iOS requestSave): engine -> x2t -> the "save" message -> the document. [done]
     * runs once: [SaveOutcome.Saved] when the file is written and read back; [SaveOutcome.Failed] when the write or
     * the page's conversion failed (the page's 'save-end' 2, at once - never a timeout) or the page ended; at once
     * [SaveOutcome.Unmodified] when there was nothing to save (or, while another save runs, when THAT save ends) and
     * [SaveOutcome.NoEditor] when no editor page is up.
     */
    fun requestSave(onlyIfModified: Boolean = false, done: ((SaveOutcome) -> Unit)? = null) {
        if (destroyed) {
            done?.invoke(SaveOutcome.NoEditor)
            return
        }
        startSave(onlyIfModified, done)
    }

    /**
     * One save of the page at a time (sdkjs would start a second one in the middle of the first): asked for while one
     * is asked for or runs (ON_STOP's, the user's own Save), it waits in [saveQueue] and runs when that one ended, so
     * an edit made meanwhile is in it - and whoever waits hears how THAT save went. Also used for the queued saves of
     * a destroyed screen whose page is still kept for the running save ([destroy]).
     */
    private fun startSave(onlyIfModified: Boolean, done: ((SaveOutcome) -> Unit)?) {
        if (saving) {
            saveQueue += Queued(onlyIfModified, done)
            return
        }
        if (web == null || torn) {
            done?.invoke(SaveOutcome.NoEditor)
            return
        }
        if (!ready && loadedMs < 0) {
            // the page has no document yet (it opens): nothing of it can be unsaved, and it must not be asked - a
            // pre-warmed page has its save entry before it has a document, and that threw ("reading 'asc_Save'"): Back
            // while a document opened kept the editor open with "Couldn't save" (ui run 47720113773). A cold page has
            // no save entry yet ("no save entry": NoEditor), so this is the answer a cold page gave.
            log("save: the page has no document yet - nothing to save")
            done?.invoke(SaveOutcome.NoEditor)
            return
        }
        // the waiter is in the list before the page can answer, so a fast save cannot end unseen
        var answered = false
        val waiter: ((SaveOutcome) -> Unit)? = done?.let { d -> { o: SaveOutcome -> if (!answered) { answered = true; d(o) } } }
        waiter?.let { saveWaiters += it }
        // no composition flush: a word still being composed is in the ON_STOP save without it (LifecycleTest e / e3),
        // and ending it while the editor can be seen restarts the keyboard's input mid-word. A reopened snapshot is not
        // in the file yet, whatever the page's "modified" says (it opened it unmodified).
        val check = if (onlyIfModified && !restoredUnsaved) {
            "try{var a=w.Asc&&w.Asc.editor||w.editor;if(a){var m=a.isDocumentModified?a.isDocumentModified():" +
                "(a.asc_isDocumentModified?a.asc_isDocumentModified():true);if(!m)return 'unmodified';}}catch(e){}"
        } else ""
        val js = "var w=window;$check" +
            "if(w.DesktopOfflineAppDocumentStartSave){w.DesktopOfflineAppDocumentStartSave(false);return 'ok';}" +
            "if(w.AscDesktopEditor_Save){w.AscDesktopEditor_Save();return 'ok';}return 'no save entry';"
        val endsBefore = saveEnds
        saveAsked++
        saveStateChanged()
        call(js) { r, e ->
            val res = (r as? String) ?: e ?: "?"
            log("native save request: $res")
            saveAsked = maxOf(0, saveAsked - 1)
            if (res == "ok") {
                // the page's save runs now (its "save start" line may come before or after this answer; a save that
                // already ended before it does not start a "running" one); the waiter ends with this save
                if (saveEnds == endsBefore && !torn) saveRunning = true
            } else if (waiter != null && saveWaiters.remove(waiter)) {
                waiter(
                    when {
                        res == "unmodified" -> SaveOutcome.Unmodified
                        e == "no editor" || e == "no editor frame" || res == "no save entry" -> SaveOutcome.NoEditor
                        else -> SaveOutcome.Failed(res)
                    },
                )
            }
            saveStateChanged()
        }
    }

    /**
     * ON_STOP (plan 2.2; iOS saves on willResignActive): the document is written to its file if it changed. Not when
     * the screen merely loses the front - a full save blocks the editor's input while it runs, and there the user may
     * still see the editor and come straight back ([snapshot] covers that moment). A save already running when the app
     * leaves again is followed by one more, so an edit made in between reaches the file too.
     */
    fun saveInBackground(why: String) {
        if (!ready || web == null || tooLarge.value || destroyed) return
        if (saving) {
            if (saveQueue.none { it.done == null }) {
                saveQueue += Queued(onlyIfModified = true, done = null)
                log("background save ($why): after the save in progress")
            } else {
                log("background save ($why): already queued after the save in progress")
            }
            return
        }
        log("background save ($why)")
        startSave(onlyIfModified = true, done = null)
    }

    /**
     * F-002: the screen lost the front (Overview, another window, Home on its way to ON_STOP) - from here the process
     * can end within milliseconds. The page hands over its own document bytes (no conversion, no long action: the
     * editor's input is never blocked) and they are kept on disk ([RecoveryStore]); nothing is sent when nothing
     * changed since the last snapshot. When the document equals its file, an old snapshot goes.
     */
    fun snapshot(why: String) {
        val store = recovery ?: return
        if (!ready || web == null || tooLarge.value || destroyed) return
        call("return window.__xrSnapshot ? window.__xrSnapshot() : 'no snapshot hook';") { r, e ->
            val res = (r as? String) ?: e ?: "?"
            log("snapshot ($why): $res")
            // the page says the document equals its file: a snapshot left from before is not needed (not while a
            // save runs - the file may not hold its capture yet - nor for a reopened snapshot no save wrote yet)
            if (res == "unmodified" && !saving && !restoredUnsaved) background("recovery") { store.remove() }
        }
    }

    /** The page ended a save with [code] (0 = this file written, 1 = a Save As copy / cancelled, else failed). */
    private fun saveEnded(code: String) {
        saveEnds++
        if (code == "1" && saveAsOpen > 0) {
            saveAsOpen--                         // a Save As copy ended: not the end of a save of the document
            return
        }
        saveRunning = false
        when (code) {
            "0" -> endSave(SaveOutcome.Saved)               // the write's own answer normally came first
            "1" -> endSave(SaveOutcome.Unmodified)          // a copy, not this file: whoever waited on "unmodified"
            else -> {
                val reason = "the editor could not save the document (code $code)"
                // the app's own write failure ends in code 2 too: that one was already said
                if (SystemClock.elapsedRealtime() - writeFailedAt > 5_000) {
                    log("save failed in the page: $reason")
                    emit("save-failed", reason)
                }
                endSave(SaveOutcome.Failed(reason))
            }
        }
        saveStateChanged()
    }

    private fun endSave(outcome: SaveOutcome) {
        if (saveWaiters.isEmpty()) return
        val waiting = ArrayList(saveWaiters)
        saveWaiters.clear()
        for (w in waiting) w(outcome)
    }

    /** The app wrote (or failed to write) the page's bytes: the page's 'save-end' follows at once. */
    private fun written() {
        if (destroyed && saveQueue.isEmpty()) {
            // the screen is gone and the bytes are on disk: nothing waits for the page any more (with saves queued
            // behind this one the page's own end of it comes first - a save started before it would be refused)
            saveRunning = false
            saveAsked = 0
            saveStateChanged()
            return
        }
        if (saving) {
            main.removeCallbacks(saveTimeout)
            saveTimeoutMs = SAVE_END_WAIT_MS
            main.postDelayed(saveTimeout, SAVE_END_WAIT_MS)
        }
    }

    /**
     * After every change of [saveRunning] / [saveAsked]: while a save is asked for or runs the document is held in
     * [PendingSaves] (a re-created editor of it waits) and a stuck save is given up after [SAVE_STUCK_MS]; when it
     * ended, the saves asked for meanwhile run as one - also when the activity went away meanwhile (the page is still
     * kept, [destroy]) - and only then does a destroyed screen's page close.
     */
    private fun saveStateChanged() {
        if (saving) {
            if (!pendingHeld) {
                pendingHeld = true
                PendingSaves.begin(saveKey)
                main.removeCallbacks(saveTimeout)
                saveTimeoutMs = SAVE_STUCK_MS
                main.postDelayed(saveTimeout, SAVE_STUCK_MS)
            }
            return
        }
        main.removeCallbacks(saveTimeout)
        if (saveQueue.isNotEmpty() && !torn && web != null) {
            val waiting = ArrayList(saveQueue)
            saveQueue.clear()
            log("save: ${waiting.size} asked for while the last one ran - one more save now" + if (destroyed) " (screen closed, page kept)" else "")
            // PendingSaves stays held across the hand-over: the next save holds it again before it is let go
            val dones = waiting.mapNotNull { it.done }
            startSave(waiting.all { it.onlyIfModified }, if (dones.isEmpty()) null else { o -> for (d in dones) d(o) })
            if (saving) return
        }
        if (pendingHeld) {
            pendingHeld = false
            PendingSaves.end(saveKey)
        }
        if (destroyed) {
            finishDestroy()
            return
        }
        if (saveQueue.isNotEmpty()) {                 // no page to save with (the renderer ended): nothing was saved
            val waiting = ArrayList(saveQueue)
            saveQueue.clear()
            for (q in waiting) q.done?.invoke(SaveOutcome.Failed("the editor page ended"))
        }
    }

    /** a save is asked for or runs in the page (the activity keeps it alive; tests read it) */
    val saving: Boolean get() = saveRunning || saveAsked > 0

    /** ON_STOP (plan 2.2): the document is saved when the app leaves the screen, if it changed. */
    fun saveOnStop() = saveInBackground("stop")

    /** The PDF bar's picture: the answer to the editor's NEXT image request, within 10 s (iOS PDFStagedPick). */
    fun stagePick(name: String, bytes: ByteArray) {
        staged = Triple(name, bytes, SystemClock.elapsedRealtime())
    }

    fun clearStagedPick() {
        staged = null
    }

    /** Takes the keyboard down; the editor keeps its caret. */
    fun hideKeyboard() {
        val w = web ?: return
        activity.getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(w.windowToken, 0)
    }

    /** Gives the focus (and the keyboard) back to the editor's own input. */
    fun focusEditor() {
        val w = web ?: return
        w.requestFocus()
        call("var c=window.AscCommon&&AscCommon.g_inputContext;if(c&&c.HtmlArea){c.HtmlArea.focus();return 'ok';}return 'no input';") { _, _ ->
            activity.getSystemService(InputMethodManager::class.java)?.showSoftInput(w, 0)
        }
    }

    /** Types [text] as key presses into the focused editor (the formula key row with no cell open). */
    fun typeText(text: String) {
        val w = web ?: return
        val events = KeyCharacterMap.load(KeyCharacterMap.VIRTUAL_KEYBOARD).getEvents(text.toCharArray()) ?: return
        for (e in events) w.dispatchKeyEvent(e)
    }

    /**
     * F-014 round 4 (HostBridge "inWindow", asked by the bridge right after "loaded"): the page is in a visible window,
     * so its frames are drawn - the bridge then waits for a drawn frame before "ready" (up to 5 s) instead of its 1 s
     * no-frame timer. False while the page is off the window, or the editor area is not in a shown window (the
     * signed-out editor behind the account wall, an Activity in the background).
     */
    override fun inWindow(done: (Boolean) -> Unit) {
        val w = web
        val yes = w != null && !destroyed && offScreen == null && w.isAttachedToWindow && w.isShown &&
            w.windowVisibility == View.VISIBLE
        done(yes)
    }

    // ------------------------------------------------------------------------------------------- clipboard

    /**
     * The editors' Copy / Cut (HostBridge "clip": navigator.clipboard.write / writeText in the app's frames,
     * xr-bridge-android.js). The WebView itself refuses those writes without a user activation (the selection
     * toolbar) and on WebView 105-109 even with one (the ribbon); ClipboardManager needs neither.
     */
    override fun clip(text: String, html: String, done: (String?) -> Unit) {
        if (!ClipboardPlan.anything(text.length, html.length)) {
            done(null)
            return
        }
        val err = writeClipboard(text, html)
        done(err)
    }

    /**
     * Puts one copy on the system clipboard: text + the editors' HTML when it fits ([ClipboardPlan]), else the text
     * alone. Returns null when written, else why not. The log gets sizes only, never the content.
     */
    private fun writeClipboard(text: String, html: String): String? {
        val cm = activity.getSystemService(ClipboardManager::class.java) ?: return "no clipboard service".also { log("clipboard: $it") }
        if (ClipboardPlan.withHtml(text.length, html.length)) {
            try {
                cm.setPrimaryClip(ClipData.newHtmlText(CLIP_LABEL, text, html))
                log("clipboard: ${text.length} characters + ${html.length} of HTML written")
                return null
            } catch (e: RuntimeException) {          // a transaction too large for the binder, a dead service
                log("clipboard: text + HTML refused (${e.javaClass.simpleName}), the text alone")
            }
        }
        if (text.isEmpty()) return "nothing to write but ${html.length} characters of HTML".also { log("clipboard: $it") }
        return try {
            cm.setPrimaryClip(ClipData.newPlainText(CLIP_LABEL, text))
            log("clipboard: ${text.length} characters written" + if (html.isNotEmpty()) " (${html.length} of HTML left out)" else "")
            null
        } catch (e: RuntimeException) {
            "not written: ${text.length} characters (${e.javaClass.simpleName})".also { log("clipboard: $it") }
        }
    }

    /**
     * After Copy / Cut (xr-host.js 'copied'). ok: the engine copied and its clipboard write went through [clip]. Not
     * ok (sdkjs' execCommand path, refused by the WebView): the app writes the engine's own copy of this Copy
     * (plain + html, added by xr-bridge-android.js) or else xr-host.js's selected text.
     */
    private fun copied(json: String) {
        val o = try { JSONObject(json) } catch (e: JSONException) { return }
        if (o.optBoolean("ok")) {
            log("copy: the editor's copy (to the clipboard through the bridge)")
            return
        }
        val text = o.optString("plain").ifEmpty { o.optString("text") }
        val html = o.optString("html")
        if (!ClipboardPlan.anything(text.length, html.length)) {
            log("copy: nothing selected")
            return
        }
        log("copy: the editor did not write the clipboard - the app writes it")
        writeClipboard(text, html)
    }

    /** Paste: the clipboard is read only on the user's own Paste (never on start), then handed to __xrPaste. */
    fun paste() {
        val cm = activity.getSystemService(ClipboardManager::class.java)
        val text = cm?.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(activity)?.toString().orEmpty()
        if (text.isEmpty()) {
            log("paste: empty")
            emit("paste-failed", "empty")
            return
        }
        val arg = JSONArray().put(text).toString()
        call("return window.__xrPaste ? __xrPaste($arg[0]) : 'no editor';") { r, e ->
            val res = (r as? String) ?: e ?: "?"
            log("paste: $res")
            if (res != "internal" && res != "text") emit("paste-failed", res)
        }
    }

    // ------------------------------------------------------------------------------------------- light / dark

    /** The system switched light / dark (configChanges: no reload): tell the editor frame the way the desktop does. */
    fun onConfigurationChanged() {
        syncTheme()
    }

    private fun syncTheme() {
        val w = web ?: return
        if (!ready) return
        val t = theme()
        if (t == loadedTheme || t == themeInFlight) return
        themeInFlight = t
        val js = "(function(){var f=document.querySelector('iframe');var w=f&&f.contentWindow;" +
            "if(!w||!w.on_native_message)return 'no editor frame';" +
            "w.on_native_message('renderervars:changed',JSON.stringify({theme:{system:'$t'}}));return 'ok';})()"
        w.evaluateJavascript(js) { result ->
            val r = result?.trim('"') ?: "?"
            if (themeInFlight == t) themeInFlight = ""
            if (r == "ok") loadedTheme = t
            log("appearance $t: $r")
            if (r == "ok") syncTheme()
        }
    }

    // ------------------------------------------------------------------------------------------- renderer loss

    /**
     * The renderer ended (Android reclaimed its memory, or it crashed): the WebView is dead and the page with it.
     * Reopen the editor in a NEW WebView with the last saved version (the document's file - what /xr-io/open serves)
     * and let the screen say so once it is back. A second loss within 60 s while the app is on screen means the
     * document itself takes the renderer down: stop and offer Share / Back ([tooLarge]) instead of looping. iOS
     * EditorWebView.recoverFromTermination, same rules.
     */
    private fun rendererGone(view: WebView, crashed: Boolean) {
        if (view !== web) {
            destroyWebView(view)
            return
        }
        val now = SystemClock.elapsedRealtime()
        val lostEdits = edited || (pendingRecovery?.edited ?: false)
        main.removeCallbacks(watchdog)
        destroyWebView(view)
        ready = false
        // a save that was running in the dead page can never finish: whoever waits for it hears that it failed (the
        // edits since the last save are gone with the page; the recovery notice says so)
        saveRunning = false
        saveAsked = 0
        saveAsOpen = 0
        endSave(SaveOutcome.Failed("the editor page ended"))
        saveStateChanged()                       // queued requests: failed, nothing saved; a closing screen: closes now
        if (destroyed) return
        if (visible) terminations = terminations.filter { now - it < 60_000 } + now
        if (terminations.size >= 2) {
            pendingRecovery = null
            log("web renderer ended ${terminations.size}x within 60 s (crash=$crashed) - not reopening (too large)")
            tooLarge.value = true
            emit("too-large", "")
            return
        }
        log("web renderer ended (crash=$crashed, app visible=$visible, unsaved edits=$lostEdits) - reopening the last saved version")
        pendingRecovery = RecoveryNotice(lostEdits, pendingRecovery?.at ?: now)
        createWebView()
        load()
    }

    /** Debug builds only (CI): ends the renderer the way Android does when it needs the memory. */
    fun debugKillRenderer(): Boolean {
        if (!BuildConfig.DEBUG) return false
        val w = web ?: return false
        w.loadUrl("chrome://kill")
        return true
    }

    /**
     * The activity is going away (Back, a Recents swipe, Don't keep activities, a language switch). A save that is
     * asked for or running keeps the page (and this engine's IO thread) until it ended - never drop the WebView under
     * a save in flight (the review; F-002, "Don't keep activities": 38 of 38 words lost) - at most [DESTROY_GRACE_MS];
     * the page is out of the window then, its JavaScript and the write go on. Saves asked for behind the running one
     * (Back's own, the ON_STOP save) are KEPT and run as one when it ended: the edit made meanwhile reaches the file.
     * Nothing reaches the destroyed screen any more (its waiters are dropped). [then] runs once the page is closed and
     * the IO thread finished what it still had (main thread): the activity closes the files-layer session there,
     * never under a save that still writes through it. The IO thread is NEVER shut down (F-029): a save the page sent
     * just before can still arrive after this, and it is written (see [io]).
     */
    fun destroy(then: (() -> Unit)? = null) {
        if (destroyed) {
            then?.invoke()
            return
        }
        destroyed = true
        closed = true
        afterDestroy = then
        main.removeCallbacks(watchdog)
        // the screen is gone: nothing reaches its chrome any more (the saves themselves go on)
        stateDiffs = null
        eventSink = null
        pickImage = null
        saveWaiters.clear()
        val kept = saveQueue.map { Queued(it.onlyIfModified, null) }
        saveQueue.clear()
        saveQueue += kept
        if (saving && web != null) {
            log("closing while a save runs: the page stays until it ends" +
                (if (saveQueue.isNotEmpty()) " and the ${saveQueue.size} asked for meanwhile ran" else "") +
                " (at most ${DESTROY_GRACE_MS / 1000} s)")
            main.postDelayed(destroyTimeout, DESTROY_GRACE_MS)
            return
        }
        finishDestroy()
    }

    private var destroyed = false
    private var torn = false

    private fun finishDestroy() {
        if (torn) return
        torn = true
        main.removeCallbacks(destroyTimeout)
        main.removeCallbacks(saveTimeout)
        main.removeCallbacks(watchdog)
        if (pendingHeld) {
            pendingHeld = false
            PendingSaves.end(saveKey)
        }
        saveQueue.clear()                        // only after the grace ran out: nothing more is saved
        EditorWarmup.editorClosed()
        saveWaiters.clear()
        removeScripts()
        web?.let { destroyWebView(it) }
        log("editor closed")
        // [afterDestroy] closes the files-layer session the writes go through: only once the IO thread finished what
        // it still has (a write that outlived the grace period), at most [IO_DRAIN_MS] later
        val then = afterDestroy
        afterDestroy = null
        if (then != null) {
            var ran = false
            val once = Runnable {
                if (!ran) {
                    ran = true
                    then()
                }
            }
            if (background("closing") { main.post(once) }) main.postDelayed(once, IO_DRAIN_MS) else once.run()
        }
    }

    /**
     * Runs [block] on the engine's IO thread (never throws). [io] is never shut down (F-029), so a late save is still
     * written after the editor closed; false only if the executor refuses the work all the same.
     */
    private fun background(what: String, block: () -> Unit): Boolean = try {
        if (io.isShutdown) throw RejectedExecutionException("shut down")
        io.execute(block)
        true
    } catch (e: RejectedExecutionException) {
        log("$what: skipped, the editor has closed")
        false
    }

    companion object {
        const val TAG = "XrEditor"
        /** the label of the app's clips (ClipDescription; other apps and the system clipboard UI may show it) */
        private const val CLIP_LABEL = "Xrero Office"
        const val WATCHDOG_MS = 40_000L
        /** a new page joins the window at the latest this long after it was made, with the document or not (F-014) */
        const val OFFSCREEN_MAX_MS = 30_000L
        /** ... or once its page has said nothing (no log line) for this long without the document */
        const val OFFSCREEN_QUIET_MS = 15_000L
        /** the drawing primer starts after the screen's first frame, or this long after the load at the latest (F-014) */
        const val PRIMER_LATEST_MS = 1_000L
        /** how long a closing editor keeps the page for a save that is still asked for or running */
        const val DESTROY_GRACE_MS = 30_000L
        /** a save with no end (no answer, no 'save-end', no write) is given up after this */
        const val SAVE_STUCK_MS = 60_000L
        /** after the app's write, how long the page's 'save-end' may take before the save counts as ended */
        const val SAVE_END_WAIT_MS = 5_000L
        /** a closed screen's session is closed once the IO thread is idle - at the latest after this */
        const val IO_DRAIN_MS = 15_000L
        /** Debug builds only (CI): every write of the document waits this long first, as on a slow storage. */
        @Volatile
        var debugWriteDelayMs = 0L
        /**
         * Debug builds only (CI): the page's read of the open document (/xr-io/open) waits this long first, as on a
         * slow provider - the editor stays "opening" (no "loaded", no "ready") that long (EngineSpikeTest#q).
         */
        @Volatile
        var debugOpenDelayMs = 0L
        private const val CLOSED = "the editor has closed"
        /** idle seconds after which the IO thread ends (a new write starts it again) */
        private const val IO_IDLE_S = 10L
        private const val MAX_LOG = 20_000

        /** "dark" / "light": the theme the editor page is loaded with (the system's, as the screen draws it) */
        fun themeOf(context: Context) =
            if ((context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES) "dark" else "light"

        /** plan S6 / 9.8: the page's design from the WINDOW width, chosen at load and kept for the page's life */
        fun layoutOf(context: Context) = if (context.resources.configuration.screenWidthDp < 600) "compact" else "regular"

        /** xr-editor.html for a document of [doctype] named [title] (its file type comes from the name) */
        fun pageUrl(doctype: String, title: String, lang: String, theme: String, layout: String): String =
            Uri.parse("${AssetRoutes.ORIGIN}/app/editors/web-apps/apps/api/documents/xr-editor.html").buildUpon()
                .appendQueryParameter("doctype", doctype)
                .appendQueryParameter("title", title)
                .appendQueryParameter("lang", lang)
                .appendQueryParameter("theme", theme)
                .appendQueryParameter("layout", layout)
                .appendQueryParameter("platform", "android")
                .build().toString()

        /** the page may go there: the app's own host, about:, data:, blob:, javascript: (never anywhere else) */
        fun ownNavigation(u: Uri): Boolean {
            val s = u.scheme?.lowercase()
            if (s == "about" || s == "data" || s == "blob" || s == "javascript") return true
            return s == "https" && u.host == AssetRoutes.HOST
        }

        /** The editor WebView's settings and first background (every editor page, warm or not). */
        @SuppressLint("SetJavaScriptEnabled")
        fun configure(w: WebView, theme: String) {
            WebView.setWebContentsDebuggingEnabled(BuildConfig.DEBUG)
            w.settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true             // xr-host.js and the editors keep their settings in localStorage
                allowFileAccess = false              // never file:// (plan 2.2)
                allowContentAccess = false
                textZoom = 100                       // the editors scale their own page; system font size is for the chrome
                mediaPlaybackRequiresUserGesture = true
                javaScriptCanOpenWindowsAutomatically = false
                setSupportMultipleWindows(false)
                setSupportZoom(false)
                builtInZoomControls = false
                displayZoomControls = false
            }
            // the editor's status-bar colour (xr-editor.html), so opening shows no white flash
            w.setBackgroundColor(pageBackground(theme))
        }

        /** the editor page's first background (xr-editor.html's status-bar colour) */
        fun pageBackground(theme: String): Int = if (theme == "dark") 0xFF1C1C1E.toInt() else 0xFFF9F9F9.toInt()

        /** the bridge's config line (window.__xrHostConfig) without the document's route */
        fun hostConfig(lang: String, title: String, theme: String, binary: Boolean): JSONObject = JSONObject()
            .put("lang", lang)
            .put("title", title)
            .put("theme", theme)
            // the native selection toolbar on a long press in Word, as iOS (xr.editMenu, default on): its Copy / Cut
            // write the system clipboard through the app (F-004, ClipboardTest i/j on API 33 and 36)
            .put("editMenu", "1")
            .put("read", "0")
            .put("origin", AssetRoutes.ORIGIN)
            .put("binary", binary)

        /** window.XreroHost for every frame: [cfg] + web-android/xr-bridge-android.js */
        fun bridgeScript(context: Context, cfg: JSONObject): String =
            "window.__xrHostConfig=$cfg;\n" + script(context, "web/xr-bridge-android.js")

        fun hostScript(context: Context): String = script(context, "web/xr-host.js")

        /** the Android keyboard layer (web-android/xr-android-input.js), null when the build has none */
        fun inputScript(context: Context): String? =
            try { script(context, "web/xr-android-input.js") } catch (e: java.io.IOException) { null }

        private val scriptCache = java.util.concurrent.ConcurrentHashMap<String, String>()

        private fun script(context: Context, path: String): String = scriptCache[path]
            ?: context.assets.open(path).use { it.readBytes().toString(Charsets.UTF_8) }.also { scriptCache[path] = it }
    }
}

/**
 * Saves still being written, by document ([EditorEngine.saveKey]), across the editor screens of the process (main
 * thread only). Android re-creates an editor activity (Don't keep activities, a language switch, back from the
 * background) while the old one's save may still run: the new editor opens the file only after that save ended.
 */
internal object PendingSaves {
    private val running = HashMap<String, Int>()
    private val waiting = HashMap<String, MutableList<() -> Unit>>()
    private val main = Handler(Looper.getMainLooper())

    fun begin(key: String) {
        running[key] = (running[key] ?: 0) + 1
    }

    fun end(key: String) {
        val n = (running[key] ?: 1) - 1
        if (n > 0) {
            running[key] = n
            return
        }
        running.remove(key)
        waiting.remove(key)?.forEach { it() }
    }

    fun busy(key: String): Boolean = (running[key] ?: 0) > 0

    /** Runs [then] once no save of [key] runs: at once when none does, at the latest after [timeoutMs]. */
    fun whenIdle(key: String, timeoutMs: Long, then: () -> Unit) {
        if (!busy(key)) {
            then()
            return
        }
        var done = false
        lateinit var timeout: Runnable
        val once: () -> Unit = {
            if (!done) {
                done = true
                main.removeCallbacks(timeout)
                then()
            }
        }
        timeout = Runnable {
            waiting[key]?.remove(once)
            once()
        }
        waiting.getOrPut(key) { ArrayList() } += once
        main.postDelayed(timeout, timeoutMs)
    }
}
