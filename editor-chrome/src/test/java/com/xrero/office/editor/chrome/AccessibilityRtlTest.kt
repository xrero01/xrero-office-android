package com.xrero.office.editor.chrome

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import com.xrero.office.editor.chrome.bridge.EditorState
import com.xrero.office.editor.chrome.bridge.SelectionMath
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * TalkBack and right-to-left: every control the chrome draws has a spoken label in both languages, the bar is at
 * least 48 dp per target, and Arabic mirrors the chrome as one piece.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "en-w411dp-h891dp-xhdpi")
class AccessibilityRtlTest {
    @get:Rule val rule = createComposeRule()

    private fun tag(t: String) = rule.onNodeWithTag(t, useUnmergedTree = true)

    /** Every node a user can tap has a label: its own description / text or one merged from its children. */
    private fun assertEveryClickableLabelled(where: String) {
        val nodes = rule.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.OnClick)).fetchSemanticsNodes()
        assertTrue("$where: no clickable nodes found", nodes.isNotEmpty())
        val unlabelled = nodes.filter { label(it).isBlank() }
        assertTrue(
            "$where: ${unlabelled.size} unlabelled control(s): " + unlabelled.joinToString { it.config.getOrNull(SemanticsProperties.TestTag) ?: it.id.toString() },
            unlabelled.isEmpty(),
        )
    }

    private fun label(n: SemanticsNode): String {
        val c = n.config
        val own = (c.getOrNull(SemanticsProperties.ContentDescription).orEmpty() + c.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text })
            .joinToString(" ")
        if (own.isNotBlank()) return own
        return n.children.joinToString(" ") { label(it) }
    }

    private fun everyScreen(lang: String) {
        val c = rule.chrome(DocKind.WORD, lang = lang, state = EditorState(canUndo = true, canRedo = true))
        assertEveryClickableLabelled("$lang top bar")
        tag("xr-bar-more").performClick()
        assertEveryClickableLabelled("$lang ⋮ menu")
        tag("xr-menu-export").performClick()
        assertEveryClickableLabelled("$lang export menu")
        tag("xr-menu-back").performClick()
        tag("xr-menu-find").performClick()
        tag("xr-bar-format").performClick()
        assertEveryClickableLabelled("$lang format sheet: text")
        tag("xr-fmt-tab-paragraph").performClick()
        assertEveryClickableLabelled("$lang format sheet: paragraph")
        tag("xr-fmt-tab-insert").performClick()
        assertEveryClickableLabelled("$lang format sheet: insert")
        c.bridge.clear()
    }

    @Test fun english_labels() { everyScreen("en") }

    @Config(qualifiers = "ar-ldrtl-w411dp-h891dp-xhdpi")
    @Test fun arabic_labels() { everyScreen("ar") }

    @Config(qualifiers = "ar-ldrtl-w411dp-h891dp-xhdpi")
    @Test fun arabic_copy_and_mirroring() {
        rule.chrome(DocKind.WORD, lang = "ar", ready = false, state = EditorState(canUndo = true))
        rule.onNodeWithContentDescription("المستندات").assertIsDisplayed()
        rule.onNodeWithContentDescription("تراجع").assertIsDisplayed()
        rule.onNodeWithText("جارٍ الفتح…").assertIsDisplayed()
        // mirrored as one piece: Back sits at the right edge, ⋮ at the left
        val width = rule.onRoot().fetchSemanticsNode().boundsInRoot.width
        val back = tag("xr-bar-back").fetchSemanticsNode().boundsInRoot
        val more = tag("xr-bar-more").fetchSemanticsNode().boundsInRoot
        assertTrue("back at the right in Arabic: $back of $width", back.left > width / 2)
        assertTrue("⋮ at the left in Arabic: $more", more.right < width / 2)
        tag("xr-bar-more").performClick()
        rule.onNodeWithText("معلومات المستند").assertIsDisplayed()
        tag("xr-menu-export").performClick()
        rule.onNodeWithText("مستند (\u2066.docx\u2069)").assertIsDisplayed()
    }

    @Test fun english_is_left_to_right() {
        rule.chrome(DocKind.WORD)
        val width = rule.onRoot().fetchSemanticsNode().boundsInRoot.width
        assertTrue(tag("xr-bar-back").fetchSemanticsNode().boundsInRoot.right < width / 2)
    }

    @Test fun bar_targets_are_48dp() {
        rule.chrome(DocKind.WORD, reading = false, state = EditorState(canUndo = true))
        // Material icon buttons draw 40 dp inside a 48 dp box (minimumInteractiveComponentSize): the laid-out box is the
        // target (tapBox). Not Compose's touch bounds - those are 48 dp for any clickable, however small.
        val min = with(rule.density) { 48.dp.toPx() } - 1f
        for (t in listOf("xr-bar-back", "xr-bar-undo", "xr-bar-format", "xr-bar-more", "xr-bar-title-menu")) {
            val b = tag(t).fetchSemanticsNode().tapBox()
            assertTrue("$t target ${b.width} x ${b.height} px", b.width >= min && b.height >= min)
        }
    }

    @Config(qualifiers = "ar-ldrtl-w411dp-h891dp-xhdpi")
    @Test fun arabic_pdf_bar_and_sheet_labels() {
        rule.chrome(DocKind.PDF, lang = "ar")
        assertEveryClickableLabelled("ar pdf bar")
        tag("xr-pdf-mode-fill").performClick()
        assertEveryClickableLabelled("ar pdf fill")
        rule.onNodeWithContentDescription("توقيع").assertIsDisplayed()
    }

    @Config(qualifiers = "ar-ldrtl-w411dp-h891dp-xhdpi")
    @Test fun arabic_sum_capsule_keeps_western_digits() {
        rule.chrome(DocKind.CELL, lang = "ar", state = EditorState(math = SelectionMath.fromWire("3|3|1288|429.33|12|1000")))
        rule.onNodeWithContentDescription("المجموع 1,288").assertIsDisplayed()
        assertEveryClickableLabelled("ar sheet")
    }
}
