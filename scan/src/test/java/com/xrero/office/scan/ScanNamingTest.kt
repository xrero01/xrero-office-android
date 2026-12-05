package com.xrero.office.scan

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.time.LocalDate
import java.util.Locale

class ScanNamingTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val saved: Locale = Locale.getDefault()

    @After
    fun restoreLocale() = Locale.setDefault(saved)

    private val day = LocalDate.of(2026, 12, 5)

    @Test
    fun englishNameIsScanAndTheDate() {
        assertEquals("Scan 2026-12-05", ScanNaming.baseName("Scan", day))
    }

    @Test
    fun arabicNameIsMasahAndTheDateInLatinDigits() {
        assertEquals("مسح 2026-12-05", ScanNaming.baseName("مسح", day))
    }

    @Test
    fun dateStaysInLatinDigitsUnderAnArabicDeviceLocale() {
        // ar-EG formats numbers with Arabic-Indic digits by default; file names must not
        Locale.setDefault(Locale.forLanguageTag("ar-EG"))
        assertEquals("مسح 2026-12-05", ScanNaming.baseName("مسح", day))
        Locale.setDefault(Locale.forLanguageTag("ar-AE-u-nu-arab"))
        assertEquals("Scan 2026-12-05", ScanNaming.baseName("Scan", day))
    }

    @Test
    fun prefixIsTrimmed() {
        assertEquals("Scan 2026-12-05", ScanNaming.baseName(" Scan ", day))
    }

    @Test
    fun secondAndThirdScansOfTheDayAreNumbered() {
        val folder = tmp.newFolder("Documents")
        val base = ScanNaming.baseName("Scan", day)
        val first = ScanNaming.firstFreePdf(folder, base)
        assertEquals("Scan 2026-12-05.pdf", first.name)
        first.writeText("x")
        val second = ScanNaming.firstFreePdf(folder, base)
        assertEquals("Scan 2026-12-05 2.pdf", second.name)
        second.writeText("x")
        assertEquals("Scan 2026-12-05 3.pdf", ScanNaming.firstFreePdf(folder, base).name)
    }

    @Test
    fun aNameTakenInAnotherLetterCaseIsNotReused() {
        // the files layer's rule (XreroDocuments.freeFile): "scan 2026-12-05.pdf" takes "Scan 2026-12-05.pdf" too,
        // because a picker on FAT/exFAT media or a cloud provider may fold case
        val folder = tmp.newFolder("Documents")
        java.io.File(folder, "scan 2026-12-05.pdf").writeText("x")
        java.io.File(folder, "SCAN 2026-12-05 2.PDF").writeText("x")
        assertEquals("Scan 2026-12-05 3.pdf", ScanNaming.firstFreePdf(folder, ScanNaming.baseName("Scan", day)).name)
    }

    @Test
    fun arabicNamesAreNumberedTheSameWay() {
        val folder = tmp.newFolder("Documents")
        val base = ScanNaming.baseName("مسح", day)
        ScanNaming.firstFreePdf(folder, base).writeText("x")
        assertEquals("مسح 2026-12-05 2.pdf", ScanNaming.firstFreePdf(folder, base).name)
    }
}
