package com.xrero.office.scan

import java.io.File
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

/** File names of scans, as on iOS: "Scan 2026-12-05.pdf" / "مسح 2026-12-05.pdf", then "… 2.pdf", "… 3.pdf". */
internal object ScanNaming {

    /** yyyy-MM-dd in Latin digits whatever the device locale (DateTimeFormatter uses DecimalStyle.STANDARD). */
    private val DAY: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd", Locale.ROOT)

    /** [prefix] is the word in the interface language ("Scan" / "مسح"). */
    fun baseName(prefix: String, date: LocalDate): String = prefix.trim() + " " + DAY.format(date)

    /** The first free "base.pdf", "base 2.pdf", "base 3.pdf" … in [folder]. */
    fun firstFreePdf(folder: File, base: String): File = firstFree(folder, "$base.pdf")

    /**
     * The first free "name.ext", "name 2.ext", "name 3.ext" … in [folder]. A name that differs only in letter case
     * counts as taken, as in the files layer (`XreroDocuments.freeFile`): a picker on FAT/exFAT media or a cloud
     * provider may fold case.
     */
    fun firstFree(folder: File, name: String): File {
        val taken = (folder.list() ?: emptyArray()).map { it.lowercase() }.toHashSet()
        val dot = name.lastIndexOf('.')
        val base = if (dot > 0) name.substring(0, dot) else name
        val ext = if (dot > 0) name.substring(dot) else ""
        var candidate = name
        var n = 2
        while (candidate.lowercase() in taken) {
            candidate = "$base $n$ext"
            n++
        }
        return File(folder, candidate)
    }
}
