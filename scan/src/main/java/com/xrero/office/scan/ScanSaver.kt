package com.xrero.office.scan

import android.content.ContentResolver
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.net.Uri
import android.util.Log
import androidx.annotation.WorkerThread
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.time.ZonedDateTime
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * The app's own documents folder ("Xrero Office" in the system Files app, through the app's DocumentsProvider) as
 * Scan sees it: the files layer's folder once the app has called [install] (see [DocumentsSink] for the wiring),
 * else [standalone].
 */
object ScanStorage {
    /** The folder inside the app's files directory, the same one the files layer uses (`XreroDocuments.FOLDER`). */
    const val FOLDER = "Documents"

    @Volatile
    private var installed: DocumentsSink? = null

    /** Called once by the app (Application.onCreate) with the files layer's folder; null puts back [standalone]. */
    fun install(sink: DocumentsSink?) {
        installed = sink
    }

    /** Where scans are saved now. */
    fun sink(context: Context): DocumentsSink = installed ?: standalone(context)

    /** `files/Documents` without the files layer: the same folder and naming rule, but nobody to tell of changes. */
    fun standalone(context: Context): DocumentsSink = FolderSink(File(context.applicationContext.filesDir, FOLDER))

    fun documentsDir(context: Context): File = sink(context).root()
}

/** A documents folder without the files layer behind it; [onChanged] hears of every saved scan. */
class FolderSink(private val folder: File, private val onChanged: (File) -> Unit = {}) : DocumentsSink {
    override fun root(): File = folder
    override fun changed(file: File) = onChanged(file)
}

/**
 * Turns scanned page images into one PDF in the documents folder - iOS `DocumentScanner.finish` + `writePDF`:
 * named "Scan <date>" / "مسح <date>" (Latin digits), one page per image, 595 pt wide, JPEG at quality 75.
 * The folder, the free name and the change notice come from [documents] (the files layer once it is wired).
 */
class ScanSaver(
    context: Context,
    private val documents: DocumentsSink = ScanStorage.sink(context),
    private val now: () -> ZonedDateTime = { ZonedDateTime.now() },
) {
    private val app = context.applicationContext
    private val resolver: ContentResolver = app.contentResolver

    /**
     * Saves [pages] as one PDF and returns it. [prefix] is "Scan" or "مسح" (the interface language).
     * Nothing is left behind on failure: the PDF is written to the cache and moved into place only when complete.
     */
    @WorkerThread
    @Throws(IOException::class)
    fun save(pages: List<Uri>, prefix: String): File {
        require(pages.isNotEmpty()) { "no pages to save" }
        val documentsDir = documents.root()
        if (!documentsDir.isDirectory && !documentsDir.mkdirs()) throw IOException("cannot create $documentsDir")
        val time = now()
        val title = ScanNaming.baseName(prefix, time.toLocalDate())
        val part = File.createTempFile("xr-scan-", ".pdf.part", app.cacheDir)
        try {
            FileOutputStream(part).use { file ->
                val buffered = file.buffered(1 shl 16)
                val writer = ScanPdfWriter(buffered)
                for (uri in pages) writer.addPage(encodePage(uri))
                writer.finish(title, time)
                buffered.flush()
                file.fd.sync()
            }
            val target = synchronized(LOCK) {
                documents.freeFile("$title.pdf").also { moveInto(part, it) }
            }
            Log.i(TAG, "scan saved .${target.extension} pages=${pages.size} bytes=${target.length()}")   // F-024: no name
            // the system Files app and open pickers list the new PDF; the scan is saved whatever happens here
            try {
                documents.changed(target)
            } catch (e: RuntimeException) {
                Log.w(TAG, "could not announce the saved scan (.${target.extension})", e)   // F-024: no name
            }
            return target
        } catch (e: IllegalArgumentException) {
            throw IOException("a scanned page could not be read", e)
        } finally {
            part.delete()
        }
    }

    /**
     * Deletes the scanner's own page images once the PDF is saved, so photographed paper does not linger in the cache.
     * Only plain files inside this app's cache folder are touched.
     */
    fun discardSources(pages: List<Uri>) {
        val cache = app.cacheDir.canonicalPath + File.separator
        for (uri in pages) {
            if (uri.scheme != ContentResolver.SCHEME_FILE) continue
            val file = File(uri.path ?: continue)
            val inCache = runCatching { file.canonicalPath.startsWith(cache) }.getOrDefault(false)
            if (inCache && file.isFile && !file.delete()) Log.w(TAG, "could not delete a scanned page (.${file.extension})")   // F-024: no name
        }
    }

    /** One page image as JPEG bytes: decoded smaller when huge, upright (EXIF), flattened on white, quality 75. */
    @WorkerThread
    internal fun encodePage(uri: Uri): ByteArray {
        val source = ImageDecoder.createSource(resolver, uri)
        var bitmap = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            // power-of-two sampling keeps the proportions whatever the orientation; the exact size comes below
            val longest = max(info.size.width, info.size.height)
            var sample = 1
            while (longest / (sample * 2) >= MAX_EDGE) sample *= 2
            if (sample > 1) decoder.setTargetSampleSize(sample)
        }
        val longest = max(bitmap.width, bitmap.height)
        if (longest > MAX_EDGE) {
            val scale = MAX_EDGE.toDouble() / longest
            val w = (bitmap.width * scale).roundToInt().coerceAtLeast(1)
            val h = (bitmap.height * scale).roundToInt().coerceAtLeast(1)
            val scaled = Bitmap.createScaledBitmap(bitmap, w, h, true)
            if (scaled !== bitmap) bitmap.recycle()
            bitmap = scaled
        }
        if (bitmap.hasAlpha()) {
            val flat = Bitmap.createBitmap(bitmap.width, bitmap.height, Bitmap.Config.ARGB_8888)
            Canvas(flat).apply {
                drawColor(Color.WHITE)
                drawBitmap(bitmap, 0f, 0f, null)
            }
            bitmap.recycle()
            bitmap = flat
        }
        try {
            val bytes = ByteArrayOutputStream(1 shl 19)
            if (!bitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, bytes)) throw IOException("JPEG encoding failed")
            return bytes.toByteArray()
        } finally {
            bitmap.recycle()
        }
    }

    private fun moveInto(part: File, target: File) {
        if (part.renameTo(target)) return
        // a different file system (should not happen: cache and files share the app's data folder)
        try {
            part.inputStream().use { input -> FileOutputStream(target).use { output -> input.copyTo(output); output.fd.sync() } }
        } catch (e: IOException) {
            target.delete()
            throw e
        }
    }

    companion object {
        private const val TAG = "XrScan"
        private val LOCK = Any()

        /** Longest side of a page image in pixels: about 170 dpi on A4, sharp for reading, a few hundred kB a page. */
        const val MAX_EDGE = 2000

        /** iOS: jpegData(compressionQuality: 0.75). */
        const val JPEG_QUALITY = 75
    }
}
