package com.xrero.office.webview

import com.xrero.office.webview.WebViewGate.Verdict
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The WebView gate's decision, store links, re-check controller, EN/AR copy and the measured minimum (JVM only). */
class WebViewGateTest {

    private val modern = "136.0.7103.125"

    private fun eval(pkg: String?, version: String?, enabled: Boolean = true, features: Boolean? = true): Pair<WebViewGate.Status, Int> {
        var asked = 0
        val s = WebViewGate.evaluate(pkg, version, enabled) { asked++; features }
        return s to asked
    }

    @Test
    fun majorOfReadsTheChromiumMajor() {
        assertEquals(74, WebViewGate.majorOf("74.0.3729.185"))
        assertEquals(136, WebViewGate.majorOf(" 136.0.7103.125 "))
        assertEquals(105, WebViewGate.majorOf("105"))
        assertEquals(0, WebViewGate.majorOf(""))
        assertEquals(0, WebViewGate.majorOf("dev"))
        assertEquals(0, WebViewGate.majorOf(null))
    }

    @Test
    fun noWebViewProviderIsUnavailable() {
        for (pkg in listOf(null, "", "  ")) {
            val (s, asked) = eval(pkg, null)
            assertEquals(Verdict.UNAVAILABLE, s.verdict)
            assertFalse(s.canOpenEditor)
            assertEquals("no provider: the WebView must not be loaded", 0, asked)
        }
    }

    @Test
    fun turnedOffProviderIsUnavailable() {
        val (s, asked) = eval(WebViewGate.PLAY_WEBVIEW, modern, enabled = false)
        assertEquals(Verdict.UNAVAILABLE, s.verdict)
        assertEquals(0, asked)
    }

    @Test
    fun olderThanTheMinimumIsTooOldAndNeverLoadsTheWebView() {
        // the API 29 emulator image's stock WebView, the version just below the minimum, an unreadable version
        for (v in listOf("74.0.3729.185", "${WebViewGate.MIN_MAJOR - 1}.0.4577.82", "unknown")) {
            val (s, asked) = eval(WebViewGate.PLAY_WEBVIEW, v)
            assertEquals(v, Verdict.TOO_OLD, s.verdict)
            assertFalse(s.canOpenEditor)
            // asking for features would load the old WebView into the process (and pin its version there)
            assertEquals("$v: features must not be asked below the minimum", 0, asked)
        }
    }

    @Test
    fun theMinimumAndNewerOpenTheEditorWhenTheBridgeFeaturesAreThere() {
        for (v in listOf("${WebViewGate.MIN_MAJOR}.0.0.0", modern)) {
            val (s, asked) = eval(WebViewGate.PLAY_WEBVIEW, v)
            assertEquals(v, Verdict.READY, s.verdict)
            assertTrue(s.canOpenEditor)
            assertEquals(1, asked)
        }
        assertEquals(Verdict.TOO_OLD, eval(WebViewGate.PLAY_WEBVIEW, modern, features = false).first.verdict)
        // the provider failed to load (being updated, broken install): no editor, re-checked later
        assertEquals(Verdict.UNAVAILABLE, eval(WebViewGate.PLAY_WEBVIEW, modern, features = null).first.verdict)
    }

    @Test
    fun theButtonGoesToThePlayStoreAppThenThePlayWebsite() {
        assertEquals(
            listOf(
                "market://details?id=com.google.android.webview",
                "https://play.google.com/store/apps/details?id=com.google.android.webview",
            ),
            WebViewGate.storeUris("com.google.android.webview"),
        )
        // a beta channel the user chose keeps its own listing; anything else (no provider, an OEM or AOSP WebView
        // that is not on Google Play) is sent to Android System WebView
        assertEquals("com.google.android.webview.beta", WebViewGate.storePackage("com.google.android.webview.beta"))
        for (p in listOf(null, "", "com.android.webview", "com.huawei.webview", "com.example.evil")) {
            assertEquals(p.toString(), WebViewGate.PLAY_WEBVIEW, WebViewGate.storePackage(p))
        }
    }

    @Test
    fun withoutThePlayStoreAppTheWebsiteOpens() {
        val tried = mutableListOf<String>()
        val uris = WebViewGate.storeUris(null)
        assertTrue(WebViewGate.openFirst(uris) { tried += it; it.startsWith("https://") })
        assertEquals(uris, tried)

        tried.clear()
        assertTrue(WebViewGate.openFirst(uris) { tried += it; true })
        assertEquals("the website is not opened when the store app took the link", listOf(uris[0]), tried)

        tried.clear()
        assertFalse(WebViewGate.openFirst(uris) { tried += it; false })
        assertEquals(uris, tried)
    }

