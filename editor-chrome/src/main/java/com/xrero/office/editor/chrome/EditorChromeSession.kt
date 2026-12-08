package com.xrero.office.editor.chrome

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import com.xrero.office.editor.chrome.bridge.CopyNoticeText
import com.xrero.office.editor.chrome.bridge.EditorBridge
import com.xrero.office.editor.chrome.bridge.EditorEvent
import com.xrero.office.editor.chrome.bridge.MiniJson
import com.xrero.office.editor.chrome.bridge.SaveOutcome
import com.xrero.office.editor.chrome.ui.AndroidChromeClipboard
import com.xrero.office.editor.chrome.ui.ChromeClipboard
import com.xrero.office.editor.chrome.ui.EditMenuRequest
import com.xrero.office.editor.chrome.pdf.PdfToolModel
import com.xrero.office.editor.chrome.pdf.SignatureStore
import com.xrero.office.editor.chrome.slides.SlidesModel
import java.io.File

/**
 * Everything the native chrome of ONE open document holds: the bridge, the hook calls, and the small models of the
 * top bar, ⋮ menu, reading view, slides, PDF bar and the sheets / dialogs that are up. Created once per editor with
 * [rememberEditorChromeSession]; [EditorChrome] draws it.
 *
 * Every editor event goes through [onEvent] (O(1) per event: log lines arrive while typing).
 */
class EditorChromeSession(
    val bridge: EditorBridge,
    val kind: DocKind,
    fileName: String,
    /** "en" | "ar": the app language the chrome (and the editor page) is in. */
    val lang: String,
    val reading: ReadingModel,
    /** Per-file reading memory (null in tests that do not need it). */
    val readingMemory: ReadingMemory?,
    /** The file's id for [readingMemory] (its content URI); null for none. */
    val fileId: String?,
    val pdfModel: PdfToolModel,
    /** The spreadsheet formula key row above the keyboard (iOS: behind a flag, default OFF until its device gate). */
    val formulaKeyRow: Boolean = false,
    /** `cacheDir/xr-export`, where the engine writes Export / Save As copies: the only folder 'export' may name. */
    val exportDir: File? = null,
) {
    val controller = EditorChromeController(bridge)
    val barStatus = EditorBarStatus()
    val menu = DocumentMenuModel()
    val slides = SlidesModel(controller)

    /** The open file's name with its extension (a Rename / Move changes it; the page learns it through __xrRename). */
    var fileName by mutableStateOf(fileName)
        internal set

    val ar: Boolean get() = lang == "ar"

    // sheets and dialogs that are up
    var formatShown by mutableStateOf(false)
    var renaming by mutableStateOf(false)
    var pendingLanguage by mutableStateOf<String?>(null)
    var saveAsFormats by mutableStateOf<List<String>>(emptyList())
    var goToPageShown by mutableStateOf(false)
    var sumSheetShown by mutableStateOf(false)
    var layoutsShown by mutableStateOf(false)
    var signatureShown by mutableStateOf(false)
    /** A short notice for the snackbar (export failed, copy saved ...), consumed by the scaffold. */
    var notice by mutableStateOf<String?>(null)
    /** The snackbar's test tag: "xr-recovered" for the recovery notice, "xr-toast" otherwise. */
    var noticeTag by mutableStateOf("xr-toast")
        private set
    /** The selection toolbar's place, from the editor's 'editmenu' command (null = closed). */
    var editMenu by mutableStateOf<EditMenuRequest?>(null)
    /** The system clipboard (set by rememberEditorChromeSession; a fake in tests). */
    var clipboard: ChromeClipboard? = null
    /** An alert with an OK button (rename failed ...). */
    var alert by mutableStateOf<String?>(null)
    /** The page ended twice within a minute (engine "too-large"): Share / Back instead of a reload loop. */
    var tooLarge by mutableStateOf(false)

    /** A rename / move waiting for the save being written (the file is never moved from under a write). */
    private var afterSaveOp: (() -> Unit)? = null
    private val main = Handler(Looper.getMainLooper())

    /** The app around the chrome, for the page's own commands ([hostCommand]); kept by [EditorChrome] while it is up. */
    internal var host: EditorChromeHost? = null

    /** One editor event: status line, ⋮ menu, reading view, Save As, export failure, then the page's own commands. */
    fun onEvent(e: EditorEvent, strings: (Int) -> String) {
        barStatus.note(e.cmd, e.param)
        menu.note(e.cmd, e.param)
        val waiting = afterSaveOp
        if (!barStatus.saving && waiting != null) {
            afterSaveOp = null
            main.post { waiting() }                      // not inside this event's handling
        }
        when (e.cmd) {
            "ready" -> {
                tooLarge = false                        // the editor came back after all (e.g. reopened in the other language)
                reading.apply(controller)               // the page (also a reloaded one) takes the current mode
            }
            "saveas" -> saveAsFormats = e.param.split(',').map { it.trim() }.filter { it.isNotEmpty() }
            "export-failed" -> notify(strings(R.string.xrc_export_failed))
            "paste-failed" -> notify(strings(R.string.xrc_cannot_paste))
            "pdf-placed" -> pdfModel.placing = null
            "recovered" -> notify(strings(if (e.param == "edited") R.string.xrc_recovered_edited else R.string.xrc_recovered), "xr-recovered")
            "too-large" -> tooLarge = true
            "editmenu" -> editMenu = EditMenuRequest.parse(e.param)
            "copied" -> copied(e.param)
            "paste" -> paste { notify(strings(R.string.xrc_cannot_paste)) }
        }
        host?.let { hostCommand(e, it) }
    }

    /**
     * The page's own commands that need the app, routed exactly as iOS `EditorScreen.handle`: File ▸ Close and the
     * folder button ('close'), its header's Share and EN / AR ('xrero:share', 'xrero:lang:<code>') and account entries
     * ('xrero:account', 'xrero:signin', 'xrero:signout'), the first edit ('modified' 1) and an exported copy ('export').
     * O(1) for every other event (log lines arrive while typing).
     */
    internal fun hostCommand(e: EditorEvent, host: EditorChromeHost) {
        val cmd = e.cmd
        when {
            cmd == "modified" -> if (e.param == "1") host.onFirstEdit()
            cmd == "close" -> close { host.leave() }
            cmd == "xrero:account" || cmd == "xrero:signin" -> host.openAccount()
            cmd == "xrero:signout" -> host.signOut()
            cmd == "export" -> {
                // only the bridge's own Save As / Export copies: a path outside xr-export never reaches the share sheet
                val file = exportDir?.let { ExportFiles.confined(e.param, it) }
                if (file != null) host.shareExport(file) else controller.log("export: refused, not a copy in xr-export")
            }
            cmd == "xrero:share" -> bridge.requestSave { host.shareDocument() }
            cmd.startsWith("xrero:lang:") -> {
                val target = if (cmd.removePrefix("xrero:lang:") == "ar") "ar" else "en"
                if (target != lang) switchLanguage(target, host)
            }
        }
    }

    /**
     * The page reopens in [target]: save, then the host sets the per-app language and reloads (iOS `xrero:lang:`).
     * The reload drops the page, so it happens only once the save ended well (else the save problem dialog).
     */
    fun switchLanguage(target: String, host: EditorChromeHost) {
        saveThen(onlyIfModified = false) {
            barStatus.reopening()
            host.switchLanguage(target)
        }
    }

    fun notify(text: String, tag: String = "xr-toast") {
        noticeTag = tag
        notice = text
    }

    /**
     * After Copy / Cut (xr-host.js 'copied'): the WebView normally wrote the clipboard itself; when it could not
     * (ok == false) the plain text goes there from here, so the copy still reaches other apps and Paste.
     */
    private fun copied(json: String) {
        val o = MiniJson.obj(json) ?: return
        val ok = o["ok"] == true
        val text = (o["text"] as? String).orEmpty()
        if (!ok && text.isNotEmpty()) clipboard?.setText(text)
        controller.log("copy: " + if (ok) "clipboard written by the editor" else if (text.isEmpty()) "nothing selected" else "plain text written by the app")
    }

    /**
     * Paste (the ribbon's Paste, the toolbar's Paste): the clipboard is read here, on the user's own tap only, and
     * handed to the editor (__xrPaste): Xrero's own copy goes back with full formatting, anything else as plain text.
     */
    fun paste(failed: () -> Unit) {
        val text = clipboard?.text()
        if (text.isNullOrEmpty()) { controller.log("paste: empty"); failed(); return }
        bridge.call("return window.__xrPaste ? __xrPaste(${EditorChromeController.q(text)}) : 'no editor';") { r ->
            controller.log("paste: " + r.text)
            if (r.text != "internal" && r.text != "text") failed()
        }
    }

    /** One selection-toolbar tap: one call into the editor (Paste: the clipboard read on this tap). */
    fun editMenuAction(action: String, failedPaste: () -> Unit = {}) {
        editMenu = null
        if (action == "paste") { paste(failedPaste); return }
        controller.editMenu(action) { r -> controller.log("edit menu: $action -> " + r.text) }
    }

    /** Runs [op] now, or once the save in progress has ended. */
    fun afterSave(op: () -> Unit) {
        if (barStatus.saving) afterSaveOp = op else op()
    }

    /** The software keyboard is on screen (kept by EditorChrome from WindowInsets.ime). */
    var imeVisible = false
    /** The keyboard was up when the Aa sheet opened: closing it gives the keyboard back (iOS M14 rule). */
    private var formatHadKeyboard = false

    /** Aa: commits a word still being composed, THEN opens the sheet with the keyboard down (iOS showFormat). */
    fun showFormat() {
        if (formatShown) return
        val keyboard = imeVisible
        controller.endComposition { r ->
            controller.log("format sheet: open (keyboard ${if (keyboard) "up" else "down"}, engine composition: ${r.text})")
            formatHadKeyboard = keyboard
            bridge.hideKeyboard()
            formatShown = true
        }
    }

    /**
     * The sheet closed. `restore` (Done / swipe / tap outside) gives the keyboard and caret back when they were up
     * at opening; false (table, page break, photo, All tools) keeps it down - the next thing takes the screen.
     */
    fun closeFormat(restore: Boolean) {
        if (!formatShown) return
        formatShown = false
        if (restore && formatHadKeyboard) bridge.focusEditor()
        controller.log("format sheet: closed (keyboard ${if (restore && formatHadKeyboard) "back" else "stays down"})")
        formatHadKeyboard = false
    }

    /**
     * Back (and the page's File ▸ Close): save when something changed, then leave - ONLY when the document on disk
     * holds what the editor holds ([SaveOutcome.safe]). A failed save keeps the editor (and the WebView with the edits)
     * open and shows [saveProblem] "Couldn't save": Try again / Share a copy / Leave without saving. A save that has not
     * answered after [CLOSE_WAIT_MS] shows "Still saving": Keep waiting / Share a copy / Leave now; a slow save that
     * then succeeds still leaves, as the user asked. A save that went to a COPY ([SaveOutcome.SavedElsewhere]) says so
     * in [copyNotice] before the editor goes: a snackbar would go away with the screen.
     */
    fun close(leave: () -> Unit) {
        // F-011 diagnostics: who asked to close (Back, the page's own close, a waiting document) - in the editor log
        // (Compose's own key / click frames too: run 47643565157 showed a close from a key event that was not Back)
        controller.log("close requested (t=${SystemClock.elapsedRealtime()}): " + Throwable().stackTrace.drop(1)
            .filter {
                it.className.startsWith("com.xrero") || it.className.startsWith("androidx.activity") ||
                    it.className.startsWith("androidx.compose.foundation") || it.className.startsWith("androidx.compose.ui.input.key")
            }
            .take(14).joinToString(" < ") { "${it.className.substringAfterLast('.')}.${it.methodName}:${it.lineNumber}" })
        if (copyNotice != null) { acknowledgeCopy(showInFiles = false); return }   // Back over the notice = OK
        if (closing) {
            // Back again while the save runs: one close at a time; after "Keep waiting" Back asks again at once
            if (keptWaiting && saveProblem == null) saveProblem = SaveProblem(failed = null)
            return
        }
        reading.remember(readingMemory, fileId)
        if (tooLarge) { leave(); return }                    // the page is gone: nothing more can be saved
        saveThen(onlyIfModified = true, leave)
    }

    /** Saves, then runs [leave] - only when the save ended well; otherwise [saveProblem] keeps the editor open. */
    private fun saveThen(onlyIfModified: Boolean, leave: () -> Unit) {
        if (closing) return
        closing = true
        keptWaiting = false
        saveProblem = null
        leaveAction = leave
        lastOnlyIfModified = onlyIfModified
        val attempt = ++closeAttempt
        armSlowSave(attempt)
        bridge.requestSave(onlyIfModified) { outcome ->
            if (attempt != closeAttempt) return@requestSave   // the user chose something else meanwhile
            disarmSlowSave()                                   // the save answered: no "Still saving" any more
            closing = false
            keptWaiting = false
            if (outcome.safe) {
                saveProblem = null
                val notice = (outcome as? SaveOutcome.SavedElsewhere)?.notice
                if (notice != null) {
                    // the edits are safe, but in a copy - the file the user opened is unchanged: say so first
                    controller.log("close: saved as a copy (${notice.copyName}) - the notice comes before leaving")
                    copyNotice = notice
                    return@requestSave
                }
                leaveAction = null
                leave()
            } else {
                val why = (outcome as? SaveOutcome.Failed)?.reason ?: outcome.toString()
                controller.log("close: the save failed ($why) - the editor stays open")
                saveProblem = SaveProblem(failed = why)
            }
        }
    }

    /**
     * "Still saving" when the save of close [attempt] has not answered after [CLOSE_WAIT_MS]. The check is taken off the
     * main thread's queue as soon as the close ends ([disarmSlowSave]): left there it held this session - and through
     * its bridge the engine and the activity of a CLOSED editor - for 20 s after every Back (stress leaks, API 36 run
     * 47776422829: 2-3 closed editor activities alive at every sample).
     */
    private fun armSlowSave(attempt: Int) {
        disarmSlowSave()
        val check = Runnable {
            slowSave = null
            if (closing && attempt == closeAttempt && saveProblem == null) {
                controller.log("close: no answer from the save after ${CLOSE_WAIT_MS / 1000} s - the editor stays open")
                saveProblem = SaveProblem(failed = null)
            }
        }
        slowSave = check
        main.postDelayed(check, CLOSE_WAIT_MS)
    }

    /** The close in progress ended (the save answered, or the user chose): its "Still saving" check goes. */
    private fun disarmSlowSave() {
        slowSave?.let { main.removeCallbacks(it) }
        slowSave = null
    }

    /** The save problem dialog's Try again (a failed save): the same close, saved again. */
    fun retryClose() {
        val leave = leaveAction ?: return
        saveProblem = null
        closing = false
        closeAttempt++
        saveThen(lastOnlyIfModified, leave)
    }

    /**
     * "Still saving" ▸ Keep waiting: the dialog closes, the save goes on, and the editor still leaves when it ends well
     * (a failure then shows "Couldn't save"). Asks again after another [CLOSE_WAIT_MS], or at once on the next Back.
     */
    fun keepWaiting() {
        if (!closing) { saveProblem = null; return }          // the answer came meanwhile
        saveProblem = null
        keptWaiting = true
        controller.log("close: keep waiting for the save")
        armSlowSave(closeAttempt)
    }

    /**
     * The save problem dialog's Share a copy: the editor converts what is on screen into a copy in xr-export (Export ▸
     * in the document's own format) and the share sheet offers it ('export' -> host.shareExport). Null for PDF: x2t
     * writes no PDF copy (the dialog then shows no such button).
     */
    val copyFormat: String? get() = kind.exportFormats.firstOrNull()

    fun shareCopyAfterFailedSave() {
        val ext = copyFormat ?: return
        disarmSlowSave()
        saveProblem = null
        closing = false
        keptWaiting = false
        closeAttempt++
        controller.export(ext)
    }

    /**
     * The save problem dialog's Leave without saving (a failed save: the edits are dropped) or Leave now (a slow save:
     * it goes on - the engine keeps the page until it ends). The user's own choice either way.
     */
    fun leaveWithoutSaving() {
        val leave = leaveAction
        val stillSaving = saveProblem?.failed == null && closing
        disarmSlowSave()
        saveProblem = null
        closing = false
        keptWaiting = false
        closeAttempt++
        leaveAction = null
        controller.log(if (stillSaving) "close: left while the save still runs (the user's choice)" else "close: left without saving (the user's choice)")
        leave?.invoke()
    }

    /** The dialog was dismissed: the editor stays open, nothing more happens until the next Back. */
    fun dismissSaveProblem() {
        disarmSlowSave()
        saveProblem = null
        closing = false
        keptWaiting = false
        closeAttempt++
    }

    /**
     * The copy notice was read: OK (or Back), or Show in Files (the system Files app at "Xrero Office", where the copy
     * is) - then the editor leaves, as the user asked when the save started.
     */
    fun acknowledgeCopy(showInFiles: Boolean) {
        val leave = leaveAction
        copyNotice = null
        leaveAction = null
        if (showInFiles && host?.showInFiles() != true) controller.log("close: no app could show the Xrero Office folder")
        controller.log("close: copy notice read (${if (showInFiles) "Show in Files" else "OK"}) - leaving")
        leave?.invoke()
    }

    /** The close in progress, and the dialog's state (null = no dialog). */
    private var closing = false
    private var closeAttempt = 0
    /** the "Still saving" check of the close in progress, while it is queued ([armSlowSave]) */
    private var slowSave: Runnable? = null
    private var keptWaiting = false
    private var leaveAction: (() -> Unit)? = null
    private var lastOnlyIfModified = true
    var saveProblem by mutableStateOf<SaveProblem?>(null)
        private set

    /** The last save on the way out went to a copy: what the dialog says before leaving (null = no dialog). */
    var copyNotice by mutableStateOf<CopyNoticeText?>(null)
        private set

    /** Back / Close is saving or waiting for the user (a snackbar now would go away with the screen). */
    val leavingInProgress: Boolean get() = closing || copyNotice != null || saveProblem != null

    /** Edit / Done. */
    fun toggleReading() = reading.toggle(controller, readingMemory, fileId)

    /** The host renamed or moved the file to [newFileName]: the chrome and the page follow. */
    fun fileRenamed(newFileName: String) {
        fileName = newFileName
        controller.rename(newFileName) { r -> controller.log("rename in the editor: " + r.text) }
    }

    /**
     * Plan C1, for the IME layer (feat/ime): the keyboard language changed while the editor holds the keyboard. Only
     * in Word, only once the page is ready, never while a word is being composed; then ONE bridge call, which changes
     * the paragraph at the caret only when it is empty (__xrKbDirection). [setting] = "Match paragraph direction to
     * keyboard" (null = unset: on in Arabic, off in English).
     */
    fun keyboardLanguageChanged(languageTag: String?, composing: Boolean, setting: Boolean? = null) {
        if (kind != DocKind.WORD || !barStatus.ready || reading.reading) return
        if (!KeyboardDirection.enabled(lang, setting)) return
        if (composing) { controller.log("keyboard direction: skip (composing)"); return }
        val rtl = KeyboardDirection.rightToLeft(languageTag)
        if (rtl == null) { controller.log("keyboard direction ${languageTag ?: "none"}: no text language"); return }
        controller.keyboardDirection(rtl) { r ->
            controller.log("keyboard direction $languageTag -> ${if (rtl) "rtl" else "ltr"}: " + r.text)
        }
    }

    /** Document info: opens the sheet and stops a count that never ends after 15 s. */
    fun showInfo() {
        val request = menu.showInfo(controller)
        main.postDelayed({ menu.stopCounting(request) }, 15_000)
    }

    companion object {
        /** How long Back waits for the save before it says so (the editor stays open either way). */
        const val CLOSE_WAIT_MS = 20_000L
    }
}

