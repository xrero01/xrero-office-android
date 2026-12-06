package com.xrero.office.editor.chrome

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import com.xrero.office.editor.chrome.bridge.CallResult
import com.xrero.office.editor.chrome.bridge.EditorState
import com.xrero.office.editor.chrome.bridge.SelectionMath
import com.xrero.office.editor.chrome.ui.SheetKeyBar
import com.xrero.office.editor.chrome.ui.XreroChromeTheme
import com.xrero.office.editor.chrome.testing.FakeEditorBridge
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Spreadsheet, presentation, PDF and reading-view chrome: each control sends its hook and follows the state. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xhdpi")
class KindChromeTest {
    @get:Rule val rule = createComposeRule()

    private fun tag(t: String) = rule.onNodeWithTag(t, useUnmergedTree = true)
    private fun count(t: String) = rule.onAllNodesWithTag(t, useUnmergedTree = true).fetchSemanticsNodes().size

    // ---- spreadsheets

    @Test fun sum_capsule_and_sheet() {
        val c = rule.chrome(DocKind.CELL)
        assertEquals(0, count("xr-sum"))
        c.bridge.diff("""{"math":"5|4|1288|322|12|1000","cell":"B2:B6"}"""); rule.waitForIdle()
        tag("xr-sum").assertIsDisplayed()
        rule.onNodeWithText("1,288", useUnmergedTree = true).assertIsDisplayed()
        tag("xr-sum").performClick()
        tag("xr-sum-value-average").assertIsDisplayed()
        tag("xr-sum-insert-average").performClick()
        assertTrue(c.bridge.calls.contains("return window.__xrCellFunc ? __xrCellFunc('AVERAGE') : 'no cell function';"))
        tag("xr-sum").performClick()
        tag("xr-sum-insert-count").performClick()
        assertTrue(c.bridge.calls.contains("return window.__xrCellFunc ? __xrCellFunc('COUNTA') : 'no cell function';"))
    }

    @Test fun no_capsule_for_one_cell_or_text_only() {
        val c = rule.chrome(DocKind.CELL, state = EditorState(math = SelectionMath.fromWire("1|1|5|5|5|5")))
        assertEquals(0, count("xr-sum"))
        c.bridge.diff("""{"math":"4|0||||"}"""); rule.waitForIdle()
        assertEquals(0, count("xr-sum"))
    }

    @Test fun formula_keys() {
        val bridge = FakeEditorBridge()
        lateinit var session: EditorChromeSession
        rule.setContent {
            XreroChromeTheme(false) {
                session = rememberEditorChromeSession(bridge, DocKind.CELL, "Budget.xlsx", "en", formulaKeyRow = true)
                SheetKeyBar(session)
            }
        }
        tag("xr-fk-equals").performClick()
        tag("xr-fk-sep").performScrollTo().performClick()       // the key row scrolls on a narrow phone
        tag("xr-fk-commit").performClick()
        tag("xr-fk-hide").performClick()
        val keys = bridge.callsTo("__xrCellKey?__xrCellKey(").map { it.substringAfter("__xrCellKey('").substringBefore("')") }
        assertEquals(listOf("=", "sep", "commit"), keys)
        assertEquals(1, bridge.keyboardHidden)
        // with no cell open the key is typed instead (it opens the cell like a typed letter)
        bridge.reply("__xrCellKey", "not editing:(")
        tag("xr-fk-open").performScrollTo().performClick()
        assertEquals(listOf("("), bridge.typed)
    }

    // ---- presentations

    @Test fun slide_strip_thumbnails_and_go() {
        val bridge = FakeEditorBridge()
        bridge.replies["__xrSlideThumbs"] = { CallResult(thumbsJson(3)) }
        val c = rule.chrome(DocKind.SLIDE, bridge = bridge)
        bridge.diff("""{"slides":3,"slide":0}"""); rule.waitForIdle()
        tag("xr-slide-strip").assertIsDisplayed()
        tag("xr-slide-thumb-0").assertIsSelected()
        tag("xr-slide-thumb-2").assertIsDisplayed()
        assertTrue(bridge.calls.any { it.startsWith("return window.__xrSlideThumbs ? __xrSlideThumbs(0, 7,") })
        assertEquals(3, c.session.slides.thumbs.size)
        assertEquals(setOf(2), c.session.slides.hidden)
        tag("xr-slide-thumb-1").performClick()
        assertTrue(bridge.calls.contains("return window.__xrSlideDo ? __xrSlideDo('go', 1, undefined) : 'no slides';"))
    }

