package com.xrero.office.matrix

import android.content.Intent
import android.graphics.Rect
import android.view.View
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Until
import org.junit.Test
import java.io.File

/**
 * One matrix cell, the user's path through the real app (matrix/README.md):
 *   launch -> account wall -> test session -> Home -> New (Word, Excel, PowerPoint) -> the editor opens ->
 *   tap the page, Gboard comes up -> type Arabic + English with real key presses (language switch on the keyboard)
 *   -> caret above the keyboard -> Bold -> Back (saves and closes) -> the saved file's text, order, bold and
 *   direction -> reopen -> the text is there -> no crash / ANR.
 * A screenshot is taken at every step (matrix-out/<cell>/cell-NN-*.jpg) and every step's verdict is written to
 * matrix-out/<cell>/cell.json. Arguments: -e cell <id> -e lang en|ar -e kinds word,cell,slide
 */
class MatrixCellTest {

    @Test
    fun cell() {
        Kit.start()
        val cell = Kit.arg("cell", "local")
        val lang = Kit.arg("lang", "en")
        val kinds = Kit.arg("kinds", "word,cell,slide").split(',').map { it.trim() }.filter { it in Names.EXT }
        val rec = Recorder(cell, "cell")
        Recorder.env(rec)
        rec.info("lang", lang)
        rec.info("kinds", kinds.joinToString(","))
        Kit.shell("logcat -c")
        // foldable jobs: run-device.sh serves fold / unfold requests from the emulator console (adb emu fold)
        val flow = CellFlow(rec, lang, fold = Kit.arg("fold", "false") == "true")
        flow.guard("app", "wall") { flow.wall() }
        flow.guard("app", "home") { flow.home() }
        for (k in kinds) flow.guard(k, "flow") { flow.editor(k) }
        flow.crashes()
        rec.done()
    }
}

class CellFlow(private val rec: Recorder, private val lang: String, private val fold: Boolean = false) {
    private val d get() = Kit.device
    private val other = if (lang == "ar") "en" else "ar"

    /** TEST ONLY (-e anr word,cell): the editors whose every attempt gets a scripted foreign ANR dialog (scriptedAnr) */
    private val scripted = Kit.arg("anr", "").split(',').map { it.trim() }.filter { it.isNotEmpty() }.toSet()

    /** a word in each language: the cell's language first, then the other (both typed on Gboard) */
    private fun word(l: String) = if (l == "ar") "سلام" else "hello"

    fun guard(editor: String, what: String, block: () -> Unit) {
        try {
            block()
        } catch (t: Throwable) {
            rec.step(editor, "$what-error", FAIL, "harness error: $t\n" + t.stackTrace.take(6).joinToString("\n"))
        }
    }

    // ------------------------------------------------------------------------------------------------- app screens

    fun wall() {
        val launch = Kit.app.packageManager.getLaunchIntentForPackage(APP)!!
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        Kit.app.startActivity(launch)
        val wall = Kit.waitUntil(30_000, 500) { Kit.dismissForeignAnr(); d.hasObject(By.res("xr-acct-wall")) }
        val home = d.hasObject(By.res("xr-home"))
        Kit.sleep(800)
        rec.step("app", "wall", if (wall && !home) PASS else FAIL,
            "signed out: account wall shown=$wall, Home shown=$home (screen ${Kit.resumedName()})")
        direction("app", "wall-rtl")
    }

    fun home() {
        val i = Intent().setClassName(APP, Names.MAIN).putExtra(Names.TEST_SESSION, true)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        Kit.app.startActivity(i)
        val home = Kit.waitUntil(30_000, 500) { Kit.dismissForeignAnr(); d.hasObject(By.res("xr-home")) }
        Kit.sleep(800)
        rec.step("app", "home", if (home) PASS else FAIL,
            "test session (no xrero.com account): Home shown=$home, wall shown=${d.hasObject(By.res("xr-acct-wall"))}")
        direction("app", "home-rtl")
    }

    /** the activity's layout direction and language match the cell (RTL + Arabic text for ar) */
    private fun direction(editor: String, step: String) {
        val dir = Kit.layoutDirection()
        val texts = Kit.appTexts()
        val arText = texts.count { Kit.hasArabic(it) }
        val rtl = dir == View.LAYOUT_DIRECTION_RTL
        val ok = if (lang == "ar") rtl && arText > 0 else dir == View.LAYOUT_DIRECTION_LTR && arText <= 2
        rec.step(editor, step, if (ok) PASS else FAIL,
            "layoutDirection=${if (rtl) "RTL" else if (dir == -1) "?" else "LTR"}, Arabic labels $arText of ${texts.size}: " +
                texts.take(8).joinToString(" | ").take(300), screenshot = false)
    }

    // ------------------------------------------------------------------------------------------------- one editor

