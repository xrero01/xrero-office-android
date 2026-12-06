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
 *
 * Android kills a process that has loaded (or tried to load) a WebView package when that package changes. If the gate
 * could not tell "turned off" without trying to load the provider (the package manager does not show it to the app),
 * turning it on again from here would kill this test process: then the test stops after the screen, and
 * run-gate-tests.sh turns the WebView on again between the two instrumentation runs.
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

    private fun packageManagerSays(pkg: String): String =
        runCatching { if (app.packageManager.getApplicationInfo(pkg, 0).enabled) "enabled" else "disabled" }
            .getOrElse { "not visible to the app: $it" }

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
        GateKit.record(t, "webviewupdateWhileOff", GateKit.updateService())
        GateKit.record(t, "packageManagerWhileOff", packageManagerSays(pkg))
        val during = WebViewGate.check(app)
        GateKit.record(t, "statusWhileOff", during.describe())
        assertFalse("a turned-off WebView must never open the editor: ${during.describe()}", during.canOpenEditor)
        // "WebView failed to load" = the gate had to try the provider: this process now depends on that package
        val triedToLoad = during.verdict == WebViewGate.Verdict.UNAVAILABLE && during.packageName != null &&
            during.reason != "WebView provider turned off"
        GateKit.record(t, "gateTriedToLoadTheProvider", triedToLoad)

        val before = editorOpens.get()
        ActivityScenario.launch(WebViewGateProbeActivity::class.java).use {
            compose.waitUntil(15_000) { has(WebViewGateTags.SCREEN) }
            GateKit.screenshot("real-webview-off")
            assertFalse(has(EDITOR_TAG))
            assertEquals(before, editorOpens.get())
            if (triedToLoad) {
                // turning it on from here would get this process killed by Android: run-gate-tests.sh does it next
                turnedOff = null
                GateKit.record(t, "afterOn", "left to run-gate-tests.sh (this process loaded the provider)")
                return
            }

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
