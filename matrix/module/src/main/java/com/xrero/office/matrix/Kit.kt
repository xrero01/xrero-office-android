package com.xrero.office.matrix

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.Activity
import android.app.Instrumentation
import android.app.UiAutomation
import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import android.webkit.WebView
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Configurator
import androidx.test.uiautomator.UiDevice
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream

const val APP = "com.xrero.office"
const val TAG = "XrMatrix"

const val PASS = "PASS"
const val FAIL = "FAIL"
const val BLOCKED = "BLOCKED"
const val INFO = "INFO"

/** a step that failed while ANOTHER app's "isn't responding" dialog covered the screen (Recorder.step): not a pass */
const val INFRA = "INFRA"

/** steps whose FAIL is the app's own crash / ANR verdict: never turned into INFRA */
val OWN_VERDICT = setOf("crash-anr")

/**
 * The accessibility trees of single windows, read directly. UiAutomator's By-queries walk EVERY window, and the editor's
 * WebView exposes the whole editor page (thousands of nodes) - in probe run 47572277315 one keyboard scan took minutes.
 * Gboard is read from the input-method window only; the app's native screens skip WebView subtrees.
 */
object Tree {
    fun ua(): UiAutomation {
        val ua = Kit.inst.uiAutomation
        try {
            val info = ua.serviceInfo
            if (info != null && (info.flags and AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS) == 0) {
                info.flags = info.flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
                ua.serviceInfo = info
            }
        } catch (e: Exception) {
        }
        return ua
    }

    fun windows(): List<AccessibilityWindowInfo> = try {
        ua().windows ?: emptyList()
    } catch (e: Exception) {
        emptyList()
    }

    /** the keyboard's window (TYPE_INPUT_METHOD) root, or null when no keyboard is shown */
    fun imeRoot(): AccessibilityNodeInfo? = windows().firstOrNull { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }?.let {
        try {
            it.root
        } catch (e: Exception) {
            null
        }
    }

    /** roots of the windows of [pkg] (application windows and dialogs) */
    fun roots(pkg: String): List<AccessibilityNodeInfo> = windows().mapNotNull {
        try {
            it.root
        } catch (e: Exception) {
            null
        }
    }.filter { it.packageName?.toString() == pkg }

    /** the nodes under [root] (pre-order), not descending into WebViews when [skipWeb] */
    fun nodes(root: AccessibilityNodeInfo?, skipWeb: Boolean = true, max: Int = 3000): List<AccessibilityNodeInfo> {
        val out = ArrayList<AccessibilityNodeInfo>()
        if (root == null) return out
        val stack = ArrayDeque<AccessibilityNodeInfo>()
        stack.addLast(root)
        while (stack.isNotEmpty() && out.size < max) {
            val n = stack.removeLast()
            out += n
            if (skipWeb && n.className?.toString() == "android.webkit.WebView") continue
            try {
                for (i in n.childCount - 1 downTo 0) n.getChild(i)?.let { stack.addLast(it) }
            } catch (e: Exception) {
            }
        }
        return out
    }

    fun bounds(n: AccessibilityNodeInfo): Rect = Rect().also { n.getBoundsInScreen(it) }

    fun label(n: AccessibilityNodeInfo): String {
        val d = n.contentDescription?.toString() ?: ""
        return (if (d.isNotBlank()) d else n.text?.toString() ?: "").trim()
    }
}

/** Shared helpers. Everything runs in the app's process (instrumentation targetPackage = com.xrero.office). */
object Kit {
    val inst: Instrumentation get() = InstrumentationRegistry.getInstrumentation()
    val app: Context get() = inst.targetContext
    val device: UiDevice get() = UiDevice.getInstance(inst)
    private val args: Bundle get() = InstrumentationRegistry.getArguments()

    /**
     * Called first by every suite: UiAutomator waits for the screen to be "idle" before each query and action, and a
     * page with a blinking caret is never idle (10 s per call by default). Every wait in this harness is explicit.
     */
    fun start() {
        Configurator.getInstance().setWaitForIdleTimeout(300)
        Tree.ua()
    }