    /** the system killed Gboard's process during a keyboard step (see Kit.gboardDeaths): not the app */
    class GboardDied(msg: String) : Exception(msg)

    private var deathsAtStart = 0

    /** throws [GboardDied] when Gboard's process died since this editor attempt started and [failed] says the step failed */
    private fun checkGboard(failed: Boolean, step: String) {
        if (!failed) return
        val deaths = Kit.gboardDeaths()
        if (deaths.size > deathsAtStart) throw GboardDied("$step: ${deaths.last().trim().takeLast(140)}")
    }

    /**
     * One editor, run once more when ANOTHER app's "isn't responding" dialog came up while it ran and a step of it
     * failed (Recorder.step records such a step INFRA): api34-tablet (run of main 47fad63) had "Pixel Launcher isn't
     * responding" cover Gboard in a cell, and type / caret / keyboard-field FAILED although the app was fine. The first
     * attempt is set aside (cell.json "retired"); when the dialog comes up again in the second attempt, that attempt's
     * FAIL steps recorded at or after the dialog first came up are recorded INFRA (never a PASS; a FAIL before the dialog
     * stays the app's FAIL - Verdicts.infra). The active keyboard's / the WebView's own dialog never counts here
     * (Verdicts NEAR). The app's own crash / ANR is the "app/crash-anr" step, which always FAILs.
     */
    fun editor(kind: String, attempt: Int = 1) {
        val anrsBefore = Kit.foreignAnrs.size
        val attemptStart = rec.now()
        if (editorAttempt(kind, attempt)) return  // already ran once more (Gboard's process was killed)
        val seen = Kit.foreignAnrs.drop(anrsBefore)
        val infraSteps = rec.count(kind, INFRA)
        if ((seen.isEmpty() && infraSteps == 0) || !rec.hasProblems(kind)) return
        val what = (if (seen.isEmpty()) "a dialog the harness could not close" else seen.distinct().joinToString(" | ")).take(400)
        if (attempt == 1) {
            rec.retire(kind, "another app's 'isn't responding' system dialog came up during $kind (${seen.size} closed by " +
                "the harness, $infraSteps step(s) INFRA): $what")
            rec.step(kind, "environment-retry", INFO, "another app's 'isn't responding' system dialog covered the screen " +
                "during $kind and steps failed ($what): this editor's steps so far are set aside (cell.json 'retired') " +
                "and it runs once more with a new document", screenshot = false)
            Kit.sleep(3000)
            Kit.dismissForeignAnr()
            editor(kind, 2)
        } else {
            rec.infra(kind, "another app's 'isn't responding' system dialog came up during the second attempt of $kind " +
                "too ($what)", since = attemptStart)
        }
    }

    /** one attempt at [kind]; true when it already ran the editor once more itself (Gboard's process was killed) */
    private fun editorAttempt(kind: String, attempt: Int): Boolean {
        deathsAtStart = Kit.gboardDeaths().size
        val ext = Names.EXT.getValue(kind)
        Kit.dismissForeignAnr()
        if (Kit.resumedName() != Names.MAIN || !d.hasObject(By.res("xr-home"))) home()
        val since = System.currentTimeMillis()
        val tile = d.wait(Until.findObject(By.res("xr-home-new-$kind")), 10_000)
        var file: File? = null
        var ed: EditorSession? = null
        if (tile == null) {
            rec.step(kind, "new", FAIL, "Home has no New tile xr-home-new-$kind")
        } else {
            tile.click()
            // a New menu (blank / template) when the tile offers one
            d.wait(Until.findObject(By.res("xr-new-menu-blank")), 2500)?.click()
            Kit.waitUntil(25_000) { Kit.resumedName() == Names.EDITOR || Kit.resumedName() == Names.STUB }
            Kit.sleep(1200)
            file = Editors.newestFile(ext, since)
            when (Kit.resumedName()) {
                Names.EDITOR -> {
                    rec.step(kind, "new", PASS, "Home > New opened the editor; new file ${file?.name}")
                    ed = EditorSession(Kit.resumed()!!)
                }
                Names.STUB -> {
                    rec.step(kind, "new", FAIL,
                        "Home > New opened the PLACEHOLDER editor (StubEditorActivity: kind + name only), not the editor " +
                            "engine; the blank was made: ${file?.name} (${file?.length()} B)")
                    d.pressBack()
                    Kit.waitRes("xr-home", 10_000)
                }
                else -> rec.step(kind, "new", FAIL, "nothing opened after New (screen ${Kit.resumedName()})")
            }
        }
        if (file == null) {
            file = Editors.blankFromAssets(kind, lang, "matrix-$kind")
            rec.step(kind, "blank", INFO, "Home made no file: the app's own blank web/templates/$lang/new.$ext copied", screenshot = false)
        }
        if (ed == null) {
            ed = Editors.open(file)
            rec.step(kind, "open-direct", INFO,
                "opened ${file.name} in the app's EditorActivity directly (as Home will once the engine is wired)", screenshot = false)
        }
        if (ed == null) {
            rec.step(kind, "open", FAIL, "the EditorActivity did not come up (screen ${Kit.resumedName()})")
            return false
        }
        if (!openAndCheck(kind, ed)) return false
        if (kind in scripted) scriptedAnr(kind, attempt)
        val expected = try {
            typeAndBold(kind, ed)
        } catch (e: GboardDied) {
            // keyboard-up, whose record ends scriptedAnr's hold, was never recorded: without this the scripted dialog
            // stayed up until the 120 s hold ran out (run 47937270701, attempt 2: Gboard died at 23:06:32, the dialog
            // was closed at 23:08:05, after this Back)
            Kit.holdDismissUntil = 0L
            Editors.closeWithBack(ed)
            if (attempt == 1) {
                rec.retire(kind, "the system killed Gboard's process during $kind (${e.message}); Play services " +
                    "restarts / updates on a fresh image take Gboard with them")
                rec.step(kind, "environment-retry", INFO, "Gboard's process was killed by the system during the " +
                    "keyboard steps (${e.message}): this editor's steps so far are set aside (cell.json 'retired') and " +
                    "it runs once more with a new document", screenshot = false)
                Kit.sleep(5000)  // Gboard's process comes back with the next focus
                editor(kind, 2)
                return true
            }
            rec.step(kind, "type", BLOCKED, "the system killed Gboard's process again during the keyboard steps: ${e.message}")
            return false
        } ?: run { Editors.closeWithBack(ed); return false }
        if (fold && kind == "word") foldAndOpen(kind, ed, expected)
        save(kind, ed, file, expected)
        reopen(kind, file, expected)
        return false
    }