    @Test fun slide_long_press_menu() {
        val bridge = FakeEditorBridge()
        bridge.replies["__xrSlideThumbs"] = { CallResult(thumbsJson(3)) }
        rule.chrome(DocKind.SLIDE, bridge = bridge)
        bridge.diff("""{"slides":3,"slide":1}"""); rule.waitForIdle()
        tag("xr-slide-thumb-1").performTouchInput { longClick() }
        tag("xr-slide-duplicate").performClick()
        assertTrue(bridge.calls.contains("return window.__xrSlideDo ? __xrSlideDo('duplicate', 1, undefined) : 'no slides';"))
        tag("xr-slide-thumb-2").performTouchInput { longClick() }
        tag("xr-slide-hide").performClick()                 // slide 3 is hidden: the entry shows it again
        assertTrue(bridge.calls.contains("return window.__xrSlideDo ? __xrSlideDo('hide', 2, false) : 'no slides';"))
        tag("xr-slide-thumb-2").performTouchInput { longClick() }
        assertEquals(0, count("xr-slide-later"))            // the last slide cannot move later
        tag("xr-slide-delete").performClick()
        assertTrue(bridge.calls.contains("return window.__xrSlideDo ? __xrSlideDo('delete', 2, undefined) : 'no slides';"))
    }

    @Test fun add_slide_with_a_layout() {
        val bridge = FakeEditorBridge()
        bridge.reply("__xrSlideLayouts", """[{"idx":0,"title":"Title Slide","img":""},{"idx":5,"title":"Two Content","img":""}]""")
        rule.chrome(DocKind.SLIDE, bridge = bridge)
        bridge.diff("""{"slides":1,"slide":0}"""); rule.waitForIdle()
        tag("xr-slide-add").performClick()
        rule.onNodeWithText("Two Content").assertIsDisplayed()
        tag("xr-slide-layout-1").performClick()
        assertTrue(bridge.calls.contains("return window.__xrSlideDo ? __xrSlideDo('add', 0, 5) : 'no slides';"))
    }

    @Test fun add_slide_without_layouts() {
        val bridge = FakeEditorBridge()
        bridge.reply("__xrSlideLayouts", "[]")
        rule.chrome(DocKind.SLIDE, bridge = bridge)
        bridge.diff("""{"slides":2,"slide":1}"""); rule.waitForIdle()
        tag("xr-slide-add").performClick()
        tag("xr-slide-layout-default").performClick()
        assertTrue(bridge.calls.contains("return window.__xrSlideDo ? __xrSlideDo('add', 1, undefined) : 'no slides';"))
    }

    @Test fun present_full_screen_and_end() {
        val c = rule.chrome(DocKind.SLIDE)
        tag("xr-bar-present").performClick()
        assertTrue(c.bridge.calls.contains("return window.__xrPresent ? __xrPresent('start') : 'no present';"))
        tag("xr-present-overlay").assertIsDisplayed()
        assertEquals(0, count("xr-bar-back"))               // the bar steps aside
        assertEquals(0, count("xr-slide-strip"))
        tag("xr-present-overlay").performClick()            // a tap = next
        rule.mainClock.advanceTimeBy(600)
        tag("xr-present-end").performClick()
        assertTrue(c.bridge.calls.contains("return window.__xrPresent ? __xrPresent('end') : 'no present';"))
        assertEquals(0, count("xr-present-overlay"))
        tag("xr-bar-back").assertIsDisplayed()
    }

    @Test fun a_show_started_in_the_editor_takes_the_overlay() {
        val c = rule.chrome(DocKind.SLIDE)
        c.bridge.diff("""{"presenting":true,"showSlide":2}"""); rule.waitForIdle()
        tag("xr-present-overlay").assertIsDisplayed()
        c.bridge.diff("""{"presenting":false}"""); rule.waitForIdle()
        assertEquals(0, count("xr-present-overlay"))
    }

