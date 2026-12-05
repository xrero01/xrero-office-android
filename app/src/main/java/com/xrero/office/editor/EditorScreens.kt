package com.xrero.office.editor

import android.view.ViewGroup
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.xrero.office.R
import kotlinx.coroutines.delay

/**
 * The editor screen of the M1 spike: the engine's WebView between the system bars and the keyboard
 * (WindowInsets.safeDrawing: the page shrinks above the IME), the recovery notice, and the two screens that replace
 * the editor - "Update Android System WebView" and "too large" (iOS EditorRecovery.swift copy).
 */
@Composable
internal fun EditorScreen(
    engine: EditorEngine,
    started: Boolean,
    onBack: () -> Unit,
    onShare: () -> Unit,
    onUpdateWebView: () -> Unit,
) {
    val tooLarge = engine.tooLarge.value
    val notice = engine.notice.value
    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        when {
            !started -> UpdateWebViewScreen(engine.support.versionName.ifEmpty { "?" }, onUpdateWebView, onBack)
            tooLarge -> TooLargeScreen(engine.document.uri != null, onShare, onBack)
            else -> AndroidView(
                factory = {
                    (engine.container.parent as? ViewGroup)?.removeView(engine.container)
                    engine.container
                },
                modifier = Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).testTag("xr-editor"),
            )
        }
        if (notice != null && !tooLarge && started) {
            RecoveredNotice(
                notice.edited,
                Modifier.align(Alignment.TopCenter).windowInsetsPadding(WindowInsets.safeDrawing).padding(top = 8.dp),
            )
        }
    }
    // shown for 3 s; a newer notice restarts the time (iOS editorRecovery)
    LaunchedEffect(notice) {
        if (notice != null) {
            delay(3_000)
            if (engine.notice.value == notice) engine.notice.value = null
        }
    }
}

@Composable
private fun RecoveredNotice(edited: Boolean, modifier: Modifier) {
    val text = stringResource(R.string.xr_editor_recovered) +
        if (edited) " " + stringResource(R.string.xr_editor_recovered_edited) else ""
    Surface(
        modifier = modifier.padding(horizontal = 16.dp).widthIn(max = 560.dp).testTag("xr-recovered"),
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        tonalElevation = 3.dp,
        shadowElevation = 6.dp,
    ) {
        Text(
            text,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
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

@Composable
private fun UpdateWebViewScreen(version: String, onUpdate: () -> Unit, onBack: () -> Unit) {
    MessageScreen(
        title = stringResource(R.string.xr_editor_webview_title),
        body = stringResource(R.string.xr_editor_webview_body, version),
        tag = "xr-webview-update",
        primary = stringResource(R.string.xr_editor_webview_update) to onUpdate,
        back = stringResource(R.string.xr_editor_back) to onBack,
    )
}

@Composable
private fun TooLargeScreen(canShare: Boolean, onShare: () -> Unit, onBack: () -> Unit) {
    MessageScreen(
        title = stringResource(R.string.xr_editor_too_large_title),
        body = stringResource(R.string.xr_editor_too_large_body),
        tag = "xr-too-large",
        primary = if (canShare) stringResource(R.string.xr_editor_share) to onShare else null,
        back = stringResource(R.string.xr_editor_back) to onBack,
    )
}
