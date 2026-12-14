package com.xrero.office.engine

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.ClipData
import android.content.ClipboardManager
import android.content.res.Configuration
import android.graphics.Rect
import android.os.SystemClock
import android.util.Log
import android.view.InputDevice
import android.view.MotionEvent
import android.view.Surface
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.xrero.office.bridge.WebViewSupport
import com.xrero.office.editor.OfficeKind
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.FixMethodOrder
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.MethodSorters
import java.io.File
import java.util.Locale
import java.util.zip.ZipFile

/**
 * Copy, Cut and Paste reach the SYSTEM clipboard (F-004, F-012), read back here with ClipboardManager, in Word, Excel,
 * PowerPoint and PDF text, English and Arabic:
 *  - the native selection toolbar's Copy / Cut: exactly its call (EditorChromeController.editMenu ->
 *    evaluateJavascript "__xrEditMenu('copy' | 'cut')"), which gives the page no user activation;
 *  - the editors' own ribbon Copy (#id-toolbar-btn-copy): a real tap through the input system (a user activation);
 *  - Paste of Xrero's own copy (full formatting: "internal") and of another app's text ("text"), through the app's
 *    own Paste (EditorEngine.paste: the clipboard read on that call, then __xrPaste);
 *  - Word: a real finger long press on the text -> the floating selection toolbar (editMenu) -> a real tap on its Copy.
 * Each copy first puts a sentinel on the clipboard; the step passes when the clipboard then holds exactly the text the
 * engine itself copied (sdkjs' LastCopyBinary, the data it handed to navigator.clipboard.write) - non-empty and
 * holding the words that were selected. A Cut must remove the text AND leave it on the clipboard. The documents are
 * saved and kept (xr-clip-*.docx/xlsx/pptx) for scripts/engine/check_engine.py. PDF text must also read in reading
 * order (the fixture's first line); in Arabic that step is a known failure of the shared sdkjs, ledger F-031 (see pdf()).
 * Every step is recorded in engine-out/engine-results-clipboard.json; a test fails at its end with every failed step
 * (a known failure that passes counts as failed).
 */