/** Leaving the editor could not save: [failed] = the reason, or null when the save has not answered yet. */
data class SaveProblem(val failed: String?)

/**
 * The session for one open document, kept across recompositions and configuration changes of the composable
 * (the editor activity declares configChanges, so rotation / dark mode do not recreate it).
 */
@Composable
fun rememberEditorChromeSession(
    bridge: EditorBridge,
    kind: DocKind,
    fileName: String,
    lang: String,
    reading: ReadingModel = ReadingModel.OFF,
    fileId: String? = null,
    formulaKeyRow: Boolean = false,
): EditorChromeSession {
    val context = LocalContext.current
    // a new session for another bridge, kind or language (a language switch reloads the editor page)
    val session = remember(bridge, kind, lang) {
        EditorChromeSession(
            bridge = bridge, kind = kind, fileName = fileName, lang = lang, reading = reading,
            readingMemory = ReadingMemory(context), fileId = fileId,
            pdfModel = PdfToolModel(
                context.getSharedPreferences(ReadingMemory.PREFS, Context.MODE_PRIVATE),
                // "My signature": app-private no-backup storage (never in cloud backup or device transfer)
                SignatureStore(context.noBackupFilesDir),
            ),
            formulaKeyRow = formulaKeyRow,
            exportDir = File(context.cacheDir, "xr-export"),     // the engine's Export / Save As copies (EditorEngine.export)
        ).also { it.clipboard = AndroidChromeClipboard(context) }
    }
    val res = LocalResources.current
    LaunchedEffect(session) {
        session.bridge.events.collect { e -> session.onEvent(e) { id -> res.getString(id) } }
    }
    return session
}
