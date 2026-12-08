package com.xrero.office.realuser

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Rect
import android.net.Uri
import android.os.SystemClock
import android.provider.DocumentsContract
import android.util.Log
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import androidx.test.uiautomator.By
import androidx.test.uiautomator.StaleObjectException
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import com.xrero.office.editor.Blanks
import com.xrero.office.editor.EditorActivity
import com.xrero.office.engine.Ime
import com.xrero.office.engine.Kit
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.regex.Pattern

/*
 * Real-user test kit (Tier 3 "200-page real-user flow" on Android, branch test/real-user).
 * Copied into app/src/androidTest/java/com/xrero/office/realuser/ by .github/workflows/real-user.yml at build time and
 * compiled against the app commit under test (integration/dryrun-1, or main once integrated). It reuses the engine
 * test kit of that commit (com.xrero.office.engine.Kit / Ime / ScriptIme): the same shell, memory and test-keyboard
 * plumbing the engine spike uses.
 */

const val TAG = "XrRealUser"
const val PKG = "com.xrero.office"

/** The step table of one test: every row PASS / FAIL / INFO / SKIP with its numbers and screenshots. */
object Report {
    var name = "realuser"
    private val steps = JSONArray()
    private val metrics = JSONObject()

    /** /sdcard/Android/data/com.xrero.office/files/realuser-out (pulled by scripts/realuser/run-real-user.sh) */
    val dir: File get() = File(Kit.app.getExternalFilesDir(null), "realuser-out").apply { mkdirs() }

    @Synchronized
    fun step(id: String, title: String, status: String, detail: String, ms: Long = -1, shots: List<String> = emptyList()) {
        val o = JSONObject().put("id", id).put("title", title).put("status", status).put("detail", detail)
        if (ms >= 0) o.put("ms", ms)
        if (shots.isNotEmpty()) o.put("shots", JSONArray(shots))
        steps.put(o)
        Log.i(TAG, "$status $id $title: $detail" + if (ms >= 0) " ($ms ms)" else "")
        write()
    }

    @Synchronized
    fun metric(key: String, value: Any?) {
        metrics.put(key, value ?: JSONObject.NULL)
        write()
    }

    @Synchronized
    fun failed(): List<String> {
        val out = ArrayList<String>()
        for (i in 0 until steps.length()) {
            val s = steps.getJSONObject(i)
            if (s.optString("status") == "FAIL") out += s.optString("id") + " " + s.optString("title") + ": " + s.optString("detail")
        }
        return out
    }

    private fun write() {
        File(dir, "steps-$name.json").writeText(
            JSONObject().put("test", name).put("steps", steps).put("metrics", metrics).toString(1)
        )
    }

    /** a screenshot of the whole screen (status bar, keyboard and system sheets included), PNG; returns its file name */
    fun shot(name: String): String {
        val file = "${Report.name}-$name.png"
        try {
            val bmp: Bitmap = Kit.inst.uiAutomation.takeScreenshot() ?: return "$file (no screenshot)"
            FileOutputStream(File(dir, file)).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        } catch (e: Exception) {
            Log.w(TAG, "screenshot $name failed", e)
            return "$file (failed: $e)"
        }
        return file
    }

    fun keep(name: String, text: String) = File(dir, "${Report.name}-$name").writeText(text)
}

fun now() = SystemClock.elapsedRealtime()

fun sleep(ms: Long) = Thread.sleep(ms)

/** polls [cond] every [every] ms; true when it held before [timeoutMs] */
fun poll(timeoutMs: Long, every: Long = 250, cond: () -> Boolean): Boolean {
    val end = now() + timeoutMs
    while (now() < end) {
        try {
            if (cond()) return true
        } catch (e: Exception) {
            Log.w(TAG, "poll: $e")
        }
        sleep(every)
    }
    return false
}

/** The activities of the app process in [stage] (the instrumentation runs inside the app's process). */
fun activities(stage: Stage = Stage.RESUMED): List<Activity> {
    var r: List<Activity> = emptyList()
    Kit.inst.runOnMainSync { r = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(stage).toList() }
    return r
}

