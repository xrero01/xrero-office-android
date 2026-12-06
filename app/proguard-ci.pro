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
# F-014 round 2: the typing-safety test in a pre-warmed editor starts / releases the warm page behind Home itself
-keep class com.xrero.office.editor.EditorWarmup { *; }
-keep class com.xrero.office.editor.EditorWarmup$* { *; }
-keep class com.xrero.office.MainActivity { public *; }
-keep class com.xrero.office.bridge.WebViewSupport { *; }
-keep class com.xrero.office.bridge.WebViewSupport$Companion { *; }
# the one WebView gate (engine WebViewGateTest runs in the ciRelease suite): R8 made the object static and dropped
# WebViewGate.INSTANCE - build run 47650319965 died with NoSuchFieldError (scripts/gates/dexlink.py did not see it)
-keep class com.xrero.office.webview.WebViewGate { *; }
-keep class com.xrero.office.webview.WebViewGate$* { *; }
-keep class com.xrero.office.files.** { public *; }
-keep class com.xrero.office.editor.chrome.** { public *; }
-keep class kotlin.** { *; }
-keep class androidx.core.content.** { *; }
-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod

# The libraries the test APK shares with the app are NOT in the test APK (AGP leaves them out: the app has them), so
# every class of theirs the tests use must survive R8 in the app - R8 removed these (run 47626111711: all four
# ciRelease runs died in AndroidJUnitRunner.onCreate, NoClassDefFoundError androidx.tracing.Trace). The list is what
# scripts/gates/dexlink.py found missing in that build (82), plus the 3 the next build dropped once those were kept
# (run 47630459596: ComposablesKt, ComposableLambdaKt, SemanticsOwnerKt - R8 inlined them away). Together they are
# every library class the test APK refers to (outside kotlin.** and androidx.core.content.**, kept above), so R8 can
# no longer remove one of them. build.yml runs the same check on every ciRelease APK set: a test that starts using
# another shared class fails there, before any emulator, naming the class to add here.
-keep class androidx.compose.runtime.ComposablesKt { *; }
-keep class androidx.compose.runtime.CompositionLocal { *; }
-keep class androidx.compose.runtime.CompositionLocalKt { *; }
-keep class androidx.compose.runtime.MonotonicFrameClock$DefaultImpls { *; }
-keep class androidx.compose.runtime.RecomposeScopeImplKt { *; }
-keep class androidx.compose.runtime.ScopeUpdateScope { *; }
-keep class androidx.compose.runtime.SnapshotMutationPolicy { *; }
-keep class androidx.compose.runtime.SnapshotStateKt { *; }
-keep class androidx.compose.runtime.Updater { *; }
-keep class androidx.compose.runtime.internal.ComposableLambda { *; }
-keep class androidx.compose.runtime.internal.ComposableLambdaKt { *; }
-keep class androidx.compose.runtime.snapshots.Snapshot$Companion { *; }
-keep class androidx.compose.ui.ComposedModifierKt { *; }
-keep class androidx.compose.ui.geometry.Offset$Companion { *; }
-keep class androidx.compose.ui.geometry.OffsetKt { *; }
-keep class androidx.compose.ui.geometry.RectKt { *; }
-keep class androidx.compose.ui.graphics.AndroidImageBitmap_androidKt { *; }
-keep class androidx.compose.ui.input.key.Key$Companion { *; }
-keep class androidx.compose.ui.input.key.KeyEvent_androidKt { *; }
-keep class androidx.compose.ui.input.key.Key_androidKt { *; }
-keep class androidx.compose.ui.input.pointer.util.VelocityTracker { *; }
-keep class androidx.compose.ui.layout.LayoutCoordinatesKt { *; }
-keep class androidx.compose.ui.layout.LayoutInfo { *; }
-keep class androidx.compose.ui.layout.LayoutModifierKt { *; }
-keep class androidx.compose.ui.layout.SubcomposeLayoutKt { *; }
-keep class androidx.compose.ui.platform.InfiniteAnimationPolicy { *; }
-keep class androidx.compose.ui.platform.InfiniteAnimationPolicy$DefaultImpls { *; }
-keep class androidx.compose.ui.platform.PlatformTextInputInterceptor { *; }
-keep class androidx.compose.ui.platform.PlatformTextInputMethodRequest { *; }
-keep class androidx.compose.ui.platform.PlatformTextInputSession { *; }
-keep class androidx.compose.ui.platform.ViewRootForTest { *; }
-keep class androidx.compose.ui.platform.ViewRootForTest$Companion { *; }
-keep class androidx.compose.ui.platform.WindowRecomposerFactory { *; }
-keep class androidx.compose.ui.semantics.SemanticsConfigurationKt { *; }
-keep class androidx.compose.ui.semantics.SemanticsOwnerKt { *; }
-keep class androidx.compose.ui.text.font.FontFamilyResolver_androidKt { *; }
-keep class androidx.compose.ui.text.input.ImeAction$Companion { *; }
-keep class androidx.compose.ui.unit.AndroidDensity_androidKt { *; }
-keep class androidx.compose.ui.unit.Constraints$Companion { *; }
-keep class androidx.compose.ui.unit.DensityKt { *; }
-keep class androidx.compose.ui.unit.Dp$Companion { *; }
-keep class androidx.compose.ui.unit.DpRect { *; }
-keep class androidx.compose.ui.unit.IntSizeKt { *; }
-keep class androidx.compose.ui.util.MathHelpersKt { *; }
-keep class androidx.compose.ui.window.DialogWindowProvider { *; }
-keep class androidx.concurrent.futures.CallbackToFutureAdapter { *; }
-keep class androidx.concurrent.futures.CallbackToFutureAdapter$Completer { *; }
-keep class androidx.concurrent.futures.CallbackToFutureAdapter$Resolver { *; }
-keep class androidx.concurrent.futures.DirectExecutor { *; }
-keep class androidx.core.os.ConfigurationCompat { *; }
-keep class androidx.core.view.ViewConfigurationCompat { *; }
-keep class androidx.core.view.ViewGroupKt { *; }
-keep class androidx.lifecycle.ViewTreeLifecycleOwner { *; }
-keep class androidx.tracing.Trace { *; }
-keep class com.xrero.office.MainActivity$Companion { *; }
-keep class com.xrero.office.home.HomeTags { *; }
-keep class kotlinx.coroutines.BuildersKt { *; }
-keep class kotlinx.coroutines.CancellableContinuation$DefaultImpls { *; }
-keep class kotlinx.coroutines.CancellableContinuationKt { *; }
-keep class kotlinx.coroutines.CompletableJob { *; }
-keep class kotlinx.coroutines.CoroutineExceptionHandler$DefaultImpls { *; }
-keep class kotlinx.coroutines.DebugKt { *; }
-keep class kotlinx.coroutines.Deferred { *; }
-keep class kotlinx.coroutines.Delay$DefaultImpls { *; }
-keep class kotlinx.coroutines.DelayWithTimeoutDiagnostics { *; }
-keep class kotlinx.coroutines.ExecutorsKt { *; }
-keep class kotlinx.coroutines.Job$DefaultImpls { *; }
-keep class kotlinx.coroutines.JobKt { *; }
-keep class kotlinx.coroutines.MainCoroutineDispatcher { *; }
-keep class kotlinx.coroutines.SupervisorKt { *; }
-keep class kotlinx.coroutines.YieldKt { *; }
-keep class kotlinx.coroutines.channels.ChannelKt { *; }
-keep class kotlinx.coroutines.debug.internal.DebugProbesImpl { *; }
-keep class kotlinx.coroutines.internal.CoroutineExceptionHandlerImpl_commonKt { *; }
-keep class kotlinx.coroutines.internal.ExceptionSuccessfullyProcessed { *; }
-keep class kotlinx.coroutines.internal.MainDispatcherFactory { *; }
-keep class kotlinx.coroutines.internal.MainDispatcherFactory$DefaultImpls { *; }
-keep class kotlinx.coroutines.internal.MainDispatchersKt { *; }
-keep class kotlinx.coroutines.internal.MissingMainCoroutineDispatcherFactory { *; }
-keep class kotlinx.coroutines.internal.ThreadSafeHeapNode { *; }
-keep class kotlinx.coroutines.selects.OnTimeoutKt { *; }
-keep class kotlinx.coroutines.selects.SelectBuilder { *; }
-keep class kotlinx.coroutines.selects.SelectClause0 { *; }
-keep class kotlinx.coroutines.selects.SelectClause1 { *; }
-keep class kotlinx.coroutines.selects.SelectImplementation { *; }
