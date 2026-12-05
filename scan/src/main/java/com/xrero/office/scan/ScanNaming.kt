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
    fun firstFreePdf(folder: File, base: String): File {
        var file = File(folder, "$base.pdf")
        var n = 2
        while (file.exists()) {
            file = File(folder, "$base $n.pdf")
            n++
        }
        return file
    }
}
