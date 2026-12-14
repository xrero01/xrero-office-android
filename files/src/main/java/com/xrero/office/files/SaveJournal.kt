package com.xrero.office.files

import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile
import java.security.MessageDigest

/**
 * F-050: a save over another app's file (Origin.ORIGINAL: Open with, Files, an attachment) first truncates that file
 * ("rwt" / "wt") and only then writes the new bytes. A failed write, a failed read-back, or Android ending the app
 * between the two steps used to leave the user's own file empty or cut short.
 *
 * Before the truncating write, the file's current bytes ("orig") and the bytes being written ("new") are kept in
 * `<dir>/<sha-256 of the key>/` (fsync'd, the `key` marker last). The journal is deleted only after the read-back
 * passed. When the write throws, the original is written back at once ([save] throws [Failed] with `restored`).
 * When the app was ended mid-save, [recover] (called at the next open of that file) writes the original back if the
 * file is empty, not a valid document, or a cut-short copy of the new bytes, and hands the edits back so they are
 * kept as an Xrero Office copy. A file that someone else changed since (a valid document that is neither the original
 * nor the new bytes) is never overwritten.
 *
 * F-060 (review of 14 Dec 2026): the original is never held in memory. It is streamed into orig.bin ([Target.open]),
 * written back from that file ([Target.writeFile]), and [recover] compares the current file, orig.bin and new.bin by
 * streaming them (the current file is copied into the entry first). An OutOfMemoryError while reading the user's file
 * is caught like any other failed read (it is an Error, not an Exception): the save goes on without an original, an
 * open leaves the journal for the next open. Before, a large document needed about 2x its size on the IO thread to
 * save and 3x to open after an interrupted save, and an OutOfMemoryError there ended the app.
 *
 * Pure Kotlin (java.io): unit-tested on the JVM with a fake target (SaveJournalTest, SaveJournalOomTest).
 */
class SaveJournal(private val dir: File) {
    /** The user's file, as the provider gives it. */
    interface Target {
        /** Its current bytes (throws when it cannot be read). */
        fun read(): ByteArray

        /** Truncating write of [bytes], then read back and compared (throws on any failure). */
        fun write(bytes: ByteArray)

        /** Its current bytes as a stream (the caller closes it). A real provider streams; the default reads all. */
        fun open(): InputStream = ByteArrayInputStream(read())

        /** Truncating write of the bytes of [file], then read back and compared. A real provider streams. */
        fun writeFile(file: File) = write(file.readBytes())
    }

    /** The write failed; [restored] = the original bytes were written back and read back intact. */
    class Failed(cause: Throwable, val restored: Boolean) :
        IOException("save in place failed (original ${if (restored) "restored" else "NOT restored"}): $cause", cause)

    /**
     * What [recover] did: [edits] = a file in the journal folder with the bytes of an interrupted save, to keep as a
     * copy and then delete (null = none).
     */
    class Recovery(val restored: Boolean, val edits: File?, val reason: String)

    fun entry(key: String): File = File(dir, hex(sha256(key.toByteArray())))

    fun has(key: String): Boolean = File(entry(key), KEY).isFile

    /**
     * Writes [bytes] into [target] with its current content journalled first. Throws [Failed] when the write fails
     * (after writing the original back when it could be read). The journal's edits stay until [editsKept].
     */
    fun save(key: String, target: Target, bytes: ByteArray) {
        val e = entry(key)
        e.deleteRecursively()
        if (!e.mkdirs() && !e.isDirectory) throw IOException("no journal folder $e")
        val orig = File(e, ORIG)
        val hasOriginal = try {
            copyIn(target, orig, sync = true)
            true
        } catch (_: Exception) {
            false
        } catch (_: OutOfMemoryError) {
            false
        }
        writeSynced(File(e, NEW), bytes)
        writeSynced(File(e, KEY), key.toByteArray())
        try {
            target.write(bytes)
        } catch (t: Throwable) {
            var restored = false
            if (hasOriginal) {
                try {
                    target.writeFile(orig)
                    restored = true
                    orig.delete()
                } catch (_: Throwable) { /* the journal stays: the next open tries again */ }
            }
            throw Failed(t, restored)
        }
        e.deleteRecursively()
    }

    /** The edits of a failed save are now kept elsewhere (an Xrero Office copy): drop them, and the entry when done. */
    fun editsKept(key: String) {
        val e = entry(key)
        File(e, NEW).delete()
        if (!File(e, ORIG).exists()) e.deleteRecursively()
    }

    /**
     * At open: finishes an interrupted save of [key]. [valid] says whether a file holds a whole document of the
     * file's format. null when there is no journal, or the file cannot be read or written back now (the journal stays
     * for the next open). Nothing is held in memory: the files are compared by streaming them.
     */
    fun recover(key: String, target: Target, valid: (File) -> Boolean): Recovery? {
        val e = entry(key)
        if (!File(e, KEY).isFile) {
            if (e.exists()) e.deleteRecursively()   // a journal cut before its marker: the write had not started
            return null
        }
        val cur = File(e, CUR)
        try {
            try {
                copyIn(target, cur, sync = false)
            } catch (_: Exception) {
                return null
            } catch (_: OutOfMemoryError) {
                return null
            }
            val orig = File(e, ORIG).takeIf { it.isFile }
            val new = File(e, NEW).takeIf { it.isFile }
            val result = when {
                new != null && sameBytes(cur, new) -> Recovery(false, null, "the save had finished")
                orig != null && sameBytes(cur, orig) -> Recovery(false, keep(new), "the original was never touched")
                damaged(cur, new, valid) && orig != null -> {
                    try {
                        target.writeFile(orig)
                    } catch (_: Exception) {
                        return null
                    } catch (_: OutOfMemoryError) {
                        return null
                    }
                    Recovery(true, keep(new), "the file was empty or cut short: original written back")
                }
                damaged(cur, new, valid) -> Recovery(false, keep(new), "the file was cut short and its original was not readable")
                else -> Recovery(false, keep(new), "the file was changed elsewhere since: left as it is")
            }
            e.deleteRecursively()
            return result
        } finally {
            cur.delete()
        }
    }

