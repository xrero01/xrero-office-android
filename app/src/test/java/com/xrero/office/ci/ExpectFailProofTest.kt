package com.xrero.office.ci

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * THROW-AWAY - branch ci/quiet-notifications-proof only, never merged. Proves the expect=fail path of engine.yml
 * (docs/qa/CI-NOTIFICATIONS.md): with this test failing, a dispatch with -f expect=fail
 * -f expect_failing='ExpectFailProofTest#seededFailure' -f expect_reason='seeded proof failure' must end green;
 * with the test passing, the same dispatch must end red.
 */
class ExpectFailProofTest {
    @Test
    fun seededFailure() {
        assertEquals("seeded proof failure (expected-fail CI check)", 1, 2)
    }
}
