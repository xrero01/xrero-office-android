package com.xrero.office.editor.chrome.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp

/**
 * A two-state control in the iOS keyboard-bar look: the accent at 15 % behind it when on (its glyph in
 * [ChromeColors.onTint], which reads on that tint), 48 dp tall, its label for TalkBack. Semantics: a checkbox-like toggle (TalkBack reads "on" / "off").
 */
@Composable
internal fun ChromeToggle(
    on: Boolean,
    label: String,
    tag: String,
    accent: Color,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
    content: @Composable BoxScope.() -> Unit,
) {
    val shape = RoundedCornerShape(10.dp)
    Box(
        modifier = modifier
            .heightIn(min = 48.dp)
            .clip(shape)
            .background(if (on) accent.copy(alpha = 0.15f) else MaterialTheme.colorScheme.surfaceContainerLowest, shape)
            .toggleable(value = on, role = Role.Checkbox, onValueChange = { onClick() })
            .semantics { contentDescription = label }
            .testTag(tag),
        contentAlignment = Alignment.Center,
    ) {
        CompositionLocalProvider(LocalContentColor provides if (on) ChromeColors.onTint(accent) else MaterialTheme.colorScheme.onSurface) {
            content()
        }
    }
}

/** One of a group (direction, alignment, spacing, style): selected = the accent at 15 %, an outline, and its label in [ChromeColors.onTint]. */
@Composable
internal fun ChromePill(
    selected: Boolean,
    label: String,
    tag: String,
    accent: Color,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
    content: @Composable BoxScope.() -> Unit,
) {
    val shape = RoundedCornerShape(10.dp)
    Box(
        modifier = modifier
            .heightIn(min = 48.dp)
            .clip(shape)
            .background(if (selected) accent.copy(alpha = 0.15f) else MaterialTheme.colorScheme.surfaceContainerLowest, shape)
            .then(if (selected) Modifier.border(1.5.dp, accent, shape) else Modifier)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .semantics { contentDescription = label }
            .testTag(tag),
        contentAlignment = Alignment.Center,
    ) {
        CompositionLocalProvider(LocalContentColor provides if (selected) ChromeColors.onTint(accent) else MaterialTheme.colorScheme.onSurface) {
            content()
        }
    }
}

/**
 * The drag handle of every bottom sheet: Material's own 32 x 4 dp pill, in a whole 48 x 48 dp box. Material makes the
 * handle a button (a tap expands or dismisses the sheet) but lays it out 32 dp wide: Google's Accessibility Test
 * Framework reported "This item's width is 32dp" on the format and Sum sheets (CI run 47580756814, emulator). Tagged
 * xr-sheet-handle: its top is the sheet's top edge (the device suite measures the dimmed area above an open sheet).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ChromeDragHandle() {
    BottomSheetDefaults.DragHandle(Modifier.minimumInteractiveComponentSize().testTag("xr-sheet-handle"))
}

/** A colour circle (null = Automatic / none: a slashed circle), 48 dp target. */
@Composable
internal fun Swatch(hex: String?, selected: Boolean, label: String, tag: String, accent: Color, onClick: () -> Unit) {
    Box(
        Modifier
            .size(48.dp)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .semantics { contentDescription = label }
            .testTag(tag),
        contentAlignment = Alignment.Center,
    ) {
        val ring = if (selected) accent else MaterialTheme.colorScheme.outlineVariant
        Box(
            Modifier
                .size(32.dp)
                .clip(CircleShape)
                .background(hex?.let { hexColor(it) } ?: MaterialTheme.colorScheme.surfaceContainerHigh, CircleShape)
                .border(if (selected) 3.dp else 1.dp, ring, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            if (hex == null) Icon(ChromeIcons.Close, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/**
 * Draws [content] left to right whatever the app's direction: B I U S, alignment edges, direction glyphs, digits.
 * The layout direction alone does not do it for text: a Text with no text direction takes its paragraph direction
 * from the LOCALE, so in Arabic "-15" read "15-", "3 / 12" read "12 / 3" and a formula key's "(" was drawn as ")".
 * The texts inside get a left-to-right paragraph too (a Text given its own style sets [ltrText] on it).
 */
@Composable
internal fun ForceLtr(content: @Composable () -> Unit) {
    CompositionLocalProvider(
        LocalLayoutDirection provides LayoutDirection.Ltr,
        LocalTextStyle provides LocalTextStyle.current.copy(textDirection = TextDirection.Ltr),
        content = content,
    )
}

/** [style] with a left-to-right paragraph, for a Text inside [ForceLtr] that passes its own style. */
internal fun ltrText(style: TextStyle): TextStyle = style.copy(textDirection = TextDirection.Ltr)

/** A glyph for a toggle / pill. */
@Composable
internal fun Glyph(icon: ImageVector, modifier: Modifier = Modifier) {
    Icon(icon, contentDescription = null, modifier = modifier.padding(horizontal = 8.dp).size(24.dp))
}

/** "RRGGBB" -> Color. */
internal fun hexColor(hex: String): Color = Color(0xFF000000 or (hex.toLongOrNull(16) ?: 0L))

/** "RRGGBB" -> "r,g,b" for the engine's asc_CColor. */
internal fun rgbArgs(hex: String): String {
    val v = hex.toIntOrNull(16) ?: 0
    return "${(v shr 16) and 255},${(v shr 8) and 255},${v and 255}"
}
