package com.xrero.office.editor.chrome

import android.graphics.Rect
import android.util.Log
import androidx.annotation.RequiresApi
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.junit4.accessibility.disableAccessibilityChecks
import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.tryPerformAccessibilityChecks
import androidx.compose.ui.unit.dp

/**
 * Google's Accessibility Test Framework on the screen as it is now, every window (the activity, menus, dialogs,
 * sheets). Every ERROR it reports fails, except two kinds it misreads on a device, each tied to one node and its
 * measured box, logged (tag XreroA11y) and returned so a test can show it:
 *
 *  - a target cut by the screen edge. A half-open bottom sheet runs on under the bottom of the screen; ATF measures
 *    the cut part it can see (a 48 dp Insert-grid cell showing 22 dp of itself is "22 dp, consider 32 dp", CI run
 *    47584882306). Explained only when the node's own box runs past the edge of its Compose view, ATF's rectangle ends
 *    on that edge and the node's laid-out box ([tapBox]) is 48 x 48 dp - the gate's measure. A small target at the
 *    edge is not explained (DeviceAtfControlTest).
 *  - the sheet's scrim ("Close sheet", Material 3's own, laid out over the whole window). Compose gives a node as
 *    accessibility bounds the part of it no other node's bounds cover, which for the scrim is a strip (24 dp under
 *    the Sum sheet, CI run 47584882306), while a finger closes the sheet anywhere in the dimmed area above it.
 *    Explained only when the node fills its window and the dimmed area above the sheet's drag handle
 *    (xr-sheet-handle) is 48 dp or more.
 *
 * Anything else - another check, a node not found, a small box - fails with ATF's message, the tappable nodes and
 * what ATF read (DeviceA11yEvidence.atfView). ATF is on for this check only: left on, it would also run before every
 * click with no say in how its results are read; the walk checks each state before it clicks in it.
 */
@RequiresApi(34)
object DeviceAtf {
    private const val TAG = "XreroA11y"

    /** One ATF result: the rectangle ATF names the node by, its text, the check's class. */
    class Result(val rect: Rect, val text: String, val check: String)

    private val RESULT = Regex(
        """View with bounds: \[(-?\d+),(-?\d+)]\[(-?\d+),(-?\d+)]: (.*?) Reported by ([A-Za-z0-9_.$]+)""",
        RegexOption.DOT_MATCHES_ALL,
    )
    private val COUNT = Regex("""There (?:were (\d+) accessibility results|was 1 accessibility result)""")

    /** ATF's results from its message; null when they cannot all be read (then nothing is explained). */
    fun parse(message: String?): List<Result>? {
        val m = message ?: return null
        val count = COUNT.find(m)?.let { it.groupValues[1].ifEmpty { "1" }.toInt() } ?: return null
        val results = RESULT.findAll(m).map { r ->
            val (l, t, rt, b, text, check) = r.destructured
            Result(Rect(l.toInt(), t.toInt(), rt.toInt(), b.toInt()), text.trim(), check)
        }.toList()
        return results.takeIf { it.size == count }
    }

    /** Runs ATF on every window; returns what it explained ("why" per result), throws for anything else. */
    fun check(rule: ComposeTestRule, at: String): List<String> {
        rule.waitForIdle()
        DeviceA11yEvidence.shot(at)
        rule.enableAccessibilityChecks()
        val atf = try {
            runCatching { rule.onAllNodes(isRoot()).tryPerformAccessibilityChecks() }.exceptionOrNull()
        } finally {
            rule.disableAccessibilityChecks()
        }
        if (atf == null) return emptyList()
        val results = parse(atf.message)
        val nodes = DeviceA11yEvidence.nodes(rule)
        val why = results?.map { r -> r to explain(rule, r, nodes) }
        val open = why?.filter { it.second == null }?.map { it.first }
        if (why == null || open!!.isNotEmpty()) {
            val which = open?.joinToString { "${it.rect.toShortString()} ${it.check.substringAfterLast('.')}" } ?: "(ATF's message could not be read)"
            throw AssertionError(
                "$at: Google's Accessibility Test Framework: ${atf.message} || not explained: $which || tappable nodes: ${tappable(rule)}" +
                    " || what ATF reads: ${DeviceA11yEvidence.atfView(rule, atf.message)}",
                atf,
            )
        }
        return why.map { (r, w) -> "${r.rect.toShortString()}: $w".also { Log.i(TAG, "$at: ATF explained: ${r.text} -> $it") } }
    }

    /** Every tappable node (ATF names a node by its bounds only): label, role, box in its window, laid-out box, touch bounds. */
    private fun tappable(rule: ComposeTestRule): String =
        rule.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.OnClick)).fetchSemanticsNodes().joinToString("; ") { n ->
            val p = n.positionInWindow
            val t = n.touchBoundsInRoot
            "'${n.gateName()}' ${n.config.getOrNull(SemanticsProperties.Role) ?: ""} box [${p.x.toInt()},${p.y.toInt()}][${(p.x + n.size.width).toInt()},${(p.y + n.size.height).toInt()}]" +
                " layout ${n.tapBox()} touch [${t.left.toInt()},${t.top.toInt()}][${t.right.toInt()},${t.bottom.toInt()}]"
        }

    private fun explain(rule: ComposeTestRule, r: Result, nodes: List<DeviceA11yEvidence.A11yNode>): String? {
        if (!r.check.endsWith(".TouchTargetSizeCheck")) return null
        val min = with(rule.density) { 48.dp.toPx() } - 1f
        return nodes.filter { it.bounds == r.rect }.firstNotNullOfOrNull { a ->
            val n = a.node
            val box = n.tapBox()
            val p = n.positionInRoot
            val root = a.root
            // the node's own box runs past the edge of the Compose view it lives in, and ATF's rectangle ends on that edge
            val cut = p.y < -0.5f || p.x < -0.5f || p.y + n.size.height > root.height() + 0.5f || p.x + n.size.width > root.width() + 0.5f
            val atEdge = r.rect.top <= root.top || r.rect.left <= root.left || r.rect.bottom >= root.bottom || r.rect.right >= root.right
            val fills = box.width >= root.width() - 1 && box.height >= root.height() - 1 && SemanticsActions.OnClick in n.config
            when {
                cut && atEdge && box.width >= min && box.height >= min ->
                    "'${n.gateName()}' is cut by the screen edge: ATF measured the part on screen; its box is $box px (48 dp and over)"
                fills -> {
                    val handles = rule.onAllNodesWithTag("xr-sheet-handle", useUnmergedTree = true).fetchSemanticsNodes()
                    val dimmed = handles.singleOrNull()?.positionInRoot?.y
                    if (dimmed != null && dimmed >= min) {
                        "'${n.gateName()}' is the sheet's scrim: its box is the whole window ($box px), a finger closes the sheet " +
                            "anywhere in the ${dimmed.toInt()} px dimmed above it; Compose's accessibility bounds give it only the part no other node covers"
                    } else {
                        null
                    }
                }
                else -> null
            }
        }
    }
}
