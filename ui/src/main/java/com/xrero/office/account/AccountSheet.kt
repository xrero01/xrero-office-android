package com.xrero.office.account

import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Logout
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.PrivacyTip
import androidx.compose.material3.AlertDialogDefaults
import androidx.compose.material3.BasicAlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentType
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.xrero.office.design.XrShape
import com.xrero.office.design.XrSpace
import com.xrero.office.ui.R

/** Test tags of the account sheet and the delete dialog (iOS identifiers / the QA matrix). */
object SheetTags {
    const val SHEET = "xr-acct-sheet"
    const val NAME_SHOWN = "xr-acct-name-shown"
    const val EMAIL_SHOWN = "xr-acct-email-shown"
    const val SIGNOUT = "xr-acct-signout"
    const val DELETE = "xr-acct-delete"
    const val DELETE_ERROR = "xr-acct-delete-error"
    const val DELETE_DIALOG = "xr-acct-delete-dialog"
    const val DELETE_PASSWORD = "xr-acct-delete-password"
    const val DELETE_CONFIRM = "xr-acct-delete-confirm"
    const val DELETE_CANCEL = "xr-acct-delete-cancel"
    const val PRIVACY = "xr-acct-privacy"
    const val ABOUT = "xr-acct-about"
}

/**
 * The account sheet (plan 8.4 / 9.5 F; iOS AccountView mode .sheet): the account, the "documents stay on this device"
 * line, Sign out, Delete account (in-app deletion, Play's account-deletion rule), Privacy Policy and About & Licences.
 * Once the account is gone (Sign out, Delete) the caller drops the sheet and the wall takes over. Delete account
 * ([onDelete]) closes the sheet and the caller shows [DeleteAccountDialog] on its own (one window at a time).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AccountSheet(
    account: XreroAccount,
    info: AccountInfo,
    onDismiss: () -> Unit,
    onPrivacy: () -> Unit,
    onAbout: () -> Unit,
    onDelete: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        modifier = Modifier.testTag(SheetTags.SHEET),
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = XrSpace.xl)
                .navigationBarsPadding(),
        ) {
            Text(
                stringResource(R.string.xr_acct_title),
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.semantics { heading() },
            )
            Spacer(Modifier.height(XrSpace.l))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Avatar(info, 48.dp)
                Spacer(Modifier.width(XrSpace.l))
                Column(Modifier.weight(1f)) {
                    Text(
                        info.name.ifEmpty { stringResource(R.string.xr_acct_title) },
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.testTag(SheetTags.NAME_SHOWN),
                    )
                    Text(
                        info.email,
                        style = MaterialTheme.typography.bodyMedium.copy(textDirection = TextDirection.Ltr),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.testTag(SheetTags.EMAIL_SHOWN),
                    )
                }
            }
            Spacer(Modifier.height(XrSpace.m))
            Text(
                stringResource(R.string.xr_acct_footer),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(XrSpace.m))
            HorizontalDivider()
            SheetRow(Icons.AutoMirrored.Rounded.Logout, stringResource(R.string.xr_acct_signout), SheetTags.SIGNOUT) {
                account.signOut()
            }
            SheetRow(Icons.Rounded.PrivacyTip, stringResource(R.string.xr_link_privacy), SheetTags.PRIVACY, onClick = onPrivacy)
            SheetRow(Icons.Rounded.Info, stringResource(R.string.xr_link_about), SheetTags.ABOUT, onClick = onAbout)
            HorizontalDivider()
            // Delete is a text button in the error colour (plan 9.5 F)
            SheetRow(
                Icons.Rounded.DeleteOutline,
                stringResource(R.string.xr_acct_delete),
                SheetTags.DELETE,
                color = MaterialTheme.colorScheme.error,
                onClick = onDelete,
            )
            Spacer(Modifier.height(XrSpace.xl))
        }
    }
}

/** The 32 dp (Home bar) / 48 dp (sheet) teal circle with the account's initials. Decorative. */
@Composable
fun Avatar(info: AccountInfo, size: androidx.compose.ui.unit.Dp, modifier: Modifier = Modifier) {
    Box(
        modifier
            .size(size)
            .background(MaterialTheme.colorScheme.primary, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            info.initials,
            color = MaterialTheme.colorScheme.onPrimary,
            style = if (size >= 40.dp) MaterialTheme.typography.titleMedium else MaterialTheme.typography.labelLarge,
            maxLines = 1,
        )
    }
}

@Composable
private fun SheetRow(
    icon: ImageVector,
    text: String,
    tag: String,
    color: Color = MaterialTheme.colorScheme.onSurface,
    onClick: () -> Unit,
) {
    TextButton(
        onClick = onClick,
        shape = XrShape.Control,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = XrSpace.actionRow)
            .testTag(tag),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Start) {
            Icon(icon, contentDescription = null, tint = color, modifier = Modifier.size(24.dp))
            Spacer(Modifier.width(XrSpace.l))
            Text(text, color = color, style = MaterialTheme.typography.bodyLarge)
        }
    }
}

