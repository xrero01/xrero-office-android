package com.xrero.office.editor.chrome

import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.width
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsNodeInteractionsProvider
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.xrero.office.editor.chrome.ui.XreroChromeTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * What is wrong with each segment's label, for (segment test tag, label): the label is missing, takes more than one
 * line, is ellipsized, reports a visual overflow, is laid out narrower than its whole text, or is drawn outside its
 * segment. Empty = every label is whole on one line inside its segment.
 *
 * The width checks do not rely on hasVisualOverflow alone: a Text measured in a box wider than itself reports it
 * through the semantics' text layout (the layout is redone at the box's full width), so the label's own bounds and
 * natural width are compared instead.
 */
fun SemanticsNodeInteractionsProvider.segmentLabelProblems(segments: List<Pair<String, String>>): List<String> {
    val problems = mutableListOf<String>()
    for ((tag, label) in segments) {
        val segment = onAllNodes(hasTestTag(tag), useUnmergedTree = true).fetchSemanticsNodes().firstOrNull()
        if (segment == null) { problems += "no segment '$tag'"; continue }
        val texts = onAllNodes(hasText(label) and hasAnyAncestor(hasTestTag(tag)), useUnmergedTree = true).fetchSemanticsNodes()
        if (texts.isEmpty()) { problems += "'$label' is not in '$tag'"; continue }
        for (n in texts) {
            val layouts = mutableListOf<TextLayoutResult>()
            n.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(layouts)
            val r = layouts.firstOrNull()
            if (r == null) { problems += "'$label': no text layout"; continue }
            val whole = r.multiParagraph.intrinsics.maxIntrinsicWidth
            val b = n.boundsInRoot
            val s = segment.boundsInRoot
            val inside = b.left >= s.left - 0.5f && b.right <= s.right + 0.5f
            if (r.lineCount != 1 || r.isLineEllipsized(0) || r.hasVisualOverflow || b.width + 0.5f < whole || !inside) {
                problems += "'$label' does not fit its segment: lines=${r.lineCount}, ellipsized=${r.isLineEllipsized(0)}, " +
                    "overflow=${r.hasVisualOverflow}, width=${b.width} of ${whole}px, label ${b.left}..${b.right} in segment ${s.left}..${s.right}"
            }
        }
    }
    return problems
}

/** The checker above is not vacuous: a segment row too narrow for its labels is reported. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "ar-ldrtl-w1280dp-h800dp-land-notnight-mdpi")
class SegmentLabelCheckTest {
    @get:Rule val rule = createComposeRule()

    private fun bar(rowWidthDp: Int?) {
        rule.setContent {
            XreroChromeTheme(false) {
                SingleChoiceSegmentedButtonRow(if (rowWidthDp == null) Modifier else Modifier.width(rowWidthDp.dp)) {
                    listOf("seg-a" to "تعليق", "seg-b" to "تعبئة وتوقيع").forEachIndexed { i, (tag, label) ->
                        SegmentedButton(
                            selected = i == 0,
                            onClick = {},
                            shape = SegmentedButtonDefaults.itemShape(i, 2),
                            modifier = Modifier.testTag(tag),
                            icon = {},
                            label = {
                                Text(label, Modifier.width(IntrinsicSize.Max), maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
                            },
                        )
                    }
                }
            }
        }
        rule.waitForIdle()
    }

    @Test fun reportsALabelTooWideForItsSegment() {
        bar(rowWidthDp = 120)
        val problems = rule.segmentLabelProblems(listOf("seg-a" to "تعليق", "seg-b" to "تعبئة وتوقيع"))
        assertTrue("a 120 dp row cannot hold «تعبئة وتوقيع»: $problems", problems.any { "تعبئة وتوقيع" in it })
    }

    @Test fun passesWhenTheRowSizesToItsLabels() {
        bar(rowWidthDp = null)
        val problems = rule.segmentLabelProblems(listOf("seg-a" to "تعليق", "seg-b" to "تعبئة وتوقيع"))
        assertTrue(problems.joinToString("; "), problems.isEmpty())
    }
}
