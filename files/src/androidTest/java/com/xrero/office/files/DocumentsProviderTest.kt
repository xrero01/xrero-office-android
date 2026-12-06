package com.xrero.office.files

import android.content.Intent
import android.content.res.Configuration
import android.graphics.Point
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.DocumentsContract.Root
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.xrero.office.files.Support.context
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.Locale

/** "Xrero Office" in the system Files app and in every picker (the app's own DocumentsProvider). */
@RunWith(AndroidJUnit4::class)
class DocumentsProviderTest {
    private val authority get() = XreroDocumentsProvider.authority(context)
    private val cr get() = context.contentResolver
    private val rootDoc get() = XreroDocumentsProvider.rootDocumentUri(context)

    @Before
    fun setUp() = Support.cleanSlate()

    private fun childNames(): List<String> {
        val names = mutableListOf<String>()
        cr.query(DocumentsContract.buildChildDocumentsUri(authority, XreroDocumentsProvider.ROOT_DOC_ID), null, null, null, null)!!
            .use { c ->
                val i = c.getColumnIndexOrThrow(Document.COLUMN_DISPLAY_NAME)
                while (c.moveToNext()) names.add(c.getString(i))
            }
        return names
    }

    @Test
    fun theSystemFindsTheProvider_andItsRootIsXreroOffice() {
        val providers = context.packageManager.queryIntentContentProviders(Intent(DocumentsContract.PROVIDER_INTERFACE), 0)
        assertTrue("DocumentsUI would not see the root", providers.any { it.providerInfo.authority == authority })
        cr.query(DocumentsContract.buildRootsUri(authority), null, null, null, null)!!.use { c ->
            assertEquals(1, c.count)
            c.moveToFirst()
            assertEquals(context.getString(R.string.files_root_title), c.getString(c.getColumnIndexOrThrow(Root.COLUMN_TITLE)))
            val flags = c.getInt(c.getColumnIndexOrThrow(Root.COLUMN_FLAGS))
            assertTrue(flags and Root.FLAG_SUPPORTS_CREATE != 0)
            assertTrue(flags and Root.FLAG_LOCAL_ONLY != 0)
            assertTrue(c.getInt(c.getColumnIndexOrThrow(Root.COLUMN_ICON)) != 0)
            val mimes = c.getString(c.getColumnIndexOrThrow(Root.COLUMN_MIME_TYPES)).split('\n')
            for (f in OfficeFormats.openable) assertTrue(f.ext, mimes.contains(f.mime))
            // Save As may target the folder in every format the editor writes: DocumentsUI hides a root whose
            // types do not match the type being created
            for (k in OfficeKind.values()) for (f in OfficeFormats.saveAs(k) + OfficeFormats.export(k)) {
                assertTrue("Save As .${f.ext} could not pick Xrero Office", mimes.contains(f.mime))
            }
        }
    }

    /**
     * The root is called by the brand of the app's language ("Xrero Office", «إكسريرو أوفيس»), and the copy notice
     * names that same place ("Files › <root>"), so a user can find the copy where the notice says it is.
     */
    @Test
    fun theRootTitleIsTheBrandOfTheLanguage_andTheCopyNoticeNamesIt() {
        for ((tag, brand) in listOf("en" to "Xrero Office", "ar" to "إكسريرو أوفيس")) {
            val cfg = Configuration(context.resources.configuration).apply { setLocale(Locale.forLanguageTag(tag)) }
            val res = context.createConfigurationContext(cfg)
            val root = res.getString(R.string.files_root_title)
            assertEquals(tag, brand, root)
            val notice = res.getString(R.string.files_copy_notice_detail)
            assertTrue("$tag notice \"$notice\" does not name the root \"$root\"", notice.endsWith(" $root"))
            assertTrue(tag, res.getString(R.string.files_save_fallback_detail).contains(root))
        }
    }

    @Test
    fun filesOfTheFolderAreListed_withTypeFlagsAndThumbnails_andTempFilesAreHidden() {
        val docx = XreroDocuments.create(context, "Plan", OfficeFormats.DOCX, Support.docxWithThumbnail("plan"), "Document")
        val pdf = XreroDocuments.create(context, "Scan", OfficeFormats.PDF, Support.pdf("Scan page one"), "Document")
        File(XreroDocuments.dir(context), ".Plan.docx.xr-tmp").writeText("temp")
        assertEquals(listOf("Plan.docx", "Scan.pdf"), childNames())

        val uri = XreroDocumentsProvider.uriFor(context, docx)!!
        cr.query(uri, null, null, null, null)!!.use { c ->
            c.moveToFirst()
            assertEquals(OfficeFormats.DOCX.mime, c.getString(c.getColumnIndexOrThrow(Document.COLUMN_MIME_TYPE)))
            val flags = c.getInt(c.getColumnIndexOrThrow(Document.COLUMN_FLAGS))
            assertTrue(flags and Document.FLAG_SUPPORTS_WRITE != 0)
            assertTrue(flags and Document.FLAG_SUPPORTS_THUMBNAIL != 0)
            assertTrue(flags and Document.FLAG_SUPPORTS_RENAME != 0)
            assertTrue(flags and Document.FLAG_SUPPORTS_DELETE != 0)
        }
        val docxThumb = DocumentsContract.getDocumentThumbnail(cr, uri, Point(96, 128), null)
        assertNotNull("no thumbnail from the embedded picture", docxThumb)
        val pdfThumb = DocumentsContract.getDocumentThumbnail(cr, XreroDocumentsProvider.uriFor(context, pdf)!!, Point(96, 128), null)
        assertNotNull("no thumbnail from the PDF's first page", pdfThumb)
        assertTrue(pdfThumb!!.width <= 96 && pdfThumb.height <= 128)
    }

