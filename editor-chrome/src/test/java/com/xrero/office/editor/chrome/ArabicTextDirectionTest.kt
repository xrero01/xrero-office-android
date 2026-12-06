package com.xrero.office.editor.chrome

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.style.ResolvedTextDirection
import com.xrero.office.editor.chrome.bridge.EditorState
import com.xrero.office.editor.chrome.bridge.SelectionMath
import com.xrero.office.editor.chrome.testing.FakeEditorBridge
import com.xrero.office.editor.chrome.ui.SheetKeyBar
import com.xrero.office.editor.chrome.ui.XreroChromeTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Arabic UI, right-to-left layout: what the reader actually SEES. Compose lays a Text out in the layout's direction
 * unless told otherwise, so a lone '(' is drawn mirrored, a Latin name with a trailing ')' is reordered, and text in
 * the other language takes the wrong side. Each check reads the drawn text layout (paragraph direction, glyph boxes).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "ar-ldrtl-w411dp-h891dp-xhdpi")
class ArabicTextDirectionTest {
    @get:Rule val rule = createComposeRule()

    private fun tag(t: String) = rule.onNodeWithTag(t, useUnmergedTree = true)

    @Test fun formula_parentheses_are_never_mirrored() {
        val bridge = FakeEditorBridge()
        rule.setContent {
            XreroChromeTheme(false) {
                SheetKeyBar(rememberEditorChromeSession(bridge, DocKind.CELL, "الميزانية.xlsx", "ar", formulaKeyRow = true))
            }
        }
        for ((key, ch) in listOf("xr-fk-open" to "(", "xr-fk-close" to ")", "xr-fk-colon" to ":", "xr-fk-equals" to "=")) {
            val l = rule.onNode(hasText(ch) and hasAnyAncestor(hasTestTag(key)), useUnmergedTree = true).textLayout()
            // a left-to-right paragraph: '(' is drawn as '(' (a right-to-left one draws the mirrored glyph)
            assertEquals("$key '$ch' paragraph", ResolvedTextDirection.Ltr, l.getParagraphDirection(0))
            assertEquals("$key '$ch' run", ResolvedTextDirection.Ltr, l.getBidiRunDirection(0))
        }
    }

    /** A negative total keeps its minus sign in front ("-15", not "15-"), in the capsule and in the Sum sheet. */
    @Test fun negative_total_keeps_its_minus_sign_in_front() {
        rule.chrome(DocKind.CELL, lang = "ar", state = EditorState(cell = "B2:B3", math = SelectionMath.fromWire("2|2|-15|-7.5|-20|5")))
        fun minusFirst(where: String, l: androidx.compose.ui.text.TextLayoutResult) {
            val s = l.layoutInput.text.text
            assertEquals("$where '$s' paragraph", ResolvedTextDirection.Ltr, l.getParagraphDirection(0))
            val minus = s.indexOf('-')
            val one = s.indexOf('1')
            assertTrue("$where: '-' drawn left of '1' in '$s'", l.getBoundingBox(minus).left < l.getBoundingBox(one).left)
        }
        minusFirst("capsule", rule.textsUnder("xr-sum").map { it.second }.first { it.layoutInput.text.text.contains('-') })
        tag("xr-sum").performClick()
        minusFirst("Sum sheet", tag("xr-sum-value-sum").textLayout())
    }

    /** The reading view's page capsule reads "3 / 12" (page, then the count), not "12 / 3". */
    @Test fun page_capsule_reads_page_then_count() {
        val c = rule.chrome(DocKind.WORD, lang = "ar", reading = true)
        c.bridge.diff("""{"pages":12,"page":2}"""); rule.waitForIdle()
        val l = rule.onNodeWithText("3 / 12", useUnmergedTree = true).textLayout()
        assertEquals(ResolvedTextDirection.Ltr, l.getParagraphDirection(0))
        assertTrue("'3' drawn left of '12'", l.getBoundingBox(0).left < l.getBoundingBox(4).left)
    }

    @Test fun latin_file_name_reads_left_to_right_in_the_arabic_title() {
        rule.chrome(DocKind.WORD, fileName = "Report (1).docx", lang = "ar")
        val l = tag("xr-bar-title").textLayout()
        assertEquals("Report (1)", l.layoutInput.text.text)
        assertEquals(ResolvedTextDirection.Ltr, l.getParagraphDirection(0))
        // the closing parenthesis stays at the END of the name (a right-to-left paragraph moves it to the left)
        val last = l.layoutInput.text.length - 1
        assertTrue("')' after 'R': ${l.getBoundingBox(last)} vs ${l.getBoundingBox(0)}", l.getBoundingBox(last).left > l.getBoundingBox(0).left)
    }

