package com.xrero.office.benchmark

import androidx.benchmark.macro.BaselineProfileMode
import androidx.benchmark.macro.CompilationMode
import androidx.benchmark.macro.StartupMode
import androidx.benchmark.macro.StartupTimingMetric
import androidx.benchmark.macro.junit4.MacrobenchmarkRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Cold start to Home: the app's process does not exist, the launcher icon is tapped (launch intent), and the clock
 * stops at the first frame of the first screen (StartupTimingMetric: timeToInitialDisplayMs; timeToFullDisplayMs as
 * well once the first screen calls reportFullyDrawn). Target: median <= 2000 ms on the CI emulator (scripts/perf/report.py).
 *
 * Two compilation states:
 *  - BaselineProfile = what a Play install runs (Play applies the bundle's baseline profile at install time);
 *  - NoProfile       = the worst case (nothing compiled ahead of time; JIT only).
 *
 * "Home" is whatever MainActivity shows first. On main that is the M0 Home; with the account wall (feat/ui) a fresh
 * install shows the wall - the signed-in Home needs a benchmark build with a test session (docs/perf/PERF.md).
 */
@RunWith(AndroidJUnit4::class)
class StartupBenchmark {

    @get:Rule
    val rule = MacrobenchmarkRule()

    @Test
    fun coldStartToHomeBaselineProfile() = coldStart(CompilationMode.Partial(BaselineProfileMode.Require))

    @Test
    fun coldStartToHomeNoProfile() = coldStart(CompilationMode.None())

    private fun coldStart(mode: CompilationMode) = rule.measureRepeated(
        packageName = Target.PACKAGE,
        metrics = listOf(StartupTimingMetric()),
        compilationMode = mode,
        startupMode = StartupMode.COLD,
        iterations = 10,
        setupBlock = { pressHome() },
    ) {
        startActivityAndWait()
    }
}