    /**
     * Foldable only: with the typed (unsaved) document open, fold the device to its outer screen, then open it again.
     * EditorActivity handles the size change itself (configChanges), so the same activity must stay up through both,
     * still hold the typed text, and lay the page out for each screen (screenshots). The fold comes from the emulator
     * console (adb emu fold / unfold, served by run-device.sh, asked for through a file in the app's files). A headless
     * emulator answers the console but does not resize its display (run 47590027980): then the app-visible part of a
     * fold, its window becoming the outer screen ([outer], the AVD's folded display region), is made with wm size, and
     * the step says so.
     */
    private fun foldAndOpen(kind: String, ed: EditorSession, expected: String) {
        val outer = Kit.arg("outer", "884x2208")
        val req = File(Kit.app.filesDir, "xr-fold-request.txt")
        var simulated = false
        fun size() = Kit.onMain {
            val c = ed.activity.resources.configuration
            "${c.screenWidthDp}x${c.screenHeightDp}dp"
        }
        fun text(): String {
            val r = ed.jsObj(Js.WORD_READ)
            return if (r.has("err")) "(read failed: ${r.optString("err")})" else r.optString("text")
        }
        fun ask(what: String): Triple<String, Boolean, String> {
            val before = size()
            req.writeText("${System.currentTimeMillis()} $what")
            var how = "adb emu $what"
            var changed = Kit.waitUntil(12_000, 500) { size() != before }
            if (!changed && (what == "fold" || simulated)) {
                Kit.shell(if (what == "fold") "wm size $outer" else "wm size reset")
                simulated = what == "fold"
                how = if (what == "fold") "wm size $outer: the outer screen's size (adb emu fold did not resize this headless emulator)"
                else "wm size reset"
                changed = Kit.waitUntil(15_000, 500) { size() != before }
            }
            Kit.sleep(2500)
            return Triple("$before -> ${size()}", changed, how)
        }
        val open0 = size()
        try {
            val (folded, c1, how1) = ask("fold")
            val alive1 = Kit.resumed() === ed.activity
            val t1 = if (alive1) text() else ""
            val (v1, x1) = Txt.verdict(t1, expected)
            rec.step(kind, "fold", when {
                !c1 -> BLOCKED
                alive1 && v1 == PASS -> PASS
                else -> FAIL
            }, if (!c1) "the screen did not change ($folded) by $how1: not tested"
            else "folded ($how1; $folded): " + (if (alive1) "the same editor is up and holds '${Txt.show(t1)}'$x1"
            else "the editor is gone (screen ${Kit.resumedName()})"))
            if (!c1) return
            val (unfolded, c2, how2) = ask("unfold")
            val alive2 = Kit.resumed() === ed.activity
            val t2 = if (alive2) text() else ""
            val (v2, x2) = Txt.verdict(t2, expected)
            rec.step(kind, "unfold", when {
                alive2 && c2 && v2 == PASS -> PASS
                else -> FAIL
            }, "opened again ($how2; $unfolded, at the start $open0): " + (if (!c2) "the screen did not change back; " else "") +
                (if (alive2) "the same editor is up and holds '${Txt.show(t2)}'$x2" else "the editor is gone (screen ${Kit.resumedName()})"))
        } finally {
            // never leave the device folded for the next steps and cells
            if (simulated) Kit.shell("wm size reset")
            if (size() != open0) {
                req.writeText("${System.currentTimeMillis()} unfold")
                Kit.waitUntil(12_000, 500) { size() == open0 }
            }
        }
    }