/** what is in front: an activity of this app, else the system's top resumed activity (another app) */
fun inFront(): String {
    activities().firstOrNull()?.let { return it.javaClass.simpleName }
    val top = Kit.shell("dumpsys activity activities").lineSequence()
        .firstOrNull { it.contains("topResumedActivity") || it.contains("mResumedActivity") }?.trim().orEmpty()
    return if (top.isEmpty()) "unknown" else "other app: " + top.take(160)
}

/** The files layer's request waiting behind the account wall / for Home (reflection: no compile dependency). */
fun heldRequest(): String = try {
    val c = Class.forName("com.xrero.office.files.XreroFiles")
    val o = c.getField("INSTANCE").get(null)
    (c.getMethod("getHeld").invoke(o) ?: "none").toString().take(300)
} catch (e: Throwable) {
    "n/a (${e.javaClass.simpleName})"
}

fun incomingAccepted(): String = try {
    Class.forName("com.xrero.office.files.IncomingFileActivity").getMethod("getLastAccepted").invoke(null).toString()
} catch (e: Throwable) {
    "n/a (${e.javaClass.simpleName})"
}

/** The system UI as a user drives it (UiAutomator: the Files app, its menus, the system chooser, Home). */
object Ui {
    val dev: UiDevice get() = UiDevice.getInstance(Kit.inst)

    /** when "Xrero Office" was tapped in the chooser (the start of the open time on the real path) */
    @Volatile
    var clickedAt = 0L

    fun find(p: Pattern, timeoutMs: Long = 10_000, desc: Boolean = false): UiObject2? =
        dev.wait(Until.findObject(if (desc) By.desc(p) else By.text(p)), timeoutMs)

    fun text(s: String) = Pattern.compile(Pattern.quote(s))

    fun re(s: String) = Pattern.compile(s, Pattern.CASE_INSENSITIVE)

    /** every visible text / description (for the report when something is not found) */
    fun dump(): String {
        val out = ArrayList<String>()
        for (o in dev.findObjects(By.pkg(Pattern.compile(".*")))) {
            try {
                val t = o.text
                val d = o.contentDescription
                if (!t.isNullOrBlank() || !d.isNullOrBlank()) out += "${o.applicationPackage}: text='${t ?: ""}' desc='${d ?: ""}'"
            } catch (e: Exception) {
            }
        }
        return out.distinct().take(80).joinToString("\n")
    }

    /** the signed-in state a returning user has: the debug-only CI test session (no xrero.com account is touched) */
    fun signInWithTestSession(): Boolean {
        Kit.shell("am start -W -n $PKG/.MainActivity --ez XR_TEST_SESSION true")
        return poll(30_000) { activities().any { it.javaClass.simpleName == "MainActivity" } }
    }

