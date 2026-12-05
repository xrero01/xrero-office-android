package com.xrero.office.testsession

/**
 * A LOCAL account used only by automated tests (CI emulator runs) to get past the account wall without creating or
 * using any xrero.com account (plan section 8, item 9). Its token is never sent to xrero.com.
 *
 * [TestSession] provides it: `src/debug/` holds the working one, `src/release/` a no-op with the same API, so a
 * release build contains no test-session code. The release workflow's G-testsession gate scans the release dex for
 * the debug marker string and fails the run if it is there.
 */
data class TestAccount(val name: String, val email: String, val token: String)
