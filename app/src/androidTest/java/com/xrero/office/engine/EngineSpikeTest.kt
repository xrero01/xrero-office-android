package com.xrero.office.engine

import android.content.Intent
import android.view.Surface
import androidx.core.content.FileProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import com.xrero.office.bridge.WebViewSupport
import com.xrero.office.editor.EditorActivity
import com.xrero.office.editor.EditorDocument
import com.xrero.office.editor.EditorEngine
import com.xrero.office.editor.EditorSessions
import com.xrero.office.editor.EditorWarmup
import com.xrero.office.editor.OfficeKind
import com.xrero.office.files.DocumentSession
import com.xrero.office.files.FileRef
import com.xrero.office.files.OfficeFormats
import com.xrero.office.files.Origin
import com.xrero.office.ime.ImeInstrumentation
import com.xrero.office.webview.WebViewGate
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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
 *  (5) ON_STOP saves a changed document;
 *  (6) the editor's lifecycle (review findings): rotation + dark mode + a new window size keep the page (no reload,
 *      same WebView, Undo still has the typing); a save that fails keeps the editor open with the "Couldn't save"
 *      dialog; Back closes the page's own window first; after the process was ended the session comes back with the
 *      copy the edits went to, and the next save goes there;
 *  (7) F-015: while editing, the status bar's "Page X of Y" names the page on screen after a finger scroll.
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
        // every test starts in the device's natural orientation, whatever the one before it left
        Kit.rotate(Surface.ROTATION_0)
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
        // -e rounds N (build.yml's ciRelease run: one round on the R8 build)
        val rounds = InstrumentationRegistry.getArguments().getString("rounds")?.toIntOrNull() ?: ROUNDS
        for (round in 1..rounds) {
            try {
                typingRound(lang, round)
            } catch (e: AssertionError) {
                failures += "round $round: ${e.message}"
            }
        }
        Results.put("typing.$lang.failedRounds", JSONArray(failures))
        assertTrue("typing-safety ($lang) failed in ${failures.size} of $rounds rounds:\n" + failures.joinToString("\n"), failures.isEmpty())
    }

    /**
     * Finding F-014 (round 2): the same typing-safety round in a PRE-WARMED editor - the Word page loaded behind Home
     * before the document was chosen (EditorWarmup) and taken over by the editor screen - in English and in Arabic
     * (xr-typing-<lang>-warm.docx, checked by scripts/engine/check_engine.py like every round): ASCII + Arabic
     * sentence, 5x Enter, Bold, Select All, the saved file. The editor must really have taken the warm page.
     */
    @Test
    fun n_typingSafetyInAPreWarmedEditor() {
        val failures = ArrayList<String>()
        for (lang in listOf("en", "ar")) {
            try {
                typingRound(lang, 1, warm = true)
            } catch (e: AssertionError) {
                failures += "$lang: ${e.message}"
            }
        }
        Results.put("typing.warm.failed", JSONArray(failures))
        assertTrue("typing-safety in a pre-warmed editor failed:\n" + failures.joinToString("\n"), failures.isEmpty())
    }

    /**
     * F-014 round 2 + main's WebView gate (WebViewGate, a45fead / e81185b): the pre-warmed Word page behind Home loads
     * the WebView only when the editor itself would. A WebView the gate holds - too old, turned off, or changed a
     * moment ago (loading it right then gets the process killed on API 36) - is never loaded for it. The gate is
     * scripted here (WebViewGate.checker, as the gate's own device tests do). Before this, EditorWarmup.blocked asked
     * WebViewFeature / WebViewSupport directly and let the page start with the gate saying "just changed".
     */
    @Test
    fun o_thePreWarmedPageFollowsTheWebViewGate() {
        val real = WebViewGate.checker
        fun scripted(verdict: WebViewGate.Verdict, reason: String, retry: Long? = null) = WebViewGate.Status(
            verdict, WebViewGate.PLAY_WEBVIEW, "136.0.7103.125", 136, reason, retry,
        )
        val other: String?
        val why: String?
        val tooOld: String?
        try {
            // what else stops a warm page on this device (memory, battery saver, the engine's own WebView check)
            WebViewGate.checker = { scripted(WebViewGate.Verdict.READY, "scripted: passes") }
            other = EditorWarmup.blocked(Kit.app)
            WebViewGate.checker = { scripted(WebViewGate.Verdict.UNAVAILABLE, "WebView just changed, loading it in a moment", WebViewGate.SETTLE_MS) }
            why = EditorWarmup.blocked(Kit.app)
            WebViewGate.checker = { scripted(WebViewGate.Verdict.TOO_OLD, "older than ${WebViewGate.MIN_MAJOR}") }
            tooOld = EditorWarmup.blocked(Kit.app)
        } finally {
            WebViewGate.checker = real
        }
        Results.put("warmGate.otherwise", other ?: "none")
        Results.put("warmGate.justChanged", why ?: "none")
        Results.put("warmGate.tooOld", tooOld ?: "none")
        assertNotNull("the warm page must wait for a WebView that just changed (gate UNAVAILABLE)", why)
        assertNotNull("the warm page must not load a WebView the gate calls too old", tooOld)
        if (other == null) {
            // nothing else stops it here (the API 36 images): it is the gate's answer that does
            assertTrue("the gate's reason ($why)", why!!.startsWith("WebView gate: UNAVAILABLE"))
            assertTrue("the gate's reason ($tooOld)", tooOld!!.startsWith("WebView gate: TOO_OLD"))
        }
        // the real gate: a WebView it holds stops the warm page too
        val g = WebViewGate.check(Kit.app)
        val now = EditorWarmup.blocked(Kit.app)
        Results.put("warmGate.real", "${g.describe()} -> ${now ?: "may start"}")
        if (!g.canOpenEditor) assertNotNull("the real gate holds this WebView: no warm page", now)
    }

    /**
     * The kit's pre-warmed Home (Kit.warmHome, #n) right after an editor. No warm page starts while an editor page is
     * there (EditorWarmup.start), and a closed editor keeps its page until its last save ended (fix/lifecycle). Run
     * 47715397950: #n came right after #m, whose editor page was still saving - the warm page did not start, Home
     * stayed open, and the next round's launch of Home waited its 45 s for a new activity ("Could not launch intent").
     * Here the editor before is still open when Home comes and closes 3 s later: Home waits for its page, then warms up.
     */
    @Test
    fun p_thePreWarmedHomeWaitsForTheEditorPageBeforeIt() {
        val f = Kit.blank(OfficeKind.WORD, "en", "xr-warm-after")
        val d = Kit.open(f, "en")
        d.waitReady()
        val closer = Thread {
            Thread.sleep(3_000)
            d.close()
        }
        closer.start()
        val t0 = android.os.SystemClock.elapsedRealtime()
        val home = Kit.warmHome("en")
        try {
            Results.put("warmAfterEditor.ms", android.os.SystemClock.elapsedRealtime() - t0)
            Results.put("warmAfterEditor.log", EditorWarmup.lastLog)
            var st = ""
            Kit.inst.runOnMainSync { st = EditorWarmup.state() }
            assertEquals("the warm page booted once the editor before it was gone", "booted", st)
        } finally {
            Kit.closeHome(home)
            closer.join(40_000)
        }
    }

    /**
     * Back while the document still opens in a pre-warmed page: the editor leaves - nothing in it can be unsaved, and
     * the page is not asked to save. ui run 47720113773 (AccountWallDeviceTest, a file opened behind the wall, the warm
     * page taken while sdkjs still booted): the close's save reached sdkjs's save entry before sdkjs had made its editor
     * api, the entry threw ("Cannot read properties of undefined (reading 'asc_Save')") and the editor stayed open with
     * "Couldn't save". That moment of the boot cannot be hit on time, so the page is put into it for the Back: its api
     * hidden (window.Asc, window.editor) and its save entry throwing that same error, then all put back. Before the fix
     * this fails with the save problem (proof branch proof/rc3-warm-after-editor); a booted page with no document yet
     * said "unmodified" and left (run 47723275167). The page's read of the document is held 6 s
     * ([EditorEngine.debugOpenDelayMs]) so the Back always comes while the document opens: on the API 36 tablet of
     * build run 47726403425 the warm page had it 756 ms after the open, before the Back.
     */
    @Test
    fun q_backWhileTheDocumentOpensInAPreWarmedPageLeaves() {
        val f = Kit.blank(OfficeKind.WORD, "en", "xr-warm-back")
        val home = Kit.warmHome("en")
        EditorEngine.debugOpenDelayMs = OPEN_HELD_MS
        try {
            val d = Kit.open(f, "en")
            try {
                val e = d.engine()
                var adopted = false
                var opening = false
                var chrome = false
                var booting = "?"
                var restored = "?"
                d.main {
                    adopted = e.adopted
                    chrome = it.chromeSession != null
                    e.call(BOOTING_SDKJS) { v, err -> booting = (v ?: err).toString() }
                }
                Kit.waitFor("the page put into sdkjs's boot", 10_000, 20) { d.main { booting != "?" } }
                d.main {
                    opening = !e.ready && e.loadedMs < 0          // checked in the same main-thread turn as the Back
                    // the page's scripts run in this order: the Back's save (if it asks the page), then back to normal
                    it.onBackPressedDispatcher.onBackPressed()
                    e.call(BOOTED_AGAIN) { v, err -> restored = (v ?: err).toString() }
                }
                Results.put("warmBack.adopted", adopted)
                Results.put("warmBack.backWhileOpening", opening)
                assertTrue("the editor took the warm page (${EditorWarmup.lastLog})", adopted)
                assertTrue("the chrome is there (Back goes through its save-then-leave)", chrome)
                assertEquals("the page was put into sdkjs's boot for the Back", "booting", d.main { booting })
                assertTrue("Back came while the document was still opening", opening)
                var problem: Any? = null
                try {
                    Kit.waitFor("the editor left after Back", 20_000, 200) {
                        d.main { a -> problem = a.chromeSession?.saveProblem; a.isFinishing || a.isDestroyed }
                    }
                } finally {
                    Results.put("warmBack.log", JSONArray(d.main { e.logSnapshot() }.takeLast(12)))
                    Results.put("warmBack.saveProblem", problem?.toString() ?: "none")
                    Results.put("warmBack.page", "$booting / $restored")
                }
                assertEquals("no save problem", null, problem)
                assertTrue("the file is untouched", f.isFile && f.length() > 0)
            } finally {
                d.close()
            }
        } finally {
            EditorEngine.debugOpenDelayMs = 0
            Kit.closeHome(home)
        }
    }

    /**
     * Stress leaks (API 36, run 47776422829): after 200 open / close cycles the app process still held 2-3 CLOSED
     * editor activities at every sample (Activities 1 -> 3/4, Views 9 + 11 per kept activity). Each one was kept 15-20 s
     * after its Back by a delayed main-thread message that nobody took back: the chrome's "Still saving" check
     * (EditorChromeSession.armSlowSave, 20 s: session -> bridge -> engine -> activity) and the engine's fallback for
     * closing the files-layer session (EditorEngine.finishDestroy, IO_DRAIN_MS 15 s: the activity's 'closed'). Here a
     * Word document opened in a pre-warmed page (Home's normal path, EditorWarmup) is closed with Back (save, then
     * leave), and the destroyed activity must be collectable soon after its onDestroy: a forced GC every 250 ms, the
     * activity gone within [RELEASED_MS]. Before the fix it stayed reachable for at least 15 s.
     */
    @Test
    fun r_aClosedPreWarmedEditorIsReleasedSoonAfterBack() {
        val f = Kit.blank(OfficeKind.WORD, "en", "xr-released")
        val home = Kit.warmHome("en")
        try {
            val closed = openAndBack(f)
            val heldMs = releasedAfter(closed.activity, closed.destroyedAt, HELD_RECORD_MS)
            Results.put("released.adopted", closed.adopted)
            Results.put("released.backToDestroyMs", closed.backToDestroyMs)
            Results.put("released.heldAfterDestroyMs", heldMs)
            Results.put("released.log", JSONArray(closed.log))
            assertTrue("the editor took the warm page (${EditorWarmup.lastLog})", closed.adopted)
            assertTrue(
                "the closed editor activity is still held ${if (heldMs < 0) "more than $HELD_RECORD_MS" else "$heldMs"} ms " +
                    "after its onDestroy (allowed: $RELEASED_MS ms) - something of the closed editor still refers to it; " +
                    "log: ${closed.log}",
                heldMs in 0..RELEASED_MS,
            )
        } finally {
            Kit.closeHome(home)
        }
    }

    /** what [openAndBack] leaves: the closed activity only through a weak reference */
    private class Closed(
        val activity: java.lang.ref.WeakReference<EditorActivity>,
        val adopted: Boolean,
        val destroyedAt: Long,
        val backToDestroyMs: Long,
        val log: List<String>,
    )

    /**
     * Opens [f] (the warm page takes it), Back, waits for onDestroy. Its own frame holds the activity strongly: once it
     * returned only the weak reference is left (the debug app keeps locals alive to the end of their method).
     */
    private fun openAndBack(f: File): Closed {
        val d = Kit.open(f, "en")
        d.waitReady()
        val adopted = d.main { it.engine!!.adopted }
        val e = d.engine()
        val from = d.log().size
        val t0 = android.os.SystemClock.elapsedRealtime()
        d.main { it.onBackPressedDispatcher.onBackPressed() }     // Back: the chrome saves if changed, then leaves
        var lines: List<String> = emptyList()
        try {
            Kit.waitFor("the editor destroyed after Back", 30_000, 50) { d.main { it.isDestroyed } }
        } finally {
            lines = d.main { e.logSnapshot() }.drop(from).takeLast(12)
        }
        val at = android.os.SystemClock.elapsedRealtime()
        return Closed(java.lang.ref.WeakReference(d.activity), adopted, at, at - t0, lines)
    }

    /** ms after [destroyedAt] when [ref] was cleared by a forced GC; -1 when it was still held after [limitMs] */
    private fun releasedAfter(ref: java.lang.ref.WeakReference<*>, destroyedAt: Long, limitMs: Long): Long {
        val end = destroyedAt + limitMs
        while (android.os.SystemClock.elapsedRealtime() < end) {
            Runtime.getRuntime().gc()
            System.runFinalization()
            Runtime.getRuntime().gc()
            if (ref.get() == null) return android.os.SystemClock.elapsedRealtime() - destroyedAt
            Thread.sleep(250)
        }
        return -1
    }

    /**
     * fix/warm-page round 2 (review): typing-safety while the page's idle snapshot (F-032 part 2, xr-bridge-android.js
     * idleTick) holds the page's main thread. The snapshot runs asc_nativeGetFile3 on that thread once the typing
     * stopped for 1 s; it took 67-1021 ms on the CI emulators (2313 ms once on API 33 / WebView 109), so a user who
     * types again right then types into a page that cannot run. Here the page holds its main thread [IDLE_HOLD_MS]
     * after each idle snapshot (a test-only hold, longer than any measured snapshot), and the Arabic / English sentence
     * with its 5 Enters, then (after Bold) the last word, are each sent while the page is held - the keys queue behind
     * the held page and must all arrive, in order. Then Select All, the save, and the saved file
     * (xr-typing-<lang>-held.docx, checked by scripts/engine/check_engine.py like every round).
     */
    @Test
    fun s_typingSafetyWhileAnIdleSnapshotHoldsThePage() {
        val failures = ArrayList<String>()
        for (lang in listOf("en", "ar")) {
            try {
                typingRound(lang, 1, held = true)
            } catch (e: AssertionError) {
                failures += "$lang: ${e.message}"
            }
        }
        Results.put("typing.held.failed", JSONArray(failures))
        assertTrue("typing-safety while an idle snapshot holds the page failed:\n" + failures.joinToString("\n"), failures.isEmpty())
    }

    /**
     * fix/warm-page round 2 (review): what the idle snapshot costs the user. In a blank Word document and in the
     * 6-page reading_6p.docx: a word, then the pause after which the page takes its idle snapshot, then ONE key typed
     * [PAUSE_MS] after the word reached the document (the idle snapshot starts 1.0-1.25 s after the last change), and
     * the time until that key is in the document ("first key after a pause"). The cycles alternate between the idle
     * snapshot on and off (window.__xrIdleOff, test only) in the same document: the A/B of the same page. Records the
     * cost of every idle snapshot (window.__xrIdleRuns). Measures only; asserts that every key arrived and that the idle
     * snapshot ran. The numbers and the budget: docs/perf/PERF.md "Idle snapshot (F-032 part 2)".
     */
    @Test
    fun t_idleSnapshotCostAndTheFirstKeyAfterAPause() {
        val delay = corpus().optInt("keyDelayMs", 60)
        // a copy of reading_6p.docx under its own name: the transports / open tests read reading_6p.docx itself
        val sixPages = File(com.xrero.office.editor.Blanks.documents(Kit.app), "xr-idle-perf-6p.docx")
            .apply { writeBytes(Kit.fixture("reading_6p.docx").readBytes()) }
        val docs = listOf(Kit.blank(OfficeKind.WORD, "en", "xr-idle-perf-blank"), sixPages)
        val summary = JSONObject()
        Ime.select()
        for (f in docs) {
            val key = "idlePerf.${f.nameWithoutExtension.replace('-', '_')}"
            Kit.open(f, "en").use { d ->
                d.waitReady()
                var layer: Any? = null
                runCatching { Kit.waitFor("android input layer installed", 30_000, 300) { layer = d.js(LAYER_JS); layer == "installed" } }
                assertEquals("web/xr-android-input.js in the Word editor", "installed", layer)
                focusEditor(d)
                val on = JSONArray()
                val off = JSONArray()
                for (c in 0 until IDLE_PERF_CYCLES) {
                    val idleOn = c % 2 == 0
                    assertEquals("idle switch", "ok", d.js("window.__xrIdleOff=${!idleOn};return 'ok';"))
                    val word = "zq$c "
                    imeRun("idleperf-$c-word", JSONArray().put(JSONArray(listOf("commitText", word, 1))), delay)
                    Kit.waitFor("'$word' in the document", 15_000, 20) { textHas(d, "zq$c") }
                    Thread.sleep(PAUSE_MS)
                    val mark = "kx$c"
                    val t0 = android.os.SystemClock.elapsedRealtime()
                    imeRun("idleperf-$c-key", JSONArray().put(JSONArray(listOf("commitText", mark, 1))), delay)
                    Kit.waitFor("'$mark' in the document", 15_000, 5) { textHas(d, mark) }
                    (if (idleOn) on else off).put(android.os.SystemClock.elapsedRealtime() - t0)
                }
                val runs = JSONArray(d.js("return JSON.stringify(window.__xrIdleRuns||[]);")?.toString() ?: "[]")
                val sent = (0 until runs.length()).map { runs.getJSONObject(it) }.filter { it.optString("r").startsWith("sent") }
                val costs = JSONArray(sent.map { it.optLong("ms") })
                val r = JSONObject().put("firstKeyMsIdleOn", on).put("firstKeyMsIdleOff", off).put("snapshotMs", costs).put("runs", runs)
                Results.put(key, r)
                summary.put(f.name, r)
                android.util.Log.i("XrPerf", "idle snapshot ${f.name}: $r")
                d.keepLog("idle-perf-${f.name}")
                assertTrue("the idle snapshot ran in ${f.name} (runs $runs)", costs.length() > 0)
            }
        }
        File(Kit.out, "idle-perf.json").writeText(summary.toString(1))
    }

    /** the Word document's text holds [s] */
    private fun textHas(d: Doc, s: String): Boolean =
        d.js("var ld=window.__xrApi&&__xrApi.WordControl&&__xrApi.WordControl.m_oLogicDocument;" +
            "return ld&&ld.GetText?String(ld.GetText()):'';")?.toString()?.lowercase()?.contains(s.lowercase()) == true

    /** [held]: every part after the first is typed while the page's idle snapshot holds its main thread (#s_) */
    private fun typingRound(lang: String, round: Int, warm: Boolean = false, held: Boolean = false) {
        val seq = corpus().getJSONObject("sequences").getJSONObject(lang)
        val delay = corpus().optInt("keyDelayMs", 60)
        val tag = if (held) "$lang-held" else if (warm) "$lang-warm" else if (round == 1) lang else "$lang-r$round"
        val name = "xr-typing-$tag"
        val f = Kit.blank(OfficeKind.WORD, seq.getString("blank"), name)
        Ime.select()
        val home = if (warm) Kit.warmHome(lang) else null
        try {
            typingIn(f, lang, tag, name, seq, delay, warm, held)
        } finally {
            home?.let { Kit.closeHome(it) }
        }
    }

    private fun typingIn(
        f: File, lang: String, tag: String, name: String, seq: JSONObject, delay: Int, warm: Boolean, held: Boolean = false,
    ) {
        Kit.open(f, lang).use { d ->
            d.waitReady()
            val adopted = d.main { it.engine!!.adopted }
            Results.put("typing.$tag.prewarmed", adopted)
            if (warm) assertTrue("the editor took over the pre-warmed page (${EditorWarmup.lastLog})", adopted)
            // the Android keyboard layer (web-android/xr-android-input.js) is loaded by EditorEngine into the editor
            var layer: Any? = null
            runCatching { Kit.waitFor("android input layer installed", 30_000, 300) { layer = d.js(LAYER_JS); layer == "installed" } }
            Results.put("typing.$tag.inputLayer", layer)
            assertEquals("web/xr-android-input.js in the Word editor", "installed", layer)
            focusEditor(d)
            // what the editor's input does while the keyboard types (focus, composition, clear, read-only, actions)
            Results.put("typing.$tag.trace", d.js(TRACE_JS))
            val parts = seq.getJSONArray("parts")
            val reports = JSONArray()
            val partStarts = JSONArray()
            // #s_: the page holds its main thread IDLE_HOLD_MS after each idle snapshot (xr-bridge-android.js idleTick)
            if (held) assertEquals("the test hold set", "ok", d.js("window.__xrIdleHoldMs=$IDLE_HOLD_MS;return 'ok';"))
            val heldParts = ArrayList<Int>()
            for (i in 0 until parts.length()) {
                if (i == parts.length() - 1) {
                    // Bold through the bridge (the native Bold of M4/M5 calls the same hook), then the last word
                    val r = d.js("return window.__xrToggle ? __xrToggle('bold', false) : 'no toggle';")
                    assertEquals("Bold toggle", "ok", r)
                }
                if (held && i > 0) {
                    // the user stopped typing: the page takes its idle snapshot and then cannot run for IDLE_HOLD_MS.
                    // Its log line is posted just before the hold, so the next keys go out while the page is held.
                    val before = d.log().count { it.contains(HOLD_LINE) }
                    try {
                        Kit.waitFor("the page's idle snapshot holds the page (before part $i)", 15_000, 20) {
                            d.log().count { it.contains(HOLD_LINE) } > before
                        }
                    } catch (e: AssertionError) {
                        // what the document and the page hold then: lost keys, a word still composed, a busy engine
                        throw AssertionError("${e.message}; document ${paras(d.jsJson(Doc.WORD_PROBE))}; idle " +
                            "${d.js(IDLE_WHY_JS)}; layer ${d.js(LAYER_STATS_JS)}; log ${d.log().takeLast(8)}")
                    }
                    heldParts += i
                }
                partStarts.put(System.currentTimeMillis())
                val rep = imeRun("typing-$tag-part$i", parts.getJSONObject(i).getJSONArray("steps"), delay)
                reports.put(JSONObject().put("ok", rep.optBoolean("ok")).put("steps", rep.optInt("steps"))
                    .put("ms", rep.optLong("ms")).put("failedCalls", failedCalls(rep)))
                assertTrue("keyboard replay failed: $rep".take(800), rep.optBoolean("ok"))
            }
            Results.put("typing.$tag.keyboard", reports)
            if (held) {
                // each held part's first keys went out while the page was held (wall clock of the same device)
                val holds = JSONArray(d.js("return JSON.stringify(window.__xrIdleHeld||[]);")?.toString() ?: "[]")
                val runs = d.js("return JSON.stringify(window.__xrIdleRuns||[]);")?.toString()
                Results.put("typing.$tag.holds", holds)
                Results.put("typing.$tag.idleRuns", runs)
                Results.put("typing.$tag.heldPartStarts", JSONArray(heldParts.map { partStarts.getLong(it) }))
                for (i in heldParts) {
                    val at = partStarts.getLong(i)
                    val inside = (0 until holds.length()).any { k ->
                        val h = holds.getJSONArray(k)
                        at >= h.getLong(0) - CLOCK_SLACK_MS && at < h.getLong(1)
                    }
                    assertTrue("precondition: part $i's keys started at $at, while the page was held ($holds)", inside)
                }
            }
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
        // the tap below and every test's typing assume the device's natural orientation; a rotation an earlier test
        // left behind comes back when the editor opens (Kit.rotate) and the tap then lands on the editor's toolbar
        assertEquals("the editor opened in rotation ${Kit.displayRotation()}, not the natural orientation - a rotation " +
            "an earlier test left behind (Kit.rotate)", Surface.ROTATION_0, Kit.displayRotation())
        var ok = false
        for (attempt in 1..3) {
            d.tap(0.5f, 0.35f)
            try {
                Kit.waitFor("editor input focused + keyboard connected", 15_000, 300) {
                    val p = d.jsJson(Doc.WORD_PROBE)
                    val ime = Ime.ping()
                    p.optBoolean("focus") && ime.optBoolean("connection") && ime.optString("package") == Kit.app.packageName &&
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


    // ---------------------------------------------------------------------------------------- (6) lifecycle

    /** what the keyboard typed in the "saved" sequence: "Saved text" in the first paragraph */
    private fun typeSavedText(d: Doc, tag: String) {
        val c = corpus().getJSONObject("sequences")
        focusEditor(d)
        imeRun(tag, c.getJSONObject("saved").getJSONArray("parts").getJSONObject(0).getJSONArray("steps"), corpus().optInt("keyDelayMs", 60))
        waitFirstParagraph(d, "Saved text")
    }

    @Test
    fun g_rotationDarkModeAndANewWindowSizeKeepThePage() {
        val f = Kit.blank(OfficeKind.WORD, "en", "xr-config")
        Ime.select()
        try {
            Kit.open(f, "en").use { d ->
                try {
                    d.waitReady()
                    typeSavedText(d, "config")
                    val loads = d.main { it.engine!!.loads }
                    val web = d.main { System.identityHashCode(it.engine!!.web) }
                    val from = d.log().size
                    val width = d.main { it.resources.configuration.screenWidthDp }
                    val orientation = d.main { it.resources.configuration.orientation }
                    // a quarter turn: landscape on a phone, portrait on a tablet (its natural orientation is landscape)
                    Kit.rotate(Surface.ROTATION_90)
                    Kit.waitFor("the other orientation", 20_000, 200) {
                        d.main { it.resources.configuration.orientation } != orientation
                    }
                    Results.put("config.orientation", "$orientation -> ${d.main { it.resources.configuration.orientation }}")
                    Kit.shell("cmd uimode night yes")
                    val dark = d.waitLog(Regex("^appearance dark: ok"), from, 30_000)
                    Kit.shell("wm size 1800x2400")
                    Kit.waitFor("the new window size reached the editor", 20_000, 200) {
                        d.main { it.resources.configuration.screenWidthDp } != width
                    }
                    Thread.sleep(1500)
                    Kit.screenshot("config-changed")
                    Results.put("config.appearance", dark)
                    Results.put("config.loads", d.main { it.engine!!.loads })
                    assertEquals("no reload after rotation / dark mode / resize", loads, d.main { it.engine!!.loads })
                    assertEquals("the same WebView", web, d.main { System.identityHashCode(it.engine!!.web) })
                    assertEquals("the typing is still there", "Saved text", paras(d.jsJson(Doc.WORD_PROBE)).firstOrNull())
                    // the undo history survived: Undo takes the typing back
                    assertEquals("ok", d.js("return window.__xrUndo ? __xrUndo(false) : 'no undo';"))
                    var after: String? = null
                    Kit.waitFor("Undo removed typed text", 10_000, 300) {
                        after = paras(d.jsJson(Doc.WORD_PROBE)).firstOrNull().orEmpty()
                        after != "Saved text"
                    }
                    Results.put("config.afterUndo", after)
                    assertTrue("Undo took back typed text: '$after'", "Saved text".startsWith(after!!))
                } finally {
                    // back to the natural orientation BEFORE the editor closes: turned back with the home screen on top,
                    // the rotation returns at the next test's launch (Kit.rotate) - every later test ran in landscape
                    Kit.shell("wm size reset")
                    Kit.shell("cmd uimode night no")
                    Kit.rotate(Surface.ROTATION_0)
                }
            }
        } finally {
            // again, for when the editor never opened
            Kit.shell("wm size reset")
            Kit.shell("cmd uimode night no")
            Kit.rotate(Surface.ROTATION_0)
        }
    }

    @Test
    fun h_aSaveThatFailsKeepsTheEditorOpenWithTheDialog() {
        val dir = java.io.File(Kit.app.filesDir, "xr-readonly").apply { setWritable(true, false); mkdirs() }
        val f = java.io.File(dir, "xr-save-fails.docx")
        Kit.blank(OfficeKind.WORD, "en", "xr-save-fails").copyTo(f, overwrite = true)
        Ime.select()
        try {
            Kit.open(f, "en").use { d ->
                d.waitReady()
                typeSavedText(d, "save-fails")
                d.main { it.engine!!.hideKeyboard() }
                // the save cannot write: the folder takes no new file (the save writes a temporary file, then renames)
                assertTrue("folder made read-only", dir.setWritable(false, false))
                val from = d.log().size
                d.main { it.onBackPressedDispatcher.onBackPressed() }
                Kit.waitFor("the save problem dialog", 120_000, 300) { d.main { it.chromeSession?.saveProblem != null } }
                val problem = d.main { it.chromeSession?.saveProblem }
                Kit.waitFor("'Couldn't save' on screen", 10_000, 300) { Kit.onScreen("Couldn't save") }
                Kit.screenshot("save-failed-dialog")
                Results.put("saveFails.problem", problem.toString())
                Results.put("saveFails.log", org.json.JSONArray(d.log().drop(from).takeLast(12)))
                assertTrue("the reason is known (not a timeout): $problem", problem?.failed != null)
                assertFalse("the editor stays open", d.main { it.isFinishing })
                assertTrue("the WebView is still there", d.main { it.engine!!.web != null })
                // Try again once the folder can be written: saved, then the editor leaves
                assertTrue(dir.setWritable(true, false))
                d.main { it.chromeSession!!.retryClose() }
                Kit.waitFor("the editor left after the retry", 120_000, 300) { d.main { it.isFinishing } }
            }
        } finally {
            dir.setWritable(true, false)
        }
        assertEquals("the retry saved the typing", "Saved text", docxText(f))
    }

    @Test
    fun i_backClosesThePagesOwnWindowFirst() {
        val f = Kit.blank(OfficeKind.WORD, "en", "xr-back")
        Kit.open(f, "en").use { d ->
            d.waitReady()
            val open = d.js(OPEN_WINDOW_JS)
            Results.put("back.windowOpen", open)
            assertTrue("a window of the page is open: $open", (open as? String)?.toIntOrNull()?.let { it > 0 } == true)
            Kit.screenshot("back-window-open")
            d.main { it.onBackPressedDispatcher.onBackPressed() }
            Kit.waitFor("the page's window closed", 10_000, 300) { d.js(VISIBLE_WINDOWS_JS) == "0" }
            Thread.sleep(1000)
            assertFalse("the first Back only closed the window", d.main { it.isFinishing })
            // nothing open now: Back saves if changed (nothing changed) and leaves
            d.main { it.onBackPressedDispatcher.onBackPressed() }
            Kit.waitFor("the editor left on the second Back", 60_000, 300) { d.main { it.isFinishing } }
            Results.put("back.ok", true)
        }
    }

    @Test
    fun j_afterTheProcessEndedTheSessionComesBackWithTheCopy() {
        // a read-only source (another app's file, read grant only): the first edit copies it into "Xrero Office"
        val share = java.io.File(Kit.app.cacheDir, "xr-share").apply { mkdirs() }
        val src = java.io.File(share, "xr-restore.docx")
        Kit.blank(OfficeKind.WORD, "en", "xr-restore-src").copyTo(src, overwrite = true)
        val srcSha = EditorDocument.sha256(src.readBytes())
        val uri = FileProvider.getUriForFile(Kit.app, Kit.app.packageName + ".fileprovider", src)
        val ref = FileRef(
            key = uri.toString(), name = src.name, format = OfficeFormats.detect(src.name, null)!!,
            origin = Origin.READ_ONLY, uri = uri, place = uri.authority.orEmpty(),
        )
        val session = DocumentSession(Kit.app, ref)
        val token = EditorSessions.put(session)
        val i = Intent(Kit.app, EditorActivity::class.java)
            .putExtra(EditorActivity.EXTRA_SESSION, token).putExtra(EditorActivity.EXTRA_TITLE, src.name)
            .putExtra(EditorActivity.EXTRA_LANG, "en").putExtra("XR_TEST_SESSION", true)
            .setData(uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        Ime.select()
        val first = Kit.inst.startActivitySync(i) as EditorActivity
        var copy: java.io.File? = null
        Doc(first, src).let { d ->
            d.waitReady()
            typeSavedText(d, "restore")
            Kit.waitFor("the copy in Xrero Office", 30_000, 300) { session.ref.origin == Origin.OWN }
            copy = session.ref.file
            d.save()
            d.keepLog("xr-restore-before.docx")
        }
        val copyFile = copy!!
        assertEquals("the copy holds the typing", "Saved text", docxText(copyFile))
        // Android ends the process: the in-memory session is gone; the activity comes back from its saved state
        assertTrue(EditorSessions.remove(token) != null)
        Kit.inst.runOnMainSync { first.recreate() }
        var again: EditorActivity? = null
        Kit.waitFor("the re-created editor", 60_000, 300) {
            Kit.inst.runOnMainSync {
                again = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
                    .filterIsInstance<EditorActivity>().firstOrNull { it !== first }
            }
            again != null
        }
        Doc(again!!, copyFile).use { d ->
            d.waitReady()
            val restored = EditorSessions.get(token)
            Results.put("restore.ref", restored?.ref?.toString())
            assertEquals("the session is back under its token, on the copy", copyFile.canonicalPath, restored?.ref?.file?.canonicalPath)
            assertEquals("the copy's text is on screen", "Saved text", paras(d.jsJson(Doc.WORD_PROBE)).firstOrNull())
            Kit.screenshot("restore-reopened")
            // the next save goes to the copy
            val c = corpus().getJSONObject("sequences")
            focusEditor(d)
            imeRun("restore-more", c.getJSONObject("unsaved").getJSONArray("parts").getJSONObject(0).getJSONArray("steps"), corpus().optInt("keyDelayMs", 60))
            waitFirstParagraph(d, "Saved text plus unsaved")
            d.save()
        }
        assertEquals("the next save went to the copy", "Saved text plus unsaved", docxText(copyFile))
        assertTrue("the read-only source was never written", srcSha.contentEquals(EditorDocument.sha256(src.readBytes())))
    }

    /**
     * Back after a save that could not write the file that was opened (another app's file refused "rwt" and "wt") and
     * went to a copy in "Xrero Office" instead: the editor says so BEFORE it goes - the copy notice (Show in Files /
     * OK) with the copy's name - and leaves on OK. Before, Back left at once and the only word was a snackbar that went
     * away with the screen. The provider here is the app's own FileProvider over a file made read-only.
     */
    @Test
    fun k_backAfterASaveThatWentToACopyTellsTheUserFirst() {
        val share = File(Kit.app.cacheDir, "xr-share").apply { mkdirs() }
        val src = File(share, "xr-refuses.docx")
        if (src.exists()) src.setWritable(true, false)
        Kit.blank(OfficeKind.WORD, "en", "xr-refuses-src").copyTo(src, overwrite = true)
        val srcSha = EditorDocument.sha256(src.readBytes())
        val uri = FileProvider.getUriForFile(Kit.app, Kit.app.packageName + ".fileprovider", src)
        // ORIGINAL: the app was given the file to edit in place - the save tries the provider first
        val ref = FileRef(
            key = uri.toString(), name = src.name, format = OfficeFormats.detect(src.name, null)!!,
            origin = Origin.ORIGINAL, uri = uri, place = uri.authority.orEmpty(),
        )
        val session = DocumentSession(Kit.app, ref)
        val token = EditorSessions.put(session)
        val i = Intent(Kit.app, EditorActivity::class.java)
            .putExtra(EditorActivity.EXTRA_SESSION, token).putExtra(EditorActivity.EXTRA_TITLE, src.name)
            .putExtra(EditorActivity.EXTRA_LANG, "en").putExtra("XR_TEST_SESSION", true)
            .setData(uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        Ime.select()
        try {
            val a = Kit.inst.startActivitySync(i) as EditorActivity
            Doc(a, src).use { d ->
                d.waitReady()
                typeSavedText(d, "copy-notice")
                d.main { it.engine!!.hideKeyboard() }
                // the provider refuses the write from now on (the file opened fine before)
                assertTrue("source made read-only", src.setWritable(false, false))
                val from = d.log().size
                d.main { it.onBackPressedDispatcher.onBackPressed() }
                Kit.waitFor("the copy notice", 120_000, 300) { d.main { it.chromeSession?.copyNotice != null } }
                val notice = d.main { it.chromeSession?.copyNotice }
                Kit.waitFor("'Couldn't save to the original' on screen", 10_000, 300) { Kit.onScreen("Couldn't save to the original") }
                Kit.screenshot("copy-notice")
                Thread.sleep(1500)
                Results.put("copyNotice.text", notice.toString())
                Results.put("copyNotice.log", JSONArray(d.log().drop(from).takeLast(12)))
                assertFalse("the editor waits for the user to read it", d.main { it.isFinishing })
                assertEquals("the notice names the copy", session.ref.name, notice!!.copyName)
                assertTrue("Show in Files is offered", Kit.onScreen("Show in Files"))
                d.main { it.chromeSession!!.acknowledgeCopy(showInFiles = false) }
                Kit.waitFor("the editor left after OK", 60_000, 300) { d.main { it.isFinishing } }
            }
        } finally {
            src.setWritable(true, false)
            EditorSessions.remove(token)
        }
        assertEquals("the edits went to a copy in Xrero Office", Origin.OWN, session.ref.origin)
        assertEquals("the copy holds the typing", "Saved text", docxText(session.ref.file!!))
        assertTrue("the file that was opened is unchanged", srcSha.contentEquals(EditorDocument.sha256(src.readBytes())))
    }

    /**
     * The keyboard corpus (scripts/ime, ImeInstrumentation) types into a test page; here every sequence that FAILS
     * there without the Android input layer (Samsung: backspace after a space, a backspace run, a paragraph join, the
     * double-space period; Arabic; raw deletes) is typed into the SHIPPED editor - EditorActivity with the app's own
     * bridge, focus guard and input layer - each in a new blank, through the real Android input path (ScriptIme;
     * "recompose" reads THIS field). Every sequence must give exactly its text, or - counted as the corpus gate counts
     * it (ImeInstrumentation: PASS*) - the same characters where only the editor's own AutoCorrect capitalised a
     * sentence start: Word's feature, applied to typed (not composed) text on every platform, so a keyboard without
     * predictions (samsung-nopredict) gets "Goods" for "goods" at the start of a paragraph (run 47626111711).
     * Gate: the keyboard jobs (API 36 + 33) run this test alone, the app jobs with the whole class.
     */
    @Test
    fun l_keyboardRoundsThatFailWithoutTheLayerPassInTheShippedEditor() {
        val rounds = corpus().getJSONArray("keyboardRounds")
        val delay = corpus().optInt("keyDelayMs", 60)
        val failures = ArrayList<String>()
        val results = JSONArray()
        Ime.select()
        for (n in 0 until rounds.length()) {
            val r = rounds.getJSONObject(n)
            val id = r.getString("id")
            val lang = r.getString("blank")
            val expect = r.getJSONArray("expect").let { e -> (0 until e.length()).map { e.getString(it) } }
            var got: List<String> = emptyList()
            val rest = { g: List<String> -> g.size >= expect.size && g.drop(expect.size).all { it.isEmpty() } }
            val exact = { g: List<String> -> rest(g) && g.take(expect.size) == expect }
            val capOnly = { g: List<String> ->
                rest(g) && g.take(expect.size).map(ImeInstrumentation::sentenceFold) == expect.map(ImeInstrumentation::sentenceFold)
            }
            try {
                Kit.open(Kit.blank(OfficeKind.WORD, lang, "xr-kbd-$id"), lang).use { d ->
                    d.waitReady()
                    var layer: Any? = null
                    runCatching { Kit.waitFor("android input layer installed", 30_000, 300) { layer = d.js(LAYER_JS); layer == "installed" } }
                    assertEquals("web/xr-android-input.js in the Word editor", "installed", layer)
                    focusEditor(d)
                    val rep = imeRun("kbd-$id", r.getJSONArray("steps"), delay)
                    assertTrue("keyboard replay failed: $rep".take(600), rep.optBoolean("ok"))
                    runCatching {
                        Kit.waitFor("$expect in the document", 15_000, 400) { paras(d.jsJson(Doc.WORD_PROBE)).let { exact(it) || capOnly(it) } }
                    }
                    got = paras(d.jsJson(Doc.WORD_PROBE))
                    Kit.screenshot("kbd-$id")
                    if (!exact(got) && !capOnly(got)) {
                        failures += "$id (${r.optString("corpus")}): expected $expect, the document holds $got (calls: ime-kbd-$id.json)"
                    }
                }
            } catch (e: Throwable) {
                failures += "$id: ${e.message?.take(500)}"
            }
            val res = JSONObject().put("id", id).put("corpus", r.optString("corpus")).put("expect", JSONArray(expect)).put("got", JSONArray(got))
                .put("exact", exact(got))
            if (!exact(got) && capOnly(got)) res.put("note", "engine AutoCorrect capitalised a sentence start")
            results.put(res)
        }
        Results.put("keyboardRounds.results", results)
        Results.put("keyboardRounds.failures", JSONArray(failures))
        assertTrue(
            "keyboard rounds failed in the shipped editor (${failures.size} of ${rounds.length()}):\n" + failures.joinToString("\n"),
            failures.isEmpty(),
        )
    }

    /**
     * Keys while the engine is busy (web-android/xr-android-input.js fix 4). sdkjs drops every key press and input
     * event during a long action and afterwards replays only the field's text: in run 47626111711 (API 36 tablet,
     * typing-safety round 2) the five Enters typed while the first Arabic letter loaded its font were lost and the
     * next word joined the Arabic sentence. Here the long action is the engine's own (sync_StartAction /
     * sync_EndAction, what its font loader calls), made on purpose so the window is certain: a composition that began
     * before it is committed during it, and two Enters come during it. All of it must reach the document, in order.
     */
    @Test
    fun m_keysWhileTheEngineIsBusyAreNotLost() {
        busyKeys("xr-busy", lateReplay = false)
    }

    /**
     * The same, with the keyboard's next text ('end') arriving after the engine frees but BEFORE the layer's replay
     * timer has run - Chromium runs input tasks before timers, so a fast typist gets there first. That race made #m
     * flaky on API 36: run 47979337320 (job 147199265265) saved [one twoend, , ], and #b on main (run 47849436878,
     * tablet) saved 'Bol' before three held Enters. Here the replay timer is made late on purpose (only the layer's
     * replayHeld timer, held back 5 s), so the race is certain: the held Enters must still come before 'end'.
     */
    @Test
    fun m3_keysTypedRightAfterTheEngineFreesComeAfterTheHeldOnes() {
        busyKeys("xr-busy-late", lateReplay = true)
    }

    private fun busyKeys(name: String, lateReplay: Boolean) {
        val f = Kit.blank(OfficeKind.WORD, "en", name)
        val delay = corpus().optInt("keyDelayMs", 60)
        fun steps(vararg calls: List<Any>) = JSONArray().apply { calls.forEach { put(JSONArray(it)) } }
        Ime.select()
        Kit.open(f, "en").use { d ->
            d.waitReady()
            var layer: Any? = null
            runCatching { Kit.waitFor("android input layer installed", 30_000, 300) { layer = d.js(LAYER_JS); layer == "installed" } }
            assertEquals("web/xr-android-input.js in the Word editor", "installed", layer)
            focusEditor(d)
            // composed words (as a predicting keyboard types them): the editor's AutoCorrect leaves composed text alone
            imeRun("busy-before", steps(
                listOf("setComposingText", "one", 1), listOf("finishComposingText"), listOf("commitText", " ", 1),
                listOf("setComposingText", "tw", 1),
            ), delay)
            // a sentence-start capital from the editor's AutoCorrect is not what this test is about (see test l)
            val fold = { g: List<String> -> g.map(ImeInstrumentation::sentenceFold) }
            Kit.waitFor("'one tw' typed", 15_000, 300) { fold(paras(d.jsJson(Doc.WORD_PROBE))).firstOrNull() == "one tw" }
            assertEquals("the engine is busy", "busy", d.js(BUSY_START_JS))
            if (lateReplay) assertEquals("the layer's replay timer held back", "late", d.js(LATE_REPLAY_JS))
            val during = imeRun("busy-during", steps(listOf("commitText", "two", 1), listOf("commitText", "\n", 1), listOf("commitText", "\n", 1)), delay)
            assertTrue("keyboard replay failed: $during".take(600), during.optBoolean("ok"))
            Thread.sleep(1000)
            Results.put(if (lateReplay) "busyLate.during" else "busy.during", JSONArray(paras(d.jsJson(Doc.WORD_PROBE))))
            assertEquals("the engine is free", "free", d.js(BUSY_END_JS))
            imeRun("busy-after", steps(listOf("commitText", "end", 1)), delay)
            if (lateReplay) assertEquals("the replay timer back to normal", "restored", d.js(REPLAY_TIMER_BACK_JS))
            val want = listOf("one two", "", "end")
            var got: List<String> = emptyList()
            runCatching { Kit.waitFor("$want in the document", 15_000, 300) { got = paras(d.jsJson(Doc.WORD_PROBE)); fold(got) == want } }
            got = paras(d.jsJson(Doc.WORD_PROBE))
            Kit.screenshot(if (lateReplay) "busy-keys-late" else "busy-keys")
            val stats = d.js("return JSON.stringify(window.__xrAndroidInput.stats);").toString()
            val key = if (lateReplay) "busyLate" else "busy"
            Results.put("$key.got", JSONArray(got))
            Results.put("$key.layer", stats)
            assertEquals("the commit and both Enters typed while the engine was busy (layer: $stats)", want, fold(got))
            d.save()
            d.keepLog("$name.docx")
        }
        assertEquals("the saved file", "one two|end", docxText(f).split('|').map(ImeInstrumentation::sentenceFold).joinToString("|"))
    }

    /**
     * A key held while the engine was busy stays before the word typed right after the engine is free again
     * (web-android/xr-android-input.js fix 4, the order). Build run 47989100778, API 36 tablet, typing-safety round 1
     * (EngineSpikeTest#b): the first Arabic letter made the engine load its font (long action, page trace startAction
     * 1:2 at +4524 ms, endAction at +4985 ms); four of the five Enters came during it and were held. The keyboard's
     * next word ('Bold') started its composition at +5003 ms - 18 ms after the end, before the layer's 30 ms replay
     * poll - so the word went in first and the Enters after it: the document read "مرحبا بالعالم", "Bold", "", "", "", "".
     * Main's push run 47849436878 failed this leg the same way. Here the window is certain: one script holds an Enter
     * in an engine long action ([BUSY_ORDER_JS]), ends the action and starts the next word's composition in the same
     * task, as the keyboard's events came then. The document must read "one", "end".
     */
    @Test
    fun m2_aKeyHeldWhileBusyStaysBeforeTheNextWord() {
        val f = Kit.blank(OfficeKind.WORD, "en", "xr-busy-order")
        val delay = corpus().optInt("keyDelayMs", 60)
        fun steps(vararg calls: List<Any>) = JSONArray().apply { calls.forEach { put(JSONArray(it)) } }
        Ime.select()
        Kit.open(f, "en").use { d ->
            d.waitReady()
            var layer: Any? = null
            runCatching { Kit.waitFor("android input layer installed", 30_000, 300) { layer = d.js(LAYER_JS); layer == "installed" } }
            assertEquals("web/xr-android-input.js in the Word editor", "installed", layer)
            focusEditor(d)
            imeRun("busy-order-before", steps(listOf("setComposingText", "one", 1), listOf("finishComposingText")), delay)
            val fold = { g: List<String> -> g.map(ImeInstrumentation::sentenceFold) }
            Kit.waitFor("'one' typed", 15_000, 300) { fold(paras(d.jsJson(Doc.WORD_PROBE))).firstOrNull() == "one" }
            val r = d.js(BUSY_ORDER_JS)?.toString() ?: "null"
            Results.put("busyOrder.script", r)
            assertEquals("the Enter held in a long action, then the next word at once", "done", r)
            val want = listOf("one", "end")
            var got: List<String> = emptyList()
            runCatching { Kit.waitFor("$want in the document", 10_000, 300) { got = paras(d.jsJson(Doc.WORD_PROBE)); fold(got) == want } }
            got = paras(d.jsJson(Doc.WORD_PROBE))
            val stats = d.js("return JSON.stringify(window.__xrAndroidInput.stats);").toString()
            Results.put("busyOrder.got", JSONArray(got))
            Results.put("busyOrder.layer", stats)
            Kit.screenshot("busy-order")
            assertEquals("busy order: the Enter held while the engine was busy comes before the next word (layer: $stats)",
                want, fold(got))
        }
    }

    /**
     * M3 (matrix run 47776487961, API 33 phone, WebView 109, a busy emulator): a new presentation ended in the
     * editor's "An error has occurred while opening the file". The phone's slide strip asked for slide 1's thumbnail
     * while the presentation's fonts were still loading; the engine drew it without its font ('slide thumb 0 Cannot
     * read properties of null (reading 'm_pFaceInfo')'), its text measurer kept that font as set up with no font file
     * behind it, and when the fonts arrived the open's own layout threw the same error into window.onerror: engine
     * error -82, the open ended. Here every font file is held [FONT_DELAY_MS] ([EditorEngine.debugFontDelayMs]) and,
     * while they load, slide 1's thumbnail is asked for (the hook the strip calls, then the strip itself): the open
     * must end ready, with no uncaught error, no thumbnail drawn before the fonts, and slide 1's picture in the strip
     * once they are there (the phone; a tablet has no strip).
     */
    @Test
    fun t_aNewPresentationWhoseFontsArriveLateOpensWithoutAnError() {
        val f = Kit.blank(OfficeKind.SLIDE, "en", "xr-late-fonts")
        EditorEngine.debugFontDelayMs = FONT_DELAY_MS
        try {
            val d = Kit.open(f, "en")
            try {
                // the moment the bug needs: the presentation is in the engine, its fonts are not
                var seen = ""
                Kit.waitFor("the new presentation in the engine", 120_000, 100) {
                    seen = runCatching { d.js(FONTS_PENDING_JS, 5_000)?.toString() ?: "" }.getOrDefault("")
                    seen == "pending" || seen == "complete"
                }
                Results.put("lateFonts.seen", seen)
                assertEquals("the presentation was in the engine while its fonts were held $FONT_DELAY_MS ms", "pending", seen)
                val early = runCatching { d.js(SLIDE_THUMB_JS, 10_000)?.toString() ?: "null" }.getOrElse { "js: ${it.message}" }
                val strip = d.main { a -> a.chromeSession?.slides?.let { s -> s.refresh(all = true); s.stripOn } ?: false }
                Results.put("lateFonts.earlyThumb", early.take(160))
                Results.put("lateFonts.strip", strip)
                val e = d.engine()
                Kit.waitFor("the editor ready, or an engine error", 120_000, 300) {
                    d.main { _ -> e.ready || e.logSnapshot().any { line -> ENGINE_ERROR.containsMatchIn(line) } }
                }
                Thread.sleep(2_000)                                  // what the open's end still throws
                val log = d.log()
                val errors = log.filter { ENGINE_ERROR.containsMatchIn(it) }
                val drawn = log.filter { THUMB_FAILED.containsMatchIn(it) }
                Results.put("lateFonts.errors", JSONArray(errors.take(6)))
                Results.put("lateFonts.thumbFailed", JSONArray(drawn.take(6)))
                Results.put("lateFonts.openMs", d.main { e.openMs })
                assertTrue("M3: an uncaught engine error while the fonts arrived late: ${errors.take(4)}", errors.isEmpty())
                assertTrue("M3: a slide thumbnail was drawn before the fonts arrived: ${drawn.take(2)}", drawn.isEmpty())
                assertTrue("the editor is ready", d.main { e.ready })
                if (strip) {
                    Kit.waitFor("M3: the strip draws slide 1 once the fonts are there", 20_000, 300) {
                        d.main { a -> a.chromeSession?.slides?.thumbs?.containsKey(0) == true }
                    }
                }
                Kit.screenshot("late-fonts")
            } finally {
                d.close()
            }
        } finally {
            EditorEngine.debugFontDelayMs = 0
        }
    }

    /**
     * M3: the page that ended in that error was the THIRD load of the open. The watchdog had reloaded the editor twice,
     * 40 s after each start, while its resources were still arriving (the spreadsheet opened before it needed 52 s and
     * the same two reloads; its profile: 217 resources over 39 s of boot). A load that keeps making progress must not
     * be reloaded: here the page's font files come one at a time, [FONT_DRIP_MS] apart ([EditorEngine.debugFontDripMs]),
     * so the open takes well over 40 s while a font arrives every few seconds. It must end ready, in its first load.
     * (Build run 47890810509 held EVERY request of the page instead: sdk-all.js came after 90 s, past the 60 s xr-host.js
     * patches the engine for, and that page stalled for good - a page that no longer makes progress is reloaded,
     * rightly. The fonts come after the engine is patched.)
     */
    @Test
    fun u_aSlowButProgressingOpenIsNotReloaded() {
        val f = Kit.blank(OfficeKind.WORD, "en", "xr-slow-open")
        EditorEngine.debugFontsDripped = 0
        EditorEngine.debugFontDripMs = FONT_DRIP_MS
        try {
            val d = Kit.open(f, "en")
            try {
                val e = d.engine()
                var reload: String? = null
                Kit.waitFor("the slow open ends ready or is reloaded", SLOW_OPEN_LIMIT_MS, 500) {
                    d.main { _ ->
                        reload = e.logSnapshot().firstOrNull { line -> line.startsWith("editor not ready after") }
                        reload != null || e.ready
                    }
                }
                EditorEngine.debugFontDripMs = 0
                val ms = d.main { e.openMs }
                val loads = d.main { e.loads }
                Results.put("slowOpen.openMs", ms)
                Results.put("slowOpen.loads", loads)
                Results.put("slowOpen.fontsDripped", EditorEngine.debugFontsDripped)
                Results.put("slowOpen.reload", reload ?: "none")
                assertNull("M3: the page was reloaded while it was still loading: $reload", reload)
                assertEquals("M3: the page was reloaded while it was still loading (loads)", 1, loads)
                assertTrue("the drip held the open past the watchdog's ${EditorEngine.WATCHDOG_MS} ms (it took $ms ms)",
                    ms > EditorEngine.WATCHDOG_MS)
            } finally {
                d.close()
            }
        } finally {
            EditorEngine.debugFontDripMs = 0
        }
    }

    // ---------------------------------------------------------------------------------------- (7) page label, F-015

    /**
     * F-015: while EDITING, the status bar's "Page X of Y" (web-apps #label-pages; on a phone xr-host.js restyles the
     * same label as the bottom bar's page pill) names the page on screen after the user scrolls - not the caret's page.
     * sdkjs sends asc_onCurrentPage, the label's only input, for the caret's page while editing; real-user run
     * 47776416885 B12 (edit mode) showed "Page 75 of 200" with page 200 on screen.
     * reading_6p.docx (6 pages) is opened for editing with the caret on page 1, then:
     *  1. real finger swipes (`input swipe`) until a later page fills the view: the label names that page (the page
     *     with most of its height in the view, xr-host's wordVisiblePage rule);
     *  2. a full recalculation (what sdkjs runs when a late font arrives or a long document is still paginating), which
     *     repeats the caret's page: the label still names the page on screen;
     *  3. a tap on the page (the caret goes there): the label names a page that is on screen.
     */
    @Test
    fun r_thePageLabelNamesThePageOnScreenAfterAScroll() {
        val f = Kit.fixture("reading_6p.docx")
        Kit.open(f, "en").use { d ->
            d.waitReady()
            var s = d.jsJson(PILL_JS)
            Kit.waitFor("reading_6p.docx laid out (6 pages)", 60_000, 300) { s = d.jsJson(PILL_JS); s.optInt("pages") == 6 }
            Results.put("pill.open", s)
            assertTrue("setup: no page label in the editor ($s)", s.optInt("labelPage") > 0)
            var swipes = 0
            while (s.optInt("page") < 4 && swipes < 30) {
                swipeUp(d)
                swipes++
                Thread.sleep(400)
                s = d.jsJson(PILL_JS)
            }
            s = settled(d)
            Kit.screenshot("page-label-1-scrolled")
            Results.put("pill.scrolled", s.put("swipes", swipes))
            assertTrue("setup: $swipes swipes did not bring page 4 or later on screen ($s)", s.optInt("page") >= 4)
            s = labelOnPage(d)
            Results.put("pill.scrolledLabel", s)
            assertEquals("F-015: after a finger scroll the label says '${s.optString("label")}' while page ${s.optInt("page")} " +
                "is on screen (caret on page ${s.optInt("caret")}; $s)", s.optInt("page"), s.optInt("labelPage"))

            // 2. a full recalculation repeats the caret's page (DrawingDocument.OnEndRecalculate)
            assertEquals("setup: page reports recorded", "ok", d.js(PAGE_LOG_JS))
            assertEquals("setup: full recalculation", "ok", d.js(RECALC_JS))
            Thread.sleep(3000)
            val log = d.js("return JSON.stringify(window.__xrPageLog||[]);").toString()
            s = labelOnPage(d)
            Kit.screenshot("page-label-2-recalculated")
            Results.put("pill.recalculated", s.put("reports", log))
            assertTrue("setup: the recalculation reported no page to the label (reports $log, $s)", log != "[]")
            assertEquals("F-015: after a recalculation (reports $log) the label says '${s.optString("label")}' while page " +
                "${s.optInt("page")} is on screen ($s)", s.optInt("page"), s.optInt("labelPage"))

            // 3. a tap puts the caret on the page in view: the label names a page that is on screen
            d.tap(0.5f, 0.45f)
            Thread.sleep(1500)
            s = settled(d)
            Kit.screenshot("page-label-3-tapped")
            Results.put("pill.tapped", s)
            assertTrue("F-015: after a tap the label says '${s.optString("label")}' but pages ${s.optInt("first")}-" +
                "${s.optInt("last")} are on screen ($s)", s.optInt("labelPage") in s.optInt("first")..s.optInt("last"))
        }
    }

    /** a finger swipe up the editor page (scrolls the document down), through the input system */
    private fun swipeUp(d: Doc) {
        val (x, top, h) = d.main { a ->
            val w = a.engine!!.web ?: throw AssertionError("no WebView")
            val loc = IntArray(2)
            w.getLocationOnScreen(loc)
            Triple(loc[0] + w.width / 2, loc[1], w.height)
        }
        Kit.shell("input swipe $x ${top + (h * 0.75).toInt()} $x ${top + (h * 0.30).toInt()} 300")
    }

    /** [PILL_JS] once the view stopped moving (the same scroll position three reads in a row, at most 10 s) */
    private fun settled(d: Doc): JSONObject {
        var s = d.jsJson(PILL_JS)
        var same = 0
        val end = System.currentTimeMillis() + 10_000
        while (same < 3 && System.currentTimeMillis() < end) {
            Thread.sleep(400)
            val n = d.jsJson(PILL_JS)
            same = if (n.optInt("y", -1) == s.optInt("y", -2)) same + 1 else 0
            s = n
        }
        return s
    }

    /** [PILL_JS] once the label names the page on screen, or after 5 s (then the caller's assertion shows both) */
    private fun labelOnPage(d: Doc): JSONObject {
        var s = settled(d)
        val end = System.currentTimeMillis() + 5_000
        while (s.optInt("labelPage") != s.optInt("page") && System.currentTimeMillis() < end) {
            Thread.sleep(300)
            s = d.jsJson(PILL_JS)
        }
        return s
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

        /** #s_: how long the page holds its main thread after each idle snapshot (above the longest measured, 2313 ms) */
        const val IDLE_HOLD_MS = 2_500L
        /** #s_: the page's log line just before the hold (xr-bridge-android.js idleTick) */
        const val HOLD_LINE = "snapshot (idle): holding the page"
        /** #s_: why the idle snapshot does not go (xr-bridge-android.js __xrIdleWhy) + whether the engine is busy */
        const val IDLE_WHY_JS = "var w=window.__xrIdleWhy?__xrIdleWhy():{none:1};var a=window.__xrApi;" +
            "try{w.longAction=!!(a&&a.isLongAction&&a.isLongAction());}catch(e){}" +
            "try{var ci=a.WordControl.m_oLogicDocument.getCompositeInput();w.composite=!!(ci&&ci.isInProgress&&ci.isInProgress());}catch(e){}" +
            "return JSON.stringify(w);"
        /** #s_: the keyboard layer's counters (web-android/xr-android-input.js) */
        const val LAYER_STATS_JS = "var X=window.__xrAndroidInput;return X?JSON.stringify(X.stats):'no layer';"
        /** #s_: the page's Date.now() and the test's currentTimeMillis are the same device clock; ms of slack */
        const val CLOCK_SLACK_MS = 50L
        /** #t_: the pause before the measured key; the idle snapshot starts 1000-1250 ms after the last change */
        const val PAUSE_MS = 1_150L
        /** #t_: cycles per document (even = idle snapshot on, odd = off) */
        const val IDLE_PERF_CYCLES = 8

        /** EngineSpikeTest#q: how long the page's read of the document is held, so the Back comes while it opens */
        const val OPEN_HELD_MS = 6_000L
        /**
         * #r: a closed editor activity must be collectable this soon after its onDestroy. The stress leaks suite counts
         * activities ~5 s after the last Back (tools/stress/run_suite.py s6_leaks: Back, 2 s, two forced GCs).
         */
        const val RELEASED_MS = 5_000L
        /** #r: how long the test keeps forcing GCs to record how long a closed activity was really held */
        const val HELD_RECORD_MS = 30_000L
        /**
         * #q: the editor frame as in the middle of sdkjs's boot (ui run 47720113773): no editor api yet (window.Asc,
         * window.editor), and sdkjs's save entry there already, throwing what it threw then. [BOOTED_AGAIN] puts it back.
         */
        const val BOOTING_SDKJS = "var w=window;if(!w.__xrBoot)w.__xrBoot={asc:w.Asc,ed:w.editor,save:w.DesktopOfflineAppDocumentStartSave};" +
            "w.Asc=undefined;w.editor=undefined;w.DesktopOfflineAppDocumentStartSave=function(){" +
            "throw new TypeError(\"Cannot read properties of undefined (reading 'asc_Save')\");};return 'booting';"
        const val BOOTED_AGAIN = "var w=window,b=w.__xrBoot;if(!b)return 'nothing to restore';w.Asc=b.asc;w.editor=b.ed;" +
            "w.DesktopOfflineAppDocumentStartSave=b.save;delete w.__xrBoot;return 'restored';"

        /** #t: how long every font file of the page is held (the presentation is open before its fonts are) */
        const val FONT_DELAY_MS = 5_000L
        /** #t: 'pending' while the engine has the presentation (a slide) but not yet its fonts, then 'complete' */
        const val FONTS_PENDING_JS = "var a=window.__xrApi;if(!a||!a.getCountPages)return 'no api';var n=0;" +
            "try{n=a.getCountPages()|0;}catch(e){}if(n<1)return 'no slides';" +
            "return a.isDocumentLoadComplete?'complete':'pending';"
        /** #t: what the strip asks for (EditorChromeController.slideThumbs), slide 1 only */
        const val SLIDE_THUMB_JS = "return window.__xrSlideThumbs ? __xrSlideThumbs(0, 0, 96) : 'no slides';"
        /** #t: the page's uncaught errors and the engine's own error (xr-host.js window.onerror / asc_onError) */
        val ENGINE_ERROR = Regex("^error: Uncaught|^engine error id=|changesError")
        /** #t: a thumbnail the engine failed to draw (xr-host.js __xrSlideThumbs: 'slide thumb <i> <error>') */
        val THUMB_FAILED = Regex("^slide thumb \\d+ ")
        /**
         * #u: the page's font files come one at a time, this long apart: a blank Word document reads about 10-20 of them
         * (its open's profile: 15 requests), so they alone take about 60-120 s - over the 40 s, within LoadWatchdog's
         * 3 min
         */
        const val FONT_DRIP_MS = 6000L
        /** #u: the longest the slow open may take */
        const val SLOW_OPEN_LIMIT_MS = 240_000L

        /** the Android keyboard layer in the editor frame: 'installed' | 'present' | 'missing' */
        const val LAYER_JS = "var X=window.__xrAndroidInput;return X?(X.installed?'installed':'present'):'missing';"

        /** a long action of the engine (BlockInteraction, LoadDocumentFonts: what its font loader starts), and its end */
        const val BUSY_START_JS = "var a=window.__xrApi,A=window.Asc;if(!a||!A||!a.sync_StartAction)return 'no api';" +
            "a.sync_StartAction(A.c_oAscAsyncActionType.BlockInteraction,A.c_oAscAsyncAction.LoadDocumentFonts);" +
            "return a.isLongAction()?'busy':'not busy';"
        const val BUSY_END_JS = "var a=window.__xrApi,A=window.Asc;" +
            "a.sync_EndAction(A.c_oAscAsyncActionType.BlockInteraction,A.c_oAscAsyncAction.LoadDocumentFonts);" +
            "return a.isLongAction()?'busy':'free';"

        /**
         * #m3: the layer's replay timer (web-android/xr-android-input.js replayHeld, scheduled with the page's global
         * setTimeout) held back 5 s, so what is typed right after the engine frees comes before it runs.
         * Only that timer: every other one of the page keeps its time. [REPLAY_TIMER_BACK_JS] puts setTimeout back.
         */
        const val LATE_REPLAY_JS = "var w=window;if(!w.__xrSetTimeout){var st=w.setTimeout;w.__xrSetTimeout=st;" +
            "w.setTimeout=function(fn,ms){var a=[].slice.call(arguments);if(fn&&fn.name==='replayHeld')a[1]=5000;" +
            "return st.apply(w,a);};}return 'late';"
        const val REPLAY_TIMER_BACK_JS = "var w=window;if(w.__xrSetTimeout){w.setTimeout=w.__xrSetTimeout;delete w.__xrSetTimeout;}" +
            "return 'restored';"

        /**
         * #m2, one task: an Enter (keydown + keyup, as Chromium turns the keyboard's "\n" into) arrives in an engine long
         * action and is held; the action ends; the keyboard's next word 'end' comes at once as a composition
         * (compositionstart, the field's value + compositionupdate, compositionend) - through the editor input's own
         * handlers (sdkjs CTextInput2, wrapped by the layer), what its textarea listeners call.
         */
        const val BUSY_ORDER_JS = "var t=window.AscCommon&&AscCommon.g_inputContext,a=window.__xrApi,A=window.Asc;" +
            "if(!t||!a||!A||!a.sync_StartAction)return 'no input context';" +
            "function ev(type,x){var o={type:type,preventDefault:function(){},stopPropagation:function(){}," +
            "stopImmediatePropagation:function(){},target:t.HtmlArea,srcElement:t.HtmlArea,getModifierState:function(){return false;}};" +
            "for(var k in x)o[k]=x[k];return o;}" +
            "function key(type){return ev(type,{keyCode:13,which:13,charCode:0,key:'Enter',code:'Enter',altKey:false," +
            "ctrlKey:false,metaKey:false,shiftKey:false,repeat:false,isComposing:false});}" +
            "var T=A.c_oAscAsyncActionType.BlockInteraction,L=A.c_oAscAsyncAction.LoadDocumentFonts;" +
            "a.sync_StartAction(T,L);if(!a.isLongAction())return 'not busy';" +
            "t.onKeyDown(key('keydown'));t.onKeyUp(key('keyup'));" +
            "a.sync_EndAction(T,L);if(a.isLongAction())return 'still busy';" +
            "t.onInput(ev('compositionstart',{data:''}));" +
            "t.setAreaValue(t.getAreaValue()+'end');" +
            "t.onInput(ev('compositionupdate',{data:'end'}));t.onInput(ev('compositionend',{data:'end'}));" +
            "return 'done';"

        /** a window of the page itself (what a dialog of the editor is), opened over the document */
        const val OPEN_WINDOW_JS = "var C=window.Common,w=null;if(!C||!C.UI)return 'no Common.UI';" +
            "try{w=new C.UI.Window({title:'xr-back-test',width:260,height:140,modal:true,closable:true});w.show();}catch(e){w=null;}" +
            "if(!w&&C.UI.info){C.UI.info({msg:'xr-back-test'});}" +
            "return String(window.jQuery('.asc-window:visible').length);"

        const val VISIBLE_WINDOWS_JS = "return String(window.jQuery('.asc-window:visible').length);"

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

        /**
         * #r (F-015): the status bar's page label ("Page X of Y", web-apps #label-pages) and the X in it; the page count;
         * the page with most of its height in the view (xr-host.js wordVisiblePage's rule, CSS px); the drawn pages;
         * the caret's page; the vertical scroll position. Pages are 1-based.
         */
        const val PILL_JS = "var a=window.__xrApi;if(!a||!a.WordControl)return JSON.stringify({err:'no api'});" +
            "var l=document.querySelector('#statusbar #label-pages')||document.getElementById('label-pages');" +
            "var t=l?String(l.textContent||'').trim():'',m=/(\\d+)\\D+(\\d+)/.exec(t),r={label:t,labelPage:m?+m[1]:-1};" +
            "try{r.pages=a.getCountPages()|0;}catch(e){r.pages=-1;}" +
            "try{var wc=a.WordControl,dd=wc.m_oDrawingDocument,el=wc.m_oEditor.HtmlElement,pg=dd.m_arrPages," +
            "f=dd.m_lDrawingFirst,e=dd.m_lDrawingEnd,h=el.clientHeight||el.getBoundingClientRect().height,best=f,most=-1e9;" +
            "for(var i=f;i<=Math.max(f,e)&&i<pg.length;i++){var p=pg[i]&&pg[i].drawingPage;if(!p)continue;" +
            "var s=Math.min(p.bottom,h)-Math.max(p.top,0);if(s>most){most=s;best=i;}}" +
            "r.page=best+1;r.first=f+1;r.last=e+1;r.caret=dd.m_lCurrentPage+1;r.y=Math.round(wc.m_dScrollY);}" +
            "catch(x){r.err=String(x);}return JSON.stringify(r);"

        /** #r: every page report the label gets from now on (asc_onCurrentPage, 0-based), into window.__xrPageLog */
        const val PAGE_LOG_JS = "var a=window.__xrApi;if(!a)return 'no api';window.__xrPageLog=[];" +
            "a.asc_registerCallback('asc_onCurrentPage',function(i){window.__xrPageLog.push(i);});return 'ok';"

        /** #r: a full recalculation of the Word document (sdkjs's own, as after a late font or while paginating) */
        const val RECALC_JS = "var a=window.__xrApi,ld=a&&a.WordControl&&a.WordControl.m_oLogicDocument;" +
            "if(!ld||!ld.RecalculateFromStart)return 'no document';ld.RecalculateFromStart(false);return 'ok';"

        /** the iOS repo's test documents (tests/, synced byte for byte) */
        val FIXTURES = listOf(
            "ar_letter.docx", "reading_6p.docx",
            "ar_letter.pdf", "reading_6p.pdf", "report_en.pdf", "ar_form_embedded.pdf", "ar_booking_form.pdf",
        )
    }
}
