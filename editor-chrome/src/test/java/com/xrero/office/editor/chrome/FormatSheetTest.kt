package com.xrero.office.editor.chrome

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import com.xrero.office.editor.chrome.bridge.EditorState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Every control of the Aa sheet sends its engine call and shows the editor's state (iOS FormatSheet parity). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xhdpi")
class FormatSheetTest {
    @get:Rule val rule = createComposeRule()

    private fun tag(t: String) = rule.onNodeWithTag(t, useUnmergedTree = true)

    private fun open(state: EditorState = EditorState(fontSize = 11.0, style = "Normal", textColor = "auto")): Chrome {
        val c = rule.chrome(DocKind.WORD, state = state)
        tag("xr-bar-format").performClick()
        rule.waitForIdle()
        c.bridge.clear()
        return c
    }

    /** The engine call a format control sent (the body between the API guard and the log line). */
    private fun Chrome.sent(): List<String> = bridge.calls.filter { it.startsWith("var a=window.__xrApi;if(!a)return 'no editor api';") }
        .map { it.removePrefix("var a=window.__xrApi;if(!a)return 'no editor api';").substringBefore(";if(window.XreroHost)XreroHost.log(") }

    @Test fun bold_italic_underline_strike_toggle_from_state() {
        val c = open()
        tag("xr-fmt-bold").assertIsOff().performClick()
        assertEquals(listOf("a.put_TextPrBold(true)"), c.sent())
        c.bridge.diff("""{"bold":true,"italic":true}"""); rule.waitForIdle()
        tag("xr-fmt-bold").assertIsOn().performClick()
        tag("xr-fmt-italic").assertIsOn()
        tag("xr-fmt-underline").performClick()
        tag("xr-fmt-strike").performClick()
        assertEquals(listOf("a.put_TextPrBold(true)", "a.put_TextPrBold(false)", "a.put_TextPrUnderline(true)", "a.put_TextPrStrikeout(true)"), c.sent())
    }

    @Test fun style_chips_apply_once() {
        val c = open(EditorState(style = "heading 1", fontSize = 11.0))
        tag("xr-fmt-style-heading1").assertIsSelected().performClick()      // already on: the engine would clear it
        assertTrue(c.sent().isEmpty())
        tag("xr-fmt-style-title").assertIsNotSelected().performClick()
        assertEquals(listOf("if(window.__xrStyle)__xrStyle(\"Title\");else a.put_Style(\"Title\")"), c.sent())
    }

    @Test fun size_stepper_walks_the_ribbon_list() {
        val c = open()
        tag("xr-fmt-size").assertTextEquals("11")
        tag("xr-fmt-size-up").performClick()
        tag("xr-fmt-size-down").performClick()
        assertEquals(listOf("a.put_TextPrFontSize(12)", "a.put_TextPrFontSize(10)"), c.sent())
        c.bridge.diff("""{"size":10.5}"""); rule.waitForIdle()
        tag("xr-fmt-size").assertTextEquals("10.5")
        tag("xr-fmt-size-up").performClick()
        assertEquals("a.put_TextPrFontSize(11)", c.sent().last())
    }

    @Test fun size_unknown_disables_the_stepper() {
        open(EditorState(fontSize = 0.0))
        tag("xr-fmt-size-up").assertIsNotEnabled()
        tag("xr-fmt-size-down").assertIsNotEnabled()
        tag("xr-fmt-size").assertTextEquals("—")
    }

    /** The sheet at full height (it opens part way, like the iOS 320 pt detent). */
    private fun expand() {
        rule.onNodeWithTag("xr-fmt-sheet").performTouchInput { swipeUp() }
        rule.waitForIdle()
    }

    @Test fun font_list() {
        val c = open()
        expand()
        tag("xr-fmt-font").performClick()
        tag("xr-fmt-font-cairo").performClick()
        assertEquals(listOf("a.put_TextPrFontName(\"Cairo\")"), c.sent())
    }

