package com.xrero.office.testsession

import android.content.Intent
import com.xrero.office.BuildConfig

/**
 * CI RELEASE BUILDS ONLY (`src/ciRelease/`, application id com.xrero.office.ci, never uploaded): the CI test session,
 * the SAME code as `src/debug/.../TestSession.kt` (the release pipeline's self-test compares the two below the object
 * line). Two users:
 *
 *  - release.yml's emulator smoke launches
 *
 *        adb shell am start -n com.xrero.office.ci/com.xrero.office.MainActivity --ez XR_TEST_SESSION true
 *
 *  - build.yml's ciRelease job (scripts/ci/ci-release-suite.sh) runs the R8 engine suite against this build
 *    (-Pxr.testBuildType=ciRelease, instrumentation com.xrero.office.ci.test)
 *
 * so the R8-shrunk release code gets past the account wall with a local account that is never sent to xrero.com.
 * The Play bundle (:app:bundleRelease) compiles `src/release/` instead and must never contain "XR_TEST_SESSION".
 */
object TestSession {
    val ENABLED: Boolean = BuildConfig.TEST_SESSION_ENABLED

    /** Boolean intent extra that turns the test session on for this launch. */
    const val EXTRA: String = "XR_TEST_SESSION"

    private const val TOKEN = "XR_TEST_SESSION-local-token"
    private val ACCOUNT = TestAccount(name = "Xrero Test", email = "test@example.invalid", token = TOKEN)

    /** The local test account when this launch asked for it, else null. */
    fun fromIntent(intent: Intent?): TestAccount? =
        if (ENABLED && intent?.getBooleanExtra(EXTRA, false) == true) ACCOUNT else null

    /** True for the test token: the account layer must not send it to xrero.com (/validate, /delete). */
    fun isTestToken(token: String?): Boolean = ENABLED && token == TOKEN
}
