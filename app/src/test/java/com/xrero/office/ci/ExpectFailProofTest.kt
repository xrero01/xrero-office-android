package com.xrero.office.ci

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * THROW-AWAY seed of the expect=fail live proofs of ci/quiet-notifications (docs/qa/CI-NOTIFICATIONS.md); removed by
 * the next commit of that branch, never merged as a change. With this test failing, engine.yml dispatched with
 * -f expect=fail -f expect_failing='ExpectFailProofTest#seededFailure' -f expect_reason='seeded proof failure'
 * must end green.
 */
class ExpectFailProofTest {
    @Test
    fun seededFailure() {
        assertEquals("seeded proof failure (expected-fail CI check)", 1, 2)
    }

    /** Negative proof: announced as failing, but it passes - the proof must end red. */
    @Test
    fun seededPass() {
        assertEquals(2, 1 + 1)
    }
}
