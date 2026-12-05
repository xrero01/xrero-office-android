package com.xrero.office.editor.chrome

import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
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
 * keys, PDF bars, slides strip, reading capsule - ChromeStateWalk) the checks of [a11yGate] run:
 *  - every node a finger can tap has a laid-out box of at least 48 x 48 dp ([tapBox] - NOT Compose's touch bounds,
 *    which are 48 dp for any clickable) and a spoken label;
 *  - no text is drawn cut: shorter than its lines, wider than its box, or past its line limit;
 *  - the file name and its status line stay inside the top bar's 56 dp row;
 * and the Insert tab's table grid is 48 dp cells at least 8 dp apart ([assertInsertGrid]).
 * A defect of this kind fails CI here, before a device run. GateControlTest proves each check can fail.
 *
 * Google's Accessibility Test Framework is NOT run here: under Robolectric it sees only the Views (DecorView ...
 * AndroidComposeView), never the Compose nodes inside, so a 20 dp button with no label passes it (Compose's
 * enableAccessibilityChecks hook, ATF's validator called directly, and either with a screen reader reported on, all
 * tried in CI run 47575575730). It runs on the CI emulator instead: src/androidTest (DeviceAccessibilityTest walks the
 * same states with Compose's enableAccessibilityChecks), editor-chrome.yml job "device".
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
abstract class AccessibilityGate(private val lang: String, private val where: String) {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private val walk by lazy { ChromeStateWalk(rule, lang) { state -> rule.a11yGate("$where, $state") } }

    @Test fun word_states() { walk.word() }

    @Test fun insert_grid() { walk.insertTab { state -> rule.assertInsertGrid("$where, $state") } }

    @Test fun sheet_states() { walk.sheet() }

    @Test fun formula_keys() { walk.formulaKeys() }

    @Test fun pdf_states() { walk.pdf() }

    @Test fun slides_state() { walk.slides() }

    @Test fun reading_state() { walk.reading() }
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
