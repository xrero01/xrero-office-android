package com.xrero.office.testsession

import com.xrero.office.BuildConfig
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Debug unit tests: the test session exists in debug builds and only answers to its own token. */
class TestSessionTest {

    @Test
    fun debugBuildHasTheTestSession() {
        assertTrue(BuildConfig.TEST_SESSION_ENABLED)
        assertTrue(TestSession.ENABLED)
    }

    @Test
    fun noIntentMeansNoTestAccount() {
        assertNull(TestSession.fromIntent(null))
    }

    @Test
    fun onlyTheLocalTokenIsATestToken() {
        assertTrue(TestSession.isTestToken("XR_TEST_SESSION-local-token"))
        assertFalse(TestSession.isTestToken(null))
        assertFalse(TestSession.isTestToken(""))
        assertFalse(TestSession.isTestToken("a-real-xrero-token"))
    }
}
