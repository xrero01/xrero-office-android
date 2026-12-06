# CI ONLY - the androidTest APK of build type ciRelease (build.yml, -Pxr.testBuildType=ciRelease). AGP runs a minified
# tested build's test APK through R8 too (minifyCiReleaseAndroidTestWithR8, the app's mapping applied), with these rules.
# androidx.test refers to compile-time-only annotations that are on no runtime classpath:
-dontwarn com.google.errorprone.annotations.**
-dontwarn javax.lang.model.element.Modifier
# JUnit finds the tests by reflection, the system starts the test keyboards from the test manifest: keep the test code
# and the test libraries whole (what R8 does to the APP is what this build type is for, not the tests)
-keep class com.xrero.office.** { *; }
-keep class androidx.test.** { *; }
-keep class org.junit.** { *; }
-keep class junit.** { *; }
-keep class org.hamcrest.** { *; }
-keep class androidx.compose.ui.test.** { *; }
-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod
