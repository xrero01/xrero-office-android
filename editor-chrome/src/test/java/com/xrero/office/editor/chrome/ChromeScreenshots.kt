package com.xrero.office.editor.chrome

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureScreenRoboImage
import com.xrero.office.editor.chrome.bridge.CallResult
import com.xrero.office.editor.chrome.bridge.CopyNoticeText
import com.xrero.office.editor.chrome.bridge.EditorState
import com.xrero.office.editor.chrome.bridge.SaveOutcome
import com.xrero.office.editor.chrome.bridge.SelectionMath
import com.xrero.office.editor.chrome.testing.FakeEditorBridge
import com.xrero.office.editor.chrome.ui.SheetKeyBar
import com.xrero.office.editor.chrome.ui.XreroChromeTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Screenshots of the chrome, EN / AR × light / dark × phone / tablet, plus (light) font size 130 % / 200 %, a 360 dp
 * narrow phone, phone landscape and a foldable's inner screen (plan M3 / M5 / §9.6 / §9.8: the screenshot gate's
 * inputs). Recorded to build/outputs/roborazzi/<scene>_<lang>_<theme>_<device>.png; CI uploads them. The page under
 * the chrome is a plain stand-in drawing (FakePage), not the editor.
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
     * segment and lose its second line (only «تعبئة» was visible). Every label: one line, not ellipsized, no overflow,
     * laid out at its whole width and inside its segment (segmentLabelProblems).
     */
    private fun pdfModeLabelsFit() {
        val res = RuntimeEnvironment.getApplication()
        val problems = rule.segmentLabelProblems(
            listOf(
                "xr-pdf-mode-annotate" to res.getString(R.string.xrc_pdf_annotate),
                "xr-pdf-mode-fill" to res.getString(R.string.xrc_pdf_fill),
            ),
        )
        assertTrue(problems.joinToString("; "), problems.isEmpty())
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

    // a Latin name in the Arabic title: "Report (1)" keeps its order (no "(Report (1")
    @Test fun word_title_latin_name() {
        rule.chrome(DocKind.WORD, fileName = "Report (1).docx", lang = lang, dark = dark,
            state = EditorState(canUndo = true, saved = false, modified = true))
        shot("word_title_latin_name")
    }

    // the dialog is written - and laid out - in the language being switched TO
    @Test fun language_confirm() {
        rule.chrome(DocKind.WORD, fileName = "$name.docx", lang = lang, dark = dark)
        rule.onNodeWithTag("xr-bar-more").performClick()
        rule.onNodeWithTag("xr-nav-lang").performClick()
        rule.onNodeWithTag("xr-nav-lang-" + if (lang == "ar") "en" else "ar").performClick()
        shot("language_confirm")
    }

    @Test fun word_format_insert() {
        rule.chrome(DocKind.WORD, fileName = "$name.docx", lang = lang, dark = dark)
        rule.onNodeWithTag("xr-bar-format").performClick()
        rule.onNodeWithTag("xr-fmt-tab-insert").performClick()
        shot("word_format_insert")
    }

    @Test fun selection_toolbar() {
        val c = rule.chrome(DocKind.WORD, fileName = "$name.docx", lang = lang, dark = dark)
        c.bridge.event("editmenu", """{"x":40,"y":220,"w":60,"h":28,"type":"text","sel":true,"ro":false}""")
        shot("selection_toolbar")
        // narrow windows / large text: what did not fit is behind the toolbar's own overflow
        if (rule.onAllNodesWithTag("xr-sel-more", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()) {
            rule.onNodeWithTag("xr-sel-more", useUnmergedTree = true).performClick()
            shot("selection_toolbar_overflow")
        }
    }

    // "2 cells selected" in the Arabic dual
    @Test fun sheet_sum_sheet() {
        rule.chrome(DocKind.CELL, fileName = (if (lang == "ar") "الميزانية الشهرية" else "Monthly budget") + ".xlsx", lang = lang, dark = dark,
            state = EditorState(canUndo = true, cell = "B2:B3", math = SelectionMath.fromWire("2|2|5000|2500|1200|3800")))
        rule.onNodeWithTag("xr-sum").performClick()
        shot("sheet_sum_sheet")
    }

    // the formula keys above the keyboard: ( and ) are never mirrored
    @Test fun sheet_keys() {
        val bridge = FakeEditorBridge()
        rule.setContent {
            XreroChromeTheme(dark) {
                Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface)) {
                    Column(Modifier.align(Alignment.BottomCenter)) {
                        SheetKeyBar(rememberEditorChromeSession(bridge, DocKind.CELL, "Budget.xlsx", lang, formulaKeyRow = true))
                    }
                }
            }
        }
        shot("sheet_keys")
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

// font size 130 % / 200 % (Android 14+ non-linear), plan §9.6 screenshot gate
@Config(qualifiers = "ar-ldrtl-w411dp-h891dp-port-notnight-xhdpi", fontScale = 1.3f) class ShotsArLightPhoneFont130 : ChromeScreenshots("ar", false, "phone_font130")
@Config(qualifiers = "ar-ldrtl-w411dp-h891dp-port-notnight-xhdpi", fontScale = 2.0f) class ShotsArLightPhoneFont200 : ChromeScreenshots("ar", false, "phone_font200")
@Config(qualifiers = "en-w411dp-h891dp-port-notnight-xhdpi", fontScale = 2.0f) class ShotsEnLightPhoneFont200 : ChromeScreenshots("en", false, "phone_font200")
// a small phone / raised display size (360 x 740 dp)
@Config(qualifiers = "ar-ldrtl-w360dp-h740dp-port-notnight-xhdpi") class ShotsArLightNarrow : ChromeScreenshots("ar", false, "narrow")
@Config(qualifiers = "en-w360dp-h740dp-port-notnight-xhdpi") class ShotsEnLightNarrow : ChromeScreenshots("en", false, "narrow")
// phone landscape (891 x 411 dp: wide layout, short height)
@Config(qualifiers = "ar-ldrtl-w891dp-h411dp-land-notnight-xhdpi") class ShotsArLightLandscape : ChromeScreenshots("ar", false, "landscape")
@Config(qualifiers = "en-w891dp-h411dp-land-notnight-xhdpi") class ShotsEnLightLandscape : ChromeScreenshots("en", false, "landscape")
// a foldable's inner screen, unfolded (673 x 841 dp, medium width)
@Config(qualifiers = "ar-ldrtl-w673dp-h841dp-port-notnight-xhdpi") class ShotsArLightFoldable : ChromeScreenshots("ar", false, "foldable")
@Config(qualifiers = "en-w673dp-h841dp-port-notnight-xhdpi") class ShotsEnLightFoldable : ChromeScreenshots("en", false, "foldable")
