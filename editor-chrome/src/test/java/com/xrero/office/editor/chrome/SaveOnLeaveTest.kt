package com.xrero.office.editor.chrome

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.xrero.office.editor.chrome.bridge.CopyNoticeText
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
 * without saving. A slow save shows "Still saving": Keep waiting / Share a copy / Leave now. A save that went to a
 * copy (the original refused the write) says so BEFORE leaving: Show in Files / OK.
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

    private fun waitPast() {
        org.robolectric.shadows.ShadowLooper.idleMainLooper(EditorChromeSession.CLOSE_WAIT_MS + 1, java.util.concurrent.TimeUnit.MILLISECONDS)
        rule.waitForIdle()
    }

    @Test fun no_answer_within_the_wait_shows_still_saving_not_couldnt_save() {
        val c = rule.chrome(DocKind.WORD)
        c.bridge.holdSaves = true
        rule.runOnIdle { c.session.close { c.host.leave() } }
        rule.waitForIdle()
        waitPast()
        val p = c.session.saveProblem
        assertNotNull(p)
        assertNull("a timeout, not a known failure", p!!.failed)
        assertTrue(c.host.log.isEmpty())
        // the slow variant: its own title and buttons - nothing says the save failed or that leaving drops the edits
        tag("xr-save-slow").assertIsDisplayed()
        rule.onNodeWithText("Still saving").assertIsDisplayed()
        rule.onNodeWithText("Couldn't save").assertDoesNotExist()
        tag("xr-save-wait").assertIsDisplayed()
        tag("xr-save-share-copy").assertIsDisplayed()
        tag("xr-save-leave-now").assertIsDisplayed()
        tag("xr-save-retry").assertDoesNotExist()
        tag("xr-save-leave").assertDoesNotExist()
        // the slow save then ends well: the editor leaves, as the user asked
        rule.runOnIdle { assertTrue(c.bridge.finishSave(SaveOutcome.Saved)) }
        rule.waitForIdle()
        assertEquals(listOf("leave"), c.host.log)
    }

    @Test fun keep_waiting_closes_the_dialog_and_the_save_still_leaves_without_a_second_save() {
        val c = rule.chrome(DocKind.WORD)
        c.bridge.holdSaves = true
        rule.runOnIdle { c.session.close { c.host.leave() } }
        rule.waitForIdle()
        waitPast()
        tag("xr-save-wait").performClick()
        rule.waitForIdle()
        assertNull("the dialog closed", c.session.saveProblem)
        tag("xr-save-slow").assertDoesNotExist()
        assertEquals("Keep waiting starts no second save", 1, c.bridge.saveRequests.size)
        // Back while still waiting asks again at once (no new save)
        rule.runOnIdle { c.session.close { c.host.leave() } }
        rule.waitForIdle()
        tag("xr-save-slow").assertIsDisplayed()
        tag("xr-save-wait").performClick()
        rule.waitForIdle()
        assertEquals(1, c.bridge.saveRequests.size)
        rule.runOnIdle { assertTrue(c.bridge.finishSave(SaveOutcome.Saved)) }
        rule.waitForIdle()
        assertEquals(listOf("leave"), c.host.log)
    }

    @Test fun keep_waiting_then_a_failure_shows_couldnt_save() {
        val c = rule.chrome(DocKind.WORD)
        c.bridge.holdSaves = true
        rule.runOnIdle { c.session.close { c.host.leave() } }
        rule.waitForIdle()
        waitPast()
        tag("xr-save-wait").performClick()
        rule.waitForIdle()
        rule.runOnIdle { assertTrue(c.bridge.finishSave(SaveOutcome.Failed("x2t"))) }
        rule.waitForIdle()
        assertEquals("x2t", c.session.saveProblem?.failed)
        tag("xr-save-problem").assertIsDisplayed()
        rule.onNodeWithText("Couldn't save").assertIsDisplayed()
        assertTrue(c.host.log.isEmpty())
    }

    @Test fun leave_now_leaves_while_the_save_goes_on() {
        val c = rule.chrome(DocKind.WORD)
        c.bridge.holdSaves = true
        rule.runOnIdle { c.session.close { c.host.leave() } }
        rule.waitForIdle()
        waitPast()
        tag("xr-save-leave-now").performClick()
        rule.waitForIdle()
        assertEquals(listOf("leave"), c.host.log)
        assertTrue(c.bridge.callsTo("__xrExport").isEmpty())
        assertTrue(c.bridge.callsTo("XreroHost.log").any { it.contains("left while the save still runs") })
    }

    private val notice = CopyNoticeText("Couldn't save to the original", "Your changes are saved in a copy in Xrero Office.", "Letter 2.docx")

    @Test fun a_save_that_went_to_a_copy_says_so_before_leaving_then_ok_leaves() {
        val c = rule.chrome(DocKind.WORD)
        c.bridge.saveOutcomes += SaveOutcome.SavedElsewhere(notice)
        rule.runOnIdle { c.session.close { c.host.leave() } }
        rule.waitForIdle()
        assertTrue("not gone before the user was told where the edits are: ${c.host.log}", c.host.log.isEmpty())
        assertTrue(c.session.leavingInProgress)
        tag("xr-copy-notice").assertIsDisplayed()
        rule.onNodeWithText("Couldn't save to the original").assertIsDisplayed()
        rule.onNodeWithText("Your changes are saved in a copy in Xrero Office.").assertIsDisplayed()
        tag("xr-copy-notice-name").assertIsDisplayed()
        tag("xr-copy-notice-ok").performClick()
        rule.waitForIdle()
        assertEquals(listOf("leave"), c.host.log)
        assertNull(c.session.copyNotice)
        assertEquals("one save", 1, c.bridge.saveRequests.size)
    }

    @Test fun show_in_files_opens_the_folder_then_leaves() {
        val c = rule.chrome(DocKind.WORD)
        c.bridge.saveOutcomes += SaveOutcome.SavedElsewhere(notice)
        rule.runOnIdle { c.session.close { c.host.leave() } }
        rule.waitForIdle()
        tag("xr-copy-notice-files").performClick()
        rule.waitForIdle()
        assertEquals(listOf("files", "leave"), c.host.log)
    }

    @Test fun back_over_the_copy_notice_is_ok() {
        val c = rule.chrome(DocKind.CELL)
        c.bridge.saveOutcomes += SaveOutcome.SavedElsewhere(notice)
        rule.runOnIdle { c.session.close { c.host.leave() } }
        rule.waitForIdle()
        rule.runOnIdle { c.session.close { c.host.leave() } }
        rule.waitForIdle()
        assertEquals(listOf("leave"), c.host.log)
        assertEquals("Back over the notice saves nothing more", 1, c.bridge.saveRequests.size)
    }

    @Test fun a_copy_already_told_leaves_at_once() {
        val c = rule.chrome(DocKind.WORD)
        c.bridge.saveOutcomes += SaveOutcome.SavedElsewhere(null)
        rule.runOnIdle { c.session.close { c.host.leave() } }
        rule.waitForIdle()
        assertEquals(listOf("leave"), c.host.log)
        tag("xr-copy-notice").assertDoesNotExist()
    }
}
