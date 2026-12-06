package com.xrero.office.files

import android.content.Intent
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.xrero.office.files.Support.CapturingLauncher
import com.xrero.office.files.Support.TestGate
import com.xrero.office.files.Support.context
import com.xrero.office.files.Support.fixtureUri
import com.xrero.office.files.Support.handOver
import com.xrero.office.files.Support.readUri
import com.xrero.office.files.Support.shell
import com.xrero.office.files.Support.waitHandOverFinished
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Open-in from ANOTHER app (com.xrero.office.fixtures) through `adb shell am start`, with the content URI of that
 * app's own (non-exported) provider and the grants a real app gives.
 */
@RunWith(AndroidJUnit4::class)
class OpenInTest {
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
    fun viewOfAReadOnlyDocument_opensReadOnly_andStaysReadableAfterTheHandOverFinished() {
        handOver("VIEW", "ro", "Report.docx")
        val r = launcher.next()
        waitHandOverFinished()
        assertEquals(OpenRequest.Source.VIEW, r.source)
        assertEquals("Report.docx", r.file.name)
        assertEquals(OfficeFormats.DOCX, r.file.format)
        assertEquals(Origin.READ_ONLY, r.file.origin)
        assertEquals(fixtureUri("ro", "Report.docx"), r.file.uri)
        // the grant was kept beyond the hand-over activity (self-grant), so nothing had to be staged
        assertNull("staged although a self-grant should hold", r.file.staged)
        val session = DocumentSession(context, r.file)
        val bytes = session.openInput().use { it.readBytes() }
        assertTrue("not a zip package", bytes.size > 4 && bytes[0] == 'P'.code.toByte() && bytes[1] == 'K'.code.toByte())
        assertArrayEquals(readUri(r.file.uri!!), bytes)
        session.close()
    }

    @Test
    fun editWithAWriteGrant_opensTheOriginal_andSavesInPlace() {
        handOver("EDIT", "rw", "Notes.docx", write = true)
        val r = launcher.next()
        waitHandOverFinished()
        assertEquals(OpenRequest.Source.EDIT, r.source)
        assertEquals(Origin.ORIGINAL, r.file.origin)
        val session = DocumentSession(context, r.file)
        val edited = Support.docxWithThumbnail("edited in place " + System.nanoTime())
        val result = session.save(edited)
        assertTrue("expected Saved, got $result", result is SaveResult.Saved)
        assertArrayEquals(edited, readUri(r.file.uri!!))
        session.close()
    }

    @Test
    fun aSharedAttachmentIsNeverWrittenBack_evenWithAWriteGrant() {
        handOver("SEND", "rw", "Shared.pdf", write = true)
        val r = launcher.next()
        waitHandOverFinished()
        assertEquals(OpenRequest.Source.SEND, r.source)
        assertEquals(OfficeFormats.PDF, r.file.format)
        assertEquals(Origin.READ_ONLY, r.file.origin)
    }

    @Test
    fun sendMultiple_opensTheFirst_listsTheOtherDocumentsInRecent_andSkipsOtherTypes() {
        // Letter.odt: a document, but not one Xrero Office opens (iOS 21.0.1: docx, xlsx, pptx, pdf only)
        handOver("SEND_MULTIPLE", "ro", "First.docx", more = "ro/Second.xlsx,ro/photo.png,ro/Letter.odt,ro/Third.pptx")
        val r = launcher.next()
        waitHandOverFinished()
        assertEquals(OpenRequest.Source.SEND_MULTIPLE, r.source)
        assertEquals("First.docx", r.file.name)
        assertEquals(listOf("Second.xlsx", "Third.pptx"), r.others.map { it.name })
        val keys = RecentFiles.get(context).items.value.map { it.key }
        assertTrue(keys.contains(fixtureUri("ro", "Second.xlsx").toString()))
        assertTrue(keys.contains(fixtureUri("ro", "Third.pptx").toString()))
        assertFalse(keys.contains(fixtureUri("ro", "Letter.odt").toString()))
    }

