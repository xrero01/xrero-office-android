package com.xrero.office.files

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

class VerifiedWriteTest {
    @Test
    fun aFaithfulWritePasses() {
        val sink = ByteArrayOutputStream()
        val bytes = "مرحبا بالعالم - Hello".toByteArray()
        VerifiedWrite.write(bytes, { sink }, { ByteArrayInputStream(sink.toByteArray()) })
        assertArrayEquals(bytes, sink.toByteArray())
    }

    @Test
    fun aTruncatedReadBackFails() {
        val bytes = ByteArray(1000) { it.toByte() }
        try {
            VerifiedWrite.verify(bytes) { ByteArrayInputStream(bytes.copyOf(999)) }
            fail("short read-back must fail")
        } catch (e: VerifiedWrite.Mismatch) {
            assertTrue(e.actualSize == 999L)
        }
    }

    @Test
    fun anOldTailFails() {
        // a provider that ignores truncation: new short content followed by the old tail
        val bytes = "new".toByteArray()
        try {
            VerifiedWrite.verify(bytes) { ByteArrayInputStream("new content tail".toByteArray()) }
            fail("old tail must fail")
        } catch (e: VerifiedWrite.Mismatch) {
            // expected
        }
    }

    @Test
    fun sameSizeDifferentBytesFails() {
        try {
            VerifiedWrite.verify("abc".toByteArray()) { ByteArrayInputStream("abd".toByteArray()) }
            fail("different bytes must fail")
        } catch (e: VerifiedWrite.Mismatch) {
            // expected
        }
    }
}