    /** a finger's double tap (two taps 120 ms apart), injected as touch-screen events */
    fun doubleTap(x: Int, y: Int) {
        val ua = inst.uiAutomation
        fun touch(down: Long, action: Int) {
            val e = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x.toFloat(), y.toFloat(), 0)
            e.source = InputDevice.SOURCE_TOUCHSCREEN
            ua.injectInputEvent(e, true)
            e.recycle()
        }
        repeat(2) {
            val down = SystemClock.uptimeMillis()
            touch(down, MotionEvent.ACTION_DOWN)
            sleep(40)
            touch(down, MotionEvent.ACTION_UP)
            if (it == 0) sleep(80)
        }
    }

    /** the EditorInfo the keyboard was given (inputType / imeOptions lines of `dumpsys input_method`) */
    fun editorInfo(): String = shell("dumpsys input_method").lines()
        .map { it.trim() }
        .filter { it.contains("inputType=") || it.contains("imeOptions=") || it.startsWith("mInputShown") }
        .distinct().take(6).joinToString(" | ")

    fun arg(name: String, def: String): String = args.getString(name)?.takeIf { it.isNotBlank() } ?: def

    /** a shell command as the shell user (no shell parsing: arguments are split on spaces) */
    fun shell(cmd: String): String = try {
        device.executeShellCommand(cmd)
    } catch (e: Exception) {
        "shell error: $e"
    }

    fun sleep(ms: Long) = SystemClock.sleep(ms)

    fun <T> onMain(block: () -> T): T {
        var r: Any? = null
        var err: Throwable? = null
        inst.runOnMainSync {
            try {
                r = block()
            } catch (t: Throwable) {
                err = t
            }
        }
        err?.let { throw it }
        @Suppress("UNCHECKED_CAST")
        return r as T
    }

    fun resumed(): Activity? = try {
        onMain { ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED).firstOrNull() }
    } catch (e: Throwable) {
        null
    }

    fun resumedName(): String = resumed()?.javaClass?.name ?: "none"

    fun waitUntil(timeoutMs: Long, every: Long = 250, cond: () -> Boolean): Boolean {
        val end = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < end) {
            if (safe(cond)) return true
            clearForeignAnr()
            sleep(every)
        }
        return safe(cond)
    }

    private var lastAnrCheck = 0L

    /**
     * The system's "Process com.google.android.inputmethod.latin (pid N) has died" lines since the suite cleared the
     * log. Run 47621133124: Play services updated itself on two fresh images while Word was being typed, and the
     * system killed Gboard with the other Play services clients: the keyboard vanished mid-word (environment).
     */
    fun gboardDeaths(): List<String> = shell("logcat -d -s ActivityManager:I").lines()
        .filter { it.contains("com.google.android.inputmethod.latin") && it.contains("has died") }

    /**
     * At most once a second while a wait has not been met: another app's "isn't responding" dialog pressed away. Run
     * 47602505034: "Pixel Launcher isn't responding" came back four times in the first sub-cell of both foldables and
     * sat over the account wall and the editor, so Gboard never came up for the taps (keyboard-up FAIL, not the app).
     */
    fun clearForeignAnr() {
        val now = SystemClock.elapsedRealtime()
        if (now - lastAnrCheck < 1000) return
        lastAnrCheck = now
        dismissForeignAnr()
    }

    private fun safe(cond: () -> Boolean): Boolean = try {
        cond()
    } catch (e: Throwable) {
        false
    }

    fun waitRes(tag: String, timeoutMs: Long): Boolean = waitUntil(timeoutMs, 300) { device.hasObject(By.res(tag)) }

    /** every text and content description shown by the app (its native windows; a WebView's page is not read) */
    fun appTexts(): List<String> = try {
        Tree.roots(APP).flatMap { Tree.nodes(it) }.flatMap {
            listOfNotNull(it.text?.toString(), it.contentDescription?.toString())
        }.filter { it.isNotBlank() }
    } catch (e: Exception) {
        emptyList()
    }

    fun hasArabic(s: String): Boolean = s.any { it in '؀'..'ۿ' || it in 'ﭐ'..'﻿' }

    /** the layout direction of the activity on screen (View.LAYOUT_DIRECTION_*), -1 when none */
    fun layoutDirection(): Int = try {
        val a = resumed() ?: return -1
        onMain { a.window.decorView.layoutDirection }
    } catch (e: Throwable) {
        -1
    }

    /** a system "isn't responding" / "keeps stopping" dialog on screen, else null */
    fun systemDialog(): String? {
        val words = listOf(
            "isn't responding", "keeps stopping", "has stopped", "not responding",
            "لا يستجيب", "يتوقف", "توقف",
        )
        return try {
            Tree.roots("android").flatMap { Tree.nodes(it) }.mapNotNull { it.text?.toString() }
                .firstOrNull { t -> words.any { t.contains(it) } }
        } catch (e: Exception) {
            null
        }
    }

    /** "isn't responding" dialogs of OTHER apps the harness closed, for the record ("<dialog> (<button>)") */
    val foreignAnrs = ArrayList<String>()

    /** when the harness last closed another app's "isn't responding" dialog (elapsedRealtime; 0 = never) */
    @Volatile
    var lastForeignAnrAt = 0L

    /** [t] (a systemDialog() text) is an "isn't responding" dialog of ANOTHER app - never this app's own */
    fun isForeignAnr(t: String?): Boolean {
        if (t == null) return false
        if (!(t.contains("responding") || t.contains("لا يستجيب"))) return false
        return !(t.contains("Xrero", ignoreCase = true) || t.contains("إكسريرو"))
    }

    /**
     * A system "<app> isn't responding" dialog for ANOTHER app (seen: "Pixel Launcher isn't responding" on fresh API 34
     * and 35 images) sits over the app and hides its screen from the test: close it and say so. "Close app" ends the
     * hung process (Android starts the launcher again by itself); "Wait" (only when there is no Close button) keeps it,
     * and then the dialog comes back: on api34-tablet (run of main 47fad63) Wait was pressed 60 times in one cell while
     * the dialog kept covering Gboard. The app's own ANR / crash dialog is never touched (crashes() FAILs the cell on
     * it); the steps that failed while another app's dialog was up are recorded INFRA (Recorder.step).
     */
    fun dismissForeignAnr(): String? {
        val t = systemDialog() ?: return null
        if (!isForeignAnr(t)) return null
        return try {
            val nodes = Tree.roots("android").flatMap { Tree.nodes(it) }
            fun button(vararg labels: String): AccessibilityNodeInfo? = nodes.firstOrNull { n ->
                val l = (n.text ?: "").toString().trim()
                n.isVisibleToUser && labels.any { l.equals(it, ignoreCase = true) }
            }
            // never "Close app" on the system's own processes (that restarts the device's UI / the whole system)
            val system = t.contains("System UI") || t.contains("Process system") || t.contains("واجهة مستخدم النظام")
            val close = if (system) null else button("Close app", "إغلاق التطبيق")
            val pick = close ?: button("Wait", "انتظار") ?: return null
            val how = if (close != null) "Close app" else "Wait"
            val r = Tree.bounds(pick)
            device.click(r.centerX(), r.centerY())
            sleep(1000)
            foreignAnrs += "$t ($how)"
            lastForeignAnrAt = SystemClock.elapsedRealtime()
            Log.i(TAG, "pressed $how on a system dialog of another app: $t")
            t
        } catch (e: Exception) {
            null
        }
    }

    fun findWebView(v: View?): WebView? {
        if (v == null) return null
        if (v is WebView) return v
        if (v is android.view.ViewGroup) {
            for (i in 0 until v.childCount) findWebView(v.getChildAt(i))?.let { return it }
        }
        return null
    }

    /** the system configuration as the app sees it now */
    fun config(): JSONObject {
        val c: Configuration = Resources.getSystem().configuration
        return JSONObject()
            .put("locales", c.locales.toLanguageTags())
            .put("night", (c.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES)
            .put("fontScale", c.fontScale.toDouble())
            .put("layoutRtl", c.layoutDirection == View.LAYOUT_DIRECTION_RTL)
            .put("screenWidthDp", c.screenWidthDp)
            .put("screenHeightDp", c.screenHeightDp)
            .put("smallestWidthDp", c.smallestScreenWidthDp)
            .put("systemLocalesSetting", shell("settings get system system_locales").trim())
            .put("fontScaleSetting", shell("settings get system font_scale").trim())
            .put("uimode", shell("cmd uimode night").trim())
    }

    fun webViewVersion(): String = try {
        val p = WebView.getCurrentWebViewPackage()
        if (p == null) "none" else "${p.packageName} ${p.versionName}"
    } catch (e: Throwable) {
        "unknown ($e)"
    }

    fun packageVersion(pkg: String): String =
        Regex("versionName=(\\S+)").find(shell("dumpsys package $pkg"))?.groupValues?.get(1) ?: "not installed"
}

