package com.xrero.office.design

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

// Material 3 colour schemes, plan section 9.2 (derived from the iOS assets; contrast ratios computed there).
// Stub for M0: the design milestone (M3) owns type, shape, spacing and the screenshot gates.
// Dynamic colour (wallpaper colours) stays OFF so the brand looks the same on every phone.

internal val XreroLightColors = lightColorScheme(
    primary = XreroTealLight,
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFA9EDFF),
    onPrimaryContainer = Color(0xFF001F26),
    secondary = Color(0xFF4C6268),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFCEE7EE),
    background = Color(0xFFF6FAFB),
    onBackground = Color(0xFF191C1D),
    surface = Color(0xFFF6FAFB),
    onSurface = Color(0xFF191C1D),
    onSurfaceVariant = Color(0xFF41484A),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFF0F4F5),
    surfaceContainer = Color(0xFFEAEFF0),
    surfaceContainerHigh = Color(0xFFE5E9EA),
    surfaceContainerHighest = Color(0xFFDFE3E4),
    outline = Color(0xFF71787A),
    outlineVariant = Color(0xFFC0C8CA),
    error = Color(0xFFBA1A1A),
    onError = Color(0xFFFFFFFF),
)

internal val XreroDarkColors = darkColorScheme(
    primary = XreroTealDark,
    onPrimary = Color(0xFF000000), // iOS rule: white on dark teal is only 2.3:1
    primaryContainer = Color(0xFF004E5C),
    onPrimaryContainer = Color(0xFFA9EDFF),
    secondary = Color(0xFFB2CBD1),
    secondaryContainer = Color(0xFF344A50),
    background = Color(0xFF101415),
    onBackground = Color(0xFFDFE3E4),
    surface = Color(0xFF101415),
    onSurface = Color(0xFFDFE3E4),
    onSurfaceVariant = Color(0xFFC0C8CA),
    surfaceContainerLowest = Color(0xFF0A0F10),
    surfaceContainerLow = Color(0xFF191C1D),
    surfaceContainer = Color(0xFF1D2021),
    surfaceContainerHigh = Color(0xFF272A2B),
    surfaceContainerHighest = Color(0xFF323536),
    outline = Color(0xFF8A9294),
    outlineVariant = Color(0xFF41484A),
    error = Color(0xFFFFB4AB),
    onError = Color(0xFF690005),
)

@Composable
fun XreroTheme(darkTheme: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = if (darkTheme) XreroDarkColors else XreroLightColors,
        content = content,
    )
}
