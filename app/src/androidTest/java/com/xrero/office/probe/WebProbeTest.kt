package com.xrero.office.probe

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import android.view.MotionEvent
import android.webkit.ConsoleMessage
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.xrero.office.MainActivity
import org.json.JSONArray
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayInputStream
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * audit/web-probe - READ-ONLY audit of the shared web layer (web/xr-host.js, the editors, x2t) on Android System
 * WebView. Not a product test: it records what this WebView does on the app's own origin
 * (https://appassets.androidplatform.net, the AssetRoutes host) for the questions the audit cannot settle by reading:
 *   - the platform facts xr-host.js / sdkjs branch on (UA, touch, any-pointer, DPR, secure context, navigator.clipboard,
 *     service workers, :has());
 *   - the editors' service-worker registration (iOS: custom scheme, no service workers);
 *   - the clipboard paths sdkjs takes for Copy, called the way the app's native selection toolbar calls them
 *     (evaluateJavascript, no user gesture) and after a real tap on the page (gesture);
 *   - x2t (the app's x2t-worker.js + x2t.js + x2t.wasm) converting the test documents in a dedicated worker, with the
 *     WebAssembly heap size after each conversion;
 *   - x2t.wasm's memory request (initial 284 MB, maximum 2 GB) in this renderer (64-bit vs 32-bit images).
 * Every answer is printed as "XrProbe <key> = <value>" (logcat + instrumentation status). Fails only when the probe
 * itself cannot run.
 */
@RunWith(AndroidJUnit4::class)
class WebProbeTest {

    private val inst = InstrumentationRegistry.getInstrumentation()
    private val testAssets = inst.context.assets
    private val seen: MutableList<String> = Collections.synchronizedList(ArrayList())

    private fun report(k: String, v: Any?) {
        val line = "$k = $v"
        Log.i(TAG, line)
        inst.sendStatus(0, Bundle().apply { putString("stream", "XrProbe $line\n") })
    }

    private fun mime(p: String) = when (p.substringAfterLast('.', "").lowercase()) {
        "html" -> "text/html"; "js" -> "text/javascript"; "wasm" -> "application/wasm"; "json" -> "application/json"
        else -> "application/octet-stream"
    }

    private fun intercept(u: Uri): WebResourceResponse? {
        val s = u.scheme?.lowercase()
        if (s != "http" && s != "https") return null
        seen += "${u.host}${u.path}"
        if (u.host != HOST) return WebResourceResponse("text/plain", null, 403, "Forbidden", HEADERS, ByteArrayInputStream(ByteArray(0)))
        val p = u.path ?: ""
        val asset = when {
            p.startsWith("/probe/docs/") -> "probe-docs/" + p.removePrefix("/probe/docs/")
            p.startsWith("/probe/") -> "probe/" + p.removePrefix("/probe/")
            p.startsWith("/app/x2t/") -> "x2t/" + p.removePrefix("/app/x2t/")
            else -> null
        }
        if (asset != null) {
            try {
                return WebResourceResponse(mime(p), if (mime(p).startsWith("text/")) "utf-8" else null, 200, "OK", HEADERS, testAssets.open(asset))
            } catch (e: Exception) { /* 404 below */ }
        }
        return WebResourceResponse("text/plain", "utf-8", 404, "Not Found", HEADERS, ByteArrayInputStream("not found".toByteArray()))
    }

    @SuppressLint("SetJavaScriptEnabled")
    @Test
    fun probe() {
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        var web: WebView? = null
        val loaded = CountDownLatch(1)
        scenario.onActivity { a ->
            WebView.setWebContentsDebuggingEnabled(true)
            val w = WebView(a)
            w.settings.apply {            // the EditorEngine settings (feat/engine EditorEngine.createWebView)
                javaScriptEnabled = true
                domStorageEnabled = true
                allowFileAccess = false
                allowContentAccess = false
                textZoom = 100
                setSupportZoom(false)
            }
            w.webViewClient = object : WebViewClient() {
                override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest) = intercept(request.url)
                override fun onPageFinished(view: WebView, url: String) { loaded.countDown() }
            }
            w.webChromeClient = object : WebChromeClient() {
                override fun onConsoleMessage(m: ConsoleMessage): Boolean {
                    Log.i(TAG, "console ${m.messageLevel()}: ${m.message()} @ ${m.sourceId()}:${m.lineNumber()}")
                    if (m.messageLevel() == ConsoleMessage.MessageLevel.ERROR || m.messageLevel() == ConsoleMessage.MessageLevel.WARNING) {
                        report("console.${m.messageLevel()}", "${m.message()} @ ${(m.sourceId() ?: "").substringAfterLast('/')}:${m.lineNumber()}")
                    }
                    return true
                }
            }
            a.setContentView(w)
            act = a
            web = w
            w.loadUrl("$ORIGIN/probe/probe.html")
        }
        check(loaded.await(60, TimeUnit.SECONDS)) { "probe page did not load" }
        val w = web!!
        report("android.sdk", android.os.Build.VERSION.SDK_INT)
        report("android.abis", android.os.Build.SUPPORTED_ABIS.joinToString(","))
        report("android.64bitAbis", android.os.Build.SUPPORTED_64_BIT_ABIS.joinToString(",").ifEmpty { "(none)" })
        report("app.process.is64Bit", android.os.Process.is64Bit())   // facts.platform = the renderer's ("Linux i686" = 32-bit)
        report("app.nativeLibraryDir", inst.targetContext.applicationInfo.nativeLibraryDir)
        report("webview.package", WebView.getCurrentWebViewPackage()?.let { "${it.packageName} ${it.versionName}" })
        report("facts", js(w, "return facts();"))

        // ---- service worker: the editors' own registration path
        js(w, "permQuery(); swProbe(); return 'started';")
        report("perm.clipboard-write", poll(w, "perm", 15_000))
        report("serviceWorker.register", poll(w, "sw", 20_000))
        report("serviceWorker.scriptRequestSeenByWebViewClient", seen.any { it.endsWith("document_editor_service_worker.js") })

        // ---- clipboard, no user gesture (= evaluateJavascript from a native button, like __xrEditMenu('copy'))
        report("clip.exec.nogesture", clipTest(w, "nogesture-exec") { js(w, "return execCopy('nogesture');") })
        report("clip.async.nogesture", clipTest(w, "nogesture-async") { js(w, "asyncCopy('nogesture'); return 'started';"); poll(w, "async-nogesture", 10_000) })
        report("clip.item.nogesture", clipTest(w, "nogesture-item") { js(w, "itemCopy('nogesture'); return 'started';"); poll(w, "item-nogesture", 10_000) })

        // ---- clipboard after a real tap on the page (= the editor's own ribbon Copy button)
        report("clip.exec.tap", clipTest(w, "tap-exec") { tap(w, "b-exec"); poll(w, "exec-tap", 10_000) })
        report("clip.async.tap", clipTest(w, "tap-async") { tap(w, "b-async"); poll(w, "async-tap", 10_000) })
        report("clip.item.tap", clipTest(w, "tap-item") { tap(w, "b-item"); poll(w, "item-tap", 10_000) })

        // ---- clipboard the way the native selection toolbar calls it (feat/editor-chrome SelectionToolbar: a
        // non-focusable Popup, so the page keeps its focus): the page focused by an earlier touch on it (the selection),
        // the toolbar's Copy tapped later, the copy run through evaluateJavascript. 1 s after the touch (inside the
        // browser's 5 s user-activation window) and 6 s after it (outside).
        for (delay in longArrayOf(1_000, 6_000)) {
            val s = "f${delay / 1000}s"
            report("clip.exec.focused$s", clipTest(w, "$s-exec") { tap(w, "t"); SystemClock.sleep(delay); js(w, "return execCopy('$s');") })
            report("clip.async.focused$s", clipTest(w, "$s-async") { tap(w, "t"); SystemClock.sleep(delay); js(w, "asyncCopy('$s'); return 'started';"); poll(w, "async-$s", 10_000) })
            report("clip.item.focused$s", clipTest(w, "$s-item") { tap(w, "t"); SystemClock.sleep(delay); js(w, "itemCopy('$s'); return 'started';"); poll(w, "item-$s", 10_000) })
        }

        // ---- x2t in a dedicated worker on this origin (before the memory probe: no address space taken by it)
        val docs = (testAssets.list("probe-docs") ?: emptyArray()).sorted()
        report("x2t.docs", docs.joinToString(","))
        for (d in docs) {
            js(w, "x2tProbe(${JSONArray().put(d)}[0]); return 'started';")
            report("x2t[$d]", poll(w, "x2t-$d", 300_000))
        }
        report("x2t.workerError", js(w, "return get('x2t-worker-error');"))
        report("x2t.requestsSeen", seen.filter { "/app/x2t/" in it }.distinct().joinToString(" "))

        // ---- x2t.wasm's memory section in this renderer
        js(w, "wasmProbe(); return 'started';")
        report("wasm.memory", poll(w, "wasm", 120_000))

        report("requests.notServed", seen.filter { !it.startsWith("$HOST/probe/") && !it.startsWith("$HOST/app/x2t/") }.distinct().joinToString(" "))
        scenario.close()
    }

    /** Sets a sentinel clip, runs the copy, then reports what the JS side said and what the system clipboard holds. */
    private fun clipTest(w: WebView, tag: String, action: () -> String?): String {
        val sentinel = "sentinel-$tag"
        main { a -> cm(a).setPrimaryClip(ClipData.newPlainText("probe", sentinel)) }
        SystemClock.sleep(300)
        val res = try { action() } catch (e: Throwable) { "threw $e" }
        SystemClock.sleep(1500)
        var clip: String? = null
        main { a -> clip = cm(a).primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(a)?.toString() }
        val changed = clip != sentinel
        return "js=$res | systemClipboard=${JSONArray().put(clip ?: "(null)")} | changedBySystem=$changed"
    }

    private fun cm(a: android.app.Activity) = a.getSystemService(ClipboardManager::class.java)

    private var act: android.app.Activity? = null

    private fun main(f: (android.app.Activity) -> Unit) {
        val a = act ?: error("no activity")
        inst.runOnMainSync { f(a) }
    }

    /** A real tap (MotionEvent through the instrumentation) on the centre of the element with that id. */
    private fun tap(w: WebView, id: String): String? {
        val r = org.json.JSONObject(js(w, "return rect('$id');") ?: "{}")
        val loc = IntArray(2)
        inst.runOnMainSync { w.getLocationOnScreen(loc) }
        val dpr = r.optDouble("dpr", 1.0)
        val x = (loc[0] + r.optDouble("x") * dpr).toFloat()
        val y = (loc[1] + r.optDouble("y") * dpr).toFloat()
        val t = SystemClock.uptimeMillis()
        inst.sendPointerSync(MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, x, y, 0))
        inst.sendPointerSync(MotionEvent.obtain(t, t + 80, MotionEvent.ACTION_UP, x, y, 0))
        return "tapped $id at $x,$y"
    }

    /** evaluateJavascript of a function body (no user gesture); returns the string value or null. */
    private fun js(w: WebView, body: String): String? {
        val l = CountDownLatch(1)
        var out: String? = null
        inst.runOnMainSync {
            w.evaluateJavascript("(function(){$body})()") { r ->
                out = try { JSONArray("[${r ?: "null"}]").opt(0)?.toString() } catch (e: Exception) { r }
                l.countDown()
            }
        }
        l.await(60, TimeUnit.SECONDS)
        return if (out == "null") null else out
    }

    private fun poll(w: WebView, key: String, timeoutMs: Long): String? {
        val end = SystemClock.elapsedRealtime() + timeoutMs
        var v: String? = null
        while (SystemClock.elapsedRealtime() < end) {
            v = js(w, "return get(${JSONArray().put(key)}[0]);")
            if (v != null && v != "pending") return v
            SystemClock.sleep(500)
        }
        return "timeout ($v)"
    }

    companion object {
        const val TAG = "XrProbe"
        const val HOST = "appassets.androidplatform.net"
        const val ORIGIN = "https://$HOST"
        private val HEADERS = mapOf("Access-Control-Allow-Origin" to "*", "Cache-Control" to "no-cache")
    }
}
