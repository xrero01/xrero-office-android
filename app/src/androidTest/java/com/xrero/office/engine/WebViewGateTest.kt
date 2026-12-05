package com.xrero.office.engine

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.xrero.office.bridge.WebViewSupport
import com.xrero.office.editor.OfficeKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Plan 2.3 "feature checks at start": on every emulator, the editor screen either runs the editor (a WebView with
 * WEB_MESSAGE_LISTENER + DOCUMENT_START_SCRIPT and Chromium >= WebViewSupport.MIN_MAJOR) or says "Update Android
 * System WebView" - never a broken editor page. On the API 29 emulator image (WebView 74) it is the second.
 */
@RunWith(AndroidJUnit4::class)
class WebViewGateTest {

    @Test
    fun editorRunsOrAsksForAWebViewUpdate() {
        Results.name = "gate"
        val s = WebViewSupport.check(Kit.app)
        Results.put("webview.describe", s.describe())
        Results.put("webview.version", s.versionName)
        Results.put("webview.package", s.packageName)
        Results.put("webview.usable", s.usable)
        Results.put("webview.features", "WEB_MESSAGE_LISTENER=${s.messageListener} DOCUMENT_START_SCRIPT=${s.documentStartScript} WEB_MESSAGE_ARRAY_BUFFER=${s.arrayBuffer}")
        val f = Kit.blank(OfficeKind.WORD, "en", "xr-gate")
        Kit.open(f, "en").use { d ->
            val started = d.main { it.editorStarted }
            Results.put("editorStarted", started)
            assertEquals("the editor starts exactly when the WebView can run it", s.usable, started)
            if (s.usable) {
                val ms = d.waitReady()
                Results.put("openMs", ms)
                Kit.screenshot("gate-editor")
            } else {
                try {
                    Kit.waitFor("update screen", 15_000) { Kit.onScreen("Update Android System WebView") }
                } finally {
                    Kit.screenshot("gate-update-webview")
                    Results.put("screenTexts", org.json.JSONArray(Kit.screenTexts()))
                }
                assertTrue("the update screen names the installed WebView version", Kit.onScreen(s.versionName))
                Results.put("updateScreen", true)
            }
        }
    }
}
