package com.xrero.office.home

import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import com.xrero.office.testing.Fixed
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

/** Home's own files: blanks and template copies in "Xrero Office" (files/Documents), Recent, remove + Undo. */
@RunWith(RobolectricTestRunner::class)
class LocalHomeFilesTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private var now = Fixed.NOW
    private fun files() = LocalHomeFiles(context, assets = { path -> File(Fixed.repo, path).inputStream() }, clock = { now++ })

    @Test
    fun anArabicBlankIsXrerosRightToLeftBlankUnderAFreeName() = runBlocking<Unit> {
        val home = files()
        val a = home.createBlank(FileKind.DOCUMENT, arabic = true, baseName = "مستند")!!
        val b = home.createBlank(FileKind.DOCUMENT, arabic = true, baseName = "مستند")!!
        assertEquals("مستند.docx", a.name)
        assertEquals("مستند 2.docx", b.name)
        val made = File(home.documentsFolder(), a.name)
        assertArrayEquals(Fixed.repoFile("web/templates/ar/new.docx").readBytes(), made.readBytes())
        assertEquals("file", a.uri.scheme)
    }

    @Test
    fun aMissingBlankIsNullNotACrash() = runBlocking<Unit> {
        val home = LocalHomeFiles(context, assets = { throw java.io.FileNotFoundException(it) })
        assertNull(home.createBlank(FileKind.SPREADSHEET, arabic = false, baseName = "Spreadsheet"))
    }

    @Test
    fun aTemplateCopyIsNamedAfterTheTemplateInItsLanguage() = runBlocking<Unit> {
        val home = files()
        val letter = Fixed.catalog().templates.first { it.id == "letter" }
        val en = home.createFromTemplate(letter, "en")!!
        val ar = home.createFromTemplate(letter, "ar")!!
        assertEquals("Official letter.docx", en.name)
        assertEquals("خطاب رسمي.docx", ar.name)
        assertArrayEquals(
            Fixed.repoFile("web/templates/ar/gallery/letter.docx").readBytes(),
            File(home.documentsFolder(), ar.name).readBytes(),
        )
    }

    @Test
    fun recentIsNewestFirstAndRemoveCanBeUndone() = runBlocking<Unit> {
        val home = files()
        val a = home.createBlank(FileKind.PRESENTATION, true, "عرض")!!
        val b = home.createBlank(FileKind.SPREADSHEET, true, "جدول")!!
        home.touch(a)
        home.touch(b)
        assertEquals(listOf("جدول.xlsx", "عرض.pptx"), home.recents.value.map { it.name })
        home.touch(a)
        assertEquals(listOf("عرض.pptx", "جدول.xlsx"), home.recents.value.map { it.name })
        val row = home.recents.value[1]
        val index = home.remove(row)
        assertEquals(1, index)
        assertEquals(listOf("عرض.pptx"), home.recents.value.map { it.name })
        // the file itself stays: Remove from Recent never deletes
        assertTrue(File(home.documentsFolder(), "جدول.xlsx").isFile)
        home.restore(row, index)
        assertEquals(listOf("عرض.pptx", "جدول.xlsx"), home.recents.value.map { it.name })
        // the list survives a restart
        assertEquals(home.recents.value, files().recents.value)
    }

    @Test
    fun rowsWhoseFileIsGoneDropOutAndResolveToNull() = runBlocking<Unit> {
        val home = files()
        val a = home.createBlank(FileKind.DOCUMENT, true, "مؤقت")!!
        home.touch(a)
        val row = home.recents.value.single()
        assertNotNull(home.resolve(row))
        File(home.documentsFolder(), a.name).delete()
        assertNull(home.resolve(row))
        home.refresh()
        assertTrue(home.recents.value.isEmpty())
    }

    @Test
    fun recentKeepsTwentyRows() = runBlocking<Unit> {
        val home = files()
        repeat(LocalHomeFiles.LIMIT + 3) { i -> home.touch(home.createBlank(FileKind.DOCUMENT, true, "ملف $i")!!) }
        assertEquals(LocalHomeFiles.LIMIT, home.recents.value.size)
        assertEquals("ملف 22.docx", home.recents.value.first().name)
    }

    @Test
    fun ownFilesAreSharedThroughTheFileProvider() = runBlocking<Unit> {
        val home = files()
        home.touch(home.createBlank(FileKind.DOCUMENT, true, "مشاركة")!!)
        val chooser = home.shareIntent(home.recents.value.single())!!
        val send = chooser.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)!!
        val uri = send.getParcelableExtra(Intent.EXTRA_STREAM, android.net.Uri::class.java)!!
        assertEquals("content", uri.scheme)
        assertEquals(context.packageName + LocalHomeFiles.AUTHORITY_SUFFIX, uri.authority)
        assertEquals(FileKind.DOCUMENT.mime, send.type)
    }

    @Test
    fun fileNamesAreCleaned() {
        assertEquals("a b", LocalHomeFiles.cleanBase("a/b", FileKind.DOCUMENT))
        assertEquals("word", LocalHomeFiles.cleanBase("  ...", FileKind.DOCUMENT))
        assertEquals("Report", LocalHomeFiles.cleanBase("Report.", FileKind.DOCUMENT))
    }
}
