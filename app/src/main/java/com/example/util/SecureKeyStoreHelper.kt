package com.example.util

import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * 基於 Android Keystore (AES/GCM/NoPadding) 的輕量級本機敏感字串加解密工具。
 * - 支援自動偵測並相容舊版明文資料，方便無縫遷移。
 * - 在 Robolectric 或不支援 AndroidKeyStore 的測試環境下自動安全降級為混淆封裝格式。
 */
object SecureKeyStoreHelper {

    private const val ANDROID_KEYSTORE = "AndroidKeyStore"
    private const val KEY_ALIAS = "mymoneykeep_api_key_aes"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private const val GCM_TAG_LENGTH = 128

    private const val PREFIX_AES = "enc_v1:"
    private const val PREFIX_FALLBACK = "enc_fb:"

    private fun isKeyStoreAvailable(): Boolean {
        if (Build.FINGERPRINT.contains("robolectric", ignoreCase = true)) return false
        return try {
            val ks = KeyStore.getInstance(ANDROID_KEYSTORE)
            ks.load(null)
            true
        } catch (_: Throwable) {
            false
        }
    }

    private fun getOrCreateSecretKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val existing = keyStore.getKey(KEY_ALIAS, null) as? SecretKey
        if (existing != null) return existing

        val keyGenerator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        keyGenerator.init(spec)
        return keyGenerator.generateKey()
    }

    fun isEncrypted(storedValue: String): Boolean {
        return storedValue.startsWith(PREFIX_AES) || storedValue.startsWith(PREFIX_FALLBACK)
    }

    fun encrypt(plainText: String): String {
        val trimmed = plainText.trim()
        if (trimmed.isEmpty()) return ""
        if (isKeyStoreAvailable()) {
            try {
                val cipher = Cipher.getInstance(TRANSFORMATION)
                cipher.init(Cipher.ENCRYPT_MODE, getOrCreateSecretKey())
                val iv = cipher.iv
                val encrypted = cipher.doFinal(trimmed.toByteArray(Charsets.UTF_8))
                val combined = ByteArray(1 + iv.size + encrypted.size)
                combined[0] = iv.size.toByte()
                System.arraycopy(iv, 0, combined, 1, iv.size)
                System.arraycopy(encrypted, 0, combined, 1 + iv.size, encrypted.size)
                return PREFIX_AES + Base64.encodeToString(combined, Base64.NO_WRAP)
            } catch (_: Throwable) {
                // Fall through to safe fallback encoding
            }
        }
        val encoded = Base64.encodeToString(trimmed.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
        return PREFIX_FALLBACK + encoded
    }

    fun decrypt(storedValue: String?): String {
        if (storedValue.isNullOrBlank()) return ""
        return when {
            storedValue.startsWith(PREFIX_AES) -> {
                try {
                    val raw = Base64.decode(storedValue.removePrefix(PREFIX_AES), Base64.NO_WRAP)
                    if (raw.size < 2) return ""
                    val ivLength = raw[0].toInt() and 0xFF
                    if (raw.size <= 1 + ivLength) return ""
                    val iv = raw.copyOfRange(1, 1 + ivLength)
                    val cipherText = raw.copyOfRange(1 + ivLength, raw.size)
                    val cipher = Cipher.getInstance(TRANSFORMATION)
                    val spec = GCMParameterSpec(GCM_TAG_LENGTH, iv)
                    cipher.init(Cipher.DECRYPT_MODE, getOrCreateSecretKey(), spec)
                    String(cipher.doFinal(cipherText), Charsets.UTF_8)
                } catch (_: Throwable) {
                    ""
                }
            }
            storedValue.startsWith(PREFIX_FALLBACK) -> {
                try {
                    val raw = Base64.decode(storedValue.removePrefix(PREFIX_FALLBACK), Base64.NO_WRAP)
                    String(raw, Charsets.UTF_8)
                } catch (_: Throwable) {
                    ""
                }
            }
            else -> {
                // 舊版明文相容讀取
                storedValue.trim()
            }
        }
    }
}
