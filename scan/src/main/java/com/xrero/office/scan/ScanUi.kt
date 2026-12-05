package com.xrero.office.scan

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.size
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.StateFlow

/** Test tags (iOS accessibility identifiers: xr-home-scan, xr-scan-unavailable, xr-scan-failed). */
object ScanTags {
    const val HOME_ENTRY = "xr-home-scan"
    const val ALERT_UNAVAILABLE = "xr-scan-unavailable"
    const val ALERT_FAILED = "xr-scan-failed"
    const val ALERT_OK = "xr-scan-alert-ok"
    const val SAVING = "xr-scan-saving"
}

/**
 * Scan's account wall, following the app's one signed-in flag (the files layer's `AccountGate.signedIn`): a scan asked
 * for behind the wall starts after sign-in, and sign-out drops it (see [ScanWall]). Pass it to [rememberScanController].
 */
@Composable
fun rememberScanWall(signedIn: StateFlow<Boolean>): ScanWall {
    val wall = remember(signedIn) { ScanWall(signedIn.value) }
    LaunchedEffect(wall) { wall.follow(signedIn) }
    return wall
}

/**
 * The Scan to PDF controller for this screen. Keep it high in the tree (above the account wall / Home switch), so a
 * scan started from a shortcut behind the wall still has its scanner launcher after sign-in.
 *
 * @param gate the account wall (runs the scan now, or after sign-in): [rememberScanWall] over the files layer's flag
 * @param editor opens the saved PDF in the PDF editor (files layer: `XreroFiles.openOwn`)
 * @param engine the scanner; the build's own by default (none unless built with -Pxr.scan.mlkit=true)
 * @param documents where scans are saved; [ScanStorage.sink] by default (the files layer's folder once installed)
 */
@Composable
fun rememberScanController(
    gate: AccountGate,
    editor: EditorLauncher,
    engine: ScanEngine = remember { ScanFeature.engine() },
    documents: DocumentsSink? = null,
): ScanController {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val saver = remember(context, documents) {
        if (documents == null) ScanSaver(context) else ScanSaver(context, documents)
    }
    val controller = remember(engine, saver, scope) {
        ScanController(engine, gate, editor, save = saver::save, discard = saver::discardSources, scope = scope)
    }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) {
        controller.onResult(it)
    }
    val prefix = stringResource(R.string.xr_scan_file_prefix)
    SideEffect {
        controller.gate = gate
        controller.editor = editor
        controller.activity = { context.findActivity() }
        controller.launchScanner = { launcher.launch(it) }
        controller.filePrefix = { prefix }
    }
    return controller
}

/**
 * Home's "Scan to PDF" row (iOS HomeScene open section: doc.viewfinder, teal). Shows nothing when the build ships no
 * scanner - never a dead button.
 */
@Composable
fun ScanHomeEntry(controller: ScanController, modifier: Modifier = Modifier) {
    if (!controller.available) return
    val hint = stringResource(R.string.xr_scan_row_hint)
    val savingLabel = stringResource(R.string.xr_scan_saving)
    ListItem(
        headlineContent = { Text(stringResource(R.string.xr_scan_row_title)) },
        supportingContent = { Text(stringResource(R.string.xr_scan_row_detail)) },
        leadingContent = {
            Icon(
                painter = painterResource(R.drawable.xr_scan_ic_scan),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
            )
        },
        trailingContent = if (controller.saving) {
            {
                CircularProgressIndicator(
                    modifier = Modifier
                        .size(20.dp)
                        .testTag(ScanTags.SAVING)
                        .semantics { contentDescription = savingLabel },
                    strokeWidth = 2.dp,
                )
            }
        } else {
            null
        },
        modifier = modifier
            .clickable(enabled = !controller.saving, onClickLabel = hint, role = Role.Button) { controller.start() }
            .testTag(ScanTags.HOME_ENTRY),
    )
}

/** The honest alerts: scanning is not available on this device, or the scan could not be saved. */
@Composable
fun ScanAlerts(controller: ScanController) {
    val alert = controller.alert ?: return
    val tag: String
    val title: String
    val message: String
    when (alert) {
        ScanAlert.Unavailable -> {
            tag = ScanTags.ALERT_UNAVAILABLE
            title = stringResource(R.string.xr_scan_unavailable_title)
            message = stringResource(R.string.xr_scan_unavailable_message)
        }
        ScanAlert.Failed -> {
            tag = ScanTags.ALERT_FAILED
            title = stringResource(R.string.xr_scan_failed_title)
            message = stringResource(R.string.xr_scan_failed_message)
        }
    }
    AlertDialog(
        onDismissRequest = controller::dismissAlert,
        confirmButton = {
            TextButton(onClick = controller::dismissAlert, modifier = Modifier.testTag(ScanTags.ALERT_OK)) {
                Text(stringResource(R.string.xr_scan_ok))
            }
        },
        title = { Text(title) },
        text = { Text(message) },
        modifier = Modifier.testTag(tag),
    )
}

internal tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
