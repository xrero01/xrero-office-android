package com.xrero.office.webview

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.xrero.office.R

/** Test tags of [WebViewUpdateScreen] (instrumented tests and the QA control matrix). */
object WebViewGateTags {
    const val SCREEN = "xr-webview-gate"
    const val TITLE = "xr-webview-gate-title"
    const val BODY = "xr-webview-gate-body"
    /** = the QA control editor_lifecycle.webview_update (docs/qa/controls.json "tag", kind button) */
    const val UPDATE = "xr-webview-update"
    const val BACK = "xr-webview-gate-back"
}

/**
 * Shown in place of the editor when Android System WebView cannot run it ([WebViewGate.holdEditor]): what is wrong,
 * one button to the WebView's Google Play page, and the way back. English and Arabic (values / values-ar
 * strings_webview.xml); the layout mirrors with the interface language.
 */
@Composable
fun WebViewUpdateScreen(status: WebViewGate.Status, onUpdate: () -> Unit, onBack: () -> Unit) {
    val missing = status.verdict == WebViewGate.Verdict.UNAVAILABLE
    // version numbers stay in Latin digits in both languages (the version string itself is Latin)
    val minimum = WebViewGate.MIN_MAJOR.toString()
    val title = stringResource(if (missing) R.string.xr_webview_title_missing else R.string.xr_webview_title_old)
    val body = if (missing) {
        stringResource(R.string.xr_webview_body_missing)
    } else {
        stringResource(R.string.xr_webview_body_old, status.versionName?.ifBlank { null } ?: "?", minimum)
    }
    BoxWithConstraints(
        Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .testTag(WebViewGateTags.SCREEN),
    ) {
        // centred, and scrollable when large text does not fit (font scale 200 %, small phones, landscape)
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .heightIn(min = maxHeight)
                .padding(24.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                title,
                style = MaterialTheme.typography.headlineSmall,
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.Center,
                modifier = Modifier.widthIn(max = 480.dp).semantics { heading() }.testTag(WebViewGateTags.TITLE),
            )
            Spacer(Modifier.height(12.dp))
            Text(
                body,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier.widthIn(max = 480.dp).testTag(WebViewGateTags.BODY),
            )
            Spacer(Modifier.height(24.dp))
            Button(onClick = onUpdate, modifier = Modifier.heightIn(min = 48.dp).testTag(WebViewGateTags.UPDATE)) {
                Text(stringResource(if (missing) R.string.xr_webview_open_play else R.string.xr_webview_update))
            }
            Spacer(Modifier.height(8.dp))
            TextButton(onClick = onBack, modifier = Modifier.heightIn(min = 48.dp).testTag(WebViewGateTags.BACK)) {
                Text(stringResource(R.string.xr_webview_back))
            }
        }
    }
}
