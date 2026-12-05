package com.xrero.office.editor.chrome.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import com.xrero.office.editor.chrome.EditorChromeSession
import com.xrero.office.editor.chrome.R
import com.xrero.office.editor.chrome.bridge.MiniJson
import com.xrero.office.editor.chrome.bridge.asDouble
import kotlin.math.ceil

/**
 * Where xr-host.js asks for the edit menu after a long press (iOS `EditMenu.Request`): the line around the finger in
 * web view CSS px (= dp at the editor page's scale 1), what is selected there, and whether the reading view is on.
 */
data class EditMenuRequest(
    val x: Double, val y: Double, val w: Double, val h: Double,
    val type: String, val selected: Boolean, val readOnly: Boolean,
) {
    companion object {
        /** The 'editmenu' command's JSON; '' (close) or anything unreadable -> null. */
        fun parse(json: String): EditMenuRequest? {
            val o = MiniJson.obj(json) ?: return null
            val x = o["x"].asDouble() ?: return null
            val y = o["y"].asDouble() ?: return null
            return EditMenuRequest(
                x, y, maxOf(o["w"].asDouble() ?: 2.0, 2.0), maxOf(o["h"].asDouble() ?: 24.0, 2.0),
                (o["type"] as? String) ?: "none", o["sel"] == true, o["ro"] == true,
            )
        }
    }
}

/** The system clipboard, behind a seam for tests. Plain text only (Xrero's own copies paste back with formatting). */
interface ChromeClipboard {
    fun text(): String?
    fun setText(text: String)
}

class AndroidChromeClipboard(context: Context) : ChromeClipboard {
    private val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    override fun text(): String? = runCatching { cm.primaryClip?.getItemAt(0)?.coerceToText(null)?.toString() }.getOrNull()
    override fun setText(text: String) { cm.setPrimaryClip(ClipData.newPlainText("Xrero Office", text)) }
}

/**
 * The floating selection toolbar (plan §9.5 E, iOS EditMenu, plan S5): Cut, Copy, Paste, Select all, and Bold /
 * Italic for selected text - in the app's language, mirrored in Arabic, 48 dp rows. It replaces the editors' desktop
 * right-click menu on touch (xr-host.js swallows that one and sends 'editmenu'). Shown above the touched line (below it
 * when there is no room), it never takes focus: the editor keeps the keyboard and its caret. Reading view: Copy and
 * Select all only. Each action is one bridge call (__xrEditMenu; Paste reads the clipboard on that tap only).
 *
 * Back closes it before anything else (plan §2.3). Every action is a whole 48 dp target with its whole label: on a
 * narrow window or at a large font size the actions that do not fit in one row go behind the toolbar's own ⋮
 * ("xr-sel-more"), which opens them as a list under the row - nothing is squeezed or cut.
 */
