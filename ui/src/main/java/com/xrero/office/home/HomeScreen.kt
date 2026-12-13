package com.xrero.office.home

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.MailOutline
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.PictureAsPdf
import androidx.compose.material.icons.rounded.PrivacyTip
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.AutoStories
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeTopAppBar
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.VerticalDivider
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.material3.rememberTopAppBarState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.xrero.office.account.AccountInfo
import com.xrero.office.account.Avatar
import com.xrero.office.design.KindIcon
import com.xrero.office.design.WidthClass
import com.xrero.office.design.XrLogo
import com.xrero.office.design.XrShape
import com.xrero.office.design.XrSpace
import com.xrero.office.design.isArabicUi
import com.xrero.office.settings.LanguageChoice
import com.xrero.office.settings.LanguageController
import com.xrero.office.settings.Links
import com.xrero.office.shell.AppServices
import com.xrero.office.templates.GalleryTemplate
import com.xrero.office.templates.TemplateCatalog
import com.xrero.office.templates.TemplateGalleryDialog
import com.xrero.office.ui.R
import kotlinx.coroutines.launch

/** Test tags of Home (docs/qa/controls.json), exposed as resource ids for UI Automator and Play's robot. */
object HomeTags {
    const val HOME = "xr-home"
    const val ACCOUNT = "xr-home-account"
    const val MORE = "xr-home-more"
    const val SEARCH = "xr-home-search"
    const val SEARCH_CLEAR = "xr-home-search-clear"
    const val SEARCH_EMPTY = "xr-home-search-empty"
    fun newTile(kind: FileKind) = "xr-home-new-${kind.id}"
    // test-only handles (not controls: no xr- prefix, so no row in docs/qa/controls.json)
    fun newTileName(kind: FileKind) = "test-home-new-name-${kind.id}"
    const val NEW_BLANK = "xr-new-menu-blank"
    const val NEW_TEMPLATE = "xr-new-menu-template"
    const val TEMPLATES = "xr-home-templates"
    const val BROWSE = "xr-home-browse"
    const val PDF = "xr-home-pdf"
    const val RECENT_ROW = "xr-recent-row"
    const val RECENT_GRID_ITEM = "xr-recent-grid-item"
    const val RECENT_GRID_CAPTION = "test-recent-grid-caption"
    const val RECENT_GRID_NAME = "test-recent-grid-name"
    const val RECENT_GRID_DETAIL = "test-recent-grid-detail"
    const val RECENT_MORE = "xr-recent-more"
    const val RECENT_OPEN = "xr-recent-open"
    const val RECENT_SHARE = "xr-recent-share"
    const val RECENT_SHOW = "xr-recent-show"
    const val RECENT_REMOVE = "xr-recent-remove"
    const val RECENT_SWIPE = "xr-recent-swipe-remove"
    const val UNDO = "xr-snackbar-undo"
    const val EMPTY = "xr-home-empty"
    const val EMPTY_OPEN = "xr-home-empty-open"
    const val PANES = "xr-home-panes"
    const val BUSY = "xr-home-busy"
    const val LANG = "xr-home-lang"
    const val LANG_BACK = "xr-home-lang-back"
    const val LANG_EN = "xr-home-lang-en"
    const val LANG_AR = "xr-home-lang-ar"
    const val READING = "xr-home-reading"
    const val SETTINGS = "xr-home-settings"
    const val ABOUT = "xr-home-about"
    const val PRIVACY = "xr-home-privacy"
    const val FEEDBACK = "xr-home-feedback"
    const val MISSING = "xr-file-missing"
    const val MISSING_OK = "xr-file-missing-ok"
}

/** Kind filter of the open gallery: [GALLERY_ALL] = every template. */
private const val GALLERY_ALL = "all"

