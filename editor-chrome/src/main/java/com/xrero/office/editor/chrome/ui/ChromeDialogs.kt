package com.xrero.office.editor.chrome.ui

import android.text.format.Formatter
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.xrero.office.editor.chrome.DocFileInfo
import com.xrero.office.editor.chrome.DocKind
import com.xrero.office.editor.chrome.DocumentMenuModel
import com.xrero.office.editor.chrome.R
import com.xrero.office.editor.chrome.SaveProblem
import com.xrero.office.editor.chrome.bridge.CopyNoticeText
import java.text.DateFormat
import java.util.Date
import java.util.Locale

/** Rename (iOS title menu, plan M4b): the base name selected, cleaned on OK by the caller. */
@Composable
internal fun RenameDialog(current: String, onRename: (String) -> Unit, onDismiss: () -> Unit) {
    var value by remember { mutableStateOf(TextFieldValue(current, TextRange(0, current.length))) }
    val focus = remember { FocusRequester() }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.xrc_rename_title)) },
        text = {
            OutlinedTextField(
                value = value,
                onValueChange = { value = it },
                label = { Text(stringResource(R.string.xrc_name)) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { onRename(value.text) }),
                textStyle = MaterialTheme.typography.bodyLarge.copy(textDirection = TextDirection.Content),
                modifier = Modifier.fillMaxWidth().focusRequester(focus).testTag("xr-rename-field"),
            )
        },
        confirmButton = {
            TextButton(colors = chromeTextButtonColors(), onClick = { onRename(value.text) }, modifier = Modifier.testTag("xr-rename-ok")) {
                Text(stringResource(R.string.xrc_rename))
            }
        },
        dismissButton = {
            TextButton(colors = chromeTextButtonColors(), onClick = onDismiss, modifier = Modifier.testTag("xr-rename-cancel")) {
                Text(stringResource(R.string.xrc_cancel))
            }
        },
    )
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
}

/**
 * Go to page (reading view): any digits the keyboard types (Arabic-Indic ones too), at most 6. Clamped by the
 * editor itself (__xrReadGoTo reads its live count): the app's count may still be 0 while Word paginates.
 */
@Composable
internal fun GoToPageDialog(pages: Int, onGo: (Int) -> Unit, onDismiss: () -> Unit) {
    var text by remember { mutableStateOf("") }
    val go = {
        goToPageIndex(text, pages)?.let(onGo)
        onDismiss()
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.xrc_go_to_page)) },
        text = {
            Column {
                if (pages > 0) {
                    Text(stringResource(R.string.xrc_page_range, pages.toString()), style = MaterialTheme.typography.bodyMedium)
                    Spacer(Modifier.size(8.dp))
                }
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it.take(12) },
                    label = { Text(stringResource(R.string.xrc_page_number)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Go),
                    keyboardActions = KeyboardActions(onGo = { go() }),
                    modifier = Modifier.fillMaxWidth().testTag("xr-read-page-field"),
                )
            }
        },
        confirmButton = {
            TextButton(colors = chromeTextButtonColors(), onClick = go, modifier = Modifier.testTag("xr-read-page-go")) { Text(stringResource(R.string.xrc_go)) }
        },
        dismissButton = { TextButton(colors = chromeTextButtonColors(), onClick = onDismiss) { Text(stringResource(R.string.xrc_cancel)) } },
    )
}

/** The 0-based page to go to for what was typed, clamped to a known count; null for no number. */
internal fun goToPageIndex(text: String, pages: Int): Int? {
    val n = pageNumber(text)
    if (n < 1) return null
    return if (pages > 0) minOf(n, pages) - 1 else n - 1
}

/** The page number typed, from any decimal digits (Western or Arabic-Indic), at most 6 of them; 0 for none. */
internal fun pageNumber(text: String): Int =
    text.mapNotNull { c -> Character.digit(c, 10).takeIf { it >= 0 } }.take(6).fold(0) { a, d -> a * 10 + d }

/**
 * Language switch: the editor page has to reopen in the other language, which clears its undo history - say so
 * first, in the language being switched TO.
 */
@Composable
internal fun LanguageConfirmDialog(target: String, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    val ar = target == "ar"
    // ... and laid out in that language's direction: an Arabic dialog right to left from the English UI, an English
    // one left to right from the Arabic UI (its text on the left, its confirm button at the right end)
    CompositionLocalProvider(LocalLayoutDirection provides if (ar) LayoutDirection.Rtl else LayoutDirection.Ltr) {
        LanguageConfirmContent(ar, onConfirm, onDismiss)
    }
}

