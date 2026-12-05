package com.xrero.office.files

import java.util.Locale

/** The four editors (iOS OfficeKind). */
enum class OfficeKind { WORD, CELL, SLIDE, PDF }

/**
 * One file format: its extension, the editor that opens it and its MIME type(s).
 * `mime` is the canonical type (written with Save As / Share); `aliases` are other types other apps send for it.
 */
data class OfficeFormat(
    val ext: String,
    val kind: OfficeKind,
    val mime: String,
    val aliases: List<String> = emptyList(),
) {
    val mimeTypes: List<String> get() = listOf(mime) + aliases
}

/**
 * Every format the files layer knows, in one table (no other file lists extensions or MIME types).
 *
 * - [openable]: what other apps can hand to Xrero Office (VIEW / SEND / SEND_MULTIPLE / EDIT) and what Browse offers:
 *   the four formats iOS 21.0.1 opens (Info.plist CFBundleDocumentTypes, DocumentOpener.browse,
 *   OfficeDocument.readableContentTypes): docx, xlsx, pptx, pdf.
 * - [saveAs]: what the x2t WebAssembly converter writes (xr-host.js SAVE_AS, the editor's Save As tiles).
 * - [export]: the Export ▸ subset that iOS exports and reopens in CI (DocumentMenuModel.exportFormats).
 *
 * Not offered anywhere (same as iOS): PDF output, TXT, CSV, ODS.
 */
object OfficeFormats {
    val DOCX = OfficeFormat("docx", OfficeKind.WORD, "application/vnd.openxmlformats-officedocument.wordprocessingml.document")
    val DOTX = OfficeFormat("dotx", OfficeKind.WORD, "application/vnd.openxmlformats-officedocument.wordprocessingml.template")
    val ODT = OfficeFormat("odt", OfficeKind.WORD, "application/vnd.oasis.opendocument.text")
    val OTT = OfficeFormat("ott", OfficeKind.WORD, "application/vnd.oasis.opendocument.text-template")
    val RTF = OfficeFormat("rtf", OfficeKind.WORD, "application/rtf", listOf("text/rtf", "application/x-rtf"))
    val XLSX = OfficeFormat("xlsx", OfficeKind.CELL, "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet")
    val XLTX = OfficeFormat("xltx", OfficeKind.CELL, "application/vnd.openxmlformats-officedocument.spreadsheetml.template")
    val PPTX = OfficeFormat("pptx", OfficeKind.SLIDE, "application/vnd.openxmlformats-officedocument.presentationml.presentation")
    val POTX = OfficeFormat("potx", OfficeKind.SLIDE, "application/vnd.openxmlformats-officedocument.presentationml.template")
    val PPSX = OfficeFormat("ppsx", OfficeKind.SLIDE, "application/vnd.openxmlformats-officedocument.presentationml.slideshow")
    val ODP = OfficeFormat("odp", OfficeKind.SLIDE, "application/vnd.oasis.opendocument.presentation")
    val OTP = OfficeFormat("otp", OfficeKind.SLIDE, "application/vnd.oasis.opendocument.presentation-template")
    val PDF = OfficeFormat("pdf", OfficeKind.PDF, "application/pdf", listOf("application/x-pdf"))

    /** Opened from other apps and from the system picker (iOS 21.0.1 parity: nothing else). */
    val openable: List<OfficeFormat> = listOf(DOCX, XLSX, PPTX, PDF)

    /**
     * Every format the app opens or writes: the openable ones and the Save As / Export ones (named and typed in the
     * "Xrero Office" folder, which Save As may target; never opened).
     */
    val all: List<OfficeFormat> = openable + listOf(DOTX, ODT, OTT, RTF, XLTX, POTX, PPSX, ODP, OTP)

    /** Every MIME type an incoming intent may carry for an openable format (canonical types and aliases). */
    val openMimeTypes: Array<String> = openable.flatMap { it.mimeTypes }.distinct().toTypedArray()

    /** The canonical MIME types of the openable formats (DocumentsProvider root, picker filters). */
    val openCanonicalMimeTypes: Array<String> = openable.map { it.mime }.toTypedArray()

    fun byExt(ext: String?): OfficeFormat? {
        val e = ext?.trim()?.trimStart('.')?.lowercase(Locale.ROOT) ?: return null
        return all.firstOrNull { it.ext == e }
    }

    fun byMime(mime: String?): OfficeFormat? {
        val m = mime?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT) ?: return null
        return all.firstOrNull { f -> f.mimeTypes.any { it == m } }
    }

    /** An openable format by extension. */
    fun openableByExt(ext: String?): OfficeFormat? = byExt(ext)?.takeIf { it in openable }

    /**
     * The format of an incoming file: its name's extension first (what iOS uses), else its MIME type. Only openable
     * formats are returned. A generic type (application/octet-stream) with an unknown extension gives null.
     */
    fun detect(name: String?, mime: String?): OfficeFormat? {
        val byName = openableByExt(FileNames.extension(name ?: ""))
        if (byName != null) return byName
        return byMime(mime)?.takeIf { it in openable }
    }

    /** File > Save As: the formats the converter writes for an editor (xr-host.js SAVE_AS). */
    fun saveAs(kind: OfficeKind): List<OfficeFormat> = when (kind) {
        OfficeKind.WORD -> listOf(DOCX, DOTX, ODT, OTT, RTF)
        OfficeKind.CELL -> listOf(XLSX, XLTX)
        OfficeKind.SLIDE -> listOf(PPTX, POTX, PPSX, ODP, OTP)
        OfficeKind.PDF -> emptyList()
    }

    /** ⋮ > Export ▸: the subset exported and reopened in CI on iOS (no .ods, no PDF output, PDFs save in place). */
    fun export(kind: OfficeKind): List<OfficeFormat> = when (kind) {
        OfficeKind.WORD -> listOf(DOCX, ODT, RTF)
        OfficeKind.CELL -> listOf(XLSX)
        OfficeKind.SLIDE -> listOf(PPTX, ODP)
        OfficeKind.PDF -> emptyList()
    }

    /** The format a new file of this kind is created in. */
    fun native(kind: OfficeKind): OfficeFormat = when (kind) {
        OfficeKind.WORD -> DOCX
        OfficeKind.CELL -> XLSX
        OfficeKind.SLIDE -> PPTX
        OfficeKind.PDF -> PDF
    }
}
