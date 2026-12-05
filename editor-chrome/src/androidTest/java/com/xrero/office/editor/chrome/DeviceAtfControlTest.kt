package com.xrero.office.editor.chrome

import android.util.Log
import androidx.activity.ComponentActivity
import androidx.annotation.RequiresApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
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
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith

/**
 * The device suite's own controls: Google's Accessibility Test Framework really reads the Compose nodes on this device
 * (it reports a 20 dp button with no label, the defect it passed under Robolectric in CI run 47575575730), and it does
 * not report a right one (a labelled M3 IconButton), so a failure in DeviceAccessibilityTest is the chrome's. What ATF
 * says is written to logcat (tag XreroA11y; CI artifact editor-chrome-device, device-logcat.txt).
 */
@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 33)
@RequiresApi(33)
class DeviceAtfControlTest {
    private val compose = createAndroidComposeRule<ComponentActivity>()

    @get:Rule val rules: RuleChain = RuleChain.outerRule(DeviceConfigRule("en", 1f)).around(compose)

    @Before fun on() { compose.enableAccessibilityChecks() }

    private fun show(content: @Composable () -> Unit) = compose.setContent {
        XreroChromeTheme(false) {
            Surface(Modifier.fillMaxSize()) { Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { content() } }
        }
    }

    private fun atfError(): Throwable? = runCatching { compose.onAllNodes(isRoot()).tryPerformAccessibilityChecks() }.exceptionOrNull()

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

    private companion object {
        const val TAG = "XreroA11y"
    }
}