    @Test fun text_colours() {
        val c = open()
        expand()
        tag("xr-fmt-color-auto").assertIsSelected()
        tag("xr-fmt-color-1F7A8C").performClick()
        tag("xr-fmt-color-auto").performClick()
        assertEquals(
            listOf("a.put_TextColor(new Asc.asc_CColor(31,122,140))", "var c=new Asc.asc_CColor();c.put_auto(true);a.put_TextColor(c)"),
            c.sent(),
        )
        c.bridge.diff("""{"color":"1F7A8C"}"""); rule.waitForIdle()
        tag("xr-fmt-color-1F7A8C").assertIsSelected()
    }

    @Test fun highlight_acts_on_a_selection_only() {
        val c = open()
        tag("xr-fmt-highlight-FFFF00").performScrollTo().performClick()
        val js = c.sent().single()
        assertTrue(js.startsWith("if(!a.can_CopyCut()){"))
        assertTrue(js.endsWith("a.SetMarkerFormat(true,true,255,255,0);a.SetMarkerFormat(false)"))
    }

    @Test fun paragraph_direction_alignment_lists_spacing() {
        val c = open(EditorState(direction = EditorState.Direction.RTL, alignment = EditorState.Alignment.RIGHT, lineSpacing = 1.15, fontSize = 11.0))
        tag("xr-fmt-tab-paragraph").performClick()
        tag("xr-fmt-rtl").assertIsSelected()
        // logical "right" in a right-to-left paragraph is the visual LEFT edge (put_PrAlign takes visual edges)
        tag("xr-fmt-align-left").assertIsSelected()
        tag("xr-fmt-spacing-115").assertIsSelected()
        tag("xr-fmt-ltr").performClick()
        tag("xr-fmt-align-center").performClick()
        tag("xr-fmt-bullets").performClick()
        tag("xr-fmt-indent").performClick()
        tag("xr-fmt-spacing-15").performClick()
        assertEquals(
            listOf("a.asc_setRtlTextDirection(false)", "a.put_PrAlign(2)", "a.put_ListTypeCustom('{\"Type\":\"bullet\"}')",
                "a.IncreaseIndent()", "a.put_PrLineSpacing(Asc.linerule_Auto,1.5)"),
            c.sent(),
        )
        c.bridge.diff("""{"list":"bullet"}"""); rule.waitForIdle()
        tag("xr-fmt-bullets").assertIsOn().performClick()
        assertEquals("a.put_ListTypeCustom('{\"Type\":\"remove\"}')", c.sent().last())
    }

    @Test fun insert_table_closes_without_the_keyboard() {
        val c = open()
        tag("xr-fmt-tab-insert").performClick()
        tag("xr-fmt-table-3x2").performClick()
        rule.waitForIdle()
        assertEquals(listOf("a.put_Table(3,2)"), c.sent())
        assertEquals(0, rule.onAllNodesWithTag("xr-fmt").fetchSemanticsNodes().size)
        assertEquals(0, c.bridge.editorFocused)
    }

    @Test fun page_break() {
        val c = open()
        tag("xr-fmt-tab-insert").performClick()
        tag("xr-fmt-page-break").performClick()
        assertEquals(listOf("a.put_AddPageBreak()"), c.sent())
    }

    @Test fun done_gives_the_keyboard_back_when_it_was_up() {
        val c = rule.chrome(DocKind.WORD, state = EditorState(fontSize = 11.0))
        c.session.imeVisible = true                          // typing when Aa was tapped
        tag("xr-bar-format").performClick()
        tag("xr-fmt-done").performClick()
        rule.waitForIdle()
        assertEquals(1, c.bridge.editorFocused)
        assertEquals(0, rule.onAllNodesWithTag("xr-fmt").fetchSemanticsNodes().size)
    }

    @Test fun done_leaves_the_keyboard_down_when_it_was_down() {
        val c = open()
        tag("xr-fmt-done").performClick()
        rule.waitForIdle()
        assertEquals(0, c.bridge.editorFocused)
    }

    @Test fun all_tools_opens_the_backstage() {
        val c = open()
        tag("xr-fmt-all-tools").performScrollTo().performClick()
        assertTrue(c.bridge.calls.contains("return window.__xrAllTools ? __xrAllTools() : 'no all tools';"))
    }

    @Config(qualifiers = "w1280dp-h800dp-mdpi")
    @Test fun tablet_shows_a_popover() {
        open()
        tag("xr-fmt-popover").assertIsDisplayed()
        tag("xr-fmt-bold").assertIsEnabled()
    }
}
