package com.xrero.office.home

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.ui.graphics.Color
import com.xrero.office.design.KindColors
import com.xrero.office.ui.R
import java.util.Locale

/**
 * The four kinds of file Home knows (iOS OfficeKind / HomeTile): their id (the editor's doctype word, the QA tags'
 * suffix), extension, MIME type, colour, clay icon and name. The kinds are told apart by Xrero's own colours and
 * icons, never by another office suite's colours, icons or product names; captions name the file format only.
 */
enum class FileKind(
    val id: String,
    val ext: String,
    val mime: String,
    val color: Color,
    @param:DrawableRes val iconRes: Int,
    @param:StringRes val nameRes: Int,
    @param:StringRes val newLabelRes: Int,
) {
    DOCUMENT(
        "word", "docx", "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
        KindColors.Document, R.drawable.xr_kind_word, R.string.xr_kind_document, R.string.xr_home_new_document,
    ),
    SPREADSHEET(
        "cell", "xlsx", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
        KindColors.Spreadsheet, R.drawable.xr_kind_cell, R.string.xr_kind_spreadsheet, R.string.xr_home_new_spreadsheet,
    ),
    PRESENTATION(
        "slide", "pptx", "application/vnd.openxmlformats-officedocument.presentationml.presentation",
        KindColors.Presentation, R.drawable.xr_kind_slide, R.string.xr_kind_presentation, R.string.xr_home_new_presentation,
    ),
    PDF("pdf", "pdf", "application/pdf", KindColors.Pdf, R.drawable.xr_kind_pdf, R.string.xr_kind_pdf, R.string.xr_kind_pdf);

    /** New files come from the editors' blank templates; a new PDF is not offered (same as iOS). */
    val creatable: Boolean get() = this != PDF

    companion object {
        /** The three kinds of the create row, in order. */
        val CREATABLE: List<FileKind> = entries.filter { it.creatable }

        /** The kinds Browse offers in the system picker (plan 9.5 D: docx/xlsx/pptx/pdf/odt/odp/rtf). */
        val PICKER_MIME_TYPES: Array<String> = arrayOf(
            DOCUMENT.mime, SPREADSHEET.mime, PRESENTATION.mime, PDF.mime,
            "application/vnd.oasis.opendocument.text",
            "application/vnd.oasis.opendocument.presentation",
            "application/rtf", "text/rtf",
        )

        private val BY_EXT: Map<String, FileKind> = mapOf(
            "docx" to DOCUMENT, "dotx" to DOCUMENT, "odt" to DOCUMENT, "ott" to DOCUMENT, "rtf" to DOCUMENT, "doc" to DOCUMENT,
            "xlsx" to SPREADSHEET, "xltx" to SPREADSHEET, "xls" to SPREADSHEET,
            "pptx" to PRESENTATION, "potx" to PRESENTATION, "ppsx" to PRESENTATION, "odp" to PRESENTATION,
            "otp" to PRESENTATION, "ppt" to PRESENTATION,
            "pdf" to PDF,
        )

        /** The kind of a file from its name's extension, else from its MIME type; null when neither is known. */
        fun of(name: String?, mime: String?): FileKind? {
            val ext = name?.substringAfterLast('.', "")?.lowercase(Locale.ROOT).orEmpty()
            BY_EXT[ext]?.let { return it }
            val m = mime?.lowercase(Locale.ROOT).orEmpty()
            return when {
                m.isEmpty() -> null
                m == PDF.mime -> PDF
                m.contains("wordprocessingml") || m.contains("opendocument.text") || m.contains("rtf") ||
                    m == "application/msword" -> DOCUMENT
                m.contains("spreadsheetml") || m == "application/vnd.ms-excel" -> SPREADSHEET
                m.contains("presentationml") || m.contains("opendocument.presentation") ||
                    m == "application/vnd.ms-powerpoint" -> PRESENTATION
                else -> null
            }
        }

        fun byId(id: String?): FileKind? = entries.firstOrNull { it.id == id }
    }
}
