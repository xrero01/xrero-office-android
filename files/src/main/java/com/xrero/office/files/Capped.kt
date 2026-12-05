package com.xrero.office.files

import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/**
 * Reads and copies that stop at a byte limit, whatever size the source declares (a zip entry's size, a provider's
 * SIZE column): never more than `max + 1` bytes are taken from the stream. Pure Kotlin: unit-tested on the JVM.
 */
object Capped {
    private const val BUFFER = 64 * 1024

    /**
     * The whole of `input` when it holds at most `max` bytes, else null (the rest is left unread). Held in fixed
     * chunks while reading (no doubling buffer): a refused source costs at most `max` bytes of memory.
     */
    fun read(input: InputStream, max: Int): ByteArray? {
        val chunks = ArrayList<ByteArray>()
        var total = 0L
        while (true) {
            val chunk = ByteArray(minOf(BUFFER.toLong(), max - total + 1).toInt())
            var filled = 0
            while (filled < chunk.size) {
                val n = input.read(chunk, filled, chunk.size - filled)
                if (n < 0) break
                filled += n
            }
            total += filled
            if (total > max) return null
            if (filled < chunk.size) {                       // the end of the stream
                if (filled > 0) chunks.add(chunk.copyOf(filled))
                val out = ByteArray(total.toInt())
                var at = 0
                for (c in chunks) { System.arraycopy(c, 0, out, at, c.size); at += c.size }
                return out
            }
            chunks.add(chunk)
        }
    }

    /** Copies `input` to `output` and returns the bytes copied; throws IOException("too large") past `max` bytes. */
    fun copy(input: InputStream, output: OutputStream, max: Long): Long {
        val buf = ByteArray(BUFFER)
        var total = 0L
        while (true) {
            val n = input.read(buf, 0, minOf(buf.size.toLong(), max - total + 1).toInt())
            if (n < 0) return total
            total += n
            if (total > max) throw IOException("too large: more than $max bytes")
            output.write(buf, 0, n)
        }
    }
}
