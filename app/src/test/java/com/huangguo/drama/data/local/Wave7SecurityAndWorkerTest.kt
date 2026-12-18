package com.huangguo.drama.data.local

import androidx.datastore.preferences.core.preferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import androidx.work.Data
import androidx.work.ListenableWorker
import com.huangguo.drama.HuangguoApp
import com.huangguo.drama.data.DiagnosticBundleExporter
import com.huangguo.drama.data.remote.BudgetExceededException
import com.huangguo.drama.domain.model.ImageModelConfig
import com.huangguo.drama.domain.model.LlmModelConfig
import com.huangguo.drama.domain.model.TaskLogEntry
import com.huangguo.drama.work.BackgroundJobSpec
import com.huangguo.drama.work.BackgroundNetworkPolicy
import com.huangguo.drama.work.BackgroundWorkPolicy
import com.huangguo.drama.work.BatchGenerationWorker
import com.huangguo.drama.work.WorkerCheckpoint
import com.huangguo.drama.work.WorkerCheckpointStore
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.util.UUID
import java.util.zip.ZipFile

@RunWith(RobolectricTestRunner::class)
class Wave7SecurityAndWorkerTest {

    private lateinit var context: Context
    private lateinit var tempDir: File

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        tempDir = File(context.cacheDir, "wave7_sec_worker_${UUID.randomUUID().toString().take(8)}").apply {
            mkdirs()
        }
    }

    @After
    fun tearDown() {
        tempDir.deleteRecursively()
        File(context.filesDir, HuangguoApp.CRASH_LOG_FILE_NAME).delete()
        File(context.filesDir, DiagnosticBundleExporter.CRASH_LOGS_DIR_NAME).deleteRecursively()
    }

    @Test
    fun encryptionFailureNeverResetsTheSharedKey() {
        var resets = 0
        val cipher = object : SecretCipher {
            override fun encrypt(plainText: String): String = error("temporary unavailable")
            override fun decrypt(cipherText: String): String = cipherText
            override fun resetKeyAlias(): Boolean { resets++; return true }
        }
        assertTrue(runCatching { cipher.encryptWithAliasResetRetry("new value") }.isFailure)
        assertEquals(0, resets)
    }

    @Test
    fun recoveryKeepsHealthyConfigsAndRefusesFailedRotation() = runTest {
        val cipher = object : SecretCipher {
            var broken = false
            var allowRotation = false
            override fun encrypt(plainText: String) = plainText
            override fun decrypt(cipherText: String): String {
                if (broken && cipherText.contains("damaged")) error("unreadable")
                return cipherText
            }
            override fun resetKeyAlias(): Boolean = allowRotation
        }
        val store = SecureConfigStore(context, cipher)
        store.clearAllForTest()
        try {
            store.saveLlmConfig(LlmModelConfig(modelName = "damaged"))
            store.saveImageConfig(ImageModelConfig(modelName = "healthy"))
            cipher.broken = true
            assertTrue(runCatching { store.resetCorruptedEncryptedConfigs() }.isFailure)
            assertFalse(store.getConfigHealthState().isHealthy)
            assertEquals("healthy", store.getImageConfig().modelName)
            cipher.allowRotation = true
            assertEquals(1, store.resetCorruptedEncryptedConfigs())
            assertEquals("healthy", store.getImageConfig().modelName)
            assertTrue(store.getConfigHealthState().isHealthy)
        } finally { store.clearAllForTest() }
    }

    @Test
    fun `passphrase config crypto round trip enforces magic and rejects wrong passphrase or tampering`() {
        val plainJson = """{"apiKey":"sk-super-secret-99887766","policy":"unmetered"}"""
        val passphrase = "HuangGuo#Migration2026"

        val encrypted1 = PassphraseConfigCrypto.encrypt(plainJson, passphrase)
        val encrypted2 = PassphraseConfigCrypto.encrypt(plainJson, passphrase)

        assertTrue(PassphraseConfigCrypto.isEncryptedContainer(encrypted1))
        assertEquals(
            PassphraseConfigCrypto.MAGIC,
            String(encrypted1, 0, PassphraseConfigCrypto.MAGIC.length, Charsets.US_ASCII)
        )
        // Random salt + IV ensures distinct ciphertexts for identical plaintext
        assertFalse(encrypted1.contentEquals(encrypted2))

        val decrypted = PassphraseConfigCrypto.decrypt(encrypted1, passphrase)
        assertTrue(decrypted.isSuccess)
        assertEquals(plainJson, decrypted.getOrThrow())

        // Wrong passphrase must fail
        val wrongPassResult = PassphraseConfigCrypto.decrypt(encrypted1, "WrongPassphrase!")
        assertTrue(wrongPassResult.isFailure)

        // Tampered ciphertext byte must fail GCM authentication
        val tamperedCipher = encrypted1.copyOf()
        tamperedCipher[tamperedCipher.lastIndex] = (tamperedCipher.last().toInt() xor 0xFF).toByte()
        assertTrue(PassphraseConfigCrypto.decrypt(tamperedCipher, passphrase).isFailure)

        // Tampered header AAD byte (salt) must fail GCM authentication
        val tamperedSalt = encrypted1.copyOf()
        tamperedSalt[20] = (tamperedSalt[20].toInt() xor 0x55).toByte()
        assertTrue(PassphraseConfigCrypto.decrypt(tamperedSalt, passphrase).isFailure)

        // Invalid magic rejected
        assertFalse(PassphraseConfigCrypto.isEncryptedContainer("NOT_A_VALID_HEADER_000000000000000000000000000000000000".toByteArray()))
        assertTrue(PassphraseConfigCrypto.decrypt("plain-text".toByteArray(), passphrase).isFailure)
        assertTrue(PassphraseConfigCrypto.decrypt(encrypted1, "   ").isFailure)
    }

    @Test
    fun migrationOnlyEncryptsRecognizedLegacyJsonAndImportRollsBackOnLateFailure() = runTest {
        val cipher = object : SecretCipher {
            var failImage = false
            override fun encrypt(plainText: String): String {
                check(!failImage || "reject-image" !in plainText)
                return "sealed:$plainText"
            }
            override fun decrypt(cipherText: String) = cipherText.removePrefix("sealed:")
        }
        val key = stringPreferencesKey("llm_model_config_encrypted")
        val budget = stringPreferencesKey("cost_governance_config_encrypted")
        val raw = """{"modelName":"legacy"}"""
        val upgraded = LegacyConfigMigration(cipher).migrate(preferencesOf(key to raw, budget to "{}"))
        assertEquals("sealed:$raw", upgraded[key])
        assertEquals("{}", upgraded[budget])
        val store = SecureConfigStore(context, cipher)
        store.clearAllForTest()
        try {
            store.saveLlmConfig(LlmModelConfig(modelName = "before"))
            cipher.failImage = true
            val result = store.importConfigJson(
                """{"llmConfig":{"modelName":"changed"},"imageConfig":{"modelName":"reject-image"}}"""
            )
            assertTrue(result.isFailure)
            assertEquals("before", store.getLlmConfig().modelName)
        } finally {
            store.clearAllForTest()
        }
    }

    @Test
    fun `cost configuration distinguishes missing settings from corruption and key reset`() = runTest {
        val cipher = object : SecretCipher {
            var overrideText: String? = null
            override fun resetKeyAlias(): Boolean = true
            override fun encrypt(plainText: String) = plainText
            override fun decrypt(cipherText: String) = overrideText ?: cipherText
        }
        val store = SecureConfigStore(context, cipher)
        store.clearAllForTest()
        try {
            assertEquals(CostGovernanceConfig(), store.requireCostGovernanceConfig())
            val policy = CostGovernanceConfig(projectBudgetCapCny = 10.0, hardStopEnabled = true)
            store.saveCostGovernanceConfig(policy)
            assertEquals(policy, store.requireCostGovernanceConfig())
            for (bad in listOf("{", "{}", """{"hardStopEnabled":false}""", " ", "")) {
                cipher.overrideText = bad
                assertTrue(runCatching { store.requireCostGovernanceConfig() }.exceptionOrNull() is BudgetExceededException)
                val health = store.getConfigHealthState()
                assertFalse(health.isHealthy)
                assertFalse(health.message.contains("暂停付费调用"))
                val summary = store.exportSanitizedConfigJson()
                assertTrue(summary.contains("costGovernanceConfig_error"))
                assertTrue(summary.contains("llmConfig"))
                assertTrue(runCatching { store.exportSanitizedConfigJson(includeSecrets = true) }.isFailure)
            }
            assertEquals(1, store.resetCorruptedEncryptedConfigs())
            cipher.overrideText = null
            val reopened = SecureConfigStore(context, cipher)
            assertTrue(reopened.importConfigJson("""{"costGovernanceConfig":{}}""").isFailure)
            assertTrue(runCatching { reopened.requireCostGovernanceConfig() }.exceptionOrNull() is BudgetExceededException)
            reopened.saveCostGovernanceConfig(CostGovernanceConfig(hardStopEnabled = false))
            assertEquals(CostGovernanceConfig(), store.requireCostGovernanceConfig())
            assertTrue(store.getConfigHealthState().isHealthy)
        } finally {
            store.clearAllForTest()
        }
    }



    @Test
    fun `diagnostic bundle exporter redacts secrets and packages codecs config crashes and failed task logs`() = runTest {
        val secretBearer = "Bearer eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiIxMjM0NTY3ODkwIn0.signature123456"
        val secretApiKey = "sk-live-9988776655443322"
        val secretQuery = "https://api.example.com/v1/render?api_key=my_secret_query_val&mode=fast"

        val redacted = DiagnosticBundleExporter.sanitizeText(
            """
            Authorization: $secretBearer
            "apiKey": "$secretApiKey"
            "secondaryKey": "sec_hidden_999"
            url=$secretQuery
            normal_episode_id=ep_001
            """.trimIndent()
        )
        assertFalse(redacted.contains("signature123456"))
        assertFalse(redacted.contains(secretApiKey))
        assertFalse(redacted.contains("sec_hidden_999"))
        assertFalse(redacted.contains("my_secret_query_val"))
        assertTrue(redacted.contains("[REDACTED"))
        assertTrue(redacted.contains("normal_episode_id=ep_001"))

        val store = SecureConfigStore(context, cipher = AndroidKeystoreCipher(allowPlaintextFallback = true))
        store.resetCorruptedEncryptedConfigs()
        store.saveLlmConfig(LlmModelConfig(apiKey = secretApiKey))

        // Seed last_crash.log and rolling crash log containing sensitive strings
        File(context.filesDir, HuangguoApp.CRASH_LOG_FILE_NAME).writeText(
            "Exception: HTTP 401 Authorization: Bearer topsecret_token_999999\n"
        )
        DiagnosticBundleExporter.writeRollingCrashLog(
            appFilesDir = context.filesDir,
            reportText = "Crash rolling log with api_key=$secretApiKey"
        )

        val taskLogs = listOf(
            TaskLogEntry(
                id = "t_ok",
                timestamp = 1000L,
                providerName = "Seedance",
                shotId = "sh_1",
                action = "SUBMIT",
                httpCode = 200,
                success = true,
                message = "ok"
            ),
            TaskLogEntry(
                id = "t_fail",
                timestamp = 2000L,
                providerName = "Kling",
                shotId = "sh_2",
                action = "POLL",
                httpCode = 500,
                success = false,
                message = "Server error with token=secret_inline_token_777",
                rawSnippet = """{"error":"bad auth","apiKey":"$secretApiKey"}"""
            )
        )

        val exportRes = DiagnosticBundleExporter.exportDiagnosticBundle(
            context = context,
            configStore = store,
            taskLogs = taskLogs,
            outputDir = File(tempDir, "diag_out")
        )
        assertTrue(exportRes.isSuccess)
        val bundle = exportRes.getOrThrow()
        assertTrue(bundle.zipFile.exists())
        assertTrue(bundle.zipFile.name.startsWith("huangguo_diag_"))
        assertTrue(bundle.zipFile.name.endsWith(".zip"))
        assertEquals(2, bundle.crashLogCount)
        assertEquals(1, bundle.failedTaskCount)

        ZipFile(bundle.zipFile).use { zip ->
            val names = zip.entries().toList().map { it.name }.toSet()
            assertTrue("manifest.json" in names)
            assertTrue("config_summary_sanitized.json" in names)
            assertTrue("failed_task_logs.json" in names)
            assertTrue(names.any { it.startsWith("crash_logs/") })

            for (entryName in names) {
                val content = zip.getInputStream(zip.getEntry(entryName)).bufferedReader().readText()
                assertFalse("Secret leaked in $entryName", content.contains(secretApiKey))
                assertFalse("Bearer token leaked in $entryName", content.contains("topsecret_token_999999"))
                assertFalse("Inline token leaked in $entryName", content.contains("secret_inline_token_777"))
            }
        }
    }

}
