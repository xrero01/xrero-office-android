package com.xrero.office.files

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FileNamesTest {
    @Test
    fun extensionAndBase() {
        assertEquals("docx", FileNames.extension("Report.DOCX"))
        assertEquals("", FileNames.extension(".hidden"))
        assertEquals("", FileNames.extension("no extension"))
        assertEquals("", FileNames.extension("v1.2 final"))
        assertEquals("Report 2", FileNames.base("Report 2.docx"))
    }

    @Test
    fun cleanRemovesSeparatorsDotsAndBidiControls() {
        assertEquals("a-b-c.docx", FileNames.clean("a/b\\c.docx", "Document"))
        assertEquals("secret.docx", FileNames.clean("..secret.docx", "Document"))
        assertEquals("Document.pdf", FileNames.clean("   .pdf", "Document"))
        assertEquals("Reportxcod.docx", FileNames.clean("Report‮xcod.docx", "Document"))
        assertEquals("Document", FileNames.clean("", "Document"))
    }

    @Test
    fun cleanNormalizesArabicToNfc() {
        // alef + hamza above (decomposed) becomes the precomposed letter
        val decomposed = "أحمد.docx"
        assertEquals("أحمد.docx", FileNames.clean(decomposed, "مستند"))
    }

    @Test
    fun cleanCapsLongNamesOnACharacterBoundary() {
        val longArabic = "ت".repeat(300) + ".docx"
        val clean = FileNames.clean(longArabic, "مستند")
        assertTrue(clean.endsWith(".docx"))
        assertTrue(clean.toByteArray(Charsets.UTF_8).size <= 200)
        assertFalse(clean.contains('�'))
    }

    @Test
    fun freeNeverReplacesAFile() {
        val taken = setOf("Report.docx", "Report 2.docx")
        assertEquals("Report 3.docx", FileNames.free("Report.docx") { it in taken })
        assertEquals("New.docx", FileNames.free("New.docx") { it in taken })
    }

    @Test
    fun withExtensionAppendsTheFormatsOwn() {
        assertEquals("letter.docx", FileNames.withExtension("letter", OfficeFormats.DOCX))
        assertEquals("letter.docx", FileNames.withExtension("letter.docx", OfficeFormats.DOCX))
        assertEquals("letter.bin.docx", FileNames.withExtension("letter.bin", OfficeFormats.DOCX))
    }
}
