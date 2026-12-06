package com.xrero.office.editor.chrome.ui

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import com.xrero.office.editor.chrome.DocKind

/**
 * The chrome's own colours beyond the Material scheme (plan §9.2). Kind colours are ACCENTS only: the toggled state
 * of a control, the current slide outline, the active tool - never a slab. Inside the editor screens the accents are
 * the web editors' own values, so the native toggles match the page they sit on.
 */
object ChromeColors {
    private val accentLight = mapOf(
        DocKind.WORD to Color(0xFF2F6BD8), DocKind.CELL to Color(0xFF1E9E5A),
        DocKind.SLIDE to Color(0xFFE0612F), DocKind.PDF to Color(0xFFC62828),
    )
    private val accentDark = mapOf(
        DocKind.WORD to Color(0xFF7AA7F0), DocKind.CELL to Color(0xFF4CC38A),
        DocKind.SLIDE to Color(0xFFFF8A65), DocKind.PDF to Color(0xFFFF6B6B),
    )

    /** True when the current scheme is dark (read from the theme, so tests and the app agree). */
    val isDark: Boolean
        @Composable @ReadOnlyComposable get() = MaterialTheme.colorScheme.surface.luminance() < 0.5f

    @Composable
    @ReadOnlyComposable
    fun accent(kind: DocKind): Color = (if (isDark) accentDark else accentLight).getValue(kind)

    /** Small teal text on container surfaces (plan §9.2: primary is only 4.29:1 on surfaceContainer in light). */
    val tealOnContainerLight = Color(0xFF046879)
}

/** The plan §9.2 Material 3 tokens. Dynamic colour is OFF (the brand looks the same on every phone). */
object XreroChromeSchemes {
    val light: ColorScheme = lightColorScheme(
        primary = Color(0xFF1F7A8C), onPrimary = Color(0xFFFFFFFF),
        primaryContainer = Color(0xFFA9EDFF), onPrimaryContainer = Color(0xFF001F26),
        secondary = Color(0xFF4C6268), onSecondary = Color(0xFFFFFFFF),
        secondaryContainer = Color(0xFFCEE7EE), onSecondaryContainer = Color(0xFF071F24),
        background = Color(0xFFF6FAFB), onBackground = Color(0xFF191C1D),
        surface = Color(0xFFF6FAFB), onSurface = Color(0xFF191C1D),
        surfaceVariant = Color(0xFFDBE4E6), onSurfaceVariant = Color(0xFF41484A),
        surfaceContainerLowest = Color(0xFFFFFFFF), surfaceContainerLow = Color(0xFFF0F4F5),
        surfaceContainer = Color(0xFFEAEFF0), surfaceContainerHigh = Color(0xFFE5E9EA),
        surfaceContainerHighest = Color(0xFFDFE3E4),
        outline = Color(0xFF71787A), outlineVariant = Color(0xFFC0C8CA),
        error = Color(0xFFBA1A1A), onError = Color(0xFFFFFFFF),
    )
    val dark: ColorScheme = darkColorScheme(
        primary = Color(0xFF5CB8C9), onPrimary = Color(0xFF000000),
        primaryContainer = Color(0xFF004E5C), onPrimaryContainer = Color(0xFFA9EDFF),
        secondary = Color(0xFFB2CBD1), onSecondary = Color(0xFF1D3439),
        secondaryContainer = Color(0xFF344A50), onSecondaryContainer = Color(0xFFCEE7EE),
        background = Color(0xFF101415), onBackground = Color(0xFFDFE3E4),
        surface = Color(0xFF101415), onSurface = Color(0xFFDFE3E4),
        surfaceVariant = Color(0xFF41484A), onSurfaceVariant = Color(0xFFC0C8CA),
        surfaceContainerLowest = Color(0xFF0A0F10), surfaceContainerLow = Color(0xFF191C1D),
        surfaceContainer = Color(0xFF1D2021), surfaceContainerHigh = Color(0xFF272A2B),
        surfaceContainerHighest = Color(0xFF323536),
        outline = Color(0xFF8A9294), outlineVariant = Color(0xFF41484A),
        error = Color(0xFFFFB4AB), onError = Color(0xFF690005),
    )
}

/**
 * The chrome in the plan's tokens, for screenshot tests and previews. In the app the editor screen is wrapped in the
 * app theme (feat/ui), which uses the same tokens.
 */
@Composable
fun XreroChromeTheme(dark: Boolean, content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = if (dark) XreroChromeSchemes.dark else XreroChromeSchemes.light, content = content)
}
