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

    override fun encrypt(plainText: String): String {
        if (plainText.isEmpty()) return ""
        return runCatching {
            val secretKey = getOrCreateKey()
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, secretKey)
            val iv = cipher.iv
            val encrypted = cipher.doFinal(plainText.toByteArray(Charsets.UTF_8))
            val combined = ByteArray(iv.size + encrypted.size)
            System.arraycopy(iv, 0, combined, 0, iv.size)
            System.arraycopy(encrypted, 0, combined, iv.size, encrypted.size)
            PREFIX_ENC + Base64.encodeToString(combined, Base64.NO_WRAP)
        }.getOrElse { err ->
            if (allowPlaintextFallback) {
                // Fallback strictly for headless JVM/Robolectric unit test environments without AndroidKeyStore
                PREFIX_PLAIN + Base64.encodeToString(plainText.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
            } else {
                throw IllegalStateException("AndroidKeyStore 加密失败，已拒绝明文落盘", err)
            }
        }
    }

    override fun decrypt(cipherText: String): String {
        if (cipherText.isEmpty()) return ""
        return when {
            cipherText.startsWith(PREFIX_ENC) -> runCatching {
                val payload = Base64.decode(cipherText.removePrefix(PREFIX_ENC), Base64.NO_WRAP)
                val iv = payload.copyOfRange(0, IV_SIZE)
                val encrypted = payload.copyOfRange(IV_SIZE, payload.size)
                val cipher = Cipher.getInstance(TRANSFORMATION)
                cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(TAG_BITS, iv))
                String(cipher.doFinal(encrypted), Charsets.UTF_8)
            }.getOrDefault("")

            cipherText.startsWith(PREFIX_PLAIN) -> runCatching {
                val bytes = Base64.decode(cipherText.removePrefix(PREFIX_PLAIN), Base64.NO_WRAP)
                String(bytes, Charsets.UTF_8)
            }.getOrDefault("")

            else -> cipherText
        }
    }

    private fun getOrCreateKey(): SecretKey {
        val keyStore = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
        val existing = keyStore.getKey(keyAlias, null) as? SecretKey
        if (existing != null) return existing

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
        private const val PREFIX_ENC = "enc_v1:"
        private const val PREFIX_PLAIN = "b64_v1:"

        private fun isRobolectricTestEnv(): Boolean {
            val fp = runCatching { Build.FINGERPRINT }.getOrNull().orEmpty()
            return fp.isBlank() || fp.equals("robolectric", ignoreCase = true)
        }
    }
}
