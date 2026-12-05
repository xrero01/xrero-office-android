package com.xrero.office.files

import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest

/**
 * Write, then read back and compare (plan §9.5 D: "Save in place: rwt, then read back size + hash. On mismatch, keep
 * the copy and tell the user."). Pure Kotlin: unit-tested on the JVM with in-memory streams.
 */
object VerifiedWrite {
    class Mismatch(val expectedSize: Int, val actualSize: Long) :
        IOException("verify failed: wrote $expectedSize bytes, read back $actualSize")

    /** Writes [bytes] to the stream [open] returns (closed here), then checks what [readBack] returns. */
    fun write(bytes: ByteArray, open: () -> OutputStream?, readBack: () -> InputStream?) {
        val out = open() ?: throw IOException("no output stream")
        out.use { it.write(bytes); it.flush() }
        verify(bytes, readBack)
    }

    /** Throws [Mismatch] when the bytes [readBack] yields differ from [bytes] (size, then SHA-256). */
    fun verify(bytes: ByteArray, readBack: () -> InputStream?) {
        val input = readBack() ?: throw IOException("no input stream for verify")
        val (size, digest) = input.use { digest(it) }
        if (size != bytes.size.toLong() || !digest.contentEquals(sha256(bytes))) throw Mismatch(bytes.size, size)
    }

    fun sha256(bytes: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(bytes)

    /** Size and SHA-256 of a stream (not closed here). */
    fun digest(input: InputStream): Pair<Long, ByteArray> {
        val md = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(64 * 1024)
        var total = 0L
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            md.update(buf, 0, n)
            total += n
        }
        return total to md.digest()
    }

    fun hex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it) }
}
