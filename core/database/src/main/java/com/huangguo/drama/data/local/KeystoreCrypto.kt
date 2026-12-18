package com.huangguo.drama.data.local

import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.nio.ByteBuffer
import java.security.GeneralSecurityException
import java.security.Key
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

enum class DecryptStatus {
    EMPTY,
    OK,
    LEGACY_PLAINTEXT,
    KEYSTORE_INVALIDATED,
    CORRUPTED_DATA,
    UNSUPPORTED_VERSION,
    PLAINTEXT_DISALLOWED
}

data class DecryptResult(
    val status: DecryptStatus,
    val plainText: String = "",
    val errorMessage: String = ""
) {
    val isHealthy: Boolean
        get() = status == DecryptStatus.EMPTY ||
            status == DecryptStatus.OK ||
            status == DecryptStatus.LEGACY_PLAINTEXT

    val isKeystoreFailure: Boolean
        get() = status == DecryptStatus.KEYSTORE_INVALIDATED ||
            status == DecryptStatus.CORRUPTED_DATA ||
            status == DecryptStatus.UNSUPPORTED_VERSION ||
            status == DecryptStatus.PLAINTEXT_DISALLOWED
}

interface SecretCipher {
    fun encrypt(plainText: String): String
    fun decrypt(cipherText: String): String
    /** Explicit recovery only. Implementations must preserve keys used by existing ciphertext. */
    fun resetKeyAlias(): Boolean = false

    @Deprecated("Automatic shared-key resets can invalidate other stores; use encrypt")
    fun encryptWithAliasResetRetry(plainText: String): String = encrypt(plainText)

    fun decryptWithStatus(cipherText: String): DecryptResult {
        if (cipherText.isBlank()) return DecryptResult(DecryptStatus.EMPTY)
        return try {
            val plain = decrypt(cipherText)
            if (plain.isEmpty()) {
                DecryptResult(
                    status = DecryptStatus.KEYSTORE_INVALIDATED,
                    plainText = "",
                    errorMessage = "密钥解密返回空值，可能已失效"
                )
            } else {
                DecryptResult(status = DecryptStatus.OK, plainText = plain)
            }
        } catch (t: Throwable) {
            DecryptResult(
                status = DecryptStatus.KEYSTORE_INVALIDATED,
                plainText = "",
                errorMessage = t.message ?: t.javaClass.simpleName
            )
        }
    }
}

// A null result alone is insufficient: an existing alias might be temporarily unreadable.
internal fun resolveKeystoreKey(
    forEncryption: Boolean,
    readKey: () -> Key?,
    containsAlias: () -> Boolean,
    generate: () -> SecretKey
): SecretKey {
    val existing = readKey()
    if (existing is SecretKey) return existing
    if (!forEncryption || existing != null || containsAlias()) {
        throw GeneralSecurityException("Keystore 密钥不存在或暂时无法读取")
    }
    return generate()
}

