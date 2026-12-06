package com.xrero.office.editor.chrome

import com.xrero.office.editor.chrome.bridge.CallResult
import com.xrero.office.editor.chrome.bridge.EditorBridge
import com.xrero.office.editor.chrome.bridge.MiniJson
import java.util.Locale

/**
 * Every call the native chrome makes into the editor, built exactly as the iOS app builds it (EditorWebView.swift
 * `EditorController`, EditorTopBar, DocumentMenu, FormatSheet, SheetControls, SlidesChrome, PDFToolBar, ReadingView)
 * so the SAME hooks of web/xr-host.js answer them: __xrUndo, __xrToggle, __xrStyle, __xrFind, __xrAllTools,
 * __xrSaveAs, __xrExport, __xrDocInfo, __xrRename, __xrCellKey / __xrCellFunc, __xrSlideThumbs / Layouts / Do,
 * __xrPresent, __xrPdfTool / Add / Place, __xrReadMode / __xrReadGoTo, __xrKbDirection, __xrEndComposition,
 * __xrEditMenu.
 *
 * Typing safety: each function is ONE [EditorBridge.call], made on a tap (or a menu pick / keyboard switch), never on
 * the keystroke path. Numbers are always written with [Locale.ROOT] (an Arabic locale would write "6٫0").
 */
class EditorChromeController(val bridge: EditorBridge) {

    /** One line in the editor log (CI reads it). */
    fun log(text: String) {
        bridge.call("if(window.XreroHost)XreroHost.log(${q(text)});return 1;")
    }

    // ---- top bar

    /** Undo / Redo (xr-host.js commits a word still being composed first). */
    fun undo(redo: Boolean, done: ((CallResult) -> Unit)? = null) =
        bridge.call("return window.__xrUndo ? __xrUndo($redo) : 'no editor';", done)

    /**
     * The user's own Save (⋮ > Save): the engine's asc_Save, which moves the engine's save mark so the bar can say
     * Saved; falls back to the shell's save entry point when the engine has none.
     */
    fun userSave() {
        bridge.call("var a=window.__xrApi;if(a&&a.asc_Save){a.asc_Save();return 'ok';}return 'no asc_Save';") { r ->
            log("user save request: " + r.text)
            if (!r.ok) bridge.requestSave()
        }
    }

    // ---- formatting (Aa sheet, edit menu, hardware keys)

    /**
     * One formatting command: [js] runs with `a` = the engine API, then the editor log gets "<source>: <name>" (one
     * line per tap, never per keystroke).
     */
    fun format(source: String, name: String, js: String, done: ((CallResult) -> Unit)? = null) {
        bridge.call(
            "var a=window.__xrApi;if(!a)return 'no editor api';" + js +
                ";if(window.XreroHost)XreroHost.log(${q("$source: $name")});return 'ok';",
            done,
        )
    }

    /**
     * Bold / Italic / Underline flipped from the ENGINE's current value (__xrToggle), so two quick presses never send
     * the same value. `key` = a hardware-key press: skipped while the focus is in one of the editor's own text boxes.
     */
    fun toggleFormat(name: String, source: String, done: ((CallResult) -> Unit)? = null) {
        if (name !in setOf("bold", "italic", "underline")) return
        val key = source == "key"
        bridge.call(
            "var r=window.__xrToggle?__xrToggle('$name',$key):'no toggle';" +
                "if(r==='ok'&&window.XreroHost)XreroHost.log(${q("$source: $name")});return r;",
            done,
        )
    }

    /** Commits a word still being composed (the Aa sheet never opens over one). */
    fun endComposition(done: ((CallResult) -> Unit)? = null) =
        bridge.call("return window.__xrEndComposition ? __xrEndComposition() : 'no editor';", done)

