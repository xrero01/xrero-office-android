package com.xrero.office.editor.chrome.pdf

import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.xrero.office.editor.chrome.EditorChromeController
import com.xrero.office.editor.chrome.R
import java.io.ByteArrayOutputStream
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/**
 * The PDF bar's state (iOS `PDFToolModel`): Annotate / Fill & Sign, the tool that is on, the last colour and opacity
 * (remembered in this module's preferences), whether "My signature" is kept, and the picture on its way into the page.
 */
class PdfToolModel(private val prefs: SharedPreferences?, val signatures: SignatureStore? = null) {
    enum class Mode(val wire: String) { ANNOTATE("annotate"), FILL("fill") }
    enum class Tool(val wire: String) { NONE("none"), HIGHLIGHT("highlight"), UNDERLINE("underline"), STRIKE("strike"), PEN("pen"), ERASER("eraser") }
    data class Swatch(val hex: String, val label: Int)

    var mode by mutableStateOf(Mode.entries.firstOrNull { it.wire == prefs?.getString(K_MODE, null) } ?: Mode.ANNOTATE)
        private set
    var tool by mutableStateOf(Tool.NONE)
        private set
    var color by mutableStateOf(prefs?.getString(K_COLOR, null)?.takeIf { c -> SWATCHES.any { it.hex == c } } ?: "FFD60A")
        private set
    var opacity by mutableStateOf(prefs?.getInt(K_OPACITY, 100)?.takeIf { it in OPACITIES } ?: 100)
        private set
    var hasMySignature by mutableStateOf(signatures?.exists == true)
        private set
    /** The test tag of the button whose picture is being placed (its icon shows on), or null. */
    var placing by mutableStateOf<String?>(null)

    fun chooseMode(m: Mode) {
        mode = m
        prefs?.edit()?.putString(K_MODE, m.wire)?.apply()
    }

    fun refreshSignature() { hasMySignature = signatures?.exists == true }

    /** A new colour; the tool that is on takes it at once. */
    fun setColor(hex: String, c: EditorChromeController) {
        color = hex
        prefs?.edit()?.putString(K_COLOR, hex)?.apply()
        if (tool != Tool.NONE && tool != Tool.ERASER) select(tool, c)
    }

    fun setOpacity(v: Int, c: EditorChromeController) {
        opacity = v
        prefs?.edit()?.putInt(K_OPACITY, v)?.apply()
        if (tool != Tool.NONE && tool != Tool.ERASER) select(tool, c)
    }

    /** One call: the engine switches the tool (and everything else off). The button shows on only after "ok". */
    fun select(t: Tool, c: EditorChromeController) {
        if (t == Tool.NONE) tool = Tool.NONE
        c.pdfTool(t.wire, color, opacity) { r -> tool = if (r.ok) t else Tool.NONE }
    }

    /** Marks (check, cross, date) in the chosen colour, except yellow, which is unreadable on paper: black then. */
    val inkColor: Int get() = if (color == "FFD60A") Color.BLACK else (0xFF000000.toInt() or color.toInt(16))

    companion object {
        val SWATCHES = listOf(
            Swatch("FFD60A", R.string.xrc_colour_yellow), Swatch("34C759", R.string.xrc_colour_green),
            Swatch("0A84FF", R.string.xrc_colour_blue), Swatch("FF375F", R.string.xrc_colour_pink),
            Swatch("FF3B30", R.string.xrc_colour_red), Swatch("1C1C1E", R.string.xrc_colour_black),
        )
        val OPACITIES = listOf(100, 75, 50, 25)
        private const val K_MODE = "pdf_mode"
        private const val K_COLOR = "pdf_color"
        private const val K_OPACITY = "pdf_opacity"
    }
}

/**
 * "My signature": one PNG on this device only, in the app's no-backup folder (excluded from cloud backup and device
 * transfer). Never sent anywhere.
 */
class SignatureStore(baseDir: File) {
    private val file = File(File(baseDir, "signatures"), "my-signature.png")
    val exists: Boolean get() = file.isFile
    fun load(): ByteArray? = runCatching { file.readBytes() }.getOrNull()
    fun save(png: ByteArray) {
        runCatching {
            file.parentFile?.mkdirs()
            val tmp = File(file.parentFile, "my-signature.tmp")
            tmp.writeBytes(png)
            if (!tmp.renameTo(file)) { file.delete(); tmp.renameTo(file) }
        }
    }
    fun delete() { file.delete() }
}

