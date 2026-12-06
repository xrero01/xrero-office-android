package com.xrero.office.engine

import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.xrero.office.bridge.WebViewSupport
import com.xrero.office.editor.Blanks
import com.xrero.office.editor.OfficeKind
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * F-002 "kill 1 s after Home" (stress run 47579804359: 39 of 39 words lost), end to end, in TWO instrumentation runs
 * (scripts/engine/run-engine-tests.sh):
 *  1. [a_typeThenHomeThenTheProcessEnds]: types a sentence, presses Home and returns 1 s later - the end of the
 *     instrumentation force-stops the app process ("finished inst"; the script force-stops it again in case), so the
 *     process ends ~1 s after Home with no further chance to save, as the low-memory killer would;
 *  2. [b_afterTheProcessEndedTheTextIsBack]: a new process - the file holds the sentence, and the editor opened on
 *     it again shows it (the way back after the process ended: the activity's intent names the file).
 */
@RunWith(AndroidJUnit4::class)
class LifecycleKillTest {

    private val support by lazy { WebViewSupport.check(Kit.app) }

    @Before
    fun webViewCanRunTheEditor() {
        assumeTrue("editor needs ${WebViewSupport.MIN_MAJOR}+: ${support.describe()}", support.usable)
    }

    @Test
    fun a_typeThenHomeThenTheProcessEnds() {
        Results.name = "lifecycle-kill"
        val f = Kit.blank(OfficeKind.WORD, "en", NAME)
        Ime.select()
        val d = Kit.open(f, "en")                 // never closed: the process ends under it
        d.waitReady()
        Life.focusEditor(d)
        Life.commit(d, "kill-1s", TEXT)
        Life.waitFirstParagraph(d, TEXT)
        val from = d.log().size
        val stamp0 = f.lastModified() to f.length()
        Kit.shell("input keyevent KEYCODE_HOME")
        val t0 = SystemClock.elapsedRealtime()
        // measured, not asserted: when the document file changed after Home, and what a kill at exactly 1.0 s would
        // leave (the write is a rename over the old file - atomic, so a copy taken now is what the disk holds)
        var changedAfterMs = -1L
        while (SystemClock.elapsedRealtime() - t0 < KILL_AFTER_MS) {
            if (changedAfterMs < 0 && (f.lastModified() to f.length()) != stamp0) changedAfterMs = SystemClock.elapsedRealtime() - t0
            Thread.sleep(20)
        }
        val at1s = File(Kit.out, "$NAME-at-1s.docx")
        f.copyTo(at1s, overwrite = true)
        Results.put("kill1s.fileChangedAfterHomeMs", changedAfterMs)
        Results.put("kill1s.fileAt1s", try { Life.docxText(at1s) } catch (e: Exception) { "unreadable: $e" })
        val lines = d.log().drop(from)
        Results.put("kill1s.linesBeforeTheKill", JSONArray(lines.filter { it.contains("save") }))
        Results.put("kill1s.writtenBeforeTheKill", lines.any { it.startsWith("saved to the document:") })
        Log.i(Kit.TAG, "kill-1s: ${SystemClock.elapsedRealtime() - t0} ms after Home, the process ends now; editor: $lines")
        val left = KILL_AFTER_MS - (SystemClock.elapsedRealtime() - t0)
        if (left > 0) Thread.sleep(left)
    }

    @Test
    fun b_afterTheProcessEndedTheTextIsBack() {
        val f = File(Blanks.documents(Kit.app), "$NAME.docx")
        assertTrue("phase 1 made $f", f.isFile)
        Results.name = "lifecycle-kill-after"       // a new process: its own results file (phase 1 keeps its own)
        val inFile = Life.docxText(f)
        f.copyTo(File(Kit.out, "$NAME-after-kill.docx"), overwrite = true)
        Results.put("kill1s.fileAfterTheKill", inFile)
        var onScreen = emptyList<String>()
        Kit.open(f, "en").use { d ->
            d.waitReady()
            onScreen = Life.paras(d.jsJson(Doc.WORD_PROBE))
            Kit.screenshot("kill-1s-reopened")
        }
        Results.put("kill1s.editorAfterTheKill", JSONArray(onScreen))
        assertEquals("the file after the process ended 1 s after Home", TEXT, inFile)
        assertEquals("the editor reopened after the process ended", TEXT, onScreen.firstOrNull())
    }

    companion object {
        const val NAME = "xr-kill-1s"
        const val TEXT = "Typed before Home and kept after the process ended"
        /** the stress run's "kill 1 s after Home" */
        const val KILL_AFTER_MS = 1000L
    }
}