/**
 * Delete account (plan 8.5): the password, then "Delete permanently" -> /office/api/delete. Success: signed out,
 * the wall says the account was deleted. 401: signed out, the wall says nothing was deleted. 403: "That password
 * isn't right." here, still signed in. "Delete permanently" stays off until a password is typed.
 * A Material 3 alert dialog ([BasicAlertDialog] + the alert surface) around [DeleteAccountForm].
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DeleteAccountDialog(account: XreroAccount, onDismiss: () -> Unit) {
    var busy by remember { mutableStateOf(false) }
    BasicAlertDialog(
        onDismissRequest = { if (!busy) { account.clearDeleteProblem(); onDismiss() } },
        modifier = Modifier.testTag(SheetTags.DELETE_DIALOG),
    ) {
        Surface(
            shape = AlertDialogDefaults.shape,
            color = AlertDialogDefaults.containerColor,
            tonalElevation = AlertDialogDefaults.TonalElevation,
        ) {
            DeleteAccountForm(account = account, onCancel = onDismiss, onBusy = { busy = it })
        }
    }
}

/**
 * The delete dialog's content (also tested on its own): icon, title, message, the password, the answer, Cancel and
 * "Delete permanently". [onBusy] tells the dialog when a request is under way (no dismissing then).
 */
@Composable
fun DeleteAccountForm(
    account: XreroAccount,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
    onBusy: (Boolean) -> Unit = {},
) {
    var password by remember { mutableStateOf("") }
    // the request and its answer live in the account, not here: a re-created activity (rotation, fold, dark mode)
    // re-creates this form and must neither cancel the delete nor lose its answer
    val attempt by account.deleteAttempt.collectAsState()
    val busy = attempt.busy
    val problem = attempt.problem
    val focus = LocalFocusManager.current

    LaunchedEffect(busy) {
        onBusy(busy)
        if (!busy) password = ""          // each answer empties the field, as before
    }

    // the field gives up focus (and the keyboard) before the request, as on the wall
    fun confirm() {
        if (busy || password.isEmpty()) return
        focus.clearFocus()
        account.requestDelete(password)
    }

    Column(modifier.widthIn(min = 280.dp, max = 560.dp).padding(24.dp)) {
        Icon(
            Icons.Rounded.DeleteOutline,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.secondary,
            modifier = Modifier.align(Alignment.CenterHorizontally),
        )
        Spacer(Modifier.height(16.dp))
        Text(
            stringResource(R.string.xr_acct_delete_title),
            style = MaterialTheme.typography.headlineSmall,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth().semantics { heading() },
        )
        Spacer(Modifier.height(16.dp))
        Text(
            stringResource(R.string.xr_acct_delete_message),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(XrSpace.l))
        OutlinedTextField(
            value = password,
            onValueChange = { password = it; account.clearDeleteProblem() },
            label = { Text(stringResource(R.string.xr_acct_password)) },
            singleLine = true,
            enabled = !busy,
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(
                autoCorrectEnabled = false,
                keyboardType = KeyboardType.Password,
                imeAction = ImeAction.Done,
            ),
            keyboardActions = KeyboardActions(onDone = { confirm() }),
            shape = XrShape.Control,
            modifier = Modifier
                .fillMaxWidth()
                .testTag(SheetTags.DELETE_PASSWORD)
                .semantics { contentType = ContentType.Password },
        )
        problem?.let { p ->
            Spacer(Modifier.height(XrSpace.s))
            Surface(color = MaterialTheme.colorScheme.errorContainer, shape = XrShape.Control) {
                Text(
                    stringResource(p.textRes),
                    color = MaterialTheme.colorScheme.onErrorContainer,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(XrSpace.m).testTag(SheetTags.DELETE_ERROR),
                )
            }
        }
        Spacer(Modifier.height(24.dp))
        Row(
            horizontalArrangement = Arrangement.spacedBy(XrSpace.s, Alignment.End),
            modifier = Modifier.fillMaxWidth(),
        ) {
            TextButton(
                onClick = { account.clearDeleteProblem(); onCancel() },
                enabled = !busy,
                modifier = Modifier.heightIn(min = XrSpace.touch).testTag(SheetTags.DELETE_CANCEL),
            ) { Text(stringResource(R.string.xr_cancel)) }
            val canDelete = password.isNotEmpty() && !busy
            TextButton(
                onClick = { confirm() },
                enabled = canDelete,
                modifier = Modifier.heightIn(min = XrSpace.touch).testTag(SheetTags.DELETE_CONFIRM),
            ) {
                if (busy) {
                    CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(XrSpace.s))
                }
                Text(
                    stringResource(R.string.xr_acct_delete_confirm),
                    color = if (canDelete) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f),
                )
            }
        }
    }
}