    @Test
    fun theGateReportsPassingExactlyOnce() {
        val old = WebViewGate.evaluate(WebViewGate.PLAY_WEBVIEW, "74.0.3729.185", true) { true }
        val ready = WebViewGate.evaluate(WebViewGate.PLAY_WEBVIEW, modern, true) { true }
        var current = old
        var passes = 0
        val g = GateController(check = { current }, onPassed = { passes++ })
        g.recheck()
        g.recheck()
        assertEquals(0, passes)
        assertFalse(g.passed)
        current = ready                       // the user updated the WebView on Google Play and came back
        g.recheck()
        g.recheck()                           // a later resume or timer tick: the editor is opened only once
        assertEquals(1, passes)
        assertTrue(g.passed)
    }

    @Test
    fun aProviderThatJustChangedIsLoadedOnlyOnceItHasSettled() {
        val w = ProviderWatch(1_500)
        // the provider this process finds at start was there before it: load at once (no delay on a normal open)
        assertTrue(w.settled("com.google.android.webview|136.0.7103.125|true", 0))
        assertTrue(w.settled("com.google.android.webview|136.0.7103.125|true", 10))
        // turned off, then on again (or updated) while the screen watched: wait until it stays the same 1.5 s
        assertFalse(w.settled("com.google.android.webview|136.0.7103.125|false", 1_000))  // (off: nothing is loaded anyway)
        assertFalse(w.settled("com.google.android.webview|136.0.7103.125|true", 2_000))
        assertFalse(w.settled("com.google.android.webview|136.0.7103.125|true", 3_000))
        assertTrue(w.settled("com.google.android.webview|136.0.7103.125|true", 3_500))
        assertFalse(w.settled("com.google.android.webview|137.0.1.1|true", 3_600))      // updated again
        assertTrue(w.settled("com.google.android.webview|137.0.1.1|true", 5_100))
    }

    // ---- evidence and copy

    private fun repo(rel: String): File {
        var d: File? = File(System.getProperty("user.dir")!!).absoluteFile
        while (d != null && !File(d, "settings.gradle.kts").isFile) d = d.parentFile
        return File(d ?: error("repository root not found"), rel)
    }

    @Test
    fun theMinimumIsTheOneMeasuredInCi() {
        val json = repo("docs/webview/webview-minimum.json").readText()
        val m = Regex("\"min_major\"\\s*:\\s*(\\d+)").find(json) ?: error("min_major missing in webview-minimum.json")
        assertEquals(
            "WebViewGate.MIN_MAJOR must equal docs/webview/webview-minimum.json (measured by webview-gate.yml)",
            m.groupValues[1].toInt(),
            WebViewGate.MIN_MAJOR,
        )
    }

    private fun strings(rel: String): Map<String, String> =
        Regex("<string name=\"([^\"]+)\"[^>]*>(.*?)</string>", RegexOption.DOT_MATCHES_ALL)
            .findAll(repo(rel).readText()).associate { it.groupValues[1] to it.groupValues[2] }

    @Test
    fun theScreenSpeaksEnglishAndArabic() {
        val en = strings("app/src/main/res/values/strings_webview.xml")
        val ar = strings("app/src/main/res/values-ar/strings_webview.xml")
        assertEquals("every string has its Arabic translation", en.keys, ar.keys)
        val placeholder = Regex("%\\d\\$[sd]")
        for ((k, v) in en) {
            assertEquals("$k: same placeholders", placeholder.findAll(v).map { it.value }.toSet(),
                placeholder.findAll(ar.getValue(k)).map { it.value }.toSet())
        }
        assertEquals("Update Android System WebView", en["xr_webview_title_old"])
        assertTrue(en.getValue("xr_webview_body_old").contains("Xrero Office"))
        for ((k, v) in ar) {
            // an Arabic line that starts with a Latin word would be laid out left-to-right
            val first = v.first { it.isLetter() }
            assertTrue("$k must start with an Arabic letter: $v", first in '؀'..'ۿ')
            assertFalse("$k: no bidi control characters", v.any { it in '‎'..'‏' || it in '‪'..'‮' || it in '⁦'..'⁩' })
        }
        // the Arabic brand in Arabic prose (owner rule)
        for (k in listOf("xr_webview_body_old", "xr_webview_body_missing")) {
            assertTrue("$k uses the Arabic brand", ar.getValue(k).contains("إكسريرو أوفيس"))
        }
    }
}
