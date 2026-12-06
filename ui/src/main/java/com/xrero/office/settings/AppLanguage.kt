package com.xrero.office.settings

import android.app.Activity
import android.app.LocaleManager
import android.content.Context
import android.content.res.Configuration
import android.os.Build
import android.os.LocaleList
import androidx.annotation.RequiresApi
import java.util.Locale

/** The interface language setting (plan 9.5 G): follow the phone, or English / Arabic for this app only. */
enum class LanguageChoice(val tag: String) {
    SYSTEM(""),
    ENGLISH("en"),
    ARABIC("ar");

    companion object {
        fun ofTag(tag: String?): LanguageChoice = when (tag?.substringBefore('-')?.lowercase(Locale.ROOT)) {
            "ar" -> ARABIC
            "en" -> ENGLISH
            else -> SYSTEM
        }
    }
}

/** What the screens need to read and change the language (a fake in tests). */
interface LanguageController {
    /** The stored choice (System default, English or Arabic). */
    fun current(): LanguageChoice

    /** Applies [choice] to the whole app at once: the screens re-draw in it, mirrored for Arabic. */
    fun set(choice: LanguageChoice)
}

/**
 * The per-app language (plan 2.2 / 9.6).
 *
 * * Android 13+ (API 33): the system's per-app language (LocaleManager) is the source of truth, so the choice also
 *   shows in the phone's Settings › Apps › Language and the system applies it everywhere. The activity is
 *   re-created by the system with the new configuration; typed text survives through rememberSaveable.
 * * Android 10-12: the choice is stored here, applied to each activity's context in attachBaseContext
 *   ([wrap]) and the activity is re-created.
 *
 * The app ships English and Arabic only (res/xml/locales_config.xml in the app module); a phone in another language
 * follows "System default" and gets English.
 */
object AppLanguage {
    private const val PREFS = "xr_language"
    private const val KEY = "choice"

    fun current(context: Context): LanguageChoice {
        if (Build.VERSION.SDK_INT >= 33) return Api33.current(context)
        return LanguageChoice.ofTag(
            context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, "")
        )
    }

    /** Stores and applies [choice]; [activity] is re-created (by the system on Android 13+). */
    fun set(activity: Activity, choice: LanguageChoice) {
        activity.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY, choice.tag).apply()
        if (Build.VERSION.SDK_INT >= 33) {
            Api33.set(activity, choice)
        } else {
            activity.recreate()
        }
    }

    /**
     * For an activity's attachBaseContext: the stored language on Android 10-12 (13+ applies it by itself).
     *
     * The override holds the language and its direction ONLY (an otherwise empty Configuration: "the values to
     * modify"). A full copy of the configuration at attach time would also pin that moment's orientation, screen size
     * and night mode over every later change the activity handles itself (the editor declares rotation, resizing and
     * dark mode): the system lays each change over the base configuration and then applies the override again.
     */
    fun wrap(base: Context): Context {
        if (Build.VERSION.SDK_INT >= 33) return base
        val choice = current(base)
        if (choice == LanguageChoice.SYSTEM) return base
        val locale = Locale.forLanguageTag(choice.tag)
        val config = Configuration()
        config.setLocales(LocaleList(locale))
        config.setLayoutDirection(locale)
        return base.createConfigurationContext(config)
    }

    /** A controller bound to one activity (what the screens call). */
    fun controller(activity: Activity): LanguageController = object : LanguageController {
        override fun current(): LanguageChoice = current(activity)
        override fun set(choice: LanguageChoice) {
            if (choice != current(activity)) set(activity, choice)
        }
    }

    @RequiresApi(33)
    private object Api33 {
        fun current(context: Context): LanguageChoice {
            val locales = context.getSystemService(LocaleManager::class.java)?.applicationLocales
            return if (locales == null || locales.isEmpty) LanguageChoice.SYSTEM else LanguageChoice.ofTag(locales[0].toLanguageTag())
        }

        fun set(context: Context, choice: LanguageChoice) {
            val lm = context.getSystemService(LocaleManager::class.java) ?: return
            lm.applicationLocales =
                if (choice == LanguageChoice.SYSTEM) LocaleList.getEmptyLocaleList() else LocaleList.forLanguageTags(choice.tag)
        }
    }
}
