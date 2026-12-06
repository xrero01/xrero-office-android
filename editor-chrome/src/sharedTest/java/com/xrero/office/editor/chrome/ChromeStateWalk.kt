package com.xrero.office.editor.chrome

import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import com.xrero.office.editor.chrome.bridge.CallResult
import com.xrero.office.editor.chrome.bridge.EditorState
import com.xrero.office.editor.chrome.bridge.SelectionMath
import com.xrero.office.editor.chrome.testing.FakeEditorBridge
import com.xrero.office.editor.chrome.ui.SheetKeyBar
import com.xrero.office.editor.chrome.ui.XreroChromeTheme

/**
 * Every chrome state the accessibility checks look at, in [lang]: top bar, ⋮ menus, language dialog, the three format
 * tabs, the selection toolbar and its overflow, sheet + Sum sheet, formula keys, PDF bars, slides strip, reading
 * capsule. [check] runs in each state, given the state's name. The JVM gate (AccessibilityGate) and the device suite
 * (src/androidTest, Google's Accessibility Test Framework on the CI emulator) walk the same states. What the walk
 * changes in the chrome it changes on the UI thread (runOnIdle): on a device the test runs on a thread of its own.
 */
class ChromeStateWalk(
    private val rule: ComposeContentTestRule,
    private val lang: String,
    private val check: (String) -> Unit,
) {
    private val ar get() = lang == "ar"
    private val other get() = if (ar) "en" else "ar"

    private fun tag(t: String) = rule.onNodeWithTag(t, useUnmergedTree = true)
    private fun shown(t: String) = rule.onAllNodesWithTag(t, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    private val selection = """{"x":120,"y":300,"w":60,"h":28,"type":"text","sel":true,"ro":false}"""

    private fun wordChrome() = rule.chrome(
        DocKind.WORD, fileName = if (ar) "خطاب العرض.docx" else "Offer letter.docx", lang = lang,
        state = EditorState(canUndo = true, canRedo = true, saved = false, modified = true, bold = true, style = "Heading 1",
            lineSpacing = 1.15, fontSize = 12.0, fontName = if (ar) "Cairo" else "Carlito"),
    )

    fun word() {
        val c = wordChrome()
        check("Word top bar")
        tag("xr-bar-more").performClick(); check("⋮ menu")
        tag("xr-menu-export").performClick(); check("⋮ › Export")
        tag("xr-menu-back").performClick()
        tag("xr-nav-lang").performClick(); check("⋮ › Language")
        tag("xr-nav-lang-$other").performClick(); check("language dialog")
        tag("xr-lang-cancel").performClick()
        tag("xr-bar-format").performClick(); check("format: Text")
        tag("xr-fmt-tab-paragraph").performClick(); check("format: Paragraph")
        tag("xr-fmt-tab-insert").performClick(); check("format: Insert")
        tag("xr-fmt-done").performClick()
        rule.runOnIdle { c.bridge.event("editmenu", selection) }; check("selection toolbar")
        if (shown("xr-sel-more")) { tag("xr-sel-more").performClick(); check("selection toolbar overflow") }
        rule.runOnIdle { c.session.editMenu = null }
        rule.waitForIdle()
    }

    /** The format sheet open on its Insert tab; [grid] runs there (the table grid's own check). */
    fun insertTab(grid: (String) -> Unit) {
        wordChrome()
        tag("xr-bar-format").performClick()
        tag("xr-fmt-tab-insert").performClick()
        rule.waitForIdle()
        grid("format: Insert")
    }

    fun sheet() {
        rule.chrome(
            DocKind.CELL, fileName = if (ar) "الميزانية.xlsx" else "Budget.xlsx", lang = lang,
            state = EditorState(canUndo = true, cell = "B2:B3", math = SelectionMath.fromWire("2|2|30|15|10|20")),
        )
        check("sheet + Sum")
        tag("xr-sum").performClick(); check("Sum sheet")
    }

    fun formulaKeys() {
        val bridge = FakeEditorBridge()
        rule.setContent {
            XreroChromeTheme(false) { SheetKeyBar(rememberEditorChromeSession(bridge, DocKind.CELL, "Budget.xlsx", lang, formulaKeyRow = true)) }
        }
        check("formula keys")
    }

    fun pdf() {
        rule.chrome(DocKind.PDF, fileName = if (ar) "نموذج.pdf" else "Form.pdf", lang = lang)
        check("PDF Annotate")
        tag("xr-pdf-mode-fill").performClick(); check("PDF Fill & Sign")
    }

    fun slides() {
        val bridge = FakeEditorBridge(EditorState(slides = 3, slide = 0))
        bridge.replies["__xrSlideThumbs"] = { CallResult(thumbsJson(3, 0)) }
        rule.chrome(DocKind.SLIDE, fileName = if (ar) "عرض.pptx" else "Deck.pptx", lang = lang, bridge = bridge)
        check("slides")
    }

    fun reading() {
        val c = rule.chrome(DocKind.WORD, lang = lang, reading = true)
        rule.runOnIdle { c.bridge.diff("""{"pages":12,"page":2}""") }
        check("reading view")
    }
}
