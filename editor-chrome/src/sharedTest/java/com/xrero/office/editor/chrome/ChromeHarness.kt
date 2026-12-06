package com.xrero.office.editor.chrome

import android.graphics.Bitmap
import android.util.Base64
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.unit.dp
import com.xrero.office.editor.chrome.bridge.EditorState
import com.xrero.office.editor.chrome.testing.FakeEditorBridge
import com.xrero.office.editor.chrome.ui.XreroChromeTheme
import java.io.ByteArrayOutputStream

/** The app side the chrome calls, recorded. */
class RecordingHost(withFileOps: Boolean = true) : EditorChromeHost {
    val log = mutableListOf<String>()
    var renameAnswer: (String) -> RenameResult = { RenameResult.Renamed("$it.docx") }
    var duplicateAnswer: (String) -> String? = { "$it.docx" }
    var moveAnswer: String? = "Moved.docx"
    var info: DocFileInfo? = DocFileInfo("Letter.docx", 24_576, "Xrero Office", 1_765_000_000_000)

    override fun leave() { log += "leave" }
    override fun shareDocument() { log += "share" }
    override fun openAccount() { log += "account" }
    override fun signOut() { log += "signout" }
    override fun openAbout() { log += "about" }
    override fun switchLanguage(lang: String) { log += "lang:$lang" }
    override fun onFirstEdit() { log += "edited" }
    override fun shareExport(file: java.io.File) { log += "export:" + file.path }
    override fun fileInfo(): DocFileInfo? = info
    override fun showInFiles(): Boolean { log += "files"; return true }

    override val fileOps: FileOps? = if (!withFileOps) null else object : FileOps {
        override fun rename(newBaseName: String, done: (RenameResult) -> Unit) { log += "rename:$newBaseName"; done(renameAnswer(newBaseName)) }
        override fun duplicate(copyBaseName: String, done: (String?) -> Unit) { log += "duplicate:$copyBaseName"; done(duplicateAnswer(copyBaseName)) }
        override fun move(done: (String?) -> Unit) { log += "move"; done(moveAnswer) }
    }
}

/** One chrome on screen with a fake bridge. */
class Chrome(
    val bridge: FakeEditorBridge,
    val host: RecordingHost,
) {
    lateinit var session: EditorChromeSession
}

/**
 * Puts the editor chrome for [kind] on screen with a fake bridge and a stand-in page. The page is a plain drawing
 * (no web view): what the screenshots show around it is the chrome.
 */
fun ComposeContentTestRule.chrome(
    kind: DocKind,
    fileName: String = "Letter." + kind.ext,
    lang: String = "en",
    reading: Boolean = false,
    dark: Boolean = false,
    state: EditorState = EditorState(),
    formulaKeyRow: Boolean = false,
    host: RecordingHost = RecordingHost(),
    ready: Boolean = true,
    bridge: FakeEditorBridge = FakeEditorBridge(state),
): Chrome {
    val c = Chrome(bridge, host)
    val model = if (kind.hasReadingView) ReadingModel(available = true, reading = reading) else ReadingModel.OFF
    setContent {
        XreroChromeTheme(dark) {
            val s = rememberEditorChromeSession(bridge, kind, fileName, lang, model, fileId = "content://test/$fileName", formulaKeyRow = formulaKeyRow)
            c.session = s
            EditorChrome(s, host) { m -> FakePage(kind, m) }
        }
    }
    waitForIdle()
    if (ready) {
        bridge.event("ready")
        waitForIdle()
    }
    bridge.clear()
    return c
}

/** A stand-in for the editor canvas: a white page / slide / grid on the editor's grey (a tall page runs off the bottom). */
@Composable
fun FakePage(kind: DocKind, modifier: Modifier) {
    Box(modifier.background(Color(0xFFE6E8EA)).testTag("fake-page"), contentAlignment = Alignment.TopCenter) {
        when (kind) {
            DocKind.SLIDE -> Box(Modifier.wrapContentHeight(Alignment.Top, unbounded = true).padding(16.dp).fillMaxWidth().aspectRatio(16f / 9f).background(Color.White))
            DocKind.CELL -> Column(Modifier.fillMaxSize().background(Color.White)) {
                repeat(30) { Box(Modifier.fillMaxWidth().height(1.dp).background(Color(0xFFDADCE0))); Spacer(Modifier.height(27.dp)) }
            }
            else -> Column(Modifier.wrapContentHeight(Alignment.Top, unbounded = true).padding(16.dp).fillMaxWidth().aspectRatio(0.707f).background(Color.White).padding(24.dp)) {
                repeat(14) { i ->
                    Box(Modifier.fillMaxWidth(if (i % 4 == 3) 0.6f else 1f).height(6.dp).background(Color(0xFFCFD3D7)))
                    Spacer(Modifier.height(10.dp))
                }
            }
        }
    }
}

/** A small JPEG data URL (a thumbnail the engine would draw). */
fun jpegDataUrl(color: Int, w: Int = 192, h: Int = 108): String {
    val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    b.eraseColor(android.graphics.Color.WHITE)
    val c = android.graphics.Canvas(b)
    val p = android.graphics.Paint().apply { this.color = color }
    c.drawRect(w * 0.1f, h * 0.15f, w * 0.9f, h * 0.35f, p)
    c.drawRect(w * 0.1f, h * 0.5f, w * 0.6f, h * 0.6f, android.graphics.Paint().apply { this.color = android.graphics.Color.LTGRAY })
    val o = ByteArrayOutputStream()
    b.compress(Bitmap.CompressFormat.JPEG, 80, o)
    return "data:image/jpeg;base64," + Base64.encodeToString(o.toByteArray(), Base64.NO_WRAP)
}

/** The __xrSlideThumbs answer for [n] slides (slide 2 hidden when there are 3 or more). */
fun thumbsJson(n: Int, cur: Int = 0): String {
    val colors = listOf(0xFF2F6BD8.toInt(), 0xFFE0612F.toInt(), 0xFF1E9E5A.toInt(), 0xFFC62828.toInt())
    val items = (0 until n).joinToString(",") { i ->
        """{"i":$i,"img":"${jpegDataUrl(colors[i % colors.size])}","hidden":${i == 2}}"""
    }
    return """{"n":$n,"cur":$cur,"w":288,"h":162,"slides":[$items]}"""
}
