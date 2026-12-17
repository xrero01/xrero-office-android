package com.xrero.office.editor

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * F-002 round 2: the unsaved edits kept on disk ([RecoveryStore]) - found again by the next editor of the document,
 * never when the document file changed since, removed by a save that wrote everything they held, kept (restamped) when
 * edits came after the save's capture; snapshot files replaced only once the new one is complete.
 */
class RecoveryStoreTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun base() = tmp.root
    private fun doc(name: String = "report.docx"): File = File(tmp.root, name).apply { writeBytes(byteArrayOf(1, 2, 3)) }
    private fun keys(f: File) = listOf("file:" + f.absolutePath)
    private val bin1 = "DOCY;v10;3;abc".toByteArray(Charsets.ISO_8859_1)
    private val bin2 = "DOCY;v10;4;abcd".toByteArray(Charsets.ISO_8859_1)
    private val now get() = System.currentTimeMillis()

    @Test
    fun onlyAnOfficeDocumentThatIsAFileGetsSnapshots() {
        // a content:// document (no file, no stamp): a snapshot of it would be reopened even after the document changed
        // elsewhere (find cannot tell), and the ON_STOP save would then write the old version over the new one
        assertFalse("content:// Word document", RecoveryStore.eligible(null, OfficeKind.WORD))
        val f = doc()
        assertTrue("a Word file", RecoveryStore.eligible(f, OfficeKind.WORD))
        assertFalse("a PDF file", RecoveryStore.eligible(f, OfficeKind.PDF))
        // F-002 part 2b (round 7): spreadsheets and presentations get the same snapshot as Word (LifecycleKillTest b5 / b6)
        assertTrue("a spreadsheet file", RecoveryStore.eligible(f, OfficeKind.CELL))
        assertTrue("a presentation file", RecoveryStore.eligible(f, OfficeKind.SLIDE))
        assertFalse("content:// spreadsheet", RecoveryStore.eligible(null, OfficeKind.CELL))
        assertFalse("content:// presentation", RecoveryStore.eligible(null, OfficeKind.SLIDE))
        // what find does with a stampless snapshot: it is reopened whatever the document holds now (why content://
        // documents get none)
        val keys = listOf("uri:content://com.example.docs/document/42")
        RecoveryStore(base(), keys).write(1, "cloud.docx", bin1, emptyMap(), null)
        assertNotNull(RecoveryStore(base(), keys).find(null, false, now, ArrayList()))
    }

    @Test
    fun aSnapshotIsFoundAgainWithItsPictures() {
        val f = doc()
        val pic = byteArrayOf(9, 8, 7)
        RecoveryStore(base(), keys(f)).write(1, "report.docx", bin1, mapOf("image1.png" to pic), RecoveryStore.stampOf(f))
        val notes = ArrayList<String>()
        val found = RecoveryStore(base(), keys(f)).find(RecoveryStore.stampOf(f), true, now, notes)
        assertNotNull("found: $notes", found)
        assertArrayEquals(bin1, found!!.bin.readBytes())
        assertEquals(bin1.size.toLong(), found.binSize)
        assertArrayEquals(pic, found.media["image1.png"])
        assertTrue(notes.isEmpty())
    }

    @Test
    fun anotherDocumentDoesNotGetIt() {
        val f = doc()
        val g = doc("other.docx")
        RecoveryStore(base(), keys(f)).write(1, "report.docx", bin1, emptyMap(), RecoveryStore.stampOf(f))
        assertNull(RecoveryStore(base(), keys(g)).find(RecoveryStore.stampOf(g), true, now, ArrayList()))
        // still there for its own document
        assertNotNull(RecoveryStore(base(), keys(f)).find(RecoveryStore.stampOf(f), true, now, ArrayList()))
    }

    @Test
    fun aFileChangedSinceMakesTheSnapshotStale() {
        val f = doc()
        RecoveryStore(base(), keys(f)).write(1, "report.docx", bin1, emptyMap(), RecoveryStore.stampOf(f))
        f.writeBytes(byteArrayOf(1, 2, 3, 4, 5))                // another app wrote the file
        val notes = ArrayList<String>()
        assertNull(RecoveryStore(base(), keys(f)).find(RecoveryStore.stampOf(f), true, now, notes))
        assertTrue(notes.toString(), notes.any { it.contains("stale") })
        assertEquals(0, File(base(), RecoveryStore.DIR).listFiles()!!.size)
    }

    @Test
    fun aGoneFileDropsItsSnapshot() {
        val f = doc()
        RecoveryStore(base(), keys(f)).write(1, "report.docx", bin1, emptyMap(), RecoveryStore.stampOf(f))
        f.delete()
        assertNull(RecoveryStore(base(), keys(f)).find(RecoveryStore.stampOf(f), true, now, ArrayList()))
    }

    @Test
    fun aContentDocumentHasNoStamp() {
        val k = listOf("uri:content://com.example/doc/7")
        RecoveryStore(base(), k).write(1, "x.docx", bin1, emptyMap(), null)
        assertNotNull(RecoveryStore(base(), k).find(null, false, now, ArrayList()))
    }

    @Test
    fun aSaveOfALaterCaptureRemovesIt() {
        val f = doc()
        val s = RecoveryStore(base(), keys(f))
        s.write(3, "report.docx", bin1, emptyMap(), RecoveryStore.stampOf(f))
        f.writeBytes(byteArrayOf(4, 4))                         // the save of capture 4 wrote the file
        assertNotNull(s.afterSave(4, RecoveryStore.stampOf(f)))
        assertNull(RecoveryStore(base(), keys(f)).find(RecoveryStore.stampOf(f), true, now, ArrayList()))
        assertFalse(File(base(), RecoveryStore.DIR).listFiles()!!.any { it.isDirectory })
    }

    @Test
    fun editsAfterTheSaveCaptureStayAndFollowTheFile() {
        val f = doc()
        val s = RecoveryStore(base(), keys(f))
        s.write(5, "report.docx", bin2, emptyMap(), RecoveryStore.stampOf(f))
        f.writeBytes(byteArrayOf(4, 4, 4))                      // the save of capture 4 (older) wrote the file
        f.setLastModified(f.lastModified() + 2000)
        assertNotNull(s.afterSave(4, RecoveryStore.stampOf(f)))
        val found = RecoveryStore(base(), keys(f)).find(RecoveryStore.stampOf(f), true, now, ArrayList())
        assertNotNull("the later edits are still reopened, the file's new stamp recorded", found)
        assertArrayEquals(bin2, found!!.bin.readBytes())
    }

    @Test
    fun noSnapshotFromThisEditorMeansASaveTouchesNothing() {
        val f = doc()
        RecoveryStore(base(), keys(f)).write(1, "report.docx", bin1, emptyMap(), RecoveryStore.stampOf(f))
        // a second editor of the document that found nothing to reopen (order -1)
        assertNull(RecoveryStore(base(), keys(f)).afterSave(9, RecoveryStore.stampOf(f)))
    }

    @Test
    fun aReopenedSnapshotGoesWithTheFirstSave() {
        val f = doc()
        RecoveryStore(base(), keys(f)).write(7, "report.docx", bin1, emptyMap(), RecoveryStore.stampOf(f))
        val again = RecoveryStore(base(), keys(f))                // after the process died
        assertNotNull(again.find(RecoveryStore.stampOf(f), true, now, ArrayList()))
        again.reopened()
        f.writeBytes(byteArrayOf(5))
        assertNotNull(again.afterSave(1, RecoveryStore.stampOf(f)))  // the new editor's first save: capture 1 > 0
        assertNull(RecoveryStore(base(), keys(f)).find(RecoveryStore.stampOf(f), true, now, ArrayList()))
    }

    @Test
    fun aNewSnapshotReplacesTheOldFilesOnlyWhenComplete() {
        val f = doc()
        val s = RecoveryStore(base(), keys(f))
        s.write(1, "report.docx", bin1, mapOf("a.png" to byteArrayOf(1)), RecoveryStore.stampOf(f))
        s.write(2, "report.docx", bin2, mapOf("b.png" to byteArrayOf(2)), RecoveryStore.stampOf(f))
        val dir = File(base(), RecoveryStore.DIR).listFiles()!!.single()
        val names = dir.walkTopDown().filter { it.isFile }.map { it.name }.toList()
        assertEquals(names.toString(), 3, names.size)       // the new bytes, the meta, the one picture still named
        assertTrue(names.toString(), "doc-2.bin" in names && "meta.json" in names && names.count { it.startsWith("m-") } == 1)
        val found = RecoveryStore(base(), keys(f)).find(RecoveryStore.stampOf(f), true, now, ArrayList())!!
        assertArrayEquals(bin2, found.bin.readBytes())
        assertEquals(setOf("b.png"), found.media.keys)
        assertFalse(names.any { it.endsWith(".tmp") })
    }

    /**
     * F-002 part 2b (round 8, repair 1): the process ends (SIGKILL, ~1 s after Home) while the snapshot's files are being
     * flushed to the storage. A killed process loses nothing it already handed to the kernel with write(); it loses
     * only the steps it had not reached. Tablet run 50047357941 / diag run 50053306779: the page's bytes were in the
     * app 0.9 s after Home, the flush (fsync) took 238 - 988 ms on the CI tablet while the app left the screen, and the
     * kill at 1.0 s found doc-1.bin.tmp complete but no meta naming it: the typed text was lost. The snapshot must be
     * complete and named by its meta BEFORE the first flush starts; the flush makes it durable afterwards.
     */
    @Test
    fun aKillDuringTheFlushToStorageKeepsTheNewSnapshot() {
        class Killed : RuntimeException("SIGKILL during the flush to storage")
        val f = doc()
        RecoveryStore(base(), keys(f)).write(1, "report.docx", bin1, emptyMap(), RecoveryStore.stampOf(f))
        val real = RecoveryStore.flushToStorage
        RecoveryStore.flushToStorage = { throw Killed() }
        try {
            RecoveryStore(base(), keys(f)).write(2, "report.docx", bin2, emptyMap(), RecoveryStore.stampOf(f))
        } catch (e: Killed) {
            // the process ended here
        } finally {
            RecoveryStore.flushToStorage = real
        }
        val notes = ArrayList<String>()
        val found = RecoveryStore(base(), keys(f)).find(RecoveryStore.stampOf(f), true, now, notes)
        assertNotNull("a snapshot after the kill: $notes", found)
        assertArrayEquals(
            "a kill during the flush to storage keeps the NEW snapshot (the text typed last), not the one before it",
            bin2, found!!.bin.readBytes(),
        )
    }

    @Test
    fun anUnfinishedOrIncompleteSnapshotIsNeverReopened() {
        val f = doc()
        RecoveryStore(base(), keys(f)).write(1, "report.docx", bin1, emptyMap(), RecoveryStore.stampOf(f))
        val dir = File(base(), RecoveryStore.DIR).listFiles()!!.single()
        File(dir, "doc-1.bin").writeBytes(byteArrayOf(1))       // cut short (size differs from the meta)
        val notes = ArrayList<String>()
        assertNull(RecoveryStore(base(), keys(f)).find(RecoveryStore.stampOf(f), true, now, notes))
        assertTrue(notes.toString(), notes.any { it.contains("incomplete") })
        // a folder without a meta (the first write never finished) is left alone while young, removed when old
        val young = File(File(base(), RecoveryStore.DIR), "young").apply { mkdirs() }
        val old = File(File(base(), RecoveryStore.DIR), "old").apply { mkdirs(); setLastModified(now - RecoveryStore.MAX_AGE_MS - 60_000) }
        RecoveryStore(base(), keys(f)).find(RecoveryStore.stampOf(f), true, now, ArrayList())
        assertTrue(young.exists())
        assertFalse(old.exists())
    }

    @Test
    fun aMonthOldSnapshotIsRemoved() {
        val f = doc()
        RecoveryStore(base(), keys(f)).write(1, "report.docx", bin1, emptyMap(), RecoveryStore.stampOf(f))
        val later = now + RecoveryStore.MAX_AGE_MS + 60_000
        val notes = ArrayList<String>()
        assertNull(RecoveryStore(base(), keys(f)).find(RecoveryStore.stampOf(f), true, later, notes))
        assertTrue(notes.toString(), notes.any { it.contains("old") })
    }

    @Test
    fun removeLeavesNothing() {
        val f = doc()
        val s = RecoveryStore(base(), keys(f))
        s.write(1, "report.docx", bin1, mapOf("a.png" to byteArrayOf(1)), RecoveryStore.stampOf(f))
        s.remove()
        assertFalse(File(base(), RecoveryStore.DIR).listFiles()!!.any { it.isDirectory })
        assertNull(s.afterSave(2, RecoveryStore.stampOf(f)))
    }
}