    /**
     * The system Files app (DocumentsUI) on its Downloads root, the way a user gets there: the Files launcher entry
     * (CATEGORY_APP_FILES), then Downloads in its roots list. Returns the file's row, or null.
     */
    fun filesAppAt(name: String, log: StringBuilder): UiObject2? {
        dev.pressHome()
        val files = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_FILES)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        try {
            Kit.app.startActivity(files)
            log.append("Files app started (CATEGORY_APP_FILES). ")
        } catch (e: Exception) {
            log.append("no Files launcher entry ($e); Downloads root by VIEW. ")
            downloadsRoot()
        }
        dev.wait(Until.hasObject(By.pkg(re(".*documentsui.*"))), 15_000)
        var row = find(text(name), 4_000)
        if (row == null) {
            // the roots: a drawer on phones ("Show roots"), a side list on tablets
            find(re("show roots|open navigation drawer|navigation"), 3_000, desc = true)?.click()
            val dl = find(re("^downloads?$"), 5_000)
            if (dl != null) {
                dl.click()
                log.append("Downloads opened from the roots list. ")
            } else {
                log.append("no Downloads entry; Downloads root by VIEW. ")
                downloadsRoot()
            }
            row = find(text(name), 10_000)
        }
        if (row == null) {
            // a grid may cut long names: the start of the name
            row = dev.wait(Until.findObject(By.textStartsWith(name.substringBeforeLast('.'))), 5_000)
        }
        return row
    }

    private fun downloadsRoot() {
        val root = DocumentsContract.buildRootUri("com.android.providers.downloads.documents", "downloads")
        val i = Intent(Intent.ACTION_VIEW).setDataAndType(root, DocumentsContract.Root.MIME_TYPE_ITEM)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        try {
            Kit.app.startActivity(i)
        } catch (e: Exception) {
            Log.w(TAG, "Downloads root: $e")
        }
    }

    /** finds and clicks; again when the object went stale in between (the chooser re-lays itself out) */
    fun clickFresh(p: Pattern, timeoutMs: Long, desc: Boolean = false): Boolean {
        repeat(4) {
            val o = find(p, timeoutMs, desc) ?: return false
            try {
                o.click()
                return true
            } catch (e: StaleObjectException) {
                sleep(400)
            }
        }
        return false
    }

    /**
     * The text (content description first) of the app's NATIVE node with the test tag [tag] (Compose
     * testTagsAsResourceId), "" when it is up without one, null when it is not on screen. The tree is walked directly
     * with the WebView's page skipped: a UiAutomator By-query walks the editor page's whole tree and waits for idle
     * first, which can take longer than the reading view's page capsule stays up (1.5 s after the page stops).
     */
    fun nativeTag(tag: String): String? {
        val ua = Kit.inst.uiAutomation
        val roots = (try { ua.windows.mapNotNull { it.root } } catch (e: Exception) { emptyList() })
            .ifEmpty { listOfNotNull(ua.rootInActiveWindow) }
        fun label(n: AccessibilityNodeInfo): String? =
            listOfNotNull(n.contentDescription?.toString(), n.text?.toString()).firstOrNull { it.isNotBlank() }
        fun walk(n: AccessibilityNodeInfo?, depth: Int): String? {
            if (n == null || depth > 60) return null
            if (n.className?.toString() == "android.webkit.WebView") return null
            if (n.viewIdResourceName == tag && n.isVisibleToUser) {
                label(n)?.let { return it }
                for (i in 0 until n.childCount) n.getChild(i)?.let { c -> label(c)?.let { return it } }
                return ""
            }
            for (i in 0 until n.childCount) walk(n.getChild(i), depth + 1)?.let { return it }
            return null
        }
        for (r in roots) walk(r, 0)?.let { return it }
        return null
    }

    /** DocumentsUI's action-mode title while a row is selected ("1 selected") */
    private val SELECTED: Pattern = Pattern.compile("^[0-9]+ selected$")

    private fun selected(): Boolean = try {
        dev.hasObject(By.text(SELECTED))
    } catch (e: Exception) {
        false
    }

    /**
     * "Open with" on the selected file: long-press, the overflow menu (More options), Open with, then "Xrero Office"
     * in the system chooser (and "Just once" if the resolver asks). Falls back to a plain tap when the menu has no
     * Open with. Returns how the app was reached ("open-with" | "tap" | null when no Xrero Office target showed).
     *
     * The long-press selection must hold until the menu is open: DocumentsUI reloads the listing when the shared
     * storage changes, and a reload drops the selection. Real-user run 47776416885 (API 36 phone, A2.2): the
     * long-press at 08:16:53.206 started the action mode (.607), MediaProvider's boot scan of external_primary ended
     * (.558, "Content updated" x10), the reloaded listing had "No active selection" and the action mode finished
     * (.982); More options then showed the folder's menu (New window, New folder, ...) without Open with, and the old
     * fallback's second Back left Downloads, so the plain tap found no row. Now a menu without Open with (the folder's
     * menu: the selection was dropped) closes and the long-press is done again (up to 3 times), Back is only pressed
     * while a selection ("N selected") is up, and the log says whether the selection held. run-real-user.sh also waits
     * for that scan before the tests.
     */
    fun openWith(row: UiObject2, name: String, log: StringBuilder, shotPrefix: String, shots: MutableList<String>): String? {
        var how: String? = null
        for (attempt in 1..3) {
            val r = if (attempt == 1) row else (find(text(name), 5_000) ?: break)
            try {
                r.longClick()
            } catch (e: StaleObjectException) {
                (find(text(name), 3_000) ?: return null).longClick()
            }
            // the action mode's "1 selected", then a moment for a reload of the listing to drop it (logged)
            val on = poll(3_000, 200) { selected() }
            sleep(800)
            if (attempt > 1 || !on || !selected()) log.append("attempt $attempt: selection shown=$on, held=${selected()}. ")
            if (find(re("more options|المزيد من الخيارات"), 5_000, desc = true) == null ||
                !clickFresh(re("more options|المزيد من الخيارات"), 5_000, desc = true)) {
                log.append("attempt $attempt: no 'More options' after the long-press. ")
                if (selected()) dev.pressBack()
                sleep(500)
                continue
            }
            val ow = find(re("^open with$|^فتح باستخدام$"), 5_000)
            if (ow != null) {
                shots += Report.shot("$shotPrefix-menu")
                if (!clickFresh(re("^open with$|^فتح باستخدام$"), 5_000)) return null
                how = "open-with"
                break
            }
            log.append("attempt $attempt: no 'Open with' in the menu (selection still up: ${selected()}): " +
                "${dump().take(400)}. ")
            shots += Report.shot("$shotPrefix-menu-$attempt")
            dev.pressBack()  // the menu
            sleep(500)
            if (selected()) {
                dev.pressBack()  // the selection, so the next long-press starts a new one
                sleep(500)
            }
        }
        if (how == null) {
            if (selected()) {
                dev.pressBack()
                sleep(500)
            }
            if (!clickFresh(text(name), 3_000)) {
                log.append("no row '$name' for a plain tap: ${dump().take(400)}. ")
                return null
            }
            how = "tap"
        }
        val target = find(text("Xrero Office"), 12_000)
        if (target == null) {
            // a single handler opens at once (no chooser): that is a pass when the app shows up
            if (activities().isNotEmpty()) return how
            log.append("no 'Xrero Office' in the chooser: ${dump().take(600)}. ")
            shots += Report.shot("$shotPrefix-no-target")
            return null
        }
        shots += Report.shot("$shotPrefix-chooser")
        if (!clickFresh(text("Xrero Office"), 5_000)) {
            log.append("'Xrero Office' left the chooser before the tap. ")
            return null
        }
        clickedAt = now()
        clickFresh(re("^just once$|^once$|^مرة واحدة فقط$"), 2_500)
        return how
    }
}

