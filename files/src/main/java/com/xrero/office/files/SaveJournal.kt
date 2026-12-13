package com.xrero.office.files

import java.io.File
import java.io.IOException

/**
 * PROOF BRANCH ONLY (F-050 fails-before): the same API as the fix, with main's behaviour - the save writes straight
 * over the user's file (DocumentSession.writeVerified: "rwt" / "wt" truncate first) and keeps nothing to restore.
 */
class SaveJournal(@Suppress("unused") private val dir: File) {
    interface Target {
        fun read(): ByteArray
        fun write(bytes: ByteArray)
    }

    class Failed(cause: Throwable, val restored: Boolean) : IOException("save in place failed: $cause", cause)

    class Recovery(val restored: Boolean, val edits: ByteArray?, val reason: String)

    fun has(@Suppress("UNUSED_PARAMETER") key: String): Boolean = false

    fun save(@Suppress("UNUSED_PARAMETER") key: String, target: Target, bytes: ByteArray) {
        try { target.write(bytes) } catch (t: Throwable) { throw Failed(t, false) }
    }

    fun recover(
        @Suppress("UNUSED_PARAMETER") key: String,
        @Suppress("UNUSED_PARAMETER") target: Target,
        @Suppress("UNUSED_PARAMETER") valid: (ByteArray) -> Boolean,
    ): Recovery? = null

    companion object {
        fun looksWhole(ext: String, b: ByteArray): Boolean {
            if (b.isEmpty()) return false
            if (ext != "docx" && ext != "xlsx" && ext != "pptx" && ext != "pdf") return true
            if (ext == "pdf") return String(b, Charsets.ISO_8859_1).let { it.startsWith("%PDF-") && it.contains("%%EOF") }
            if (b.size < 22 || b[0] != 'P'.code.toByte() || b[1] != 'K'.code.toByte()) return false
            for (i in b.size - 22 downTo maxOf(0, b.size - 65_557)) {
                if (b[i] == 0x50.toByte() && b[i + 1] == 0x4b.toByte() && b[i + 2] == 0x05.toByte() && b[i + 3] == 0x06.toByte()) return true
            }
            return false
        }
    }
}
