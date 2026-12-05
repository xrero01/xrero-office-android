package com.xrero.office.editor.chrome

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import com.xrero.office.editor.chrome.bridge.EditorBridge
import com.xrero.office.editor.chrome.bridge.EditorEvent
import com.xrero.office.editor.chrome.pdf.PdfToolModel
import com.xrero.office.editor.chrome.slides.SlidesModel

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
    /** An alert with an OK button (rename failed ...). */
    var alert by mutableStateOf<String?>(null)

    /** A rename / move waiting for the save being written (the file is never moved from under a write). */
    private var afterSaveOp: (() -> Unit)? = null
    private val main = Handler(Looper.getMainLooper())

    /** One editor event: status line, ⋮ menu, reading view, Save As, export failure. */
    fun onEvent(e: EditorEvent, strings: (Int) -> String) {
        barStatus.note(e.cmd, e.param)
        menu.note(e.cmd, e.param)
        val waiting = afterSaveOp
        if (!barStatus.saving && waiting != null) {
            afterSaveOp = null
            main.post { waiting() }                      // not inside this event's handling
        }
        when (e.cmd) {
            "ready" -> reading.apply(controller)        // the page (also a reloaded one) takes the current mode
            "saveas" -> saveAsFormats = e.param.split(',').map { it.trim() }.filter { it.isNotEmpty() }
            "export-failed" -> notice = strings(R.string.xrc_export_failed)
            "pdf-placed" -> pdfModel.placing = null
        }
    }

    /** Runs [op] now, or once the save in progress has ended. */
    fun afterSave(op: () -> Unit) {
        if (barStatus.saving) afterSaveOp = op else op()
    }

    /** Aa: commits a word still being composed, THEN opens the sheet with the keyboard down (iOS showFormat). */
    fun showFormat() {
        if (formatShown) return
        controller.endComposition { r ->
            controller.log("format sheet: open (engine composition: ${r.text})")
            bridge.hideKeyboard()
            formatShown = true
        }
    }

    /** The sheet closed: `restore` gives the keyboard and caret back (Done / swipe), false keeps it down. */
    fun closeFormat(restore: Boolean) {
        if (!formatShown) return
        formatShown = false
        if (restore) bridge.focusEditor()
    }

    /** Back: save when something changed, then leave - after 10 s at the latest (a stuck save never traps the user). */
    fun close(leave: () -> Unit) {
        reading.remember(readingMemory, fileId)
        var finished = false
        val finish = { if (!finished) { finished = true; leave() } }
        bridge.requestSave(onlyIfModified = true) { finish() }
        main.postDelayed({ finish() }, 10_000)
    }

    /** Edit / Done. */
    fun toggleReading() = reading.toggle(controller, readingMemory, fileId)

    /** The host renamed or moved the file to [newFileName]: the chrome and the page follow. */
    fun fileRenamed(newFileName: String) {
        fileName = newFileName
        controller.rename(newFileName) { r -> controller.log("rename in the editor: " + r.text) }
    }

    /** Document info: opens the sheet and stops a count that never ends after 15 s. */
    fun showInfo() {
        val request = menu.showInfo(controller)
        main.postDelayed({ menu.stopCounting(request) }, 15_000)
    }
}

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
    val session = remember(bridge) {
        EditorChromeSession(
            bridge = bridge, kind = kind, fileName = fileName, lang = lang, reading = reading,
            readingMemory = ReadingMemory(context), fileId = fileId,
            pdfModel = PdfToolModel(context.getSharedPreferences(ReadingMemory.PREFS, Context.MODE_PRIVATE)),
            formulaKeyRow = formulaKeyRow,
        )
    }
    val res = LocalResources.current
    LaunchedEffect(session) {
        session.bridge.events.collect { e -> session.onEvent(e) { id -> res.getString(id) } }
    }
    return session
}
