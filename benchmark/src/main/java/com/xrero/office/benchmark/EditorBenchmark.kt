package com.xrero.office.benchmark

import androidx.benchmark.macro.BaselineProfileMode
import androidx.benchmark.macro.CompilationMode
import androidx.benchmark.macro.ExperimentalMetricApi
import androidx.benchmark.macro.StartupMode
import androidx.benchmark.macro.TraceSectionMetric
import androidx.benchmark.macro.junit4.MacrobenchmarkRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Time to editor ready, cold (no app process, no renderer): EditorActivity is started on a document and the clock
 * stops at "ready" - the document is on screen and can be edited (contract v2: the bridge sends it once the page shows
 * the document, F-017).
 *
 * Measured from the trace contract (docs/perf/trace-contract.json):
 *  - editorReadyFirstMs   = XR.editor.ready   (EditorActivity.onCreate -> ready)          target <= 5000 ms
 *  - editorLoadFirstMs    = XR.editor.load    (loadUrl -> ready: page + engine + x2t + layout + paint)
 *  - editorLoadedFirstMs  = XR.editor.loaded  (loadUrl -> the engine has the document: v1's "ready")
 *  - editorWebViewFirstMs = XR.editor.webview (WebView construction; Chromium load in a fresh process)
 *  - launch-<test>.json: Android's own "Displayed" (launch -> first frame) and "Fully drawn" (launch -> ready, the
 *    reportFullyDrawn at ready, process start included) per iteration, from the log (Env.systemLaunchTimes; not
 *    StartupTimingMetric, which fails the test when no frame follows reportFullyDrawn)
 *
 * Two documents: a new document (the app's Arabic blank, as "New" copies it) and a 50-page right-to-left Arabic
 * reading document with tables. Compiled with the baseline profile (= a Play install).
 *
 * When the build under test has no editor or does not implement the contract, the test is SKIPPED with the reason
 * (skip-<test>.json) - no number is reported for it.
 *
 * Instrumentation arguments of the A/B runs (.github/workflows/perf-fix.yml: two builds of the app alternately on
 * one emulator, without a generated baseline profile): `-e xr.profile optional` uses the baseline profile only when
 * the APK has one (default: required, = a Play install); `-e xr.settleMs N` waits N ms after "ready" before reading
 * the editor log, so the bridge's post-ready line ("perf-after": main-thread work after ready) is in launch-<test>.json.
 */
@OptIn(ExperimentalMetricApi::class)
@RunWith(AndroidJUnit4::class)
class EditorBenchmark {

    @get:Rule
    val rule = MacrobenchmarkRule()

    @Test
    fun editorReadyNewDocument() = editorReady("editorReadyNewDocument", Target.NEW_DOC)

    @Test
    fun editorReadyArabic50Pages() = editorReady("editorReadyArabic50Pages", Target.AR_50P)

    /**
     * The user's way in (fix/perf F-014, round 2): the app starts cold on Home, the user looks at it for
     * [HOME_MS] (`-e xr.homeMs N`), then opens the document (EditorActivity, as Home's tap does, in the app language:
     * English on the CI image). The clock is the same XR.editor.ready (the editor screen's onCreate -> on screen); a
     * build with the pre-warmed editor has loaded the editor page behind Home meanwhile, one without has not. The
     * app + renderer memory on Home just before the tap goes to launch-<test>.json (homeMemory).
     */
    @Test
    fun editorReadyFromHomeNewDocument() = editorReadyFromHome("editorReadyFromHomeNewDocument", Target.NEW_DOC)

    @Test
    fun editorReadyFromHomeArabic50Pages() = editorReadyFromHome("editorReadyFromHomeArabic50Pages", Target.AR_50P)

    private fun editorReadyFromHome(test: String, fixture: String) {
        Env.requireEditor(test)
        val home = args.getString("xr.homeMs")?.toLongOrNull() ?: HOME_MS
        var iteration = 0
        var path = ""
        val launches = JSONArray()
        rule.measureRepeated(
            packageName = Target.PACKAGE,
            metrics = listOf(
                TraceSectionMetric(Target.EDITOR_READY, TraceSectionMetric.Mode.First, "editorReady"),
                TraceSectionMetric(Target.EDITOR_LOAD, TraceSectionMetric.Mode.First, "editorLoad"),
                TraceSectionMetric(Target.EDITOR_LOADED, TraceSectionMetric.Mode.First, "editorLoaded"),
            ),
            compilationMode = CompilationMode.Partial(
                if (args.getString("xr.profile") == "optional") BaselineProfileMode.UseIfAvailable else BaselineProfileMode.Require
            ),
            startupMode = StartupMode.COLD,
            iterations = 5,
            setupBlock = {
                path = Env.stage(fixture, "perf-${iteration++}-$fixture")
            },
        ) {
            Env.launchHome()
            Thread.sleep(home)
            val memory = Env.memoryNow()
            Env.launchEditor(path, "en")
            checkNotNull(Env.waitFullyDrawn(READY_TIMEOUT_MS)) {
                "$test: the editor did not report ready (reportFullyDrawn) within $READY_TIMEOUT_MS ms on $path"
            }
            val settle = args.getString("xr.settleMs")?.toLongOrNull() ?: 0L
            if (settle > 0) Thread.sleep(settle)
            launches.put(
                Env.systemLaunchTimes().put("document", path).put("homeMs", home).put("homeMemory", memory)
                    .put("editorLog", JSONArray(Env.editorLog().take(120)))
            )
        }
        Env.write("launch-$test.json", JSONObject().put("test", test).put("runs", launches))
    }

    private fun editorReady(test: String, fixture: String) {
        Env.requireEditor(test)
        var iteration = 0
        var path = ""
        val launches = JSONArray()
        rule.measureRepeated(
            packageName = Target.PACKAGE,
            metrics = listOf(
                TraceSectionMetric(Target.EDITOR_READY, TraceSectionMetric.Mode.First, "editorReady"),
                TraceSectionMetric(Target.EDITOR_LOAD, TraceSectionMetric.Mode.First, "editorLoad"),
                TraceSectionMetric(Target.EDITOR_LOADED, TraceSectionMetric.Mode.First, "editorLoaded"),
                TraceSectionMetric(Target.EDITOR_WEBVIEW, TraceSectionMetric.Mode.First, "editorWebView"),
            ),
            compilationMode = CompilationMode.Partial(
                if (args.getString("xr.profile") == "optional") BaselineProfileMode.UseIfAvailable else BaselineProfileMode.Require
            ),
            startupMode = StartupMode.COLD,
            iterations = 5,
            setupBlock = {
                path = Env.stage(fixture, "perf-${iteration++}-$fixture")
            },
        ) {
            Env.launchEditor(path, "ar")
            checkNotNull(Env.waitFullyDrawn(READY_TIMEOUT_MS)) {
                "$test: the editor did not report ready (reportFullyDrawn) within $READY_TIMEOUT_MS ms on $path"
            }
            val settle = args.getString("xr.settleMs")?.toLongOrNull() ?: 0L
            if (settle > 0) Thread.sleep(settle)
            launches.put(
                Env.systemLaunchTimes().put("document", path).put("editorLog", JSONArray(Env.editorLog().take(120)))
            )
        }
        Env.write("launch-$test.json", JSONObject().put("test", test).put("runs", launches))
    }

    private val args get() = InstrumentationRegistry.getArguments()

    companion object {
        /** the editor's own watchdog reloads after 40 s and gives up after 2 reloads */
        const val READY_TIMEOUT_MS = 130_000L
        /** how long Home is on screen before the document is opened (editorReadyFromHome*) */
        const val HOME_MS = 8_000L
    }
}