/** Gboard's InputConnection calls for typing [text] (port of scripts/engine/make_typing_corpus.py type_text). */
fun gboard(text: String): JSONArray {
    val steps = JSONArray()
    fun key(vararg call: Any) {
        steps.put(JSONArray().put("beginBatchEdit"))
        steps.put(JSONArray(call.toList()))
        steps.put(JSONArray().put("endBatchEdit"))
    }
    var word = ""
    for (ch in text) {
        if (ch in " .,\n") {
            if (word.isNotEmpty()) {
                steps.put(JSONArray().put("beginBatchEdit"))
                steps.put(JSONArray().put("commitText").put(word).put(1))
                steps.put(JSONArray().put("commitText").put(ch.toString()).put(1))
                steps.put(JSONArray().put("endBatchEdit"))
                word = ""
            } else key("commitText", ch.toString(), 1)
        } else {
            word += ch
            key("setComposingText", word, 1)
        }
    }
    if (word.isNotEmpty()) steps.put(JSONArray().put("finishComposingText"))
    return steps
}

/** One open editor (EditorActivity), reached through the real path or started directly. */
class Ed(val activity: EditorActivity, val how: String) {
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

    /** ms from the open (tap / Open with / intent) until the document was on screen (no skeleton, no loading mask) */
    var shownMs = -1L

    /** the page's DOM when "ready" came (skeleton / "Loading document" mask; the screen can show an older frame) */
    var atReady: JSONObject = JSONObject()

    /** the longest time the editor page took to answer one probe while waiting (its JS thread busy = no new frame) */
    var maxProbeMs = 0L

    val name: String get() = main { it.engine?.document?.name ?: "?" }
    fun ready(): Boolean = main { it.engine?.ready == true }