    /** waits for the editor and records how it opened; false when the rest cannot run */
    private fun openAndCheck(kind: String, ed: EditorSession): Boolean {
        when (val state = Editors.waitReady(ed)) {
            "ready" -> {
                Kit.sleep(1500)
                val ui = ed.jsObj(Js.UI)
                rec.info("$kind-ui", ui)
                rec.step(kind, "open", PASS, "editor ready in ${ed.openMs()} ms, editor lang=${ed.lang()}, " +
                    "UI direction top=${ui.optString("top")} frame=${ui.optString("frame")} htmlDir=${ui.optString("htmlDir")}, " +
                    "Android input layer loaded=${ui.optBoolean("layer")}")
                val uiRtl = ui.optString("frame") == "rtl" || ui.optString("top") == "rtl" || ui.optString("htmlDir") == "rtl"
                rec.step(kind, "editor-ui-direction", if (uiRtl == (lang == "ar")) PASS else FAIL,
                    "editor interface direction ${if (uiRtl) "RTL" else "LTR"} for a ${lang.uppercase()} phone", screenshot = false)
                return true
            }
            "webview" -> {
                Kit.sleep(800)
                rec.step(kind, "open", BLOCKED,
                    "the app shows its 'Update Android System WebView' screen: this emulator image's WebView (${Kit.webViewVersion()}) " +
                        "is below the editors' minimum; Play updates WebView on real phones")
                Editors.closeWithBack(ed, 15_000)
                return false
            }
            else -> {
                rec.step(kind, "open", FAIL, "editor not ready ($state) after 240 s; engine log: " + ed.log().takeLast(12).joinToString(" | "))
                Editors.closeWithBack(ed, 30_000)
                return false
            }
        }
    }

    /**
     * where a user taps to start typing: the page (Word), a cell (Excel), the title box (PowerPoint: the slide sits
     * at a different height in each template and window, so three points down the middle are tried in turn)
     */
    private fun tapPoints(kind: String, ed: EditorSession): List<Pair<Int, Int>> {
        val r = ed.webRect() ?: return emptyList()
        val pts = when (kind) {
            "word" -> listOf(0.5 to 0.30)
            "cell" -> listOf(0.45 to 0.35)
            else -> listOf(0.5 to 0.42, 0.5 to 0.48, 0.5 to 0.54)
        }
        return pts.map { (fx, fy) -> (r.left + r.width() * fx).toInt() to (r.top + r.height() * fy).toInt() }
    }

    /**
     * Touch -> keyboard, the way a user gets it: a tap, a second tap, a double tap (a spreadsheet opens the cell
     * editor on a double tap, a slide's text box on a tap into the selected box). Last resort (a FAIL):
     * InputMethodManager.showSoftInput. Returns how, or null.
     */
    private fun focus(kind: String, ed: EditorSession): String? {
        val pts = tapPoints(kind, ed)
        for ((x, y) in pts) {
            Kit.dismissForeignAnr()  // a tap on another app's "isn't responding" dialog never reaches the document
            d.click(x, y)
            if (Gboard.waitShown(3500)) return "tap at ($x,$y)"
            Kit.dismissForeignAnr()
            d.click(x, y)
            if (Gboard.waitShown(3500)) return "second tap at ($x,$y)"
            Kit.dismissForeignAnr()
            Kit.doubleTap(x, y)
            if (Gboard.waitShown(3500)) return "double tap at ($x,$y)"
        }
        ed.showKeyboard()
        if (Gboard.waitShown(4000)) return "showSoftInput"
        return null
    }

