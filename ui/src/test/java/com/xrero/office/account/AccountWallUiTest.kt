package com.xrero.office.account

import android.content.Context
import android.os.Looper
import org.robolectric.Shadows.shadowOf
import java.time.Duration
import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.SemanticsProperties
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
    fun theSheetsDeleteClosesTheSheetAndDeletesNothingYet() {
        val api = FakeApi()
        val account = signedInAccount(api)
        wallUp(account)
        compose.onNodeWithTag(HomeTags.ACCOUNT).performClick()
        compose.onNode(hasText(Fixed.account.name)).assertExists()
        // The password dialog opens in a window of its own. Under Robolectric that window takes the focus, its
        // field's cursor blinks for ever and its nodes never reach the test, so from here the clock moves by hand
        // and this test stops at "the sheet closed, nothing was sent". The dialog itself (shown, Delete disabled until
        // a password is typed, Cancel back to the sheet) is checked on the emulators in AccountWallDeviceTest, and
        // its form (403 / 401 / 200) by the DeleteAccountForm tests above.
        compose.mainClock.autoAdvance = false
        compose.onNodeWithTag(SheetTags.DELETE).performClick()
        frames()
        compose.onNodeWithTag(SheetTags.SHEET).assertDoesNotExist() // one window at a time
        compose.onNodeWithTag(HomeTags.HOME).assertExists()
        assertTrue(account.signedIn.value)
        assertTrue(api.called(AccountApi.DELETE).isEmpty())
    }

    /** [n] frames by hand: Compose's clock and the main looper's (where the dialog window is attached and laid out). */
    private fun frames(n: Int = 10) {
        repeat(n) {
            compose.mainClock.advanceTimeByFrame()
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
        }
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
