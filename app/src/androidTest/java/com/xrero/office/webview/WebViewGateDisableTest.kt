package com.xrero.office.webview

import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.webkit.WebViewCompat
import com.xrero.office.R
import com.xrero.office.webview.GateKit.app
import com.xrero.office.webview.WebViewGateProbeActivity.Companion.EDITOR_TAG
import com.xrero.office.webview.WebViewGateProbeActivity.Companion.editorOpens
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The real WebView, really turned off and on again (`pm disable-user` / `pm enable` through the test's shell), while
 * the gate screen is on screen - nothing scripted. Proves the "turned off / missing / being updated" path and the
 * re-check: on a WebView new enough (API 36 image) the editor opens by itself once the WebView is back; on the stock
 * API 29 image (WebView 74) the screen turns into "Update Android System WebView".
 *
 * Runs in its OWN instrumentation process before anything else (scripts/webview/run-gate-tests.sh): nothing may have
 * loaded the WebView into the app process yet, so only the update service's view of the provider is read until the
 * WebView is back.
 */
@RunWith(AndroidJUnit4::class)
class WebViewGateDisableTest {

    @get:Rule
    val compose = createEmptyComposeRule()

    private var turnedOff: String? = null

    @After
    fun turnBackOn() {
        turnedOff?.let { GateKit.shell("pm enable $it") }
        WebViewGate.recheckMs = 2_000L
    }

    private fun has(tag: String) = compose.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty()

    @Test
    fun turningTheWebViewOffShowsTheGateAndTurningItOnAgainIsNoticedOnScreen() {
        val t = "disable"
        WebViewGate.recheckMs = 1_000L
        val provider = WebViewCompat.getCurrentWebViewPackage(app)    // the update service only: no WebView loaded
        GateKit.record(t, "provider", provider?.let { "${it.packageName} ${it.versionName}" })
        assumeTrue("no WebView provider on this image", provider != null)
        val pkg = provider!!.packageName
        val major = WebViewGate.majorOf(provider.versionName)

        val off = GateKit.shell("pm disable-user --user 0 $pkg")
        GateKit.record(t, "pmDisable", off)
        assumeTrue("the shell could not turn $pkg off: $off", off.contains("disabled"))
        turnedOff = pkg
        GateKit.record(t, "webviewupdateWhileOff", GateKit.shell("cmd webviewupdate getCurrentWebViewPackage"))
        val during = WebViewGate.check(app)
        GateKit.record(t, "statusWhileOff", during.describe())
        assertFalse("a turned-off WebView must never open the editor: ${during.describe()}", during.canOpenEditor)

        val before = editorOpens.get()
        ActivityScenario.launch(WebViewGateProbeActivity::class.java).use {
            compose.waitUntil(15_000) { has(WebViewGateTags.SCREEN) }
            GateKit.screenshot("real-webview-off")
            assertFalse(has(EDITOR_TAG))
            assertEquals(before, editorOpens.get())

            val on = GateKit.shell("pm enable $pkg")
            GateKit.record(t, "pmEnable", on)
            turnedOff = null
            if (major >= WebViewGate.MIN_MAJOR) {
                // no tap, no lifecycle change: the screen's own re-check sees the WebView back and opens the editor
                compose.waitUntil(30_000) { has(EDITOR_TAG) }
                assertEquals("the editor opens once", before + 1, editorOpens.get())
                GateKit.screenshot("real-webview-back-editor-opens")
                GateKit.record(t, "afterOn", "editor opened")
            } else {
                // the stock WebView is back, but too old: the screen now asks for the update
                val old = app.getString(R.string.xr_webview_title_old)
                compose.waitUntil(30_000) {
                    runCatching { compose.onNodeWithTag(WebViewGateTags.TITLE).assertTextEquals(old) }.isSuccess
                }
                assertEquals("still no editor", before, editorOpens.get())
                GateKit.screenshot("real-webview-back-too-old")
                GateKit.record(t, "afterOn", "update screen: $old")
            }
            GateKit.record(t, "statusAfterOn", WebViewGate.check(app).describe())
        }
    }
}
