package com.xrero.office.editor.chrome

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Font size 200 % (Android 14+ non-linear scaling), plan §9.6: no clipped Arabic ascenders or descenders. The 56 dp
 * top bar keeps the file name and its Opening… / Saved line whole (the bar caps its own text size, as iOS caps the
 * same title at accessibility1), and the format sheet's tab names stay whole.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xhdpi", fontScale = 2.0f)
class LargeFontTest {
    @get:Rule val rule = createComposeRule()

    private fun tag(t: String) = rule.onNodeWithTag(t, useUnmergedTree = true)

    private fun titleAndStatusWhole(lang: String) {
        assertEquals("the test runs at font size 200 %", 2f, rule.density.fontScale, 0.01f)
        rule.chrome(DocKind.WORD, fileName = if (lang == "ar") "خطاب العرض.docx" else "Offer letter.docx", lang = lang, ready = false)
        for (t in listOf("xr-bar-title", "xr-bar-status")) {
            val n = tag(t).fetchSemanticsNode()
            val l = checkNotNull(n.textLayout())
            assertFalse("$lang $t: drawn shorter than its line (${l.size.height} px of ${l.multiParagraph.height})", l.didOverflowHeight)
            assertTrue("$lang $t: cut by the bar (${n.boundsInRoot.height} px visible of ${n.size.height})", n.boundsInRoot.height >= n.size.height - 1f)
        }
    }

    @Test fun title_and_status_line_stay_whole() { titleAndStatusWhole("en") }

    @Config(qualifiers = "ar-ldrtl-w411dp-h891dp-xhdpi", fontScale = 2.0f)
    @Test fun title_and_status_line_stay_whole_in_arabic() { titleAndStatusWhole("ar") }

    private fun formatTabsWhole(lang: String) {
        rule.chrome(DocKind.WORD, lang = lang)
        tag("xr-bar-format").performClick()
        for (t in listOf("xr-fmt-tab-text", "xr-fmt-tab-paragraph", "xr-fmt-tab-insert", "xr-fmt-done")) {
            val texts = rule.textsUnder(t)
            assertTrue("$lang $t has a label", texts.isNotEmpty())
            for ((_, l) in texts) {
                assertFalse("$lang $t: '${l.layoutInput.text}' is cut", l.hasVisualOverflow || l.multiParagraph.didExceedMaxLines)
            }
        }
    }

    @Test fun format_tabs_stay_whole() { formatTabsWhole("en") }

    @Config(qualifiers = "ar-ldrtl-w411dp-h891dp-xhdpi", fontScale = 2.0f)
    @Test fun format_tabs_stay_whole_in_arabic() { formatTabsWhole("ar") }
}
