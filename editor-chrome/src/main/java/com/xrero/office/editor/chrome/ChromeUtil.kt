package com.xrero.office.editor.chrome

import java.io.File
import java.math.BigDecimal
import java.math.RoundingMode
import java.text.DecimalFormat
import java.text.DecimalFormatSymbols
import java.util.Locale

/**
 * Plan C1: the paragraph direction follows the keyboard (iOS `KeyboardDirection.swift`). When the keyboard language
 * changes while the caret sits in an EMPTY paragraph of a Word document, that paragraph turns right-to-left for an
 * Arabic (or other right-to-left) keyboard and left-to-right for a Latin one; a paragraph with text never changes
 * (checked again in xr-host.js __xrKbDirection). The IME layer (feat/ime) calls [EditorChromeController.keyboardDirection]
 * once per switch with [rightToLeft] of the new subtype's language tag, never while a word is being composed.
 *
 * Setting "Match paragraph direction to keyboard": unset = on when the app is in Arabic, off in English.
 */
object KeyboardDirection {
    /** Base languages written right to left. */
    private val RTL = setOf("ar", "arc", "ckb", "dv", "fa", "he", "iw", "ks", "ps", "sd", "syr", "ug", "ur", "yi", "ji")
    /** Tags that are not a text language (emoji, voice, unknown): those switches change nothing. */
    private val NONE = setOf("emoji", "dictation", "voice", "mul", "und", "zxx")

    fun enabled(appLanguage: String, setting: Boolean?): Boolean = setting ?: (appLanguage == "ar")

    /** true = right-to-left keyboard, false = left-to-right, null = no text language. [tag] is BCP 47 ("ar", "en-US"). */
    fun rightToLeft(tag: String?): Boolean? {
        val t = tag?.trim().orEmpty()
        if (t.isEmpty()) return null
        val base = t.lowercase(Locale.ROOT).split('-', '_').firstOrNull().orEmpty()
        if (base.isEmpty() || base in NONE) return null
        if (!base.all { it in 'a'..'z' }) return null
        return base in RTL
    }
}

/** File names for Rename / Duplicate (iOS `TitleMenuChrome.clean`). */
object FileNames {
    /**
     * A file name from what was typed: trimmed, without "/", "\\" or ":" and control characters, without the
     * extension when it was typed as well, without leading dots, at most 250 BYTES with the extension (an Arabic letter
     * takes 2 bytes in UTF-8; the file system's limit is 255 bytes per name).
     */
    fun clean(typed: String, ext: String): String {
        var s = typed.trim()
        s = s.filter { !it.isISOControl() && it != '/' && it != ':' && it != '\\' && it != '\u2028' && it != '\u2029' }
        if (ext.isNotEmpty() && s.lowercase(Locale.ROOT).endsWith("." + ext.lowercase(Locale.ROOT))) {
            s = s.dropLast(ext.length + 1)
        }
        s = s.trimStart('.').trim()
        val room = 250 - if (ext.isEmpty()) 0 else ext.toByteArray(Charsets.UTF_8).size + 1
        while (s.toByteArray(Charsets.UTF_8).size > room) s = s.dropLast(1)
        return s.trim()
    }

    fun baseName(fileName: String): String {
        val dot = fileName.lastIndexOf('.')
        return if (dot > 0) fileName.substring(0, dot) else fileName
    }

    fun extension(fileName: String): String {
        val dot = fileName.lastIndexOf('.')
        return if (dot > 0 && dot < fileName.length - 1) fileName.substring(dot + 1) else ""
    }
}

/**
 * Export ▸ / Save As copies (iOS EditorScreen 'export'): the engine writes them to `cacheDir/xr-export` and sends
 * their path. A script in the page can send any command, so only a file directly in that folder is ever shared.
 */
object ExportFiles {
    /**
     * The file [path] names when it lies directly in [dir] - both canonical: "..", "." and symbolic links resolved,
     * so a link inside the folder that points out of it is refused too - else null (also for a relative or empty path).
     */
    fun confined(path: String, dir: File): File? {
        if (path.isEmpty() || !File(path).isAbsolute) return null
        return runCatching {
            val f = File(path).canonicalFile
            if (f.name.isNotEmpty() && f.parentFile == dir.canonicalFile) f else null
        }.getOrNull()
    }
}

/** Figures for people (iOS `SheetNumber`): Western digits in both languages, grouping, at most two decimals. */
object SheetNumber {
    /**
     * A plain number from the engine ("1288", "429.3333333") gets digit grouping and at most two decimals; anything
     * else (a date, a currency, a percentage in the cells' own format) is shown exactly as the engine wrote it.
     */
    fun format(s: String): String {
        val t = s.trim()
        if (t.isEmpty()) return s
        val v = t.plainNumber() ?: return s
        val symbols = DecimalFormatSymbols(Locale.US)      // Western digits, "," grouping, "." decimals
        val f = DecimalFormat("#,##0.##", symbols)
        f.roundingMode = RoundingMode.HALF_EVEN
        return f.format(v)
    }

    private fun String.plainNumber(): BigDecimal? =
        if (Regex("^-?(\\d+(\\.\\d*)?|\\.\\d+)([eE][-+]?\\d+)?$").matches(this)) runCatching { BigDecimal(this) }.getOrNull() else null
}

/** Western digits for any integer, in both languages (digits are never mirrored or localised). */
fun Int.western(): String = this.toString()