/**
 * Home (plan 9.5 B / B2; iOS HomeView): New (three tiles: tap = an instant blank in the app language, long press =
 * Blank / From a template), Templates, Open (Browse files, Open a PDF), Recent with search, swipe-to-remove + Undo
 * and a row menu; the account avatar and the ⋮ menu in a large top bar. Phones: one column; >= 600 dp: one column
 * of at most 720 dp, centred; >= 840 dp: two panes, Recent as a grid. Documents open through [AppServices.editor].
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    services: AppServices,
    info: AccountInfo,
    language: LanguageController,
    onAccount: () -> Unit,
    onSettings: () -> Unit,
    onAbout: () -> Unit,
    modifier: Modifier = Modifier,
    openExtra: (@Composable () -> Unit)? = null,
) {
    val context = LocalContext.current
    val arabic = isArabicUi()
    val files = services.files
    val recents by files.recents.collectAsState()
    val readingView by services.settings.readingView.collectAsState()
    var query by rememberSaveable { mutableStateOf("") }
    var gallery by rememberSaveable { mutableStateOf<String?>(null) }
    var missing by rememberSaveable { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var catalog by remember { mutableStateOf<TemplateCatalog?>(null) }
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }

    // words resolved here, in composition (the callbacks below run outside it)
    val kindNames = FileKind.entries.associateWith { stringResource(it.nameRes) }
    val createFailed = stringResource(R.string.xr_file_create_failed)
    val openFailed = stringResource(R.string.xr_file_open_failed)
    val shareFailed = stringResource(R.string.xr_file_share_failed)
    val removed = stringResource(R.string.xr_recent_removed)
    val undo = stringResource(R.string.xr_undo)
    val feedbackSubject = stringResource(R.string.xr_feedback_subject)
    val shareTitle = stringResource(R.string.xr_recent_share)

    LifecycleResumeEffect(files) {
        // back from the editor or another app: rows whose file went away drop out
        scope.launch { files.refresh() }
        onPauseOrDispose { }
    }

    fun open(file: OpenableFile, origin: OpenOrigin) {
        files.touch(file)
        val reading = readingView && (origin == OpenOrigin.RECENT || origin == OpenOrigin.PICKED)
        services.editor.open(context, EditorRequest(file.uri, file.name, file.kind, origin, reading, arabic))
    }

    fun say(text: String) {
        scope.launch { snackbar.showSnackbar(text, withDismissAction = false, duration = SnackbarDuration.Short) }
    }

    fun work(block: suspend () -> Unit) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                block()
            } finally {
                busy = false
            }
        }
    }

    fun newBlank(kind: FileKind) = work {
        val f = files.createBlank(kind, arabic, kindNames.getValue(kind))
        if (f == null) say(createFailed) else open(f, OpenOrigin.NEW_BLANK)
    }

    fun fromTemplate(t: GalleryTemplate, lang: String) = work {
        val f = files.createFromTemplate(t, lang)
        gallery = null
        if (f == null) say(createFailed) else open(f, OpenOrigin.TEMPLATE)
    }

    fun openRecent(entry: RecentEntry) = work {
        val f = files.resolve(entry)
        if (f == null) {
            files.remove(entry)
            missing = entry.name
        } else {
            open(f, OpenOrigin.RECENT)
        }
    }

    fun picked(uri: Uri?) {
        if (uri == null) return
        work {
            val f = files.accept(uri)
            if (f == null) say(openFailed) else open(f, OpenOrigin.PICKED)
        }
    }

    fun share(entry: RecentEntry) {
        val intent = files.shareIntent(entry)
        if (intent == null) say(shareFailed) else services.outside.start(context, Intent.createChooser(intent, shareTitle))
    }

    fun removeRow(entry: RecentEntry) {
        val index = files.remove(entry)
        scope.launch {
            snackbar.currentSnackbarData?.dismiss()
            val r = snackbar.showSnackbar(removed, actionLabel = undo, duration = SnackbarDuration.Long)
            if (r == SnackbarResult.ActionPerformed) files.restore(entry, index)
        }
    }

    fun showGallery(kind: FileKind?) {
        if (catalog == null) catalog = services.templates()
        gallery = kind?.id ?: GALLERY_ALL
    }

    val browse = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { picked(it) }
    val pdf = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { picked(it) }
    val actions = HomeActions(
        newBlank = ::newBlank,
        templates = ::showGallery,
        browse = { safeLaunch { browse.launch(FileKind.PICKER_MIME_TYPES) } },
        pdf = { safeLaunch { pdf.launch(arrayOf(FileKind.PDF.mime)) } },
        openRecent = ::openRecent,
        share = ::share,
        showInFiles = { e -> files.showInFiles(context, e) },
        remove = ::removeRow,
        canShowInFiles = files.canShowInFiles,
        busy = busy,
        now = services.clock(),
        openExtra = openExtra,
    )

    val scroll = TopAppBarDefaults.exitUntilCollapsedScrollBehavior(rememberTopAppBarState())
    Scaffold(
        modifier = modifier.nestedScroll(scroll.nestedScrollConnection).testTag(HomeTags.HOME),
        topBar = {
            LargeTopAppBar(
                title = { Text(stringResource(R.string.xr_home_title), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = {
                    Box(Modifier.size(XrSpace.touch), contentAlignment = Alignment.Center) { XrLogo(28.dp) }
                },
                actions = {
                    val accountLabel = stringResource(R.string.xr_acct_avatar, info.name.ifBlank { info.email })
                    IconButton(
                        onClick = onAccount,
                        modifier = Modifier.testTag(HomeTags.ACCOUNT).semantics { contentDescription = accountLabel },
                    ) {
                        Avatar(info, 32.dp)
                    }
                    MoreMenu(
                        readingView = readingView,
                        onReading = { services.settings.setReadingView(it) },
                        language = language,
                        onSettings = onSettings,
                        onAbout = onAbout,
                        onPrivacy = { services.outside.openWeb(context, Links.PRIVACY) },
                        onFeedback = { services.outside.sendFeedback(context, feedbackSubject) },
                    )
                },
                scrollBehavior = scroll,
            )
        },
        snackbarHost = {
            SnackbarHost(snackbar) { data ->
                val label = data.visuals.actionLabel
                val action: (@Composable () -> Unit)? = if (label == null) null else slot {
                    TextButton(onClick = { data.performAction() }, modifier = Modifier.testTag(HomeTags.UNDO)) {
                        Text(label)
                    }
                }
                Snackbar(
                    action = action,
                    modifier = Modifier.padding(XrSpace.m).semantics { liveRegion = LiveRegionMode.Polite },
                ) { Text(data.visuals.message) }
            }
        },
    ) { padding ->
        BoxWithConstraints(Modifier.padding(padding).fillMaxSize()) {
            val width = WidthClass.of(maxWidth)
            val filtered = if (query.isBlank()) recents
            else recents.filter { it.name.contains(query.trim(), ignoreCase = true) }
            if (width == WidthClass.EXPANDED) {
                TwoPanes(actions, recents, filtered, query, { query = it }, arabic)
            } else {
                val margin = XrSpace.margin(width)
                LazyColumn(
                    modifier = Modifier.fillMaxHeight().widthIn(max = 720.dp).fillMaxWidth().align(Alignment.TopCenter),
                    contentPadding = PaddingValues(start = margin, end = margin, bottom = XrSpace.xl),
                ) {
                    item(key = "search") { SearchField(query, { query = it }, Modifier.padding(bottom = XrSpace.s)) }
                    createAndOpen(actions)
                    recentSection(actions, recents, filtered, query, arabic)
                }
            }
            if (busy) {
                LinearProgressIndicator(Modifier.fillMaxWidth().align(Alignment.TopCenter).testTag(HomeTags.BUSY))
            }
        }
    }

    val galleryKind = gallery
    if (galleryKind != null) {
        TemplateGalleryDialog(
            catalog = catalog ?: TemplateCatalog.EMPTY,
            initialLang = if (arabic) "ar" else "en",
            kind = FileKind.byId(galleryKind),
            busy = busy,
            onPick = ::fromTemplate,
            onDismiss = { gallery = null },
        )
    }
    val missingName = missing
    if (missingName != null) {
        AlertDialog(
            onDismissRequest = { missing = null },
            title = { Text(stringResource(R.string.xr_file_missing_title)) },
            text = { Text(stringResource(R.string.xr_file_missing_body, isolate(missingName))) },
            confirmButton = {
                TextButton(onClick = { missing = null }, modifier = Modifier.testTag(HomeTags.MISSING_OK)) {
                    Text(stringResource(R.string.xr_ok))
                }
            },
            modifier = Modifier.testTag(HomeTags.MISSING),
        )
    }
}

/** Starts a system picker; without a picker app (a locked-down device) nothing happens instead of a crash. */
private inline fun safeLaunch(block: () -> Unit) {
    try {
        block()
    } catch (e: android.content.ActivityNotFoundException) {
        android.util.Log.i("XR home", "no document picker")
    }
}

