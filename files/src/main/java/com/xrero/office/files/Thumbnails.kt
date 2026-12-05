package com.xrero.office.files

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.util.Log
import android.util.Size
import androidx.annotation.WorkerThread
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream

/**
 * First-page pictures for Recent and for the "Xrero Office" root in the system Files app (iOS ThumbnailCache).
 *
 * Sources, best first:
 * 1. the page the editor drew last (captured on save / close by the editor and stored with [storeCaptured]);
 * 2. the provider's own thumbnail for other apps' files (DocumentsContract FLAG_SUPPORTS_THUMBNAIL);
 * 3. the picture saved inside the file (docProps/thumbnail.* in .docx/.xlsx/.pptx, Thumbnails/thumbnail.png in
 *    OpenDocument files);
 * 4. a PDF's first page (PdfRenderer).
 * None: null, and the row keeps its kind icon. Generated pictures are cached as PNG in cache/xr-thumbs under a key
 * made of the file's key, its modification time and the size, so an edited file gets a new picture and an unchanged
 * one is never rendered twice. No file name ends up in the cache folder.
 */
object Thumbnails {
    private const val TAG = "XR files"
    /** Files larger than this are not streamed through just to find an embedded picture. */
    private const val MAX_STREAM_SCAN = 25L * 1024 * 1024
    /** An embedded picture is read at most this deep: the size a zip declares for an entry is not trusted. */
    private const val MAX_PICTURE = 8 * 1024 * 1024

    private fun cacheDir(context: Context) = File(context.cacheDir, "xr-thumbs").also { it.mkdirs() }
    private fun capturedDir(context: Context) = File(context.noBackupFilesDir, "xr-thumbs-captured").also { it.mkdirs() }

    private fun hash(s: String) = VerifiedWrite.hex(VerifiedWrite.sha256(s.toByteArray(Charsets.UTF_8)))

    /** The editor's picture of a document's first page (PNG or JPEG bytes), kept for its Recent key. */
    @WorkerThread
    fun storeCaptured(context: Context, key: String, image: ByteArray) {
        val f = File(capturedDir(context), hash(key) + ".img")
        try {
            XreroDocuments.writeAtomically(f, image)
        } catch (e: IOException) {
            Log.w(TAG, "captured thumbnail not stored: $e")
        }
    }

    /** Moves a captured picture with its document (copy on first edit, rename). */
    fun moveCaptured(context: Context, fromKey: String, toKey: String) {
        val from = File(capturedDir(context), hash(fromKey) + ".img")
        if (from.exists()) from.renameTo(File(capturedDir(context), hash(toKey) + ".img"))
    }

    fun forgetCaptured(context: Context, key: String) {
        File(capturedDir(context), hash(key) + ".img").delete()
    }

    /** A thumbnail for a Recent row (own file or another app's), at most `w` x `h` pixels. */
    @WorkerThread
    fun forRecent(context: Context, item: RecentItem, w: Int, h: Int): Bitmap? {
        val own = XreroDocuments.fileForKey(context, item.key)
        if (own != null) return forOwnFile(context, own, w, h)
        val uri = Uri.parse(item.key)
        return forUri(context, uri, item.key, w, h)
    }

