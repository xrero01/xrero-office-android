package com.xrero.office.account

import android.content.Context
import androidx.activity.compose.setContent
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import com.xrero.office.home.HomeTags
import com.xrero.office.shell.XreroOfficeApp
import com.xrero.office.testing.FakeApi
import com.xrero.office.testing.FakeLanguage
import com.xrero.office.testing.showIn
import com.xrero.office.testing.testServices
import com.xrero.office.ui.R
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * F-020 (stress run 47579804359, network suite): a sign-in that is still waiting for xrero.com when the screen
 * rotates (the activity is re-created, and the wall with it) must not lose its answer - the new wall shows the
 * refusal, or Home after a sign-in. The server is a fake that answers only when the test lets it.
 */
@RunWith(RobolectricTestRunner::class)
class AccountWallRotationTest {

    @get:Rule
    val compose = createEmptyComposeRule()

    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private val phone = "en-rUS-ldltr-w411dp-h891dp-port-notnight-xhdpi"

    /** xrero.com held at the door: Sign in / Create account wait for [gate]; the rest answers at once. */
    private class GatedApi(private val inner: FakeApi) : AccountApi {
        val gate = CompletableDeferred<Unit>()
        @Volatile var asked = 0

        override suspend fun post(path: String, body: Map<String, String>): ApiAnswer {
            if (path == AccountApi.LOGIN || path == AccountApi.SIGNUP) {
                asked++
                gate.await()
            }
            return inner.post(path, body)
        }
    }

    /** submits the wall, rotates while xrero.com has not answered yet, then lets the answer through */
    private fun signInAcrossARotation(api: GatedApi, account: XreroAccount) {
        val services = testServices(account)
        val language = FakeLanguage()
        val scenario = compose.showIn(phone) { XreroOfficeApp(services, language) }
        compose.onNodeWithTag(WallTags.EMAIL).performTextInput("someone@example.com")
        compose.onNodeWithTag(WallTags.PASSWORD).performTextInput("a-password-1")
        compose.onNodeWithTag(WallTags.SUBMIT).performClick()
        compose.waitUntil(10_000) { api.asked == 1 }
        // the rotation: Android re-creates the activity (MainActivity has no configChanges); the app's services and
        // account are the process's own and survive it, the screen is composed again
        scenario.recreate()
        scenario.onActivity {
            it.actionBar?.hide()
            it.setContent { XreroOfficeApp(services, language) }
        }
        compose.waitForIdle()
        compose.onNodeWithTag(WallTags.WALL).assertExists()
        api.gate.complete(Unit)
    }

    @Test
    fun aRefusalThatArrivesAfterARotationIsShownOnTheNewWall() {
        val api = GatedApi(FakeApi(AccountApi.LOGIN to FakeApi.error(401, "Invalid email or password.")))
        val account = XreroAccount(api, MemoryAccountStore())
        signInAcrossARotation(api, account)
        compose.waitUntil(10_000) { compose.onAllNodes(hasTestTag(WallTags.ERROR)).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(hasText(context.getString(R.string.xr_acct_err_credentials))).assertExists()
        compose.onNodeWithTag(HomeTags.HOME).assertDoesNotExist()
        assertEquals("one request, not a second one from the new wall", 1, api.asked)
    }

    @Test
    fun aSignInThatSucceedsAfterARotationOpensHome() {
        val api = GatedApi(FakeApi(AccountApi.LOGIN to FakeApi.ok("token" to "t-rotation", "name" to "Rotated User")))
        val account = XreroAccount(api, MemoryAccountStore())
        signInAcrossARotation(api, account)
        compose.waitUntil(10_000) { compose.onAllNodes(hasTestTag(HomeTags.HOME)).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag(WallTags.WALL).assertDoesNotExist()
        assertTrue("signed in", account.signedIn.value)
        assertEquals("someone@example.com", account.state.value.info?.email)
        assertEquals(1, api.asked)
    }
}
