package com.xrero.office.files

import android.provider.DocumentsContract
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.xrero.office.files.Support.CapturingLauncher
import com.xrero.office.files.Support.TestGate
import com.xrero.office.files.Support.context
import com.xrero.office.files.Support.handOver
import com.xrero.office.files.Support.readUri
import com.xrero.office.files.Support.waitHandOverFinished
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Read-only sources are copied into "Xrero Office" on the first edit, with a one-time notice (plan S11). */
@RunWith(AndroidJUnit4::class)
class CopyOnFirstEditTest {
    private val gate = TestGate(open = true)
    private val launcher = CapturingLauncher()

    @Before
    fun setUp() {
        Support.cleanSlate()
        Support.install(gate, launcher)
    }

    @After
    fun tearDown() = Support.uninstall(launcher)

    private fun openReadOnly(name: String): FileRef {
        handOver("VIEW", "ro", name)
        val r = launcher.next()
        waitHandOverFinished()
        assertEquals(Origin.READ_ONLY, r.file.origin)
        return r.file
    }

    @Test
    fun theFirstEditCopiesTheSource_tellsOnce_andLaterSavesGoToTheCopy() {
        val ref = openReadOnly("Letter.docx")
        val original = readUri(ref.uri!!)
        val session = DocumentSession(context, ref)

        val notice = session.noteEdited()
        assertNotNull("no notice on the first edit", notice)
        assertEquals(CopyNotice.Reason.READ_ONLY_SOURCE, notice!!.reason)
        assertEquals(context.getString(R.string.files_copy_notice_title), notice.title(context))
        assertEquals(Origin.OWN, session.origin)
        val copy = session.ref.file!!
        assertEquals("Letter.docx", copy.name)
        assertTrue(XreroDocuments.isOwn(context, copy))
        assertArrayEquals("the copy is not the source", original, copy.readBytes())
        assertNull("the notice came twice", session.noteEdited())

        val edited = Support.docxWithThumbnail("my edit " + System.nanoTime())
        val saved = session.save(edited)
        assertTrue("expected Saved, got $saved", saved is SaveResult.Saved)
        assertArrayEquals(edited, copy.readBytes())
        // the source's grant went with its Recent row: the other app hands it over again to show it is unchanged
        handOver("VIEW", "ro", "Letter.docx")
        val again = launcher.next()
        waitHandOverFinished()
        assertArrayEquals("the read-only source changed", original, readUri(again.file.uri!!))
        RecentFiles.get(context).remove(again.file.key)

        // Recent: the copy replaced the source's row
        val keys = RecentFiles.get(context).items.value.map { it.key }
        assertTrue(keys.contains(XreroDocuments.keyFor(context, copy)))
        assertFalse(keys.contains(ref.key))

        // the system Files app sees the copy in "Xrero Office"
        val children = DocumentsContract.buildChildDocumentsUri(
            XreroDocumentsProvider.authority(context), XreroDocumentsProvider.ROOT_DOC_ID,
        )
        val names = mutableListOf<String>()
        context.contentResolver.query(children, null, null, null, null)!!.use { c ->
            val i = c.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
            while (c.moveToNext()) names.add(c.getString(i))
        }
        assertTrue("copy not listed: $names", names.contains("Letter.docx"))
        session.close()
    }

    @Test
    fun aSaveWithoutAnEditNoticeStillCopies_andTellsOnce() {
        val ref = openReadOnly("Direct.docx")
        val session = DocumentSession(context, ref)
        val bytes = Support.docxWithThumbnail("direct " + System.nanoTime())
        val first = session.save(bytes)
        assertTrue("expected SavedAsCopy, got $first", first is SaveResult.SavedAsCopy)
        assertNotNull((first as SaveResult.SavedAsCopy).notice)
        assertArrayEquals(bytes, first.ref.file!!.readBytes())
        val second = session.save(bytes)
        assertTrue("expected Saved, got $second", second is SaveResult.Saved)
        session.close()
    }

    @Test
    fun anExistingFileIsNeverReplaced_theCopyGetsTheNextName() {
        val mine = XreroDocuments.create(context, "Budget.docx", OfficeFormats.DOCX, "mine".toByteArray(), "Document")
        val ref = openReadOnly("Budget.docx")
        val session = DocumentSession(context, ref)
        session.noteEdited()
        assertEquals("Budget 2.docx", session.ref.file!!.name)
        assertArrayEquals("mine".toByteArray(), File(mine.path).readBytes())
        session.close()
    }

    @Test
    fun whenWritingTheOriginalFails_theEditsAreSavedAsACopy_andTheUserIsTold() {
        val ro = openReadOnly("Refuses.docx")
        // pretend the provider had said "writable": the write is refused by the read-only fixture
        val pretend = ro.copy(origin = Origin.ORIGINAL)
        val session = DocumentSession(context, pretend)
        val bytes = Support.docxWithThumbnail("fallback " + System.nanoTime())
        val r = session.save(bytes)
        assertTrue("expected SavedAsCopy, got $r", r is SaveResult.SavedAsCopy)
        val notice = (r as SaveResult.SavedAsCopy).notice!!
        assertEquals(CopyNotice.Reason.SAVE_FAILED, notice.reason)
        assertEquals(context.getString(R.string.files_save_fallback_title), notice.title(context))
        assertArrayEquals(bytes, r.ref.file!!.readBytes())
        session.close()
    }
}
