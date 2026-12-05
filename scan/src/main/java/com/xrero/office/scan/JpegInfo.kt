package com.xrero.office.scan

/**
 * Pixel size and colour layout of a JPEG, read from its frame header (SOF segment).
 * The PDF writer needs these to embed the JPEG bytes as they are (DCTDecode), without decoding them.
 */
internal data class JpegInfo(val width: Int, val height: Int, val components: Int) {

    companion object {
        /** SOF0..SOF15 without DHT (C4), JPG (C8) and DAC (CC), which share the range but are not frame headers. */
        private fun isFrameHeader(marker: Int) = marker in 0xC0..0xCF && marker != 0xC4 && marker != 0xC8 && marker != 0xCC

        /** Throws [IllegalArgumentException] for anything that is not a usable greyscale or RGB (YCbCr) JPEG. */
        fun parse(bytes: ByteArray): JpegInfo {
            val n = bytes.size
            fun u8(i: Int) = bytes[i].toInt() and 0xFF
            require(n >= 4 && u8(0) == 0xFF && u8(1) == 0xD8) { "not a JPEG (no SOI marker)" }
            var i = 2
            while (i < n) {
                require(u8(i) == 0xFF) { "bad JPEG marker at byte $i" }
                var j = i + 1
                while (j < n && u8(j) == 0xFF) j++          // fill bytes
                if (j >= n) break
                val marker = u8(j)
                i = j + 1
                if (marker == 0x01 || marker in 0xD0..0xD8) continue   // TEM, RSTn, SOI: no length field
                require(marker != 0xD9 && marker != 0xDA) { "JPEG has no frame header before its image data" }
                require(i + 1 < n) { "truncated JPEG" }
                val length = (u8(i) shl 8) or u8(i + 1)
                require(length >= 2 && i + length <= n) { "truncated JPEG segment" }
                if (isFrameHeader(marker)) {
                    require(length >= 8) { "short JPEG frame header" }
                    val height = (u8(i + 3) shl 8) or u8(i + 4)
                    val width = (u8(i + 5) shl 8) or u8(i + 6)
                    val components = u8(i + 7)
                    require(width > 0 && height > 0) { "JPEG without a size" }
                    require(components == 1 || components == 3) { "unsupported JPEG colour layout ($components components)" }
                    return JpegInfo(width, height, components)
                }
                i += length
            }
            throw IllegalArgumentException("JPEG has no frame header")
        }
    }
}
