package com.xrero.office.files

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

class OfficeFormatsTest {
    /** iOS 21.0.1 opens these four only (Info.plist CFBundleDocumentTypes, DocumentOpener.browse, readableContentTypes). */
    private val iosOpens = setOf("docx", "xlsx", "pptx", "pdf")

    @Test
    fun openableFormatsAreTheIosOnes() {
        assertEquals(iosOpens, OfficeFormats.openable.map { it.ext }.toSet())
    }

    @Test
    fun detectPrefersTheExtensionThenTheType() {
        assertEquals(OfficeFormats.DOCX, OfficeFormats.detect("Report.DOCX", "application/octet-stream"))
        assertEquals(OfficeFormats.PDF, OfficeFormats.detect("scan", "application/pdf"))
        assertEquals(OfficeFormats.PDF, OfficeFormats.detect("scan", "application/x-pdf"))
        assertEquals(OfficeFormats.XLSX, OfficeFormats.detect(null, OfficeFormats.XLSX.mime))
        assertEquals(OfficeFormats.PPTX, OfficeFormats.detect("deck.pptx", null))
        assertNull(OfficeFormats.detect("photo.jpg", "image/jpeg"))
        assertNull(OfficeFormats.detect("blob", "application/octet-stream"))
    }

    @Test
    fun formatsIosDoesNotOpenAreNotOpenedFromOtherApps() {
        for (name in listOf("Letter.odt", "Deck.odp", "Note.rtf", "Form.dotx", "Sheet.xltx", "Deck.potx", "Show.ppsx", "t.ott", "t.otp")) {
            assertNull(name, OfficeFormats.detect(name, null))
        }
        assertNull(OfficeFormats.detect("letter", "text/rtf; charset=utf-8"))
        assertNull(OfficeFormats.detect(null, OfficeFormats.ODT.mime))
        // still known by name (Save As writes them; the "Xrero Office" folder lists them with their type)
        assertEquals(OfficeFormats.ODT, OfficeFormats.byExt("odt"))
        assertEquals(OfficeFormats.PPSX, OfficeFormats.byMime(OfficeFormats.PPSX.mime))
    }

    @Test
    fun theIntentFilterTypesAreTheOpenableOnes() {
        assertEquals(
            setOf(
                OfficeFormats.DOCX.mime, OfficeFormats.XLSX.mime, OfficeFormats.PPTX.mime,
                "application/pdf", "application/x-pdf",
            ),
            OfficeFormats.openMimeTypes.toSet(),
        )
        assertEquals(listOf(OfficeFormats.DOCX, OfficeFormats.XLSX, OfficeFormats.PPTX, OfficeFormats.PDF).map { it.mime },
            OfficeFormats.openCanonicalMimeTypes.toList())
    }

    /** Both document intent filters of the manifest (VIEW/EDIT and SEND/SEND_MULTIPLE) list exactly [OfficeFormats.openMimeTypes]. */
    @Test
    fun theManifestFiltersMatchTheTable() {
        val manifest = File("src/main/AndroidManifest.xml")
        assertTrue("run from the module folder: ${File(".").absolutePath}", manifest.isFile)
        val doc = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }.newDocumentBuilder().parse(manifest)
        val ns = "http://schemas.android.com/apk/res/android"
        val filters = doc.getElementsByTagName("intent-filter")
        var documentFilters = 0
        for (i in 0 until filters.length) {
            val f = filters.item(i) as org.w3c.dom.Element
            val data = f.getElementsByTagName("data")
            val types = (0 until data.length).map { (data.item(it) as org.w3c.dom.Element).getAttributeNS(ns, "mimeType") }
                .filter { it.isNotEmpty() }
            if (types.isEmpty()) continue                      // the DocumentsProvider's filter
            documentFilters++
            assertEquals(OfficeFormats.openMimeTypes.toSet(), types.toSet())
            assertEquals("a type listed twice", types.size, types.toSet().size)
        }
        assertEquals(2, documentFilters)
    }

    @Test
    fun saveAsMatchesXrHostSaveAs() {
        assertEquals(listOf("docx", "dotx", "odt", "ott", "rtf"), OfficeFormats.saveAs(OfficeKind.WORD).map { it.ext })
        assertEquals(listOf("xlsx", "xltx"), OfficeFormats.saveAs(OfficeKind.CELL).map { it.ext })
        assertEquals(listOf("pptx", "potx", "ppsx", "odp", "otp"), OfficeFormats.saveAs(OfficeKind.SLIDE).map { it.ext })
        assertTrue(OfficeFormats.saveAs(OfficeKind.PDF).isEmpty())
    }

    @Test
    fun everyFormatTheEditorWritesIsKnown() {
        for (kind in OfficeKind.values()) {
            for (f in OfficeFormats.saveAs(kind) + OfficeFormats.export(kind)) {
                assertTrue(f.ext, f in OfficeFormats.all)
                assertEquals(f, OfficeFormats.byExt(f.ext))
                assertEquals(f, OfficeFormats.byMime(f.mime))
            }
        }
    }

    @Test
    fun exportIsTheIosSubsetAndNeverPdfOrTextOrOds() {
        assertEquals(listOf("docx", "odt", "rtf"), OfficeFormats.export(OfficeKind.WORD).map { it.ext })
        assertEquals(listOf("xlsx"), OfficeFormats.export(OfficeKind.CELL).map { it.ext })
        assertEquals(listOf("pptx", "odp"), OfficeFormats.export(OfficeKind.SLIDE).map { it.ext })
        assertTrue(OfficeFormats.export(OfficeKind.PDF).isEmpty())
        val written = OfficeKind.values().flatMap { OfficeFormats.saveAs(it) + OfficeFormats.export(it) }.map { it.ext }
        for (banned in listOf("pdf", "txt", "csv", "ods")) assertFalse(banned, banned in written)
    }
}
