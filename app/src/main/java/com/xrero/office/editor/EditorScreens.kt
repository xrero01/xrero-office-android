package com.xrero.office.editor

import android.view.ViewGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.xrero.office.R

/**
 * The engine's WebView as the native editor chrome's page area (EditorChrome lays it out between its bars and has
 * already applied every system-bar and IME inset, so it adds no padding of its own). The engine may swap a new
 * WebView into its container after a renderer loss; the container itself stays.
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

@Composable
private fun MessageScreen(
    title: String,
    body: String,
    tag: String,
    primary: Pair<String, () -> Unit>?,
    back: Pair<String, () -> Unit>,
) {
    Column(
        Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).padding(24.dp).testTag(tag),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            title,
            style = MaterialTheme.typography.headlineSmall,
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.Center,
            modifier = Modifier.widthIn(max = 480.dp),
        )
        Spacer(Modifier.height(12.dp))
        Text(
            body,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.widthIn(max = 480.dp),
        )
        Spacer(Modifier.height(24.dp))
        if (primary != null) {
            Button(onClick = primary.second, modifier = Modifier.heightIn(min = 48.dp)) { Text(primary.first) }
            Spacer(Modifier.height(8.dp))
        }
        TextButton(onClick = back.second, modifier = Modifier.heightIn(min = 48.dp)) { Text(back.first) }
    }
}

/** "Update Android System WebView": the editor cannot run on this WebView (WebViewSupport). */
@Composable
internal fun UpdateWebViewScreen(version: String, onUpdate: () -> Unit, onBack: () -> Unit) {
    MessageScreen(
        title = stringResource(R.string.xr_editor_webview_title),
        body = stringResource(R.string.xr_editor_webview_body, version),
        tag = "xr-webview-update",
        primary = stringResource(R.string.xr_editor_webview_update) to onUpdate,
        back = stringResource(R.string.xr_editor_back) to onBack,
    )
}
