package com.xrero.office.bridge

import android.content.Context
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.xrero.office.webview.WebViewGate

/**
 * What the editor needs from Android System WebView (plan 2.3 "feature checks at start"), checked before an editor
 * opens. Without it the editor screen shows "Update Android System WebView" instead of a broken page.
 *
 * Required: WEB_MESSAGE_LISTENER (the bridge, [HostBridge]) and DOCUMENT_START_SCRIPT (xr-bridge-android.js and
 * xr-host.js in every frame before the editors' own scripts), and a Chromium new enough for the 21.0 editors
 * ([MIN_MAJOR]). WEB_MESSAGE_ARRAY_BUFFER is optional: without it saved bytes travel as base64 chunks (slower).
 */
data class WebViewSupport(
    val packageName: String,
    val versionName: String,
    val major: Int,
    val messageListener: Boolean,
    val documentStartScript: Boolean,
    val arrayBuffer: Boolean,
) {
    /** The editor can run here. */
    val usable: Boolean get() = messageListener && documentStartScript && major >= MIN_MAJOR

    /**
     * What the gate's screen shows when the engine finds the WebView unusable after the gate passed (it changed in
     * between): the same decision as [WebViewGate.evaluate], from what the engine saw.
     */
    fun gateStatus(): WebViewGate.Status =
        WebViewGate.evaluate(packageName.ifEmpty { null }, versionName.ifEmpty { null }, enabled = true) {
            messageListener && documentStartScript
        }

    fun describe(): String =
        "WebView ${packageName.ifEmpty { "?" }} ${versionName.ifEmpty { "?" }} (major $major, minimum $MIN_MAJOR): " +
            "WEB_MESSAGE_LISTENER=$messageListener DOCUMENT_START_SCRIPT=$documentStartScript " +
            "WEB_MESSAGE_ARRAY_BUFFER=$arrayBuffer -> ${if (usable) "usable" else "too old"}"

    companion object {
        /**
         * The oldest Chromium the 21.0 editors run on: ONE value, the gate's ([WebViewGate.MIN_MAJOR]), which CI measures
         * on every run from what the shipped web layer uses (.github/workflows/webview-gate.yml,
         * docs/webview/webview-minimum.json; CSS :has() in xr-host.js needs 105). The editor activity checks the
         * WebView with [WebViewGate] before it creates the engine; [usable] is the engine's own second look.
         */
        const val MIN_MAJOR = WebViewGate.MIN_MAJOR

        fun check(context: Context): WebViewSupport {
            val pkg = WebViewCompat.getCurrentWebViewPackage(context)
            val version = pkg?.versionName.orEmpty()
            return WebViewSupport(
                packageName = pkg?.packageName.orEmpty(),
                versionName = version,
                major = majorOf(version),
                messageListener = WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER),
                documentStartScript = WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT),
                arrayBuffer = WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_ARRAY_BUFFER),
            )
        }

        /** "136.0.7103.125" -> 136; anything unreadable -> 0 (= too old). */
        fun majorOf(versionName: String): Int = versionName.trim().substringBefore('.').toIntOrNull() ?: 0
    }
}