    /**
     * TEST ONLY (matrix run with -e anr <editors>, matrix.yml input `anr`): another app's "isn't responding" dialog,
     * made on purpose, over the editor just before its keyboard steps - the live path of api34-tablet's launcher dialog
     * (run of main 47fad63), which no run reproduces on demand. The matrix test package's AnrProbe blocks a foreground
     * broadcast in its own process with anr_show_background on (restored as soon as the dialog is up); the harness then
     * leaves the dialog up until keyboard-up is recorded (Kit.holdDismissUntil), so that step FAILS under it and is
     * recorded INFRA; afterwards the harness closes it ("Close app") and the editor's environment retry / Verdicts.infra
     * run as they would for the launcher. The step is INFO when the dialog came up; when it did not, the step FAILS:
     * a run that asked for the scripted dialog and never had it exercised nothing (run 47928705571: the Kotlin probe
     * died before it could block, the step was INFO and the matrix job went green without the INFRA path).
     */
    private fun scriptedAnr(kind: String, attempt: Int) {
        val before = Kit.shell("settings get secure anr_show_background").trim()
        Kit.holdDismissUntil = android.os.SystemClock.elapsedRealtime() + 120_000
        Kit.shell("settings put secure anr_show_background 1")
        val t0 = rec.now()
        // FLAG_RECEIVER_FOREGROUND (10 s limit) | FLAG_INCLUDE_STOPPED_PACKAGES (the test package was never launched)
        val sent = Kit.shell("am broadcast -f 0x10000020 -n com.xrero.office.matrix/.AnrProbe --el ms 90000").trim()
        var dialog: String? = null
        // (Kit.waitUntil's dismissal of other apps' dialogs does nothing while the hold is on)
        Kit.waitUntil(40_000, 500) { dialog = Kit.systemDialog()?.takeIf { it.contains("Matrix ANR probe") }; dialog != null }
        Kit.shell(if (before == "null" || before.isEmpty()) "settings delete secure anr_show_background"
        else "settings put secure anr_show_background $before")
        if (dialog == null) Kit.holdDismissUntil = 0L
        rec.step(kind, "scripted-anr", if (dialog != null) INFO else FAIL, "TEST ONLY (-e anr), attempt $attempt: " +
            (if (dialog != null)
                "another app's dialog '$dialog' is up ${rec.now() - t0} ms after the probe's broadcast; the harness " +
                    "leaves it up until keyboard-up is recorded, then closes it"
            else "no 'Matrix ANR probe' dialog after ${rec.now() - t0} ms (broadcast: ${sent.take(200)}; on screen: " +
                "${Kit.systemDialog()}) - the dismiss / INFRA path was NOT exercised, so this run is no evidence of it " +
                "(see 'ANR in' / 'AndroidRuntime' for com.xrero.office.matrix:anrprobe in the logcat); this attempt " +
                "runs without it") + "; anr_show_background was '$before'")
    }

