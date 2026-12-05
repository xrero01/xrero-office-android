package com.xrero.office.editor

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest

/** The editors and the format each one saves (iOS OfficeKind): docx, xlsx, pptx and PDF only, as on iOS. */
enum class OfficeKind(val doctype: String, val extension: String, val mime: String) {
    WORD("word", "docx", "application/vnd.openxmlformats-officedocument.wordprocessingml.document"),
    CELL("cell", "xlsx", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"),
    SLIDE("slide", "pptx", "application/vnd.openxmlformats-officedocument.presentationml.presentation"),
    PDF("pdf", "pdf", "application/pdf");

    companion object {
        /** what "New" offers (a PDF is opened, never created blank) */
        val creatable = listOf(WORD, CELL, SLIDE)

        fun ofName(name: String): OfficeKind? {
            val ext = name.substringAfterLast('.', "").lowercase()
            return entries.firstOrNull { it.extension == ext }
        }
    }
}

/**
 * The document an editor works on: an app file (files/Documents/...) or a document of another app (content:// from the
 * system picker or Open-in). The page reads it through /xr-io/open/<token> ([open]); a save rewrites it ([write]) and
 * reads it back: the write counts only when size and SHA-256 match (plan D "Save in place: rwt, then read back").
 * Moving bytes only: opening and saving the format itself happens in the editor (x2t WebAssembly), as on iOS.
 */
class EditorDocument private constructor(
    val name: String,
    val kind: OfficeKind,
    val file: File?,
    val uri: Uri?,
) {
    /** the bytes as last read from / written to the document */
    fun open(resolver: ContentResolver): InputStream =
        file?.let { FileInputStream(it) } ?: resolver.openInputStream(uri!!) ?: throw IOException("cannot open $uri")

    /**
     * Writes [bytes] as the document's new content and verifies it by reading it back. App files: a temporary file
     * renamed over the old one (atomic). Other apps' documents: openFileDescriptor("rwt") (truncate, the plan's SAF
     * rule). Throws IOException with the reason when anything differs.
     */
    fun write(resolver: ContentResolver, bytes: ByteArray) {
        val want = sha256(bytes)
        if (file != null) {
            val tmp = File(file.parentFile, ".${file.name}.saving")
            tmp.outputStream().use { it.write(bytes); it.fd.sync() }
            if (!tmp.renameTo(file)) {
                tmp.delete()
                throw IOException("could not replace ${file.name}")
            }
        } else {
            val pfd = resolver.openFileDescriptor(uri!!, "rwt") ?: throw IOException("cannot write $uri")
            pfd.use { d -> java.io.FileOutputStream(d.fileDescriptor).use { it.write(bytes); it.fd.sync() } }
        }
        val back = open(resolver).use { it.readBytes() }
        if (back.size != bytes.size || !sha256(back).contentEquals(want)) {
            throw IOException("read-back differs: wrote ${bytes.size} bytes, read ${back.size}")
        }
    }

    override fun toString() = "$name (${kind.doctype}, ${file?.path ?: uri})"

    companion object {
        fun ofFile(file: File, title: String? = null): EditorDocument? {
            val name = title ?: file.name
            val kind = OfficeKind.ofName(file.name) ?: return null
            return EditorDocument(name, kind, file, null)
        }

        fun ofUri(context: Context, uri: Uri, title: String? = null): EditorDocument? {
            val name = title ?: displayName(context, uri) ?: return null
            val kind = OfficeKind.ofName(name) ?: return null
            return EditorDocument(name, kind, null, uri)
        }

        private fun displayName(context: Context, uri: Uri): String? = try {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        } catch (e: Exception) {
            null
        } ?: uri.lastPathSegment

        fun sha256(b: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(b)
    }
}

/** New documents and the app's own document folder (files/Documents, "Xrero Office"). */
object Blanks {
    fun documents(context: Context): File = File(context.filesDir, "Documents").apply { mkdirs() }

    /**
     * A new [kind] document from the packaged blanks: web/templates/<lang>/new.<ext> (Xrero's own right-to-left Arabic
     * blanks for "ar", scripts/make_blank_templates.py), written as [fileName] into the document folder (a free name:
     * "name (2).docx" when it exists).
     */
    fun create(context: Context, kind: OfficeKind, lang: String, fileName: String): File {
        require(kind in OfficeKind.creatable) { "no blank ${kind.extension}" }
        val folder = if (lang == "ar") "ar" else "en"
        val bytes = context.assets.open("web/templates/$folder/new.${kind.extension}").use { it.readBytes() }
        val dir = documents(context)
        val base = fileName.substringBeforeLast('.')
        var f = File(dir, "$base.${kind.extension}")
        var n = 2
        while (f.exists()) f = File(dir, "$base ($n).${kind.extension}").also { n++ }
        f.writeBytes(bytes)
        return f
    }
}
