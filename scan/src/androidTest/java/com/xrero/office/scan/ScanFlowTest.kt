package com.xrero.office.scan

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Home's Scan entry end to end with an injected scanner result (plan M7 done-test 1): account wall -> scanner ->
 * "Scan <date>.pdf" in the documents folder (announced to the files layer) -> the PDF editor. Plus the honest alerts,
 * the wall queue on the files layer's signed-in flag, and sign-out while a scan is still running.
 */
@RunWith(AndroidJUnit4::class)
class ScanFlowTest {

    @get:Rule
    val compose = createComposeRule()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var docs: File
    private lateinit var sink: RecordingSink
    private val today = DateTimeFormatter.ofPattern("yyyy-MM-dd", Locale.ROOT).format(LocalDate.now())

    @Before
    fun setUp() {
        docs = File(context.filesDir, "scan-flow-${System.nanoTime()}/Documents")
        sink = RecordingSink(docs)
    }

    @After
    fun tearDown() {
        docs.parentFile?.deleteRecursively()
        File(context.cacheDir, "fake_scanner_pages").deleteRecursively()
    }

    private fun home(engine: ScanEngine, gate: AccountGate, editor: EditorLauncher) {
        compose.setContent {
            MaterialTheme {
                val scan = rememberScanController(gate, editor, engine, sink)
                Column {
                    ScanHomeEntry(scan)
                    ScanAlerts(scan)
                }
            }
        }
    }

    @Test
    fun scanSavesOnePdfAndOpensItInTheEditor() {
        val pages = TestPages.make(context, 2)
        val editor = RecordingEditor()
        val gate = FakeGate(signedIn = true)
        home(FakeScanEngine { ScanOutcome.Pages(pages) }, gate, editor)

        compose.onNodeWithTag(ScanTags.HOME_ENTRY).assertIsDisplayed()
        compose.onNodeWithText("Scan to PDF").assertIsDisplayed()
        compose.onNodeWithTag(ScanTags.HOME_ENTRY).performClick()
        compose.waitUntil(20_000) { editor.opened != null }

        val pdf = editor.opened!!
        assertEquals(1, gate.asked.get())
        assertEquals(1, editor.count.get())
        assertEquals("the editor is started from the main thread", 0, editor.offMainCalls.get())
        assertEquals(docs, pdf.parentFile)
        assertEquals("Scan $today.pdf", pdf.name)
        assertEquals(2, readPdf(pdf).pages)
        // the files layer hears of it once (XreroDocuments.notifyChanged: the Files app and open pickers refresh)
        assertEquals(listOf(pdf), sink.announced.toList())
        // the scanner's page images do not stay in the cache
        pages.forEach { assertFalse("left behind: $it", File(it.path!!).exists()) }
        compose.onNodeWithTag(ScanTags.ALERT_FAILED).assertDoesNotExist()
    }

    @Test
    fun behindTheAccountWallTheScanWaitsForSignIn() {
        val pages = TestPages.make(context, 1)
        val engine = FakeScanEngine { ScanOutcome.Pages(pages) }
        val editor = RecordingEditor()
        val gate = FakeGate(signedIn = false)
        home(engine, gate, editor)

        compose.onNodeWithTag(ScanTags.HOME_ENTRY).performClick()
        compose.waitForIdle()
        assertEquals(1, gate.asked.get())
        assertEquals("no scanner before sign-in", 0, engine.starts.get())
        assertNull(editor.opened)
        assertTrue(docs.listFiles().isNullOrEmpty())

        compose.runOnUiThread { gate.signIn() }
        compose.waitUntil(20_000) { editor.opened != null }
        assertEquals(1, engine.starts.get())
        assertEquals("Scan $today.pdf", editor.opened!!.name)
    }

    /** Home with [rememberScanWall] over a signed-in flag, as the app wires it to the files layer's AccountGate. */
    private fun homeOnTheFlag(signedIn: MutableStateFlow<Boolean>, engine: ScanEngine, editor: EditorLauncher): () -> ScanWall {
        var wall: ScanWall? = null
        compose.setContent {
            MaterialTheme {
                val w = rememberScanWall(signedIn)
                wall = w
                val scan = rememberScanController(w, editor, engine, sink)
                Column {
                    ScanHomeEntry(scan)
                    ScanAlerts(scan)
                }
            }
        }
        compose.waitForIdle()
        return { checkNotNull(wall) }
    }

    @Test
    fun behindTheWallOnTheFilesLayersFlagTheScanWaitsForSignIn() {
        val pages = TestPages.make(context, 1)
        val engine = FakeScanEngine { ScanOutcome.Pages(pages) }
        val editor = RecordingEditor()
        val signedIn = MutableStateFlow(false)
        val wall = homeOnTheFlag(signedIn, engine, editor)

        compose.onNodeWithTag(ScanTags.HOME_ENTRY).performClick()
        compose.waitForIdle()
        assertEquals("no scanner before sign-in", 0, engine.starts.get())
        assertTrue(wall().hasWaiting)

        signedIn.value = true
        compose.waitUntil(20_000) { editor.opened != null }
        assertEquals(1, engine.starts.get())
        assertEquals("Scan $today.pdf", editor.opened!!.name)
    }

