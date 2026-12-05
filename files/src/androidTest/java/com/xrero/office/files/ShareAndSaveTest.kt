package com.xrero.office.files

import android.content.ComponentName
import android.content.Intent
import android.provider.DocumentsContract
import android.system.Os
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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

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
            context.contentResolver, XreroDocumentsProvider.rootDocumentUri(context), OfficeFormats.DOCX.mime, "Report",
        )!!
        val bytes = Support.docxWithThumbnail("saved as docx")
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
            Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
        val r = SafSave.writeCopy(context, PickedDocument(target, flags), OfficeFormats.DOCX, bytes)
        assertTrue("expected Saved, got $r", r is SaveResult.Saved)
        val ref = (r as SaveResult.Saved).ref
        assertEquals(Origin.OWN, ref.origin)
        assertEquals("Report.docx", ref.name)
        assertArrayEquals(bytes, ref.file!!.readBytes())
        assertTrue(RecentFiles.get(context).items.value.take(2).any { it.key == ref.key })
    }

    /**
     * Save As .odt (a format the editor writes but Xrero Office does not open, as on iOS): the copy is written and
     * is an own file of the folder, but it is not listed in Recent, where a tap could not open it.
     */
    @Test
    fun aCopyInAFormatXreroOfficeDoesNotOpen_isSaved_butNotListedInRecent() {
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
        assertEquals(OfficeFormats.ODT, ref.format)
        assertEquals("Report.odt", ref.name)
        assertArrayEquals(bytes, ref.file!!.readBytes())
        assertFalse(RecentFiles.get(context).items.value.any { it.key == ref.key })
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

    /**
     * Xrero Office takes shared documents (its SEND filter), so the system would offer it as a target of its own share
     * sheet, and picking it fails (its own FileProvider URIs are refused). The chooser leaves it out.
     */
    @Test
    fun theShareSheetDoesNotOfferXreroOfficeItself() {
        val me = ComponentName(context, IncomingFileActivity::class.java)
        val f = XreroDocuments.create(context, "Out", OfficeFormats.DOCX, Support.docxWithThumbnail("out"), "Document")
        val choosers = listOf(
            ShareOut.chooserFor(context, f, OfficeFormats.DOCX, "Share"),
            ShareOut.chooserForBytes(context, "Exported.pdf", OfficeFormats.PDF, Support.pdf("e"), "Share"),
        )
        for (chooser in choosers) {
            val send = IntentCompat.getParcelableExtra(chooser, Intent.EXTRA_INTENT, Intent::class.java)!!
            // what the system would list without the exclusion: this app's own hand-over activity among the targets
            val targets = context.packageManager.queryIntentActivities(Intent(send).setPackage(context.packageName), 0)
            assertTrue("the premise: the SEND filter takes ${send.type}", targets.any { it.activityInfo.name == me.className })
            val excluded = IntentCompat.getParcelableArrayExtra(chooser, Intent.EXTRA_EXCLUDE_COMPONENTS, ComponentName::class.java)
            assertNotNull("no EXTRA_EXCLUDE_COMPONENTS on the chooser", excluded)
            assertTrue(excluded!!.toList().contains(me))
        }
    }

    /**
     * Export ▸: the editor writes the copy to cache/xr-export (EditorEngine.export) and sends its path in the "export"
     * event. The FileProvider does not serve that folder, so the copy is moved into the share cache and shared from
     * there, with its name and type; nothing stays in cache/xr-export.
     */
    @Test
    fun anExportCopy_isSharedFromTheShareCache_andLeavesCacheXrExport() {
        val dir = File(context.cacheDir, ShareOut.EXPORT_DIR).apply { mkdirs() }
        val bytes = "exported odt ${System.nanoTime()}".toByteArray()
        val copy = File(dir, "Letter.odt").apply { writeBytes(bytes) }
        // the defect: the engine's own path cannot be handed to the share sheet as it is
        assertThrows(IllegalArgumentException::class.java) { ShareOut.uriFor(context, copy) }

        val chooser = ShareOut.chooserForExport(context, copy.path, "Share")
        assertNotNull("the export copy was not shared", chooser)
        val send = IntentCompat.getParcelableExtra(chooser!!, Intent.EXTRA_INTENT, Intent::class.java)!!
        assertEquals(OfficeFormats.ODT.mime, send.type)
        assertEquals("Letter.odt", send.getStringExtra(Intent.EXTRA_TITLE))
        assertTrue(send.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
        val uri = IntentCompat.getParcelableExtra(send, Intent.EXTRA_STREAM, android.net.Uri::class.java)!!
        assertEquals("content", uri.scheme)
        assertEquals(ShareOut.authority(context), uri.authority)
        assertArrayEquals(bytes, readUri(uri))
        assertFalse("the copy stayed in cache/xr-export", copy.exists())
        val excluded = IntentCompat.getParcelableArrayExtra(chooser, Intent.EXTRA_EXCLUDE_COMPONENTS, ComponentName::class.java)
        assertTrue(excluded!!.toList().contains(ComponentName(context, IncomingFileActivity::class.java)))
    }

    /** Only a file directly inside cache/xr-export is shared (canonical paths): the event's path comes from the page. */
    @Test
    fun anExportPathOutsideCacheXrExport_isRefused_andNothingIsTouched() {
        val dir = File(context.cacheDir, ShareOut.EXPORT_DIR).apply { mkdirs() }
        val own = XreroDocuments.create(context, "Private", OfficeFormats.DOCX, "own".toByteArray(), "Document")
        val secret = File(context.filesDir, "xr-test-secret.docx").apply { writeText("secret") }
        val link = File(dir, "Link.docx").apply { delete() }
        Os.symlink(secret.path, link.path)
        val sub = File(dir, "sub").apply { mkdirs() }
        val deep = File(sub, "Deep.docx").apply { writeText("deep") }
        val unknown = File(dir, "Tool.exe").apply { writeText("x") }
        try {
            val refused = listOf(
                own.path,                                         // the Xrero Office folder
                secret.path,                                      // private files
                dir.path + "/../../files/" + secret.name,         // a walk out of cache/xr-export
                link.path,                                        // a link out of it
                sub.path, deep.path,                              // a folder, a file below a folder
                unknown.path,                                     // not a format the editor writes
                "xr-export/Letter.odt", "",                       // relative, empty
            )
            for (p in refused) assertNull(p, ShareOut.chooserForExport(context, p, "Share"))
            assertEquals("secret", secret.readText())
            assertArrayEquals("own".toByteArray(), own.readBytes())
            assertTrue(deep.exists())
        } finally {
            link.delete()
            secret.delete()
            sub.deleteRecursively()
            unknown.delete()
        }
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
