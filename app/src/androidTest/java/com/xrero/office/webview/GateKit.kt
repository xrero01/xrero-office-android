package com.xrero.office.webview

import android.app.Instrumentation
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.CopyOnWriteArrayList
import org.json.JSONObject

/** Helpers of the WebView gate's instrumented tests: shell, screenshots, evidence file, store-link interception. */
object GateKit {
    private const val TAG = "XrWebViewGateTest"
    val inst: Instrumentation get() = InstrumentationRegistry.getInstrumentation()
    val app: Context get() = inst.targetContext
    val sdk: Int get() = Build.VERSION.SDK_INT

    /**
     * pulled by scripts/webview/run-gate-tests.sh (run-as + tar): the app's internal files - /sdcard/Android/data is
     * not readable by adb on every image (API 30)
     */
    val out: File get() = File(app.filesDir, "webview-gate").apply { mkdirs() }

    fun shell(cmd: String): String {
        val pfd = inst.uiAutomation.executeShellCommand(cmd)
        return ParcelFileDescriptor.AutoCloseInputStream(pfd).use { it.readBytes().toString(Charsets.UTF_8) }.trim()
    }

    fun screenshot(name: String) {
        SystemClock.sleep(400)                 // the frame after the last change
        try {
            val bmp: Bitmap = inst.uiAutomation.takeScreenshot() ?: return
            FileOutputStream(File(out, "api$sdk-$name.png")).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        } catch (e: Exception) {
            Log.w(TAG, "screenshot $name failed", e)
        }
    }

    private val evidenceFile: File get() = File(out, "results-api$sdk.json")

    // the two instrumentation runs (disable, device) are separate processes: start from what the first one wrote
    private val evidence: JSONObject by lazy {
        runCatching { JSONObject(evidenceFile.readText()) }.getOrElse { JSONObject() }
    }

    /** one fact for docs/webview: results-api<sdk>.json, rewritten after every call */
    @Synchronized
    fun record(test: String, key: String, value: Any?) {
        val o = evidence.optJSONObject(test) ?: JSONObject().also { evidence.put(test, it) }
        o.put(key, value ?: JSONObject.NULL)
        Log.i(TAG, "$test.$key = $value")
        evidenceFile.writeText(evidence.toString(1))
    }

    /** the system's WebView provider as the update service reports it (dumpsys works on API 29 to 36) */
    fun updateService(): String =
        shell("dumpsys webviewupdate").lines().map { it.trim() }
            .filter { it.startsWith("Current WebView package") || it.contains("is NOT installed") }
            .joinToString("; ").ifEmpty { "dumpsys webviewupdate: no current package line" }

    fun waitFor(what: String, ms: Long, cond: () -> Boolean) {
        val end = SystemClock.uptimeMillis() + ms
        while (SystemClock.uptimeMillis() < end) {
            if (cond()) return
            SystemClock.sleep(100)
        }
        throw AssertionError("timed out after $ms ms waiting for $what")
    }

    /** a scripted WebView state, decided by the real rules */
    fun status(version: String?, pkg: String? = WebViewGate.PLAY_WEBVIEW): WebViewGate.Status =
        WebViewGate.evaluate(pkg, version, true) { true }
}

/** Takes every "open this web / store link" the screen starts (nothing leaves the app during the test). */
class StoreMonitor : Instrumentation.ActivityMonitor() {
    val seen = CopyOnWriteArrayList<Intent>()

    override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult? {
        val scheme = intent.data?.scheme
        if (intent.action == Intent.ACTION_VIEW && (scheme == "market" || scheme == "https")) {
            seen += intent
            return Instrumentation.ActivityResult(0, null)
        }
        return null
    }
}
