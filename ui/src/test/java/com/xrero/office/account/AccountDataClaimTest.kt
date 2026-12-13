package com.xrero.office.account

import android.content.Context
import android.content.res.Configuration
import androidx.test.core.app.ApplicationProvider
import com.xrero.office.ui.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.util.Locale

/**
 * F-038: what the app says the xrero.com account keeps must be true. The privacy policy (docs/play/privacy,
 * "The free account") keeps per account the name, the email address, the password only as a one-way hash, the
 * created / last-used dates, the status and the plan, plus a sign-up security log with the IP address; the Data safety
 * answers (docs/play/app-content/data-safety.md) declare name, email address AND user IDs. The account sheet's footer
 * and About's privacy line, ported word for word from iOS, said the account is ONLY the name and email.
 *
 * Every string of the ui module, in English and in Arabic, is read the way the app shows it (resources of that
 * language): none may say the account is only the name and email, and the account sheet's footer names the password
 * and sends the reader to the Privacy Policy for the rest. tools/release/check_strings.py (L-DATASAFETY) keeps the
 * same rule for every module and the Play listing.
 */
@RunWith(RobolectricTestRunner::class)
class AccountDataClaimTest {

    /** every string of the module as the app shows it in [language] (the resources of that locale) */
    private fun strings(language: String): Map<String, String> {
        val app: Context = ApplicationProvider.getApplicationContext()
        val config = Configuration(app.resources.configuration).apply { setLocale(Locale.forLanguageTag(language)) }
        val context = app.createConfigurationContext(config)
        val all = R.string::class.java.fields.associate { f -> f.name to context.getString(f.getInt(null)) }
        // the language really switched (a resource of each language, not the default's)
        assertEquals("setup: $language resources", if (language == "ar") "إلغاء" else "Cancel", all["xr_cancel"])
        return all
    }

    @Test
    fun noStringSaysTheAccountIsOnlyTheNameAndEmail() {
        val hits = ArrayList<String>()
        for ((language, claim) in listOf("en" to CLAIM_EN, "ar" to CLAIM_AR)) {
            val all = strings(language)
            assertTrue("setup: $language strings not read (${all.size})", all.size > 100)
            for ((name, text) in all) if (claim.containsMatchIn(text)) hits += "$language $name: \"$text\""
        }
        assertTrue("F-038: the account keeps more than the name and email (privacy policy: password hash, dates, status, " +
            "plan, sign-up security log with the IP address; Data safety: user IDs too), but:\n" + hits.joinToString("\n"),
            hits.isEmpty())
    }

    @Test
    fun theAccountFooterNamesThePasswordAndTheFullList() {
        val problems = ArrayList<String>()
        for ((language, words) in listOf(
            "en" to listOf("password", "Privacy Policy", "xrero.com"),
            "ar" to listOf("كلمة المرور", "سياسة الخصوصية", "xrero.com", "إكسريرو أوفيس"),
        )) {
            val footer = strings(language).getValue("xr_acct_footer")
            for (w in words) if (!footer.contains(w)) problems += "$language footer has no '$w': \"$footer\""
        }
        assertTrue("F-038: the account sheet's footer must say what the account keeps and where the full list is:\n" +
            problems.joinToString("\n"), problems.isEmpty())
    }

    companion object {
        /** "the account is only your name and email" and its phrasings (store/graphics G-DATASAFETY's claim rows) */
        val CLAIM_EN = Regex("""(?i)only (your )?name,? and (e-?mail|email)( address)?|(account|it) (is|holds|keeps) only (your )?name""")
        val CLAIM_AR = Regex("""اسمك وبريدك (ال)?إلكتروني فقط|(الحساب|حسابك)( في [^ .،]+( [^ .،]+)?)? (هو|هي) (فقط )?اسمك""")
    }
}
