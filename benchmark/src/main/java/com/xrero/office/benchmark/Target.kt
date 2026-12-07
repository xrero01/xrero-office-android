package com.xrero.office.benchmark

/**
 * The app under test, as the tests see it from outside: names only (this module never links the app's code).
 * The trace contract half must equal docs/perf/trace-contract.json and app/.../perf/PerfTrace.kt
 * (scripts/perf/check_trace_contract.py checks all three in CI).
 */
object Target {
    const val PACKAGE = "com.xrero.office"

    /** the launcher activity: the account wall or Home (where the editor page is pre-warmed, fix/perf F-014) */
    const val MAIN_ACTIVITY = "com.xrero.office.MainActivity"

    // the editor screen (feat/engine: app/.../editor/EditorActivity.kt) - not exported, started as root on the CI image
    const val EDITOR_ACTIVITY = "com.xrero.office.editor.EditorActivity"
    const val EXTRA_FILE = "com.xrero.office.extra.FILE"
    const val EXTRA_LANG = "com.xrero.office.extra.LANG"
    /**
     * Boolean extra of the app's CI test session (app/src/debug/.../TestSession.kt, feat/ui): a launch with it is signed
     * in with a local test account, past the account wall, and nothing is sent to xrero.com. Every launch of these
     * tests passes it. Builds whose TestSession is the release no-op ignore it (the wall stays); the perf CI's
     * engine-contract rows switch it on in the runner (scripts/perf/engine_trace_preview.py, docs/perf/PERF.md).
     */
    const val EXTRA_TEST_SESSION = "XR_TEST_SESSION"
    // EditorEngine's log tag (EditorEngine.TAG): read only for the CI diagnostic phase rows, never for a verdict
    const val EDITOR_LOG_TAG = "XrEditor"

    // trace contract v2 (docs/perf/trace-contract.json): v1 + XR.editor.loaded, and "ready" = on screen (F-017)
    const val CONTRACT_VERSION = 2
    const val META_CONTRACT = "com.xrero.office.perf.TRACE_CONTRACT"
    const val EDITOR_READY = "XR.editor.ready"
    const val EDITOR_LOAD = "XR.editor.load"
    const val EDITOR_LOADED = "XR.editor.loaded"
    const val EDITOR_WEBVIEW = "XR.editor.webview"

    // documents pushed by scripts/perf/run-perf.sh
    const val FIXTURES = "/data/local/tmp/xr-perf"
    /** the app's own Arabic blank (web/templates/ar/new.docx): what "New document" copies */
    const val NEW_DOC = "new_ar.docx"
    /** 50 pages of right-to-left Arabic with tables (scripts/perf/fixtures/ar_reading_50p.docx, scripts/perf/make_arabic_50p.py) */
    const val AR_50P = "ar_reading_50p.docx"

    /** plan target: editor ready (document on screen, editable) within 5 s */
    const val EDITOR_READY_TARGET_MS = 5_000L
}
