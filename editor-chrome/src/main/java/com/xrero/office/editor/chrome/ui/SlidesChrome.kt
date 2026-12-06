package com.xrero.office.editor.chrome.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.res.Configuration
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.xrero.office.editor.chrome.DocKind
import com.xrero.office.editor.chrome.EditorChromeSession
import com.xrero.office.editor.chrome.R
import com.xrero.office.editor.chrome.ReadingMemory
import com.xrero.office.editor.chrome.bridge.EditorState
import kotlinx.coroutines.delay
import kotlin.math.abs

/**
 * The phone's slide strip (iOS SlidesChrome `SlideStrip`, plan S4): 84 dp, 96 x 54 dp thumbnails drawn by the engine,
 * 8 dp gaps, the current slide outlined 2.5 dp in the slides accent, numbers under them, a dashed '+' at the end that
 * opens the layout picker. Long-press a thumbnail: Duplicate, Hide / Show in show, Move earlier / later, Delete.
 * Mirrored with the app; numbers never are.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun SlideStrip(session: EditorChromeSession, state: EditorState) {
    val model = session.slides
    val count = maxOf(state.slides, 0)
    val list = rememberLazyListState()
    val density = LocalDensity.current
    LaunchedEffect(density) { model.px = with(density) { 96.dp.roundToPx() }.coerceIn(96, 480) }
    LaunchedEffect(state.slide, count) { if (count > 0) list.animateScrollToItem(maxOf(0, minOf(state.slide, count - 1) - 1)) }
    val label = stringResource(R.string.xrc_slides)
    Surface(color = MaterialTheme.colorScheme.surfaceContainerLow, modifier = Modifier.fillMaxWidth().testTag("xr-slide-strip")) {
        Column {
            HorizontalDivider()
            LazyRow(
                state = list,
                contentPadding = PaddingValues(horizontal = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                // 84 dp; taller with a large font size, so the numbers under the thumbnails stay whole
                modifier = Modifier.heightIn(min = 84.dp).padding(top = 7.dp).semantics { contentDescription = label },
            ) {
                items(count) { i ->
                    SlideThumb(session, i, count, i == state.slide)
                }
                item { AddSlideTile { session.layoutsShown = true } }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun SlideThumb(session: EditorChromeSession, index: Int, count: Int, current: Boolean) {
    val model = session.slides
    val image = model.thumbs[index]
    val hidden = index in model.hidden
    var menu by remember { mutableStateOf(false) }
    val accent = ChromeColors.accent(DocKind.SLIDE)
    val name = stringResource(R.string.xrc_slide_n, (index + 1).toString()) + if (hidden) ", " + stringResource(R.string.xrc_hidden) else ""
    val actDuplicate = stringResource(R.string.xrc_duplicate)
    val actHide = stringResource(if (hidden) R.string.xrc_show_in_show else R.string.xrc_hide_in_show)
    val actEarlier = stringResource(R.string.xrc_move_earlier)
    val actLater = stringResource(R.string.xrc_move_later)
    val actDelete = stringResource(R.string.xrc_delete)
    Box {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier
                .combinedClickable(role = Role.Button, onClick = { model.act("go", index) }, onLongClick = { menu = true })
                .semantics {
                    contentDescription = name
                    selected = current
                    // the long-press menu, reachable with TalkBack's actions too
                    customActions = buildList {
                        add(CustomAccessibilityAction(actDuplicate) { model.act("duplicate", index); true })
                        add(CustomAccessibilityAction(actHide) { model.act("hide", index, if (hidden) "false" else "true"); true })
                        if (index > 0) add(CustomAccessibilityAction(actEarlier) { model.act("earlier", index); true })
                        if (index < count - 1) add(CustomAccessibilityAction(actLater) { model.act("later", index); true })
                        if (count > 1) add(CustomAccessibilityAction(actDelete) { model.act("delete", index); true })
                    }
                }
                .testTag("xr-slide-thumb-$index"),
        ) {
            Box(
                Modifier
                    .size(width = 96.dp, height = 54.dp)
                    .clip(RoundedCornerShape(5.dp))
                    .background(Color.White)
                    .border(if (current) 2.5.dp else 0.5.dp, if (current) accent else MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(5.dp)),
            ) {
                if (image != null) {
                    Image(image, contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize().alpha(if (hidden) 0.45f else 1f))
                }
                if (hidden) {
                    Icon(
                        ChromeIcons.Hidden, null,
                        modifier = Modifier.align(Alignment.TopEnd).padding(3.dp).size(16.dp)
                            .background(MaterialTheme.colorScheme.surfaceContainerHigh, CircleShape).padding(2.dp),
                    )
                }
            }
            Spacer(Modifier.height(3.dp))
            Text(
                (index + 1).toString(),
                style = MaterialTheme.typography.labelSmall,          // 11 sp on a 16 sp line (fits under the 54 dp thumbnail)
                fontWeight = if (current) FontWeight.SemiBold else FontWeight.Normal,
                color = if (current) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            DropdownMenuItem(text = { Text(actDuplicate) }, leadingIcon = { Icon(ChromeIcons.Duplicate, null) },
                onClick = { menu = false; model.act("duplicate", index) }, modifier = Modifier.testTag("xr-slide-duplicate"))
            DropdownMenuItem(text = { Text(actHide) }, leadingIcon = { Icon(if (hidden) ChromeIcons.Visible else ChromeIcons.Hidden, null) },
                onClick = { menu = false; model.act("hide", index, if (hidden) "false" else "true") }, modifier = Modifier.testTag("xr-slide-hide"))
            if (index > 0) {
                DropdownMenuItem(text = { Text(actEarlier) }, leadingIcon = { Icon(ChromeIcons.Backward, null) },
                    onClick = { menu = false; model.act("earlier", index) }, modifier = Modifier.testTag("xr-slide-earlier"))
            }
            if (index < count - 1) {
                DropdownMenuItem(text = { Text(actLater) }, leadingIcon = { Icon(ChromeIcons.Forward, null) },
                    onClick = { menu = false; model.act("later", index) }, modifier = Modifier.testTag("xr-slide-later"))
            }
            if (count > 1) {
                DropdownMenuItem(
                    text = { Text(actDelete, color = MaterialTheme.colorScheme.error) },
                    leadingIcon = { Icon(ChromeIcons.Delete, null, tint = MaterialTheme.colorScheme.error) },
                    onClick = { menu = false; model.act("delete", index) }, modifier = Modifier.testTag("xr-slide-delete"),
                )
            }
        }
    }
}

/** The dashed '+' at the end of the strip: opens the layout picker. */
@Composable
private fun AddSlideTile(onClick: () -> Unit) {
    val dash = MaterialTheme.colorScheme.outline
    val label = stringResource(R.string.xrc_new_slide)
    Box(
        Modifier
            .size(54.dp)
            .clip(RoundedCornerShape(5.dp))
            .clickable(role = Role.Button, onClick = onClick)
            .drawBehind {
                drawRoundRect(
                    color = dash,
                    cornerRadius = CornerRadius(5.dp.toPx()),
                    style = Stroke(width = 1.5.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 3.dp.toPx()))),
                )
            }
            .semantics { contentDescription = label }
            .testTag("xr-slide-add"),
        contentAlignment = Alignment.Center,
    ) {
        Icon(ChromeIcons.Add, null, tint = MaterialTheme.colorScheme.primary)
    }
}