@Composable
private fun LanguageConfirmContent(ar: Boolean, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(if (ar) R.string.xrc_switch_ar_title else R.string.xrc_switch_en_title)) },
        text = { Text(stringResource(if (ar) R.string.xrc_switch_ar_message else R.string.xrc_switch_en_message)) },
        confirmButton = {
            TextButton(colors = chromeTextButtonColors(), onClick = onConfirm, modifier = Modifier.testTag("xr-lang-confirm")) {
                Text(stringResource(if (ar) R.string.xrc_switch_ar_ok else R.string.xrc_switch_en_ok))
            }
        },
        dismissButton = {
            TextButton(colors = chromeTextButtonColors(), onClick = onDismiss, modifier = Modifier.testTag("xr-lang-cancel")) {
                Text(stringResource(if (ar) R.string.xrc_switch_ar_cancel else R.string.xrc_switch_en_cancel))
            }
        },
    )
}

/**
 * The editor's File > Save a copy: the formats it can really write, as a native list. The pick goes back to the
 * editor (__xrSaveAs), which converts a copy (the original file stays as it is); a dismissal cancels ('').
 */
@Composable
internal fun SaveAsDialog(formats: List<String>, onPick: (String) -> Unit, onCancel: () -> Unit) {
    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text(stringResource(R.string.xrc_saveas_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()).testTag("xr-saveas")) {
                Text(stringResource(R.string.xrc_saveas_message), style = MaterialTheme.typography.bodyMedium)
                Spacer(Modifier.size(8.dp))
                for (ext in formats) {
                    TextButton(
                        colors = chromeTextButtonColors(),
                        onClick = { onPick(ext) },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("xr-saveas-$ext"),
                    ) { Text(formatLabel(ext), modifier = Modifier.fillMaxWidth()) }
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(colors = chromeTextButtonColors(), onClick = onCancel, modifier = Modifier.testTag("xr-saveas-cancel")) { Text(stringResource(R.string.xrc_cancel)) }
        },
    )
}

/**
 * Leaving the editor could not save (EditorChromeSession.close): the editor and the edits stay.
 *  - The save FAILED ([SaveProblem.failed] set): "Couldn't save" - Try again / Share a copy / Leave without saving.
 *  - The save is only SLOW (no answer after CLOSE_WAIT_MS): "Still saving" - Keep waiting (the dialog closes; the
 *    editor still leaves when the save ends well) / Share a copy / Leave now (the save goes on; nothing is dropped
 *    by this choice, so the button does not say "without saving").
 * Share a copy (Word, spreadsheets, slides): Export in the document's own format.
 */
@Composable
internal fun SaveProblemDialog(
    problem: SaveProblem,
    canShareCopy: Boolean,
    onRetry: () -> Unit,
    onKeepWaiting: () -> Unit,
    onShareCopy: () -> Unit,
    onLeave: () -> Unit,
    onDismiss: () -> Unit,
) {
    val failed = problem.failed != null
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag(if (failed) "xr-save-problem" else "xr-save-slow"),
        title = { Text(stringResource(if (failed) R.string.xrc_save_failed_title else R.string.xrc_save_slow_title)) },
        text = { Text(stringResource(if (failed) R.string.xrc_save_failed_body else R.string.xrc_save_slow_body)) },
        confirmButton = {
            Column(horizontalAlignment = Alignment.End) {
                if (failed) {
                    TextButton(colors = chromeTextButtonColors(), onClick = onRetry, modifier = Modifier.testTag("xr-save-retry")) {
                        Text(stringResource(R.string.xrc_save_retry))
                    }
                } else {
                    TextButton(colors = chromeTextButtonColors(), onClick = onKeepWaiting, modifier = Modifier.testTag("xr-save-wait")) {
                        Text(stringResource(R.string.xrc_save_keep_waiting))
                    }
                }
                if (canShareCopy) {
                    TextButton(colors = chromeTextButtonColors(), onClick = onShareCopy, modifier = Modifier.testTag("xr-save-share-copy")) {
                        Text(stringResource(R.string.xrc_save_share_copy))
                    }
                }
                if (failed) {
                    TextButton(colors = chromeTextButtonColors(), onClick = onLeave, modifier = Modifier.testTag("xr-save-leave")) {
                        Text(stringResource(R.string.xrc_save_leave), color = MaterialTheme.colorScheme.error)
                    }
                } else {
                    TextButton(colors = chromeTextButtonColors(), onClick = onLeave, modifier = Modifier.testTag("xr-save-leave-now")) {
                        Text(stringResource(R.string.xrc_save_leave_now))
                    }
                }
            }
        },
    )
}

/**
 * The save on the way out went to a copy in "Xrero Office" (EditorChromeSession.copyNotice): the file the user opened
 * is unchanged. Said BEFORE the editor leaves (a snackbar would go with the screen): Show in Files / OK, then it leaves.
 */