/** What the sections call (one object, so the phone column and the two panes share it). */
private class HomeActions(
    val newBlank: (FileKind) -> Unit,
    val templates: (FileKind?) -> Unit,
    val browse: () -> Unit,
    val pdf: () -> Unit,
    val openRecent: (RecentEntry) -> Unit,
    val share: (RecentEntry) -> Unit,
    val showInFiles: (RecentEntry) -> Unit,
    val remove: (RecentEntry) -> Unit,
    val canShowInFiles: Boolean,
    val busy: Boolean,
    val now: Long,
    /** one more row at the end of Open (the app's Scan to PDF when the build ships a scanner); null = none */
    val openExtra: (@Composable () -> Unit)?,
)

/** An optional slot's content (Kotlin reads `else @Composable { }` as a block, not as a lambda). */
private fun slot(content: @Composable () -> Unit): @Composable () -> Unit = content

/** File names and extensions inside a sentence: isolated, so ".pptx" never jumps sides in Arabic (plan 9.6). */
internal fun isolate(text: String): String = "\u2068$text\u2069"

// ---- sections

private fun LazyListScope.createAndOpen(a: HomeActions) {
    item(key = "new-h") { SectionHeader(R.string.xr_home_new) }
    item(key = "new") { NewTiles(a) }
    item(key = "templates") {
        ActionRow(
            icon = Icons.Rounded.Description,
            title = stringResource(R.string.xr_home_templates),
            detail = stringResource(R.string.xr_home_templates_detail),
            tag = HomeTags.TEMPLATES,
            enabled = !a.busy,
            onClick = { a.templates(null) },
            modifier = Modifier.padding(top = XrSpace.s),
        )
    }
    item(key = "open-h") { SectionHeader(R.string.xr_home_open) }
    item(key = "browse") {
        ActionRow(
            Icons.Rounded.FolderOpen, stringResource(R.string.xr_home_browse),
            stringResource(R.string.xr_home_browse_detail), HomeTags.BROWSE, !a.busy, a.browse,
        )
    }
    item(key = "pdf") {
        ActionRow(
            Icons.Rounded.PictureAsPdf, stringResource(R.string.xr_home_pdf),
            stringResource(R.string.xr_home_pdf_detail), HomeTags.PDF, !a.busy, a.pdf,
        )
    }
    a.openExtra?.let { extra -> item(key = "open-extra") { extra() } }
}