/**
 * The native layout picker of the '+' tile: the editor's own layouts with their pictures; a tap adds a slide with that
 * layout after the current one. While the layouts load (or when there are none) one "New slide" button adds a slide
 * with the editor's own choice.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun LayoutPicker(session: EditorChromeSession) {
    val model = session.slides
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = false)
    LaunchedEffect(Unit) { model.loadLayouts() }
    val close = { session.layoutsShown = false }
    ModalBottomSheet(onDismissRequest = close, sheetState = sheet, dragHandle = { ChromeDragHandle() }, modifier = Modifier.testTag("xr-slide-layouts")) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp).navigationBarsPadding()) {
            Text(stringResource(R.string.xrc_choose_layout), style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(bottom = 12.dp))
            if (model.layouts.isEmpty()) {
                Button(
                    onClick = { model.act("add", model.current); close() },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp).testTag("xr-slide-layout-default"),
                    shape = RoundedCornerShape(12.dp),
                ) {
                    Icon(ChromeIcons.Add, null)
                    Text(stringResource(R.string.xrc_new_slide), modifier = Modifier.padding(start = 8.dp))
                }
                Spacer(Modifier.height(16.dp))
            } else {
                val newSlide = stringResource(R.string.xrc_new_slide)
                LazyVerticalGrid(
                    columns = GridCells.Adaptive(minSize = 140.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                    contentPadding = PaddingValues(bottom = 16.dp),
                    modifier = Modifier.heightIn(max = 520.dp),
                ) {
                    itemsIndexed(model.layouts) { _, l ->
                        val title = l.title.ifEmpty { newSlide }
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier
                                .clickable(role = Role.Button) {
                                    model.act("add", model.current, l.index?.toString() ?: "undefined")
                                    close()
                                }
                                .semantics { contentDescription = title }
                                .testTag("xr-slide-layout-${l.id}"),
                        ) {
                            Box(
                                Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(RoundedCornerShape(8.dp)).background(Color.White)
                                    .border(0.5.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(8.dp)),
                            ) {
                                l.image?.let { Image(it, null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize()) }
                            }
                            Text(title, style = MaterialTheme.typography.bodySmall, maxLines = 2, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 6.dp))
                        }
                    }
                }
            }
        }
    }
}

/**
 * Present: full screen over the editor's own slide show (system bars hidden). Tap or swipe forward = next, swipe back
 * = previous, double tap, ✕ or Back = end. Forward is against the reading direction (left in English, right in
 * Arabic). TalkBack: the show's actions step through the slides. Orientation is never forced: in portrait a one-time
 * hint says to rotate.
 */
