package com.xrero.office.editor.chrome

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.text.TextLayoutResult

// Helpers for the Arabic / accessibility gates: what a Text node really drew (its layout, its colour), contrast as
// WCAG 2.x computes it, and the nodes under a test tag.

/** The text layout a Text node drew (its paragraph direction, glyph boxes, overflow, the colour it was drawn in). */
fun SemanticsNode.textLayout(): TextLayoutResult? {
    val action = config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action ?: return null
    val out = mutableListOf<TextLayoutResult>()
    return if (action(out)) out.firstOrNull() else null
}

fun SemanticsNodeInteraction.textLayout(): TextLayoutResult =
    checkNotNull(fetchSemanticsNode().textLayout()) { "not a text node" }

/** Every Text node drawn under the node tagged [tag] (unmerged tree), with its layout. */
fun ComposeTestRule.textsUnder(tag: String): List<Pair<SemanticsNode, TextLayoutResult>> =
    onAllNodes(hasAnyAncestor(hasTestTag(tag)), useUnmergedTree = true).fetchSemanticsNodes()
        .mapNotNull { n -> n.textLayout()?.let { n to it } }

/** The colour a Text node was drawn in (M3 Text resolves LocalContentColor into the style it lays out). */
val TextLayoutResult.drawnColor: Color get() = layoutInput.style.color

/** WCAG 2.x contrast ratio; [fg] may be translucent (it is composited over [bg]). */
fun contrast(fg: Color, bg: Color): Double {
    val a = fg.compositeOver(bg).luminance().toDouble()
    val b = bg.luminance().toDouble()
    return (maxOf(a, b) + 0.05) / (minOf(a, b) + 0.05)
}

/** "#RRGGBB" for messages. */
fun Color.hex(): String = String.format(
    java.util.Locale.ROOT, "#%06X",
    ((red * 255 + 0.5).toInt() shl 16) or ((green * 255 + 0.5).toInt() shl 8) or (blue * 255 + 0.5).toInt(),
)
