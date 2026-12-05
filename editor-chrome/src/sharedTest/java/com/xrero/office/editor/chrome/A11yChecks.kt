package com.xrero.office.editor.chrome

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import org.junit.Assert.assertTrue

// The accessibility gate's own checks (plan §9.6 / §9.8 / §9.9), shared by the JVM gate (AccessibilityGate, 12 window
// classes under Robolectric) and the device suite (src/androidTest, on the CI emulator next to Google's Accessibility
// Test Framework).

/**
 * The box a finger can hit, in px: the tappable node's whole laid-out box, its layout with every modifier (so M3's
 * `minimumInteractiveComponentSize` margin around a 40 dp IconButton counts: that IconButton is 48 dp here).
 *
 * Not [SemanticsNode.touchBoundsInRoot]: Compose stretches the touch bounds of ANY clickable to the 48 dp minimum touch
 * target, so a 20 dp button measured by them passes (GateControlTest.compose_stretches_the_touch_bounds_of_a_20dp_button).
 * That is how a selection-toolbar action squeezed to its two 12 dp paddings and the 48 x 36 dp Insert-grid cells got
 * past the first version of this gate. Not [SemanticsNode.size] either: that is the box of the clickable modifier only,
 * 40 dp inside an M3 IconButton's 48 dp.
 */
fun SemanticsNode.tapBox(): IntSize = IntSize(layoutInfo.width, layoutInfo.height)

/** What TalkBack says for a node: its own description and text, else what its children say. */
fun SemanticsNode.spokenLabel(): String {
    val c = config
    val own = (c.getOrNull(SemanticsProperties.ContentDescription).orEmpty() + c.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text })
        .joinToString(" ")
    if (own.isNotBlank()) return own
    return children.joinToString(" ") { it.spokenLabel() }
}

/** A node's name in a failure message: its test tag, else the start of its label, else its id. */
fun SemanticsNode.gateName(): String =
    config.getOrNull(SemanticsProperties.TestTag) ?: spokenLabel().take(24).ifBlank { "#$id" }

private fun ComposeTestRule.shown(t: String) = onAllNodesWithTag(t, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

/**
 * The gate, on the screen as it is now ([at] names the place in a failure):
 *  - every node a finger can tap has a laid-out box ([tapBox]) of at least 48 x 48 dp, and a spoken label;
 *  - no text is drawn cut ([drawnCut]): shorter than its lines, wider than its box, or past its line limit;
 *  - the file name and its status line stay inside the top bar's 56 dp row.
 */
fun ComposeTestRule.a11yGate(at: String) {
    waitForIdle()
    val min = with(density) { 48.dp.toPx() } - 1f
    val tappable = onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.OnClick)).fetchSemanticsNodes()
    assertTrue("$at: nothing to tap", tappable.isNotEmpty())
    val small = tappable.filter { n -> n.tapBox().let { it.width < min || it.height < min } }
    assertTrue("$at: under 48 dp: " + small.joinToString { it.gateName() + " " + it.tapBox() + " px" }, small.isEmpty())
    val unlabelled = tappable.filter { it.spokenLabel().isBlank() }
    assertTrue("$at: no spoken label: " + unlabelled.joinToString { it.gateName() }, unlabelled.isEmpty())
    val cut = onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.GetTextLayoutResult), useUnmergedTree = true)
        .fetchSemanticsNodes()
        .mapNotNull { n -> n.textLayout()?.let { n to it } }
        .filter { (_, l) -> l.drawnCut() }
    assertTrue(
        "$at: text drawn cut: " + cut.joinToString { (n, l) -> "'${l.layoutInput.text}' (${n.gateName()}) ${l.cutDetail()}" },
        cut.isEmpty(),
    )
    // the file name and its status line stay inside the top bar's 56 dp row (the row the 48 dp Back sits centred in)
    if (shown("xr-bar-title") && shown("xr-bar-back")) {
        val back = onNodeWithTag("xr-bar-back", useUnmergedTree = true).fetchSemanticsNode().let { it.positionInRoot.y + it.size.height / 2f }
        val half = with(density) { 28.dp.toPx() } + 0.5f
        for (t in listOf("xr-bar-title", "xr-bar-status").filter { shown(it) }) {
            val n = onNodeWithTag(t, useUnmergedTree = true).fetchSemanticsNode()
            val top = n.positionInRoot.y
            val bottom = top + n.size.height
            assertTrue("$at: $t ($top..$bottom px) spills out of the 56 dp bar (${back - half}..${back + half})", top >= back - half && bottom <= back + half)
        }
    }
}

/** A node's box in the root, not cut by a scroll's viewport (the Insert grid runs below the fold on a short window). */
private fun SemanticsNode.rectInRoot(): Rect = Rect(positionInRoot, size.toSize())

/** How far apart two boxes are along the axis that separates them (negative when they overlap). */
private fun apart(a: Rect, b: Rect): Float = maxOf(b.left - a.right, a.left - b.right, b.top - a.bottom, a.top - b.bottom)

/**
 * The format sheet's Insert tab, open: each of the 36 table cells `xr-fmt-table-CxR` is a whole 48 x 48 dp target
 * ([tapBox]) and at least 8 dp from the next cell in its row and in its column (5ddc1b4 drew 48 x 36 dp cells 4 dp
 * apart: a finger meant for 3 x 2 landed on its neighbour).
 */
fun ComposeTestRule.assertInsertGrid(at: String) {
    waitForIdle()
    val min = with(density) { 48.dp.toPx() } - 1f
    val gap = with(density) { 8.dp.toPx() } - 0.5f
    val cells = (1..6).flatMap { r -> (1..6).map { c -> c to r } }.associateWith { (c, r) ->
        onNodeWithTag("xr-fmt-table-${c}x$r", useUnmergedTree = true).fetchSemanticsNode()
    }
    val small = cells.filter { (_, n) -> n.tapBox().let { it.width < min || it.height < min } }
    assertTrue(
        "$at: table cells under 48 dp: " + small.entries.joinToString { (k, n) -> "${k.first}x${k.second} ${n.tapBox()} px" },
        small.isEmpty(),
    )
    val close = mutableListOf<String>()
    for ((k, n) in cells) {
        val (c, r) = k
        for (next in listOf(c + 1 to r, c to r + 1)) {
            val m = cells[next] ?: continue
            val d = apart(n.rectInRoot(), m.rectInRoot())
            if (d < gap) close += "${c}x$r-${next.first}x${next.second} ${d}px"
        }
    }
    assertTrue("$at: table cells under 8 dp apart: " + close.joinToString(), close.isEmpty())
}
