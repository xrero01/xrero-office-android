package com.xrero.office.files

import android.content.Intent
import android.provider.DocumentsContract
import androidx.core.content.IntentCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.xrero.office.files.Support.CapturingLauncher
import com.xrero.office.files.Support.TestGate
import com.xrero.office.files.Support.context
import com.xrero.office.files.Support.handOver
import com.xrero.office.files.Support.readUri
import com.xrero.office.files.Support.waitHandOverFinished
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Save As / Export through the system "save to" screen, and the share sheet out. */
@RunWith(AndroidJUnit4::class)
class ShareAndSaveTest {
    private val gate = TestGate(open = true)
    private val launcher = CapturingLauncher()

    @Before
    fun setUp() {
        Support.cleanSlate()
        Support.install(gate, launcher)
    }

    @After
    fun tearDown() = Support.uninstall(launcher)

    @Test
    fun saveAsAsksTheSystemForAPlace_inXreroOffice_withTheFormatsNameAndType() {
        val i = CreateOfficeDocument().createIntent(context, CreateOfficeDocument.Request("Report.docx", OfficeFormats.ODT))
        assertEquals(Intent.ACTION_CREATE_DOCUMENT, i.action)
        assertEquals(OfficeFormats.ODT.mime, i.type)
        assertEquals("Report.odt", i.getStringExtra(Intent.EXTRA_TITLE))
        assertEquals(
            XreroDocumentsProvider.rootDocumentUri(context),
            IntentCompat.getParcelableExtra(i, DocumentsContract.EXTRA_INITIAL_URI, android.net.Uri::class.java),
        )
        val open = OpenOfficeDocument().createIntent(context, null)
        assertEquals(Intent.ACTION_OPEN_DOCUMENT, open.action)
        assertTrue(open.getStringArrayExtra(Intent.EXTRA_MIME_TYPES)!!.toSet().containsAll(OfficeFormats.openCanonicalMimeTypes.toSet()))
    }

    @Test
    fun aCopySavedIntoXreroOffice_isAnOwnFile_listedInRecent() {
        val target = DocumentsContract.createDocument(
            context.contentResolver, XreroDocumentsProvider.rootDocumentUri(context), OfficeFormats.ODT.mime, "Report",
        )!!
        val bytes = "odt bytes".toByteArray()
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
            Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
        val r = SafSave.writeCopy(context, PickedDocument(target, flags), OfficeFormats.ODT, bytes)
        assertTrue("expected Saved, got $r", r is SaveResult.Saved)
        val ref = (r as SaveResult.Saved).ref
        assertEquals(Origin.OWN, ref.origin)
        assertEquals("Report.odt", ref.name)
        assertArrayEquals(bytes, ref.file!!.readBytes())
        assertTrue(RecentFiles.get(context).items.value.take(2).any { it.key == ref.key })
    }

    @Test
    fun aCopySavedToAnotherAppsWritableDocument_isWrittenAndVerified() {
        handOver("VIEW", "rw", "Target.docx", write = true, persist = true)
        val picked = launcher.next().file
        waitHandOverFinished()
        val bytes = Support.docxWithThumbnail("saved as " + System.nanoTime())
        val r = SafSave.writeCopy(
            context,
            PickedDocument(picked.uri!!, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION),
            OfficeFormats.DOCX, bytes,
        )
        assertTrue("expected Saved, got $r", r is SaveResult.Saved)
        assertArrayEquals(bytes, readUri(picked.uri!!))
    }

    @Test
    fun aRefusedPlace_failsWithoutWritingAnywhereElse() {
        handOver("VIEW", "ro", "Locked.docx")
        val ro = launcher.next().file
        waitHandOverFinished()
        val before = XreroDocuments.dir(context).list()?.size ?: 0
        val r = SafSave.writeCopy(context, PickedDocument(ro.uri!!, 0), OfficeFormats.DOCX, "x".toByteArray())
        assertTrue("expected Failed, got $r", r is SaveResult.Failed)
        assertEquals(before, XreroDocuments.dir(context).list()?.size ?: 0)
    }

    @Test
    fun shareSendsAReadOnlyContentUriOfTheAppsFileProvider_neverAFilePath() {
        val f = XreroDocuments.create(context, "Shared", OfficeFormats.DOCX, Support.docxWithThumbnail("share"), "Document")
        val chooser = ShareOut.chooserFor(context, f, OfficeFormats.DOCX, "Share")
        assertEquals(Intent.ACTION_CHOOSER, chooser.action)
        val send = IntentCompat.getParcelableExtra(chooser, Intent.EXTRA_INTENT, Intent::class.java)!!
        assertEquals(Intent.ACTION_SEND, send.action)
        assertEquals(OfficeFormats.DOCX.mime, send.type)
        assertTrue(send.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
        assertTrue(send.flags and Intent.FLAG_GRANT_WRITE_URI_PERMISSION == 0)
        val uri = IntentCompat.getParcelableExtra(send, Intent.EXTRA_STREAM, android.net.Uri::class.java)!!
        assertEquals("content", uri.scheme)
        assertEquals(ShareOut.authority(context), uri.authority)
        assertNotNull(send.clipData)
        assertArrayEquals(f.readBytes(), readUri(uri))

        val bytesChooser = ShareOut.chooserForBytes(context, "Exported.odt", OfficeFormats.ODT, "odt".toByteArray(), "Share")
        val bytesSend = IntentCompat.getParcelableExtra(bytesChooser, Intent.EXTRA_INTENT, Intent::class.java)!!
        val bytesUri = IntentCompat.getParcelableExtra(bytesSend, Intent.EXTRA_STREAM, android.net.Uri::class.java)!!
        assertEquals(ShareOut.authority(context), bytesUri.authority)
        assertArrayEquals("odt".toByteArray(), readUri(bytesUri))
    }

    @Test
    fun shareOfAReadOnlySource_sendsACopy() {
        handOver("VIEW", "ro", "Forward.pdf")
        val ref = launcher.next().file
        waitHandOverFinished()
        val session = DocumentSession(context, ref)
        val chooser = ShareOut.chooserForSession(context, session, "Share")
        val send = IntentCompat.getParcelableExtra(chooser, Intent.EXTRA_INTENT, Intent::class.java)!!
        val uri = IntentCompat.getParcelableExtra(send, Intent.EXTRA_STREAM, android.net.Uri::class.java)!!
        assertEquals(ShareOut.authority(context), uri.authority)
        assertArrayEquals(readUri(ref.uri!!), readUri(uri))
        session.close()
    }
}