    /** types the two words (+ Enters and a last line in Word), bolds, returns the text the file must hold */
    private fun typeAndBold(kind: String, ed: EditorSession): String? {
        val how = focus(kind, ed)
        checkGboard(how == null, "keyboard-up")
        val kbTop = Gboard.top()
        val held = Kit.holdDismissUntil > 0L
        rec.step(kind, "keyboard-up", when {
            how == null -> FAIL
            how == "showSoftInput" -> FAIL
            kind == "word" && how.startsWith("double") -> FAIL  // a double tap selects a word in a document
            else -> PASS
        }, if (how == null) "Gboard did not come up (tap, second tap, double tap, showSoftInput)"
        else "Gboard up after: $how; keyboard top y=$kbTop; layout ${Gboard.language()}" +
            (if (how == "showSoftInput") " (a tap on the document did not bring up the keyboard)" else "") +
            "; EditorInfo: ${Kit.editorInfo()}")
        if (held) Kit.holdDismissUntil = 0L  // the scripted dialog (scriptedAnr) may be closed from now on
        if (how == null) return null

        val w1 = word(lang)
        val w2 = word(other)
        val problems = ArrayList<String>()
        // the keyboard went away between the check and the typing: say why (Gboard's process can die while Play
        // services restart on a fresh image) and bring it back with the same touch before typing
        if (!Gboard.waitShown(1500)) {
            val died = Kit.shell("logcat -d -s ActivityManager:I").lines()
                .lastOrNull { it.contains("com.google.android.inputmethod.latin") && it.contains("has died") }
            val again = focus(kind, ed)
            rec.info("$kind-keyboard-again", "the keyboard was gone before typing" +
                (if (died != null) " (Gboard's process died: ${died.trim().takeLast(120)})" else "") + "; back after: $again")
        }
        // Word: the editor's input events of each word, attached when the text comes out wrong (run 47597441806:
        // 4 taps on 'سلام' gave 'سلاام' once, with nothing to tell the keyboard's part from the editor's)
        val trace = kind == "word"
        val events = ArrayList<String>()
        if (!Gboard.switchTo(lang)) problems += "could not switch the keyboard to $lang (layout ${Gboard.language()})"
        if (trace) ed.jsText(Js.EVENTS_ON)
        Gboard.type("$w1 ")?.let { problems += it }
        if (trace) events += ed.jsText(Js.EVENTS_READ)
        if (!Gboard.switchTo(other)) problems += "could not switch the keyboard to $other (layout ${Gboard.language()})"
        if (trace) ed.jsText(Js.EVENTS_ON)
        Gboard.type("$w2 ")?.let { problems += it }
        if (trace) events += ed.jsText(Js.EVENTS_READ)
        var expected = "$w1 $w2"
        if (kind == "word") {
            // typing-safety gate (CLAUDE.md / plan 7.3): 5 x Enter, then one more line
            Gboard.type("\n\n\n\n\n")?.let { problems += it }
            val last = if (Gboard.language() == "ar") "كتاب" else "end"
            Gboard.type(last)?.let { problems += it }
            Gboard.type(" ")?.let { problems += it }
            expected = "$w1 $w2\n\n\n\n\n$last"
        }
        Kit.sleep(900)
        checkGboard(problems.isNotEmpty(), "type")
        val live = if (kind == "word") ed.jsObj(Js.WORD_READ) else null
        val liveText = live?.optString("text")
        val v = if (live != null && liveText != null && !live.has("err")) Txt.verdict(liveText, expected) else null
        if (trace && v != null && v.first != PASS && events.isNotEmpty())
            rec.attach("$kind-type-events.json", events.joinToString(",", "{\"words\":[", "]}") {
                if (it.startsWith("[")) it else org.json.JSONObject.quote(it)
            })
        rec.step(kind, "type", when {
            problems.isNotEmpty() -> FAIL
            v != null -> v.first
            else -> INFO
        }, "typed on Gboard '${Txt.show(expected)}'" + (if (problems.isNotEmpty()) "; keyboard problems: $problems" else "") +
            (if (live != null) "; editor now holds '${Txt.show(liveText ?: "")}'${v?.second ?: ""} " +
                "(composition open=${live.optBoolean("comp")}, paragraph RTL=${live.opt("rtl")}, read ${live.optString("via")}${live.optString("err")})"
            else "; (cell / slide text is checked in the saved file)"))

        // the caret must be on screen above the keyboard
        val why = StringBuilder()
        val caret = ed.caretOnScreen(why)
        val top = Gboard.top()
        checkGboard(top == null, "caret")
        val ok = caret != null && top != null && caret.bottom <= top && caret.top >= 0
        rec.step(kind, "caret", when {
            caret == null && kind == "cell" -> INFO
            ok -> PASS
            else -> FAIL
        }, "caret ${caret ?: "not found"}, keyboard top y=$top; $why")

        if (kind == "cell") {
            // Gboard's Enter must commit the cell and move to the cell below (as Excel and the iOS app do). Then the
            // typed cell is selected again by its name: a tap at the same point can hit another cell (the sheet
            // moves when the keyboard goes down), and the Name box's Go to does nothing while a cell is being edited.
            val before = ed.jsObj(Js.CELL_STATE)
            val name = before.optString("name", "?")
            val validName = Regex("^[A-Z]{1,3}[0-9]{1,7}$").matches(name)
            val pressed = Gboard.press("enter")
            if (!pressed) d.pressEnter()
            Kit.sleep(900)
            val after = ed.jsObj(Js.CELL_STATE)
            val committed = after.opt("edit") == false
            val moved = validName && after.optString("name") != name
            rec.step(kind, "enter", when {
                !validName -> INFO
                pressed && committed && moved -> PASS
                else -> FAIL
            }, "Gboard's Enter" + (if (pressed) "" else " (no Enter key found on Gboard: a key event instead)") +
                " in $name (editing=${before.opt("edit")}): after it the active cell is ${after.optString("name")}, editing=${after.opt("edit")}" +
                (if (validName && !(committed && moved)) "; want the edit committed and the cell below selected: Enter did nothing" else "") +
                (if (!validName) "; the active cell's name could not be read (${before})" else ""))
            val closed = if (after.opt("edit") == true) ed.jsText(Js.CELL_CLOSE_EDITOR) else "-"
            Kit.sleep(400)
            val go = if (validName) ed.jsText(Js.cellGo(name)) else "no cell name ($name)"
            Kit.sleep(500)
            val now = ed.jsObj(Js.CELL_STATE).optString("name")
            if (!validName || now != name) tapPoints(kind, ed).firstOrNull()?.let { (x, y) -> d.click(x, y) }
            rec.info("cell-select", "typed in $name; cell editor closed by the harness: $closed; selected again: $go -> $now")
            Kit.sleep(900)
        } else {
            val sel = ed.jsText(Js.END_COMPOSITION) + " / select all: " + ed.jsText(Js.SELECT_ALL)
            rec.info("$kind-select", sel)
            Kit.sleep(500)
        }
        // the app's own Bold: the selection toolbar's (xr-sel-bold) once the selection is reported, else in Word the
        // format sheet's (Aa xr-bar-format > xr-fmt-bold, closed with Done); the editor's command only when the build
        // has neither
        var button: Pair<String, Rect>? = null
        Kit.waitUntil(2500, 250) { boldButton().also { button = it } != null }
        var sheet = false
        if (button == null && kind == "word") {
            nodeByRes("xr-bar-format")?.let { aa ->
                d.click(aa.centerX(), aa.centerY())
                sheet = true
                Kit.waitUntil(5000, 250) { boldButton().also { button = it } != null }
            }
        }
        val b = button
        val via = if (b != null) {
            d.click(b.second.centerX(), b.second.centerY())
            Kit.sleep(600)
            if (sheet) {
                rec.shot("$kind-format-sheet")
                nodeByRes("xr-fmt-done")?.let { d.click(it.centerX(), it.centerY()) }
                Kit.sleep(700)
                // the large-screen popover is a popup window: its test tags are not resource ids, and the bar's "Done"
                // next to it is the reading-mode switch. Back closes the sheet / popover, only when the same Bold
                // button is still there (the selection toolbar's Bold may show up once the sheet is gone).
                if (boldButton()?.second == b.second) {
                    d.pressBack()
                    Kit.sleep(700)
                }
            }
            "the app's own Bold button (${if (sheet) "Aa > " else ""}'${b.first}' at ${b.second})"
        } else {
            val r = ed.jsText(if (kind == "cell") Js.CELL_BOLD else Js.BOLD_ON)
            "no Bold button on screen (native format bar not wired in this build): the editor's bold command ($r)"
        }
        Kit.sleep(900)
        rec.step(kind, "bold", INFO, "select ${if (kind == "cell") "the cell" else "all"}, Bold via $via")
        return expected
    }