@RunWith(AndroidJUnit4::class)
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class ClipboardTest {

    private val support by lazy { WebViewSupport.check(Kit.app) }

    @Before
    fun webViewCanRunTheEditor() {
        Results.name = "clipboard"
        Results.put("webview", support.describe())
        assumeTrue("editor needs ${WebViewSupport.MIN_MAJOR}+: ${support.describe()}", support.usable)
        // every test starts in the device's natural orientation, whatever the suite before it left (EngineSpikeTest#g)
        Kit.rotate(Surface.ROTATION_0)
    }

    // ------------------------------------------------------------------------------------------------ the tests

    @Test fun a_wordEnglish() = textEditor(OfficeKind.WORD, "en")
    @Test fun b_wordArabic() = textEditor(OfficeKind.WORD, "ar")
    @Test fun c_cellEnglish() = cells("en")
    @Test fun d_cellArabic() = cells("ar")
    @Test fun e_slideEnglish() = textEditor(OfficeKind.SLIDE, "en")
    @Test fun f_slideArabic() = textEditor(OfficeKind.SLIDE, "ar")
    @Test fun g_pdfEnglish() = pdf("report_en.pdf", "en")
    @Test fun h_pdfArabic() = pdf("ar_letter.pdf", "ar")
    @Test fun i_longPressWordEnglish() = longPress("en")
    @Test fun j_longPressWordArabic() = longPress("ar")
    // F-041: the same long press while the page is busy when the finger goes down (a long task of BUSY_MS at touch-down,
    // as the CI tablet's stalled UI thread gave it in runs 47897201732 and 49163840054): the engine's touch manager
    // times its 750 ms between its own handlers, so it sees about 1300 - BUSY_MS ms and takes the press for a tap
    @Test fun k_longPressWordEnglishBusyPage() = longPress("en", BUSY_MS)
    @Test fun l_longPressWordArabicBusyPage() = longPress("ar", BUSY_MS)

    /**
     * Word / PowerPoint: type the marker (the engine's own input: asc_enterText - in a blank presentation it goes into
     * the empty title), Select All, then toolbar Copy, Paste (internal), toolbar Cut, Paste (internal), ribbon Copy,
     * another app's text pasted at the end, save.
     */
    private fun textEditor(kind: OfficeKind, lang: String) {
        val case = "${kind.doctype}_$lang"
        val s = Steps(case)
        val marker = MARKER.getValue(lang)
        Kit.open(Kit.blank(kind, lang, "xr-clip-$case"), lang).use { d ->
            d.waitReady()
            Thread.sleep(1_500)
            d.js("var a=window.__xrApi;return String(a.asc_enterText(${cps(marker)}));")
            s.check("typed", squash(text(d, kind)).contains(squash(marker)), "document text ${q(text(d, kind))}")

            selectAll(d)
            s.copy(d, "menuCopy", marker) { d.js("return __xrEditMenu('copy');").toString() }

            d.js(END)
            s.paste(d, "pasteOwn", "internal")
            s.check("pasteOwnText", count(text(d, kind), marker) >= 2, "document text ${q(text(d, kind))}")

            selectAll(d)
            val before = text(d, kind)
            s.copy(d, "menuCut", marker) { d.js("return __xrEditMenu('cut');").toString() }
            waitSoft(3_000) { squash(text(d, kind)).isEmpty() }
            s.check("cutRemoved", squash(text(d, kind)).isEmpty(), "before ${q(before)} after ${q(text(d, kind))}")

            s.paste(d, "pasteCut", "internal")
            s.check("pasteCutText", count(text(d, kind), marker) >= 2, "document text ${q(text(d, kind))}")

            selectAll(d)
            s.copy(d, "ribbonCopy", marker) { ribbonCopy(d, s, required = true) }
            Kit.screenshot("clip-$case-ribbon")

            d.js(END)
            s.outside(d, OUTSIDE)
            s.check("outsideText", squash(text(d, kind)).contains(squash(OUTSIDE)), "document text ${q(text(d, kind))}")

            d.save()
            val saved = d.keepFile("xr-clip-$case.${kind.extension}")
            s.saved(saved, listOf(marker, OUTSIDE))
            Kit.screenshot("clip-$case")
            leave(d, s)
        }
        s.finish()
    }

    /**
     * Excel: another app's text pasted into A1 (the paste a user makes from another app), A1 copied with the toolbar
     * Copy and pasted into C3 (internal), C3 cut with the toolbar Cut and pasted into E5, A1 copied with the ribbon.
     */
    private fun cells(lang: String) {
        val case = "cell_$lang"
        val s = Steps(case)
        val marker = MARKER.getValue(lang)
        Kit.open(Kit.blank(OfficeKind.CELL, lang, "xr-clip-$case"), lang).use { d ->
            d.waitReady()
            Thread.sleep(1_500)
            s.outside(d, marker)
            waitSoft(5_000) { cell(d, "A1") == marker }
            s.check("A1", cell(d, "A1") == marker, "A1 ${q(cell(d, "A1"))}")

            d.js("__xrApi.asc_findCell('A1');return 'ok';")
            s.copy(d, "menuCopy", marker) { d.js("return __xrEditMenu('copy');").toString() }

            d.js("__xrApi.asc_findCell('C3');return 'ok';")
            s.paste(d, "pasteOwn", "internal")
            waitSoft(5_000) { cell(d, "C3") == marker }
            s.check("C3", cell(d, "C3") == marker, "C3 ${q(cell(d, "C3"))}")

            d.js("__xrApi.asc_findCell('C3');return 'ok';")
            s.copy(d, "menuCut", marker) { d.js("return __xrEditMenu('cut');").toString() }
            d.js("__xrApi.asc_findCell('E5');return 'ok';")
            s.paste(d, "pasteCut", "internal")
            waitSoft(5_000) { cell(d, "E5") == marker }
            // (a cut range is moved by its paste, the spreadsheet rule: C3 is recorded, E5 must hold the text)
            s.check("cutPasted", cell(d, "E5") == marker, "C3 ${q(cell(d, "C3"))} E5 ${q(cell(d, "E5"))}")

            d.js("__xrApi.asc_findCell('A1');return 'ok';")
            s.copy(d, "ribbonCopy", marker) { ribbonCopy(d, s, required = true) }
            Kit.screenshot("clip-$case-ribbon")

            d.save()
            val saved = d.keepFile("xr-clip-$case.xlsx")
            s.saved(saved, listOf(marker))
            Kit.screenshot("clip-$case")
            leave(d, s)
        }
        s.finish()
    }

    /**
     * PDF text: Select All, toolbar Copy, ribbon Copy (where the PDF editor shows it on a phone). Besides "the clipboard
     * holds the engine's own copy" (the transport, [Steps.copy]) and "it has letters of the language", the clipboard
     * must read in reading order: [PDF_READING] = the fixture's first line as a reader sees it. English is the control
     * that this check passes on correct text. Arabic fails it today: sdkjs' PDF copy gives the glyphs in drawing
     * (visual) order and drops the alef of lam-alef ligatures (ledger F-031, shared sdkjs, the same on iOS), so that
     * step is a known failure ([Steps.known]) - recorded, not hidden, and the test fails once it passes.
     */
    private fun pdf(fixture: String, lang: String) {
        val case = "pdf_$lang"
        val s = Steps(case)
        val letters = if (lang == "ar") Regex("[\\u0621-\\u064A]") else Regex("[A-Za-z]")
        val reading = PDF_READING.getValue(lang)
        val readingCheck = { step: String, got: String? ->
            val ok = got != null && squash(got).contains(squash(reading))
            val detail = "expected ${q(reading)} in the clipboard ${q(got)}"
            val finding = PDF_KNOWN[lang]
            if (finding != null) s.known(step, finding, ok, detail) else s.check(step, ok, detail)
        }
        Kit.open(Kit.fixture(fixture), lang).use { d ->
            d.waitReady()
            Thread.sleep(2_000)
            selectAll(d)
            val c = s.copy(d, "menuCopy", null) { d.js("return __xrEditMenu('copy');").toString() }
            s.check("menuCopyLetters", c != null && letters.containsMatchIn(c), "clipboard ${q(c)}")
            readingCheck("menuCopyReading", c)
            selectAll(d)
            val r = s.copy(d, "ribbonCopy", null, optional = true) { ribbonCopy(d, s, required = false) }
            if (r != null) {
                s.check("ribbonCopyLetters", letters.containsMatchIn(r), "clipboard ${q(r)}")
                readingCheck("ribbonCopyReading", r)
            }
            Kit.screenshot("clip-$case")
            leave(d, s)
        }
        s.finish()
    }

    /**
     * Word, the way a user copies on a phone: a real finger long press on the selected line (MotionEvents with
     * TOOL_TYPE_FINGER through UiAutomation: the input system, the WebView, the engine's touch manager, xr-host.js's
     * edit menu) -> the floating selection toolbar -> a real tap on its Copy -> the clipboard.
     */
    private fun longPress(lang: String, busyMs: Int = 0) {
        val case = if (busyMs > 0) "longpressbusy_$lang" else "longpress_$lang"
        val s = Steps(case)
        val marker = MARKER.getValue(lang)
        Kit.open(Kit.blank(OfficeKind.WORD, lang, "xr-clip-$case"), lang).use { d ->
            d.waitReady()
            Thread.sleep(1_500)
            d.js("var a=window.__xrApi;return String(a.asc_enterText(${cps(marker)}));")
            selectAll(d)
            val p = d.jsJson(SELECTION_POINT)
            Results.put("$case.point", p)
            val (x, y) = screenPoint(d, p.optDouble("x"), p.optDouble("y"), p.optDouble("dpr", 1.0))
            val sentinel = "xr-sentinel-$case-${SystemClock.uptimeMillis()}"
            setClip(d, sentinel)
            Thread.sleep(500)
            // the engine's 'editmenu' events (xr-host.js -> the selection toolbar), seen beside the chrome's own feed
            val menus = java.util.concurrent.CopyOnWriteArrayList<String>()
            d.main { a ->
                val e = a.engine!!
                val chrome = e.eventSink
                e.eventSink = { ev -> if (ev.cmd == "editmenu") menus += ev.param; chrome?.invoke(ev) }
            }
            // the finger goes down on a quiet device: the busy case's ONLY stall at touch-down is its own BUSY_MS task
            // (run 49314000759, API 36 tablet: the emulator was ~10x slower than in the passing runs - load 27 s vs 3.5 s,
            // style gallery 8.7 s vs 0.2 s - and the app's UI thread drew 0.9-2.4 s frames before, during and after the
            // press; the press then reached neither the engine nor xr-host.js's late long press, and the next tap did
            // not move the caret either). The page's own pointer events of the press are recorded ([POINTER_LOG]), so a
            // failure says what the page saw (a pointercancel, no up, the down's delay).
            waitQuiet(d, case)
            d.js(POINTER_LOG)
            if (busyMs > 0) {
                // one long task on the page's thread at the finger's touch-down (a capture listener on the window: after
                // xr-host.js's own, which only note the event's time; before the engine's handlers on the page)
                Results.put("$case.busy", d.js("window.addEventListener('pointerdown',function f(e){if(e.pointerType!=='touch')return;" +
                    "window.removeEventListener('pointerdown',f,true);var t=performance.now();while(performance.now()-t<$busyMs){}" +
                    "window.__xrBusyDone=Math.round(performance.now()-t);},true);return 'armed';").toString())
            }
            Touch.longPress(x, y, 1_300)
            if (busyMs > 0) Results.put("$case.busyRan", d.js("return String(window.__xrBusyDone);").toString())
            Thread.sleep(300)
            val pointers = (d.js("return JSON.stringify(window.__xrPtr||[]);") ?: "").toString()
            Results.put("$case.pointers", pointers)
            val labels = labels(d, com.xrero.office.editor.chrome.R.string.xrc_copy)
            var button: Rect? = null
            waitSoft(8_000) { button = Touch.findNative(labels); button != null }
            Kit.screenshot("clip-$case-toolbar")
            Results.put("$case.editmenu", JSONArray(menus))
            val menu = menus.lastOrNull { it.isNotEmpty() }?.let { JSONObject(it) }
            s.check("editMenuEvent", menu != null && menu.optBoolean("sel"), "editmenu events ${q(menus.joinToString(" / "))}" +
                (if (busyMs > 0) " (longpress-busy: page busy $busyMs ms at touch-down)" else "") + "; page pointers $pointers")
            s.check("toolbarShown", button != null, "long press at $x,$y (${p}); native '${labels.joinToString("|")}' button: $button; " +
                "log ${q(d.log().takeLast(6).joinToString(" / "))}")
            val b = button
            if (b != null) {
                Touch.tap(b.exactCenterX(), b.exactCenterY())
                val got = waitClip(d, sentinel)
                val eng = engineCopy(d)
                val engText = if (eng.isNull("text")) null else eng.optString("text")
                s.check("toolbarCopy", got.text != sentinel && !engText.isNullOrEmpty() && norm(got.text) == norm(engText) &&
                    squash(marker).contains(squash(got.text)),
                    "clipboard ${q(got.text)} html ${got.html?.length} engine ${q(engText)}")
            }
            // with the toolbar on, a short tap stays a tap (xr-host.js editMenu): on the blank paper below the line it
            // puts the caret, shows no toolbar and selects no word - the next key inserts and replaces nothing
            // (typing safety; the iOS CI runs 136 / 138 bug class)
            val shown = menus.size
            val (bx, by) = screenPoint(d, p.optDouble("x"), p.optDouble("y") + 120, p.optDouble("dpr", 1.0))
            Touch.tap(bx, by)
            Thread.sleep(1_500)
            val later = menus.drop(shown).filter { it.isNotEmpty() }
            val selected = d.js("var ld=__xrApi.WordControl.m_oLogicDocument;return String(ld.IsSelectionUse()&&!ld.IsSelectionEmpty());").toString()
            d.js("var a=window.__xrApi;return String(a.asc_enterText(${cps("Z")}));")
            Thread.sleep(600)
            val typed = text(d, OfficeKind.WORD)
            s.check("tapStaysTap", later.isEmpty() && selected == "false" && Touch.findNative(labels) == null &&
                squash(typed).count { it == 'Z' } == 1 && squash(typed).replace("Z", "") == squash(marker),
                "tap at $bx,$by: editmenu ${q(later.joinToString(" / "))} selected=$selected text ${q(typed)}")
            if (busyMs == 0) lineSpacingPress(d, s, case, menus)
            d.keepLog("longpress-$lang")
            leave(d, s)
        }
        s.finish()
    }

    /**
     * F-041, the case that is still open: a long press in the line spacing just above the letters gives the edit menu
     * with no word. The selection's line box is taller than its letters; on the API 36 tablet its middle - where
     * [longPress] pressed before 42c3934 - is ~20 CSS px above them (runs 49145293818, 49178052359: xr-host.js 'edit
     * menu: no selection - had=false onText=false'), and the edit menu's word rule (xr-host.js onText = the engine's
     * IsInText) calls that blank paper when no selection is under the finger (the Select All selection was gone by the
     * time the menu opened in those runs: 'had=false'). The selection is removed before the press. Kept as a KNOWN
     * check: XFAIL while F-041 is open, XPASS fails the test (the fix then closes the ledger row and makes this a
     * normal check). The press lands in the middle of the line box's rows
     * above its first row on the text ([BAND_POINT]); a band under 8 CSS px is not pressed (recorded as such).
     */
    private fun lineSpacingPress(d: Doc, s: Steps, case: String, menus: MutableList<String>) {
        selectAll(d)
        val p = d.jsJson(BAND_POINT)
        Results.put("$case.band", p)
        if (p.optInt("band", 0) < 8) {
            Results.put("$case.lineSpacingPress.skipped", "line spacing band above the letters ${p.optInt("band", 0)} CSS px")
            return
        }
        // no selection under the finger: a press on a selection keeps it (xr-host.js show(): had=true), which is not
        // the F-041 case - proof 49191215956 pressed on the Select All selection here and passed for that reason
        val still = d.js("var ld=__xrApi.WordControl.m_oLogicDocument;ld.RemoveSelection();ld.UpdateSelection();" +
            "ld.UpdateInterface();return String(ld.IsSelectionUse()&&!ld.IsSelectionEmpty());").toString()
        Results.put("$case.lineSpacingPress.selectedBefore", still)
        if (still != "false") {
            Results.put("$case.lineSpacingPress.skipped", "the selection could not be removed before the press ($still)")
            return
        }
        val (x, y) = screenPoint(d, p.optDouble("x"), p.optDouble("y"), p.optDouble("dpr", 1.0))
        val before = menus.size
        Touch.longPress(x, y, 1_300)
        waitSoft(6_000) { menus.drop(before).any { it.isNotEmpty() } }
        Thread.sleep(800)
        val menu = menus.drop(before).lastOrNull { it.isNotEmpty() }?.let { JSONObject(it) }
        Kit.screenshot("clip-$case-linespacing")
        s.known("lineSpacingPress", "F-041", menu != null && menu.optBoolean("sel"),
            "long press in the line spacing at $x,$y ($p): editmenu ${q(menus.drop(before).joinToString(" / "))} " +
                "log ${q(d.log().takeLast(4).joinToString(" / "))}")
    }

    // ------------------------------------------------------------------------------------------------ steps

    /** The checks of one test: every step recorded (Results "<case>.<step>"), the failures asserted at the end. */
    private inner class Steps(val case: String) {
        val failures = ArrayList<String>()

        fun check(step: String, ok: Boolean, detail: String) {
            Results.put("$case.$step.ok", ok)
            Results.put("$case.$step.detail", detail.take(700))
            Log.i(Kit.TAG, "clipboard $case $step: ${if (ok) "PASS" else "FAIL"} $detail")
            if (!ok) failures += "$case/$step: ${detail.take(500)}"
        }

        /**
         * A check that fails today because of an open ledger finding ([finding], e.g. "F-031"), recorded with
         * "<case>.<step>.known" = [finding]. Failing is the expected result (XFAIL): it is recorded and does not fail
         * the test. Passing (XPASS) fails the test: the finding no longer reproduces, so the change that fixed it
         * closes the ledger row and makes this a normal [check]. scripts/engine/check_engine.py reports both.
         */
        fun known(step: String, finding: String, ok: Boolean, detail: String) {
            Results.put("$case.$step.ok", ok)
            Results.put("$case.$step.known", finding)
            Results.put("$case.$step.detail", detail.take(700))
            Log.i(Kit.TAG, "clipboard $case $step: ${if (ok) "XPASS" else "XFAIL"} (known: $finding) $detail")
            if (ok) failures += "$case/$step: passes now, so $finding no longer reproduces - close it in the ledger and make this a normal check"
        }

        /**
         * A Copy / Cut: sentinel on the clipboard, [action], then the clipboard must hold exactly the engine's own copy
         * (non-empty, with [contains] in it) and its HTML. Returns the clipboard text (null: [optional] step skipped).
         */
        fun copy(d: Doc, step: String, contains: String?, optional: Boolean = false, action: () -> String): String? {
            val sentinel = "xr-sentinel-$case-$step-${SystemClock.uptimeMillis()}"
            setClip(d, sentinel)
            Thread.sleep(300)
            val res = try { action() } catch (e: Throwable) { "threw ${e.message}" }
            if (optional && res.startsWith("skip")) {
                Results.put("$case.$step.skipped", res)
                return null
            }
            val got = waitClip(d, sentinel)
            val eng = engineCopy(d)
            val engText = if (eng.isNull("text")) null else eng.optString("text")
            val written = got.text != null && got.text != sentinel
            val same = written && !engText.isNullOrEmpty() && norm(got.text) == norm(engText)
            val holds = contains == null || squash(got.text).contains(squash(contains))
            check(step, same && holds, "action=$res written=$written clipboard=${q(got.text)} label=${got.label} " +
                "html=${got.html?.length} engine=${q(engText)} engineHtml=${eng.optInt("html")} " +
                "log ${q(d.log().filter { it.startsWith("copy") || it.startsWith("clipboard") }.takeLast(2).joinToString(" / "))}")
            // the editors' formatting goes along for other apps (sdkjs' text/html), as on iOS
            if (eng.optInt("html") > 0) check("${step}Html", written && !got.html.isNullOrEmpty(), "clipboard html ${got.html?.length}")
            return if (written) got.text else null
        }

        /** The app's own Paste (EditorEngine.paste: reads the clipboard now, then __xrPaste) answers [expect]. */
        fun paste(d: Doc, step: String, expect: String) {
            val from = d.log().size
            d.main { it.engine!!.paste() }
            val line = try { d.waitLog(Regex("^paste: "), from, 20_000) } catch (e: AssertionError) { "no paste line" }
            check(step, line == "paste: $expect", "log ${q(line)}; clipboard ${q(clip(d).text)}")
            Thread.sleep(800)
        }

        /** Another app's text on the clipboard, then the app's Paste: plain text ("text"). */
        fun outside(d: Doc, text: String) {
            setClip(d, text)
            Thread.sleep(300)
            paste(d, "pasteOutside", "text")
        }

        /** The saved document holds [texts] (its XML, tags removed). */
        fun saved(f: File, texts: List<String>) {
            val xml = try { xmlText(f) } catch (e: Exception) { "unreadable: ${e.message}" }
            val flat = squash(xml)
            val missing = texts.filter { !flat.contains(squash(it)) }
            Results.put("$case.saved.file", f.name)
            check("saved", missing.isEmpty(), "${f.name} ${f.length()} bytes, missing ${q(missing.joinToString(" | "))}; text ${q(xml.take(300))}")
        }

        fun finish() {
            Results.put("$case.failures", JSONArray(failures))
            assertTrue("clipboard $case:\n" + failures.joinToString("\n"), failures.isEmpty())
        }
    }

    // ------------------------------------------------------------------------------------------------ the editor

    /**
     * Leaves the editor the way a user does before Doc.close() finishes it: the app to the background (ON_STOP saves
     * what changed), then that save is waited for. A spreadsheet stays "modified" after its own save (sdkjs History),
     * so ON_STOP saved it again while close() was destroying the screen, and on main that late 'save' message crashed
     * the app (F-029, fixed on fix/crash: RejectedExecutionException from EditorEngine.save on the shut IO thread; this
     * test's c_cellEnglish -> d_cellArabic in run 47628218973). This test is about the clipboard: it does not walk into
     * that crash, and the save it waits for is recorded.
     */
    private fun leave(d: Doc, s: Steps) {
        val from = d.log().size
        val moved = d.main { it.moveTaskToBack(true) }
        val done = waitSoft(30_000) {
            d.log().drop(from).any { it.startsWith("saved to the document:") || it.startsWith("save failed") || it == "native save request: unmodified" }
        }
        Results.put("${s.case}.leave", "background=$moved saveDone=$done " + d.log().drop(from).take(4).joinToString(" / ").take(300))
        Thread.sleep(300)
    }

    /**
     * Waits (up to [QUIET_MAX_MS]) until the device is quiet: the app's UI thread answers a posted task within
     * [QUIET_UI_MS] and the page has had no long task (PerformanceObserver 'longtask') for [QUIET_PAGE_MS], twice in a
     * row. A device that never gets quiet is recorded ("<case>.quiet" = "not quiet ...") and the test goes on: the
     * press still happens and is still checked - this only removes the starved emulator's extra stalls when it does
     * settle, it never skips or passes a check.
     */
    private fun waitQuiet(d: Doc, case: String) {
        d.js("if(!window.__xrLT){var o=window.__xrLT={last:performance.now(),n:0};try{new PerformanceObserver(function(l){" +
            "l.getEntries().forEach(function(e){o.n++;o.last=Math.max(o.last,e.startTime+e.duration);});})" +
            ".observe({entryTypes:['longtask']});}catch(x){o.err=String(x);}}return 'ok';")
        val t0 = SystemClock.elapsedRealtime()
        var streak = 0
        var last = ""
        while (SystemClock.elapsedRealtime() - t0 < QUIET_MAX_MS) {
            val u0 = SystemClock.elapsedRealtime()
            d.main { }
            val ui = SystemClock.elapsedRealtime() - u0
            val page = (d.js("return String(Math.round(performance.now()-window.__xrLT.last));") ?: "0").toString().toLongOrNull() ?: 0L
            last = "ui ${ui} ms, page ${page} ms since its last long task"
            streak = if (ui <= QUIET_UI_MS && page >= QUIET_PAGE_MS) streak + 1 else 0
            if (streak >= 2) break
            Thread.sleep(500)
        }
        val waited = SystemClock.elapsedRealtime() - t0
        val lt = (d.js("return JSON.stringify(window.__xrLT);") ?: "").toString()
        Results.put("$case.quiet", (if (streak >= 2) "quiet" else "not quiet") + " after $waited ms ($last; longtasks $lt)")
        Log.i(Kit.TAG, "clipboard $case quiet: ${if (streak >= 2) "yes" else "NO"} after $waited ms ($last)")
    }

    private fun selectAll(d: Doc) {
        d.js("__xrApi.asc_EditSelectAll();return 'ok';")
        Thread.sleep(600)
    }

    /** the document's text: Word = the body, PowerPoint = every shape of the current slide */
    private fun text(d: Doc, kind: OfficeKind): String = (d.js(if (kind == OfficeKind.SLIDE) SLIDE_TEXT else WORD_TEXT) ?: "").toString()

    private fun cell(d: Doc, ref: String): String =
        (d.js("var ws=__xrApi.wbModel.getActiveWs();return String(ws.getRange2('$ref').getValue()||'');") ?: "").toString()

    /** sdkjs' own copy of the last Copy / Cut: LastCopyBinary (what it handed to navigator.clipboard.write) */
    private fun engineCopy(d: Doc): JSONObject = d.jsJson(ENGINE_COPY)

    /**
     * The ribbon's Copy by a real tap: the folded phone ribbon's Home tab opened (as a user does), then a tap on the
     * button's centre through the input system. Returns what happened ("skip: ..." when the button is not on screen
     * and [required] is false).
     */
    private fun ribbonCopy(d: Doc, s: Steps, required: Boolean): String {
        val tab = d.js(OPEN_HOME).toString()
        Thread.sleep(1_200)
        val b = d.jsJson(COPY_BUTTON)
        Results.put("${s.case}.ribbonButton", b.put("tab", tab))
        val ok = b.optDouble("w", 0.0) > 0 && b.optBoolean("on") && !b.optBoolean("disabled")
        if (!ok) {
            if (!required) return "skip: ribbon Copy not on screen ($b)"
            return "ribbon Copy not tappable ($b)"
        }
        val (x, y) = screenPoint(d, b.optDouble("x"), b.optDouble("y"), b.optDouble("dpr", 1.0))
        val tap = {
            val t = SystemClock.uptimeMillis()
            Kit.inst.sendPointerSync(MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, x, y, 0))
            Kit.inst.sendPointerSync(MotionEvent.obtain(t, t + 80, MotionEvent.ACTION_UP, x, y, 0))
        }
        // every Copy that reaches xr-host.js ends in its 'copied' -> the editor log's "copy: ..." line (main's code and
        // the fix alike). A tap that produced none never reached the button's handler (seen once in 16 on WebView 109,
        // run 47640074819: slide_en, the button drawn pressed, no copy at all): one more tap. A tap that reached it and
        // still left the clipboard as it was is what this step fails on.
        val from = d.log().size
        val reached = { d.log().drop(from).any { it.startsWith("copy:") } }
        tap()
        if (waitSoft(3_000, reached)) return "tapped ribbon Copy at $x,$y"
        tap()
        return "tapped ribbon Copy at $x,$y twice (the first tap reached no handler; second: ${if (waitSoft(3_000, reached)) "copied" else "no copy either"})"
    }

    /** CSS px of the app's page -> screen px */
    private fun screenPoint(d: Doc, cssX: Double, cssY: Double, dpr: Double): Pair<Float, Float> = d.main { a ->
        val w = a.engine!!.web ?: throw AssertionError("no WebView")
        val loc = IntArray(2)
        w.getLocationOnScreen(loc)
        Pair((loc[0] + cssX * dpr).toFloat(), (loc[1] + cssY * dpr).toFloat())
    }

    // ------------------------------------------------------------------------------------------------ the clipboard

    private class Clip(val text: String?, val html: String?, val label: String?)

    private fun clip(d: Doc): Clip = d.main { a ->
        val c = a.getSystemService(ClipboardManager::class.java)?.primaryClip
        val item = c?.takeIf { it.itemCount > 0 }?.getItemAt(0)
        Clip(item?.coerceToText(a)?.toString(), item?.htmlText, c?.description?.label?.toString())
    }

    private fun setClip(d: Doc, text: String) {
        d.main { a -> a.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("xr-test", text)) }
    }

    /** the clipboard once it no longer holds [sentinel] (or after 8 s) */
    private fun waitClip(d: Doc, sentinel: String): Clip {
        var c = clip(d)
        waitSoft(8_000) { c = clip(d); c.text != sentinel }
        return c
    }

    /** a string of the app's language and of English / Arabic (the toolbar is in the app's language) */
    private fun labels(d: Doc, id: Int): Set<String> {
        val out = LinkedHashSet<String>()
        out += d.main { it.getString(id) }
        for (l in listOf("en", "ar")) {
            val cfg = Configuration(Kit.app.resources.configuration).apply { setLocale(Locale.forLanguageTag(l)) }
            out += Kit.app.createConfigurationContext(cfg).getString(id)
        }
        return out
    }

    companion object {
        val MARKER = mapOf("en" to "Copy and paste 42", "ar" to "نسخ ولصق 42")
        const val OUTSIDE = "Outside 42 خارج"

        /**
         * The first line of tests/report_en.pdf and tests/ar_letter.pdf as a reader sees it (logical order). The
         * Arabic one holds a lam-alef ligature (الأمور), so it catches both halves of F-031: the reversed glyph order
         * and the lost alef. Today the clipboard holds «،ماركلا روملا ءايلوأ ةداسلا» (run 47642880392).
         */
        val PDF_READING = mapOf("en" to "Quarterly Performance Report", "ar" to "السادة أولياء الأمور الكرام")

        /** reading-order checks that fail today because of a ledger finding (Steps.known; check_engine.py KNOWN) */
        val PDF_KNOWN = mapOf("ar" to "F-031")

        fun cps(s: String): String = JSONArray(s.codePoints().toArray().toList()).toString()
        fun squash(s: String?): String = (s ?: "").replace(Regex("[\\s\\u00a0\\u200b-\\u200f\\u202a-\\u202e\\u2066-\\u2069]+"), "")
        fun norm(s: String?): String = (s ?: "").replace("\r", "").trimEnd()
        fun q(s: String?): String = JSONArray().put(s ?: "(null)").toString().let { it.substring(1, it.length - 1) }.take(400)
        fun count(text: String, marker: String): Int {
            val t = squash(text)
            val m = squash(marker)
            var n = 0
            var i = t.indexOf(m)
            while (i >= 0) { n++; i = t.indexOf(m, i + m.length) }
            return n
        }

        /** the text of a saved docx / xlsx / pptx: its document parts with the XML tags removed */
        fun xmlText(f: File): String = ZipFile(f).use { z ->
            val parts = z.entries().toList().map { it.name }.filter {
                it == "word/document.xml" || it == "xl/sharedStrings.xml" || it.matches(Regex("xl/worksheets/sheet\\d+\\.xml")) ||
                    it.matches(Regex("ppt/slides/slide\\d+\\.xml"))
            }.sorted()
            parts.joinToString("\n") { n -> z.getInputStream(z.getEntry(n)).use { it.readBytes().toString(Charsets.UTF_8) } }
                .replace(Regex("<[^>]*>"), " ")
        }

        /** Word / PowerPoint (in a text box): the caret to the end of the text */
        const val END = "var ld=__xrApi.WordControl.m_oLogicDocument;ld.MoveCursorToEndPos(false);return 'ok';"

        const val WORD_TEXT = "var ld=__xrApi.WordControl.m_oLogicDocument;return String(ld.GetText());"

        const val SLIDE_TEXT = "var ld=__xrApi.WordControl.m_oLogicDocument,s=ld.GetCurrentSlide(),o=[];" +
            "if(s&&s.cSld)s.cSld.spTree.forEach(function(sp){try{var c=sp.getDocContent&&sp.getDocContent();" +
            "if(c&&c.GetText)o.push(String(c.GetText()));}catch(e){}});return o.join('\\n');"

        const val ENGINE_COPY = "var C=window.AscCommon&&AscCommon.g_clipboardBase," +
            "F=(window.AscCommon&&AscCommon.c_oAscClipboardDataFormat)||{Text:1,Html:2,Internal:4};" +
            "var r={text:null,html:0,internal:false,n:0};" +
            "((C&&C.LastCopyBinary)||[]).forEach(function(b){r.n++;if(b.type===F.Text)r.text=String(b.data);" +
            "else if(b.type===F.Html)r.html=String(b.data).length;else if(b.type===F.Internal)r.internal=true;});" +
            "return JSON.stringify(r);"

        /** the folded phone ribbon: its Home tab opened (the iOS autotest's "openhome") */
        const val OPEN_HOME = "var tb=document.querySelector('.toolbar');var f=!!tb&&tb.classList.contains('folded');" +
            "var e=!!tb&&tb.classList.contains('expanded');var a=document.querySelector('.ribtab > a[data-tab=\"home\"]');" +
            "if(f&&!e&&a)a.click();else if(!f&&a&&!a.parentNode.classList.contains('active'))a.click();" +
            "return 'folded='+f+' expanded='+e+' home='+!!a;"

        /**
         * The ribbon's Copy button: its centre in the app page's CSS px, and whether a tap there reaches it. The phone
         * ribbon is scaled by CSS zoom (xr-host.js: `.toolbar .box-controls{zoom:1.3}`); before Chromium 128
         * (WebView 109) getBoundingClientRect inside a zoomed box is in the box's unzoomed px (run 47628218973, API 33:
         * "hit SECTION.box-controls" at the unscaled point), and the root there reports the device scale as its zoom
         * (2.625: the product of every ancestor missed too, run 47634662764). So the centre is tried unscaled and
         * scaled by each ancestor's cumulative zoom, and the point the hit test puts on the button is used.
         */
        const val COPY_BUTTON = "var b=document.getElementById('id-toolbar-btn-copy');if(!b)return JSON.stringify({err:'no button'});" +
            "var r=b.getBoundingClientRect(),cx=r.left+r.width/2,cy=r.top+r.height/2,z=1,zs=[1];" +
            "for(var n=b;n&&n.nodeType===1;n=n.parentElement){var v=parseFloat(getComputedStyle(n).zoom);" +
            "if(v>0&&v!==1){z*=v;zs.push(z);}}" +
            "var f=window.frameElement?window.frameElement.getBoundingClientRect():{left:0,top:0};" +
            "var p=null,h=null;" +
            "for(var i=0;i<zs.length&&!p;i++){h=document.elementFromPoint(cx*zs[i],cy*zs[i]);if(h&&(h===b||b.contains(h)))p=zs[i];}" +
            "var s=p||1;if(!p)h=document.elementFromPoint(cx,cy);" +
            "return JSON.stringify({x:f.left+cx*s,y:f.top+cy*s,w:r.width,h:r.height,zooms:zs,scaled:s,dpr:window.devicePixelRatio," +
            "on:!!p,disabled:!!(b.disabled||b.classList.contains('disabled'))," +
            "hit:h?(h.tagName+'#'+h.id+'.'+String(h.className).slice(0,40)):null});"

        /** F-041: the page's long task at the finger's touch-down in the busy-page long presses (k_, l_) */
        const val BUSY_MS = 800
        const val QUIET_MAX_MS = 90_000L
        const val QUIET_UI_MS = 150L
        const val QUIET_PAGE_MS = 2_000L
        /** the page's touch pointer events of one press (type, event time, handled at), capture listeners on the window */
        const val POINTER_LOG = "window.__xrPtr=[];if(!window.__xrPtrOn){window.__xrPtrOn=1;" +
            "['pointerdown','pointerup','pointercancel','contextmenu'].forEach(function(n){window.addEventListener(n,function(e){" +
            "if(e.pointerType&&e.pointerType!=='touch')return;if(window.__xrPtr.length<20)window.__xrPtr.push([n,Math.round(e.timeStamp)," +
            "Math.round(performance.now())]);},{capture:true,passive:true});});}return 'ok';"

        /**
         * Word: a point ON the text of the selection's first line, in the app page's CSS px (the editor area + the frame).
         * The selection's line box is taller than its letters (Normal's line spacing sits above them): on the API 36
         * tablet its middle was ~20 CSS px (38 screen px) above the letters' middle (runs 49145293818, 49178052359: xr-host.js 'edit menu: no
         * selection - had=false onText=false' at that point; the screenshot shows the press above "Copy and paste 42"),
         * which is blank paper for the edit menu's word rule - not a finger on the word. So the line box is scanned
         * from top to bottom with the engine's own hit test (the one editMenu's onText uses) and the middle of the
         * rows that are ON the text is pressed; the box's middle only when no row is (recorded as textRows 0).
         */
        /**
         * F-041 [lineSpacingPress]: the middle of the rows of the selection's first line box above its first row on the
         * text (the engine's own hit test, as [SELECTION_POINT] scans it), in the app page's CSS px; band = their count.
         */
        const val BAND_POINT = "var a=__xrApi,b=a.asc_GetSelectionBounds();" +
            "var e=document.getElementById('editor_sdk').getBoundingClientRect();" +
            "var f=window.frameElement?window.frameElement.getBoundingClientRect():{left:0,top:0};" +
            "var x=(b[0][0]+b[2][0])/2,y0=Math.ceil(Math.min(b[0][1],b[1][1])),y1=Math.max(b[0][1],b[1][1]),first=-1;" +
            "try{var ld=a.WordControl.m_oLogicDocument,dd=a.WordControl.m_oDrawingDocument;" +
            "for(var yy=y0;yy<=y1;yy++){var q=dd.ConvertCoordsFromCursor2(e.left+x,e.top+yy);" +
            "if(q&&q.Page>=0&&ld.IsInText(q.X,q.Y,q.Page)){first=yy;break;}}}catch(err){}" +
            "var band=first<0?0:first-y0;" +
            "return JSON.stringify({x:f.left+e.left+x,y:f.top+e.top+(y0+first-1)/2,dpr:window.devicePixelRatio,band:band," +
            "first:first,y0:y0,bounds:b});"

        const val SELECTION_POINT = "var a=__xrApi,b=a.asc_GetSelectionBounds();" +
            "var e=document.getElementById('editor_sdk').getBoundingClientRect();" +
            "var f=window.frameElement?window.frameElement.getBoundingClientRect():{left:0,top:0};" +
            "var x=(b[0][0]+b[2][0])/2,y0=Math.min(b[0][1],b[1][1]),y1=Math.max(b[0][1],b[1][1]),y=(y0+y1)/2,on=[];" +
            "try{var ld=a.WordControl.m_oLogicDocument,dd=a.WordControl.m_oDrawingDocument;" +
            "for(var yy=Math.ceil(y0);yy<=y1;yy++){var q=dd.ConvertCoordsFromCursor2(e.left+x,e.top+yy);" +
            "if(q&&q.Page>=0&&ld.IsInText(q.X,q.Y,q.Page))on.push(yy);}}catch(err){}" +
            "if(on.length)y=(on[0]+on[on.length-1])/2;" +
            "return JSON.stringify({x:f.left+e.left+x,y:f.top+e.top+y,dpr:window.devicePixelRatio,bounds:b," +
            "textRows:on.length,textY:on.length?[on[0],on[on.length-1]]:null});"
    }
}