private fun LazyListScope.recentSection(
    a: HomeActions,
    all: List<RecentEntry>,
    shown: List<RecentEntry>,
    query: String,
    arabic: Boolean,
) {
    if (all.isEmpty()) {
        item(key = "empty") { EmptyState(a, Modifier.padding(top = XrSpace.xl)) }
        return
    }
    item(key = "recent-h") { SectionHeader(R.string.xr_home_recent) }
    if (shown.isEmpty() && query.isNotBlank()) {
        item(key = "no-match") { NoMatch() }
    }
    items(shown, key = { it.key }) { entry -> SwipeRow(entry, a, arabic) }
}

@Composable
private fun TwoPanes(
    a: HomeActions,
    all: List<RecentEntry>,
    shown: List<RecentEntry>,
    query: String,
    onQuery: (String) -> Unit,
    arabic: Boolean,
) {
    Row(Modifier.fillMaxSize().testTag(HomeTags.PANES)) {
        LazyColumn(
            modifier = Modifier.width(360.dp).fillMaxHeight(),
            contentPadding = PaddingValues(start = XrSpace.xl, end = XrSpace.xl, bottom = XrSpace.xl),
        ) {
            createAndOpen(a)
        }
        VerticalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Column(Modifier.weight(1f).fillMaxHeight().padding(horizontal = XrSpace.xl)) {
            SearchField(query, onQuery, Modifier.padding(bottom = XrSpace.s))
            if (all.isEmpty()) {
                EmptyState(a, Modifier.padding(top = XrSpace.xxl))
            } else {
                SectionHeader(R.string.xr_home_recent)
                if (shown.isEmpty() && query.isNotBlank()) NoMatch()
                LazyVerticalGrid(
                    columns = GridCells.Adaptive(minSize = 150.dp),
                    horizontalArrangement = Arrangement.spacedBy(XrSpace.l),
                    verticalArrangement = Arrangement.spacedBy(XrSpace.l),
                    contentPadding = PaddingValues(bottom = XrSpace.xl),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    items(shown, key = { it.key }) { entry -> GridItem(entry, a, arabic) }
                }
            }
        }
    }
}

