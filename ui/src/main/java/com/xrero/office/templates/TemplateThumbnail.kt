package com.xrero.office.templates

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow

/**
 * A drawn preview of a template's first page (iOS TemplateThumbnail: its real layout in miniature, not a photo):
 * always a white page, as the document itself is, and mirrored for Arabic. Sizes are in units of a 150 x 200 page.
 * Decorative: the card's label names the template.
 */
@Composable
fun TemplateThumbnail(layout: String, lang: String, title: String, modifier: Modifier = Modifier) {
    val measurer = rememberTextMeasurer()
    val rtl = lang == "ar"
    Canvas(
        modifier
            .aspectRatio(3f / 4f)
            .background(Color.White)
            .clearAndSetSemantics { },
    ) {
        val page = Page(this, size.width / 150f, rtl, measurer)
        when (layout) {
            "invoice" -> page.invoice(title)
            "cv" -> page.cv()
            "minutes" -> page.minutes(title)
            "budget" -> page.budget(title)
            else -> page.letter()
        }
    }
}

private val Accent = Color(0xFF0B6E7F)
private val Ink = Color(0xFF1F292F)
private val Grey = Color(0xFFCCD4D9)
private val Light = Color(0xFFE8F1F3)
private val Input = Color(0xFFFFFBEA)
private val Line = Color(0xFFB8C4C9)

private enum class RowKind { HEADER, SECTION, TOTAL, PLAIN, INPUT }

/** A cursor down the page: each piece is drawn at the start margin, then the cursor moves below it. */
private class Page(val d: DrawScope, val u: Float, val rtl: Boolean, val measurer: TextMeasurer) {
    val left = 12f
    var y = 12f

    /** A rectangle in page units at the start side (mirrored for Arabic). */
    fun rect(x: Float, top: Float, w: Float, h: Float, color: Color, radius: Float = 0f) {
        val xs = if (rtl) 150f - x - w else x
        d.drawRoundRect(color, Offset(xs * u, top * u), Size(w * u, h * u), CornerRadius(radius * u, radius * u))
    }

    fun strokeRect(x: Float, top: Float, w: Float, h: Float, color: Color, width: Float) {
        val xs = if (rtl) 150f - x - w else x
        d.drawRect(color, Offset(xs * u, top * u), Size(w * u, h * u), style = Stroke(width * u))
    }

    fun bar(w: Float, h: Float = 2.6f, color: Color = Grey, x: Float = left) {
        rect(x, y, w, h, color, h / 2f)
        y += h
    }

    fun gap(g: Float = 3f) {
        y += g
    }

    fun lines(widths: List<Float>) {
        widths.forEachIndexed { i, w ->
            if (i > 0) gap()
            bar(w)
        }
    }

    fun rule(color: Color = Accent, h: Float = 1f) {
        rect(left, y, 126f, h, color)
        y += h
    }

    fun heading(text: String, size: Float = 12f) {
        val style = TextStyle(color = Accent, fontWeight = FontWeight.Bold, fontSize = with(d) { (size * u).toSp() })
        val laid = measurer.measure(text, style, maxLines = 1, overflow = TextOverflow.Ellipsis,
            constraints = androidx.compose.ui.unit.Constraints(maxWidth = (126f * u).toInt().coerceAtLeast(1)))
        val w = laid.size.width.toFloat()
        val x = if (rtl) (150f - left) * u - w else left * u
        d.drawText(laid, topLeft = Offset(x, y * u))
        y += laid.size.height / u
    }

    fun section(w: Float = 34f) {
        gap(3f)
        bar(w, 3.2f, Accent)
        gap(1.5f)
        rect(left, y, 126f, 0.5f, Line)
        y += 0.5f
    }

    fun dotLine(w: Float) {
        val cy = y + 1.3f
        val cx = if (rtl) 150f - left - 1f else left + 1f
        d.drawCircle(Accent, 1f * u, Offset(cx * u, cy * u))
        rect(left + 5f, y, w, 2.6f, Grey, 1.3f)
        y += 2.6f
    }

    /** A table row: widths in page units; the first column carries a label bar, the others a number at the end. */
    fun row(kind: RowKind, widths: List<Float>, labelFill: Boolean = false, x0: Float = left) {
        var x = x0
        widths.forEachIndexed { i, w ->
            val fill = when (kind) {
                RowKind.HEADER -> Accent
                RowKind.SECTION, RowKind.TOTAL -> Light
                RowKind.INPUT -> if (i > 0 && i < widths.size - 1) Input else if (labelFill && i == 0) Light else Color.White
                RowKind.PLAIN -> if (labelFill && i == 0) Light else Color.White
            }
            rect(x, y, w, 7f, fill)
            strokeRect(x, y, w, 7f, Line, 0.4f)
            if (i == 0 || kind != RowKind.SECTION) {
                val ink = when (kind) {
                    RowKind.HEADER -> Color.White.copy(alpha = 0.85f)
                    RowKind.SECTION, RowKind.TOTAL -> Ink.copy(alpha = 0.55f)
                    else -> Grey
                }
                val bw = minOf(w * if (i == 0) 0.6f else 0.45f, 40f)
                val bx = if (i == 0) x + 2f else x + w - 2f - bw
                rect(bx, y + 2.6f, bw, 1.8f, ink, 0.9f)
            }
            x += w
        }
        y += 7f
    }