    /** a visible native node of the app by its resource id (Compose test tag), read without UiAutomator's By */
    private fun nodeByRes(res: String): Rect? = try {
        Tree.roots(APP).flatMap { Tree.nodes(it) }.firstOrNull { it.isVisibleToUser && it.viewIdResourceName == res }
            ?.let { Tree.bounds(it) }
    } catch (e: Exception) {
        null
    }

    /** a Bold control of the app's own (native format bar / selection toolbar), read from its native views */
    private fun boldButton(): Pair<String, Rect>? = try {
        Tree.roots(APP).flatMap { Tree.nodes(it) }.firstOrNull { n ->
            val l = ((n.contentDescription ?: "").toString() + " " + (n.text ?: "").toString()).trim()
            val res = n.viewIdResourceName ?: ""
            n.isVisibleToUser && (Regex("^(Bold|غامق|عريض)\\b", RegexOption.IGNORE_CASE).containsMatchIn(l) ||
                res.contains("btn-bold") || res.endsWith("-bold") || res.contains("fmt-bold"))
        }?.let { n -> (Tree.label(n).ifEmpty { n.viewIdResourceName ?: "?" }) to Tree.bounds(n) }
    } catch (e: Exception) {
        null
    }

    /** Back saves and closes; then the saved file's text, order, bold and direction */
    private fun save(kind: String, ed: EditorSession, file: File, expected: String) {
        val size0 = file.length()
        val time0 = file.lastModified()
        val presses = Editors.closeWithBack(ed)
        val written = Kit.waitUntil(30_000) { file.lastModified() != time0 || file.length() != size0 }
        rec.step(kind, "save", if (presses >= 0 && written) PASS else FAIL,
            "Back x$presses ${if (presses >= 0) "closed the editor" else "did NOT close the editor"}; " +
                "file ${file.name} ${if (written) "rewritten" else "NOT rewritten"} ($size0 -> ${file.length()} B); screen ${Kit.resumedName()}")
        if (!written) return
        try {
            file.copyTo(File(rec.dir, "$kind-saved.${file.extension}"), overwrite = true)  // evidence next to the results
        } catch (e: Exception) {
        }
        val saved = Ooxml.read(file, kind)
        rec.info("$kind-saved", saved.toString())
        val got = if (kind == "word") saved.text else saved.paragraphs.joinToString(" ")
        val v = Txt.verdict(got, expected)
        rec.step(kind, "saved-text", v.first,
            "saved text '${Txt.show(Txt.norm(got))}' vs typed '${Txt.show(expected)}'${v.second} (logical order: the " +
                "${lang.uppercase()} word first)" +
                (Regex("lineBreaks=([1-9][0-9]*)").find(saved.note)?.let { "; ${it.groupValues[1]} Enter(s) saved as a line break <w:br/> inside a paragraph, not a new paragraph" } ?: ""),
            screenshot = false)
        val ours = saved.runs.filter { r -> expected.split(' ', '\n').any { w -> w.isNotBlank() && r.text.contains(w, ignoreCase = true) } } // ignoreCase: 'Hello', the sentence capital
        val bold = ours.isNotEmpty() && ours.all { it.bold }
        val arabicCs = ours.filter { Kit.hasArabic(it.text) }
        rec.step(kind, "saved-bold", if (bold) PASS else FAIL,
            "runs with the typed text: $ours" + (if (kind == "word" && arabicCs.isNotEmpty())
                "; Arabic runs carry w:bCs (complex-script bold, what Word draws for Arabic): ${arabicCs.all { it.boldCs }}" else ""),
            screenshot = false)
        if (kind == "word" && arabicCs.isNotEmpty() && arabicCs.any { !it.boldCs }) {
            rec.step(kind, "saved-bold-cs", FAIL,
                "Arabic text is saved with w:b but without w:bCs: Microsoft Word shows complex-script (Arabic) text bold only " +
                    "with w:bCs, so the Arabic word is NOT bold in Word: $arabicCs", screenshot = false)
        }
        val wantRtl = lang == "ar"
        rec.step(kind, "saved-direction", if (saved.rtl == wantRtl) PASS else if (saved.rtl == null) INFO else FAIL,
            "saved ${if (kind == "cell") "sheet" else "paragraph"} right-to-left=${saved.rtl} for a ${lang.uppercase()} blank (${saved.note})",
            screenshot = false)
    }

