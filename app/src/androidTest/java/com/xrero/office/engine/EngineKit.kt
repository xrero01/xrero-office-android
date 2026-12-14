package com.xrero.office.engine

import android.app.UiAutomation
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.hardware.display.DisplayManager
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.util.Log
import android.view.Display
import android.view.MotionEvent
import android.view.Surface
import android.view.accessibility.AccessibilityNodeInfo
import androidx.core.content.ContextCompat
import androidx.test.platform.app.InstrumentationRegistry
import com.xrero.office.editor.Blanks
import com.xrero.office.MainActivity
import com.xrero.office.editor.EditorActivity
import com.xrero.office.editor.EditorEngine
import com.xrero.office.editor.EditorWarmup
import com.xrero.office.editor.OfficeKind
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Shared helpers of the engine spike tests (M1). Everything they keep goes to [out], pulled by the CI script. */
object Kit {
    const val TAG = "XrEngineTest"
    val inst get() = InstrumentationRegistry.getInstrumentation()
    val app: Context get() = inst.targetContext

    /** /sdcard/Android/data/<app package>/files/engine-out (adb pull, scripts/engine/run-engine-tests.sh) */
    val out: File get() = File(app.getExternalFilesDir(null), "engine-out").apply { mkdirs() }

    fun shell(cmd: String): String = shellBytes(cmd).toString(Charsets.UTF_8)

    fun shellBytes(cmd: String): ByteArray {
        val pfd = inst.uiAutomation.executeShellCommand(cmd)
        return ParcelFileDescriptor.AutoCloseInputStream(pfd).use { it.readBytes() }
    }

    /** a test document pushed by the CI script (tests/ of the repo -> /data/local/tmp/xr-fixtures), into Documents */
    fun fixture(name: String): File {
        val bytes = shellBytes("cat /data/local/tmp/xr-fixtures/$name")
        check(bytes.size > 100) { "fixture $name missing on the device (${bytes.size} bytes)" }
        return File(Blanks.documents(app), name).apply { writeBytes(bytes) }
    }

    /** a file of the app's own assets (e.g. a gallery template) copied into Documents */
    fun fromAssets(path: String, name: String): File {
        val bytes = app.assets.open(path).use { it.readBytes() }
        return File(Blanks.documents(app), name).apply { writeBytes(bytes) }
    }

    fun blank(kind: OfficeKind, lang: String, name: String): File {
        File(Blanks.documents(app), "$name.${kind.extension}").delete()
        return Blanks.create(app, kind, lang, name)
    }

    /**
     * Opens [file] in an EditorActivity, started by the instrumentation itself (it runs as the app, so the
     * non-exported activity starts directly; ActivityScenario would start it from the test package). The editor is
     * behind the account wall: the debug-only local test session (XR_TEST_SESSION, no xrero.com account) is on.
     */
    fun open(file: File, lang: String = "en", forceBase64: Boolean = false): Doc {
        val i = EditorActivity.intent(app, file, lang).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            .putExtra("XR_TEST_SESSION", true)
        if (forceBase64) i.putExtra(EditorActivity.EXTRA_FORCE_BASE64, true)
        val a = inst.startActivitySync(i) as EditorActivity
        return Doc(a, file)
    }

