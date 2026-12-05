package com.xrero.office

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.xrero.office.editor.StubEditorLauncher
import com.xrero.office.settings.AppInfo
import com.xrero.office.settings.AppLanguage
import com.xrero.office.shell.AppServices
import com.xrero.office.shell.XreroOfficeApp
import com.xrero.office.testsession.TestSession

/**
 * The launcher activity: the account wall while no account is stored (plan 8, REQUIRED), else Home - the `:ui`
 * module's XreroOfficeApp. Edge-to-edge (cannot be turned off on API 36), predictive back (the manifest's
 * enableOnBackInvokedCallback), the per-app language (attachBaseContext below Android 13).
 *
 * Debug builds only: a launch with `--ez XR_TEST_SESSION true` starts the local test session (TestSession, compiled
 * out of release builds) - signed in without any xrero.com account.
 */
class MainActivity : ComponentActivity() {

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(AppLanguage.wrap(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge() // edge-to-edge cannot be turned off on API 36 (plan section 2.3)
        super.onCreate(savedInstanceState)
        val services = services(this)
        if (savedInstanceState == null) startTestSession(services, intent)
        val language = AppLanguage.controller(this)
        setContent {
            XreroOfficeApp(services, language)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        startTestSession(services(this), intent)
    }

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
                StubEditorLauncher,
                AppInfo(BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE.toLong()),
            ).also { shared = it }
        }
    }
}
