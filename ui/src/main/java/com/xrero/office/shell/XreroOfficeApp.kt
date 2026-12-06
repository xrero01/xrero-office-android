package com.xrero.office.shell

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import com.xrero.office.account.AccountSheet
import com.xrero.office.account.AccountWall
import com.xrero.office.account.DeleteAccountDialog
import com.xrero.office.design.XreroTheme
import com.xrero.office.design.isArabicUi
import com.xrero.office.home.HomeScreen
import com.xrero.office.settings.AboutScreen
import com.xrero.office.settings.LanguageChoice
import com.xrero.office.settings.LanguageController
import com.xrero.office.settings.LicenceTextScreen
import com.xrero.office.settings.Links
import com.xrero.office.settings.Notices
import com.xrero.office.settings.NoticesScreen
import com.xrero.office.settings.SettingsScreen

/** The screens above the base one (Home, or the wall while signed out). */
object Routes {
    const val SETTINGS = "settings"
    const val ABOUT = "about"
    const val NOTICES = "notices"
    const val LICENCE = "licence:"
}

/**
 * A back stack of [Routes], kept as one string so it survives rotation and process death (rememberSaveable).
 * Back pops it; with nothing to pop, the system's own back (predictive: back to the launcher) leaves the app.
 */
private class Stack(val text: String) {
    val routes: List<String> = if (text.isEmpty()) emptyList() else text.split('|')
    val top: String? get() = routes.lastOrNull()
    fun push(route: String): String = (routes + route).joinToString("|")
    fun pop(): String = routes.dropLast(1).joinToString("|")
}

/**
 * The app's native screens in one composable (MainActivity's whole content): the account wall while no account is
 * stored (REQUIRED, plan 8: no way past it), else Home, with Settings, About & Licences and the notices above it,
 * and the account sheet. The account is checked against xrero.com once at start ([com.xrero.office.account.XreroAccount.refreshAtStart]).
 * [homeOpenExtra] is one more row at the end of Home's Open section, from the app (Scan to PDF, only in a build that
 * ships a scanner); null = none.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun XreroOfficeApp(
    services: AppServices,
    language: LanguageController,
    modifier: Modifier = Modifier,
    homeOpenExtra: (@Composable () -> Unit)? = null,
) {
    XreroTheme {
        val state by services.account.state.collectAsState()
        val context = LocalContext.current
        val arabic = isArabicUi()
        var stackText by rememberSaveable { mutableStateOf("") }
        var sheet by rememberSaveable { mutableStateOf(false) }
        var deleting by rememberSaveable { mutableStateOf(false) }
        var seenSignedIn by rememberSaveable { mutableStateOf(state.signedIn) }
        val stack = Stack(stackText)
        fun push(route: String) {
            stackText = stack.push(route)
        }
        fun pop() {
            stackText = stack.pop()
        }

        LaunchedEffect(Unit) { services.account.refreshAtStart() }
        // signed in or out (sign-in, sign-out, delete, an expired or disabled account): start again from the base
        LaunchedEffect(state.signedIn) {
            if (seenSignedIn != state.signedIn) {
                seenSignedIn = state.signedIn
                stackText = ""
                sheet = false
                deleting = false
            }
        }
        BackHandler(enabled = stack.routes.isNotEmpty()) { pop() }

        Surface(
            modifier = modifier.fillMaxSize().semantics { testTagsAsResourceId = true },
            color = MaterialTheme.colorScheme.surface,
        ) {
            val info = state.info
            val top = stack.top
            when {
                isPage(top) -> Page(top, services, ::push, ::pop)
                info == null -> AccountWall(
                    account = services.account,
                    state = state,
                    onSwitchLanguage = {
                        language.set(if (arabic) LanguageChoice.ENGLISH else LanguageChoice.ARABIC)
                    },
                    onPrivacy = { services.outside.openWeb(context, Links.PRIVACY) },
                    onAbout = { push(Routes.ABOUT) },
                )
                top == Routes.SETTINGS -> SettingsScreen(
                    services = services,
                    info = info,
                    language = language,
                    onBack = ::pop,
                    onAccount = { sheet = true },
                    onAbout = { push(Routes.ABOUT) },
                )
                else -> HomeScreen(
                    services = services,
                    info = info,
                    language = language,
                    onAccount = { sheet = true },
                    onSettings = { push(Routes.SETTINGS) },
                    onAbout = { push(Routes.ABOUT) },
                    openExtra = homeOpenExtra,
                )
            }
        }

        val info = state.info
        if (sheet && info != null) {
            AccountSheet(
                account = services.account,
                info = info,
                onDismiss = { sheet = false },
                onPrivacy = { services.outside.openWeb(context, Links.PRIVACY) },
                onAbout = {
                    sheet = false
                    push(Routes.ABOUT)
                },
                onDelete = {
                    sheet = false
                    deleting = true
                },
            )
        }
        // the delete dialog alone (the sheet closed): Cancel goes back to the sheet; once the account is gone the
        // wall takes over (signed-in change above)
        if (deleting && info != null) {
            DeleteAccountDialog(
                account = services.account,
                onDismiss = {
                    deleting = false
                    sheet = true
                },
            )
        }
    }
}

/**
 * For any other screen of the app (the editor): its [content] while an account is signed in, else the account wall
 * over it (plan 8.5: the wall comes back over an open editor when the account goes away), with About reachable.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun AccountGate(services: AppServices, language: LanguageController, content: @Composable () -> Unit) {
    val state by services.account.state.collectAsState()
    if (state.signedIn) {
        content()
        return
    }
    XreroTheme {
        val context = LocalContext.current
        val arabic = isArabicUi()
        var stackText by rememberSaveable { mutableStateOf("") }
        val stack = Stack(stackText)
        BackHandler(enabled = stack.routes.isNotEmpty()) { stackText = stack.pop() }
        Surface(
            modifier = Modifier.fillMaxSize().semantics { testTagsAsResourceId = true },
            color = MaterialTheme.colorScheme.surface,
        ) {
            val top = stack.top
            if (isPage(top)) {
                Page(top, services, { stackText = stack.push(it) }, { stackText = stack.pop() })
            } else {
                AccountWall(
                    account = services.account,
                    state = state,
                    onSwitchLanguage = { language.set(if (arabic) LanguageChoice.ENGLISH else LanguageChoice.ARABIC) },
                    onPrivacy = { services.outside.openWeb(context, Links.PRIVACY) },
                    onAbout = { stackText = stack.push(Routes.ABOUT) },
                )
            }
        }
    }
}

/** About & Licences, the notices and a licence text: pages above Home and above the wall alike. */
private fun isPage(top: String?): Boolean =
    top == Routes.ABOUT || top == Routes.NOTICES || (top != null && top.startsWith(Routes.LICENCE))

@Composable
private fun Page(top: String?, services: AppServices, push: (String) -> Unit, pop: () -> Unit) {
    when {
        top == Routes.ABOUT -> AboutScreen(
            info = services.info,
            outside = services.outside,
            onDone = pop,
            onNotices = { push(Routes.NOTICES) },
        )
        top == Routes.NOTICES -> NoticesScreen(onBack = pop, onOpen = { push(Routes.LICENCE + it.id) })
        else -> {
            val id = top?.removePrefix(Routes.LICENCE)
            LicenceTextScreen(Notices.all.firstOrNull { it.id == id } ?: Notices.all.first(), onBack = pop)
        }
    }
}
