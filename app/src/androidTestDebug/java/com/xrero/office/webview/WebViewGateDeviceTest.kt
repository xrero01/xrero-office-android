package com.xrero.office.webview

import android.content.res.Configuration
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.LayoutDirection
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import com.xrero.office.R
import com.xrero.office.webview.GateKit.app
import com.xrero.office.webview.WebViewGate.Verdict
import com.xrero.office.webview.WebViewGateProbeActivity.Companion.EDITOR_TAG
import com.xrero.office.webview.WebViewGateProbeActivity.Companion.editorOpens
import java.util.Locale
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The WebView gate on a real Android: the editor-shaped probe activity (debug build) with the one wiring line.
 *  - [thisDevicesWebViewDecides]: the emulator's own WebView, nothing scripted. CI passes -e xrExpect: "blocked" on
 *    the API 29 stock image (WebView 74: the update screen, no editor, the button asks for Google Play), "ready" on
 *    API 36 (the editor opens, no screen).
 *  - the rest script the WebView state (WebViewGate.checker) to drive the screen's own lifecycle: an update done
 *    while the user is away opens the editor on return; one finishing while the screen is open opens it too; no
 *    WebView at all; the Arabic screen.
 */
@RunWith(AndroidJUnit4::class)
class WebViewGateDeviceTest {

    @get:Rule
    val compose = createEmptyComposeRule()

    private val expect: String? = InstrumentationRegistry.getArguments().getString("xrExpect")

    @Before
    fun reset() {
        WebViewGate.checker = WebViewGate::check
        WebViewGate.recheckMs = 2_000L
        WebViewGateProbeActivity.locale = null
    }

    @After
    fun restore() = reset()

    private fun has(tag: String) = compose.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty()

    // while one activity replaces another (the probe opening the editor) there is a moment with no Compose hierarchy
    // at all, and the lookup then throws instead of answering false (rc4 build 48155818371, API 29 / 30)
    private fun waitTag(tag: String, ms: Long = 15_000) =
        compose.waitUntil(ms) { try { has(tag) } catch (e: IllegalStateException) { false } }

    private fun stageOf(a: android.app.Activity): Stage? {
        var st: Stage? = null
        GateKit.inst.runOnMainSync { st = ActivityLifecycleMonitorRegistry.getInstance().getLifecycleStageOf(a) }
        return st
    }

    private fun waitStage(a: android.app.Activity, want: Stage, what: String, ms: Long = 20_000) {
        val t0 = android.os.SystemClock.uptimeMillis()
        var st = stageOf(a)
        while (st != want && android.os.SystemClock.uptimeMillis() - t0 < ms) { Thread.sleep(100); st = stageOf(a) }
        assertEquals("$what (activities: ${testActivities()})", want, st)
    }

    /** androidx.test's own activities still alive in the test APK's task (evidence for the "away" step) */
    private fun testActivities(): String =
        Regex("""ActivityRecord\{\w+ u0 [\w.]+/androidx\.test\.core\.app\.InstrumentationActivityInvoker\$(\w+)""")
            .findAll(GateKit.shell("dumpsys activity activities")).map { it.value.substringAfterLast('$') + "@" +
                it.value.substringAfter("ActivityRecord{").substringBefore(' ') }.distinct().joinToString(", ")
            .ifEmpty { "none" }

    // merged tree: a Button's label is merged into the button node that carries the tag
    private fun node(tag: String): SemanticsNodeInteraction = compose.onNodeWithTag(tag)

