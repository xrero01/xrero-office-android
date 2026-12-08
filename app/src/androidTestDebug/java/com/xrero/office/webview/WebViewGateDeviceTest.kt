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
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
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

    private fun waitTag(tag: String, ms: Long = 15_000) = compose.waitUntil(ms) { has(tag) }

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
            // the user is on Google Play, a full-screen app: the screen is STOPPED (CREATED). Not moveToState(STARTED):
            // androidx.test pauses with a see-through EmptyFloatingActivity in the test APK's task, and when the
            // previous scenario's opaque EmptyActivity is still in that task (its finish arrives late on a busy
            // API 36 image), the screen is first stopped, then restarted to the STARTED stage under the floating
            // activity - a stage ActivityScenario cannot map, so it waited 45 s and failed "Activity never becomes
            // requested state [STARTED] (last lifecycle transition = STARTED)" (build runs 47849436878 on main
            // be9aeb2, 47935497244 on 03c57b6; logcat: EmptyActivity finish 0.8 s AFTER the floating START). An
            // opaque EmptyActivity on top keeps the screen stopped whatever the old one does.
            GateKit.record("return", "testActivitiesBeforeAway", testActivities())
            sc.moveToState(Lifecycle.State.CREATED)
            now = GateKit.status("136.0.7103.125")      // ... and updates Android System WebView there
            // stopped (another app covers it, so Compose test lookups see no hierarchy): the counter tells
            Thread.sleep(1_500)
            GateKit.inst.waitForIdleSync()
            assertEquals("away: nothing re-checked yet", before, editorOpens.get())
            sc.moveToState(Lifecycle.State.RESUMED)    // back to Xrero Office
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
