package com.xrero.office.editor.chrome

import android.os.Handler
import android.os.Looper
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsBottomHeight
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.xrero.office.editor.chrome.ui.ChromeAlert
import com.xrero.office.editor.chrome.ui.CopyNoticeDialog
import com.xrero.office.editor.chrome.ui.DocumentInfoSheet
import com.xrero.office.editor.chrome.ui.EditorTopBar
import com.xrero.office.editor.chrome.ui.FormatSheetHost
import com.xrero.office.editor.chrome.ui.GoToPageDialog
import com.xrero.office.editor.chrome.ui.LanguageConfirmDialog
import com.xrero.office.editor.chrome.ui.LayoutPicker
import com.xrero.office.editor.chrome.ui.PageCapsule
import com.xrero.office.editor.chrome.ui.PdfToolBar
import com.xrero.office.editor.chrome.ui.PresentOverlay
import com.xrero.office.editor.chrome.ui.RenameDialog
import com.xrero.office.editor.chrome.ui.SaveAsDialog
import com.xrero.office.editor.chrome.ui.SaveProblemDialog
import com.xrero.office.editor.chrome.ui.SelectionToolbar
import com.xrero.office.editor.chrome.ui.SheetKeyBar
import com.xrero.office.editor.chrome.ui.SlideStrip
import com.xrero.office.editor.chrome.ui.SumCapsule
import com.xrero.office.editor.chrome.ui.SumSheet
import com.xrero.office.editor.chrome.ui.TooLargeScreen

/**
 * The native editor screen around the web editor (plan §9.5 E / E2): one top bar, the editor page, the kind's bottom
 * element (slides strip, PDF bar, formula keys), floating capsules (Exporting, Sum, page), snackbars, and every sheet
 * and dialog of the chrome. Compose owns every control around the page; the engine owns only the canvas.
 *
 * [editor] draws the WebView (feat/engine). It is laid out between the bars and gets every system-bar and IME inset
 * already applied (consumed): it must not add status-bar, navigation-bar or IME padding of its own.
 *
 * Typing safety: the screen reads the state once (collectAsState) and each part reads only its keys; no handler runs
 * per keystroke, every control sends one bridge call on its tap.
 *
 * Back (predictive back): Present ends the show; sheets and dialogs close themselves; otherwise [onBack] runs - by
 * default "save if changed, then leave" (EditorChromeSession.close: it leaves only once the save really ended well,
 * else the save problem dialog keeps the editor open). A host that first closes an open web menu passes its own
 * [onBack] and calls `session.close { host.leave() }` itself.
 *
 * The page's own commands (iOS EditorScreen.handle) reach [host] through [EditorChromeSession.hostCommand] while this
 * screen is up: 'close' saves if changed, then leaves (whatever [onBack] does); 'xrero:share' saves, then shares;
 * 'xrero:lang:<code>' saves, then switches; 'xrero:account' / 'xrero:signin' / 'xrero:signout'; 'modified' 1 is the
 * first edit; 'export' shares a copy only when it lies in cacheDir/xr-export.
 */
