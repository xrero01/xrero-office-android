# Xrero Office - R8 keep rules for the RELEASE build (owned by the release track, feat/release).
# Used together with proguard-android-optimize.txt and app/proguard-rules.pro (see app/build.gradle.kts).

# --- WebView JavaScript bridge -------------------------------------------------------------------------------
# WebView finds @JavascriptInterface methods by name at run time and checks the annotation by reflection:
# keep both the methods (unrenamed) and the runtime annotations.
-keepattributes RuntimeVisibleAnnotations,AnnotationDefault
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}
# The bridge (WebViewCompat.addWebMessageListener / addDocumentStartJavaScript, WebViewAssetLoader path handlers)
# is wired up in code, not by reflection, so R8 may shrink it normally. Its class and member names stay readable
# so bridge errors reported from JS ("xr" messages) and crash traces match the source without the mapping file.
-keepnames class com.xrero.office.bridge.** { *; }
-keepnames class com.xrero.office.**.bridge.** { *; }

# --- Crash reports -------------------------------------------------------------------------------------------
# Play Console de-obfuscates with mapping.txt (published next to every release AAB); keep line numbers.
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile
