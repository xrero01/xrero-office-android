package com.xrero.office.design

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.xrero.office.home.FileKind
import com.xrero.office.ui.R
import kotlin.math.pow

/** The Xrero mark in its squircle (14 dp radius at 64 dp). Decorative: TalkBack skips it (the screen title says it). */
@Composable
fun XrLogo(size: Dp, modifier: Modifier = Modifier) {
    Image(
        painter = painterResource(R.drawable.xr_logo),
        contentDescription = null,
        contentScale = ContentScale.Crop,
        modifier = modifier.size(size).clip(XrShape.logo(size)),
    )
}

/**
 * The clay kind icon of a file kind (iOS KindIcon-*: a white page on Xrero teal with the kind's name), clipped to its
 * rounded square. Decorative: the label next to it names the kind.
 */
@Composable
fun KindIcon(kind: FileKind, size: Dp, modifier: Modifier = Modifier, corner: Dp = size * 0.23f) {
    Image(
        painter = painterResource(kind.iconRes),
        contentDescription = null,
        contentScale = ContentScale.Crop,
        modifier = modifier.size(size).clip(androidx.compose.foundation.shape.RoundedCornerShape(corner)),
    )
}

/** The default 48 dp touch target (plan 9.1, principle 7). */
val MinTouch: Dp = 48.dp

/**
 * WCAG 2.x contrast ratio of two opaque sRGB colours (1..21). Used by ContrastTest to re-compute plan 9.2's table
 * from the tokens in code.
 */
fun contrastRatio(a: androidx.compose.ui.graphics.Color, b: androidx.compose.ui.graphics.Color): Double {
    fun channel(c: Float): Double {
        val v = c.toDouble()
        return if (v <= 0.04045) v / 12.92 else ((v + 0.055) / 1.055).pow(2.4)
    }
    fun luminance(c: androidx.compose.ui.graphics.Color) =
        0.2126 * channel(c.red) + 0.7152 * channel(c.green) + 0.0722 * channel(c.blue)
    val la = luminance(a)
    val lb = luminance(b)
    val hi = maxOf(la, lb)
    val lo = minOf(la, lb)
    return (hi + 0.05) / (lo + 0.05)
}