/**
 * One result file per suite of a cell: matrix-out/<cell>/<suite>.json (pulled by matrix/run-device.sh) with every step
 * (editor, step, status, detail, screenshot) and the facts of the device. Written after every change, so a crash
 * leaves everything up to the crash on disk.
 */
class Recorder(val cell: String, val suite: String) {
    val dir: File = File(Kit.app.getExternalFilesDir(null), "matrix-out/$cell").apply { mkdirs() }
    private val file = File(dir, "$suite.json")
    private val root = JSONObject()
    private val steps = JSONArray()
    private val info = JSONObject()
    private val retired = JSONArray()
    private var shots = 0
    private val t0 = SystemClock.elapsedRealtime()

    init {
        root.put("cell", cell).put("suite", suite).put("info", info).put("steps", steps).put("retired", retired)
        save()
    }

    fun info(key: String, value: Any?) {
        info.put(key, value ?: JSONObject.NULL)
        save()
    }

    /** a screenshot of the whole screen (keyboard and system bars included): <suite>-NN-<name>.jpg */
    fun shot(name: String): String? {
        shots++
        // Locale.ROOT: in an Arabic phone language String.format writes Arabic-Indic digits on API 31 (setup-٠٣-...)
        val f = File(dir, String.format(java.util.Locale.ROOT, "%s-%02d-%s.jpg", suite, shots, name.replace(Regex("[^A-Za-z0-9_.-]"), "_")))
        return try {
            val bmp = Kit.inst.uiAutomation.takeScreenshot() ?: return null
            val longest = maxOf(bmp.width, bmp.height)
            val out = if (longest > 1600) {
                val s = 1600f / longest
                Bitmap.createScaledBitmap(bmp, (bmp.width * s).toInt(), (bmp.height * s).toInt(), true)
            } else {
                bmp
            }
            FileOutputStream(f).use { out.compress(Bitmap.CompressFormat.JPEG, 88, it) }
            f.name
        } catch (e: Throwable) {
            Log.w(TAG, "screenshot $name failed", e)
            null
        }
    }