    /** The edits of an interrupted save move out of the entry (deleted next): `<dir>/<entry>.edits.bin`. */
    private fun keep(new: File?): File? {
        if (new == null) return null
        val kept = File(dir, new.parentFile!!.name + EDITS)
        kept.delete()
        if (!new.renameTo(kept)) new.copyTo(kept, overwrite = true)
        return kept
    }

    private fun damaged(cur: File, new: File?, valid: (File) -> Boolean): Boolean =
        cur.length() == 0L || !valid(cur) ||
            (new != null && cur.length() < new.length() && samePrefix(cur, new, cur.length()))

    /** Streams the target's current bytes into [f] (temp file + rename; fsync'd when [sync]). */
    private fun copyIn(target: Target, f: File, sync: Boolean) {
        val tmp = File(f.parentFile, f.name + ".tmp")
        try {
            target.open().use { input ->
                FileOutputStream(tmp).use { out ->
                    input.copyTo(out, BUF)
                    out.flush()
                    if (sync) out.fd.sync()
                }
            }
            if (!tmp.renameTo(f)) throw IOException("journal rename failed: $f")
        } finally {
            if (tmp.exists()) tmp.delete()
        }
    }

    private fun writeSynced(f: File, bytes: ByteArray) {
        val tmp = File(f.parentFile, f.name + ".tmp")
        FileOutputStream(tmp).use { it.write(bytes); it.flush(); it.fd.sync() }
        if (!tmp.renameTo(f)) throw IOException("journal rename failed: $f")
    }

    companion object {
        private const val ORIG = "orig.bin"
        private const val NEW = "new.bin"
        private const val KEY = "key"
        private const val CUR = "cur.bin"
        private const val EDITS = ".edits.bin"
        private const val BUF = 64 * 1024

        fun sha256(b: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(b)
        fun hex(b: ByteArray): String = b.joinToString("") { "%02x".format(it) }

        private val ZIP_EXT = setOf("docx", "dotx", "xlsx", "xltx", "pptx", "potx", "ppsx", "odt", "ott", "odp", "otp")

        /** A whole document of [ext]: a ZIP with its end record (OOXML / ODF), %PDF ... %%EOF, else not empty. */
        fun looksWhole(ext: String, b: ByteArray): Boolean {
            if (b.isEmpty()) return false
            return when {
                ext.lowercase() in ZIP_EXT -> b.size >= 22 && b[0] == 'P'.code.toByte() && b[1] == 'K'.code.toByte() &&
                    hasEndRecord(b)
                ext.lowercase() == "pdf" -> String(b, 0, minOf(5, b.size), Charsets.ISO_8859_1) == "%PDF-" &&
                    String(b, maxOf(0, b.size - 1024), minOf(1024, b.size), Charsets.ISO_8859_1).contains("%%EOF")
                else -> true
            }
        }

        /** [looksWhole] of a file, reading only its head and its last 64 KB. */
        fun looksWhole(ext: String, f: File): Boolean {
            val size = f.length()
            if (size <= 0L) return false
            val e = ext.lowercase()
            if (e !in ZIP_EXT && e != "pdf") return true
            return RandomAccessFile(f, "r").use { raf ->
                val head = ByteArray(minOf(5L, size).toInt())
                raf.readFully(head)
                val tail = ByteArray(minOf(size, 65_557L).toInt())
                raf.seek(size - tail.size)
                raf.readFully(tail)
                if (e in ZIP_EXT) {
                    size >= 22 && head[0] == 'P'.code.toByte() && head[1] == 'K'.code.toByte() && hasEndRecord(tail)
                } else {
                    String(head, Charsets.ISO_8859_1) == "%PDF-" &&
                        String(tail, maxOf(0, tail.size - 1024), minOf(1024, tail.size), Charsets.ISO_8859_1).contains("%%EOF")
                }
            }
        }

        /** The two files hold the same bytes (compared by streaming). */
        fun sameBytes(a: File, b: File): Boolean = a.length() == b.length() && samePrefix(a, b, a.length())

        /** The first [n] bytes of [a] and [b] are the same (both must have at least [n]). */
        fun samePrefix(a: File, b: File, n: Long): Boolean {
            val ba = ByteArray(BUF)
            val bb = ByteArray(BUF)
            FileInputStream(a).use { ia ->
                FileInputStream(b).use { ib ->
                    var left = n
                    while (left > 0) {
                        val want = minOf(left, BUF.toLong()).toInt()
                        if (!readFully(ia, ba, want) || !readFully(ib, bb, want)) return false
                        for (i in 0 until want) if (ba[i] != bb[i]) return false
                        left -= want
                    }
                }
            }
            return true
        }

        private fun readFully(input: InputStream, buf: ByteArray, n: Int): Boolean {
            var off = 0
            while (off < n) {
                val r = input.read(buf, off, n - off)
                if (r < 0) return false
                off += r
            }
            return true
        }

        private fun hasEndRecord(b: ByteArray): Boolean {
            val from = maxOf(0, b.size - 65_557)
            for (i in b.size - 22 downTo from) {
                if (b[i] == 0x50.toByte() && b[i + 1] == 0x4b.toByte() && b[i + 2] == 0x05.toByte() && b[i + 3] == 0x06.toByte()) {
                    return true
                }
            }
            return false
        }
    }
}
