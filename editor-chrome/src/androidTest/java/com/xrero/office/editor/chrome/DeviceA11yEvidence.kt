package com.xrero.office.editor.chrome

import android.graphics.Rect
import android.os.ParcelFileDescriptor
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.view.inspector.WindowInspector
import androidx.annotation.RequiresApi
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.test.platform.app.InstrumentationRegistry

/**
 * Evidence for the device suite. Google's Accessibility Test Framework names a failing node by its bounds on the screen
 * only, and Compose reports a node's bounds as the part of it no node drawn later covers - so an ATF result can be a
 * strip of something much larger. [atfView] lists what ATF itself reads: every View and Compose node of every window
 * of the app that is clickable or long-clickable, or whose bounds are one of the rectangles ATF reported, with its
 * AccessibilityNodeInfo bounds, class and test tag. [shot] keeps a screenshot of the device in each state checked.
 */
@RequiresApi(33)
object DeviceA11yEvidence {
    private val RECT = Regex("""\[(-?\d+),(-?\d+)]\[(-?\d+),(-?\d+)]""")

    /**
     * A Compose node as an accessibility service (and ATF) reads it: its window, AccessibilityNodeInfo bounds and flags,
     * and [root], the screen rectangle of the Compose view it lives in (its positionInRoot is relative to that).
     */
    class A11yNode(val window: Int, val root: Rect, val node: SemanticsNode, val bounds: Rect, val info: String)

    /** Every Compose node of every window of the app, with the bounds its AccessibilityNodeInfo gives. */
    fun nodes(rule: ComposeTestRule): List<A11yNode> {
        val all = rule.onAllNodes(SemanticsMatcher("any node") { true }, useUnmergedTree = true).fetchSemanticsNodes()
        val out = mutableListOf<A11yNode>()
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            for ((w, root) in WindowInspector.getGlobalWindowViews().withIndex()) walkNodes(root, w, all, out)
        }
        return out
    }

    private fun walkNodes(v: View, w: Int, all: List<SemanticsNode>, out: MutableList<A11yNode>) {
        v.accessibilityNodeProvider?.let { p ->
            val at = IntArray(2).also { v.getLocationOnScreen(it) }
            val root = Rect(at[0], at[1], at[0] + v.width, at[1] + v.height)
            for (n in all) {
                val info = p.createAccessibilityNodeInfo(n.id) ?: continue
                val b = Rect().also { info.getBoundsInScreen(it) }
                out += A11yNode(w, root, n, b, "${info.className}${flags(info)}")
            }
        }
        if (v is ViewGroup) for (i in 0 until v.childCount) walkNodes(v.getChildAt(i), w, all, out)
    }

    fun atfView(rule: ComposeTestRule, atfMessage: String?): String {
        val wanted = RECT.findAll(atfMessage.orEmpty()).map { m ->
            val (l, t, r, b) = m.destructured
            Rect(l.toInt(), t.toInt(), r.toInt(), b.toInt())
        }.toSet()
        val out = mutableListOf<String>()
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            for ((w, root) in WindowInspector.getGlobalWindowViews().withIndex()) {
                val at = IntArray(2).also { root.getLocationOnScreen(it) }
                out += "window $w ${root.javaClass.simpleName} at ${at[0]},${at[1]} ${root.width}x${root.height}"
                walkViews(root, w, wanted, out)
            }
        }
        for (a in nodes(rule)) {
            if (" click" in a.info || " long" in a.info || a.bounds in wanted) {
                out += "w${a.window} node #${a.node.id} '${a.node.gateName()}' ${a.info} ${a.bounds} layout ${a.node.tapBox()}${if (a.bounds in wanted) " <- ATF" else ""}"
            }
        }
        return out.joinToString("; ")
    }

    private fun walkViews(v: View, w: Int, wanted: Set<Rect>, out: MutableList<String>) {
        val b = Rect()
        val vi = v.createAccessibilityNodeInfo()
        vi.getBoundsInScreen(b)
        if (vi.isClickable || vi.isLongClickable || b in wanted) {
            out += "w$w view ${v.javaClass.name} ${idName(v)} $b${flags(vi)}${if (b in wanted) " <- ATF" else ""}"
        }
        if (v is ViewGroup) for (i in 0 until v.childCount) walkViews(v.getChildAt(i), w, wanted, out)
    }

    private fun flags(i: AccessibilityNodeInfo): String = buildString {
        if (i.isClickable) append(" click")
        if (i.isLongClickable) append(" long")
        if (!i.isVisibleToUser) append(" hidden")
    }

    private fun idName(v: View): String =
        if (v.id == View.NO_ID) "" else runCatching { v.resources.getResourceName(v.id) }.getOrDefault("#${v.id}")

    /** Where [shot] leaves its screenshots on the device (the CI job pulls them: artifact editor-chrome-device). */
    const val SHOTS = "/data/local/tmp/xrero-a11y"

    /**
     * A screenshot of the whole device (screencap, as the shell user, into [SHOTS]). Evidence only: a failure to take
     * one never fails a test.
     */
    fun shot(name: String) {
        runCatching {
            val file = name.replace(Regex("[^A-Za-z0-9._-]+"), "_").trim('_').take(120) + ".png"
            shell("mkdir -p $SHOTS")
            shell("screencap -p $SHOTS/$file")
        }
    }

    private fun shell(cmd: String) {
        val out = InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(cmd)
        ParcelFileDescriptor.AutoCloseInputStream(out).use { it.readBytes() }
    }
}
