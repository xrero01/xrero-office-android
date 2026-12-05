package com.xrero.office.scan

import java.io.FilterOutputStream
import java.io.OutputStream
import java.time.ZonedDateTime
import java.util.Locale

/**
 * A small PDF 1.4 writer for scanned pages, the Android twin of iOS `DocumentScanner.writePDF`:
 * one JPEG per page, embedded as it is (DCTDecode, no second encoding), on a page 595 pt wide (A4 width) with the
 * image's own proportions. Pages are streamed one at a time, so a long scan never holds every page in memory.
 *
 * Usage: [addPage] once per page, then [finish] once. The caller owns (and closes) the output stream.
 */
internal class ScanPdfWriter(out: OutputStream) {

    private val out = CountingStream(out)
    private val offsets = HashMap<Int, Long>()
    private val pages = ArrayList<Int>()
    private var nextObject = 3                     // 1 = catalog, 2 = page tree (both written by finish)
    private var finished = false

    init {
        ascii("%PDF-1.4\n")
        // a comment with high bytes marks the file as binary for transfer tools (PDF 32000-1, 7.5.2)
        this.out.write(byteArrayOf('%'.code.toByte(), 0xE2.toByte(), 0xE3.toByte(), 0xCF.toByte(), 0xD3.toByte(), '\n'.code.toByte()))
    }

    val pageCount: Int get() = pages.size

    /** Adds one page showing [jpeg] edge to edge. Throws [IllegalArgumentException] if the bytes are not a usable JPEG. */
    fun addPage(jpeg: ByteArray) {
        check(!finished) { "the PDF is already finished" }
        val info = JpegInfo.parse(jpeg)
        val height = pageHeight(info.width, info.height)
        val colours = if (info.components == 1) "DeviceGray" else "DeviceRGB"
        val image = nextObject++
        val content = nextObject++
        val page = nextObject++

        begin(image)
        ascii("<</Type/XObject/Subtype/Image/Width ${info.width}/Height ${info.height}/ColorSpace/$colours" +
            "/BitsPerComponent 8/Filter/DCTDecode/Length ${jpeg.size}>>\nstream\n")
        out.write(jpeg)
        ascii("\nendstream\nendobj\n")

        val draw = "q $PAGE_WIDTH 0 0 $height 0 0 cm /Im0 Do Q\n"
        begin(content)
        ascii("<</Length ${draw.length}>>\nstream\n$draw\nendstream\nendobj\n")

        begin(page)
        ascii("<</Type/Page/Parent 2 0 R/MediaBox[0 0 $PAGE_WIDTH $height]" +
            "/Resources<</XObject<</Im0 $image 0 R>>/ProcSet[/PDF/ImageB/ImageC]>>/Contents $content 0 R>>\nendobj\n")
        pages += page
    }

    /** Writes the page tree, the document info (title, creator) and the cross-reference table. */
    fun finish(title: String, created: ZonedDateTime? = null, creator: String = CREATOR) {
        check(!finished) { "the PDF is already finished" }
        check(pages.isNotEmpty()) { "a PDF needs at least one page" }
        begin(2)
        ascii("<</Type/Pages/Kids[${pages.joinToString(" ") { "$it 0 R" }}]/Count ${pages.size}>>\nendobj\n")
        begin(1)
        ascii("<</Type/Catalog/Pages 2 0 R>>\nendobj\n")
        val info = nextObject++
        begin(info)
        val date = created?.let { "/CreationDate ${text(pdfDate(it))}/ModDate ${text(pdfDate(it))}" } ?: ""
        ascii("<</Title ${text(title)}/Creator ${text(creator)}/Producer ${text(creator)}$date>>\nendobj\n")

        val xref = out.count
        val size = nextObject
        ascii("xref\n0 $size\n0000000000 65535 f\r\n")
        for (n in 1 until size) {
            val at = checkNotNull(offsets[n]) { "object $n was never written" }
            ascii(String.format(Locale.ROOT, "%010d 00000 n\r\n", at))
        }
        ascii("trailer\n<</Size $size/Root 1 0 R/Info $info 0 R>>\nstartxref\n$xref\n%%EOF\n")
        out.flush()
        finished = true
    }

    private fun begin(number: Int) {
        offsets[number] = out.count
        ascii("$number 0 obj\n")
    }

    private fun ascii(s: String) = out.write(s.toByteArray(Charsets.US_ASCII))

    private class CountingStream(target: OutputStream) : FilterOutputStream(target) {
        var count = 0L
            private set

        override fun write(b: Int) {
            out.write(b)
            count++
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            out.write(b, off, len)
            count += len
        }
    }

    companion object {
        /** A4 width in points, as on iOS (UIGraphicsPDFRenderer bounds 595 x 842). */
        const val PAGE_WIDTH = 595
        const val DEFAULT_PAGE_HEIGHT = 842
        const val CREATOR = "Xrero Office"
        /** PDF 1.4 implementation limit for page sides (Acrobat: 14,400 units). */
        private const val MAX_SIDE = 14_400

        /** The page height for an image of [width] x [height] pixels on a 595 pt wide page (iOS: rounded, A4 when unknown). */
        fun pageHeight(width: Int, height: Int): Int =
            if (width <= 0 || height <= 0) DEFAULT_PAGE_HEIGHT
            else Math.round(PAGE_WIDTH.toDouble() * height / width).toInt().coerceIn(1, MAX_SIDE)

        /** A PDF text string: plain ASCII as a literal string, anything else (Arabic) as UTF-16BE hex with a BOM. */
        fun text(s: String): String {
            if (s.all { it.code in 0x20..0x7E }) {
                val escaped = s.replace("\\", "\\\\").replace("(", "\\(").replace(")", "\\)")
                return "($escaped)"
            }
            val sb = StringBuilder("<FEFF")
            for (b in s.toByteArray(Charsets.UTF_16BE)) sb.append(String.format(Locale.ROOT, "%02X", b.toInt() and 0xFF))
            return sb.append('>').toString()
        }

        /** D:YYYYMMDDHHmmSS+HH'mm' (PDF 32000-1, 7.9.4), always in Latin digits. */
        fun pdfDate(t: ZonedDateTime): String {
            val offset = t.offset.totalSeconds
            val sign = if (offset < 0) '-' else '+'
            val abs = Math.abs(offset)
            return String.format(
                Locale.ROOT, "D:%04d%02d%02d%02d%02d%02d%c%02d'%02d'",
                t.year, t.monthValue, t.dayOfMonth, t.hour, t.minute, t.second, sign, abs / 3600, (abs % 3600) / 60,
            )
        }
    }
}