    /** Paragraph direction follows the keyboard (plan C1): ONE call per keyboard switch, only for an empty paragraph. */
    fun keyboardDirection(rtl: Boolean, done: ((CallResult) -> Unit)? = null) =
        bridge.call("return window.__xrKbDirection ? __xrKbDirection($rtl) : 'no bridge';", done)

    /** The selection toolbar's actions: cut | copy | selectall | bold | italic (paste is the host's own). */
    fun editMenu(action: String, done: ((CallResult) -> Unit)? = null) {
        val safe = action.filter { it.isLetter() }
        bridge.call("return window.__xrEditMenu ? __xrEditMenu('$safe') : 'no edit menu';", done)
    }

    // ---- ⋮ document menu (each logs its answer: the CI checks read the log)

    fun find(done: ((CallResult) -> Unit)? = null) = menuCall("find", "return window.__xrFind ? __xrFind() : 'no find';", done)

    fun allTools(done: ((CallResult) -> Unit)? = null) =
        menuCall("all tools", "return window.__xrAllTools ? __xrAllTools() : 'no all tools';", done)

    /** Export ▸ <ext>: a copy as it is on screen, back as an "export" event (share). `done` gets the first answer. */
    fun export(ext: String, done: ((CallResult) -> Unit)? = null) {
        val safe = ext.filter { it.isLetterOrDigit() }
        menuCall("export $safe", "return window.__xrExport ? __xrExport('$safe') : 'no export';", done)
    }

    /** Document info: the counts arrive as a "docinfo" event. */
    fun docInfo(done: ((CallResult) -> Unit)? = null) =
        menuCall("doc info", "return window.__xrDocInfo ? __xrDocInfo() : 'no doc info';", done)

    /** Save As: the format picked in the native list ("" = cancelled) goes back to the editor, which converts the copy. */
    fun answerSaveAs(ext: String, done: ((CallResult) -> Unit)? = null) {
        val safe = ext.filter { it.isLetterOrDigit() }
        bridge.call("return window.__xrSaveAs ? __xrSaveAs('$safe') : 'no save as';") { r ->
            log("save as answer ${safe.ifEmpty { "(cancel)" }}: " + r.text)
            done?.invoke(r)
        }
    }

    /** After the host renamed / moved the file: the page learns the new name (no reload; undo and caret stay). */
    fun rename(fileName: String, done: ((CallResult) -> Unit)? = null) =
        bridge.call("return window.__xrRename ? __xrRename(${q(fileName)}) : 'no rename';", done)

    // ---- reading view (Word / PDF)

    fun setReading(on: Boolean, done: ((CallResult) -> Unit)? = null) {
        if (on) bridge.hideKeyboard()
        bridge.call("return window.__xrReadMode ? __xrReadMode($on) : 'no reading view';") { r ->
            log("reading view ${if (on) "on" else "off"}: " + r.text)
            done?.invoke(r)
        }
    }

    /** Go to Page (0-based). The editor clamps it to its live page count. */
    fun goToPage(index: Int, done: ((CallResult) -> Unit)? = null) {
        val i = maxOf(0, index)
        bridge.call("return window.__xrReadGoTo ? __xrReadGoTo($i) : 'no reading view';") { r ->
            log("reading view: go to page ${i + 1}: " + r.text)
            done?.invoke(r)
        }
    }

    // ---- spreadsheets

    /**
     * A formula key: = ( ) : sep | sum | tab | commit | cancel. With no cell open the editor answers
     * "not editing:<char>" and the key is typed through the keyboard path instead, which opens the cell like a typed
     * letter would.
     */
    fun cellKey(k: String, done: ((CallResult) -> Unit)? = null) {
        val arg = k.replace("'", "").replace("\\", "")
        bridge.call(
            "var r=window.__xrCellKey?__xrCellKey('$arg'):'no cell keys';" +
                "if(window.XreroHost)XreroHost.log('sheet keys: $arg -> '+r);return r;",
        ) { r ->
            val res = r.text
            if (res.startsWith("not editing:")) bridge.typeText(res.removePrefix("not editing:"))
            done?.invoke(r)
        }
    }

