package com.xrero.office.store

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.SystemClock
import android.util.Log
import android.view.MotionEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.inputmethod.InputMethodManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import com.xrero.office.MainActivity
import com.xrero.office.editor.Blanks
import com.xrero.office.editor.EditorActivity
import com.xrero.office.engine.Doc
import com.xrero.office.engine.Ime
import com.xrero.office.engine.Kit
import com.xrero.office.files.OpenRequest
import com.xrero.office.files.XreroFiles
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.FileOutputStream
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * CAPTURE ONLY (never part of a test suite): the raw Play store screenshots, taken by .github/workflows/store-shots.yml
 * on the ciRelease build (the release build type: R8, resource shrinking, release keep rules + the CI keeps, not
 * debuggable; with the CI test session, application id com.xrero.office.ci) - plan 7.4 / 11.2, store/graphics/README.md.
 *
 * scripts/store/capture.sh runs each method in its own `am instrument` call (a cold app process), per interface
 * language (-e xr_lang en|ar; the app language itself is set with `cmd locale set-app-locales` before the run), on each
 * device of the workflow's matrix. Every method shows REAL app screens with the demo documents of store/shots/samples
 * (pushed to /data/local/tmp/xr-store), opened the way a user opens them (the files layer, so they are listed in
 * Recent), and saves exactly one PNG: <external files>/store-shots/<screen id>.png (the ids of copy.json). Nothing here
 * changes the app: it taps the app's own controls (Compose test tags) and the page, and types with the test keyboard.
 * The diagnostics (step screenshots, the editor log, notes) go to store-shots/diag.
 *
 * No class of the build.yml / engine suites names this package, so it never runs there.
 */
@RunWith(AndroidJUnit4::class)
class StoreShotsTest {

    private val args = InstrumentationRegistry.getArguments()
    private val lang: String = args.getString("xr_lang", "en")
    private val ar get() = lang == "ar"
    private val out: File get() = File(Kit.app.getExternalFilesDir(null), "store-shots").apply { mkdirs() }
    private val diag: File get() = File(out, "diag").apply { mkdirs() }
    private val notes = JSONArray()

    // ------------------------------------------------------------------------------------------------- the screens

    @Test
    fun s1_document() = screen("01-arabic-document") {
        val d = openSample("letter_ar.docx", if (ar) "خطاب عرض سعر.docx" else "Quotation letter.docx")
        toEditing(d)
        settle(6_000)
        note("letter alignment", tryJs(d, PARA_ALIGN))
        closeSidePanel(d)
        // no blinking caret in the title (review of run 50273816092): the editor's own end of the text cursor, as when
        // it loses focus
        note("caret", tryJs(d, HIDE_CARET))
        settle(800)
        shot("01-arabic-document")
    }

    @Test
    fun s2_spreadsheet() = screen("02-spreadsheet") {
        val d = openSample("sales_$lang.xlsx", if (ar) "مبيعات النصف الأول.xlsx" else "H1 sales 2026.xlsx")
        toEditing(d)
        settle(3_000)
        // EN: the three branch totals - the active cell's =SUM(B4:B9) in the formula bar, their sum in the Sum capsule.
        // AR: the monthly figures B4:D9 (the active cell's number in the formula bar, their total in the Sum capsule):
        // the right-to-left formula bar draws a formula's '=' at its end (review of run 50258503996), so the Arabic
        // shot shows no formula in it
        val range = if (ar) "B4:D9" else "B10:D10"
        note("select", d.js("__xrApi.asc_findCell('$range');return 'ok';"))
        settle(4_000)
        closeSidePanel(d)
        note("sum capsule", node("xr-sum")?.let { label(it) } ?: "not shown")
        shot("02-spreadsheet")
    }

    @Test
    fun s3_presentation() = screen("03-presentation") {
        val d = openSample("deck_$lang.pptx", if (ar) "خطة النمو 2027.pptx" else "Growth plan.pptx")
        toEditing(d)
        settle(6_000)
        closeSidePanel(d)
        note("present button", node("xr-bar-present") != null)
        note("slide strip", node("xr-slide-strip") != null)
        shot("03-presentation")
    }

