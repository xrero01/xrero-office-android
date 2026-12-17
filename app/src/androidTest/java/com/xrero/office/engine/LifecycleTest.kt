package com.xrero.office.engine

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.UiAutomation
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.os.SystemClock
import android.util.Log
import android.view.InputDevice
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.ViewTreeObserver
import android.view.accessibility.AccessibilityNodeInfo
import android.view.inputmethod.InputMethodManager
import androidx.lifecycle.Lifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import com.xrero.office.bridge.WebViewSupport
import com.xrero.office.editor.EditorActivity
import com.xrero.office.editor.EditorEngine
import com.xrero.office.editor.OfficeKind
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.FixMethodOrder
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestName
import org.junit.runner.RunWith
import org.junit.runners.MethodSorters
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/**
 * Lifecycle findings F-002 / F-011 (stress run 47579804359 and the recheck of fix/lifecycle 0e74781), on the CI
 * emulator, through the real editor and the test keyboard (ScriptIme):
 *  (a) Home: a snapshot of the unsaved edits (the editor's own bytes, no conversion) is on disk while the screen is
 *      still started - before ON_STOP -, and the full save runs at ON_STOP only (a full save blocks the editor's input
 *      while it runs); after it the file holds the text and the snapshot is gone. a2: the same in Arabic; a4 (F-002
 *      part 2b): the page serializes the document once for that snapshot, and not for the first time;
 *  (b) Overview (Recents) opens: the editor stays resumed and can be seen and returned to - a snapshot is written,
 *      and NO save of the page starts there;
 *  (c) the activity is re-created while its save runs (Don't keep activities, a language switch): the page stays
 *      until the file is written and the new editor opens that file. c2: the same in Arabic;
 *  (d) the activity finishes while its save runs (the swipe's finishing path): the file is written;
 *  (e) a word still being composed is saved after Home, and typing goes on after the return with no doubling;
 *      e2: an Arabic word being composed when Overview opens is in the snapshot, and typing goes on with no doubling;
 *  (f) F-011: words typed through the keyboard connection while the screen rotates / folds every 1.5 s: none lost;
 *  (g) F-011: the same with key events (`input text`, the stress run's way of typing) and the test keyboard: none lost;
 *  (h) F-011 with GBOARD (the stress run's keyboard), no tap on the page first: a gating assertion in its own
 *      instrumentation call (scripts/engine/run-engine-tests.sh, "lifecycle-gboard": its storm can leave the Taskbar
 *      over the app for later taps). It records what would close the editor and Android's own stale-key drops;
 *  (h0, h0ar, h1, h2) F-011, the cause of (h): a hardware keyboard's keys with nobody tapping the page first reach
 *      the document and never the top bar - the editor opened in touch mode (h0; h0ar with the Arabic, mirrored
 *      chrome), the window left touch mode (h1), the focus released from the WebView in keyboard mode (h2). Before the fix
 *      the editor's WebView never took the window's focus by itself: the first typing key gave it to the first
 *      focusable of the window, the bar's Back button, whose SPACE key-up closed the editor (run 47762374837);
 *  (h5, h6) F-011, the 'KK22' of (h): a keyboard that answers a key after Android's 2.5 s wait (the key then goes to
 *      the app as well) - each key typed once, whether the keyboard then types it itself (h5) or leaves it (h6);
 *  (i) back from Overview within ~300 ms, 48 words typed and one keyboard Paste at once: none lost (a save running
 *      there would drop them - sdkjs ignores input during a long action). i2: the same in Arabic;
 *  (j) leaving again while a save of the first leave still runs: the edit made in between reaches the file;
 *  (k) Back while a long save runs (longer than the chrome's 10 s wait): the latest edit reaches the file.
 * (f) and (g) run LAST in this class (x_ / y_, NAME_ASCENDING): after their rotate / fold storm (`wm size`) the
 * launcher's Taskbar window could stay over the app and every tap the test injected was dropped ("Dropping injected
 * event from ... Taskbar": i2, i, j, k in engine runs 47715397950 and 47731794661) - no test that taps runs after
 * them now; (h) has its own instrumentation run. That was NOT why (i)'s keyboard-Paste control failed: the Paste came
 * before the system had told the app of the clip the test had just set, and the WebView's paste event then carried an
 * EMPTY text (proof runs 47757387994 / 47760129631) - Life.clip now waits for that clip-changed callback.
 * The process death itself (SIGKILL 1 s after Home, Recents swipes) is LifecycleKillTest, in two instrumentation runs.
 */
