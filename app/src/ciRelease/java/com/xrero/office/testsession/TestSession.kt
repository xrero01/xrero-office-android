package com.xrero.office.testsession

import android.content.Intent
import com.xrero.office.BuildConfig

/**
 * DEBUG AND CI-RELEASE BUILDS ONLY (`src/debug/`, `src/ciRelease/` - a copy): the CI test session. A test launches the app with
 *
 *     adb shell am start -n com.xrero.office/.MainActivity --ez XR_TEST_SESSION true
 *
 * and the account layer treats the app as signed in with a local test account. That account is never validated
 * against xrero.com and never created there, so tests touch no production account.
 *
 * Release builds compile `src/release/.../TestSession.kt` instead (always off). The string "XR_TEST_SESSION" must
 * never appear in a release dex (gate G-testsession, .github/workflows/release.yml).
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