    /**
     * Waits until the document is really on screen: the engine's "ready" (asc_onDocumentContentReady) can come while
     * the web layer still shows its skeleton page and the "Loading document: N %" mask (seen in run 47570694437).
     * Sets [shownMs] (from [t0]) and [atReady]; false after [timeoutMs].
     */
    fun waitShown(t0: Long, timeoutMs: Long = 180_000): Boolean {
        atReady = try { jsJson(Probes.SHOWN) } catch (e: AssertionError) { JSONObject().put("err", e.message) }
        var last = JSONObject()
        maxProbeMs = 0L
        val ok = poll(timeoutMs, 200) {
            val tp = now()
            last = try { jsJson(Probes.SHOWN, 60_000) } catch (e: AssertionError) { JSONObject() }
            maxProbeMs = maxOf(maxProbeMs, now() - tp)
            // pages: -1 where the editor has no page count (spreadsheets); 0 = no page laid out yet
            !last.optBoolean("skeleton", true) && !last.optBoolean("mask", true) && last.optInt("pages", 0) != 0
        }
        if (ok) shownMs = now() - t0
        return ok
    }
    fun openMs(): Long = main { it.engine?.openMs ?: -1L }
    fun log(): List<String> = main { it.engine?.logSnapshot() ?: emptyList() }

    fun js(body: String, timeoutMs: Long = 60_000): Any? {
        val latch = CountDownLatch(1)
        var value: Any? = null
        var error: String? = null
        main { a -> a.engine!!.call(body) { v, e -> value = v; error = e; latch.countDown() } }
        if (!latch.await(timeoutMs, TimeUnit.MILLISECONDS)) throw AssertionError("js timed out: ${body.take(100)}")
        if (error != null) throw AssertionError("js failed: $error (${body.take(160)})")
        return value
    }

    fun jsJson(body: String, timeoutMs: Long = 60_000): JSONObject = JSONObject(js(body, timeoutMs)?.toString() ?: "{}")

    /** the WebView on screen (px) */
    fun webRect(): Rect = main { a ->
        val w = a.engine!!.web ?: throw AssertionError("no WebView")
        val loc = IntArray(2)
        w.getLocationOnScreen(loc)
        Rect(loc[0], loc[1], loc[0] + w.width, loc[1] + w.height)
    }

    /** the editor's own save (engine -> x2t -> bridge -> the file, read back); ms until written */
    fun save(timeoutMs: Long = 240_000): Long {
        val before = log().size
        val latch = CountDownLatch(1)
        val t0 = now()
        main { a -> a.engine!!.requestSave(false) { latch.countDown() } }
        if (!latch.await(timeoutMs, TimeUnit.MILLISECONDS)) throw AssertionError("save did not finish in $timeoutMs ms")
        val ms = now() - t0
        val lines = log().drop(before)
        if (lines.none { it.startsWith("saved to the document:") }) throw AssertionError("save failed: " + lines.takeLast(8))
        return ms
    }

    /** the bytes of the document as saved (an app file, or the content:// document another app handed over) */
    fun savedBytes(): ByteArray = main { a ->
        val d = a.engine!!.document
        d.file?.readBytes() ?: Kit.app.contentResolver.openInputStream(d.uri!!)!!.use { it.readBytes() }
    }

    fun keepLog(tag: String) = Report.keep("editor-log-$tag.txt", log().joinToString("\n") + "\n")

    fun destroyed(): Boolean = main { it.isDestroyed }

    /** a tap through the input system (adb input), as a finger: fractions of the WebView */
    fun tap(fx: Float, fy: Float) {
        val r = webRect()
        Kit.shell("input tap ${(r.left + r.width() * fx).toInt()} ${(r.top + r.height() * fy).toInt()}")
    }

    /** a short finger drag down over the page (scrolls the document back a little): the reading view's capsule shows */
    fun nudgeBack() {
        val r = webRect()
        val x = r.left + r.width() / 2
        Kit.shell("input swipe $x ${r.top + (r.height() * 0.40).toInt()} $x ${r.top + (r.height() * 0.48).toInt()} 250")
    }

