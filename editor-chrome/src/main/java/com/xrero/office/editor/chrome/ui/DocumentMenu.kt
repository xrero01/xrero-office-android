package com.xrero.office.editor.chrome.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import com.xrero.office.editor.chrome.EditorChromeSession
import com.xrero.office.editor.chrome.R
import com.xrero.office.editor.chrome.bridge.EditorState

/**
 * The ⋮ document menu (iOS EditorTopBar `MoreMenu` + `DocumentMenuItems`, plan §9.5 E):
 *  1. [Reading view - phone, editing] · Find · [Redo - phone, editing] · Save
 *  2. Share… · Export ▸ (only what x2t writes: docx / odt / rtf · xlsx · pptx / odp) · Document info
 *  3. Language ▸ · Account · About & Licences · All tools (the editor's File backstage)
 * NOT offered, as on iOS (G-promise): Print, PDF export, TXT, CSV, ODS.
 *
 * Submenus open in place (a "‹ Export" row leads back), the Android pattern for nested menus.
 */
@Composable
internal fun DocumentMenuButton(
    session: EditorChromeSession,
    state: EditorState,
    wide: Boolean,
    onShare: () -> Unit,
    onAccount: () -> Unit,
    onAbout: () -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    var page by remember { mutableStateOf(MenuPage.MAIN) }
    val dismiss = { open = false; page = MenuPage.MAIN }
    val c = session.controller
    val reading = session.reading
    Box {
        IconButton(onClick = { page = MenuPage.MAIN; open = true }, modifier = Modifier.testTag("xr-bar-more")) {
            Icon(ChromeIcons.More, contentDescription = stringResource(R.string.xrc_more))
        }
        DropdownMenu(expanded = open, onDismissRequest = dismiss, modifier = Modifier.testTag("xr-menu")) {
            when (page) {
                MenuPage.MAIN -> {
                    if (reading.available && !reading.reading && !wide) {
                        Item(R.string.xrc_reading_view, "xr-menu-reading", { Icon(ChromeIcons.Reading, null) }) {
                            dismiss(); session.toggleReading()
                        }
                    }
                    Item(R.string.xrc_find, "xr-menu-find", { Icon(ChromeIcons.Find, null) }) { dismiss(); c.find() }
                    if (!wide && !reading.reading) {
                        Item(R.string.xrc_redo, "xr-bar-redo", { Icon(ChromeIcons.Redo, null) }, enabled = state.canRedo) {
                            dismiss(); c.undo(true)
                        }
                    }
                    Item(R.string.xrc_save, "xr-bar-save", { Icon(ChromeIcons.Save, null) }) { dismiss(); c.userSave() }
                    HorizontalDivider()
                    Item(R.string.xrc_share, "xr-nav-share", { Icon(ChromeIcons.Share, null) }) { dismiss(); onShare() }
                    if (session.kind.exportFormats.isNotEmpty()) {
                        Item(
                            R.string.xrc_export, "xr-menu-export", { Icon(ChromeIcons.Export, null) },
                            trailing = { Icon(ChromeIcons.Forward, null) },
                        ) { page = MenuPage.EXPORT }
                    }
                    Item(R.string.xrc_doc_info, "xr-menu-info", { Icon(ChromeIcons.Info, null) }) {
                        dismiss(); session.showInfo()
                    }
                    HorizontalDivider()
                    Item(
                        R.string.xrc_language, "xr-nav-lang", { Icon(ChromeIcons.Language, null) },
                        trailing = { Icon(ChromeIcons.Forward, null) },
                    ) { page = MenuPage.LANGUAGE }
                    Item(R.string.xrc_account, "xr-nav-account", { Icon(ChromeIcons.Account, null) }) { dismiss(); onAccount() }
                    Item(R.string.xrc_about, "xr-menu-about", { Icon(ChromeIcons.About, null) }) { dismiss(); onAbout() }
                    Item(R.string.xrc_all_tools, "xr-menu-alltools", { Icon(ChromeIcons.AllTools, null) }) {
                        dismiss(); c.allTools()
                    }
                }
                MenuPage.EXPORT -> {
                    SubHeader(R.string.xrc_export) { page = MenuPage.MAIN }
                    for (ext in session.kind.exportFormats) {
                        DropdownMenuItem(
                            text = { Text(formatLabel(ext)) },
                            onClick = { dismiss(); session.menu.export(ext, c) },
                            modifier = Modifier.testTag("xr-export-$ext"),
                        )
                    }
                }
                MenuPage.LANGUAGE -> {
                    SubHeader(R.string.xrc_language) { page = MenuPage.MAIN }
                    for ((code, label) in listOf("en" to R.string.xrc_lang_en, "ar" to R.string.xrc_lang_ar)) {
                        DropdownMenuItem(
                            text = { Text(stringResource(label)) },
                            trailingIcon = { if (session.lang == code) Icon(ChromeIcons.Check, null) },
                            onClick = {
                                dismiss()
                                if (code != session.lang) session.pendingLanguage = code
                            },
                            // TalkBack: "English, selected" for the current language (the check mark is drawn only)
                            modifier = Modifier.semantics { selected = session.lang == code }.testTag("xr-nav-lang-$code"),
                        )
                    }
                }
            }
        }
    }
}

