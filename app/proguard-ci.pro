# CI ONLY - build type ciRelease (never uploaded, never shipped; the release build has proguard-rules.pro alone).
# The instrumented engine tests run against what R8 makes of the app. R8 removes code that only the tests use, and the
# test APK uses the app's own copy of every library both share (Kotlin, AndroidX core): those are kept here, the rest
# of the app is shrunk and obfuscated exactly as in the release.
-keep class com.xrero.office.editor.EditorActivity { public *; }
-keep class com.xrero.office.editor.EditorActivity$Companion { *; }
-keep class com.xrero.office.editor.EditorEngine { public *; }
-keep class com.xrero.office.editor.Blanks { *; }
-keep class com.xrero.office.editor.OfficeKind { *; }
-keep class com.xrero.office.editor.EditorDocument { public *; }
-keep class com.xrero.office.editor.EditorDocument$Companion { *; }
-keep class com.xrero.office.editor.EditorSessions { *; }
-keep class com.xrero.office.bridge.WebViewSupport { *; }
-keep class com.xrero.office.bridge.WebViewSupport$Companion { *; }
-keep class com.xrero.office.files.** { public *; }
-keep class com.xrero.office.editor.chrome.** { public *; }
-keep class kotlin.** { *; }
-keep class androidx.core.content.** { *; }
-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod
