package com.xrero.office.account

import com.xrero.office.testing.FakeApi
import com.xrero.office.testing.Fixed
import com.xrero.office.testing.signedInAccount
import com.xrero.office.testing.signedOutAccount
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * The account's server conversation (a port of iOS XreroAccount.swift): the same calls, the same answers, the
 * iOS 401/403 delete fix, the friendly EN/AR sentences instead of the server's developer wording.
 */
@RunWith(RobolectricTestRunner::class)
class AccountLogicTest {

    @Test
    fun serverWordsMapToFriendlySentences() {
        fun f(status: Int, msg: String, disabled: Boolean = false) = XreroAccount.friendly(status, msg, disabled)
        assertEquals(AccountProblem.BAD_CREDENTIALS, f(401, "Invalid email or password."))
        assertEquals(AccountProblem.BAD_CREDENTIALS, f(400, "invalid email or password"))
        assertEquals(AccountProblem.ALREADY_REGISTERED, f(409, "This email is already registered."))
        assertEquals(AccountProblem.INVALID_EMAIL, f(400, "Please enter a valid email address."))
        assertEquals(AccountProblem.PASSWORD_TOO_SHORT, f(400, "Password must be at least 8 characters."))
        assertEquals(AccountProblem.NAME_AND_EMAIL, f(400, "Name and email are required."))
        assertEquals(AccountProblem.RATE_LIMITED, f(429, ""))
        assertEquals(AccountProblem.DISABLED, f(403, "Forbidden"))
        assertEquals(AccountProblem.DISABLED, f(200, "", disabled = true))
        assertEquals(AccountProblem.GENERIC, f(502, "HTTP 502"))
        assertEquals(AccountProblem.GENERIC, f(500, ""))
    }

    @Test
    fun signInStoresTheTokenAndRefreshes() = runBlocking<Unit> {
        val api = FakeApi(
            AccountApi.LOGIN to FakeApi.ok("token" to "t-1", "name" to "Mariam"),
            AccountApi.VALIDATE to FakeApi.ok("name" to "Mariam", "email" to "mariam@example.com", "plan" to "free"),
        )
        val store = MemoryAccountStore()
        val account = XreroAccount(api, store)
        assertFalse(account.signedIn.value)
        account.signIn(" Mariam@Example.com ", "secret-123")
        assertTrue(account.signedIn.value)
        assertEquals("t-1", store.stored?.token)
        assertEquals("mariam@example.com", account.state.value.info?.email)
        assertEquals(mapOf("email" to "Mariam@Example.com", "password" to "secret-123"), api.called(AccountApi.LOGIN).single())
        assertEquals(mapOf("token" to "t-1"), api.called(AccountApi.VALIDATE).single())
    }

    @Test
    fun wrongPasswordKeepsTheServersWordsAndShowsTheFriendlySentence() = runBlocking<Unit> {
        val api = FakeApi(AccountApi.LOGIN to FakeApi.error(401, "Invalid email or password."))
        val account = signedOutAccount(api)
        try {
            account.signIn("nobody@example.com", "wrong-password")
            fail("signed in with a wrong password")
        } catch (e: AccountException) {
            assertEquals(AccountProblem.BAD_CREDENTIALS, e.problem)
            assertEquals(401, e.status)
            assertEquals("Invalid email or password.", e.serverMessage)
        }
        assertEquals("Invalid email or password.", account.lastServerMessage)
        assertFalse(account.signedIn.value)
    }

    @Test
    fun noConnectionIsSaidAsSuch() = runBlocking<Unit> {
        val api = FakeApi().apply { offline = true }
        try {
            signedOutAccount(api).signIn("a@example.com", "12345678")
            fail("no error without a connection")
        } catch (e: AccountException) {
            assertEquals(AccountProblem.NO_CONNECTION, e.problem)
        }
    }

    @Test
    fun validate401ExpiresAnd403Disables() = runBlocking<Unit> {
        val expired = signedInAccount(FakeApi(AccountApi.VALIDATE to FakeApi.error(401, "expired")))
        expired.refresh()
        assertFalse(expired.signedIn.value)
        assertEquals(AccountNotice.EXPIRED, expired.state.value.notice)

        val disabled = signedInAccount(FakeApi(AccountApi.VALIDATE to FakeApi.error(403, "disabled")))
        disabled.refresh()
        assertFalse(disabled.signedIn.value)
        assertEquals(AccountNotice.DISABLED, disabled.state.value.notice)
    }

    @Test
    fun aNetworkErrorKeepsTheStoredAccount() = runBlocking<Unit> {
        val api = FakeApi().apply { offline = true }
        val account = signedInAccount(api)
        account.refresh()
        assertTrue(account.signedIn.value)
        assertEquals(Fixed.account, account.state.value.info)
    }

    @Test
    fun deleteWithTheRightPasswordSignsOutWithTheDeletedNotice() = runBlocking<Unit> {
        val api = FakeApi(AccountApi.DELETE to FakeApi.ok("deleted" to true))
        val account = signedInAccount(api)
        account.deleteAccount("right-password")
        assertFalse(account.signedIn.value)
        assertEquals(AccountNotice.DELETED, account.state.value.notice)
        assertEquals(mapOf("token" to "stored-token", "password" to "right-password"), api.called(AccountApi.DELETE).single())
    }

