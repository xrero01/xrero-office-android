package com.xrero.office.files

import android.content.Context
import android.content.res.AssetFileDescriptor
import android.database.Cursor
import android.database.MatrixCursor
import android.graphics.Point
import android.net.Uri
import android.os.Bundle
import android.os.CancellationSignal
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.DocumentsContract.Root
import android.provider.DocumentsProvider
import android.util.Log
import android.webkit.MimeTypeMap
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException

/**
 * The app's own folder in the system Files app and in every picker, as the root "Xrero Office" (the Android form of
 * "On My iPhone > Xrero Office"). Files can be opened, written, created, renamed and deleted there, with first-page
 * thumbnails. Only `files/Documents` is reachable: every document ID is checked to stay inside it, hidden files
 * (temp files of atomic writes) are never listed.
 *
 * Document IDs: "root" for the folder, "root:<relative path>" below it.
 * Declared with android:permission="android.permission.MANAGE_DOCUMENTS": only the system's document UI talks to it.
 */
class XreroDocumentsProvider : DocumentsProvider() {

    override fun onCreate(): Boolean = true

    private val ctx: Context get() = context ?: throw IllegalStateException("no context")

    override fun queryRoots(projection: Array<out String>?): Cursor {
        val c = MatrixCursor(projection ?: ROOT_PROJECTION)
        val dir = XreroDocuments.root(ctx)
        c.newRow().apply {
            add(Root.COLUMN_ROOT_ID, ROOT_ID)
            add(
                Root.COLUMN_FLAGS,
                Root.FLAG_SUPPORTS_CREATE or Root.FLAG_LOCAL_ONLY or Root.FLAG_SUPPORTS_IS_CHILD or
                    Root.FLAG_SUPPORTS_SEARCH,
            )
            add(Root.COLUMN_TITLE, ctx.getString(R.string.files_root_title))
            add(Root.COLUMN_SUMMARY, ctx.getString(R.string.files_root_summary))
            add(Root.COLUMN_DOCUMENT_ID, ROOT_DOC_ID)
            add(Root.COLUMN_ICON, R.drawable.ic_xr_files_root)
            add(Root.COLUMN_AVAILABLE_BYTES, dir.usableSpace)
            add(Root.COLUMN_MIME_TYPES, OfficeFormats.all.flatMap { it.mimeTypes }.distinct().joinToString("\n"))
        }
        c.setNotificationUri(ctx.contentResolver, DocumentsContract.buildRootsUri(authority(ctx)))
        return c
    }

    override fun queryDocument(documentId: String, projection: Array<out String>?): Cursor {
        val c = MatrixCursor(projection ?: DOC_PROJECTION)
        val f = fileForDocId(ctx, documentId) ?: throw FileNotFoundException(documentId)
        if (!f.exists()) throw FileNotFoundException(documentId)
        addRow(c, documentId, f)
        return c
    }

    override fun queryChildDocuments(
        parentDocumentId: String,
        projection: Array<out String>?,
        sortOrder: String?,
    ): Cursor {
        val c = MatrixCursor(projection ?: DOC_PROJECTION)
        val dir = fileForDocId(ctx, parentDocumentId) ?: throw FileNotFoundException(parentDocumentId)
        val children = dir.listFiles()?.filter { visible(it) }?.sortedBy { it.name.lowercase() } ?: emptyList()
        for (f in children) docIdFor(ctx, f)?.let { addRow(c, it, f) }
        c.setNotificationUri(ctx.contentResolver, DocumentsContract.buildChildDocumentsUri(authority(ctx), parentDocumentId))
        return c
    }

    /** API 29+: the system's search passes its words in queryArgs (DocumentsContract.QUERY_ARG_DISPLAY_NAME). */
    override fun querySearchDocuments(rootId: String, projection: Array<out String>?, queryArgs: Bundle): Cursor {
        val words = queryArgs.getString(DocumentsContract.QUERY_ARG_DISPLAY_NAME).orEmpty()
        return querySearchDocuments(rootId, words, projection)
    }

