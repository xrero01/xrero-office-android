package com.xrero.office.engine

import android.app.UiAutomation
import android.content.Intent
import android.os.SystemClock
import android.util.Log
import androidx.lifecycle.Lifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import com.xrero.office.bridge.WebViewSupport
import com.xrero.office.editor.EditorActivity
import com.xrero.office.editor.OfficeKind
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.FixMethodOrder
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.MethodSorters
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/**
 * Lifecycle findings of the stress run 47579804359 (F-002 / F-011), on the CI emulator, through the real editor and the
 * test keyboard (ScriptIme):
 *  (a) Home: the save starts when the screen stops being the one in front (top-resumed lost / ON_PAUSE), not ~0.7 s
 *      later at ON_STOP ("kill 1 s after Home": 39 of 39 words lost);
 *  (b) Overview (Recents) opens: the editor stays resumed, only top-resumed is lost - the save starts there (a Recents
 *      swipe ends the process ~16 ms after onDestroy: 0 of 38 words saved);
 *  (c) the activity is re-created while its save runs (Don't keep activities, a language switch): the page stays
 *      until the file is written and the new editor opens that file (38 of 38 words lost);
 *  (d) the activity finishes while its save runs (the swipe's finishing path): the file is written;
 *  (e) a word still being composed is in the background save, and typing goes on after the return with no doubling;
 *  (f) F-011: words typed through the keyboard connection while the screen rotates / folds every 1.5 s: none lost;
 *  (g) F-011: the same with key events (`input text`, the stress run's way of typing) and the test keyboard: none lost;
 *  (h) F-011 measurement (no assertion): the same key events through Gboard, as in the stress run.
 * The kill itself (the process ended 1 s after Home) is LifecycleKillTest, in two instrumentation runs.
 */