    @Test
    fun delete403IsAWrongPasswordAndKeepsTheAccount() = runBlocking<Unit> {
        val api = FakeApi(AccountApi.DELETE to FakeApi.error(403, "Wrong password."))
        val account = signedInAccount(api)
        try {
            account.deleteAccount("wrong")
            fail("deleted with a wrong password")
        } catch (e: AccountException) {
            assertEquals(AccountProblem.WRONG_PASSWORD, e.problem)
        }
        assertTrue(account.signedIn.value)
    }

    @Test
    fun delete401MeansTheSignInExpiredAndNothingWasDeleted() = runBlocking<Unit> {
        val api = FakeApi(AccountApi.DELETE to FakeApi.error(401, "Invalid or expired token."))
        val account = signedInAccount(api)
        account.deleteAccount("any")
        assertFalse(account.signedIn.value)
        assertEquals(AccountNotice.EXPIRED_DURING_DELETE, account.state.value.notice)
    }

    @Test
    fun theLocalTestSessionNeverReachesTheServer() = runBlocking<Unit> {
        val api = FakeApi()
        val account = signedOutAccount(api)
        account.startLocalSession("Xrero Test", "test@example.invalid")
        assertTrue(account.signedIn.value)
        assertTrue(account.state.value.local)
        account.refresh()
        account.deleteAccount("x")
        assertFalse(account.signedIn.value)
        assertTrue("the local session called the server: ${api.calls}", api.calls.isEmpty())
    }

    @Test
    fun signOutForgetsTheToken() {
        val store = MemoryAccountStore(StoredAccount("t", Fixed.account))
        val account = XreroAccount(FakeApi(), store)
        assertTrue(account.signedIn.value)
        account.signOut()
        assertNull(store.stored)
        assertFalse(account.signedIn.value)
        assertNull(account.state.value.notice)
    }

    @Test
    fun initialsOfNamesAndEmails() {
        assertEquals("MA", AccountInfo("Mariam Al Mansoori", "m@example.com").initials)
        assertEquals("م", AccountInfo("مريم", "m@example.com").initials)
        assertEquals("T", AccountInfo("", "test@example.com").initials)
    }

    /**
     * An Arabic name gets ONE letter (as Google and Apple do): the first letters of two Arabic words join into a word
     * of their own - "مريم المنصوري" gave "م" + "ا" = "ما" ("what") on the Home bar avatar, and any second word that
     * starts with the article "ال" always gave "ا" (review-arabic-design, ar-font-2.0 03-home.png).
     */
    @Test
    fun anArabicNameGetsOneLetterThatJoinsNothing() {
        assertEquals("م", AccountInfo("مريم المنصوري", "m@example.com").initials)
        assertEquals("ع", AccountInfo("عبدالله الكعبي", "a@example.com").initials)
        assertEquals("ف", AccountInfo("  فاطمة   علي ", "f@example.com").initials)
        // a Latin name keeps its two letters
        assertEquals("MA", AccountInfo("Mariam Al Mansoori", "m@example.com").initials)
    }

    /** An API whose validate of [slowToken] answers only when the test completes [answer]; [asked] = it was sent. */
    private class SlowValidate(
        private val slowToken: String,
        private val others: FakeApi = FakeApi(),
    ) : AccountApi {
        val asked = CompletableDeferred<Unit>()
        val answer = CompletableDeferred<ApiAnswer>()
        override suspend fun post(path: String, body: Map<String, String>): ApiAnswer {
            if (path == AccountApi.VALIDATE && body["token"] == slowToken) {
                asked.complete(Unit)
                return answer.await()
            }
            return others.post(path, body)
        }
    }

    /**
     * Sign out while the start check (validate, up to 25 s on a slow network) is still running: its late 200 must not
     * write the signed-out account back to storage and lift the wall again (review round 2, XreroAccount.refresh).
     */
    @Test
    fun aSignOutDuringTheStartCheckIsNotUndoneByItsAnswer() = runBlocking<Unit> {
        val api = SlowValidate("token-a")
        val store = MemoryAccountStore(StoredAccount("token-a", Fixed.account))
        val account = XreroAccount(api, store)
        assertTrue(account.signedIn.value)
        val check = launch(Dispatchers.Default) { account.refresh() }
        api.asked.await()
        account.signOut()
        api.answer.complete(FakeApi.ok("name" to Fixed.account.name, "email" to Fixed.account.email))
        check.join()
        assertFalse("the late answer signed the account in again", account.signedIn.value)
        assertNull("the late answer stored the signed-out account again", store.stored)
    }

    /** The old account's late 401 (its start check) must not sign out the account signed in since then. */
    @Test
    fun aLateExpiredAnswerForTheOldAccountDoesNotSignOutTheNewOne() = runBlocking<Unit> {
        val others = FakeApi(
            AccountApi.LOGIN to FakeApi.ok("token" to "token-b", "name" to "Badr"),
            AccountApi.VALIDATE to FakeApi.ok("name" to "Badr", "email" to "badr@example.com"),
        )
        val api = SlowValidate("token-a", others)
        val store = MemoryAccountStore(StoredAccount("token-a", Fixed.account))
        val account = XreroAccount(api, store)
        val check = launch(Dispatchers.Default) { account.refresh() }
        api.asked.await()
        account.signOut()
        account.signIn("badr@example.com", "password-b")
        assertTrue(account.signedIn.value)
        api.answer.complete(FakeApi.error(401, "Invalid or expired token."))
        check.join()
        assertTrue("account A's late 401 signed out account B", account.signedIn.value)
        assertEquals("token-b", store.stored?.token)
        assertNull(account.state.value.notice)
    }
}
