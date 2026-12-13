package com.xrero.office.engine

import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.xrero.office.bridge.WebViewSupport
import com.xrero.office.editor.OfficeKind
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.w3c.dom.Element
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.math.abs

/**
 * F-005 on the device: the shipped Arabic gallery templates' right-to-left tables (w:bidiVisual) survive open ->
 * save -> reopen -> save in the REAL editor (WebView, x2t WebAssembly, the editors asset pack as packaged).
 *
 * For minutes.docx and cv.docx (2 right-to-left tables each): copied from the APK's assets into Documents, opened in
 * Arabic, the engine must hold every table as right-to-left (CTablePr.BidiVisual, read from x2t's tblPr item 22) and
 * report the fix in (window.__xrRtlTables, scripts/patch_rtl_tables.py); saved through the app's own save; the file
 * must have the same number of w:bidiVisual tables as the template; then opened AGAIN from that saved file, checked and
 * saved again (the second save proves the flag is read back from a file the app itself wrote). The saved files are kept
 * (rtl-tables-<name>-save1/2.docx) for scripts/engine/check_engine.py's independent check.
 * Before the fix: the engine holds 0 right-to-left tables and the saved file has 0 w:bidiVisual.
 *
 * Round 2 (each table's DIRECTION through save, as Word computes it - [TableDirections], the rule of
 * scripts/engine/table_direction.py; a count of direct w:bidiVisual cannot see a table that turns right-to-left
 * through its style):
 *  - [explicitLeftToRightTableStaysLeftToRight]: minutes.docx changed on the device so that table 1 is right-to-left
 *    only through the default table style and table 2 is <w:bidiVisual w:val="0"/> (left-to-right over that style);
 *    both directions must survive save -> reopen -> save. x2t cannot write w:val="0": with the style's flag saved,
 *    table 2 turned right-to-left in Word (the round-1 fix did that); with it dropped, table 1 turned left-to-right.
 *  - [tableInsertedInArabicBlankHasTheDecidedDirection]: Insert table (api.put_Table, the toolbar's call) in the
 *    Arabic blank, whose default table style is right-to-left by design; the saved table must have the direction of
 *    the owner decision [NEW_TABLE_DIRECTION] (scripts/patch_rtl_tables.py NEW_TABLES, pending; the same value is
 *    checked by scripts/test_patch_rtl_tables.py).
 * The saved files are kept (rtl-tables-mix-save1/2.docx, rtl-tables-newtable-save1.docx) for check_engine.py.
 */
@RunWith(AndroidJUnit4::class)
class RtlTablesTest {

    @Before
    fun webViewCanRunTheEditor() {
        Results.name = "rtl-tables"
        val s = WebViewSupport.check(Kit.app)
        Results.put("webview", s.describe())
        // the API 29 emulator image ships WebView 74: the editor cannot run there (WebViewGateTest covers that screen)
        assumeTrue("editor needs ${WebViewSupport.MIN_MAJOR}+: ${s.describe()}", s.usable)
    }

    @Test
    fun arabicTemplatesKeepRightToLeftTablesThroughSaveAndReopen() {
        val failures = ArrayList<String>()
        // every check of every round is made and recorded (engine-results-rtl-tables.json) before the test fails,
        // so a failing run shows each step: the fix marker, the engine's tables, each saved file
        fun expect(ok: Boolean, what: String) {
            if (!ok) failures += what
        }
        for (name in TEMPLATES) {
            val key = name.substringBefore('.')
            try {
                val f = Kit.fromAssets("web/templates/ar/gallery/$name", "rtl-tables-$name")
                val want = bidiTables(f)
                Results.put("$key.template", want)
                assertTrue("$name: the template has right-to-left tables", want > 0)
                for (round in 1..2) {
                    Kit.open(f, "ar").use { d ->
                        d.waitReady()
                        val m = d.jsJson(MODEL_PROBE)
                        Results.put("$key.open$round", m)
                        Kit.screenshot("rtl-tables-$key-open$round")
                        expect(m.optString("patch") == "1",
                            "$name open $round: the fix is not in the running editor (window.__xrRtlTables = ${m.opt("patch")})")
                        expect(m.optInt("rtl", -1) == want,
                            "$name open $round: ${m.optInt("rtl", -1)} of ${m.optInt("tables", -1)} tables right-to-left in the engine, expected $want")
                        d.save()
                        d.keepFile("rtl-tables-$key-save$round.docx")
                    }
                    val got = bidiTables(f)
                    Results.put("$key.save$round", got)
                    expect(got == want, "$name save $round: $got tables with w:bidiVisual in the saved file, expected $want")
                }
            } catch (e: Throwable) {
                failures += "$name: ${e.message?.take(600)}"
            }
        }
        Results.put("failures", JSONArray(failures))
        assertTrue("right-to-left tables lost:\n" + failures.joinToString("\n"), failures.isEmpty())
    }

    @Test
    fun explicitLeftToRightTableStaysLeftToRight() {
        val failures = ArrayList<String>()
        fun expect(ok: Boolean, what: String) {
            if (!ok) failures += what
        }
        try {
            val f = Kit.fromAssets("web/templates/ar/gallery/minutes.docx", "rtl-tables-mix.docx")
            f.writeBytes(directionMix(f.readBytes()))
            val want = TableDirections.of(f)
            Results.put("mix.template", JSONArray(want))
            assertEquals("the derived file: table 1 right-to-left through the style, table 2 left-to-right", listOf("rtl", "ltr"), want)
            for (round in 1..2) {
                Kit.open(f, "ar").use { d ->
                    d.waitReady()
                    val m = d.jsJson(DIRECTION_PROBE)
                    Results.put("mix.open$round", m)
                    Kit.screenshot("rtl-tables-mix-open$round")
                    expect(m.optString("patch") == "1", "mix open $round: the fix is not in the running editor")
                    expect(m.optJSONArray("eff")?.toString() == "[true,false]",
                        "mix open $round: the engine's effective directions ${m.opt("eff")}, expected [true,false]")
                    d.save()
                    d.keepFile("rtl-tables-mix-save$round.docx")
                }
                val got = TableDirections.of(f)
                Results.put("mix.save$round", JSONArray(got))
                Results.put("mix.save${round}RtlTableStyles", JSONArray(TableDirections.rtlTableStyles(f)))
                expect(got == want, "mix save $round: table directions $got, expected $want (table 2 is <w:bidiVisual w:val=\"0\"/>)")
            }
        } catch (e: Throwable) {
            failures += "mix: ${e.message?.take(600)}"
        }
        Results.put("mix.failures", JSONArray(failures))
        assertTrue("table directions changed by save:\n" + failures.joinToString("\n"), failures.isEmpty())
    }

