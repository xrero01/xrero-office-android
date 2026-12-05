package com.xrero.office.editor.chrome

/** The editor an open file uses (iOS `OfficeKind`). */
enum class DocKind(val ext: String) {
    WORD("docx"), CELL("xlsx"), SLIDE("pptx"), PDF("pdf");

    /** The kinds with a reading view (iOS `ReadingModel.supports`): Word documents and PDFs. */
    val hasReadingView: Boolean get() = this == WORD || this == PDF

    /**
     * ⋮ > Export ▸ entries: ONLY formats the on-device converter (x2t WebAssembly) writes correctly, exactly the iOS
     * list (`DocumentMenuModel.exportFormats`). Templates stay in the editor's Save As; spreadsheets get no .ods (its
     * writer drops header cells); PDFs are saved in place. Never Print, PDF, TXT or CSV (x2t exit 80 / broken Arabic).
     */
    val exportFormats: List<String>
        get() = when (this) {
            WORD -> listOf("docx", "odt", "rtf")
            CELL -> listOf("xlsx")
            SLIDE -> listOf("pptx", "odp")
            PDF -> emptyList()
        }

    companion object {
        /** The kind for a file extension (the editor's doctype); unknown -> null. */
        fun forExtension(ext: String): DocKind? = when (ext.lowercase()) {
            "docx", "dotx", "doc", "odt", "ott", "rtf", "txt", "docm" -> WORD
            "xlsx", "xltx", "xls", "ods", "ots", "csv", "xlsm" -> CELL
            "pptx", "potx", "ppsx", "ppt", "odp", "otp", "pptm" -> SLIDE
            "pdf" -> PDF
            else -> null
        }
    }
}
