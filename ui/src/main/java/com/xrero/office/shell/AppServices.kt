package com.xrero.office.shell

import android.content.Context
import android.content.Intent
import com.xrero.office.account.XreroAccount
import com.xrero.office.home.EditorLauncher
import com.xrero.office.home.HomeFiles
import com.xrero.office.home.LocalHomeFiles
import com.xrero.office.settings.AppInfo
import com.xrero.office.settings.AppSettings
import com.xrero.office.settings.Links
import com.xrero.office.templates.TemplateCatalog

/** Ways out of the app: a web page in a Custom Tab, a feedback mail, any other intent (a recording fake in tests). */
interface Outside {
    fun openWeb(context: Context, url: String)
    fun sendFeedback(context: Context, subject: String)
    fun start(context: Context, intent: Intent): Boolean
}

/** The real [Outside]: [Links]. */
object SystemOutside : Outside {
    override fun openWeb(context: Context, url: String) = Links.openWeb(context, url)
    override fun sendFeedback(context: Context, subject: String) = Links.sendFeedback(context, subject)
    override fun start(context: Context, intent: Intent): Boolean = Links.start(context, intent)
}

/**
 * Everything the native screens use, in one place: the account, Home's files, the settings, the template manifest,
 * the editor launcher (the Integrate step's EngineEditorLauncher; a stub until then) and the app's version.
 */
class AppServices(
    val account: XreroAccount,
    val files: HomeFiles,
    val settings: AppSettings,
    val editor: EditorLauncher,
    val info: AppInfo,
    /** gallery.json (read when the gallery first opens). */
    val templates: () -> TemplateCatalog,
    val outside: Outside = SystemOutside,
    /** "Now", for Recent's dates (fixed in screenshot tests). */
    val clock: () -> Long = System::currentTimeMillis,
) {
    companion object {
        /** The template manifest inside the APK (the editors' web layer: web/templates/gallery.json). */
        const val GALLERY_ASSET = "web/templates/gallery.json"

        /** The app's real services: assets of the APK, the stored account, the app's own folder. */
        fun create(context: Context, editor: EditorLauncher, info: AppInfo): AppServices {
            val app = context.applicationContext
            return AppServices(
                account = XreroAccount.get(app),
                files = LocalHomeFiles.get(app),
                settings = AppSettings.get(app),
                editor = editor,
                info = info,
                templates = { TemplateCatalog.load { app.assets.open(GALLERY_ASSET) } },
            )
        }
    }
}
