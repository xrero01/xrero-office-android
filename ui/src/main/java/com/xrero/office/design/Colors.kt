package com.xrero.office.design

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color

// Material 3 colour tokens, plan section 9.2: fixed brand values from the iOS assets (AccentColor, Kind*), the rest
// computed in CIELAB from the teal hue (neutrals 6 % chroma, neutral-variants 12 %). Dynamic colour (wallpaper
// colours) is OFF: the brand looks the same on every phone. The contrast table of 9.2 is re-computed from these
// values by ContrastTest.

/** iOS AccentColor: #1F7A8C light, #5CB8C9 dark. */
val XreroTealLight = Color(0xFF1F7A8C)
val XreroTealDark = Color(0xFF5CB8C9)

/**
 * Small teal text on a tinted container in light mode (surfaceContainer and up): plain primary is only 4.29:1 on
 * #EAEFF0, this darker teal is 5.55:1 (plan 9.2).
 */
val XreroTealOnContainer = Color(0xFF046879)

/** One colour per kind of file (both modes): native tiles and file icons. Never small text on sheet/slides colours. */
object KindColors {
    val Document = Color(0xFF3B6BD9)
    val Spreadsheet = Color(0xFF1F9665)
    val Presentation = Color(0xFFDC5E30)
    val Pdf = Color(0xFFD13C3C)
}

/** The kind accents inside the editors (unchanged web values), light / dark: the active-tab underline only. */
object KindAccents {
    val DocumentLight = Color(0xFF2F6BD8)
    val SpreadsheetLight = Color(0xFF1E9E5A)
    val PresentationLight = Color(0xFFE0612F)
    val PdfLight = Color(0xFFC62828)
    val DocumentDark = Color(0xFF7AA7F0)
    val SpreadsheetDark = Color(0xFF4CC38A)
    val PresentationDark = Color(0xFFFF8A65)
    val PdfDark = Color(0xFFFF6B6B)
}

val XreroLightColors: ColorScheme = lightColorScheme(
    primary = XreroTealLight,
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFA9EDFF),
    onPrimaryContainer = Color(0xFF001F26),
    secondary = Color(0xFF4C6268),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFCEE7EE),
    onSecondaryContainer = Color(0xFF071F24),
    tertiary = Color(0xFF4C6268),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFCEE7EE),
    onTertiaryContainer = Color(0xFF071F24),
    background = Color(0xFFF6FAFB),
    onBackground = Color(0xFF191C1D),
    surface = Color(0xFFF6FAFB),
    onSurface = Color(0xFF191C1D),
    surfaceVariant = Color(0xFFDBE4E6),
    onSurfaceVariant = Color(0xFF41484A),
    surfaceTint = XreroTealLight,
    inverseSurface = Color(0xFF2D3132),
    inverseOnSurface = Color(0xFFEDF1F2),
    inversePrimary = XreroTealDark,
    error = Color(0xFFBA1A1A),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFFFDAD6),
    onErrorContainer = Color(0xFF410002),
    outline = Color(0xFF71787A),
    outlineVariant = Color(0xFFC0C8CA),
    scrim = Color(0xFF000000),
    surfaceBright = Color(0xFFF6FAFB),
    surfaceDim = Color(0xFFD6DBDC),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFF0F4F5),
    surfaceContainer = Color(0xFFEAEFF0),
    surfaceContainerHigh = Color(0xFFE5E9EA),
    surfaceContainerHighest = Color(0xFFDFE3E4),
)

val XreroDarkColors: ColorScheme = darkColorScheme(
    primary = XreroTealDark,
    onPrimary = Color(0xFF000000), // iOS rule: white on the dark teal is only 2.3:1, black is 9:1
    primaryContainer = Color(0xFF004E5C),
    onPrimaryContainer = Color(0xFFA9EDFF),
    secondary = Color(0xFFB2CBD1),
    onSecondary = Color(0xFF1D3439),
    secondaryContainer = Color(0xFF344A50),
    onSecondaryContainer = Color(0xFFCEE7EE),
    tertiary = Color(0xFFB2CBD1),
    onTertiary = Color(0xFF1D3439),
    tertiaryContainer = Color(0xFF344A50),
    onTertiaryContainer = Color(0xFFCEE7EE),
    background = Color(0xFF101415),
    onBackground = Color(0xFFDFE3E4),
    surface = Color(0xFF101415),
    onSurface = Color(0xFFDFE3E4),
    surfaceVariant = Color(0xFF3F484A),
    onSurfaceVariant = Color(0xFFC0C8CA),
    surfaceTint = XreroTealDark,
    inverseSurface = Color(0xFFDFE3E4),
    inverseOnSurface = Color(0xFF2D3132),
    inversePrimary = XreroTealLight,
    error = Color(0xFFFFB4AB),
    onError = Color(0xFF690005),
    errorContainer = Color(0xFF93000A),
    onErrorContainer = Color(0xFFFFDAD6),
    outline = Color(0xFF8A9294),
    outlineVariant = Color(0xFF41484A),
    scrim = Color(0xFF000000),
    surfaceBright = Color(0xFF363A3B),
    surfaceDim = Color(0xFF101415),
    surfaceContainerLowest = Color(0xFF0A0F10),
    surfaceContainerLow = Color(0xFF191C1D),
    surfaceContainer = Color(0xFF1D2021),
    surfaceContainerHigh = Color(0xFF272A2B),
    surfaceContainerHighest = Color(0xFF323536),
)
