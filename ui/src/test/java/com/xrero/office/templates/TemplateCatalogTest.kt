package com.xrero.office.templates

import com.xrero.office.home.FileKind
import com.xrero.office.testing.Fixed
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The gallery manifest the app ships (web/templates/gallery.json, same file as iOS) and the files it names. */
@RunWith(RobolectricTestRunner::class)
class TemplateCatalogTest {

    @Test
    fun theFiveUaeTemplatesInEnglishAndArabic() {
        val c = Fixed.catalog()
        assertEquals(listOf("letter", "invoice", "cv", "minutes", "budget"), c.templates.map { it.id })
        assertEquals(
            listOf(FileKind.DOCUMENT, FileKind.SPREADSHEET, FileKind.DOCUMENT, FileKind.DOCUMENT, FileKind.SPREADSHEET),
            c.templates.map { it.kind },
        )
        assertEquals("Official letter", c.templates[0].name("en"))
        assertEquals("خطاب رسمي", c.templates[0].name("ar"))
        assertTrue(c.categories.isNotEmpty())
        for (t in c.templates) {
            assertTrue("category of ${t.id}", c.categories.any { it.id == t.category })
            for (lang in listOf("en", "ar")) {
                val f = Fixed.repoFile("web/templates/" + t.file(lang))
                assertTrue("missing $f", f.isFile && f.length() > 1000)
                assertTrue("${t.id}/$lang is a .${t.kind.ext}", f.name.endsWith("." + t.kind.ext))
            }
        }
        assertEquals(c.templates, c.inCategory(TemplateCatalog.ALL))
        for (cat in c.categories) assertTrue(c.inCategory(cat.id).all { it.category == cat.id })
    }

    @Test
    fun anUnreadableManifestIsAnEmptyGallery() {
        assertEquals(TemplateCatalog.EMPTY, TemplateCatalog.load { throw java.io.FileNotFoundException("gone") })
        assertEquals(0, TemplateCatalog.parse("{}").templates.size)
        // a template without both files is left out
        val one = TemplateCatalog.parse(
            """{"categories":[{"id":"x","name":{"en":"X","ar":"س"}}],"templates":[
               {"id":"a","category":"x","kind":"word","thumbnail":"letter","name":{"en":"A","ar":"أ"},"file":{"en":"en/a.docx"}},
               {"id":"b","category":"x","kind":"cell","thumbnail":"budget","name":{"en":"B","ar":"ب"},"file":{"en":"en/b.xlsx","ar":"ar/b.xlsx"}},
               {"id":"c","category":"x","kind":"nope","thumbnail":"letter","name":{"en":"C","ar":"ج"},"file":{"en":"c","ar":"c"}}]}""",
        )
        assertEquals(listOf("b"), one.templates.map { it.id })
    }
}