    /** A thumbnail for a file in the app's own folder. */
    @WorkerThread
    fun forOwnFile(context: Context, file: File, w: Int, h: Int): Bitmap? {
        if (!file.isFile) return null
        val key = XreroDocuments.keyFor(context, file) ?: return null
        val cacheFile = File(cacheDir(context), hash("$key|${file.lastModified()}|${file.length()}|${w}x$h") + ".png")
        readCache(cacheFile)?.let { return it }
        // any format of the folder (a Save As copy in .odt has its picture too), not only the ones the app opens
        val format = OfficeFormats.byExt(FileNames.extension(file.name)) ?: return null
        val bmp = captured(context, key, w, h)
            ?: embeddedFromZipFile(file, format, w, h)
            ?: if (format.kind == OfficeKind.PDF) pdfPage(ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY), w, h) else null
        if (bmp != null) writeCache(cacheFile, bmp)
        return bmp
    }

    /** A thumbnail for another app's file (content URI). */
    @WorkerThread
    fun forUri(context: Context, uri: Uri, key: String, w: Int, h: Int): Bitmap? {
        val info = UriAccess.info(context, uri)
        val stamp = info.lastModified ?: info.size ?: 0L
        val cacheFile = File(cacheDir(context), hash("$key|$stamp|${w}x$h") + ".png")
        readCache(cacheFile)?.let { return it }
        val format = OfficeFormats.detect(info.name, info.mime) ?: return null
        var bmp = captured(context, key, w, h)
        if (bmp == null && info.supportsThumbnail) {
            bmp = try { context.contentResolver.loadThumbnail(uri, Size(w, h), null) } catch (e: Exception) { null }
        }
        if (bmp == null && format.kind != OfficeKind.PDF && (info.size ?: Long.MAX_VALUE) <= MAX_STREAM_SCAN) {
            bmp = try {
                context.contentResolver.openInputStream(uri)?.use { embeddedFromStream(it, format, w, h) }
            } catch (e: Exception) { null }
        }
        if (bmp == null && format.kind == OfficeKind.PDF) {
            bmp = try {
                context.contentResolver.openFileDescriptor(uri, "r")?.let { pdfPage(it, w, h) }
            } catch (e: Exception) { null }
        }
        if (bmp != null) writeCache(cacheFile, bmp)
        return bmp
    }

    /** PNG bytes of a thumbnail for the DocumentsProvider, or null. */
    @WorkerThread
    fun pngForOwnFile(context: Context, file: File, w: Int, h: Int): File? {
        val bmp = forOwnFile(context, file, w, h) ?: return null
        val key = XreroDocuments.keyFor(context, file) ?: return null
        val f = File(cacheDir(context), hash("$key|${file.lastModified()}|${file.length()}|${w}x$h") + ".png")
        if (!f.isFile) writeCache(f, bmp)
        return f.takeIf { it.isFile }
    }

    private fun captured(context: Context, key: String, w: Int, h: Int): Bitmap? {
        val f = File(capturedDir(context), hash(key) + ".img")
        if (!f.isFile) return null
        return decodeScaled(f.readBytes(), w, h)
    }

    private fun embeddedNames(format: OfficeFormat): List<String> = when (format.ext) {
        "odt", "ott", "odp", "otp" -> listOf("Thumbnails/thumbnail.png")
        "rtf", "pdf" -> emptyList()
        else -> listOf("docProps/thumbnail.jpeg", "docProps/thumbnail.jpg", "docProps/thumbnail.png")
    }

    private fun embeddedFromZipFile(file: File, format: OfficeFormat, w: Int, h: Int): Bitmap? {
        val names = embeddedNames(format)
        if (names.isEmpty()) return null
        return try {
            ZipFile(file).use { zip ->
                for (n in names) {
                    val e = zip.getEntry(n) ?: continue
                    if (e.size > MAX_PICTURE) continue
                    val bytes = zip.getInputStream(e).use { Capped.read(it, MAX_PICTURE) } ?: continue
                    decodeScaled(bytes, w, h)?.let { return it }
                }
                null
            }
        } catch (e: Exception) {
            null
        }
    }

    private fun embeddedFromStream(input: InputStream, format: OfficeFormat, w: Int, h: Int): Bitmap? {
        val names = embeddedNames(format).toSet()
        if (names.isEmpty()) return null
        ZipInputStream(input).use { zip ->
            while (true) {
                val e = zip.nextEntry ?: return null
                if (e.name in names) {
                    // too big: stop here (moving on to the next entry would inflate the rest of this one)
                    val bytes = Capped.read(zip, MAX_PICTURE) ?: return null
                    decodeScaled(bytes, w, h)?.let { return it }
                }
            }
        }
    }

    private fun pdfPage(pfd: ParcelFileDescriptor, w: Int, h: Int): Bitmap? {
        try {
            val renderer = PdfRenderer(pfd)          // owns pfd from here: closing it closes pfd
            try {
                if (renderer.pageCount == 0) return null
                val page = renderer.openPage(0)
                try {
                    val scale = minOf(w.toFloat() / page.width, h.toFloat() / page.height)
                    val bw = maxOf(1, (page.width * scale).toInt())
                    val bh = maxOf(1, (page.height * scale).toInt())
                    val bmp = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
                    Canvas(bmp).drawColor(Color.WHITE)
                    page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    return bmp
                } finally {
                    page.close()
                }
            } finally {
                renderer.close()
            }
        } catch (e: Exception) {
            Log.w(TAG, "pdf thumbnail failed: $e")
            try { pfd.close() } catch (_: Exception) {}
            return null
        }
    }

    private fun decodeScaled(bytes: ByteArray, w: Int, h: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= w && bounds.outHeight / (sample * 2) >= h) sample *= 2
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts) ?: return null
        val scale = minOf(w.toFloat() / bmp.width, h.toFloat() / bmp.height, 1f)
        if (scale >= 1f) return bmp
        return Bitmap.createScaledBitmap(bmp, maxOf(1, (bmp.width * scale).toInt()), maxOf(1, (bmp.height * scale).toInt()), true)
    }

    private fun readCache(f: File): Bitmap? = if (f.isFile) BitmapFactory.decodeFile(f.path) else null

    private fun writeCache(f: File, bmp: Bitmap) {
        try {
            val tmp = File(f.parentFile, f.name + ".tmp")
            tmp.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
            if (!tmp.renameTo(f)) tmp.delete()
        } catch (e: Exception) {
            Log.w(TAG, "thumbnail cache write failed: $e")
        }
    }
}
