package com.xrero.office.ui

import android.content.Context
import android.content.Intent
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.xrero.office.MainActivity
import com.xrero.office.ShortcutActivity
import com.xrero.office.ShortcutRouter
import com.xrero.office.account.SheetTags
import com.xrero.office.account.WallTags
import com.xrero.office.editor.AppEditorLauncher
import com.xrero.office.files.IncomingFileActivity
import com.xrero.office.files.XreroDocuments
import com.xrero.office.files.XreroDocumentsProvider
import com.xrero.office.files.XreroFiles
import com.xrero.office.home.FileKind
import com.xrero.office.home.HomeTags
import com.xrero.office.home.OpenOrigin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * On a real emulator (API 36 + 29): the installed debug app starts on the account wall with no way past it; the
 * debug-only test session (--ez XR_TEST_SESSION true) opens Home; a New tile makes a real blank in "Xrero Office" and
 * opens it in the REAL editor (the native chrome around the engine - or, where Android System WebView is too old to
 * run it, the update screen); closed untouched, the new file is removed again; a file handed over by another app and
 * a Home screen shortcut both wait behind the wall and open only after the sign-in (iOS 21.0.1); signing out brings
 * the wall back; the sheet's Delete opens the password dialog (Delete stays off until a password is typed) and
 * Cancel goes back to the sheet. No xrero.com account is used and nothing is ever sent to the delete endpoint.
 */
@RunWith(AndroidJUnit4::class)
class AccountWallDeviceTest {

    @get:Rule
    val compose = createEmptyComposeRule()

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    @Before
    fun signedOut() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            MainActivity.services(context).account.signOut()
            XreroFiles.clearHeld()
            ShortcutRouter.pending.value?.let { ShortcutRouter.take(it) }
        }
    }

    // Between two activities (Home -> editor -> Home) there is a moment with no Compose window at all; the lookup
    // then throws "No compose hierarchies found" (seen on API 36), which here just means "not yet".
    private fun exists(tag: String): Boolean = try {
        compose.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty()
    } catch (e: IllegalStateException) {
        false
    }

    private fun waitFor(tag: String, timeout: Long = 20_000) = compose.waitUntil(timeout) { exists(tag) }

    /** The real editor: its native chrome, or the "Update Android System WebView" screen on an old WebView. */
    private fun editorShown(): Boolean = exists(EDITOR) || exists(WEBVIEW_UPDATE)

    private fun waitForEditor(timeout: Long = 60_000) = compose.waitUntil(timeout) { editorShown() }

    /** Back to Home from the editor: the chrome's Back (save if changed, then leave), or the update screen's Back. */
    private fun leaveEditor() {
        if (exists(EDITOR)) {
            compose.onNodeWithTag(BAR_BACK).performClick()
        } else {
            compose.onNode(hasText("Back to Documents")).performClick()
        }
        compose.waitUntil(30_000) { !editorShown() }
    }

    private fun signInLocally() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            MainActivity.services(context).account.startLocalSession("Xrero Test", "test@example.invalid")
        }
    }

    /** Nothing opens behind the wall for [ms]: the wall stays, no editor appears. */
    private fun staysOnTheWall(ms: Long) {
        val end = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < end) {
            assertFalse("an editor opened behind the account wall", editorShown())
            Thread.sleep(250)
        }
        assertTrue(exists(WallTags.WALL))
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
        waitForEditor()
        val request = AppEditorLauncher.last!!
        assertEquals(OpenOrigin.NEW_BLANK, request.origin)
        assertEquals(FileKind.DOCUMENT, request.kind)
        val made = File(request.uri.path!!)
        assertTrue("the blank was written: $made", made.isFile && made.length() > 1000)

        // closed without a single edit: the new file goes away again (plan M4, iOS)
        leaveEditor()
        waitFor(HomeTags.HOME)
        compose.waitUntil(20_000) { !made.exists() }

        compose.onNodeWithTag(HomeTags.ACCOUNT).performClick()
        waitFor(SheetTags.SIGNOUT)
        compose.onNodeWithTag(SheetTags.SIGNOUT).performClick()
        waitFor(WallTags.WALL)
        compose.onNodeWithTag(HomeTags.HOME).assertDoesNotExist()
        scenario.close()
    }

    @Test
    fun aFileFromAnotherAppWaitsBehindTheWallAndOpensAfterSignIn() {
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        waitFor(WallTags.WALL)
        // a document handed over with "Open with" (here: from the Files app's "Xrero Office" folder)
        val file = File(XreroDocuments.dir(context), "Wall test.docx")
        context.assets.open("web/templates/en/new.docx").use { input -> file.outputStream().use { input.copyTo(it) } }
        val uri = XreroDocumentsProvider.uriFor(context, file)!!
        val before = AppEditorLauncher.lastFromFiles
        context.startActivity(
            Intent(context, IncomingFileActivity::class.java)
                .setAction(Intent.ACTION_VIEW)
                .setDataAndType(uri, "application/vnd.openxmlformats-officedocument.wordprocessingml.document")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION),
        )
        compose.waitUntil(20_000) { XreroFiles.held != null }
        waitFor(WallTags.WALL)
        staysOnTheWall(4_000)
        assertTrue("delivered behind the wall", AppEditorLauncher.lastFromFiles === before)

        signInLocally()
        waitForEditor()
        assertNull("still held after the sign-in", XreroFiles.held)
        assertEquals("Wall test.docx", AppEditorLauncher.lastFromFiles?.file?.name)
        leaveEditor()
        waitFor(HomeTags.HOME)
        assertTrue("an opened file is never removed", file.isFile)
        file.delete()
        scenario.close()
    }

    @Test
    fun aHomeScreenShortcutWaitsBehindTheWallAndMakesItsFileAfterSignIn() {
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        waitFor(WallTags.WALL)
        val before = AppEditorLauncher.last
        context.startActivity(
            Intent(context, ShortcutActivity::class.java)
                .setAction("com.xrero.office.action.NEW")
                .putExtra(ShortcutActivity.EXTRA_KIND, "cell")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
        compose.waitUntil(20_000) { ShortcutRouter.pending.value == FileKind.SPREADSHEET }
        waitFor(WallTags.WALL)
        staysOnTheWall(4_000)
        assertTrue("a file was made behind the wall", AppEditorLauncher.last === before)

        signInLocally()
        waitForEditor()
        assertNull("the shortcut is still pending", ShortcutRouter.pending.value)
        val request = AppEditorLauncher.last
        assertNotNull(request)
        assertEquals(FileKind.SPREADSHEET, request!!.kind)
        assertEquals(OpenOrigin.NEW_BLANK, request.origin)
        leaveEditor()
        waitFor(HomeTags.HOME)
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

    private companion object {
        const val EDITOR = "xr-editor-chrome"
        const val WEBVIEW_UPDATE = "xr-webview-update"
        const val BAR_BACK = "xr-bar-back"
    }
}
