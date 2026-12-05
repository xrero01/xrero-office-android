package com.xrero.office.scan

import java.awt.Color
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO

/** Real JPEGs made with the JDK's encoder, the same kind of bytes Bitmap.compress(JPEG) hands the writer. */
internal object TestJpegs {

    /** A page: [paper] background with a dark band across the top quarter (so a rendered page can be checked). */
    fun page(width: Int, height: Int, paper: Color = Color(250, 250, 245), ink: Color = Color(20, 20, 20)): ByteArray {
        val image = BufferedImage(width, height, BufferedImage.TYPE_INT_RGB)
        val g = image.createGraphics()
        g.color = paper
        g.fillRect(0, 0, width, height)
        g.color = ink
        g.fillRect(width / 10, height / 10, width * 8 / 10, height / 8)
        g.dispose()
        return encode(image)
    }

    fun grey(width: Int, height: Int): ByteArray {
        val image = BufferedImage(width, height, BufferedImage.TYPE_BYTE_GRAY)
        val g = image.createGraphics()
        g.color = Color.WHITE
        g.fillRect(0, 0, width, height)
        g.color = Color.BLACK
        g.fillRect(0, 0, width / 2, height / 2)
        g.dispose()
        return encode(image)
    }

    private fun encode(image: BufferedImage): ByteArray {
        val out = ByteArrayOutputStream()
        check(ImageIO.write(image, "jpg", out)) { "no JPEG writer in this JDK" }
        return out.toByteArray()
    }
}