    /** a finger swipe up over the page (scrolls the document down) */
    fun swipeUp(durationMs: Int = 300) {
        val r = webRect()
        val x = r.left + r.width() / 2
        Kit.shell("input swipe $x ${r.top + (r.height() * 0.80).toInt()} $x ${r.top + (r.height() * 0.22).toInt()} $durationMs")
    }

    /** a finger swipe down over the page (scrolls the document back up, toward page 1) */
    fun swipeDown(durationMs: Int = 300) {
        val r = webRect()
        val x = r.left + r.width() / 2
        Kit.shell("input swipe $x ${r.top + (r.height() * 0.22).toInt()} $x ${r.top + (r.height() * 0.80).toInt()} $durationMs")
    }

    /**
     * Taps the page until the editor's own input has the focus and the test keyboard is connected. The test keyboard
     * (ScriptIme, the test APK's process) sometimes does not answer its first ping (run 47573914428, phone): it is
     * selected again and the tap repeated instead of failing the whole test.
     */
    fun focus(): Boolean {
        for (attempt in 1..4) {
            if (attempt > 1) try { Ime.select() } catch (e: Throwable) { Log.w("XrRealUser", "ime select: $e") }
            tap(0.5f, 0.45f)
            val ok = poll(20_000, 500) {
                val p = jsJson(Probes.FOCUS)
                val ime = try { Ime.ping() } catch (e: AssertionError) { Log.w("XrRealUser", "ime ping: ${e.message}"); JSONObject() }
                p.optBoolean("focus") && ime.optBoolean("connection") && ime.optString("package") == PKG &&
                    ime.optInt("inputType", 0) != 0
            }
            if (ok) return true
        }
        return false
    }

    /** types [text] key by key through the test keyboard (Gboard's calls); the keyboard's report */
    fun type(text: String, tag: String): JSONObject = ime(gboard(text), tag)

    /** the test keyboard's report; {ok:false, err} when it did not answer (the row fails, the test goes on) */
    private fun ime(steps: JSONArray, tag: String): JSONObject {
        val rep = try {
            Ime.run(steps, 60)
        } catch (e: AssertionError) {
            JSONObject().put("ok", false).put("err", e.message)
        }
        Report.keep("ime-$tag.json", rep.toString(1))
        return rep
    }

    /** a key through the test keyboard (sendKeyEvent down + up), e.g. KEYCODE_MOVE_END */
    fun key(code: String, tag: String): JSONObject = ime(JSONArray().put(JSONArray().put("key").put(code).put(0)), tag)

    fun close() {
        try {
            Kit.inst.runOnMainSync { activity.finish() }
            poll(30_000, 200) { activity.isDestroyed }
        } catch (e: Exception) {
            Log.w(TAG, "close", e)
        }
    }
}

/** Engine probes (run in the editor frame through EditorEngine.call). */
object Probes {
    /** the web layer's skeleton page (#loading-mask) and its "Loading document" mask (.asc-loadmask-body), page count */
    const val SHOWN = "function v(e){if(!e)return false;var c=getComputedStyle(e);" +
        "return c.display!=='none'&&c.visibility!=='hidden'&&e.getClientRects().length>0;}" +
        "var m=document.getElementById('loading-mask'),b=document.querySelector('.asc-loadmask-body')," +
        "t=document.getElementById('loadmask-text')||document.querySelector('.asc-loadmask-title');" +
        "var a=window.__xrApi,n=-1;try{if(a&&typeof a.getCountPages==='function')n=a.getCountPages()|0;}catch(e){}" +
        "return JSON.stringify({skeleton:v(m),mask:v(b),maskText:t?String(t.textContent||'').trim():'',pages:n});"

    /** the status bar's page pill ("Page X of Y", web-apps #label-pages; the phone pill is the same label restyled) */
    const val PILL = "var l=document.querySelector('#statusbar #label-pages')||document.getElementById('label-pages');" +
        "return l?String(l.textContent||'').trim():'';"

