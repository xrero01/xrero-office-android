// Top-level build file. Versions live in gradle/libs.versions.toml.
plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.asset.pack) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.android.test) apply false      // :benchmark (Macrobenchmark + Baseline Profile generator)
    alias(libs.plugins.baselineprofile) apply false
}
