package com.xrero.office.account

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.contentType
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import com.xrero.office.design.XrLogo
import com.xrero.office.design.XrShape
import com.xrero.office.design.XrSpace
import com.xrero.office.ui.R
import kotlinx.coroutines.launch

/** Test tags of the wall (the iOS accessibility identifiers, and the QA matrix's tags). */
object WallTags {
    const val WALL = "xr-acct-wall"
    const val WELCOME = "xr-acct-welcome"
    const val INTRO = "xr-acct-intro"
    const val NOTICE = "xr-acct-notice"
    const val LANG = "xr-acct-lang"
    const val MODE = "xr-acct-mode"
    const val TAB_IN = "xr-acct-tab-in"
    const val TAB_NEW = "xr-acct-tab-new"
    const val NAME = "xr-acct-name"
    const val EMAIL = "xr-acct-email"
    const val PASSWORD = "xr-acct-password"
    const val PASSWORD_TOGGLE = "xr-acct-password-toggle"
    const val SUBMIT = "xr-acct-submit"
    const val ERROR = "xr-acct-error"
    const val PRIVACY = "xr-acct-privacy"
    const val ABOUT = "xr-acct-about"
}

private val EMAIL_SHAPE = Regex("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$")

/**
 * The account wall (plan 8 + 9.5 A; iOS AccountView mode .wall): what the app shows while no account is stored -
 * Home's whole screen, and a cover over an open editor. Sign in / Create account, the privacy policy, About &
 * Licences and the interface language, and NO way past it: no skip, no close, no "continue without an account".
 * System back leaves the app (the activity's default; the wall adds no back handler).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AccountWall(
    account: XreroAccount,
    state: AccountState,
    onSwitchLanguage: () -> Unit,
    onPrivacy: () -> Unit,
    onAbout: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var creating by rememberSaveable { mutableStateOf(false) }
    var name by rememberSaveable { mutableStateOf("") }
    var email by rememberSaveable { mutableStateOf("") }
    // the password is never put into saved state (it would reach the disk on process death)
    var password by remember { mutableStateOf("") }
    var showPassword by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<AccountProblem?>(null) }
    var nameError by remember { mutableStateOf<Int?>(null) }
    var emailError by remember { mutableStateOf<Int?>(null) }
    var passwordError by remember { mutableStateOf<Int?>(null) }
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    val emailFocus = remember { FocusRequester() }
    val passwordFocus = remember { FocusRequester() }

    fun clearErrors() {
        problem = null; nameError = null; emailError = null; passwordError = null
    }

    fun submit() {
        if (busy) return
        nameError = if (creating && name.isBlank()) R.string.xr_acct_need_name else null
        emailError = when {
            email.isBlank() -> R.string.xr_acct_need_email
            !EMAIL_SHAPE.matches(email.trim()) -> R.string.xr_acct_err_email
            else -> null
        }
        passwordError = when {
            password.isEmpty() -> R.string.xr_acct_need_password
            creating && password.length < 8 -> R.string.xr_acct_short_password
            else -> null
        }
        if (nameError != null || emailError != null || passwordError != null) return
        focus.clearFocus()
        busy = true
        problem = null
        scope.launch {
            try {
                if (creating) account.signUp(name, email, password) else account.signIn(email, password)
                password = ""
            } catch (e: AccountException) {
                problem = e.problem
            } finally {
                busy = false
            }
        }
    }

    Box(
        modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.surface)
            .testTag(WallTags.WALL),
        contentAlignment = Alignment.TopCenter,
    ) {
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .padding(horizontal = XrSpace.l, vertical = XrSpace.s),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            // a readable column on a wide tablet, not fields across 1000 dp (iOS: 640 pt; the form 400 dp)
            Column(Modifier.widthIn(max = 640.dp).fillMaxWidth()) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    LanguageButton(onSwitchLanguage)
                }
            }
            Column(
                Modifier.widthIn(max = 400.dp).fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                XrLogo(64.dp)
                Spacer(Modifier.height(XrSpace.l))
                Text(
                    stringResource(R.string.xr_acct_welcome),
                    style = MaterialTheme.typography.headlineSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.testTag(WallTags.WELCOME).semantics { heading() },
                )
                Spacer(Modifier.height(XrSpace.s))
                Text(
                    stringResource(R.string.xr_acct_intro),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.testTag(WallTags.INTRO),
                )
                state.notice?.let { n ->
                    Spacer(Modifier.height(XrSpace.l))
                    Banner(
                        text = stringResource(n.textRes),
                        icon = if (n == AccountNotice.DELETED) Icons.Rounded.CheckCircle else Icons.Rounded.Info,
                        error = false,
                        tag = WallTags.NOTICE,
                    )
                }
                Spacer(Modifier.height(XrSpace.xl))

                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().testTag(WallTags.MODE)) {
                    SegmentedButton(
                        selected = !creating,
                        onClick = { if (creating) { creating = false; clearErrors() } },
                        shape = SegmentedButtonDefaults.itemShape(index = 0, count = 2),
                        modifier = Modifier.heightIn(min = XrSpace.touch).testTag(WallTags.TAB_IN),
                    ) { Text(stringResource(R.string.xr_acct_tab_in), textAlign = TextAlign.Center) }
                    SegmentedButton(
                        selected = creating,
                        onClick = { if (!creating) { creating = true; clearErrors() } },
                        shape = SegmentedButtonDefaults.itemShape(index = 1, count = 2),
                        modifier = Modifier.heightIn(min = XrSpace.touch).testTag(WallTags.TAB_NEW),
                    ) { Text(stringResource(R.string.xr_acct_tab_new), textAlign = TextAlign.Center) }
                }
                Spacer(Modifier.height(XrSpace.l))

                val nameErr = nameError
                val emailErr = emailError
                val passwordErr = passwordError
                if (creating) {
                    OutlinedTextField(
                        value = name,
                        onValueChange = { name = it; nameError = null },
                        label = { Text(stringResource(R.string.xr_acct_name)) },
                        singleLine = true,
                        isError = nameErr != null,
                        supportingText = if (nameErr != null) { { Text(stringResource(nameErr)) } } else null,
                        keyboardOptions = KeyboardOptions(
                            capitalization = KeyboardCapitalization.Words,
                            keyboardType = KeyboardType.Text,
                            imeAction = ImeAction.Next,
                        ),
                        keyboardActions = KeyboardActions(onNext = { emailFocus.requestFocus() }),
                        shape = XrShape.Control,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag(WallTags.NAME)
                            .semantics { contentType = ContentType.PersonFullName },
                    )
                    Spacer(Modifier.height(XrSpace.s))
                }
                OutlinedTextField(
                    value = email,
                    onValueChange = { email = it; emailError = null },
                    label = { Text(stringResource(R.string.xr_acct_email)) },
                    singleLine = true,
                    isError = emailErr != null,
                    supportingText = if (emailErr != null) { { Text(stringResource(emailErr)) } } else null,
                    // an address reads left to right in both languages
                    textStyle = MaterialTheme.typography.bodyLarge.copy(textDirection = TextDirection.Ltr),
                    keyboardOptions = KeyboardOptions(
                        capitalization = KeyboardCapitalization.None,
                        autoCorrectEnabled = false,
                        keyboardType = KeyboardType.Email,
                        imeAction = ImeAction.Next,
                    ),
                    keyboardActions = KeyboardActions(onNext = { passwordFocus.requestFocus() }),
                    shape = XrShape.Control,
                    modifier = Modifier
                        .fillMaxWidth()
                        .focusRequester(emailFocus)
                        .testTag(WallTags.EMAIL)
                        .semantics { contentType = ContentType.EmailAddress },
                )
                Spacer(Modifier.height(XrSpace.s))
                OutlinedTextField(
                    value = password,
                    onValueChange = { password = it; passwordError = null },
                    label = { Text(stringResource(R.string.xr_acct_password)) },
                    singleLine = true,
                    isError = passwordErr != null,
                    supportingText = if (passwordErr != null) {
                        { Text(stringResource(passwordErr)) }
                    } else if (creating) {
                        { Text(stringResource(R.string.xr_acct_password_rule)) }
                    } else {
                        null
                    },
                    visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        IconButton(
                            onClick = { showPassword = !showPassword },
                            modifier = Modifier.testTag(WallTags.PASSWORD_TOGGLE),
                        ) {
                            Icon(
                                if (showPassword) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                                contentDescription = stringResource(
                                    if (showPassword) R.string.xr_acct_password_hide else R.string.xr_acct_password_show
                                ),
                            )
                        }
                    },
                    keyboardOptions = KeyboardOptions(
                        autoCorrectEnabled = false,
                        keyboardType = KeyboardType.Password,
                        imeAction = ImeAction.Go,
                    ),
                    keyboardActions = KeyboardActions(onGo = { submit() }),
                    shape = XrShape.Control,
                    modifier = Modifier
                        .fillMaxWidth()
                        .focusRequester(passwordFocus)
                        .testTag(WallTags.PASSWORD)
                        .semantics { contentType = if (creating) ContentType.NewPassword else ContentType.Password },
                )
                problem?.let { p ->
                    Spacer(Modifier.height(XrSpace.s))
                    Banner(text = stringResource(p.textRes), icon = Icons.Rounded.ErrorOutline, error = true, tag = WallTags.ERROR)
                }
                Spacer(Modifier.height(XrSpace.l))

                val submitLabel = stringResource(if (creating) R.string.xr_acct_continue_create else R.string.xr_acct_continue_signin)
                Button(
                    onClick = { submit() },
                    shape = XrShape.Control,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 52.dp)
                        .testTag(WallTags.SUBMIT)
                        .semantics { contentDescription = submitLabel },
                ) {
                    if (busy) {
                        CircularProgressIndicator(
                            color = MaterialTheme.colorScheme.onPrimary,
                            strokeWidth = 2.5.dp,
                            modifier = Modifier.size(22.dp),
                        )
                    } else {
                        Text(stringResource(R.string.xr_acct_continue), style = MaterialTheme.typography.titleMedium)
                    }
                }
                Spacer(Modifier.height(XrSpace.l))
                TextButton(onClick = onPrivacy, modifier = Modifier.heightIn(min = XrSpace.touch).testTag(WallTags.PRIVACY)) {
                    Text(stringResource(R.string.xr_link_privacy))
                }
                TextButton(onClick = onAbout, modifier = Modifier.heightIn(min = XrSpace.touch).testTag(WallTags.ABOUT)) {
                    Text(stringResource(R.string.xr_link_about))
                }
                Spacer(Modifier.height(XrSpace.l))
            }
        }
    }
}

/**
 * The interface language, switched right on the wall (the same setting as Home ⋮ › Language). The button shows the
 * other language's name in that language; TalkBack says what it does in the current one.
 */
