package com.xrero.office.editor.chrome.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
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
    val cannotPaste = stringResource(R.string.xrc_cannot_paste)
    Popup(popupPositionProvider = provider, onDismissRequest = close, properties = PopupProperties(focusable = false)) {
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant),
            shadowElevation = 6.dp,
            tonalElevation = 3.dp,
        ) {
            Row(Modifier.padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                val ro = request.readOnly
                if (request.selected && !ro) Action(R.string.xrc_cut, "xr-sel-cut") { session.editMenuAction("cut") }
                if (request.selected) Action(R.string.xrc_copy, "xr-sel-copy") { session.editMenuAction("copy") }
                if (!ro) Action(R.string.xrc_paste, "xr-sel-paste") { session.editMenuAction("paste") { session.notify(cannotPaste) } }
                Action(R.string.xrc_select_all, "xr-sel-selectall") { session.editMenuAction("selectall") }
                if (request.selected && request.type == "text" && !ro) {
                    Action(R.string.xrc_fmt_bold, "xr-sel-bold", weight = FontWeight.Bold) { session.editMenuAction("bold") }
                    Action(R.string.xrc_fmt_italic, "xr-sel-italic", style = FontStyle.Italic) { session.editMenuAction("italic") }
                }
            }
        }
    }
}

@Composable
private fun Action(label: Int, tag: String, weight: FontWeight? = null, style: FontStyle? = null, onClick: () -> Unit) {
    TextButton(onClick = onClick, modifier = Modifier.heightIn(min = 48.dp).testTag(tag)) {
        Text(stringResource(label), fontWeight = weight, fontStyle = style, maxLines = 1)
    }
}
