package com.xrero.office.settings

import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import com.xrero.office.design.XreroTheme
import com.xrero.office.testing.FakeLanguage
import com.xrero.office.testing.Fixed
import com.xrero.office.testing.RecordingOutside
import com.xrero.office.testing.showIn
import com.xrero.office.testing.signedInAccount
import com.xrero.office.testing.testServices
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Settings and About & Licences (plan 9.5 G / H). */
@RunWith(RobolectricTestRunner::class)
class SettingsUiTest {

    @get:Rule
    val compose = createEmptyComposeRule()

    private val phone = "en-rUS-ldltr-w411dp-h891dp-port-notnight-xhdpi"

    @Test
    fun languageReadingViewAndLinks() {
        val outside = RecordingOutside()
        val services = testServices(signedInAccount(), outside = outside)
        val language = FakeLanguage(LanguageChoice.SYSTEM)
        var account = 0
        var about = 0
        compose.showIn(phone) {
            XreroTheme {
                SettingsScreen(services, Fixed.account, language, onBack = {}, onAccount = { account++ }, onAbout = { about++ })
            }
        }
        compose.onNodeWithTag(SettingsTags.LANG_SYSTEM).assertIsSelected()
        compose.onNodeWithTag(SettingsTags.LANG_AR).performClick()
        compose.onNodeWithTag(SettingsTags.LANG_AR).assertIsSelected()
        assertEquals(listOf(LanguageChoice.ARABIC), language.set)

        compose.onNodeWithTag(SettingsTags.READING).assertIsOn()
        compose.onNodeWithTag(SettingsTags.READING).performClick()
        compose.onNodeWithTag(SettingsTags.READING).assertIsOff()
        assertEquals(false, services.settings.readingView.value)

        compose.onNodeWithTag(SettingsTags.ACCOUNT).performClick()
        compose.onNodeWithTag(SettingsTags.ABOUT).performClick()
        compose.onNodeWithTag(SettingsTags.PRIVACY).performClick()
        compose.onNodeWithTag(SettingsTags.FEEDBACK).performClick()
        assertEquals(1, account)
        assertEquals(1, about)
        assertEquals(listOf(Links.PRIVACY), outside.web)
        assertEquals(1, outside.mail.size)
    }

    @Test
    fun withADocumentOpenTheLanguageChangeAsksFirst() {
        val services = testServices(signedInAccount())
        val language = FakeLanguage(LanguageChoice.ENGLISH)
        compose.showIn(phone) {
            XreroTheme {
                SettingsScreen(services, Fixed.account, language, {}, {}, {}, documentOpen = true)
            }
        }
        compose.onNodeWithTag(SettingsTags.LANG_AR).performClick()
        compose.onNodeWithTag(SettingsTags.CANCEL).performClick()
        assertTrue(language.set.isEmpty())
        compose.onNodeWithTag(SettingsTags.LANG_EN).assertIsSelected()
        compose.onNodeWithTag(SettingsTags.LANG_AR).performClick()
        compose.onNodeWithTag(SettingsTags.CONFIRM).performClick()
        assertEquals(listOf(LanguageChoice.ARABIC), language.set)
    }

    @Test
    fun aboutShowsTheVersionTheSourceOfThisBuildAndTheLicences() {
        val outside = RecordingOutside()
        val info = AppInfo("21.0", 2_100_001)
        var notices = 0
        compose.showIn(phone) {
            XreroTheme { AboutScreen(info, outside, onDone = {}, onNotices = { notices++ }) }
        }
        compose.onNodeWithTag(AboutTags.VERSION).assertExists()
        compose.onNode(androidx.compose.ui.test.hasText("Version 21.0 (2100001)")).assertExists()
        compose.onNodeWithTag(AboutTags.SOURCE).performClick()
        assertEquals("https://github.com/xrero01/xrero-office-android/tree/android-21.0-b2100001", outside.web.last())
        compose.onNodeWithTag(AboutTags.NOTICES).performClick()
        assertEquals(1, notices)
    }

    @Test
    fun everyNoticeHasItsLicenceTextInTheApp() {
        val assets = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>().assets
        for (n in Notices.all) {
            val f = Fixed.repoFile("licenses/" + n.file)
            assertTrue("licence text ${n.file} of ${n.id}", f.isFile && f.length() > 500)
            // what LicenceTextScreen reads: the module's assets carry the repo's file (ui/build.gradle.kts)
            val inApp = assets.open(n.file).use { it.readBytes() }
            assertEquals("asset ${n.file} is licenses/${n.file}", f.length(), inApp.size.toLong())
        }
        compose.showIn(phone) {
            XreroTheme { LicenceTextScreen(Notices.all.first(), onBack = {}) }
        }
        val shown = { compose.onAllNodes(androidx.compose.ui.test.hasText("GNU AFFERO GENERAL PUBLIC LICENSE", substring = true))
            .fetchSemanticsNodes().isNotEmpty() }
        try {
            // 20 s, not 5: checks job 151331564237 (run 49192757860) timed out at 5 s with the text still empty ('0 chars')
            // while the ui job of the same commit showed it in 0.08 s - the IO read + the 34 KB text's first layout on a
            // loaded runner (F-036 history: 47650345406 twice); a wrong / missing asset still fails above and here
            compose.waitUntil(20_000) { shown() }
        } catch (e: androidx.compose.ui.test.ComposeTimeoutException) {
            // say what the screen shows instead (CI run 47650345406 timed out here twice with no other clue)
            val texts = compose.onAllNodes(androidx.compose.ui.test.hasText("", substring = true), useUnmergedTree = true)
                .fetchSemanticsNodes().flatMap { node ->
                    node.config.getOrElse(androidx.compose.ui.semantics.SemanticsProperties.Text) { emptyList() }
                        .map { "${it.text.length} chars: " + it.text.take(80).replace('\n', ' ') }
                }
            throw AssertionError("the AGPL text is not on the licence screen; texts on screen: $texts", e)
        }
    }
}
