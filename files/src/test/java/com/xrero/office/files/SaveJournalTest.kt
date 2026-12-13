package com.xrero.office.files

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * F-050: saving over another app's file (Open with / Files) truncates it ("rwt" / "wt") before the new bytes are
 * written. A fake provider target that empties the file on open and then throws in the middle of the write: the
 * user's file must end up with its ORIGINAL bytes (and the edits must be handed back to be kept as a copy), never
 * empty or cut short.
 */
class SaveJournalTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val key = "content://com.example.files/document/Report.docx"

    /** The user's file at another app: "rwt" empties it, then the write may stop after [failAfter] bytes. */
    private class FakeProvider(var content: ByteArray) : SaveJournal.Target {
        var failAfter: Int? = null      // the write throws after this many bytes (null = writes everything)
        var failRestore = false         // every later write fails too (the app ended before it could write back)
        var writes = 0

        override fun read(): ByteArray = content.copyOf()

        override fun write(bytes: ByteArray) {
            writes++
            content = ByteArray(0)                               // the truncating open ("rwt")
            val stop = failAfter
            if (writes > 1 && failRestore) throw IOException("provider gone")
            if (writes == 1 && stop != null) {
                content = bytes.copyOf(stop)                     // part of the new bytes reached the file
                throw IOException("EPIPE in the middle of the write")
            }
            content = bytes.copyOf()
        }
    }

    private fun docx(text: String): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { z ->
            z.putNextEntry(ZipEntry("word/document.xml"))
            z.write(("<w:document><w:t>$text</w:t></w:document>").toByteArray())
            z.closeEntry()
        }
        return out.toByteArray()
    }

    private val valid: (ByteArray) -> Boolean = { SaveJournal.looksWhole("docx", it) }

    @Test
    fun aWriteThatThrowsAfterTheTruncate_leavesTheOriginalBytes() {
        val original = docx("original " + "x".repeat(4000))
        val edited = docx("edited " + "y".repeat(5000))
        val target = FakeProvider(original).apply { failAfter = 100 }
        val journal = SaveJournal(tmp.newFolder("xr-journal"))
        try {
            journal.save(key, target, edited)
            fail("F-050: the failed write must be reported")
        } catch (e: IOException) {
            // reported: the caller keeps the edits as a copy
        }
        assertEquals("F-050: the user's file is ${target.content.size} bytes after a failed save (original ${original.size})",
            original.size, target.content.size)
        assertArrayEquals("F-050: the user's file must hold its original bytes", original, target.content)
    }

    @Test
    fun theAppEndedMidSave_theNextOpenWritesTheOriginalBack_andHandsTheEditsBack() {
        val original = docx("original " + "x".repeat(4000))
        val edited = docx("edited " + "y".repeat(5000))
        val dir = tmp.newFolder("xr-journal")
        val target = FakeProvider(original).apply { failAfter = 0; failRestore = true }
        try { SaveJournal(dir).save(key, target, edited) } catch (_: IOException) { /* the app ended here */ }
        assertEquals(0, target.content.size)                     // what F-050 left: an empty file
        // the next start of the app: the file opens again
        val provider = FakeProvider(target.content)
        val r = SaveJournal(dir).recover(key, provider, valid)
        assertNotNull("F-050: no journal of the interrupted save", r)
        assertTrue(r!!.restored)
        assertArrayEquals("F-050: the original must be written back", original, provider.content)
        assertArrayEquals("F-050: the edits must come back to be kept as a copy", edited, r.edits)
        assertNull(SaveJournal(dir).recover(key, provider, valid))   // once
    }

    @Test
    fun aGoodSave_leavesNoJournal_andTheNewBytes() {
        val dir = tmp.newFolder("xr-journal")
        val target = FakeProvider(docx("a"))
        val edited = docx("b")
        val journal = SaveJournal(dir)
        journal.save(key, target, edited)
        assertArrayEquals(edited, target.content)
        assertFalse(journal.has(key))
        assertNull(journal.recover(key, target, valid))
    }

    @Test
    fun aFileChangedElsewhereSince_isNeverOverwritten() {
        val dir = tmp.newFolder("xr-journal")
        val original = docx("original")
        val target = FakeProvider(original).apply { failAfter = 10; failRestore = true }
        try { SaveJournal(dir).save(key, target, docx("edited")) } catch (_: IOException) { }
        val theirs = docx("someone else's newer version")
        val provider = FakeProvider(theirs)
        val r = SaveJournal(dir).recover(key, provider, valid)
        assertNotNull("F-050: no journal of the interrupted save", r)
        assertFalse(r!!.restored)
        assertArrayEquals(theirs, provider.content)
        assertNotNull(r.edits)
    }

    @Test
    fun wholeDocumentCheck() {
        val d = docx("z")
        assertTrue(SaveJournal.looksWhole("docx", d))
        assertFalse(SaveJournal.looksWhole("docx", d.copyOf(d.size - 10)))
        assertFalse(SaveJournal.looksWhole("xlsx", ByteArray(0)))
        assertTrue(SaveJournal.looksWhole("pdf", "%PDF-1.7\n...\n%%EOF\n".toByteArray()))
        assertFalse(SaveJournal.looksWhole("pdf", "%PDF-1.7\n...".toByteArray()))
    }
}