    @Test
    fun createWriteRenameDelete_likeTheFilesApp() {
        val created = DocumentsContract.createDocument(cr, rootDoc, OfficeFormats.XLSX.mime, "Budget")!!
        assertTrue(childNames().contains("Budget.xlsx"))
        val bytes = "spreadsheet bytes".toByteArray()
        cr.openOutputStream(created, "wt")!!.use { it.write(bytes) }
        assertArrayEquals(bytes, File(XreroDocuments.dir(context), "Budget.xlsx").readBytes())

        val renamed = DocumentsContract.renameDocument(cr, created, "Budget 2026")!!
        assertTrue(childNames().contains("Budget 2026.xlsx"))   // the extension is kept
        DocumentsContract.createDocument(cr, rootDoc, Document.MIME_TYPE_DIR, "Letters")!!
        assertTrue(File(XreroDocuments.dir(context), "Letters").isDirectory)

        assertTrue(DocumentsContract.deleteDocument(cr, renamed))
        assertFalse(childNames().contains("Budget 2026.xlsx"))
    }

    @Test
    fun thePathToADocument_letsThePickerOpenAtItsFolder() {
        val folder = File(XreroDocuments.dir(context), "Letters").also { it.mkdirs() }
        val f = File(folder, "Offer.docx").also { it.writeBytes(Support.docxWithThumbnail("offer")) }
        val docId = XreroDocumentsProvider.docIdFor(context, f)!!
        val chain = listOf("root", "root:Letters", "root:Letters/Offer.docx")

        // the way the system picker asks (no tree; only a MANAGE_DOCUMENTS holder may call it through the resolver,
        // and an in-process caller never passes that check, so the provider is asked directly). The end-to-end
        // proof is SystemPickerTest opening the real picker at the folder.
        val client = cr.acquireContentProviderClient(authority)!!
        try {
            val provider = client.localContentProvider as XreroDocumentsProvider
            val path = provider.findDocumentPath(null, docId)
            assertEquals(XreroDocumentsProvider.ROOT_ID, path.rootId)
            assertEquals(chain, path.path)
            assertEquals(listOf("root"), provider.findDocumentPath(null, XreroDocumentsProvider.ROOT_DOC_ID).path)
        } finally {
            client.close()
        }

        // the way an app holding the folder as a tree asks: through the resolver, no root id given out
        val tree = DocumentsContract.buildTreeDocumentUri(authority, XreroDocumentsProvider.ROOT_DOC_ID)
        val inTree = DocumentsContract.findDocumentPath(cr, DocumentsContract.buildDocumentUriUsingTree(tree, docId))!!
        assertNull(inTree.rootId)
        assertEquals(chain, inTree.path)
    }

    @Test
    fun aSecondFileWithTheSameName_neverReplacesTheFirst() {
        DocumentsContract.createDocument(cr, rootDoc, OfficeFormats.DOCX.mime, "Same.docx")
        DocumentsContract.createDocument(cr, rootDoc, OfficeFormats.DOCX.mime, "Same.docx")
        assertEquals(listOf("Same 2.docx", "Same.docx"), childNames())
    }

    @Test
    fun documentIdsCannotLeaveTheFolder() {
        assertNull(XreroDocumentsProvider.fileForDocId(context, "root:../xr-recents.txt"))
        assertNull(XreroDocumentsProvider.fileForDocId(context, "root:a/../../shared_prefs"))
        assertNull(XreroDocumentsProvider.fileForDocId(context, "../files"))
        val outside = DocumentsContract.buildDocumentUri(authority, "root:../../no_backup/xr-recents.txt")
        val c = try { cr.query(outside, null, null, null, null) } catch (e: Exception) { null }
        assertTrue("a document outside the folder was served", c == null || c.count == 0)
        c?.close()
        val opened = try { cr.openInputStream(outside) } catch (e: Exception) { null }
        assertNull("bytes outside the folder were served", opened)
    }

    @Test
    fun searchFindsFilesByName() {
        XreroDocuments.create(context, "Quarterly report", OfficeFormats.DOCX, "x".toByteArray(), "Document")
        XreroDocuments.create(context, "Other", OfficeFormats.PDF, Support.pdf("o"), "Document")
        val names = mutableListOf<String>()
        // as the system Files app asks (API 29+): the words in queryArgs
        val args = android.os.Bundle().apply { putString(DocumentsContract.QUERY_ARG_DISPLAY_NAME, "quarter") }
        cr.query(DocumentsContract.buildSearchDocumentsUri(authority, XreroDocumentsProvider.ROOT_ID, "quarter"), null, args, null)!!
            .use { c -> while (c.moveToNext()) names.add(c.getString(c.getColumnIndexOrThrow(Document.COLUMN_DISPLAY_NAME))) }
        assertEquals(listOf("Quarterly report.docx"), names)
    }
}
