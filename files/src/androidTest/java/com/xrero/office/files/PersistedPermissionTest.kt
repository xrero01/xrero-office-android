package com.xrero.office.files

import android.provider.Settings
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.xrero.office.files.Support.CapturingLauncher
import com.xrero.office.files.Support.TestGate
import com.xrero.office.files.Support.context
import com.xrero.office.files.Support.fixtureUri
import com.xrero.office.files.Support.handOver
import com.xrero.office.files.Support.readUri
import com.xrero.office.files.Support.waitHandOverFinished
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

private const val MARKER = "xr-test-reboot.txt"

private fun marker() = File(context.noBackupFilesDir, MARKER)
private fun bootCount() = Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, -1)
private val BUDGET get() = fixtureUri("rw", "Budget.xlsx")
private val GLANCE get() = fixtureUri("ro", "Glance.docx")

/**
 * Phase A (before the reboot): a persistable grant is persisted and backs a Recent row; a transient one is kept by a
 * self-grant. A fresh Recent list read from disk (a process restart) still reopens and writes the persisted file.
 * The CI script then reboots the emulator and runs [PersistedPermissionPhaseBTest].
 */
@RunWith(AndroidJUnit4::class)
class PersistedPermissionPhaseATest {
    private val gate = TestGate(open = true)
    private val launcher = CapturingLauncher()

    @Before
    fun setUp() {
        Support.cleanSlate()
        Support.install(gate, launcher)
    }

    @After
    fun tearDown() = Support.uninstall(launcher)

    @Test
    fun persistableGrantIsPersisted_survivesAProcessRestart_andTheTransientOneIsKeptForNow() {
        handOver("VIEW", "rw", "Budget.xlsx", write = true, persist = true)
        val r = launcher.next()
        waitHandOverFinished()
        assertTrue("not persisted", r.file.persisted)
        assertEquals(Origin.ORIGINAL, r.file.origin)
        val held = context.contentResolver.persistedUriPermissions.firstOrNull { it.uri == BUDGET }
        assertNotNull("no persisted permission", held)
        assertTrue(held!!.isReadPermission && held.isWritePermission)
        DocumentSession(context, r.file).close()            // opening lists it in Recent

        handOver("VIEW", "ro", "Glance.docx")
        val t = launcher.next()
        waitHandOverFinished()
        assertFalse(t.file.persisted)
        DocumentSession(context, t.file).close()

        // process restart simulation: a new Recent list from disk
        val fresh = RecentFiles.reloadFromDisk(context)
        val rows = fresh.items.value.associateBy { it.key }
        assertTrue(rows[BUDGET.toString()]!!.persisted)
        assertFalse(rows[GLANCE.toString()]!!.persisted)
        val reopened = fresh.resolve(rows[BUDGET.toString()]!!)
        assertNotNull("persisted row does not reopen", reopened)
        assertEquals(Origin.ORIGINAL, reopened!!.origin)
        val bytes = Support.docxWithThumbnail("before reboot " + System.nanoTime())
        val s = DocumentSession(context, reopened)
        assertTrue(s.save(bytes) is SaveResult.Saved)
        s.close()
        assertArrayEquals(bytes, readUri(BUDGET))

        marker().writeText("${bootCount()}\n${VerifiedWrite.hex(VerifiedWrite.sha256(bytes))}\n")
        Log.i(Support.TAG, "phase A done, boot count ${bootCount()}")
    }
}

/**
 * Phase B (after `adb reboot`, see scripts/files/device-tests.sh): the persisted permission and the Recent row came
 * back, the file reads and writes in place; the transient row is gone (its grant ended with the reboot).
 * Skipped when phase A did not run first.
 */
@RunWith(AndroidJUnit4::class)
class PersistedPermissionPhaseBTest {
    @Test
    fun afterAReboot_thePersistedFileReopensAndSaves_andTheTransientRowIsGone() {
        assumeTrue("phase A did not run", marker().isFile)
        val (bootBefore, hashBefore) = marker().readLines().let { it[0].toInt() to it[1] }
        val rebooted = bootCount() > bootBefore
        Log.i(Support.TAG, "phase B: boot count $bootBefore -> ${bootCount()} (rebooted=$rebooted)")

        val held = context.contentResolver.persistedUriPermissions.firstOrNull { it.uri == BUDGET }
        assertNotNull("the persisted permission did not survive", held)
        assertTrue(held!!.isReadPermission && held.isWritePermission)

        val recents = RecentFiles.reloadFromDisk(context)
        val kept = recents.refresh().map { it.key }
        assertTrue("the persisted row was dropped: $kept", kept.contains(BUDGET.toString()))
        if (rebooted) assertFalse("a transient row outlived the reboot: $kept", kept.contains(GLANCE.toString()))

        val row = recents.items.value.first { it.key == BUDGET.toString() }
        val ref = recents.resolve(row)
        assertNotNull(ref)
        val s = DocumentSession(context, ref!!)
        val now = s.openInput().use { it.readBytes() }
        assertEquals("the file changed across the reboot", hashBefore, VerifiedWrite.hex(VerifiedWrite.sha256(now)))
        val after = Support.docxWithThumbnail("after reboot " + System.nanoTime())
        assertTrue(s.save(after) is SaveResult.Saved)
        s.close()
        assertArrayEquals(after, readUri(BUDGET))
        // the CI script passes -e xrRequireReboot true: there, phase B must really run after a reboot
        val required = InstrumentationRegistry.getArguments().getString("xrRequireReboot") == "true"
        if (required) assertTrue("no reboot happened between phase A and phase B", rebooted)
        marker().delete()
    }
}
