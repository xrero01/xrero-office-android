package com.xrero.office.engine

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.xrero.office.bridge.WebViewSupport
import com.xrero.office.editor.OfficeKind
import com.xrero.office.webview.WebViewGate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Plan 2.3 "feature checks at start", through the real EditorActivity: on every emulator the editor either runs (the
 * WebView passes [WebViewGate]: WEB_MESSAGE_LISTENER + DOCUMENT_START_SCRIPT and Chromium >= the measured
 * [WebViewGate.MIN_MAJOR]) or the gate's "Update Android System WebView" screen is shown INSTEAD of the engine - no
 * engine and no WebView are created, and the screen names the installed version and the minimum. On the API 29
 * emulator image (WebView 74) it is the second. One gate: the engine's own check uses the same minimum.
 */
@RunWith(AndroidJUnit4::class)
class WebViewGateTest {

    @Test
    fun editorRunsOrAsksForAWebViewUpdate() {
        Results.name = "gate"
        val g = WebViewGate.check(Kit.app)
        Results.put("gate.describe", g.describe())
        val s = WebViewSupport.check(Kit.app)
        Results.put("webview.describe", s.describe())
        Results.put("webview.version", s.versionName)
        Results.put("webview.package", s.packageName)
        Results.put("webview.usable", s.usable)
        Results.put("webview.features", "WEB_MESSAGE_LISTENER=${s.messageListener} DOCUMENT_START_SCRIPT=${s.documentStartScript} WEB_MESSAGE_ARRAY_BUFFER=${s.arrayBuffer}")
        assertEquals("one minimum: the engine's check is the gate's", WebViewGate.MIN_MAJOR, WebViewSupport.MIN_MAJOR)
        assertEquals("the engine and the gate agree on this WebView", g.canOpenEditor, s.usable)
        val f = Kit.blank(OfficeKind.WORD, "en", "xr-gate")
        Kit.open(f, "en").use { d ->
            val started = d.main { it.editorStarted }
            Results.put("editorStarted", started)
            assertEquals("the editor starts exactly when the WebView passes the gate", g.canOpenEditor, started)
            if (g.canOpenEditor) {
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
                assertNull("the gate holds the editor before the engine (and its WebView) exists", d.main { it.engine })
                assertTrue("the update screen names the installed WebView version", Kit.onScreen(s.versionName))
                assertTrue("the update screen names the minimum (the gate's screen)", Kit.onScreen("${WebViewGate.MIN_MAJOR} or later"))
                Results.put("updateScreen", true)
            }
        }
    }
}
