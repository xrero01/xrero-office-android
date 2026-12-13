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

// PASS / FAIL / BLOCKED / INFO / INFRA and the verdict rules for system dialogs: Verdicts.kt (plain Kotlin, JVM-tested)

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

    /**
     * "isn't responding" dialogs of the ACTIVE KEYBOARD or the WEBVIEW PROVIDER the harness pressed Wait on, for the
     * record: never INFRA (Verdicts NEAR - the app's input connection or page can be what hangs them)
     */
    val nearAnrs = ArrayList<String>()

    /**
     * TEST ONLY (-e anr): until this time (elapsedRealtime) dismissForeignAnr leaves every dialog up - the scripted
     * "Matrix ANR probe" dialog must cover the keyboard steps the way the launcher's did (CellFlow.scriptedAnr)
     */
    @Volatile
    var holdDismissUntil = 0L

    /** every system dialog the harness closed, with when (elapsedRealtime): the verdict rules read it (Verdicts) */
    val closedDialogs: MutableList<Closed> = java.util.Collections.synchronizedList(ArrayList<Closed>())

    /**
     * The labels of the active keyboard (settings default_input_method) and of the WebView provider on this device, as
     * their "isn't responding" dialogs name them (Verdicts NEAR; Verdicts.DEFAULT_NEAR covers Gboard and Android System
     * WebView when a label cannot be read). Read once per instrumentation.
     */
    val nearLabels: List<String> by lazy {
        val pm = app.packageManager
        fun label(pkg: String): String? = try {
            pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
        } catch (e: Throwable) {
            null
        }
        val out = ArrayList<String>()
        val ime = shell("settings get secure default_input_method").trim().substringBefore('/')
        if (ime.isNotEmpty() && ime != "null") label(ime)?.let { out += it }
        label(Gboard.PKG)?.let { out += it }
        try {
            WebView.getCurrentWebViewPackage()?.applicationInfo?.loadLabel(pm)?.toString()?.let { out += it }
        } catch (e: Throwable) {
        }
        val labels = out.map { it.trim() }.filter { it.length >= 3 && !it.contains("Xrero", ignoreCase = true) }.distinct()
        Log.i(TAG, "keyboard / WebView labels (their ANR dialogs are never INFRA): $labels + ${Verdicts.DEFAULT_NEAR}")
        labels
    }

    /** [t] (a systemDialog() text) as Verdicts sees it on this device */
    fun dialogKind(t: String?): Dialog = Verdicts.classify(t, nearLabels)

    /** [t] (a systemDialog() text) is an "isn't responding" dialog of ANOTHER app - never this app's own, the keyboard's or the WebView's */
    fun isForeignAnr(t: String?): Boolean = dialogKind(t) == Dialog.FOREIGN

    /**
     * A system "<app> isn't responding" dialog for ANOTHER app (seen: "Pixel Launcher isn't responding" on fresh API 34
     * and 35 images) sits over the app and hides its screen from the test: close it and say so (returns its text).
     * "Close app" ends the hung process (Android starts the launcher again by itself); "Wait" (only when there is no
     * Close button) keeps it, and then the dialog comes back: on api34-tablet (run of main 47fad63) Wait was pressed 60
     * times in one cell while the dialog kept covering Gboard. The steps that failed while another app's dialog was up
     * are recorded INFRA (Recorder.step / Verdicts).
     * The ACTIVE KEYBOARD's or the WEBVIEW's own dialog gets "Wait" so the run goes on, is listed in [nearAnrs] and
     * returns null: the steps under it stay FAIL (the app's input connection can be what hangs the keyboard). The app's
     * own ANR / crash dialog is never touched (crashes() FAILs the cell on it).
     */
    fun dismissForeignAnr(): String? {
        if (SystemClock.elapsedRealtime() < holdDismissUntil) return null  // a scripted dialog is kept up (CellFlow.scriptedAnr)
        val t = systemDialog() ?: return null
        val kind = dialogKind(t)
        if (kind != Dialog.FOREIGN && kind != Dialog.NEAR) return null
        return try {
            val nodes = Tree.roots("android").flatMap { Tree.nodes(it) }
            fun button(vararg labels: String): AccessibilityNodeInfo? = nodes.firstOrNull { n ->
                val l = (n.text ?: "").toString().trim()
                n.isVisibleToUser && labels.any { l.equals(it, ignoreCase = true) }
            }
            // never "Close app" on the system's own processes (that restarts the device's UI / the whole system), nor
            // on the keyboard / WebView (their hang is evidence)
            val system = t.contains("System UI") || t.contains("Process system") || t.contains("واجهة مستخدم النظام")
            val close = if (system || kind == Dialog.NEAR) null else button("Close app", "إغلاق التطبيق")
            val pick = close ?: button("Wait", "انتظار") ?: return null
            val how = if (close != null) "Close app" else "Wait"
            val r = Tree.bounds(pick)
            device.click(r.centerX(), r.centerY())
            sleep(1000)
            closedDialogs += Closed(SystemClock.elapsedRealtime(), t, how)
            if (kind == Dialog.NEAR) {
                nearAnrs += "$t ($how)"
                Log.w(TAG, "pressed $how on the keyboard's / WebView's own 'isn't responding' dialog (kept FAIL): $t")
                null
            } else {
                foreignAnrs += "$t ($how)"
                Log.i(TAG, "pressed $how on a system dialog of another app: $t")
                t
            }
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

    /** the verdict rules (Verdicts.kt, plain Kotlin, tested on the JVM) on this device's clock and system dialogs */
    private val book = Verdicts(
        clock = { SystemClock.elapsedRealtime() },
        dialogNow = { Kit.systemDialog() },
        closed = { synchronized(Kit.closedDialogs) { Kit.closedDialogs.toList() } },
        near = { Kit.nearLabels },
    )

    /** the JSON rows of [book]'s steps, same order */
    private val rows = ArrayList<JSONObject>()

    /** the clock the steps are recorded on (elapsedRealtime) */
    fun now(): Long = SystemClock.elapsedRealtime()

    /**
     * Records a step (Verdicts.record: a FAIL while ANOTHER app's "isn't responding" dialog was on screen - up now, or
     * closed by the harness since the previous step - is recorded INFRA, the original FAIL text kept in the detail;
     * api34-tablet, run of main 47fad63: "Pixel Launcher isn't responding" over Gboard failed type / caret /
     * keyboard-field). Never for [OWN_VERDICT] steps: the app's own crash / ANR always FAILs.
     */
    fun step(editor: String, name: String, status: String, detail: String, screenshot: Boolean = true): Boolean {
        val f = book.record(editor, name, status, detail)
        val shot = if (screenshot) shot("$editor-$name") else null
        val s = JSONObject()
            .put("editor", editor)
            .put("step", name)
            .put("status", f.status)
            .put("detail", f.detail.take(4000))
            .put("shot", shot ?: JSONObject.NULL)
            .put("ms", f.at - t0)
        if (f.dialog != null) s.put("systemDialog", f.dialog)
        rows += s
        steps.put(s)
        Log.i(TAG, "[$cell/$suite] $editor/$name: ${f.status} - ${f.detail.take(300)}")
        save()
        return f.status == PASS
    }

    /** the steps of [editor] recorded with [status] so far */
    fun count(editor: String, status: String): Int = book.count(editor, status)

    /** a step of [editor] that FAILED or was INFRA (another app's dialog) so far */
    fun hasProblems(editor: String): Boolean = count(editor, FAIL) + count(editor, INFRA) > 0

    /**
     * FAIL steps of [editor] become INFRA with [why] (Verdicts.infra): another app's "isn't responding" dialog came up
     * during this editor's second attempt too, so the failures it caused (also later ones, e.g. a saved text without
     * the word the covered keyboard could not type) say nothing about the app. [since]: the attempt's start. Never for
     * [OWN_VERDICT] steps.
     */
    fun infra(editor: String, why: String, since: Long) {
        val changed = book.infra(editor, why, since)
        for (i in changed) rows[i].put("status", book.steps[i].status).put("detail", book.steps[i].detail.take(4000))
        Log.i(TAG, "[$cell/$suite] $editor: ${changed.size} FAIL step(s) recorded INFRA - ${why.take(200)}")
        save()
    }

    /**
     * The steps of [editor] recorded so far are set aside, kept in the result file under "retired" with [why]: an
     * environment failure (the system killed Gboard mid-typing) made them say nothing about the app, and the editor
     * runs once more. The summary lists retired attempts; they never decide a verdict. [step]: only the steps of that
     * name (the setup's keyboard-field when another app's dialog covered it and Gboard is read once more).
     */
    fun retire(editor: String, why: String, step: String? = null) {
        val goneIdx = book.retire(editor, step)
        val gone = JSONArray()
        for (i in goneIdx) gone.put(rows[i])
        for (i in goneIdx.reversed()) rows.removeAt(i)
        while (steps.length() > 0) steps.remove(steps.length() - 1)
        rows.forEach { steps.put(it) }
        retired.put(JSONObject().put("editor", editor).put("why", why.take(1000)).put("steps", gone))
        Log.i(TAG, "[$cell/$suite] $editor: ${gone.length()} steps retired - ${why.take(200)}")
        save()
    }

    fun failures(): Int = book.count(null, FAIL)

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
