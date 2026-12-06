package com.xrero.office.editor.chrome

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import com.xrero.office.editor.chrome.bridge.CopyNoticeText
import com.xrero.office.editor.chrome.bridge.EditorState
import com.xrero.office.editor.chrome.bridge.SaveOutcome
import com.xrero.office.editor.chrome.bridge.SelectionMath
import com.xrero.office.editor.chrome.ui.ChromeColors
import com.xrero.office.editor.chrome.ui.XreroChromeSchemes
import com.xrero.office.editor.chrome.ui.XreroChromeTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Text contrast (plan §9.2 / §9.9, WCAG AA 4.5:1 for text under 18 sp): the colour each label was really DRAWN in
 * (read from its text layout) against the surface it sits on, light and dark. Teal is only 4.07:1 on a dialog and
 * 4.49:1 on a sheet in light mode, so text there uses the plan's #046879; a selected pill's text must read on its
 * own 15 % accent tint.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xhdpi")
class ChromeContrastTest {
    @get:Rule val rule = createComposeRule()

    private fun tag(t: String) = rule.onNodeWithTag(t, useUnmergedTree = true)

    private fun scheme(dark: Boolean) = if (dark) XreroChromeSchemes.dark else XreroChromeSchemes.light

    /** Every text drawn under [tag] reaches 4.5:1 on [bg]. */
    private fun assertReads(tag: String, bg: Color, where: String) {
        val texts = rule.textsUnder(tag)
        assertTrue("$where: no text under $tag", texts.isNotEmpty())
        for ((_, l) in texts) {
            val fg = l.drawnColor
            val r = contrast(fg, bg)
            assertTrue("$where: '${l.layoutInput.text}' ${fg.hex()} on ${bg.hex()} is ${"%.2f".format(java.util.Locale.ROOT, r)}:1 (< 4.5)", r >= 4.5)
        }
    }

    private fun dialogButtons(dark: Boolean) {
        val s = scheme(dark)
        val mode = if (dark) "dark" else "light"
        val c = rule.chrome(DocKind.WORD, dark = dark)
        // AlertDialog = surfaceContainerHigh: the alert's OK, the language dialog, Save a copy
        c.session.alert = "Couldn't rename the file"; rule.waitForIdle()
        assertReads("xr-file-alert-ok", s.surfaceContainerHigh, "$mode alert OK")
        tag("xr-file-alert-ok").performClick()
        c.session.pendingLanguage = "ar"; rule.waitForIdle()
        assertReads("xr-lang-confirm", s.surfaceContainerHigh, "$mode language confirm")
        assertReads("xr-lang-cancel", s.surfaceContainerHigh, "$mode language cancel")
        tag("xr-lang-cancel").performClick()
        c.bridge.event("saveas", "docx,odt"); rule.waitForIdle()
        assertReads("xr-saveas-odt", s.surfaceContainerHigh, "$mode save as")
        assertReads("xr-saveas-cancel", s.surfaceContainerHigh, "$mode save as cancel")
        tag("xr-saveas-cancel").performClick()
        // the selection toolbar = surfaceContainerHigh
        c.bridge.event("editmenu", """{"x":120,"y":300,"w":60,"h":28,"type":"text","sel":true,"ro":false}"""); rule.waitForIdle()
        for (a in listOf("cut", "copy", "paste", "selectall")) assertReads("xr-sel-$a", s.surfaceContainerHigh, "$mode selection $a")
        c.session.editMenu = null; rule.waitForIdle()
        // the format sheet = surfaceContainerLow: Done
        tag("xr-bar-format").performClick()
        assertReads("xr-fmt-done", s.surfaceContainerLow, "$mode format Done")
    }

    @Test fun text_buttons_reach_4_5_in_light() { dialogButtons(dark = false) }

    @Config(qualifiers = "w411dp-h891dp-night-xhdpi")
    @Test fun text_buttons_reach_4_5_in_dark() { dialogButtons(dark = true) }

    /**
     * The dialogs on the way out of the editor (main's review fixes, merged after fix/chrome-ux's contrast pass):
     * "Couldn't save", "Still saving" and the copy notice are AlertDialogs too (surfaceContainerHigh), where the
     * plain teal primary reads only 4.07:1 in light. One scenario per test (setContent runs once per test).
     */
    private fun leavingDialog(dark: Boolean, outcome: String) {
        val s = scheme(dark)
        val mode = if (dark) "dark" else "light"
        val c = rule.chrome(DocKind.WORD, dark = dark, state = EditorState(canUndo = true, saved = false, modified = true))
        val buttons = when (outcome) {
            "failed" -> {
                c.bridge.saveOutcomes += SaveOutcome.Failed("x2t")
                listOf("xr-save-retry", "xr-save-share-copy", "xr-save-leave")
            }
            "slow" -> {
                c.bridge.holdSaves = true
                listOf("xr-save-wait", "xr-save-share-copy", "xr-save-leave-now")
            }
            else -> {
                c.bridge.saveOutcomes += SaveOutcome.SavedElsewhere(
                    CopyNoticeText("Couldn't save to the original", "Your changes are saved in a copy.", "Letter 2.docx"),
                )
                listOf("xr-copy-notice-ok", "xr-copy-notice-files")
            }
        }
        rule.runOnIdle { c.session.close { c.host.leave() } }
        rule.waitForIdle()
        if (outcome == "slow") {
            org.robolectric.shadows.ShadowLooper.idleMainLooper(EditorChromeSession.CLOSE_WAIT_MS + 1, java.util.concurrent.TimeUnit.MILLISECONDS)
            rule.waitForIdle()
        }
        for (t in buttons) assertReads(t, s.surfaceContainerHigh, "$mode $outcome $t")
    }

