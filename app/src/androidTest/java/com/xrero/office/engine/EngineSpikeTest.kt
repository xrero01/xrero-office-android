package com.xrero.office.engine

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.xrero.office.bridge.WebViewSupport
import com.xrero.office.editor.EditorDocument
import com.xrero.office.editor.OfficeKind
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.FixMethodOrder
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.MethodSorters
import java.io.File

/**
 * M1 engine spike (plan section 10, M1 done-test), on a CI emulator:
 *  (1) every test fixture of the iOS repo (tests/) and the blanks open in the editor and save through x2t;
 *  (2) typing-safety through the real keyboard path (ScriptIme replays recorded Gboard-model calls): an English and
 *      an Arabic sentence, 5x Enter, Bold, a word, Select All - in an English and an Arabic blank, zero lost or doubled
 *      characters; saved and kept for scripts/engine/check_engine.py;
 *  (3) ArrayBuffer vs base64 save transport (both measured);
 *  (4) renderer killed -> the last saved version reopens; a second kill within a minute -> the "too large" screen;
 *  (5) ON_STOP saves a changed document.
 * Numbers (open time, PSS, save time) go to engine-out/engine-results-spike.json.
 */
@RunWith(AndroidJUnit4::class)
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class EngineSpikeTest {

    private val support by lazy { WebViewSupport.check(Kit.app) }

    @Before
    fun webViewCanRunTheEditor() {
        Results.name = "spike"
        Results.put("webview", support.describe())
        // the API 29 emulator image ships WebView 74: the editor cannot run there (WebViewGateTest covers that screen)
        assumeTrue("editor needs ${WebViewSupport.MIN_MAJOR}+: ${support.describe()}", support.usable)
    }

    private fun corpus(): JSONObject {
        val ctx = InstrumentationRegistry.getInstrumentation().context      // the test APK's own assets
        return JSONObject(ctx.assets.open("engine/typing-gboard.json").use { it.readBytes().toString(Charsets.UTF_8) })
    }

    // ---------------------------------------------------------------------------------------- (1) open + save

    @Test
    fun a_everyFixtureAndBlankOpensAndSaves() {
        val docs = ArrayList<Pair<File, String>>()
        for (n in FIXTURES) docs += Kit.fixture(n) to "en"
        for (lang in listOf("en", "ar")) for (k in OfficeKind.creatable) docs += Kit.blank(k, lang, "xr-blank-$lang") to lang
        val failures = ArrayList<String>()
        for ((f, lang) in docs) {
            val key = "open.${f.name.replace('.', '_')}"
            val before = EditorDocument.sha256(f.readBytes())
            Kit.open(f, lang).use { d ->
                try {
                    val ms = d.waitReady()
                    val content = d.jsJson(Doc.CONTENT_PROBE)
                    Results.put("$key.openMs", ms)
                    Results.put("$key.memory", Kit.memory())
                    Results.put("$key.content", content.toString().take(300))
                    val kind = OfficeKind.ofName(f.name)!!
                    val holds = when (kind) {
                        OfficeKind.CELL -> content.optInt("sheets", 0) > 0
                        else -> content.optInt("pages", 0) > 0
                    }
                    if (!holds) failures += "${f.name}: the editor holds no content ($content)"
                    if (f.name == "ar_letter.docx" && !content.optString("text").contains("السادة أولياء الأمور الكرام")) {
                        failures += "ar_letter.docx: the Arabic letter is not in the editor"
                    }
                    Kit.screenshot("open-${f.name}")
                    val saveMs = d.save()
                    Results.put("$key.saveMs", saveMs)
                    val after = EditorDocument.sha256(f.readBytes())
                    Results.put("$key.rewritten", !before.contentEquals(after))
                    d.keepFile("saved-$lang-${f.name}")
                } catch (e: Throwable) {
                    failures += "${f.name}: ${e.message?.take(600)}"
                }
            }
        }
        Results.put("open.failures", JSONArray(failures))
        assertTrue("open + save failed:\n" + failures.joinToString("\n"), failures.isEmpty())
    }

    // ---------------------------------------------------------------------------------------- (2) typing-safety

    @Test
    fun b_typingSafetyEnglishBlank() = typingSafety("en")

    @Test
    fun c_typingSafetyArabicBlank() = typingSafety("ar")

    /**
     * [ROUNDS] rounds, each in a new blank document (round 1 = xr-typing-<lang>.docx, then -r2, -r3): one run shows
     * whether a lost or doubled character is systematic or timing-dependent. Every round must pass.
     */
    private fun typingSafety(lang: String) {
        val failures = ArrayList<String>()
        for (round in 1..ROUNDS) {
            try {
                typingRound(lang, round)
            } catch (e: AssertionError) {
                failures += "round $round: ${e.message}"
            }
        }
        Results.put("typing.$lang.failedRounds", JSONArray(failures))
        assertTrue("typing-safety ($lang) failed in ${failures.size} of $ROUNDS rounds:\n" + failures.joinToString("\n"), failures.isEmpty())
    }

    private fun typingRound(lang: String, round: Int) {
        val seq = corpus().getJSONObject("sequences").getJSONObject(lang)
        val delay = corpus().optInt("keyDelayMs", 60)
        val tag = if (round == 1) lang else "$lang-r$round"
        val name = "xr-typing-$tag"
        val f = Kit.blank(OfficeKind.WORD, seq.getString("blank"), name)
        Ime.select()
        Kit.open(f, lang).use { d ->
            d.waitReady()
            focusEditor(d)
            // what the editor's input does while the keyboard types (focus, composition, clear, read-only, actions)
            Results.put("typing.$tag.trace", d.js(TRACE_JS))
            val parts = seq.getJSONArray("parts")
            val reports = JSONArray()
            val partStarts = JSONArray()
            for (i in 0 until parts.length()) {
                if (i == parts.length() - 1) {
                    // Bold through the bridge (the native Bold of M4/M5 calls the same hook), then the last word
                    val r = d.js("return window.__xrToggle ? __xrToggle('bold', false) : 'no toggle';")
                    assertEquals("Bold toggle", "ok", r)
                }
                partStarts.put(System.currentTimeMillis())
                val rep = imeRun("typing-$tag-part$i", parts.getJSONObject(i).getJSONArray("steps"), delay)
                reports.put(JSONObject().put("ok", rep.optBoolean("ok")).put("steps", rep.optInt("steps"))
                    .put("ms", rep.optLong("ms")).put("failedCalls", failedCalls(rep)))
                assertTrue("keyboard replay failed: $rep".take(800), rep.optBoolean("ok"))
            }
            Results.put("typing.$tag.keyboard", reports)
            val expect = (0 until seq.getJSONArray("expect").length()).map { seq.getJSONArray("expect").getString(it) }
            // the document settles (the engine types the last calls asynchronously)
            runCatching {
                Kit.waitFor("typed text in the document", 20_000, 500) {
                    paras(d.jsJson(Doc.WORD_PROBE)).take(expect.size) == expect
                }
            }
            runCatching {
                val t = JSONObject(d.js("return JSON.stringify({t0:window.__xrTraceT0||0,trace:window.__xrTrace||[]});")?.toString() ?: "{}")
                t.put("partStarts", partStarts)
                File(Kit.out, "xr-jstrace-$tag.json").writeText(t.toString(1))
            }
            val probe = d.jsJson(Doc.WORD_PROBE)
            val got = paras(probe)
            Results.put("typing.$tag.paragraphs", JSONArray(got))
            Results.put("typing.$tag.boldAtCaret", probe.opt("bold"))
            Kit.screenshot("typing-$tag-typed")
            // Select All through the bridge (the edit menu / M4 selection toolbar call the same hook)
            assertEquals("Select All", "ok", d.js("return window.__xrEditMenu ? __xrEditMenu('selectall') : 'no edit menu';"))
            val sel = d.jsJson(Doc.WORD_PROBE).optString("sel")
            Results.put("typing.$tag.selectAll", sel)
            Kit.screenshot("typing-$tag-select-all")
            d.save()
            d.keepFile("$name.docx")
            d.keepLog("$name.docx")
            // GO criterion: every paragraph exactly as typed (no lost, no doubled characters), nothing after them
            assertEquals("typed paragraphs ($tag)", expect, got.take(expect.size))
            assertTrue("extra text after the typed paragraphs: $got", got.drop(expect.size).all { it.isEmpty() })
            assertEquals("Bold on at the caret after the bold word", true, probe.opt("bold"))
            val flat = sel.filterNot { it.isWhitespace() }
            for (p in expect) assertTrue("Select All misses '$p': '$sel'", flat.contains(p.filterNot { it.isWhitespace() }))
        }
    }

    /** taps the page and waits until the editor's own input has the focus and the test keyboard is connected */
    private fun focusEditor(d: Doc) {
        var ok = false
        for (attempt in 1..3) {
            d.tap(0.5f, 0.35f)
            try {
                Kit.waitFor("editor input focused + keyboard connected", 15_000, 300) {
                    val p = d.jsJson(Doc.WORD_PROBE)
                    val ime = Ime.ping()
                    p.optBoolean("focus") && ime.optBoolean("connection") && ime.optString("package") == "com.xrero.office" &&
                        ime.optInt("inputType", 0) != 0
                }
                ok = true
                break
            } catch (e: AssertionError) {
                // a second tap (the first may only have scrolled / placed the caret before the keyboard came)
                Results.put("focus.retry$attempt", Ime.ping().toString())
            }
        }
        Results.put("focus.ime", Ime.ping())
        assertTrue("the editor's input never got the keyboard: ${Ime.ping()} / ${d.jsJson(Doc.WORD_PROBE)}", ok)
    }

    /** replays [steps] through the test keyboard; keeps its full report (calls + editor callbacks) as ime-<tag>.json */
    private fun imeRun(tag: String, steps: JSONArray, delay: Int): JSONObject {
        val rep = Ime.run(steps, delay)
        File(Kit.out, "ime-$tag.json").writeText(rep.toString(1))
        return rep
    }

    /** waits until the document's first paragraph is [text]; the failure names what the document holds instead */
    private fun waitFirstParagraph(d: Doc, text: String, timeoutMs: Long = 20_000) {
        var last: List<String> = emptyList()
        try {
            Kit.waitFor("first paragraph '$text'", timeoutMs, 500) {
                last = paras(d.jsJson(Doc.WORD_PROBE))
                last.firstOrNull() == text
            }
        } catch (e: AssertionError) {
            throw AssertionError("${e.message}; the document holds $last; keyboard ${Ime.ping()}")
        }
    }

    private fun paras(probe: JSONObject): List<String> {
        val a = probe.optJSONArray("paras") ?: return emptyList()
        return (0 until a.length()).map { a.optString(it).trimEnd('\r', '\n') }
    }

    private fun failedCalls(rep: JSONObject): Int {
        val calls = rep.optJSONArray("calls") ?: return -1
        var n = 0
        for (i in 0 until calls.length()) {
            val c = calls.optJSONArray(i) ?: continue
            val op = c.optString(0)
            if (op.startsWith("@")) continue                      // a framework callback, not a call
            if (op == "endBatchEdit") continue                    // false = "no batch edit open any more": normal
            if (c.opt(c.length() - 2) != true) n++                // [op, args..., result, ms]
        }
        return n
    }

    // ---------------------------------------------------------------------------------------- (3) transports

    @Test
    fun d_saveTransportsArrayBufferAndBase64() {
        for (force in listOf(false, true)) {
            val f = Kit.fixture("reading_6p.docx")
            Kit.open(f, "en", forceBase64 = force).use { d ->
                d.waitReady()
                val transport = d.main { it.engine!!.transport }
                val ms = d.save()
                val line = d.log().lastOrNull { it.startsWith("saved reading_6p.docx") }.orEmpty()
                Results.put("transport.$transport.saveMs", ms)
                Results.put("transport.$transport.engineLine", line)
                Results.put("transport.$transport.bytes", f.length())
                assertEquals(if (force) "base64" else "arraybuffer", transport)
                d.keepFile("saved-$transport-reading_6p.docx")
            }
        }
    }

    // ---------------------------------------------------------------------------------------- (4) renderer loss

    @Test
    fun e_rendererKillReopensTheLastSavedVersion() {
        val c = corpus().getJSONObject("sequences")
        val delay = corpus().optInt("keyDelayMs", 60)
        val f = Kit.blank(OfficeKind.WORD, "en", "xr-recovery")
        Ime.select()
        Kit.open(f, "en").use { d ->
            d.waitReady()
            focusEditor(d)
            imeRun("recovery-saved", c.getJSONObject("saved").getJSONArray("parts").getJSONObject(0).getJSONArray("steps"), delay)
            waitFirstParagraph(d, "Saved text")
            d.save()
            Results.put("recovery.afterSave", JSONObject().put("probe", d.jsJson(Doc.WORD_PROBE)).put("ime", Ime.ping()))
            imeRun("recovery-unsaved", c.getJSONObject("unsaved").getJSONArray("parts").getJSONObject(0).getJSONArray("steps"), delay)
            waitFirstParagraph(d, "Saved text plus unsaved")
            Kit.waitFor("engine reports the edit", 10_000, 300) { d.main { it.engine!!.state.value["modified"] == true } }

            // first kill: the editor comes back with the last saved version, a notice says so
            val from = d.log().size
            val loadsBefore = d.main { it.engine!!.loads }
            assertTrue("debug kill hook", d.main { it.engine!!.debugKillRenderer() })
            d.waitLog(Regex("^web renderer ended"), from, 30_000)
            val back = d.waitLog(Regex("^recovered: last saved version back on screen in \\d+ ms"), from, 240_000)
            Results.put("recovery.line", back)
            Results.put("recovery.ms", Regex("in (\\d+) ms").find(back)?.groupValues?.get(1)?.toLong() ?: -1L)
            Kit.screenshot("recovery-reopened")
            val text = paras(d.jsJson(Doc.WORD_PROBE)).firstOrNull()
            Results.put("recovery.text", text)
            assertEquals("the last saved version is back", "Saved text", text)
            assertEquals("one reload", loadsBefore + 1, d.main { it.engine!!.loads })
            assertFalse("not too large after one loss", d.main { it.engine!!.tooLarge.value })

            // a second loss within a minute: the document is "too large" - Share / Back, no reload loop. (When the
            // emulator's first recovery took most of that minute, the next loss is outside it and reopens again; the
            // loss after that one is then the second within a minute.)
            var tooLarge = false
            for (kill in 2..3) {
                val from2 = d.log().size
                assertTrue(d.main { it.engine!!.debugKillRenderer() })
                val ended = d.waitLog(Regex("^web renderer ended"), from2, 30_000)
                Results.put("recovery.kill$kill", ended)
                if (ended.contains("not reopening (too large)")) {
                    tooLarge = true
                    break
                }
                Kit.waitFor("new WebView after kill $kill", 30_000) { d.main { it.engine!!.web != null } }
            }
            assertTrue("too large after two losses within a minute", tooLarge)
            try {
                Kit.waitFor("too-large screen", 10_000) { Kit.onScreen("This file is too large to edit on this device") }
            } finally {
                Kit.screenshot("recovery-too-large")
                Results.put("recovery.screenTexts", JSONArray(Kit.screenTexts()))
            }
            Results.put("recovery.tooLarge", true)
            d.keepLog("xr-recovery.docx")
        }
        // the file on disk is still the last save
        val words = docxText(f)
        Results.put("recovery.fileText", words)
        assertEquals("Saved text", words)
    }

    // ---------------------------------------------------------------------------------------- (5) ON_STOP

    @Test
    fun f_onStopSavesAChangedDocument() {
        val c = corpus().getJSONObject("sequences")
        val f = Kit.blank(OfficeKind.WORD, "en", "xr-onstop")
        val before = EditorDocument.sha256(f.readBytes())
        Ime.select()
        Kit.open(f, "en").use { d ->
            d.waitReady()
            focusEditor(d)
            imeRun("onstop", c.getJSONObject("saved").getJSONArray("parts").getJSONObject(0).getJSONArray("steps"), corpus().optInt("keyDelayMs", 60))
            waitFirstParagraph(d, "Saved text")
            val from = d.log().size
            Kit.shell("input keyevent KEYCODE_HOME")                     // the app leaves the screen: onStop
            Kit.waitFor("activity stopped", 20_000, 200) { !d.main { it.engine!!.visible } }
            val line = d.waitLog(Regex("^saved to the document:"), from, 120_000)
            Results.put("onStop.line", line)
            d.keepFile("xr-onstop.docx")
        }
        assertFalse("the file changed on ON_STOP", before.contentEquals(EditorDocument.sha256(f.readBytes())))
        assertEquals("Saved text", docxText(f))
    }

    /** the text of word/document.xml's paragraphs (non-empty ones, joined by '|') */
    private fun docxText(f: File): String {
        val z = java.util.zip.ZipFile(f)
        val xml = z.use { it.getInputStream(it.getEntry("word/document.xml")).readBytes().toString(Charsets.UTF_8) }
        return Regex("<w:p[ >].*?</w:p>", RegexOption.DOT_MATCHES_ALL).findAll(xml).map { p ->
            Regex("<w:t(?: [^>]*)?>([^<]*)</w:t>").findAll(p.value).joinToString("") { it.groupValues[1] }
        }.filter { it.isNotEmpty() }.joinToString("|")
    }

    companion object {
        /** typing-safety rounds per language */
        const val ROUNDS = 3

        /**
         * Records into window.__xrTrace (ms since install, event, value) what sdkjs's hidden input does while the
         * keyboard types: focus / blur of the input element (with where the focus went and the JavaScript stack that
         * moved it), composition start + end, CTextInput.clear (with the text it drops), CTextInput.setReadOnlyWrapper
         * (the read-only switch while the engine is busy), the frame window's own blur / focus, and the engine's
         * start / end actions.
         */
        const val TRACE_JS = "var a=window.__xrApi,c=window.AscCommon&&AscCommon.g_inputContext;" +
            "if(!a||!c)return 'no input context';" +
            "var T=window.__xrTrace=[],t0=window.__xrTraceT0=Date.now();" +
            "function r(k,v){T.push([Date.now()-t0,k,v===undefined?'':String(v)]);}" +
            "try{a.asc_registerCallback('asc_onStartAction',function(t,i){r('startAction',t+':'+i);});" +
            "a.asc_registerCallback('asc_onEndAction',function(t,i){r('endAction',t+':'+i);});}catch(e){r('noActionCallbacks',e);}" +
            "var w=c.setReadOnlyWrapper;c.setReadOnlyWrapper=function(v){r('readOnly',v);return w.apply(this,arguments);};" +
            "var cl=c.clear;c.clear=function(){r('clear',(c.IsComposition?'composing ':'')+JSON.stringify(c.HtmlArea?c.HtmlArea.value:''));" +
            "return cl.apply(this,arguments);};" +
            "var A=c.HtmlArea;if(A){['focus','blur','compositionstart','compositionend'].forEach(function(e){" +
            "A.addEventListener(e,function(ev){var x=ev.data||'';if(e==='focus'||e==='blur'){var rt=ev.relatedTarget;" +
            "x='related='+(rt?(rt.id||rt.tagName):'-')+' docFocus='+document.hasFocus()+' stack='+" +
            "String(new Error().stack||'').split('\\n').slice(1,30).join(' < ').split('https://appassets.androidplatform.net/app/').join('');}" +
            "r(e,x);},true);});}" +
            // web-apps handing the focus to its document area (skipped by the Android focus guard while the hidden
            // field has it, web-android/xr-bridge-android.js): who asks, and where the focus is at that moment
            "var P=HTMLElement.prototype,pf=P.focus;P.focus=function(){if(this&&this.id==='editor_sdk'){" +
            "var ae=document.activeElement;r('focusCall','active='+(ae?(ae.id||ae.tagName):'-')+' stack='+" +
            "String(new Error().stack||'').split('\\n').slice(2,30).join(' < ').split('https://appassets.androidplatform.net/app/').join(''));}" +
            "return pf.apply(this,arguments);};" +
            "window.addEventListener('blur',function(ev){if(ev.target===window)r('windowBlur','');},true);" +
            "window.addEventListener('focus',function(ev){if(ev.target===window)r('windowFocus','');},true);" +
            "return 'ok';"

        /** the iOS repo's test documents (tests/, synced byte for byte) */
        val FIXTURES = listOf(
            "ar_letter.docx", "reading_6p.docx",
            "ar_letter.pdf", "reading_6p.pdf", "report_en.pdf", "ar_form_embedded.pdf", "ar_booking_form.pdf",
        )
    }
}
