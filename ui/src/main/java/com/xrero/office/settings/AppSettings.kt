package com.xrero.office.settings

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.util.Log
import android.widget.Toast
import com.xrero.office.ui.R
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * The app's few settings (plan 9.5 G). "Open files in reading view" (iOS plan S2): files from Recent, Browse and
 * other apps open for reading first; new files and templates always open for editing. On by default, as on iOS.
 * Appearance follows the system: there is no theme picker.
 */
class AppSettings(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("xr_settings", Context.MODE_PRIVATE)
    private val _readingView = MutableStateFlow(prefs.getBoolean(KEY_READING, true))

    val readingView: StateFlow<Boolean> = _readingView

    fun setReadingView(on: Boolean) {
        prefs.edit().putBoolean(KEY_READING, on).apply()
        _readingView.value = on
    }

    companion object {
        const val KEY_READING = "reading_view"

        @Volatile
        private var instance: AppSettings? = null

        fun get(context: Context): AppSettings =
            instance ?: synchronized(this) { instance ?: AppSettings(context).also { instance = it } }
    }
}

/** The app's facts About shows (from the app module's BuildConfig: the library has no app version of its own). */
data class AppInfo(val versionName: String, val versionCode: Long) {
    /** The exact source of this build: the release tag (plan 7.1: `android-21.0-b<versionCode>`). */
    val sourceTag: String get() = "android-$versionName-b$versionCode"
    val sourceUrl: String get() = "$SOURCE_REPO/tree/$sourceTag"
    val sourceCaption: String get() = "github.com/xrero01/xrero-office-android · $sourceTag"

    companion object {
        const val SOURCE_REPO = "https://github.com/xrero01/xrero-office-android"
    }
}

/**
 * Outside links: the privacy policy and other web pages in a Custom Tab (plan 8.6), mail for feedback. Custom Tabs
 * are requested with the protocol's own extras, so no browser library is needed; without a browser that supports
 * them the page opens in the default browser.
 */
object Links {
    const val PRIVACY = "https://xrero.com/privacy"
    const val XRERO = "https://xrero.com"
    const val ONLYOFFICE_SOURCE = "https://github.com/ONLYOFFICE"
    const val FEEDBACK_EMAIL = "info@xrero.com"

    private const val EXTRA_SESSION = "android.support.customtabs.extra.SESSION"
    private const val EXTRA_TOOLBAR_COLOR = "android.support.customtabs.extra.TOOLBAR_COLOR"
    private const val EXTRA_SHOW_TITLE = "android.support.customtabs.extra.TITLE_VISIBILITY"

    /** Opens [url] in a Custom Tab (the default browser's), tinted with the Xrero surface. */
    fun openWeb(context: Context, url: String, toolbarColor: Int = 0xFFF6FAFB.toInt()) {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
            putExtras(Bundle().apply { putBinder(EXTRA_SESSION, null) })
            putExtra(EXTRA_TOOLBAR_COLOR, toolbarColor)
            putExtra(EXTRA_SHOW_TITLE, 1)
            addCategory(Intent.CATEGORY_BROWSABLE)
        }
        start(context, intent)
    }

    /** An e-mail to info@xrero.com with the app's subject line (ACTION_SENDTO mailto:, plan 9.5 B). */
    fun sendFeedback(context: Context, subject: String) {
        val intent = Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:")).apply {
            putExtra(Intent.EXTRA_EMAIL, arrayOf(FEEDBACK_EMAIL))
            putExtra(Intent.EXTRA_SUBJECT, subject)
        }
        start(context, intent)
    }

    /** Starts [intent]; when no app can take it, says so instead of crashing. Returns whether it started. */
    fun start(context: Context, intent: Intent): Boolean = try {
        if (context !is android.app.Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
        true
    } catch (e: ActivityNotFoundException) {
        Log.i("XR links", "no app for ${intent.action}")
        Toast.makeText(context, R.string.xr_no_app, Toast.LENGTH_SHORT).show()
        false
    } catch (e: SecurityException) {
        Log.i("XR links", "not allowed: ${intent.action}")
        Toast.makeText(context, R.string.xr_no_app, Toast.LENGTH_SHORT).show()
        false
    }
}