class AndroidKeystoreCipher(
    private val keyAlias: String = "huangguo_drama_api_keys_v1",
    private val allowPlaintextFallback: Boolean = isRobolectricTestEnv()
) : SecretCipher {

    override fun encrypt(plainText: String): String {
        if (plainText.isBlank()) return ""
        return try {
            encryptWithKeystore(plainText)
        } catch (err: Exception) {
            if (!allowPlaintextFallback) {
                throw IllegalStateException("AndroidKeyStore 加密失败，已拒绝自动重建共享密钥或明文落盘", err)
            }
            PREFIX_PLAIN + Base64.encodeToString(plainText.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
        }
    }

    override fun resetKeyAlias(): Boolean {
        if (allowPlaintextFallback && isRobolectricTestEnv()) return true
        return runCatching { rotateKey(); true }.getOrDefault(false)
    }

    override fun decrypt(cipherText: String): String = decryptWithStatus(cipherText).plainText

    override fun decryptWithStatus(cipherText: String): DecryptResult {
        if (cipherText.isBlank()) return DecryptResult(DecryptStatus.EMPTY)
        val normalized = cipherText.trim()
        return when {
            normalized.startsWith(PREFIX_VERSIONED_ENC) -> {
                val versioned = normalized.removePrefix(PREFIX_VERSIONED_ENC)
                val generation = versioned.substringBefore(':')
                if (!GENERATION_REGEX.matches(generation) || ':' !in versioned) {
                    DecryptResult(DecryptStatus.CORRUPTED_DATA, errorMessage = "密钥版本标识无效")
                } else {
                    decryptKeystorePayload(versioned.substringAfter(':'), generationAlias(generation))
                }
            }
            normalized.startsWith(PREFIX_ENC) -> decryptKeystorePayload(normalized.removePrefix(PREFIX_ENC), keyAlias)

            normalized.startsWith(PREFIX_PLAIN) -> {
                if (!allowPlaintextFallback) {
                    DecryptResult(
                        status = DecryptStatus.PLAINTEXT_DISALLOWED,
                        errorMessage = "当前环境禁止读取明文回退密文"
                    )
                } else {
                    val encoded = normalized.removePrefix(PREFIX_PLAIN)
                    if (encoded.isBlank()) {
                        DecryptResult(DecryptStatus.CORRUPTED_DATA, errorMessage = "回退密文为空")
                    } else {
                        runCatching {
                            val bytes = Base64.decode(encoded, Base64.NO_WRAP)
                            DecryptResult(DecryptStatus.OK, String(bytes, Charsets.UTF_8))
                        }.getOrElse { err ->
                            DecryptResult(
                                status = DecryptStatus.CORRUPTED_DATA,
                                errorMessage = err.message ?: "回退密文 Base64 损坏"
                            )
                        }
                    }
                }
            }

            UNKNOWN_VERSION_PREFIX_REGEX.matches(normalized) -> DecryptResult(
                status = DecryptStatus.UNSUPPORTED_VERSION,
                errorMessage = "不支持的密文版本前缀"
            )

            !allowPlaintextFallback -> DecryptResult(
                DecryptStatus.PLAINTEXT_DISALLOWED, errorMessage = "检测到未加密的旧配置，请从加密备份恢复或重新配置"
            )
            else -> DecryptResult(DecryptStatus.LEGACY_PLAINTEXT, plainText = cipherText)
        }
    }

    private fun decryptKeystorePayload(encoded: String, alias: String): DecryptResult {
        if (encoded.isBlank()) {
            return DecryptResult(DecryptStatus.CORRUPTED_DATA, errorMessage = "加密负载为空")
        }
        val payload = runCatching { Base64.decode(encoded, Base64.NO_WRAP) }.getOrElse { err ->
            return DecryptResult(
                status = DecryptStatus.CORRUPTED_DATA,
                errorMessage = err.message ?: "密文 Base64 解码失败"
            )
        }
        if (payload.size < IV_SIZE + TAG_BYTES) {
            return DecryptResult(
                status = DecryptStatus.CORRUPTED_DATA,
                errorMessage = "密文长度不足（${payload.size} 字节）"
            )
        }
        return try {
            val iv = payload.copyOfRange(0, IV_SIZE)
            val encrypted = payload.copyOfRange(IV_SIZE, payload.size)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, loadKey(forEncryption = false, alias = alias), GCMParameterSpec(TAG_BITS, iv))
            val plain = String(cipher.doFinal(encrypted), Charsets.UTF_8)
            DecryptResult(DecryptStatus.OK, plainText = plain)
        } catch (e: AEADBadTagException) {
            DecryptResult(
                status = DecryptStatus.KEYSTORE_INVALIDATED,
                errorMessage = "Keystore 密钥不匹配或密文校验失败：${e.message.orEmpty()}"
            )
        } catch (e: GeneralSecurityException) {
            DecryptResult(
                status = DecryptStatus.KEYSTORE_INVALIDATED,
                errorMessage = "Keystore 密钥不可用：${e.message ?: e.javaClass.simpleName}"
            )
        } catch (e: Exception) {
            DecryptResult(
                status = DecryptStatus.KEYSTORE_INVALIDATED,
                errorMessage = e.message ?: e.javaClass.simpleName
            )
        }
    }

    private fun encryptWithKeystore(plainText: String): String {
        val (alias, secretKey) = synchronized(keyLock) {
            val store = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
            val alias = store.aliases().toList().filter { it.startsWith(generationAlias("")) }
                .filter { GENERATION_REGEX.matches(it.removePrefix(generationAlias(""))) }
                .maxOrNull() ?: keyAlias
            alias to loadKey(forEncryption = true, alias = alias)
        }
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, secretKey)
        val iv = cipher.iv
        require(iv != null && iv.size == IV_SIZE) { "Invalid AES-GCM IV size: ${iv?.size ?: 0}" }
        val encrypted = cipher.doFinal(plainText.toByteArray(Charsets.UTF_8))
        val combined = ByteArray(iv.size + encrypted.size)
        System.arraycopy(iv, 0, combined, 0, iv.size)
        System.arraycopy(encrypted, 0, combined, iv.size, encrypted.size)
        val prefix = if (alias == keyAlias) PREFIX_ENC
            else PREFIX_VERSIONED_ENC + alias.removePrefix(generationAlias("")) + ":"
        return prefix + Base64.encodeToString(combined, Base64.NO_WRAP)
    }

    private fun loadKey(forEncryption: Boolean, alias: String): SecretKey = synchronized(keyLock) {
        val keyStore = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
        resolveKeystoreKey(
            forEncryption,
            readKey = { keyStore.getKey(alias, null) },
            containsAlias = { keyStore.containsAlias(alias) },
            generate = { generateKeyLocked(alias) }
        )
    }

    // Each ciphertext retains its key generation. Explicit recovery never deletes a key used
    // by another store or by a backup; a partial recovery cannot make healthy data unreadable.
    private fun generationAlias(generation: String) = "$keyAlias.generation.$generation"

    private fun rotateKey(): SecretKey = synchronized(keyLock) {
        val store = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
        val last = store.aliases().toList().filter { it.startsWith(generationAlias("")) }
            .mapNotNull { it.removePrefix(generationAlias("")).substringBefore('_').toLongOrNull() }
            .maxOrNull() ?: 0L
        val next = maxOf(System.currentTimeMillis(), Math.addExact(last, 1L))
        val generation = next.toString().padStart(19, '0') + "_" + java.util.UUID.randomUUID().toString()
        generateKeyLocked(generationAlias(generation))
    }

    private fun generateKeyLocked(alias: String): SecretKey {
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE_PROVIDER)
        val spec = KeyGenParameterSpec.Builder(
            alias,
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
        // Config and agent stores can create separate cipher instances for the same alias.
        private val keyLock = Any()
        private const val KEYSTORE_PROVIDER = "AndroidKeyStore"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val IV_SIZE = 12
        private const val TAG_BITS = 128
        private const val TAG_BYTES = TAG_BITS / 8
        private const val PREFIX_ENC = "enc_v1:"
        private const val PREFIX_VERSIONED_ENC = "enc_v2:"
        private val GENERATION_REGEX = Regex("[a-zA-Z0-9_-]{1,80}")
        private const val PREFIX_PLAIN = "b64_v1:"
        private val UNKNOWN_VERSION_PREFIX_REGEX = Regex("^(enc|b64)_v\\d+:.*", RegexOption.DOT_MATCHES_ALL)

        private fun isRobolectricTestEnv(): Boolean {
            val fp = runCatching { Build.FINGERPRINT }.getOrNull().orEmpty()
            return fp.isBlank() || fp.equals("robolectric", ignoreCase = true)
        }
    }
}