    fun letter() {
        bar(52f, 5f, Accent); gap()
        bar(100f, 1.8f); gap(5f)
        rule(); gap(5f)
        lines(listOf(36f, 70f)); gap(8f)
        lines(listOf(44f, 34f, 40f)); gap(8f)
        bar(66f, 3f, Ink.copy(alpha = 0.7f)); gap(7f)
        lines(listOf(126f, 126f, 126f, 92f)); gap(6f)
        lines(listOf(126f, 126f, 70f)); gap(8f)
        bar(40f); gap(15f)
        bar(46f, 3f, Ink.copy(alpha = 0.7f)); gap()
        lines(listOf(34f, 44f)); gap(6f)
        val cx = if (rtl) 150f - left - 9f else left + 9f
        d.drawCircle(
            Accent.copy(alpha = 0.45f), 9f * u, Offset(cx * u, (y + 9f) * u),
            style = Stroke(width = 0.8f * u, pathEffect = PathEffect.dashPathEffect(floatArrayOf(2f * u, 1.5f * u))),
        )
    }

    fun invoice(title: String) {
        heading(title, 12f); gap(5f)
        val top = y
        bar(44f, 3f, Ink.copy(alpha = 0.7f)); gap()
        lines(listOf(56f, 50f))
        val leftEnd = y
        // the issuer block at the end side
        y = top
        listOf(34f, 30f, 30f).forEach { w -> bar(w, x = left + 126f - w); gap() }
        y = maxOf(leftEnd, y) + 4f
        bar(24f, 3f, Ink.copy(alpha = 0.7f)); gap()
        lines(listOf(46f, 54f)); gap(5f)
        val w = listOf(8f, 50f, 14f, 18f, 18f, 18f)
        row(RowKind.HEADER, w)
        repeat(6) { i -> row(if (i == 0) RowKind.INPUT else RowKind.PLAIN, w) }
        gap(3f)
        repeat(2) { row(RowKind.PLAIN, listOf(36f, 20f), labelFill = true, x0 = left + 126f - 56f) }
        row(RowKind.TOTAL, listOf(36f, 20f), x0 = left + 126f - 56f)
        gap(8f)
        bar(110f, 1.6f, Grey.copy(alpha = 0.8f))
    }

    fun cv() {
        bar(78f, 7f, Accent); gap()
        bar(54f, 3f); gap(4f)
        rule(); gap(4f)
        bar(110f, 1.8f)
        section(); gap()
        lines(listOf(126f, 126f, 84f))
        section(46f); gap()
        bar(80f, 2.8f, Ink.copy(alpha = 0.7f)); gap()
        bar(36f, 1.8f); gap()
        dotLine(100f); gap()
        dotLine(80f); gap(5f)
        bar(70f, 2.8f, Ink.copy(alpha = 0.7f)); gap()
        bar(36f, 1.8f)
        section(28f); gap()
        repeat(3) { row(RowKind.PLAIN, listOf(40f, 86f), labelFill = true) }
    }

    fun minutes(title: String) {
        heading(title, 12f); gap()
        bar(60f, 2.6f); gap(4f)
        rule(); gap(4f)
        repeat(4) { row(RowKind.PLAIN, listOf(38f, 88f), labelFill = true) }
        gap(6f)
        lines(listOf(90f, 60f))
        section(); gap()
        repeat(3) { gap(1f); dotLine(70f); gap(2f) }
        section(40f); gap()
        lines(listOf(126f, 96f))
        section(30f); gap()
        row(RowKind.HEADER, listOf(10f, 62f, 28f, 26f))
        repeat(3) { row(RowKind.PLAIN, listOf(10f, 62f, 28f, 26f)) }
    }

    fun budget(title: String) {
        heading(title, 12f); gap()
        bar(84f, 2.4f); gap(8f)
        val w = listOf(54f, 24f, 24f, 24f)
        row(RowKind.HEADER, w)
        row(RowKind.SECTION, w)
        row(RowKind.INPUT, w); row(RowKind.INPUT, w)
        row(RowKind.TOTAL, w)
        row(RowKind.SECTION, w)
        repeat(9) { row(RowKind.INPUT, w) }
        row(RowKind.TOTAL, w)
        gap(4f)
        row(RowKind.TOTAL, w); row(RowKind.INPUT, w)
    }
}
