package com.xrero.office.ci

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * THROW-AWAY seed of the expect=fail NEGATIVE live proof of ci/quiet-notifications (docs/qa/CI-NOTIFICATIONS.md);
 * removed by the next commit of that branch. engine.yml's one Gradle step tests every module: this :ui failure is NOT
 * announced, so the proof that announces only :app's ExpectFailProofTest must end red.
 */
class UiExpectFailProofTest {
    @Test
    fun unannouncedUiFailure() {
        assertEquals("unannounced :ui failure (expected-fail CI negative check)", 1, 2)
    }
}
