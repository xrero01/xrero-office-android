package com.xrero.office.editor.chrome

import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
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
 * Compose nodes, which it does not under Robolectric - and every ERROR ATF reports fails the test, but for the two
 * kinds it misreads on a device that DeviceAtf explains node by node (a 48 dp target cut by the screen edge, the
 * sheet's scrim).
 *
 * The same chrome states as the JVM gate (ChromeStateWalk: top bar, ⋮ menus, language dialog, the three format tabs,
 * the selection toolbar and its overflow, sheet + Sum sheet, formula keys, PDF bars, slides strip, reading capsule),
 * in English and Arabic at 100 % and 200 % font size. In each state ATF checks every window (the activity, menus,
 * dialogs, sheets), then the JVM gate's own checks run on the device's real fonts ([a11yGate]); the Insert grid gets
 * [assertInsertGrid]. DeviceAtfControlTest proves ATF does report here, and what DeviceAtf explains and what it does
 * not. Each state checked leaves a screenshot of the device (DeviceA11yEvidence.shot).
 */
@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 34)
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
    }

    private fun check(state: String) {
        val at = "$where, $state"
        DeviceAtf.check(compose, at)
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

// Compose's accessibility checks need Android 14 (the per-app language, Android 13); the CI emulator runs Android 15
@SdkSuppress(minSdkVersion = 34) class DeviceEn : DeviceAccessibilityTest("en", 1f, "device en")
@SdkSuppress(minSdkVersion = 34) class DeviceAr : DeviceAccessibilityTest("ar", 1f, "device ar")
@SdkSuppress(minSdkVersion = 34) class DeviceEnFont200 : DeviceAccessibilityTest("en", 2f, "device en font 200 %")
@SdkSuppress(minSdkVersion = 34) class DeviceArFont200 : DeviceAccessibilityTest("ar", 2f, "device ar font 200 %")
