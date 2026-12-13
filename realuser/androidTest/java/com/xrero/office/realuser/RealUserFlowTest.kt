package com.xrero.office.realuser

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.xrero.office.engine.Ime
import com.xrero.office.engine.Kit
import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.FixMethodOrder
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.MethodSorters
import java.io.File
import java.util.regex.Pattern
import kotlin.math.abs

/**
 * Tier 3 on Android: the 200-page real-user flow (branch test/real-user, .github/workflows/real-user.yml).
 *
 * The documents (scripts/realuser/make_fixtures.py) are pushed to /sdcard/Download by scripts/realuser/run-real-user.sh
 * and delivered the way a user delivers them: the system Files app, long-press, More options, Open with, "Xrero
 * Office". Each test runs in its own `am instrument` call (a cold app process). Every step is a row of the report
 * (realuser-out/steps-<test>.json): PASS / FAIL with the numbers and the screenshots taken at that moment.
 *
 * When the real path does not bring the document into the editor (the build under test may not have wired Open with
 * to the engine yet), that row FAILS and the rest of the flow continues on the same document started directly in the
 * engine's EditorActivity ("engine-direct"), so the 200-page numbers are still measured. Each row says which path it
 * ran on. Budgets are CI-emulator budgets (software GPU), not device targets.
 *
 * Signed in: the debug-only CI test session (no xrero.com account is created or used).
 */