@Composable
private fun LanguageButton(onClick: () -> Unit) {
    val action = stringResource(R.string.xr_acct_lang_action)
    TextButton(
        onClick = onClick,
        modifier = Modifier
            .heightIn(min = XrSpace.touch)
            .testTag(WallTags.LANG)
            .semantics { contentDescription = action },
    ) {
        Icon(Icons.Rounded.Language, contentDescription = null, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(XrSpace.s))
        Text(stringResource(R.string.xr_acct_lang_other), style = MaterialTheme.typography.labelLarge)
    }
}

/** A tonal banner: a notice (secondary container) or a server answer (error container); read out when it appears. */
@Composable
internal fun Banner(text: String, icon: ImageVector, error: Boolean, tag: String, modifier: Modifier = Modifier) {
    val bg = if (error) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.secondaryContainer
    val fg = if (error) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSecondaryContainer
    Surface(
        color = bg,
        contentColor = fg,
        shape = XrShape.Control,
        modifier = modifier
            .fillMaxWidth()
            .testTag(tag)
            .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
    ) {
        Row(Modifier.padding(horizontal = XrSpace.m, vertical = XrSpace.m), verticalAlignment = Alignment.Top) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(XrSpace.s))
            Text(text, style = MaterialTheme.typography.bodyMedium)
        }
    }
}
