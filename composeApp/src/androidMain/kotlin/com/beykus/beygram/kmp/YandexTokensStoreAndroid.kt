package com.beykus.beygram.kmp

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import com.beykus.beygram.kmp.music.YandexTokens
import org.json.JSONObject
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Android token storage: OAuth tokens are encrypted with an AES-256-GCM key held in AndroidKeyStore
 * and stored in private SharedPreferences. If the keystore is unavailable (broken/older device),
 * the store falls back to private SharedPreferences only. Never logs token material.
 */
private class AndroidYandexTokensStore(context: Context) : YandexTokensStore {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private fun secretKey(): SecretKey? = runCatching {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val existing = (keyStore.getEntry(KEY_ALIAS, null) as? KeyStore.SecretKeyEntry)?.secretKey
        if (existing != null) return@runCatching existing
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        generator.generateKey()
    }.getOrNull()

    override fun read(): YandexTokens? {
        val blob = prefs.getString(KEY_BLOB, null)
        if (!blob.isNullOrBlank()) {
            val decrypted = runCatching {
                val parts = blob.split(':')
                require(parts.size == 2)
                val iv = Base64.decode(parts[0], Base64.NO_WRAP)
                val cipherText = Base64.decode(parts[1], Base64.NO_WRAP)
                val key = secretKey() ?: error("No AndroidKeyStore key")
                val cipher = Cipher.getInstance(TRANSFORMATION)
                cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
                cipher.doFinal(cipherText).decodeToString()
            }.getOrNull()
            if (decrypted != null) return parseJson(decrypted)
        }
        // Legacy plaintext SharedPreferences entries (pre-encryption): read once, migrated on write.
        val access = prefs.getString(KEY_ACCESS, null)?.takeIf { it.isNotBlank() } ?: return null
        val refresh = prefs.getString(KEY_REFRESH, null)?.takeIf { it.isNotBlank() }
        val expiresAtMs = prefs.getLong(KEY_EXPIRES_AT, 0L)
        return YandexTokens(accessToken = access, refreshToken = refresh, expiresAtMs = expiresAtMs)
    }

    private fun parseJson(raw: String): YandexTokens? = runCatching {
        val json = JSONObject(raw)
        val access = json.optString(KEY_ACCESS).takeIf { it.isNotBlank() } ?: return null
        val refresh = json.optString(KEY_REFRESH).takeIf { it.isNotBlank() }
        val expires = json.optLong(KEY_EXPIRES_AT, 0L)
        YandexTokens(accessToken = access, refreshToken = refresh, expiresAtMs = expires)
    }.getOrNull()

    override fun write(tokens: YandexTokens?) {
        val editor = prefs.edit()
        if (tokens == null || tokens.accessToken.isBlank()) {
            editor.remove(KEY_BLOB).remove(KEY_ACCESS).remove(KEY_REFRESH).remove(KEY_EXPIRES_AT).apply()
            return
        }
        val json = JSONObject().apply {
            put(KEY_ACCESS, tokens.accessToken)
            if (!tokens.refreshToken.isNullOrBlank()) put(KEY_REFRESH, tokens.refreshToken)
            put(KEY_EXPIRES_AT, tokens.expiresAtMs)
        }.toString()
        val blob = runCatching {
            val key = secretKey() ?: error("No AndroidKeyStore key")
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, key)
            val iv = cipher.iv
            val cipherText = cipher.doFinal(json.encodeToByteArray())
            Base64.encodeToString(iv, Base64.NO_WRAP) + ":" + Base64.encodeToString(cipherText, Base64.NO_WRAP)
        }.getOrNull()
        if (blob != null) {
            editor.putString(KEY_BLOB, blob)
            editor.remove(KEY_ACCESS).remove(KEY_REFRESH).remove(KEY_EXPIRES_AT)
        } else {
            // Fallback: private SharedPreferences (no log, no external storage).
            editor.remove(KEY_BLOB)
            editor.putString(KEY_ACCESS, tokens.accessToken)
            if (tokens.refreshToken.isNullOrBlank()) editor.remove(KEY_REFRESH)
            else editor.putString(KEY_REFRESH, tokens.refreshToken)
            editor.putLong(KEY_EXPIRES_AT, tokens.expiresAtMs)
        }
        editor.apply()
    }

    private companion object {
        const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val KEY_ALIAS = "beygram_yandex_tokens_aes_gcm"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val PREFS_NAME = "beygram_kmp_yandex_tokens"
        const val KEY_BLOB = "tokens_encrypted"
        const val KEY_ACCESS = "access_token"
        const val KEY_REFRESH = "refresh_token"
        const val KEY_EXPIRES_AT = "expires_at_ms"
    }
}

@Composable
internal actual fun rememberPlatformYandexTokensStore(): YandexTokensStore {
    val context = LocalContext.current.applicationContext
    return remember(context) { AndroidYandexTokensStore(context) }
}
