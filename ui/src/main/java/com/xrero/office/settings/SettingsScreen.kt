package com.xrero.office.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.MailOutline
import androidx.compose.material.icons.rounded.PrivacyTip
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.xrero.office.account.AccountInfo
import com.xrero.office.account.Avatar
import com.xrero.office.design.XrShape
import com.xrero.office.design.XrSpace
import com.xrero.office.shell.AppServices
import com.xrero.office.ui.R

/** Test tags of Settings and the language question (docs/qa/controls.json). */
object SettingsTags {
    const val SCREEN = "xr-settings"
    const val BACK = "xr-set-back"
    const val ACCOUNT = "xr-set-account"
    const val LANG_SYSTEM = "xr-set-lang-system"
    const val LANG_EN = "xr-set-lang-en"
    const val LANG_AR = "xr-set-lang-ar"
    const val READING = "xr-set-reading"
    const val ABOUT = "xr-set-about"
    const val PRIVACY = "xr-set-privacy"
    const val FEEDBACK = "xr-set-feedback"
    const val CONFIRM = "xr-lang-confirm"
    const val CANCEL = "xr-lang-cancel"
}

/**
 * Settings (plan 9.5 G): one in-app screen, as Android has no iOS Settings.bundle. The account, the interface
 * language (System default / English / العربية through the per-app language API), "Open files in reading view",
 * About & Licences, the privacy policy and feedback. Appearance follows the system: no theme picker.
 * With a document open ([documentOpen]) a language change asks first, as the editor reloads in the new language.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    services: AppServices,
    info: AccountInfo,
    language: LanguageController,
    onBack: () -> Unit,
    onAccount: () -> Unit,
    onAbout: () -> Unit,
    modifier: Modifier = Modifier,
    documentOpen: Boolean = false,
) {
    val context = LocalContext.current
    val readingView by services.settings.readingView.collectAsState()
    var choice by remember { mutableStateOf(language.current()) }
    var ask by remember { mutableStateOf<LanguageChoice?>(null) }
    val feedbackSubject = stringResource(R.string.xr_feedback_subject)

    fun pick(c: LanguageChoice) {
        if (c == choice) return
        if (documentOpen) {
            ask = c
        } else {
            choice = c
            language.set(c)
        }
    }

    Scaffold(
        modifier = modifier.testTag(SettingsTags.SCREEN),
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.xr_menu_settings)) },
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.testTag(SettingsTags.BACK)) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = stringResource(R.string.xr_back))
                    }
                },
            )
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier.padding(padding).fillMaxSize(),
            contentPadding = PaddingValues(bottom = XrSpace.xl),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            item {
                Column(Modifier.widthIn(max = 720.dp).fillMaxWidth().padding(horizontal = XrSpace.l)) {
                    Header(R.string.xr_acct_account)
                    val accountLabel = stringResource(R.string.xr_acct_avatar, info.name.ifBlank { info.email })
                    Surface(
                        onClick = onAccount,
                        shape = XrShape.Control,
                        color = MaterialTheme.colorScheme.surfaceContainerLowest,
                        modifier = Modifier.fillMaxWidth().testTag(SettingsTags.ACCOUNT)
                            .semantics { contentDescription = accountLabel },
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.heightIn(min = 72.dp).padding(horizontal = XrSpace.l, vertical = XrSpace.s),
                        ) {
                            Avatar(info, 40.dp)
                            Column(Modifier.weight(1f).padding(horizontal = XrSpace.l)) {
                                Text(info.name, style = MaterialTheme.typography.bodyLarge)
                                Text(
                                    "\u2066${info.email}\u2069",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Chevron()
                        }
                    }

                    Header(R.string.xr_menu_language)
                    Column(Modifier.selectableGroup()) {
                        LanguageRow(R.string.xr_set_lang_system, choice == LanguageChoice.SYSTEM, SettingsTags.LANG_SYSTEM) {
                            pick(LanguageChoice.SYSTEM)
                        }
                        LanguageRow(R.string.xr_lang_english, choice == LanguageChoice.ENGLISH, SettingsTags.LANG_EN) {
                            pick(LanguageChoice.ENGLISH)
                        }
                        LanguageRow(R.string.xr_lang_arabic, choice == LanguageChoice.ARABIC, SettingsTags.LANG_AR) {
                            pick(LanguageChoice.ARABIC)
                        }
                    }

                    Header(R.string.xr_set_section_reading)
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = XrSpace.actionRow)
                            .testTag(SettingsTags.READING)
                            .toggleable(value = readingView, role = Role.Switch) { services.settings.setReadingView(it) }
                            .padding(horizontal = XrSpace.l, vertical = XrSpace.s),
                    ) {
                        Column(Modifier.weight(1f).padding(end = XrSpace.l)) {
                            Text(stringResource(R.string.xr_menu_reading), style = MaterialTheme.typography.bodyLarge)
                            Text(
                                stringResource(R.string.xr_set_reading_detail),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(checked = readingView, onCheckedChange = null)
                    }

                    Header(R.string.xr_set_section_about)
                    LinkRow(Icons.Rounded.Info, R.string.xr_link_about, SettingsTags.ABOUT, onAbout)
                    LinkRow(Icons.Rounded.PrivacyTip, R.string.xr_link_privacy, SettingsTags.PRIVACY) {
                        services.outside.openWeb(context, Links.PRIVACY)
                    }
                    LinkRow(Icons.Rounded.MailOutline, R.string.xr_menu_feedback, SettingsTags.FEEDBACK) {
                        services.outside.sendFeedback(context, feedbackSubject)
                    }
                }
            }
        }
    }

    val asking = ask
    if (asking != null) {
        LanguageConfirmDialog(
            onConfirm = {
                ask = null
                choice = asking
                language.set(asking)
            },
            onDismiss = { ask = null },
        )
    }
}

/** "Change the language?" — the open document is saved, then opened again in the new language (plan 9.5 G). */
@Composable
fun LanguageConfirmDialog(onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.xr_lang_confirm_title)) },
        text = { Text(stringResource(R.string.xr_lang_confirm_body)) },
        confirmButton = {
            TextButton(onClick = onConfirm, modifier = Modifier.testTag(SettingsTags.CONFIRM)) {
                Text(stringResource(R.string.xr_lang_confirm_ok))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.testTag(SettingsTags.CANCEL)) {
                Text(stringResource(R.string.xr_cancel))
            }
        },
    )
}

@Composable
private fun Header(text: Int) {
    Text(
        stringResource(text),
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = XrSpace.l, top = XrSpace.xl, bottom = XrSpace.s).semantics { heading() },
    )
}

@Composable
private fun Chevron() {
    Icon(
        Icons.AutoMirrored.Rounded.KeyboardArrowRight,
        contentDescription = null,
        tint = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun LanguageRow(text: Int, selected: Boolean, tag: String, onClick: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(XrSpace.l),
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = XrSpace.actionRow)
            .testTag(tag)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = XrSpace.l),
    ) {
        RadioButton(selected = selected, onClick = null)
        Text(stringResource(text), style = MaterialTheme.typography.bodyLarge)
    }
}

@Composable
private fun LinkRow(icon: ImageVector, text: Int, tag: String, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        shape = XrShape.Control,
        color = MaterialTheme.colorScheme.surface,
        modifier = Modifier.fillMaxWidth().testTag(tag),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.heightIn(min = XrSpace.actionRow).padding(horizontal = XrSpace.l),
        ) {
            Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
            Text(
                stringResource(text),
                style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier.weight(1f).padding(horizontal = XrSpace.l),
            )
            Chevron()
        }
    }
}
