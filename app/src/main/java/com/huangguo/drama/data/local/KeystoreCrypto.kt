package com.huangguo.drama.data.local

import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

interface SecretCipher {
    fun encrypt(plainText: String): String
    fun decrypt(cipherText: String): String
}

class AndroidKeystoreCipher(
    private val keyAlias: String = "huangguo_drama_api_keys_v1",
    private val allowPlaintextFallback: Boolean = isRobolectricTestEnv()
) : SecretCipher {

    private val keyLock = Any()

    override fun encrypt(plainText: String): String {
        if (plainText.isBlank()) return ""
        val primaryAttempt = runCatching { encryptWithKeystore(plainText, forceRegenerateKey = false) }
        if (primaryAttempt.isSuccess) return primaryAttempt.getOrThrow()

        // If KeyStore entry was corrupted/invalidated (e.g., lock screen/backup restore), try one clean reset
        val retryAttempt = runCatching { encryptWithKeystore(plainText, forceRegenerateKey = true) }
        if (retryAttempt.isSuccess) return retryAttempt.getOrThrow()

        val err = retryAttempt.exceptionOrNull() ?: primaryAttempt.exceptionOrNull()
        return if (allowPlaintextFallback) {
            // Fallback strictly for headless JVM/Robolectric unit test environments without AndroidKeyStore
            PREFIX_PLAIN + Base64.encodeToString(plainText.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
        } else {
            throw IllegalStateException("AndroidKeyStore 加密失败，已拒绝明文落盘", err)
        }
    }

    override fun decrypt(cipherText: String): String {
        if (cipherText.isBlank()) return ""
        val normalized = cipherText.trim()
        return when {
            normalized.startsWith(PREFIX_ENC) -> runCatching {
                val encoded = normalized.removePrefix(PREFIX_ENC)
                if (encoded.isBlank()) return ""
                val payload = Base64.decode(encoded, Base64.NO_WRAP)
                if (payload.size < IV_SIZE + TAG_BYTES) return ""
                val iv = payload.copyOfRange(0, IV_SIZE)
                val encrypted = payload.copyOfRange(IV_SIZE, payload.size)
                val cipher = Cipher.getInstance(TRANSFORMATION)
                cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(TAG_BITS, iv))
                String(cipher.doFinal(encrypted), Charsets.UTF_8)
            }.getOrDefault("")

            normalized.startsWith(PREFIX_PLAIN) -> {
                if (!allowPlaintextFallback) return ""
                runCatching {
                    val encoded = normalized.removePrefix(PREFIX_PLAIN)
                    if (encoded.isBlank()) return ""
                    val bytes = Base64.decode(encoded, Base64.NO_WRAP)
                    String(bytes, Charsets.UTF_8)
                }.getOrDefault("")
            }

            UNKNOWN_VERSION_PREFIX_REGEX.matches(normalized) -> ""

            else -> cipherText
        }
    }

    private fun encryptWithKeystore(plainText: String, forceRegenerateKey: Boolean): String {
        val secretKey = if (forceRegenerateKey) regenerateKey() else getOrCreateKey()
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, secretKey)
        val iv = cipher.iv
        require(iv != null && iv.size == IV_SIZE) { "Invalid AES-GCM IV size: ${iv?.size ?: 0}" }
        val encrypted = cipher.doFinal(plainText.toByteArray(Charsets.UTF_8))
        val combined = ByteArray(iv.size + encrypted.size)
        System.arraycopy(iv, 0, combined, 0, iv.size)
        System.arraycopy(encrypted, 0, combined, iv.size, encrypted.size)
        return PREFIX_ENC + Base64.encodeToString(combined, Base64.NO_WRAP)
    }

    private fun getOrCreateKey(): SecretKey = synchronized(keyLock) {
        val keyStore = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
        val existing = runCatching { keyStore.getKey(keyAlias, null) as? SecretKey }.getOrNull()
        if (existing != null) return existing
        generateKeyLocked()
    }

    private fun regenerateKey(): SecretKey = synchronized(keyLock) {
        runCatching {
            val keyStore = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
            if (keyStore.containsAlias(keyAlias)) {
                keyStore.deleteEntry(keyAlias)
            }
        }
        generateKeyLocked()
    }

    private fun generateKeyLocked(): SecretKey {
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE_PROVIDER)
        val spec = KeyGenParameterSpec.Builder(
            keyAlias,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        generator.init(spec)
        return generator.generateKey()
    }

    companion object {
        private const val KEYSTORE_PROVIDER = "AndroidKeyStore"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val IV_SIZE = 12
        private const val TAG_BITS = 128
        private const val TAG_BYTES = TAG_BITS / 8
        private const val PREFIX_ENC = "enc_v1:"
        private const val PREFIX_PLAIN = "b64_v1:"
        private val UNKNOWN_VERSION_PREFIX_REGEX = Regex("^(enc|b64)_v\\d+:.*", RegexOption.DOT_MATCHES_ALL)

        private fun isRobolectricTestEnv(): Boolean {
            val fp = runCatching { Build.FINGERPRINT }.getOrNull().orEmpty()
            return fp.isBlank() || fp.equals("robolectric", ignoreCase = true)
        }
    }
}