    @Test
    fun tableInsertedInArabicBlankHasTheDecidedDirection() {
        val failures = ArrayList<String>()
        fun expect(ok: Boolean, what: String) {
            if (!ok) failures += what
        }
        try {
            val f = Kit.blank(OfficeKind.WORD, "ar", "rtl-tables-newtable")
            val styleSays = TableDirections.defaultTableStyleDirection(f)
            Results.put("newtable.blankDefaultTableStyle", styleSays)
            assertEquals("the Arabic blank's default table style is right-to-left (scripts/make_blank_templates.py)", "rtl", styleSays)
            val want = if (NEW_TABLE_DIRECTION == "ltr") "ltr" else styleSays
            Kit.open(f, "ar").use { d ->
                d.waitReady()
                d.js("window.__xrApi.put_Table(3, 2); return 'ok';")
                val m = d.jsJson(DIRECTION_PROBE)
                Results.put("newtable.inserted", m)
                Kit.screenshot("rtl-tables-newtable-inserted")
                expect(m.optInt("tables", -1) == 1, "insert: ${m.opt("tables")} tables in the engine, expected 1")
                expect(m.optString("decision") == NEW_TABLE_DIRECTION,
                    "the running editor's new-table decision is ${m.opt("decision")}, expected $NEW_TABLE_DIRECTION")
                val effWant = if (want == "rtl") "[true]" else "[false]"
                expect(m.optJSONArray("eff")?.toString() == effWant,
                    "insert: the engine's effective direction ${m.opt("eff")}, expected $effWant")
                d.save()
                d.keepFile("rtl-tables-newtable-save1.docx")
            }
            val got = TableDirections.of(f)
            Results.put("newtable.save1", JSONArray(got))
            Results.put("newtable.save1RtlTableStyles", JSONArray(TableDirections.rtlTableStyles(f)))
            expect(got == listOf(want), "saved: the inserted table is $got in Word, expected [$want] (decision $NEW_TABLE_DIRECTION)")
        } catch (e: Throwable) {
            failures += "newtable: ${e.message?.take(600)}"
        }
        Results.put("newtable.failures", JSONArray(failures))
        assertTrue("inserted table direction:\n" + failures.joinToString("\n"), failures.isEmpty())
    }

