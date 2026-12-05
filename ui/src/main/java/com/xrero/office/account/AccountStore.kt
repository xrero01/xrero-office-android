package com.xrero.office.account

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Log
import org.json.JSONObject
import java.io.File
import java.security.KeyStore
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** A stored session: the sign-in token and the details shown in the app. Never the password. */
data class StoredAccount(val token: String, val info: AccountInfo)

/** Where the session lives between launches. */
interface AccountStore {
    fun load(): StoredAccount?
    fun save(account: StoredAccount)
    fun clear()
}

/** Encrypts the token at rest (plan section 2.2: the iOS Keychain "this device only" equivalent). */
interface TokenVault {
    /** iv + ciphertext, or null when encryption is not available (then nothing is stored). */
    fun seal(plain: ByteArray): Pair<ByteArray, ByteArray>?
    fun open(iv: ByteArray, sealed: ByteArray): ByteArray?
}

/**
 * AES-256-GCM with a key that never leaves Android Keystore. The key is not exportable and not part of any backup,
 * so a token copied to another device can never be decrypted there.
 */
class KeystoreTokenVault(private val alias: String = "xr-account-token") : TokenVault {
    private fun key(): SecretKey {
        val ks = KeyStore.getInstance(PROVIDER).apply { load(null) }
        (ks.getKey(alias, null) as? SecretKey)?.let { return it }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, PROVIDER)
        gen.init(
            KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return gen.generateKey()
    }

    override fun seal(plain: ByteArray): Pair<ByteArray, ByteArray>? = try {
        val c = Cipher.getInstance(TRANSFORMATION)
        c.init(Cipher.ENCRYPT_MODE, key())
        c.iv to c.doFinal(plain)
    } catch (e: Exception) {
        Log.w(TAG, "token not stored: keystore unavailable ($e)")
        null
    }

    override fun open(iv: ByteArray, sealed: ByteArray): ByteArray? = try {
        val c = Cipher.getInstance(TRANSFORMATION)
        c.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, iv))
        c.doFinal(sealed)
    } catch (e: Exception) {
        Log.w(TAG, "stored token unreadable ($e)")
        null
    }

    private companion object {
        const val PROVIDER = "AndroidKeyStore"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
    }
}

/**
 * One small JSON file in no-backup storage (`noBackupFilesDir`: never in cloud backup or device transfer): the sealed
 * token plus the name and email shown in the app.
 */
class FileAccountStore(dir: File, private val vault: TokenVault) : AccountStore {
    private val file = File(dir, "xr-account.json")

    override fun load(): StoredAccount? = try {
        if (!file.isFile) {
            null
        } else {
            val o = JSONObject(file.readText(Charsets.UTF_8))
            val dec = Base64.getDecoder()
            val token = vault.open(dec.decode(o.getString("iv")), dec.decode(o.getString("token")))
                ?.toString(Charsets.UTF_8)
            if (token.isNullOrEmpty()) {
                null
            } else {
                StoredAccount(token, AccountInfo(o.optString("name"), o.optString("email"), o.optString("plan", "free")))
            }
        }
    } catch (e: Exception) {
        Log.w(TAG, "stored account unreadable ($e)")
        null
    }

    override fun save(account: StoredAccount) {
        val sealed = vault.seal(account.token.toByteArray(Charsets.UTF_8)) ?: return
        val enc = Base64.getEncoder()
        val o = JSONObject()
            .put("v", 1)
            .put("iv", enc.encodeToString(sealed.first))
            .put("token", enc.encodeToString(sealed.second))
            .put("name", account.info.name)
            .put("email", account.info.email)
            .put("plan", account.info.plan)
        try {
            file.parentFile?.mkdirs()
            val tmp = File(file.parentFile, ".xr-account.json.tmp")
            tmp.writeText(o.toString(), Charsets.UTF_8)
            if (!tmp.renameTo(file)) {
                tmp.delete()
                Log.w(TAG, "account not stored (rename failed)")
            }
        } catch (e: Exception) {
            Log.w(TAG, "account not stored ($e)")
        }
    }

    override fun clear() {
        if (file.exists() && !file.delete()) Log.w(TAG, "stored account not removed")
    }
}

/** A store that keeps nothing between launches (tests). */
class MemoryAccountStore(var stored: StoredAccount? = null) : AccountStore {
    override fun load(): StoredAccount? = stored
    override fun save(account: StoredAccount) { stored = account }
    override fun clear() { stored = null }
}

private const val TAG = "XR account"
