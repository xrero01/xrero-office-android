package com.xrero.office.home

import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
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
    private fun files(app: Context = context) =
        LocalHomeFiles(app, assets = { path -> File(Fixed.repo, path).inputStream() }, clock = { now++ })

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

    /**
     * F-008 / M1: a document opened with "Open with" from Downloads, the Files app or WhatsApp arrives with a grant
     * that cannot be persisted (no FLAG_GRANT_PERSISTABLE_URI_PERMISSION); the files layer keeps it as a grant of the
     * app itself until a reboot (XreroFiles.accept -> UriAccess.selfGrant). Its Recent row stays while the app holds
     * that grant - it was dropped at the first return to Home, so the real-user flow found nothing to reopen (A4,
     * B10). A picked file keeps its persisted permission as before; a row with neither leaves Recent.
     */
    @Test
    fun openWithRowsStayInRecentWhileTheAppHoldsTheirGrant() = runBlocking<Unit> {
        val app = HeldGrants(context)
        val home = files(app)
        val openWith = Uri.parse("content://com.android.providers.downloads.documents/document/msf%3A1000000033")
        val picked = Uri.parse("content://com.android.externalstorage.documents/document/primary%3ADocuments%2Fbudget.xlsx")
        val gone = Uri.parse("content://com.android.providers.downloads.documents/document/msf%3A1000000034")
        context.contentResolver.takePersistableUriPermission(
            picked, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
        )
        app.held += openWith
        home.touch(OpenableFile(gone, "old.pptx", FileKind.PRESENTATION))
        home.touch(OpenableFile(picked, "budget.xlsx", FileKind.SPREADSHEET))
        home.touch(OpenableFile(openWith, "real-200p.docx", FileKind.DOCUMENT))
        home.refresh()
        assertEquals(
            "F-008: Home's Recent after the return to Home (Open with row, picked row; the row without any grant goes)",
            listOf("real-200p.docx", "budget.xlsx"), home.recents.value.map { it.name },
        )
    }

    /**
     * The same row after the app's process ended (Android ends a process in the background; the grant stays with the
     * app) and after a reboot or a force-stop (Android ends every grant that was not persisted): listed again after the
     * first, gone after the second - as in the files layer's Recent (RecentFiles, PersistedPermissionTest phase B).
     */
    @Test
    fun anOpenWithRowOutlivesTheProcessButNotTheEndOfItsGrant() = runBlocking<Unit> {
        val app = HeldGrants(context)
        val uri = Uri.parse("content://com.whatsapp.provider.media/item/42")
        app.held += uri
        files(app).touch(OpenableFile(uri, "تقرير الربع.docx", FileKind.DOCUMENT))
        // the process ended: a new instance reads the list back, and Home checks it again when it resumes
        val again = files(app)
        again.refresh()
        assertEquals("F-008: Recent after the process ended", listOf("تقرير الربع.docx"), again.recents.value.map { it.name })
        // a reboot or a force-stop: the grant has ended, the row cannot be opened any more
        app.held.clear()
        val afterReboot = files(app)
        afterReboot.refresh()
        assertTrue("a row whose grant ended is still listed", afterReboot.recents.value.isEmpty())
    }

    /**
     * The app as Android sees it: the URI grants it holds right now (Context.checkUriPermission), persisted ones
     * apart (those are the content resolver's). Robolectric's own answer is "granted" for every URI.
     */
    private class HeldGrants(base: Context) : ContextWrapper(base) {
        val held = mutableSetOf<Uri>()

        override fun getApplicationContext(): Context = this

        override fun checkUriPermission(uri: Uri?, pid: Int, uid: Int, modeFlags: Int): Int =
            if (uri != null && uri in held) PackageManager.PERMISSION_GRANTED else PackageManager.PERMISSION_DENIED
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