    /**
     * F-014 round 2: Home (MainActivity, test session) with a pre-warmed Word editor page for [lang] behind it, booted
     * until sdkjs waits for its document (EditorWarmup) - the next [open] of a Word document in [lang] takes it over.
     * Close the returned Home with [closeHome] (the page goes with it if no editor took it).
     */
    fun warmHome(lang: String): MainActivity {
        val i = Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putExtra("XR_TEST_SESSION", true)
        val home = inst.startActivitySync(i) as MainActivity
        try {
            // no warm page starts while an editor page is there (EditorWarmup.start), and a closed editor keeps its page
            // until its last save ended (at most 30 s): the editor of the test before may still be saving (run
            // 47715397950, EngineSpikeTest#n right after #m - its page went 1.9 s after #m's editor was destroyed)
            waitFor("the editor pages before this Home are gone", 45_000, 200) {
                var n = 0
                inst.runOnMainSync { n = EditorWarmup.openEditors() }
                n == 0
            }
            var started = false
            inst.runOnMainSync {
                EditorWarmup.unschedule()                        // Home's own (app-language) page: this test picks the language
                EditorWarmup.release("test: a page for $lang")
                started = EditorWarmup.start(home, lang)
            }
            if (!started) throw AssertionError("the pre-warmed page did not start: ${EditorWarmup.lastLog}")
            waitFor("the pre-warmed page booted (sdkjs waits for its document)", 180_000, 250) {
                var st = ""
                inst.runOnMainSync { st = EditorWarmup.state() }
                st == "booted"
            }
            return home
        } catch (t: Throwable) {
            // Home goes with the failure: left open, the next warmHome's start reaches it as a new intent - no new
            // activity, and startActivitySync waits its 45 s for one, hiding this failure behind its own (47715397950)
            closeHome(home)
            throw t
        }
    }

    fun closeHome(home: MainActivity) {
        inst.runOnMainSync {
            EditorWarmup.release("test over")
            home.finish()
        }
        try {
            waitFor("Home closed", 30_000, 200) { home.isDestroyed }
        } catch (e: AssertionError) {
            Log.w(TAG, "Home not destroyed in 30 s", e)
        }
        inst.runOnMainSync { EditorWarmup.release("test over") }
    }

    /**
     * Turns the display to [rotation] (Surface.ROTATION_0 = the device's natural orientation, ROTATION_90 = the other
     * one) and keeps it there: UiAutomation.setRotation freezes it through the window manager. Writing the settings
     * value (settings put system user_rotation) did not bring the API 36 images back: after EngineSpikeTest#g the
     * window manager kept user rotation 1 and the next tests on the phone ran in landscape (run 47626111711).
     *
     * TURN BACK WHILE THE EDITOR IS STILL ON TOP. On the API 36 phone the home screen asks for "nosensor": when it comes
     * to the top the window manager keeps the user rotation of that moment aside, shows rotation 0, and puts the kept
     * value back as soon as an activity with no orientation request (the editor) is on top again. A rotation turned
     * back only after the editor closed (home on top) is therefore undone at the next test's launch: #g did that, and
     * every later test on the phone opened in landscape ("Display id=0 rotation changed to 1 from 0, lastOrientation=-1
     * ... userRotation=1" right after each START of EditorActivity, build runs 47641842638 on main, 47650319965,
     * 47654093883; at each test's end "rotation changed to 0 ... lastOrientation=5 ... userRotation=1"). #j's tap then
     * hit the editor's toolbar and its typing went to the start of the document. A rotation asked for here with the
     * home screen on top does not reach the next activity either: EngineSpikeTest's focusEditor checks the orientation.
     */
    fun rotate(rotation: Int) {
        val freeze = when (rotation) {
            Surface.ROTATION_0 -> UiAutomation.ROTATION_FREEZE_0
            Surface.ROTATION_90 -> UiAutomation.ROTATION_FREEZE_90
            Surface.ROTATION_180 -> UiAutomation.ROTATION_FREEZE_180
            else -> UiAutomation.ROTATION_FREEZE_270
        }
        inst.uiAutomation.setRotation(freeze)
        waitFor("display rotation $rotation", 20_000, 200) { displayRotation() == rotation }
    }

