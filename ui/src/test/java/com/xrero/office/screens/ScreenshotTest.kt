package com.xrero.office.screens

import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureRoboImage
import com.github.takahirom.roborazzi.captureScreenRoboImage
import com.xrero.office.account.AccountNotice
import com.xrero.office.account.SheetTags
import com.xrero.office.design.XreroTheme
import com.xrero.office.home.HomeTags
import com.xrero.office.settings.AboutScreen
import com.xrero.office.settings.AppInfo
import com.xrero.office.settings.SettingsScreen
import com.xrero.office.shell.XreroOfficeApp
import com.xrero.office.templates.TemplateGallery
import com.xrero.office.testing.FakeFiles
import com.xrero.office.testing.FakeLanguage
import com.xrero.office.testing.Fixed
import com.xrero.office.testing.Look
import com.xrero.office.testing.RecordingOutside
import com.xrero.office.testing.shot
import com.xrero.office.testing.showIn
import com.xrero.office.testing.signedInAccount
import com.xrero.office.testing.signedOutAccount
import com.xrero.office.testing.testServices
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner

/**
 * The screens in every look (plan 9.6-9.8): EN / AR (mirrored) x light / dark x phone / tablet, recorded to
 * build/outputs/roborazzi/<look>/<screen>.png for review (CI uploads them).
 */
@OptIn(ExperimentalRoborazziApi::class)
@RunWith(ParameterizedRobolectricTestRunner::class)
class ScreenshotTest(private val look: Look) {

    @get:Rule
    val compose = createEmptyComposeRule()

    private fun capture(screen: String) = compose.onRoot().captureRoboImage(shot(look.name, screen))

    @Test
    fun wall() {
        compose.showIn(look.qualifiers) { XreroOfficeApp(testServices(signedOutAccount()), FakeLanguage()) }
        capture("01-wall")
    }

    @Test
    fun wallWithNotice() {
        val account = signedInAccount().also { it.signOut(AccountNotice.EXPIRED) }
        compose.showIn(look.qualifiers) { XreroOfficeApp(testServices(account), FakeLanguage()) }
        capture("02-wall-notice")
    }

    @Test
    fun home() {
        val account = signedOutAccount().also { it.startLocalSession("Mariam Al Mansoori", "mariam@example.com") }
        compose.showIn(look.qualifiers) { XreroOfficeApp(testServices(account), FakeLanguage()) }
        capture("03-home")
    }

    @Test
    fun homeEmpty() {
        val account = signedOutAccount().also { it.startLocalSession("Mariam Al Mansoori", "mariam@example.com") }
        compose.showIn(look.qualifiers) { XreroOfficeApp(testServices(account, files = FakeFiles(emptyList())), FakeLanguage()) }
        capture("04-home-empty")
    }

    @Test
    fun accountSheet() {
        val account = signedOutAccount().also { it.startLocalSession("Mariam Al Mansoori", "mariam@example.com") }
        compose.showIn(look.qualifiers) { XreroOfficeApp(testServices(account), FakeLanguage()) }
        compose.onNodeWithTag(HomeTags.ACCOUNT).performClick()
        compose.waitForIdle()
        compose.onNodeWithTag(SheetTags.SHEET).assertExists()
        captureScreenRoboImage(shot(look.name, "05-account-sheet"))
    }

    @Test
    fun templates() {
        compose.showIn(look.qualifiers) {
            XreroTheme { TemplateGallery(Fixed.catalog(), if (look.arabic) "ar" else "en", null, false, { _, _ -> }, {}) }
        }
        capture("06-templates")
    }

    @Test
    fun settings() {
        compose.showIn(look.qualifiers) {
            XreroTheme { SettingsScreen(testServices(signedInAccount()), Fixed.account, FakeLanguage(), {}, {}, {}) }
        }
        capture("07-settings")
    }

    @Test
    fun about() {
        compose.showIn(look.qualifiers) {
            XreroTheme { AboutScreen(AppInfo("21.0", 2_100_001), RecordingOutside(), {}, {}) }
        }
        capture("08-about")
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun looks(): List<Array<Any>> = Look.all.map { arrayOf<Any>(it) }
    }
}

/** Arabic at larger font scales (plan 9.6 screenshot gate: 1.3 and 2.0 - no clipped ascenders or descenders). */
@RunWith(ParameterizedRobolectricTestRunner::class)
class ArabicFontScaleScreenshotTest(private val scale: Float) {

    @get:Rule
    val compose = createEmptyComposeRule()

    private val qualifiers = "ar-ldrtl-w411dp-h891dp-port-notnight-xhdpi"

    private fun show(content: @androidx.compose.runtime.Composable () -> Unit) {
        compose.showIn(qualifiers, scale, content)
    }

    @Test
    fun wall() {
        show { XreroOfficeApp(testServices(signedOutAccount()), FakeLanguage()) }
        compose.onRoot().captureRoboImage(shot("ar-font-$scale", "01-wall"))
    }

    @Test
    fun home() {
        val account = signedOutAccount().also { it.startLocalSession("مريم المنصوري", "mariam@example.com") }
        show { XreroOfficeApp(testServices(account), FakeLanguage()) }
        compose.onRoot().captureRoboImage(shot("ar-font-$scale", "03-home"))
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "scale={0}")
        fun scales(): List<Array<Any>> = listOf(arrayOf<Any>(1.3f), arrayOf<Any>(2.0f))
    }
}