    override fun querySearchDocuments(rootId: String, query: String, projection: Array<out String>?): Cursor {
        val c = MatrixCursor(projection ?: DOC_PROJECTION)
        val q = query.trim().lowercase()
        if (q.isEmpty()) return c
        var n = 0
        XreroDocuments.root(ctx).walkTopDown().filter { it.isFile && visible(it) }.forEach { f ->
            if (n < 50 && f.name.lowercase().contains(q)) {
                docIdFor(ctx, f)?.let { addRow(c, it, f); n++ }
            }
        }
        return c
    }

    /**
     * The chain of folders from `parentDocumentId` (or the root) down to a document. The system picker needs it to
     * open at a given place (EXTRA_INITIAL_URI: Save As opens in "Xrero Office") and to show the breadcrumb.
     */
    override fun findDocumentPath(parentDocumentId: String?, childDocumentId: String): DocumentsContract.Path {
        val child = fileForDocId(ctx, childDocumentId) ?: throw FileNotFoundException(childDocumentId)
        if (!child.exists()) throw FileNotFoundException(childDocumentId)
        val chain = mutableListOf<String>()
        var f: File? = child
        while (f != null) {
            val id = docIdFor(ctx, f) ?: break
            chain.add(0, id)
            if (id == (parentDocumentId ?: ROOT_DOC_ID)) break
            f = f.parentFile
        }
        if (chain.firstOrNull() != (parentDocumentId ?: ROOT_DOC_ID)) {
            throw FileNotFoundException("$childDocumentId is not below ${parentDocumentId ?: ROOT_DOC_ID}")
        }
        return DocumentsContract.Path(if (parentDocumentId == null) ROOT_ID else null, chain)
    }

    override fun getDocumentType(documentId: String): String {
        val f = fileForDocId(ctx, documentId) ?: throw FileNotFoundException(documentId)
        return mimeOf(f)
    }

    override fun isChildDocument(parentDocumentId: String, documentId: String): Boolean {
        val parent = fileForDocId(ctx, parentDocumentId) ?: return false
        val child = fileForDocId(ctx, documentId) ?: return false
        return child.canonicalPath.startsWith(parent.canonicalPath + File.separator)
    }

    override fun openDocument(documentId: String, mode: String, signal: CancellationSignal?): ParcelFileDescriptor {
        val f = fileForDocId(ctx, documentId) ?: throw FileNotFoundException(documentId)
        if (f.isDirectory) throw FileNotFoundException("$documentId is a folder")
        val pfdMode = ParcelFileDescriptor.parseMode(mode)
        if (pfdMode == ParcelFileDescriptor.MODE_READ_ONLY) return ParcelFileDescriptor.open(f, pfdMode)
        // a write: tell the Files app and the app's Recent / thumbnails once the writer has closed the file
        return ParcelFileDescriptor.open(f, pfdMode, Handler(Looper.getMainLooper())) {
            notifyParent(f)
        }
    }

    override fun openDocumentThumbnail(
        documentId: String,
        sizeHint: Point,
        signal: CancellationSignal?,
    ): AssetFileDescriptor {
        val f = fileForDocId(ctx, documentId) ?: throw FileNotFoundException(documentId)
        val w = maxOf(64, sizeHint.x)
        val h = maxOf(64, sizeHint.y)
        val png = Thumbnails.pngForOwnFile(ctx, f, w, h) ?: throw FileNotFoundException("no thumbnail")
        val pfd = ParcelFileDescriptor.open(png, ParcelFileDescriptor.MODE_READ_ONLY)
        return AssetFileDescriptor(pfd, 0, AssetFileDescriptor.UNKNOWN_LENGTH)
    }

