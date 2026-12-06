package com.xrero.office.account

import android.content.Context
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import com.xrero.office.home.HomeTags
import com.xrero.office.shell.XreroOfficeApp
import com.xrero.office.testing.FakeLanguage
import com.xrero.office.testing.showIn
import com.xrero.office.testing.testServices
import com.xrero.office.ui.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.util.UUID

/**
 * A made-up sign-in against the REAL server (https://xrero.com/office/api/login, the same call as iOS): the server
 * refuses it with its own words, the wall shows the friendly sentence, nobody gets past. Login only - no account is
 * created, nothing is stored on xrero.com.
 */
@RunWith(RobolectricTestRunner::class)
class LiveSignInTest {

    @get:Rule
    val compose = createEmptyComposeRule()

    @Test
    fun aMadeUpSignInGetsTheServersOwnAnswer() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val account = XreroAccount(HttpAccountApi(), MemoryAccountStore())
        compose.showIn("en-rUS-ldltr-w411dp-h891dp-port-notnight-xhdpi") {
            XreroOfficeApp(testServices(account), FakeLanguage())
        }
        val id = UUID.randomUUID().toString().take(12)
        compose.onNodeWithTag(WallTags.EMAIL).performTextInput("android-ci-$id@example.com")
        compose.onNodeWithTag(WallTags.PASSWORD).performTextInput("made-up-$id")
        compose.onNodeWithTag(WallTags.SUBMIT).performClick()
        compose.waitUntil(60_000) { compose.onAllNodes(hasTestTag(WallTags.ERROR)).fetchSemanticsNodes().isNotEmpty() }
        val server = account.lastServerMessage
        println("xrero.com answered: \"$server\"")
        assertTrue("the server's own refusal, got \"$server\"", server.contains("Invalid email or password", ignoreCase = true))
        compose.onNode(hasText(context.getString(R.string.xr_acct_err_credentials))).assertExists()
        compose.onNodeWithTag(HomeTags.HOME).assertDoesNotExist()
        assertEquals(false, account.signedIn.value)
    }
}