    /**
     * F-005 PART 2 (the screen, scripts/patch_rtl_table_layout.py): minutes.docx's two right-to-left tables are DRAWN
     * mirrored, and a real touch, the keyboard and typing work on the mirrored picture, in the editor as packaged:
     *  - the fix is in the running editor (window.__xrRtlLayout);
     *  - each right-to-left table's first row has its logical FIRST cell on the right (the cells' content frames, as
     *    the engine laid them out);
     *  - a real tap (MotionEvent through the input system) 6 mm inside the right edge of table 1's column, on its
     *    second row, puts the caret in that row's logical first cell - Word draws it there; before the fix the tap
     *    landed in the row's last cell;
     *  - Tab (a key event of the test keyboard) moves to the row's next cell, drawn on its LEFT;
     *  - typing safety in that right-to-left cell: the Arabic typing-safety sequence of the typing tests (Arabic
     *    sentence, ASCII sentence, 5x Enter, Bold, the bold word; engine/typing-gboard.json "ar", replayed by the test
     *    keyboard over Tab's selection of the cell), every paragraph exactly as typed in that cell, Bold on at the
     *    caret, Select All selects it all, saved: rtl-tables-layout-save1.docx keeps both right-to-left tables and
     *    the typed cell's paragraphs (kept; scripts/engine/check_engine.py checks the typed cell, the bold run and
     *    both right-to-left tables independently).
     * Every other table shape (merged cells, nested table, page break, column selection, insert, resize) and the
     * unchanged left-to-right drawing: scripts/engine/rtl_table_layout_check.js in rtl-tables.yml.
     */
    @Test
    fun rightToLeftTablesAreDrawnMirrored() {
        val failures = ArrayList<String>()
        fun expect(ok: Boolean, what: String) {
            if (!ok) failures += what
        }
        fun paras(o: JSONObject): List<String> {
            val a = o.optJSONArray("paras") ?: return emptyList()
            return (0 until a.length()).map { a.optString(it).trimEnd('\r', '\n') }
        }
        fun place(o: JSONObject) = "table ${o.opt("table")} row ${o.opt("row")} cell ${o.opt("cell")} " +
            "(content x ${o.opt("cx")} mm, caret x ${o.opt("x")} mm) ${o.optJSONArray("paras")}"
        try {
            val corpus = JSONObject(InstrumentationRegistry.getInstrumentation().context.assets
                .open("engine/typing-gboard.json").use { it.readBytes().toString(Charsets.UTF_8) })
            val seq = corpus.getJSONObject("sequences").getJSONObject("ar")
            val delay = corpus.optInt("keyDelayMs", 60)
            val typed = (0 until seq.getJSONArray("expect").length()).map { seq.getJSONArray("expect").getString(it) }
            Ime.select()
            val f = Kit.fromAssets("web/templates/ar/gallery/minutes.docx", "rtl-tables-layout.docx")
            Kit.open(f, "ar").use { d ->
                d.waitReady()
                var layer: Any? = null
                runCatching {
                    Kit.waitFor("android input layer installed", 30_000, 300) {
                        layer = d.js(EngineSpikeTest.LAYER_JS)
                        layer == "installed"
                    }
                }
                Results.put("layout.inputLayer", layer)
                val m = d.jsJson(LAYOUT_PROBE)
                Results.put("layout.open", m)
                Kit.screenshot("rtl-tables-layout-open")
                expect(m.optString("patch") == "1",
                    "the layout fix is not in the running editor (window.__xrRtlLayout = ${m.opt("patch")})")
                val order = m.optJSONArray("order") ?: JSONArray()
                expect(order.length() == 2, "${order.length()} right-to-left tables in the engine, expected 2")
                for (i in 0 until order.length()) {
                    val xs = order.getJSONArray(i)
                    val rightToLeft = xs.length() >= 2 &&
                        (1 until xs.length()).all { xs.optDouble(it, Double.NaN) < xs.optDouble(it - 1, Double.NaN) }
                    expect(rightToLeft, "table ${i + 1}: its first row's cells are not drawn right to left (content x $xs)")
                }
                // the tap (again, from the point as it is then, if the first one only brought the keyboard)
                var at = JSONObject()
                for (attempt in 1..3) {
                    val p = if (attempt == 1) m else d.jsJson(LAYOUT_PROBE)
                    Results.put("layout.tapPoint$attempt", JSONObject().put("fx", p.opt("fx")).put("fy", p.opt("fy")))
                    d.tap(p.getDouble("fx").toFloat(), p.getDouble("fy").toFloat())
                    try {
                        Kit.waitFor("caret in a table cell + keyboard connected", 15_000, 300) {
                            at = d.jsJson(WHERE_PROBE)
                            at.optInt("table", -1) >= 0 && Ime.ping().optBoolean("connection")
                        }
                        break
                    } catch (e: AssertionError) {
                        Results.put("layout.tapAttempt$attempt", at)
                    }
                }
                Results.put("layout.tap", at)
                expect(at.optInt("table", -1) == 0 && at.optInt("row", -1) == 1 && at.optInt("cell", -1) == 0,
                    "a tap 6 mm inside the right edge of table 1 (row 2) put the caret in ${place(at)}; expected that " +
                        "row's first cell (0), drawn on the right")
                Ime.run(JSONArray().put(JSONArray().put("key").put("KEYCODE_TAB")), 100, 30_000)
                var next = JSONObject()
                runCatching {
                    Kit.waitFor("Tab moved the caret", 10_000, 300) {
                        next = d.jsJson(WHERE_PROBE)
                        next.optInt("cell", -1) != at.optInt("cell", -1) || next.optInt("row", -1) != at.optInt("row", -1)
                    }
                }
                Results.put("layout.tab", next)
                expect(next.optInt("table", -1) == 0 && next.optInt("row", -1) == 1 && next.optInt("cell", -1) == 1 &&
                    next.optDouble("cx", 1e9) < at.optDouble("cx", -1e9),
                    "Tab from ${place(at)} went to ${place(next)}; expected the row's next cell (1), drawn on the left")
                // typing safety in that cell (Tab selected its text: the sequence replaces it)
                val parts = seq.getJSONArray("parts")
                for (i in 0 until parts.length()) {
                    if (i == parts.length() - 1) {
                        // Bold only once the editor has typed everything before it (the keyboard's report comes back
                        // before the editor has typed the last calls: a Bold that lands mid-sentence was seen in the
                        // fails-before run 47883520120, tablet, where " the lazy dog." came out non-bold)
                        val before = typed.dropLast(1) + ""
                        var got = JSONObject()
                        runCatching {
                            Kit.waitFor("the text before Bold in the cell", 20_000, 300) {
                                got = d.jsJson(WHERE_PROBE)
                                paras(got) == before
                            }
                        }
                        Results.put("layout.beforeBold", got)
                        val r = d.js("return window.__xrToggle ? __xrToggle('bold', false) : 'no toggle';")
                        expect(r == "ok", "Bold toggle: $r")
                    }
                    val rep = Ime.run(parts.getJSONObject(i).getJSONArray("steps"), delay)
                    File(Kit.out, "ime-rtl-tables-layout-part$i.json").writeText(rep.toString(1))
                    expect(rep.optBoolean("ok"), "keyboard replay of part $i failed: $rep".take(600))
                }
                var cell = JSONObject()
                runCatching {
                    Kit.waitFor("typed text in the cell", 20_000, 500) {
                        cell = d.jsJson(WHERE_PROBE)
                        paras(cell) == typed
                    }
                }
                Results.put("layout.typed", cell)
                expect(cell.optInt("table", -1) == 0 && cell.optInt("row", -1) == 1 && cell.optInt("cell", -1) == 1 &&
                    paras(cell) == typed, "typing safety in the right-to-left cell: expected $typed in table 0 row 1 " +
                        "cell 1, the caret is in ${place(cell)}")
                val probe = d.jsJson(Doc.WORD_PROBE)
                Results.put("layout.boldAtCaret", probe.opt("bold"))
                expect(probe.opt("bold") == true, "Bold is not on at the caret after the bold word")
                Kit.screenshot("rtl-tables-layout-typed")
                val all = d.js("return window.__xrEditMenu ? __xrEditMenu('selectall') : 'no edit menu';")
                expect(all == "ok", "Select All: $all")
                val sel = d.jsJson(Doc.WORD_PROBE).optString("sel")
                Results.put("layout.selectAll", sel)
                val flat = sel.filterNot { it.isWhitespace() }
                for (p in typed) expect(flat.contains(p.filterNot { it.isWhitespace() }), "Select All misses '$p'")
                Kit.screenshot("rtl-tables-layout-select-all")
                d.save()
                d.keepFile("rtl-tables-layout-save1.docx")
            }
            val got = bidiTables(f)
            // the cell's paragraphs as Word reads them: the engine saves each typed word as its own run (also on main),
            // so a typed sentence is never one w:t
            val saved = cellParagraphs(f, 0, 1, 1)
            Results.put("layout.save1", got)
            Results.put("layout.save1Cell", JSONArray(saved ?: emptyList<String>()))
            expect(got == 2, "the saved file has $got right-to-left tables, expected 2")
            expect(saved == typed, "the saved file's table 1 row 2 cell 2 holds $saved, expected the typed paragraphs $typed")
        } catch (e: Throwable) {
            failures += "layout: ${e.message?.take(600)}"
        }
        Results.put("layout.failures", JSONArray(failures))
        assertTrue("right-to-left tables not drawn mirrored:\n" + failures.joinToString("\n"), failures.isEmpty())
    }

