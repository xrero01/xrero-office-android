package com.xrero.office.account

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** One answer of the account server: the HTTP status and the JSON body (empty object when there was none). */
class ApiAnswer(val status: Int, val json: JSONObject)

/**
 * The xrero.com Office account API (server: xrero_office_accounts), unchanged from iOS 21.0.1:
 *   POST /office/api/login  {email, password}        -> {ok, token, name}
 *   POST /office/api/signup {name, email, password}  -> {ok, token, name}
 *   POST /office/api/validate {token}                -> {ok, name, email, plan} | 401 expired | 403 disabled
 *   POST /office/api/delete {token, password}        -> {ok, deleted} | 401 invalid / expired token | 403 wrong password
 */
interface AccountApi {
    /** Throws [IOException] when the server could not be reached at all. */
    suspend fun post(path: String, body: Map<String, String>): ApiAnswer

    companion object {
        const val LOGIN = "/office/api/login"
        const val SIGNUP = "/office/api/signup"
        const val VALIDATE = "/office/api/validate"
        const val DELETE = "/office/api/delete"
    }
}

/** The real API: HTTPS only (cleartext is off app-wide), JSON in and out, 25 s timeouts (as iOS). */
class HttpAccountApi(private val base: String = "https://xrero.com") : AccountApi {
    override suspend fun post(path: String, body: Map<String, String>): ApiAnswer = withContext(Dispatchers.IO) {
        val conn = URL(base + path).openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "POST"
            conn.connectTimeout = TIMEOUT_MS
            conn.readTimeout = TIMEOUT_MS
            conn.doOutput = true
            conn.useCaches = false
            conn.instanceFollowRedirects = false
            conn.setRequestProperty("Content-Type", "application/json")
            conn.setRequestProperty("Accept", "application/json")
            val payload = JSONObject()
            for ((k, v) in body) payload.put(k, v)
            conn.outputStream.use { it.write(payload.toString().toByteArray(Charsets.UTF_8)) }
            val status = conn.responseCode
            val stream = if (status in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.use { it.readBytes().toString(Charsets.UTF_8) }.orEmpty()
            val json = try {
                if (text.isBlank()) JSONObject() else JSONObject(text)
            } catch (e: JSONException) {
                JSONObject()
            }
            ApiAnswer(status, json)
        } finally {
            conn.disconnect()
        }
    }

    private companion object {
        const val TIMEOUT_MS = 25_000
    }
}
