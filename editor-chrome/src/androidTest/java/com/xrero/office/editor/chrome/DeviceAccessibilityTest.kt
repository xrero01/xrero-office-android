package com.xrero.office.editor.chrome

import android.view.View
import androidx.activity.ComponentActivity
import androidx.annotation.RequiresApi
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.tryPerformAccessibilityChecks
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith

/**
 * Google's Accessibility Test Framework on a real Android (the CI emulator: editor-chrome.yml, job "device"). Compose's
 * enableAccessibilityChecks hands ATF the AccessibilityNodeInfo tree TalkBack reads - on a device that tree holds the
 * Compose nodes, which it does not under Robolectric - and every ERROR ATF reports fails the test.
 *
 * The same chrome states as the JVM gate (ChromeStateWalk: top bar, ⋮ menus, language dialog, the three format tabs,
 * the selection toolbar and its overflow, sheet + Sum sheet, formula keys, PDF bars, slides strip, reading capsule),
 * in English and Arabic at 100 % and 200 % font size. In each state ATF checks every window (the activity, menus,
 * dialogs, sheets), then the JVM gate's own checks run on the device's real fonts ([a11yGate]); the Insert grid gets
 * [assertInsertGrid]. DeviceAtfControlTest proves ATF does report here.
 */
@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 33)
@RequiresApi(33)
abstract class DeviceAccessibilityTest(private val lang: String, private val fontScale: Float, private val where: String) {
    private val config = DeviceConfigRule(lang, fontScale)
    private val compose = createAndroidComposeRule<ComponentActivity>()

    @get:Rule val rules: RuleChain = RuleChain.outerRule(config).around(compose)

    @Before fun onDevice() {
        val a = compose.activity
        val c = a.resources.configuration
        assertEquals("$where: the activity's language", lang, c.locales[0].language)
        assertEquals("$where: the activity's font size", fontScale, c.fontScale, 0.01f)
        assertEquals(
            "$where: the window's direction",
            if (lang == "ar") View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR,
            a.window.decorView.layoutDirection,
        )
        compose.enableAccessibilityChecks()
    }

    private fun check(state: String) {
        compose.waitForIdle()
        val at = "$where, $state"
        val atf = runCatching { compose.onAllNodes(isRoot()).tryPerformAccessibilityChecks() }.exceptionOrNull()
        if (atf != null) throw AssertionError("$at: Google's Accessibility Test Framework: ${atf.message}", atf)
        compose.a11yGate(at)
    }

    private val walk by lazy { ChromeStateWalk(compose, lang) { check(it) } }

    @Test fun word_states() { walk.word() }

    @Test fun insert_grid() { walk.insertTab { state -> check(state); compose.assertInsertGrid("$where, $state") } }

    @Test fun sheet_states() { walk.sheet() }

    @Test fun formula_keys() { walk.formulaKeys() }

    @Test fun pdf_states() { walk.pdf() }

    @Test fun slides_state() { walk.slides() }

    @Test fun reading_state() { walk.reading() }
}

// the per-app language (LocaleManager) needs Android 13; the CI emulator runs Android 15
@RequiresApi(33) class DeviceEn : DeviceAccessibilityTest("en", 1f, "device en")
@RequiresApi(33) class DeviceAr : DeviceAccessibilityTest("ar", 1f, "device ar")
@RequiresApi(33) class DeviceEnFont200 : DeviceAccessibilityTest("en", 2f, "device en font 200 %")
@RequiresApi(33) class DeviceArFont200 : DeviceAccessibilityTest("ar", 2f, "device ar font 200 %")