    @Test fun arabic_file_name_stays_right_to_left_in_the_title() {
        rule.chrome(DocKind.WORD, fileName = "تقرير (1).docx", lang = "ar")
        assertEquals(ResolvedTextDirection.Rtl, tag("xr-bar-title").textLayout().getParagraphDirection(0))
    }

    @Test fun english_switch_dialog_reads_left_to_right_from_the_arabic_ui() {
        rule.chrome(DocKind.WORD, lang = "ar")
        tag("xr-bar-more").performClick(); tag("xr-nav-lang").performClick(); tag("xr-nav-lang-en").performClick()
        val title = rule.onNodeWithText("Switch to English?", useUnmergedTree = true).textLayout()
        assertEquals(ResolvedTextDirection.Ltr, title.getParagraphDirection(0))
        val ok = tag("xr-lang-confirm").fetchSemanticsNode().boundsInRoot
        val cancel = tag("xr-lang-cancel").fetchSemanticsNode().boundsInRoot
        assertTrue("English dialog: the confirm button at the right end ($ok, cancel $cancel)", ok.left > cancel.left)
    }

    @Config(qualifiers = "en-w411dp-h891dp-xhdpi")
    @Test fun arabic_switch_dialog_reads_right_to_left_from_the_english_ui() {
        rule.chrome(DocKind.WORD, lang = "en")
        tag("xr-bar-more").performClick(); tag("xr-nav-lang").performClick(); tag("xr-nav-lang-ar").performClick()
        val message = rule.onNodeWithText(RuntimeEnvironment.getApplication().getString(R.string.xrc_switch_ar_message), useUnmergedTree = true)
        assertEquals(ResolvedTextDirection.Rtl, message.textLayout().getParagraphDirection(0))
        val ok = tag("xr-lang-confirm").fetchSemanticsNode().boundsInRoot
        val cancel = tag("xr-lang-cancel").fetchSemanticsNode().boundsInRoot
        assertTrue("Arabic dialog: the confirm button at the left end ($ok, cancel $cancel)", ok.left < cancel.left)
    }

    @Test fun file_size_reads_number_then_unit() {
        val c = rule.chrome(DocKind.WORD, lang = "ar")
        tag("xr-bar-more").performClick(); tag("xr-menu-info").performClick()
        c.bridge.event("docinfo", """{"pages":3,"words":1250}"""); rule.waitForIdle()
        val l = rule.textsUnder("xr-docinfo-size").map { it.second }.first { t -> t.layoutInput.text.any { it in '0'..'9' } }
        val s = l.layoutInput.text.text
        assertFalse("no left-to-right isolate around an Arabic size: $s", s.contains('⁦'))
        val digit = s.indexOfFirst { it in '0'..'9' }
        val letter = s.indexOfFirst { it in 'ء'..'ي' }
        assertTrue("the unit is Arabic in '$s'", letter >= 0)
        val dx = l.getBoundingBox(digit).left
        val lx = l.getBoundingBox(letter).left
        // right to left: what is read first is drawn further right
        if (digit < letter) assertTrue("number right of the unit: '$s' ($dx vs $lx)", dx > lx)
        else assertTrue("unit right of the number: '$s' ($lx vs $dx)", lx > dx)
    }

    @Test fun two_cells_selected_reads_as_the_arabic_dual() {
        rule.chrome(DocKind.CELL, lang = "ar", state = EditorState(cell = "B2:B3", math = SelectionMath.fromWire("2|2|30|15|10|20")))
        tag("xr-sum").performClick()
        rule.onNodeWithText("خليتان محددتان").assertIsDisplayed()
    }

    @Test fun eleven_cells_selected_takes_the_singular_noun() {
        rule.chrome(DocKind.CELL, lang = "ar", state = EditorState(cell = "B2:B12", math = SelectionMath.fromWire("11|11|66|6|1|11")))
        tag("xr-sum").performClick()
        rule.onNodeWithText("11 خلية محددة").assertIsDisplayed()
    }

    @Test fun ok_and_signature_label_keep_tanween_on_the_letter_before_alif() {
        val ctx = RuntimeEnvironment.getApplication()
        assertEquals("حسنًا", ctx.getString(R.string.xrc_ok))
        assertFalse(ctx.getString(R.string.xrc_sig_label).contains("اً"))
    }
}
