package com.xrero.office.editor.chrome

import com.xrero.office.editor.chrome.bridge.SaveOutcome
import com.xrero.office.editor.chrome.pdf.PdfToolModel
import com.xrero.office.editor.chrome.testing.FakeEditorBridge
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.lang.ref.WeakReference

/**
 * Stress leaks (API 36, run 47776422829, 200 open / close cycles): at every sample the app still held 2-3 CLOSED editor
 * activities. Every Back goes close -> saveThen -> armSlowSave, which posted the "Still saving" check on the main
 * thread for [EditorChromeSession.CLOSE_WAIT_MS] (20 s) and never took it back when the save answered: the main
 * thread's queue held that check -> this session -> its bridge (EngineEditorBridge -> EditorEngine -> the activity)
 * for 20 s after every Back. A session whose close has ended (the save answered, the editor left) must not be kept by
 * anything of its own - here nothing else refers to it, so it must be collectable at once.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SessionReleaseTest {

    /** a Word editor's session closed by Back; [after] runs once the save answered (the editor may stay open) */
    private fun closedSession(outcome: SaveOutcome, after: (EditorChromeSession) -> Unit = {}): Pair<WeakReference<EditorChromeSession>, List<String>> {
        val bridge = FakeEditorBridge().apply { saveOutcomes += outcome }
        val s = EditorChromeSession(
            bridge = bridge, kind = DocKind.WORD, fileName = "Letter.docx", lang = "en", reading = ReadingModel.OFF,
            readingMemory = null, fileId = null, pdfModel = PdfToolModel(null),
        )
        val log = ArrayList<String>()
        s.close { log += "leave" }
        ShadowLooper.idleMainLooper()                // what the close posted for now runs (nothing of it waits 20 s)
        after(s)
        ShadowLooper.idleMainLooper()
        return WeakReference(s) to log
    }

    /** forced GCs until [ref] is cleared (true) or about 2 s went by (false: something still refers to it) */
    private fun collected(ref: WeakReference<*>): Boolean {
        repeat(40) {
            System.gc()
            System.runFinalization()
            if (ref.get() == null) return true
            Thread.sleep(50)
        }
        return false
    }

    @Test
    fun aBackThatSavedLeavesNothingThatKeepsTheClosedSession() {
        val (ref, log) = closedSession(SaveOutcome.Saved)
        assertEquals("Back saved, then left", listOf("leave"), log)
        assertTrue(
            "the closed editor's session is kept alive after its Back saved and left (the 'Still saving' check of " +
                "${EditorChromeSession.CLOSE_WAIT_MS / 1000} s still queued on the main thread holds it)",
            collected(ref),
        )
    }

    @Test
    fun aBackWithNothingToSaveLeavesNothingThatKeepsTheClosedSession() {
        val (ref, log) = closedSession(SaveOutcome.Unmodified)
        assertEquals(listOf("leave"), log)
        assertTrue("the closed editor's session is kept alive after a Back with nothing to save", collected(ref))
    }

    @Test
    fun leavingWithoutSavingAfterAFailedSaveLeavesNothingThatKeepsTheSession() {
        val (ref, log) = closedSession(SaveOutcome.Failed("the folder takes no new file")) { s ->
            assertEquals("a failed save keeps the editor open with its dialog", "the folder takes no new file", s.saveProblem?.failed)
            s.leaveWithoutSaving()
        }
        assertEquals("the user's choice: leave", listOf("leave"), log)
        assertTrue("the closed editor's session is kept alive after Leave without saving", collected(ref))
    }
}