    /** start of the current step's window: the previous step's record (or this recorder's start) */
    private var windowStart = SystemClock.elapsedRealtime()

    /**
     * Records a step. A FAIL while ANOTHER app's "isn't responding" dialog was on screen - up now, or closed by the
     * harness since the previous step (Kit.dismissForeignAnr) - is recorded INFRA: the dialog covered the app or
     * Gboard, so the FAIL says nothing about the app (api34-tablet, run of main 47fad63: "Pixel Launcher isn't
     * responding" over Gboard failed type / caret / keyboard-field). The original FAIL text is kept in the detail.
     * Never for [OWN_VERDICT] steps: the app's own crash / ANR always FAILs.
     */
    fun step(editor: String, name: String, status: String, detail: String, screenshot: Boolean = true): Boolean {
        val dialog = Kit.systemDialog()
        val foreign = Kit.isForeignAnr(dialog) || Kit.lastForeignAnrAt >= windowStart
        val infra = status == FAIL && foreign && name !in OWN_VERDICT
        val st = if (infra) INFRA else status
        val text = if (infra) {
            "another app's 'isn't responding' system dialog was on screen during this step (" +
                (dialog ?: Kit.foreignAnrs.lastOrNull() ?: "?") + "); the step's own verdict was FAIL: " + detail
        } else {
            detail
        }
        val shot = if (screenshot) shot("$editor-$name") else null
        val s = JSONObject()
            .put("editor", editor)
            .put("step", name)
            .put("status", st)
            .put("detail", text.take(4000))
            .put("shot", shot ?: JSONObject.NULL)
            .put("ms", SystemClock.elapsedRealtime() - t0)
        if (dialog != null) s.put("systemDialog", dialog)
        steps.put(s)
        Log.i(TAG, "[$cell/$suite] $editor/$name: $st - ${text.take(300)}")
        save()
        windowStart = SystemClock.elapsedRealtime()
        return st == PASS
    }