    @Test
    fun s4_pdf_forms() = screen("04-pdf-forms") {
        val d = openSample("form_$lang.pdf", if (ar) "نموذج طلب خدمة.pdf" else "Service form.pdf")
        toEditing(d)
        settle(3_000)
        if (node("xr-pdf-mode-fill") != null) click("xr-pdf-mode-fill")
        settle(1_500)
        // a landscape tablet fits the page's width, so the lower fields and the signature box are below the view
        // (run 50249002851). Fit to page made the form small (36 %, review of run 50258503996): the viewer's own zoom
        // and page position frame the form part of the page (the reference line to the signature box) so it fills
        // the view; Fit to page stays the fallback when that frame does not show every field and the signature box
        note("frame", d.js(PDF_FRAME))
        settle(2_000)
        step("fill-mode")
        val values = if (ar) listOf(
            "name" to "عمر الحداد", "company" to "مؤسسة الريان للمقاولات", "phone" to "050 123 4567",
            "date" to "18/12/2026", "service" to "تركيب 12 حاسوباً و3 طابعات في مكتب أبوظبي",
        ) else listOf(
            "name" to "Omar Haddad", "company" to "Al Rayan Contracting", "phone" to "050 123 4567",
            "date" to "18/12/2026", "service" to "Install 12 laptops and 3 printers at the Abu Dhabi office",
        )
        Ime.select()
        settle(1_500)
        for ((field, text) in values) typeInField(d, field, text)
        // a second pass for a field that did not take focus the first time (run 50252040763: the first field)
        for ((field, text) in values) {
            val v = JSONObject(d.js(PDF_FIELD.replace("%NAME%", JSONObject.quote(field)))?.toString() ?: "{}").optString("value")
            if (v.isEmpty()) typeInField(d, field, text)
        }
        hideKeyboard(d)
        Kit.shell("ime reset")
        settle(1_500)
        step("typed")
        signature(d)
        settle(3_000)
        shot("04-pdf-forms")
    }

    @Test
    fun s5_templates() = screen("05-templates") {
        val home = home()
        settle(2_500)
        click("xr-home-templates")
        waitNode("xr-templates", 20_000)
        val tab = if (ar) "xr-templates-lang-ar" else "xr-templates-lang-en"
        if (node(tab) != null) click(tab)
        settle(5_000)
        shot("05-templates")
        Kit.inst.runOnMainSync { home.finish() }
    }

    @Test
    fun s6_dark_home() = screen("06-dark-home") {
        Kit.shell("cmd uimode night yes")
        try {
            settle(1_500)
            val home = home()
            settle(5_000)
            // the night switch can reset System UI's demo mode (run 50341755195, tablet10 06): set again (capture.sh's)
            demoBar()
            settle(1_500)
            note("recent rows", nodes("xr-recent-row").size)
            shot("06-dark-home")
            Kit.inst.runOnMainSync { home.finish() }
        } finally {
            Kit.shell("cmd uimode night no")
        }
    }

    // ------------------------------------------------------------------------------------------------- the flows

    /** runs one screen; its notes and (on failure) a diagnostic screenshot + the accessibility tree go to diag/ */
    private fun screen(id: String, body: () -> Unit) {
        note("screen", id)
        note("lang", lang)
        note("display", Kit.shell("wm size").trim().replace('\n', ' ') + " / " + Kit.shell("wm density").trim().replace('\n', ' '))
        try {
            body()
        } catch (t: Throwable) {
            note("failed", t.toString())
            step("failed")
            File(diag, "$id-$lang-tree.txt").writeText(tree())
            throw t
        } finally {
            File(diag, "$id-$lang-notes.json").writeText(notes.toString(1))
        }
    }

