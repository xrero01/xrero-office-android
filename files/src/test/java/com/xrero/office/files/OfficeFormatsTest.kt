package com.xrero.office.files

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OfficeFormatsTest {
    @Test
    fun openableFormatsAreTheTaskList() {
        val exts = OfficeFormats.openable.map { it.ext }.toSet()
        assertEquals(setOf("docx", "xlsx", "pptx", "pdf", "odt", "odp", "rtf", "dotx", "xltx", "potx", "ppsx"), exts)
    }

    @Test
    fun detectPrefersTheExtensionThenTheType() {
        assertEquals(OfficeFormats.DOCX, OfficeFormats.detect("Report.DOCX", "application/octet-stream"))
        assertEquals(OfficeFormats.PDF, OfficeFormats.detect("scan", "application/pdf"))
        assertEquals(OfficeFormats.XLSX, OfficeFormats.detect(null, OfficeFormats.XLSX.mime))
        assertEquals(OfficeFormats.RTF, OfficeFormats.detect("letter", "text/rtf; charset=utf-8"))
        assertEquals(OfficeFormats.PPSX, OfficeFormats.detect("deck.ppsx", null))
        assertNull(OfficeFormats.detect("photo.jpg", "image/jpeg"))
        assertNull(OfficeFormats.detect("blob", "application/octet-stream"))
        // write-only template formats are not opened from other apps
        assertNull(OfficeFormats.detect("t.ott", null))
    }

    @Test
    fun everyOpenableTypeIsInTheIntentFilterList() {
        for (f in OfficeFormats.openable) assertTrue(f.ext, OfficeFormats.openMimeTypes.contains(f.mime))
        assertTrue(OfficeFormats.openMimeTypes.contains("text/rtf"))
    }

    @Test
    fun saveAsMatchesXrHostSaveAs() {
        assertEquals(listOf("docx", "dotx", "odt", "ott", "rtf"), OfficeFormats.saveAs(OfficeKind.WORD).map { it.ext })
        assertEquals(listOf("xlsx", "xltx"), OfficeFormats.saveAs(OfficeKind.CELL).map { it.ext })
        assertEquals(listOf("pptx", "potx", "ppsx", "odp", "otp"), OfficeFormats.saveAs(OfficeKind.SLIDE).map { it.ext })
        assertTrue(OfficeFormats.saveAs(OfficeKind.PDF).isEmpty())
    }

    @Test
    fun exportIsTheIosSubsetAndNeverPdfOrTextOrOds() {
        assertEquals(listOf("docx", "odt", "rtf"), OfficeFormats.export(OfficeKind.WORD).map { it.ext })
        assertEquals(listOf("xlsx"), OfficeFormats.export(OfficeKind.CELL).map { it.ext })
        assertEquals(listOf("pptx", "odp"), OfficeFormats.export(OfficeKind.SLIDE).map { it.ext })
        assertTrue(OfficeFormats.export(OfficeKind.PDF).isEmpty())
        val written = OfficeKind.values().flatMap { OfficeFormats.saveAs(it) + OfficeFormats.export(it) }.map { it.ext }
        for (banned in listOf("pdf", "txt", "csv", "ods")) assertFalse(banned, banned in written)
    }
}
