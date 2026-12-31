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
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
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

    private fun expectedBoundWorkbenchConfig(slots: AgentModelSlotStore): LlmModelConfig {
        val director = requireNotNull(slots.resolveProfile(AgentModelSlot.DIRECTOR))
        return original.copy(
            providerLabel = director.name.ifBlank { original.providerLabel },
            baseUrl = director.baseUrl.trim().ifBlank { original.baseUrl },
            modelName = director.modelName.trim().ifBlank { original.modelName },
            apiKey = if (director.requiresApiKey) slots.getApiKey(director.apiKeyAlias) else "",
            temperature = director.temperature.toFloat().coerceIn(0f, 1.5f),
            providerKindId = director.providerKind.name
        )
    }

    @Before fun setup() = runBlocking {
        config = SecureConfigStore(ApplicationProvider.getApplicationContext<Context>(), cipher)
        config.clearAllForTest()
        config.saveLlmConfig(original)
    }

    @After fun cleanup() = runBlocking { config.clearAllForTest() }

    @Test fun quickSetupPreservesOtherBindingsAndSupportsNativeSharedModels() = runTest {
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
        saved.setupDirector(gemini, "gemini-key", includeScript = true)
        assertEquals(AgentProviderKind.GEMINI, saved.resolveProfile(AgentModelSlot.SCRIPT)?.providerKind)
        assertEquals(saved.resolveProfile(AgentModelSlot.DIRECTOR), saved.resolveProfile(AgentModelSlot.SCRIPT))
        assertEquals(saved.registryState.value, AgentModelSlotStore(dir, cipher).registryState.value)
        saved.setupDirector(preset, "shared-key", includeScript = true)
        assertEquals(saved.resolveProfile(AgentModelSlot.DIRECTOR), saved.resolveProfile(AgentModelSlot.SCRIPT))
        assertEquals("new-key", saved.getApiKey(director.apiKeyAlias))
    }

    @Test fun `image RPM follows the selected profile for both workbench and scoped calls`() = runTest {
        val slots = AgentModelSlotStore(temp.newFolder(), cipher)
        val image = AgentModelProfile("paint", "画师", AgentProviderKind.OPENAI_COMPATIBLE,
            "https://example.com/v1", "gpt-image-1", "paint-key", maxConcurrency = 50, rpmLimit = 7)
        slots.upsertProfile(image, "test-paint")
        slots.assignSlot(AgentModelSlot.IMAGE, image.id)
        suspend fun checkLimits() {
            val active = config.getImageConfig()
            assertEquals(image.id, active.rpmBucketKey)
            assertEquals(7, active.rpmLimit)
            assertEquals(50, active.effectiveMaxConcurrency())
            val serialized = Json.encodeToString(ImageModelConfig.serializer(), active)
            val restored = Json.decodeFromString(ImageModelConfig.serializer(), serialized)
            assertEquals(active.copy(rpmBucketKey = "", rpmLimit = 0), restored)
        }
        slots.withExecutionConfig(config) { checkLimits() }
        config.bindAgentSlots(slots)
        checkLimits()
    }

    @Test fun `unassigned media slots stay local while accepted jobs keep their original route`() = runTest {
        val slots = AgentModelSlotStore(temp.newFolder(), cipher)
        val image = ImageModelConfig(ImageProviderType.OPENAI_COMPAT, apiKey = "image-test")
        config.saveImageConfig(image)
        slots.bootstrapFromLegacyConfig(config)
        for (slot in listOf(AgentModelSlot.IMAGE)) {
            slots.assignSlot(slot, "")
        }
        slots.withExecutionConfig(config) {
            assertEquals(ImageModelConfig(), config.getImageConfig())
        }
        assertEquals(image, config.getImageConfig())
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
        for ((configured, expected) in listOf(8192 to 28600, 12000 to 12000, 0 to null)) {
            slots.upsertProfile(profile.copy(modelName = "gateway/gemini-4-neon", maxTokens = configured), apiKey = null)
            slots.withExecutionConfig(config) {
                val request = generator.scriptRequestBody(config.getLlmConfig(), maxTokens = 28600) {}
                val payload = Json.parseToJsonElement(request).jsonObject
                if (expected == null) assertFalse("max_tokens" in payload) else assertEquals(expected, payload.int("max_tokens"))
            }
        }
        val legacy = Json.parseToJsonElement(generator.scriptRequestBody(original, maxTokens = 2048) {}).jsonObject
        assertEquals(2048, legacy.int("max_tokens"))
        assertTrue("temperature" in legacy && "reasoning_effort" !in legacy)
    }

    @Test fun `obsolete video settings are ignored and never counted or exported`() = runTest {
        val legacy = """{"maxVideoConcurrency":3,"videoConfigs":[],"ttsConfig":{},"lipSyncConfig":{},"audioHostConfig":{}}"""
        assertTrue(config.importConfigJson(legacy).isFailure)
        val mixed = legacy.dropLast(1) + ""","imageConfig":{"modelName":"comic-image"}}"""
        assertEquals(1, config.importConfigJson(mixed).getOrThrow())
        assertEquals("comic-image", config.getImageConfig().modelName)
        assertEquals(original, config.getLlmConfig())
        val exported = Json.parseToJsonElement(config.exportSanitizedConfigJson()).jsonObject
        assertTrue(Json.parseToJsonElement(legacy).jsonObject.keys.none { it in exported })
    }

    @Test fun `scoped model A survives dispatcher switches and never overwrites workbench B`() = runTest {
        val dir = temp.newFolder()
        val slots = AgentModelSlotStore(dir, cipher)
        slots.bootstrapFromLegacyConfig(config)
        val workbench = original.copy(modelName = "script-B", apiKey = "test-key-B")
        val image = ImageModelConfig(modelName = "image-B")
        config.saveLlmConfig(workbench)
        config.saveImageConfig(image)
        config.setActiveDefaultProvider("comic_default")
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
                assertEquals("comic_default", config.activeProviderIdFlow.first())
                assertNotEquals(image, config.getImageConfig())
            }
            assertEquals(workbench, parallelWorkbenchRead.await())
        }
        assertEquals(workbench, config.getLlmConfig())
        assertEquals(image, config.getImageConfig())
        assertEquals("comic_default", config.activeProviderIdFlow.first())
        restart.syncBackToLegacyConfig(config)
    }

    @Test fun `native script binding works and profile edits cannot bypass protocol checks`() = runTest {
        val slots = AgentModelSlotStore(temp.newFolder(), cipher)
        config.saveLlmConfig(original.copy(baseUrl = "https://api.anthropic.com/v1"))
        slots.bootstrapFromLegacyConfig(config)
        val director = requireNotNull(slots.resolveProfile(AgentModelSlot.DIRECTOR))
        assertEquals(AgentProviderKind.ANTHROPIC, slots.resolveProfile(AgentModelSlot.SCRIPT)?.providerKind)
        slots.assignSlot(AgentModelSlot.SCRIPT, director.id)
        slots.withExecutionConfig(config) {
            assertEquals("https://api.anthropic.com/v1", config.getLlmConfig().baseUrl)
            assertEquals(original.apiKey, config.getLlmConfig().apiKey)
        }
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
            assertEquals(expectedBoundWorkbenchConfig(target), config.getLlmConfig())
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

    @Test fun `legacy v3 budget pause is retired without losing the rest of the backup`() = runTest {
        val source = AgentModelSlotStore(temp.newFolder(), cipher)
        source.bootstrapFromLegacyConfig(config)
        val policy = AgentApprovalPolicy(pauseAfterCharacterPortraits = false, pauseAfterChapterStoryboard = true)
        source.saveApprovalPolicy(policy)
        config.bindAgentSlots(source)
        val bytes = config.exportEncryptedConfigBytes(pass).getOrThrow()
        val bundle = Json.parseToJsonElement(PassphraseConfigCrypto.decrypt(bytes, pass).getOrThrow()).jsonObject
        val agent = bundle.getValue("agentConfig").jsonObject
        val legacyPolicy = JsonObject(agent.getValue("approvalPolicy").jsonObject + ("pauseOnBudgetLimit" to JsonPrimitive(true)))
        val legacyAgent = JsonObject(agent + ("approvalPolicy" to legacyPolicy))
        val legacy = PassphraseConfigCrypto.encrypt(JsonObject(bundle + ("agentConfig" to legacyAgent)).toString(), pass)

        val dir = temp.newFolder()
        val target = AgentModelSlotStore(dir, cipher)
        config.bindAgentSlots(target)
        config.clearAllForTest()
        assertTrue(config.importEncryptedConfigWithReport(legacy, pass).getOrThrow().restoredAgent)
        assertEquals(expectedBoundWorkbenchConfig(target), config.getLlmConfig())
        assertEquals(policy, target.approvalPolicyState.value)
        assertEquals(policy, AgentModelSlotStore(dir, cipher).loadApprovalPolicy())
        assertEquals(original.apiKey, target.getApiKey(AgentModelSlotStore.ALIAS_SCRIPT_KEY))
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
        assertEquals(expectedBoundWorkbenchConfig(slots), config.getLlmConfig())
        assertEquals(original.apiKey, slots.getApiKey(AgentModelSlotStore.ALIAS_SCRIPT_KEY))
    }
}