// ---- pieces

@Composable
private fun SectionHeader(text: Int) {
    Text(
        stringResource(text),
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = XrSpace.xl, bottom = XrSpace.s).semantics { heading() },
    )
}

@Composable
private fun SearchField(query: String, onQuery: (String) -> Unit, modifier: Modifier = Modifier) {
    val label = stringResource(R.string.xr_home_search)
    val clear: (@Composable () -> Unit)? = if (query.isEmpty()) null else slot {
        IconButton(onClick = { onQuery("") }, modifier = Modifier.testTag(HomeTags.SEARCH_CLEAR)) {
            Icon(Icons.Rounded.Close, contentDescription = stringResource(R.string.xr_home_search_clear))
        }
    }
    TextField(
        value = query,
        onValueChange = onQuery,
        placeholder = { Text(label) },
        leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
        trailingIcon = clear,
        singleLine = true,
        shape = CircleShape,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        colors = TextFieldDefaults.colors(
            focusedIndicatorColor = androidx.compose.ui.graphics.Color.Transparent,
            unfocusedIndicatorColor = androidx.compose.ui.graphics.Color.Transparent,
            disabledIndicatorColor = androidx.compose.ui.graphics.Color.Transparent,
            unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        ),
        modifier = modifier.fillMaxWidth().heightIn(min = 56.dp).testTag(HomeTags.SEARCH)
            .semantics { contentDescription = label },
    )
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun NewTiles(a: HomeActions) {
    Row(horizontalArrangement = Arrangement.spacedBy(XrSpace.s), modifier = Modifier.fillMaxWidth()) {
        FileKind.CREATABLE.forEach { kind ->
            var menu by remember { mutableStateOf(false) }
            val label = stringResource(kind.newLabelRes)
            val hint = stringResource(R.string.xr_home_new_hint)
            val options = stringResource(R.string.xr_home_new_options)
            Box(Modifier.weight(1f)) {
                Surface(
                    shape = XrShape.Tile,
                    color = MaterialTheme.colorScheme.surfaceContainerLowest,
                    border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = XrSpace.tileMin)
                        .testTag(HomeTags.newTile(kind))
                        .clip(XrShape.Tile)
                        .combinedClickable(
                            enabled = !a.busy,
                            role = Role.Button,
                            onClickLabel = hint,
                            onLongClickLabel = options,
                            onLongClick = { menu = true },
                            onClick = { a.newBlank(kind) },
                        )
                        .clearAndSetSemantics { contentDescription = label },
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                        modifier = Modifier.padding(vertical = XrSpace.m, horizontal = XrSpace.xs),
                    ) {
                        KindIcon(kind, 40.dp)
                        Spacer(Modifier.height(XrSpace.s))
                        // at 200 % Arabic one line cut the word that names the kind ('عرض تقد…', 'جدول بيان..':
                        // review round 2, ar-font-2.0 03-home.png): the name grows up to 130 % (as the editor bar,
                        // f71ebac) and may take two centred lines
                        val density = LocalDensity.current
                        val nameDensity = if (density.fontScale > MAX_TILE_NAME_FONT_SCALE) {
                            Density(density.density, MAX_TILE_NAME_FONT_SCALE)
                        } else {
                            density
                        }
                        CompositionLocalProvider(LocalDensity provides nameDensity) {
                            Text(
                                stringResource(kind.nameRes),
                                style = MaterialTheme.typography.titleSmall,
                                maxLines = 2,
                                softWrap = true,
                                textAlign = TextAlign.Center,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.testTag(HomeTags.newTileName(kind)),
                            )
                        }
                        Text(
                            "\u2066.${kind.ext}\u2069",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.xr_home_new_blank)) },
                        onClick = { menu = false; a.newBlank(kind) },
                        modifier = Modifier.testTag(HomeTags.NEW_BLANK),
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.xr_home_new_template)) },
                        onClick = { menu = false; a.templates(kind) },
                        modifier = Modifier.testTag(HomeTags.NEW_TEMPLATE),
                    )
                }
            }
        }
    }
}

