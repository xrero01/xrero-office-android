package com.xrero.office.design

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xrero.office.settings.AppLanguage
import com.xrero.office.settings.LanguageChoice

/**
 * The interface language is Arabic: the per-app language (Settings › Language, the wall's switch) or the phone's own
 * language when the app follows the system. One source drives native layout, type and the editor launcher (plan 9.1,
 * principle 5).
 *
 * Android 10-12: the per-app language lives only in each activity's base context (AppLanguage.wrap). After a
 * configuration change the activity handles itself (rotation, dark mode, a new window size - the editor declares
 * them), Compose's LocalConfiguration is the SYSTEM's configuration again: read from there, an Arabic app on an
 * English phone turned left-to-right after a rotation (review finding). So the stored choice decides there; the
 * configuration only when the app follows the phone. (Android 13+: the system applies the per-app language to every
 * configuration itself.) LocalConfiguration is read either way, so a change still recomposes.
 */
@Composable
@ReadOnlyComposable
fun isArabicUi(): Boolean {
    val config = LocalConfiguration.current
    if (Build.VERSION.SDK_INT < 33) {
        when (AppLanguage.current(LocalContext.current)) {
            LanguageChoice.ARABIC -> return true
            LanguageChoice.ENGLISH -> return false
            LanguageChoice.SYSTEM -> Unit
        }
    }
    return config.locales.let { !it.isEmpty && it[0].language == "ar" }
}

/**
 * The type scale of plan section 9.3. System fonts (Roboto / the system Arabic UI font) so the user's font scale and
 * the OEM's rendering stay native. Arabic gets taller lines: API 36 ignores elegantTextHeight, so Arabic is always
 * drawn with its tall metrics and needs the room (the screenshot gate checks for clipped ascenders and descenders).
 */
object XrType {
    /**
     * The fallback switch of plan 9.3: one token swaps the Arabic UI family. [FontFamily.Default] = the system Arabic
     * font. Set only if the M3 screenshot review on a Samsung device shows poor Arabic UI rendering (then point it at
     * the bundled Noto Naskh Arabic UI of the editors' font set).
     */
    val ArabicFamily: FontFamily = FontFamily.Default
    val LatinFamily: FontFamily = FontFamily.Default

    private fun style(size: Int, line: Int, weight: FontWeight, family: FontFamily, tracking: Double = 0.0) = TextStyle(
        fontFamily = family,
        fontWeight = weight,
        fontSize = size.sp,
        lineHeight = line.sp,
        letterSpacing = if (tracking == 0.0) TextUnit.Unspecified else tracking.sp,
    )

    /** EN line heights / AR line heights per role, plan 9.3 (AR = EN + 4 sp, labels + 2 sp). */
    fun typography(arabic: Boolean): Typography {
        val f = if (arabic) ArabicFamily else LatinFamily
        fun lh(en: Int, ar: Int) = if (arabic) ar else en
        // Arabic letters carry no letter-spacing (it breaks the joins); Latin keeps M3's tracking
        fun tr(en: Double) = if (arabic) 0.0 else en
        return Typography(
            displayLarge = style(57, lh(64, 72), FontWeight.Normal, f),
            displayMedium = style(45, lh(52, 60), FontWeight.Normal, f),
            displaySmall = style(36, lh(44, 52), FontWeight.Normal, f),
            headlineLarge = style(32, lh(40, 46), FontWeight.Normal, f),
            headlineMedium = style(28, lh(36, 40), FontWeight.Normal, f),   // Home title, expanded
            headlineSmall = style(24, lh(32, 36), FontWeight.SemiBold, f),  // the wall's welcome
            titleLarge = style(22, lh(28, 32), FontWeight.Normal, f),       // Home title collapsed, screen titles
            titleMedium = style(16, lh(24, 26), FontWeight.Medium, f, tr(0.15)),  // editor title, sheet titles
            titleSmall = style(14, lh(20, 24), FontWeight.Medium, f, tr(0.1)),    // section headers, tile names
            bodyLarge = style(16, lh(24, 28), FontWeight.Normal, f, tr(0.5)),     // row titles
            bodyMedium = style(14, lh(20, 24), FontWeight.Normal, f, tr(0.25)),   // row details
            bodySmall = style(12, lh(16, 18), FontWeight.Normal, f, tr(0.4)),
            labelLarge = style(14, lh(20, 24), FontWeight.Medium, f, tr(0.1)),    // buttons
            labelMedium = style(12, lh(16, 18), FontWeight.Medium, f, tr(0.5)),
            labelSmall = style(11, lh(16, 18), FontWeight.Medium, f, tr(0.5)),   // extensions, status line
        )
    }
}

/** Shapes of plan 9.3: 6 dp thumbnails, 8 dp chips, 12 dp buttons and fields, 16 dp tiles and sections, 28 dp sheets. */
object XrShape {
    val Thumbnail = RoundedCornerShape(6.dp)
    val Chip = RoundedCornerShape(8.dp)
    val Control = RoundedCornerShape(12.dp)
    val Tile = RoundedCornerShape(16.dp)
    val SheetTop = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)
    /** The logo squircle: 14 dp at 64 dp (7 dp at the 28 dp top-bar size). */
    fun logo(size: Dp): RoundedCornerShape = RoundedCornerShape(size * (14f / 64f))

    val shapes = Shapes(
        extraSmall = Thumbnail,
        small = Chip,
        medium = Control,
        large = Tile,
        extraLarge = RoundedCornerShape(28.dp),
    )
}

/** The 4 dp grid of plan 9.3. */
object XrSpace {
    val xxs = 2.dp
    val xs = 4.dp
    val s = 8.dp
    val m = 12.dp
    val l = 16.dp
    val xl = 24.dp
    val xxl = 32.dp

    /** Screen margins: 16 dp on phones, 24 dp from 600 dp up. */
    fun margin(width: WidthClass): Dp = if (width == WidthClass.COMPACT) l else xl

    /** Row heights (56 dp actions, 72 dp Recent), tile minimum height and the 48 dp touch target. */
    val actionRow = 56.dp
    val recentRow = 72.dp
    val tileMin = 96.dp
    val touch = 48.dp
}

/** Window width classes (plan 9.8): compact < 600 dp <= medium < 840 dp <= expanded. Layout follows the window. */
enum class WidthClass {
    COMPACT, MEDIUM, EXPANDED;

    companion object {
        fun of(width: Dp): WidthClass = when {
            width < 600.dp -> COMPACT
            width < 840.dp -> MEDIUM
            else -> EXPANDED
        }
    }
}

/** Extra colour roles the M3 scheme has no slot for. */
data class XrExtraColors(val tealOnContainer: androidx.compose.ui.graphics.Color)

val LocalXrExtraColors = staticCompositionLocalOf { XrExtraColors(XreroTealOnContainer) }

/**
 * Xrero's Material 3 theme: brand colours (no dynamic colour), the EN / AR type scale, shapes, and the layout
 * direction of the interface language (right-to-left for Arabic, as one piece).
 */
@Composable
fun XreroTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    arabic: Boolean = isArabicUi(),
    content: @Composable () -> Unit,
) {
    MaterialTheme(
        colorScheme = if (darkTheme) XreroDarkColors else XreroLightColors,
        typography = XrType.typography(arabic),
        shapes = XrShape.shapes,
    ) {
        CompositionLocalProvider(
            LocalLayoutDirection provides if (arabic) LayoutDirection.Rtl else LayoutDirection.Ltr,
            LocalXrExtraColors provides XrExtraColors(if (darkTheme) XreroTealDark else XreroTealOnContainer),
            content = content,
        )
    }
}