    @Test
    fun thisDevicesWebViewDecides() {
        val t = "real"
        val s = WebViewGate.check(app)
        GateKit.record(t, "status", s.describe())
        GateKit.record(t, "expect", expect)
        GateKit.record(t, "webviewupdate", GateKit.updateService())
        when (expect) {
            "blocked" -> assertFalse("expected this image's WebView to be below the minimum: ${s.describe()}", s.canOpenEditor)
            "ready" -> assertTrue("expected this image's WebView to run the editor: ${s.describe()}", s.canOpenEditor)
        }
        val before = editorOpens.get()
        ActivityScenario.launch(WebViewGateProbeActivity::class.java).use {
            if (s.canOpenEditor) {
                waitTag(EDITOR_TAG)
                assertFalse("no update screen over a working WebView", has(WebViewGateTags.SCREEN))
                assertEquals(before + 1, editorOpens.get())
                GateKit.screenshot("real-editor-opens")
                GateKit.record(t, "editorOpened", true)
                return
            }
            waitTag(WebViewGateTags.SCREEN)
            val title = app.getString(
                if (s.verdict == Verdict.UNAVAILABLE) R.string.xr_webview_title_missing else R.string.xr_webview_title_old,
            )
            node(WebViewGateTags.TITLE).assertIsDisplayed().assertTextEquals(title)
            if (s.verdict == Verdict.TOO_OLD && !s.versionName.isNullOrBlank()) {
                node(WebViewGateTags.BODY).assertTextContains(s.versionName!!, substring = true)
                node(WebViewGateTags.BODY).assertTextContains(WebViewGate.MIN_MAJOR.toString(), substring = true)
            }
            assertFalse("no editor below the minimum", has(EDITOR_TAG))
            assertEquals("no editor below the minimum", before, editorOpens.get())
            GateKit.screenshot("real-update-webview")
            GateKit.record(t, "updateScreen", title)

            val m = StoreMonitor()
            GateKit.inst.addMonitor(m)
            try {
                node(WebViewGateTags.UPDATE).assertIsDisplayed().performClick()
                GateKit.waitFor("the Google Play link", 5_000) { m.seen.isNotEmpty() }
                val uri = m.seen[0].dataString
                GateKit.record(t, "storeLink", uri)
                assertEquals("market://details?id=" + WebViewGate.storePackage(s.packageName), uri)
            } finally {
                GateKit.inst.removeMonitor(m)
            }
            compose.waitForIdle()
            assertEquals("still no editor: the WebView did not change", before, editorOpens.get())
            assertTrue(has(WebViewGateTags.SCREEN))
        }
    }