@RunWith(AndroidJUnit4::class)
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class RealUserFlowTest {

    companion object {
        const val DOCX = "real-200p.docx"
        const val DOCX_60S = "report-60s.docx"
        const val XLSX = "real-30sheets.xlsx"
        const val PPTX = "real-60slides.pptx"
        const val PAGES = 200

        // CI emulator budgets (swiftshader, no GPU): a regression alarm, not the device targets of plan M6
        const val READY_BUDGET_MS = 30_000L
        const val LAYOUT_BUDGET_MS = 90_000L
        const val SAVE_BUDGET_MS = 30_000L
        const val JANK_BUDGET_PCT = 50.0
        const val FLOW_BUDGET_MS = 60_000L
        const val MAX_SWIPES = 1200
        const val ARABIC_BOLD = "النتائج الفصلية تجاوزت كل التوقعات"
    }

    // ---------------------------------------------------------------------------------------------- shared steps

    private fun begin(name: String) {
        Report.name = name
        Report.metric("device", Kit.shell("getprop ro.product.model").trim() + " API " +
            Kit.shell("getprop ro.build.version.sdk").trim() + " " + Kit.shell("wm size").trim().replace('\n', ' '))
        Report.metric("app", Kit.app.packageManager.getPackageInfo(PKG, 0).versionName)
    }

    private fun end() {
        val failed = Report.failed()
        assertTrue("${failed.size} step(s) failed:\n" + failed.joinToString("\n"), failed.isEmpty())
    }

    private fun signIn(id: String) {
        val ok = Ui.signInWithTestSession()
        val s = Report.shot("signed-in")
        Report.step(id, "signed in (CI test session), Home in front", if (ok) "PASS" else "FAIL",
            "in front: ${inFront()}", shots = listOf(s))
    }

    /**
     * The real delivery: Files app -> Downloads -> long-press -> More options -> Open with -> Xrero Office, then the
     * editor must show the document. Three rows ([id].1 listed, [id].2 open with, [id].3 editor). The editor, or null.
     */
    private fun realOpen(id: String, name: String, editorTimeoutMs: Long): Ed? {
        val log = StringBuilder()
        val shots = mutableListOf<String>()
        val row = Ui.filesAppAt(name, log)
        shots += Report.shot("files-$name")
        if (row == null) {
            Report.step("$id.1", "Files app lists $name in Downloads", "FAIL",
                "$log not on screen; screen: ${Ui.dump().take(700)}", shots = shots)
            return null
        }
        Report.step("$id.1", "Files app lists $name in Downloads", "PASS", log.toString(), shots = shots.toList())
        shots.clear()
        Ui.clickedAt = 0L
        val how = Ui.openWith(row, name, log, "openwith-$name", shots)
        val t0 = if (Ui.clickedAt > 0) Ui.clickedAt else now()
        if (how == null) {
            Report.step("$id.2", "Open with -> Xrero Office", "FAIL", log.toString(), shots = shots)
            return null
        }
        Report.step("$id.2", "Open with -> Xrero Office", "PASS", "reached by $how. $log", shots = shots.toList())
        shots.clear()
        var ed: Ed? = null
        val ok = poll(editorTimeoutMs, 500) {
            ed = editorInFront(name)
            ed?.ready() == true
        }
        val ms = now() - t0
        shots += Report.shot("after-open-with-$name")
        if (!ok) {
            Report.step("$id.3", "the document opens in the editor", "FAIL",
                "no editor with $name after ${editorTimeoutMs / 1000} s. In front: ${inFront()}; " +
                    "files layer: accepted=${incomingAccepted()}, held request=${heldRequest()}", ms, shots)
            return null
        }
        val shown = ed!!.waitShown(t0)
        if (shown) shots += Report.shot("on-screen-$name")
        Report.step("$id.3", "the document opens in the editor", if (shown) "PASS" else "FAIL", "ready ${ms} ms after Open with " +
            "(engine open ${ed!!.openMs()} ms); " + shownText(ed!!), if (shown) ed!!.shownMs else ms, shots)
        return ed
    }

    /** the same document started directly in the engine (the fallback when the real path did not reach it) */
    private fun directOpen(id: String, name: String, lang: String = "en"): Pair<Ed, Long> {
        val f = copyToDocuments(name)
        val t0 = now()
        val ed = openDirect(f, lang)
        val ok = poll(240_000, 300) { ed.ready() }
        val ms = now() - t0
        val shots = mutableListOf(Report.shot("open-direct-$name"))
        val shown = ok && ed.waitShown(t0)
        if (shown) shots += Report.shot("on-screen-$name")
        Report.step(id, "engine-direct open of $name (EditorActivity on the app file)", if (shown) "PASS" else "FAIL",
            if (ok) "ready in $ms ms (engine: ${ed.openMs()} ms); " + shownText(ed) else "not ready in 240 s: " + ed.log().takeLast(8),
            if (shown) ed.shownMs else ms, shots)
        if (!ok) throw AssertionError("engine-direct open of $name failed")
        return ed to (if (shown) ed.shownMs else ms)
    }

    private fun open(id: String, name: String, realTimeoutMs: Long): Pair<Ed, Long> {
        val t0 = now()
        realOpen(id, name, realTimeoutMs)?.let { return it to (now() - t0) }
        return directOpen("$id.4", name)
    }

    private fun page(ed: Ed): JSONObject = ed.jsJson(Probes.PAGE)

    /** what the user saw when the engine said "ready", and when the document was really on screen */
    private fun shownText(ed: Ed): String {
        val r = ed.atReady
        val at = if (r.has("err")) "page at 'ready': ? (${r.optString("err").take(80)})"
        else "page DOM at 'ready': skeleton ${if (r.optBoolean("skeleton")) "up" else "gone"}, loading mask " +
            (if (r.optBoolean("mask")) "up ('${r.optString("maskText")}')" else "gone") + ", ${r.optInt("pages")} page(s) laid out"
        return at + "; " + (if (ed.shownMs >= 0) "the page answered with the document drawn and no loading mask after " +
            "${ed.shownMs} ms (longest wait for the page to answer: ${ed.maxProbeMs} ms; the open-direct screenshot shows " +
            "the screen at 'ready')"
        else "the document was NOT on screen within 180 s")
    }

    /**
     * The WEB status bar's page label ("Page X of Y") and the X in it. The reading view hides that bar (html.xr-read):
     * for what the user sees there, see [visibleIndicator].
     */
    private fun pill(ed: Ed): Pair<String, Int> {
        val t = (try { ed.js(Probes.PILL) } catch (e: AssertionError) { null })?.toString().orEmpty()
        return t to (Regex("""(\d+)\D+\d+""").find(t)?.groupValues?.get(1)?.toIntOrNull() ?: -1)
    }

    /** a page indicator as read: its text, the page in it (-1 none), where it was read */
    private data class Indicator(val text: String, val page: Int, val source: String)

    /**
     * The page indicator the USER sees: the reading view's native capsule (tag xr-read-page, content description
     * "Page X of Y", text "X / Y"), else the web status bar's label only while that bar is visible. In the reading
     * view the web bar is hidden (html.xr-read) and its label keeps the caret's page: real-user run 47776416885
     * (main 47fad63) read "Page 1 of 200" from it for B3.3 while the screenshot of the same row shows the capsule
     * "200 / 200". The capsule fades 1.5 s after the page stops (ReadingChrome.PageCapsule): read it at once.
     */
    private fun visibleIndicator(ed: Ed, waitMs: Long = 1_500): Indicator {
        var cap = ""
        poll(waitMs, 100) {
            cap = try { Ui.nativeTag("xr-read-page").orEmpty() } catch (e: Exception) { "" }
            cap.isNotEmpty()
        }
        if (cap.isNotEmpty()) return Indicator(cap, firstNumber(cap), "the reading view's page capsule (xr-read-page)")
        val w = try { ed.jsJson(Probes.PILL_SEEN) } catch (e: AssertionError) { JSONObject() }
        val t = w.optString("text")
        return if (w.optBoolean("visible")) Indicator(t, firstNumber(t), "the web status bar's label (visible)")
        else Indicator("", -1, "no page indicator on screen (the web status bar is hidden; its label says '$t')")
    }

    private fun firstNumber(t: String): Int = Regex("""(\d+)\D+\d+""").find(t)?.groupValues?.get(1)?.toIntOrNull() ?: -1

    /**
     * B3.4 - F-015 where the user meets it: in EDIT mode (after Edit, B4.9) the web status bar is shown (xr-host.js
     * hides it only under html.xr-read) with its "Page X of Y" label. A finger scrolls the view away from the caret
     * (Find left it on page 180; toward page 1 from the second half, else toward the end), then the label is read while
     * the bar is visible. F-015 is OPEN (the label follows the caret): the row is XFAIL, never a PASS, so the reading
     * view's B3.3 (the native capsule, which shows the right page) cannot close F-015; when the label follows the page
     * on screen the row FAILS until F-015 is closed in the ledger (Known.f015). Read only: nothing is typed, the caret
     * does not move.
     */
    private fun pageLabelInEditMode(ed: Ed) {
        val before = page(ed).optInt("page", -1)
        val back = before > PAGES / 2
        repeat(6) { if (back) ed.swipeDown(300) else ed.swipeUp(300); sleep(150) }
        sleep(1200)
        val onScreen = page(ed).optInt("page", -1)
        val w = try { ed.jsJson(Probes.PILL_SEEN) } catch (e: AssertionError) { JSONObject() }
        val s = Report.shot("page-label-edit-mode")
        val row = Known.f015(w.optString("text"), w.optBoolean("visible"), before, onScreen)
        Report.step("B3.4", "edit mode: the web status bar's page label after a finger scroll (known failure F-015)",
            row.status, row.detail, shots = listOf(s))
    }

    /** the emulator renders with a software GPU (run-real-user.sh passes `-e gpu <emulator -gpu mode>`) */
    private val softwareGpu: Boolean
        get() = androidx.test.platform.app.InstrumentationRegistry.getArguments().getString("gpu", "").let {
            it.contains("swiftshader") || it == "guest"
        }

    /**
     * One search as Find does it. The row PASSES when the match count and the selection are right AND the view shows
     * the match's page. Returns whether the right text is selected (the flow goes on with it even when the view did
     * not move, so one defect does not hide the next steps).
     */
    private fun findRow(ed: Ed, id: String, title: String, text: String, fromStart: Boolean, wantPage: Int,
                        wantCount: Int = 1): Boolean {
        val r = ed.jsJson(Probes.find(text, fromStart))
        sleep(900)                                  // the view settles after the jump
        val pg = page(ed)
        val p = pg.optInt("page", -1)
        val (pillText, _) = pill(ed)
        val s = Report.shot("find-${id.lowercase()}")
        val selOk = r.optInt("n", -1) == wantCount && r.optString("sel") == text
        val ok = selOk && abs(p - wantPage) <= 1
        Report.step(id, title, if (ok) "PASS" else "FAIL",
            "matches ${r.optInt("n", -1)} (want $wantCount), selected '${r.optString("sel")}', page on screen $p (want $wantPage)," +
                " page indicator '$pillText', pages laid out ${pg.optInt("pages")}, search ${r.optInt("ms", -1)} ms" +
                (if (r.has("inTable")) ", in a table: ${r.opt("inTable")}" else "") +
                (if (selOk && !ok) " - the match is selected but the view did not go to it" else ""),
            r.optLong("ms", -1), listOf(s))
        return selOk
    }

    private fun count(ed: Ed, text: String): Int = (ed.js(Probes.count(text)) as? Number)?.toInt() ?: -1

    /**
     * Home's Recent row of [file] - the button a user taps: on a phone the whole row, on a tablet the file's card. Its
     * accessibility label starts with the file's name ("real-200p, Document (.docx), In another app · 7:08 PM";
     * HomeScreen RecentRow / GridItem), and it has no text of its own: a text search finds no row on a phone and, on a
     * tablet, only the name under the card, which does not open the file (run 47884478505: A4 and B10 phone found no
     * row while the screenshots show them; B10 tablet tapped the name and nothing opened in 90 s).
     */
    private fun recentRow(file: String): androidx.test.uiautomator.BySelector =
        androidx.test.uiautomator.By.descStartsWith(file.substringBeforeLast('.') + ", ").clickable(true)

    private fun memRow(id: String, title: String): JSONObject {
        val m = memory()
        Report.metric("memory.$id", m)
        Report.step(id, title, "INFO", "PSS app ${m.optLong("appPssKb") / 1024} MB + WebView renderer " +
            "${m.optLong("rendererPssKb") / 1024} MB = ${m.optLong("totalPssKb") / 1024} MB")
        return m
    }

    /** the native Find / Share controls a user would tap (text or description, English or Arabic) */
    private fun control(p: String): Boolean =
        Ui.dev.findObjects(androidx.test.uiautomator.By.desc(Pattern.compile(p, Pattern.CASE_INSENSITIVE))).isNotEmpty() ||
            Ui.dev.findObjects(androidx.test.uiautomator.By.text(Pattern.compile(p, Pattern.CASE_INSENSITIVE))).isNotEmpty()

    /**
     * Opens the editor bar's ⋮ menu (description "More options" / "المزيد"): on main, Find and Share sit there, as on
     * iOS (editor-chrome DocumentMenu). False when the bar has no such button. Close it again with Back.
     */
    private fun openMoreMenu(): Boolean {
        val more = Ui.dev.findObject(androidx.test.uiautomator.By.desc(Pattern.compile("^(more options|المزيد)$", Pattern.CASE_INSENSITIVE)))
            ?: return false
        more.click()
        sleep(800)
        return true
    }

    /**
     * A Word document the user did not just create opens in the reading view (setting "Open files in reading view",
     * on by default, iOS ReadingModel): the user taps Edit in the top bar before typing. Taps it as a user does. Without
     * this the harness typed into the reading view (real-user run 47669708288: B5.0 inputType 0, B5.2 / B6.2 / B7.2 /
     * B11 / C3 / C4 FAIL, while runs 1-3 on dryrun-1, which had no reading view, passed them).
     */
    private fun tapEdit(id: String) {
        val label = Pattern.compile("^(edit|تحرير)$", Pattern.CASE_INSENSITIVE)
        val title = "tap Edit (the document opened in the reading view)"
        val button = Ui.dev.wait(androidx.test.uiautomator.Until.findObject(androidx.test.uiautomator.By.text(label)), 5_000)
        if (button == null) {
            Report.step(id, title, "INFO", "no Edit button on screen: the editor is already editing", shots = listOf(Report.shot("edit-$id")))
            return
        }
        button.click()
        val gone = Ui.dev.wait(androidx.test.uiautomator.Until.gone(androidx.test.uiautomator.By.text(label)), 5_000) == true
        sleep(500)
        Report.step(id, title, if (gone) "PASS" else "FAIL",
            if (gone) "tapped; the bar no longer offers Edit" else "tapped; Edit is still on screen", shots = listOf(Report.shot("edit-$id")))
    }

    private fun closeWithBack(ed: Ed, id: String) {
        val t0 = now()
        var presses = 0
        while (!ed.destroyed() && presses < 4) {
            Ui.dev.pressBack()
            presses++
            poll(8_000, 200) { ed.destroyed() }
        }
        val ok = ed.destroyed()
        val s = Report.shot("after-back")
        Report.step(id, "Back closes the editor (saves if changed)", if (ok) "PASS" else "FAIL",
            "$presses Back press(es); in front now: ${inFront()}", now() - t0, listOf(s))
        if (!ok) ed.close()
    }

    private fun keepSaved(ed: Ed, as_: String): Int {
        val b = ed.savedBytes()
        File(Report.dir, as_).writeBytes(b)
        return b.size
    }

    // ------------------------------------------------------------------------------------------------- tests

    /** A: the real delivery of all three documents from the system Files app, then Recent. */
    @Test
    fun a_openWithFromTheFilesApp() {
        begin("a-open-with")
        signIn("A0")
        for ((i, name) in listOf(DOCX, XLSX, PPTX).withIndex()) {
            val ed = realOpen("A${i + 1}", name, 60_000)
            ed?.close()
        }
        // Recent on Home: every document opened above should be listed
        Kit.shell("am start -W -n $PKG/.MainActivity")
        poll(15_000) { activities().any { it.javaClass.simpleName == "MainActivity" } }
        Ui.dev.wait(androidx.test.uiautomator.Until.hasObject(recentRow(PPTX)), 8_000)
        sleep(1500)
        val all = listOf(DOCX, XLSX, PPTX)
        val listed = all.filter { Ui.dev.hasObject(recentRow(it)) }.toMutableList()
        val s = Report.shot("home-recent")
        if (listed.size < all.size) {
            // the oldest row may sit below the fold of a small screen: scroll Home once, as a user would
            val x = Ui.dev.displayWidth / 2
            Ui.dev.swipe(x, Ui.dev.displayHeight * 3 / 4, x, Ui.dev.displayHeight / 3, 20)
            sleep(800)
            all.filterTo(listed) { it !in listed && Ui.dev.hasObject(recentRow(it)) }
        }
        Report.step("A4", "Home's Recent lists the documents opened with Open with",
            if (listed.size == 3) "PASS" else "FAIL", "listed: ${all.filter { it in listed }} of [$DOCX, $XLSX, $PPTX]" +
                (if (listed.size < 3) "; screen: ${Ui.dump().take(700)}" else ""), shots = listOf(s))
        end()
    }

    /** B: the 200-page document - open, scroll every page, find, edit p.50, bold p.75, table p.100, save, reopen. */
    @Test
    fun b_twoHundredPages() {
        begin("b-200p")
        signIn("B0")
        val (ed0, openMs) = open("B1", DOCX, 60_000)
        var ed = ed0
        Report.metric("path", ed.how)
        Report.metric("open.atReady", ed.atReady)
        // B1.5: Find as soon as the document is on screen, while its pages are still being laid out (a user who
        // searches right away); B4.1 repeats the same search after all pages are laid out
        val early = page(ed).optInt("pages", -1)
        findRow(ed, "B1.5", "find 'Zanzibar' as soon as the document is on screen ($early page(s) laid out so far): " +
            "3 matches, the view goes to page 30", "Zanzibar", true, 30, 3)
        // B2: pagination of all 200 pages
        val t0 = now()
        var pages = -1
        val laidOut = poll(LAYOUT_BUDGET_MS * 2, 500) { pages = page(ed).optInt("pages", -1); pages >= PAGES }
        sleep(1500)
        pages = page(ed).optInt("pages", -1)
        val layoutMs = now() - t0
        Report.metric("open.readyMs", openMs)
        Report.metric("open.engineMs", ed.openMs())
        Report.metric("open.layoutMs", layoutMs)
        Report.metric("pages", pages)
        // back to the top (B1.5 left the view on page 30): caret to the start, view to page 1
        ed.js("var a=window.__xrApi;try{a.WordControl.m_oLogicDocument.MoveCursorToStartPos(false);}catch(e){}" +
            "try{a.goToPage(0);}catch(e){}return 1;")
        sleep(1200)
        val s0 = Report.shot("page-001")
        Report.step("B2", "opened and paginated (${ed.how})",
            if (laidOut && openMs <= READY_BUDGET_MS && layoutMs <= LAYOUT_BUDGET_MS) "PASS" else "FAIL",
            "on screen $openMs ms after the open (budget $READY_BUDGET_MS), engine 'ready' ${ed.openMs()} ms, all pages " +
                "counted after $layoutMs ms more (budget $LAYOUT_BUDGET_MS)", openMs, listOf(s0))
        Report.step("B2.1", "page count", if (pages == PAGES) "PASS" else "FAIL", "the engine counts $pages pages (want $PAGES)")
        memRow("B2.2", "memory after open")

        // B3: scroll every page with a finger, a screenshot every 20th page, frame stats (from page 1, see B2)
        Kit.shell("dumpsys gfxinfo $PKG reset")
        val shots = mutableListOf(s0)
        val ts = now()
        var swipes = 0
        var stuck = 0
        var lastY = -1
        var next = 20
        var p = page(ed)
        val seen = sortedSetOf<Int>()
        while (swipes < MAX_SWIPES && now() - ts < 25 * 60_000L) {
            ed.swipeUp(300)
            swipes++
            sleep(120)
            p = page(ed)
            val cur = p.optInt("page", -1)
            seen += cur
            if (cur >= next) {
                shots += Report.shot("page-%03d".format(cur))
                next = (cur / 20 + 1) * 20
            }
            val y = p.optInt("y", -1)
            stuck = if (y == lastY) stuck + 1 else 0
            lastY = y
            if (cur >= pages || (p.optInt("ymax", 0) > 0 && y >= p.optInt("ymax") - 1)) break
            if (stuck >= 6) break
        }
        val scrollMs = now() - ts
        // the page indicator as the user sees it, read before anything else (the capsule fades 1.5 s after the page stops)
        var indicator = visibleIndicator(ed)
        var indicatorPage = p.optInt("page")
        var indicatorShot = Report.shot("page-indicator-after-scroll")
        val gfxRaw = Kit.shell("dumpsys gfxinfo $PKG")
        Report.keep("gfxinfo-scroll.txt", gfxRaw)
        val g = gfx(gfxRaw)
        Report.metric("scroll", JSONObject().put("ms", scrollMs).put("swipes", swipes).put("lastPage", p.optInt("page"))
            .put("pagesSeen", seen.size).put("gfx", g))
        val reachedEnd = p.optInt("page") >= pages && pages > 0
        if (reachedEnd && !shots.any { it.contains("page-%03d".format(pages)) }) shots += Report.shot("page-%03d".format(pages))
        Report.step("B3", "scroll all pages with a finger, a screenshot every 20th page", if (reachedEnd) "PASS" else "FAIL",
            "$swipes swipes in $scrollMs ms, last page on screen ${p.optInt("page")} of $pages (" +
                (if (stuck >= 6) "the view stopped moving" else "end reached") + "), ${seen.size} distinct pages seen",
            scrollMs, shots)
        val jank = g.optDouble("jankyPct", -1.0)
        // the same swipes on the system Settings list of this emulator (run-real-user.sh, before the tests)
        val cal = gfx(Kit.shell("cat /data/local/tmp/xr-calib-gfx.txt"))
        Report.metric("scroll.calibrationSettings", cal)
        Report.step("B3.1", "scroll smoothness (dumpsys gfxinfo" + (if (softwareGpu) ", software-GPU emulator: numbers only" else "") + ")",
            if (softwareGpu) "INFO" else if (jank in 0.0..JANK_BUDGET_PCT) "PASS" else "FAIL",
            "frames ${g.optInt("frames")}, janky ${g.optInt("janky")} (${jank}%, budget $JANK_BUDGET_PCT% on a hardware GPU), p50 " +
                "${g.optInt("p50Ms")} ms, p90 ${g.optInt("p90Ms")} ms, p95 ${g.optInt("p95Ms")} ms, p99 ${g.optInt("p99Ms")} ms; " +
                "${if (swipes > 0) scrollMs / swipes else 0} ms per swipe. The system Settings list on this emulator: " +
                "${cal.optInt("frames")} frames, janky ${cal.optDouble("jankyPct", -1.0)}%, p50 ${cal.optInt("p50Ms")} ms, " +
                "p90 ${cal.optInt("p90Ms")} ms")
        var nudged = ""
        if (indicator.page <= 0) {
            // gone before it was read (a slow screenshot): a short drag back shows it again, the page on screen is re-read
            ed.nudgeBack()
            indicator = visibleIndicator(ed)
            indicatorPage = page(ed).optInt("page")
            indicatorShot = Report.shot("page-indicator-after-nudge")
            nudged = " (read again after a short drag back)"
        }
        val (webText, _) = pill(ed)
        Report.step("B3.3", "the page indicator shows the page on screen after scrolling",
            if (indicator.page > 0 && abs(indicator.page - indicatorPage) <= 1) "PASS" else "FAIL",
            "indicator '${indicator.text}' from ${indicator.source}$nudged, page on screen $indicatorPage; the web " +
                "status bar's label (hidden in the reading view) says '$webText'", shots = listOf(indicatorShot))
        memRow("B3.2", "memory after scrolling 200 pages")

        // B4: find a word (the editor's search; first match, then Find next twice)
        var findControl = control("^(find|search|find and replace|بحث|البحث)$")
        val controlsShot = Report.shot("editor-controls")
        var findWhere = "on the editor screen"
        if (!findControl && openMoreMenu()) {
            // the user's next place to look: the bar's ⋮ menu
            findControl = control("^(find|بحث)$")
            findWhere = "in the bar's ⋮ menu (More options)"
            Report.shot("editor-more-menu")
            Ui.dev.pressBack()
            sleep(500)
        }
        Report.step("B4.0", "a Find control is on the editor screen or in its ⋮ menu", if (findControl) "PASS" else "FAIL",
            if (findControl) "found $findWhere" else "no control labelled Find / Search / بحث on screen or in the ⋮ menu (text or description)",
            shots = listOf(controlsShot))
        findRow(ed, "B4.1", "find 'Zanzibar' from the top: 3 matches, first on page 30", "Zanzibar", true, 30, 3)
        findRow(ed, "B4.2", "find next: page 120", "Zanzibar", false, 120, 3)
        findRow(ed, "B4.3", "find next: page 180", "Zanzibar", false, 180, 3)

        // B5: fix the typo on page 50 through the keyboard (first Edit: the document opened in the reading view)
        tapEdit("B4.9")
        pageLabelInEditMode(ed)
        try { Ime.select() } catch (e: Throwable) { android.util.Log.w("XrRealUser", "ime select: $e") }
        val focused = ed.focus()
        Report.step("B5.0", "the editor takes the keyboard (tap on the page)", if (focused) "PASS" else "FAIL",
            "keyboard: ${Ime.ping()}")
        if (findRow(ed, "B5.1", "find the typo 'recieve' (page 50)", "recieve", true, 50)) {
            val rep = ed.type("receive", "b-typo")
            sleep(1500)
            val gone = count(ed, "recieve")
            val fixed = count(ed, "will receive the updated price list")
            val s = Report.shot("page-050-edited")
            Report.step("B5.2", "type 'receive' over it", if (rep.optBoolean("ok") && gone == 0 && fixed == 1) "PASS" else "FAIL",
                "keyboard ok=${rep.optBoolean("ok")}; 'recieve' now $gone time(s), 'will receive the updated price list' $fixed time(s)",
                shots = listOf(s))
        } else Report.step("B5.2", "type 'receive' over it", "SKIP", "the typo was not found")

        // B6: bold an Arabic phrase on page 75
        if (findRow(ed, "B6.1", "find the Arabic phrase on page 75", ARABIC_BOLD, true, 75)) {
            val r = ed.js("return window.__xrToggle ? __xrToggle('bold', false) : 'no toggle';")
            sleep(800)
            val b = ed.jsJson(Probes.BOLD)
            val s = Report.shot("page-075-bold")
            Report.step("B6.2", "Bold on the selection", if (r == "ok" && (b.optBoolean("b") || b.optBoolean("bcs"))) "PASS" else "FAIL",
                "toggle: $r; bold ${b.opt("b")}, complex-script bold ${b.opt("bcs")}", shots = listOf(s))
        } else Report.step("B6.2", "Bold on the selection", "SKIP", "the phrase was not found")

        // B7: type in the table on page 100 (after the reference in its second row)
        if (findRow(ed, "B7.1", "find 'REF-100-B' in the table on page 100", "REF-100-B", true, 100)) {
            val k = ed.key("KEYCODE_MOVE_END", "b-table-end")
            val rep = ed.type(" approved", "b-table")
            sleep(1500)
            val n = count(ed, "REF-100-B approved")
            val s = Report.shot("page-100-table")
            Report.step("B7.2", "End, then type ' approved' in the cell", if (k.optBoolean("ok") && rep.optBoolean("ok") && n == 1) "PASS" else "FAIL",
                "keyboard ok=${rep.optBoolean("ok")} (End ok=${k.optBoolean("ok")}); 'REF-100-B approved' $n time(s)",
                shots = listOf(s))
        } else Report.step("B7.2", "End, then type ' approved' in the cell", "SKIP", "the reference was not found")

        // B8: save
        try {
            val ms = ed.save()
            val size = keepSaved(ed, "saved-200p.docx")
            Report.metric("saveMs", ms)
            Report.step("B8", "Save", if (ms <= SAVE_BUDGET_MS) "PASS" else "FAIL",
                "saved in $ms ms (budget $SAVE_BUDGET_MS), $size bytes (kept as saved-200p.docx for the python check)", ms,
                listOf(Report.shot("saved")))
        } catch (e: AssertionError) {
            Report.step("B8", "Save", "FAIL", e.message ?: "save failed", shots = listOf(Report.shot("save-failed")))
        }
        memRow("B8.1", "memory after the edits and the save")
        ed.keepLog("b-200p")

        // B9: close with Back, reopen from Recent
        closeWithBack(ed, "B9")
        Kit.shell("am start -W -n $PKG/.MainActivity")
        poll(15_000) { activities().any { it.javaClass.simpleName == "MainActivity" } }
        sleep(1500)
        val row = Ui.dev.wait(androidx.test.uiautomator.Until.findObject(recentRow(DOCX)), 8_000)
        var reopened: Ed? = null
        val tr = now()
        if (row != null) {
            row.click()
            poll(90_000, 500) { reopened = editorInFront(DOCX); reopened?.ready() == true }
        }
        val sr = Report.shot("reopen-from-recent")
        Report.step("B10", "reopen from Recent", if (reopened != null) "PASS" else "FAIL",
            if (row == null) "'real-200p' is not in Home's Recent. In front: ${inFront()}; screen: ${Ui.dump().take(700)}"
            else if (reopened == null) "the Recent row opened ${inFront()}, not the editor with $DOCX" else "ready in ${now() - tr} ms",
            now() - tr, listOf(sr))
        if (reopened == null) {
            reopened = if (ed.how == "engine-direct") {
                val f = File(com.xrero.office.editor.Blanks.documents(Kit.app), DOCX)
                val e2 = openDirect(f)
                poll(240_000, 300) { e2.ready() }
                Report.step("B10.1", "engine-direct reopen of the saved file", if (e2.ready()) "PASS" else "FAIL", "ready=${e2.ready()}")
                e2
            } else open("B10.1", DOCX, 60_000).first
        }
        ed = reopened!!
        poll(LAYOUT_BUDGET_MS * 2, 500) { page(ed).optInt("pages", -1) >= PAGES }
        val typoGone = count(ed, "recieve") == 0 && count(ed, "will receive the updated price list") == 1
        val cell = count(ed, "REF-100-B approved") == 1
        ed.jsJson(Probes.find(ARABIC_BOLD, true))
        sleep(800)
        val bold = ed.jsJson(Probes.BOLD)
        val boldOk = bold.optBoolean("b") || bold.optBoolean("bcs")
        val pagesAfter = page(ed).optInt("pages")
        Report.step("B11", "after reopening: every edit is there", if (typoGone && cell && boldOk && pagesAfter == PAGES) "PASS" else "FAIL",
            "typo fixed: $typoGone; table cell typed: $cell; Arabic phrase bold: $boldOk; pages: $pagesAfter",
            shots = listOf(Report.shot("reopened-page-075")))

        // B12: the page indicator with the fix proposed for web/xr-host.js, injected here only (the app is unchanged)
        repeat(8) { ed.swipeUp(300); sleep(150) }
        sleep(1000)
        val (beforeText, beforePage) = pill(ed)
        val onScreenBefore = page(ed).optInt("page")
        val shotBefore = Report.shot("page-indicator-without-fix")
        val inj = ed.js(Probes.PILL_FIX)
        repeat(8) { ed.swipeUp(300); sleep(150) }
        sleep(1000)
        val (afterText, afterPage) = pill(ed)
        val onScreenAfter = page(ed).optInt("page")
        val fixWorks = afterPage > 0 && abs(afterPage - onScreenAfter) <= 1
        Report.step("B12", "page indicator with the fix proposed for web/xr-host.js (injected by the test only)", "INFO",
            "without: indicator '$beforeText' while page $onScreenBefore is on screen (matches: " +
                "${beforePage > 0 && abs(beforePage - onScreenBefore) <= 1}); injection: $inj; with it: indicator '$afterText' " +
                "while page $onScreenAfter is on screen (fix works: $fixWorks)",
            shots = listOf(shotBefore, Report.shot("page-indicator-with-fix")))
        Report.metric("pillFix", JSONObject().put("before", beforeText).put("pageBefore", onScreenBefore)
            .put("after", afterText).put("pageAfter", onScreenAfter).put("works", fixWorks))
        ed.close()
        end()
    }

    /** C: the 60-second flow - open, read, fix a typo, bold, save, share. */
    @Test
    fun c_sixtySecondFlow() {
        begin("c-60s")
        signIn("C0")
        val tAll = now()
        var tFlow = tAll
        val ed: Ed = realOpen("C1", DOCX_60S, 30_000) ?: run {
            tFlow = now()
            directOpen("C1.4", DOCX_60S).first
        }
        Report.metric("path", ed.how)
        // read: three screens
        repeat(3) { ed.swipeUp(400); sleep(300) }
        Report.step("C2", "read (three screens)", "PASS", "on page ${page(ed).optInt("page")}", shots = listOf(Report.shot("read")))
        // fix the typo (first Edit: the document opened in the reading view)
        tapEdit("C2.1")
        try { Ime.select() } catch (e: Throwable) { android.util.Log.w("XrRealUser", "ime select: $e") }
        val focused = ed.focus()
        var typo = false
        if (focused && findRow(ed, "C3.1", "find the typo 'teh' (page 3)", "teh", true, 3)) {
            val rep = ed.type("the", "c-typo")
            sleep(1200)
            typo = rep.optBoolean("ok") && count(ed, "teh") == 0 && count(ed, "explains the main results") == 1
        }
        Report.step("C3", "fix the typo ('teh' -> 'the')", if (typo) "PASS" else "FAIL",
            "keyboard focused=$focused, fixed=$typo", shots = listOf(Report.shot("typo-fixed")))
        // bold
        var bold = false
        if (findRow(ed, "C4.1", "find 'critically' (page 3)", "critically", true, 3)) {
            val r = ed.js("return window.__xrToggle ? __xrToggle('bold', false) : 'no toggle';")
            sleep(600)
            bold = r == "ok" && ed.jsJson(Probes.BOLD).optBoolean("b")
        }
        Report.step("C4", "Bold", if (bold) "PASS" else "FAIL", "bold=$bold", shots = listOf(Report.shot("bold")))
        // save
        var saved = false
        try {
            val ms = ed.save()
            keepSaved(ed, "saved-60s.docx")
            saved = true
            Report.step("C5", "Save", "PASS", "saved in $ms ms", ms)
        } catch (e: AssertionError) {
            Report.step("C5", "Save", "FAIL", e.message ?: "")
        }
        // share: a Share control on the editor screen or in the bar's ⋮ menu ("Share…"), then the system share sheet
        val shareLabel = Pattern.compile("^(share|مشاركة)…?$", Pattern.CASE_INSENSITIVE)
        var shareCtl = Ui.dev.findObject(androidx.test.uiautomator.By.desc(shareLabel))
            ?: Ui.dev.findObject(androidx.test.uiautomator.By.text(shareLabel))
        var shareWhere = "on the editor screen"
        if (shareCtl == null && openMoreMenu()) {
            shareCtl = Ui.dev.findObject(androidx.test.uiautomator.By.text(shareLabel))
            shareWhere = "in the bar's ⋮ menu"
            if (shareCtl == null) { Ui.dev.pressBack(); sleep(500) }
        }
        var shared = false
        if (shareCtl != null) {
            shareCtl.click()
            shared = Ui.dev.wait(androidx.test.uiautomator.Until.hasObject(
                androidx.test.uiautomator.By.pkg(Pattern.compile("android|com\\.android\\.intentresolver|com\\.google\\.android\\.intentresolver"))), 8_000)
        }
        Report.step("C6", "Share", if (shared) "PASS" else "FAIL",
            if (shareCtl == null) "no Share control on the editor screen or in its ⋮ menu (text or description 'Share' / 'مشاركة')"
            else "Share $shareWhere; share sheet shown: $shared", shots = listOf(Report.shot("share")))
        if (shared) Ui.dev.pressBack()
        val flowMs = now() - tFlow
        val allMs = now() - tAll
        Report.metric("flowMs", flowMs)
        Report.metric("allMs", allMs)
        Report.step("C7", "the whole flow within 60 s", if (ed.how == "real" && allMs <= FLOW_BUDGET_MS && typo && bold && saved && shared) "PASS" else "FAIL",
            "open -> share: ${allMs} ms on the ${ed.how} path" + (if (ed.how != "real") " (engine part alone: $flowMs ms)" else "") +
                "; steps ok: typo=$typo bold=$bold saved=$saved shared=$shared", allMs)
        ed.keepLog("c-60s")
        ed.close()
        end()
    }

    /** D: the 30-sheet workbook - open, every tenth sheet, save. */
    @Test
    fun d_workbook30Sheets() {
        begin("d-xlsx")
        signIn("D0")
        val (ed, openMs) = open("D1", XLSX, 60_000)
        Report.metric("path", ed.how)
        sleep(1500)
        val sh = ed.jsJson(Probes.SHEETS)
        Report.metric("open.readyMs", openMs)
        Report.step("D2", "opened with 30 sheets (${ed.how})", if (sh.optInt("n") == 30 && openMs <= READY_BUDGET_MS) "PASS" else "FAIL",
            "ready $openMs ms (budget $READY_BUDGET_MS); sheets ${sh.optInt("n")}; first '${sh.optJSONArray("names")?.optString(0)}', " +
                "last '${sh.optJSONArray("names")?.optString(29)}'", openMs, listOf(Report.shot("sheet-01")))
        val shots = mutableListOf<String>()
        var ok = true
        val times = ArrayList<Long>()
        for (i in listOf(9, 19, 29)) {
            val t = now()
            val r = (ed.js(Probes.showSheet(i)) as? Number)?.toInt()
            sleep(800)
            times += now() - t
            shots += Report.shot("sheet-%02d".format(i + 1))
            if (r != i) ok = false
        }
        Report.step("D3", "sheets 10, 20 and 30 on screen", if (ok) "PASS" else "FAIL", "switch + paint ms: $times", shots = shots)
        memRow("D3.1", "memory with the workbook open")
        try {
            val ms = ed.save()
            val size = keepSaved(ed, "saved-30sheets.xlsx")
            Report.step("D4", "Save", if (ms <= SAVE_BUDGET_MS) "PASS" else "FAIL", "saved in $ms ms, $size bytes", ms)
        } catch (e: AssertionError) {
            Report.step("D4", "Save", "FAIL", e.message ?: "")
        }
        ed.keepLog("d-xlsx")
        closeWithBack(ed, "D5")
        end()
    }

    /** E: the 60-slide deck - open, slides 30 and 60, save. */
    @Test
    fun e_deck60Slides() {
        begin("e-pptx")
        signIn("E0")
        val (ed, openMs) = open("E1", PPTX, 60_000)
        Report.metric("path", ed.how)
        sleep(1500)
        val sl = ed.jsJson(Probes.SLIDES)
        Report.metric("open.readyMs", openMs)
        Report.step("E2", "opened with 60 slides (${ed.how})", if (sl.optInt("n") == 60 && openMs <= READY_BUDGET_MS) "PASS" else "FAIL",
            "ready $openMs ms (budget $READY_BUDGET_MS); slides ${sl.optInt("n")}", openMs, listOf(Report.shot("slide-01")))
        val shots = mutableListOf<String>()
        var ok = true
        val times = ArrayList<Long>()
        for (i in listOf(29, 59)) {
            val t = now()
            val r = ed.js(Probes.goSlide(i))?.toString().orEmpty()
            sleep(800)
            times += now() - t
            shots += Report.shot("slide-%02d".format(i + 1))
            if (!r.startsWith("ok") || !r.endsWith(" $i")) ok = false
        }
        Report.step("E3", "slides 30 and 60 on screen", if (ok) "PASS" else "FAIL", "go + paint ms: $times", shots = shots)
        memRow("E3.1", "memory with the deck open")
        try {
            val ms = ed.save()
            val size = keepSaved(ed, "saved-60slides.pptx")
            Report.step("E4", "Save", if (ms <= SAVE_BUDGET_MS) "PASS" else "FAIL", "saved in $ms ms, $size bytes", ms)
        } catch (e: AssertionError) {
            Report.step("E4", "Save", "FAIL", e.message ?: "")
        }
        ed.keepLog("e-pptx")
        closeWithBack(ed, "E5")
        end()
    }
}
