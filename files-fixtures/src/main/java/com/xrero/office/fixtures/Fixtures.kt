package com.xrero.office.fixtures

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * The documents this "other app" holds. Office files are small but well-formed zip packages with a first-page picture
 * (docProps/thumbnail.jpeg), so the thumbnail path that reads it is exercised; the PDF is a real one-page PDF.
 * Contents are deterministic for a name, so a test can compare bytes.
 */
object Fixtures {
    fun mimeOf(name: String): String = when (name.substringAfterLast('.', "").lowercase()) {
        "docx" -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
        "xlsx" -> "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
        "pptx" -> "application/vnd.openxmlformats-officedocument.presentationml.presentation"
        "odt" -> "application/vnd.oasis.opendocument.text"
        "pdf" -> "application/pdf"
        "png" -> "image/png"
        else -> "application/octet-stream"
    }

    fun bytesFor(name: String): ByteArray = when (name.substringAfterLast('.', "").lowercase()) {
        "pdf" -> pdf(name)
        "png" -> png()
        "odt" -> zip(listOf("mimetype" to "application/vnd.oasis.opendocument.text".toByteArray(),
            "content.xml" to xml("office:document-content", name), "Thumbnails/thumbnail.png" to png()))
        else -> zip(listOf(
            "[Content_Types].xml" to xml("Types", name),
            "_rels/.rels" to xml("Relationships", name),
            "docProps/thumbnail.jpeg" to jpeg(),
            "content.xml" to xml("body", name),
        ))
    }

    private fun xml(root: String, name: String) =
        "<?xml version=\"1.0\" encoding=\"UTF-8\"?><$root note=\"$name\">مرحبا بالعالم - fixture</$root>".toByteArray()

    private fun zip(entries: List<Pair<String, ByteArray>>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { z ->
            for ((n, b) in entries) {
                val e = ZipEntry(n)
                e.time = 0L                     // deterministic bytes
                z.putNextEntry(e)
                z.write(b)
                z.closeEntry()
            }
        }
        return out.toByteArray()
    }

    private fun picture(): Bitmap {
        val bmp = Bitmap.createBitmap(120, 160, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawColor(Color.WHITE)
        val p = Paint().apply { color = Color.rgb(0x1F, 0x7A, 0x8C) }
        c.drawRect(10f, 10f, 110f, 40f, p)
        return bmp
    }

    private fun jpeg(): ByteArray = ByteArrayOutputStream().also { picture().compress(Bitmap.CompressFormat.JPEG, 90, it) }.toByteArray()
    private fun png(): ByteArray = ByteArrayOutputStream().also { picture().compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()

    private fun pdf(name: String): ByteArray {
        val doc = PdfDocument()
        val page = doc.startPage(PdfDocument.PageInfo.Builder(595, 842, 1).create())
        val p = Paint().apply { color = Color.BLACK; textSize = 24f }
        page.canvas.drawText("Xrero fixture: $name", 72f, 100f, p)
        page.canvas.drawRect(72f, 140f, 300f, 200f, Paint().apply { color = Color.rgb(0x1F, 0x7A, 0x8C) })
        doc.finishPage(page)
        val out = ByteArrayOutputStream()
        doc.writeTo(out)
        doc.close()
        return out.toByteArray()
    }
}
