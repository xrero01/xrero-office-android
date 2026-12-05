package com.xrero.office.editor

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.xrero.office.MainActivity
import com.xrero.office.R
import com.xrero.office.design.KindIcon
import com.xrero.office.design.XrSpace
import com.xrero.office.design.XreroTheme
import com.xrero.office.home.EditorLauncher
import com.xrero.office.home.EditorRequest
import com.xrero.office.home.FileKind
import com.xrero.office.settings.AppLanguage
import com.xrero.office.shell.AccountGate

/**
 * Home's editor until the Integrate step: [com.xrero.office.home.EditorLauncher] wired to [StubEditorActivity],
 * which shows the file that was asked for. Integrate replaces this file with the engine's launcher (feat/engine's
 * EditorActivity). The last request is kept for the instrumented tests.
 */
object StubEditorLauncher : EditorLauncher {
    @Volatile
    var last: EditorRequest? = null
        private set

    override fun open(context: Context, request: EditorRequest) {
        last = request
        val intent = Intent(context, StubEditorActivity::class.java)
            .setData(request.uri)
            .putExtra(EXTRA_NAME, request.name)
            .putExtra(EXTRA_KIND, request.kind.id)
            .putExtra(EXTRA_READING, request.readingView)
        context.startActivity(intent)
    }

    const val EXTRA_NAME = "xr.name"
    const val EXTRA_KIND = "xr.kind"
    const val EXTRA_READING = "xr.reading"
}

/** The stub editor screen: the file's kind and name, under the account wall when the account goes away. */
class StubEditorActivity : ComponentActivity() {

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(AppLanguage.wrap(newBase))
    }

    @OptIn(ExperimentalMaterial3Api::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val services = MainActivity.services(this)
        val language = AppLanguage.controller(this)
        val name = intent.getStringExtra(StubEditorLauncher.EXTRA_NAME).orEmpty()
        val kind = FileKind.byId(intent.getStringExtra(StubEditorLauncher.EXTRA_KIND)) ?: FileKind.DOCUMENT
        setContent {
            AccountGate(services, language) {
                XreroTheme {
                    Scaffold(
                        modifier = Modifier.testTag("xr-editor-stub"),
                        topBar = {
                            TopAppBar(
                                title = { Text("\u2068$name\u2069", maxLines = 1) },
                                navigationIcon = {
                                    IconButton(onClick = { finish() }, modifier = Modifier.testTag("xr-editor-back")) {
                                        Icon(
                                            Icons.AutoMirrored.Rounded.ArrowBack,
                                            contentDescription = stringResource(R.string.editor_stub_back),
                                        )
                                    }
                                },
                            )
                        },
                    ) { padding ->
                        Column(
                            Modifier.padding(padding).fillMaxSize().padding(XrSpace.xl),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(XrSpace.l, Alignment.CenterVertically),
                        ) {
                            KindIcon(kind, 64.dp)
                            Text(stringResource(R.string.editor_stub_note), style = MaterialTheme.typography.bodyLarge)
                        }
                    }
                }
            }
        }
    }
}
