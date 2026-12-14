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
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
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

    private val valid: (File) -> Boolean = { SaveJournal.looksWhole("docx", it) }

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
        assertArrayEquals("F-050: the edits must come back to be kept as a copy", edited, r.edits!!.readBytes())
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
        // F-060: the same rules on a file (only its head and last 64 KB are read)
        fun file(b: ByteArray) = tmp.newFile().apply { writeBytes(b) }
        assertTrue(SaveJournal.looksWhole("docx", file(d)))
        assertFalse(SaveJournal.looksWhole("docx", file(d.copyOf(d.size - 10))))
        assertFalse(SaveJournal.looksWhole("xlsx", file(ByteArray(0))))
        assertTrue(SaveJournal.looksWhole("pdf", file("%PDF-1.7\n...\n%%EOF\n".toByteArray())))
        assertFalse(SaveJournal.looksWhole("pdf", file("%PDF-1.7\n...".toByteArray())))
        val big = docx("big " + "z".repeat(200_000))
        assertTrue(SaveJournal.looksWhole("docx", file(big)))
        assertFalse(SaveJournal.looksWhole("docx", file(big.copyOf(big.size / 2))))
    }

    /** F-060: a provider whose whole-file read must never be used: the journal streams it in and writes back from a file. */
    private class Streaming(var content: ByteArray) : SaveJournal.Target {
        var failAfter: Int? = null
        var writes = 0
        var fileWrites = 0

        override fun read(): ByteArray = throw AssertionError("F-060: the user's file was read whole into memory")

        override fun open(): InputStream = ByteArrayInputStream(content.copyOf())

        override fun write(bytes: ByteArray) {
            writes++
            content = ByteArray(0)
            val stop = failAfter
            if (stop != null) {
                content = bytes.copyOf(stop)
                throw IOException("EPIPE in the middle of the write")
            }
            content = bytes.copyOf()
        }

        override fun writeFile(file: File) {
            fileWrites++
            content = file.readBytes()
        }
    }

    @Test
    fun theOriginalIsStreamed_andWrittenBackFromTheJournalFile() {
        val original = docx("original " + "x".repeat(4000))
        val edited = docx("edited " + "y".repeat(5000))
        val target = Streaming(original).apply { failAfter = 100 }
        try {
            SaveJournal(tmp.newFolder("xr-journal")).save(key, target, edited)
            fail("the failed write must be reported")
        } catch (e: SaveJournal.Failed) {
            assertTrue(e.restored)
        }
        assertEquals("one write of the new bytes", 1, target.writes)
        assertEquals("the original written back from orig.bin", 1, target.fileWrites)
        assertArrayEquals(original, target.content)
    }

    @Test
    fun theNextOpen_comparesAndRestoresByStreaming() {
        val original = docx("original " + "x".repeat(4000))
        val edited = docx("edited " + "y".repeat(5000))
        val dir = tmp.newFolder("xr-journal")
        val target = FakeProvider(original).apply { failAfter = 300; failRestore = true }
        try { SaveJournal(dir).save(key, target, edited) } catch (_: IOException) { /* the app ended here */ }
        val reopened = Streaming(target.content)                 // empty: the restore was cut too
        val r = SaveJournal(dir).recover(key, reopened, valid)
        assertNotNull(r)
        assertTrue(r!!.restored)
        assertEquals(1, reopened.fileWrites)
        assertArrayEquals(original, reopened.content)
        assertArrayEquals(edited, r.edits!!.readBytes())
        assertFalse("the journal is done", SaveJournal(dir).has(key))
        assertNull(SaveJournal(dir).recover(key, reopened, valid))
        // a finished save: the file equals new.bin - nothing to do, no edits
        val done = FakeProvider(original).apply { failAfter = 0; failRestore = true }
        try { SaveJournal(dir).save(key, done, edited) } catch (_: IOException) { }
        val r2 = SaveJournal(dir).recover(key, Streaming(edited), valid)
        assertNotNull(r2)
        assertFalse(r2!!.restored)
        assertNull(r2.edits)
    }
}
