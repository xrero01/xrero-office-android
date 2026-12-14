package com.xrero.office.engine

import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.Surface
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
import java.util.zip.ZipFile
import kotlin.math.abs
import kotlin.math.ceil

/**
 * F-042 on the device: in a right-to-left (Arabic) spreadsheet, the SECOND tap on the selected cell must keep that one
 * cell selected, so the text typed next goes into the cell the finger is on - as in a left-to-right sheet.
 *
 * Before the fix (matrix run 49104439027, 5 of 5 Arabic phone cells): the second tap selected B6:C6 with B6 active
 * and the typed text was saved in the NEIGHBOURING cell. Root cause (shared sdkjs, cell/view/mobileTouch.js): the touch
 * manager's selection handles come from WorkbookView.GetSelectionRectsBounds in LEFT-TO-RIGHT sheet coordinates, while
 * a right-to-left sheet is drawn and hit-tested mirrored (WorksheetView.getCursorTypeFromXY). So the handles are drawn
 * and hit-tested at the mirror image of the selected cell; a second tap inside the cell that lands within the handles'
 * 20 px of that mirror image starts a handle DRAG, whose anchor (the opposite handle, sent through the mirrored hit
 * test) is a different cell - the range anchor..tapped cell, with the anchor active. The cell under the sheet's middle
 * always holds one such mirrored handle, so this test taps there.
 *
 * Per language (EN = the control, AR = the case), a blank sheet of the app's own templates, real finger taps through
 * the input system (TOOL_TYPE_FINGER, SOURCE_TOUCHSCREEN: the WebView gives the page pointerType 'touch'):
 *  1. a first tap at the sheet's middle (the mirror axis) selects a cell X;
 *  2. the selection handles the engine draws must sit on X's own corners (the engine's own cell geometry);
 *  3. a grid of second taps INSIDE X (every <= 8 px across, near the top, middle and bottom; X selected again by name
 *     before each): after each, the selection must be X alone with X active;
 *  4. the test keyboard (ScriptIme) types a word after a second tap (at the first grid point that failed, else X's
 *     centre): the word must be in X and in no neighbour, then in X of the saved file.
 * Everything is recorded in engine-out/engine-results-rtl-sheet.json (+ screenshots); a test fails at its end with
 * every failed step. The fix: scripts/patch_rtl_sheet_touch.py (cell/sdk-all.js, window.__xrRtlSheetTouch).
 */
