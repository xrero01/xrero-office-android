package com.xrero.office.engine

import android.os.Process
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.xrero.office.bridge.WebViewSupport
import com.xrero.office.editor.Blanks
import com.xrero.office.editor.EditorEngine
import com.xrero.office.editor.OfficeKind
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * F-002, end to end, with the process ended at a CONTROLLED moment (the first version let the instrumentation's own
 * teardown end it 1.2 - 4 s after Home: a false PASS). Two kinds of instrumentation runs
 * (scripts/engine/run-engine-tests.sh):
 *
 *  1. one run per case, each ending with a SIGKILL of the app process from the test itself, exactly when planned
 *     (Process.killProcess, as the low-memory killer or `kill -9` would - no callback runs after it):
 *       [a1_kill1sAfterHome]        types, Home, SIGKILL 1.0 s after Home (the stress run's "kill 1 s after Home");
 *       [a2_swipe300msInOverview], [a3_swipe1sInOverview], [a4_swipe3sInOverview]: types, Overview, and 0.3 / 1 / 3 s
 *       later the card is swiped away - the task is removed (onPause, onStop, onDestroy) and the process ends ~16 ms
 *       after onDestroy, as the system does after a Recents swipe (during an instrumentation the system itself only
 *       marks the process to be killed later, so the test ends it the same way).
 *     Each one writes what the disk held at the kill into engine-results-lifecycle-<case>.json first ("killedAtMs");
 *     the script checks that line, since the run itself necessarily ends with "Process crashed".
 *  2. one run of a new process: [b1_kill1sTextIsBack] ... [b4_swipe3sTextIsBack] - the editor opened on each document
 *     again shows the typed sentence, and after a save the file holds it.
 *
 * F-002 part 2b (round 7): the same "kill 1 s after Home" for a SPREADSHEET and a PRESENTATION file
 * ([a5_kill1sAfterHomeSpreadsheet] / [b5_kill1sSpreadsheetIsBack], [a6_kill1sAfterHomePresentation] /
 * [b6_kill1sPresentationIsBack]): until round 7 only a Word file got the unsaved-edits snapshot, so these lost every
 * edit the ON_STOP save had not written yet.
 */
@RunWith(AndroidJUnit4::class)
class LifecycleKillTest {

    private val support by lazy { WebViewSupport.check(Kit.app) }

    @Before
    fun webViewCanRunTheEditor() {
        assumeTrue("editor needs ${WebViewSupport.MIN_MAJOR}+: ${support.describe()}", support.usable)
        EditorEngine.debugWriteDelayMs = 0
    }

    // ------------------------------------------------------------------------------ phase 1: each ends in SIGKILL

    @Test
    fun a1_kill1sAfterHome() = typeLeaveKill(KILL_1S) { d, t0 ->
        // DIAGNOSTIC (diag/f-002-r8, never merged): the full timeline of the first 4 s after Home
        waitUntil(t0 + 4000)
        Diag.stop()
        Log.i(Kit.TAG, "xrdiag-home t0Wall=${Diag.homeWall}")
        val rec = runCatching { d.js("return JSON.stringify(window.__xrDiagRec||[]);", 20_000) }.getOrElse { "js: $it" }
        Log.i(Kit.TAG, "xrdiag-page $rec")
        Log.i(Kit.TAG, "xrdiag-ui ${Diag.uiLags}")
        Results.put("diagPage", rec.toString())
        Results.put("diagUi", Diag.uiLags.toString())
        Kill.at(t0, d)
    }

    @Test
    fun a2_swipe300msInOverview() = typeLeaveKill(SWIPE_300) { d, t0 -> swipeAt(d, t0, 300) }

    @Test
    fun a3_swipe1sInOverview() = typeLeaveKill(SWIPE_1000) { d, t0 -> swipeAt(d, t0, 1000) }

    @Test
    fun a4_swipe3sInOverview() = typeLeaveKill(SWIPE_3000) { d, t0 -> swipeAt(d, t0, 3000) }

    @Test
    fun a5_kill1sAfterHomeSpreadsheet() = editLeaveKill(KILL_1S_CELL)

    @Test
    fun a6_kill1sAfterHomePresentation() = editLeaveKill(KILL_1S_SLIDE)

    /**
     * A blank spreadsheet / presentation, one edit (the spreadsheet: another app's text pasted into A1; the
     * presentation: the text entered into the empty title, the engine's own input), Home at t0, SIGKILL 1.0 s later.
     * A real spreadsheet's or presentation's save takes seconds; a blank's can land inside 1 s on a fast emulator, so
     * the save's write is held [HELD_WRITE_MS] (debug builds only): the case stays the one users meet - edits the save
     * has not written yet when the process ends.
     */
    private fun editLeaveKill(case: Case) {
        Results.name = "lifecycle-${case.tag}"
        val f = Kit.blank(case.kind, "en", case.file)
        // the instrumentation's UiAutomation connects at its first use and stalls the app's main thread for ~1.5 s
        // while it does (engine run 49351602936: the Home key's ON_PAUSE came 135 ms before the planned kill). The Word
        // cases connect it at the start (Ime.select); so do these, so that "1 s after Home" is 1 s after Home
        Kit.shell("echo uiautomation")
        val d = Kit.open(f, "en")                 // never closed: the process ends under it
        d.waitReady()
        Thread.sleep(1_500)
        edit(d, case)
        Kit.waitFor("the edit is in the ${case.noun}", 20_000, 300) { shown(d, case) == TEXT }
        Results.put("editBeforeLeaving", shown(d, case))
        EditorEngine.debugWriteDelayMs = HELD_WRITE_MS
        // the edit drawn: on the CI emulator (software GL) the page's frames after an edit hold the app's main thread
        // 1.5 - 1.9 s each for a few seconds (engine runs 49351602936 / 49373231952: ON_PAUSE came 0.45 - 1.9 s after
        // the Home key, so the planned kill came before the page was even asked for its snapshot). The Word cases
        // leave ~5 s after their last frame; these wait until the main thread answers at once again
        Results.put("mainQuietAfterMs", Kill.mainQuiet(d))
        Kill.prepare(case, f, d)
        val t0 = SystemClock.elapsedRealtime()
        Kit.shell("input keyevent ${case.key}")
        waitUntil(t0 + 1000)
        Kill.at(t0, d)
    }

    /** the edit of a spreadsheet / presentation case: [TEXT] into A1 / the title */
    private fun edit(d: Doc, case: Case) {
        when (case.kind) {
            OfficeKind.CELL -> {
                Life.clip(TEXT)
                d.js("__xrApi.asc_findCell('A1');return 'ok';")
                d.main { it.engine!!.paste() }
            }
            OfficeKind.SLIDE -> {
                val cps = JSONArray(TEXT.codePoints().toArray().toList()).toString()
                d.js("var a=window.__xrApi;return String(a.asc_enterText($cps));")
            }
            else -> throw AssertionError("no edit for ${case.kind}")
        }
    }

    /** what the editor shows of the edit: A1 of the spreadsheet, the current slide's text of the presentation */
    private fun shown(d: Doc, case: Case): String = (
        when (case.kind) {
            OfficeKind.CELL -> d.js("var ws=__xrApi.wbModel.getActiveWs();return String(ws.getRange2('A1').getValue()||'');")
            else -> d.js(SLIDE_TEXT)
        } ?: ""
        ).toString().trim()

    /**
     * A blank, the sentence typed through the test keyboard, then the leave of [case] (Home or Overview) at t0 - taken
     * BEFORE the key is injected, so every planned delay is at most what it says - then [end], which kills.
     */
    private fun typeLeaveKill(case: Case, end: (Doc, Long) -> Unit) {
        Results.name = "lifecycle-${case.tag}"
        val f = Kit.blank(OfficeKind.WORD, "en", case.file)
        Ime.select()
        val d = Kit.open(f, "en")                 // never closed: the process ends under it
        d.waitReady()
        Life.focusEditor(d)
        Life.commit(d, case.tag, TEXT)
        Life.waitFirstParagraph(d, TEXT)
        Kill.prepare(case, f, d)
        if (case === KILL_1S) Diag.start(d)
        val t0 = SystemClock.elapsedRealtime()
        Diag.homeWall = System.currentTimeMillis()
        Kit.shell("input keyevent ${case.key}")
        end(d, t0)
    }

    /** the Recents swipe [ms] after Overview opened: the task goes, the process ~16 ms after onDestroy */
    private fun swipeAt(d: Doc, t0: Long, ms: Long) {
        waitUntil(t0 + ms)
        val swipe = SystemClock.elapsedRealtime()
        d.main { it.finishAndRemoveTask() }
        val end = SystemClock.elapsedRealtime() + 5000
        while (SystemClock.elapsedRealtime() < end && !d.main { it.isDestroyed }) Thread.sleep(4)
        Results.put("swipe.destroyedAfterSwipeMs", SystemClock.elapsedRealtime() - swipe)
        Thread.sleep(16)
        Kill.at(t0, d)
    }

    private fun waitUntil(at: Long) {
        while (true) {
            val left = at - SystemClock.elapsedRealtime()
            if (left <= 0) return
            Thread.sleep(minOf(left, 10))
        }
    }

    // -------------------------------------------------------------------------- phase 2: a new process, reopened

    @Test
    fun b1_kill1sTextIsBack() = textIsBack(KILL_1S)

    @Test
    fun b2_swipe300msTextIsBack() = textIsBack(SWIPE_300)

    @Test
    fun b3_swipe1sTextIsBack() = textIsBack(SWIPE_1000)

    @Test
    fun b4_swipe3sTextIsBack() = textIsBack(SWIPE_3000)

    @Test
    fun b5_kill1sSpreadsheetIsBack() = editIsBack(KILL_1S_CELL)

    @Test
    fun b6_kill1sPresentationIsBack() = editIsBack(KILL_1S_SLIDE)

    /** phase 2 of [editLeaveKill]: the reopened editor shows the edit, a save puts it into the file, no snapshot left */
    private fun editIsBack(case: Case) {
        val f = File(Blanks.documents(Kit.app), "${case.file}.${case.kind.extension}")
        assertTrue("phase 1 made $f", f.isFile)
        Results.name = "lifecycle-${case.tag}-after"
        val inFile = fileHolds(f)
        f.copyTo(File(Kit.out, "${case.file}-after-kill.${case.kind.extension}"), overwrite = true)
        Results.put("fileAfterTheKillHoldsTheEdit", inFile)
        Results.put("snapshotsBeforeOpen", Kill.snapshots())
        var onScreen = ""
        var saved = false
        var lines = emptyList<String>()
        var leftAfterSave = emptyList<String>()
        Kit.open(f, "en").use { d ->
            d.waitReady()
            runCatching { Kit.waitFor("the edit on screen", 8_000, 300) { shown(d, case) == TEXT } }
            onScreen = shown(d, case)
            Kit.screenshot("${case.tag}-reopened")
            lines = d.log()
            Results.put("editorAfterTheKill", onScreen)
            Results.put("openLines", JSONArray(lines.filter { it.contains("snapshot") || it.contains("unsaved") || it.contains("open") || it.contains("restor") }))
            if (onScreen == TEXT) {
                d.save()
                saved = fileHolds(f)
                leftAfterSave = Kill.snapshotsOf(f)
                Results.put("snapshotsAfterSave", Kill.snapshots())
                d.keepFile("${case.file}-after-save.${case.kind.extension}")
            }
        }
        Results.put("fileAfterSaveHoldsTheEdit", saved)
        assertEquals(
            "${case.what}: the editor opened on the ${case.noun} again shows the edit (file after the kill holds it: $inFile; " +
                "editor: ${lines.filter { it.contains("snapshot") || it.contains("unsaved") || it.contains("restor") }.takeLast(6)})",
            TEXT, onScreen,
        )
        assertTrue("${case.what}: the file after the reopened editor saved holds the edit", saved)
        assertTrue("${case.what}: no snapshot of the ${case.noun} is left once a save put the edit into the file: $leftAfterSave",
            leftAfterSave.isEmpty())
    }

    /** the saved xlsx / pptx holds [TEXT] (its sheet / shared-string / slide parts, tags removed) */
    private fun fileHolds(f: File): Boolean = try {
        java.util.zip.ZipFile(f).use { z ->
            z.entries().toList().map { it.name }.filter {
                it == "xl/sharedStrings.xml" || it.matches(Regex("xl/worksheets/sheet\\d+\\.xml")) ||
                    it.matches(Regex("ppt/slides/slide\\d+\\.xml"))
            }.joinToString(" ") { n -> z.getInputStream(z.getEntry(n)).use { it.readBytes().toString(Charsets.UTF_8) } }
                .replace(Regex("<[^>]*>"), "").contains(TEXT)
        }
    } catch (e: Exception) {
        false
    }

    private fun textIsBack(case: Case) {
        val f = File(Blanks.documents(Kit.app), "${case.file}.docx")
        assertTrue("phase 1 made $f", f.isFile)
        Results.name = "lifecycle-${case.tag}-after"   // a new process: its own results file (phase 1 keeps its own)
        val inFile = Life.docxText(f)
        f.copyTo(File(Kit.out, "${case.file}-after-kill.docx"), overwrite = true)
        Results.put("fileAfterTheKill", inFile)
        Results.put("snapshotsBeforeOpen", Kill.snapshots())
        var onScreen = emptyList<String>()
        var saved = ""
        var lines = emptyList<String>()
        var leftAfterSave = emptyList<String>()
        Kit.open(f, "en").use { d ->
            d.waitReady()
            onScreen = Life.paras(d.jsJson(Doc.WORD_PROBE))
            Kit.screenshot("${case.tag}-reopened")
            lines = d.log()
            Results.put("editorAfterTheKill", JSONArray(onScreen))
            Results.put("openLines", JSONArray(lines.filter { it.contains("snapshot") || it.contains("unsaved") || it.contains("open") || it.contains("restor") }))
            if (onScreen.firstOrNull() == TEXT) {
                // the text is back on screen: a save puts it into the file, and the snapshot is no longer needed
                d.save()
                saved = Life.docxText(f)
                leftAfterSave = Kill.snapshotsOf(f)        // before the close: leaving makes a new one again
                Results.put("snapshotsAfterSave", Kill.snapshots())
                d.keepFile("${case.file}-after-save.docx")
            }
        }
        Results.put("fileAfterSave", saved)
        assertEquals(
            "${case.what}: the editor opened on the document again shows the typed text (file after the kill: '$inFile'; " +
                "editor: ${lines.filter { it.contains("snapshot") || it.contains("unsaved") || it.contains("restor") }.takeLast(6)})",
            TEXT, onScreen.firstOrNull(),
        )
        assertEquals("${case.what}: the file after the reopened editor saved", TEXT, saved)
        assertTrue("${case.what}: no snapshot of the document is left once a save put the text into the file: $leftAfterSave",
            leftAfterSave.isEmpty())
    }

    /** one process-death case: its document, the key that leaves the editor, what the assertion calls it */
    class Case(
        val tag: String,
        val file: String,
        val key: String,
        val what: String,
        val kind: OfficeKind = OfficeKind.WORD,
        val noun: String = "document",
    )

    companion object {
        const val TEXT = "Typed before leaving and kept after the process ended"
        val KILL_1S = Case("kill-1s", "xr-kill-1s", "KEYCODE_HOME", "SIGKILL 1.0 s after Home")
        val SWIPE_300 = Case("swipe-300", "xr-swipe-300", "KEYCODE_APP_SWITCH", "Recents swipe 0.3 s after Overview opened")
        val SWIPE_1000 = Case("swipe-1000", "xr-swipe-1000", "KEYCODE_APP_SWITCH", "Recents swipe 1 s after Overview opened")
        val SWIPE_3000 = Case("swipe-3000", "xr-swipe-3000", "KEYCODE_APP_SWITCH", "Recents swipe 3 s after Overview opened")
        val KILL_1S_CELL = Case("kill-1s-cell", "xr-kill-1s-cell", "KEYCODE_HOME", "spreadsheet: SIGKILL 1.0 s after Home",
            OfficeKind.CELL, "spreadsheet")
        val KILL_1S_SLIDE = Case("kill-1s-slide", "xr-kill-1s-slide", "KEYCODE_HOME", "presentation: SIGKILL 1.0 s after Home",
            OfficeKind.SLIDE, "presentation")

        /** the save's write held this long in the spreadsheet / presentation cases (debug hook): it cannot land before the kill */
        const val HELD_WRITE_MS = 4_000L

        /** the current slide's text (every shape with text) */
        const val SLIDE_TEXT = "var ld=__xrApi.WordControl.m_oLogicDocument,s=ld.GetCurrentSlide(),o=[];" +
            "if(s&&s.cSld)s.cSld.spTree.forEach(function(sp){try{var c=sp.getDocContent&&sp.getDocContent();" +
            "if(c&&c.GetText)o.push(String(c.GetText()));}catch(e){}});return o.join('\\n');"
    }
}

/** The measurements of a phase-1 run, written before the SIGKILL ends it. */
object Kill {
    private var file: File? = null
    private var stamp: Pair<Long, Long>? = null
    private var from = 0
    private var name = ""

    fun prepare(case: LifecycleKillTest.Case, f: File, d: Doc) {
        file = f
        name = case.file
        stamp = f.lastModified() to f.length()
        from = d.log().size
        Results.put("case", case.what)
    }

    /** records what a SIGKILL right now leaves (the file is replaced by a rename: what it holds now is on disk) */
    fun at(t0: Long, d: Doc) {
        val f = file!!
        val now = SystemClock.elapsedRealtime() - t0
        val atKill = File(Kit.out, "$name-at-kill.docx")
        f.copyTo(atKill, overwrite = true)
        val lines = runCatching { d.log().drop(from) }.getOrDefault(emptyList())
        Results.put("fileChanged", (f.lastModified() to f.length()) != stamp)
        Results.put("fileAtKill", try { Life.docxText(atKill) } catch (e: Exception) { "unreadable: $e" })
        Results.put("snapshotsAtKill", snapshots())
        Results.put("snapshotHoldsTheText", snapshotHolds(f, LifecycleKillTest.TEXT.split(' ')))
        Results.put("linesBeforeTheKill", JSONArray(lines.filter { it.contains("sav") || it.contains("snapshot") || it.contains("closing") }))
        Results.put("killedAtMs", now)
        Log.i(Kit.TAG, "$name: SIGKILL ${now} ms after leaving; editor: $lines")
        Process.killProcess(Process.myPid())
        Thread.sleep(5000)                         // never reached
    }

    /** the unsaved-edits snapshots on disk (EditorEngine: files/xr-recovery/<id>/meta.json), for the record */
    fun snapshots(): JSONArray {
        val out = JSONArray()
        val root = File(Kit.app.filesDir, "xr-recovery")
        root.listFiles()?.forEach { dir ->
            val meta = File(dir, "meta.json")
            out.put(
                JSONObject().put("dir", dir.name)
                    .put("meta", if (meta.isFile) runCatching { JSONObject(meta.readText()) }.getOrNull() ?: meta.readText() else JSONObject.NULL)
                    .put("files", JSONArray(dir.walkTopDown().filter { it.isFile }.map { "${it.relativeTo(dir)} ${it.length()}" }.toList())),
            )
        }
        return out
    }

    /** the snapshot folders whose meta names [f] (complete ones: the meta is written last) */
    fun snapshotsOf(f: File): List<String> {
        val root = File(Kit.app.filesDir, "xr-recovery")
        return root.listFiles()?.filter { dir ->
            val meta = File(dir, "meta.json")
            val text = if (meta.isFile) runCatching { meta.readText() }.getOrDefault("") else ""
            text.contains(f.absolutePath.replace("/", "\\/")) || text.contains(f.absolutePath)
        }?.map { it.name } ?: emptyList()
    }

    /**
     * The snapshot of [f] on disk holds every one of [words]: the editor's own document bytes (Editor.bin) keep their
     * text as UTF-16LE strings (sdkjs CMemory.WriteString2), so each word is searched for in that form.
     */
    fun snapshotHolds(f: File, words: List<String>): Boolean {
        val root = File(Kit.app.filesDir, "xr-recovery")
        for (name in snapshotsOf(f)) {
            val dir = File(root, name)
            val meta = runCatching { JSONObject(File(dir, "meta.json").readText()) }.getOrNull() ?: continue
            val bin = File(dir, meta.optString("bin"))
            if (!bin.isFile) continue
            val bytes = bin.readBytes()
            if (words.all { indexOf(bytes, it.toByteArray(Charsets.UTF_16LE)) >= 0 }) return true
        }
        return false
    }

    private fun indexOf(hay: ByteArray, needle: ByteArray): Int {
        if (needle.isEmpty()) return 0
        outer@ for (i in 0..hay.size - needle.size) {
            for (j in needle.indices) if (hay[i + j] != needle[j]) continue@outer
            return i
        }
        return -1
    }

    /**
     * Waits (at most 30 s) until the app's main thread answers a posted task within 50 ms four times in a row, 250 ms
     * apart (no frame of the page holds it); returns the ms waited.
     */
    fun mainQuiet(d: Doc): Long {
        val t0 = SystemClock.elapsedRealtime()
        Thread.sleep(2_000)
        var quiet = 0
        while (quiet < 4 && SystemClock.elapsedRealtime() - t0 < 30_000) {
            val a = SystemClock.elapsedRealtime()
            d.main { }
            quiet = if (SystemClock.elapsedRealtime() - a <= 50) quiet + 1 else 0
            Thread.sleep(250)
        }
        return SystemClock.elapsedRealtime() - t0
    }

    /** waits up to [ms] for a snapshot of [f]; the ms after [t0] when it was first seen, -1 when none came */
    fun waitSnapshot(f: File, t0: Long, ms: Long): Long {
        val end = SystemClock.elapsedRealtime() + ms
        while (SystemClock.elapsedRealtime() < end) {
            if (snapshotsOf(f).isNotEmpty()) return SystemClock.elapsedRealtime() - t0
            Thread.sleep(10)
        }
        return -1
    }
}

/** DIAGNOSTIC (diag/f-002-r8, never merged): page-side and app-main-thread timeline around Home. */
object Diag {
    @Volatile var homeWall = 0L
    @Volatile private var on = false
    val uiLags = StringBuilder()
    private const val REC = "var W=window;if(W.__xrDiagRec)return 'again';var R=W.__xrDiagRec=[];" +
        "function E(s){var n=Date.now();R.push(n+' '+s);try{console.error('xrdiag '+n+' '+s);}catch(e){}}" +
        "['visibilitychange','pagehide','pageshow','freeze','resume'].forEach(function(n){document.addEventListener(n,function(){E('ev '+n+' '+document.visibilityState);},true);});" +
        "['blur','focus','resize','focusout','compositionend'].forEach(function(n){W.addEventListener(n,function(ev){var t=ev&&ev.target;E('ev '+n+(t&&t.id?' #'+t.id:''));},true);});" +
        "try{var P=W.parent;['blur','resize'].forEach(function(n){P.addEventListener(n,function(){E('parent '+n);},true);});" +
        "P.document.addEventListener('visibilitychange',function(){E('parent vis '+P.document.visibilityState);},true);}catch(e){}" +
        "var last=Date.now();(function hb(){var n=Date.now();if(n-last>100)E('gap '+(n-last)+' since '+last);last=n;setTimeout(hb,20);})();" +
        "function wrap(o,k,l){if(!o||typeof o[k]!=='function')return;var f=o[k];o[k]=function(){var s=Date.now();try{return f.apply(this,arguments);}finally{var d=Date.now()-s;if(d>=20)E(l+' '+d+'ms from '+s);}};}" +
        "var a=W.__xrApi;wrap(a,'asc_nativeGetFile3','getFile3');" +
        "var wc=a&&a.WordControl;wrap(wc,'OnResize','OnResize');wrap(wc,'OnPaint','OnPaint');wrap(wc,'OnScroll','OnScroll');" +
        "var ld=wc&&wc.m_oLogicDocument;wrap(ld,'Recalculate','Recalculate');wrap(ld,'Document_UpdateInterfaceState','UpdIface');" +
        "wrap(ld,'Document_UpdateSelectionState','UpdSel');wrap(wc&&wc.m_oDrawingDocument,'OnEndRecalculate','OnEndRecalc');" +
        "var s=W.__xrSnapshot;if(s)W.__xrSnapshot=function(){var st=Date.now();E('snap enter');var r=s.apply(this,arguments);E('snap exit '+(Date.now()-st)+'ms '+r);return r;};" +
        "var sv=W.DesktopOfflineAppDocumentStartSave;if(sv)W.DesktopOfflineAppDocumentStartSave=function(){var st=Date.now();E('save enter');try{return sv.apply(this,arguments);}finally{E('save exit '+(Date.now()-st)+'ms');}};" +
        "E('installed');return 'ok';"

    fun start(d: Doc) {
        Log.i(Kit.TAG, "xrdiag-install ${d.js(REC)}")
        on = true
        val h = android.os.Handler(android.os.Looper.getMainLooper())
        Thread {
            while (on) {
                val a = SystemClock.elapsedRealtime()
                val w = System.currentTimeMillis()
                val latch = java.util.concurrent.CountDownLatch(1)
                h.post { latch.countDown() }
                latch.await(10, java.util.concurrent.TimeUnit.SECONDS)
                val lag = SystemClock.elapsedRealtime() - a
                if (lag > 80) synchronized(uiLags) { uiLags.append("$w+$lag ") }
                Thread.sleep(20)
            }
        }.start()
    }

    fun stop() { on = false }
}