    @Test fun save_failed_buttons_reach_4_5_in_light() { leavingDialog(false, "failed") }

    @Config(qualifiers = "w411dp-h891dp-night-xhdpi")
    @Test fun save_failed_buttons_reach_4_5_in_dark() { leavingDialog(true, "failed") }

    @Test fun still_saving_buttons_reach_4_5_in_light() { leavingDialog(false, "slow") }

    @Config(qualifiers = "w411dp-h891dp-night-xhdpi")
    @Test fun still_saving_buttons_reach_4_5_in_dark() { leavingDialog(true, "slow") }

    @Test fun copy_notice_buttons_reach_4_5_in_light() { leavingDialog(false, "copy") }

    @Config(qualifiers = "w411dp-h891dp-night-xhdpi")
    @Test fun copy_notice_buttons_reach_4_5_in_dark() { leavingDialog(true, "copy") }

    private fun sumSheetButton(dark: Boolean) {
        rule.chrome(DocKind.CELL, dark = dark, state = EditorState(cell = "B2:B6", math = SelectionMath.fromWire("5|5|15|3|1|5")))
        tag("xr-sum").performClick()
        // the Sum sheet = surfaceContainerLow (ModalBottomSheet): "Insert below"
        assertReads("xr-sum-insert-sum", scheme(dark).surfaceContainerLow, (if (dark) "dark" else "light") + " Insert below")
    }

    @Test fun sum_sheet_insert_below_reads_in_light() { sumSheetButton(false) }

    @Config(qualifiers = "w411dp-h891dp-night-xhdpi")
    @Test fun sum_sheet_insert_below_reads_in_dark() { sumSheetButton(true) }

    private fun selectedPills(dark: Boolean) {
        val s = scheme(dark)
        val mode = if (dark) "dark" else "light"
        rule.chrome(DocKind.WORD, dark = dark, state = EditorState(style = "Heading 1", lineSpacing = 1.15, fontSize = 12.0))
        tag("xr-bar-format").performClick()
        // a selected pill's text sits on the Word accent at 15 % over the sheet (surfaceContainerLow)
        val accent = if (dark) Color(0xFF7AA7F0) else Color(0xFF2F6BD8)
        val tint = accent.copy(alpha = 0.15f).compositeOver(s.surfaceContainerLow)
        assertReads("xr-fmt-style-heading1", tint, "$mode selected style chip")
        tag("xr-fmt-tab-paragraph").performClick()
        assertReads("xr-fmt-spacing-115", tint, "$mode selected spacing pill")
        // an unselected pill: on surfaceContainerLowest
        assertReads("xr-fmt-spacing-15", s.surfaceContainerLowest, "$mode spacing pill")
    }

    @Test fun selected_pills_read_in_light() { selectedPills(false) }

    @Config(qualifiers = "w411dp-h891dp-night-xhdpi")
    @Test fun selected_pills_read_in_dark() { selectedPills(true) }

    /**
     * The kind colours inside the editors are plan §9.2's "Kind accents inside editors (unchanged web values)" row,
     * light and dark, so the native toggles match the page they sit on (the plan's #3B6BD9 / #1F9665 / #DC5E30 /
     * #D13C3C row is for the NATIVE file tiles on Home, feat/ui).
     */
    @Test fun kind_accents_are_the_plan_tokens() {
        val got = mutableMapOf<String, Color>()
        rule.setContent {
            XreroChromeTheme(false) { for (k in DocKind.entries) got["light ${k.name}"] = ChromeColors.accent(k) }
            XreroChromeTheme(true) { for (k in DocKind.entries) got["dark ${k.name}"] = ChromeColors.accent(k) }
        }
        rule.waitForIdle()
        val plan = mapOf(
            "light WORD" to 0xFF2F6BD8, "light CELL" to 0xFF1E9E5A, "light SLIDE" to 0xFFE0612F, "light PDF" to 0xFFC62828,
            "dark WORD" to 0xFF7AA7F0, "dark CELL" to 0xFF4CC38A, "dark SLIDE" to 0xFFFF8A65, "dark PDF" to 0xFFFF6B6B,
        )
        for ((k, v) in plan) assertEquals(k, Color(v), got[k])
    }
}