    /** the web status bar's page label and whether it is visible at all (the reading view hides the bar) */
    const val PILL_SEEN = "var l=document.querySelector('#statusbar #label-pages')||document.getElementById('label-pages');" +
        "if(!l)return JSON.stringify({text:'',visible:false});var r=l.getBoundingClientRect(),cs=getComputedStyle(l);" +
        "return JSON.stringify({text:String(l.textContent||'').trim(),visible:!!l.offsetParent&&r.width>0&&r.height>0&&" +
        "cs.visibility!=='hidden'&&cs.display!=='none'});"

    /**
     * TEST-ONLY injection of the fix proposed for the page pill (web/xr-host.js): after every scroll of the page view,
     * report the page in view as the current page (sdkjs sends asc_onCurrentPage on scroll only in its mobile / view
     * modes, HtmlPage.js "only in the mobile version"; in edit mode the pill follows the caret).
     */
    const val PILL_FIX = "var a=window.__xrApi,wc=a&&a.WordControl;if(!wc||!wc.OnScroll)return 'no api';" +
        "if(wc.__xrPillFix)return 'already';var o=wc.OnScroll,last=-1;" +
        "wc.OnScroll=function(){var r=o.apply(this,arguments);try{var p=a.GetCurrentVisiblePage();" +
        "if(p!==last){last=p;a.sendEvent('asc_onCurrentPage',p);}}catch(e){}return r;};wc.__xrPillFix=true;return 'ok';"

    const val FOCUS = "var c=window.AscCommon&&AscCommon.g_inputContext,A=c&&c.HtmlArea;" +
        "return JSON.stringify({focus:!!A&&document.activeElement===A});"

    /** Word: page count, the page most visible on screen (xr-host's wordVisiblePage rule), the scroll position */
    const val PAGE = "var a=window.__xrApi;if(!a)return JSON.stringify({err:'no api'});var r={};" +
        "try{r.pages=a.getCountPages()|0;}catch(e){r.pages=-1;}" +
        "try{var wc=a.WordControl,dd=wc.m_oDrawingDocument,el=wc.m_oEditor.HtmlElement,pg=dd.m_arrPages," +
        "f=dd.m_lDrawingFirst,e=dd.m_lDrawingEnd,h=el.clientHeight||el.getBoundingClientRect().height,best=f,most=-1e9;" +
        "for(var i=f;i<=Math.max(f,e)&&i<pg.length;i++){var p=pg[i]&&pg[i].drawingPage;if(!p)continue;" +
        "var s=Math.min(p.bottom,h)-Math.max(p.top,0);if(s>most){most=s;best=i;}}" +
        "r.page=best+1;r.first=f+1;r.last=e+1;r.y=Math.round(wc.m_dScrollY);r.ymax=Math.round(wc.m_dScrollY_max);}" +
        "catch(x){r.err=String(x);}return JSON.stringify(r);"

    /** the next match of [text] from the start of the document (or from the caret), selected as Find selects it */
    fun find(text: String, fromStart: Boolean): String =
        "var a=window.__xrApi,ld=a&&a.WordControl&&a.WordControl.m_oLogicDocument;" +
            "if(!ld)return JSON.stringify({err:'no document'});" +
            // the engine caches the last search (CDocument.Search: same settings -> the old results, even after an
            // edit): cleared first
            "try{ld.ClearSearch();}catch(e){}" +
            (if (fromStart) "try{ld.MoveCursorToStartPos(false);}catch(e){}" else "") +
            "var s=new AscCommon.CSearchSettings();s.put_Text(${JSONObject.quote(text)});s.put_MatchCase(true);" +
            "var t0=performance.now();var n=a.asc_findText(s,true);var ms=performance.now()-t0;" +
            "var sel='';try{sel=String(ld.GetSelectedText(false)||'');}catch(e){}" +
            "var tb=null;try{tb=!!ld.IsInTable();}catch(e){}" +
            "return JSON.stringify({n:n,ms:Math.round(ms),sel:sel,inTable:tb});"

    /** how many times [text] is in the document (the engine's own search, then cleared) */
    fun count(text: String): String =
        "var a=window.__xrApi,ld=a&&a.WordControl&&a.WordControl.m_oLogicDocument;if(!ld)return -1;" +
            "try{ld.ClearSearch();}catch(e){}" +
            "var s=new AscCommon.CSearchSettings();s.put_Text(${JSONObject.quote(text)});s.put_MatchCase(true);" +
            "var n=ld.Search(s).Count;try{ld.ClearSearch();}catch(e){}return n;"