    /** the steps of [editor] recorded with [status] so far */
    fun count(editor: String, status: String): Int {
        var n = 0
        for (i in 0 until steps.length()) {
            val s = steps.getJSONObject(i)
            if (s.optString("editor") == editor && s.optString("status") == status) n++
        }
        return n
    }

    /** a step of [editor] that FAILED or was INFRA (another app's dialog) so far */
    fun hasProblems(editor: String): Boolean = count(editor, FAIL) + count(editor, INFRA) > 0

    /**
     * Every FAIL of [editor] becomes INFRA with [why]: another app's "isn't responding" dialog came up during this
     * editor's second attempt too, so its failures (also the later ones it caused, e.g. a saved text without the word
     * the covered keyboard could not type) say nothing about the app. Never for [OWN_VERDICT] steps.
     */
    fun infra(editor: String, why: String) {
        for (i in 0 until steps.length()) {
            val s = steps.getJSONObject(i)
            if (s.optString("editor") == editor && s.optString("status") == FAIL && s.optString("step") !in OWN_VERDICT) {
                s.put("status", INFRA).put("detail", ("$why; the step's own verdict was FAIL: " + s.optString("detail")).take(4000))
            }
        }
        Log.i(TAG, "[$cell/$suite] $editor: FAIL steps recorded INFRA - ${why.take(200)}")
        save()
    }

    /**
     * The steps of [editor] recorded so far are set aside, kept in the result file under "retired" with [why]: an
     * environment failure (the system killed Gboard mid-typing) made them say nothing about the app, and the editor
     * runs once more. The summary lists retired attempts; they never decide a verdict. [step]: only the steps of that
     * name (the setup's keyboard-field when another app's dialog covered it and Gboard is read once more).
     */
    fun retire(editor: String, why: String, step: String? = null) {
        val keep = ArrayList<JSONObject>()
        val gone = JSONArray()
        for (i in 0 until steps.length()) {
            val s = steps.getJSONObject(i)
            if (s.optString("editor") == editor && (step == null || s.optString("step") == step)) gone.put(s) else keep.add(s)
        }
        while (steps.length() > 0) steps.remove(steps.length() - 1)
        keep.forEach { steps.put(it) }
        retired.put(JSONObject().put("editor", editor).put("why", why.take(1000)).put("steps", gone))
        Log.i(TAG, "[$cell/$suite] $editor: ${gone.length()} steps retired - ${why.take(200)}")
        save()
    }

    fun failures(): Int {
        var n = 0
        for (i in 0 until steps.length()) if (steps.getJSONObject(i).optString("status") == FAIL) n++
        return n
    }

    fun done() {
        root.put("finished", true).put("totalMs", SystemClock.elapsedRealtime() - t0)
        save()
    }

    @Synchronized
    private fun save() {
        try {
            file.writeText(root.toString(1))
        } catch (e: Exception) {
            Log.w(TAG, "result file", e)
        }
    }

    /** a text file next to the results (keyboard dumps, logs) */
    fun attach(name: String, text: String) {
        try {
            // only file-system-safe names: upload-artifact refuses ? : * < > | " (run 47590027980 lost api36-tablet's
            // whole artifact to a 'setup-gboard-?.txt' written while Gboard's layout was unknown)
            File(dir, "$suite-$name".replace(Regex("[^A-Za-z0-9._-]"), "_")).writeText(text)
        } catch (e: Exception) {
            Log.w(TAG, "attach $name", e)
        }
    }

    companion object {
        fun env(rec: Recorder) {
            rec.info("sdk", Build.VERSION.SDK_INT)
            rec.info("release", Build.VERSION.RELEASE)
            rec.info("model", Build.MODEL)
            rec.info("device", Build.DEVICE)
            rec.info("webview", Kit.webViewVersion())
            rec.info("gboard", Kit.packageVersion(Gboard.PKG))
            rec.info("app", Kit.packageVersion(APP))
            rec.info("wmSize", Kit.shell("wm size").trim())
            rec.info("wmDensity", Kit.shell("wm density").trim())
            rec.info("config", Kit.config())
            rec.info("ime", Kit.shell("settings get secure default_input_method").trim())
        }
    }
}
