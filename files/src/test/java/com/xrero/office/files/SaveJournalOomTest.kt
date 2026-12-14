package com.xrero.office.files

import org.junit.Assert.assertArrayEquals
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
 * F-060 (review of 14 Dec 2026): the save of a file from another app runs on the editor's IO thread ("xr-editor-io")
 * through SaveJournal. Reading the user's file there (the original before the save, the current file at the next open
 * after an interrupted save) caught only Exception. An OutOfMemoryError is an Error: it left every catch on that thread
 * and ended the app - mid-save, or on every open of a large file whose save had been interrupted (the journal was never
 * cleared). These tests throw OutOfMemoryError from the target's read / write: nothing may escape, the save is a normal
 * failed (or journal-less) save, and an open leaves the journal for an open that has the memory.
 *
 * Only the Target API of 87755e8 (read / write) is used here, so the same file proves the failure on the old code.
 */
class SaveJournalOomTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val key = "content://com.example.files/document/Large.docx"

    /** The user's file at another app. "rwt" empties it on every write. */
    private class Provider(var content: ByteArray) : SaveJournal.Target {
        var oomOnRead = false           // reading it needs more memory than there is
        var oomOnFirstWrite = false     // the first write runs out of memory after the truncate
        var failAfter: Int? = null      // every write stops after this many bytes (the app was ended)
        var writes = 0

        override fun read(): ByteArray {
            if (oomOnRead) throw OutOfMemoryError("Failed to allocate a 268435472 byte allocation (simulated)")
            return content.copyOf()
        }

        override fun write(bytes: ByteArray) {
            writes++
            content = ByteArray(0)                               // the truncating open ("rwt")
            if (oomOnFirstWrite && writes == 1) throw OutOfMemoryError("Failed to allocate (simulated, in the write)")
            val stop = failAfter
            if (stop != null) {
                content = bytes.copyOf(stop)
                throw IOException("the app was ended in the middle of the write")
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

    private fun noEscape(where: String, block: () -> Unit) {
        try {
            block()
        } catch (e: OutOfMemoryError) {
            fail("F-060: an OutOfMemoryError escaped $where: on the editor's IO thread it ends the app ($e)")
        }
    }

    @Test
    fun a_aSaveWhoseOriginalIsTooLargeToRead_stillSaves() {
        val original = docx("original " + "x".repeat(4000))
        val edited = docx("edited " + "y".repeat(5000))
        val target = Provider(original).apply { oomOnRead = true }
        val journal = SaveJournal(tmp.newFolder("xr-journal"))
        noEscape("SaveJournal.save (reading the original)") { journal.save(key, target, edited) }
        assertArrayEquals("the new bytes are saved", edited, target.content)
        assertFalse("no journal after a good save", journal.has(key))
    }

    @Test
    fun b_anOpenAfterAnInterruptedSave_tooLargeToRead_keepsTheJournalForTheNextOpen() {
        val original = docx("original " + "x".repeat(4000))
        val edited = docx("edited " + "y".repeat(5000))
        val dir = tmp.newFolder("xr-journal")
        val first = Provider(original).apply { failAfter = 0 }      // the write and the restore both stop: an empty file
        try { SaveJournal(dir).save(key, first, edited) } catch (_: IOException) { /* the app ended here */ }
        assertTrue("the premise: an interrupted save left its journal", SaveJournal(dir).has(key))

        val reopened = Provider(first.content).apply { oomOnRead = true }
        var r: SaveJournal.Recovery? = SaveJournal.Recovery(false, null, "not run")
        noEscape("SaveJournal.recover (reading the file at the next open)") { r = SaveJournal(dir).recover(key, reopened) { true } }
        assertNull("nothing could be read: nothing is decided", r)
        assertTrue("the journal stays for an open that has the memory", SaveJournal(dir).has(key))

        val later = Provider(first.content)
        val r2 = SaveJournal(dir).recover(key, later) { SaveJournal.looksWhole("docx", it) }
        assertNotNull("the next open finds the journal", r2)
        assertTrue("the original is written back", r2!!.restored)
        assertArrayEquals("the user's file holds its original bytes", original, later.content)
    }

    @Test
    fun c_aWriteThatRunsOutOfMemory_isAFailedSave_andTheOriginalIsWrittenBack() {
        val original = docx("original " + "x".repeat(4000))
        val edited = docx("edited " + "y".repeat(5000))
        val target = Provider(original).apply { oomOnFirstWrite = true }
        val journal = SaveJournal(tmp.newFolder("xr-journal"))
        noEscape("SaveJournal.save (the write)") {
            try {
                journal.save(key, target, edited)
                fail("the failed write must be reported")
            } catch (e: IOException) {
                assertTrue("reported as restored: $e", (e as SaveJournal.Failed).restored)
            }
        }
        assertArrayEquals("the user's file holds its original bytes", original, target.content)
    }
}
