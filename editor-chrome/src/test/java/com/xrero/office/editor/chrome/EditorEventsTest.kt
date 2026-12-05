package com.xrero.office.editor.chrome

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Editor events the chrome answers: recovery, too large, paste failure, and the keyboard-direction entry point. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xhdpi")
class EditorEventsTest {
    @get:Rule val rule = createComposeRule()

    private fun tag(t: String) = rule.onNodeWithTag(t, useUnmergedTree = true)

    @Test fun recovered_snackbar() {
        val c = rule.chrome(DocKind.WORD)
        rule.mainClock.autoAdvance = false
        c.bridge.event("recovered", "edited")
        rule.mainClock.advanceTimeBy(500)
        rule.onNodeWithText("Xrero Office reopened the last saved version. Changes since the last save may be missing.").assertIsDisplayed()
        tag("xr-recovered").assertIsDisplayed()
    }

    @Test fun paste_failure_snackbar() {
        val c = rule.chrome(DocKind.WORD)
        rule.mainClock.autoAdvance = false
        c.bridge.event("paste-failed", "empty")
        rule.mainClock.advanceTimeBy(500)
        rule.onNodeWithText("Couldn't paste").assertIsDisplayed()
    }

    @Test fun too_large_offers_share_and_back_until_the_page_is_back() {
        val c = rule.chrome(DocKind.SLIDE)
        c.bridge.event("too-large"); rule.waitForIdle()
        tag("xr-recovery").assertIsDisplayed()
        tag("xr-recovery-share").performClick()
        tag("xr-recovery-back").performClick()
        assertEquals(listOf("share", "leave"), c.host.log)
        assertTrue(c.bridge.saveRequests.isEmpty())             // the page is gone: nothing to save
        c.bridge.event("ready"); rule.waitForIdle()
        assertEquals(0, rule.onAllNodesWithTag("xr-recovery").fetchSemanticsNodes().size)
    }

    private class FakeClipboard(var value: String? = null) : com.xrero.office.editor.chrome.ui.ChromeClipboard {
        override fun text() = value
        override fun setText(text: String) { value = text }
    }

    @Test fun selection_toolbar_from_a_long_press() {
        val c = rule.chrome(DocKind.WORD)
        val clip = FakeClipboard("مرحبا hello")
        c.session.clipboard = clip
        c.bridge.event("editmenu", """{"x":120,"y":300,"w":60,"h":28,"type":"text","sel":true,"ro":false}"""); rule.waitForIdle()
        for (t in listOf("xr-sel-cut", "xr-sel-copy", "xr-sel-paste", "xr-sel-selectall", "xr-sel-bold", "xr-sel-italic")) tag(t).assertIsDisplayed()
        tag("xr-sel-bold").performClick()
        assertTrue(c.bridge.calls.contains("return window.__xrEditMenu ? __xrEditMenu('bold') : 'no edit menu';"))
        assertEquals(0, rule.onAllNodesWithTag("xr-sel-selectall").fetchSemanticsNodes().size)      // one action, then it closes
        c.bridge.event("editmenu", """{"x":120,"y":300,"w":60,"h":28,"type":"text","sel":true,"ro":false}"""); rule.waitForIdle()
        c.bridge.reply("__xrPaste", "text")
        tag("xr-sel-paste").performClick()
        assertTrue(c.bridge.calls.contains("return window.__xrPaste ? __xrPaste(\"مرحبا hello\") : 'no editor';"))
        c.bridge.event("editmenu", """{"x":120,"y":300,"w":60,"h":28,"type":"text","sel":true,"ro":false}"""); rule.waitForIdle()
        c.bridge.event("editmenu", ""); rule.waitForIdle()                                // the page closed it
        assertEquals(0, rule.onAllNodesWithTag("xr-sel-selectall").fetchSemanticsNodes().size)
    }

    @Test fun selection_toolbar_while_reading_only_copies() {
        val c = rule.chrome(DocKind.WORD, reading = true)
        c.bridge.event("editmenu", """{"x":40,"y":200,"w":60,"h":28,"type":"text","sel":true,"ro":true}"""); rule.waitForIdle()
        tag("xr-sel-copy").assertIsDisplayed()
        tag("xr-sel-selectall").assertIsDisplayed()
        for (t in listOf("xr-sel-cut", "xr-sel-paste", "xr-sel-bold", "xr-sel-italic")) {
            assertEquals(t, 0, rule.onAllNodesWithTag(t).fetchSemanticsNodes().size)
        }
    }

    @Test fun clipboard_bridge_copied_and_paste() {
        val c = rule.chrome(DocKind.CELL)
        val clip = FakeClipboard()
        c.session.clipboard = clip
        c.bridge.event("copied", """{"ok":false,"text":"1288"}"""); rule.waitForIdle()
        assertEquals("1288", clip.value)
        c.bridge.event("copied", """{"ok":true,"text":"other"}"""); rule.waitForIdle()
        assertEquals("1288", clip.value)                    // the WebView wrote it itself
        c.bridge.reply("__xrPaste", "internal")
        c.bridge.event("paste"); rule.waitForIdle()          // the ribbon's Paste
        assertTrue(c.bridge.calls.contains("return window.__xrPaste ? __xrPaste(\"1288\") : 'no editor';"))
        clip.value = null
        rule.mainClock.autoAdvance = false
        c.bridge.event("paste")
        rule.mainClock.advanceTimeBy(500)
        rule.onNodeWithText("Couldn't paste").assertIsDisplayed()
    }

    @Test fun keyboard_switch_sets_an_empty_paragraph_direction_in_word() {
        val c = rule.chrome(DocKind.WORD, lang = "ar")
        c.session.keyboardLanguageChanged("ar-AE", composing = false)
        assertTrue(c.bridge.calls.contains("return window.__xrKbDirection ? __xrKbDirection(true) : 'no bridge';"))
        c.bridge.clear()
        c.session.keyboardLanguageChanged("en-US", composing = true)       // never while a word is composed
        c.session.keyboardLanguageChanged("emoji", composing = false)      // not a text language
        assertTrue(c.bridge.callsTo("__xrKbDirection(").isEmpty())
        c.session.keyboardLanguageChanged("en-US", composing = false)
        assertTrue(c.bridge.calls.contains("return window.__xrKbDirection ? __xrKbDirection(false) : 'no bridge';"))
    }

    @Test fun keyboard_switch_is_off_by_default_in_english_and_never_outside_word() {
        val c = rule.chrome(DocKind.WORD, lang = "en")
        c.session.keyboardLanguageChanged("ar", composing = false)
        assertTrue(c.bridge.callsTo("__xrKbDirection(").isEmpty())
        c.session.keyboardLanguageChanged("ar", composing = false, setting = true)
        assertEquals(1, c.bridge.callsTo("__xrKbDirection(").size)
    }

    @Test fun keyboard_switch_not_in_sheets() {
        val c = rule.chrome(DocKind.CELL, lang = "ar")
        c.session.keyboardLanguageChanged("ar", composing = false)
        assertTrue(c.bridge.callsTo("__xrKbDirection(").isEmpty())
    }
}
