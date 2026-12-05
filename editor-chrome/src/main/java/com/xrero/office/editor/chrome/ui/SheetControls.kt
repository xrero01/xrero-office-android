package com.xrero.office.editor.chrome.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xrero.office.editor.chrome.DocKind
import com.xrero.office.editor.chrome.EditorChromeSession
import com.xrero.office.editor.chrome.R
import com.xrero.office.editor.chrome.SheetNumber
import com.xrero.office.editor.chrome.bridge.SelectionMath

// Spreadsheets on the phone (iOS SheetControls.swift, plan S3): "what's the total?" with no typing, and the symbols a
// formula needs next to the keyboard. The A1 chip (name box) and the 44 dp formula bar are the EDITOR's own fields,
// restyled in web/xr-host.js (sheetTouch), exactly as on iOS: the address typed into the chip and the formula bar keep
// the editor's own behaviour. Everything here only READS the state and sends one bridge call per tap.

/** "Sum 1,288": a 36 dp capsule in a 48 dp target over the sheet's bottom bar; a tap opens the Sum sheet. */
@Composable
internal fun SumCapsule(math: SelectionMath, onOpen: () -> Unit, modifier: Modifier = Modifier) {
    val label = stringResource(R.string.xrc_sum)
    val value = SheetNumber.format(math.sum)
    val hint = stringResource(R.string.xrc_sum_hint)
    Box(
        modifier
            .heightIn(min = 48.dp)
            .clickable(role = Role.Button, onClickLabel = hint, onClick = onOpen)
            .semantics { contentDescription = "$label $value" }
            .testTag("xr-sum"),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            shape = RoundedCornerShape(18.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant),
            shadowElevation = 3.dp,
        ) {
            // 36 dp, taller with a large font size (the label and the total are never cut)
            Row(Modifier.heightIn(min = 36.dp).padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(label, color = MaterialTheme.colorScheme.onSurfaceVariant, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                Spacer(Modifier.width(6.dp))
                ForceLtr {           // digits are never mirrored
                    Text(value, color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.SemiBold, fontSize = 15.sp, maxLines = 1)
                }
                Spacer(Modifier.width(4.dp))
                Icon(ChromeIcons.Collapse, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

/**
 * The selection's figures, each with "Insert below": the formula goes into the cell under the selected range (the
 * engine's AutoSum path, __xrCellFunc), so the answer can stay in the sheet.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SumSheet(session: EditorChromeSession, math: SelectionMath) {
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(onDismissRequest = { session.sumSheetShown = false }, sheetState = sheet, dragHandle = { ChromeDragHandle() }, modifier = Modifier.testTag("xr-sum-sheet")) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).navigationBarsPadding().padding(bottom = 16.dp)) {
            Text(stringResource(R.string.xrc_selection), style = MaterialTheme.typography.titleLarge)
            Spacer(Modifier.size(8.dp))
            val rows = buildList {
                if (math.sum.isNotEmpty()) add(SumRow("sum", "SUM", R.string.xrc_sum, math.sum))
                if (math.average.isNotEmpty()) add(SumRow("average", "AVERAGE", R.string.xrc_average, math.average))
                if (math.min.isNotEmpty()) add(SumRow("min", "MIN", R.string.xrc_min, math.min))
                if (math.max.isNotEmpty()) add(SumRow("max", "MAX", R.string.xrc_max, math.max))
                // the engine's Count is every filled cell, which COUNTA gives back
                add(SumRow("count", "COUNTA", R.string.xrc_count, math.count.toString()))
            }
            for ((i, row) in rows.withIndex()) {
                if (i > 0) HorizontalDivider()
                val name = stringResource(row.label)
                val a11y = stringResource(R.string.xrc_insert_below_label, name)
                Row(Modifier.fillMaxWidth().heightIn(min = 64.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(name, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        ForceLtr {
                            Text(
                                SheetNumber.format(row.value), style = ltrText(MaterialTheme.typography.titleLarge),
                                modifier = Modifier.testTag("xr-sum-value-${row.id}"),
                            )
                        }
                    }
                    OutlinedButton(
                        onClick = {
                            session.sumSheetShown = false
                            session.controller.cellFunc(row.fn)
                        },
                        colors = chromeOutlinedButtonColors(),
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .semantics { contentDescription = a11y }
                            .testTag("xr-sum-insert-${row.id}"),
                    ) {
                        Text(stringResource(R.string.xrc_insert_below))
                    }
                }
            }
            Spacer(Modifier.size(8.dp))
            Text(
                pluralStringResource(R.plurals.xrc_cells_selected, math.count, math.count.toString()),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

private data class SumRow(val id: String, val fn: String, val label: Int, val value: String)

/**
 * The spreadsheet's formula key row above the keyboard (iOS SheetKeyBar, plan S3): = Σ ( ) : , ⇥ scroll; ✕ ✓ and
 * "hide keyboard" stay at the trailing end. The symbol keys go into the open cell editor at its cursor
 * (__xrCellKey); with no cell open they are typed through the keyboard path, which starts an edit like a typed letter.
 * Compose buttons never take focus in touch mode: the editor keeps the keyboard and its caret.
 */
@Composable
internal fun SheetKeyBar(session: EditorChromeSession) {
    val accent = ChromeColors.accent(DocKind.CELL)
    val c = session.controller
    Surface(color = MaterialTheme.colorScheme.surfaceContainer, modifier = Modifier.fillMaxWidth().testTag("xr-sheet-keys")) {
        Column {
            HorizontalDivider()
            Row(Modifier.height(48.dp), verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    KeyText("=", R.string.xrc_key_equals, "equals") { c.cellKey("=") }
                    KeyIcon(ChromeIcons.Sum, R.string.xrc_key_autosum, "sum") { c.cellKey("sum") }
                    KeyText("(", R.string.xrc_key_open, "open") { c.cellKey("(") }
                    KeyText(")", R.string.xrc_key_close, "close") { c.cellKey(")") }
                    KeyText(":", R.string.xrc_key_colon, "colon") { c.cellKey(":") }
                    KeyText(",", R.string.xrc_key_sep, "sep") { c.cellKey("sep") }
                    KeyIcon(ChromeIcons.NextCell, R.string.xrc_key_tab, "tab", mirrors = true) { c.cellKey("tab") }
                }
                VerticalDivider(Modifier.height(28.dp))
                Row(Modifier.padding(horizontal = 6.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    KeyIcon(ChromeIcons.Close, R.string.xrc_key_cancel, "cancel") { c.cellKey("cancel") }
                    KeyIcon(ChromeIcons.Check, R.string.xrc_key_commit, "commit", accent = accent) { c.cellKey("commit") }
                    KeyIcon(ChromeIcons.HideKeyboard, R.string.xrc_hide_keyboard, "hide") { session.bridge.hideKeyboard() }
                }
            }
        }
    }
}

/**
 * A key that shows the character it inserts. A parenthesis keeps its meaning in a formula, so the key is laid out
 * left to right in Arabic too (a right-to-left paragraph draws '(' as its mirror image, ')'). The glyph is a key cap,
 * not running text: a fixed 22 dp like the keyboard's own keys, so a large font size cannot push it out of its face.
 */
@Composable
private fun KeyText(text: String, label: Int, id: String, onClick: () -> Unit) {
    val density = LocalDensity.current
    val size = with(density) { 22.dp.toSp() }
    val line = with(density) { 26.dp.toSp() }
    KeyFace(label, id, null, onClick) {
        ForceLtr {
            Text(text, fontFamily = FontFamily.Monospace, fontSize = size, lineHeight = line, fontWeight = FontWeight.Medium, maxLines = 1)
        }
    }
}

@Composable
private fun KeyIcon(icon: ImageVector, label: Int, id: String, mirrors: Boolean = false, accent: Color? = null, onClick: () -> Unit) {
    KeyFace(label, id, accent, onClick) {
        if (mirrors) Icon(icon, null, Modifier.size(22.dp)) else ForceLtr { Icon(icon, null, Modifier.size(22.dp)) }
    }
}

/** 36 x 32 dp key face (a light fill, so the row reads as keys) in a 48 dp target. */
@Composable
private fun KeyFace(label: Int, id: String, accent: Color?, onClick: () -> Unit, content: @Composable () -> Unit) {
    val description = stringResource(label)
    Box(
        Modifier
            .size(48.dp)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = description }
            .testTag("xr-fk-$id"),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier
                .size(width = 40.dp, height = 34.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(accent?.copy(alpha = 0.15f) ?: MaterialTheme.colorScheme.surfaceContainerHighest),
            contentAlignment = Alignment.Center,
        ) {
            androidx.compose.runtime.CompositionLocalProvider(
                androidx.compose.material3.LocalContentColor provides (accent?.let { ChromeColors.onTint(it) } ?: MaterialTheme.colorScheme.onSurface),
            ) { content() }
        }
    }
}
