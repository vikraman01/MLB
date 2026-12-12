package com.vikraman.mlb

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import org.json.JSONObject

/** Device-local encrypted storage for imported Telegram session JSON. */
class SessionVault(context: Context) {
    private val prefs = context.getSharedPreferences("mlb_secure_session", Context.MODE_PRIVATE)
    private val alias = "mlb_telegram_session_key"

    fun save(json: String) {
        require(json.toByteArray(Charsets.UTF_8).size <= 1024 * 1024) {
            "The session JSON is unexpectedly large (maximum 1 MiB)."
        }
        val data = runCatching { JSONObject(json) }
            .getOrElse { throw IllegalArgumentException("The selected file is not valid JSON.", it) }

        fun firstNonBlank(vararg keys: String): String? =
            keys.firstNotNullOfOrNull { key ->
                data.optString(key, "").trim().takeIf { it.isNotBlank() && it != "null" }
            }

        val session = firstNonBlank("USER_SESSION_STRING", "user_session_string", "session_string", "session")
        val apiIdText = firstNonBlank("TELEGRAM_API", "api_id", "telegram_api")
        val apiHash = firstNonBlank("TELEGRAM_HASH", "api_hash", "telegram_hash")
        require(!session.isNullOrBlank()) {
            "JSON must contain a Pyrogram/Kurigram session string."
        }
        val apiId = apiIdText?.toLongOrNull()
        require(apiId != null && apiId in 1..Int.MAX_VALUE.toLong()) {
            "JSON must contain a valid positive Telegram api_id."
        }
        require(!apiHash.isNullOrBlank()) {
            "JSON must contain a Telegram api_hash."
        }

        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val encrypted = cipher.doFinal(json.toByteArray(Charsets.UTF_8))
        val iv = Base64.encodeToString(cipher.iv, Base64.NO_WRAP)
        val payload = Base64.encodeToString(encrypted, Base64.NO_WRAP)
        check(prefs.edit().putString("iv", iv).putString("payload", payload).commit()) { "Unable to save the encrypted session." }
    }

    fun load(): String? {
        val ivText = prefs.getString("iv", null) ?: return null
        val payloadText = prefs.getString("payload", null) ?: return null
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(128, Base64.decode(ivText, Base64.NO_WRAP)))
        return String(cipher.doFinal(Base64.decode(payloadText, Base64.NO_WRAP)), Charsets.UTF_8)
    }

    fun clear() {
        check(prefs.edit().clear().commit()) { "Unable to clear the encrypted session." }
        val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        if (keyStore.containsAlias(alias)) keyStore.deleteEntry(alias)
    }

    private fun getOrCreateKey(): SecretKey {
        val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (keyStore.getKey(alias, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setRandomizedEncryptionRequired(true)
            .build())
        return generator.generateKey()
    }
}
