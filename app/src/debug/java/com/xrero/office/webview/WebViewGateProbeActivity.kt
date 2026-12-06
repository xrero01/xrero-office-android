package com.xrero.office.webview

import android.content.Context
import android.content.res.Configuration
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import com.xrero.office.design.XreroTheme
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger

/**
 * Debug builds only: stands in for the editor activity in the WebView gate's instrumented tests. Its onCreate is
 * shaped like the real one (feat/engine EditorActivity) with the ONE wiring line first; past the gate it shows a
 * marker where the editor would be and counts how often that happened - an editor "opened" below the minimum is a
 * failure.
 */
class WebViewGateProbeActivity : ComponentActivity() {

    override fun attachBaseContext(newBase: Context) {
        val l = locale
        if (l == null) return super.attachBaseContext(newBase)
        val c = Configuration(newBase.resources.configuration)
        c.setLocale(l)
        c.setLayoutDirection(l)
        super.attachBaseContext(newBase.createConfigurationContext(c))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        // <- the line the editor activity gets; the frame stands in for what wraps the editor (feat/ui's account wall)
        if (WebViewGate.holdEditor(this, frame = { content -> Box(Modifier.testTag(FRAME_TAG)) { content() } })) return
        editorOpens.incrementAndGet()
        setContent {
            XreroTheme {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text("editor", Modifier.testTag(EDITOR_TAG))
                }
            }
        }
    }

    companion object {
        const val EDITOR_TAG = "xr-gate-probe-editor"

        /** around the update screen: holdEditor's frame is used */
        const val FRAME_TAG = "xr-gate-probe-frame"

        /** how often the probe got past the gate (an editor would have been created) */
        val editorOpens = AtomicInteger()

        /** the interface language for the next launch (null = the device's); tests set it for the Arabic screen */
        @Volatile
        var locale: Locale? = null
    }
}
