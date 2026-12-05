package com.xrero.office.editor.chrome

import androidx.activity.ComponentActivity
import androidx.compose.ui.platform.testTag
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.clickable
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.tryPerformAccessibilityChecks
import androidx.compose.ui.unit.dp
import com.xrero.office.editor.chrome.bridge.CallResult
import com.xrero.office.editor.chrome.bridge.EditorState
import com.xrero.office.editor.chrome.bridge.SelectionMath
import com.xrero.office.editor.chrome.testing.FakeEditorBridge
import com.xrero.office.editor.chrome.ui.SheetKeyBar
import com.xrero.office.editor.chrome.ui.XreroChromeTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The accessibility gate (plan §9.6 / §9.8 / §9.9), run on every window class the chrome meets: phone, 360 dp narrow,
 * font size 130 % / 200 %, phone landscape, foldable / medium, tablet; EN and AR. In each chrome state (top bar, ⋮
 * menus, language dialog, the three format tabs, the selection toolbar and its overflow, sheet + Sum sheet, formula
 * keys, PDF bars, slides strip, reading capsule):
 *  - every node a finger can tap is at least 48 x 48 dp and has a spoken label;
 *  - no text is drawn cut: shorter than its lines, wider than its box, or past its line limit;
 *  - Google's Accessibility Test Framework (Compose `enableAccessibilityChecks`) finds no error.
 * A defect of this kind fails CI here, before a device run.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
abstract class AccessibilityGate(private val lang: String, private val where: String) {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private val ar get() = lang == "ar"
    private val other get() = if (ar) "en" else "ar"
    private var atf = false

    private fun tag(t: String) = rule.onNodeWithTag(t, useUnmergedTree = true)
    private fun shown(t: String) = rule.onAllNodesWithTag(t, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    private fun label(n: SemanticsNode): String {
        val c = n.config
        val own = (c.getOrNull(SemanticsProperties.ContentDescription).orEmpty() + c.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text })
            .joinToString(" ")
        if (own.isNotBlank()) return own
        return n.children.joinToString(" ") { label(it) }
    }

    private fun name(n: SemanticsNode) = n.config.getOrNull(SemanticsProperties.TestTag) ?: label(n).take(24).ifBlank { "#${n.id}" }

