package com.xrero.office.editor.chrome.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.xrero.office.editor.chrome.R

/**
 * The document ended the editor's renderer twice within a minute (engine "too-large", iOS EditorTooLargeView): say so
 * plainly and offer the two ways out instead of a blank editor or a reload loop. Covers the whole editor screen.
 */
@Composable
internal fun TooLargeScreen(onShare: () -> Unit, onBack: () -> Unit) {
    Surface(color = MaterialTheme.colorScheme.surface, modifier = Modifier.fillMaxSize().testTag("xr-too-large")) {
        Column(
            Modifier.fillMaxSize().safeDrawingPadding().padding(24.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Icon(Icons.Rounded.Warning, null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(48.dp))
            Spacer(Modifier.size(16.dp))
            Text(
                stringResource(R.string.xrc_too_large_title), style = MaterialTheme.typography.titleLarge,
                textAlign = TextAlign.Center, modifier = Modifier.widthIn(max = 480.dp).semantics { heading() },
            )
            Spacer(Modifier.size(8.dp))
            Text(
                stringResource(R.string.xrc_too_large_text), style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center,
                modifier = Modifier.widthIn(max = 480.dp),
            )
            Spacer(Modifier.size(24.dp))
            Button(
                onClick = onShare, shape = RoundedCornerShape(12.dp),
                modifier = Modifier.widthIn(max = 400.dp).fillMaxWidth().heightIn(min = 52.dp).testTag("xr-recovery-share"),
            ) {
                Icon(ChromeIcons.Share, null)
                Text(stringResource(R.string.xrc_share_plain), modifier = Modifier.padding(start = 8.dp))
            }
            Spacer(Modifier.size(12.dp))
            OutlinedButton(
                onClick = onBack, shape = RoundedCornerShape(12.dp),
                modifier = Modifier.widthIn(max = 400.dp).fillMaxWidth().heightIn(min = 52.dp).testTag("xr-recovery-back"),
            ) { Text(stringResource(R.string.xrc_back_to_documents)) }
        }
    }
}
