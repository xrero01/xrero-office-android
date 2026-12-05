package com.xrero.office.editor.chrome

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import com.xrero.office.editor.chrome.bridge.EditorState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

/** The top bar and the ⋮ menu send the right hook and show the editor's state (phone unless said otherwise). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xhdpi")
class TopBarAndMenuTest {
    @get:Rule val rule = createComposeRule()

    private fun tag(t: String) = rule.onNodeWithTag(t, useUnmergedTree = true)
    private fun absent(t: String) = assertEquals("$t should not be shown", 0, rule.onAllNodesWithTag(t, useUnmergedTree = true).fetchSemanticsNodes().size)

    @Test fun undo_follows_canUndo_and_sends_xrUndo() {
        val c = rule.chrome(DocKind.WORD)
        tag("xr-bar-undo").assertIsNotEnabled()
        c.bridge.diff("""{"canUndo":true}""")
        rule.waitForIdle()
        tag("xr-bar-undo").assertIsEnabled().performClick()
        assertEquals(listOf("return window.__xrUndo ? __xrUndo(false) : 'no editor';"), c.bridge.callsTo("__xrUndo"))
    }

    @Test fun status_line_opening_edited_saving_saved() {
        val c = rule.chrome(DocKind.WORD, ready = false)
        rule.onNodeWithText("Opening…").assertIsDisplayed()
        c.bridge.event("ready"); rule.waitForIdle()
        absent("xr-bar-status")
        c.bridge.diff("""{"saved":false,"modified":true}"""); rule.waitForIdle()
        rule.onNodeWithText("Edited").assertIsDisplayed()
        c.bridge.event("log", "save start docx"); rule.waitForIdle()
        rule.onNodeWithText("Saving…").assertIsDisplayed()
        c.bridge.event("saved", "2048"); c.bridge.diff("""{"saved":true}"""); rule.waitForIdle()
        rule.onNodeWithText("Saved").assertIsDisplayed()
    }

    @Test fun title_shows_the_base_name() {
        rule.chrome(DocKind.WORD, fileName = "تقرير الربع الرابع.docx")
        rule.onNodeWithText("تقرير الربع الرابع").assertIsDisplayed()
    }

    @Test fun phone_has_redo_in_the_menu_not_the_bar() {
        val c = rule.chrome(DocKind.WORD)
        absent("xr-bar-redo")
        tag("xr-bar-more").performClick()
        tag("xr-bar-redo").assertIsNotEnabled()
        c.bridge.diff("""{"canRedo":true}""")           // the open menu follows the state
        rule.waitForIdle()
        tag("xr-bar-redo").assertIsEnabled().performClick()
        assertTrue(c.bridge.calls.contains("return window.__xrUndo ? __xrUndo(true) : 'no editor';"))
    }

    @Config(qualifiers = "w1280dp-h800dp-mdpi")
    @Test fun tablet_has_redo_in_the_bar() {
        val c = rule.chrome(DocKind.WORD, state = EditorState(canRedo = true))
        tag("xr-bar-redo").assertIsEnabled().performClick()
        assertTrue(c.bridge.calls.contains("return window.__xrUndo ? __xrUndo(true) : 'no editor';"))
    }

    @Test fun aa_is_word_only_and_commits_composition_first() {
        val c = rule.chrome(DocKind.WORD)
        tag("xr-bar-format").performClick()
        rule.waitForIdle()
        assertEquals("return window.__xrEndComposition ? __xrEndComposition() : 'no editor';", c.bridge.calls.first())
        assertEquals(1, c.bridge.keyboardHidden)
        tag("xr-fmt").assertIsDisplayed()
    }

    @Test fun no_aa_for_sheets() { rule.chrome(DocKind.CELL); absent("xr-bar-format") }
    @Test fun no_aa_for_slides() { rule.chrome(DocKind.SLIDE); absent("xr-bar-format") }
    @Test fun no_aa_for_pdf() { rule.chrome(DocKind.PDF); absent("xr-bar-format") }

    @Test fun present_is_slides_only() {
        rule.chrome(DocKind.SLIDE)
        tag("xr-bar-present").assertIsDisplayed()
    }

    @Test fun menu_find_save_all_tools_about_account() {
        val c = rule.chrome(DocKind.WORD)
        tag("xr-bar-more").performClick(); tag("xr-menu-find").performClick()
        assertTrue(c.bridge.calls.contains("return window.__xrFind ? __xrFind() : 'no find';"))
        tag("xr-bar-more").performClick(); tag("xr-bar-save").performClick()
        assertTrue(c.bridge.calls.any { it.startsWith("var a=window.__xrApi;if(a&&a.asc_Save)") })
        tag("xr-bar-more").performClick(); tag("xr-menu-alltools").performClick()
        assertTrue(c.bridge.calls.contains("return window.__xrAllTools ? __xrAllTools() : 'no all tools';"))
        tag("xr-bar-more").performClick(); tag("xr-menu-about").performClick()
        tag("xr-bar-more").performClick(); tag("xr-nav-account").performClick()
        assertEquals(listOf("about", "account"), c.host.log)
    }

    @Test fun share_saves_first() {
        val c = rule.chrome(DocKind.CELL)
        tag("xr-bar-more").performClick(); tag("xr-nav-share").performClick()
        assertEquals(listOf(false), c.bridge.saveRequests)
        assertEquals(listOf("share"), c.host.log)
    }

    @Test fun export_lists_exactly_what_x2t_writes() {
        val expected = mapOf(DocKind.WORD to listOf("docx", "odt", "rtf"))
        val c = rule.chrome(DocKind.WORD)
        tag("xr-bar-more").performClick(); tag("xr-menu-export").performClick()
        for (ext in expected.getValue(DocKind.WORD)) tag("xr-export-$ext").assertIsDisplayed()
        rule.onNodeWithText("Document (\u2066.docx\u2069)").assertIsDisplayed()
        for (bad in listOf("pdf", "txt", "csv", "ods", "dotx", "ott")) absent("xr-export-$bad")
        tag("xr-export-odt").performClick()
        assertTrue(c.bridge.calls.contains("return window.__xrExport ? __xrExport('odt') : 'no export';"))
        tag("xr-exporting").assertIsDisplayed()
        c.bridge.event("export", "/cache/xr-export/Letter.odt"); rule.waitForIdle()
        absent("xr-exporting")
    }

    @Test fun pdf_has_no_export_entry() {
        rule.chrome(DocKind.PDF)
        tag("xr-bar-more").performClick()
        absent("xr-menu-export")
        tag("xr-menu-find").assertIsDisplayed()
    }

    @Test fun export_failure_says_so() {
        val c = rule.chrome(DocKind.SLIDE)
        tag("xr-bar-more").performClick(); tag("xr-menu-export").performClick(); tag("xr-export-pptx").performClick()
        rule.mainClock.autoAdvance = false                  // the snackbar goes on a timer: drive the clock by hand
        c.bridge.event("export-failed", "x2t")
        rule.mainClock.advanceTimeBy(500)
        rule.onNodeWithText("Couldn't export").assertIsDisplayed()
    }

    @Test fun document_info_sheet() {
        val c = rule.chrome(DocKind.WORD)
        tag("xr-bar-more").performClick(); tag("xr-menu-info").performClick()
        assertTrue(c.bridge.calls.contains("return window.__xrDocInfo ? __xrDocInfo() : 'no doc info';"))
        tag("xr-docinfo-counting").assertIsDisplayed()
        c.bridge.event("docinfo", """{"pages":3,"words":1250,"chars":6000,"charsSpaces":7200,"paragraphs":40}""")
        rule.waitForIdle()
        rule.onNodeWithText("1,250").assertIsDisplayed()
        rule.onNodeWithText("Words").assertIsDisplayed()
        rule.onNodeWithText("Xrero Office").assertIsDisplayed()
    }

    @Test fun language_switch_asks_in_the_target_language_then_saves_and_tells_the_host() {
        val c = rule.chrome(DocKind.WORD)
        tag("xr-bar-more").performClick(); tag("xr-nav-lang").performClick(); tag("xr-nav-lang-ar").performClick()
        rule.onNodeWithText("التبديل إلى العربية؟").assertIsDisplayed()
        tag("xr-lang-confirm").performClick()
        assertEquals(listOf(false), c.bridge.saveRequests)
        assertEquals(listOf("lang:ar"), c.host.log)
        rule.onNodeWithText("Opening…").assertIsDisplayed()       // the page reopens
    }

    @Test fun same_language_is_not_asked() {
        val c = rule.chrome(DocKind.WORD)
        tag("xr-bar-more").performClick(); tag("xr-nav-lang").performClick(); tag("xr-nav-lang-en").performClick()
        absent("xr-lang-confirm")
        assertTrue(c.host.log.isEmpty())
    }

    @Test fun save_as_from_the_editor_backstage() {
        val c = rule.chrome(DocKind.WORD)
        c.bridge.event("saveas", "docx,dotx,odt,ott,rtf"); rule.waitForIdle()
        tag("xr-saveas-ott").assertIsDisplayed()
        tag("xr-saveas-odt").performClick()
        assertTrue(c.bridge.calls.contains("return window.__xrSaveAs ? __xrSaveAs('odt') : 'no save as';"))
        c.bridge.event("saveas", "docx,odt"); rule.waitForIdle()
        tag("xr-saveas-cancel").performClick()
        assertTrue(c.bridge.calls.contains("return window.__xrSaveAs ? __xrSaveAs('') : 'no save as';"))
    }

    // Typing into a field of an AlertDialog never lets Robolectric's test clock idle (the focused cursor), so the
    // Rename dialog is checked up to its opening here and its commit logic below, through commitRename itself.
    @Test fun rename_opens_from_the_title_menu() {
        val c = rule.chrome(DocKind.WORD, fileName = "Letter.docx")
        tag("xr-bar-title-menu").performClick()
        tag("xr-title-rename").performClick()
        assertTrue(c.session.renaming)
        c.session.renaming = false                          // closed without waiting on the focused field
    }

    private fun commit(c: Chrome, typed: String) {
        val ctx = org.robolectric.RuntimeEnvironment.getApplication()
        rule.runOnIdle { commitRename(c.session, c.host.fileOps, typed) { ctx.getString(it) } }
        rule.waitForIdle()
    }

    @Test fun rename_cleans_the_name_then_tells_the_page() {
        val c = rule.chrome(DocKind.WORD, fileName = "Letter.docx")
        commit(c, "  Contract/2026.docx ")
        assertEquals(listOf("rename:Contract2026"), c.host.log)
        assertTrue(c.bridge.calls.contains("return window.__xrRename ? __xrRename(\"Contract2026.docx\") : 'no rename';"))
        rule.onNodeWithText("Contract2026").assertIsDisplayed()
    }

    @Test fun rename_to_the_same_or_an_empty_name_does_nothing() {
        val c = rule.chrome(DocKind.WORD, fileName = "Letter.docx")
        commit(c, "Letter")
        commit(c, " .docx ")
        assertTrue(c.host.log.isEmpty())
    }

    @Test fun rename_to_an_existing_name_alerts() {
        val host = RecordingHost().apply { renameAnswer = { RenameResult.Exists } }
        val c = rule.chrome(DocKind.WORD, host = host)
        commit(c, "Other")
        rule.onNodeWithText("Couldn't rename — a file with that name exists").assertIsDisplayed()
        assertTrue(c.bridge.callsTo("__xrRename").isEmpty())
        tag("xr-file-alert-ok").performClick()
    }

    @Test fun rename_waits_for_the_save_in_progress() {
        val c = rule.chrome(DocKind.WORD)
        c.bridge.event("log", "save start"); rule.waitForIdle()
        commit(c, "Later")
        assertTrue(c.host.log.isEmpty())
        c.bridge.event("saved", "100"); rule.waitForIdle()
        assertEquals(listOf("rename:Later"), c.host.log)
    }

    @Test fun duplicate_and_move() {
        val c = rule.chrome(DocKind.WORD, fileName = "Letter.docx")
        tag("xr-bar-title-menu").performClick()
        rule.waitForIdle()
        tag("xr-title-duplicate").assertExists()
        rule.mainClock.autoAdvance = false
        tag("xr-title-duplicate").performClick()
        rule.mainClock.advanceTimeBy(500)
        assertEquals("duplicate:Letter copy", c.host.log.first())
        assertEquals("Copy saved: Letter copy", c.session.notice)   // the snackbar's text (its fade is timing-bound)
        rule.mainClock.autoAdvance = true
        tag("xr-bar-title-menu").performClick(); tag("xr-title-move").performClick()
        assertTrue(c.bridge.calls.contains("return window.__xrRename ? __xrRename(\"Moved.docx\") : 'no rename';"))
    }

    @Test fun no_title_menu_without_file_ops() {
        rule.chrome(DocKind.WORD, host = RecordingHost(withFileOps = false))
        absent("xr-bar-title-menu")
    }

    @Test fun back_saves_when_changed_then_leaves() {
        val c = rule.chrome(DocKind.WORD)
        tag("xr-bar-back").performClick()
        assertEquals(listOf(true), c.bridge.saveRequests)
        assertEquals(listOf("leave"), c.host.log)
    }

    // ---- the editor page's own commands (iOS EditorScreen.handle): its header (Share, EN / AR, account), File ▸
    // Close, the first edit and an exported copy, each as the page sends it

    @Test fun page_close_saves_when_changed_then_leaves() {
        val c = rule.chrome(DocKind.WORD)
        c.bridge.event("close"); rule.waitForIdle()
        assertEquals(listOf(true), c.bridge.saveRequests)
        assertEquals(listOf("leave"), c.host.log)
    }

    @Test fun page_share_saves_then_shares() {
        val c = rule.chrome(DocKind.CELL)
        c.bridge.event("xrero:share"); rule.waitForIdle()
        assertEquals(listOf(false), c.bridge.saveRequests)
        assertEquals(listOf("share"), c.host.log)
    }

    @Test fun page_language_saves_then_reopens_in_it() {
        val c = rule.chrome(DocKind.WORD)
        c.bridge.event("xrero:lang:en"); c.bridge.event("xrero:lang:fr"); rule.waitForIdle()   // anything but ar is en: already
        assertTrue(c.host.log.isEmpty())
        assertTrue(c.bridge.saveRequests.isEmpty())
        c.bridge.event("xrero:lang:ar"); rule.waitForIdle()
        assertEquals(listOf(false), c.bridge.saveRequests)
        assertEquals(listOf("lang:ar"), c.host.log)
        rule.onNodeWithText("Opening…").assertIsDisplayed()       // the page reopens
    }

    @Test fun page_account_and_sign_in_open_the_account_sheet() {
        val c = rule.chrome(DocKind.WORD)
        c.bridge.event("xrero:account"); c.bridge.event("xrero:signin"); rule.waitForIdle()
        assertEquals(listOf("account", "account"), c.host.log)
    }

    @Test fun page_sign_out_signs_out() {
        val c = rule.chrome(DocKind.SLIDE)
        c.bridge.event("xrero:signout"); rule.waitForIdle()
        assertEquals(listOf("signout"), c.host.log)
    }

    @Test fun first_edit_tells_the_host() {
        val c = rule.chrome(DocKind.WORD)
        c.bridge.event("modified", "0"); rule.waitForIdle()
        assertTrue(c.host.log.isEmpty())
        c.bridge.event("modified", "1"); rule.waitForIdle()
        assertEquals(listOf("edited"), c.host.log)
    }

    @Test fun page_export_shares_only_a_copy_in_xr_export() {
        val c = rule.chrome(DocKind.WORD)
        val ctx = RuntimeEnvironment.getApplication()
        val dir = File(ctx.cacheDir, "xr-export").apply { mkdirs() }
        val copy = File(dir, "Letter.odt").apply { writeText("odt") }
        val secret = File(ctx.filesDir, "secret.docx").apply { parentFile?.mkdirs(); writeText("private") }
        // a script in the page can send any command: no other file ever reaches the share sheet
        for (p in listOf(secret.path, dir.path + "/../secret.docx", File(dir, "sub/x.odt").path, "xr-export/Letter.odt", "")) {
            c.bridge.event("export", p)
        }
        rule.waitForIdle()
        assertTrue(c.host.log.toString(), c.host.log.isEmpty())
        c.bridge.event("export", copy.path); rule.waitForIdle()
        assertEquals(listOf("export:" + copy.canonicalPath), c.host.log)
    }
}