@Composable
internal fun PresentOverlay(session: EditorChromeSession, state: EditorState) {
    val model = session.slides
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val view = LocalView.current
    val context = LocalContext.current
    DisposableEffect(Unit) {
        val window = context.findActivity()?.window
        val insets = window?.let { WindowCompat.getInsetsController(it, view) }
        insets?.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        insets?.hide(WindowInsetsCompat.Type.systemBars())
        onDispose { insets?.show(WindowInsetsCompat.Type.systemBars()) }
    }
    BackHandler { model.present("end") }
    val portrait = LocalConfiguration.current.orientation == Configuration.ORIENTATION_PORTRAIT
    var hint by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        val prefs = context.getSharedPreferences(ReadingMemory.PREFS, Context.MODE_PRIVATE)
        if (portrait && !prefs.getBoolean("present_rotate_hint_shown", false)) {
            prefs.edit().putBoolean("present_rotate_hint_shown", true).apply()
            hint = true
            delay(3000)
            hint = false
        }
    }
    val show = stringResource(R.string.xrc_slide_show)
    val slideN = stringResource(R.string.xrc_slide_n, (state.showSlide + 1).toString())
    val next = stringResource(R.string.xrc_move_later)
    val prev = stringResource(R.string.xrc_move_earlier)
    val endLabel = stringResource(R.string.xrc_end_show)
    Box(Modifier.fillMaxSize().testTag("xr-present")) {
        Box(
            Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.001f))
                .pointerInput(rtl) {
                    detectTapGestures(onDoubleTap = { model.present("end") }, onTap = { model.present("next") })
                }
                .pointerInput(rtl) {
                    var dx = 0f
                    detectHorizontalDragGestures(
                        onDragStart = { dx = 0f },
                        onDragEnd = {
                            if (abs(dx) > 24.dp.toPx()) {
                                val forward = if (rtl) dx > 0 else dx < 0
                                model.present(if (forward) "next" else "prev")
                            }
                        },
                    ) { _, amount -> dx += amount }
                }
                .semantics {
                    contentDescription = show
                    stateDescription = slideN
                    customActions = listOf(
                        CustomAccessibilityAction(next) { model.present("next"); true },
                        CustomAccessibilityAction(prev) { model.present("prev"); true },
                        CustomAccessibilityAction(endLabel) { model.present("end"); true },
                    )
                }
                .testTag("xr-present-overlay"),
        )
        Box(
            Modifier
                .align(Alignment.TopEnd)
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .padding(12.dp)
                .size(48.dp)
                .clip(CircleShape)
                .background(Color.Black.copy(alpha = 0.55f))
                .clickable(role = Role.Button) { model.present("end") }
                .semantics { contentDescription = endLabel }
                .testTag("xr-present-end"),
            contentAlignment = Alignment.Center,
        ) {
            Icon(ChromeIcons.Close, null, tint = Color.White)
        }
        if (hint) {
            Text(
                stringResource(R.string.xrc_rotate_hint),
                color = Color.White,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .windowInsetsPadding(WindowInsets.safeDrawing)
                    .padding(bottom = 40.dp)
                    .clip(RoundedCornerShape(18.dp))
                    .background(Color.Black.copy(alpha = 0.65f))
                    .padding(horizontal = 18.dp, vertical = 8.dp)
                    .testTag("xr-present-rotate-hint"),
            )
        }
    }
}

internal fun Context.findActivity(): Activity? {
    var c: Context? = this
    while (c is ContextWrapper) {
        if (c is Activity) return c
        c = c.baseContext
    }
    return null
}
