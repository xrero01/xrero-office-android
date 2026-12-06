package com.xrero.office.perf

import android.app.Activity
import android.os.Trace
import java.lang.ref.WeakReference

/**
 * The app half of the performance trace contract (docs/perf/PERF.md, docs/perf/trace-contract.json). The
 * Macrobenchmark tests in :benchmark read these sections from a Perfetto trace of a RELEASE-like build
 * (benchmarkRelease: R8, not debuggable), so the editor's "ready" is measurable where logcat is silent
 * (EditorEngine logs only in debug builds).
 *
 * The editor calls, main thread only:
 *  - [editorCreated] first thing in EditorActivity.onCreate (after super.onCreate);
 *  - [webView] around the WebView constructor + settings;
 *  - [pageLoad] right before WebView.loadUrl(xr-editor.html ...);
 *  - [editorLoaded] when the bridge reports "loaded" (xr-host.js: the engine has the document - not on screen yet);
 *  - [editorReady] when the bridge reports "ready" (the document is on screen and can be typed in: laid out, drawn,
 *    nothing covering it - web-android/xr-bridge-android.js, finding F-017).
 * and the manifest declares `<meta-data android:name="com.xrero.office.perf.TRACE_CONTRACT" android:value="2" />`
 * inside `<application>` once these calls are in. Without that marker the editor benchmarks skip themselves with a
 * message instead of guessing (no numbers are ever invented).
 *
 * Tracing costs nothing measurable when no trace is recording (android.os.Trace checks one flag).
 */
object PerfTrace {

    /** version of the contract below; the manifest marker carries the same number */
    const val CONTRACT_VERSION = 2
    /** manifest meta-data name: present (value [CONTRACT_VERSION]) when the build emits every section below */
    const val META_CONTRACT = "com.xrero.office.perf.TRACE_CONTRACT"

    /** async: EditorActivity.onCreate -> the first "ready" of that editor (document on screen, editable) */
    const val EDITOR_READY = "XR.editor.ready"
    /** async: WebView.loadUrl(xr-editor.html) -> the next "ready" (page, sdk-all.js, x2t conversion, layout, paint) */
    const val EDITOR_LOAD = "XR.editor.load"
    /** async: WebView.loadUrl(xr-editor.html) -> the next "loaded" (the engine has the document; contract v2) */
    const val EDITOR_LOADED = "XR.editor.loaded"
    /** sync: WebView construction + settings (the first one in a process loads Chromium) */
    const val EDITOR_WEBVIEW = "XR.editor.webview"

    private var editor: WeakReference<Activity>? = null
    private var nextCookie = 1
    private var readyCookie = 0
    private var readyOpen = false
    private var loadCookie = 0
    private var loadOpen = false
    private var loadedCookie = 0
    private var loadedOpen = false

    /** EditorActivity.onCreate, after super.onCreate: starts [EDITOR_READY] for this editor screen. */
    fun editorCreated(activity: Activity) {
        if (readyOpen) Trace.endAsyncSection(EDITOR_READY, readyCookie) // the previous editor never became ready
        editor = WeakReference(activity)
        readyCookie = nextCookie++
        readyOpen = true
        Trace.beginAsyncSection(EDITOR_READY, readyCookie)
    }

    /** Wraps the WebView construction: `val w = PerfTrace.webView { WebView(activity) }`. */
    inline fun <T> webView(create: () -> T): T {
        Trace.beginSection(EDITOR_WEBVIEW)
        try {
            return create()
        } finally {
            Trace.endSection()
        }
    }

    /** Right before WebView.loadUrl of the editor page (first open, a watchdog reload or a renderer recovery). */
    fun pageLoad() {
        if (loadOpen) Trace.endAsyncSection(EDITOR_LOAD, loadCookie) // a reload replaces a load that never finished
        if (loadedOpen) Trace.endAsyncSection(EDITOR_LOADED, loadedCookie)
        loadCookie = nextCookie++
        loadOpen = true
        Trace.beginAsyncSection(EDITOR_LOAD, loadCookie)
        loadedCookie = nextCookie++
        loadedOpen = true
        Trace.beginAsyncSection(EDITOR_LOADED, loadedCookie)
    }

    /** The bridge said "loaded" (the engine has the document; it is laid out and drawn before "ready"). */
    fun editorLoaded() {
        if (loadedOpen) {
            Trace.endAsyncSection(EDITOR_LOADED, loadedCookie)
            loadedOpen = false
        }
    }

    /**
     * The bridge said "ready" (on screen): ends [EDITOR_LOAD], and for the first ready of this editor screen ends [EDITOR_READY] and
     * reports the activity fully drawn (Android's own time-to-full-display; the benchmark waits for that system log
     * line, the one "ready" signal a release build shows outside the app).
     */
    fun editorReady() {
        editorLoaded()                                               // a bridge without "loaded": both end here
        if (loadOpen) {
            Trace.endAsyncSection(EDITOR_LOAD, loadCookie)
            loadOpen = false
        }
        if (readyOpen) {
            Trace.endAsyncSection(EDITOR_READY, readyCookie)
            readyOpen = false
            editor?.get()?.reportFullyDrawn()
            editor = null
        }
    }
}