    /** the default display's rotation now (Surface.ROTATION_*) */
    fun displayRotation(): Int =
        app.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY).rotation

    fun waitFor(what: String, timeoutMs: Long, every: Long = 250, cond: () -> Boolean) {
        val end = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < end) {
            if (cond()) return
            Thread.sleep(every)
        }
        throw AssertionError("timed out after $timeoutMs ms waiting for $what")
    }

    fun screenshot(name: String) {
        try {
            val bmp: Bitmap = inst.uiAutomation.takeScreenshot() ?: return
            FileOutputStream(File(out, "$name.png")).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        } catch (e: Exception) {
            Log.w(TAG, "screenshot $name failed", e)
        }
    }

    /**
     * visible text anywhere on screen (accessibility tree), e.g. the title of a screen that replaced the editor.
     * Walks the tree: Compose's node provider does not answer findAccessibilityNodeInfosByText (seen on CI).
     */
    fun onScreen(text: String): Boolean = screenTexts().any { it.contains(text) }

    /** every text and content description of the active window's accessibility tree */
    fun screenTexts(): List<String> {
        val out = ArrayList<String>()
        fun walk(n: AccessibilityNodeInfo?, depth: Int) {
            if (n == null || depth > 80) return
            n.text?.toString()?.takeIf { it.isNotBlank() }?.let { out += it }
            n.contentDescription?.toString()?.takeIf { it.isNotBlank() }?.let { out += it }
            for (i in 0 until n.childCount) walk(n.getChild(i), depth + 1)
        }
        walk(inst.uiAutomation.rootInActiveWindow, 0)
        return out
    }

    /**
     * PSS in KB of the app process and of the WebView renderer(s) (sandboxed_process), from `dumpsys meminfo`'s
     * "Total PSS by process" section.
     */
    fun memory(): JSONObject {
        val txt = shell("dumpsys meminfo")
        val section = txt.substringAfter("Total PSS by process:", "").substringBefore("\n\n")
        var app = 0L
        var renderer = 0L
        val re = Regex("""([\d,]+)K: (\S+) \(pid""")
        for (m in re.findAll(section)) {
            val kb = m.groupValues[1].replace(",", "").toLongOrNull() ?: continue
            val proc = m.groupValues[2]
            if (proc == this.app.packageName) app += kb
            if (proc.contains("sandboxed_process")) renderer += kb
        }
        return JSONObject().put("appPssKb", app).put("rendererPssKb", renderer).put("totalPssKb", app + renderer)
    }
}

/** The test results of this process, written to engine-out/engine-results-<name>.json after every change. */
object Results {
    var name = "spike"
    private val root = JSONObject()

    @Synchronized
    fun put(path: String, value: Any?) {
        val parts = path.split('.')
        var o = root
        for (p in parts.dropLast(1)) {
            val next = o.optJSONObject(p) ?: JSONObject().also { o.put(p, it) }
            o = next
        }
        o.put(parts.last(), value ?: JSONObject.NULL)
        File(Kit.out, "engine-results-$name.json").writeText(root.toString(1))
    }
}

/** One open editor (an EditorActivity started by the instrumentation). */
class Doc(val activity: EditorActivity, val file: File) : AutoCloseable {

    /** runs [block] on the main thread with the activity and returns its value */
    fun <T> main(block: (EditorActivity) -> T): T {
        var r: Any? = null
        var err: Throwable? = null
        Kit.inst.runOnMainSync {
            try {
                r = block(activity)
            } catch (e: Throwable) {
                err = e
            }
        }
        err?.let { throw it }
        @Suppress("UNCHECKED_CAST")
        return r as T
    }

    fun engine(): EditorEngine = main { it.engine ?: throw AssertionError("no engine (the activity did not open the document)") }

    fun log(): List<String> = main { it.engine?.logSnapshot() ?: emptyList() }

    /** waits for "ready"; returns the open time the engine measured (loadUrl -> ready) */
    fun waitReady(timeoutMs: Long = 240_000): Long {
        try {
            Kit.waitFor("editor ready (${file.name})", timeoutMs, 300) { main { it.engine?.ready == true } }
        } catch (e: AssertionError) {
            keepLog()
            throw AssertionError(e.message + "\n" + log().takeLast(30).joinToString("\n"))
        }
        return main { it.engine!!.openMs }
    }

    /** runs a JavaScript function body in the editor frame (EditorEngine.call); fails on a JS / bridge error */
    fun js(body: String, timeoutMs: Long = 60_000): Any? {
        val latch = CountDownLatch(1)
        var value: Any? = null
        var error: String? = null
        main { a -> a.engine!!.call(body) { v, e -> value = v; error = e; latch.countDown() } }
        if (!latch.await(timeoutMs, TimeUnit.MILLISECONDS)) throw AssertionError("js timed out: ${body.take(100)}")
        if (error != null) throw AssertionError("js failed: $error (${body.take(160)})")
        return value
    }

