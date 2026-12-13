package com.xrero.office.files

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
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
 * Pure Kotlin (java.io): unit-tested on the JVM with a fake target (SaveJournalTest).
 */
class SaveJournal(private val dir: File) {
    /** The user's file, as the provider gives it. */
    interface Target {
        /** Its current bytes (throws when it cannot be read). */
        fun read(): ByteArray

        /** Truncating write of [bytes], then read back and compared (throws on any failure). */
        fun write(bytes: ByteArray)
    }

    /** The write failed; [restored] = the original bytes were written back and read back intact. */
    class Failed(cause: Throwable, val restored: Boolean) :
        IOException("save in place failed (original ${if (restored) "restored" else "NOT restored"}): $cause", cause)

    /** What [recover] did: [edits] = bytes of an interrupted save to keep as a copy (null = none). */
    class Recovery(val restored: Boolean, val edits: ByteArray?, val reason: String)

    fun entry(key: String): File = File(dir, hex(sha256(key.toByteArray())))

    fun has(key: String): Boolean = File(entry(key), KEY).isFile

    /**
     * Writes [bytes] into [target] with its current content journalled first. Throws [Failed] when the write fails
     * (after writing the original back when it could be read). The journal's edits stay until [editsKept].
     */
    fun save(key: String, target: Target, bytes: ByteArray) {
        val original = try { target.read() } catch (_: Exception) { null }
        val e = entry(key)
        e.deleteRecursively()
        if (!e.mkdirs() && !e.isDirectory) throw IOException("no journal folder $e")
        if (original != null) writeSynced(File(e, ORIG), original)
        writeSynced(File(e, NEW), bytes)
        writeSynced(File(e, KEY), key.toByteArray())
        try {
            target.write(bytes)
        } catch (t: Throwable) {
            var restored = false
            if (original != null) {
                try {
                    target.write(original)
                    restored = true
                    File(e, ORIG).delete()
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
     * At open: finishes an interrupted save of [key]. [valid] says whether bytes are a whole document of the file's
     * format. null when there is no journal, or the file cannot be read now (the journal stays for the next open).
     */
    fun recover(key: String, target: Target, valid: (ByteArray) -> Boolean): Recovery? {
        val e = entry(key)
        if (!File(e, KEY).isFile) {
            if (e.exists()) e.deleteRecursively()   // a journal cut before its marker: the write had not started
            return null
        }
        val cur = try { target.read() } catch (_: Exception) { return null }
        val orig = File(e, ORIG).takeIf { it.isFile }?.readBytes()
        val new = File(e, NEW).takeIf { it.isFile }?.readBytes()
        val result = when {
            new != null && cur.contentEquals(new) -> Recovery(false, null, "the save had finished")
            orig != null && cur.contentEquals(orig) -> Recovery(false, new, "the original was never touched")
            damaged(cur, new, valid) && orig != null -> {
                try { target.write(orig) } catch (_: Exception) { return null }
                Recovery(true, new, "the file was empty or cut short: original written back")
            }
            damaged(cur, new, valid) -> Recovery(false, new, "the file was cut short and its original was not readable")
            else -> Recovery(false, new, "the file was changed elsewhere since: left as it is")
        }
        e.deleteRecursively()
        return result
    }

    private fun damaged(cur: ByteArray, new: ByteArray?, valid: (ByteArray) -> Boolean): Boolean =
        cur.isEmpty() || !valid(cur) ||
            (new != null && cur.size < new.size && new.copyOfRange(0, cur.size).contentEquals(cur))

    private fun writeSynced(f: File, bytes: ByteArray) {
        val tmp = File(f.parentFile, f.name + ".tmp")
        FileOutputStream(tmp).use { it.write(bytes); it.flush(); it.fd.sync() }
        if (!tmp.renameTo(f)) throw IOException("journal rename failed: $f")
    }

    companion object {
        private const val ORIG = "orig.bin"
        private const val NEW = "new.bin"
        private const val KEY = "key"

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
