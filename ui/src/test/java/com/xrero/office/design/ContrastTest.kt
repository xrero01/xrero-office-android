package com.xrero.office.design

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Plan 9.2's contrast table, re-computed from the tokens in code (WCAG 2.x): text pairs >= 4.5:1, icons and large
 * glyphs >= 3:1, and each ratio the plan quotes matches what the tokens give.
 */
class ContrastTest {
    private val l = XreroLightColors
    private val d = XreroDarkColors

    private fun check(what: String, fg: Color, bg: Color, min: Double, plan: Double? = null) {
        val r = contrastRatio(fg, bg)
        assertTrue("$what: %.2f:1 is below %.1f:1".format(r, min), r >= min)
        // the plan quotes 2 significant decimals (1 for the kind colours): equal within its rounding
        if (plan != null) assertEquals("$what: plan 9.2 says %.2f:1".format(plan), plan, r, 0.06)
    }

    @Test
    fun brandValuesAreTheIosAssets() {
        assertEquals(Color(0xFF1F7A8C), l.primary)
        assertEquals(Color(0xFF5CB8C9), d.primary)
        assertEquals(Color(0xFF3B6BD9), KindColors.Document)
        assertEquals(Color(0xFF1F9665), KindColors.Spreadsheet)
        assertEquals(Color(0xFFDC5E30), KindColors.Presentation)
        assertEquals(Color(0xFFD13C3C), KindColors.Pdf)
    }

    @Test
    fun primaryAndItsContent() {
        check("light onPrimary on primary", l.onPrimary, l.primary, 4.5, 4.98)
        check("dark onPrimary on primary", d.onPrimary, d.primary, 4.5, 9.15)
        check("light onPrimaryContainer", l.onPrimaryContainer, l.primaryContainer, 4.5, 13.3)
        check("dark onPrimaryContainer", d.onPrimaryContainer, d.primaryContainer, 4.5, 7.2)
        check("white on light secondary", l.onSecondary, l.secondary, 4.5, 6.45)
        // iOS rule: white on the dark teal is not readable, which is why dark onPrimary is black
        assertTrue(contrastRatio(Color.White, d.primary) < 3.0)
    }

    @Test
    fun tealTextOnSurfaces() {
        check("light primary on surface", l.primary, l.surface, 4.5, 4.74)
        check("dark primary on surface", d.primary, d.surface, 4.5, 8.08)
        check("light primary on white rows", l.primary, l.surfaceContainerLowest, 4.5, 4.98)
        check("dark primary on Highest", d.primary, d.surfaceContainerHighest, 4.5, 5.39)
        // plan: teal text is not allowed on the light surfaceContainer (4.29:1); the darker teal is
        assertEquals(4.29, contrastRatio(l.primary, l.surfaceContainer), 0.03)
        check("dark-teal small text on surfaceContainer", XreroTealOnContainer, l.surfaceContainer, 4.5, 5.55)
    }

    @Test
    fun textOnSurfaces() {
        check("light onSurface", l.onSurface, l.surface, 4.5, 16.3)
        check("dark onSurface", d.onSurface, d.surface, 4.5, 14.3)
        // the plan's figures for detail text are on the sheets (light) and the scrolled top bar (dark)
        check("light onSurfaceVariant on sheets", l.onSurfaceVariant, l.surfaceContainerLow, 4.5, 8.43)
        check("dark onSurfaceVariant on the top bar", d.onSurfaceVariant, d.surfaceContainer, 4.5, 9.65)
        for ((name, s) in listOf("light" to l, "dark" to d)) {
            for ((c, bg) in listOf(
                "surfaceContainerLowest" to s.surfaceContainerLowest, "surfaceContainerLow" to s.surfaceContainerLow,
                "surfaceContainer" to s.surfaceContainer, "surfaceContainerHigh" to s.surfaceContainerHigh,
                "surfaceContainerHighest" to s.surfaceContainerHighest,
            )) {
                check("$name onSurface on $c", s.onSurface, bg, 4.5)
                check("$name onSurfaceVariant on $c", s.onSurfaceVariant, bg, 4.5)
            }
            check("$name onSecondaryContainer (notices)", s.onSecondaryContainer, s.secondaryContainer, 4.5)
            check("$name onErrorContainer (errors)", s.onErrorContainer, s.errorContainer, 4.5)
            check("$name error text on surface (Delete account)", s.error, s.surface, 4.5)
            check("$name inverse (snackbar)", s.inverseOnSurface, s.inverseSurface, 4.5)
        }
    }

    @Test
    fun errorColours() {
        // the plan's figures: error text on the surface
        check("light error on surface", l.error, l.surface, 4.5, 6.15)
        check("dark error on surface", d.error, d.surface, 4.5, 10.9)
        check("light onError on error", l.onError, l.error, 4.5)
        check("dark onError on error", d.onError, d.error, 4.5)
    }

    @Test
    fun whiteGlyphsOnKindColoursAreIconContrast() {
        check("white on document", Color.White, KindColors.Document, 3.0, 4.9)
        check("white on spreadsheet", Color.White, KindColors.Spreadsheet, 3.0, 3.7)
        check("white on presentation", Color.White, KindColors.Presentation, 3.0, 3.7)
        check("white on PDF", Color.White, KindColors.Pdf, 3.0, 4.8)
    }
}