    /**
     * F-005 part 2, round 2: a PICTURE in a right-to-left table cell is drawn whole and can be tapped on all of it (a
     * logo or a signature in an Arabic table). minutes.docx with a 110 x 15 mm picture (solid magenta, [magentaPng])
     * centred in table 1's second row, in its WIDE cell ([withPicture]; the table's columns are 27 % / 73 %, so the
     * wide cell is drawn on the left and its logical, left-to-right place overlaps that only in part):
     *  - [picture] the page as the engine draws it (DrawPage into a canvas) has magenta across the picture's whole
     *    width: before the cell-bounds edit of scripts/patch_rtl_table_layout.py the picture was clipped to the
     *    cell's LOGICAL rectangle (CTableCell.GetPageBounds -> ParaDrawing.GetClipRect) and lost its left third;
     *  - [picture] that clip rectangle holds the whole picture;
     *  - [picture] a real tap (MotionEvent through the input system) 5 mm inside the picture's visual LEFT edge selects
     *    it (the hit test used the same logical rectangle: a tap there missed the picture);
     *  - [setup] the fix is in the running editor, the table is drawn mirrored, the picture is laid out in its cell's
     *    visual place and loaded, a tap on text deselects it and a tap at its centre (inside both rectangles) selects
     *    it: the checks above fail for that defect alone.
     * Every other picture case (a picture in the narrow cell, a left-to-right twin drawn identically with and without
     * the fix): scripts/engine/rtl_table_layout_check.js (rtl_picture.docx, ltr_picture.docx) in rtl-tables.yml.
     */
    @Test
    fun pictureInRightToLeftCellIsDrawnWholeAndTappable() {
        val failures = ArrayList<String>()
        fun expect(ok: Boolean, what: String) {
            if (!ok) failures += what
        }
        fun nums(o: JSONObject, k: String): List<Double>? =
            o.optJSONArray(k)?.let { a -> (0 until a.length()).map { a.optDouble(it, Double.NaN) } }
        try {
            val f = Kit.fromAssets("web/templates/ar/gallery/minutes.docx", "rtl-tables-picture.docx")
            f.writeBytes(withPicture(f.readBytes(), magentaPng()))
            Kit.open(f, "ar").use { d ->
                d.waitReady()
                var m = JSONObject()
                runCatching {
                    Kit.waitFor("the picture loaded and drawn", 30_000, 500) {
                        m = d.jsJson(PICTURE_PROBE)
                        m.optInt("media", 0) > 0 && m.optInt("mediaLoading", 1) == 0 && m.optJSONArray("drawn") != null
                    }
                }
                Results.put("picture.open", m)
                Kit.screenshot("rtl-tables-picture-open")
                val cell = nums(m, "cell")
                val cell0 = nums(m, "cell0")
                val pic = nums(m, "pic")
                val drawn = nums(m, "drawn")
                val clip = nums(m, "clip")
                expect(m.optString("patch") == "1",
                    "[setup] the layout fix is not in the running editor (window.__xrRtlLayout = ${m.opt("patch")})")
                expect(m.optBoolean("bidi") && cell != null && cell0 != null && cell0[0] > cell[0],
                    "[setup] table 1 is not right-to-left and drawn mirrored (wide cell content x $cell, narrow cell $cell0)")
                expect(pic != null && cell != null && pic[0] >= cell[0] - 0.5 && pic[2] <= cell[1] + 0.5,
                    "[setup] the picture (x ${pic?.getOrNull(0)}..${pic?.getOrNull(2)} mm) is not laid out in its cell's visual place ($cell)")
                expect(m.optInt("media", 0) > 0 && m.optInt("mediaLoading", 1) == 0 && drawn != null,
                    "[setup] the picture is not loaded / not drawn at all (media ${m.opt("media")}, loading ${m.opt("mediaLoading")}, drawn $drawn)")
                if (pic != null && drawn != null)
                    expect(abs(drawn[0] - pic[0]) <= 0.75 && abs(drawn[1] - pic[2]) <= 0.75,
                        "[picture] drawn only from x ${drawn[0]} to ${drawn[1]} mm of the picture's ${pic[0]} to ${pic[2]} mm: part of it is cut off")
                if (pic != null)
                    expect(clip == null || (clip[0] <= pic[0] + 0.01 && clip[2] >= pic[2] - 0.01),
                        "[picture] clip rectangle x ${clip?.getOrNull(0)}..${clip?.getOrNull(2)} mm (the cell's page bounds) cuts the picture x ${pic[0]}..${pic[2]} mm")
                // a real tap at a point of the probe (fractions of the WebView), again from the point as it is then if
                // the first one only brought the keyboard; the selection after it (SELECTION_PROBE)
                fun tapUntil(point: String, what: String, cond: (JSONObject) -> Boolean): JSONObject {
                    var q = JSONObject()
                    for (attempt in 1..3) {
                        val xy = d.jsJson(PICTURE_PROBE).optJSONArray(point) ?: return q.put("err", "no tap point $point")
                        val fx = xy.optDouble(0).toFloat()
                        val fy = xy.optDouble(1).toFloat()
                        Results.put("picture.$point.tap$attempt", JSONObject().put("fx", fx.toDouble()).put("fy", fy.toDouble()))
                        if (fx !in 0.02f..0.98f || fy !in 0.02f..0.98f) return q.put("err", "$point off screen: $fx, $fy")
                        d.tap(fx, fy)
                        try {
                            Kit.waitFor(what, 6_000, 300) {
                                q = d.jsJson(SELECTION_PROBE)
                                cond(q)
                            }
                            return q
                        } catch (e: AssertionError) {
                            Results.put("picture.$point.miss$attempt", q)
                        }
                    }
                    return q
                }
                Results.put("picture.textTap0", tapUntil("fText", "no picture selected after a tap on text") { it.optInt("sel", -1) == 0 })
                val left = tapUntil("fLeft", "the picture selected by a tap at its visual left part") { it.optBoolean("selPic") }
                Results.put("picture.leftTap", left)
                if (left.has("err"))
                    failures += "[setup] no tap at the picture's visual left part: $left"
                else
                    expect(left.optBoolean("selPic"),
                        "[picture] tap 5 mm inside the picture's visual left edge (outside the cell's logical place) did not select it: $left")
                val text = tapUntil("fText", "the picture deselected by a tap on text") { it.optInt("sel", -1) == 0 }
                Results.put("picture.textTap", text)
                expect(text.optInt("sel", -1) == 0, "[setup] a tap on text (table 1, row 1) did not deselect the picture: $text")
                val centre = tapUntil("fMid", "the picture selected by a tap at its centre") { it.optBoolean("selPic") }
                Results.put("picture.centreTap", centre)
                expect(centre.optBoolean("selPic"), "[setup] a tap at the picture's centre did not select it: $centre")
                Kit.screenshot("rtl-tables-picture-selected")
            }
        } catch (e: Throwable) {
            failures += "[setup] picture: ${e.message?.take(600)}"
        }
        Results.put("picture.failures", JSONArray(failures))
        assertTrue("picture in a right-to-left table cell not drawn / tapped whole:\n" + failures.joinToString("\n"), failures.isEmpty())
    }