@RunWith(AndroidJUnit4::class)
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class LifecycleTest {

    private val support by lazy { WebViewSupport.check(Kit.app) }

    @get:Rule
    val testName = TestName()

    @Before
    fun webViewCanRunTheEditor() {
        // (h) runs in an instrumentation run of its own: its own results file (it overwrote the gating run's results)
        Results.name = if (testName.methodName.startsWith("h_")) "lifecycle-gboard" else "lifecycle"
        Results.put("webview", support.describe())
        assumeTrue("editor needs ${WebViewSupport.MIN_MAJOR}+: ${support.describe()}", support.usable)
    }

    @After
    fun screenBackToNormal() {
        // whatever a test changed: portrait, the real display size, the debug write delay
        EditorEngine.debugWriteDelayMs = 0
        runCatching { Kit.inst.uiAutomation.setRotation(UiAutomation.ROTATION_FREEZE_0) }
        runCatching { Kit.shell("wm size reset") }
        runCatching { Kit.inst.uiAutomation.setRotation(UiAutomation.ROTATION_UNFREEZE) }
    }

    // ------------------------------------------------------------------------- (a) Home -> snapshot, then ON_STOP

    @Test
    fun a_homeSnapshotBeforeOnStopThenTheStopSave() = homeSnapshot("a", "en", "xr-life-home", "Saved at pause")

    @Test
    fun a2_homeSnapshotBeforeOnStopArabic() = homeSnapshot("a2", "ar", "xr-life-home-ar", "حفظ عند الخروج")

    /**
     * B1 (fix/warm-page): (a) for a document opened in the PRE-WARMED page (EditorWarmup) - the normal open from Home.
     * The warm page's bridge host (EditorWarmup.WarmHost) is the page's only host for its whole life, and it did not
     * pass 'snapshot' on: "bridge: command 2 failed: snapshots are not kept here", no snapshot on disk, and a process
     * killed 1 s after Home lost every typed word (stress run 47776422829, API 36, 3-background-kill-1s: 0 of 40).
     */
    @Test
    fun a3_homeSnapshotInAPreWarmedEditor() = homeSnapshot("a3", "en", "xr-life-home-warm", "Kept from the warm page", warm = true)

    /**
     * F-002 part 2b (engine run 49342150864: text lost at a SIGKILL 1.0 s after Home; timeline run 50022748181, 5 x
     * Home after typing): the unsaved edits reached the disk only 0.75 - 1.9 s after Home because the page serialized
     * the whole document TWICE after it - the snapshot of top-resumed lost and the same snapshot again at ON_PAUSE
     * 30-140 ms later (113 - 1490 ms) - and the first of them was the page's FIRST serialization of the document
     * (sdkjs's writer run for the first time: 350 - 660 ms, against 63 - 196 ms for the next ones). Leaving with Home,
     * the page serializes the document once for the snapshot, and that serialization is not its first (the page did
     * it before 'ready', when the editor took no input yet).
     */
    @Test
    fun a4_homeOneWarmSerializationForTheSnapshot() {
        val text = "Kept by one warm snapshot"
        val f = Kit.blank(OfficeKind.WORD, "en", "xr-life-home-once")
        Ime.select()
        Kit.open(f, "en").use { d ->
            d.waitReady()
            val atReady = d.log()
            val warmed = atReady.firstOrNull { it.startsWith("snapshot: serializer warmed") }
            Results.put("once.warmedBeforeReady", warmed ?: JSONObject.NULL)
            Life.focusEditor(d)
            Life.commit(d, "life-home-once", text)
            Life.waitFirstParagraph(d, text)
            val from = d.log().size
            Kit.shell("input keyevent KEYCODE_HOME")
            val saved = runCatching { d.waitLog(Regex("^saved to the document:"), from, 60_000) }.isSuccess
            Thread.sleep(1_500)                  // a late second snapshot answer would be in the log by now
            val lines = d.log().drop(from)
            val tagged = lines.filter { it.contains("sav") || it.contains("snapshot") || it.contains("serializ") }
            Results.put("once.lines", JSONArray(tagged))
            d.keepFile("xr-life-home-once.docx")
            Life.back(d)
            val asked = lines.count { Regex("^snapshot \\((top resumed lost|pause)\\): ").containsMatchIn(it) }
            val leaveSerial = lines.firstNotNullOfOrNull { Regex("^snapshot \\([^)]*\\): sent \\d+ \\(serialization (\\d+), (\\d+) ms\\)").find(it) }
            val n = leaveSerial?.groupValues?.get(1)?.toInt() ?: -1
            Results.put("once.snapshotsAsked", asked)
            Results.put("once.leaveSerialization", n)
            Results.put("once.leaveSerializationMs", leaveSerial?.groupValues?.get(2)?.toInt() ?: -1)
            assertTrue(
                "leave-time serialization: leaving with Home the page serializes the document ONCE for the snapshot " +
                    "(asked $asked times) and that is not its first serialization (it was serialization $n; -1 = the " +
                    "page did not say; warmed before ready: $warmed); lines: $tagged",
                asked == 1 && n >= 2,
            )
            assertTrue("the ON_STOP save wrote the file: $tagged", saved)
            assertEquals("the file after Home", text, Life.docxText(f))
        }
    }

    private val RAW_SERIALIZE = "var t=performance.now();window.__xrApi.asc_nativeGetFile3();return Math.round(performance.now()-t);"

    /** DIAG (branch diag/f-002-r8-cost, never merged): serialization cost per round of typing, foreground vs leave */
    @Test
    fun z9_diagSerializationCost() {
        val f = Kit.blank(OfficeKind.WORD, "en", "xr-life-diag-cost")
        Ime.select()
        val rows = JSONArray()
        Kit.open(f, "en").use { d ->
            d.waitReady()
            rows.put("ready: " + d.log().filter { it.contains("serializ") })
            Life.focusEditor(d)
            for (r in 1..8) {
                val leave = r % 2 == 0
                val w = "Round$r"
                Life.commit(d, "diag-cost-$r", " $w typed words")
                Kit.waitFor("round $r in the document", 20_000, 300) {
                    Life.paras(d.jsJson(Doc.WORD_PROBE)).firstOrNull()?.endsWith("$w typed words") == true
                }
                Thread.sleep(1_500)
                if (!leave) {
                    val t = SystemClock.uptimeMillis()
                    val ans = d.js("return window.__xrSnapshot();")
                    rows.put("r$r FOREGROUND: $ans (call ${SystemClock.uptimeMillis() - t} ms); same content again " + d.js(RAW_SERIALIZE) + " ms")
                } else {
                    val from = d.log().size
                    val t = SystemClock.uptimeMillis()
                    Kit.shell("input keyevent KEYCODE_HOME")
                    runCatching { d.waitLog(Regex("^snapshot \\("), from, 20_000) }
                    val at = SystemClock.uptimeMillis() - t
                    runCatching { d.waitLog(Regex("^snapshot kept"), from, 10_000) }
                    val kept = SystemClock.uptimeMillis() - t
                    Thread.sleep(2_000)
                    rows.put("r$r LEAVE: answer ~$at ms after Home, kept ~$kept ms; " +
                        d.log().drop(from).filter { it.contains("snapshot") || it.contains("sav") })
                    Life.back(d)
                    Life.focusEditorQuietly(d)
                    // the same content serialized in the foreground right after coming back
                    rows.put("r$r BACK-FOREGROUND same content: " + d.js(RAW_SERIALIZE) + " ms, again " + d.js(RAW_SERIALIZE) + " ms")
                }
            }
        }
        for (i in 0 until rows.length()) Log.i("XrEngineTest", "DIAGCOST " + rows.optString(i))
        Results.put("diagCost", rows)
    }

    private fun homeSnapshot(key: String, lang: String, name: String, text: String, warm: Boolean = false) {
        val f = Kit.blank(OfficeKind.WORD, lang, name)
        Ime.select()
        val home = if (warm) Kit.warmHome(lang) else null
        try {
            homeSnapshotIn(f, key, lang, name, text, warm)
        } finally {
            home?.let { Kit.closeHome(it) }
        }
    }

    private fun homeSnapshotIn(f: File, key: String, lang: String, name: String, text: String, warm: Boolean) {
        Kit.open(f, lang).use { d ->
            d.waitReady()
            val adopted = d.main { it.engine!!.adopted }
            Results.put("$key.prewarmed", adopted)
            if (warm) assertTrue("the editor took over the pre-warmed page (${com.xrero.office.editor.EditorWarmup.lastLog})", adopted)
            Life.focusEditor(d)
            Life.commit(d, name, text)
            Life.waitFirstParagraph(d, text)
            val from = d.log().size
            // the ON_STOP save's write waits 3 s: the snapshot it removes once the file holds the text stays on disk
            // long enough to be read here, whenever the platform delivers ON_STOP (run 47643565157: ~0.5 s after Home)
            EditorEngine.debugWriteDelayMs = 3000
            val t0 = SystemClock.elapsedRealtime()
            Kit.shell("input keyevent KEYCODE_HOME")
            val snapAt = Kill.waitSnapshot(f, t0, 5000)
            val stateAtSnap = d.main { it.lifecycle.currentState }
            val holds = Kill.snapshotHolds(f, text.split(' '))
            val snaps = Kill.snapshots()
            val saved = runCatching { d.waitLog(Regex("^saved to the document:"), from, 60_000) }.isSuccess
            EditorEngine.debugWriteDelayMs = 0
            val lines = d.log().drop(from)
            val saveLines = lines.filter { it.contains("sav") || it.contains("snapshot") }
            val left = Kill.snapshotsOf(f)
            Results.put("$key.lines", JSONArray(saveLines))
            Results.put("$key.snapshotAtMs", snapAt)
            Results.put("$key.stateAtSnapshot", stateAtSnap.name)
            Results.put("$key.snapshotHoldsTheText", holds)
            Results.put("$key.snapshots", snaps)
            Results.put("$key.snapshotsAfterTheSave", JSONArray(left))
            d.keepFile("$name.docx")
            Life.back(d)
            // asked for when the screen lost the front: the reason is fixed when the activity asks (top resumed lost /
            // ON_PAUSE, both before ON_STOP), and the page takes the snapshot's bytes before the ON_STOP save's (one
            // JavaScript thread, asked first). ON_STOP itself may come at any time after Home (~0.5 - 1 s on the
            // emulator); whether a SIGKILL right after the leave keeps the text is LifecycleKillTest's question.
            val asked = saveLines.firstOrNull { Regex("^snapshot \\((top resumed lost|pause)\\): sent \\d+").containsMatchIn(it) }
            assertTrue(
                "after Home a snapshot of the unsaved edits must be on disk, asked for when the screen lost the front " +
                    "(before ON_STOP): seen at $snapAt ms (state then $stateAtSnap), asked: $asked; lines: $saveLines",
                snapAt >= 0 && asked != null,
            )
            assertTrue("the snapshot holds the typed words '$text': $snaps", holds)
            val first = lines.firstOrNull { it.startsWith("background save (") }
            assertTrue(
                "the full save (it blocks the editor's input while it runs) starts at ON_STOP, never while the screen " +
                    "can still be seen: $saveLines",
                first != null && first.contains("(stop)"),
            )
            assertTrue("the ON_STOP save wrote the file: $saveLines", saved)
            assertEquals("the file after Home", text, Life.docxText(f))
            assertTrue("no snapshot is left once the file holds the text: $left", left.isEmpty())
        }
    }

    // ------------------------------------------------------------------------------------- (b) Overview (Recents)

    @Test
    fun b_overviewWritesASnapshotAndStartsNoSave() {
        val text = "Kept in Overview"
        val f = Kit.blank(OfficeKind.WORD, "en", "xr-life-overview")
        Ime.select()
        Kit.open(f, "en").use { d ->
            d.waitReady()
            Life.focusEditor(d)
            Life.commit(d, "life-overview", text)
            Life.waitFirstParagraph(d, text)
            val before = Life.docxText(f)
            val from = d.log().size
            val t0 = SystemClock.elapsedRealtime()
            Kit.shell("input keyevent KEYCODE_APP_SWITCH")
            // the stress run: in Overview the editor stays RESUMED until the card is swiped away - then the process
            // ends ~16 ms after onDestroy. The snapshot must be on disk at once; a full save there would block input
            // for the user who comes back (and a swipe ends it anyway).
            val snapAt = Kill.waitSnapshot(f, t0, 5000)
            val holds = Kill.snapshotHolds(f, text.split(' '))
            Life.waitUntil(t0 + 4000)                      // a save started there took 1.6 - 2.5 s on this emulator
            val state = d.main { it.lifecycle.currentState }
            val lines = d.log().drop(from)
            Kit.screenshot("life-overview")
            Results.put("overview.lines", JSONArray(lines.filter { it.contains("sav") || it.contains("snapshot") }))
            Results.put("overview.snapshotAtMs", snapAt)
            Results.put("overview.snapshotHoldsTheText", holds)
            Results.put("overview.state", state.name)
            Results.put("overview.snapshots", Kill.snapshots())
            val inFile = Life.docxText(f)
            Life.back(d)
            assertTrue("Overview: a snapshot of the unsaved edits within 5 s (seen at $snapAt ms); lines: $lines", snapAt >= 0)
            assertTrue("the snapshot holds the typed words: ${Kill.snapshots()}", holds)
            assertTrue(
                "Overview: no save of the page while the editor can still be seen and returned to (state $state); lines: $lines",
                lines.none { it.startsWith("save start") || it.startsWith("background save (") },
            )
            assertEquals("the file is not touched while Overview is open", before, inFile)
        }
    }

    // ------------------------------------------------------------------- (c) re-created while the save runs (DKA)

    @Test
    fun c_recreatedDuringTheSaveOpensTheSavedText() = recreated("recreate", "en", "xr-life-recreate", "Kept through recreate")

    @Test
    fun c2_recreatedDuringTheSaveOpensTheSavedTextArabic() =
        recreated("recreate_ar", "ar", "xr-life-recreate-ar", "محفوظ بعد إعادة الإنشاء")

    private fun recreated(key: String, lang: String, name: String, text: String) {
        val f = Kit.blank(OfficeKind.WORD, lang, name)
        Ime.select()
        val d = Kit.open(f, lang)
        var next: Doc? = null
        try {
            d.waitReady()
            Life.focusEditor(d)
            Life.commit(d, name, text)
            Life.waitFirstParagraph(d, text)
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
            Results.put("$key.oldEditor", JSONArray(oldLog.filter { it.contains("sav") || it.contains("closing") || it.contains("snapshot") }))
            Results.put("$key.newEditor", JSONArray(n.log().filter { it.contains("sav") || it.contains("open") || it.contains("restor") }))
            val paras = Life.paras(n.jsJson(Doc.WORD_PROBE))
            Results.put("$key.paragraphs", JSONArray(paras))
            Kit.screenshot("life-$key")
            File(Kit.out, "xr-log-$name-old.txt").writeText(oldLog.joinToString("\n") + "\n")
            n.keepFile("$name.docx")
            assertEquals("the re-created editor shows the text typed before (old editor: ${oldLog.takeLast(12)})",
                text, paras.firstOrNull())
            assertEquals("the file", text, Life.docxText(f))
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
        Results.put("finish.lines", JSONArray(log.filter { it.contains("sav") || it.contains("closing") || it.contains("snapshot") }))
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

    @Test
    fun e2_composingArabicWordInOverviewIsInTheSnapshotAndTypingGoesOn() {
        val word = "مسودة"
        val after = "$word أكثر"
        val f = Kit.blank(OfficeKind.WORD, "ar", "xr-life-compose-ar")
        Ime.select()
        Kit.open(f, "ar").use { d ->
            d.waitReady()
            Life.focusEditor(d)
            // the keyboard holds the Arabic word as its composition, nothing committed yet
            val steps = JSONArray()
            for (n in 1..word.length) steps.put(JSONArray().put("setComposingText").put(word.substring(0, n)).put(1))
            val rep = Life.ime("life-compose-ar-1", steps)
            assertTrue("keyboard: $rep".take(600), rep.optBoolean("ok"))
            Life.waitFirstParagraph(d, word)
            val from = d.log().size
            val t0 = SystemClock.elapsedRealtime()
            Kit.shell("input keyevent KEYCODE_APP_SWITCH")
            val snapAt = Kill.waitSnapshot(f, t0, 5000)
            val holds = Kill.snapshotHolds(f, listOf(word))
            Life.waitUntil(t0 + 1500)
            Life.bringBack(d)
            Life.focusEditor(d)
            val rep2 = Life.ime("life-compose-ar-2", JSONArray().put(JSONArray().put("commitText").put(" أكثر").put(1)))
            assertTrue("keyboard after the return: $rep2".take(600), rep2.optBoolean("ok"))
            var paras = emptyList<String>()
            runCatching {
                Kit.waitFor("typing goes on", 20_000, 300) {
                    paras = Life.paras(d.jsJson(Doc.WORD_PROBE))
                    paras.firstOrNull() == after
                }
            }
            val lines = d.log().drop(from)
            Results.put("composeAr.snapshotAtMs", snapAt)
            Results.put("composeAr.snapshotHoldsTheWord", holds)
            Results.put("composeAr.lines", JSONArray(lines.filter { it.contains("sav") || it.contains("snapshot") }))
            Results.put("composeAr.paragraphsAfterReturn", JSONArray(paras))
            Kit.screenshot("life-compose-ar-return")
            d.save()
            d.keepFile("xr-life-compose-ar.docx")
            assertTrue("Overview with a word being composed: a snapshot within 5 s (seen at $snapAt ms); lines: $lines", snapAt >= 0)
            assertTrue("the word being composed is in the snapshot: ${Kill.snapshots()}", holds)
            assertEquals("typing after the return: no lost, no doubled word", after, paras.firstOrNull())
            assertEquals("the file after the return", after, Life.docxText(f))
        }
    }

    /**
     * (e3) The Arabic form of (e): a word the keyboard is still composing when the app goes Home is in the ON_STOP save
     * (the app does not end the composition itself: probe run 47642126670, with no flush, passed e / e3 / e2); typing
     * goes on after the return, nothing lost or doubled.
     */
    @Test
    fun e3_composingArabicWordIsSavedAtStopAndTypingGoesOn() {
        val word = "مسودة"
        val after = "$word أكثر"
        val f = Kit.blank(OfficeKind.WORD, "ar", "xr-life-compose-ar-stop")
        Ime.select()
        Kit.open(f, "ar").use { d ->
            d.waitReady()
            Life.focusEditor(d)
            val steps = JSONArray()
            for (n in 1..word.length) steps.put(JSONArray().put("setComposingText").put(word.substring(0, n)).put(1))
            val rep = Life.ime("life-compose-ar-stop-1", steps)
            assertTrue("keyboard: $rep".take(600), rep.optBoolean("ok"))
            Life.waitFirstParagraph(d, word)
            val from = d.log().size
            Kit.shell("input keyevent KEYCODE_HOME")
            val savedLine = runCatching { d.waitLog(Regex("^saved to the document:"), from, 60_000) }.isSuccess
            val saved = Life.docxText(f)
            val lines = d.log().drop(from)
            Results.put("composeArStop.fileAfterHome", saved)
            Results.put("composeArStop.lines", JSONArray(lines.filter { it.contains("sav") || it.contains("snapshot") }))
            d.keepFile("xr-life-compose-ar-stop-home.docx")
            Life.bringBack(d)
            Life.focusEditor(d)
            val rep2 = Life.ime("life-compose-ar-stop-2", JSONArray().put(JSONArray().put("commitText").put(" أكثر").put(1)))
            assertTrue("keyboard after the return: $rep2".take(600), rep2.optBoolean("ok"))
            var paras = emptyList<String>()
            runCatching {
                Kit.waitFor("typing goes on", 20_000, 300) {
                    paras = Life.paras(d.jsJson(Doc.WORD_PROBE))
                    paras.firstOrNull() == after
                }
            }
            Results.put("composeArStop.paragraphsAfterReturn", JSONArray(paras))
            Kit.screenshot("life-compose-ar-stop-return")
            d.save()
            d.keepFile("xr-life-compose-ar-stop.docx")
            assertTrue("Home with a word being composed: no save wrote the file; lines: $lines", savedLine)
            assertEquals("the composing word is in the ON_STOP save", word, saved)
            assertEquals("typing after the return: no lost, no doubled word", after, paras.firstOrNull())
            assertEquals("the file after the return", after, Life.docxText(f))
        }
    }

    // ------------------------------------------------------------- (f) F-011 through the keyboard connection

    @Test
    fun x_typingThroughRotationAndFoldKeyboardConnection() {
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
    fun y_typingThroughRotationAndFoldKeyEvents() {
        Ime.select()
        keyEventsThroughStorm("xr-life-rotate-keys", testKeyboard = true)
    }

    /**
     * (h) The stress run's own way: `input text` with GBOARD as the keyboard, and - like a hardware-keyboard user - no
     * tap on the page first (focusEditorQuietly taps only when the page has no focus): the same assertion as (g).
     * Runs 47627738765 / 47629890678 / 47647234783 / 47762374837 saw the editor leave itself through Back within ~0.5 s
     * of the first key events, before the first rotation: the window's focus was on the top bar's Back button (see
     * h0-h2), whose SPACE key-up clicked it. One `input text` per word: every key event of one call carries the same
     * time, and Android drops a key event that waited more than 10 s as stale - with 6 words per call the stress run
     * lost whole call tails that way while Gboard rebuilt its keyboard at each change (run 47776422829: 395 stale drops,
     * the lost keys). Android's stale drops since the start are counted and reported apart (keys the app never got).
     * Its own instrumentation run ("lifecycle-gboard" in scripts/engine/run-engine-tests.sh), gating. It records every
     * key event it injects (with the time) and the editor's close diagnostics: the chrome's close request with its
     * stack, the page's 'close' command with its JavaScript stack, the activity's leave and the last key events the
     * activity saw.
     */
    @Test
    fun h_gboardKeyEventsThroughRotation() {
        val gboard = "com.google.android.inputmethod.latin/com.android.inputmethod.latin.LatinIME"
        assumeTrue("Gboard is not installed on this image", Kit.shell("ime list -a -s").lines().any { it.trim() == gboard })
        try {
            Kit.shell("ime enable $gboard")
            Kit.shell("ime set $gboard")
            keyEventsThroughStorm("xr-life-rotate-gboard", testKeyboard = false)
        } finally {
            Ime.select()
        }
    }

    private fun keyEventsThroughStorm(name: String, testKeyboard: Boolean) {
        val f = Kit.blank(OfficeKind.WORD, "en", name)
        Kit.open(f, "en").use { d ->
            d.waitReady()
            if (testKeyboard) Life.focusEditor(d) else Life.focusEditorQuietly(d)
            val words = (0 until WORDS).map { "K$it" }
            val storm = Life.ConfigStorm(name)
            val keys = JSONArray()
            val wall0 = System.currentTimeMillis()
            val focusBefore = Life.focusName(d)
            val t0 = SystemClock.elapsedRealtime()
            try {
                storm.start()
                for (w in words) {
                    keys.put("${SystemClock.elapsedRealtime()} input text $w%s")
                    Kit.shell("input text $w%s")
                    Thread.sleep(120)
                }
            } finally {
                storm.stop()
            }
            val ms = SystemClock.elapsedRealtime() - t0
            Thread.sleep(3000)
            val key = name.removePrefix("xr-life-").replace('-', '_')
            // the editor must still be the screen the keys went to (Gboard: the editor closed under the key events
            // and the words reached the launcher)
            val open = d.main { !it.isFinishing && !it.isDestroyed && it.engine?.web != null }
            val log = d.log()
            val closeLines = log.filter { l -> CLOSE_DIAGNOSTICS.any { l.startsWith(it) } }
            // key events Android itself dropped before any app got them (older than 10 s: InputDispatcher)
            val stale = Life.staleDrops(wall0)
            if (!open) {
                val r = JSONObject().put("configChanges", storm.changes.get()).put("typed", words.size).put("ms", ms)
                    .put("t0", t0).put("editorClosed", true).put("focusBefore", focusBefore).put("staleDrops", stale)
                    .put("closeDiagnostics", JSONArray(closeLines))
                    .put("keyEvents", keys).put("editorLog", JSONArray(log.takeLast(40)))
                    .put("storm", JSONArray(storm.log)).put("front", Life.front())
                    .put("ime", Kit.shell("settings get secure default_input_method").trim())
                Results.put(key, r)
                Kit.screenshot(name)
                Log.i(Kit.TAG, "$name: the editor closed while the key events were typed: $r")
                throw AssertionError("F-011: the editor closed while the key events were typed: $r".take(4000))
            }
            val focusAfter = Life.focusName(d)
            Life.focusEditorQuietly(d)
            val got = Life.words(d)
            val lost = words.filter { it !in got }
            val doubled = got.groupingBy { it }.eachCount().filter { it.value > 1 }.keys
            val extra = got.filter { it !in words }
            Results.put(key, JSONObject().put("configChanges", storm.changes.get()).put("typed", words.size)
                .put("ms", ms).put("lost", JSONArray(lost)).put("doubled", JSONArray(doubled.toList()))
                .put("extra", JSONArray(extra)).put("got", JSONArray(got)).put("storm", JSONArray(storm.log))
                .put("staleDrops", stale).put("focusBefore", focusBefore).put("focusAfter", focusAfter)
                .put("keyEvents", keys).put("closeDiagnostics", JSONArray(closeLines))
                .put("ime", Kit.shell("settings get secure default_input_method").trim()))
            Kit.screenshot(name)
            d.save()
            d.keepFile("$name.docx")
            Log.i(Kit.TAG, "$name: ${storm.changes.get()} config changes, lost ${lost.size} of ${words.size}: $lost; " +
                "extra $extra; Android's stale drops $stale; focus $focusBefore -> $focusAfter")
            assertTrue("config changes while typing: ${storm.changes.get()}", storm.changes.get() >= 6)
            assertTrue("F-011: key events lost while rotating / folding: $lost (of ${words.size}); extra: $extra; " +
                "doubled: $doubled; key events Android dropped as stale (never delivered to the app): $stale; " +
                "focus $focusBefore -> $focusAfter",
                lost.isEmpty() && extra.isEmpty() && doubled.isEmpty())
        }
    }

    // --------------------------------- (h0-h2) F-011: a hardware keyboard's keys, nobody tapping the page, reach the editor

    /**
     * (h0) The editor opens in touch mode and nobody taps the page; the keys come from a keyboard (key events of the
     * virtual keyboard device, each stamped when it is sent, as a hardware keyboard does). Before the fix no view of
     * the window had the focus: the first typing key left touch mode and Android put the focus on the window's first
     * focusable - the top bar's Back button -, the letters were dropped there and the SPACE key-up clicked Back.
     */
    @Test
    fun h0_keysWithoutATapReachTheDocument() = keysWithoutATap("h0", "en", KeyStart.TOUCH)

    /** (h0ar) The same in the Arabic app (the chrome mirrored: Back on the right). */
    @Test
    fun h0ar_keysWithoutATapReachTheDocumentArabicUi() = keysWithoutATap("h0ar", "ar", KeyStart.TOUCH)

    /** (h1) The window leaves touch mode after the open (a keyboard's arrow, a D-pad): the editor keeps the focus. */
    @Test
    fun h1_keyboardModeKeepsTheEditorFocused() = keysWithoutATap("h1", "en", KeyStart.KEYBOARD)

    /**
     * (h2) In keyboard mode the focused view lets go of the focus (e.g. a WebView swapped after a renderer loss) and
     * the user types: the keys go to the document, the Back button never takes them. Before the fix the window's root
     * gave the focus to its default, the top bar's Back button (Compose), and its SPACE key-up closed the editor; with
     * the fix the window may hold no focus at all after the release (run 47876738955) - the precondition is only that
     * the focus is NOT in the editor's WebView when the keys come.
     */
    @Test
    fun h2_keysWhileTheBarHasTheDefaultFocusReachTheDocument() = keysWithoutATap("h2", "en", KeyStart.BAR_FOCUSED)

    /**
     * (h4) The top bar's Back button itself holds the window's focus - put there without keyboard navigation (an
     * accessibility focus action, as a switch or a screen reader can) - and the first key is ENTER, then a line and
     * ENTER. Before the fix the ENTER key-up clicked Back and the editor saved and closed (the SPACE key-up of runs
     * 47647234783 / 47762374837 did the same). Now the focus moves to the editor's WebView before the key is
     * dispatched (EditorActivity.keyToEditor, KeyRouter: the user did not move through the bar with Tab / the arrows),
     * so ENTER is a new paragraph in the document. The recheck of round 2 found h0-h2 never had the focus on the
     * Back button when the keys came (focus at ready); this test covers that path on a device.
     */
    @Test
    fun h4_enterWhileTheBackButtonHasTheFocusTypesInTheDocument() = keysWithoutATap("h4", "en", KeyStart.BACK_FOCUSED)

    private enum class KeyStart { TOUCH, KEYBOARD, BAR_FOCUSED, BACK_FOCUSED }

    private fun keysWithoutATap(key: String, lang: String, start: KeyStart) {
        Ime.select()
        val name = "xr-life-keys-$key"
        val f = Kit.blank(OfficeKind.WORD, lang, name)
        try {
            Kit.open(f, lang).use { d ->
                Kit.waitFor("the editor window has the focus", 30_000, 200) { d.main { it.hasWindowFocus() } }
                if (start == KeyStart.TOUCH) Life.touchMode(d, true)
                d.waitReady()
                Thread.sleep(1500)                                   // the page settles; nobody taps it
                val imeAtOpen = d.main { it.chromeSession?.imeVisible }
                val focusAtReady = Life.focusName(d)
                when (start) {
                    KeyStart.TOUCH -> Unit
                    KeyStart.KEYBOARD -> Life.touchMode(d, false)
                    KeyStart.BAR_FOCUSED -> {
                        Life.touchMode(d, false)
                        // the focused view lets go: in keyboard mode the window's root gives the focus to its default
                        // (main: the top bar's Back button) or keeps none
                        d.main { it.currentFocus?.clearFocus() }
                        Thread.sleep(500)
                        val now = Life.focusName(d)
                        assertTrue("precondition: the focus should have left the editor's WebView, it is on $now",
                            now != Life.WEB_VIEW)
                    }
                    KeyStart.BACK_FOCUSED -> {
                        Life.touchMode(d, false)
                        val back = Life.chromeNode(BACK_TAG) ?: throw AssertionError("precondition: no '$BACK_TAG' node")
                        val acted = back.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
                        Kit.waitFor("the Back button has the window's focus", 10_000, 200) {
                            Life.focusName(d) == Life.COMPOSE_VIEW && Life.chromeNode(BACK_TAG)?.isFocused == true
                        }
                        Log.i("XrLifecycle", "h4: ACTION_FOCUS on $BACK_TAG = $acted, focus ${Life.focusName(d)}")
                    }
                }
                val focusBefore = Life.focusName(d)
                val text = "Hello world"
                // h4: the first key comes while Back has the focus, and it is the one that clicked it (ENTER)
                val lead = if (start == KeyStart.BACK_FOCUSED) "\n" else ""
                val backFocusedBefore = if (start == KeyStart.BACK_FOCUSED) Life.chromeNode(BACK_TAG)?.isFocused else null
                val sent = Life.keys(d, "$lead$text\n")
                Thread.sleep(2500)
                val open = d.main { !it.isFinishing && !it.isDestroyed && it.engine?.web != null }
                val log = d.log()
                val closeLines = log.filter { l -> CLOSE_DIAGNOSTICS.any { l.startsWith(it) } }
                val r = JSONObject().put("lang", lang).put("start", start.name).put("imeAtOpen", imeAtOpen)
                    .put("focusAtReady", focusAtReady).put("focusBefore", focusBefore).put("keysSent", sent)
                    .put("backFocusedBefore", backFocusedBefore ?: JSONObject.NULL)
                    .put("editorClosed", !open).put("closeDiagnostics", JSONArray(closeLines))
                if (!open) {
                    Results.put("keys_$key", r.put("editorLog", JSONArray(log.takeLast(30))))
                    Kit.screenshot(name)
                    throw AssertionError("F-011: the editor closed while the key events were typed: $r".take(4000))
                }
                val probe = d.jsJson(Doc.WORD_PROBE)
                val paras = Life.paras(probe)
                val focusAfter = Life.focusName(d)
                r.put("paras", JSONArray(paras)).put("focusAfter", focusAfter).put("pageFocus", probe.optBoolean("focus"))
                Results.put("keys_$key", r)
                Kit.screenshot(name)
                // h4: ENTER first = an empty first paragraph, then the line
                val typed = if (lead.isEmpty()) paras.firstOrNull() == text && paras.size >= 2
                else paras.size >= 3 && paras[0].isEmpty() && paras[1] == text
                assertTrue("F-011: the typed keys did not reach the document (it holds $paras); $r".take(4000), typed)
                assertTrue("F-011: the window's focus is on $focusAfter after typing, not the editor's WebView; $r",
                    focusAfter == Life.WEB_VIEW)
                // no keyboard on screen by itself: the soft keyboard still comes only with a tap (as on iOS)
                assertTrue("the soft keyboard came up at the open with nobody tapping the page; $r", imeAtOpen != true)
                d.save()
                val saved = Life.docxText(d.keepFile("$name.docx"))
                r.put("saved", saved)
                Results.put("keys_$key", r)
                assertTrue("the saved file holds '$saved', not '$text'", saved == text)
            }
        } finally {
            runCatching { Kit.inst.setInTouchMode(true) }
        }
    }

    // ------------------- (h5, h6) F-011: a key the keyboard answers after Android stopped waiting for it, typed once

    /**
     * (h5) F-011, the 'KK22' of build 49178052359 (job 151288024913, LifecycleTest#h with Gboard, 0 stale drops): during
     * the rotate / fold storm Android killed Gboard ("ANR in com.google.android.inputmethod.latin ... bg anr", 00:03:29)
     * and the new Gboard process was still starting when `input text K22 ` came. Android waits 2.5 s for the keyboard to
     * answer each key event ("Timeout waiting for IME to handle input event after 2500 ms", 00:03:36.037, the K of K22,
     * "spent 2504ms processing KeyEvent"), then gives the key to the app; the editor's page typed the K, and the keyboard,
     * once it caught up, typed the same K through its input connection: 'KK22'. Here the test keyboard answers every
     * typing key 3 s late and types it itself (ScriptIme ACTION_KEYS commit), deterministically: each key must be in the
     * document once (before the fix: every character twice).
     */
    @Test
    fun h5_aKeyTheKeyboardTypesLateIsTypedOnce() = lateKeyboard("h5", commit = true)

    /**
     * (h6) The other answer a late keyboard can give: it leaves the key to the app (ScriptIme ACTION_KEYS decline), so
     * the key Android handed to the app after its 2.5 s wait is the only one - it must be typed, once, in order (a fix
     * for h5 must not drop it). Passes before the fix too.
     */
    @Test
    fun h6_aKeyTheKeyboardDeclinesLateIsTypedOnce() = lateKeyboard("h6", commit = false)

    private fun lateKeyboard(key: String, commit: Boolean) {
        val name = "xr-life-late-$key"
        val f = Kit.blank(OfficeKind.WORD, "en", name)
        Ime.select()
        try {
            Kit.open(f, "en").use { d ->
                d.waitReady()
                Life.focusEditor(d)
                Thread.sleep(1500)                                   // the focus's own connection calls are over
                val set = Ime.slowKeys(LATE_KEY_MS, commit)
                assertTrue("test keyboard: slow keys not set: $set", set.optInt("keyStallMs") == LATE_KEY_MS)
                val text = "K1 K2"
                val t0 = SystemClock.uptimeMillis()
                val sent = Life.keys(d, text)
                val ms = SystemClock.uptimeMillis() - t0
                val ime = Ime.ping()                                 // its counts (KEYS resets them) ...
                Ime.slowKeys(0, true)                                // ... then the keyboard back to normal
                var paras = emptyList<String>()
                runCatching {
                    Kit.waitFor("'$text' in the document", 20_000, 300) {
                        paras = Life.paras(d.jsJson(Doc.WORD_PROBE)); paras.firstOrNull() == text
                    }
                }
                Thread.sleep(3000)                                   // a late second copy would come now
                paras = Life.paras(d.jsJson(Doc.WORD_PROBE))
                val r = JSONObject().put("answer", if (commit) "commit" else "decline").put("stallMs", LATE_KEY_MS)
                    .put("keysSent", sent).put("ms", ms).put("paras", JSONArray(paras)).put("ime", ime)
                    .put("lateKeyLines", JSONArray(d.log().filter { it.contains("late key") }.takeLast(20)))
                Results.put("late_$key", r)
                Kit.screenshot(name)
                d.save()
                val saved = Life.docxText(d.keepFile("$name.docx"))
                r.put("saved", saved)
                Results.put("late_$key", r)
                assertTrue("precondition: the test keyboard answered no key late: $r".take(4000), ime.optInt("keysStalled") >= 5)
                assertEquals("F-011: keys the keyboard answered ${LATE_KEY_MS} ms late (${if (commit) "and typed itself" else "and left to the app"}): " +
                    "each must be typed once, in order; $r".take(4000), text, paras.firstOrNull())
                assertEquals("the saved file", text, saved)
            }
        } finally {
            runCatching { Ime.slowKeys(0, true) }
        }
    }

    // --------------------------------------------- (h3) F-011: a tap on the focused page keeps the keyboard's connection

    /**
     * (h3) F-011, the loss in the stress run's phase B (run 47887590715: sav0a and sav0b; run 47914165196: 12 of 12
     * words typed right after one tap on the page). A tap on the page while the editor's hidden text field already has
     * the focus must keep the keyboard's input connection. Chromium follows the touch with a compatibility mousedown
     * whose default action moved the focus to #editor_sdk; sdkjs put it straight back on its hidden field, and Chromium
     * restarted the keyboard's connection for that "new" focus (StartInput APP_CALLED_RESTART_INPUT_API ~120 ms after
     * every tap, run 47922753733). A keyboard still busy with its own resets (Gboard after a rotation or a fold) then
     * committed the next words to the replaced connection and Android dropped them ("commitText on inactive
     * InputConnection"). Here: 3 taps with the keyboard up and one with it hidden by the app - the test keyboard's
     * onStartInput count must not grow, the focus stays in the editor's input and a word typed after the taps reaches
     * the document after the first one, nothing doubled. (Whether the keyboard comes back with the tap is the stress
     * run's check, with Gboard: the test keyboard's view is never shown on the CI emulator - its hardware keyboard -,
     * "shown" stayed false before the fix too, engine run 47928426596.) Then a tap while a word is being composed: sdkjs
     * ends its composition on that touch, so the keyboard's must end too - that tap keeps the old round trip (a new
     * connection there is expected), the composed word stays and typing goes on after it (engine run 47928724733: the
     * first form of the fix kept the keyboard's composition, and its next commit replaced the word, LifecycleTest#e2).
     */
    @Test
    fun h3_aTapOnTheFocusedPageKeepsTheKeyboardConnection() {
        val f = Kit.blank(OfficeKind.WORD, "en", "xr-life-tap-ic")
        Ime.select()
        Kit.open(f, "en").use { d ->
            d.waitReady()
            Life.focusEditor(d)
            Life.commit(d, "life-tap-ic-1", "Before")
            Life.waitFirstParagraph(d, "Before")
            Thread.sleep(2000)                                      // the first focus's own connection calls are over
            val start = Ime.ping().optInt("startInputs")
            val counts = ArrayList<Int>()
            repeat(3) {
                d.tap(0.5f, 0.35f)
                Thread.sleep(1500)
                counts += Ime.ping().optInt("startInputs")
            }
            // the keyboard hidden by the app's own call (as the keyboard's own Back does), then a tap
            d.main { a ->
                a.getSystemService(InputMethodManager::class.java)
                    .hideSoftInputFromWindow(a.window.decorView.windowToken, 0)
            }
            Thread.sleep(1000)
            d.tap(0.5f, 0.35f)
            Thread.sleep(1500)
            counts += Ime.ping().optInt("startInputs")
            val probe = d.jsJson(Doc.WORD_PROBE)
            val rep = Life.ime("life-tap-ic-2", JSONArray().put(JSONArray().put("commitText").put(" After").put(1)))
            var words = emptyList<String>()
            runCatching {
                Kit.waitFor("the word typed after the taps", 20_000, 300) { words = Life.words(d); "After" in words }
            }
            // a tap while the keyboard composes a word ("Draft", underlined, nothing committed), then typing goes on
            val rep3 = Life.ime("life-tap-ic-3", JSONArray().put(JSONArray().put("commitText").put(" ").put(1))
                .put(JSONArray().put("setComposingText").put("Dra").put(1))
                .put(JSONArray().put("setComposingText").put("Draft").put(1)))
            runCatching { Kit.waitFor("the composed word", 20_000, 300) { "Draft" in Life.words(d) } }
            val beforeComposeTap = Ime.ping().optInt("startInputs")
            d.tap(0.5f, 0.35f)
            Thread.sleep(1500)
            val afterComposeTap = Ime.ping().optInt("startInputs")
            val rep4 = Life.ime("life-tap-ic-4", JSONArray().put(JSONArray().put("commitText").put(" more").put(1)))
            var all = emptyList<String>()
            runCatching {
                Kit.waitFor("typing after the tap on the composed word", 20_000, 300) { all = Life.words(d); "more" in all }
            }
            Results.put("tapIc", JSONObject().put("startInputs", start).put("afterEachTap", JSONArray(counts))
                .put("focus", probe.optBoolean("focus")).put("words", JSONArray(words))
                .put("composeTap", JSONObject().put("startInputs", JSONArray().put(beforeComposeTap).put(afterComposeTap))
                    .put("words", JSONArray(all)))
                .put("ime", Ime.ping()))
            Kit.screenshot("life-tap-ic")
            d.save()
            val saved = Life.docxText(d.keepFile("xr-life-tap-ic.docx"))
            assertTrue("a tap on the focused page started a new keyboard connection: onStartInput $start -> $counts " +
                "after each of ${counts.size} taps", counts.all { it == start })
            assertTrue("the editor's input lost the focus after the taps: $probe", probe.optBoolean("focus"))
            assertTrue("keyboard replay failed: $rep".take(600), rep.optBoolean("ok"))
            assertEquals("the words after the taps (none lost, none doubled)", listOf("Before", "After"), words)
            assertTrue("keyboard replay (composing) failed: $rep3 / $rep4".take(900), rep3.optBoolean("ok") && rep4.optBoolean("ok"))
            assertEquals("a tap on a word being composed: the word stays, typing goes on after it",
                listOf("Before", "After", "Draft", "more"), all)
            assertEquals("the saved file", "Before After Draft more", saved)
        }
    }

    // ---------------------------------------------------- (i) back from Overview at once: typing + Paste, none lost

    @Test
    fun i_backFromOverviewAt300msTypingAndPasteKept() =
        backAndType("return", "en", "xr-life-return", (0 until WORDS).map { "W$it" }, "Pasted7")

    @Test
    fun i2_backFromOverviewAt300msTypingAndPasteKeptArabic() =
        backAndType("return_ar", "ar", "xr-life-return-ar", (0 until WORDS).map { "كلمة" + Life.arabicDigits(it) }, "ملصق")

    /**
     * Overview opens (the editor's window loses the focus), 300 ms later the editor is brought back - a user flicking
     * to Recents and back - and at once the keyboard types [words] and pastes [pasted] once. A save of the
     * page started when the screen lost the front would be running exactly then: sdkjs drops the keyboard's input
     * and the paste during it (text_input.js onInput / onKeyDown / composition; clipboard_base.js _private_onpaste:
     * isLongAction). Every word and the paste must be in the document, in order, nothing doubled.
     */
    private fun backAndType(key: String, lang: String, name: String, words: List<String>, pasted: String) {
        val f = Kit.blank(OfficeKind.WORD, lang, name)
        Ime.select()
        Kit.open(f, lang).use { d ->
            d.waitReady()
            Life.focusEditor(d)
            // sdkjs in no long action (it drops a paste during one: clipboard_base.js _private_onpaste)
            runCatching { Kit.waitFor("sdkjs in no long action", 10_000, 200) { d.js(Life.IDLE_JS) == "free" } }
            // the control, before any leave: the keyboard's Paste reaches this editor at all (Life.clip returns only
            // once the app was told of the new clip - a Paste before that pastes an empty text)
            val clipMs = Life.clip(pasted)
            val r0 = Life.ime(
                "$name-paste0",
                JSONArray().put(JSONArray().put("paste")).put(JSONArray().put("wait").put(400))
                    .put(JSONArray().put("commitText").put(" ").put(1)),
            )
            assertTrue("keyboard: $r0".take(600), r0.optBoolean("ok"))
            var first = emptyList<String>()
            val pasteWorks = runCatching {
                Kit.waitFor("the keyboard's paste in the document", 15_000, 200) {
                    first = Life.words(d)
                    first == listOf(pasted)
                }
            }.isSuccess
            if (!pasteWorks) {
                // what the editor's side looked like when its Paste did not arrive (for the next diagnosis)
                val seen = runCatching {
                    var clipText: String? = null
                    Kit.inst.runOnMainSync {
                        clipText = Kit.app.getSystemService(ClipboardManager::class.java).primaryClip?.getItemAt(0)?.text?.toString()
                    }
                    "window focus ${d.main { it.hasWindowFocus() }}, page focus ${d.jsJson(Doc.WORD_PROBE).optBoolean("focus")}, " +
                        "sdkjs ${d.js(Life.IDLE_JS)}, clipboard '$clipText' (clip-changed callback after $clipMs ms), keyboard ${Ime.ping()}, " +
                        "editor log ${d.log().takeLast(6)}"
                }.getOrElse { "(not read: $it)" }
                Log.i(Kit.TAG, "$name: the control's Paste did not arrive: $seen")
                Results.put("$key.controlMissed", seen)
            }
            assertTrue("control: the keyboard's Paste does not reach the editor on this device (no leave yet): $first", pasteWorks)
            val from = d.log().size
            // a save started by the leave (round 1: at top-resumed lost) blocks the editor's input until it ends; its
            // write waits 8 s here, so that it is still running while the user types - on the emulator the return from
            // Overview itself can take seconds (the recents transition), and a 2 s save would end before the typing
            EditorEngine.debugWriteDelayMs = 8000
            // the editor's window focus, as it changes: when Overview took the screen, and whether it was lost again
            // while the keyboard typed (then the system refuses the Paste its clipboard: "not in focus")
            val focusLost = ArrayList<Long>()
            val focus = ViewTreeObserver.OnWindowFocusChangeListener { has ->
                if (!has) synchronized(focusLost) { focusLost += SystemClock.elapsedRealtime() }
            }
            d.main { it.window.decorView.viewTreeObserver.addOnWindowFocusChangeListener(focus) }
            val t0 = SystemClock.elapsedRealtime()
            Kit.shell("input keyevent KEYCODE_APP_SWITCH")
            // counted from Overview OPENING (the editor lost the focus): a return asked for before that is overtaken by
            // the recents transition starting after it - run 47643565157 (i2, back "at 252 ms"): Overview then covered
            // the editor again while the test typed, and the system refused the Paste the clipboard
            Kit.waitFor("Overview took the screen", 10_000, 5) { synchronized(focusLost) { focusLost.isNotEmpty() } }
            val opened = synchronized(focusLost) { focusLost.first() }
            Life.waitUntil(opened + 300)
            Kit.app.startActivity(
                Intent(Kit.app, EditorActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT),
            )
            Kit.waitFor("the editor in front again", 10_000, 10) { d.main { it.hasWindowFocus() } }
            val backAt = SystemClock.elapsedRealtime() - opened
            val focusLostBefore = synchronized(focusLost) { focusLost.size }
            Kit.waitFor("the keyboard connected to the editor again", 10_000, 30) {
                val p = Ime.ping()
                p.optBoolean("connection") && p.optString("package") == "com.xrero.office" && p.optInt("inputType", 0) != 0
            }
            val typeAt = SystemClock.elapsedRealtime() - opened
            val steps = JSONArray()
            for (w in words) steps.put(JSONArray().put("commitText").put("$w ").put(1))
            steps.put(JSONArray().put("paste"))
            val rep = Life.ime(name, steps, delayMs = 60)
            val doneAt = SystemClock.elapsedRealtime() - opened
            val focusLostWhileTyping = synchronized(focusLost) { focusLost.size } - focusLostBefore
            d.main { it.window.decorView.viewTreeObserver.removeOnWindowFocusChangeListener(focus) }
            assertTrue("keyboard: $rep".take(600), rep.optBoolean("ok"))
            var got = emptyList<String>()
            val expected = listOf(pasted) + words + listOf(pasted)
            runCatching {
                Kit.waitFor("every word and the paste", 10_000, 300) {
                    got = Life.words(d)
                    got == expected
                }
            }
            EditorEngine.debugWriteDelayMs = 0
            val counts = got.groupingBy { it }.eachCount()
            val lost = words.filter { (counts[it] ?: 0) < 1 } +
                (if ((counts[pasted] ?: 0) < 2) listOf("<the paste>") else emptyList())
            val doubled = words.filter { (counts[it] ?: 0) > 1 }
            val extra = got.filter { it !in expected }
            val lines = d.log().drop(from)
            Results.put(key, JSONObject().put("overviewOpenedAtMs", opened - t0).put("backAtMs", backAt)
                .put("typingFromMs", typeAt).put("typingDoneMs", doneAt).put("focusLostWhileTyping", focusLostWhileTyping)
                .put("typed", words.size).put("lost", JSONArray(lost)).put("doubled", JSONArray(doubled))
                .put("extra", JSONArray(extra)).put("got", JSONArray(got))
                .put("lines", JSONArray(lines.filter { it.contains("sav") || it.contains("snapshot") || it.contains("paste") }))
                .put("savesStartedBeforeTypingEnded", lines.count { it.startsWith("save start") }))
            Kit.screenshot(name)
            d.save()
            d.keepFile("$name.docx")
            assertTrue(
                "back $backAt ms after Overview opened, typing from $typeAt ms: lost $lost (of ${words.size} words + the paste); " +
                    "doubled $doubled; extra $extra; window focus lost while typing: $focusLostWhileTyping; " +
                    "save lines ${lines.filter { it.contains("sav") }}",
                lost.isEmpty() && doubled.isEmpty() && extra.isEmpty(),
            )
            assertEquals("the words and the paste in order", expected, got)
        }
    }

    // ------------------------------------------------------------- (j) leaving again while the save still runs

    @Test
    fun j_leavingAgainDuringARunningSaveSavesTheEditMadeMeanwhile() {
        val f = Kit.blank(OfficeKind.WORD, "en", "xr-life-again")
        Ime.select()
        Kit.open(f, "en").use { d ->
            d.waitReady()
            Life.focusEditor(d)
            Life.commit(d, "life-again", "First edit")
            Life.waitFirstParagraph(d, "First edit")
            EditorEngine.debugWriteDelayMs = 6000                // the first leave's save writes 6 s late
            val from = d.log().size
            Kit.shell("input keyevent KEYCODE_HOME")
            d.waitLog(Regex("^save start"), from, 15_000)        // the first leave's save runs
            Life.bringBack(d)
            // an edit while that save runs, through the editor's own API (the keyboard's input waits during a save)
            val r = d.js("var a=window.__xrApi;if(!a||!a.asc_enterText)return 'no api';a.asc_enterText(' second');return 'ok';")
            assertEquals("the edit during the save", "ok", r)
            Life.waitFirstParagraph(d, "First edit second")
            val again = d.log().size
            Kit.shell("input keyevent KEYCODE_HOME")             // leaving again while the first save still runs
            var text = ""
            val written = runCatching {
                Kit.waitFor("the file holds the edit made during the first save", 45_000, 250) {
                    text = runCatching { Life.docxText(f) }.getOrDefault("")
                    text == "First edit second"
                }
            }.isSuccess
            EditorEngine.debugWriteDelayMs = 0
            val lines = d.log().drop(from)
            Results.put("again.lines", JSONArray(lines.filter { it.contains("sav") || it.contains("snapshot") }))
            Results.put("again.linesOfTheSecondLeave", JSONArray(d.log().drop(again).filter { it.contains("sav") || it.contains("snapshot") }))
            Results.put("again.file", text)
            d.keepFile("xr-life-again.docx")
            Life.back(d)
            assertTrue("leaving again during the running save: the file holds '$text', not the edit made meanwhile; " +
                "lines: ${lines.filter { it.contains("sav") }}", written)
        }
    }

    // ------------------------------------------------------------------------------ (k) Back during a long save

    @Test
    fun k_backDuringALongSaveKeepsTheLatestEdit() {
        val f = Kit.blank(OfficeKind.WORD, "en", "xr-life-back")
        Ime.select()
        val d = Kit.open(f, "en")
        d.waitReady()
        Life.focusEditor(d)
        Life.commit(d, "life-back", "First edit")
        Life.waitFirstParagraph(d, "First edit")
        val engine = d.engine()
        EditorEngine.debugWriteDelayMs = 12_000                  // longer than the chrome's 10 s wait on Back
        val from = d.log().size
        d.main { engine.requestSave(false) }                     // the user's own Save (the menu, Ctrl+S)
        d.waitLog(Regex("^save start"), from, 15_000)
        val r = d.js("var a=window.__xrApi;if(!a||!a.asc_enterText)return 'no api';a.asc_enterText(' second');return 'ok';")
        assertEquals("the edit during the save", "ok", r)
        Life.waitFirstParagraph(d, "First edit second")
        // Back: the chrome asks for a save (behind the running one) and leaves after 10 s at the latest
        d.main { it.onBackPressedDispatcher.onBackPressed() }
        Kit.waitFor("the editor closed", 40_000, 200) { d.main { it.isDestroyed } }
        var text = ""
        val written = runCatching {
            Kit.waitFor("the file holds the latest edit", 60_000, 250) {
                text = runCatching { Life.docxText(f) }.getOrDefault("")
                text == "First edit second"
            }
        }.isSuccess
        EditorEngine.debugWriteDelayMs = 0
        val log = d.main { engine.logSnapshot() }
        File(Kit.out, "xr-log-xr-life-back.txt").writeText(log.joinToString("\n") + "\n")
        Results.put("back.lines", JSONArray(log.drop(from).filter { it.contains("sav") || it.contains("closing") || it.contains("snapshot") }))
        Results.put("back.file", text)
        d.keepFile("xr-life-back.docx")
        assertTrue("Back during a long save: the file holds '$text', not the edit made meanwhile; lines: " +
            "${log.drop(from).filter { it.contains("sav") || it.contains("closing") }}", written)
    }

    companion object {
        /** words typed while the screen rotates / folds (the stress run typed 48) */
        const val WORDS = 48

        /** h5 / h6: how late the test keyboard answers a key (Android waits 2.5 s, InputMethodManager) */
        const val LATE_KEY_MS = 3000

        /** the editor log lines of the close diagnostics (EditorActivity / EditorEngine / xr-bridge-android.js) */
        val CLOSE_DIAGNOSTICS = listOf("close", "leave", "page command", "keys", "account")

        /** the top bar's Back button (EditorTopBar, testTag exposed as the resource id by EditorChrome) */
        const val BACK_TAG = "xr-bar-back"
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

    /** 'free' | 'busy' (sdkjs in a long action) | 'no api' - in the editor frame */
    const val IDLE_JS = "var a=window.__xrApi;return a&&a.isLongAction?(a.isLongAction()?'busy':'free'):'no api';"

    /**
     * the clipboard holds [text] as plain text (the instrumentation runs in the app's process, in front) AND the app has
     * been told so. The WebView's own view of the clipboard moves on only when the system's clip-changed callback reaches
     * the app's main thread: a keyboard Paste that comes before that gets a paste event whose text is EMPTY (types
     * "text/plain", getData '') and sdkjs pastes nothing - proof run 47757387994: 8 of 16 Pastes sent at once after
     * setPrimaryClip, every one with an empty paste event. A user copies seconds before pasting; the test now waits for
     * that callback (its own listener runs after the WebView's, on the same main thread) and a short settle.
     * Returns the ms until the callback came, -1 when it did not come in 5 s.
     */
    fun clip(text: String): Long {
        val cm = Kit.app.getSystemService(ClipboardManager::class.java)
        val told = CountDownLatch(1)
        val listener = ClipboardManager.OnPrimaryClipChangedListener { told.countDown() }
        val t0 = SystemClock.elapsedRealtime()
        Kit.inst.runOnMainSync {
            cm.addPrimaryClipChangedListener(listener)
            cm.setPrimaryClip(ClipData.newPlainText("xr-test", text))
        }
        val ms = if (told.await(5, TimeUnit.SECONDS)) SystemClock.elapsedRealtime() - t0 else -1L
        Kit.inst.runOnMainSync { cm.removePrimaryClipChangedListener(listener) }
        Thread.sleep(CLIP_SETTLE_MS)
        return ms
    }

    /** after the clip-changed callback: the WebView's own handling of it (a native call on the main thread) is over */
    const val CLIP_SETTLE_MS = 300L

    /** sleeps until SystemClock.elapsedRealtime() reaches [at] (10 ms steps: a planned moment, never later by more) */
    fun waitUntil(at: Long) {
        while (true) {
            val left = at - SystemClock.elapsedRealtime()
            if (left <= 0) return
            Thread.sleep(minOf(left, 10))
        }
    }

    /** [n] in Arabic-Indic digits (the Arabic test words: no Latin in them) */
    fun arabicDigits(n: Int): String = n.toString().map { Char(0x0660 + (it - '0')) }.joinToString("")

    /** the system's resumed activity lines (dumpsys), for the record */
    fun front(): String = Kit.shell("dumpsys activity activities").lines()
        .filter { it.contains("ResumedActivity") }.joinToString(" | ") { it.trim() }.take(500)

    /**
     * The chrome's node with the Compose test tag [tag] (EditorChrome sets testTagsAsResourceId, so it is the node's
     * view id) in the active window's accessibility tree, or null.
     */
    fun chromeNode(tag: String): AccessibilityNodeInfo? {
        fun walk(n: AccessibilityNodeInfo?, depth: Int): AccessibilityNodeInfo? {
            if (n == null || depth > 80) return null
            if (n.viewIdResourceName == tag) return n
            for (i in 0 until n.childCount) walk(n.getChild(i), depth + 1)?.let { return it }
            return null
        }
        val ua = Kit.inst.uiAutomation
        val info = ua.serviceInfo
        if (info != null && (info.flags and AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS) == 0) {
            info.flags = info.flags or AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
            ua.serviceInfo = info
        }
        return walk(ua.rootInActiveWindow, 0)
    }

    /** the class name of the view that has the editor window's focus ("none" when no view has it) */
    fun focusName(d: Doc): String =
        d.main { it.currentFocus?.let { v -> if (v is android.webkit.WebView) WEB_VIEW else v.javaClass.simpleName } ?: "none" }

    /** the editor's page (an android.webkit.WebView: EditorWebView) and the chrome (Compose's host view), as [focusName] names them */
    const val WEB_VIEW = "WebView"
    const val COMPOSE_VIEW = "AndroidComposeView"

    /**
     * The window in (or out of) touch mode, the way a touch or a keyboard key puts it there. Called while the editor's
     * window has the focus (Android lets the app that owns the focused window change it).
     */
    fun touchMode(d: Doc, on: Boolean) {
        Kit.inst.setInTouchMode(on)
        Kit.waitFor("the editor window in ${if (on) "touch" else "keyboard"} mode", 10_000, 100) {
            d.main { it.window.decorView.isInTouchMode == on }
        }
        Thread.sleep(300)
    }

    /**
     * Types [text] as a hardware keyboard does: key events of the virtual keyboard device (KeyCharacterMap: Shift for
     * capitals, '\n' = Enter), each stamped with the moment it is sent and waited for (one `input text` call stamps all
     * its keys with one time instead). Injected through UiAutomation, so a key still goes somewhere when the editor
     * has closed under it; it stops at the first key after the editor started finishing. Returns the events sent.
     */
    fun keys(d: Doc, text: String, gapMs: Long = 30): Int {
        val kcm = KeyCharacterMap.load(KeyCharacterMap.VIRTUAL_KEYBOARD)
        val downAt = HashMap<Int, Long>()
        var sent = 0
        for (c in text) {
            val events = if (c == '\n') {
                arrayOf(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER), KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER))
            } else {
                kcm.getEvents(charArrayOf(c)) ?: throw AssertionError("no key events for '$c'")
            }
            for (e in events) {
                if (d.main { it.isFinishing || it.isDestroyed }) return sent
                val now = SystemClock.uptimeMillis()
                val down = if (e.action == KeyEvent.ACTION_DOWN) now.also { downAt[e.keyCode] = it } else downAt[e.keyCode] ?: now
                val k = KeyEvent(down, now, e.action, e.keyCode, 0, e.metaState, KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0,
                    InputDevice.SOURCE_KEYBOARD)
                Kit.inst.uiAutomation.injectInputEvent(k, true)
                sent++
                Thread.sleep(gapMs)
            }
        }
        return sent
    }

    /**
     * Key events Android's input dispatcher dropped as stale (they waited more than 10 s: "Dropped event because it is
     * stale") since [sinceWallMs] (System.currentTimeMillis) - keys no app ever received, counted apart from the app's.
     */
    fun staleDrops(sinceWallMs: Long): Int = Kit.shell("logcat -d -v epoch -s InputDispatcher:I").lines().count { l ->
        l.contains("Dropped event because it is stale") &&
            (l.trim().substringBefore(' ').toDoubleOrNull()?.let { it * 1000 >= sinceWallMs } ?: false)
    }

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