@Composable
private fun ActionRow(
    icon: ImageVector,
    title: String,
    detail: String,
    tag: String,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        onClick = onClick,
        enabled = enabled,
        shape = XrShape.Control,
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
        modifier = modifier.fillMaxWidth().padding(vertical = XrSpace.xxs).testTag(tag),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.heightIn(min = XrSpace.actionRow).padding(horizontal = XrSpace.l, vertical = XrSpace.s),
        ) {
            Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
            Column(Modifier.weight(1f).padding(horizontal = XrSpace.l)) {
                Text(title, style = MaterialTheme.typography.bodyLarge)
                Text(detail, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Icon(
                Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun NoMatch() {
    Text(
        stringResource(R.string.xr_home_search_empty),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(vertical = XrSpace.l).testTag(HomeTags.SEARCH_EMPTY)
            .semantics { liveRegion = LiveRegionMode.Polite },
    )
}

@Composable
private fun EmptyState(a: HomeActions, modifier: Modifier = Modifier) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = modifier.fillMaxWidth().testTag(HomeTags.EMPTY),
    ) {
        // the stacked kind icons of iOS's empty Recent
        Box(Modifier.size(width = 112.dp, height = 64.dp)) {
            FileKind.entries.forEachIndexed { i, kind ->
                KindIcon(kind, 44.dp, Modifier.offset(x = (i * 22).dp, y = if (i % 2 == 0) 8.dp else 0.dp))
            }
        }
        Spacer(Modifier.height(XrSpace.l))
        Text(
            stringResource(R.string.xr_home_empty_title),
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.semantics { heading() },
        )
        Spacer(Modifier.height(XrSpace.xs))
        Text(
            stringResource(R.string.xr_home_empty_body),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            modifier = Modifier.widthIn(max = 420.dp),
        )
        Spacer(Modifier.height(XrSpace.l))
        FilledTonalButton(
            onClick = a.browse,
            enabled = !a.busy,
            shape = XrShape.Control,
            modifier = Modifier.heightIn(min = XrSpace.touch).testTag(HomeTags.EMPTY_OPEN),
        ) {
            Icon(Icons.Rounded.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(XrSpace.s))
            Text(stringResource(R.string.xr_home_empty_open))
        }
    }
}

/** The row's "where · when" line. */
@Composable
private fun detailOf(entry: RecentEntry, now: Long, arabic: Boolean): String = stringResource(
    R.string.xr_recent_detail,
    stringResource(if (entry.own) R.string.xr_recent_place_device else R.string.xr_recent_place_other),
    RecentDates.format(entry.openedAt, now, arabic),
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SwipeRow(entry: RecentEntry, a: HomeActions, arabic: Boolean) {
    val state = rememberSwipeToDismissBoxState()
    val removeLabel = stringResource(R.string.xr_recent_remove)
    SwipeToDismissBox(
        state = state,
        modifier = Modifier.testTag(HomeTags.RECENT_SWIPE),
        backgroundContent = {
            val start = state.dismissDirection == SwipeToDismissBoxValue.StartToEnd
            Row(
                Modifier.fillMaxSize().background(MaterialTheme.colorScheme.errorContainer, XrShape.Control)
                    .padding(horizontal = XrSpace.xl),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = if (start) Arrangement.Start else Arrangement.End,
            ) {
                Icon(Icons.Rounded.DeleteOutline, contentDescription = null, tint = MaterialTheme.colorScheme.onErrorContainer)
                Spacer(Modifier.width(XrSpace.s))
                Text(removeLabel, color = MaterialTheme.colorScheme.onErrorContainer, style = MaterialTheme.typography.labelLarge)
            }
        },
        onDismiss = { a.remove(entry) },
    ) {
        RecentRow(entry, a, arabic)
    }
}

@Composable
private fun RecentRow(entry: RecentEntry, a: HomeActions, arabic: Boolean) {
    val detail = detailOf(entry, a.now, arabic)
    val hint = stringResource(R.string.xr_recent_open_hint)
    val kindName = stringResource(entry.kind.nameRes)
    val label = "${entry.baseName}, $kindName (.${entry.kind.ext}), $detail"
    Surface(color = MaterialTheme.colorScheme.surface) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth().heightIn(min = XrSpace.recentRow),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = XrSpace.recentRow)
                    .testTag(HomeTags.RECENT_ROW)
                    .clip(XrShape.Control)
                    .openable(enabled = !a.busy, hint = hint) { a.openRecent(entry) }
                    .clearAndSetSemantics { contentDescription = label }
                    .padding(vertical = XrSpace.s),
            ) {
                PageThumb(entry.kind, 40.dp)
                Column(Modifier.weight(1f).padding(horizontal = XrSpace.l)) {
                    Text(
                        isolate(entry.baseName),
                        style = MaterialTheme.typography.bodyLarge,
                        maxLines = 1,
                        overflow = TextOverflow.MiddleEllipsis,
                    )
                    Text(
                        detail,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            RowMenu(entry, a)
        }
    }
}

@Composable
private fun GridItem(entry: RecentEntry, a: HomeActions, arabic: Boolean) {
    val detail = detailOf(entry, a.now, arabic)
    val hint = stringResource(R.string.xr_recent_open_hint)
    val kindName = stringResource(entry.kind.nameRes)
    val label = "${entry.baseName}, $kindName (.${entry.kind.ext}), $detail"
    Column {
        Surface(
            shape = XrShape.Thumbnail,
            color = MaterialTheme.colorScheme.surfaceContainerLowest,
            border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(3f / 4f)
                .testTag(HomeTags.RECENT_GRID_ITEM)
                .clip(XrShape.Thumbnail)
                .openable(enabled = !a.busy, hint = hint) { a.openRecent(entry) }
                .clearAndSetSemantics { contentDescription = label },
        ) {
            Box(contentAlignment = Alignment.Center) { KindIcon(entry.kind, 56.dp) }
        }
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = XrSpace.s - 2.dp)) {
            // The name and detail under the card open the file too, as the whole cell does on iOS (real-user run
            // 47884478505, tablet B10: a tap on the name opened nothing). TalkBack keeps ONE stop per file - the card,
            // which carries the same label - so this column's semantics (and its click action) are cleared: the
            // clearing modifier comes BEFORE openable, unlike the card, where it comes after and keeps the action.
            Column(
                Modifier
                    .weight(1f)
                    .testTag(HomeTags.RECENT_GRID_CAPTION)
                    .clearAndSetSemantics { }
                    .clip(XrShape.Control)
                    .openable(enabled = !a.busy, hint = hint) { a.openRecent(entry) }
                    // inside the clip: text flush with the 12 dp rounded edge lost its first (EN) or last (AR) glyph
                    // to the corners (review round 2, tablet ui-screenshots); the Row's top padding gives back the 2 dp
                    .padding(horizontal = XrSpace.xs, vertical = 2.dp),
            ) {
                Text(
                    isolate(entry.baseName),
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.MiddleEllipsis,
                    modifier = Modifier.testTag(HomeTags.RECENT_GRID_NAME),
                )
                Text(
                    detail,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.testTag(HomeTags.RECENT_GRID_DETAIL),
                )
            }
            RowMenu(entry, a)
        }
    }
}

