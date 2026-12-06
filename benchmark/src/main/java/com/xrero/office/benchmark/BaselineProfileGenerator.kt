package com.xrero.office.benchmark

import androidx.benchmark.macro.junit4.BaselineProfileRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Generates the app's Baseline Profile (plan M6): the classes and methods the user journeys below run are compiled
 * ahead of time at install, instead of being interpreted / JIT-compiled on every cold start.
 *
 * Runs against nonMinifiedRelease on a CI emulator (.github/workflows/perf.yml, job "profile"); the result is
 * committed as app/src/release/generated/baselineProfiles/baseline-prof.txt and packed into release bundles
 * (profileinstaller installs it for adb installs; Play does it itself).
 *
 * Journeys: cold start to Home (also the startup profile), and - once the editor implements the trace contract - open
 * a new document in the editor until it is ready. The editor journey is skipped otherwise (it has no ready signal).
 */
@RunWith(AndroidJUnit4::class)
class BaselineProfileGenerator {

    @get:Rule
    val rule = BaselineProfileRule()

    @Test
    fun startup() = rule.collect(packageName = Target.PACKAGE, includeInStartupProfile = true) {
        pressHome()
        startActivityAndWait { it.putExtra(Target.EXTRA_TEST_SESSION, true) }
        device.waitForIdle()
    }

    @Test
    fun openNewDocument() {
        Env.requireEditor("openNewDocument")
        var n = 0
        rule.collect(packageName = Target.PACKAGE, maxIterations = 5, stableIterations = 2) {
            val path = Env.stage(Target.NEW_DOC, "perf-profile-${n++}.docx")
            Env.launchEditor(path, "ar")
            checkNotNull(Env.waitFullyDrawn(EditorBenchmark.READY_TIMEOUT_MS)) { "openNewDocument: editor not ready" }
        }
    }
}
