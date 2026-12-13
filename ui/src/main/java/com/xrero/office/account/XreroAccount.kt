package com.xrero.office.account

import android.content.Context
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The Xrero account - the same free account as Xrero Office for Windows, Mac and iPhone/iPad (xrero.com/office).
 * REQUIRED (owner 18 Nov 2026, iOS 21.0.1): while no account is stored the app shows the account wall and opens no
 * document. A port of the iOS app's XreroAccount.swift, same server calls, same answers:
 *
 * * [signIn] / [signUp]: `/office/api/login` / `/office/api/signup` -> a token, stored encrypted ([AccountStore]).
 * * [refresh] at start: `/office/api/validate`; 401 = the sign-in expired, 403 = the account is disabled -> signed
 *   out with that notice on the wall. A network error keeps the stored account (tolerance, not an "offline" claim).
 * * [deleteAccount]: `/office/api/delete` with the password. The delete endpoint's own codes (the iOS 401/403 fix):
 *   401 = the sign-in token is invalid or expired -> signed out, the wall asks to sign in again first, nothing was
 *   deleted; 403 = the confirmation password is wrong -> stays signed in, "That password isn't right."
 * * A local test session ([startLocalSession], debug builds only - the app module's TestSession) lives in memory
 *   only and never reaches xrero.com: no validate, no delete.
 *
 * Enforcement is on the client (the local token), as on Mac and iOS (plan 8.8).
 */
class XreroAccount(private val api: AccountApi, private val store: AccountStore) {

    private val _state = MutableStateFlow(AccountState())
    private val _signedIn = MutableStateFlow(false)
    @Volatile private var token: String? = null
    @Volatile private var localSession = false
    private val startChecked = AtomicBoolean(false)

    /** One lock for every change of the session (token, storage, published state): see [refresh]. */
    private val session = Any()

    /** Work that must outlive a screen (the start check survives rotation and the activity going away). */
    private val background = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** The account as the app shows it. */
    val state: StateFlow<AccountState> = _state

    private val _attempt = MutableStateFlow(SignInAttempt())

    /**
     * The wall's Sign in / Create account request while it runs, then its answer (F-020). Kept here, not in the
     * screen: a rotation, a fold or a dark-mode switch that re-creates the wall in the middle of the request neither
     * cancels it nor loses its answer - the new wall shows the spinner, then the message (or Home after a sign-in).
     */
    val attempt: StateFlow<SignInAttempt> = _attempt

    /** true while a session is stored: the files layer's AccountGate (feat/files) reads exactly this. */
    val signedIn: StateFlow<Boolean> = _signedIn

    /** The server's own words of the last refused request (tests and logs; the UI shows [AccountProblem] text). */
    @Volatile
    var lastServerMessage: String = ""
        private set

    init {
        store.load()?.let { stored ->
            token = stored.token
            publish(AccountState(stored.info))
        }
        Log.i(TAG, if (_state.value.signedIn) "signed-in" else "signed-out (wall)")
    }

    // ---- actions

    suspend fun signIn(email: String, password: String) {
        val mail = email.trim()
        val answer = post(AccountApi.LOGIN, mapOf("email" to mail, "password" to password))
        finishSignIn(answer, mail)
    }

    suspend fun signUp(name: String, email: String, password: String) {
        val mail = email.trim()
        val answer = post(AccountApi.SIGNUP, mapOf("name" to name.trim(), "email" to mail, "password" to password))
        finishSignIn(answer, mail)
    }

    /**
     * The wall's Continue: [signUp] ([create]) or [signIn], in the account's own scope - it outlives the screen
     * (F-020: a request the wall's own scope ran was cancelled with the wall on a rotation, and its answer was lost).
     * The answer arrives in [attempt]. False when a request is already running (one at a time).
     */
    fun submit(create: Boolean, name: String, email: String, password: String): Boolean {
        synchronized(_attempt) {
            if (_attempt.value.busy) return false
            _attempt.value = SignInAttempt(busy = true)
        }
        background.launch {
            val answer = try {
                if (create) signUp(name, email, password) else signIn(email, password)
                SignInAttempt()
            } catch (e: AccountException) {
                SignInAttempt(problem = e.problem)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "sign-in: ${e.javaClass.simpleName}")
                SignInAttempt(problem = AccountProblem.GENERIC)
            }
            synchronized(_attempt) { _attempt.value = answer }
        }
        return true
    }

    private val _deleteAttempt = MutableStateFlow(SignInAttempt())

    /**
     * The delete dialog's request while it runs, then its answer. Kept here, not in the dialog, as [attempt] is for
     * the wall (F-020): a rotation, a fold or a dark-mode switch re-creates Home's activity and the dialog with it. A
     * request the dialog's own scope ran was cancelled after the POST had left, so the server deleted the account but
     * the app never signed out (and a retry wrongly said the account was not deleted).
     */
    val deleteAttempt: StateFlow<SignInAttempt> = _deleteAttempt

    /**
     * The delete dialog's "Delete permanently": [deleteAccount] in the account's own scope - it outlives the dialog.
     * The answer arrives in [deleteAttempt] (a wrong password as its problem; a deleted account as the wall's notice).
     * False when a delete is already running (one at a time).
     */
    fun requestDelete(password: String): Boolean {
        synchronized(_deleteAttempt) {
            if (_deleteAttempt.value.busy) return false
            _deleteAttempt.value = SignInAttempt(busy = true)
        }
        background.launch {
            val answer = try {
                deleteAccount(password)
                SignInAttempt()
            } catch (e: AccountException) {
                SignInAttempt(problem = e.problem)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "delete: ${e.javaClass.simpleName}")
                SignInAttempt(problem = AccountProblem.GENERIC)
            }
            synchronized(_deleteAttempt) { _deleteAttempt.value = answer }
        }
        return true
    }

    /** The delete dialog was changed or closed: its last refusal is no longer shown. */
    fun clearDeleteProblem() {
        synchronized(_deleteAttempt) {
            val a = _deleteAttempt.value
            if (!a.busy && a.problem != null) _deleteAttempt.value = SignInAttempt()
        }
    }

    /** The user changed the form (Sign in / Create account): the last refusal is no longer shown. */
    fun clearAttemptProblem() {
        synchronized(_attempt) {
            val a = _attempt.value
            if (!a.busy && a.problem != null) _attempt.value = SignInAttempt()
        }
    }

    /**
     * At start (and after sign-in): refresh the details; an account disabled or removed on xrero.com signs out here
     * (the wall comes back, over an open editor too). Without a connection the stored account keeps working.
     */
    suspend fun refresh() {
        val t = token ?: return
        if (localSession) return                       // the local test session never reaches xrero.com
        // The answer may come up to 25 s later: it counts only for the session it was asked for. A sign-out, a
        // deleted account or another sign-in in the meantime must not be undone (stored again, wall lifted) or
        // signed out by it (review round 2).
        try {
            val r = post(AccountApi.VALIDATE, mapOf("token" to t))
            synchronized(session) {
                if (token != t || localSession) {
                    Log.i(TAG, "refresh: answer for a session that is gone, ignored")
                    return
                }
                val now = _state.value.info
                remember(
                    t,
                    AccountInfo(
                        name = r.optString("name").ifEmpty { now?.name.orEmpty() },
                        email = r.optString("email").ifEmpty { now?.email.orEmpty() },
                        plan = r.optString("plan").ifEmpty { "free" },
                    ),
                )
            }
        } catch (e: HttpFailure) {
            if (e.status == 401 || e.status == 403) {
                synchronized(session) {
                    if (token != t) {
                        Log.i(TAG, "refresh: ${e.status} for a session that is gone, ignored")
                        return
                    }
                    Log.i(TAG, "refresh: ${e.status}, signing out")
                    signOut(if (e.status == 403) AccountNotice.DISABLED else AccountNotice.EXPIRED)
                }
            }
        } catch (e: AccountException) {
            // no connection or a server hiccup: keep the stored account
        }
    }

    /** [refresh], once per process, in the background: called by the app's first screen at start. */
    fun refreshAtStart() {
        if (startChecked.compareAndSet(false, true)) background.launch { refresh() }
    }

    /** Sign out (the user's own, or [notice]: why the account went away). The wall covers Home and any editor. */
    fun signOut(notice: AccountNotice? = null) {
        synchronized(session) {
            localSession = false
            token = null
            store.clear()
            publish(AccountState(info = null, notice = notice))
        }
        Log.i(TAG, "signed-out" + (notice?.let { " ($it)" } ?: ""))
    }

    /**
     * Deletes the account on xrero.com (documents on this device are not touched), then signs out: the wall says the
     * account was deleted. 401 deleted nothing (signed out, the wall says so); a wrong password throws
     * [AccountException] with [AccountProblem.WRONG_PASSWORD] and keeps the account.
     */
    suspend fun deleteAccount(password: String) {
        val t = token
        if (t == null) {
            signOut()
            return
        }
        if (localSession) {
            Log.i(TAG, "delete: local test session, signed out on this device only (nothing sent)")
            signOut(AccountNotice.DELETED)
            return
        }
        try {
            post(AccountApi.DELETE, mapOf("token" to t, "password" to password))
        } catch (e: HttpFailure) {
            Log.i(TAG, "delete: sign-in expired (${e.status}), signing out")
            signOut(AccountNotice.EXPIRED_DURING_DELETE)
            return
        }
        signOut(AccountNotice.DELETED)
    }

    /**
     * DEBUG BUILDS ONLY: a local session for automated tests (the app module's TestSession, compiled out of release
     * builds; R8 removes this unused method there). Memory only; nothing is sent to or stored for xrero.com.
     */
    fun startLocalSession(name: String, email: String) {
        localSession = true
        token = LOCAL_TOKEN
        publish(AccountState(AccountInfo(name, email), notice = null, local = true))
        Log.i(TAG, "local test session (nothing sent to xrero.com)")
    }

    // ---- plumbing

    /** A status the caller handles itself (validate, delete's 401): never shown as is. */
    private class HttpFailure(val status: Int) : Exception("HTTP $status")

    private fun publish(s: AccountState) {
        _state.value = s
        _signedIn.value = s.signedIn
    }

    private fun remember(t: String, info: AccountInfo) {
        synchronized(session) {
            token = t
            if (!localSession) store.save(StoredAccount(t, info))
            publish(AccountState(info, notice = null, local = localSession))
        }
    }

    private suspend fun finishSignIn(r: JSONObject, email: String) {
        val t = r.optString("token")
        if (t.isEmpty()) throw AccountException(AccountProblem.GENERIC, 200, "no token")
        synchronized(session) {
            localSession = false
            remember(t, AccountInfo(r.optString("name"), email.lowercase(Locale.ROOT), "free"))
        }
        Log.i(TAG, "signed-in")
        refresh()
    }

    private suspend fun post(path: String, body: Map<String, String>): JSONObject {
        val answer = try {
            api.post(path, body)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // IOException (no route, DNS, TLS, timeout) and anything else on the way: no answer at all
            Log.i(TAG, "no answer from $path: ${e.javaClass.simpleName}")
            throw AccountException(AccountProblem.NO_CONNECTION)
        }
        val status = answer.status
        val json = answer.json
        if (status == 200 && json.optBoolean("ok", false)) return json
        val server = json.optString("error")
        lastServerMessage = server
        Log.i(TAG, "answer $path: status=$status")
        if (path == AccountApi.VALIDATE) throw HttpFailure(status)
        if (path == AccountApi.DELETE) {
            // the delete endpoint's own codes: 401 = the sign-in token is invalid or expired (deleteAccount signs
            // out), 403 = the confirmation password is wrong
            if (status == 401) throw HttpFailure(status)
            if (status == 403) throw AccountException(AccountProblem.WRONG_PASSWORD, status, server)
        }
        throw AccountException(friendly(status, server, json.optBoolean("disabled", false)), status, server)
    }

    companion object {
        private const val TAG = "XR account"
        private const val LOCAL_TOKEN = "local-ui-test"

        /**
         * The server answers in English developer wording ("Invalid email or password.", "HTTP 502"); the app shows
         * a short sentence that says what to do next. Unknown answers get a general sentence, never a status code.
         * Server words (xrero_office_accounts) are matched loosely so a small rewording there still maps.
         */
        fun friendly(status: Int, server: String, disabled: Boolean): AccountProblem {
            val s = server.lowercase(Locale.ROOT)
            return when {
                disabled || status == 403 || "disabled" in s -> AccountProblem.DISABLED
                status == 401 || "invalid email or password" in s -> AccountProblem.BAD_CREDENTIALS
                "already registered" in s -> AccountProblem.ALREADY_REGISTERED
                "valid email" in s -> AccountProblem.INVALID_EMAIL
                "password must" in s -> AccountProblem.PASSWORD_TOO_SHORT
                "name and email" in s -> AccountProblem.NAME_AND_EMAIL
                status == 429 -> AccountProblem.RATE_LIMITED
                else -> AccountProblem.GENERIC
            }
        }

        @Volatile
        private var instance: XreroAccount? = null

        /** The app's one account (token in no-backup storage, sealed with an Android Keystore key). */
        fun get(context: Context): XreroAccount = instance ?: synchronized(this) {
            instance ?: XreroAccount(
                HttpAccountApi(),
                FileAccountStore(context.applicationContext.noBackupFilesDir, KeystoreTokenVault()),
            ).also { instance = it }
        }
    }
}
