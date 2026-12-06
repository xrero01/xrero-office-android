package com.xrero.office.a11y

import androidx.compose.runtime.Composable
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import com.xrero.office.design.XreroTheme
import com.xrero.office.settings.AboutScreen
import com.xrero.office.settings.AppInfo
import com.xrero.office.settings.NoticesScreen
import com.xrero.office.settings.SettingsScreen
import com.xrero.office.shell.XreroOfficeApp
import com.xrero.office.templates.TemplateGallery
import com.xrero.office.testing.FakeLanguage
import com.xrero.office.testing.Fixed
import com.xrero.office.testing.RecordingOutside
import com.xrero.office.testing.showIn
import com.xrero.office.testing.signedInAccount
import com.xrero.office.testing.signedOutAccount
import com.xrero.office.testing.testServices
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner

/**
 * TalkBack labels on every native control, in English and in Arabic (plan 9.9): each clickable node says what it
 * is (text or content description) in the interface language, and is at least 48 x 48 dp.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
class AccessibilityTest(private val arabic: Boolean) {

    @get:Rule
    val compose = createEmptyComposeRule()

    private val qualifiers get() = if (arabic) "ar-ldrtl-w411dp-h891dp-port-notnight-xhdpi" else "en-rUS-ldltr-w411dp-h891dp-port-notnight-xhdpi"

    private fun audit(screen: String, latinOk: Boolean = false, content: @Composable () -> Unit) {
        compose.showIn(qualifiers, content = content)
        val nodes = compose.onAllNodes(hasClickAction()).fetchSemanticsNodes()
        assertTrue("$screen: no controls", nodes.isNotEmpty())
        val problems = mutableListOf<String>()
        val screen = compose.onAllNodes(isRoot()).fetchSemanticsNodes().first().boundsInRoot
        for (n in nodes) {
            val label = labelOf(n)
            val tag = n.config.getOrNull(SemanticsProperties.TestTag)
            val editable = n.config.getOrNull(SemanticsActions.SetText) != null
            if (label.isBlank() && !editable) problems += "no label: tag=$tag"
            // the touch target: a 40 dp icon button is touchable over 48 dp (Material's minimum interactive size,
            // which is also the size TalkBack and Accessibility Scanner are given)
            val density = n.layoutInfo.density.density
            val touch = n.touchBoundsInRoot
            val w = maxOf(n.size.width.toFloat(), touch.width) / density
            val h = maxOf(n.size.height.toFloat(), touch.height) / density
            // a control cut by the bottom of the screen (the next list row) is measured where it is fully shown
            val cut = n.boundsInRoot.bottom > screen.bottom - 8 * density || n.boundsInRoot.height + 1 < n.size.height
            if (!cut && (w < 47.5f || h < 47.5f)) {
                problems += "smaller than 48 dp (${w.toInt()} x ${h.toInt()}): tag=$tag label=$label"
            }
            if (arabic && !latinOk && label.isNotBlank() && !editable && label !in LATIN_OK && !label.any { it in '؀'..'ۿ' }) {
                problems += "not Arabic: \"$label\" tag=$tag"
            }
        }
        assertTrue("$screen (${if (arabic) "AR" else "EN"}):\n" + problems.joinToString("\n"), problems.isEmpty())
    }

    private fun labelOf(n: SemanticsNode): String =
        (n.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() +
            n.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }).joinToString(" ").trim()

    @Test
    fun wall() = audit("wall") { XreroOfficeApp(testServices(signedOutAccount()), FakeLanguage()) }

    @Test
    fun home() = audit("home") {
        val account = signedOutAccount().also { it.startLocalSession("Xrero Test", "test@example.invalid") }
        XreroOfficeApp(testServices(account), FakeLanguage())
    }

    @Test
    fun templates() = audit("templates") {
        XreroTheme { TemplateGallery(Fixed.catalog(), if (arabic) "ar" else "en", null, false, { _, _ -> }, {}) }
    }

    @Test
    fun settings() = audit("settings") {
        XreroTheme { SettingsScreen(testServices(signedInAccount()), Fixed.account, FakeLanguage(), {}, {}, {}) }
    }

    @Test
    fun about() = audit("about") {
        XreroTheme { AboutScreen(AppInfo("21.0", 2_100_001), RecordingOutside(), {}, {}) }
    }

    // licence names and component names are shown in their original language (English), as the screen says
    @Test
    fun notices() = audit("notices", latinOk = true) { XreroTheme { NoticesScreen({}, {}) } }

    companion object {
        /** Labels that are right in Latin letters in an Arabic interface: the language names. */
        private val LATIN_OK = setOf("English")

        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "arabic={0}")
        fun languages(): List<Array<Any>> = listOf(arrayOf(false), arrayOf(true))
    }
}
