package com.xrero.office.editor.chrome.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.xrero.office.editor.chrome.DocKind
import com.xrero.office.editor.chrome.EditorBarStatus
import com.xrero.office.editor.chrome.EditorChromeSession
import com.xrero.office.editor.chrome.FileNames
import com.xrero.office.editor.chrome.R
import com.xrero.office.editor.chrome.bridge.EditorState

/**
 * The editor's one native top bar (iOS `EditorTopBar`, plan §9.5 E): Back, the file name with its Opening / Saving /
 * Edited / Saved line (a tap opens Rename, Duplicate, Move), [Present] for slides, Undo (Redo too at >= 600 dp),
 * Aa (Word), Edit / Done (Word and PDF), and ⋮. It replaces the editors' own title row (hidden by xr-host.js), so the
 * page gets the room. 56 dp; it takes the status-bar inset (edge-to-edge). Mirrored as one piece in Arabic.
 *
 * Undo / Redo call __xrUndo on the tap only; no key binding here (the engine handles a hardware Ctrl+Z itself, a
 * second binding would undo twice).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun EditorTopBar(
    session: EditorChromeSession,
    state: EditorState,
    wide: Boolean,
    fileOps: Boolean,
    onBack: () -> Unit,
    onRename: () -> Unit,
    onDuplicate: () -> Unit,
    onMove: () -> Unit,
    onShare: () -> Unit,
    onAccount: () -> Unit,
    onAbout: () -> Unit,
) {
    val reading = session.reading
    val kind = session.kind
    TopAppBar(
        expandedHeight = 56.dp,
        // the screen around it already pads the horizontal safe area (cutouts, side navigation bar)
        windowInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Top),
        colors = TopAppBarDefaults.topAppBarColors(
            containerColor = MaterialTheme.colorScheme.surface,
            scrolledContainerColor = MaterialTheme.colorScheme.surfaceContainer,
        ),
        navigationIcon = {
            IconButton(onClick = onBack, modifier = Modifier.testTag("xr-bar-back")) {
                Icon(ChromeIcons.Back, contentDescription = stringResource(R.string.xrc_documents))
            }
        },
        title = {
            BarTitle(
                name = FileNames.baseName(session.fileName),
                line = session.barStatus.line(state),
                menu = fileOps,
                onRename = onRename, onDuplicate = onDuplicate, onMove = onMove,
            )
        },
        actions = {
            if (kind == DocKind.SLIDE) {
                IconButton(onClick = { session.slides.startPresent() }, modifier = Modifier.testTag("xr-bar-present")) {
                    Icon(ChromeIcons.Present, contentDescription = stringResource(R.string.xrc_present))
                }
            }
            if (!reading.reading) {
                IconButton(
                    onClick = { session.controller.undo(false) },
                    enabled = state.canUndo,
                    modifier = Modifier.testTag("xr-bar-undo"),
                ) { Icon(ChromeIcons.Undo, contentDescription = stringResource(R.string.xrc_undo)) }
                if (wide) {
                    IconButton(
                        onClick = { session.controller.undo(true) },
                        enabled = state.canRedo,
                        modifier = Modifier.testTag("xr-bar-redo"),
                    ) { Icon(ChromeIcons.Redo, contentDescription = stringResource(R.string.xrc_redo)) }
                }
                if (kind == DocKind.WORD) {
                    IconButton(onClick = { session.showFormat() }, modifier = Modifier.testTag("xr-bar-format")) {
                        Icon(ChromeIcons.Format, contentDescription = stringResource(R.string.xrc_format))
                    }
                }
            }
            // phone: while editing, the way back to reading is the ⋮ menu's first entry (a fifth item in the bar
            // left no room for the file name and its status line)
            if (reading.available && (reading.reading || wide)) {
                TextButton(
                    onClick = { session.toggleReading() },
                    modifier = Modifier.testTag("xr-bar-edit").defaultMinSize(minWidth = 48.dp, minHeight = 48.dp),
                ) {
                    Text(
                        stringResource(if (reading.reading) R.string.xrc_edit else R.string.xrc_done),
                        fontWeight = FontWeight.SemiBold, maxLines = 1,
                    )
                }
            }
            DocumentMenuButton(
                session = session, state = state, wide = wide,
                onShare = onShare, onAccount = onAccount, onAbout = onAbout,
            )
        },
    )
}

/**
 * The file name (titleMedium, cut in the middle so the start and the end stay readable) over a labelSmall status
 * line: Opening… / Saving… / Edited / Saved (only after a completed save); nothing for a document just opened.
 */
@Composable
private fun BarTitle(
    name: String,
    line: EditorBarStatus.StatusLine?,
    menu: Boolean,
    onRename: () -> Unit,
    onDuplicate: () -> Unit,
    onMove: () -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    val lineText = when (line) {
        EditorBarStatus.StatusLine.OPENING -> stringResource(R.string.xrc_opening)
        EditorBarStatus.StatusLine.SAVING -> stringResource(R.string.xrc_saving)
        EditorBarStatus.StatusLine.EDITED -> stringResource(R.string.xrc_edited)
        EditorBarStatus.StatusLine.SAVED -> stringResource(R.string.xrc_saved)
        null -> null
    }
    val menuLabel = stringResource(R.string.xrc_title_menu, name)
    Box {
        Column(
            modifier = Modifier
                .widthIn(max = 320.dp)
                .then(
                    if (menu) Modifier
                        .clickable(role = Role.Button) { open = true }
                        .semantics { contentDescription = menuLabel }
                        .testTag("xr-bar-title-menu")
                    else Modifier,
                )
                .padding(vertical = 4.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = name,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.MiddleEllipsis,
                    modifier = Modifier.weight(1f, fill = false).testTag("xr-bar-title"),
                )
                if (menu) {
                    Spacer(Modifier.width(2.dp))
                    Icon(
                        ChromeIcons.Expand, contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(18.dp),
                    )
                }
            }
            if (lineText != null) {
                Text(
                    text = lineText,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    modifier = Modifier.testTag("xr-bar-status"),
                )
            }
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.xrc_rename)) },
                leadingIcon = { Icon(ChromeIcons.Rename, null) },
                onClick = { open = false; onRename() },
                modifier = Modifier.testTag("xr-title-rename"),
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.xrc_duplicate)) },
                leadingIcon = { Icon(ChromeIcons.Duplicate, null) },
                onClick = { open = false; onDuplicate() },
                modifier = Modifier.testTag("xr-title-duplicate"),
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.xrc_move)) },
                leadingIcon = { Icon(ChromeIcons.Move, null) },
                onClick = { open = false; onMove() },
                modifier = Modifier.testTag("xr-title-move"),
            )
        }
    }
}
