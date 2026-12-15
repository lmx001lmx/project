package com.huangguo.drama.agent

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.huangguo.drama.data.local.PassphraseConfigCrypto
import com.huangguo.drama.data.local.SecretCipher
import com.huangguo.drama.data.local.SecureConfigStore
import com.huangguo.drama.data.remote.HttpAdapterSupport
import com.huangguo.drama.data.remote.LlmScriptGenerator
import com.huangguo.drama.domain.model.ImageModelConfig
import com.huangguo.drama.domain.model.ImageProviderType
import com.huangguo.drama.domain.model.LlmModelConfig
import com.huangguo.drama.domain.model.TtsModelConfig
import com.huangguo.drama.domain.model.TtsProviderType
import com.huangguo.drama.domain.model.VideoProviderType
import com.huangguo.drama.domain.model.VideoModelConfig
import java.io.File
import java.util.Base64
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class AgentScopedRoutingBackupTest {
    @get:Rule val temp = TemporaryFolder()
    private val cipher = object : SecretCipher {
        override fun encrypt(plainText: String): String = Base64.getEncoder().encodeToString(plainText.toByteArray())
        override fun decrypt(cipherText: String) = Base64.getDecoder().decode(cipherText).decodeToString()
    }
    private lateinit var config: SecureConfigStore
    private val pass = "test-backup-password"
    private val original = LlmModelConfig(modelName = "script-A", apiKey = "test-key-A")
    private val fish = TtsModelConfig(TtsProviderType.FISH_SPEECH, baseUrl = "http://127.0.0.1:8080")

    @Before fun setup() = runBlocking {
        config = SecureConfigStore(ApplicationProvider.getApplicationContext<Context>(), cipher)
        config.clearAllForTest()
        config.saveLlmConfig(original)
        config.saveTtsConfig(fish)
    }

    @After fun cleanup() = runBlocking { config.clearAllForTest() }

    @Test fun quickSetupPreservesOtherBindingsAndRejectsAnIncompatibleSharedModel() = runTest {
        val dir = temp.newFolder()
        val slots = AgentModelSlotStore(dir, cipher)
        val originalRegistry = slots.bootstrapFromLegacyConfig(config)
        val preset = AgentProviderCatalog.PRESETS.first { it.id == "preset_deepseek" }
        slots.setupDirector(preset, "new-key", includeScript = false)
        val saved = AgentModelSlotStore(dir, cipher)
        val director = requireNotNull(saved.resolveProfile(AgentModelSlot.DIRECTOR))
        assertEquals("new-key", saved.getApiKey(director.apiKeyAlias))
        assertEquals(originalRegistry.assignments - AgentModelSlot.DIRECTOR,
            saved.registryState.value.assignments - AgentModelSlot.DIRECTOR)
        assertTrue(saved.registryState.value.profiles.containsAll(originalRegistry.profiles))
        val gemini = AgentProviderCatalog.PRESETS.first { it.id == "preset_gemini" }
        val failure = runCatching { saved.setupDirector(gemini, "unbound-key", includeScript = true) }
        assertTrue(failure.exceptionOrNull() is IllegalArgumentException)
        assertEquals(saved.registryState.value, AgentModelSlotStore(dir, cipher).registryState.value)
        saved.setupDirector(preset, "shared-key", includeScript = true)
        assertEquals(saved.resolveProfile(AgentModelSlot.DIRECTOR), saved.resolveProfile(AgentModelSlot.SCRIPT))
        assertEquals("new-key", saved.getApiKey(director.apiKeyAlias))
    }

    @Test fun `unassigned media slots stay local while accepted jobs keep their original route`() = runTest {
        val slots = AgentModelSlotStore(temp.newFolder(), cipher)
        val remote = VideoModelConfig(VideoProviderType.KLING, apiKey = "workbench-test", secondaryKey = "test")
        val image = ImageModelConfig(ImageProviderType.OPENAI_COMPAT, apiKey = "image-test")
        config.saveProviderConfig(remote)
        config.setActiveDefaultProvider(remote.providerType.id)
        config.saveImageConfig(image)
        slots.bootstrapFromLegacyConfig(config)
        for (slot in listOf(AgentModelSlot.IMAGE, AgentModelSlot.VIDEO, AgentModelSlot.VOICE)) {
            slots.assignSlot(slot, "")
        }
        slots.withExecutionConfig(config) {
            assertEquals(ImageModelConfig(), config.getImageConfig())
            assertEquals(TtsModelConfig(), config.getTtsConfig())
            assertEquals(VideoProviderType.LOCAL_DEMO, config.getProviderConfig(remote.providerType.id).providerType)
            assertEquals(listOf(VideoProviderType.LOCAL_DEMO), config.getVideoConfigs().map { it.providerType })
            assertEquals(remote, config.getResumeProviderConfig(remote.providerType.id))
        }
        assertEquals(image, config.getImageConfig())
        assertEquals(fish, config.getTtsConfig())
        assertEquals(remote, config.getProviderConfig(remote.providerType.id))
    }

    @Test fun `screenwriter request uses bound reasoning settings and rejects a changed connection`() = runTest {
        val slots = AgentModelSlotStore(temp.newFolder(), cipher)
        val profile = AgentModelProfile("writer", "编剧", AgentProviderKind.OPENAI_COMPATIBLE,
            "https://example.com/v1", "gpt-5", "writer-key", maxTokens = 12000,
            thinkingEnabled = true, thinkingEffort = AgentThinkingEffort.HIGH)
        slots.upsertProfile(profile, "test-writer")
        slots.assignSlot(AgentModelSlot.SCRIPT, profile.id)
        val generator = LlmScriptGenerator(HttpAdapterSupport(OkHttpClient.Builder().addInterceptor { error("offline") }.build()))
        slots.withExecutionConfig(config) {
            val selected = config.getLlmConfig()
            val body = Json.parseToJsonElement(generator.scriptRequestBody(selected) {}).jsonObject
            assertEquals("gpt-5", body.str("model"))
            assertEquals("high", body.str("reasoning_effort"))
            assertEquals(12000, body.int("max_completion_tokens"))
            assertFalse("temperature" in body || "max_tokens" in body)
            assertTrue(runCatching { generator.scriptRequestBody(original) {} }.isFailure)
        }
        slots.upsertProfile(
            profile.copy(modelName = "antigravity-bridge/gemini-4-hydrogen"),
            apiKey = null
        )
        slots.withExecutionConfig(config) {
            val customBody = Json.parseToJsonElement(generator.scriptRequestBody(config.getLlmConfig()) {}).jsonObject
            assertEquals("high", customBody.str("reasoning_effort"))
            assertEquals(12000, customBody.int("max_tokens"))
            assertTrue("temperature" in customBody && "max_completion_tokens" !in customBody)
        }
        slots.upsertProfile(
            profile.copy(modelName = "antigravity-bridge/gemini-4-hydrogen", maxTokens = 0),
            apiKey = null
        )
        slots.withExecutionConfig(config) {
            val unlimitedBody = Json.parseToJsonElement(generator.scriptRequestBody(config.getLlmConfig()) {}).jsonObject
            assertTrue("max_tokens" !in unlimitedBody && "max_completion_tokens" !in unlimitedBody)
            assertEquals("high", unlimitedBody.str("reasoning_effort"))
        }
        val legacy = Json.parseToJsonElement(generator.scriptRequestBody(original, maxTokens = 2048) {}).jsonObject
        assertEquals(2048, legacy.int("max_tokens"))
        assertTrue("temperature" in legacy && "reasoning_effort" !in legacy)
    }

    @Test fun `scoped model A survives dispatcher switches and never overwrites workbench B`() = runTest {
        val dir = temp.newFolder()
        val slots = AgentModelSlotStore(dir, cipher)
        slots.bootstrapFromLegacyConfig(config)
        val workbench = original.copy(modelName = "script-B", apiKey = "test-key-B")
        val image = ImageModelConfig(modelName = "image-B")
        config.saveLlmConfig(workbench)
        config.saveImageConfig(image)
        config.saveTtsConfig(TtsModelConfig())
        config.setActiveDefaultProvider(VideoProviderType.KLING.id)
        config.saveMaxVideoConcurrency(3)
        slots.saveApprovalPolicy(AgentApprovalPolicy(budgetCapCny = 42.0))
        val restart = AgentModelSlotStore(dir, cipher, deferInitialRead = true)
        assertTrue(restart.registryState.value.profiles.isEmpty())
        restart.bootstrapFromLegacyConfig(config)
        assertEquals(42.0, restart.approvalPolicyState.value.budgetCapCny, 0.0)
        assertEquals(slots.configuredKeyAliasesState.value, restart.configuredKeyAliasesState.value)
        val parallelWorkbenchRead = async(start = CoroutineStart.LAZY) { config.getLlmConfig() }
        restart.withExecutionConfig(config) {
            withContext(Dispatchers.IO) {
                assertEquals(original.modelName, config.llmConfigFlow.first().modelName)
                assertEquals(original.apiKey, config.getLlmConfig().apiKey)
                assertEquals(fish, config.getTtsConfig())
                assertEquals(VideoProviderType.LOCAL_DEMO.id, config.activeProviderIdFlow.first())
                assertEquals(2, config.getMaxVideoConcurrency())
                assertNotEquals(image, config.getImageConfig())
            }
            assertEquals(workbench, parallelWorkbenchRead.await())
        }
        assertEquals(workbench, config.getLlmConfig())
        assertEquals(image, config.getImageConfig())
        assertEquals(TtsModelConfig(), config.getTtsConfig())
        assertEquals(VideoProviderType.KLING.id, config.activeProviderIdFlow.first())
        assertEquals(3, config.getMaxVideoConcurrency())
        restart.syncBackToLegacyConfig(config)
        assertEquals(fish, config.getTtsConfig())
    }

    @Test fun `native director is not a script fallback and profile edits cannot bypass protocol checks`() = runTest {
        val slots = AgentModelSlotStore(temp.newFolder(), cipher)
        config.saveLlmConfig(original.copy(baseUrl = "https://api.anthropic.com/v1"))
        slots.bootstrapFromLegacyConfig(config)
        val director = requireNotNull(slots.resolveProfile(AgentModelSlot.DIRECTOR))
        assertNull(slots.resolveProfile(AgentModelSlot.SCRIPT))
        assertTrue(runCatching { slots.assignSlot(AgentModelSlot.SCRIPT, director.id) }.isFailure)
        slots.withExecutionConfig(config) { assertTrue(runCatching { config.getLlmConfig() }.isFailure) }
        val gateway = director.copy(id = "gateway", providerKind = AgentProviderKind.OPENAI_COMPATIBLE,
            baseUrl = "https://generativelanguage.googleapis.com/v1beta/openai", apiKeyAlias = "gateway")
        slots.upsertProfile(gateway, "test-gateway")
        slots.assignSlot(AgentModelSlot.SCRIPT, gateway.id)
        assertTrue(runCatching { slots.upsertProfile(gateway.copy(providerKind = AgentProviderKind.GEMINI)) }.isFailure)
        assertTrue(runCatching { slots.upsertProfile(gateway.copy(baseUrl = "https://api.anthropic.com/v1")) }.isFailure)
        assertEquals(gateway, slots.resolveProfile(AgentModelSlot.SCRIPT))
    }

    @Test fun `v3 restores independent slots secrets and policy on fresh and existing installations`() = runTest {
        val source = AgentModelSlotStore(temp.newFolder(), cipher)
        source.bootstrapFromLegacyConfig(config)
        val policy = AgentApprovalPolicy(pauseAfterChapterStoryboard = true, budgetCapCny = 93.0)
        source.saveApprovalPolicy(policy)
        for (slot in listOf(AgentModelSlot.DIRECTOR, AgentModelSlot.VISION)) {
            val profile = AgentModelProfile(slot.name, slot.name, AgentProviderKind.ANTHROPIC,
                "https://api.anthropic.com/v1", "model-${slot.name}", slot.name)
            source.upsertProfile(profile, "test-${slot.name}")
            source.assignSlot(slot, profile.id)
        }
        source.clearApiKey(AgentModelSlotStore.ALIAS_SCRIPT_KEY)
        val old = config.exportEncryptedConfigBytes(pass).getOrThrow()
        config.bindAgentSlots(source)
        val backup = config.exportEncryptedConfigBytes(pass).getOrThrow()
        assertFalse(backup.decodeToString().contains("test-DIRECTOR"))
        assertFalse(config.exportSanitizedConfigJson().contains("test-DIRECTOR"))
        for (existing in listOf(false, true)) {
            val dir = temp.newFolder()
            val target = AgentModelSlotStore(dir, cipher)
            config.bindAgentSlots(target)
            config.clearAllForTest()
            if (existing) {
                config.saveLlmConfig(original.copy(apiKey = "stale-test-key"))
                target.bootstrapFromLegacyConfig(config)
                target.saveApiKey("stale", "stale-test-key")
            }
            assertTrue(config.importEncryptedConfigWithReport(backup, pass).getOrThrow().restoredAgent)
            assertEquals(source.registryState.value, target.registryState.value)
            assertEquals(original, config.getLlmConfig())
            assertEquals(policy, target.approvalPolicyState.value)
            assertFalse(target.hasApiKey("stale"))
            assertFalse(File(dir, AgentModelSlotStore.REGISTRY_FILE_NAME).readText().contains("test-DIRECTOR"))
            val restart = AgentModelSlotStore(dir, cipher)
            restart.bootstrapFromLegacyConfig(config)
            assertEquals("test-DIRECTOR", restart.getApiKey("DIRECTOR"))
            assertEquals("test-VISION", restart.getApiKey("VISION"))
            assertFalse(restart.hasApiKey(AgentModelSlotStore.ALIAS_SCRIPT_KEY))
            assertEquals(policy, restart.approvalPolicyState.value)
            config.bindAgentSlots(restart)
            assertFalse(config.importEncryptedConfigWithReport(old, pass).getOrThrow().restoredAgent)
            assertEquals(source.registryState.value, restart.registryState.value)
            assertEquals(policy, restart.approvalPolicyState.value)
        }
    }

    @Test fun `failed workbench commit rolls back both agent files without publishing staged state`() = runTest {
        val dir = temp.newFolder()
        val slots = AgentModelSlotStore(dir, cipher)
        slots.bootstrapFromLegacyConfig(config)
        val old = slots.encryptedBackupSnapshot()
        slots.clearApiKey(AgentModelSlotStore.ALIAS_SCRIPT_KEY)
        slots.assignSlot(AgentModelSlot.VISION, "")
        assertTrue(runCatching { slots.restoreEncryptedBackup(old) { error("simulated write failure") } }.isFailure)
        for (store in listOf(slots, AgentModelSlotStore(dir, cipher))) {
            assertNull(store.resolveProfile(AgentModelSlot.VISION))
            assertFalse(store.hasApiKey(AgentModelSlotStore.ALIAS_SCRIPT_KEY))
        }
    }

    @Test fun `incomplete v3 never falls back to a partial legacy restore`() = runTest {
        val slots = AgentModelSlotStore(temp.newFolder(), cipher)
        slots.bootstrapFromLegacyConfig(config)
        config.bindAgentSlots(slots)
        val malformed = PassphraseConfigCrypto.encrypt(
            """{"schemaVersion":3,"includesSecrets":true,"llmConfig":{"modelName":"unexpected"}}""", pass
        )
        assertTrue(config.importEncryptedConfigBytes(malformed, pass).isFailure)
        assertEquals(original, config.getLlmConfig())
        assertEquals(original.apiKey, slots.getApiKey(AgentModelSlotStore.ALIAS_SCRIPT_KEY))
    }
}