    companion object {
        /**
         * OWNER DECISION PENDING (F-005 ledger): the direction of a table the user creates in a document whose table
         * style is right-to-left. "ltr" = left-to-right, as Xrero draws it (the interim default); "style" = follows the
         * style (right-to-left in Word, drawn left-to-right in Xrero until F-005 part 2). Must equal
         * scripts/patch_rtl_tables.py NEW_TABLES (scripts/test_patch_rtl_tables.py checks).
         */
        const val NEW_TABLE_DIRECTION = "ltr"

        /** the engine's tables: each one's own BidiVisual and its effective one (compiled with its table style) */
        const val DIRECTION_PROBE = "var a=window.__xrApi;var ld=a&&a.WordControl&&a.WordControl.m_oLogicDocument;" +
            "if(!ld)return JSON.stringify({err:'no document'});" +
            "var t=ld.GetAllTables({OnlyMainDocument:true}),r={patch:window.__xrRtlTables||null," +
            "decision:window.__xrRtlNewTables||null,tables:t.length,own:[],eff:[]};" +
            "for(var i=0;i<t.length;i++){var o=t[i].Pr?t[i].Pr.BidiVisual:undefined;r.own.push(o===undefined?null:o);" +
            "var c=null;try{c=t[i].Get_CompiledPr(false).TablePr.BidiVisual;}catch(e){c='err';}r.eff.push(c===true);}" +
            "return JSON.stringify(r);"

        /**
         * minutes.docx (2 tables with their own <w:bidiVisual/>, default table style right-to-left) -> table 1 without
         * its own flag (right-to-left through the style), table 2 <w:bidiVisual w:val="0"/>: the device-side twin of
         * scripts/engine/make_rtl_direction_corpus.py
         */
        fun directionMix(docx: ByteArray): ByteArray {
            val out = ByteArrayOutputStream()
            ZipInputStream(ByteArrayInputStream(docx)).use { zin ->
                ZipOutputStream(out).use { zout ->
                    while (true) {
                        val e = zin.nextEntry ?: break
                        var b = zin.readBytes()
                        if (e.name == "word/document.xml") {
                            var x = b.toString(Charsets.UTF_8)
                            val tag = "<w:bidiVisual/>"
                            check(Regex(Regex.escape(tag)).findAll(x).count() == 2) { "minutes.docx: expected 2 tables with $tag" }
                            x = x.replaceFirst(tag, "").replaceFirst(tag, "<w:bidiVisual w:val=\"0\"/>")
                            b = x.toByteArray(Charsets.UTF_8)
                        }
                        zout.putNextEntry(ZipEntry(e.name))
                        zout.write(b)
                        zout.closeEntry()
                    }
                }
            }
            return out.toByteArray()
        }

        /**
         * F-005 part 2: the fix marker; each right-to-left table's first-row cell content x (logical order); and the
         * tap point of [rightToLeftTablesAreDrawnMirrored] as fractions of the WebView: 6 mm inside the right edge of
         * table 1's column (Page.XLimit, the column, not the table), the middle of its second row
         */
        const val LAYOUT_PROBE = "var a=window.__xrApi;var ld=a&&a.WordControl&&a.WordControl.m_oLogicDocument;" +
            "if(!ld)return JSON.stringify({err:'no document'});var dd=a.WordControl.m_oDrawingDocument;" +
            "var t=ld.GetAllTables({OnlyMainDocument:true}),r={patch:window.__xrRtlLayout||null,order:[]},first=null;" +
            "for(var i=0;i<t.length;i++){var c=null;try{c=t[i].Get_CompiledPr(false).TablePr.BidiVisual;}catch(e){}" +
            "if(c!==true)continue;if(!first)first=t[i];var row=t[i].Content[0],xs=[];" +
            "for(var k=0;k<row.Get_CellsCount();k++){var p=row.Get_Cell(k).Content.Pages;xs.push(p.length?+p[0].X.toFixed(2):null);}" +
            "r.order.push(xs);}" +
            "if(first){var pg=first.GetAbsoluteStartPage(),ri=first.RowsInfo[1],X=first.Pages[0].XLimit-6,Y=ri.Y[0]+ri.H[0]/2;" +
            "var P=dd.m_arrPages[pg],dp=P.drawingPage,k2=(dp.right-dp.left)/P.width_mm;" +
            "var v=document.getElementById('id_viewer').getBoundingClientRect(),fe=window.frameElement," +
            "o=fe?fe.getBoundingClientRect():{left:0,top:0},top=window.top||window;" +
            "r.X=+X.toFixed(2);r.Y=+Y.toFixed(2);r.fx=(o.left+v.left+dp.left+X*k2)/top.innerWidth;" +
            "r.fy=(o.top+v.top+dp.top+Y*k2)/top.innerHeight;}" +
            "return JSON.stringify(r);"

        /**
         * the caret: which main-document table (index), row and cell hold it, the caret x (mm), the cell's content x
         * (mm, where the engine laid the cell out) and its paragraphs
         */
        const val WHERE_PROBE = "var a=window.__xrApi;var ld=a&&a.WordControl&&a.WordControl.m_oLogicDocument;" +
            "if(!ld)return JSON.stringify({err:'no document'});var p=ld.GetCurrentParagraph(),c=p&&p.Parent&&p.Parent.Parent," +
            "xy=ld.GetCursorPosXY(),r={x:+(xy.X||0).toFixed(2),table:-1};" +
            "if(c&&c.Row){r.table=ld.GetAllTables({OnlyMainDocument:true}).indexOf(c.Row.Table);r.row=c.Row.Index;" +
            "r.cell=c.Index;var cp=c.Content.Pages;r.cx=cp.length?+cp[0].X.toFixed(2):null;" +
            "r.paras=c.Content.Content.map(function(q){return q.GetText?String(q.GetText({ParaSeparator:''})):'';});}" +
            "return JSON.stringify(r);"

        /**
         * [pictureInRightToLeftCellIsDrawnWholeAndTappable]: table 1 of [withPicture]'s document - the fix marker, its
         * direction, the content x of the wide cell (row 2, cell 1) and of row 1's narrow cell, the picture's box
         * (GraphicObj.bounds, mm) and clip rectangle (ParaDrawing.GetClipRect), the document pictures the engine loaded,
         * the x range where the page as the engine draws it (DrawPage into a canvas, 4 px/mm) is magenta in the
         * picture's band, and the tap points as fractions of the WebView: 5 mm inside the picture's left edge (fLeft),
         * its centre (fMid), row 1's narrow cell (fText, text)
         */
        const val PICTURE_PROBE = "var a=window.__xrApi;var ld=a&&a.WordControl&&a.WordControl.m_oLogicDocument;" +
            "if(!ld)return JSON.stringify({err:'no document'});var dd=a.WordControl.m_oDrawingDocument;" +
            "var t=ld.GetAllTables({OnlyMainDocument:true})[0];if(!t)return JSON.stringify({err:'no table'});" +
            "var r={patch:window.__xrRtlLayout||null,bidi:t.Get_CompiledPr(false).TablePr.BidiVisual===true,page:t.GetAbsoluteStartPage()};" +
            "var c1=t.Content[1].Get_Cell(1).Content,c0=t.Content[0].Get_Cell(0).Content;" +
            "r.cell=c1.Pages.length?[+c1.Pages[0].X.toFixed(2),+c1.Pages[0].XLimit.toFixed(2)]:null;" +
            "r.cell0=c0.Pages.length?[+c0.Pages[0].X.toFixed(2),+c0.Pages[0].XLimit.toFixed(2)]:null;" +
            "var m=AscCommon.g_image_loader.map_image_index;r.media=0;r.mediaLoading=0;" +
            "for(var k in m){if(k.indexOf('/media/')>=0){r.media++;if(!m[k]||m[k].Status!==1)r.mediaLoading++;}}" +
            "r.sel=ld.GetSelectedDrawingObjectsCount();" +
            "var ds=c1.GetAllDrawingObjects([]);if(!ds.length)return JSON.stringify(r);" +
            "var d=ds[0],b=d.GraphicObj.bounds,cr=null;try{cr=d.GetClipRect();}catch(e){}" +
            "r.pic=[+b.l.toFixed(2),+b.t.toFixed(2),+b.r.toFixed(2),+b.b.toFixed(2)];" +
            "r.clip=cr?[+cr.l.toFixed(2),+cr.t.toFixed(2),+cr.r.toFixed(2),+cr.b.toFixed(2)]:null;" +
            "var s=ld.DrawingObjects.getSelectedArray();r.selPic=s.length===1&&s[0]===d.GraphicObj;" +
            "var P=dd.m_arrPages[r.page],K=4,w=Math.round(P.width_mm*K),h=Math.round(P.height_mm*K),cv=document.createElement('canvas');" +
            "cv.width=w;cv.height=h;var cx=cv.getContext('2d');cx.fillStyle='#fff';cx.fillRect(0,0,w,h);" +
            "var g=new AscCommon.CGraphics();g.init(cx,w,h,P.width_mm,P.height_mm);g.m_oFontManager=AscCommon.g_fontManager;" +
            "g.transform(1,0,0,1,0,0);ld.DrawPage(r.page,g);" +
            "var y0=Math.round((b.t+1)*K),y1=Math.max(y0+1,Math.round((b.b-1)*K)),px=cx.getImageData(0,y0,w,y1-y0).data,lo=1e9,hi=-1;" +
            "for(var i=0;i<px.length;i+=4){if(px[i]>200&&px[i+1]<80&&px[i+2]>200){var x=(i/4)%w;if(x<lo)lo=x;if(x>hi)hi=x;}}" +
            "r.drawn=hi<0?null:[+(lo/K).toFixed(2),+((hi+1)/K).toFixed(2)];" +
            "var dp=P.drawingPage,k2=(dp.right-dp.left)/P.width_mm,v=document.getElementById('id_viewer').getBoundingClientRect()," +
            "fe=window.frameElement,o=fe?fe.getBoundingClientRect():{left:0,top:0},tw=window.top||window,ri=t.RowsInfo[0];" +
            "var fx=function(X){return (o.left+v.left+dp.left+X*k2)/tw.innerWidth;},fy=function(Y){return (o.top+v.top+dp.top+Y*k2)/tw.innerHeight;};" +
            "r.left=[+(b.l+5).toFixed(2),+((b.t+b.b)/2).toFixed(2)];r.mid=[+((b.l+b.r)/2).toFixed(2),r.left[1]];" +
            "r.text=r.cell0?[+((r.cell0[0]+r.cell0[1])/2).toFixed(2),+(ri.Y[0]+ri.H[0]/2).toFixed(2)]:null;" +
            "r.fLeft=[fx(r.left[0]),fy(r.left[1])];r.fMid=[fx(r.mid[0]),fy(r.mid[1])];r.fText=r.text?[fx(r.text[0]),fy(r.text[1])]:null;" +
            "return JSON.stringify(r);"

        /** the drawings selected, and whether the selection is exactly [withPicture]'s picture */
        const val SELECTION_PROBE = "var a=window.__xrApi;var ld=a&&a.WordControl&&a.WordControl.m_oLogicDocument;" +
            "if(!ld)return JSON.stringify({err:'no document'});var t=ld.GetAllTables({OnlyMainDocument:true})[0];" +
            "var ds=t?t.Content[1].Get_Cell(1).Content.GetAllDrawingObjects([]):[],s=ld.DrawingObjects.getSelectedArray();" +
            "return JSON.stringify({sel:ld.GetSelectedDrawingObjectsCount(),selPic:ds.length>0&&s.length===1&&s[0]===ds[0].GraphicObj});"

        /** the text of table 1, row 2, cell 2 of minutes.docx: [withPicture] puts the picture in that cell */
        private const val PICTURE_CELL_TEXT = "[من 10:00 إلى 11:00]"
        private const val WP_NS = "http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing"
        private const val EMU_PER_MM = 36000

        /** a 110 x 15 px PNG of one colour, magenta: nothing else in minutes.docx is that colour */
        fun magentaPng(): ByteArray {
            val b = Bitmap.createBitmap(110, 15, Bitmap.Config.ARGB_8888)
            b.eraseColor(Color.MAGENTA)
            return ByteArrayOutputStream().also { b.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        }

        /**
         * minutes.docx with [png] as a 110 x 15 mm inline picture, centred, in place of the text of table 1, row 2, cell
         * 2 (the wide cell; the table is right-to-left, its grid 2600 + 7038 twips): word/media/xr-magenta.png,
         * relationship rIdXrPic, the png content type
         */
        fun withPicture(docx: ByteArray, png: ByteArray): ByteArray {
            val cx = 110 * EMU_PER_MM
            val cy = 15 * EMU_PER_MM
            val drawing = "<w:drawing><wp:inline distT=\"0\" distB=\"0\" distL=\"0\" distR=\"0\"><wp:extent cx=\"$cx\" cy=\"$cy\"/>" +
                "<wp:docPr id=\"901\" name=\"Picture 901\"/><wp:cNvGraphicFramePr><a:graphicFrameLocks " +
                "xmlns:a=\"http://schemas.openxmlformats.org/drawingml/2006/main\" noChangeAspect=\"1\"/></wp:cNvGraphicFramePr>" +
                "<a:graphic xmlns:a=\"http://schemas.openxmlformats.org/drawingml/2006/main\"><a:graphicData " +
                "uri=\"http://schemas.openxmlformats.org/drawingml/2006/picture\"><pic:pic " +
                "xmlns:pic=\"http://schemas.openxmlformats.org/drawingml/2006/picture\"><pic:nvPicPr><pic:cNvPr id=\"901\" " +
                "name=\"xr-magenta.png\"/><pic:cNvPicPr/></pic:nvPicPr><pic:blipFill><a:blip r:embed=\"rIdXrPic\"/><a:stretch>" +
                "<a:fillRect/></a:stretch></pic:blipFill><pic:spPr><a:xfrm><a:off x=\"0\" y=\"0\"/><a:ext cx=\"$cx\" cy=\"$cy\"/>" +
                "</a:xfrm><a:prstGeom prst=\"rect\"><a:avLst/></a:prstGeom></pic:spPr></pic:pic></a:graphicData></a:graphic>" +
                "</wp:inline></w:drawing>"
            val para = "<w:p><w:pPr><w:bidi/><w:spacing w:before=\"40\" w:after=\"40\"/><w:jc w:val=\"center\"/></w:pPr>" +
                "<w:r>$drawing</w:r></w:p>"
            val out = ByteArrayOutputStream()
            var parts = 0
            ZipInputStream(ByteArrayInputStream(docx)).use { zin ->
                ZipOutputStream(out).use { zout ->
                    while (true) {
                        val e = zin.nextEntry ?: break
                        var b = zin.readBytes()
                        when (e.name) {
                            "word/document.xml" -> {
                                var x = b.toString(Charsets.UTF_8)
                                val at = x.indexOf(PICTURE_CELL_TEXT)
                                check(at > 0 && x.indexOf(PICTURE_CELL_TEXT, at + 1) < 0) { "minutes.docx: '$PICTURE_CELL_TEXT' is not there once" }
                                val p0 = x.lastIndexOf("<w:p>", at)
                                val p1 = x.indexOf("</w:p>", at) + "</w:p>".length
                                check(p0 > 0 && p1 > at) { "minutes.docx: no paragraph around '$PICTURE_CELL_TEXT'" }
                                x = x.substring(0, p0) + para + x.substring(p1)
                                check(x.contains("<w:document ") && !x.contains("xmlns:wp=")) { "minutes.docx: unexpected document element" }
                                x = x.replaceFirst("<w:document ", "<w:document xmlns:wp=\"$WP_NS\" ")
                                b = x.toByteArray(Charsets.UTF_8)
                                parts++
                            }
                            "word/_rels/document.xml.rels" -> {
                                val x = b.toString(Charsets.UTF_8)
                                check(x.contains("</Relationships>"))
                                b = x.replaceFirst("</Relationships>", "<Relationship Id=\"rIdXrPic\" Type=\"http://schemas.openxmlformats.org/" +
                                    "officeDocument/2006/relationships/image\" Target=\"media/xr-magenta.png\"/></Relationships>").toByteArray(Charsets.UTF_8)
                                parts++
                            }
                            "[Content_Types].xml" -> {
                                val x = b.toString(Charsets.UTF_8)
                                check(x.contains("<Default "))
                                b = x.replaceFirst("<Default ", "<Default Extension=\"png\" ContentType=\"image/png\"/><Default ").toByteArray(Charsets.UTF_8)
                                parts++
                            }
                        }
                        zout.putNextEntry(ZipEntry(e.name))
                        zout.write(b)
                        zout.closeEntry()
                    }
                    zout.putNextEntry(ZipEntry("word/media/xr-magenta.png"))
                    zout.write(png)
                    zout.closeEntry()
                }
            }
            check(parts == 3) { "minutes.docx: $parts of the 3 parts withPicture changes" }
            return out.toByteArray()
        }

        /** the shipped Arabic gallery templates with w:bidiVisual tables (scripts/make_gallery_templates.py) */
        val TEMPLATES = listOf("minutes.docx", "cv.docx")

        /** the engine's tables of the main document and how many are right-to-left (CTablePr.BidiVisual) */
        const val MODEL_PROBE = "var a=window.__xrApi;var ld=a&&a.WordControl&&a.WordControl.m_oLogicDocument;" +
            "if(!ld)return JSON.stringify({err:'no document'});" +
            "var t=ld.GetAllTables({OnlyMainDocument:true}),r={patch:window.__xrRtlTables||null,tables:t.length,rtl:0};" +
            "for(var i=0;i<t.length;i++){if(t[i].Pr&&t[i].Pr.BidiVisual===true)r.rtl++;}" +
            "return JSON.stringify(r);"

        private val TBL_PR = Regex("<w:tblPr\\b[^>]*>(.*?)</w:tblPr>", RegexOption.DOT_MATCHES_ALL)
        private val BIDI_ON = Regex("<w:bidiVisual\\b(?![^>]*w:val=\"(?:0|false|off)\")")

        private const val WNS = "http://schemas.openxmlformats.org/wordprocessingml/2006/main"

        private fun kids(e: Element, local: String): List<Element> {
            val out = ArrayList<Element>()
            var n = e.firstChild
            while (n != null) {
                if (n is Element && n.namespaceURI == WNS && n.localName == local) out += n
                n = n.nextSibling
            }
            return out
        }

        /**
         * the paragraphs (the text of their w:t) of cell [cell] of row [row] of table [table] of word/document.xml,
         * tables in document order, all 0-based; null when there is no such cell
         */
        fun cellParagraphs(f: File, table: Int, row: Int, cell: Int): List<String>? {
            val doc = ZipFile(f).use { z ->
                z.getInputStream(z.getEntry("word/document.xml")).use { input ->
                    DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }.newDocumentBuilder().parse(input)
                }
            }
            val tbl = doc.getElementsByTagNameNS(WNS, "tbl").item(table) as? Element ?: return null
            val tc = kids(tbl, "tr").getOrNull(row)?.let { kids(it, "tc").getOrNull(cell) } ?: return null
            return kids(tc, "p").map { p ->
                val t = p.getElementsByTagNameNS(WNS, "t")
                (0 until t.length).joinToString("") { t.item(it).textContent }
            }
        }

        /** tables of word/document.xml whose w:tblPr holds w:bidiVisual (on) */
        fun bidiTables(f: File): Int {
            val xml = ZipFile(f).use { z -> z.getInputStream(z.getEntry("word/document.xml")).readBytes().toString(Charsets.UTF_8) }
            return TBL_PR.findAll(xml).count { BIDI_ON.containsMatchIn(it.groupValues[1]) }
        }
    }
}

