package com.xrero.office.editor

import android.view.ViewGroup
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.viewinterop.AndroidView

/**
 * The engine's WebView as the native editor chrome's page area (EditorChrome lays it out between its bars and has
 * already applied every system-bar and IME inset, so it adds no padding of its own). The engine may swap a new
 * WebView into its container after a renderer loss; the container itself stays.
 *
 * "Update Android System WebView" is the WebView gate's screen (com.xrero.office.webview.WebViewUpdateScreen), the
 * only one: the editor activity shows it before the engine exists, and after it when the engine still finds the
 * WebView unusable.
 */
@Composable
internal fun EditorView(engine: EditorEngine, modifier: Modifier) {
    AndroidView(
        factory = {
            (engine.container.parent as? ViewGroup)?.removeView(engine.container)
            engine.container
        },
        modifier = modifier.testTag("xr-editor"),
    )
}