    override fun createDocument(parentDocumentId: String, mimeType: String, displayName: String): String {
        val parent = fileForDocId(ctx, parentDocumentId) ?: throw FileNotFoundException(parentDocumentId)
        if (!parent.isDirectory) throw IllegalArgumentException("parent is not a folder")
        synchronized(XreroDocuments) {
            val f: File
            if (mimeType == Document.MIME_TYPE_DIR) {
                f = XreroDocuments.freeFile(ctx, FileNames.clean(displayName, "Folder"), parent)
                if (!f.mkdir()) throw IllegalStateException("cannot create folder")
            } else {
                var name = FileNames.clean(displayName, "Document")
                val format = OfficeFormats.byMime(mimeType)
                if (format != null) {
                    name = FileNames.withExtension(name, format)
                } else if (FileNames.extension(name).isEmpty()) {
                    MimeTypeMap.getSingleton().getExtensionFromMimeType(mimeType)?.let { name = "$name.$it" }
                }
                f = XreroDocuments.freeFile(ctx, name, parent)
                try {
                    if (!f.createNewFile()) throw IllegalStateException("cannot create file")
                } catch (e: IOException) {
                    throw IllegalStateException("cannot create file", e)
                }
            }
            notifyParent(f)
            Log.i(TAG, "provider created .${f.extension}")   // F-024: never the name in a release log
            return docIdFor(ctx, f) ?: throw IllegalStateException("outside the folder")
        }
    }

    override fun renameDocument(documentId: String, displayName: String): String? {
        val f = fileForDocId(ctx, documentId) ?: throw FileNotFoundException(documentId)
        if (documentId == ROOT_DOC_ID) throw IllegalArgumentException("the folder itself cannot be renamed")
        val parent = f.parentFile ?: throw FileNotFoundException(documentId)
        var name = FileNames.clean(displayName, FileNames.base(f.name))
        // the extension is the file's format: keep it when the new name drops it
        val ext = FileNames.extension(f.name)
        if (f.isFile && ext.isNotEmpty() && FileNames.extension(name).isEmpty()) name = "$name.$ext"
        if (name == f.name) return null
        val target = File(parent, name)
        val caseOnly = target.path.equals(f.path, ignoreCase = true)
        if (!caseOnly && target.exists()) throw IllegalStateException("a file with this name exists")
        val oldKey = XreroDocuments.keyFor(ctx, f)
        if (!f.renameTo(target)) throw IllegalStateException("rename failed")
        val newKey = XreroDocuments.keyFor(ctx, target)
        if (oldKey != null && newKey != null) {
            RecentFiles.get(ctx).renamedOwn(oldKey, newKey, target.name)
            Thumbnails.moveCaptured(ctx, oldKey, newKey)
        }
        notifyParent(target)
        return docIdFor(ctx, target)
    }

    override fun deleteDocument(documentId: String) {
        if (documentId == ROOT_DOC_ID) throw IllegalArgumentException("the folder itself cannot be deleted")
        val f = fileForDocId(ctx, documentId) ?: throw FileNotFoundException(documentId)
        val key = XreroDocuments.keyFor(ctx, f)
        if (!f.deleteRecursively()) throw IllegalStateException("delete failed")
        if (key != null) {
            RecentFiles.get(ctx).remove(key)
            Thumbnails.forgetCaptured(ctx, key)
        }
        notifyParent(f)
        Log.i(TAG, "provider deleted a document")
    }

    private fun notifyParent(f: File) {
        val parentId = f.parentFile?.let { docIdFor(ctx, it) } ?: ROOT_DOC_ID
        ctx.contentResolver.notifyChange(DocumentsContract.buildChildDocumentsUri(authority(ctx), parentId), null)
        ctx.contentResolver.notifyChange(DocumentsContract.buildRootsUri(authority(ctx)), null)
    }

