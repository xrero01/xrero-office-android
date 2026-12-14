package com.xrero.office.files

import android.net.Uri
import android.os.ParcelFileDescriptor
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
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * F-050 on a REAL provider: the file belongs to another app (com.xrero.office.fixtures, its own ContentProvider, handed
 * over with EDIT and a write grant, as a file manager does) and is truncated by a real "rwt" open through the
 * ContentResolver. SaveJournalTest covers the journal's rules on the JVM with a fake target; this covers what the JVM
 * cannot: the provider's truncating open, the read-back through the provider, and the next open's repair through
 * [DocumentSession.openInput].
 *
 * "The app was ended mid-save" cannot be a real process kill here (the test runs in the app's process). The test puts
 * the user's file and the journal into the exact state such a kill leaves: the journal written (marker last), the
 * provider's file opened "rwt" and only the first half of the new bytes in it, and the restore never run (the test's
 * target throws on every later write). The next open is a new [DocumentSession] for the same file, as after a restart.
 */
@RunWith(AndroidJUnit4::class)
class SaveJournalDeviceTest {
    private val gate = TestGate(open = true)
    private val launcher = CapturingLauncher()

    @Before
    fun setUp() {
        Support.cleanSlate()
        Support.install(gate, launcher)
    }

    @After
    fun tearDown() = Support.uninstall(launcher)

    /** Another app's writable document, opened in place (Origin.ORIGINAL). */
    private fun openOriginal(name: String): FileRef {
        handOver("EDIT", "rw", name, write = true)
        val r = launcher.next()
        waitHandOverFinished()
        assertEquals(Origin.ORIGINAL, r.file.origin)
        DocumentSession.journal(context).entry(r.file.key).deleteRecursively()
        return r.file
    }

    /** The provider's truncating open, as DocumentSession.writeVerified opens it, and the first [n] bytes written. */
    private fun truncateAndWritePart(uri: Uri, bytes: ByteArray, n: Int) {
        val pfd = try {
            context.contentResolver.openFileDescriptor(uri, "rwt")
        } catch (e: Exception) {
            context.contentResolver.openFileDescriptor(uri, "wt")
        }
        assertNotNull("the provider gave no descriptor for $uri", pfd)
        ParcelFileDescriptor.AutoCloseOutputStream(pfd!!).use { it.write(bytes, 0, n); it.flush() }
    }

    private class Ended : RuntimeException("the app was ended here")

    @Test
    fun aSaveEndedMidWrite_theNextOpenWritesTheOriginalBack_andKeepsTheEditsAsACopy() {
        val ref = openOriginal("Interrupted.docx")
        val uri = ref.uri!!
        val original = readUri(uri)
        assertTrue("the premise: the user's file is a whole document", SaveJournal.looksWhole("docx", original))
        val edited = Support.docxWithThumbnail("edited, then the app was ended " + System.nanoTime())
        val real = DocumentSession.target(context, uri)
        var writes = 0
        val dying = object : SaveJournal.Target {
            override fun read(): ByteArray = real.read()
            override fun write(bytes: ByteArray) {
                writes++
                if (writes == 1) truncateAndWritePart(uri, bytes, bytes.size / 2)
                throw Ended()                                   // the process is gone: nothing after this runs
            }
        }
        try {
            DocumentSession.journal(context).save(ref.key, dying, edited)
            fail("the save went through")
        } catch (e: SaveJournal.Failed) {
            assertFalse("the restore must not have run (the app was ended)", e.restored)
        }
        val cut = readUri(uri)
        assertTrue("the premise: the provider's file is cut short now (${cut.size} of ${edited.size} B)",
            cut.size < edited.size && !SaveJournal.looksWhole("docx", cut))
        assertTrue("the journal is left for the next open", DocumentSession.journal(context).has(ref.key))

        // the next open of that file
        val session = DocumentSession(context, ref)
        try {
            val loaded = session.openInput().use { it.readBytes() }
            assertArrayEquals("the editor gets the original bytes", original, loaded)
            assertArrayEquals("the original bytes are back in the user's own file (read through the provider)", original, readUri(uri))
            assertFalse("the journal is done", DocumentSession.journal(context).has(ref.key))
            val notice = session.noteEdited()
            assertNotNull("the user is told that the edits were kept as a copy", notice)
            assertEquals(CopyNotice.Reason.SAVE_FAILED, notice!!.reason)
            val copy = notice.copy.file
            assertNotNull("the copy is a file in the Xrero Office folder", copy)
            assertArrayEquals("the interrupted save's edits are kept in the copy", edited, copy!!.readBytes())
            assertTrue("the copy is listed in Recent", RecentFiles.get(context).items.value.any { it.key == notice.copy.key })
        } finally {
            session.close()
        }
    }

    @Test
    fun aWriteThatThrowsAfterTheTruncate_writesTheOriginalBackAtOnce() {
        val ref = openOriginal("Thrown.docx")
        val uri = ref.uri!!
        val original = readUri(uri)
        val edited = Support.docxWithThumbnail("edited, then the write threw " + System.nanoTime())
        val real = DocumentSession.target(context, uri)
        var writes = 0
        val failing = object : SaveJournal.Target {
            override fun read(): ByteArray = real.read()
            override fun write(bytes: ByteArray) {
                writes++
                if (writes == 1) {
                    truncateAndWritePart(uri, bytes, bytes.size / 3)
                    throw java.io.IOException("the provider failed in the middle of the write")
                }
                real.write(bytes)                                // the restore: the real verified write
            }
        }
        try {
            DocumentSession.journal(context).save(ref.key, failing, edited)
            fail("the save went through")
        } catch (e: SaveJournal.Failed) {
            assertTrue("the original was written back and read back intact", e.restored)
        }
        assertArrayEquals("the user's own file holds its original bytes again", original, readUri(uri))
        assertEquals("one failed write, one restore", 2, writes)
        DocumentSession.journal(context).editsKept(ref.key)
        assertFalse("nothing left in the journal", DocumentSession.journal(context).has(ref.key))
    }
}