    /** Sum sheet's "Insert below": SUM | AVERAGE | MIN | MAX | COUNTA | COUNT (the ribbon's AutoSum path). */
    fun cellFunc(fn: String, done: ((CallResult) -> Unit)? = null) {
        val safe = fn.filter { it.isLetter() }.uppercase(Locale.ROOT)
        bridge.call("return window.__xrCellFunc ? __xrCellFunc('$safe') : 'no cell function';", done)
    }

    // ---- presentations

    fun slideThumbs(from: Int, to: Int, px: Int, done: (CallResult) -> Unit) =
        bridge.call("return window.__xrSlideThumbs ? __xrSlideThumbs($from, $to, $px) : 'no slides';", done)

    fun slideLayouts(done: (CallResult) -> Unit) =
        bridge.call("return window.__xrSlideLayouts ? __xrSlideLayouts() : '[]';", done)

    /**
     * A strip action on slide [index]: go | add (arg = layout index) | duplicate | delete | hide (arg true / false) |
     * earlier | later. [arg] is built by the chrome only: a number, "true" / "false" or "undefined".
     */
    fun slideDo(op: String, index: Int, arg: String = "undefined", done: ((CallResult) -> Unit)? = null) {
        val safe = op.filter { it.isLetter() }
        val a = if (arg == "undefined" || arg == "true" || arg == "false" || arg.toIntOrNull() != null) arg else "undefined"
        bridge.call("return window.__xrSlideDo ? __xrSlideDo('$safe', $index, $a) : 'no slides';") { r ->
            log("slide $safe $index: " + r.text)
            done?.invoke(r)
        }
    }

    /** start | next | prev | end. */
    fun present(op: String, done: ((CallResult) -> Unit)? = null) {
        val safe = op.filter { it.isLetter() }
        if (safe == "start") bridge.hideKeyboard()
        bridge.call("return window.__xrPresent ? __xrPresent('$safe') : 'no present';") { r ->
            log("present $safe: " + r.text)
            done?.invoke(r)
        }
    }

    // ---- PDF bar

    /** tool: none | highlight | underline | strike | pen | eraser; hex "RRGGBB"; opacity 25...100. */
    fun pdfTool(tool: String, hex: String, opacity: Int, done: ((CallResult) -> Unit)? = null) {
        val t = tool.filter { it.isLetter() }
        val h = hex.filter { it.isLetterOrDigit() }.take(6)
        bridge.call("return window.__xrPdfTool ? __xrPdfTool('$t','$h',$opacity) : 'no pdf bar';", done)
    }

    /** text (a typewriter box) | note (the editor's comment). */
    fun pdfAdd(what: String, done: ((CallResult) -> Unit)? = null) {
        val w = what.filter { it.isLetter() }
        bridge.call("return window.__xrPdfAdd ? __xrPdfAdd('$w') : 'no pdf bar';", done)
    }

    /** A picture staged with [EditorBridge.stagePick], placed [wmm] x [hmm] millimetres in the middle of the page. */
    fun pdfPlace(what: String, wmm: Double, hmm: Double, done: ((CallResult) -> Unit)? = null) {
        val w = what.filter { it.isLetter() }
        bridge.call(
            "return window.__xrPdfPlace ? __xrPdfPlace('$w',${mm(wmm)},${mm(hmm)}) : 'no pdf bar';",
            done,
        )
    }

    private fun menuCall(what: String, js: String, done: ((CallResult) -> Unit)?) {
        bridge.call(js) { r ->
            log("menu $what: " + r.text)
            done?.invoke(r)
        }
    }

    companion object {
        /** A JS string literal. */
        fun q(s: String): String = MiniJson.quote(s)

        /** Millimetres with one decimal, Western digits whatever the locale. */
        fun mm(v: Double): String = String.format(Locale.ROOT, "%.1f", v)
    }
}
