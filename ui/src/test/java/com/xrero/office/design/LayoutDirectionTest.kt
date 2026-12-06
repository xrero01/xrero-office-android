package com.xrero.office.design

import android.content.Context
import android.content.res.Configuration
import android.os.LocaleList
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.LayoutDirection
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Locale

/**
 * Review finding (API < 33): after a rotation or a dark-mode switch the editor handles itself, Compose gets the
 * SYSTEM's configuration (the per-app language lives only in the activity's base context there), and an Arabic app on
 * an English phone was laid out left-to-right. The direction now follows the chosen app language.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30])
class LayoutDirectionTest {

    @get:Rule
    val compose = createComposeRule()

    private val app: Context get() = ApplicationProvider.getApplicationContext()

    /** what AppLanguage.set stores on Android 10-12 */
    private fun choose(tag: String) {
        app.getSharedPreferences("xr_language", Context.MODE_PRIVATE).edit().putString("choice", tag).commit()
    }

    /** the configuration Compose sees after a configuration change on Android 10-12: the phone's own language */
    private fun systemConfig(locale: Locale) = Configuration(app.resources.configuration).apply {
        setLocales(LocaleList(locale))
        setLayoutDirection(locale)
    }

    private fun directionWith(config: Configuration): LayoutDirection? {
        var dir: LayoutDirection? = null
        compose.setContent {
            CompositionLocalProvider(LocalConfiguration provides config) {
                XreroTheme { dir = LocalLayoutDirection.current }
            }
        }
        compose.waitForIdle()
        return dir
    }

    @Test
    fun arabicAppOnAnEnglishPhoneStaysRightToLeftAfterAConfigurationChange() {
        choose("ar")
        assertEquals(LayoutDirection.Rtl, directionWith(systemConfig(Locale.ENGLISH)))
    }

    @Test
    fun englishAppOnAnArabicPhoneStaysLeftToRight() {
        choose("en")
        assertEquals(LayoutDirection.Ltr, directionWith(systemConfig(Locale.forLanguageTag("ar"))))
    }

    @Test
    fun followingThePhoneUsesItsLanguage() {
        choose("")
        assertEquals(LayoutDirection.Rtl, directionWith(systemConfig(Locale.forLanguageTag("ar-AE"))))
    }
}
