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
import com.huangguo.drama.domain.model.LlmModelConfig
import com.huangguo.drama.domain.model.TaskLogEntry
import com.huangguo.drama.domain.model.VideoModelConfig
import com.huangguo.drama.domain.model.VideoProviderType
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
    fun `paid gate distinguishes absent or disabled policy from corruption and key reset`() = runTest {
        val cipher = object : SecretCipher {
            var overrideText: String? = null
            override fun resetKeyAlias(): Boolean = error("The agent vault still uses this key")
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
                assertFalse(store.getConfigHealthState().isHealthy)
                assertTrue(runCatching { store.exportSanitizedConfigJson() }.isFailure)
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
    fun `secure config store encrypted hgcfg export and import preserves secrets policy audio host and cost governance`() = runTest {
        val store = SecureConfigStore(context, cipher = AndroidKeystoreCipher(allowPlaintextFallback = true))
        store.resetCorruptedEncryptedConfigs()

        val originalVideo = VideoModelConfig(
            providerType = VideoProviderType.KLING,
            baseUrl = "https://api.klingai.com",
            modelName = "kling-v2-master",
            apiKey = "ak-kling-migration-111",
            secondaryKey = "sk-kling-secret-222"
        )
        val originalLlm = LlmModelConfig(
            providerLabel = "DeepSeek-Prod",
            baseUrl = "https://api.deepseek.com/v1",
            modelName = "deepseek-reasoner",
            apiKey = "sk-deepseek-migration-333"
        )
        val originalAudioHost = AudioHostConfig(
            enabled = true,
            uploadUrl = "https://audio.example.com/upload",
            apiKey = "sk-audio-host-444",
            responseUrlJsonPath = "result.audio_url"
        )
        val originalCostGov = CostGovernanceConfig(
            monthlyBudgetCapCny = 500.0,
            projectBudgetCapCny = 120.0,
            warningThresholdPercent = 75,
            hardStopEnabled = true
        )
        val originalBgPolicy = BackgroundWorkPolicy(
            network = BackgroundNetworkPolicy.ANY_CONNECTED,
            requireCharging = false,
            requireBatteryNotLow = true,
            minBatteryPercent = 35
        )

        store.saveProviderConfig(originalVideo)
        store.saveLlmConfig(originalLlm)
        store.saveAudioHostConfig(originalAudioHost)
        store.saveCostGovernanceConfig(originalCostGov)
        store.saveBackgroundWorkPolicy(originalBgPolicy)
        store.setActiveDefaultProvider(VideoProviderType.KLING.id)

        val passphrase = "MigrateDevice@2026"
        val exportedBytesResult = store.exportEncryptedConfigBytes(passphrase)
        assertTrue(exportedBytesResult.isSuccess)
        val hgcfgBytes = exportedBytesResult.getOrThrow()
        assertTrue(PassphraseConfigCrypto.isEncryptedContainer(hgcfgBytes))

        // Wrong passphrase must fail before touching store
        assertTrue(store.importEncryptedConfigBytes(hgcfgBytes, "bad-pass").isFailure)

        // Mutate store to different values, then restore from .hgcfg
        store.saveAudioHostConfig(AudioHostConfig(enabled = false))
        store.saveCostGovernanceConfig(CostGovernanceConfig(monthlyBudgetCapCny = 10.0, warningThresholdPercent = 95))
        store.saveBackgroundWorkPolicy(BackgroundWorkPolicy.SAFE_DEFAULT)

        val importedResult = store.importEncryptedConfigBytes(hgcfgBytes, passphrase)
        assertTrue(importedResult.isSuccess)
        assertTrue(importedResult.getOrThrow() >= 5)

        val restoredKling = store.getProviderConfig(VideoProviderType.KLING.id)
        assertEquals("ak-kling-migration-111", restoredKling.apiKey)
        assertEquals("sk-kling-secret-222", restoredKling.secondaryKey)
        assertEquals("sk-deepseek-migration-333", store.getLlmConfig().apiKey)
        assertEquals(originalAudioHost, store.getAudioHostConfig())
        assertEquals(originalCostGov, store.getCostGovernanceConfig())
        // Old .hgcfg files still decode, but their device restrictions never return.
        assertEquals(BackgroundWorkPolicy.SAFE_DEFAULT, store.getBackgroundWorkPolicy())
        val restoredBgPolicy = store.getBackgroundWorkPolicy()
        assertEquals(BackgroundNetworkPolicy.NOT_REQUIRED, restoredBgPolicy.network)
        assertFalse(restoredBgPolicy.requireCharging)
        assertFalse(restoredBgPolicy.requireBatteryNotLow)
    }

    @Test
    fun `keystore invalidation is surfaced in configHealthStateFlow and blocks silent overwrite in saveProviderConfig`() = runTest {
        val healthyStore = SecureConfigStore(context, cipher = AndroidKeystoreCipher(allowPlaintextFallback = true))
        healthyStore.resetCorruptedEncryptedConfigs()
        healthyStore.saveProviderConfig(
            VideoModelConfig(
                providerType = VideoProviderType.SEEDANCE,
                apiKey = "sk-seedance-precious-key"
            )
        )
        assertEquals(ConfigHealthStatus.HEALTHY, healthyStore.configHealthStateFlow.first().status)

        // Simulate device Keystore invalidation (e.g., lock screen reset or restore)
        val invalidatedCipher = object : SecretCipher {
            override fun encrypt(plainText: String): String = "enc_v1:new_encrypted_value"
            override fun decrypt(cipherText: String): String = ""
            override fun decryptWithStatus(cipherText: String): DecryptResult = DecryptResult(
                status = DecryptStatus.KEYSTORE_INVALIDATED,
                errorMessage = "Simulated KeyPermanentlyInvalidatedException"
            )
        }
        val invalidatedStore = SecureConfigStore(context, cipher = invalidatedCipher)

        val health = invalidatedStore.configHealthStateFlow.first()
        assertEquals(ConfigHealthStatus.KEYSTORE_INVALIDATED, health.status)
        assertTrue(health.blocksOverwrite)
        assertTrue(health.affectedKeys.isNotEmpty())
        val export = invalidatedStore.exportEncryptedConfigBytes("test passphrase")
        assertTrue(export.exceptionOrNull() is KeystoreInvalidatedException)

        // Attempting to save a provider config must throw instead of silently overwriting old ciphertext
        try {
            invalidatedStore.saveProviderConfig(
                VideoModelConfig(
                    providerType = VideoProviderType.KLING,
                    apiKey = "sk-should-not-overwrite"
                )
            )
            fail("Expected KeystoreInvalidatedException when Keystore is invalidated")
        } catch (expected: KeystoreInvalidatedException) {
            assertTrue(expected.message.orEmpty().contains("Keystore"))
        }

        // Verify original ciphertext is still intact and readable with the healthy cipher!
        assertEquals(
            "sk-seedance-precious-key",
            healthyStore.getProviderConfig(VideoProviderType.SEEDANCE.id).apiKey
        )

        // Structured status checks on AndroidKeystoreCipher itself
        val strictCipher = AndroidKeystoreCipher(allowPlaintextFallback = false)
        assertEquals(DecryptStatus.EMPTY, strictCipher.decryptWithStatus("  ").status)
        assertEquals(DecryptStatus.CORRUPTED_DATA, strictCipher.decryptWithStatus("enc_v1:short").status)
        assertEquals(DecryptStatus.UNSUPPORTED_VERSION, strictCipher.decryptWithStatus("enc_v9:abc").status)
        assertEquals(DecryptStatus.PLAINTEXT_DISALLOWED, strictCipher.decryptWithStatus("b64_v1:aGVsbG8=").status)
        assertEquals(DecryptStatus.PLAINTEXT_DISALLOWED, strictCipher.decryptWithStatus("legacy-raw").status)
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
            assertTrue("codec_diagnostics.json" in names)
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

    @Test
    fun `worker foreground service type timeout checkpoint store and new modes work as expected`() = runTest {
        // 1. API 35+ foreground service type routing
        assertEquals(
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING,
            BatchGenerationWorker.resolveForegroundServiceType(
                BatchGenerationWorker.MODE_ASSEMBLE_EPISODE,
                sdkInt = Build.VERSION_CODES.VANILLA_ICE_CREAM
            )
        )
        assertEquals(
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING,
            BatchGenerationWorker.resolveForegroundServiceType(
                BatchGenerationWorker.MODE_MERGE_LONG_FILM,
                sdkInt = Build.VERSION_CODES.VANILLA_ICE_CREAM
            )
        )
        assertEquals(
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
            BatchGenerationWorker.resolveForegroundServiceType(
                BatchGenerationWorker.MODE_BATCH_ADAPT_CHAPTERS,
                sdkInt = Build.VERSION_CODES.VANILLA_ICE_CREAM
            )
        )
        assertEquals(
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
            BatchGenerationWorker.resolveForegroundServiceType(
                BatchGenerationWorker.MODE_ASSEMBLE_EPISODE,
                sdkInt = Build.VERSION_CODES.UPSIDE_DOWN_CAKE
            )
        )

        // 2. 5.5 hour safety timeout boundary
        val t0 = 1_000_000L
        assertFalse(BatchGenerationWorker.isSafeTimeoutExceeded(t0, t0 + BatchGenerationWorker.SAFE_TIMEOUT_MS - 1L))
        assertTrue(BatchGenerationWorker.isSafeTimeoutExceeded(t0, t0 + BatchGenerationWorker.SAFE_TIMEOUT_MS))

        // 3. New modes tag round-trip
        val assembleSpec = BackgroundJobSpec(
            mode = BatchGenerationWorker.MODE_ASSEMBLE_EPISODE,
            episodeId = "ep_42",
            burnSubtitles = false
        )
        assertEquals("assemble_ep_ep_42", assembleSpec.workName)
        assertEquals(assembleSpec, BackgroundJobSpec.fromTags(assembleSpec.toTags()))

        val mergeSpec = BackgroundJobSpec(
            mode = BatchGenerationWorker.MODE_MERGE_LONG_FILM,
            projectId = "proj_9",
            episodeIds = listOf("ep_1", "ep_2")
        )
        assertEquals("merge_long_film_proj_9", mergeSpec.workName)
        assertEquals(mergeSpec, BackgroundJobSpec.fromTags(mergeSpec.toTags()))

        val adaptSpec = BackgroundJobSpec(
            mode = BatchGenerationWorker.MODE_BATCH_ADAPT_CHAPTERS,
            projectId = "proj_9",
            episodeIds = listOf("ep_3", "ep_4")
        )
        assertEquals("batch_adapt_proj_9", adaptSpec.workName)
        assertEquals(adaptSpec, BackgroundJobSpec.fromTags(adaptSpec.toTags()))

        // 4. Sidecar checkpoint store save / pause / remainingEpisodeIds / delete
        val cpStore = WorkerCheckpointStore(File(tempDir, WorkerCheckpointStore.CHECKPOINT_DIR_NAME))
        val cp = WorkerCheckpoint(
            workName = "auto_produce_project_p1",
            mode = BatchGenerationWorker.MODE_AUTO_PRODUCE_PROJECT,
            projectId = "p1",
            episodeIds = listOf("ep1", "ep2", "ep3"),
            completedEpisodeIds = listOf("ep1"),
            currentIndex = 1,
            progressPercent = 33,
            lastStage = "已完成 1/3 章"
        )
        val savedFile = cpStore.save(cp)
        assertTrue(savedFile.exists())
        assertEquals(listOf("ep2", "ep3"), cp.remainingEpisodeIds())

        val loaded = cpStore.load(cp.workName)
        assertNotNull(loaded)
        assertEquals(listOf("ep1"), loaded?.completedEpisodeIds)
        assertFalse(loaded?.paused ?: true)

        val paused = cpStore.markPaused(cp.workName, paused = true)
        assertTrue(paused?.paused == true)
        assertTrue(cpStore.load(cp.workName)?.paused == true)

        assertTrue(cpStore.delete(cp.workName))
        assertNull(cpStore.load(cp.workName))

        // 5. Timeout triggers checkpoint save + Result.retry() on new modes
        val timeoutResult = BatchGenerationWorker.executeMergeLongFilmWork(
            projectId = "proj_timeout",
            episodeIds = listOf("ep1", "ep2"),
            runAttemptCount = 0,
            startedAtMs = 0L,
            nowProvider = { BatchGenerationWorker.SAFE_TIMEOUT_MS + 1000L },
            checkpointStore = cpStore,
            workName = "merge_long_film_proj_timeout",
            merger = { _, _, _ -> Result.success("/should_not_run.mp4") }
        )
        assertTrue(timeoutResult is ListenableWorker.Result.Retry)
        val savedOnTimeout = cpStore.load("merge_long_film_proj_timeout")
        assertNotNull(savedOnTimeout)
        assertEquals(BatchGenerationWorker.STAGE_TIMEOUT_CHECKPOINT, savedOnTimeout?.lastStage)

        // 6. Normal success on new modes
        val progressEvents = mutableListOf<Data>()
        val assembleOk = BatchGenerationWorker.executeAssembleEpisodeWork(
            episodeId = "ep_ok",
            burnSubtitles = true,
            runAttemptCount = 0,
            onProgress = { progressEvents += it },
            assembler = { _, _, report ->
                report(50)
                Result.success("/movies/ep_ok.mp4")
            }
        )
        assertTrue(assembleOk is ListenableWorker.Result.Success)
        assertEquals(
            "/movies/ep_ok.mp4",
            (assembleOk as ListenableWorker.Result.Success).outputData.getString(BatchGenerationWorker.KEY_EXPORTED_PATH)
        )
        assertNotEquals(0, progressEvents.size)

        val adaptOk = BatchGenerationWorker.executeBatchAdaptChaptersWork(
            projectId = "proj_adapt",
            episodeIds = listOf("ep1", "ep2"),
            runAttemptCount = 0,
            adapter = { _, _, report ->
                report(1, 2, "拆解第1章")
                report(2, 2, "拆解第2章")
                Result.success(2)
            }
        )
        assertTrue(adaptOk is ListenableWorker.Result.Success)
        assertEquals(
            2,
            (adaptOk as ListenableWorker.Result.Success).outputData.getInt(BatchGenerationWorker.KEY_OK_COUNT, -1)
        )
    }
}
