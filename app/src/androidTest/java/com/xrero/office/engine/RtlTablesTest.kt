package com.xrero.office.engine

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.xrero.office.bridge.WebViewSupport
import org.json.JSONArray
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.zip.ZipFile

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

    companion object {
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

        /** tables of word/document.xml whose w:tblPr holds w:bidiVisual (on) */
        fun bidiTables(f: File): Int {
            val xml = ZipFile(f).use { z -> z.getInputStream(z.getEntry("word/document.xml")).readBytes().toString(Charsets.UTF_8) }
            return TBL_PR.findAll(xml).count { BIDI_ON.containsMatchIn(it.groupValues[1]) }
        }
    }
}
