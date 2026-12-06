package com.xrero.office.editor.chrome.bridge

import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * The one way the native editor chrome (top bar, ⋮ menu, Aa sheet, sheet / slides / PDF bars, reading view) talks
 * to the web editor. Implemented by the engine (feat/engine: WebView + xr-bridge-android.js); the tests' fake,
 * `com.xrero.office.editor.chrome.testing.FakeEditorBridge`, lives in src/test (never in the app).
 *
 * It mirrors iOS `EditorController` / `EditorWebView.Coordinator` (app/XreroOffice/Editor/EditorWebView.swift):
 *  - [call] runs a JavaScript FUNCTION BODY inside the editor's IFRAME realm (where `window.__xrApi`, `Asc.editor` and
 *    the `__xr*` hooks of web/xr-host.js live), exactly like iOS `Coordinator.call`:
 *    `(function(){var f=document.querySelector('iframe');var w=f&&f.contentWindow;...new w.Function(body).call(w)})()`.
 *    The chrome only ever calls it on a tap (never per keystroke).
 *  - [state] is the coalesced `state` diff of xr-host.js ("hub"), applied with [EditorState.applyDiff].
 *  - [events] are every other `ui` command and `log` line the editor posts (ready, saved, exporting, docinfo, ...).
 *
 * Threading: [call]'s `done` and every emission must arrive on the MAIN thread.
 */
interface EditorBridge {
    /** The editor's live state (undo / redo, modified / saved, format at the caret, cell, slides, pages ...). */
    val state: StateFlow<EditorState>

    /**
     * Commands from the editor page, as on iOS `parent.onCommand(cmd, param)`: "ready", "saved", "modified",
     * "exporting", "export", "export-failed", "docinfo", "saveas", "recovered", "too-large", "paste-failed",
     * "pdf-placed", "close", the header's "xrero:share" / "xrero:lang:<code>" / "xrero:account" / "xrero:signin" /
     * "xrero:signout", and `EditorEvent("log", line)` for every log line. NOT the "state" command (that one feeds
     * [state]).
     */
    val events: SharedFlow<EditorEvent>

    /**
     * Runs [body] - the body of a JavaScript function, ending in `return <value>` when a result is wanted - in the
     * editor iframe's realm. [done] gets the value (String, Number, Boolean, List, Map or null) or an error text:
     * "no editor", "no editor frame", "error: <JS exception>", "js error: <WebView>". Main thread.
     */
    fun call(body: String, done: ((CallResult) -> Unit)? = null)

    /**
     * The PDF bar's picture (signature, check mark, cross, date): the answer to the editor's NEXT image-picker request
     * ("pick" message, iOS `PDFStagedPick`), taken once and dropped after 10 s so a later Insert > Image of the user's
     * own shows the system photo picker again.
     */
    fun stagePick(name: String, bytes: ByteArray)

    /** Drops a picture staged with [stagePick] that was not taken (the placing call failed). */
    fun clearStagedPick()

    /** Takes the software keyboard down; the engine keeps its caret (iOS `hideKeyboard`). */
    fun hideKeyboard()

    /** Gives the keyboard and focus back to the editor's input (after the Aa sheet closes). */
    fun focusEditor()

    /**
     * The shell's save entry point (iOS `requestSave`): engine -> x2t -> file. `onlyIfModified` skips an unchanged
     * document. [done] runs once, with how it ended: [SaveOutcome.Saved] when the file is written and read back,
     * [SaveOutcome.SavedElsewhere] when the bytes went to a copy in "Xrero Office" instead (the original refused the
     * write), [SaveOutcome.Unmodified] at once when there was nothing to save, [SaveOutcome.Failed] when the converter
     * or the write failed (the edits are still only in the editor), [SaveOutcome.NoEditor] when no editor page is up.
     */
    fun requestSave(onlyIfModified: Boolean = false, done: ((SaveOutcome) -> Unit)? = null)

    /** Types [text] through the keyboard path (the formula key row with no cell open: it starts an edit). */
    fun typeText(text: String)
}

/** One answer from [EditorBridge.call]. */
data class CallResult(val value: Any?, val error: String? = null) {
    /** The answer as text, the way the iOS code logs it: the string value, else the error, else "?". */
    val text: String get() = (value as? String) ?: error ?: value?.toString() ?: "?"
    val ok: Boolean get() = value == "ok"

    companion object {
        val OK = CallResult("ok")
        fun error(e: String) = CallResult(null, e)
    }
}

/** How one [EditorBridge.requestSave] ended. */
sealed interface SaveOutcome {
    /** Written to the document's file and read back. */
    data object Saved : SaveOutcome

    /**
     * Written and read back - but into a COPY in the "Xrero Office" folder, not the file that was opened (another app's
     * file refused the write, or a read-only source). The edits are safe; the file the user opened is unchanged.
     * [notice] is what the user must be told before the editor goes away (null = told already, once per document).
     */
    data class SavedElsewhere(val notice: CopyNoticeText?) : SaveOutcome

    /** Nothing had changed since the last save: nothing was written. */
    data object Unmodified : SaveOutcome

    /** The converter or the write failed: the edits are only in the editor (it must stay open). */
    data class Failed(val reason: String) : SaveOutcome

    /** No editor page is up (it is still opening, or it ended): there is nothing that could be saved. */
    data object NoEditor : SaveOutcome

    /** The document on disk holds what the editor holds (for [SavedElsewhere]: its copy does): leaving loses nothing. */
    val safe: Boolean get() = this == Saved || this == Unmodified || this == NoEditor || this is SavedElsewhere
}

/** "Your edits are in a copy": [title] and [detail] in the app language, [copyName] the copy's file name. */
data class CopyNoticeText(val title: String, val detail: String, val copyName: String)

/** One command or log line from the editor page. */
data class EditorEvent(val cmd: String, val param: String = "")