/**
 * 面向跨设备换机迁移的 `.hgcfg` 口令加密容器。
 *
 * 容器二进制布局（大端序）：
 * - `[0..11]`  12 字节 ASCII Magic: `"HGCFG_ENC_V1"`
 * - `[12..15]` 4 字节 PBKDF2 迭代次数（默认 150,000）
 * - `[16..31]` 16 字节随机 Salt
 * - `[32..43]` 12 字节随机 AES-GCM IV
 * - `[44..N]`  AES-256-GCM 密文与 16 字节认证标签（AAD 绑定前 32 字节容器头）
 */
object PassphraseConfigCrypto {

    const val MAGIC = "HGCFG_ENC_V1"
    const val PBKDF2_ALGORITHM = "PBKDF2WithHmacSHA256"
    const val PBKDF2_ITERATIONS = 150_000
    const val KEY_LENGTH_BITS = 256
    const val SALT_BYTES = 16
    const val IV_BYTES = 12
    const val GCM_TAG_BITS = 128

    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private const val TAG_BYTES = GCM_TAG_BITS / 8
    private const val MIN_ITERATIONS = 10_000
    private const val MAX_ITERATIONS = 2_000_000
    private val MAGIC_BYTES = MAGIC.toByteArray(Charsets.US_ASCII)
    private val AAD_LENGTH = MAGIC_BYTES.size + Int.SIZE_BYTES + SALT_BYTES
    private val HEADER_LENGTH = AAD_LENGTH + IV_BYTES

