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
