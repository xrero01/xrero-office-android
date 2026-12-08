package com.xrero.office.editor

import android.annotation.SuppressLint
import android.app.ActivityManager
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.MutableContextWrapper
import android.content.res.Configuration
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import android.view.View
import android.webkit.ConsoleMessage
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.lifecycle.Lifecycle
import androidx.webkit.ScriptHandler
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.xrero.office.BuildConfig
import com.xrero.office.bridge.AssetRoutes
import com.xrero.office.bridge.HostBridge
import com.xrero.office.bridge.WebViewSupport
import com.xrero.office.perf.PerfTrace
import com.xrero.office.webview.WebViewGate
import org.json.JSONObject

/**
 * Finding F-014 (fix/perf, round 2): a pre-warmed Word editor. A cold open spends ~3.5 s (CI emulator; ~5 s on the
 * 2 GB profile) before sdkjs even asks for the document: the WebView renderer starts, web-apps and its 226 files come
 * through the asset route, the 29 MB sdk-all.js is fetched, parsed and run, the x2t worker compiles its 39 MB
 * WebAssembly (run 47643695452: "editor frame start -> asks for the document" 2.7-4.3 s, top page 0.7-1.1 s before it).
 * None of that depends on the document. So while Home (or the account wall) is on screen, the editor page is loaded
 * here - in a WebView that is not on screen yet, Word only, the language, theme and layout an editor opened from Home
 * would have - up to the point where sdkjs asks for its document (web-android/xr-bridge-android.js, warm mode). The
 * next Word document opened in an editor screen with the same settings takes that page over ([take], EditorEngine):
 * the screen gets the WebView, the bridge's host becomes that editor, and the page gets the document's name and route.
 * Everything after that is the normal open (x2t conversion, sdkjs's open, layout, paint).
 *
 * Memory: a warm page holds a renderer with web-apps + sdkjs (~150-250 MB). It is started only when the device can
 * spare that ([blocked]): never on a low-RAM device (ActivityManager.isLowRamDevice - the Android Go / 2 GB class that
 * asks apps to save memory), nor when the system is low on memory, has less than [MIN_FREE_BYTES] free above its
 * low-memory threshold, or is in battery saver; and only when the WebView passes the editor's own gate ([WebViewGate]:
 * a too-old, turned-off or just-changed WebView is never loaded here - one that changed a moment ago is loaded only
 * after it settled, as for the editor, since loading it right then gets the process killed on API 36). It goes as soon as the app leaves the screen or Android asks for memory
 * (onTrimMemory), when Home goes away, when an editor opens a document it cannot take, and never runs while an editor
 * is open (one editor page at a time, as before). Nothing of a document is in it before it is taken.
 *
 * Main thread only.
 */
object EditorWarmup {
    const val TAG = "XrWarm"

    /** Home must have been on screen this long before the page starts (its own first frames come first) */
    const val START_DELAY_MS = 1_200L
    /** free memory needed above the system's low-memory threshold to keep a warm page */
    const val MIN_FREE_BYTES = 600L * 1024 * 1024

    /** what an editor screen must match to take the page (the page's language, theme and layout are fixed at load) */
    data class Key(val lang: String, val theme: String, val layout: String, val binary: Boolean)

    /** a warm page: its WebView (not on screen), the scripts and the bridge it was loaded with */
    class Warm internal constructor(
        val web: WebView,
        val context: MutableContextWrapper,
        val host: WarmHost,
        val scripts: List<ScriptHandler>,
        val key: Key,
        val startedAt: Long,
    )

    private val main = Handler(Looper.getMainLooper())
    private var warm: Warm? = null
    private var scheduled: Runnable? = null
    private var editors = 0
    private var trimRegistered: Context? = null

    /**
     * for tests: "none"; "loading" (the page is loading); "frame" (the editor frame has started and asked the app for
     * its document); "booted" (web-apps and sdkjs have booted: sdkjs waits for its document)
     */
    fun state(): String = warm?.let { if (it.host.booted) "booted" else if (it.host.asked) "frame" else "loading" } ?: "none"

    /** for tests and the log: the key of the page waiting now, or null */
    fun key(): Key? = warm?.key

    /**
     * for tests: the editor engines that exist now. A closed editor counts until its page is gone, and that page stays
     * while its last save still runs (at most EditorEngine's 30 s): no warm page starts before (see [start]).
     */
    fun openEditors(): Int = editors

    // ------------------------------------------------------------------------------------------- Home's side

