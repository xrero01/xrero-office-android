package com.xrero.office.editor.chrome

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.TextLayoutResult
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureScreenRoboImage
import com.xrero.office.editor.chrome.bridge.CallResult
import com.xrero.office.editor.chrome.bridge.CopyNoticeText
import com.xrero.office.editor.chrome.bridge.EditorState
import com.xrero.office.editor.chrome.bridge.SaveOutcome
import com.xrero.office.editor.chrome.bridge.SelectionMath
import com.xrero.office.editor.chrome.testing.FakeEditorBridge
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Screenshots of the chrome, EN / AR × light / dark × phone / tablet (plan M3 / M5: the screenshot gate's inputs).
 * Recorded to build/outputs/roborazzi/<scene>_<lang>_<theme>_<device>.png; CI uploads them. The page under the
 * chrome is a plain stand-in drawing (FakePage), not the editor.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
abstract class ChromeScreenshots(private val lang: String, private val dark: Boolean, private val device: String) {
    @get:Rule val rule = createComposeRule()

    @OptIn(ExperimentalRoborazziApi::class)
    private fun shot(scene: String) {
        rule.waitForIdle()
        rule.mainClock.advanceTimeBy(1000)
        captureScreenRoboImage("build/outputs/roborazzi/${scene}_${lang}_${if (dark) "dark" else "light"}_$device.png")
    }

    private val name get() = if (lang == "ar") "خطاب العرض" else "Offer letter"

    @Test fun word_editing() {
        rule.chrome(DocKind.WORD, fileName = "$name.docx", lang = lang, dark = dark,
            state = EditorState(canUndo = true, saved = false, modified = true))
        shot("word_editing")
    }

    @Test fun word_reading() {
        val c = rule.chrome(DocKind.WORD, fileName = "$name.docx", lang = lang, dark = dark, reading = true)
        rule.mainClock.autoAdvance = false
        c.bridge.diff("""{"pages":6,"page":1}""")
        rule.mainClock.advanceTimeBy(400)
        captureScreenRoboImage("build/outputs/roborazzi/word_reading_${lang}_${if (dark) "dark" else "light"}_$device.png")
        rule.mainClock.autoAdvance = true
    }

    @Test fun word_format_sheet() {
        rule.chrome(DocKind.WORD, fileName = "$name.docx", lang = lang, dark = dark,
            state = EditorState(bold = true, fontName = if (lang == "ar") "Cairo" else "Carlito", fontSize = 12.0, style = "Heading 1", textColor = "1F7A8C"))
        rule.onNodeWithTag("xr-bar-format").performClick()
        shot("word_format_sheet")
    }

    @Test fun word_format_paragraph() {
        rule.chrome(DocKind.WORD, fileName = "$name.docx", lang = lang, dark = dark,
            state = EditorState(direction = if (lang == "ar") EditorState.Direction.RTL else EditorState.Direction.LTR,
                alignment = EditorState.Alignment.RIGHT, list = EditorState.ListKind.BULLET, lineSpacing = 1.15, fontSize = 12.0))
        rule.onNodeWithTag("xr-bar-format").performClick()
        rule.onNodeWithTag("xr-fmt-tab-paragraph").performClick()
        shot("word_format_paragraph")
    }

    @Test fun word_menu() {
        rule.chrome(DocKind.WORD, fileName = "$name.docx", lang = lang, dark = dark, state = EditorState(canUndo = true))
        rule.onNodeWithTag("xr-bar-more").performClick()
        shot("word_menu")
    }

    @Test fun word_document_info() {
        val c = rule.chrome(DocKind.WORD, fileName = "$name.docx", lang = lang, dark = dark)
        rule.onNodeWithTag("xr-bar-more").performClick()
        rule.onNodeWithTag("xr-menu-info").performClick()
        c.bridge.event("docinfo", """{"pages":3,"words":1250,"chars":6012,"charsSpaces":7204,"paragraphs":41}""")
        shot("word_document_info")
    }

    @Test fun sheet_sum() {
        rule.chrome(DocKind.CELL, fileName = (if (lang == "ar") "الميزانية الشهرية" else "Monthly budget") + ".xlsx", lang = lang, dark = dark,
            state = EditorState(canUndo = true, cell = "B2:B6", math = SelectionMath.fromWire("5|5|12880.5|2576.1|1200|4300")))
        shot("sheet_sum")
    }

    @Test fun slides_strip() {
        val bridge = FakeEditorBridge(EditorState(slides = 5, slide = 1))
        bridge.replies["__xrSlideThumbs"] = { CallResult(thumbsJson(5, 1)) }
        rule.chrome(DocKind.SLIDE, fileName = (if (lang == "ar") "عرض الربع الرابع" else "Q4 review") + ".pptx", lang = lang, dark = dark, bridge = bridge)
        shot("slides_strip")
    }

    @Test fun pdf_annotate() {
        rule.chrome(DocKind.PDF, fileName = (if (lang == "ar") "نموذج الحجز" else "Booking form") + ".pdf", lang = lang, dark = dark)
        if (device == "tablet") pdfModeLabelsFit()
        shot("pdf_annotate")
    }

    @Test fun pdf_fill_and_sign() {
        rule.chrome(DocKind.PDF, fileName = (if (lang == "ar") "نموذج الحجز" else "Booking form") + ".pdf", lang = lang, dark = dark)
        rule.onNodeWithTag("xr-pdf-mode-fill").performClick()
        if (device == "tablet") pdfModeLabelsFit()
        shot("pdf_fill_and_sign")
    }

    /**
     * Tablet: the PDF bar's two segments show their whole words on one line - «تعبئة وتوقيع» used to wrap inside the
     * segment and lose its second line (only «تعبئة» was visible). Every label: one line, not ellipsized, no overflow.
     */
    private fun pdfModeLabelsFit() {
        rule.waitForIdle()
        val res = RuntimeEnvironment.getApplication()
        for (label in listOf(res.getString(R.string.xrc_pdf_annotate), res.getString(R.string.xrc_pdf_fill))) {
            val nodes = rule.onAllNodes(hasText(label), useUnmergedTree = true).fetchSemanticsNodes()
            assertTrue("'$label' is on the PDF bar", nodes.isNotEmpty())
            for (n in nodes) {
                val layouts = mutableListOf<TextLayoutResult>()
                n.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(layouts)
                val r = layouts.firstOrNull() ?: continue
                assertFalse(
                    "'$label' does not fit its segment: lines=${r.lineCount}, ellipsized=${r.isLineEllipsized(0)}, overflow=${r.hasVisualOverflow}",
                    r.lineCount != 1 || r.isLineEllipsized(0) || r.hasVisualOverflow,
                )
            }
        }
    }

    // ---- leaving the editor: the save problem dialog (failed / still saving) and the copy notice (review findings)

    @Test fun save_failed_dialog() {
        val c = rule.chrome(DocKind.WORD, fileName = "$name.docx", lang = lang, dark = dark,
            state = EditorState(canUndo = true, saved = false, modified = true))
        c.bridge.saveOutcomes += SaveOutcome.Failed("x2t")
        rule.runOnIdle { c.session.close { c.host.leave() } }
        shot("save_failed_dialog")
    }

    @Test fun save_slow_dialog() {
        val c = rule.chrome(DocKind.WORD, fileName = "$name.docx", lang = lang, dark = dark,
            state = EditorState(canUndo = true, saved = false, modified = true))
        c.bridge.holdSaves = true
        rule.runOnIdle { c.session.close { c.host.leave() } }
        rule.waitForIdle()
        org.robolectric.shadows.ShadowLooper.idleMainLooper(EditorChromeSession.CLOSE_WAIT_MS + 1, java.util.concurrent.TimeUnit.MILLISECONDS)
        shot("save_slow_dialog")
    }

    @Test fun save_copy_notice() {
        val c = rule.chrome(DocKind.WORD, fileName = "$name.docx", lang = lang, dark = dark,
            state = EditorState(canUndo = true, saved = false, modified = true))
        val notice = if (lang == "ar") {
            CopyNoticeText("تعذّر الحفظ في الملف الأصلي", "تعديلاتك محفوظة في نسخة داخل إكسريرو أوفيس.", "$name 2.docx")
        } else {
            CopyNoticeText("Couldn't save to the original", "Your changes are saved in a copy in Xrero Office.", "$name 2.docx")
        }
        c.bridge.saveOutcomes += SaveOutcome.SavedElsewhere(notice)
        rule.runOnIdle { c.session.close { c.host.leave() } }
        shot("save_copy_notice")
    }
}

// phone: Pixel 8 class (411 x 891 dp); tablet: Pixel Tablet landscape (1280 x 800 dp)
@Config(qualifiers = "en-w411dp-h891dp-port-notnight-xhdpi") class ShotsEnLightPhone : ChromeScreenshots("en", false, "phone")
@Config(qualifiers = "en-w411dp-h891dp-port-night-xhdpi") class ShotsEnDarkPhone : ChromeScreenshots("en", true, "phone")
@Config(qualifiers = "ar-ldrtl-w411dp-h891dp-port-notnight-xhdpi") class ShotsArLightPhone : ChromeScreenshots("ar", false, "phone")
@Config(qualifiers = "ar-ldrtl-w411dp-h891dp-port-night-xhdpi") class ShotsArDarkPhone : ChromeScreenshots("ar", true, "phone")
@Config(qualifiers = "en-w1280dp-h800dp-land-notnight-mdpi") class ShotsEnLightTablet : ChromeScreenshots("en", false, "tablet")
@Config(qualifiers = "en-w1280dp-h800dp-land-night-mdpi") class ShotsEnDarkTablet : ChromeScreenshots("en", true, "tablet")
@Config(qualifiers = "ar-ldrtl-w1280dp-h800dp-land-notnight-mdpi") class ShotsArLightTablet : ChromeScreenshots("ar", false, "tablet")
@Config(qualifiers = "ar-ldrtl-w1280dp-h800dp-land-night-mdpi") class ShotsArDarkTablet : ChromeScreenshots("ar", true, "tablet")
