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
import androidx.compose.ui.text.style.TextOverflow
import kotlin.math.ceil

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

/**
 * True when the text is drawn cut: its lines are taller than its box, a one-line text is wider than its box (clipped,
 * not ellipsized), or it was cut at its line limit without an ellipsis.
 *
 * The layout a Text reports to the semantics tree is laid out again at its constraints' FULL width (so
 * `multiParagraph.width` is that width, not the box's, and `didOverflowWidth` / `hasVisualOverflow` say "overflow" for
 * every text narrower than the room it was offered). The text's own extent (its widest line) is compared instead.
 * An ellipsis is a deliberate cut that says so (a long file name keeps its start and end): not counted here.
 */
fun TextLayoutResult.drawnCut(): Boolean {
    val mp = multiParagraph
    val ellipsis = layoutInput.overflow == TextOverflow.Ellipsis || layoutInput.overflow == TextOverflow.MiddleEllipsis ||
        layoutInput.overflow == TextOverflow.StartEllipsis
    val oneLine = layoutInput.maxLines == 1 || !layoutInput.softWrap
    val taller = size.height + 0.5f < mp.height
    val wider = oneLine && !ellipsis && ceil(mp.intrinsics.maxIntrinsicWidth) > size.width + 1f
    val pastLimit = mp.didExceedMaxLines && !ellipsis
    return taller || wider || pastLimit
}

/** Why [drawnCut] said so, for a failure message. */
fun TextLayoutResult.cutDetail(): String {
    val mp = multiParagraph
    return "box ${size.width}x${size.height}, text ${ceil(mp.intrinsics.maxIntrinsicWidth).toInt()} wide x ${ceil(mp.height).toInt()} tall" +
        (if (mp.didExceedMaxLines) ", past ${layoutInput.maxLines} line(s)" else "")
}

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

/**
 * Every window's root view (the activity, popups, dialogs): WindowManagerGlobal's own list, the one Espresso reads.
 * Robolectric runs the real framework class, so popups (menus, the selection toolbar) and dialogs are in it.
 */
@Suppress("UNCHECKED_CAST")
fun rootViews(): List<android.view.View> {
    val wmg = Class.forName("android.view.WindowManagerGlobal")
    val instance = wmg.getMethod("getInstance").invoke(null)
    val field = wmg.getDeclaredField("mViews").apply { isAccessible = true }
    return (field.get(instance) as List<android.view.View>).toList()
}

/**
 * Google's Accessibility Test Framework on every shown window, called directly (Compose's
 * enableAccessibilityChecks hook does nothing under Robolectric). An ERROR result throws.
 */
fun atfCheckAllWindows() {
    val validator = com.google.android.apps.common.testing.accessibility.framework.integrations.espresso.AccessibilityValidator()
        .setRunChecksFromRootView(true)
    val main = android.os.Looper.getMainLooper()
    check(android.os.Looper.myLooper() == main) { "on the main looper (Robolectric's test thread)" }
    for (v in rootViews()) if (v.isShown) validator.check(v)
}

/**
 * Robolectric's AccessibilityManager as on a phone with a screen reader on: Compose answers the
 * AccessibilityNodeInfo requests ATF makes only while an accessibility service is enabled.
 */
fun screenReaderOn(context: android.content.Context) {
    val am = context.getSystemService(android.content.Context.ACCESSIBILITY_SERVICE) as android.view.accessibility.AccessibilityManager
    val shadow = org.robolectric.Shadows.shadowOf(am)
    shadow.setEnabled(true)
    shadow.setTouchExplorationEnabled(true)
    val info = android.accessibilityservice.AccessibilityServiceInfo().apply {
        feedbackType = android.accessibilityservice.AccessibilityServiceInfo.FEEDBACK_SPOKEN
    }
    runCatching { shadow.javaClass.getMethod("setEnabledAccessibilityServiceList", List::class.java).invoke(shadow, listOf(info)) }
}

/** Every AndroidComposeView under [v]. */
fun composeViews(v: android.view.View): List<android.view.View> =
    if (v.javaClass.name == "androidx.compose.ui.platform.AndroidComposeView") listOf(v)
    else if (v is android.view.ViewGroup) (0 until v.childCount).flatMap { composeViews(v.getChildAt(it)) }
    else emptyList()

/** Compose's own test switch that turns its accessibility tree on (found by name; the names it found). */
fun forceComposeAccessibility(root: android.view.View): String {
    val found = mutableListOf<String>()
    for (cv in composeViews(root)) {
        var c: Class<*>? = cv.javaClass
        while (c != null && c != Any::class.java) {
            for (m in c.declaredMethods) if (m.parameterTypes.size == 1 && m.parameterTypes[0] == Boolean::class.javaPrimitiveType &&
                (m.name.contains("forceAccessibility", true) || m.name.contains("ForceEnabledForTesting", true))) {
                m.isAccessible = true
                found += c.simpleName + "." + m.name + "=" + runCatching { m.invoke(cv, true); "ok" }.getOrElse { it.javaClass.simpleName }
            }
            for (f in c.declaredFields) if (f.type.name.contains("AccessibilityDelegate")) {
                f.isAccessible = true
                val d = f.get(cv) ?: continue
                for (m in d.javaClass.declaredMethods) if (m.parameterTypes.size == 1 && m.parameterTypes[0] == Boolean::class.javaPrimitiveType &&
                    m.name.contains("ForceEnabledForTesting", true)) {
                    m.isAccessible = true
                    found += d.javaClass.simpleName + "." + m.name + "=" + runCatching { m.invoke(d, true); "ok" }.getOrElse { it.javaClass.simpleName }
                }
            }
            c = c.superclass
        }
    }
    return found.joinToString().ifEmpty { "no switch found" }
}

/** What ATF sees in every window: its elements and the results its latest checks give (for the gate's own control). */
fun atfReport(): String = buildString {
    for (v in rootViews()) {
        append("root ${v.javaClass.simpleName} shown=${v.isShown}; ")
        runCatching {
            val h = com.google.android.apps.common.testing.accessibility.framework.uielement.AccessibilityHierarchyAndroid.newBuilder(v).build()
            val views = h.getActiveWindow().getAllViews()
            append("elements=${views.size}: ")
            for (e in views) append("[${e.getClassName()} vis=${e.isVisibleToUser()} click=${e.isClickable()} ${e.getBoundsInScreen()}] ")
            val preset = com.google.android.apps.common.testing.accessibility.framework.AccessibilityCheckPreset.LATEST
            val checks = com.google.android.apps.common.testing.accessibility.framework.AccessibilityCheckPreset.getAccessibilityHierarchyChecksForPreset(preset)
            for (c in checks) for (r in c.runCheckOnHierarchy(h)) if (r.getType().name != "NOT_RUN") append("{${c.javaClass.simpleName} ${r.getType()}} ")
        }.onFailure { append("ATF failed: $it ") }
    }
}
