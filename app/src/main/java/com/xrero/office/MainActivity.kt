package com.xrero.office

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.Composable
import com.xrero.office.design.XreroTheme
import com.xrero.office.editor.AppEditorLauncher
import com.xrero.office.editor.EditorWarmup
import com.xrero.office.files.DocumentLauncher
import com.xrero.office.files.XreroFiles
import com.xrero.office.home.EditorRequest
import com.xrero.office.home.FileKind
import com.xrero.office.home.OpenOrigin
import com.xrero.office.scan.ScanAlerts
import com.xrero.office.scan.ScanController
import com.xrero.office.scan.ScanFeature
import com.xrero.office.scan.ScanHomeEntry
import com.xrero.office.scan.rememberScanController
import com.xrero.office.scan.rememberScanWall
import com.xrero.office.settings.AppInfo
import com.xrero.office.settings.AppLanguage
import com.xrero.office.settings.LanguageChoice
import com.xrero.office.shell.AppServices
import com.xrero.office.shell.XreroOfficeApp
import com.xrero.office.testsession.TestSession
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * The launcher activity: the account wall while no account is stored (plan 8, REQUIRED), else Home - the `:ui`
 * module's XreroOfficeApp. Edge-to-edge (cannot be turned off on API 36), predictive back (the manifest's
 * enableOnBackInvokedCallback), the per-app language (attachBaseContext below Android 13).
 *
 * While Home is on screen (started) it opens what waited behind the wall: the files layer's request (Open with /
 * Share from another app) and a Home screen shortcut's new file - each only while an account is signed in.
 *
 * Debug builds only: a launch with `--ez XR_TEST_SESSION true` starts the local test session (TestSession, compiled
 * out of release builds) - signed in without any xrero.com account.
 *
 * While it is on screen (the wall or Home) a Word editor page is pre-warmed behind it when the device can spare the
 * memory (EditorWarmup, finding F-014): the next Word document opened from here takes that page over.
 */
class MainActivity : ComponentActivity() {

    private var startedScope: CoroutineScope? = null
    private var shownLanguage = ""

    /** The files layer's requests open in the editor while Home is up (XreroFiles holds them behind the wall). */
    private val documents = DocumentLauncher { request -> AppEditorLauncher.openRequest(this, request, services(this)) }

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(AppLanguage.wrap(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge() // edge-to-edge cannot be turned off on API 36 (plan section 2.3)
        super.onCreate(savedInstanceState)
        val services = services(this)
        if (savedInstanceState == null) startTestSession(services, intent)
        shownLanguage = resources.configuration.locales[0].language
        val language = AppLanguage.controller(this)
        setContent {
            // Scan to PDF (docs/scan/DATA-SAFETY-SCAN.md section 4): only in a build made with -Pxr.scan.mlkit=true
            // (owner decision and the Data safety update first). The default build has no scanner, no controller and no
            // Home row. The controller sits above the wall / Home switch, so a scan asked for behind the wall still has
            // its scanner launcher after sign-in.
            val scan = if (ScanFeature.mlKitShipped) rememberAppScan(services) else null
            XreroOfficeApp(services, language, homeOpenExtra = scan?.let { c -> @Composable { ScanHomeEntry(c) } })
            if (scan != null) XreroTheme { ScanAlerts(scan) }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        startTestSession(services(this), intent)
    }

    override fun onStart() {
        super.onStart()
        // Android 10-12: the language was changed in an editor meanwhile (Android 13+ re-creates every activity itself)
        if (Build.VERSION.SDK_INT < 33) {
            val choice = AppLanguage.current(this)
            if (choice != LanguageChoice.SYSTEM && choice.tag != shownLanguage) {
                recreate()
                return
            }
        }
        val services = services(this)
        XreroFiles.attachLauncher(documents)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        startedScope = scope
        scope.launch {
            combine(services.account.signedIn, ShortcutRouter.pending) { signedIn, kind -> if (signedIn) kind else null }
                .collect { kind -> if (kind != null && ShortcutRouter.take(kind)) newFile(scope, services, kind) }
        }
    }

    override fun onResume() {
        super.onResume()
        EditorWarmup.schedule(this)
    }

    override fun onPause() {
        EditorWarmup.unschedule()
        super.onPause()
    }

    override fun onDestroy() {
        EditorWarmup.hostGone(this)
        super.onDestroy()
    }

    override fun onStop() {
        startedScope?.cancel()
        startedScope = null
        XreroFiles.detachLauncher(documents)
        super.onStop()
    }

    /** A shortcut's new file: made and opened exactly like a tap on Home's create tile (a blank in the app language). */
    private fun newFile(scope: CoroutineScope, services: AppServices, kind: FileKind) {
        val arabic = resources.configuration.locales[0].language == "ar"
        val base = getString(kind.nameRes)
        scope.launch {
            val f = services.files.createBlank(kind, arabic, base)
            if (f == null) {
                Toast.makeText(this@MainActivity, com.xrero.office.ui.R.string.xr_file_create_failed, Toast.LENGTH_LONG).show()
                return@launch
            }
            services.files.touch(f)
            services.editor.open(
                this@MainActivity,
                EditorRequest(f.uri, f.name, f.kind, OpenOrigin.NEW_BLANK, readingView = false, arabic = arabic),
            )
        }
    }

    /** Scan's wall follows the account; the saved PDF opens through the files layer (behind the wall, listed in Recent). */
    @Composable
    private fun rememberAppScan(services: AppServices): ScanController = rememberScanController(
        gate = rememberScanWall(services.account.signedIn),
        editor = { pdf -> XreroFiles.openOwn(this, pdf) },
    )

    private fun startTestSession(services: AppServices, intent: Intent?) {
        val test = TestSession.fromIntent(intent) ?: return
        services.account.startLocalSession(test.name, test.email)
    }

    companion object {
        @Volatile
        private var shared: AppServices? = null

        /** The app's one set of services (account, Recent, settings, editor launcher). */
        fun services(context: Context): AppServices = shared ?: synchronized(this) {
            shared ?: AppServices.create(
                context,
                AppEditorLauncher,
                AppInfo(BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE.toLong()),
            ).also { shared = it }
        }
    }
}
