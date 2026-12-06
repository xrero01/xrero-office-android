package com.xrero.office.bridge

import com.xrero.office.editor.OfficeKind
import com.xrero.office.webview.WebViewGate
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The engine host's pure parts (M1): routes, MIME types, the binary message format, version and kind rules. */
class BridgeUnitTest {

    @Test
    fun routesMapLikeIosWebResources() {
        assertEquals("web/editors/web-apps/apps/api/documents/xr-editor.html",
            Routes.assetFor("editors/web-apps/apps/api/documents/xr-editor.html"))
        assertEquals("web/fonts-gen/fonts/012", Routes.assetFor("fonts/012"))
        assertEquals("web/fonts-gen/AllFonts.js", Routes.assetFor("editors/sdkjs/common/AllFonts.js"))
        assertEquals("web/fonts-gen/images/fonts_thumbnail@2x.png", Routes.assetFor("__fontsprite/@2x"))
        assertEquals("web/fonts-gen/images/fonts_thumbnail_ea@1.5x.png", Routes.assetFor("__fontsprite/_ea@1.5x"))
        assertEquals("web/fonts-gen/images/fonts_thumbnail.png", Routes.assetFor("__fontsprite/"))
        // the scale is filtered to its own characters, as on iOS: no '/' gets through it (a missing file, a 404)
        assertEquals("web/fonts-gen/images/fonts_thumbnail.....png", Routes.assetFor("__fontsprite/../../"))
        assertEquals("web/x2t/x2t.wasm", Routes.assetFor("x2t/./x2t.wasm"))
    }

    @Test
    fun routesNeverLeaveTheWebFolder() {
        assertNull(Routes.assetFor("../secret"))
        assertNull(Routes.assetFor("editors/../../shared_prefs/x.xml"))
        assertNull(Routes.assetFor("fonts/.."))
        assertNull(Routes.assetFor(""))
        assertNull(Routes.assetFor("a\\..\\b"))
    }

    @Test
    fun mimeTypesFollowTheIosTable() {
        assertEquals("application/wasm", Routes.mime("x2t/x2t.wasm"))
        assertEquals("text/javascript; charset=utf-8", Routes.mime("sdk-all-min.js"))
        assertEquals("text/html; charset=utf-8", Routes.mime("index.html"))
        assertEquals("text/css; charset=utf-8", Routes.mime("app.css"))
        assertEquals("image/png", Routes.mime("fonts_thumbnail@2x.png"))
        assertEquals("font/ttf", Routes.mime("Cairo.TTF"))
        assertEquals("application/octet-stream", Routes.mime("fonts/012"))
        assertEquals("application/octet-stream", Routes.mime("Editor.bin"))
    }

    @Test
    fun binaryMessageRoundTrip() {
        val payload = ByteArray(70_000) { (it * 31).toByte() }
        val header = """{"cmd":"save","id":7,"size":70000,"name":"تقرير.docx"}"""
        val env = Envelope.parse(Envelope.build(header, payload))!!
        assertEquals(header, env.header)
        assertArrayEquals(payload, env.payload)
        assertNull(Envelope.parse(byteArrayOf(1, 2, 3)))
        assertNull(Envelope.parse("XRB1".toByteArray() + byteArrayOf(0, 0, 1, 0)))   // header longer than the message
        assertArrayEquals(byteArrayOf(1, 2, 3, 4), Envelope.join(listOf(byteArrayOf(1), byteArrayOf(2, 3), byteArrayOf(4))))
    }

    @Test
    fun webViewMajorVersion() {
        assertEquals(74, WebViewSupport.majorOf("74.0.3729.185"))
        assertEquals(136, WebViewSupport.majorOf(" 136.0.7103.125 "))
        assertEquals(0, WebViewSupport.majorOf(""))
        assertEquals(0, WebViewSupport.majorOf("dev"))
    }

    /** One gate, one minimum: the engine's own check and its fallback screen follow the WebView gate exactly. */
    @Test
    fun theEngineFollowsTheWebViewGate() {
        assertEquals(WebViewGate.MIN_MAJOR, WebViewSupport.MIN_MAJOR)
        fun support(pkg: String, version: String, features: Boolean = true) = WebViewSupport(
            pkg, version, WebViewSupport.majorOf(version), messageListener = features, documentStartScript = features, arrayBuffer = true,
        )
        val below = "${WebViewGate.MIN_MAJOR - 1}.0.5195.136"
        val at = "${WebViewGate.MIN_MAJOR}.0.5195.136"
        assertFalse(support(WebViewGate.PLAY_WEBVIEW, below).usable)
        assertTrue(support(WebViewGate.PLAY_WEBVIEW, at).usable)
        // what the gate's screen shows when the engine still refuses the WebView after the gate passed
        val old = support(WebViewGate.PLAY_WEBVIEW, "74.0.3729.185", features = false).gateStatus()
        assertEquals(WebViewGate.Verdict.TOO_OLD, old.verdict)
        assertEquals("74.0.3729.185", old.versionName)
        assertEquals(WebViewGate.PLAY_WEBVIEW, old.packageName)
        assertEquals(WebViewGate.Verdict.UNAVAILABLE, support("", "").gateStatus().verdict)
        assertEquals(WebViewGate.Verdict.TOO_OLD, support(WebViewGate.PLAY_WEBVIEW, at, features = false).gateStatus().verdict)
        for (v in listOf(below, at, "74.0.3729.185", "136.0.7103.125")) {
            val s = support(WebViewGate.PLAY_WEBVIEW, v)
            assertEquals(v, s.usable, s.gateStatus().canOpenEditor)
        }
    }

    @Test
    fun officeKindsAreTheIosFour() {
        assertEquals(OfficeKind.WORD, OfficeKind.ofName("Report.DOCX"))
        assertEquals(OfficeKind.CELL, OfficeKind.ofName("budget.xlsx"))
        assertEquals(OfficeKind.SLIDE, OfficeKind.ofName("a.b.pptx"))
        assertEquals(OfficeKind.PDF, OfficeKind.ofName("form.pdf"))
        assertNull(OfficeKind.ofName("old.doc"))
        assertNull(OfficeKind.ofName("noext"))
        assertEquals("word", OfficeKind.WORD.doctype)
    }
}
