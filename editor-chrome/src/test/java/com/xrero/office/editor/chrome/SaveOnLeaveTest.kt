package com.xrero.office.editor.chrome

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.xrero.office.editor.chrome.bridge.SaveOutcome
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Review finding "save on leave": Back leaves the editor only when the document on disk holds what the editor holds
 * (Saved / Unmodified). A failed save keeps the editor open with "Couldn't save": Try again / Share a copy / Leave
 * without saving.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xhdpi")
class SaveOnLeaveTest {
    @get:Rule val rule = createComposeRule()

    private fun tag(t: String) = rule.onNodeWithTag(t, useUnmergedTree = true)

    @Test fun saved_leaves() {
        val c = rule.chrome(DocKind.WORD)
        c.bridge.saveOutcomes += SaveOutcome.Saved
        rule.runOnIdle { c.session.close { c.host.leave() } }
        rule.waitForIdle()
        assertEquals(listOf("leave"), c.host.log)
        assertEquals(listOf(true), c.bridge.saveRequests)       // saved only if changed
    }

    @Test fun unmodified_leaves() {
        val c = rule.chrome(DocKind.CELL)
        c.bridge.saveOutcomes += SaveOutcome.Unmodified
        rule.runOnIdle { c.session.close { c.host.leave() } }
        rule.waitForIdle()
        assertEquals(listOf("leave"), c.host.log)
    }

    @Test fun a_failed_save_keeps_the_editor_open_with_the_dialog_then_try_again_leaves() {
        val c = rule.chrome(DocKind.WORD)
        c.bridge.saveOutcomes += SaveOutcome.Failed("the folder takes no new file")
        rule.runOnIdle { c.session.close { c.host.leave() } }
        rule.waitForIdle()
        assertTrue("no leave after a failed save: ${c.host.log}", c.host.log.isEmpty())
        assertEquals("the folder takes no new file", c.session.saveProblem?.failed)
        tag("xr-save-problem").assertIsDisplayed()
        rule.onNodeWithText("Couldn't save").assertIsDisplayed()
        tag("xr-save-share-copy").assertIsDisplayed()

        c.bridge.saveOutcomes += SaveOutcome.Saved
        tag("xr-save-retry").performClick()
        rule.waitForIdle()
        assertEquals(listOf("leave"), c.host.log)
        assertNull(c.session.saveProblem)
        assertEquals(listOf(true, true), c.bridge.saveRequests)
    }

    @Test fun leave_without_saving_is_the_users_choice() {
        val c = rule.chrome(DocKind.WORD)
        c.bridge.saveOutcomes += SaveOutcome.Failed("x2t")
        rule.runOnIdle { c.session.close { c.host.leave() } }
        rule.waitForIdle()
        tag("xr-save-leave").performClick()
        rule.waitForIdle()
        assertEquals(listOf("leave"), c.host.log)
    }

    @Test fun share_a_copy_exports_what_is_on_screen_and_stays() {
        val c = rule.chrome(DocKind.WORD)
        c.bridge.saveOutcomes += SaveOutcome.Failed("x2t")
        rule.runOnIdle { c.session.close { c.host.leave() } }
        rule.waitForIdle()
        tag("xr-save-share-copy").performClick()
        rule.waitForIdle()
        assertTrue(c.bridge.callsTo("__xrExport").single().contains("'docx'"))
        assertTrue("still open: ${c.host.log}", c.host.log.isEmpty())
    }

    @Test fun a_save_still_running_holds_back_and_a_second_back_does_not_start_another() {
        val c = rule.chrome(DocKind.WORD)
        c.bridge.holdSaves = true
        rule.runOnIdle { c.session.close { c.host.leave() } }
        rule.runOnIdle { c.session.close { c.host.leave() } }
        rule.waitForIdle()
        assertEquals("one save for two Backs", 1, c.bridge.saveRequests.size)
        assertTrue(c.host.log.isEmpty())
        rule.runOnIdle { assertTrue(c.bridge.finishSave(SaveOutcome.Saved)) }
        rule.waitForIdle()
        assertEquals(listOf("leave"), c.host.log)
    }

    @Test fun no_answer_within_the_wait_shows_the_dialog_without_a_reason() {
        val c = rule.chrome(DocKind.WORD)
        c.bridge.holdSaves = true
        rule.runOnIdle { c.session.close { c.host.leave() } }
        rule.waitForIdle()
        org.robolectric.shadows.ShadowLooper.idleMainLooper(EditorChromeSession.CLOSE_WAIT_MS + 1, java.util.concurrent.TimeUnit.MILLISECONDS)
        rule.waitForIdle()
        val p = c.session.saveProblem
        assertNotNull(p)
        assertNull("a timeout, not a known failure", p!!.failed)
        assertTrue(c.host.log.isEmpty())
        // the slow save then ends well: the editor leaves, as the user asked
        rule.runOnIdle { assertTrue(c.bridge.finishSave(SaveOutcome.Saved)) }
        rule.waitForIdle()
        assertEquals(listOf("leave"), c.host.log)
    }
}