/** The 40 x 52 dp page with the kind's clay icon (the native screens draw no document pages). */
@Composable
private fun PageThumb(kind: FileKind, width: Dp) {
    Surface(
        shape = XrShape.Thumbnail,
        color = MaterialTheme.colorScheme.surfaceContainerHighest,
        modifier = Modifier.size(width = width, height = width * 1.3f),
    ) {
        Box(contentAlignment = Alignment.Center) { KindIcon(kind, width * 0.7f) }
    }
}

/** A row or grid item that opens its file ("double-tap to open" in TalkBack). */
private fun Modifier.openable(enabled: Boolean, hint: String, onClick: () -> Unit): Modifier =
    clickable(enabled = enabled, onClickLabel = hint, role = Role.Button, onClick = onClick)

@Composable
private fun RowMenu(entry: RecentEntry, a: HomeActions) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(
            onClick = { open = true },
            modifier = Modifier.testTag(HomeTags.RECENT_MORE),
        ) {
            Icon(Icons.Rounded.MoreVert, contentDescription = stringResource(R.string.xr_recent_more, entry.baseName))
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            MenuItem(Icons.AutoMirrored.Rounded.OpenInNew, R.string.xr_recent_open, HomeTags.RECENT_OPEN) {
                open = false; a.openRecent(entry)
            }
            MenuItem(Icons.Rounded.Share, R.string.xr_recent_share, HomeTags.RECENT_SHARE) {
                open = false; a.share(entry)
            }
            if (a.canShowInFiles) {
                MenuItem(Icons.Rounded.FolderOpen, R.string.xr_recent_show, HomeTags.RECENT_SHOW) {
                    open = false; a.showInFiles(entry)
                }
            }
            MenuItem(Icons.Rounded.DeleteOutline, R.string.xr_recent_remove, HomeTags.RECENT_REMOVE) {
                open = false; a.remove(entry)
            }
        }
    }
}

