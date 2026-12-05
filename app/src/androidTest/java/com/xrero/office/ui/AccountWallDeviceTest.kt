package com.xrero.office.ui

import android.content.Context
import android.content.Intent
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.xrero.office.MainActivity
import com.xrero.office.account.SheetTags
import com.xrero.office.account.WallTags
import com.xrero.office.editor.StubEditorLauncher
import com.xrero.office.home.FileKind
import com.xrero.office.home.HomeTags
import com.xrero.office.home.OpenOrigin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * On a real emulator (API 36 + 29): the installed debug app starts on the account wall with no way past it; the
 * debug-only test session (--ez XR_TEST_SESSION true) opens Home; a New tile makes a real blank in "Xrero Office"
 * and hands it to the editor; signing out brings the wall back; the sheet's Delete opens the password dialog (Delete
 * stays off until a password is typed) and Cancel goes back to the sheet. No xrero.com account is used and nothing is
 * ever sent to the delete endpoint.
 */
@RunWith(AndroidJUnit4::class)
class AccountWallDeviceTest {

    @get:Rule
    val compose = createEmptyComposeRule()

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    @Before
    fun signedOut() {
        MainActivity.services(context).account.signOut()
    }

    // Between two activities (Home -> editor -> Home) there is a moment with no Compose window at all; the lookup
    // then throws "No compose hierarchies found" (seen on API 36), which here just means "not yet".
    private fun waitFor(tag: String, timeout: Long = 20_000) =
        compose.waitUntil(timeout) {
            try {
                compose.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty()
            } catch (e: IllegalStateException) {
                false
            }
        }

    @Test
    fun theAppStartsOnTheWallWithNoWayPast() {
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        waitFor(WallTags.WALL)
        compose.onNodeWithTag(HomeTags.HOME).assertDoesNotExist()
        scenario.onActivity { assertFalse(it.onBackPressedDispatcher.hasEnabledCallbacks()) }
        // Continue with nothing typed stays on the wall
        compose.onNodeWithTag(WallTags.SUBMIT).performClick()
        compose.waitForIdle()
        compose.onNodeWithTag(WallTags.WALL).assertExists()
        compose.onNodeWithTag(HomeTags.HOME).assertDoesNotExist()
        scenario.close()
    }

    @Test
    fun theTestSessionOpensHomeANewFileReachesTheEditorAndSignOutReturnsToTheWall() {
        val intent = Intent(context, MainActivity::class.java).putExtra("XR_TEST_SESSION", true)
        val scenario = ActivityScenario.launch<MainActivity>(intent)
        waitFor(HomeTags.HOME)
        compose.onNodeWithTag(WallTags.WALL).assertDoesNotExist()

        compose.onNodeWithTag(HomeTags.newTile(FileKind.DOCUMENT)).performClick()
        waitFor("xr-editor-stub")
        val request = StubEditorLauncher.last!!
        assertEquals(OpenOrigin.NEW_BLANK, request.origin)
        assertEquals(FileKind.DOCUMENT, request.kind)
        val made = File(request.uri.path!!)
        assertTrue("the blank was written: $made", made.isFile && made.length() > 1000)
        compose.onNodeWithTag("xr-editor-back").performClick()

        waitFor(HomeTags.RECENT_ROW)
        compose.onAllNodesWithTag(HomeTags.RECENT_ROW).onFirst().assertExists()
        compose.onNodeWithTag(HomeTags.ACCOUNT).performClick()
        waitFor(SheetTags.SIGNOUT)
        compose.onNodeWithTag(SheetTags.SIGNOUT).performClick()
        waitFor(WallTags.WALL)
        compose.onNodeWithTag(HomeTags.HOME).assertDoesNotExist()
        scenario.close()
    }

    @Test
    fun theSheetsDeleteOpensThePasswordDialogAndCancelGoesBackToTheSheet() {
        val intent = Intent(context, MainActivity::class.java).putExtra("XR_TEST_SESSION", true)
        val scenario = ActivityScenario.launch<MainActivity>(intent)
        waitFor(HomeTags.HOME)
        compose.onNodeWithTag(HomeTags.ACCOUNT).performClick()
        waitFor(SheetTags.DELETE)
        compose.onNodeWithTag(SheetTags.DELETE).performScrollTo().performClick()

        waitFor(SheetTags.DELETE_DIALOG)
        compose.onNodeWithTag(SheetTags.SHEET).assertDoesNotExist() // one window at a time
        compose.onNodeWithTag(SheetTags.DELETE_PASSWORD).assertExists()
        compose.onNodeWithTag(SheetTags.DELETE_CONFIRM).assertIsNotEnabled()

        compose.onNodeWithTag(SheetTags.DELETE_CANCEL).performClick()
        waitFor(SheetTags.SHEET)
        compose.onNodeWithTag(SheetTags.DELETE_DIALOG).assertDoesNotExist()
        assertTrue(MainActivity.services(context).account.signedIn.value)
        compose.onNodeWithTag(SheetTags.SIGNOUT).performScrollTo().performClick()
        waitFor(WallTags.WALL)
        scenario.close()
    }
}
