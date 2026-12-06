package com.xrero.office.files

import java.text.Normalizer

/**
 * File names in the app's own folder (port of iOS IncomingFiles.cleanName and NewDocuments.freeURL). Pure Kotlin:
 * unit-tested on the JVM.
 */
object FileNames {
    /** ext4 allows 255 bytes per name; the rest is room for " 99" and a temp prefix. */
    private const val MAX_NAME_BYTES = 200

    private val FORBIDDEN = Regex("[\\u0000-\\u001F\\u007F/\\\\:*?\"<>|]")
    /** Bidi controls a sender can use to disguise an extension ("Report‮xcod.exe"). */
    private val BIDI_CONTROLS = Regex("[\\u200E\\u200F\\u202A-\\u202E\\u2066-\\u2069]")
    private val ONLY_EXTENSION = Regex("^\\.+[^.\\s]+$")

    /** The extension without the dot, lower case; "" when there is none. */
    fun extension(name: String): String {
        val dot = name.lastIndexOf('.')
        if (dot <= 0 || dot == name.length - 1) return ""
        val ext = name.substring(dot + 1)
        return if (ext.any { it == ' ' }) "" else ext.lowercase()
    }

    /** The name without its extension. */
    fun base(name: String): String {
        val ext = extension(name)
        return if (ext.isEmpty()) name else name.substring(0, name.length - ext.length - 1)
    }

    /**
     * A received name as a file name in the app's folder: one Unicode form (NFC, so an Arabic name from another app
     * matches the same name typed here), no path separators or reserved characters, no bidi controls, no leading dots,
     * never empty, at most [MAX_NAME_BYTES] UTF-8 bytes (cut on a character boundary, the extension kept).
     */
    fun clean(raw: String, fallbackBase: String): String {
        var s = Normalizer.normalize(raw, Normalizer.Form.NFC)
        s = BIDI_CONTROLS.replace(s, "")
        s = FORBIDDEN.replace(s, "-").trim()
        // only an extension (".pdf"): the fallback name with it, not a file called "pdf"
        if (ONLY_EXTENSION.matches(s)) s = fallbackBase + "." + s.trimStart('.')
        while (s.startsWith(".")) s = s.substring(1)
        val ext = extension(s)
        var base = (if (ext.isEmpty()) s else s.substring(0, s.length - ext.length - 1)).trim().trimEnd('.')
        if (base.isEmpty()) base = fallbackBase
        val suffix = if (ext.isEmpty()) "" else ".$ext"
        base = cutToBytes(base, MAX_NAME_BYTES - suffix.toByteArray(Charsets.UTF_8).size).trim()
        if (base.isEmpty()) base = fallbackBase
        return base + suffix
    }

    /** `name` with the format's extension (a name without one, or with another one, gets it appended). */
    fun withExtension(name: String, format: OfficeFormat): String {
        val ext = extension(name)
        return if (ext == format.ext) name else "$name.${format.ext}"
    }

    /**
     * "<base>.<ext>" when free, else "<base> 2.<ext>", "<base> 3.<ext>"... A file already there is never replaced
     * ("Report.docx" -> "Report 2.docx"), so an earlier copy the user edited stays as it was.
     */
    fun free(name: String, exists: (String) -> Boolean): String {
        if (!exists(name)) return name
        val ext = extension(name)
        val base = base(name)
        var n = 2
        while (true) {
            val candidate = "$base $n" + (if (ext.isEmpty()) "" else ".$ext")
            if (!exists(candidate)) return candidate
            n++
        }
    }

    private fun cutToBytes(s: String, maxBytes: Int): String {
        if (maxBytes <= 0) return ""
        if (s.toByteArray(Charsets.UTF_8).size <= maxBytes) return s
        val out = StringBuilder()
        var used = 0
        var i = 0
        while (i < s.length) {
            val cp = s.codePointAt(i)
            val chars = Character.charCount(cp)
            val bytes = String(Character.toChars(cp)).toByteArray(Charsets.UTF_8).size
            if (used + bytes > maxBytes) break
            out.appendCodePoint(cp)
            used += bytes
            i += chars
        }
        return out.toString()
    }
}