/**
 * The direction Word gives each table of a .docx: the table's own w:tblPr/w:bidiVisual (off when w:val is 0 / false /
 * off), else its table style (w:tblStyle, else the default table style) and that style's w:basedOn chain, nearest
 * first, else left-to-right. The same rule as scripts/engine/table_direction.py. Tables in document order.
 */
object TableDirections {
    private const val W = "http://schemas.openxmlformats.org/wordprocessingml/2006/main"
    private val OFF = setOf("0", "false", "off")

    private fun part(f: File, name: String): org.w3c.dom.Document? {
        ZipFile(f).use { z ->
            val e = z.getEntry(name) ?: return null
            z.getInputStream(e).use { input ->
                return DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }.newDocumentBuilder().parse(input)
            }
        }
    }

    private fun child(e: Element?, local: String): Element? {
        var n = e?.firstChild
        while (n != null) {
            if (n is Element && n.namespaceURI == W && n.localName == local) return n
            n = n.nextSibling
        }
        return null
    }

    /** null when absent, else on / off */
    private fun flag(e: Element?): Boolean? = e?.let { it.getAttributeNS(W, "val").trim().lowercase() !in OFF }

    private class Styles(val byId: Map<String, Pair<String?, Boolean?>>, val default: String?)

    private fun styles(f: File): Styles {
        val m = HashMap<String, Pair<String?, Boolean?>>()
        var def: String? = null
        val d = part(f, "word/styles.xml") ?: return Styles(m, null)
        val list = d.getElementsByTagNameNS(W, "style")
        for (i in 0 until list.length) {
            val s = list.item(i) as Element
            if (s.getAttributeNS(W, "type") != "table") continue
            val id = s.getAttributeNS(W, "styleId")
            val based = child(s, "basedOn")?.getAttributeNS(W, "val")?.takeIf { it.isNotEmpty() }
            m[id] = Pair(based, flag(child(child(s, "tblPr"), "bidiVisual")))
            if (s.getAttributeNS(W, "default").trim().lowercase() in setOf("1", "true", "on")) def = id
        }
        return Styles(m, def)
    }

    private fun throughStyle(st: Styles, start: String?): String {
        var cur = start
        val seen = HashSet<String>()
        while (cur != null && st.byId.containsKey(cur) && seen.add(cur)) {
            val (based, f) = st.byId.getValue(cur)
            if (f != null) return if (f) "rtl" else "ltr"
            cur = based
        }
        return "ltr"
    }

    fun of(f: File): List<String> {
        val st = styles(f)
        val doc = part(f, "word/document.xml") ?: return emptyList()
        val tbls = doc.getElementsByTagNameNS(W, "tbl")
        val out = ArrayList<String>()
        for (i in 0 until tbls.length) {
            val pr = child(tbls.item(i) as Element, "tblPr")
            val own = flag(child(pr, "bidiVisual"))
            if (own != null) {
                out += if (own) "rtl" else "ltr"
                continue
            }
            var sid = child(pr, "tblStyle")?.getAttributeNS(W, "val")
            if (sid == null || !st.byId.containsKey(sid)) sid = st.default
            out += throughStyle(st, sid)
        }
        return out
    }

    /** the direction a table without its own flag and without w:tblStyle gets in this document */
    fun defaultTableStyleDirection(f: File): String = styles(f).let { throughStyle(it, it.default) }

    /** ids of the table styles that carry w:bidiVisual on (where the file keeps the flag) */
    fun rtlTableStyles(f: File): List<String> = styles(f).byId.filter { it.value.second == true }.keys.sorted()
}