/** Real touches through the input system (UiAutomation.injectInputEvent): a finger, as the WebView sees a user's. */
object Touch {
    private fun finger(action: Int, down: Long, at: Long, x: Float, y: Float): MotionEvent {
        val p = MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_FINGER }
        val c = MotionEvent.PointerCoords().apply { this.x = x; this.y = y; pressure = 1f; size = 0.1f }
        return MotionEvent.obtain(down, at, action, 1, arrayOf(p), arrayOf(c), 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0)
    }

    private fun inject(e: MotionEvent) {
        try {
            Kit.inst.uiAutomation.injectInputEvent(e, true)
        } finally {
            e.recycle()
        }
    }

    /** a finger held still on (x, y) for [holdMs] (the move events a resting finger reports), then lifted */
    fun longPress(x: Float, y: Float, holdMs: Long) {
        val t = SystemClock.uptimeMillis()
        inject(finger(MotionEvent.ACTION_DOWN, t, t, x, y))
        while (SystemClock.uptimeMillis() - t < holdMs) {
            SystemClock.sleep(100)
            inject(finger(MotionEvent.ACTION_MOVE, t, SystemClock.uptimeMillis(), x, y))
        }
        inject(finger(MotionEvent.ACTION_UP, t, SystemClock.uptimeMillis(), x, y))
    }

    /**
     * A 60 ms tap by the finger's own clock: the up event carries down + 60 ms. The down is injected synchronously (it
     * returns when the app has handled it), so when the app's thread stalls, an up stamped "now" was a long press as
     * the system and the page see it (build 49200498605, API 36 tablet, j_ tapStaysTap: 'edit menu: a 1003 ms long
     * press reached the engine as a tap' - the up came 1003 ms after the down, and the edit menu was right to open).
     */
    fun tap(x: Float, y: Float) {
        val t = SystemClock.uptimeMillis()
        inject(finger(MotionEvent.ACTION_DOWN, t, t, x, y))
        SystemClock.sleep(60)
        inject(finger(MotionEvent.ACTION_UP, t, t + 60, x, y))
    }

    /**
     * The screen bounds of a NATIVE control showing one of [labels], in any window (the selection toolbar is a popup
     * window of its own); the WebView's content (the editors' own buttons) is not searched.
     */
    fun findNative(labels: Set<String>): Rect? {
        val ua = Kit.inst.uiAutomation
        val info = ua.serviceInfo
        if (info != null && (info.flags and AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS) == 0) {
            info.flags = info.flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
            ua.serviceInfo = info
        }
        val roots = ua.windows.mapNotNull { it.root }.ifEmpty { listOfNotNull(ua.rootInActiveWindow) }
        for (r in roots) find(r, labels, 0)?.let { return it }
        return null
    }

    private fun find(n: AccessibilityNodeInfo?, labels: Set<String>, depth: Int): Rect? {
        if (n == null || depth > 60) return null
        if (n.className?.toString() == "android.webkit.WebView") return null
        val t = (n.text ?: n.contentDescription)?.toString()?.trim()
        if (t != null && t in labels && n.isVisibleToUser) {
            val r = Rect()
            n.getBoundsInScreen(r)
            if (!r.isEmpty) return r
        }
        for (i in 0 until n.childCount) find(n.getChild(i), labels, depth + 1)?.let { return it }
        return null
    }
}

/** waits up to [timeoutMs] for [cond]; false when it never held (the caller records the step, nothing is thrown) */
private fun waitSoft(timeoutMs: Long, cond: () -> Boolean): Boolean {
    val end = SystemClock.elapsedRealtime() + timeoutMs
    while (SystemClock.elapsedRealtime() < end) {
        if (cond()) return true
        Thread.sleep(200)
    }
    return cond()
}
