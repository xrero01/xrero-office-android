package com.xrero.office.webview

import android.os.SystemClock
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
 *
 * Android 16's WebViewUpdateService turns the only provider back on BY ITSELF ("No provider available for all users,
 * trying to install and enable", 0.2-2.5 s after the disable on the API 36 image), the gate sees it and opens the
 * editor: this process has then loaded the WebView, and the old test's `pm enable` (DEFAULT -> ENABLED, a package
 * change) killed it. webview-gate API 36: 47650363818 and 47715423676 "Process crashed" after the editor opened under
 * the screen; 47674625084 the system was back before the gate's first look (READY, WebView loaded), the assertion
 * failed and the @After's `pm enable` killed the process; 47762446123 passed only because its `pm enable` came before
 * the gate's re-check. So the gate is asked at once after the disable, the test waits for the system's own re-enable
 * (at most [SYSTEM_ON_MS]: the same path in every run) and turns the WebView on only when the package manager still
 * says it is off, with `pm default-state` (the state the system sets: no change and no kill if the system got there
 * first).
 */
@RunWith(AndroidJUnit4::class)
class WebViewGateDisableTest {

    @get:Rule
    val compose = createEmptyComposeRule()

    private var turnedOff: String? = null

    @After
    fun turnBackOn() {
        turnedOff?.let { if (packageManagerSays(it) == "disabled") GateKit.shell("pm default-state --user 0 $it") }
        WebViewGate.recheckMs = 2_000L
    }

    private fun waitFor(ms: Long, cond: () -> Boolean): Boolean {
        val end = SystemClock.elapsedRealtime() + ms
        while (SystemClock.elapsedRealtime() < end) {
            if (cond()) return true
            Thread.sleep(250)
        }
        return cond()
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
        // the gate's view at once: the system may turn the WebView back on within 0.2 s (run 47674625084)
        val during = WebViewGate.check(app)
        val pmAfterCheck = packageManagerSays(pkg)
        GateKit.record(t, "statusWhileOff", during.describe())
        GateKit.record(t, "packageManagerWhileOff", pmAfterCheck)
        GateKit.record(t, "webviewupdateWhileOff", GateKit.updateService())
        if (during.canOpenEditor && pmAfterCheck == "enabled") {
            // the system turned it back on before the gate looked (run 47674625084: 0.21 s after the disable): the
            // gate was right to pass, and this process has loaded the WebView now, so it cannot be turned off again
            // from here (a package change kills a process that loaded it). Nothing about the screen can be seen in
            // this run: said so, never a pass.
            turnedOff = null
            GateKit.record(t, "afterOn", "not run: the system turned the WebView back on before the gate's first look")
            assumeTrue("the system turned $pkg back on before the gate's first look: ${during.describe()}", false)
        }
        assertFalse("a turned-off WebView must never open the editor: ${during.describe()}", during.canOpenEditor)
        // "WebView failed to load" = the gate had to try the provider: this process now depends on that package
        val triedToLoad = during.verdict == WebViewGate.Verdict.UNAVAILABLE && during.packageName != null &&
            during.reason != "WebView provider turned off"
        GateKit.record(t, "gateTriedToLoadTheProvider", triedToLoad)

        val before = editorOpens.get()
        ActivityScenario.launch(WebViewGateProbeActivity::class.java).use {
            // the screen, or the editor: the system may turn the WebView back on after the gate's first look and
            // before the screen is read (build 48164468792, API 36: back on 0.7 s after the disable, the screen's
            // re-check passed 2.3 s later and opened the editor - right, as the WebView was on again)
            compose.waitUntil(15_000) {
                try { has(WebViewGateTags.SCREEN) || editorOpens.get() > before } catch (e: IllegalStateException) { false }
            }
            if (editorOpens.get() > before) {
                val pmAtEditor = packageManagerSays(pkg)
                GateKit.record(t, "packageManagerAtEditor", pmAtEditor)
                assertEquals("the editor opened while the WebView is turned off", "enabled", pmAtEditor)
                turnedOff = null
                GateKit.record(t, "afterOn", "not run: the system turned the WebView back on before the screen was read " +
                    "and the screen's re-check opened the editor")
                assumeTrue("the system turned $pkg back on before the screen was read; the editor opened then", false)
            }
            GateKit.screenshot("real-webview-off")
            // the screen holds while the WebView is off: the editor read FIRST, then the package manager (the system
            // only ever turns it back on, so "disabled" after the read means it was off at the read too)
            val opensAtScreen = editorOpens.get()
            val editorAtScreen = has(EDITOR_TAG)
            val pmAtScreen = packageManagerSays(pkg)
            GateKit.record(t, "packageManagerAtScreen", pmAtScreen)
            if (pmAtScreen != "enabled") {
                assertFalse("the editor opened while the WebView is turned off", editorAtScreen)
                assertEquals(before, opensAtScreen)
            }
            if (triedToLoad) {
                // turning it on from here would get this process killed by Android: run-gate-tests.sh does it next
                turnedOff = null
                GateKit.record(t, "afterOn", "left to run-gate-tests.sh (this process loaded the provider)")
                return
            }

            val systemOn = waitFor(SYSTEM_ON_MS) { packageManagerSays(pkg) == "enabled" }
            if (systemOn) {
                GateKit.record(t, "pmEnable", "not needed: the system turned the WebView back on by itself " +
                    "(WebViewUpdateService: no provider for all users -> install and enable)")
            } else {
                val on = GateKit.shell("pm default-state --user 0 $pkg")
                GateKit.record(t, "pmEnable", on)
            }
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

    companion object {
        /** how long the test waits for the system to turn the WebView back on by itself before doing it */
        const val SYSTEM_ON_MS = 10_000L
    }
}
