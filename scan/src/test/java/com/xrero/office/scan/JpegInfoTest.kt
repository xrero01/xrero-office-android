package com.xrero.office.scan

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class JpegInfoTest {

    @Test
    fun readsSizeAndColourLayoutOfAnRgbJpeg() {
        assertEquals(JpegInfo(1240, 1754, 3), JpegInfo.parse(TestJpegs.page(1240, 1754)))
    }

    @Test
    fun readsALandscapePage() {
        assertEquals(JpegInfo(2000, 1500, 3), JpegInfo.parse(TestJpegs.page(2000, 1500)))
    }

    @Test
    fun readsAGreyJpeg() {
        assertEquals(JpegInfo(300, 400, 1), JpegInfo.parse(TestJpegs.grey(300, 400)))
    }

    @Test
    fun rejectsBytesThatAreNotAJpeg() {
        assertThrows(IllegalArgumentException::class.java) { JpegInfo.parse("%PDF-1.4".toByteArray()) }
        assertThrows(IllegalArgumentException::class.java) { JpegInfo.parse(ByteArray(0)) }
    }

    @Test
    fun rejectsATruncatedJpeg() {
        val jpeg = TestJpegs.page(400, 300)
        assertThrows(IllegalArgumentException::class.java) { JpegInfo.parse(jpeg.copyOf(10)) }
    }

    @Test
    fun rejectsAJpegWithoutAFrameHeader() {
        // SOI, then straight into the scan data (SOS) with no SOF segment
        val bytes = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xDA.toByte(), 0, 8, 1, 1, 0, 0, 63, 0)
        assertThrows(IllegalArgumentException::class.java) { JpegInfo.parse(bytes) }
    }
}