@Composable
internal fun SelectionToolbar(session: EditorChromeSession, request: EditMenuRequest) {
    val density = LocalDensity.current
    val gap = with(density) { 8.dp.roundToPx() }
    val anchor = with(density) {
        IntRect(request.x.dp.roundToPx(), request.y.dp.roundToPx(), (request.x + request.w).dp.roundToPx(), (request.y + request.h).dp.roundToPx())
    }
    val provider = object : PopupPositionProvider {
        override fun calculatePosition(anchorBounds: IntRect, windowSize: IntSize, layoutDirection: LayoutDirection, popupContentSize: IntSize): IntOffset {
            // anchorBounds = the editor area; the request is relative to it
            val cx = anchorBounds.left + anchor.center.x
            val x = (cx - popupContentSize.width / 2).coerceIn(gap, maxOf(gap, windowSize.width - popupContentSize.width - gap))
            val above = anchorBounds.top + anchor.top - gap - popupContentSize.height
            val y = if (above >= anchorBounds.top) above else anchorBounds.top + anchor.bottom + gap
            return IntOffset(x, y.coerceIn(0, maxOf(0, windowSize.height - popupContentSize.height)))
        }
    }
    val close = { session.editMenu = null }
    // added after the editor screen's own Back handler, so this one runs first: Back closes the toolbar only
    BackHandler { close() }
    val cannotPaste = stringResource(R.string.xrc_cannot_paste)
    val ro = request.readOnly
    val actions = buildList {
        if (request.selected && !ro) add(SelAction(stringResource(R.string.xrc_cut), "xr-sel-cut") { session.editMenuAction("cut") })
        if (request.selected) add(SelAction(stringResource(R.string.xrc_copy), "xr-sel-copy") { session.editMenuAction("copy") })
        if (!ro) add(SelAction(stringResource(R.string.xrc_paste), "xr-sel-paste") { session.editMenuAction("paste") { session.notify(cannotPaste) } })
        add(SelAction(stringResource(R.string.xrc_select_all), "xr-sel-selectall") { session.editMenuAction("selectall") })
        if (request.selected && request.type == "text" && !ro) {
            add(SelAction(stringResource(R.string.xrc_fmt_bold), "xr-sel-bold", weight = FontWeight.Bold) { session.editMenuAction("bold") })
            add(SelAction(stringResource(R.string.xrc_fmt_italic), "xr-sel-italic", style = FontStyle.Italic) { session.editMenuAction("italic") })
        }
    }
    var overflowOpen by remember(request) { mutableStateOf(false) }
    val moreLabel = stringResource(R.string.xrc_more)
    val textStyle = MaterialTheme.typography.labelLarge
    val measurer = rememberTextMeasurer()
    val fallbackWidth = with(density) { LocalWindowInfo.current.containerSize.width.toDp() }
    Popup(popupPositionProvider = provider, onDismissRequest = close, properties = PopupProperties(focusable = false)) {
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant),
            shadowElevation = 6.dp,
            tonalElevation = 3.dp,
        ) {
            BoxWithConstraints {
                // the room in one row: the window less the 8 dp kept on each side and the row's own 4 dp padding
                val window = if (constraints.hasBoundedWidth) maxWidth else fallbackWidth
                val room = with(density) { (window - 2 * 8.dp - 2 * 4.dp).toPx() }
                val minTarget = with(density) { 48.dp.toPx() }
                val padding = with(density) { (2 * ACTION_PADDING).toPx() }
                val widths = actions.map { a ->
                    val w = measurer.measure(
                        a.label, textStyle.copy(fontWeight = a.weight, fontStyle = a.style), maxLines = 1, softWrap = false,
                    ).size.width
                    maxOf(minTarget, ceil(w.toFloat()) + padding)
                }
                val inRow = if (widths.sum() <= room) actions.size else {
                    var used = minTarget                                   // the ⋮ button
                    var n = 0
                    while (n < actions.size && used + widths[n] <= room) { used += widths[n]; n++ }
                    n
                }
                val rest = actions.drop(inRow)
                Column(Modifier.width(IntrinsicSize.Max)) {
                    Row(Modifier.padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        for (a in actions.take(inRow)) RowAction(a, textStyle)
                        if (rest.isNotEmpty()) {
                            Box(
                                Modifier
                                    .testTag("xr-sel-more")
                                    .size(48.dp)
                                    .clip(RoundedCornerShape(8.dp))
                                    .clickable(role = Role.Button) { overflowOpen = !overflowOpen }
                                    .semantics { contentDescription = moreLabel },
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(ChromeIcons.More, null, tint = ChromeColors.textAccent)
                            }
                        }
                    }
                    if (overflowOpen && rest.isNotEmpty()) {
                        HorizontalDivider()
                        for (a in rest) ListAction(a, textStyle)
                    }
                }
            }
        }
    }
}

private val ACTION_PADDING = 12.dp

private class SelAction(
    val label: String,
    val tag: String,
    val weight: FontWeight? = null,
    val style: FontStyle? = null,
    val onClick: () -> Unit,
)

/** One action in the row: at least 48 x 48 dp, 12 dp each side of its label (never narrower than the label). */
@Composable
private fun RowAction(a: SelAction, textStyle: TextStyle) {
    Box(
        Modifier
            .testTag(a.tag)
            .heightIn(min = 48.dp)
            .widthIn(min = 48.dp)
            .clip(RoundedCornerShape(8.dp))
            .clickable(role = Role.Button, onClick = a.onClick)
            .padding(horizontal = ACTION_PADDING),
        contentAlignment = Alignment.Center,
    ) {
        Text(a.label, style = textStyle, color = ChromeColors.textAccent, fontWeight = a.weight, fontStyle = a.style, maxLines = 1, softWrap = false)
    }
}

/** One action in the overflow list under the row: a full-width 48 dp line. */
@Composable
private fun ListAction(a: SelAction, textStyle: TextStyle) {
    Box(
        Modifier
            .testTag(a.tag)
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clickable(role = Role.Button, onClick = a.onClick)
            .padding(horizontal = 16.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        Text(a.label, style = textStyle, color = ChromeColors.textAccent, fontWeight = a.weight, fontStyle = a.style, maxLines = 1, softWrap = false)
    }
}
