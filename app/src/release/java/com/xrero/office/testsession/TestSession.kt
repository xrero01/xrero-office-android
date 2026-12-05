package com.xrero.office.testsession

import android.content.Intent

/**
 * RELEASE BUILDS (`src/release/`): there is no test session. Same API as the debug `TestSession`, always off, so
 * shared code compiles in both builds and R8 removes every test-session branch from the release app.
 */
object TestSession {
    val ENABLED: Boolean = false

    @Suppress("UNUSED_PARAMETER")
    fun fromIntent(intent: Intent?): TestAccount? = null

    @Suppress("UNUSED_PARAMETER")
    fun isTestToken(token: String?): Boolean = false
}
