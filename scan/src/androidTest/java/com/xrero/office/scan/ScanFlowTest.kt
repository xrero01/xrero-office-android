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
 * "Scan <date>.pdf" in the documents folder -> the PDF editor. Plus the honest alerts and the wall queue.
 */
@RunWith(AndroidJUnit4::class)
class ScanFlowTest {

    @get:Rule
    val compose = createComposeRule()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var docs: File
    private val today = DateTimeFormatter.ofPattern("yyyy-MM-dd", Locale.ROOT).format(LocalDate.now())

    @Before
    fun setUp() {
        docs = File(context.filesDir, "scan-flow-${System.nanoTime()}/Documents")
    }

    @After
    fun tearDown() {
        docs.parentFile?.deleteRecursively()
        File(context.cacheDir, "fake_scanner_pages").deleteRecursively()
    }

    private fun home(engine: ScanEngine, gate: AccountGate, editor: EditorLauncher) {
        compose.setContent {
            MaterialTheme {
                val scan = rememberScanController(gate, editor, engine, docs)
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
        assertEquals(docs, pdf.parentFile)
        assertEquals("Scan $today.pdf", pdf.name)
        assertEquals(2, readPdf(pdf).pages)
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