    /** The checks, in the state the screen is in now. */
    private fun gate(state: String) {
        rule.waitForIdle()
        val at = "$where, $state"
        val min = with(rule.density) { 48.dp.toPx() } - 1f
        val tappable = rule.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.OnClick)).fetchSemanticsNodes()
        assertTrue("$at: nothing to tap", tappable.isNotEmpty())
        val small = tappable.filter { n ->
            maxOf(n.size.width.toFloat(), n.touchBoundsInRoot.width) < min || maxOf(n.size.height.toFloat(), n.touchBoundsInRoot.height) < min
        }
        assertTrue("$at: under 48 dp: " + small.joinToString { name(it) + " " + it.size }, small.isEmpty())
        val unlabelled = tappable.filter { label(it).isBlank() }
        assertTrue("$at: no spoken label: " + unlabelled.joinToString { name(it) }, unlabelled.isEmpty())
        val cut = rule.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.GetTextLayoutResult), useUnmergedTree = true)
            .fetchSemanticsNodes()
            .mapNotNull { n -> n.textLayout()?.let { n to it } }
            .filter { (_, l) -> l.drawnCut() }
        assertTrue(
            "$at: text drawn cut: " + cut.joinToString { (n, l) -> "'${l.layoutInput.text}' (${name(n)}) ${l.cutDetail()}" },
            cut.isEmpty(),
        )
        // the file name and its status line stay inside the top bar's 56 dp row (the row the 48 dp Back sits centred in)
        if (shown("xr-bar-title") && shown("xr-bar-back")) {
            val back = tag("xr-bar-back").fetchSemanticsNode().let { it.positionInRoot.y + it.size.height / 2f }
            val half = with(rule.density) { 28.dp.toPx() } + 0.5f
            for (t in listOf("xr-bar-title", "xr-bar-status").filter { shown(it) }) {
                val n = tag(t).fetchSemanticsNode()
                val top = n.positionInRoot.y
                val bottom = top + n.size.height
                assertTrue("$at: $t ($top..$bottom px) spills out of the 56 dp bar (${back - half}..${back + half})", top >= back - half && bottom <= back + half)
            }
        }
        if (atf) { rule.onAllNodes(isRoot()).tryPerformAccessibilityChecks(); atfCheckAllWindows() }
    }

    private val selection = """{"x":120,"y":300,"w":60,"h":28,"type":"text","sel":true,"ro":false}"""

    private fun word() {
        val c = rule.chrome(
            DocKind.WORD, fileName = if (ar) "خطاب العرض.docx" else "Offer letter.docx", lang = lang,
            state = EditorState(canUndo = true, canRedo = true, saved = false, modified = true, bold = true, style = "Heading 1",
                lineSpacing = 1.15, fontSize = 12.0, fontName = if (ar) "Cairo" else "Carlito"),
        )
        gate("Word top bar")
        tag("xr-bar-more").performClick(); gate("⋮ menu")
        tag("xr-menu-export").performClick(); gate("⋮ › Export")
        tag("xr-menu-back").performClick()
        tag("xr-nav-lang").performClick(); gate("⋮ › Language")
        tag("xr-nav-lang-$other").performClick(); gate("language dialog")
        tag("xr-lang-cancel").performClick()
        tag("xr-bar-format").performClick(); gate("format: Text")
        tag("xr-fmt-tab-paragraph").performClick(); gate("format: Paragraph")
        tag("xr-fmt-tab-insert").performClick(); gate("format: Insert")
        tag("xr-fmt-done").performClick()
        c.bridge.event("editmenu", selection); gate("selection toolbar")
        if (shown("xr-sel-more")) { tag("xr-sel-more").performClick(); gate("selection toolbar overflow") }
        c.session.editMenu = null
        rule.waitForIdle()
    }

    private fun sheet() {
        rule.chrome(
            DocKind.CELL, fileName = if (ar) "الميزانية.xlsx" else "Budget.xlsx", lang = lang,
            state = EditorState(canUndo = true, cell = "B2:B3", math = SelectionMath.fromWire("2|2|30|15|10|20")),
        )
        gate("sheet + Sum")
        tag("xr-sum").performClick(); gate("Sum sheet")
    }

    @Test fun word_states() { word() }

    @Test fun sheet_states() { sheet() }

    @Test fun formula_keys() {
        val bridge = FakeEditorBridge()
        rule.setContent {
            XreroChromeTheme(false) { SheetKeyBar(rememberEditorChromeSession(bridge, DocKind.CELL, "Budget.xlsx", lang, formulaKeyRow = true)) }
        }
        gate("formula keys")
    }

    @Test fun pdf_states() {
        rule.chrome(DocKind.PDF, fileName = if (ar) "نموذج.pdf" else "Form.pdf", lang = lang)
        gate("PDF Annotate")
        tag("xr-pdf-mode-fill").performClick(); gate("PDF Fill & Sign")
    }

    @Test fun slides_state() {
        val bridge = FakeEditorBridge(EditorState(slides = 3, slide = 0))
        bridge.replies["__xrSlideThumbs"] = { CallResult(thumbsJson(3, 0)) }
        rule.chrome(DocKind.SLIDE, fileName = if (ar) "عرض.pptx" else "Deck.pptx", lang = lang, bridge = bridge)
        gate("slides")
    }

    @Test fun reading_state() {
        val c = rule.chrome(DocKind.WORD, lang = lang, reading = true)
        c.bridge.diff("""{"pages":12,"page":2}""")
        gate("reading view")
    }

    /** The same Word and sheet walks with Google's Accessibility Test Framework on (errors fail). */
    @Test fun atf_word_states() {
        rule.enableAccessibilityChecks()
        atf = true
        word()
    }

    @Test fun atf_sheet_states() {
        rule.enableAccessibilityChecks()
        atf = true
        sheet()
    }
}

// phone (411 x 891), narrow (360 x 740), font 130 % / 200 %, phone landscape (891 x 411), foldable inner screen
// (673 x 841), medium split-screen (600 x 960), tablet (1280 x 800)
@Config(qualifiers = "en-w411dp-h891dp-port-notnight-xhdpi") class GateEnPhone : AccessibilityGate("en", "en phone")
@Config(qualifiers = "ar-ldrtl-w411dp-h891dp-port-notnight-xhdpi") class GateArPhone : AccessibilityGate("ar", "ar phone")
@Config(qualifiers = "en-w360dp-h740dp-port-notnight-xhdpi") class GateEnNarrow : AccessibilityGate("en", "en 360 dp")
@Config(qualifiers = "ar-ldrtl-w360dp-h740dp-port-notnight-xhdpi") class GateArNarrow : AccessibilityGate("ar", "ar 360 dp")
@Config(qualifiers = "ar-ldrtl-w411dp-h891dp-port-notnight-xhdpi", fontScale = 1.3f) class GateArFont130 : AccessibilityGate("ar", "ar font 130 %")
@Config(qualifiers = "en-w411dp-h891dp-port-notnight-xhdpi", fontScale = 2.0f) class GateEnFont200 : AccessibilityGate("en", "en font 200 %")
@Config(qualifiers = "ar-ldrtl-w411dp-h891dp-port-notnight-xhdpi", fontScale = 2.0f) class GateArFont200 : AccessibilityGate("ar", "ar font 200 %")
@Config(qualifiers = "ar-ldrtl-w891dp-h411dp-land-notnight-xhdpi") class GateArLandscape : AccessibilityGate("ar", "ar phone landscape")
@Config(qualifiers = "en-w891dp-h411dp-land-notnight-xhdpi") class GateEnLandscape : AccessibilityGate("en", "en phone landscape")
@Config(qualifiers = "ar-ldrtl-w673dp-h841dp-port-notnight-xhdpi") class GateArFoldable : AccessibilityGate("ar", "ar foldable")
@Config(qualifiers = "en-w600dp-h960dp-port-notnight-xhdpi") class GateEnMedium : AccessibilityGate("en", "en 600 dp")
@Config(qualifiers = "ar-ldrtl-w1280dp-h800dp-land-notnight-mdpi") class GateArTablet : AccessibilityGate("ar", "ar tablet")