/** Pictures for the page, as PNG with a transparent background, plus their width / height ratio. */
object PdfPictures {
    /** A bold check mark or cross, drawn as strokes (no font needed), 256 px square. */
    fun mark(cross: Boolean, color: Int): ByteArray {
        val side = 256
        val bmp = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color; style = Paint.Style.STROKE; strokeWidth = side * 0.13f
            strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
        }
        val path = Path()
        if (cross) {
            path.moveTo(side * 0.2f, side * 0.2f); path.lineTo(side * 0.8f, side * 0.8f)
            path.moveTo(side * 0.8f, side * 0.2f); path.lineTo(side * 0.2f, side * 0.8f)
        } else {
            path.moveTo(side * 0.14f, side * 0.54f); path.lineTo(side * 0.4f, side * 0.8f); path.lineTo(side * 0.86f, side * 0.22f)
        }
        c.drawPath(path, p)
        return png(bmp)
    }

    /** Today's date the way the app's language writes it; digits stay Western in both languages. */
    fun date(ar: Boolean, color: Int, now: Date = Date()): Pair<ByteArray, Double>? {
        val locale = if (ar) Locale.forLanguageTag("ar-AE-u-nu-latn") else Locale.UK
        val s = SimpleDateFormat("d MMM yyyy", locale).format(now)
        return text(s, Typeface.create(Typeface.DEFAULT, Typeface.BOLD), 96f, color)
    }

    /** One line of text as a picture (a typed signature, the date). */
    fun text(s: String, typeface: Typeface, sizePx: Float, color: Int): Pair<ByteArray, Double>? {
        val t = s.trim()
        if (t.isEmpty()) return null
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.typeface = typeface; textSize = sizePx; this.color = color }
        val fm = p.fontMetrics
        val pad = sizePx * 0.15f
        val w = ceil(p.measureText(t) + pad * 2).toInt().coerceAtLeast(1)
        val h = ceil(fm.descent - fm.ascent + pad * 2).toInt().coerceAtLeast(1)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        Canvas(bmp).drawText(t, pad, pad - fm.ascent, p)
        return png(bmp) to w.toDouble() / max(h, 1)
    }

    /** Drawn strokes (points in px, a stroke per list) trimmed to what was drawn, at most 900 px wide. */
    fun strokes(strokes: List<List<Pair<Float, Float>>>, widthPx: Float = 6f): Pair<ByteArray, Double>? {
        val pts = strokes.flatten()
        if (pts.isEmpty()) return null
        val b = RectF(pts.minOf { it.first }, pts.minOf { it.second }, pts.maxOf { it.first }, pts.maxOf { it.second })
        b.inset(-widthPx - 6, -widthPx - 6)
        if (b.width() < 2 || b.height() < 2) return null
        val k = min(1f, 900f / b.width())
        val w = ceil(b.width() * k).toInt().coerceAtLeast(1)
        val h = ceil(b.height() * k).toInt().coerceAtLeast(1)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.scale(k, k)
        c.translate(-b.left, -b.top)
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK; style = Paint.Style.STROKE; strokeWidth = widthPx
            strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
        }
        for (s in strokes) {
            if (s.isEmpty()) continue
            val path = Path()
            path.moveTo(s[0].first, s[0].second)
            if (s.size == 1) path.lineTo(s[0].first + 0.1f, s[0].second)
            for (i in 1 until s.size) path.lineTo(s[i].first, s[i].second)
            c.drawPath(path, p)
        }
        return png(bmp) to w.toDouble() / max(h, 1)
    }

    /** A picked photo, at most 900 px wide. */
    fun photo(bmp: Bitmap): Pair<ByteArray, Double> {
        val k = min(1f, 900f / max(bmp.width, 1))
        val w = (bmp.width * k).toInt().coerceAtLeast(1)
        val h = (bmp.height * k).toInt().coerceAtLeast(1)
        val out = if (k < 1f) Bitmap.createScaledBitmap(bmp, w, h, true) else bmp
        return png(out) to w.toDouble() / max(h, 1)
    }

    fun png(bmp: Bitmap): ByteArray {
        val o = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.PNG, 100, o)
        return o.toByteArray()
    }
}