    /** Home is on screen (MainActivity.onResume): a warm page starts [START_DELAY_MS] later, when allowed. */
    fun schedule(activity: ComponentActivity) {
        unschedule()
        if (warm != null) return
        val r = object : Runnable {
            var tries = 0
            override fun run() {
                if (scheduled !== this) return
                if (!activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return
                if (editors > 0) {                       // an editor that is closing: its page goes first
                    if (++tries <= 5) main.postDelayed(this, START_DELAY_MS)
                    return
                }
                scheduled = null
                start(activity, langOf(activity))
            }
        }
        scheduled = r
        main.postDelayed(r, START_DELAY_MS)
    }

    /** Home left the screen before the page started (MainActivity.onPause) */
    fun unschedule() {
        scheduled?.let { main.removeCallbacks(it) }
        scheduled = null
    }

    /** Home is going away (MainActivity.onDestroy): a page it started and no editor took goes with it */
    fun hostGone(activity: ComponentActivity) {
        unschedule()
        val w = warm ?: return
        if (w.context.baseContext === activity) release("Home closed")
    }

    /**
     * null when a warm page may start on this device now, else why not. The WebView is asked through
     * [WebViewGate.checker] - the editor's own gate (EditorActivity, WebViewGate.holdEditor), which tests may script:
     * the warm page follows exactly what the editor screen would do (hence VisibleForTests is suppressed here).
     */
    @SuppressLint("VisibleForTests")
    fun blocked(context: Context): String? {
        val am = context.getSystemService(ActivityManager::class.java) ?: return "no activity manager"
        if (am.isLowRamDevice) return "low-RAM device"
        val mi = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
        if (mi.lowMemory) return "the system is low on memory"
        val free = mi.availMem - mi.threshold
        if (free < MIN_FREE_BYTES) return "${free / MB} MB free above the low-memory threshold (< ${MIN_FREE_BYTES / MB})"
        if (context.getSystemService(PowerManager::class.java)?.isPowerSaveMode == true) return "battery saver"
        return warmWebViewBlocked(WebViewGate.checker(context)) { WebViewSupport.check(context) }
    }

    /**
     * Loads a warm Word editor page for [lang] with the theme and layout of [activity]'s window. False when one is
     * there already, an editor is open, or [blocked] says no. Public for the tests (Home calls [schedule]).
     */
    @SuppressLint("SetJavaScriptEnabled")
    fun start(activity: ComponentActivity, lang: String): Boolean {
        if (warm != null || editors > 0) {
            // said in the log (run 47715397950: the test's "did not start" had no reason - an editor closed just before
            // was still saving, its page still there)
            log("not started: " + if (warm != null) "a warm page is there already" else "$editors editor page(s) still there")
            return false
        }
        blocked(activity)?.let {
            log("not started: $it")
            return false
        }
        val app = activity.applicationContext
        val theme = EditorEngine.themeOf(activity)
        val key = Key(lang, theme, EditorEngine.layoutOf(activity), WebViewSupport.check(activity).arrayBuffer)
        val t0 = SystemClock.elapsedRealtime()
        val ctx = MutableContextWrapper(activity)
        WebView.setWebContentsDebuggingEnabled(BuildConfig.DEBUG)   // as EditorEngine.createWebView
        val w = PerfTrace.webView { WebView(ctx) }
        EditorEngine.configure(w, theme)
        // the renderer as important as the app while it is on screen (Home); the editor screen sets its own policy
        w.setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false)
        // not attached to a window: given the size of Home's window, so the page lays out as on screen (xr-editor.html
        // chooses zoom and panels from it; the editor screen's size comes with the first layout there)
        val root = activity.window?.decorView
        val width = root?.width?.takeIf { it > 0 } ?: activity.resources.displayMetrics.widthPixels
        val height = root?.height?.takeIf { it > 0 } ?: activity.resources.displayMetrics.heightPixels
        w.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
        w.layout(0, 0, width, height)
        val host = WarmHost()
        val routes = AssetRoutes(app.assets) { _, _ -> null }   // no document before an editor takes the page
        w.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
                routes.intercept(request.url)

            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
                !EditorEngine.ownNavigation(request.url)

            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                if (warm?.web === view) release("renderer ended (crash=${detail.didCrash()})") else view.destroy()
                return true
            }
        }
        w.webChromeClient = object : WebChromeClient() {
            override fun onConsoleMessage(m: ConsoleMessage): Boolean {
                if (m.messageLevel() == ConsoleMessage.MessageLevel.ERROR) {
                    host.log("console: " + (m.message() ?: "").take(400) + " @ " + (m.sourceId() ?: "").substringAfterLast('/') + ":" + m.lineNumber())
                }
                return true
            }
        }
        if (!HostBridge(host).install(w)) {
            w.destroy()
            return false
        }
        val cfg = EditorEngine.hostConfig(lang, "", theme, key.binary).put("warm", true)
        val rules = setOf(AssetRoutes.ORIGIN)
        val scripts = ArrayList<ScriptHandler>()
        scripts += WebViewCompat.addDocumentStartJavaScript(w, EditorEngine.bridgeScript(app, cfg), rules)
        scripts += WebViewCompat.addDocumentStartJavaScript(w, EditorEngine.hostScript(app), rules)
        EditorEngine.inputScript(app)?.let { scripts += WebViewCompat.addDocumentStartJavaScript(w, it, rules) }
        warm = Warm(w, ctx, host, scripts, key, t0)
        registerTrim(app)
        log("started: word lang=$lang theme=$theme layout=${key.layout} ${width}x$height bridge=${if (key.binary) "arraybuffer" else "base64"}")
        w.loadUrl(EditorEngine.pageUrl(OfficeKind.WORD.doctype, WARM_TITLE, lang, theme, key.layout))
        return true
    }

    // ------------------------------------------------------------------------------------------- the editor's side

    /** an editor engine exists (EditorEngine's constructor) */
    fun editorOpened() {
        editors++
        unschedule()
    }

    /** an editor engine is gone (EditorEngine.finishDestroy) */
    fun editorClosed() {
        if (editors > 0) editors--
    }

    /**
     * The warm page for an editor of [activity] opening [document] with [lang] / [binary]: handed over (and no longer
     * here) when it is a Word document and the page was made for the same language, theme, layout and transport; else
     * null - and a page that does not match goes, so two editor pages never hold the renderer's memory at once.
     */
    fun take(activity: ComponentActivity, document: EditorDocument, lang: String, binary: Boolean): Warm? {
        val w = warm ?: return null
        val key = Key(lang, EditorEngine.themeOf(activity), EditorEngine.layoutOf(activity), binary)
        if (document.kind != OfficeKind.WORD || key != w.key) {
            release(if (document.kind != OfficeKind.WORD) "the editor opens a ${document.kind.doctype} document" else "made for ${w.key}, the editor wants $key")
            return null
        }
        warm = null
        unregisterTrim()
        w.context.baseContext = activity
        log("taken by an editor after ${SystemClock.elapsedRealtime() - w.startedAt} ms (${w.host.stage()})")
        return w
    }

    /** Drops the warm page (its renderer memory goes with it). */
    fun release(why: String) {
        val w = warm ?: return
        warm = null
        unregisterTrim()
        log("released: $why (after ${SystemClock.elapsedRealtime() - w.startedAt} ms, ${w.host.stage()})")
        if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) w.scripts.forEach { it.remove() }
        w.web.destroy()
    }

    private val trim = object : ComponentCallbacks2 {
        override fun onTrimMemory(level: Int) {
            // the app left the screen (UI_HIDDEN and the background levels), or the system runs low while it is up
            if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) release("onTrimMemory($level)")
        }

        override fun onConfigurationChanged(newConfig: Configuration) {}

        @Deprecated("Deprecated in Java")
        override fun onLowMemory() = release("onLowMemory")
    }

    private fun registerTrim(app: Context) {
        if (trimRegistered != null) return
        app.registerComponentCallbacks(trim)
        trimRegistered = app
    }

    private fun unregisterTrim() {
        trimRegistered?.unregisterComponentCallbacks(trim)
        trimRegistered = null
    }

    /** the editor language Home opens documents in (AppEditorLauncher: the app language) */
    fun langOf(context: Context) = if (context.resources.configuration.locales[0].language == "ar") "ar" else "en"

    private fun log(m: String) {
        if (BuildConfig.DEBUG) Log.i(TAG, m)
        lastLog = m
    }

    /** the last line of this object (tests) */
    @Volatile
    var lastLog = ""
        private set

    /** the title of the warm page until an editor takes it (xr-editor.html: the document's file type from it) */
    const val WARM_TITLE = "Document.docx"
    private const val MB = 1024 * 1024

    /**
     * The bridge's host of a warm page: until an editor takes the page, its log lines and editor events are kept (and
     * handed to that editor, in order), its 'warm' question waits; then everything goes to the editor ([adopt]).
     *
     * It stays the page's ONLY host for the page's whole life (EditorEngine.adopt installs no bridge of its own: a
     * listener added later reaches only pages loaded after it), so EVERY command of [HostBridge.Host] except 'warm'
     * must be passed on to that editor. B1: 'snapshot' was not - the interface's default refused it, and no document
     * opened from Home had its crash-recovery snapshot (stress run 47776422829: killed 1 s after Home, 0 of 40 words
     * back). WarmHostForwardingTest walks every command of the interface, so a new one cannot be dropped again.
     */
    class WarmHost : HostBridge.Host {
        private var target: HostBridge.Host? = null
        private val held = ArrayList<Pair<String, String>>()   // ("log" | ui command, text)
        private var question: ((JSONObject?) -> Unit)? = null
        private var answer: JSONObject? = null

        /** the editor frame started and asked for its document (the bridge's 'warm' came) */
        var asked = false
            private set

        /** web-apps and sdkjs have booted: sdkjs waits for its document (the bridge's log line [BOOTED]) */
        var booted = false
            private set

        /** for the log: how far the page had come */
        fun stage() = if (booted) "booted: sdkjs waits for its document" else "still booting"

        fun adopt(editor: HostBridge.Host, document: JSONObject) {
            target = editor
            for ((c, p) in held) if (c == "\u0000log") editor.log(p) else editor.ui(c, p)
            held.clear()
            val q = question
            question = null
            if (q != null) q(document) else answer = document
        }

        /**
         * The editor that took the page closed and destroyed the page (EditorEngine.finishDestroy): this host lets go
         * of it, so nothing reachable from the dead page's bridge listener keeps that editor's engine (and activity).
         */
        fun detach() {
            target = null
            question = null
            answer = null
            held.clear()
        }

        override fun warm(done: (JSONObject?) -> Unit) {
            asked = true
            val a = answer
            if (a != null) {
                answer = null
                done(a)
            } else {
                question = done
            }
        }

        override fun save(name: String, bytes: ByteArray, done: (String?) -> Unit) =
            target?.save(name, bytes, done) ?: done("no document yet")

        override fun export(name: String, bytes: ByteArray, done: (String?) -> Unit) =
            target?.export(name, bytes, done) ?: done("no document yet")

        override fun media(name: String, bytes: ByteArray) {
            target?.media(name, bytes)
        }

        // F-002: the page's snapshot of the unsaved edits, kept on disk by the editor that took the page (B1)
        override fun snapshot(name: String, bytes: ByteArray, done: (String?) -> Unit) =
            target?.snapshot(name, bytes, done) ?: done("no document yet")

        override fun pick(filter: String, done: (JSONObject?) -> Unit) = target?.pick(filter, done) ?: done(null)

        // F-014: a warm page is off the window until an editor takes it over; then that editor answers
        override fun inWindow(done: (Boolean) -> Unit) = target?.inWindow(done) ?: done(false)

        // Copy / Cut of the page (fix/clipboard): the editor that took the page over writes the system clipboard
        override fun clip(text: String, html: String, done: (String?) -> Unit) =
            target?.clip(text, html, done) ?: done("no document yet")

        override fun ui(c: String, p: String) {
            target?.ui(c, p) ?: run { if (held.size < MAX_HELD) held += c to p }
        }

        override fun log(m: String) {
            if (m.startsWith(BOOTED)) booted = true
            target?.log(m) ?: run { if (held.size < MAX_HELD) held += "\u0000log" to (if (m.startsWith("warm: ")) m else "warm: $m") }
        }

        private companion object {
            const val MAX_HELD = 500
            /** web-android/xr-bridge-android.js WARM_WAITS: sdkjs asked for its document before the app handed it over */
            const val BOOTED = "warm: sdkjs waits for its document"
        }
    }
}

/**
 * The WebView half of [EditorWarmup.blocked]: the editor's gate first ([WebViewGate.checker], which asks for the
 * WebView's features - i.e. loads it - only when it is new enough, turned on and not just changed), then the engine's
 * own look ([WebViewSupport.usable]), asked only after the gate passed. Null when a warm page may load the WebView.
 * Top level (not in [EditorWarmup], whose main-thread Handler needs Android) so the JVM tests can call it.
 */
internal fun warmWebViewBlocked(gate: WebViewGate.Status, support: () -> WebViewSupport): String? {
    if (!gate.canOpenEditor) return "WebView gate: ${gate.verdict} - ${gate.reason}"
    if (!support().usable) return "this WebView cannot run the editor"
    return null
}
