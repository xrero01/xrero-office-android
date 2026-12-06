package com.xrero.office.editor.chrome

import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The floating selection toolbar (Cut / Copy / Paste / Select all / Bold / Italic): Back closes it before anything
 * else (plan §2.3), and on a narrow window or at a large font size every action stays a full 48 dp target with its
 * whole label - the ones that do not fit move into the toolbar's own overflow, nothing is squeezed.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xhdpi")
class SelectionToolbarFitTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private fun tag(t: String) = rule.onNodeWithTag(t, useUnmergedTree = true)
    private fun shown(t: String) = rule.onAllNodesWithTag(t, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    private val textSelection = """{"x":120,"y":300,"w":60,"h":28,"type":"text","sel":true,"ro":false}"""
    private val actions = listOf("cut", "copy", "paste", "selectall", "bold", "italic")

    private fun back() {
        rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }
        rule.waitForIdle()
    }

    @Test fun back_closes_the_selection_toolbar_first() {
        val c = rule.chrome(DocKind.WORD, state = com.xrero.office.editor.chrome.bridge.EditorState(saved = false, modified = true))
        c.bridge.event("editmenu", textSelection); rule.waitForIdle()
        assertTrue(shown("xr-sel-copy"))
        back()
        assertNull("the toolbar is closed", c.session.editMenu)
        assertTrue(!shown("xr-sel-copy"))
        assertEquals("the document stays open", emptyList<String>(), c.host.log)
        assertTrue("nothing saved yet", c.bridge.saveRequests.isEmpty())
        back()                                              // the next Back leaves (saving first)
        assertEquals(listOf("leave"), c.host.log)
    }

    /** Every action reachable (in the row, or in the overflow), each a whole 48 dp target with an uncut label. */
    private fun everyActionFitsAndWorks(where: String, c: Chrome = rule.chrome(DocKind.WORD)) {
        val min = with(rule.density) { 48.dp.toPx() } - 1f
        for (a in actions) {
            c.bridge.event("editmenu", textSelection); rule.waitForIdle()
            val t = "xr-sel-$a"
            if (!shown(t)) {
                assertTrue("$where: $t neither in the row nor behind an overflow button", shown("xr-sel-more"))
                tag("xr-sel-more").performClick()
            }
            val node = tag(t).fetchSemanticsNode()
            // its laid-out box (tapBox), not Compose's touch bounds: those are 48 dp for any clickable
            val box = node.tapBox()
            assertTrue("$where: $t is ${box.width} x ${box.height} px, under 48 dp", box.width >= min && box.height >= min)
            for (text in texts(node)) {
                assertTrue("$where: $t label '${text.layoutInput.text}' is cut (${text.cutDetail()})", !text.drawnCut())
            }
            tag(t).performClick()
            assertTrue("$where: $t sends its action", c.bridge.calls.contains("return window.__xrEditMenu ? __xrEditMenu('$a') : 'no edit menu';") || a == "paste")
            assertNull("$where: one action, then it closes", c.session.editMenu)
        }
    }

    private fun texts(n: SemanticsNode): List<androidx.compose.ui.text.TextLayoutResult> =
        listOfNotNull(n.textLayout()) + n.children.flatMap { texts(it) }

    @Test fun all_six_in_one_row_on_a_phone() {
        val c = rule.chrome(DocKind.WORD)
        c.bridge.event("editmenu", textSelection); rule.waitForIdle()
        for (a in actions) assertTrue("xr-sel-$a in the row", shown("xr-sel-$a"))
        assertTrue("no overflow when everything fits", !shown("xr-sel-more"))
        c.session.editMenu = null; rule.waitForIdle()
        everyActionFitsAndWorks("411 dp", c)
    }

    @Config(qualifiers = "w360dp-h740dp-xhdpi")
    @Test fun narrow_window_keeps_every_action_whole() { everyActionFitsAndWorks("360 dp") }

    @Config(qualifiers = "ar-ldrtl-w360dp-h740dp-xhdpi")
    @Test fun narrow_window_keeps_every_action_whole_in_arabic() { everyActionFitsAndWorks("360 dp ar") }

    @Config(qualifiers = "w411dp-h891dp-xhdpi", fontScale = 2.0f)
    @Test fun font_scale_2_keeps_every_action_whole() { everyActionFitsAndWorks("411 dp, font 200 %") }

    @Config(qualifiers = "ar-ldrtl-w411dp-h891dp-xhdpi", fontScale = 2.0f)
    @Test fun font_scale_2_keeps_every_action_whole_in_arabic() { everyActionFitsAndWorks("411 dp ar, font 200 %") }
}
