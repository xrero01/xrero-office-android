package com.xrero.office.editor.chrome

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChromeUtilTest {
    @Test fun keyboard_direction_from_language_tags() {
        for (t in listOf("ar", "ar-AE", "ar_EG", "fa-IR", "he", "iw-IL", "ur", "ckb")) assertEquals(t, true, KeyboardDirection.rightToLeft(t))
        for (t in listOf("en", "en-US", "fr_FR", "ku", "tr", "zh-Hans")) assertEquals(t, false, KeyboardDirection.rightToLeft(t))
        for (t in listOf(null, "", "  ", "emoji", "und", "zxx", "mul", "voice", "123")) assertNull(t, KeyboardDirection.rightToLeft(t))
    }

    @Test fun keyboard_direction_setting_defaults_to_on_in_arabic() {
        assertTrue(KeyboardDirection.enabled("ar", null))
        assertFalse(KeyboardDirection.enabled("en", null))
        assertTrue(KeyboardDirection.enabled("en", true))
        assertFalse(KeyboardDirection.enabled("ar", false))
    }

    @Test fun clean_file_names() {
        assertEquals("Report", FileNames.clean("  Report  ", "docx"))
        assertEquals("Report", FileNames.clean("Report.DOCX", "docx"))
        assertEquals("ab", FileNames.clean("a/b", "docx"))
        assertEquals("ab", FileNames.clean("a:b\\", "docx"))
        assertEquals("hidden", FileNames.clean("..hidden", "docx"))
        assertEquals("", FileNames.clean("   ", "docx"))
        assertEquals("line", FileNames.clean("li\nne", "docx"))
        assertEquals("تقرير الربع", FileNames.clean("تقرير الربع.pptx", "pptx"))
    }

    @Test fun clean_counts_bytes_not_characters() {
        val arabic = "م".repeat(200)                  // 400 bytes in UTF-8
        val name = FileNames.clean(arabic, "docx")
        assertTrue(name.toByteArray().size <= 250 - 5)
        assertEquals(122, name.length)               // (250 - ".docx".length) / 2 bytes, rounded down
    }

    @Test fun base_name_and_extension() {
        assertEquals("Letter", FileNames.baseName("Letter.docx"))
        assertEquals("a.b", FileNames.baseName("a.b.xlsx"))
        assertEquals(".hidden", FileNames.baseName(".hidden"))
        assertEquals("docx", FileNames.extension("Letter.docx"))
        assertEquals("", FileNames.extension("Letter"))
    }

    @Test fun sheet_numbers_western_grouped_two_decimals() {
        assertEquals("1,288", SheetNumber.format("1288"))
        assertEquals("429.33", SheetNumber.format("429.3333333"))
        assertEquals("-1,000,000.5", SheetNumber.format("-1000000.5"))
        assertEquals("0", SheetNumber.format("0"))
        assertEquals("12 %", SheetNumber.format("12 %"))       // the cells' own format: as is
        assertEquals("AED 1,200.00", SheetNumber.format("AED 1,200.00"))
        assertEquals("", SheetNumber.format(""))
    }

    @Test fun export_formats_are_exactly_what_x2t_writes() {
        assertEquals(listOf("docx", "odt", "rtf"), DocKind.WORD.exportFormats)
        assertEquals(listOf("xlsx"), DocKind.CELL.exportFormats)
        assertEquals(listOf("pptx", "odp"), DocKind.SLIDE.exportFormats)
        assertEquals(emptyList<String>(), DocKind.PDF.exportFormats)
        // G-promise: never offered anywhere
        for (k in DocKind.entries) for (bad in listOf("pdf", "txt", "csv", "ods", "print")) {
            assertFalse("$k offers $bad", bad in k.exportFormats)
        }
    }

    @Test fun kinds() {
        assertEquals(DocKind.WORD, DocKind.forExtension("DOCX"))
        assertEquals(DocKind.CELL, DocKind.forExtension("xlsx"))
        assertEquals(DocKind.SLIDE, DocKind.forExtension("ppsx"))
        assertEquals(DocKind.PDF, DocKind.forExtension("pdf"))
        assertNull(DocKind.forExtension("exe"))
        assertTrue(DocKind.WORD.hasReadingView && DocKind.PDF.hasReadingView)
        assertFalse(DocKind.CELL.hasReadingView || DocKind.SLIDE.hasReadingView)
    }
}