    private fun reopen(kind: String, file: File, expected: String) {
        val ed = Editors.open(file)
        if (ed == null) {
            rec.step(kind, "reopen", FAIL, "the editor did not come up again")
            return
        }
        val state = Editors.waitReady(ed)
        Kit.sleep(1500)
        if (state != "ready") {
            rec.step(kind, "reopen", FAIL, "reopened editor not ready ($state); log: " + ed.log().takeLast(8).joinToString(" | "))
            Editors.closeWithBack(ed, 30_000)
            return
        }
        if (kind == "word") {
            val r = ed.jsObj(Js.WORD_READ)
            val v = Txt.verdict(r.optString("text"), expected)
            rec.step(kind, "reopen", v.first, "reopened in ${ed.openMs()} ms; the editor holds '${Txt.show(r.optString("text"))}'${v.second}${r.optString("err")}")
        } else {
            rec.step(kind, "reopen", INFO, "reopened in ${ed.openMs()} ms (the text and bold are on the screenshot; the file check above is the verdict)")
        }
        d.pressBack()
        Kit.waitUntil(20_000) { ed.gone() }
        if (!ed.gone()) Editors.closeWithBack(ed, 30_000)
    }

    /** the app process stayed up (this instrumentation runs in it) and logcat has no crash / ANR / renderer death */
    fun crashes() {
        val log = Kit.shell("logcat -d -v threadtime")
        val lines = log.lines()
        // the app's processes only (com.xrero.office, com.xrero.office:<name>), never another package that starts with
        // the same letters (the matrix test package's scripted ANR probe is com.xrero.office.matrix:anrprobe)
        val ownProcess = Regex("Process: " + Regex.escape(APP) + "(?![.\\w])")
        val ownAnr = Regex("ANR in " + Regex.escape(APP) + "(?![.\\w])")
        val fatal = lines.indices.filter { lines[it].contains("FATAL EXCEPTION") }
            .filter { i -> (i..minOf(i + 3, lines.size - 1)).any { ownProcess.containsMatchIn(lines[it]) } }
        val anr = lines.filter { ownAnr.containsMatchIn(it) }
        // a renderer that died under an open document: the app is told (onRenderProcessGone) and logs it
        val renderer = lines.filter { it.contains("web renderer ended") }
        // Chromium's line for a renderer that exits AFTER its WebView was destroyed (every editor close on WebView
        // 124+, API 35/36 images); the app is not told and nothing is shown: recorded, not a failure
        val teardown = lines.filter { Regex("Renderer process .* crash detected", RegexOption.IGNORE_CASE).containsMatchIn(it) }
        val ok = fatal.isEmpty() && anr.isEmpty() && renderer.isEmpty()
        rec.attach("logcat.txt", log)
        rec.step("app", "crash-anr", if (ok) PASS else FAIL,
            "app crashes ${fatal.size}, ANRs ${anr.size}, WebView renderer deaths under an open document ${renderer.size}" +
                (if (!ok) ": " + (fatal.map { lines.getOrElse(it + 2) { "" } } + anr + renderer).take(5).joinToString(" | ") else "") +
                (if (teardown.isNotEmpty()) "; renderer exits after an editor closed (Chromium log only): ${teardown.size}" else ""),
            screenshot = false)
        if (Kit.foreignAnrs.isNotEmpty()) {
            rec.info("other-app-anr", "the harness closed ${Kit.foreignAnrs.size} 'isn't responding' system dialog(s) of " +
                "other apps (INFRA, not the app): " + Kit.foreignAnrs.distinct().joinToString(" | "))
        }
        if (Kit.nearAnrs.isNotEmpty()) {
            rec.info("keyboard-webview-anr", "the harness pressed Wait on ${Kit.nearAnrs.size} 'isn't responding' dialog(s) " +
                "of the active keyboard / the WebView (the steps under them stay FAIL - the app's input connection can be " +
                "what hangs them): " + Kit.nearAnrs.distinct().joinToString(" | "))
        }
    }
}
