package com.xrero.office.scan

import org.apache.pdfbox.Loader
import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject
import org.apache.pdfbox.rendering.PDFRenderer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.awt.Color
import java.io.ByteArrayOutputStream
import java.io.File
import java.time.ZoneOffset
import java.time.ZonedDateTime

class ScanPdfWriterTest {

    private val created = ZonedDateTime.of(2026, 12, 5, 14, 30, 5, 0, ZoneOffset.ofHours(4))

    private fun pdf(pages: List<ByteArray>, title: String): ByteArray {
        val out = ByteArrayOutputStream()
        val writer = ScanPdfWriter(out)
        pages.forEach(writer::addPage)
        writer.finish(title, created)
        val bytes = out.toByteArray()
        sample(title, bytes)
        return bytes
    }

    /** Keeps a copy for the CI's independent checker (qpdf --check), when the build asks for it. */
    private fun sample(title: String, bytes: ByteArray) {
        val dir = System.getProperty("xr.scan.samples") ?: return
        File(dir).mkdirs()
        File(dir, "$title.pdf").writeBytes(bytes)
    }

    @Test
    fun twoPagesBecomeOnePdfWithTwoPages() {
        val bytes = pdf(listOf(TestJpegs.page(1240, 1754), TestJpegs.page(1240, 1754)), "Scan 2026-12-05")
        Loader.loadPDF(bytes).use { doc -> assertEquals(2, doc.numberOfPages) }
    }

    @Test
    fun pagesAre595PointsWideWithTheImageProportions() {
        val portrait = TestJpegs.page(1240, 1754)          // 595 * 1754 / 1240 = 841.6 -> 842
        val landscape = TestJpegs.page(2000, 1500)         // 595 * 1500 / 2000 = 446.25 -> 446
        Loader.loadPDF(pdf(listOf(portrait, landscape), "Scan sizes")).use { doc ->
            val first = doc.getPage(0).mediaBox
            assertEquals(595f, first.width, 0f)
            assertEquals(842f, first.height, 0f)
            val second = doc.getPage(1).mediaBox
            assertEquals(595f, second.width, 0f)
            assertEquals(446f, second.height, 0f)
        }
    }

    @Test
    fun pageHeightFollowsIosRounding() {
        assertEquals(842, ScanPdfWriter.pageHeight(1240, 1754))
        assertEquals(446, ScanPdfWriter.pageHeight(2000, 1500))
        assertEquals(298, ScanPdfWriter.pageHeight(1000, 500))   // 297.5 rounds half up, as Swift's rounded()
        assertEquals(842, ScanPdfWriter.pageHeight(0, 100))       // unknown size: A4
        assertEquals(14_400, ScanPdfWriter.pageHeight(10, 100_000))
    }

    @Test
    fun jpegBytesAreEmbeddedUnchanged() {
        val jpeg = TestJpegs.page(800, 600)
        Loader.loadPDF(pdf(listOf(jpeg), "Scan embed")).use { doc ->
            val image = onlyImage(doc, 0)
            assertEquals("jpg", image.suffix)
            assertEquals(800, image.width)
            assertEquals(600, image.height)
            assertEquals("DeviceRGB", image.colorSpace.name)
            assertArrayEquals(jpeg, image.cosObject.createRawInputStream().use { it.readBytes() })
        }
    }

    @Test
    fun greyJpegUsesDeviceGray() {
        Loader.loadPDF(pdf(listOf(TestJpegs.grey(300, 400)), "Scan grey")).use { doc ->
            assertEquals("DeviceGray", onlyImage(doc, 0).colorSpace.name)
        }
    }

    @Test
    fun theImageFillsThePageWhenRendered() {
        val red = TestJpegs.page(600, 800, paper = Color(220, 30, 30), ink = Color(10, 10, 160))
        Loader.loadPDF(pdf(listOf(red), "Scan render")).use { doc ->
            val img = PDFRenderer(doc).renderImage(0, 1f)
            assertEquals(595, img.width)
            // a corner shows the paper colour, the band near the top shows the ink: the image covers the whole page
            assertClose(Color(220, 30, 30), Color(img.getRGB(5, img.height - 5)))
            assertClose(Color(10, 10, 160), Color(img.getRGB(img.width / 2, img.height / 10 + img.height / 16)))
        }
    }

    @Test
    fun englishTitleAndCreatorAreInTheDocumentInfo() {
        Loader.loadPDF(pdf(listOf(TestJpegs.page(400, 500)), "Scan 2026-12-05")).use { doc ->
            assertEquals("Scan 2026-12-05", doc.documentInformation.title)
            assertEquals("Xrero Office", doc.documentInformation.creator)
            assertEquals("Xrero Office", doc.documentInformation.producer)
            val c = doc.documentInformation.creationDate
            assertEquals(2026, c.get(java.util.Calendar.YEAR))
            assertEquals(11, c.get(java.util.Calendar.MONTH))
            assertEquals(5, c.get(java.util.Calendar.DAY_OF_MONTH))
        }
    }

