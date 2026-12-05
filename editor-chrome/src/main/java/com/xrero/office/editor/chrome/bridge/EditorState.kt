package com.xrero.office.editor.chrome.bridge

/**
 * The open editor's state for the native chrome: what can be undone, whether the document changed, what is selected
 * and how the text there is formatted; spreadsheet cell / figures; slides; reading-view pages.
 *
 * Port of iOS `EditorState.swift`. Fed by the state channel of web/xr-host.js ("hub"): engine callbacks there are
 * diffed and coalesced, and at most one JSON object of CHANGED keys per animation frame (or 250 ms) arrives as the
 * "state" command. The bridge applies it with [applyDiff]. Keys here and in xr-host.js must stay the same.
 *
 * Values are the engine's at the caret; an editor with no such notion (spreadsheets have no list or direction) leaves
 * the default. Immutable: each diff gives a new value, so a Compose reader recomposes only for what it reads.
 */
data class EditorState(
    val canUndo: Boolean = false,
    val canRedo: Boolean = false,
    /** The engine's "document modified" mark. */
    val modified: Boolean = false,
    /** The file holds the document as it is on screen (true after open and after each completed save). */
    val saved: Boolean = true,
    val selection: Selection = Selection.NONE,
    val bold: Boolean = false,
    val italic: Boolean = false,
    val underline: Boolean = false,
    /** The engine's paragraph alignment as stored (not mirrored for right-to-left: read it with [direction]). */
    val alignment: Alignment = Alignment.NONE,
    val direction: Direction = Direction.LTR,
    val list: ListKind = ListKind.NONE,
    val title: String = "",
    // Word only, for the Aa format sheet: "" / 0 / -1 = mixed or not known yet
    val fontName: String = "",
    val fontSize: Double = 0.0,
    val strikeout: Boolean = false,
    val style: String = "",
    /** Line spacing as a multiple (1, 1.15, 1.5, 2 ...); -1 for exact / at-least spacing. */
    val lineSpacing: Double = -1.0,
    /** "auto" or "RRGGBB". */
    val textColor: String = "",
    // Spreadsheets: the name-box address ("A1"), the selection's figures, a cell open for editing
    val cell: String = "",
    val math: SelectionMath = SelectionMath.NONE,
    val cellEdit: Boolean = false,
    // Presentations: slide count, current slide (0-based), slide show running and the slide it shows
    val slides: Int = 0,
    val slide: Int = 0,
    val presenting: Boolean = false,
    val showSlide: Int = 0,
    // Reading view (Word / PDF): page count, page on screen (0-based), a finger moving the page
    val pages: Int = 0,
    val page: Int = 0,
    val moving: Boolean = false,
    /** How many state diffs arrived since the editor page loaded (tests, diagnostics, slide-strip refresh). */
    val updates: Int = 0,
) {
    enum class Selection(val wire: String) {
        NONE("none"), TEXT("text"), TABLE("table"), IMAGE("image"), SHAPE("shape"), CHART("chart"),
        EQUATION("equation"), HEADER("header"), SLIDE("slide"), CELLS("cells");
        companion object { fun of(s: String?) = entries.firstOrNull { it.wire == s } }
    }

    enum class Alignment(val wire: String) {
        NONE("none"), LEFT("left"), CENTER("center"), RIGHT("right"), JUSTIFY("justify"), DISTRIBUTED("distributed");
        companion object { fun of(s: String?) = entries.firstOrNull { it.wire == s } }
    }

    enum class ListKind(val wire: String) {
        NONE("none"), BULLET("bullet"), NUMBER("number");
        companion object { fun of(s: String?) = entries.firstOrNull { it.wire == s } }
    }

    enum class Direction(val wire: String) {
        LTR("ltr"), RTL("rtl");
        companion object { fun of(s: String?) = entries.firstOrNull { it.wire == s } }
    }

    /**
     * Applies one diff from the state channel: a JSON object of changed keys. Unknown keys and values of the wrong
     * type are ignored (an older app with a newer xr-host.js keeps working). Anything that is not a JSON object
     * leaves the state as it is. O(keys in the diff).
     */
    fun applyDiff(json: String): EditorState {
        val o = MiniJson.obj(json) ?: return this
        var s = this
        for ((k, v) in o) {
            s = when (k) {
                "canUndo" -> (v as? Boolean)?.let { s.copy(canUndo = it) } ?: s
                "canRedo" -> (v as? Boolean)?.let { s.copy(canRedo = it) } ?: s
                "modified" -> (v as? Boolean)?.let { s.copy(modified = it) } ?: s
                "saved" -> (v as? Boolean)?.let { s.copy(saved = it) } ?: s
                "bold" -> (v as? Boolean)?.let { s.copy(bold = it) } ?: s
                "italic" -> (v as? Boolean)?.let { s.copy(italic = it) } ?: s
                "underline" -> (v as? Boolean)?.let { s.copy(underline = it) } ?: s
                "selection" -> Selection.of(v as? String)?.let { s.copy(selection = it) } ?: s
                "align" -> Alignment.of(v as? String)?.let { s.copy(alignment = it) } ?: s
                "direction" -> Direction.of(v as? String)?.let { s.copy(direction = it) } ?: s
                "list" -> ListKind.of(v as? String)?.let { s.copy(list = it) } ?: s
                "title" -> (v as? String)?.let { s.copy(title = it) } ?: s
                "font" -> (v as? String)?.let { s.copy(fontName = it) } ?: s
                "size" -> v.asDouble()?.let { s.copy(fontSize = it) } ?: s
                "strike" -> (v as? Boolean)?.let { s.copy(strikeout = it) } ?: s
                "style" -> (v as? String)?.let { s.copy(style = it) } ?: s
                "spacing" -> v.asDouble()?.let { s.copy(lineSpacing = it) } ?: s
                "color" -> (v as? String)?.let { s.copy(textColor = it) } ?: s
                "cell" -> (v as? String)?.let { s.copy(cell = it) } ?: s
                "math" -> (v as? String)?.let { s.copy(math = SelectionMath.fromWire(it)) } ?: s
                "cellEdit" -> (v as? Boolean)?.let { s.copy(cellEdit = it) } ?: s
                "slides" -> v.asInt()?.let { s.copy(slides = it) } ?: s
                "slide" -> v.asInt()?.let { s.copy(slide = it) } ?: s
                "presenting" -> (v as? Boolean)?.let { s.copy(presenting = it) } ?: s
                "showSlide" -> v.asInt()?.let { s.copy(showSlide = it) } ?: s
                "pages" -> v.asInt()?.let { s.copy(pages = it) } ?: s
                "page" -> v.asInt()?.let { s.copy(page = it) } ?: s
                "moving" -> (v as? Boolean)?.let { s.copy(moving = it) } ?: s
                else -> s
            }
        }
        return s.copy(updates = s.updates + 1)
    }

    /**
     * One line for logs and the CI probe, the iOS `summary` format: "undo:1 redo:0 mod:1 saved:0 sel:text b:0 i:0
     * u:0 al:left dir:rtl list:none sz:11 st:Heading_1 cell:- edit:0 cnt:0 n:4".
     */
    val summary: String
        get() {
            fun f(b: Boolean) = if (b) "1" else "0"
            val sz = if (fontSize == Math.floor(fontSize)) fontSize.toLong().toString() else fontSize.toString()
            return "undo:${f(canUndo)} redo:${f(canRedo)} mod:${f(modified)} saved:${f(saved)} sel:${selection.wire} " +
                "b:${f(bold)} i:${f(italic)} u:${f(underline)} al:${alignment.wire} dir:${direction.wire} " +
                "list:${list.wire} sz:$sz st:${style.replace(' ', '_')} " +
                "cell:${cell.ifEmpty { "-" }} edit:${f(cellEdit)} cnt:${math.count} n:$updates"
        }
}

/**
 * A spreadsheet selection's figures, as the engine reports them for its status bar: the counts, and Sum, Average,
 * Min and Max as text in the cells' own number format (empty when the selection holds no numbers).
 */
data class SelectionMath(
    /** Non-empty cells. */
    val count: Int = 0,
    /** Cells holding a number. */
    val numbers: Int = 0,
    val sum: String = "",
    val average: String = "",
    val min: String = "",
    val max: String = "",
) {
    /** The Sum capsule shows for a selection of more than one cell with at least one number in it. */
    val showsSum: Boolean get() = count > 1 && numbers > 0 && sum.isNotEmpty()

    companion object {
        val NONE = SelectionMath()

        /** The state channel's form: "count|numbers|sum|average|min|max". */
        fun fromWire(wire: String): SelectionMath {
            val p = wire.split('|')
            fun at(i: Int) = p.getOrElse(i) { "" }
            return SelectionMath(
                count = at(0).toIntOrNull() ?: 0,
                numbers = at(1).toIntOrNull() ?: 0,
                sum = at(2), average = at(3), min = at(4), max = at(5),
            )
        }
    }
}