    private fun addRow(c: MatrixCursor, docId: String, f: File) {
        val dir = f.isDirectory
        var flags = Document.FLAG_SUPPORTS_DELETE or Document.FLAG_SUPPORTS_RENAME
        flags = if (dir) {
            flags or Document.FLAG_DIR_SUPPORTS_CREATE
        } else {
            val thumb = OfficeFormats.byExt(FileNames.extension(f.name)) != null
            flags or Document.FLAG_SUPPORTS_WRITE or (if (thumb) Document.FLAG_SUPPORTS_THUMBNAIL else 0)
        }
        if (docId == ROOT_DOC_ID) flags = Document.FLAG_DIR_SUPPORTS_CREATE
        c.newRow().apply {
            add(Document.COLUMN_DOCUMENT_ID, docId)
            add(Document.COLUMN_DISPLAY_NAME, if (docId == ROOT_DOC_ID) ctx.getString(R.string.files_root_title) else f.name)
            add(Document.COLUMN_MIME_TYPE, mimeOf(f))
            add(Document.COLUMN_SIZE, if (dir) null else f.length())
            add(Document.COLUMN_LAST_MODIFIED, f.lastModified())
            add(Document.COLUMN_FLAGS, flags)
        }
    }

    companion object {
        private const val TAG = "XR files"
        const val ROOT_ID = "xrero"
        const val ROOT_DOC_ID = "root"

        private val ROOT_PROJECTION = arrayOf(
            Root.COLUMN_ROOT_ID, Root.COLUMN_FLAGS, Root.COLUMN_TITLE, Root.COLUMN_SUMMARY, Root.COLUMN_DOCUMENT_ID,
            Root.COLUMN_ICON, Root.COLUMN_AVAILABLE_BYTES, Root.COLUMN_MIME_TYPES,
        )
        private val DOC_PROJECTION = arrayOf(
            Document.COLUMN_DOCUMENT_ID, Document.COLUMN_MIME_TYPE, Document.COLUMN_DISPLAY_NAME,
            Document.COLUMN_LAST_MODIFIED, Document.COLUMN_FLAGS, Document.COLUMN_SIZE,
        )

        fun authority(context: Context) = context.packageName + ".documents"

        /** The root document's URI: the folder the "save to" screen and "Show in Files" open. */
        fun rootDocumentUri(context: Context): Uri = DocumentsContract.buildDocumentUri(authority(context), ROOT_DOC_ID)

        fun docIdFor(context: Context, file: File): String? {
            val rel = XreroDocuments.relativePath(context, file) ?: return null
            return if (rel.isEmpty()) ROOT_DOC_ID else "$ROOT_DOC_ID:${rel.replace(File.separatorChar, '/')}"
        }

        /** The file behind a document ID, or null when the ID is malformed or leaves the folder. */
        fun fileForDocId(context: Context, docId: String): File? {
            if (docId == ROOT_DOC_ID) return XreroDocuments.root(context)
            if (!docId.startsWith("$ROOT_DOC_ID:")) return null
            val rel = docId.substring(ROOT_DOC_ID.length + 1)
            if (rel.isEmpty() || rel.split('/').any { it == ".." || it == "." || it.isEmpty() }) return null
            return XreroDocuments.fileFor(context, rel)
        }

        fun uriFor(context: Context, file: File): Uri? =
            docIdFor(context, file)?.let { DocumentsContract.buildDocumentUri(authority(context), it) }

        /** The file behind one of this provider's document URIs (a VIEW from the Files app, a "save to" result). */
        fun fileForUri(context: Context, uri: Uri): File? {
            if (uri.authority != authority(context)) return null
            val id = try { DocumentsContract.getDocumentId(uri) } catch (e: Exception) { return null }
            return fileForDocId(context, id)
        }

        private fun visible(f: File) = !f.name.startsWith(".")

        fun mimeOf(f: File): String {
            if (f.isDirectory) return Document.MIME_TYPE_DIR
            OfficeFormats.byExt(FileNames.extension(f.name))?.let { return it.mime }
            val ext = FileNames.extension(f.name)
            return MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"
        }
    }
}