@RunWith(AndroidJUnit4::class)
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class LifecycleTest {

    private val support by lazy { WebViewSupport.check(Kit.app) }

    @Before
    fun webViewCanRunTheEditor() {
        Results.name = "lifecycle"
        Results.put("webview", support.describe())
        assumeTrue("editor needs ${WebViewSupport.MIN_MAJOR}+: ${support.describe()}", support.usable)
    }

    @After
    fun screenBackToNormal() {
        // whatever a test changed: portrait, the real display size, the test keyboard
        runCatching { Kit.inst.uiAutomation.setRotation(UiAutomation.ROTATION_FREEZE_0) }
        runCatching { Kit.shell("wm size reset") }
        runCatching { Kit.inst.uiAutomation.setRotation(UiAutomation.ROTATION_UNFREEZE) }
    }

    // ------------------------------------------------------------------------------------------ (a) Home -> pause

    @Test
    fun a_homeStartsTheSaveBeforeOnStop() {
        val f = Kit.blank(OfficeKind.WORD, "en", "xr-life-home")
        Ime.select()
        Kit.open(f, "en").use { d ->
            d.waitReady()
            Life.focusEditor(d)
            Life.commit(d, "life-home", "Saved at pause")
            Life.waitFirstParagraph(d, "Saved at pause")
            val from = d.log().size
            val t0 = SystemClock.elapsedRealtime()
            Kit.shell("input keyevent KEYCODE_HOME")
            d.waitLog(Regex("^saved to the document:"), from, 60_000)
            val ms = SystemClock.elapsedRealtime() - t0
            val lines = d.log().drop(from)
            Results.put("home.lines", JSONArray(lines.filter { it.contains("save") }))
            Results.put("home.msUntilWritten", ms)
            d.keepFile("xr-life-home.docx")
            val first = lines.firstOrNull { it.startsWith("background save (") }
            assertTrue(
                "after Home the first background save must start when the screen lost the front (top-resumed / pause), " +
                    "not at ON_STOP; save lines: ${lines.filter { it.contains("save") }}",
                first != null && (first.contains("(top resumed lost)") || first.contains("(pause)")),
            )
            val request = lines.indexOfFirst { it == "native save request: ok" }
            assertTrue("the save request after Home: $lines", request > lines.indexOf(first))
            assertEquals("the file after Home", "Saved at pause", Life.docxText(f))
            Life.back(d)
        }
    }

    // ------------------------------------------------------------------------------------- (b) Overview (Recents)

    @Test
    fun b_overviewStartsTheSaveWhileStillResumed() {
        val f = Kit.blank(OfficeKind.WORD, "en", "xr-life-overview")
        Ime.select()
        Kit.open(f, "en").use { d ->
            d.waitReady()
            Life.focusEditor(d)
            Life.commit(d, "life-overview", "Saved in Overview")
            Life.waitFirstParagraph(d, "Saved in Overview")
            val from = d.log().size
            Kit.shell("input keyevent KEYCODE_APP_SWITCH")
            // the stress run: in Overview the editor stays RESUMED until the card is swiped away - then the process
            // ends ~0.7 s after onPause. The file must be written before any swipe.
            val line = try {
                d.waitLog(Regex("^saved to the document:"), from, 30_000)
            } catch (e: AssertionError) {
                null
            }
            val state = d.main { it.lifecycle.currentState.name }
            val lines = d.log().drop(from)
            Kit.screenshot("life-overview")
            Results.put("overview.lines", JSONArray(lines.filter { it.contains("save") }))
            Results.put("overview.stateWhenSaved", state)
            d.keepFile("xr-life-overview.docx")
            Life.back(d)
            assertTrue("Overview open 30 s: no save (the editor stays resumed there); lines: $lines", line != null)
            assertEquals("the file while Overview is open", "Saved in Overview", Life.docxText(f))
        }
    }

    // ------------------------------------------------------------------- (c) re-created while the save runs (DKA)

    @Test
    fun c_recreatedDuringTheSaveOpensTheSavedText() {
        val f = Kit.blank(OfficeKind.WORD, "en", "xr-life-recreate")
        Ime.select()
        val d = Kit.open(f, "en")
        var next: Doc? = null
        try {
            d.waitReady()
            Life.focusEditor(d)
            Life.commit(d, "life-recreate", "Kept through recreate")
            Life.waitFirstParagraph(d, "Kept through recreate")
            val old = d.activity
            // Android destroys the activity and makes a new one (Don't keep activities after Home, a language switch):
            // its ON_STOP save is in flight when onDestroy runs
            d.main { it.recreate() }
            var fresh: EditorActivity? = null
            Kit.waitFor("the re-created editor", 60_000, 200) {
                fresh = Life.resumedEditor(except = old)
                fresh != null
            }
            val n = Doc(fresh!!, f)
            next = n
            n.waitReady()
            val oldLog = d.main { old.engine?.logSnapshot() ?: emptyList() }
            Results.put("recreate.oldEditor", JSONArray(oldLog.filter { it.contains("save") || it.contains("closing") }))
            Results.put("recreate.newEditor", JSONArray(n.log().filter { it.contains("sav") || it.contains("open") }))
            val paras = Life.paras(n.jsJson(Doc.WORD_PROBE))
            Results.put("recreate.paragraphs", JSONArray(paras))
            Kit.screenshot("life-recreate")
            File(Kit.out, "xr-log-xr-life-recreate-old.txt").writeText(oldLog.joinToString("\n") + "\n")
            n.keepFile("xr-life-recreate.docx")
            assertEquals("the re-created editor shows the text typed before (old editor: ${oldLog.takeLast(12)})",
                "Kept through recreate", paras.firstOrNull())
            assertEquals("the file", "Kept through recreate", Life.docxText(f))
        } finally {
            next?.close()
            d.close()
        }
    }

    // ----------------------------------------------------------------- (d) finishing while the save runs (swipe)

    @Test
    fun d_finishingDuringTheSaveWritesTheFile() {
        val f = Kit.blank(OfficeKind.WORD, "en", "xr-life-finish")
        Ime.select()
        val d = Kit.open(f, "en")
        d.waitReady()
        Life.focusEditor(d)
        Life.commit(d, "life-finish", "Written while finishing")
        Life.waitFirstParagraph(d, "Written while finishing")
        val engine = d.engine()
        // the system finishes the activity (the Recents swipe removes the task: onPause with isFinishing, onStop,
        // onDestroy) - not the chrome's Back, which saves first
        d.main { it.finish() }
        Kit.waitFor("editor destroyed", 30_000, 100) { d.main { it.isDestroyed } }
        var text = ""
        val written = try {
            Kit.waitFor("the file holds the text", 40_000, 250) {
                text = runCatching { Life.docxText(f) }.getOrDefault("")
                text == "Written while finishing"
            }
            true
        } catch (e: AssertionError) {
            false
        }
        val log = d.main { engine.logSnapshot() }
        File(Kit.out, "xr-log-xr-life-finish.txt").writeText(log.joinToString("\n") + "\n")
        Results.put("finish.lines", JSONArray(log.filter { it.contains("save") || it.contains("closing") }))
        d.keepFile("xr-life-finish.docx")
        assertTrue("finishing while the save ran: the file holds '$text'; editor log: ${log.takeLast(12)}", written)
    }

    // ------------------------------------------------------------ (e) a word still being composed + the return

    @Test
    fun e_composingWordIsSavedAndTypingGoesOnWithoutDoubling() {
        val f = Kit.blank(OfficeKind.WORD, "en", "xr-life-compose")
        Ime.select()
        Kit.open(f, "en").use { d ->
            d.waitReady()
            Life.focusEditor(d)
            // the keyboard holds "Draft" as its composition (Gboard's underlined word), nothing committed yet
            val rep = Life.ime(
                "life-compose-1",
                JSONArray().put(JSONArray().put("setComposingText").put("Dra").put(1))
                    .put(JSONArray().put("setComposingText").put("Draft").put(1)),
            )
            assertTrue("keyboard: $rep".take(600), rep.optBoolean("ok"))
            Life.waitFirstParagraph(d, "Draft")
            val from = d.log().size
            Kit.shell("input keyevent KEYCODE_HOME")
            d.waitLog(Regex("^saved to the document:"), from, 60_000)
            val saved = Life.docxText(f)
            Results.put("compose.fileAfterHome", saved)
            d.keepFile("xr-life-compose-home.docx")
            // back to the editor (the same activity, brought to the front), then the keyboard types on
            Life.bringBack(d)
            Life.focusEditor(d)
            val rep2 = Life.ime(
                "life-compose-2",
                JSONArray().put(JSONArray().put("commitText").put(" more").put(1)),
            )
            assertTrue("keyboard after the return: $rep2".take(600), rep2.optBoolean("ok"))
            var paras = emptyList<String>()
            runCatching {
                Kit.waitFor("typing goes on", 20_000, 300) {
                    paras = Life.paras(d.jsJson(Doc.WORD_PROBE))
                    paras.firstOrNull() == "Draft more"
                }
            }
            Results.put("compose.paragraphsAfterReturn", JSONArray(paras))
            Kit.screenshot("life-compose-return")
            d.save()
            d.keepFile("xr-life-compose.docx")
            assertEquals("the composing word is in the background save", "Draft", saved)
            assertEquals("typing after the return: no lost, no doubled word", "Draft more", paras.firstOrNull())
            assertEquals("the file after the return", "Draft more", Life.docxText(f))
        }
    }

    // ------------------------------------------------------------- (f) F-011 through the keyboard connection

    @Test
    fun f_typingThroughRotationAndFoldKeyboardConnection() {
        val f = Kit.blank(OfficeKind.WORD, "en", "xr-life-rotate-ic")
        Ime.select()
        Kit.open(f, "en").use { d ->
            d.waitReady()
            Life.focusEditor(d)
            val words = (0 until WORDS).map { "R$it" }      // capitalised: autocorrect leaves them as typed
            val steps = JSONArray()
            for (w in words) {
                steps.put(JSONArray().put("commitText").put("$w ").put(1))
                steps.put(JSONArray().put("wait").put(260))
            }
            val storm = Life.ConfigStorm("rotate-ic")
            val rep = try {
                storm.start()
                Life.ime("life-rotate-ic", steps, timeoutMs = 240_000)
            } finally {
                storm.stop()
            }
            Thread.sleep(3000)                                       // the last calls settle
            Life.focusEditorQuietly(d)
            val got = Life.words(d)
            // a word the editor's connection accepted (commitText true) must be in the document
            val accepted = Life.acceptedCommits(rep).map { it.trim() }
            val notDelivered = words - accepted.toSet()
            val lost = accepted.filter { it !in got }
            val doubled = got.groupingBy { it }.eachCount().filter { it.value > 1 }.keys
            val extra = got.filter { it !in words }
            Results.put("rotateIc", JSONObject().put("configChanges", storm.changes.get()).put("typed", words.size)
                .put("accepted", accepted.size).put("notDelivered", JSONArray(notDelivered)).put("lost", JSONArray(lost))
                .put("doubled", JSONArray(doubled.toList())).put("extra", JSONArray(extra)).put("storm", JSONArray(storm.log)))
            Kit.screenshot("life-rotate-ic")
            d.save()
            d.keepFile("xr-life-rotate-ic.docx")
            assertTrue("config changes while typing: ${storm.changes.get()}", storm.changes.get() >= 6)
            assertTrue("words accepted by the editor's input but lost: $lost (of ${accepted.size})", lost.isEmpty())
            assertTrue("doubled words: $doubled; extra tokens: $extra", doubled.isEmpty() && extra.isEmpty())
        }
    }

    // ------------------------------------------------------------------------ (g) F-011 through key events

    @Test
    fun g_typingThroughRotationAndFoldKeyEvents() = keyEventsThroughStorm("xr-life-rotate-keys", assert = true)

    /**
     * (h) The stress run's own way: `input text` with GBOARD as the keyboard. Measured only (no assertion): Gboard
     * re-initialises on every configuration change ("clearInputMethodServiceData for configurationChange", "Skip
     * consuming an event as keyboard status is 0") and handles hardware keys itself - set against (g), the same app and
     * the same key events with a keyboard that passes them on. Runs 47627738765 / 47629890678 (before / after the
     * lifecycle fix): the editor left itself through its own close path (chrome close: no background save, "leaving")
     * within ~3 s of Gboard's first key events and the words reached the launcher - recorded (editorClosed), not
     * failed: the cause lies between Gboard and the injected events, not in the save path.
     */
    @Test
    fun h_gboardKeyEventsThroughRotationMeasured() {
        val gboard = "com.google.android.inputmethod.latin/com.android.inputmethod.latin.LatinIME"
        assumeTrue("Gboard is not installed on this image", Kit.shell("ime list -a -s").lines().any { it.trim() == gboard })
        try {
            Kit.shell("ime enable $gboard")
            Kit.shell("ime set $gboard")
            try {
                keyEventsThroughStorm("xr-life-rotate-gboard", assert = false)
            } catch (e: Throwable) {
                // a measurement: what went wrong is its result (the first runs: the editor closed under Gboard's keys)
                Results.put("rotate_gboard.error", e.toString().take(600))
                Results.put("rotate_gboard.front", Life.front())
                Log.i(Kit.TAG, "Gboard measurement: $e")
            }
        } finally {
            Ime.select()
        }
    }

    private fun keyEventsThroughStorm(name: String, assert: Boolean) {
        val f = Kit.blank(OfficeKind.WORD, "en", name)
        if (assert) Ime.select()
        Kit.open(f, "en").use { d ->
            d.waitReady()
            if (assert) Life.focusEditor(d) else Life.focusEditorQuietly(d)
            val words = (0 until WORDS).map { "K$it" }
            val storm = Life.ConfigStorm(name)
            val t0 = SystemClock.elapsedRealtime()
            try {
                storm.start()
                for (w in words) {
                    Kit.shell("input text $w%s")
                    Thread.sleep(120)
                }
            } finally {
                storm.stop()
            }
            val ms = SystemClock.elapsedRealtime() - t0
            Thread.sleep(3000)
            val key = name.removePrefix("xr-life-").replace('-', '_')
            // the editor must still be the screen the keys went to (h, Gboard: the first run saw it closed under the
            // key events and the words reach the launcher) - recorded as the measurement, a failure only for (g)
            val open = d.main { !it.isFinishing && !it.isDestroyed && it.engine?.web != null }
            if (!open) {
                val r = JSONObject().put("configChanges", storm.changes.get()).put("typed", words.size).put("ms", ms)
                    .put("editorClosed", true).put("editorLog", JSONArray(d.log().takeLast(30)))
                    .put("storm", JSONArray(storm.log)).put("front", Life.front())
                    .put("ime", Kit.shell("settings get secure default_input_method").trim())
                Results.put(key, r)
                Kit.screenshot(name)
                Log.i(Kit.TAG, "$name: the editor closed while the key events were typed: $r")
                if (assert) throw AssertionError("the editor closed while the key events were typed: $r")
                return@use
            }
            Life.focusEditorQuietly(d)
            val got = Life.words(d)
            val lost = words.filter { it !in got }
            val doubled = got.groupingBy { it }.eachCount().filter { it.value > 1 }.keys
            val extra = got.filter { it !in words }
            Results.put(key, JSONObject().put("configChanges", storm.changes.get()).put("typed", words.size)
                .put("ms", ms).put("lost", JSONArray(lost)).put("doubled", JSONArray(doubled.toList()))
                .put("extra", JSONArray(extra)).put("got", JSONArray(got)).put("storm", JSONArray(storm.log))
                .put("ime", Kit.shell("settings get secure default_input_method").trim()))
            Kit.screenshot(name)
            d.save()
            d.keepFile("$name.docx")
            Log.i(Kit.TAG, "$name: ${storm.changes.get()} config changes, lost ${lost.size} of ${words.size}: $lost; extra $extra")
            if (assert) {
                assertTrue("config changes while typing: ${storm.changes.get()}", storm.changes.get() >= 6)
                assertTrue("key events lost while rotating / folding: $lost (of ${words.size}); extra: $extra",
                    lost.isEmpty() && extra.isEmpty() && doubled.isEmpty())
            }
        }
    }

    companion object {
        /** words typed while the screen rotates / folds (the stress run typed 48) */
        const val WORDS = 48
    }
}

