package com.xrero.office.editor.chrome

import android.util.Log
import androidx.activity.ComponentActivity
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.accessibility.disableAccessibilityChecks
import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.tryPerformAccessibilityChecks
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import com.xrero.office.editor.chrome.ui.ChromeIcons
import com.xrero.office.editor.chrome.ui.XreroChromeTheme
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith

/**
 * The device suite's own controls: Google's Accessibility Test Framework really reads the Compose nodes on this device
 * (it reports a 20 dp button with no label, the defect it passed under Robolectric in CI run 47575575730), and it does
 * not report a right one (a labelled M3 IconButton), so a failure in DeviceAccessibilityTest is the chrome's. What
 * DeviceAtf explains is held to its rule: a 48 dp button the screen edge cuts is explained, a 20 dp one is not. What
 * ATF says is written to logcat (tag XreroA11y; CI artifact editor-chrome-device, xrero-a11y.txt).
 */
@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 34)
class DeviceAtfControlTest {
    private val compose = createAndroidComposeRule<ComponentActivity>()

    @get:Rule val rules: RuleChain = RuleChain.outerRule(DeviceConfigRule("en", 1f)).around(compose)

    private fun show(content: @Composable () -> Unit) = compose.setContent {
        XreroChromeTheme(false) {
            Surface(Modifier.fillMaxSize()) { Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { content() } }
        }
    }

    /** [content] at the bottom of the screen, where the screen's edge cuts what runs past it. */
    private fun showAtBottom(content: @Composable BoxScope.() -> Unit) = compose.setContent {
        XreroChromeTheme(false) { Surface(Modifier.fillMaxSize()) { Box(Modifier.fillMaxSize()) { content() } } }
    }

    private fun atfError(): Throwable? {
        compose.waitForIdle()
        compose.enableAccessibilityChecks()
        return try {
            runCatching { compose.onAllNodes(isRoot()).tryPerformAccessibilityChecks() }.exceptionOrNull()
        } finally {
            compose.disableAccessibilityChecks()
        }
    }

    @Test fun atf_reports_a_20dp_button_with_no_label() {
        show { Box(Modifier.size(20.dp).clickable { }) }
        val e = atfError()
        Log.i(TAG, "control: 20 dp button, no label -> ${e?.message ?: "no error"}")
        assertNotNull("ATF passed a 20 dp button with no label: it is not reading the Compose nodes here", e)
    }

    @Test fun atf_passes_a_labelled_m3_icon_button() {
        show { IconButton(onClick = { }) { Icon(ChromeIcons.Close, "Close") } }
        val e = atfError()
        Log.i(TAG, "control: labelled M3 IconButton -> ${e?.message ?: "no error"}")
        assertNull("ATF reported a labelled M3 IconButton: ${e?.message}", e)
    }

    /** A labelled 20 dp button: the gate's laid-out-box check fails it on the device too (what ATF says is logged). */
    @Test fun the_gate_fails_a_labelled_20dp_button() {
        show { Box(Modifier.size(20.dp).clickable { }.semantics { contentDescription = "Close" }) }
        Log.i(TAG, "control: labelled 20 dp button -> ATF: ${atfError()?.message ?: "no error"}")
        val e = runCatching { compose.a11yGate("device control") }.exceptionOrNull()?.message
        assertTrue("the gate passed a 20 dp button on the device: $e", e != null && "under 48 dp" in e)
    }

    /** A labelled 48 dp button the screen's bottom edge cuts in half: ATF reports the 24 dp it sees, DeviceAtf explains it. */
    @Test fun a_48dp_button_cut_by_the_screen_edge_is_explained() {
        showAtBottom {
            IconButton(onClick = { }, modifier = Modifier.align(Alignment.BottomCenter).offset(y = 24.dp)) { Icon(ChromeIcons.Close, "Close") }
        }
        Log.i(TAG, "control: 48 dp button cut by the edge -> ATF: ${atfError()?.message ?: "no error"}")
        val why = DeviceAtf.check(compose, "device control, 48 dp button cut by the edge")
        Log.i(TAG, "control: 48 dp button cut by the edge -> explained: $why")
        assertTrue("ATF did not report the cut button, or DeviceAtf did not explain it: $why", why.size == 1 && "cut by the screen edge" in why[0])
    }

    /** A labelled 20 dp button the screen's bottom edge cuts: ATF reports it, DeviceAtf does not explain it, the check fails. */
    @Test fun a_20dp_button_cut_by_the_screen_edge_fails() {
        showAtBottom {
            Box(Modifier.align(Alignment.BottomCenter).offset(y = 10.dp).size(20.dp).clickable { }.semantics { contentDescription = "Close" })
        }
        val e = runCatching { DeviceAtf.check(compose, "device control, 20 dp button cut by the edge") }.exceptionOrNull()
        Log.i(TAG, "control: 20 dp button cut by the edge -> ${e?.message?.substringBefore(" || tappable") ?: "passed"}")
        assertTrue("DeviceAtf passed a 20 dp button cut by the screen edge: $e", e is AssertionError && "not explained" in e.message.orEmpty())
    }

    private companion object {
        const val TAG = "XreroA11y"
    }
}
