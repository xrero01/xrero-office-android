package com.xrero.office.settings

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.runtime.CompositionLocalProvider
import com.xrero.office.design.XrLogo
import com.xrero.office.design.XrShape
import com.xrero.office.design.XrSpace
import com.xrero.office.shell.Outside
import com.xrero.office.ui.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Test tags of About & Licences (docs/qa/controls.json). */
object AboutTags {
    const val SCREEN = "xr-about"
    const val DONE = "xr-about-done"
    const val VERSION = "xr-about-version"
    const val SOURCE = "xr-about-source"
    const val ENGINE_SOURCE = "xr-about-engine-source"
    const val NOTICES = "xr-about-notices"
    const val PRIVACY = "xr-about-privacy"
    const val NOTICES_SCREEN = "xr-notices"
    const val NOTICES_BACK = "xr-notices-back"
    const val LICENCE_SCREEN = "xr-licence"
    const val LICENCE_BACK = "xr-licence-back"
    fun notice(id: String) = "xr-notice-$id"
}

/**
 * About & Licences (plan 9.5 H): the version, the AGPL notice with the exact source tag of this build, the
 * ONLYOFFICE text attribution (no logo), the third-party licences, the trademark and non-affiliation note and the
 * privacy promise. Licence text only, no marketing wording. Reachable from the account wall too.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AboutScreen(
    info: AppInfo,
    outside: Outside,
    onDone: () -> Unit,
    onNotices: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    Scaffold(
        modifier = modifier.testTag(AboutTags.SCREEN),
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.xr_about_title)) },
                navigationIcon = {
                    IconButton(onClick = onDone, modifier = Modifier.testTag(AboutTags.DONE)) {
                        Icon(Icons.Rounded.Close, contentDescription = stringResource(R.string.xr_close))
                    }
                },
            )
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier.padding(padding).fillMaxSize(),
            horizontalAlignment = Alignment.CenterHorizontally,
            contentPadding = PaddingValues(bottom = XrSpace.xxl),
        ) {
            item {
                Column(
                    Modifier.widthIn(max = 720.dp).fillMaxWidth().padding(horizontal = XrSpace.xl),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Spacer(Modifier.height(XrSpace.l))
                    XrLogo(64.dp)
                    Spacer(Modifier.height(XrSpace.m))
                    Text(
                        stringResource(R.string.xr_home_title),
                        style = MaterialTheme.typography.headlineSmall,
                        modifier = Modifier.semantics { heading() },
                    )
                    Text(
                        stringResource(R.string.xr_about_version, info.versionName, info.versionCode.toString()),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.testTag(AboutTags.VERSION),
                    )
                    Spacer(Modifier.height(XrSpace.m))
                    Text(
                        stringResource(R.string.xr_about_summary),
                        style = MaterialTheme.typography.bodyMedium,
                        textAlign = TextAlign.Center,
                    )
                }
            }
            item {
                Section(R.string.xr_about_section_licence) {
                    Body(stringResource(R.string.xr_legal_licence))
                    LinkRow(stringResource(R.string.xr_legal_source), info.sourceCaption, AboutTags.SOURCE) {
                        outside.openWeb(context, info.sourceUrl)
                    }
                }
            }
            item {
                Section(R.string.xr_about_section_engine) {
                    Body(stringResource(R.string.xr_legal_engine))
                    LinkRow(stringResource(R.string.xr_legal_engine_source), Links.ONLYOFFICE_SOURCE.removePrefix("https://"), AboutTags.ENGINE_SOURCE) {
                        outside.openWeb(context, Links.ONLYOFFICE_SOURCE)
                    }
                }
            }
            item {
                Section(R.string.xr_about_section_licences) {
                    Surface(
                        onClick = onNotices,
                        shape = XrShape.Control,
                        color = MaterialTheme.colorScheme.surfaceContainerLowest,
                        modifier = Modifier.fillMaxWidth().testTag(AboutTags.NOTICES),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.heightIn(min = XrSpace.actionRow).padding(horizontal = XrSpace.l),
                        ) {
                            Text(
                                stringResource(R.string.xr_about_notices),
                                style = MaterialTheme.typography.bodyLarge,
                                modifier = Modifier.weight(1f),
                            )
                            Icon(
                                Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    Body(stringResource(R.string.xr_about_licences_note), small = true)
                }
            }
            item {
                Section(R.string.xr_about_section_trademarks) {
                    Body(stringResource(R.string.xr_legal_trademarks))
                }
            }
            item {
                Section(R.string.xr_about_section_privacy) {
                    Body(stringResource(R.string.xr_about_privacy))
                    LinkRow(stringResource(R.string.xr_link_privacy), Links.PRIVACY.removePrefix("https://"), AboutTags.PRIVACY) {
                        outside.openWeb(context, Links.PRIVACY)
                    }
                }
            }
            item {
                Text(
                    stringResource(R.string.xr_about_copyright),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = XrSpace.xl),
                )
            }
        }
    }
}

@Composable
private fun Section(title: Int, content: @Composable () -> Unit) {
    Column(
        Modifier.widthIn(max = 720.dp).fillMaxWidth().padding(horizontal = XrSpace.xl).padding(top = XrSpace.xl),
        verticalArrangement = Arrangement.spacedBy(XrSpace.s),
    ) {
        Text(
            stringResource(title),
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.semantics { heading() },
        )
        content()
    }
}

@Composable
private fun Body(text: String, small: Boolean = false) {
    Text(
        text,
        style = if (small) MaterialTheme.typography.bodySmall else MaterialTheme.typography.bodyMedium,
        color = if (small) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
    )
}

/** A link: its name, and the address it opens in a Custom Tab (left-to-right). */
@Composable
private fun LinkRow(title: String, address: String, tag: String, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        shape = XrShape.Control,
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
        modifier = Modifier.fillMaxWidth().testTag(tag),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.heightIn(min = XrSpace.actionRow).padding(horizontal = XrSpace.l, vertical = XrSpace.s),
        ) {
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.primary)
                Text(
                    "\u2066$address\u2069",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Icon(
                Icons.AutoMirrored.Rounded.OpenInNew,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** One third-party component of the app and the licence it ships under (a text in the APK's assets). */
data class Notice(val id: String, val name: String, val holder: String, val licence: String, val file: String)

/**
 * The third-party notices of About & Licences: the components in the APK (the web editors and their converter, the
 * fonts of fonts-src/LICENSES.md, the AndroidX / Kotlin libraries) and the licence texts from the repo's licenses/
 * folder (assets of this module). Names and licence texts are shown in their original language (English).
 */
object Notices {
    val all: List<Notice> = listOf(
        Notice("xrero", "Xrero Office for Android", "Xrero", "GNU AGPL v3.0", "AGPL-3.0.txt"),
        Notice(
            "editors", "ONLYOFFICE Docs web editors (web-apps, sdkjs) and the x2t converter",
            "Ascensio System SIA", "GNU AGPL v3.0", "AGPL-3.0.txt",
        ),
        Notice(
            "fonts-ofl", "Amiri, Cairo, Tajawal, Caladea, Carlito, Noto Naskh Arabic, Open Sans, Montserrat fonts",
            "The font authors", "SIL Open Font License 1.1", "OFL-1.1.txt",
        ),
        Notice("fonts-apache", "Roboto font", "Google", "Apache License 2.0", "Apache-2.0.txt"),
        Notice(
            "fonts-liberation", "Liberation Sans, Serif, Mono and Sans Narrow fonts",
            "Red Hat", "GNU GPL v2 with the font exception", "GPL-2.0.txt",
        ),
        Notice("fonts-dejavu", "DejaVu Sans, Serif and Mono fonts", "DejaVu authors, Bitstream", "DejaVu fonts licence", "DejaVu.txt"),
        Notice(
            "androidx", "AndroidX, Jetpack Compose, Material 3 and Material icons",
            "The Android Open Source Project", "Apache License 2.0", "Apache-2.0.txt",
        ),
        Notice(
            "kotlin", "Kotlin standard library and kotlinx.coroutines",
            "JetBrains s.r.o. and contributors", "Apache License 2.0", "Apache-2.0.txt",
        ),
    )
}

/** The list of third-party notices; a row opens its licence text. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NoticesScreen(onBack: () -> Unit, onOpen: (Notice) -> Unit, modifier: Modifier = Modifier) {
    Scaffold(
        modifier = modifier.testTag(AboutTags.NOTICES_SCREEN),
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.xr_about_notices)) },
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.testTag(AboutTags.NOTICES_BACK)) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = stringResource(R.string.xr_back))
                    }
                },
            )
        },
    ) { padding ->
        LazyColumn(Modifier.padding(padding).fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
            item {
                Text(
                    stringResource(R.string.xr_about_licences_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.widthIn(max = 720.dp).fillMaxWidth().padding(XrSpace.l),
                )
            }
            items(Notices.all, key = { it.id }) { n ->
                Surface(
                    onClick = { onOpen(n) },
                    modifier = Modifier.widthIn(max = 720.dp).fillMaxWidth().testTag(AboutTags.notice(n.id)),
                ) {
                    // component names and licence names are English (original language), so read left-to-right
                    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                        Column(Modifier.heightIn(min = XrSpace.recentRow).padding(horizontal = XrSpace.l, vertical = XrSpace.m)) {
                            Text(n.name, style = MaterialTheme.typography.bodyLarge)
                            Text(
                                "${n.holder} · ${n.licence}",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
                HorizontalDivider(Modifier.widthIn(max = 720.dp), color = MaterialTheme.colorScheme.outlineVariant)
            }
        }
    }
}

/** A licence's full text, as shipped (monospace, left-to-right, selectable). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LicenceTextScreen(notice: Notice, onBack: () -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val text by produceState(initialValue = "", notice.file) {
        value = withContext(Dispatchers.IO) {
            try {
                context.assets.open(notice.file).use { it.readBytes().toString(Charsets.UTF_8) }
            } catch (e: java.io.IOException) {
                notice.licence
            }
        }
    }
    Scaffold(
        modifier = modifier.testTag(AboutTags.LICENCE_SCREEN),
        topBar = {
            TopAppBar(
                title = { Text(notice.licence) },
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.testTag(AboutTags.LICENCE_BACK)) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = stringResource(R.string.xr_back))
                    }
                },
            )
        },
    ) { padding ->
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
            LazyColumn(Modifier.padding(padding).fillMaxSize()) {
                item {
                    SelectionContainer {
                        Text(
                            text,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 12.sp,
                            lineHeight = 17.sp,
                            modifier = Modifier.horizontalScroll(rememberScrollState()).padding(XrSpace.l),
                        )
                    }
                }
            }
        }
    }
}