    /** bold at the caret / on the selection (Bold for Latin, BoldCS for Arabic: Word keeps both) */
    const val BOLD = "var a=window.__xrApi,ld=a&&a.WordControl&&a.WordControl.m_oLogicDocument;" +
        "if(!ld)return JSON.stringify({err:'no document'});var tp=ld.GetCalculatedTextPr();" +
        "return JSON.stringify({b:tp.Bold===true,bcs:tp.BoldCS===true,sel:String(ld.GetSelectedText(false)||'')});"

    const val MODIFIED = "var a=window.__xrApi;try{return !!a.isDocumentModified();}catch(e){return null;}"

    const val SHEETS = "var a=window.__xrApi;if(!a)return JSON.stringify({err:'no api'});" +
        "var r={n:a.asc_getWorksheetsCount(),active:a.asc_getActiveWorksheetIndex()};var names=[];" +
        "for(var i=0;i<r.n;i++){try{names.push(a.asc_getWorksheetName(i));}catch(e){}}r.names=names;return JSON.stringify(r);"

    fun showSheet(i: Int) = "var a=window.__xrApi;a.asc_showWorksheet($i);return a.asc_getActiveWorksheetIndex();"

    const val SLIDES = "var a=window.__xrApi;if(!a)return JSON.stringify({err:'no api'});" +
        "return JSON.stringify({n:a.getCountPages(),cur:a.getCurrentPage()});"

    fun goSlide(i: Int) = "return window.__xrSlideDo ? __xrSlideDo('go', $i) : 'no slides';"
}

/** a document copied from the Downloads folder (pushed by the runner) into the app's own folder */
fun copyToDocuments(name: String, as_: String = name): File {
    val bytes = Kit.shellBytes("cat /sdcard/Download/$name")
    check(bytes.size > 1000) { "/sdcard/Download/$name missing (${bytes.size} bytes)" }
    return File(Blanks.documents(Kit.app), as_).apply { writeBytes(bytes) }
}

/** the engine started directly on an app file (the EditorActivity intent the app's own screens use) */
fun openDirect(file: File, lang: String = "en"): Ed {
    val i = EditorActivity.intent(Kit.app, file, lang).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    val a = Kit.inst.startActivitySync(i) as EditorActivity
    return Ed(a, "engine-direct")
}

/** the EditorActivity in front with the document [name], if any */
fun editorInFront(name: String): Ed? {
    val a = activities().filterIsInstance<EditorActivity>().firstOrNull() ?: return null
    val ed = Ed(a, "real")
    return if (ed.main { it.engine?.document?.name } == name) ed else null
}

fun memory(): JSONObject = try {
    Kit.memory()
} catch (e: Exception) {
    JSONObject().put("err", e.toString())
}

/** `dumpsys gfxinfo` numbers of the app since the last reset (frames, janky %, percentiles) */
fun gfx(raw: String): JSONObject {
    val o = JSONObject()
    fun num(re: String): String? = Regex(re).find(raw)?.groupValues?.get(1)
    num("""Total frames rendered: (\d+)""")?.let { o.put("frames", it.toInt()) }
    Regex("""Janky frames: (\d+) \(([\d.]+)%\)""").find(raw)?.let {
        o.put("janky", it.groupValues[1].toInt()).put("jankyPct", it.groupValues[2].toDouble())
    }
    for (p in listOf(50, 90, 95, 99)) num("""$p(?:th)? percentile: (\d+)ms""")?.let { o.put("p${p}Ms", it.toInt()) }
    num("""Number Missed Vsync: (\d+)""")?.let { o.put("missedVsync", it.toInt()) }
    num("""Number Slow UI thread: (\d+)""")?.let { o.put("slowUi", it.toInt()) }
    num("""Number Frame deadline missed: (\d+)""")?.let { o.put("deadlineMissed", it.toInt()) }
    return o
}

fun uriOf(ed: Ed): Uri? = ed.main { it.engine?.document?.uri }