    fun jsJson(body: String): JSONObject = JSONObject(js(body)?.toString() ?: "{}")

    /** the editor's own save (engine -> x2t -> bridge -> file, read back); returns ms until the file was written */
    fun save(timeoutMs: Long = 240_000): Long {
        val before = log().size
        val latch = CountDownLatch(1)
        val t0 = SystemClock.elapsedRealtime()
        main { a -> a.engine!!.requestSave(false) { latch.countDown() } }
        if (!latch.await(timeoutMs, TimeUnit.MILLISECONDS)) {
            keepLog()
            throw AssertionError("save did not finish in $timeoutMs ms\n" + log().takeLast(20).joinToString("\n"))
        }
        val ms = SystemClock.elapsedRealtime() - t0
        val lines = log().drop(before)
        if (lines.none { it.startsWith("saved to the document:") }) {
            keepLog()
            throw AssertionError("save failed:\n" + lines.joinToString("\n"))
        }
        return ms
    }

    /** waits for a log line matching [re] after line [from]; returns it */
    fun waitLog(re: Regex, from: Int, timeoutMs: Long): String {
        var hit: String? = null
        try {
            Kit.waitFor("log line /${re.pattern}/", timeoutMs, 300) {
                hit = log().drop(from).firstOrNull { re.containsMatchIn(it) }
                hit != null
            }
        } catch (e: AssertionError) {
            keepLog()
            throw AssertionError(e.message + "\n" + log().takeLast(25).joinToString("\n"))
        }
        return hit!!
    }

    /** the editor log beside the saved files (the CI checks it for 'missing AscDesktopEditor.*', as on iOS) */
    fun keepLog(tag: String = file.name) {
        File(Kit.out, "xr-log-$tag.txt").writeText(log().joinToString("\n") + "\n")
    }

    /** a copy of the document file as it is on disk now (the saved bytes) */
    fun keepFile(name: String = file.name): File = File(Kit.out, name).also { file.copyTo(it, overwrite = true) }

    /** taps the editor page at a fraction of the WebView's size (a real touch through the input system) */
    fun tap(fx: Float, fy: Float) {
        val (x, y) = main { a ->
            val w = a.engine!!.web ?: throw AssertionError("no WebView")
            val loc = IntArray(2)
            w.getLocationOnScreen(loc)
            Pair(loc[0] + w.width * fx, loc[1] + w.height * fy)
        }
        val t = SystemClock.uptimeMillis()
        Kit.inst.sendPointerSync(MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, x, y, 0))
        Kit.inst.sendPointerSync(MotionEvent.obtain(t, t + 80, MotionEvent.ACTION_UP, x, y, 0))
    }

    override fun close() {
        try {
            keepLog()
        } catch (e: Exception) {
            Log.w(Kit.TAG, "log not kept", e)
        }
        Kit.inst.runOnMainSync { activity.finish() }
        try {
            Kit.waitFor("editor closed", 30_000, 200) { activity.isDestroyed }
        } catch (e: AssertionError) {
            Log.w(Kit.TAG, "editor not destroyed in 30 s", e)
        }
    }

    companion object {
        /** Word: paragraphs, bold at the caret, the selected text (xr-host.js / sdkjs, the iOS autotest probe) */
        const val WORD_PROBE = "var a=window.__xrApi;var ld=a&&a.WordControl&&a.WordControl.m_oLogicDocument;" +
            "if(!ld)return JSON.stringify({err:'no document'});var r={};" +
            "r.paras=ld.Content.map(function(q){return q.GetText?String(q.GetText({ParaSeparator:''})):'';});" +
            "try{var tp=ld.GetCalculatedTextPr();r.bold=!!(tp.Bold||tp.BoldCS);}catch(e){r.bold=null;}" +
            "try{r.sel=(ld.IsSelectionUse()&&!ld.IsSelectionEmpty())?String(ld.GetSelectedText(false)||''):'';}catch(e){r.sel='';}" +
            "var c=window.AscCommon&&AscCommon.g_inputContext,A=c&&c.HtmlArea;r.focus=!!A&&document.activeElement===A;" +
            "r.hasFocus=document.hasFocus();try{r.modified=!!a.isDocumentModified();}catch(e){}" +
            "return JSON.stringify(r);"

        /** any editor: pages / sheets / characters the engine holds */
        const val CONTENT_PROBE = "var a=window.__xrApi;if(!a)return JSON.stringify({err:'no api'});var r={};" +
            "try{r.pages=a.getCountPages?a.getCountPages():null;}catch(e){}" +
            "try{r.sheets=a.asc_getWorksheetsCount?a.asc_getWorksheetsCount():null;}catch(e){}" +
            "try{var ld=a.WordControl&&a.WordControl.m_oLogicDocument;if(ld&&ld.GetText)r.text=String(ld.GetText()).slice(0,4000);}catch(e){}" +
            "return JSON.stringify(r);"
    }
}