@Composable
internal fun CopyNoticeDialog(notice: CopyNoticeText, onShowInFiles: () -> Unit, onOk: () -> Unit) {
    AlertDialog(
        onDismissRequest = onOk,
        modifier = Modifier.testTag("xr-copy-notice"),
        title = { Text(notice.title) },
        text = {
            Column {
                Text(notice.detail)
                // the copy's file name, left to right in both languages (plan 9.6: file names are LTR-isolated)
                Text(
                    ltrIsolate(notice.copyName),
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(top = 8.dp).testTag("xr-copy-notice-name"),
                )
            }
        },
        confirmButton = {
            TextButton(colors = chromeTextButtonColors(), onClick = onOk, modifier = Modifier.testTag("xr-copy-notice-ok")) { Text(stringResource(R.string.xrc_ok)) }
        },
        dismissButton = {
            TextButton(colors = chromeTextButtonColors(), onClick = onShowInFiles, modifier = Modifier.testTag("xr-copy-notice-files")) {
                Text(stringResource(R.string.xrc_show_in_files))
            }
        },
    )
}

/** An alert with an OK button (rename failed ...). */
@Composable
internal fun ChromeAlert(text: String, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        text = { Text(text) },
        confirmButton = {
            TextButton(colors = chromeTextButtonColors(), onClick = onDismiss, modifier = Modifier.testTag("xr-file-alert-ok")) { Text(stringResource(R.string.xrc_ok)) }
        },
    )
}

/**
 * Document info as a native sheet: name, type, size, location and modified date from the file; pages, words and
 * characters (Word), slides or sheets from the editor. Digits stay Western in both languages.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DocumentInfoSheet(model: DocumentMenuModel, kind: DocKind, info: DocFileInfo?, fileName: String, ar: Boolean) {
    val context = LocalContext.current
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = false)
    ModalBottomSheet(
        onDismissRequest = { model.infoShown = false },
        sheetState = sheet,
        dragHandle = { ChromeDragHandle() },
        modifier = Modifier.testTag("xr-docinfo"),
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp)
                .navigationBarsPadding()
                .padding(bottom = 16.dp),
        ) {
            Text(stringResource(R.string.xrc_doc_info), style = MaterialTheme.typography.titleLarge)
            Spacer(Modifier.size(12.dp))
            val locale = if (ar) Locale.forLanguageTag("ar-AE-u-nu-latn") else Locale.UK
            InfoRow(R.string.xrc_info_name, firstStrongIsolate(info?.name ?: fileName), "xr-docinfo-name")
            InfoRow(
                R.string.xrc_info_type,
                stringResource(
                    when (kind) {
                        DocKind.WORD -> R.string.xrc_kind_word
                        DocKind.CELL -> R.string.xrc_kind_cell
                        DocKind.SLIDE -> R.string.xrc_kind_slide
                        DocKind.PDF -> R.string.xrc_kind_pdf
                    },
                ),
                "xr-docinfo-type",
            )
            if (info != null) {
                InfoRow(R.string.xrc_info_size, westernDigits(Formatter.formatShortFileSize(context, info.sizeBytes)), "xr-docinfo-size")
            }
            InfoRow(R.string.xrc_info_location, info?.location ?: stringResource(R.string.xrc_info_not_saved), "xr-docinfo-location")
            info?.modifiedMillis?.let { ms ->
                val f = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT, locale)
                InfoRow(R.string.xrc_info_modified, westernDigits(f.format(Date(ms))), "xr-docinfo-modified")
            }
            HorizontalDivider(Modifier.padding(vertical = 8.dp))
            if (model.counting) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.heightIn(min = 48.dp).testTag("xr-docinfo-counting")) {
                    CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(12.dp))
                    Text(stringResource(R.string.xrc_info_counting), color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            val rows = listOf(
                "pages" to R.string.xrc_info_pages, "words" to R.string.xrc_info_words, "chars" to R.string.xrc_info_chars,
                "charsSpaces" to R.string.xrc_info_chars_spaces, "paragraphs" to R.string.xrc_info_paragraphs,
                "slides" to R.string.xrc_info_slides, "sheets" to R.string.xrc_info_sheets,
            ).filter { model.counts[it.first] != null }
            if (!model.counting && rows.isEmpty()) {
                Text(
                    stringResource(R.string.xrc_info_no_counts),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.heightIn(min = 48.dp).padding(vertical = 12.dp),
                )
            }
            for ((key, label) in rows) InfoRow(label, groupedWestern(model.counts[key] ?: 0), "xr-docinfo-$key")
        }
    }
}

@Composable
private fun InfoRow(label: Int, value: String, tag: String) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(vertical = 6.dp).testTag(tag),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(stringResource(label), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(end = 16.dp))
        Text(value, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** 12,345 with Western digits in both languages. */
internal fun groupedWestern(n: Int): String = String.format(Locale.US, "%,d", n)

/** Arabic-Indic and extended Arabic-Indic digits to Western ones (plan: Western digits everywhere). */
internal fun westernDigits(s: String): String = buildString(s.length) {
    for (c in s) {
        append(
            when (c) {
                in '\u0660'..'\u0669' -> '0' + (c - '\u0660')
                in '\u06F0'..'\u06F9' -> '0' + (c - '\u06F0')
                '\u066B' -> '.'
                '\u066C' -> ','
                else -> c
            },
        )
    }
}