    /** Home, signed in with the CI test session (no xrero.com account), the way the app starts */
    private fun home(): MainActivity {
        val i = Intent(Kit.app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            .putExtra("XR_TEST_SESSION", true)
        val h = Kit.inst.startActivitySync(i) as MainActivity
        Kit.waitFor("Home in front", 30_000, 250) { resumed().any { it is MainActivity } }
        return h
    }

    /**
     * The sample [asset] (pushed by capture.sh) copied into the app's own folder as [name], opened through the files
     * layer from Home, the way a Recent row opens it (so it is listed in Recent for screen 6). Falls back to the
     * editor's own intent when the files layer did not bring an editor up.
     */
    private fun openSample(asset: String, name: String): Doc {
        val bytes = Kit.shellBytes("cat /data/local/tmp/xr-store/$asset")
        check(bytes.size > 1000) { "sample $asset missing on the device (${bytes.size} bytes)" }
        val file = File(Blanks.documents(Kit.app), name).apply { writeBytes(bytes) }
        val h = home()
        settle(1_500)
        var asked = false
        Kit.inst.runOnMainSync { asked = XreroFiles.openOwn(h, file, OpenRequest.Source.RECENT) }
        note("files layer", asked)
        var ed: EditorActivity? = null
        val t0 = SystemClock.elapsedRealtime()
        while (SystemClock.elapsedRealtime() - t0 < 30_000 && ed == null) {
            ed = resumed().filterIsInstance<EditorActivity>().firstOrNull()
            if (ed == null) Thread.sleep(300)
        }
        val doc = if (ed != null) {
            note("opened", "files layer")
            Doc(ed, file)
        } else {
            note("opened", "editor intent (the files layer brought no editor in 30 s)")
            Kit.open(file, lang)
        }
        doc.waitReady()
        return doc
    }

    /** opened files may start in reading view: the bar's Edit button switches to editing (the app's own control) */
    private fun toEditing(d: Doc) {
        settle(2_000)
        if (node("xr-bar-edit") != null) {
            click("xr-bar-edit")
            note("edit", "tapped xr-bar-edit")
            settle(3_000)
        }
        step("editing")
        d.keepLog("${d.file.nameWithoutExtension}-$lang")
    }

    /** a PDF form field: tap it on the page (a real touch), wait for the test keyboard's connection, type [text] */
    private fun typeInField(d: Doc, field: String, text: String) {
        val p = JSONObject(d.js(PDF_FIELD.replace("%NAME%", JSONObject.quote(field)))?.toString() ?: "{}")
        note("field $field", p.toString())
        if (!p.has("fx") || !p.optBoolean("inView")) return
        var on = false
        for (attempt in 1..4) {
            d.tap(p.getDouble("fx").toFloat(), p.getDouble("fy").toFloat())
            on = poll(8_000) {
                val q = JSONObject(d.js(PDF_FIELD.replace("%NAME%", JSONObject.quote(field)))?.toString() ?: "{}")
                q.optString("active") == field && try { Ime.ping().optBoolean("connection") } catch (e: AssertionError) { false }
            }
            if (on) break
        }
        note("field $field editing", on)
        if (!on) return
        val steps = JSONArray()
        val words = text.split(" ")
        for ((i, w) in words.withIndex()) {
            steps.put(JSONArray().put("commitText").put(if (i < words.size - 1) "$w " else w).put(1))
        }
        Ime.run(steps, 60)
        Thread.sleep(600)
        val q = JSONObject(d.js(PDF_FIELD.replace("%NAME%", JSONObject.quote(field)))?.toString() ?: "{}")
        note("field $field value", q.optString("value"))
    }

    private fun hideKeyboard(d: Doc) {
        d.main { a ->
            val imm = a.getSystemService(InputMethodManager::class.java)
            imm.hideSoftInputFromWindow(a.window.decorView.windowToken, 0)
        }
        Thread.sleep(800)
    }

    /**
     * Large screens open the editor's settings panel at the right (paragraph / cell settings): a tap on its active
     * button in the right rail folds it away, as a user does (review of run 50273816092: tablet10 01 / 02 cluttered).
     * Nothing to do where there is no such panel (phones).
     */
    private fun closeSidePanel(d: Doc) {
        val p = try { JSONObject(d.js(SIDE_PANEL)?.toString() ?: "{}") } catch (e: Throwable) { JSONObject().put("err", e.toString()) }
        note("side panel", p.toString())
        if (!p.has("fx")) return
        d.tap(p.getDouble("fx").toFloat(), p.getDouble("fy").toFloat())
        settle(2_000)
        note("side panel after tap", tryJs(d, SIDE_PANEL))
        // the tap hands the editor the focus and the system keyboard comes up (run 50341755195, tablet10 01-03): the
        // editor's input is left and the keyboard hidden, as a user's Back would, until no keyboard is shown
        for (attempt in 1..3) {
            note("blur", tryJs(d, BLUR))
            hideKeyboard(d)
            settle(1_500)
            val shown = imeShown()
            note("keyboard shown ($attempt)", shown)
            if (!shown) break
        }
    }

    /** System UI demo mode, the same commands as capture.sh's demo(): a clean status bar at the device's time */
    private fun demoBar() {
        val hhmm = Kit.shell("date +%H%M").trim()
        val b = "am broadcast -a com.android.systemui.demo -e command"
        for (c in listOf("enter", "clock -e hhmm $hhmm", "battery -e level 100 -e plugged false -e powersave false",
            "network -e wifi show -e level 4 -e fully true", "network -e mobile show -e datatype none -e level 4 -e fully true",
            "notifications -e visible false",
            "status -e volume hide -e bluetooth hide -e location hide -e alarm hide -e mute hide -e speakerphone hide")) {
            Kit.shell("$b $c")
        }
        note("demo bar", hhmm)
    }

    /** whether the system says a soft keyboard is on screen (dumpsys input_method) */
    private fun imeShown(): Boolean {
        val dump = try { Kit.shell("dumpsys input_method") } catch (e: Throwable) { return false }
        return Regex("mInputShown=true|isInputViewShown=true").containsMatchIn(dump)
    }

    /** a diagnostic / cosmetic editor call that must never fail the capture: its value, or the error as text */
    private fun tryJs(d: Doc, body: String): String = try {
        d.js(body)?.toString() ?: "null"
    } catch (e: Throwable) {
        "error $e"
    }

    /** Fill & Sign > Signature > Draw: a handwritten-style signature drawn on the canvas, then Insert on the page */
    private fun signature(d: Doc) {
        click("xr-pdf-signature")
        val canvas = waitNode("xr-sig-canvas", 15_000)
        val r = Rect()
        canvas.getBoundsInScreen(r)
        note("signature canvas", r.toShortString())
        for (stroke in signatureStrokes(r)) draw(stroke)
        settle(800)
        step("signature-drawn")
        click("xr-sig-insert")
        settle(2_500)
        step("signature-inserted")
        // the editor puts the picture in the middle of the page, selected; it is dragged into the form's signature box
        // with a real touch, the way a user moves it (run 50249002851: a tap did not move it)
        val box = if (ar) floatArrayOf(415.28f, 610f) else floatArrayOf(180f, 610f)
        hideKeyboard(d)
        val from = JSONObject(d.js(PDF_SELECTED)?.toString() ?: "{}")
        val to = JSONObject(d.js(PDF_POINT.replace("%X%", box[0].toString()).replace("%Y%", box[1].toString()))?.toString() ?: "{}")
        note("signature from", from.toString())
        note("signature to", to.toString())
        if (from.has("fx") && to.optBoolean("inView")) {
            drag(d, from.getDouble("fx").toFloat(), from.getDouble("fy").toFloat(), to.getDouble("fx").toFloat(), to.getDouble("fy").toFloat())
            settle(1_500)
            val now = JSONObject(d.js(PDF_SELECTED)?.toString() ?: "{}")
            note("signature after drag", now.toString())
            val moved = now.has("px") && Math.abs(now.getDouble("px") - box[0]) < 40 && Math.abs(now.getDouble("py") - box[1]) < 40
            if (!moved) {
                // the editor's own move of the selected picture (one undo step), as its Image settings would
                note("signature moved by the editor", d.js(PDF_MOVE.replace("%X%", box[0].toString()).replace("%Y%", box[1].toString())))
                settle(1_500)
            }
        }
        // deselect: a tap on the grey below the page, or (a tablet: the page foot is out of view, review of run
        // 50273816092) on the blank band between the last field and the signature label; then no keyboard
        for (y in listOf("870", "505")) {
            val off = JSONObject(d.js(PDF_POINT.replace("%X%", "297").replace("%Y%", y))?.toString() ?: "{}")
            if (!off.optBoolean("inView")) continue
            d.tap(off.getDouble("fx").toFloat(), off.getDouble("fy").toFloat())
            settle(1_200)
            val sel = JSONObject(d.js(PDF_SELECTED)?.toString() ?: "{}")
            note("deselect at y $y", if (sel.has("err")) "nothing selected" else "still selected")
            if (sel.has("err")) break
        }
        settle(1_200)
        hideKeyboard(d)
        settle(1_500)
        step("signature-placed")
    }

    /** two strokes in the canvas [r]: a looping name and an underline flourish (screen pixels) */
    private fun signatureStrokes(r: Rect): List<List<Pair<Float, Float>>> {
        val w = r.width().toFloat()
        val h = r.height().toFloat()
        val x0 = r.left + 0.12f * w
        val y0 = r.top + 0.52f * h
        val two = 2 * PI.toFloat()
        // a slanted cursive run: a tall first letter, then joined loops of varying height, and a long underline
        // (previewed off-device before use; dense points, so no corners)
        val name = (0..320).map { i ->
            val t = i / 320f
            var amp = 0.20f * h * (1f - 0.40f * t) * (1f + 0.45f * sin(t * two * 1.7f + 0.6f))
            if (t < 0.14f) amp *= 1.5f
            val yo = -amp * (0.5f - 0.5f * cos(t * two * 6f))
            val x = x0 + t * 0.70f * w - 0.03f * w * sin(t * two * 6f) - 0.35f * yo
            x to (y0 + yo + 0.05f * h * t)
        }
        val under = (0..100).map { k ->
            val t = k / 100f
            (x0 - 0.03f * w + t * 0.80f * w) to (r.top + 0.74f * h - 0.08f * h * sin(t * PI.toFloat()) - 0.04f * h * t)
        }
        return listOf(name, under)
    }

    private fun draw(points: List<Pair<Float, Float>>) {
        val t0 = SystemClock.uptimeMillis()
        var t = t0
        val (x, y) = points.first()
        Kit.inst.sendPointerSync(MotionEvent.obtain(t0, t, MotionEvent.ACTION_DOWN, x, y, 0))
        for ((px, py) in points.drop(1)) {
            t += 6
            Kit.inst.sendPointerSync(MotionEvent.obtain(t0, t, MotionEvent.ACTION_MOVE, px, py, 0))
        }
        val (lx, ly) = points.last()
        Kit.inst.sendPointerSync(MotionEvent.obtain(t0, t + 12, MotionEvent.ACTION_UP, lx, ly, 0))
        Thread.sleep(300)
    }

    /** a real touch drag on the editor page, from (fx, fy) to (tx, ty) as fractions of the WebView */
    private fun drag(d: Doc, fx: Float, fy: Float, tx: Float, ty: Float) {
        val pts = d.main { a ->
            val w = a.engine!!.web ?: throw AssertionError("no WebView")
            val loc = IntArray(2)
            w.getLocationOnScreen(loc)
            floatArrayOf(loc[0] + w.width * fx, loc[1] + w.height * fy, loc[0] + w.width * tx, loc[1] + w.height * ty)
        }
        note("drag", pts.joinToString(","))
        val t0 = SystemClock.uptimeMillis()
        Kit.inst.sendPointerSync(MotionEvent.obtain(t0, t0, MotionEvent.ACTION_DOWN, pts[0], pts[1], 0))
        Thread.sleep(150)
        var t = SystemClock.uptimeMillis()
        for (i in 1..30) {
            t += 16
            val k = i / 30f
            Kit.inst.sendPointerSync(MotionEvent.obtain(t0, t, MotionEvent.ACTION_MOVE, pts[0] + (pts[2] - pts[0]) * k, pts[1] + (pts[3] - pts[1]) * k, 0))
        }
        Thread.sleep(150)
        Kit.inst.sendPointerSync(MotionEvent.obtain(t0, SystemClock.uptimeMillis(), MotionEvent.ACTION_UP, pts[2], pts[3], 0))
        Kit.inst.waitForIdleSync()
    }

    // ------------------------------------------------------------------------------------------------- helpers

    private fun resumed(): List<Activity> {
        var r: List<Activity> = emptyList()
        Kit.inst.runOnMainSync { r = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED).toList() }
        return r
    }

