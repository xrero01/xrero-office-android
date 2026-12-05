package com.xrero.office.editor.chrome

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.xrero.office.editor.chrome.bridge.EditorState
import com.xrero.office.editor.chrome.bridge.MiniJson
import com.xrero.office.editor.chrome.bridge.asInt

/**
 * What the top bar's second line says, from the editor's own messages (iOS `EditorBarStatus`): "ready", "saved"
 * (the file was really written) and its log lines around a save. O(1) per message: log lines arrive while typing.
 */
class EditorBarStatus {
    /** The document is on screen (false while the editor page opens or reopens). */
    var ready by mutableStateOf(false)
        private set
    /** The engine is writing the file ("save start" log line until "saved" or a failure). */
    var saving by mutableStateOf(false)
        private set
    /** A save of THIS editor page completed: only then may the bar say "Saved". */
    var didSave by mutableStateOf(false)
        private set

    fun note(cmd: String, param: String) {
        when (cmd) {
            "ready", "too-large" -> { put(ready = true); put(saving = false) }
            "saved" -> { put(saving = false); put(didSave = true) }
            "log" -> when {
                param.startsWith("save start") -> put(saving = true)
                param.startsWith("web process ended") -> { put(ready = false); put(saving = false) }
                // a save that ends without writing this file: a failure, or Save As (a copy, not this file)
                saving && (param.startsWith("save failed") || param.startsWith("save:") ||
                    param.startsWith("save as") || param.startsWith("exported copy")) -> put(saving = false)
            }
        }
    }

    /** The editor page is being loaded again (language switch). */
    fun reopening() { put(ready = false); put(saving = false) }

    /** The status line under the file name, or null for none (a document just opened and unchanged). */
    fun line(state: EditorState): StatusLine? = when {
        !ready -> StatusLine.OPENING
        saving -> StatusLine.SAVING
        !state.saved -> StatusLine.EDITED
        didSave -> StatusLine.SAVED
        else -> null
    }

    private fun put(ready: Boolean? = null, saving: Boolean? = null, didSave: Boolean? = null) {
        if (ready != null && this.ready != ready) this.ready = ready
        if (saving != null && this.saving != saving) this.saving = saving
        if (didSave != null && this.didSave != didSave) this.didSave = didSave
    }

    enum class StatusLine { OPENING, SAVING, EDITED, SAVED }
}

/**
 * The ⋮ menu's side state (iOS `DocumentMenuModel`): the Exporting capsule while an export runs and the Document info
 * sheet with the editor's counts. Fed by the editor's events (O(1): they arrive while typing too).
 */
class DocumentMenuModel {
    /** The format being exported, or null. */
    var exporting by mutableStateOf<String?>(null)
        private set
    var infoShown by mutableStateOf(false)
    /** The editor's counts for the info sheet (pages, words, chars, charsSpaces, paragraphs / slides / sheets). */
    var counts by mutableStateOf<Map<String, Int>>(emptyMap())
        private set
    var counting by mutableStateOf(false)
        private set

    private var infoRequest = 0

    fun note(cmd: String, param: String) {
        when (cmd) {
            "exporting" -> if (exporting != param) exporting = param
            "export", "export-failed" -> if (exporting != null) exporting = null
            "docinfo" -> {
                if (!counting) return                 // only the answer to an opening still counting
                val c = LinkedHashMap<String, Int>()
                MiniJson.obj(param)?.forEach { (k, v) -> v.asInt()?.let { if (it >= 0) c[k] = it } }
                counts = c
                counting = false
            }
        }
    }

    /** Export ▸ <format>: one at a time; a tap while one runs is ignored. */
    fun export(ext: String, controller: EditorChromeController) {
        if (exporting != null) return
        exporting = ext
        controller.export(ext) { r -> if (!r.ok) exporting = null }
    }

    /**
     * Document info: the sheet opens at once; the editor's counts follow. Returns this opening's number: the caller
     * schedules [stopCounting] with it after 15 s, so a count that never ends (a huge document) never spins forever.
     */
    fun showInfo(controller: EditorChromeController): Int {
        infoRequest += 1
        val mine = infoRequest
        counts = emptyMap()
        counting = true
        infoShown = true
        controller.docInfo { r -> if (!r.ok && infoRequest == mine) counting = false }
        return mine
    }

    /** The 15 s stop of the opening numbered [request] (a later opening is left alone). */
    fun stopCounting(request: Int) {
        if (infoRequest == request && counting) counting = false
    }
}

/**
 * Read-first opening (iOS `ReadingModel`, plan S2): Word documents and PDFs opened from Recent / Browse / Open-in
 * start in reading state; Edit / Done switches. The mode lives in the editor (__xrReadMode: the engine's own view
 * restriction, no reload); this side holds the button state and remembers the mode per file.
 */
class ReadingModel(
    /** The document has a reading view (the bar shows Edit / Done). */
    val available: Boolean,
    reading: Boolean,
) {
    var reading by mutableStateOf(available && reading)
        private set

    /** How many answers the editor gave to reading switches, and the last one (CI probe). */
    var applied by mutableStateOf(0)
        private set
    var lastAnswer by mutableStateOf("")
        private set

    /** Edit / Done: flips the mode, remembers it for the file and tells the editor. */
    fun toggle(controller: EditorChromeController, memory: ReadingMemory?, fileId: String?) {
        if (!available) return
        reading = !reading
        remember(memory, fileId)
        apply(controller)
    }

    /** Tells the editor the current mode: on each Edit / Done and whenever the page is (re)loaded ("ready"). */
    fun apply(controller: EditorChromeController) {
        if (!available) return
        controller.setReading(reading) { r -> applied += 1; lastAnswer = r.text }
    }

    fun remember(memory: ReadingMemory?, fileId: String?) {
        if (!available || memory == null || fileId == null) return
        memory.set(fileId, reading)
    }

    companion object {
        /** No reading view (spreadsheets, presentations): never reading. */
        val OFF get() = ReadingModel(available = false, reading = false)

        /**
         * How a file opens: new documents and templates for editing; any other Word document / PDF in reading state,
         * unless the setting "Open files in reading view" is off or the file was last left in editing.
         */
        fun forOpening(kind: DocKind, isNew: Boolean, settingOn: Boolean, remembered: Boolean?): ReadingModel {
            if (!kind.hasReadingView) return OFF
            return ReadingModel(available = true, reading = !isNew && settingOn && (remembered ?: true))
        }
    }
}

/**
 * The reading / editing mode each file was last left in (iOS `ReadingMemory`): most recent first, at most 200 files,
 * in this module's own preferences file (never backed up content: file ids only).
 */
class ReadingMemory(private val prefs: SharedPreferences) {
    constructor(context: Context) : this(context.getSharedPreferences(PREFS, Context.MODE_PRIVATE))

    fun reading(fileId: String): Boolean? {
        val list = load()
        return list.firstOrNull { it.first == fileId }?.second
    }

    fun set(fileId: String, reading: Boolean) {
        val list = load().filter { it.first != fileId }.toMutableList()
        list.add(0, fileId to reading)
        val text = list.take(LIMIT).joinToString("\n") { (if (it.second) "1" else "0") + it.first }
        prefs.edit().putString(KEY, text).apply()
    }

    private fun load(): List<Pair<String, Boolean>> =
        (prefs.getString(KEY, "") ?: "").split('\n').filter { it.length > 1 }.map { it.substring(1) to (it[0] == '1') }

    companion object {
        const val PREFS = "xr_editor_chrome"
        private const val KEY = "reading_modes"
        private const val LIMIT = 200
    }
}
