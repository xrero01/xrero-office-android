package com.xrero.office.editor.chrome.ui

import android.provider.Settings
import android.view.accessibility.AccessibilityManager
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xrero.office.editor.chrome.R
import com.xrero.office.editor.chrome.bridge.EditorState
import kotlinx.coroutines.delay

/**
 * The reading view's floating page capsule (iOS ReadingView `PageCapsule`, plan S2): "3 / 12" at the bottom of the
 * page. It shows once the editor has told its page count (never a made-up "1 / 1" while Word paginates), while a
 * finger moves the page and when the page or the count changes, and fades 1.5 s after - at once with animations off,
 * never with TalkBack on (so it stays reachable). A tap opens Go to page. Digits are never mirrored.
 */
@Composable
internal fun PageCapsule(state: EditorState, onTap: () -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val talkBack = remember {
        (context.getSystemService(android.content.Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager)?.isTouchExplorationEnabled == true
    }
    val animate = remember {
        runCatching { Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) }.getOrDefault(1f) > 0f
    }
    var visible by remember { mutableStateOf(true) }
    LaunchedEffect(state.page, state.pages, state.moving) {
        visible = true
        if (!state.moving && !talkBack) {
            delay(1500)
            visible = false
        }
    }
    val known = state.pages > 0
    val n = maxOf(state.pages, 1)
    val p = (state.page + 1).coerceIn(1, n)
    val label = stringResource(R.string.xrc_page_of, p.toString(), n.toString())
    val hint = stringResource(R.string.xrc_go_to_page)
    AnimatedVisibility(
        visible = visible && known,
        enter = if (animate) fadeIn(tween(200)) else fadeIn(tween(0)),
        exit = if (animate) fadeOut(tween(300)) else fadeOut(tween(0)),
        modifier = modifier,
    ) {
        Box(
            Modifier
                .widthIn(min = 48.dp)
                .heightIn(min = 48.dp)
                .clickable(role = Role.Button, onClickLabel = hint, onClick = onTap)
                .semantics { contentDescription = label }
                .testTag("xr-read-page"),
            contentAlignment = Alignment.Center,
        ) {
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant),
                shadowElevation = 3.dp,
            ) {
                ForceLtr {
                    Text(
                        "$p / $n",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp),
                    )
                }
            }
        }
    }
}
