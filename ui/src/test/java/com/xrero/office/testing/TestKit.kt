package com.xrero.office.testing

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.Composable
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.xrero.office.account.AccountApi
import com.xrero.office.account.AccountInfo
import com.xrero.office.account.ApiAnswer
import com.xrero.office.account.MemoryAccountStore
import com.xrero.office.account.StoredAccount
import com.xrero.office.account.XreroAccount
import com.xrero.office.home.EditorLauncher
import com.xrero.office.home.EditorRequest
import com.xrero.office.home.FileKind
import com.xrero.office.home.HomeFiles
import com.xrero.office.home.OpenableFile
import com.xrero.office.home.RecentEntry
import com.xrero.office.settings.AppInfo
import com.xrero.office.settings.AppSettings
import com.xrero.office.settings.LanguageChoice
import com.xrero.office.settings.LanguageController
import com.xrero.office.shell.AppServices
import com.xrero.office.shell.Outside
import com.xrero.office.templates.GalleryTemplate
import com.xrero.office.templates.TemplateCatalog
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONObject
import org.robolectric.RuntimeEnvironment
import java.io.File
import java.io.IOException

/** Fixed facts of the tests: "now" for Recent's dates (5 Dec 2026, 10:00 UTC) and the repo root (web/templates). */
object Fixed {
    const val NOW = 1_796_464_800_000L
    private const val HOUR = 3_600_000L
    private const val DAY = 24 * HOUR

    val repo: File get() = File(System.getProperty("xr.repo") ?: error("xr.repo is not set (ui/build.gradle.kts)"))

    fun repoFile(path: String): File = File(repo, path)

    /** The gallery manifest the app ships (web/templates/gallery.json). */
    fun catalog(): TemplateCatalog = TemplateCatalog.parse(repoFile("web/templates/gallery.json").readText())

    /** Four Recent rows: own and other apps' files, today / this year / older, English and Arabic names. */
    val recents: List<RecentEntry> = listOf(
        RecentEntry("own:Quarterly report.docx", "Quarterly report.docx", FileKind.DOCUMENT, NOW - 2 * HOUR, own = true),
        RecentEntry("content://test/budget", "ميزانية المنزل.xlsx", FileKind.SPREADSHEET, NOW - DAY, own = false),
        RecentEntry("own:Board meeting.pptx", "Board meeting.pptx", FileKind.PRESENTATION, NOW - 40 * DAY, own = true),
        RecentEntry("content://test/lease", "Tenancy contract.pdf", FileKind.PDF, NOW - 400 * DAY, own = false),
    )

    val account = AccountInfo("Mariam Al Mansoori", "mariam@example.com")
}

/** An account server that answers from a table (and records what it was asked). */
class FakeApi(vararg answers: Pair<String, ApiAnswer>) : AccountApi {
    val answers: MutableMap<String, ApiAnswer> = answers.toMap().toMutableMap()
    val calls = mutableListOf<Pair<String, Map<String, String>>>()
    var offline = false

    override suspend fun post(path: String, body: Map<String, String>): ApiAnswer {
        synchronized(calls) { calls += path to body }
        if (offline) throw IOException("no route to host")
        return answers[path] ?: ApiAnswer(500, JSONObject())
    }

    fun called(path: String): List<Map<String, String>> = synchronized(calls) { calls.filter { it.first == path }.map { it.second } }

    companion object {
        fun ok(vararg kv: Pair<String, Any>): ApiAnswer =
            ApiAnswer(200, JSONObject().apply { put("ok", true); kv.forEach { put(it.first, it.second) } })

        fun error(status: Int, message: String): ApiAnswer =
            ApiAnswer(status, JSONObject().put("ok", false).put("error", message))
    }
}

/** A signed-in account (a stored token, as after a real sign-in), its validate answering 200. */
fun signedInAccount(api: FakeApi = FakeApi()): XreroAccount {
    api.answers.putIfAbsent(AccountApi.VALIDATE, FakeApi.ok("name" to Fixed.account.name, "email" to Fixed.account.email))
    return XreroAccount(api, MemoryAccountStore(StoredAccount("stored-token", Fixed.account)))
}

fun signedOutAccount(api: FakeApi = FakeApi()): XreroAccount = XreroAccount(api, MemoryAccountStore())

/** Home's files, in memory: records what Home asked for. */
class FakeFiles(initial: List<RecentEntry> = Fixed.recents, override val canShowInFiles: Boolean = false) : HomeFiles {
    private val list = MutableStateFlow(initial)
    override val recents: StateFlow<List<RecentEntry>> = list
    val asked = mutableListOf<String>()
    val missing = mutableSetOf<String>()
    var failCreate = false

    override suspend fun createBlank(kind: FileKind, arabic: Boolean, baseName: String): OpenableFile? {
        asked += "blank:${kind.id}:${if (arabic) "ar" else "en"}:$baseName"
        if (failCreate) return null
        return OpenableFile(Uri.parse("file:///data/Documents/$baseName.${kind.ext}"), "$baseName.${kind.ext}", kind)
    }