    /**
     * "Open with" and "Share" offer Xrero Office for the formats iOS 21.0.1 opens (Info.plist CFBundleDocumentTypes:
     * docx, xlsx, pptx, pdf) and for no other: asked of the package manager, as the system chooser asks it.
     */
    @Test
    fun openWithAndShareListXreroOffice_forTheIosFormatsOnly() {
        val pm = context.packageManager
        val me = IncomingFileActivity::class.java.name
        fun takes(action: String, mime: String): Boolean {
            val i = Intent(action).setPackage(context.packageName)
            if (action == Intent.ACTION_VIEW || action == Intent.ACTION_EDIT) {
                i.setDataAndType(Uri.parse("content://com.example.files/document/1"), mime)
            } else {
                i.type = mime
            }
            return pm.queryIntentActivities(i, 0).any { it.activityInfo.name == me }
        }
        val actions = listOf(Intent.ACTION_VIEW, Intent.ACTION_EDIT, Intent.ACTION_SEND, Intent.ACTION_SEND_MULTIPLE)
        val ios = listOf(OfficeFormats.DOCX, OfficeFormats.XLSX, OfficeFormats.PPTX, OfficeFormats.PDF).flatMap { it.mimeTypes }
        for (a in actions) for (m in ios) assertTrue("$a $m not offered", takes(a, m))
        val others = listOf(
            OfficeFormats.DOTX, OfficeFormats.ODT, OfficeFormats.OTT, OfficeFormats.RTF, OfficeFormats.XLTX,
            OfficeFormats.POTX, OfficeFormats.PPSX, OfficeFormats.ODP, OfficeFormats.OTP,
        ).flatMap { it.mimeTypes }
        for (a in actions) for (m in others) assertFalse("$a $m offered", takes(a, m))
    }

    @Test
    fun aFileUriIsRefused_andNothingIsCopied() {
        IncomingFileActivity.lastAccepted = -1
        val secret = "file://" + context.noBackupFilesDir.absolutePath + "/xr-recents.txt"
        shell(
            "am start -W -n ${context.packageName}/com.xrero.office.files.IncomingFileActivity " +
                "-a android.intent.action.VIEW -d $secret -t application/pdf",
        )
        waitHandOverFinished()
        assertEquals(0, IncomingFileActivity.lastAccepted)
        assertTrue(launcher.none())
        assertTrue(XreroDocuments.dir(context).listFiles().isNullOrEmpty())
    }

    @Test
    fun aUriOfThisAppsOwnFileProviderIsRefused() {
        IncomingFileActivity.lastAccepted = -1
        val own = "content://${ShareOut.authority(context)}/documents/x.docx"
        shell(
            "am start -W -n ${context.packageName}/com.xrero.office.files.IncomingFileActivity " +
                "-a android.intent.action.VIEW -d $own -t ${OfficeFormats.DOCX.mime}",
        )
        waitHandOverFinished()
        assertEquals(0, IncomingFileActivity.lastAccepted)
        assertTrue(launcher.none())
    }

    @Test
    fun aDocumentOfTheXreroOfficeFolder_opensAsTheAppsOwnFile() {
        val f = XreroDocuments.create(context, "Mine", OfficeFormats.DOCX, Support.docxWithThumbnail("mine"), "Document")
        val uri = XreroDocumentsProvider.uriFor(context, f)!!
        val ref = XreroFiles.accept(context, IncomingIntents.Item(uri, null), 0, OpenRequest.Source.VIEW)!!
        assertEquals(Origin.OWN, ref.origin)
        assertEquals(f.canonicalPath, ref.file!!.canonicalPath)
    }

    @Test
    fun anUnsupportedTypeIsRefused() {
        val intent = android.content.Intent(android.content.Intent.ACTION_VIEW)
            .setDataAndType(fixtureUri("ro", "photo.png"), "image/png")
        assertEquals(0, XreroFiles.acceptIntent(context, intent))
        assertTrue(launcher.none(2))
    }
}
