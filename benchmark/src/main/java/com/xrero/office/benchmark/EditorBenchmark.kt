package com.xrero.office.benchmark

import androidx.benchmark.macro.BaselineProfileMode
import androidx.benchmark.macro.CompilationMode
import androidx.benchmark.macro.ExperimentalMetricApi
import androidx.benchmark.macro.StartupMode
import androidx.benchmark.macro.TraceSectionMetric
import androidx.benchmark.macro.junit4.MacrobenchmarkRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Time to editor ready, cold (no app process, no renderer): EditorActivity is started on a document and the clock
 * stops when xr-host.js says "ready" - the document is on screen and can be edited.
 *
 * Measured from the trace contract (docs/perf/trace-contract.json):
 *  - editorReadyFirstMs   = XR.editor.ready   (EditorActivity.onCreate -> ready)          target <= 5000 ms
 *  - editorLoadFirstMs    = XR.editor.load    (loadUrl -> ready: page + engine + x2t + layout)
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
                TraceSectionMetric(Target.EDITOR_WEBVIEW, TraceSectionMetric.Mode.First, "editorWebView"),
            ),
            compilationMode = CompilationMode.Partial(BaselineProfileMode.Require),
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
            launches.put(
                Env.systemLaunchTimes().put("document", path).put("editorLog", JSONArray(Env.editorLog().take(60)))
            )
        }
        Env.write("launch-$test.json", JSONObject().put("test", test).put("runs", launches))
    }

    companion object {
        /** the editor's own watchdog reloads after 40 s and gives up after 2 reloads */
        const val READY_TIMEOUT_MS = 130_000L
    }
}