@OptIn(ExperimentalLayoutApi::class, ExperimentalComposeUiApi::class)
@Composable
fun EditorChrome(
    session: EditorChromeSession,
    host: EditorChromeHost,
    modifier: Modifier = Modifier,
    onBack: (() -> Unit)? = null,
    editor: @Composable (Modifier) -> Unit,
) {
    val state by session.bridge.state.collectAsState()
    val res = LocalResources.current
    val kind = session.kind
    val reading = session.reading
    val fileOps = host.fileOps
    val back: () -> Unit = onBack ?: { session.close { host.leave() } }
    // the page's own commands that need the app (close, Share, EN / AR, account, first edit, export): session.onEvent
    // hands them to the host on screen (set again only when the session or the host changes, never per keystroke)
    DisposableEffect(session, host) {
        session.host = host
        onDispose { if (session.host === host) session.host = null }
    }

    if (kind == DocKind.SLIDE) {
        LaunchedEffect(session) {
            var old = session.bridge.state.value
            session.bridge.state.collect { new -> if (new != old) { session.slides.onState(old, new); old = new } }
        }
    }
    val presenting = kind == DocKind.SLIDE && session.slides.presenting
    BackHandler(enabled = !presenting) { back() }

    val snack = remember { SnackbarHostState() }
    LaunchedEffect(session.notice) {
        val n = session.notice ?: return@LaunchedEffect
        snack.showSnackbar(n)
        if (session.notice == n) session.notice = null
    }

    BoxWithConstraints(
        modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.surface)
            .semantics { testTagsAsResourceId = true }
            .testTag("xr-editor-chrome"),
    ) {
        val wide = maxWidth >= 600.dp
        val shortHeight = maxHeight < 480.dp
        val imeVisible = WindowInsets.isImeVisible
        val stripVisible = kind == DocKind.SLIDE && !wide && !shortHeight && !presenting && !imeVisible
        LaunchedEffect(kind, wide) { if (kind == DocKind.SLIDE) session.slides.stripOn = !wide }
        LaunchedEffect(imeVisible) {
            session.imeVisible = imeVisible
            session.slides.keyboardUp = imeVisible
        }

        Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))) {
            if (!presenting) {
                EditorTopBar(
                    session = session, state = state, wide = wide, fileOps = fileOps != null,
                    onBack = back,
                    onRename = { session.renaming = true },
                    onDuplicate = { duplicate(session, fileOps, res.getString(R.string.xrc_copy_name, FileNames.baseName(session.fileName)), res::getString) },
                    onMove = { move(session, fileOps) },
                    onShare = { session.bridge.requestSave { host.shareDocument() } },
                    onAccount = { host.openAccount() },
                    onAbout = { host.openAbout() },
                )
            }
            Box(
                Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .clipToBounds()             // the editor never paints over the bars, whatever it lays out
                    .consumeWindowInsets(WindowInsets.safeDrawing.union(WindowInsets.ime)),
            ) {
                editor(Modifier.fillMaxSize())
                session.menu.exporting?.let {
                    Surface(
                        shape = RoundedCornerShape(18.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant),
                        shadowElevation = 3.dp,
                        modifier = Modifier.align(Alignment.TopCenter).padding(top = 8.dp).testTag("xr-exporting"),
                    ) {
                        Text(
                            stringResource(R.string.xrc_exporting), fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(horizontal = 18.dp, vertical = 8.dp),
                        )
                    }
                }
                if (kind == DocKind.CELL && state.math.showsSum) {
                    // above the editor's 50 dp bottom bar (sheet tabs), clear of the toast's place in the centre
                    SumCapsule(
                        state.math, onOpen = { session.sumSheetShown = true },
                        modifier = Modifier.align(Alignment.BottomEnd).padding(end = 12.dp, bottom = 58.dp),
                    )
                }
                if (reading.reading) {
                    PageCapsule(state, onTap = { session.goToPageShown = true }, modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 12.dp))
                }
                SnackbarHost(snack, Modifier.align(Alignment.BottomCenter).padding(bottom = 64.dp)) { data ->
                    Snackbar(data, modifier = Modifier.testTag(session.noticeTag))
                }
                session.editMenu?.let { SelectionToolbar(session, it) }
            }
            val bar = when {
                stripVisible -> 1
                kind == DocKind.PDF && !reading.reading -> 2
                kind == DocKind.CELL && session.formulaKeyRow && imeVisible -> 3
                else -> 0
            }
            Column(Modifier.fillMaxWidth().background(if (bar == 0) MaterialTheme.colorScheme.surface else MaterialTheme.colorScheme.surfaceContainer)) {
                when (bar) {
                    1 -> SlideStrip(session, state)
                    2 -> PdfToolBar(session, host, wide)
                    3 -> SheetKeyBar(session)
                }
                if (!presenting) {
                    Spacer(Modifier.fillMaxWidth().windowInsetsBottomHeight(WindowInsets.navigationBars.union(WindowInsets.ime)))
                }
            }
        }

        if (session.tooLarge) TooLargeScreen(onShare = { host.shareDocument() }, onBack = { host.leave() })
        if (presenting) PresentOverlay(session, state)
        FormatSheetHost(session, state, wide)
        if (session.menu.infoShown) DocumentInfoSheet(session.menu, kind, host.fileInfo(), session.fileName, session.ar)
        if (session.sumSheetShown) SumSheet(session, state.math)
        if (session.layoutsShown) LayoutPicker(session)
        if (session.goToPageShown) {
            GoToPageDialog(state.pages, onGo = { session.controller.goToPage(it) }, onDismiss = { session.goToPageShown = false })
        }
        if (session.renaming) {
            RenameDialog(
                current = FileNames.baseName(session.fileName),
                onRename = { typed ->
                    session.renaming = false
                    commitRename(session, fileOps, typed, res::getString)
                },
                onDismiss = { session.renaming = false },
            )
        }
        session.pendingLanguage?.let { target ->
            LanguageConfirmDialog(
                target = target,
                onConfirm = {
                    session.pendingLanguage = null
                    // the page reopens in the other language: save first, then the host switches and reloads
                    session.switchLanguage(target, host)
                },
                onDismiss = { session.pendingLanguage = null },
            )
        }
        if (session.saveAsFormats.isNotEmpty()) {
            SaveAsDialog(
                session.saveAsFormats,
                onPick = { ext -> session.saveAsFormats = emptyList(); session.controller.answerSaveAs(ext) },
                onCancel = { session.saveAsFormats = emptyList(); session.controller.answerSaveAs("") },
            )
        }
        session.alert?.let { text -> ChromeAlert(text) { session.alert = null } }
        session.saveProblem?.let { problem ->
            SaveProblemDialog(
                problem,
                canShareCopy = session.copyFormat != null,
                onRetry = { session.retryClose() },
                onKeepWaiting = { session.keepWaiting() },
                onShareCopy = { session.shareCopyAfterFailedSave() },
                onLeave = { session.leaveWithoutSaving() },
                // the slow case: dismissing = keep waiting (the save goes on); the failed case: stay, nothing more
                onDismiss = { if (problem.failed == null) session.keepWaiting() else session.dismissSaveProblem() },
            )
        }
        session.copyNotice?.let { notice ->
            CopyNoticeDialog(
                notice,
                onShowInFiles = { session.acknowledgeCopy(showInFiles = true) },
                onOk = { session.acknowledgeCopy(showInFiles = false) },
            )
        }
    }
}