/** TalkBack details: the current language is announced as selected; the format sheet's section names are headings. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xhdpi")
class TalkBackDetailsTest {
    @get:Rule val rule = createComposeRule()

    private fun tag(t: String) = rule.onNodeWithTag(t, useUnmergedTree = true)

    @Test fun current_language_is_selected() {
        rule.chrome(DocKind.WORD, lang = "en")
        tag("xr-bar-more").performClick(); tag("xr-nav-lang").performClick()
        tag("xr-nav-lang-en").assertIsSelected()
        tag("xr-nav-lang-ar").assertIsNotSelected()
    }

    @Config(qualifiers = "ar-ldrtl-w411dp-h891dp-xhdpi")
    @Test fun current_language_is_selected_in_arabic() {
        rule.chrome(DocKind.WORD, lang = "ar")
        tag("xr-bar-more").performClick(); tag("xr-nav-lang").performClick()
        tag("xr-nav-lang-ar").assertIsSelected()
        tag("xr-nav-lang-en").assertIsNotSelected()
    }

    @Test fun format_sections_are_headings() {
        rule.chrome(DocKind.WORD)
        tag("xr-bar-format").performClick()
        val headings = rule.onAllNodes(isHeading(), useUnmergedTree = true).fetchSemanticsNodes()
            .flatMap { n -> n.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } }
        assertTrue("Text colour / Highlight as headings: $headings", headings.containsAll(listOf("Text colour", "Highlight selected text")))
    }
}

/**
 * The gate's own control: Google's Accessibility Test Framework must really run in this JVM set-up (Compose warns that
 * Robolectric is not a supported host). A 20 dp button with no label has to be reported; if this fails, the `atf_*`
 * walks above prove nothing and the device run (feat/qa, Espresso AccessibilityChecks) is the only ATF evidence.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xhdpi")
class AtfRunsTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private fun bad() = rule.setContent {
        androidx.compose.foundation.layout.Box(
            androidx.compose.ui.Modifier
                .size(20.dp)
                .clickable { }
                .testTag("xr-test-bad"),
        )
    }

    /** Compose's own hook (enableAccessibilityChecks + tryPerformAccessibilityChecks). */
    @Test fun compose_hook_reports_a_small_unlabelled_button() {
        rule.enableAccessibilityChecks()
        bad()
        val error = runCatching { rule.onAllNodes(isRoot()).tryPerformAccessibilityChecks() }.exceptionOrNull()
        assertTrue("Compose's ATF hook did not report a 20 dp button with no label: it does not run here", error != null)
    }

    /** ATF's validator called directly on every window's root view (the activity, popups, dialogs). */
    @Test fun direct_atf_reports_a_small_unlabelled_button() {
        bad()
        val error = runCatching { atfCheckAllWindows() }.exceptionOrNull()
        assertTrue("ATF (direct) did not report a 20 dp button with no label: $error; ATF sees ${atfReport()}", error != null)
    }

    /** The same with Robolectric's accessibility manager reporting a screen reader on. */
    @Test fun direct_atf_with_a_screen_reader_on_reports_a_small_unlabelled_button() {
        screenReaderOn(rule.activity)
        bad()
        val error = runCatching { atfCheckAllWindows() }.exceptionOrNull()
        assertTrue("ATF (direct, screen reader on) did not report: $error; ATF sees ${atfReport()}", error != null)
    }

    @Test fun compose_hook_with_a_screen_reader_on_reports_a_small_unlabelled_button() {
        screenReaderOn(rule.activity)
        rule.enableAccessibilityChecks()
        bad()
        val error = runCatching { rule.onAllNodes(isRoot()).tryPerformAccessibilityChecks() }.exceptionOrNull()
        assertTrue("Compose's ATF hook (screen reader on) did not report: ATF sees ${atfReport()}", error != null)
    }

    /** The same with Compose's own accessibility test switch on. */
    @Test fun direct_atf_with_compose_accessibility_forced_reports_a_small_unlabelled_button() {
        bad()
        val switch = forceComposeAccessibility(rule.activity.window.decorView)
        rule.waitForIdle()
        val error = runCatching { atfCheckAllWindows() }.exceptionOrNull()
        assertTrue("ATF (direct, forced: $switch) did not report: $error; ATF sees ${atfReport()}", error != null)
    }
}