private enum class MenuPage { MAIN, EXPORT, LANGUAGE }

@Composable
private fun Item(
    label: Int,
    tag: String,
    leading: @Composable () -> Unit,
    enabled: Boolean = true,
    trailing: (@Composable () -> Unit)? = null,
    onClick: () -> Unit,
) {
    DropdownMenuItem(
        text = { Text(stringResource(label)) },
        leadingIcon = leading,
        trailingIcon = trailing,
        enabled = enabled,
        onClick = onClick,
        modifier = Modifier.testTag(tag),
    )
}

@Composable
private fun SubHeader(label: Int, back: () -> Unit) {
    DropdownMenuItem(
        text = { Text(stringResource(label), fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurfaceVariant) },
        leadingIcon = { Icon(ChromeIcons.Backward, contentDescription = stringResource(R.string.xrc_back_to_menu)) },
        onClick = back,
        modifier = Modifier.testTag("xr-menu-back"),
    )
    HorizontalDivider()
}

/** "Document (.docx)": plain words, the extension always shown (iOS SaveAsCopy.label). No product names. */
@Composable
internal fun formatLabel(ext: String): String {
    val name = when (ext) {
        "docx" -> R.string.xrc_fmt_docx
        "dotx" -> R.string.xrc_fmt_dotx
        "odt" -> R.string.xrc_fmt_odt
        "ott" -> R.string.xrc_fmt_ott
        "rtf" -> R.string.xrc_fmt_rtf
        "xlsx" -> R.string.xrc_fmt_xlsx
        "xltx" -> R.string.xrc_fmt_xltx
        "pptx" -> R.string.xrc_fmt_pptx
        "potx" -> R.string.xrc_fmt_potx
        "ppsx" -> R.string.xrc_fmt_ppsx
        "odp" -> R.string.xrc_fmt_odp
        "otp" -> R.string.xrc_fmt_otp
        else -> null
    }
    // the extension is a left-to-right isolate (LRI .. PDI), so ".docx" never jumps sides in an Arabic label
    return if (name == null) ext.uppercase() else stringResource(R.string.xrc_fmt_with_ext, stringResource(name), ltrIsolate(".$ext"))
}

/** [s] as a left-to-right isolate (file names, extensions, e-mail addresses inside right-to-left text). */
internal fun ltrIsolate(s: String): String = "\u2066" + s + "\u2069"

/**
 * A file name inside a sentence or a row: isolated in the direction of its own first letter (FSI .. PDI), so a Latin
 * name keeps its ")" at the end in the Arabic UI and an Arabic name stays right to left in the English UI.
 */
internal fun firstStrongIsolate(s: String): String = "\u2068" + s + "\u2069"
