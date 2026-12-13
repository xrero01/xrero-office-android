package com.xrero.office.account

import androidx.annotation.StringRes
import com.xrero.office.ui.R

/** The signed-in account, for display (the token itself never leaves [AccountStore]). */
data class AccountInfo(val name: String, val email: String, val plan: String = "free") {
    /**
     * The avatar letter(s): first letters of the first two words of the name (else the email), upper case. An Arabic
     * name gets its first letter only (as Google and Apple do): two Arabic letters side by side join into a word of
     * their own ("مريم المنصوري" gave "ما", "what"; a second word with the article "ال" always gave "ا").
     */
    val initials: String
        get() {
            val source = name.trim().ifEmpty { email.trim() }
            val parts = source.split(' ').filter { it.isNotEmpty() }
            val letters = parts.take(2).map { p -> p.substring(0, Character.charCount(p.codePointAt(0))) }
            val first = letters.firstOrNull() ?: return ""
            if (Character.UnicodeScript.of(first.codePointAt(0)) == Character.UnicodeScript.ARABIC) return first
            return letters.joinToString("").uppercase(java.util.Locale.ROOT)
        }
}

/** Why the account went away: said once on the wall that follows, cleared by the next sign-in (iOS Notice). */
enum class AccountNotice(@param:StringRes val textRes: Int) {
    DELETED(R.string.xr_acct_notice_deleted),
    EXPIRED(R.string.xr_acct_notice_expired),
    EXPIRED_DURING_DELETE(R.string.xr_acct_notice_expired_delete),
    DISABLED(R.string.xr_acct_notice_disabled),
}

/** What the app knows about the account: [info] == null = the wall is up. */
data class AccountState(
    val info: AccountInfo? = null,
    val notice: AccountNotice? = null,
    /** A local test session (debug builds only, never sent to xrero.com). */
    val local: Boolean = false,
) {
    val signedIn: Boolean get() = info != null
}

/**
 * Every answer the wall and the delete dialog can show, worded for people in the app's language (iOS
 * XreroAccount.friendly()): never a status code or the server's developer wording.
 */
enum class AccountProblem(@param:StringRes val textRes: Int) {
    BAD_CREDENTIALS(R.string.xr_acct_err_credentials),
    ALREADY_REGISTERED(R.string.xr_acct_err_registered),
    INVALID_EMAIL(R.string.xr_acct_err_email),
    PASSWORD_TOO_SHORT(R.string.xr_acct_err_password),
    NAME_AND_EMAIL(R.string.xr_acct_err_name_email),
    RATE_LIMITED(R.string.xr_acct_err_rate),
    DISABLED(R.string.xr_acct_err_disabled),
    NO_CONNECTION(R.string.xr_acct_err_network),
    /** /delete answered 403: the confirmation password is wrong (the delete endpoint's own code, not "disabled"). */
    WRONG_PASSWORD(R.string.xr_acct_err_wrong_password),
    GENERIC(R.string.xr_acct_err_generic),
}

/**
 * The wall's Sign in / Create account request as the account holds it (F-020): [busy] while it runs, then [problem]
 * when it was refused (null after a sign-in, when the wall goes away). Never the password.
 */
data class SignInAttempt(val busy: Boolean = false, val problem: AccountProblem? = null)

/** A refused account action. [serverMessage] is the server's own words (logs and tests only, never shown). */
class AccountException(val problem: AccountProblem, val status: Int = 0, val serverMessage: String = "") :
    Exception("account: $problem (HTTP $status) $serverMessage")