    @Test
    fun aScanStillRunningAtSignOutIsSavedButNotOpenedForTheNextPerson() {
        val engine = DeferredScanEngine()
        val editor = RecordingEditor()
        val signedIn = MutableStateFlow(true)
        val wall = homeOnTheFlag(signedIn, engine, editor)

        // person A starts a scan; the scanner screen is still open when A signs out
        compose.onNodeWithTag(ScanTags.HOME_ENTRY).performClick()
        compose.waitUntil(5_000) { engine.starts.get() == 1 }
        val sessionA = wall().session()
        signedIn.value = false
        compose.waitUntil(5_000) { wall().session() != sessionA }

        // A's pages come back after the sign-out: saved in the folder (nothing lost), opened for nobody
        val pagesA = TestPages.make(context, 1)
        compose.runOnUiThread { engine.finish(ScanOutcome.Pages(pagesA)) }
        // the saving spinner goes in the same main-thread step that would open the PDF: after it, nothing is pending
        compose.waitUntil(20_000) { sink.announced.size == 1 && !compose.onAllNodesWithTagExists(ScanTags.SAVING) }
        compose.waitForIdle()
        assertEquals("Scan $today.pdf", sink.announced.single().name)
        assertTrue(sink.announced.single().isFile)
        assertNull("A's scan must not open while signed out", editor.opened)
        compose.onNodeWithTag(ScanTags.ALERT_FAILED).assertDoesNotExist()

        // person B signs in: A's scan still does not open; B's own scan works as usual
        signedIn.value = true
        compose.waitForIdle()
        assertNull("A's scan must not open for B", editor.opened)
        compose.onNodeWithTag(ScanTags.HOME_ENTRY).performClick()
        compose.waitUntil(5_000) { engine.starts.get() == 2 }
        val pagesB = TestPages.make(context, 1)
        compose.runOnUiThread { engine.finish(ScanOutcome.Pages(pagesB)) }
        compose.waitUntil(20_000) { editor.opened != null }
        assertEquals("Scan $today 2.pdf", editor.opened!!.name)
        assertEquals(1, editor.count.get())
        assertEquals("the editor is started from the main thread", 0, editor.offMainCalls.get())
    }

    @Test
    fun noScannerOnThisDeviceShowsTheHonestAlertAndHomeStays() {
        val editor = RecordingEditor()
        home(FakeScanEngine { ScanOutcome.Unavailable("no Google Play services") }, FakeGate(true), editor)

        compose.onNodeWithTag(ScanTags.HOME_ENTRY).performClick()
        compose.onNodeWithTag(ScanTags.ALERT_UNAVAILABLE).assertIsDisplayed()
        compose.onNodeWithText("Scanning isn't available").assertIsDisplayed()
        compose.onNodeWithTag(ScanTags.ALERT_OK).performClick()
        compose.onNodeWithTag(ScanTags.ALERT_UNAVAILABLE).assertDoesNotExist()
        compose.onNodeWithTag(ScanTags.HOME_ENTRY).assertIsDisplayed()
        assertNull(editor.opened)
    }

    @Test
    fun aPageThatCannotBeReadShowsCouldNotSaveAndLeavesNoFile() {
        val missing = android.net.Uri.fromFile(File(context.cacheDir, "fake_scanner_pages/gone.jpg"))
        val editor = RecordingEditor()
        home(FakeScanEngine { ScanOutcome.Pages(listOf(missing)) }, FakeGate(true), editor)

        compose.onNodeWithTag(ScanTags.HOME_ENTRY).performClick()
        compose.waitUntil(20_000) { compose.onAllNodesWithTagExists(ScanTags.ALERT_FAILED) }
        compose.onNodeWithText("Couldn't save the scan").assertIsDisplayed()
        assertNull(editor.opened)
        assertTrue(docs.listFiles().orEmpty().none { it.name.endsWith(".pdf") })
    }

    @Test
    fun cancellingTheScannerDoesNothing() {
        val editor = RecordingEditor()
        val engine = FakeScanEngine { ScanOutcome.Cancelled }
        home(engine, FakeGate(true), editor)

        compose.onNodeWithTag(ScanTags.HOME_ENTRY).performClick()
        compose.waitForIdle()
        assertEquals(1, engine.starts.get())
        assertNull(editor.opened)
        compose.onNodeWithTag(ScanTags.ALERT_UNAVAILABLE).assertDoesNotExist()
        compose.onNodeWithTag(ScanTags.ALERT_FAILED).assertDoesNotExist()
        // and it can be started again
        compose.onNodeWithTag(ScanTags.HOME_ENTRY).performClick()
        compose.waitForIdle()
        assertEquals(2, engine.starts.get())
    }

    @Test
    fun aBuildWithoutAScannerShowsNoScanEntry() {
        home(NoScanEngine, FakeGate(true), RecordingEditor())
        compose.onNodeWithTag(ScanTags.HOME_ENTRY).assertDoesNotExist()
    }

    @Test
    fun theBuildsOwnScannerMatchesTheBuildFlag() {
        // default build: no ML Kit and no entry; -Pxr.scan.mlkit=true: the ML Kit engine and an entry
        val engine = ScanFeature.engine()
        assertEquals(ScanFeature.mlKitShipped, engine.available)
        home(engine, FakeGate(true), RecordingEditor())
        if (ScanFeature.mlKitShipped) {
            compose.onNodeWithTag(ScanTags.HOME_ENTRY).assertIsDisplayed()
        } else {
            compose.onNodeWithTag(ScanTags.HOME_ENTRY).assertDoesNotExist()
        }
    }
}

private fun androidx.compose.ui.test.junit4.ComposeContentTestRule.onAllNodesWithTagExists(tag: String): Boolean =
    onAllNodes(androidx.compose.ui.test.hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty()