/** The lifecycle tests' helpers (the spike test's own are private to it). */
object Life {
    /** taps the page and waits until the editor's input has the focus and the test keyboard is connected */
    fun focusEditor(d: Doc) {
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
                Log.i(Kit.TAG, "focus attempt $attempt: ${Ime.ping()}")
            }
        }
        assertTrue("the editor's input never got the keyboard: ${Ime.ping()} / ${d.jsJson(Doc.WORD_PROBE)}", ok)
    }

    /** the system's resumed activity lines (dumpsys), for the record */
    fun front(): String = Kit.shell("dumpsys activity activities").lines()
        .filter { it.contains("ResumedActivity") }.joinToString(" | ") { it.trim() }.take(500)

    /** a tap that gives the editor's input the focus, with any keyboard (no test keyboard ping) */
    fun focusEditorQuietly(d: Doc) {
        for (attempt in 1..3) {
            if (d.jsJson(Doc.WORD_PROBE).optBoolean("focus")) return
            d.tap(0.5f, 0.35f)
            Thread.sleep(1500)
        }
    }

    /** the test keyboard replays [steps]; its report is kept as ime-<tag>.json */
    fun ime(tag: String, steps: JSONArray, delayMs: Int = 60, timeoutMs: Long = 180_000): JSONObject {
        val rep = Ime.run(steps, delayMs, timeoutMs)
        File(Kit.out, "ime-$tag.json").writeText(rep.toString(1))
        return rep
    }

    /** [text] committed word by word the way Gboard does (a composing word, then commitText + the space) */
    fun commit(d: Doc, tag: String, text: String) {
        val steps = JSONArray()
        val parts = text.split(' ')
        parts.forEachIndexed { i, w ->
            for (n in 1..w.length) steps.put(JSONArray().put("setComposingText").put(w.substring(0, n)).put(1))
            steps.put(JSONArray().put("commitText").put(w).put(1))
            if (i < parts.size - 1) steps.put(JSONArray().put("commitText").put(" ").put(1))
        }
        val rep = ime(tag, steps)
        assertTrue("keyboard replay failed: $rep".take(600), rep.optBoolean("ok"))
    }

    fun waitFirstParagraph(d: Doc, text: String, timeoutMs: Long = 20_000) {
        var last: List<String> = emptyList()
        try {
            Kit.waitFor("first paragraph '$text'", timeoutMs, 300) {
                last = paras(d.jsJson(Doc.WORD_PROBE))
                last.firstOrNull() == text
            }
        } catch (e: AssertionError) {
            throw AssertionError("${e.message}; the document holds $last; keyboard ${Ime.ping()}")
        }
    }

    fun paras(probe: JSONObject): List<String> {
        val a = probe.optJSONArray("paras") ?: return emptyList()
        return (0 until a.length()).map { a.optString(it).trimEnd('\r', '\n') }
    }

    /** every word in the document, in order */
    fun words(d: Doc): List<String> =
        paras(d.jsJson(Doc.WORD_PROBE)).flatMap { it.split(Regex("\\s+")) }.filter { it.isNotEmpty() }

    /** the texts of the report's commitText calls that returned true */
    fun acceptedCommits(rep: JSONObject): List<String> {
        val calls = rep.optJSONArray("calls") ?: return emptyList()
        val out = ArrayList<String>()
        for (i in 0 until calls.length()) {
            val c = calls.optJSONArray(i) ?: continue
            if (c.optString(0) == "commitText" && c.opt(c.length() - 2) == true) out += c.optString(1)
        }
        return out
    }

    /** the text of word/document.xml's paragraphs (non-empty ones, joined by '|') */
    fun docxText(f: File): String {
        val z = java.util.zip.ZipFile(f)
        val xml = z.use { it.getInputStream(it.getEntry("word/document.xml")).readBytes().toString(Charsets.UTF_8) }
        return Regex("<w:p[ >].*?</w:p>", RegexOption.DOT_MATCHES_ALL).findAll(xml).map { p ->
            Regex("<w:t(?: [^>]*)?>([^<]*)</w:t>").findAll(p.value).joinToString("") { it.groupValues[1] }
        }.filter { it.isNotEmpty() }.joinToString("|")
    }

    /** a RESUMED editor activity other than [except] (main thread lookup) */
    fun resumedEditor(except: EditorActivity?): EditorActivity? {
        var found: EditorActivity? = null
        Kit.inst.runOnMainSync {
            found = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
                .filterIsInstance<EditorActivity>().firstOrNull { it !== except }
        }
        return found
    }

    /** the editor's own task back in front (the app process may start its own activity: it runs the instrumentation) */
    fun bringBack(d: Doc) {
        val i = Intent(Kit.app, EditorActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
        Kit.app.startActivity(i)
        Kit.waitFor("the editor resumed again", 30_000, 200) {
            d.main { it.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) && it.hasWindowFocus() }
        }
        Thread.sleep(500)
    }

    /** from Overview / Home back to the editor (so the test's close() finishes a visible editor) */
    fun back(d: Doc) {
        runCatching { bringBack(d) }
    }

    /**
     * The screen rotates and folds while a test types: every 1.5 s portrait -> landscape -> portrait -> a wide
     * "unfolded" window (wm size) -> the real size, as the stress run did. The manifest's configChanges keep the page.
     */
    class ConfigStorm(private val tag: String) {
        val changes = AtomicInteger(0)
        val log = ArrayList<String>()
        private val stop = AtomicBoolean(false)
        private var worker: Thread? = null

        fun start() {
            val t0 = SystemClock.elapsedRealtime()
            worker = thread(name = "config-storm-$tag") {
                var i = 0
                while (!stop.get()) {
                    Thread.sleep(1500)
                    if (stop.get()) break
                    val what = when (i % 4) {
                        0 -> { Kit.inst.uiAutomation.setRotation(UiAutomation.ROTATION_FREEZE_90); "landscape" }
                        1 -> { Kit.inst.uiAutomation.setRotation(UiAutomation.ROTATION_FREEZE_0); "portrait" }
                        2 -> { Kit.shell("wm size 1800x2200"); "unfolded 1800x2200" }
                        else -> { Kit.shell("wm size reset"); "folded (real size)" }
                    }
                    synchronized(log) { log += "${SystemClock.elapsedRealtime() - t0} ms: $what" }
                    changes.incrementAndGet()
                    i++
                }
            }
        }

        fun stop() {
            stop.set(true)
            worker?.join(10_000)
            runCatching { Kit.inst.uiAutomation.setRotation(UiAutomation.ROTATION_FREEZE_0) }
            runCatching { Kit.shell("wm size reset") }
            Thread.sleep(1500)
        }
    }
}