@RunWith(AndroidJUnit4::class)
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class RtlSheetTapTest {

    @Before
    fun webViewCanRunTheEditor() {
        Results.name = "rtl-sheet"
        val s = WebViewSupport.check(Kit.app)
        Results.put("webview", s.describe())
        // the API 29 emulator image ships WebView 74: the editor cannot run there (WebViewGateTest covers that screen)
        assumeTrue("editor needs ${WebViewSupport.MIN_MAJOR}+: ${s.describe()}", s.usable)
        Kit.rotate(Surface.ROTATION_0)
    }

    @Test fun a_englishSheetSecondTapKeepsTheTappedCell() = sheet("en")

    @Test fun b_arabicSheetSecondTapKeepsTheTappedCell() = sheet("ar")

    private fun sheet(lang: String) {
        val failures = ArrayList<String>()
        fun expect(ok: Boolean, what: String) {
            if (!ok) failures += what
        }
        val f = Kit.blank(OfficeKind.CELL, lang, "xr-rtl-sheet-$lang")
        Ime.select()
        Kit.open(f, lang).use { d ->
            d.waitReady()
            Thread.sleep(2_000)
            val g = d.jsJson(GEOMETRY)
            Results.put("$lang.geometry", g)
            assertTrue("F-042 $lang: no sheet geometry ($g)", g.has("axis") && g.optBoolean("tm"))
            assertTrue("F-042 $lang: the blank's direction (right-to-left = ${g.opt("rtl")}) is not the language's",
                g.optBoolean("rtl") == (lang == "ar"))

            // 1. the first tap, on the sheet's middle (the mirror axis of a right-to-left sheet)
            val y0 = g.getDouble("rowY")
            tap(d, g.getDouble("axis"), y0)
            Thread.sleep(1_000)
            val first = d.jsJson(STATE)
            Results.put("$lang.first", first)
            Kit.screenshot("rtl-sheet-$lang-first")
            val aim = first.optJSONObject("mouse")
            assertTrue("F-042 $lang test geometry: the tap reached the page at ${aim} instead of " +
                "(${g.getDouble("axis")}, $y0) - the screen <-> page conversion of this test is wrong",
                aim != null && abs(aim.optDouble("x") - g.getDouble("axis")) < 4 && abs(aim.optDouble("y") - y0) < 4)
            assertTrue("F-042 $lang: the first tap did not select one cell ($first)", single(first))
            val name = first.getString("name")
            val cell = first.getJSONObject("cell")
            val l = cell.getDouble("x")
            val t = cell.getDouble("y")
            val w = cell.getDouble("w")
            val h = cell.getDouble("h")

            // 2. the selection handles on the selected cell's own corners
            val hd = first.optJSONObject("handles")
            val onCorners = hd != null && near(hd.optDouble("x1"), l) && near(hd.optDouble("y1"), t) &&
                near(hd.optDouble("x4"), l + w) && near(hd.optDouble("y4"), t + h)
            expect(onCorners, "F-042 $lang: selection handles of $name at $hd, the cell is " +
                "x ${fmt(l)}..${fmt(l + w)}, y ${fmt(t)}..${fmt(t + h)} (handles drawn and hit-tested away from the cell)")

            // 3. second taps on a grid inside the selected cell
            val inset = 3.0
            val nx = maxOf(2, ceil((w - 2 * inset) / 8.0).toInt() + 1)
            val xs = (0 until nx).map { l + inset + (w - 2 * inset) * it / (nx - 1) }
            val ys = listOf(t + inset, t + h / 2, t + h - inset)
            val grid = JSONArray()
            var firstBad: Pair<Double, Double>? = null
            var bad = 0
            for (y in ys) for (x in xs) {
                select(d, name)
                tap(d, x, y)
                Thread.sleep(900)
                val s = d.jsJson(STATE)
                val ok = single(s) && s.optString("name") == name
                grid.put(JSONObject().put("x", x).put("y", y).put("ok", ok).put("sel", s.optString("range"))
                    .put("active", s.optString("name")).put("edit", s.opt("edit")))
                if (!ok) {
                    bad++
                    if (firstBad == null) {
                        firstBad = x to y
                        Kit.screenshot("rtl-sheet-$lang-second-tap-bad")
                    }
                }
            }
            Results.put("$lang.secondTaps", grid)
            expect(bad == 0, "F-042 $lang: $bad of ${grid.length()} second taps inside $name changed the selection " +
                "(first at ${firstBad?.let { "${fmt(it.first)},${fmt(it.second)}" }}: " +
                "${(0 until grid.length()).map { grid.getJSONObject(it) }.firstOrNull { !it.getBoolean("ok") }})")

            // 4. typing after a second tap: the word goes into the tapped cell
            val (tx, ty) = firstBad ?: ((l + w / 2) to (t + h / 2))
            select(d, name)
            tap(d, tx, ty)
            Thread.sleep(900)
            val before = d.jsJson(STATE)
            val connected = try {
                Kit.waitFor("the test keyboard connected to the editor", 8_000, 300) {
                    val p = Ime.ping()
                    p.optBoolean("connection") && p.optString("package") == "com.xrero.office"
                }
                true
            } catch (e: AssertionError) {
                false
            }
            val rep = if (connected) Ime.run(JSONArray().put(JSONArray().put("commitText").put(WORD).put(1)), 60) else JSONObject()
            File(Kit.out, "ime-rtl-sheet-$lang.json").writeText(rep.toString(1))
            Thread.sleep(800)
            d.js("var a=window.__xrApi;if(a.asc_getCellEditMode&&a.asc_getCellEditMode())a.asc_closeCellEditor(false);return 'ok';")
            Thread.sleep(500)
            val values = d.jsJson(around(name))
            Results.put("$lang.typed", JSONObject().put("at", "${fmt(tx)},${fmt(ty)}").put("before", before)
                .put("keyboard", connected).put("ime", rep.optBoolean("ok")).put("cells", values))
            Kit.screenshot("rtl-sheet-$lang-typed")
            val holders = values.keys().asSequence().filter { values.optString(it).contains(WORD) }.toList()
            expect(holders == listOf(name), "F-042 $lang: the word typed after a second tap in $name is in " +
                "${if (holders.isEmpty()) "no cell" else holders.joinToString()} (keyboard connected: $connected; " +
                "selection after the tap: ${before.optString("range")}, active ${before.optString("name")}; cells $values)")

            d.save()
            val saved = d.keepFile("xr-rtl-sheet-$lang.xlsx")
            val inFile = cellsHolding(saved, WORD)
            Results.put("$lang.saved", JSONArray(inFile))
            expect(inFile == listOf(name), "F-042 $lang: the saved file has the typed word in " +
                "${if (inFile.isEmpty()) "no cell" else inFile.joinToString()}, expected $name")
            Results.put("$lang.fix", first.opt("fix"))
        }
        Results.put("$lang.failures", JSONArray(failures))
        assertTrue("F-042 $lang sheet:\n" + failures.joinToString("\n"), failures.isEmpty())
    }

    // ------------------------------------------------------------------------------------------------ helpers

    private fun single(s: JSONObject): Boolean =
        s.optInt("ranges", 0) == 1 && s.optString("range").isNotEmpty() && !s.optString("range").contains(':')

    private fun near(a: Double, b: Double) = !a.isNaN() && abs(a - b) <= 2.5

    private fun fmt(v: Double) = String.format(java.util.Locale.ROOT, "%.1f", v)

    /** the cell selected again by its name (the Name box's Go to), its editor closed first, nothing typed in it */
    private fun select(d: Doc, name: String) {
        d.js("var a=window.__xrApi;try{if(a.asc_getCellEditMode&&a.asc_getCellEditMode())a.asc_closeCellEditor(true);}catch(e){}" +
            "a.asc_findCell('$name');return 'ok';")
        Thread.sleep(700)
    }

    /**
     * A 60 ms finger tap at page point ([px], [py]) of the editor frame, in the engine's own mouse coordinates
     * (global_mouseEvent: frame CSS px x AscBrowser.zoom): converted to the screen through the frame's place in the
     * page, the page's device pixel ratio and the WebView's place on the screen.
     */
    private fun tap(d: Doc, px: Double, py: Double) {
        val m = d.jsJson(FRAME)
        val (x, y) = d.main { a ->
            val v = a.engine!!.web ?: throw AssertionError("no WebView")
            val loc = IntArray(2)
            v.getLocationOnScreen(loc)
            val z = m.optDouble("zoom", 1.0).takeIf { it > 0 } ?: 1.0
            val dpr = m.optDouble("dpr", 1.0)
            Pair((loc[0] + (m.optDouble("fx") + px / z) * dpr).toFloat(), (loc[1] + (m.optDouble("fy") + py / z) * dpr).toFloat())
        }
        val t = SystemClock.uptimeMillis()
        inject(finger(MotionEvent.ACTION_DOWN, t, t, x, y))
        SystemClock.sleep(60)
        inject(finger(MotionEvent.ACTION_UP, t, t + 60, x, y))
    }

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

    /** the values of [name]'s row and the rows above / below, two columns either side (names -> text) */
    private fun around(name: String): String =
        "var a=window.__xrApi,ws=a.wbModel.getActiveWs(),m=/^([A-Z]+)([0-9]+)$/.exec('$name');" +
            "function ci(s){var n=0;for(var i=0;i<s.length;i++)n=n*26+s.charCodeAt(i)-64;return n-1;}" +
            "function cn(n){var s='';n++;while(n>0){var r=(n-1)%26;s=String.fromCharCode(65+r)+s;n=(n-r-1)/26;}return s;}" +
            "var c0=ci(m[1]),r0=+m[2],o={};for(var r=Math.max(1,r0-1);r<=r0+1;r++)for(var c=Math.max(0,c0-2);c<=c0+2;c++){" +
            "var k=cn(c)+r;o[k]=String(ws.getRange2(k).getValue()||'');}return JSON.stringify(o);"

    /** the cells (e.g. "C6") of the saved workbook's first sheet whose text contains [word] */
    private fun cellsHolding(f: File, word: String): List<String> = ZipFile(f).use { z ->
        fun text(n: String) = z.getEntry(n)?.let { e -> z.getInputStream(e).use { String(it.readBytes(), Charsets.UTF_8) } } ?: ""
        val shared = Regex("<si>(.*?)</si>", RegexOption.DOT_MATCHES_ALL).findAll(text("xl/sharedStrings.xml"))
            .map { si -> Regex("<t[^>]*>(.*?)</t>", RegexOption.DOT_MATCHES_ALL).findAll(si.groupValues[1]).joinToString("") { it.groupValues[1] } }
            .toList()
        val out = ArrayList<String>()
        for (c in Regex("<c r=\"([A-Z]+[0-9]+)\"([^>]*?)(/>|>(.*?)</c>)", RegexOption.DOT_MATCHES_ALL).findAll(text("xl/worksheets/sheet1.xml"))) {
            val ref = c.groupValues[1]
            val attrs = c.groupValues[2]
            val body = c.groupValues[4]
            val v = Regex("<v>(.*?)</v>").find(body)?.groupValues?.get(1)
            val s = when {
                attrs.contains("t=\"s\"") -> v?.toIntOrNull()?.let { shared.getOrNull(it) } ?: ""
                attrs.contains("t=\"inlineStr\"") -> Regex("<t[^>]*>(.*?)</t>").findAll(body).joinToString("") { it.groupValues[1] }
                else -> v ?: ""
            }
            if (s.contains(word)) out += ref
        }
        out
    }

    companion object {
        /** typed after the second tap (letters only: no autocomplete from other cells, none of them holds it) */
        const val WORD = "xrtap"

        /** the editor frame's place in the page (CSS px), the page's device pixel ratio and the engine's mouse zoom */
        const val FRAME = "var f=window.frameElement?window.frameElement.getBoundingClientRect():{left:0,top:0};" +
            "return JSON.stringify({fx:f.left,fy:f.top,dpr:window.devicePixelRatio,zoom:(AscCommon.AscBrowser.zoom||1)});"

        /**
         * the sheet in the engine's mouse coordinates: axis = the x of its mirror axis (the canvas middle), rowY = the
         * middle of row 6 (a row near the top, under no toolbar); tm = the touch manager exists; rtl = sheet direction
         */
        const val GEOMETRY = "var a=window.__xrApi;if(!a||!a.wb)return JSON.stringify({err:'no wb'});" +
            "var wb=a.wb,ws=wb.getWorksheet(),tm=wb.MobileTouchManager,rp=AscCommon.AscBrowser.retinaPixelRatio||1;" +
            "if(!tm||!tm.delegate)return JSON.stringify({tm:false,rtl:!!ws.getRightToLeft()});tm.delegate.Resize();" +
            "var o=tm.delegate.Offset;return JSON.stringify({tm:true,rtl:!!ws.getRightToLeft(),rp:rp,ox:o.X,oy:o.Y," +
            "ctxW:ws.getCtxWidth(),axis:o.X+ws.getCtxWidth()/rp/2,rowY:o.Y+(ws.getCellTop(5,0)+ws.getRowHeight(5,0)/2)/rp," +
            "fix:window.__xrRtlSheetTouch||null});"

        /**
         * the selection (ranges, the last range "C6" / "B6:C6", the active cell's name), the active cell's rectangle on
         * screen (engine mouse coordinates, right-to-left mirrored: getCellLeft(.., true)), the touch manager's two
         * selection handles where it draws and hit-tests them, where the last touch reached the page, cell edit mode
         */
        const val STATE = "var a=window.__xrApi,wb=a.wb,ws=wb.getWorksheet(),sel=ws.model.getSelection(),r=sel.getLast()," +
            "ac=sel.activeCell,rp=AscCommon.AscBrowser.retinaPixelRatio||1,tm=wb.MobileTouchManager,o=tm&&tm.delegate?tm.delegate.Offset:{X:0,Y:0};" +
            "function cn(n){var s='';n++;while(n>0){var q=(n-1)%26;s=String.fromCharCode(65+q)+s;n=(n-q-1)/26;}return s;}" +
            "var res={ranges:sel.ranges.length,name:cn(ac.col)+(ac.row+1)," +
            "range:(r.c1===r.c2&&r.r1===r.r2)?cn(r.c1)+(r.r1+1):cn(r.c1)+(r.r1+1)+':'+cn(r.c2)+(r.r2+1)," +
            "edit:!!wb.getCellEditMode(),rtl:!!ws.getRightToLeft(),fix:window.__xrRtlSheetTouch||null," +
            "cell:{x:o.X+ws.getCellLeft(ac.col,0,true)/rp,y:o.Y+ws.getCellTop(ac.row,0)/rp,w:ws.getColumnWidth(ac.col,0)/rp,h:ws.getRowHeight(ac.row,0)/rp}," +
            "mouse:{x:AscCommon.global_mouseEvent.X,y:AscCommon.global_mouseEvent.Y}};" +
            "try{tm.CheckSelectRects();if(tm.RectSelect1&&tm.RectSelect2){var d=tm.delegate," +
            "p1=d.ConvertCoordsToCursor(tm.RectSelect1.x,tm.RectSelect1.y,tm.PageSelect1)," +
            "p4=d.ConvertCoordsToCursor(tm.RectSelect2.x+tm.RectSelect2.w,tm.RectSelect2.y+tm.RectSelect2.h,tm.PageSelect2);" +
            "res.handles={x1:p1.X,y1:p1.Y,x4:p4.X,y4:p4.Y};}}catch(e){res.handlesErr=String(e);}" +
            "return JSON.stringify(res);"
    }
}
