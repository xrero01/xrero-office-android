package com.xrero.office.home

import android.icu.text.DateFormat
import android.icu.util.Calendar
import android.icu.util.TimeZone
import android.icu.util.ULocale
import java.util.Locale

/**
 * Recent's "when" (plan 9.5 B): the time for today, day + month + time this year, else the date. Western digits in
 * Arabic too (`ar-AE-u-nu-latn`, plan 9.6), the phone's own English format otherwise.
 */
object RecentDates {
    fun format(at: Long, now: Long, arabic: Boolean, zone: TimeZone = TimeZone.getDefault()): String {
        val locale = if (arabic) {
            ULocale.forLanguageTag("ar-AE-u-nu-latn")
        } else {
            val l = Locale.getDefault()
            ULocale.forLocale(if (l.language == "en") l else Locale.ENGLISH)
        }
        val a = Calendar.getInstance(zone, locale).apply { timeInMillis = at }
        val n = Calendar.getInstance(zone, locale).apply { timeInMillis = now }
        val sameYear = a.get(Calendar.YEAR) == n.get(Calendar.YEAR)
        val sameDay = sameYear && a.get(Calendar.DAY_OF_YEAR) == n.get(Calendar.DAY_OF_YEAR)
        val skeleton = when {
            sameDay -> "jmm"
            sameYear -> "MMMdjmm"
            else -> "yMMMd"
        }
        val f = DateFormat.getInstanceForSkeleton(skeleton, locale)
        f.timeZone = zone
        return f.format(at)
    }
}