    private fun settle(ms: Long) {
        Kit.inst.waitForIdleSync()
        Thread.sleep(ms)
    }

    private fun poll(timeoutMs: Long, cond: () -> Boolean): Boolean {
        val end = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < end) {
            try {
                if (cond()) return true
            } catch (e: Exception) {
                Log.w(TAG, "poll: $e")
            }
            Thread.sleep(300)
        }
        return false
    }

    private fun note(key: String, value: Any?) {
        notes.put(JSONObject().put("t", SystemClock.elapsedRealtime()).put(key, value?.toString() ?: "null"))
        Log.i(TAG, "$key: $value")
    }

    /** the store raw: the whole display (status bar in demo mode, set by capture.sh) */
    private fun shot(id: String) {
        val bmp: Bitmap = Kit.inst.uiAutomation.takeScreenshot() ?: throw AssertionError("no screenshot")
        FileOutputStream(File(out, "$id.png")).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        note("shot", "$id ${bmp.width}x${bmp.height}")
    }

    private var stepNo = 0
    private fun step(name: String) {
        stepNo++
        try {
            val bmp: Bitmap = Kit.inst.uiAutomation.takeScreenshot() ?: return
            val f = File(diag, "${notes.optJSONObject(0)?.optString("screen")}-$lang-%02d-$name.png".format(stepNo))
            FileOutputStream(f).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        } catch (e: Exception) {
            Log.w(TAG, "step shot $name: $e")
        }
    }

    private fun roots(): List<AccessibilityNodeInfo> {
        val ua = Kit.inst.uiAutomation
        val info = ua.serviceInfo
        val want = AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
        if (info != null && (info.flags and want) != want) {
            info.flags = info.flags or want
            ua.serviceInfo = info
        }
        val r = ArrayList<AccessibilityNodeInfo>()
        try {
            ua.windows.mapNotNullTo(r) { it.root }
        } catch (e: Exception) {
            Log.w(TAG, "windows: $e")
        }
        ua.rootInActiveWindow?.let { r += it }
        return r
    }

    private fun nodes(tag: String): List<AccessibilityNodeInfo> {
        val hits = ArrayList<AccessibilityNodeInfo>()
        // the signature sheet is a ModalBottomSheet: its own window, where the test tags are not exposed as resource
        // ids (run 50246064542), so its controls are also found by their label (editor-chrome strings, EN / AR)
        val alt = SHEET_LABELS[tag]?.let { if (ar) it.second else it.first }
        fun walk(n: AccessibilityNodeInfo?, depth: Int) {
            if (n == null || depth > 90) return
            if (n.viewIdResourceName == tag ||
                (alt != null && (n.contentDescription?.toString() == alt || n.text?.toString() == alt))) hits += n
            for (i in 0 until n.childCount) walk(n.getChild(i), depth + 1)
        }
        for (root in roots()) walk(root, 0)
        return hits.distinctBy { val b = Rect(); it.getBoundsInScreen(b); b.toShortString() }
    }

    private fun node(tag: String): AccessibilityNodeInfo? = nodes(tag).firstOrNull()

    private fun waitNode(tag: String, timeoutMs: Long): AccessibilityNodeInfo {
        var n: AccessibilityNodeInfo? = null
        if (!poll(timeoutMs) { n = node(tag); n != null }) throw AssertionError("$tag not on screen in ${timeoutMs / 1000} s")
        return n!!
    }

    /** a real tap on the centre of the control [tag] */
    private fun click(tag: String) {
        val n = waitNode(tag, 15_000)
        val b = Rect()
        n.getBoundsInScreen(b)
        val t = SystemClock.uptimeMillis()
        Kit.inst.sendPointerSync(MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, b.exactCenterX(), b.exactCenterY(), 0))
        Kit.inst.sendPointerSync(MotionEvent.obtain(t, t + 80, MotionEvent.ACTION_UP, b.exactCenterX(), b.exactCenterY(), 0))
        note("tap", "$tag ${b.toShortString()}")
        Kit.inst.waitForIdleSync()
    }

    private fun label(n: AccessibilityNodeInfo): String {
        val parts = ArrayList<String>()
        fun walk(x: AccessibilityNodeInfo?, depth: Int) {
            if (x == null || depth > 6) return
            x.text?.let { parts += it.toString() }
            x.contentDescription?.let { parts += it.toString() }
            for (i in 0 until x.childCount) walk(x.getChild(i), depth + 1)
        }
        walk(n, 0)
        return parts.joinToString(" | ")
    }

    private fun tree(): String {
        val sb = StringBuilder()
        fun walk(n: AccessibilityNodeInfo?, depth: Int) {
            if (n == null || depth > 60) return
            val b = Rect()
            n.getBoundsInScreen(b)
            sb.append("  ".repeat(depth)).append(n.className).append(" id=").append(n.viewIdResourceName)
                .append(" text=").append(n.text).append(" desc=").append(n.contentDescription).append(' ')
                .append(b.toShortString()).append('\n')
            for (i in 0 until n.childCount) walk(n.getChild(i), depth + 1)
        }
        for (root in roots()) walk(root, 0)
        return sb.toString()
    }

    companion object {
        /** tag -> (EN, AR) label of the signature sheet's controls (xrc_sig_canvas, xrc_sig_insert) */
        private val SHEET_LABELS = mapOf(
            "xr-sig-canvas" to ("Draw your signature here" to "ارسم توقيعك هنا"),
            "xr-sig-insert" to ("Insert signature" to "إدراج التوقيع"),
        )

        private const val TAG = "XrStoreShots"

        /** where the page point (PDF points, top-left origin) is, as fractions of the WebView (Doc.tap) */
        private const val PAGE_MAP = "var a=window.Asc&&Asc.editor;if(!a||!a.getDocumentRenderer)return JSON.stringify({err:'no pdf editor'});" +
            "var v=a.getDocumentRenderer(),pg=0;var det=v.getPageLikeDetector(pg),rp=(AscCommon.AscBrowser&&AscCommon.AscBrowser.retinaPixelRatio)||1;" +
            "var cv=v.canvas.getBoundingClientRect(),W=v.file.pages[pg].W,sc=(det.w/rp)/W,pl=cv.left+det.x/rp,pt=cv.top+det.y/rp;" +
            "var fe=window.frameElement,fr=fe?fe.getBoundingClientRect():{left:0,top:0};" +
            "var tw=window.top.innerWidth,th=window.top.innerHeight;" +
            "function at(x,y){var X=fr.left+pl+x*sc,Y=fr.top+pt+y*sc;return {fx:X/tw,fy:Y/th," +
            "inView:X>=fr.left+cv.left&&X<=fr.left+cv.right&&Y>=fr.top+cv.top&&Y<=fr.top+cv.bottom};}"

        /** a form field's centre (fractions of the WebView), the field being edited and its value */
        const val PDF_FIELD = PAGE_MAP + "var name=%NAME%,doc=a.getPDFDoc(),o={};var act=doc.activeForm;" +
            "o.active=act?act.GetFullName():'';var f=doc.widgets.filter(function(x){return x.GetFullName()===name;})[0];" +
            "if(!f){o.err='no field '+name;return JSON.stringify(o);}var r=f.GetRect();var p=at((r[0]+r[2])/2,(r[1]+r[3])/2);" +
            "o.fx=p.fx;o.fy=p.fy;o.inView=p.inView;o.value=String(f.GetValue());return JSON.stringify(o);"

        const val PDF_POINT = PAGE_MAP + "return JSON.stringify(at(%X%,%Y%));"

        /**
         * When the page's foot is out of view (a tablet): the viewer's zoom (setZoom) and page position
         * (navigateToPage) so the form fills the view - the band from y = 170 pt (the first label) to 668 pt (the
         * signature box's foot) as tall as the view, but never wider than the view (a portrait tablet: the page's
         * width fitted, then as much of the page above the band as fits; review of run 50273816092: tablet7 cut the
         * right-to-left form's start); checked afterwards (the page not cut at the sides, the name field and the
         * signature box's centre in view), else the editor's own Fit to page.
         */
        const val PDF_FRAME = "var a=window.Asc&&Asc.editor;if(!a||!a.getDocumentRenderer)return 'no pdf editor';" +
            "var v=a.getDocumentRenderer(),rp=(AscCommon.AscBrowser&&AscCommon.AscBrowser.retinaPixelRatio)||1;" +
            "function m(){var det=v.getPageLikeDetector(0),cv=v.canvas.getBoundingClientRect(),W=v.file.pages[0].W;" +
            "return {sc:(det.w/rp)/W,top:det.y/rp,left:det.x/rp,pw:det.w/rp,h:cv.height,w:cv.width,W:W};}" +
            "function seen(y){var k=m(),p=k.top+y*k.sc;return p>=0&&p<=k.h;}" +
            "function fit(why){if(a.zoomFitToPage){a.zoomFitToPage();return 'zoomFitToPage ('+why+')';}return 'no zoomFitToPage ('+why+')';}" +
            "if(seen(842))return 'fits';if(!v.setZoom||!v.navigateToPage)return fit('no setZoom');" +
            "var Y1=170,Y2=668,k0=m(),log=[];var zh=k0.h/(Y2-Y1),zw=0.96*k0.w/k0.W,z=Math.min(zh,zw);" +
            "try{v.setZoom(v.zoom*z/k0.sc);var k1=m();var T=zw<zh?Math.max(0,Y2-k1.h/k1.sc):Y1;" +
            "var y=T*k1.sc;for(var i=0;i<4;i++){v.navigateToPage(0,y);var k=m(),off=k.top+T*k.sc;log.push(Math.round(off));" +
            "if(Math.abs(off)<6)break;y=y+off;}}catch(e){return fit('error '+e);}" +
            "var kf=m();if(kf.left<-4||kf.left+kf.pw>kf.w+4)return fit('cut at the sides: '+Math.round(kf.left)+','+Math.round(kf.left+kf.pw)+' of '+Math.round(kf.w));" +
            "if(!(seen(198)&&seen(448)&&seen(640)))return fit('frame missed: '+log.join(','));" +
            "return 'framed zoom '+Math.round(v.zoom*100)+'% from y '+Math.round(T)+' offsets '+log.join(',');"

        /** the selected picture (the inserted signature): its centre in page points and as WebView fractions */
        private const val SEL = "var c=a.getPDFDoc().GetController(),s=(c&&c.selectedObjects)||[],o=s[s.length-1];" +
            "if(!o||!o.spPr||!o.spPr.xfrm)return JSON.stringify({err:'no selection'});var x=o.spPr.xfrm,k=72/25.4;"
        const val PDF_SELECTED = PAGE_MAP + SEL +
            "var px=(x.offX+x.extX/2)*k,py=(x.offY+x.extY/2)*k,p=at(px,py);p.px=px;p.py=py;return JSON.stringify(p);"

        /** moves the selected picture's centre to page point (%X%, %Y%) as one undo step (the editor's own calls) */
        const val PDF_MOVE = PAGE_MAP + SEL + "var d=a.getPDFDoc();try{d.StartAction(AscDFH.historydescription_Presentation_SetImageProps);" +
            "x.setOffX(%X%/k-x.extX/2);x.setOffY(%Y%/k-x.extY/2);if(o.recalculate)o.recalculate();d.Recalculate();d.FinalizeAction(true);" +
            "return 'moved';}catch(e){try{d.FinalizeAction(true);}catch(e2){}return 'error '+e;}"

        /** the right-hand settings panel and the active button of its rail (WebView fractions) */
        const val SIDE_PANEL = "var fe=window.frameElement,fr=fe?fe.getBoundingClientRect():{left:0,top:0};" +
            "var tw=window.top.innerWidth,th=window.top.innerHeight,on=/(^|\\s)active(\\s|$)/;" +
            "var pan=document.getElementById('right-menu'),pw=pan?Math.round(pan.getBoundingClientRect().width):0;" +
            "var bs=[].slice.call(document.querySelectorAll('#right-menu .btn-category,#right-menu button[id^=\"id-right-menu\"]'));" +
            "var act=bs.filter(function(b){var r=b.getBoundingClientRect();return r.width>0&&r.height>0&&on.test(b.className);});" +
            "var o={panel:pw,buttons:bs.map(function(b){return b.id+(on.test(b.className)?'*':'');}).join(' ')};" +
            "if(act.length){var r=act[0].getBoundingClientRect();o.fx=(fr.left+r.left+r.width/2)/tw;o.fy=(fr.top+r.top+r.height/2)/th;}" +
            "return JSON.stringify(o);"

        /** the letter's paragraph alignment as the editor holds it (diagnostics: the sample is meant to start right) */
        const val PARA_ALIGN = "var a=window.Asc&&Asc.editor,d=a&&a.WordControl&&a.WordControl.m_oLogicDocument;" +
            "if(!d||!d.Content)return 'no document';var o=[];for(var i=0;i<Math.min(4,d.Content.length);i++){var p=d.Content[i];" +
            "try{var pr=p.Get_CompiledPr2(false).ParaPr;o.push('jc '+pr.Jc+' bidi '+pr.Bidi);}catch(e){o.push('?');}}return o.join('; ');"

        /** the editor frame's focused element (its hidden text input) loses the focus */
        const val BLUR = "var e=document.activeElement,t=e?(e.tagName+'#'+(e.id||'')):'none';if(e&&e.blur)e.blur();" +
            "return 'blurred '+t+' now '+(document.activeElement?document.activeElement.tagName:'none');"

        /** ends the editor's blinking text cursor (its own TargetEnd, as on losing focus) */
        const val HIDE_CARET = "var a=window.Asc&&Asc.editor,dd=a&&a.WordControl&&a.WordControl.m_oDrawingDocument;" +
            "if(!dd||!dd.TargetEnd)return 'no TargetEnd';dd.TargetEnd();var c=document.getElementById('id_target_cursor');" +
            "return 'caret ended'+(c?' ('+getComputedStyle(c).display+')':'');"
    }
}