    @Test
    fun anUpdateDoneWhileAwayOpensTheEditorOnReturn() {
        WebViewGate.recheckMs = 3_600_000L            // only the return to the screen (onResume) re-checks here
        var now = GateKit.status("74.0.3729.185")
        WebViewGate.checker = { now }
        val before = editorOpens.get()
        ActivityScenario.launch(WebViewGateProbeActivity::class.java).use { sc ->
            waitTag(WebViewGateTags.SCREEN)
            assertEquals(before, editorOpens.get())
            // the user goes Home and on to Google Play: the screen is STOPPED by the system, not by androidx.test.
            // ActivityScenario.moveToState(STARTED / CREATED) puts androidx.test's own Empty(Floating)Activity on top,
            // and on a busy API 36 image the PREVIOUS scenario's EmptyActivity is still finishing in that task: the
            // launch reuses it and its late finish closes the task again, so the screen comes straight back RESUMED
            // (build 48143624447, logcat: STOPPED 19:49:36.995, "Duplicate finish request" 19:49:37.743, RESUMED
            // 19:49:37.752) and the scenario waited 45 s ("never becomes requested state [CREATED] (last = RESUMED)";
            // with STARTED: runs 47849436878, 47935497244). Home (a real key press) and a return through the launcher's
            // own intent leave androidx.test's activities out of it.
            GateKit.record("return", "testActivitiesBeforeAway", testActivities())
            val probe = arrayOfNulls<android.app.Activity>(1)
            sc.onActivity { probe[0] = it }
            GateKit.shell("input keyevent KEYCODE_HOME")
            waitStage(probe[0]!!, Stage.STOPPED, "away (Home): the screen is stopped")
            now = GateKit.status("136.0.7103.125")      // ... and updates Android System WebView there
            // stopped (another app covers it, so Compose test lookups see no hierarchy): the counter tells
            Thread.sleep(1_500)
            GateKit.inst.waitForIdleSync()
            assertEquals("away: nothing re-checked yet", before, editorOpens.get())
            assertEquals("away: still stopped", Stage.STOPPED, stageOf(probe[0]!!))
            // back to Xrero Office from the launcher / recents: the same task to the front, the same activity
            app.startActivity(android.content.Intent(app, WebViewGateProbeActivity::class.java)
                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
            // the same screen restarts, re-checks on resume and opens the editor at once (the probe then replaces
            // itself, so its RESUMED lasts ~100 ms: rc4 build 48151458674, API 33 logcat 20:27:39.053 -> .254 DESTROYED)
            waitTag(EDITOR_TAG)
            assertEquals("the editor opens once", before + 1, editorOpens.get())
            GateKit.screenshot("scripted-editor-after-return")
            GateKit.record("return", "editorOpenedOnResume", true)
        }
    }

    @Test
    fun anUpdateFinishingWhileTheScreenIsOpenOpensTheEditor() {
        WebViewGate.recheckMs = 500L
        var now = GateKit.status("74.0.3729.185")
        WebViewGate.checker = { now }
        val before = editorOpens.get()
        ActivityScenario.launch(WebViewGateProbeActivity::class.java).use {
            waitTag(WebViewGateTags.SCREEN)
            now = GateKit.status(null, pkg = null)      // being replaced by the update: no provider for a moment
            Thread.sleep(1_500)
            compose.waitForIdle()
            node(WebViewGateTags.TITLE).assertTextEquals(app.getString(R.string.xr_webview_title_missing))
            assertEquals(before, editorOpens.get())
            now = GateKit.status("136.0.7103.125")      // the update finished
            waitTag(EDITOR_TAG, 10_000)
            assertEquals(before + 1, editorOpens.get())
            GateKit.record("whileOpen", "editorOpenedWithoutTap", true)
        }
    }

    @Test
    fun noWebViewSaysNotAvailableAndStillLinksToGooglePlay() {
        WebViewGate.checker = { GateKit.status(null, pkg = null) }
        val before = editorOpens.get()
        ActivityScenario.launch(WebViewGateProbeActivity::class.java).use {
            waitTag(WebViewGateTags.SCREEN)
            node(WebViewGateTags.TITLE).assertTextEquals(app.getString(R.string.xr_webview_title_missing))
            node(WebViewGateTags.UPDATE).assertTextEquals(app.getString(R.string.xr_webview_open_play))
            assertTrue("the screen sits in the activity's frame (account wall)", has(WebViewGateProbeActivity.FRAME_TAG))
            GateKit.screenshot("scripted-not-available")
            val m = StoreMonitor()
            GateKit.inst.addMonitor(m)
            try {
                node(WebViewGateTags.UPDATE).performClick()
                GateKit.waitFor("the Google Play link", 5_000) { m.seen.isNotEmpty() }
                assertEquals("market://details?id=com.google.android.webview", m.seen[0].dataString)
            } finally {
                GateKit.inst.removeMonitor(m)
            }
            assertEquals(before, editorOpens.get())
        }
    }

    @Test
    fun theScreenInArabic() {
        val ar = Locale.forLanguageTag("ar")
        WebViewGateProbeActivity.locale = ar
        WebViewGate.checker = { GateKit.status("74.0.3729.185") }
        val conf = Configuration(app.resources.configuration).apply { setLocale(ar) }
        val arRes = app.createConfigurationContext(conf).resources
        val title = arRes.getString(R.string.xr_webview_title_old)
        assertNotEquals("the Arabic resource is used", app.createConfigurationContext(
            Configuration(app.resources.configuration).apply { setLocale(Locale.ENGLISH) },
        ).resources.getString(R.string.xr_webview_title_old), title)
        ActivityScenario.launch(WebViewGateProbeActivity::class.java).use {
            waitTag(WebViewGateTags.SCREEN)
            node(WebViewGateTags.TITLE).assertIsDisplayed().assertTextEquals(title)
            node(WebViewGateTags.BODY).assertTextContains("74.0.3729.185", substring = true)
            node(WebViewGateTags.BODY).assertTextContains(WebViewGate.MIN_MAJOR.toString(), substring = true)
            node(WebViewGateTags.BODY).assertTextContains("إكسريرو أوفيس", substring = true)
            node(WebViewGateTags.UPDATE).assertTextEquals(arRes.getString(R.string.xr_webview_update))
            node(WebViewGateTags.BACK).assertTextEquals(arRes.getString(R.string.xr_webview_back))
            assertEquals(
                "right-to-left layout",
                LayoutDirection.Rtl,
                node(WebViewGateTags.TITLE).fetchSemanticsNode().layoutInfo.layoutDirection,
            )
            GateKit.screenshot("scripted-arabic")
            GateKit.record("arabic", "title", title)
        }
    }
}