@Composable
private fun MenuItem(icon: ImageVector?, text: Int, tag: String, onClick: () -> Unit) {
    DropdownMenuItem(
        text = { Text(stringResource(text)) },
        onClick = onClick,
        leadingIcon = if (icon == null) null else slot { Icon(icon, contentDescription = null) },
        modifier = Modifier.heightIn(min = XrSpace.touch).testTag(tag),
    )
}

/** The ⋮ menu: Language ▸ (a page of its own), reading view, Settings, About, Privacy, Feedback. */
@Composable
private fun MoreMenu(
    readingView: Boolean,
    onReading: (Boolean) -> Unit,
    language: LanguageController,
    onSettings: () -> Unit,
    onAbout: () -> Unit,
    onPrivacy: () -> Unit,
    onFeedback: () -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    var languagePage by remember { mutableStateOf(false) }
    Box {
        IconButton(
            onClick = { languagePage = false; open = true },
            modifier = Modifier.testTag(HomeTags.MORE),
        ) {
            Icon(Icons.Rounded.MoreVert, contentDescription = stringResource(R.string.xr_home_more))
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            if (languagePage) {
                val current = language.current()
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.xr_menu_language), style = MaterialTheme.typography.titleSmall) },
                    onClick = { languagePage = false },
                    leadingIcon = { Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = stringResource(R.string.xr_back)) },
                    modifier = Modifier.heightIn(min = XrSpace.touch).testTag(HomeTags.LANG_BACK),
                )
                HorizontalDivider()
                listOf(
                    Triple(LanguageChoice.ENGLISH, R.string.xr_lang_english, HomeTags.LANG_EN),
                    Triple(LanguageChoice.ARABIC, R.string.xr_lang_arabic, HomeTags.LANG_AR),
                ).forEach { (choice, name, tag) ->
                    val isCurrent = current == choice
                    DropdownMenuItem(
                        text = { Text(stringResource(name)) },
                        onClick = { open = false; language.set(choice) },
                        leadingIcon = {
                            if (isCurrent) Icon(Icons.Rounded.Check, contentDescription = null) else Spacer(Modifier.size(24.dp))
                        },
                        modifier = Modifier.heightIn(min = XrSpace.touch).testTag(tag)
                            .semantics { selected = isCurrent },
                    )
                }
            } else {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.xr_menu_language)) },
                    onClick = { languagePage = true },
                    leadingIcon = { Icon(Icons.Rounded.Language, contentDescription = null) },
                    trailingIcon = { Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, contentDescription = null) },
                    modifier = Modifier.heightIn(min = XrSpace.touch).testTag(HomeTags.LANG),
                )
                val readingLabel = stringResource(R.string.xr_menu_reading)
                DropdownMenuItem(
                    text = { Text(readingLabel) },
                    onClick = { onReading(!readingView) },
                    leadingIcon = { Icon(Icons.Rounded.AutoStories, contentDescription = null) },
                    trailingIcon = { Switch(checked = readingView, onCheckedChange = null) },
                    modifier = Modifier.heightIn(min = XrSpace.touch).testTag(HomeTags.READING)
                        .semantics {
                            role = Role.Switch
                            toggleableState = ToggleableState(readingView)
                        },
                )
                HorizontalDivider()
                MenuItem(Icons.Rounded.Settings, R.string.xr_menu_settings, HomeTags.SETTINGS) { open = false; onSettings() }
                MenuItem(Icons.Rounded.Info, R.string.xr_link_about, HomeTags.ABOUT) { open = false; onAbout() }
                MenuItem(Icons.Rounded.PrivacyTip, R.string.xr_link_privacy, HomeTags.PRIVACY) { open = false; onPrivacy() }
                MenuItem(Icons.Rounded.MailOutline, R.string.xr_menu_feedback, HomeTags.FEEDBACK) { open = false; onFeedback() }
            }
        }
    }
}

/** The New tiles' kind names grow with the font size up to 130 %, so the word that names the kind is never cut. */
private const val MAX_TILE_NAME_FONT_SCALE = 1.3f
