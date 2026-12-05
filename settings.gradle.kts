pluginManagement {
    repositories {
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
                includeGroupByRegex("androidx.*")
            }
        }
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "xrero-office-android"

// app: the Kotlin + Compose application (com.xrero.office)
// editors: install-time asset pack "editors" = the web editors, x2t, fonts and templates (plan section 5);
//          its assets/web folder is filled by scripts/assemble_web.sh and never committed
include(":app", ":editors")

// benchmark: Macrobenchmark tests + the Baseline Profile generator for :app (docs/perf/PERF.md); a com.android.test
//            module targeting :app, never part of a release bundle
include(":benchmark")

// files: the files layer (open-in, "Xrero Office" in the system Files app, Recent, Save As / Export, share), merged
//        into :app. files-fixtures: a TEST-ONLY second app that hands documents over (feat/files CI passes
//        -PxrFilesFixtures=true); never part of the product build.
include(":files")
if (providers.gradleProperty("xrFilesFixtures").orNull == "true") include(":files-fixtures")

// scan: Scan to PDF (plan M7) - its own module so the scanner stays one build flag (-Pxr.scan.mlkit=true)
include(":scan")

// editor-chrome: the native editor chrome (Compose top bar, menus, sheets, bars), driven through EditorBridge
include(":editor-chrome")

// qa-tests: the control-matrix instrumented tests (docs/qa/CONTROL-MATRIX.md), a com.android.test module targeting :app
include(":qa-tests")

// ui: the design system (Material 3 tokens) and the native screens - account wall, account sheet, Home, template
//     gallery, Settings, About & Licences (plan sections 8 and 9, milestones M2 + M3). A library of its own so it
//     builds and tests (Robolectric + Roborazzi) without the engine; the editor is reached through EditorLauncher.
include(":ui")
