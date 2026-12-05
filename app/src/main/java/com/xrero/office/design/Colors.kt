package com.xrero.office.design

import androidx.compose.ui.graphics.Color

// Brand colours (plan section 9.2), fixed values taken from the iOS app's assets.

/** iOS AccentColor: #1F7A8C light, #5CB8C9 dark. */
val XreroTealLight = Color(0xFF1F7A8C)
val XreroTealDark = Color(0xFF5CB8C9)

/** Kind colours for native tiles and file icons (both modes). Never small text on the sheet/slides colours. */
object KindColors {
    val Document = Color(0xFF3B6BD9)
    val Spreadsheet = Color(0xFF1F9665)
    val Presentation = Color(0xFFDC5E30)
    val Pdf = Color(0xFFD13C3C)
}
