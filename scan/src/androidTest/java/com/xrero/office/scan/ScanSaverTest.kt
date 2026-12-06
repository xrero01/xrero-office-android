package com.xrero.office.scan

import android.content.res.Configuration
import android.graphics.Color
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.IOException
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.util.Locale

/**
 * The save path on a real Android: decode, scale, JPEG, PDF, name, move into the documents folder, and tell the
 * files layer (DocumentsSink) - which also names the file once it is wired.
 */
@RunWith(AndroidJUnit4::class)
class ScanSaverTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var docs: File
    private lateinit var sink: RecordingSink
    private val now = ZonedDateTime.of(2026, 12, 5, 9, 15, 0, 0, ZoneOffset.ofHours(4))

    @Before
    fun setUp() {
        docs = File(context.filesDir, "scan-test-${System.nanoTime()}/Documents")
        sink = RecordingSink(docs)
    }

    @After
    fun tearDown() {
        docs.parentFile?.deleteRecursively()
        File(context.cacheDir, "fake_scanner_pages").deleteRecursively()
        ScanStorage.install(null)
    }

    private fun saver(documents: DocumentsSink = sink) = ScanSaver(context, documents) { now }

    @Test
    fun twoPagesBecomeScanDatePdfWithTwoA4WidthPages() {
        val pdf = saver().save(TestPages.make(context, 2), "Scan")
        assertEquals(docs, pdf.parentFile)
        assertEquals("Scan 2026-12-05.pdf", pdf.name)
        val facts = readPdf(pdf)
        assertEquals(2, facts.pages)
        assertEquals(listOf(595 to 842, 595 to 842), facts.sizes)      // 595 * 1754 / 1240 = 841.6
        // the dark band of the drawn page is on the rendered page: the image really is on it
        val band = facts.firstPage.getPixel(facts.firstPage.width / 2, (facts.firstPage.height * 0.16).toInt())
        assertTrue("band pixel ${Integer.toHexString(band)}", Color.red(band) < 80 && Color.green(band) < 80)
        val paper = facts.firstPage.getPixel(10, facts.firstPage.height - 10)
        assertTrue("paper pixel ${Integer.toHexString(paper)}", Color.red(paper) > 200)
    }

    @Test
    fun arabicInterfaceNamesTheFileMasah() {
        val ar = Configuration(context.resources.configuration).apply { setLocale(Locale.forLanguageTag("ar")) }
        val prefix = context.createConfigurationContext(ar).getString(R.string.xr_scan_file_prefix)
        assertEquals("مسح", prefix)
        val pdf = saver().save(TestPages.make(context, 1), prefix)
        assertEquals("مسح 2026-12-05.pdf", pdf.name)
        assertEquals(1, readPdf(pdf).pages)
    }

    @Test
    fun englishInterfaceNamesTheFileScan() {
        val en = Configuration(context.resources.configuration).apply { setLocale(Locale.ENGLISH) }
        assertEquals("Scan", context.createConfigurationContext(en).getString(R.string.xr_scan_file_prefix))
    }

    @Test
    fun aSecondScanTheSameDayIsNumbered() {
        val s = saver()
        assertEquals("Scan 2026-12-05.pdf", s.save(TestPages.make(context, 1), "Scan").name)
        assertEquals("Scan 2026-12-05 2.pdf", s.save(TestPages.make(context, 1), "Scan").name)
        assertEquals(2, docs.listFiles()!!.size)
        assertEquals(listOf("Scan 2026-12-05.pdf", "Scan 2026-12-05 2.pdf"), sink.announced.map { it.name })
    }

    @Test
    fun everySavedScanIsAnnouncedOnceToTheFilesLayer() {
        val pdf = saver().save(TestPages.make(context, 1), "Scan")
        assertEquals(listOf(pdf), sink.announced.toList())
    }

    @Test
    fun theFilesLayerNamesTheFile() {
        // wired: freeFile is XreroDocuments.freeFile (FileNames.free); the scan takes the name it is given
        val asked = ArrayList<String>()
        val wired = RecordingSink(docs) { name -> asked += name; "Named by files layer.pdf" }
        val pdf = saver(wired).save(TestPages.make(context, 1), "مسح")
        assertEquals(listOf("مسح 2026-12-05.pdf"), asked)
        assertEquals(File(docs, "Named by files layer.pdf"), pdf)
        assertEquals(1, readPdf(pdf).pages)
        assertEquals(listOf(pdf), wired.announced.toList())
    }

    @Test
    fun aFailingAnnouncementDoesNotLoseTheScan() {
        val loud = object : DocumentsSink {
            override fun root() = docs
            override fun changed(file: File) {
                throw IllegalStateException("provider gone")
            }
        }
        val pdf = saver(loud).save(TestPages.make(context, 1), "Scan")
        assertTrue(pdf.isFile)
        assertEquals(1, readPdf(pdf).pages)
    }

    @Test
    fun theDefaultFolderIsTheFilesLayersOnceInstalled() {
        assertEquals(File(context.filesDir, "Documents"), ScanStorage.documentsDir(context))
        ScanStorage.install(sink)
        assertEquals(docs, ScanStorage.documentsDir(context))
        val pdf = ScanSaver(context) { now }.save(TestPages.make(context, 1), "Scan")
        assertEquals(docs, pdf.parentFile)
        assertEquals(listOf(pdf), sink.announced.toList())
        ScanStorage.install(null)
        assertEquals(File(context.filesDir, "Documents"), ScanStorage.documentsDir(context))
    }

    @Test
    fun hugePagesAreScaledDownAndStaySmall() {
        val pdf = saver().save(TestPages.make(context, 1, width = 3000, height = 4000), "Scan")
        val facts = readPdf(pdf)
        assertEquals(listOf(595 to 793), facts.sizes)                    // 595 * 4000 / 3000 = 793.3
        assertTrue("size ${pdf.length()}", pdf.length() < 1_500_000)
        val jpeg = saver().encodePage(TestPages.make(context, 1, width = 3000, height = 4000).single())
        val info = JpegInfo.parse(jpeg)
        assertEquals(ScanSaver.MAX_EDGE, maxOf(info.width, info.height))
        assertEquals(1500, info.width)
    }

    @Test
    fun aMissingPageFailsAndLeavesNothingBehind() {
        val good = TestPages.make(context, 1)
        val missing = Uri.fromFile(File(context.cacheDir, "fake_scanner_pages/missing.jpg"))
        assertThrows(IOException::class.java) { saver().save(good + missing, "Scan") }
        assertFalse("no PDF may be left in the documents folder", docs.listFiles().orEmpty().any { it.name.endsWith(".pdf") })
        assertFalse(context.cacheDir.listFiles().orEmpty().any { it.name.endsWith(".pdf.part") })
        assertTrue("nothing to announce", sink.announced.isEmpty())
    }

    @Test
    fun scannedPageImagesAreDeletedAfterwardsButNothingOutsideTheCache() {
        val pages = TestPages.make(context, 2)
        val outside = File(context.filesDir, "keep-me.jpg").apply { writeText("x") }
        saver().discardSources(pages + Uri.fromFile(outside) + Uri.parse("content://media/external/images/media/1"))
        pages.forEach { assertFalse(File(it.path!!).exists()) }
        assertTrue(outside.exists())
        outside.delete()
    }

    @Test
    fun theDateIsTheLocalDayInLatinDigits() {
        assertEquals("Scan 2026-12-05", ScanNaming.baseName("Scan", LocalDate.of(2026, 12, 5)))
    }
}
