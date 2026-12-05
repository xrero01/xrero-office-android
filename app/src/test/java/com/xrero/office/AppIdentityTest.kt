package com.xrero.office

import androidx.compose.ui.graphics.Color
import com.xrero.office.design.KindColors
import com.xrero.office.design.XreroTealDark
import com.xrero.office.design.XreroTealLight
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Identity values that must never drift (plan sections 1, 4 and 9.2). */
class AppIdentityTest {

    @Test
    fun packageNameIsTheOneReservedOnPlay() {
        // fixed forever after the first upload; same as the iOS bundle id
        assertEquals("com.xrero.office", BuildConfig.APPLICATION_ID)
    }

    @Test
    fun versionFollowsThePlanScheme() {
        assertEquals("21.0", BuildConfig.VERSION_NAME)
        // 2100001, 2100002, ...: "21.0" followed by a five-digit build number
        assertTrue(
            "versionCode ${BuildConfig.VERSION_CODE} is outside the 21.0 scheme",
            BuildConfig.VERSION_CODE in 2_100_001..2_199_999,
        )
    }

    @Test
    fun brandColoursMatchTheIosAssets() {
        assertEquals(Color(0xFF1F7A8C), XreroTealLight)
        assertEquals(Color(0xFF5CB8C9), XreroTealDark)
        assertEquals(
            listOf(Color(0xFF3B6BD9), Color(0xFF1F9665), Color(0xFFDC5E30), Color(0xFFD13C3C)),
            listOf(KindColors.Document, KindColors.Spreadsheet, KindColors.Presentation, KindColors.Pdf),
        )
    }
}