    // ---- PDF

    @Test fun pdf_annotate_tools() {
        val c = rule.chrome(DocKind.PDF)
        tag("xr-pdf-bar").assertIsDisplayed()
        tag("xr-pdf-highlight").performClick()
        assertTrue(c.bridge.calls.contains("return window.__xrPdfTool ? __xrPdfTool('highlight','FFD60A',100) : 'no pdf bar';"))
        tag("xr-pdf-highlight").assertIsSelected()
        tag("xr-pdf-done").assertIsDisplayed()
        assertEquals(0, count("xr-pdf-mode"))
        // a new colour goes to the tool that is on
        tag("xr-pdf-color").performClick()
        tag("xr-pdf-color-0A84FF").performClick()
        assertTrue(c.bridge.calls.contains("return window.__xrPdfTool ? __xrPdfTool('highlight','0A84FF',100) : 'no pdf bar';"))
        tag("xr-pdf-done").performClick()
        assertTrue(c.bridge.calls.last { it.contains("__xrPdfTool") }.contains("__xrPdfTool('none','0A84FF',100)"))
        tag("xr-pdf-mode").assertIsDisplayed()
        tag("xr-pdf-note").performClick()
        assertTrue(c.bridge.calls.contains("return window.__xrPdfAdd ? __xrPdfAdd('note') : 'no pdf bar';"))
    }

    @Test fun pdf_fill_and_sign() {
        val c = rule.chrome(DocKind.PDF)
        tag("xr-pdf-mode-fill").performClick()
        tag("xr-pdf-text").performClick()
        assertTrue(c.bridge.calls.contains("return window.__xrPdfAdd ? __xrPdfAdd('text') : 'no pdf bar';"))
        tag("xr-pdf-check").performClick()
        assertEquals("check.png", c.bridge.staged.single().first)
        assertTrue(c.bridge.calls.contains("return window.__xrPdfPlace ? __xrPdfPlace('check',6.0,6.0) : 'no pdf bar';"))
        tag("xr-pdf-date").performClick()
        assertTrue(c.bridge.calls.any { it.startsWith("return window.__xrPdfPlace ? __xrPdfPlace('date',") })
        // no signature kept yet: the sheet opens
        tag("xr-pdf-signature").performClick()
        tag("xr-sig-sheet").assertIsDisplayed()
        tag("xr-sig-source-1").performClick()
        tag("xr-sig-name").performTextInput("Moustafa")
        tag("xr-sig-owner-1").performClick()               // someone else, once: not kept
        tag("xr-sig-insert").performClick()
        assertTrue(c.bridge.calls.any { it.startsWith("return window.__xrPdfPlace ? __xrPdfPlace('signature',45.0,") })
        assertEquals(false, c.session.pdfModel.hasMySignature)
    }

    @Test fun my_signature_is_kept_on_this_device_and_inserted_in_two_taps() {
        val c = rule.chrome(DocKind.PDF)
        tag("xr-pdf-mode-fill").performClick()
        tag("xr-pdf-signature").performClick()
        tag("xr-sig-source-1").performClick()
        tag("xr-sig-name").performTextInput("Moustafa")
        tag("xr-sig-insert").performClick()                // "My signature" is the default owner
        assertTrue(c.session.pdfModel.hasMySignature)
        c.bridge.clear()
        tag("xr-pdf-signature").performClick()
        tag("xr-pdf-sig-mine").performClick()
        assertTrue(c.bridge.calls.any { it.startsWith("return window.__xrPdfPlace ? __xrPdfPlace('signature',45.0,") })
        assertEquals("signature.png", c.bridge.staged.last().first)
        tag("xr-pdf-signature").performClick()
        tag("xr-pdf-sig-delete").performClick()
        assertEquals(false, c.session.pdfModel.hasMySignature)
    }