/**
 * The test keyboard (ScriptIme, in the test APK's own process), driven by broadcasts. The test APK's package is
 * com.xrero.office.test for the debug build and com.xrero.office.ci.test for ciRelease (applicationIdSuffix ".ci"),
 * so it is read from the instrumentation, never written out.
 */
object Ime {
    private val TEST_PACKAGE: String get() = Kit.inst.context.packageName
    val ID: String get() = "$TEST_PACKAGE/${ScriptIme::class.java.name}"

    /** makes ScriptIme the system's keyboard (shell: ime enable + ime set) */
    fun select() {
        Kit.shell("ime enable $ID")
        Kit.shell("ime set $ID")
        Kit.waitFor("ScriptIme selected", 20_000) { Kit.shell("settings get secure default_input_method").trim() == ID }
    }

    fun ping(): JSONObject = send(ScriptIme.ACTION_PING, emptyMap(), 15_000)

    /**
     * F-011: the keyboard answers every typing key event [stallMs] late, then types it itself ([commit]) or leaves it
     * to the app (ScriptIme.ACTION_KEYS); 0 = off. Returns ScriptIme's state.
     */
    fun slowKeys(stallMs: Int, commit: Boolean): JSONObject =
        send(ScriptIme.ACTION_KEYS, mapOf("stall" to stallMs, "answer" to if (commit) "commit" else "decline"), 15_000)

    /** replays [steps]; returns ScriptIme's report (every call with its return value) */
    fun run(steps: JSONArray, delayMs: Int, timeoutMs: Long = 180_000): JSONObject =
        send(ScriptIme.ACTION_RUN, mapOf("steps" to steps.toString(), "delay" to delayMs), timeoutMs)

    private fun send(action: String, extras: Map<String, Any>, timeoutMs: Long): JSONObject {
        val token = UUID.randomUUID().toString()
        val latch = CountDownLatch(1)
        var result = "{}"
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) {
                if (i.getStringExtra("token") != token) return
                result = i.getStringExtra("result") ?: "{}"
                latch.countDown()
            }
        }
        val filter = IntentFilter(ScriptIme.ACTION_DONE)
        // exported: the answer comes from the test keyboard's own process
        ContextCompat.registerReceiver(Kit.app, receiver, filter, ContextCompat.RECEIVER_EXPORTED)
        try {
            val i = Intent(action).setPackage(TEST_PACKAGE).putExtra("token", token)
            for ((k, v) in extras) {
                when (v) {
                    is Int -> i.putExtra(k, v)
                    else -> i.putExtra(k, v.toString())
                }
            }
            Kit.app.sendBroadcast(i)
            if (!latch.await(timeoutMs, TimeUnit.MILLISECONDS)) throw AssertionError("test keyboard: no answer to $action")
        } finally {
            Kit.app.unregisterReceiver(receiver)
        }
        return JSONObject(result)
    }
}