    @Test
    fun arabicTitleRoundTrips() {
        Loader.loadPDF(pdf(listOf(TestJpegs.page(400, 500)), "مسح 2026-12-05")).use { doc ->
            assertEquals("مسح 2026-12-05", doc.documentInformation.title)
        }
    }

    @Test
    fun crossReferenceOffsetsPointAtTheirObjects() {
        // PDFBox repairs a broken xref silently, so the table is checked byte by byte here
        val bytes = pdf(listOf(TestJpegs.page(640, 480), TestJpegs.page(480, 640), TestJpegs.grey(100, 100)), "Scan xref")
        val text = String(bytes, Charsets.ISO_8859_1)
        assertTrue(text.startsWith("%PDF-1.4\n"))
        assertTrue(text.endsWith("%%EOF\n"))
        val startxref = Regex("startxref\n(\\d+)\n%%EOF\n$").find(text)!!.groupValues[1].toInt()
        assertTrue(text.startsWith("xref\n", startxref))
        val header = Regex("xref\n0 (\\d+)\n").find(text, startxref)!!
        val size = header.groupValues[1].toInt()
        assertEquals(1 + 3 * 3 + 2 + 1, size)      // free entry, 3 objects per page, pages + catalog, info
        var at = header.range.last + 1
        assertEquals("0000000000 65535 f\r\n", text.substring(at, at + 20))
        for (n in 1 until size) {
            at += 20
            val entry = text.substring(at, at + 20)
            assertTrue("entry $n: $entry", entry.matches(Regex("\\d{10} 00000 n\r\n")))
            val offset = entry.substring(0, 10).toInt()
            assertTrue("object $n at $offset", text.startsWith("$n 0 obj\n", offset))
        }
        assertTrue(text.contains("trailer\n<</Size $size/Root 1 0 R/Info ${size - 1} 0 R>>"))
    }

    @Test
    fun streamLengthsMatchTheirData() {
        val jpeg = TestJpegs.page(320, 240)
        val text = String(pdf(listOf(jpeg), "Scan lengths"), Charsets.ISO_8859_1)
        Regex("/Length (\\d+)>>\nstream\n").findAll(text).forEach { m ->
            val length = m.groupValues[1].toInt()
            val start = m.range.last + 1
            assertTrue("stream at $start", text.startsWith("\nendstream", start + length))
        }
    }

    @Test
    fun textStringsAreEscapedOrHex() {
        assertEquals("(Scan 2026-12-05)", ScanPdfWriter.text("Scan 2026-12-05"))
        assertEquals("(a\\(b\\)c\\\\)", ScanPdfWriter.text("a(b)c\\"))
        assertEquals("<FEFF0645>", ScanPdfWriter.text("م"))
    }

    @Test
    fun pdfDateHasTheOffsetAndLatinDigits() {
        assertEquals("D:20261205143005+04'00'", ScanPdfWriter.pdfDate(created))
        assertEquals("D:20260101000000-05'30'",
            ScanPdfWriter.pdfDate(ZonedDateTime.of(2026, 1, 1, 0, 0, 0, 0, ZoneOffset.ofHoursMinutes(-5, -30))))
    }

    @Test
    fun aPdfNeedsAPageAndAJpeg() {
        assertThrows(IllegalStateException::class.java) { ScanPdfWriter(ByteArrayOutputStream()).finish("Scan") }
        assertThrows(IllegalArgumentException::class.java) { ScanPdfWriter(ByteArrayOutputStream()).addPage(ByteArray(8)) }
    }

    @Test
    fun thirtyPagesStayAFewMegabytesAtMost() {
        val page = TestJpegs.page(1414, 2000)
        val bytes = pdf(List(30) { page }, "Scan thirty")
        Loader.loadPDF(bytes).use { assertEquals(30, it.numberOfPages) }
        assertTrue("size ${bytes.size}", bytes.size < 30 * page.size + 64 * 1024)
    }

    private fun onlyImage(doc: PDDocument, page: Int): PDImageXObject {
        val resources = doc.getPage(page).resources
        val names = resources.xObjectNames.toList()
        assertEquals(1, names.size)
        return resources.getXObject(names[0]) as PDImageXObject
    }

    private fun assertClose(expected: Color, actual: Color, tolerance: Int = 40) {
        val ok = Math.abs(expected.red - actual.red) <= tolerance &&
            Math.abs(expected.green - actual.green) <= tolerance &&
            Math.abs(expected.blue - actual.blue) <= tolerance
        assertTrue("expected about $expected, got $actual", ok)
    }
}