    override suspend fun createFromTemplate(template: GalleryTemplate, lang: String): OpenableFile? {
        asked += "template:${template.id}:$lang"
        val name = template.name(lang) + "." + template.kind.ext
        return OpenableFile(Uri.parse("file:///data/Documents/x." + template.kind.ext), name, template.kind)
    }

    override suspend fun accept(uri: Uri): OpenableFile? {
        asked += "accept:$uri"
        return OpenableFile(uri, "picked.docx", FileKind.DOCUMENT)
    }

    override suspend fun resolve(entry: RecentEntry): OpenableFile? {
        asked += "resolve:${entry.key}"
        return if (entry.key in missing) null else OpenableFile(Uri.parse("content://test/" + entry.name), entry.name, entry.kind)
    }

    override fun touch(file: OpenableFile) {
        asked += "touch:${file.name}"
    }

    override fun remove(entry: RecentEntry): Int {
        asked += "remove:${entry.key}"
        val i = list.value.indexOf(entry)
        list.value = list.value - entry
        return i
    }

    override fun restore(entry: RecentEntry, index: Int) {
        asked += "restore:${entry.key}:$index"
        val l = list.value.toMutableList()
        l.add(index.coerceIn(0, l.size), entry)
        list.value = l
    }

    override suspend fun refresh() {}

    override fun shareIntent(entry: RecentEntry): Intent? = Intent(Intent.ACTION_SEND).setType(entry.kind.mime)

    override fun showInFiles(context: Context, entry: RecentEntry): Boolean = false
}

class RecordingLauncher : EditorLauncher {
    val requests = mutableListOf<EditorRequest>()
    override fun open(context: Context, request: EditorRequest) {
        requests += request
    }
}

class RecordingOutside : Outside {
    val web = mutableListOf<String>()
    val mail = mutableListOf<String>()
    val intents = mutableListOf<Intent>()
    override fun openWeb(context: Context, url: String) {
        web += url
    }
    override fun sendFeedback(context: Context, subject: String) {
        mail += subject
    }
    override fun start(context: Context, intent: Intent): Boolean {
        intents += intent
        return true
    }
}

class FakeLanguage(var choice: LanguageChoice = LanguageChoice.SYSTEM) : LanguageController {
    val set = mutableListOf<LanguageChoice>()
    override fun current(): LanguageChoice = choice
    override fun set(choice: LanguageChoice) {
        set += choice
        this.choice = choice
    }
}

fun testServices(
    account: XreroAccount,
    files: HomeFiles = FakeFiles(),
    launcher: EditorLauncher = RecordingLauncher(),
    outside: Outside = RecordingOutside(),
): AppServices {
    val context = ApplicationProvider.getApplicationContext<Context>()
    return AppServices(
        account = account,
        files = files,
        settings = AppSettings(context),
        editor = launcher,
        info = AppInfo("21.0", 2_100_001),
        templates = { Fixed.catalog() },
        outside = outside,
        clock = { Fixed.NOW },
    )
}

/** Window sizes of the screenshot and layout tests (plan 9.8: phone, tablet / unfolded). */
enum class Device(val size: String, val density: String) {
    PHONE("w411dp-h891dp-port", "xhdpi"),
    TABLET("w1280dp-h800dp-land", "hdpi"),
}

/** One look of the app: language (EN / AR, right-to-left), light / dark, phone / tablet. */
data class Look(val arabic: Boolean, val dark: Boolean, val device: Device) {
    val qualifiers: String
        get() = listOf(
            if (arabic) "ar-ldrtl" else "en-rUS-ldltr",
            device.size,
            if (dark) "night" else "notnight",
            device.density,
        ).joinToString("-")

    val name: String
        get() = "${if (arabic) "ar" else "en"}-${if (dark) "dark" else "light"}-${device.name.lowercase()}"

    override fun toString(): String = name

    companion object {
        val all: List<Look> = listOf(false, true).flatMap { ar ->
            listOf(false, true).flatMap { dark -> Device.entries.map { Look(ar, dark, it) } }
        }
    }
}

/**
 * Shows [content] in a fresh activity made with [qualifiers] (language + direction, window size, night mode,
 * density): the configuration the composables read, as on a device.
 */
fun ComposeTestRule.showIn(
    qualifiers: String,
    fontScale: Float = 1f,
    content: @Composable () -> Unit,
): ActivityScenario<ComponentActivity> {
    RuntimeEnvironment.setQualifiers(qualifiers)
    if (fontScale != 1f) RuntimeEnvironment.setFontScale(fontScale)
    val scenario = ActivityScenario.launch(ComponentActivity::class.java)
    scenario.onActivity {
        it.actionBar?.hide() // the test activity's platform theme has an action bar; the app's activities do not
        it.setContent { content() }
    }
    waitForIdle()
    return scenario
}

/** A node whose test tag starts with [prefix]. */
fun hasTagPrefix(prefix: String): SemanticsMatcher = SemanticsMatcher("tag starts with $prefix") { node ->
    node.config.getOrNull(SemanticsProperties.TestTag)?.startsWith(prefix) == true
}

/** Where the screenshots go (CI uploads the folder). */
fun shot(group: String, name: String): String = "build/outputs/roborazzi/$group/$name.png"
