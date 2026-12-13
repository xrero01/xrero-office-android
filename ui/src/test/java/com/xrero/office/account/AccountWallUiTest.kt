package com.xrero.office.account

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.runtime.mutableStateOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import androidx.compose.material3.Surface
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import com.xrero.office.design.XreroTheme
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.xrero.office.home.HomeTags
import com.xrero.office.shell.XreroOfficeApp
import com.xrero.office.testing.FakeApi
import com.xrero.office.testing.FakeLanguage
import com.xrero.office.testing.Fixed
import com.xrero.office.testing.RecordingOutside
import com.xrero.office.testing.showIn
import com.xrero.office.testing.signedInAccount
import com.xrero.office.testing.signedOutAccount
import com.xrero.office.testing.testServices
import com.xrero.office.ui.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * The account wall (plan 8, REQUIRED): no way past it, sign-in errors in the user's words, the test session opens
 * Home, sign-out and account deletion bring the wall back (with the delete endpoint's 401 / 403 meanings).
 */
@RunWith(RobolectricTestRunner::class)
class AccountWallUiTest {

    @get:Rule
    val compose = createEmptyComposeRule()

    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private val phone = "en-rUS-ldltr-w411dp-h891dp-port-notnight-xhdpi"

    private fun str(id: Int, vararg args: Any): String = context.getString(id, *args)

    private fun wallUp(account: XreroAccount, outside: RecordingOutside = RecordingOutside()): ActivityScenario<ComponentActivity> =
        compose.showIn(phone) { XreroOfficeApp(testServices(account, outside = outside), FakeLanguage()) }

    @Test
    fun theWallHasNoWayPast() {
        val scenario = wallUp(signedOutAccount())
        compose.onNodeWithTag(WallTags.WALL).assertExists()
        compose.onNodeWithTag(HomeTags.HOME).assertDoesNotExist()
        // no skip, close, "later" or "continue without an account" anywhere on the wall
        for (word in listOf("skip", "later", "not now", "without", "close", "dismiss", "guest")) {
            assertEquals("'$word' on the wall", 0, compose.onAllNodes(hasText(word, substring = true, ignoreCase = true)).fetchSemanticsNodes().size)
        }
        // every control on the wall is one of the wall's own: the form, the language, privacy, about
        val allowed = setOf(
            WallTags.LANG, WallTags.TAB_IN, WallTags.TAB_NEW, WallTags.NAME, WallTags.EMAIL, WallTags.PASSWORD,
            WallTags.PASSWORD_TOGGLE, WallTags.SUBMIT, WallTags.PRIVACY, WallTags.ABOUT,
        )
        val controls = compose.onAllNodes(hasClickAction()).fetchSemanticsNodes()
        assertTrue("no controls found", controls.isNotEmpty())
        for (node in controls) {
            val tag = node.config.getOrNull(SemanticsProperties.TestTag)
            val label = node.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString()
                ?: node.config.getOrNull(SemanticsProperties.Text)?.joinToString()
            assertTrue("unexpected control on the wall: tag=$tag label=$label", tag in allowed)
        }
        // system back is not taken by the wall: it leaves the app (the activity's default)
        scenario.onActivity { assertFalse(it.onBackPressedDispatcher.hasEnabledCallbacks()) }
        // an empty Continue does not get past it either
        compose.onNodeWithTag(WallTags.SUBMIT).performClick()
        compose.onNode(hasText(str(R.string.xr_acct_need_email))).assertExists()
        compose.onNodeWithTag(HomeTags.HOME).assertDoesNotExist()
    }

    @Test
    fun aRefusedSignInShowsTheFriendlySentence() {
        val api = FakeApi(AccountApi.LOGIN to FakeApi.error(401, "Invalid email or password."))
        val account = signedOutAccount(api)
        wallUp(account)
        compose.onNodeWithTag(WallTags.EMAIL).performTextInput("nobody@example.com")
        compose.onNodeWithTag(WallTags.PASSWORD).performTextInput("wrong-password")
        compose.onNodeWithTag(WallTags.SUBMIT).performClick()
        compose.waitUntil(10_000) { compose.onAllNodes(hasTestTag(WallTags.ERROR)).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(hasText(str(R.string.xr_acct_err_credentials))).assertExists()
        assertEquals("Invalid email or password.", account.lastServerMessage)
        compose.onNodeWithTag(HomeTags.HOME).assertDoesNotExist()
    }

    @Test
    fun theTestSessionOpensHome() {
        val account = signedOutAccount()
        wallUp(account)
        compose.onNodeWithTag(WallTags.WALL).assertExists()
        compose.runOnIdle { account.startLocalSession("Xrero Test", "test@example.invalid") }
        compose.waitForIdle()
        compose.onNodeWithTag(HomeTags.HOME).assertExists()
        compose.onNodeWithTag(WallTags.WALL).assertDoesNotExist()
    }

    @Test
    fun signOutReturnsToTheWall() {
        val account = signedOutAccount()
        account.startLocalSession("Xrero Test", "test@example.invalid")
        wallUp(account)
        compose.onNodeWithTag(HomeTags.ACCOUNT).performClick()
        compose.onNodeWithTag(SheetTags.SIGNOUT).performClick()
        compose.waitForIdle()
        compose.onNodeWithTag(WallTags.WALL).assertExists()
        compose.onNodeWithTag(HomeTags.HOME).assertDoesNotExist()
        assertFalse(account.signedIn.value)
    }

    /** The delete dialog's content in the activity's own window (its answers to 403 / 401 / 200). */
    private fun deleteForm(account: XreroAccount, onCancel: () -> Unit = {}) =
        compose.showIn(phone) { XreroTheme { Surface { DeleteAccountForm(account, onCancel) } } }

    @Test
    fun deleteWithAWrongPasswordSaysSoAndKeepsTheAccount() {
        val api = FakeApi(AccountApi.DELETE to FakeApi.error(403, "Wrong password."))
        val account = signedInAccount(api)
        deleteForm(account)
        compose.onNodeWithTag(SheetTags.DELETE_PASSWORD).performTextInput("not-my-password")
        compose.onNodeWithTag(SheetTags.DELETE_CONFIRM).performClick()
        compose.waitUntil(10_000) { compose.onAllNodes(hasTestTag(SheetTags.DELETE_ERROR)).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(hasText(str(R.string.xr_acct_err_wrong_password))).assertExists()
        assertTrue(account.signedIn.value)
        assertEquals("not-my-password", api.called(AccountApi.DELETE).single()["password"])
        assertEquals("stored-token", api.called(AccountApi.DELETE).single()["token"])
    }

    @Test
    fun deleteWithAnExpiredSignInSignsOutAndDeletesNothing() {
        val api = FakeApi(AccountApi.DELETE to FakeApi.error(401, "Invalid or expired token."))
        val account = signedInAccount(api)
        deleteForm(account)
        compose.onNodeWithTag(SheetTags.DELETE_PASSWORD).performTextInput("my-password")
        compose.onNodeWithTag(SheetTags.DELETE_CONFIRM).performClick()
        compose.waitUntil(10_000) { !account.signedIn.value }
        assertEquals(AccountNotice.EXPIRED_DURING_DELETE, account.state.value.notice)
    }

    @Test
    fun deleteNeedsThePasswordThenSignsOutWithTheDeletedNotice() {
        val api = FakeApi(AccountApi.DELETE to FakeApi.ok("deleted" to true))
        val account = signedInAccount(api)
        var cancelled = 0
        deleteForm(account) { cancelled++ }
        // nothing is sent before a password is typed and confirmed
        compose.onNodeWithTag(SheetTags.DELETE_CONFIRM).assertIsNotEnabled().performClick()
        assertTrue(api.called(AccountApi.DELETE).isEmpty())
        compose.onNodeWithTag(SheetTags.DELETE_CANCEL).performClick()
        assertEquals(1, cancelled)
        compose.onNodeWithTag(SheetTags.DELETE_PASSWORD).performTextInput("my-password")
        compose.onNodeWithTag(SheetTags.DELETE_CONFIRM).assertIsEnabled().performClick()
        compose.waitUntil(10_000) { !account.signedIn.value }
        assertEquals(AccountNotice.DELETED, account.state.value.notice)
        assertEquals("my-password", api.called(AccountApi.DELETE).single()["password"])
    }

    /**
     * The server deletes the account, but the dialog that asked for it went away while the request ran (a rotation,
     * a fold or a dark-mode switch re-creates Home's activity and with it the dialog's composition). The app must still
     * sign out with the DELETED notice: before, the request ran in the dialog's own coroutine scope, the re-creation
     * cancelled it after the POST had left, signOut never ran, and the user stayed signed in with a deleted account
     * (a retry then said "Your sign-in has expired, so the account was not deleted" - untrue).
     */
    @Test
    fun aDeleteTheServerDidSignsOutEvenWhenTheDialogWentAway() {
        val api = SlowDeleteApi()
        val account = XreroAccount(api, MemoryAccountStore(StoredAccount("stored-token", Fixed.account)))
        val shown = mutableStateOf(true)
        compose.showIn(phone) { XreroTheme { Surface { if (shown.value) DeleteAccountForm(account, {}) } } }
        compose.onNodeWithTag(SheetTags.DELETE_PASSWORD).performTextInput("my-password")
        compose.onNodeWithTag(SheetTags.DELETE_CONFIRM).performClick()
        compose.waitForIdle()
        assertTrue("the delete request never reached the server", api.reached.await(10, TimeUnit.SECONDS))
        compose.runOnIdle { shown.value = false }     // the activity is re-created: the dialog's composition goes
        compose.waitForIdle()
        api.answer.countDown()                        // ... and the server answers: deleted
        val until = System.currentTimeMillis() + 10_000
        while (account.signedIn.value && System.currentTimeMillis() < until) {
            compose.waitForIdle()
            Thread.sleep(50)
        }
        assertTrue("the server deleted the account", api.deleted)
        assertFalse("the server deleted the account, but the app is still signed in with its dead token", account.signedIn.value)
        assertEquals(AccountNotice.DELETED, account.state.value.notice)
    }

    /**
     * The real API's shape (HttpAccountApi): a blocking request inside withContext(IO). Cancelling the caller does not
     * stop the request - it reaches the server and is answered - only the answer is thrown away.
     */
    private class SlowDeleteApi : AccountApi {
        val reached = CountDownLatch(1)
        val answer = CountDownLatch(1)
        @Volatile var deleted = false

        override suspend fun post(path: String, body: Map<String, String>): ApiAnswer = withContext(Dispatchers.IO) {
            if (path != AccountApi.DELETE) return@withContext FakeApi.ok("name" to Fixed.account.name, "email" to Fixed.account.email)
            reached.countDown()
            answer.await(20, TimeUnit.SECONDS)
            deleted = true
            FakeApi.ok("deleted" to true)
        }
    }

    @Test
    fun afterADeleteTheWallSaysWhatHappened() {
        for (notice in listOf(AccountNotice.DELETED, AccountNotice.EXPIRED_DURING_DELETE)) {
            val account = signedInAccount().also { it.signOut(notice) }
            val scenario = wallUp(account)
            compose.onNodeWithTag(WallTags.WALL).assertExists()
            compose.onNode(hasText(str(notice.textRes))).assertExists()
            scenario.close()
        }
    }

    @Test
    fun theSheetsDeleteAsksForThePasswordAndSendsNothing() {
        // The sheet's Delete hands over to the password dialog (XreroOfficeApp closes the sheet and opens
        // DeleteAccountDialog). That dialog opens in a window of its own, which under Robolectric never goes idle once
        // it holds the password field, so this JVM test checks the sheet's side here, the form (403 / 401 / 200) in
        // the DeleteAccountForm tests above, and the whole sheet -> dialog -> Cancel -> sheet path runs on the
        // emulators (AccountWallDeviceTest, API 36 + 29).
        val api = FakeApi()
        val account = signedInAccount(api)
        var asked = 0
        var dismissed = 0
        compose.showIn(phone) {
            XreroTheme {
                AccountSheet(
                    account = account,
                    info = Fixed.account,
                    onDismiss = { dismissed++ },
                    onPrivacy = {},
                    onAbout = {},
                    onDelete = { asked++ },
                )
            }
        }
        compose.onNodeWithTag(SheetTags.DELETE).performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals(1, asked)
        assertEquals(0, dismissed)
        assertTrue(account.signedIn.value)
        assertTrue(api.called(AccountApi.DELETE).isEmpty())
    }

    @Test
    fun theWallsLinksOpenThePrivacyPolicyAndAbout() {
        val outside = RecordingOutside()
        wallUp(signedOutAccount(), outside)
        compose.onNodeWithTag(WallTags.PRIVACY).performClick()
        assertEquals(listOf("https://xrero.com/privacy"), outside.web)
        compose.onNodeWithTag(WallTags.ABOUT).performClick()
        compose.onNodeWithTag(com.xrero.office.settings.AboutTags.SCREEN).assertExists()
        compose.onNodeWithTag(com.xrero.office.settings.AboutTags.DONE).performClick()
        compose.onNodeWithTag(WallTags.WALL).assertExists()
    }
}
