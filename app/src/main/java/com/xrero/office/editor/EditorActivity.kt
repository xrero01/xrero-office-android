package com.xrero.office.editor

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.addCallback
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import com.xrero.office.BuildConfig
import com.xrero.office.R
import com.xrero.office.bridge.WebViewSupport
import com.xrero.office.design.XreroTheme
import java.io.File

/**
 * One open document (plan 2.2: iOS EditorScreen + EditorWebView). M1 engine spike: the editor page full screen
 * between the system bars - the native chrome (top bar, ⋮ menu, sheets) arrives with M4 (feat/editor-chrome).
 *
 * Opened with [intent]: an app file ([EXTRA_FILE], files/Documents/...) or a content:// document (intent data), an
 * optional title and editor language. The manifest declares configChanges for everything that would recreate the
 * activity, so rotating, folding, resizing or switching dark mode never reloads the editor (a reload loses undo and
 * the selection; plan 2.3). The document is saved when the screen goes to the background (ON_STOP) and on Back.
 */
class EditorActivity : ComponentActivity() {

    /** the open document's engine; null when the intent named nothing this app can open */
    var engine: EditorEngine? = null
        private set

    /** false when Android System WebView is too old: the screen asks for an update instead */
    var editorStarted = false
        private set

    private var pickDone: ((Uri?) -> Unit)? = null
    private val photoPicker = registerForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        val done = pickDone
        pickDone = null
        done?.invoke(uri)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val doc = documentOf(intent)
        if (doc == null) {
            Toast.makeText(this, R.string.xr_editor_cannot_open, Toast.LENGTH_LONG).show()
            finish()
            return
        }
        val lang = intent.getStringExtra(EXTRA_LANG)?.takeIf { it == "ar" || it == "en" }
            ?: if (resources.configuration.locales[0].language == "ar") "ar" else "en"
        val forceBase64 = BuildConfig.DEBUG && intent.getBooleanExtra(EXTRA_FORCE_BASE64, false)
        val e = EditorEngine(this, doc, lang, forceBase64)
        e.pickImage = { done ->
            pickDone = done
            photoPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
        }
        engine = e
        editorStarted = e.start()
        setContent {
            XreroTheme {
                EditorScreen(
                    engine = e,
                    started = editorStarted,
                    onBack = { finish() },
                    onShare = { share(doc) },
                    onUpdateWebView = { openPlay(e.support) },
                )
            }
        }
        // Back: save (only if something changed), then leave. M4 puts "close an open web menu first" in front of it.
        onBackPressedDispatcher.addCallback(this) {
            if (e.ready && !e.tooLarge.value) e.requestSave(onlyIfModified = true) { finish() } else finish()
        }
    }

    override fun onStart() {
        super.onStart()
        engine?.visible = true
    }

    override fun onStop() {
        engine?.saveOnStop()                 // plan 2.2: Lifecycle ON_STOP -> save
        engine?.visible = false
        super.onStop()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        engine?.onConfigurationChanged()     // light / dark without a reload
    }

    override fun onDestroy() {
        engine?.destroy()
        super.onDestroy()
    }

    private fun documentOf(i: Intent): EditorDocument? {
        val title = i.getStringExtra(EXTRA_TITLE)
        val path = i.getStringExtra(EXTRA_FILE)
        if (path != null) {
            val f = File(path)
            // by path: only the app's own files
            if (!f.canonicalPath.startsWith(filesDir.canonicalPath + File.separator) || !f.isFile) return null
            return EditorDocument.ofFile(f, title)
        }
        val uri = i.data ?: return null
        return if (uri.scheme == "content") EditorDocument.ofUri(this, uri, title) else null
    }

    /** Too large: hand the last saved version to another app (an app file needs the files provider: M3/M4). */
    private fun share(doc: EditorDocument) {
        val uri = doc.uri ?: return
        val send = Intent(Intent.ACTION_SEND).setType(doc.kind.mime).putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        startActivity(Intent.createChooser(send, doc.name))
    }

    private fun openPlay(s: WebViewSupport) {
        val pkg = if (s.packageName == "com.google.android.webview" || s.packageName == "com.android.chrome") s.packageName
        else WebViewSupport.PLAY_WEBVIEW
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=$pkg")))
        } catch (e: ActivityNotFoundException) {
            try {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://play.google.com/store/apps/details?id=$pkg")))
            } catch (e2: ActivityNotFoundException) {
                Toast.makeText(this, s.describe(), Toast.LENGTH_LONG).show()
            }
        }
    }

    companion object {
        /** absolute path of an app file (files/...) to open */
        const val EXTRA_FILE = "com.xrero.office.extra.FILE"
        /** the name shown and used for Save As copies (default: the file's own name) */
        const val EXTRA_TITLE = "com.xrero.office.extra.TITLE"
        /** "en" | "ar": the editor's language (default: the app's language) */
        const val EXTRA_LANG = "com.xrero.office.extra.LANG"
        /** debug builds only: send saved bytes as base64 chunks even when ArrayBuffer messages work (M1 measurement) */
        const val EXTRA_FORCE_BASE64 = "com.xrero.office.extra.FORCE_BASE64"

        fun intent(context: Context, file: File, lang: String? = null): Intent =
            Intent(context, EditorActivity::class.java).putExtra(EXTRA_FILE, file.absolutePath).apply {
                if (lang != null) putExtra(EXTRA_LANG, lang)
            }
    }
}