    private val secureRandom = SecureRandom()

    fun isEncryptedContainer(bytes: ByteArray): Boolean {
        if (bytes.size < HEADER_LENGTH + TAG_BYTES) return false
        for (i in MAGIC_BYTES.indices) {
            if (bytes[i] != MAGIC_BYTES[i]) return false
        }
        return true
    }

    fun encrypt(plainText: String, passphrase: String): ByteArray {
        require(passphrase.isNotBlank()) { "加密口令不能为空" }
        val salt = ByteArray(SALT_BYTES).also { secureRandom.nextBytes(it) }
        val iv = ByteArray(IV_BYTES).also { secureRandom.nextBytes(it) }

        val headerAad = ByteBuffer.allocate(AAD_LENGTH)
            .put(MAGIC_BYTES)
            .putInt(PBKDF2_ITERATIONS)
            .put(salt)
            .array()

        val keyBytes = deriveKeyBytes(passphrase, salt, PBKDF2_ITERATIONS)
        return try {
            val secretKey = SecretKeySpec(keyBytes, "AES")
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, secretKey, GCMParameterSpec(GCM_TAG_BITS, iv))
            cipher.updateAAD(headerAad)
            val encrypted = cipher.doFinal(plainText.toByteArray(Charsets.UTF_8))

            ByteBuffer.allocate(HEADER_LENGTH + encrypted.size)
                .put(headerAad)
                .put(iv)
                .put(encrypted)
                .array()
        } finally {
            keyBytes.fill(0)
        }
    }

    fun decrypt(containerBytes: ByteArray, passphrase: String): Result<String> {
        if (passphrase.isBlank()) {
            return Result.failure(IllegalArgumentException("解密口令不能为空"))
        }
        if (!isEncryptedContainer(containerBytes)) {
            return Result.failure(IllegalArgumentException("无效的 .hgcfg 加密容器（文件头不匹配 $MAGIC）"))
        }
        return try {
            val buffer = ByteBuffer.wrap(containerBytes)
            val magic = ByteArray(MAGIC_BYTES.size).also { buffer.get(it) }
            if (!magic.contentEquals(MAGIC_BYTES)) {
                return Result.failure(IllegalArgumentException("无效的 .hgcfg 魔数头"))
            }
            val iterations = buffer.int
            if (iterations !in MIN_ITERATIONS..MAX_ITERATIONS) {
                return Result.failure(IllegalArgumentException("非法的 PBKDF2 迭代参数：$iterations"))
            }
            val salt = ByteArray(SALT_BYTES).also { buffer.get(it) }
            val iv = ByteArray(IV_BYTES).also { buffer.get(it) }
            val encrypted = ByteArray(buffer.remaining()).also { buffer.get(it) }
            if (encrypted.size < TAG_BYTES) {
                return Result.failure(IllegalArgumentException(".hgcfg 密文长度损坏"))
            }

            val headerAad = containerBytes.copyOfRange(0, AAD_LENGTH)
            val keyBytes = deriveKeyBytes(passphrase, salt, iterations)
            try {
                val secretKey = SecretKeySpec(keyBytes, "AES")
                val cipher = Cipher.getInstance(TRANSFORMATION)
                cipher.init(Cipher.DECRYPT_MODE, secretKey, GCMParameterSpec(GCM_TAG_BITS, iv))
                cipher.updateAAD(headerAad)
                val plainBytes = cipher.doFinal(encrypted)
                Result.success(String(plainBytes, Charsets.UTF_8))
            } finally {
                keyBytes.fill(0)
            }
        } catch (e: AEADBadTagException) {
            Result.failure(IllegalArgumentException("口令错误或 .hgcfg 文件已被篡改", e))
        } catch (e: GeneralSecurityException) {
            Result.failure(IllegalArgumentException("解密 .hgcfg 容器失败：${e.message ?: e.javaClass.simpleName}", e))
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private fun deriveKeyBytes(passphrase: String, salt: ByteArray, iterations: Int): ByteArray {
        val chars = passphrase.toCharArray()
        val spec = PBEKeySpec(chars, salt, iterations, KEY_LENGTH_BITS)
        return try {
            val factory = SecretKeyFactory.getInstance(PBKDF2_ALGORITHM)
            factory.generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
            chars.fill('\u0000')
        }
    }
}