/** Rename: the cleaned name, after the save in progress (the file is never moved from under a write). */
internal fun commitRename(session: EditorChromeSession, ops: FileOps?, typed: String, str: (Int) -> String) {
    ops ?: return
    val ext = FileNames.extension(session.fileName)
    val name = FileNames.clean(typed, ext)
    if (name.isEmpty() || name == FileNames.baseName(session.fileName)) return
    session.afterSave {
        ops.rename(name) { r ->
            when (r) {
                is RenameResult.Renamed -> session.fileRenamed(r.fileName)
                RenameResult.Exists -> session.alert = str(R.string.xrc_rename_exists)
                RenameResult.Failed -> session.alert = str(R.string.xrc_rename_failed)
            }
        }
    }
}

/** Duplicate: what is on screen is saved first, then copied beside the file (the editor stays on the original). */
private fun duplicate(session: EditorChromeSession, ops: FileOps?, copyBase: String, str: (Int) -> String) {
    ops ?: return
    var done = false
    // the save may never answer (the converter stuck): say the copy failed rather than nothing at all
    Handler(Looper.getMainLooper()).postDelayed({
        if (!done) { done = true; session.notice = str(R.string.xrc_copy_failed) }
    }, 45_000)
    session.bridge.requestSave(onlyIfModified = true) {
        if (done) return@requestSave
        done = true
        ops.duplicate(copyBase) { newName ->
            session.notice = if (newName != null) {
                str(R.string.xrc_copy_saved).replace("%1\$s", FileNames.baseName(newName))
            } else {
                str(R.string.xrc_copy_failed)
            }
        }
    }
}

/** Move…: after the save in progress, the system picker moves the file; the page learns the new name. */
private fun move(session: EditorChromeSession, ops: FileOps?) {
    ops ?: return
    session.afterSave {
        session.bridge.requestSave(onlyIfModified = true) {
            ops.move { newName -> if (newName != null) session.fileRenamed(newName) }
        }
    }
}
