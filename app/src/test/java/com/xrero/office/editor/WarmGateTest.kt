package com.xrero.office.editor

import com.xrero.office.bridge.WebViewSupport
import com.xrero.office.webview.WebViewGate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * F-014 round 2 + the WebView gate: the pre-warmed Word page (EditorWarmup) asks the editor's gate first and the
 * engine's own WebView check - which loads the WebView - only when the gate passed (warmWebViewBlocked).
 * The device half (the real EditorWarmup.blocked with a scripted gate) is EngineSpikeTest#o.
 */
class WarmGateTest {
    private fun gate(verdict: WebViewGate.Verdict, reason: String, retry: Long? = null) =
        WebViewGate.Status(verdict, WebViewGate.PLAY_WEBVIEW, "136.0.7103.125", 136, reason, retry)

    private fun support(usable: Boolean) = WebViewSupport(
        WebViewGate.PLAY_WEBVIEW, "136.0.7103.125", 136, messageListener = usable, documentStartScript = usable, arrayBuffer = true,
    )

    @Test
    fun aWebViewTheGateHoldsIsNeverLoadedForTheWarmPage() {
        val held = listOf(
            gate(WebViewGate.Verdict.UNAVAILABLE, "WebView just changed, loading it in a moment", WebViewGate.SETTLE_MS),
            gate(WebViewGate.Verdict.TOO_OLD, "older than ${WebViewGate.MIN_MAJOR}"),
            gate(WebViewGate.Verdict.UNAVAILABLE, "turned off"),
        )
        for (g in held) {
            var asked = 0
            val why = warmWebViewBlocked(g) { asked++; support(true) }
            assertEquals("${g.verdict}: the gate's reason", "WebView gate: ${g.verdict} - ${g.reason}", why)
            assertEquals("${g.verdict}: the engine's check (it loads the WebView) is not asked", 0, asked)
        }
    }

    @Test
    fun aWebViewTheGatePassesStillNeedsTheEnginesCheck() {
        var asked = 0
        assertNull(warmWebViewBlocked(gate(WebViewGate.Verdict.READY, "ok")) { asked++; support(true) })
        assertEquals(1, asked)
        val why = warmWebViewBlocked(gate(WebViewGate.Verdict.READY, "ok")) { support(false) }
        assertTrue(why, why == "this WebView cannot run the editor")
    }
}
