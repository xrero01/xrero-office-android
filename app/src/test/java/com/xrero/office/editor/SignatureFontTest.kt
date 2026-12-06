package com.xrero.office.editor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Typed Arabic signatures use the editors' own Amiri: its file is looked up in AllFonts.js, never guessed. */
class SignatureFontTest {

    private fun repo(rel: String): File {
        var d: File? = File(System.getProperty("user.dir")!!).absoluteFile
        while (d != null && !File(d, "settings.gradle.kts").isFile) d = d.parentFile
        return File(d ?: error("repository root not found"), rel)
    }

    @Test
    fun theShippedAllFontsNamesAmirisRegularFileAndThatFileIsAmiri() {
        // fonts-gen is copied to assets/web/fonts-gen by scripts/assemble_web.sh (the asset paths SignatureFont reads)
        val js = repo("fonts-gen/AllFonts.js").readText()
        val name = SignatureFont.fileOf(js)
        assertEquals("004", name)
        val ttf = repo("fonts-gen/fonts/$name").readBytes()
        assertTrue("a TrueType font", ttf.size > 1000 && ttf[0] == 0.toByte() && ttf[1] == 1.toByte())
        // the name table keeps its strings in UTF-16BE (Windows platform): look for "Amiri" in that encoding
        val amiri = String("Amiri".toByteArray(Charsets.UTF_16BE), Charsets.ISO_8859_1)
        assertTrue("the Amiri face (name table)", String(ttf, Charsets.ISO_8859_1).contains(amiri))
        assertTrue(repo("scripts/assemble_web.sh").readText().contains("fonts-gen"))
    }

    @Test
    fun theFileComesFromTheFamilysIndexNotItsPosition() {
        val js = """
            window["__fonts_files"] = [
            "a00",
            "b01",
            "c02"
            ];
            window["__fonts_infos"] = [
            ["Cairo",0,0,-1,0,1,0,-1,0],
            ["Amiri",2,0,-1,0,1,0,-1,0],
            ["Amiri Quran",1,0,-1,0,-1,0,-1,0]
            ];
        """.trimIndent()
        assertEquals("c02", SignatureFont.fileOf(js))
        assertEquals("b01", SignatureFont.fileOf(js, "Amiri Quran"))
        assertEquals("a00", SignatureFont.fileOf(js, "Cairo"))
        assertNull("not listed", SignatureFont.fileOf(js, "Noto Naskh Arabic"))
        assertNull("index past the files list", SignatureFont.fileOf(js.replace("[\"Amiri\",2,", "[\"Amiri\",7,")))
        assertNull("no files list", SignatureFont.fileOf("window[\"__fonts_infos\"] = [[\"Amiri\",0,0]];"))
    }
}
