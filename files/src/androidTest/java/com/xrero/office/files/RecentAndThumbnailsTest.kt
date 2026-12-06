package com.xrero.office.files

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.xrero.office.files.Support.CapturingLauncher
import com.xrero.office.files.Support.TestGate
import com.xrero.office.files.Support.context
import com.xrero.office.files.Support.fixtureUri
import com.xrero.office.files.Support.handOver
import com.xrero.office.files.Support.waitHandOverFinished
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Recent: 20 rows, newest first, permissions given back when a row leaves; first-page thumbnails. */
@RunWith(AndroidJUnit4::class)
class RecentAndThumbnailsTest {
    private val gate = TestGate(open = true)
    private val launcher = CapturingLauncher()

    @Before
    fun setUp() {
        Support.cleanSlate()
        Support.install(gate, launcher)
    }

    @After
    fun tearDown() = Support.uninstall(launcher)

    @Test
    fun atMostTwentyRows_newestFirst_oneRowPerFile() {
        val recents = RecentFiles.get(context)
        val files = (1..22).map { XreroDocuments.create(context, "Doc $it", OfficeFormats.DOCX, "x".toByteArray(), "Document") }
        files.forEach { recents.add(XreroFiles.ownRef(context, it)!!) }
        recents.add(XreroFiles.ownRef(context, files[21])!!)          // the same file again: still one row
        val names = recents.items.value.map { it.name }
        assertEquals(RecentFiles.LIMIT, names.size)
        assertEquals("Doc 22.docx", names.first())
        assertEquals(names.toSet().size, names.size)
        assertFalse(names.contains("Doc 1.docx"))
    }

    @Test
    fun removingARowGivesItsPersistedPermissionBack_andAGoneFileLeavesAtRefresh() {
        handOver("VIEW", "rw", "Release.docx", write = true, persist = true)
        val r = launcher.next().file
        waitHandOverFinished()
        DocumentSession(context, r).close()
        val uri = fixtureUri("rw", "Release.docx")
        assertTrue(context.contentResolver.persistedUriPermissions.any { it.uri == uri })
        RecentFiles.get(context).remove(uri.toString())
        assertFalse("permission kept after the row left", context.contentResolver.persistedUriPermissions.any { it.uri == uri })

        val f = XreroDocuments.create(context, "Gone", OfficeFormats.DOCX, "x".toByteArray(), "Document")
        RecentFiles.get(context).add(XreroFiles.ownRef(context, f)!!)
        f.delete()
        val kept = RecentFiles.get(context).refresh().map { it.name }
        assertFalse(kept.contains("Gone.docx"))
    }

    @Test
    fun aRowWhoseFileIsGoneDoesNotOpen_andIsDropped() {
        val f = XreroDocuments.create(context, "Vanish", OfficeFormats.DOCX, "x".toByteArray(), "Document")
        val recents = RecentFiles.get(context)
        recents.add(XreroFiles.ownRef(context, f)!!)
        val row = recents.items.value.first()
        f.delete()
        assertFalse(XreroFiles.openRecent(context, row))
        assertNull(recents.items.value.firstOrNull { it.key == row.key })
        assertTrue(launcher.none(2))
    }

    @Test
    fun aRecentRowOpensBehindTheWall() {
        val f = XreroDocuments.create(context, "Again", OfficeFormats.DOCX, "x".toByteArray(), "Document")
        val recents = RecentFiles.get(context)
        recents.add(XreroFiles.ownRef(context, f)!!)
        assertTrue(XreroFiles.openRecent(context, recents.items.value.first()))
        val r = launcher.next(10)
        assertEquals(OpenRequest.Source.RECENT, r.source)
        assertEquals(Origin.OWN, r.file.origin)
    }

    /**
     * A picture inside a file is read at most 8 MB deep, whatever size the zip declares for it (a lying or bomb-like
     * entry must not be read whole into memory): this one says 1 KB and holds 9 MB, so no thumbnail comes from it.
     */
    @Test
    fun aPictureEntryLargerThan8MB_isNotReadWhole_evenWhenTheZipSaysItIsSmall() {
        val lying = XreroDocuments.create(context, "Lying", OfficeFormats.DOCX, Support.docxWithLyingPicture(9 * 1024 * 1024), "Document")
        java.util.zip.ZipFile(lying).use { z ->
            assertEquals("the zip does not lie as intended", 1024L, z.getEntry("docProps/thumbnail.jpeg").size)
        }
        assertNull(Thumbnails.forOwnFile(context, lying, 80, 104))
        // the same picture without the padding is used
        val honest = XreroDocuments.create(context, "Honest", OfficeFormats.DOCX, Support.docxWithLyingPicture(0), "Document")
        assertNotNull(Thumbnails.forOwnFile(context, honest, 80, 104))
    }

    @Test
    fun thumbnails_fromThePdfPage_theEmbeddedPicture_andTheEditorsCapture() {
        val pdf = XreroDocuments.create(context, "Page", OfficeFormats.PDF, Support.pdf("first page"), "Document")
        assertNotNull(Thumbnails.forOwnFile(context, pdf, 80, 104))

        val docx = XreroDocuments.create(context, "Pic", OfficeFormats.DOCX, Support.docxWithThumbnail("pic"), "Document")
        assertNotNull(Thumbnails.forOwnFile(context, docx, 80, 104))

        // a .docx without a picture inside: nothing, until the editor stores what it drew
        val plain = XreroDocuments.create(context, "Plain", OfficeFormats.DOCX, "not a zip".toByteArray(), "Document")
        assertNull(Thumbnails.forOwnFile(context, plain, 80, 104))
        val png = java.io.ByteArrayOutputStream().also {
            android.graphics.Bitmap.createBitmap(60, 80, android.graphics.Bitmap.Config.ARGB_8888)
                .compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
        }.toByteArray()
        Thumbnails.storeCaptured(context, XreroDocuments.keyFor(context, plain)!!, png)
        plain.setLastModified(System.currentTimeMillis() + 2000)    // a new cache key
        assertNotNull(Thumbnails.forOwnFile(context, plain, 80, 104))

        // another app's document: the picture inside, read through the grant
        handOver("VIEW", "ro", "Thumb.docx")
        val r = launcher.next().file
        waitHandOverFinished()
        DocumentSession(context, r).close()
        val row = RecentFiles.get(context).items.value.first { it.key == r.key }
        assertNotNull(Thumbnails.forRecent(context, row, 80, 104))
    }
}