    @Test fun pdf_place_failure_drops_the_staged_picture() {
        val c = rule.chrome(DocKind.PDF)
        c.bridge.reply("__xrPdfPlace", "no pdf editor")
        tag("xr-pdf-mode-fill").performClick()
        tag("xr-pdf-cross").performClick()
        assertEquals(1, c.bridge.stagedCleared)
    }

    @Test fun pdf_bar_hidden_while_reading() {
        rule.chrome(DocKind.PDF, reading = true)
        assertEquals(0, count("xr-pdf-bar"))
        tag("xr-bar-edit").assertIsDisplayed()
    }

    // ---- reading view

    @Test fun ready_applies_the_reading_mode() {
        val c = rule.chrome(DocKind.WORD, reading = true, ready = false)
        c.bridge.event("ready"); rule.waitForIdle()
        assertTrue(c.bridge.calls.contains("return window.__xrReadMode ? __xrReadMode(true) : 'no reading view';"))
        assertEquals(0, count("xr-bar-undo"))
        assertEquals(0, count("xr-bar-format"))
    }

    @Test fun edit_and_back_to_reading_on_a_phone() {
        val c = rule.chrome(DocKind.WORD, reading = true)
        tag("xr-bar-edit").performClick()
        assertTrue(c.bridge.calls.contains("return window.__xrReadMode ? __xrReadMode(false) : 'no reading view';"))
        tag("xr-bar-undo").assertIsDisplayed()
        assertEquals(0, count("xr-bar-edit"))               // phone: Done lives in ⋮ while editing
        tag("xr-bar-more").performClick()
        tag("xr-menu-reading").performClick()
        assertTrue(c.bridge.calls.contains("return window.__xrReadMode ? __xrReadMode(true) : 'no reading view';"))
        assertEquals(true, c.session.readingMemory?.reading("content://test/Letter.docx"))
    }

    @Test fun page_capsule_opens_go_to_page() {
        val c = rule.chrome(DocKind.WORD, reading = true)
        assertEquals(0, count("xr-read-page"))              // no count yet: no made-up "1 / 1"
        rule.mainClock.autoAdvance = false                  // the capsule fades on a timer: drive the clock by hand
        c.bridge.diff("""{"pages":12,"page":2}""")
        rule.mainClock.advanceTimeBy(300)
        rule.onNodeWithText("3 / 12", useUnmergedTree = true).assertIsDisplayed()
        tag("xr-read-page").performClick()
        assertTrue(c.session.goToPageShown)
        // (Robolectric runs in non-touch mode: a dialog window focuses its text field and the blinking cursor never
        // lets the test clock idle, so the dialog itself is not driven here; its logic is goToPageIndex below)
        c.session.goToPageShown = false
        assertTrue(c.bridge.callsTo("__xrReadGoTo(").isEmpty())
    }

    @Test fun go_to_page_reads_any_digits_and_clamps() {
        assertEquals(4, com.xrero.office.editor.chrome.ui.goToPageIndex("٥", 12))      // Arabic-Indic 5
        assertEquals(4, com.xrero.office.editor.chrome.ui.goToPageIndex("۵", 12))      // Persian 5
        assertEquals(11, com.xrero.office.editor.chrome.ui.goToPageIndex("99", 12))
        assertEquals(6, com.xrero.office.editor.chrome.ui.goToPageIndex("7", 0))            // count not known yet
        assertEquals(null, com.xrero.office.editor.chrome.ui.goToPageIndex("abc", 12))
        assertEquals(null, com.xrero.office.editor.chrome.ui.goToPageIndex("0", 12))
    }

    @Test fun page_capsule_fades_after_scrolling() {
        val c = rule.chrome(DocKind.PDF, reading = true)
        rule.mainClock.autoAdvance = false
        c.bridge.diff("""{"pages":4,"page":0}""")
        rule.mainClock.advanceTimeBy(300)
        tag("xr-read-page").assertIsDisplayed()
        rule.mainClock.advanceTimeBy(2500)
        assertEquals(0, count("xr-read-page"))
        c.bridge.diff("""{"page":1}""")                     // a page change shows it again
        rule.mainClock.advanceTimeBy(300)
        rule.onNodeWithText("2 / 4", useUnmergedTree = true).assertIsDisplayed()
    }
}
