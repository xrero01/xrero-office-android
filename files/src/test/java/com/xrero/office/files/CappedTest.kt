package com.xrero.office.files

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream

class CappedTest {
    /** An endless stream (a zip bomb, a provider that never ends) that counts what was taken from it. */
    private class Endless : InputStream() {
        var taken = 0L
        override fun read(): Int { taken++; return 0 }
        override fun read(b: ByteArray, off: Int, len: Int): Int { taken += len; b.fill(0, off, off + len); return len }
    }

    @Test
    fun readGivesTheWholeStreamUpToTheCap() {
        val bytes = ByteArray(200_000) { (it % 251).toByte() }
        assertArrayEquals(bytes, Capped.read(ByteArrayInputStream(bytes), 200_000))
        assertArrayEquals(bytes, Capped.read(ByteArrayInputStream(bytes), 300_000))
        assertArrayEquals(ByteArray(0), Capped.read(ByteArrayInputStream(ByteArray(0)), 10))
    }

    @Test
    fun readGivesNothingPastTheCap_andTakesAtMostOneByteMore() {
        assertNull(Capped.read(ByteArrayInputStream(ByteArray(200_001)), 200_000))
        val endless = Endless()
        assertNull(Capped.read(endless, 8 * 1024 * 1024))
        assertEquals(8L * 1024 * 1024 + 1, endless.taken)
    }

    @Test
    fun copyCopiesUpToTheCap() {
        val bytes = ByteArray(150_000) { (it % 13).toByte() }
        val out = ByteArrayOutputStream()
        assertEquals(150_000L, Capped.copy(ByteArrayInputStream(bytes), out, 150_000))
        assertArrayEquals(bytes, out.toByteArray())
    }

    @Test
    fun copyFailsPastTheCap_withoutWritingMoreThanTheCap() {
        val endless = Endless()
        val out = ByteArrayOutputStream()
        try {
            Capped.copy(endless, out, 1_000_000)
            fail("an endless source must be cut")
        } catch (e: IOException) {
            assertTrue(e.message, e.message.orEmpty().contains("too large"))
        }
        assertEquals(1_000_001L, endless.taken)
        assertTrue(out.size() <= 1_000_000)
    }
}
