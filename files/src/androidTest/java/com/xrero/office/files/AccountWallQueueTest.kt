package com.xrero.office.files

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.xrero.office.files.Support.CapturingLauncher
import com.xrero.office.files.Support.TestGate
import com.xrero.office.files.Support.context
import com.xrero.office.files.Support.handOver
import com.xrero.office.files.Support.instrumentation
import com.xrero.office.files.Support.waitHandOverFinished
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Open-in requests wait behind the account wall (owner rule: the account is required everywhere, as on iOS). */
@RunWith(AndroidJUnit4::class)
class AccountWallQueueTest {
    private val gate = TestGate(open = false)
    private val launcher = CapturingLauncher()

    @Before
    fun setUp() {
        Support.cleanSlate()
        Support.install(gate, launcher)
    }

    @After
    fun tearDown() = Support.uninstall(launcher)

    @Test
    fun nothingOpensWhileSignedOut_theFileOpensAfterSignIn_andIsStillReadable() {
        handOver("VIEW", "ro", "Wall.docx")
        waitHandOverFinished()
        assertTrue("opened behind the wall", launcher.none(4))
        assertNotNull("not held behind the wall", XreroFiles.held)

        instrumentation.runOnMainSync { gate.signedIn.value = true }
        val r = launcher.next(10)
        assertEquals("Wall.docx", r.file.name)
        // the hand-over activity is long gone: the bytes still come through the kept grant
        val bytes = DocumentSession(context, r.file).let { s -> s.openInput().use { it.readBytes() }.also { s.close() } }
        assertTrue(bytes.isNotEmpty())
    }

    @Test
    fun theNewestRequestWins() {
        handOver("VIEW", "ro", "Older.docx")
        waitHandOverFinished()
        handOver("VIEW", "ro", "Newer.pdf")
        waitHandOverFinished()
        instrumentation.runOnMainSync { gate.signedIn.value = true }
        assertEquals("Newer.pdf", launcher.next(10).file.name)
        assertTrue(launcher.none(3))
    }

    @Test
    fun signedInButHomeNotShown_waitsForHome() {
        instrumentation.runOnMainSync { gate.signedIn.value = true }
        Support.uninstall(launcher)
        handOver("VIEW", "ro", "Later.xlsx")
        waitHandOverFinished()
        assertTrue(launcher.none(3))
        instrumentation.runOnMainSync { XreroFiles.attachLauncher(launcher) }
        assertEquals("Later.xlsx", launcher.next(10).file.name)
    }
}
