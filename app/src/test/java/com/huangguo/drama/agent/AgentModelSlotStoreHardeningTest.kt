package com.huangguo.drama.agent

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.huangguo.drama.data.local.AndroidKeystoreCipher
import com.huangguo.drama.data.local.CostGovernanceConfig
import com.huangguo.drama.data.local.SecretCipher
import com.huangguo.drama.data.local.SecureConfigStore
import com.huangguo.drama.data.remote.BudgetHardStopBypass
import com.huangguo.drama.domain.model.ImageModelConfig
import com.huangguo.drama.domain.model.ImageProviderType
import com.huangguo.drama.domain.model.LlmModelConfig
import com.huangguo.drama.domain.model.TtsModelConfig
import com.huangguo.drama.domain.model.TtsProviderType
import com.huangguo.drama.domain.model.VideoModelConfig
import com.huangguo.drama.domain.model.VideoProviderType
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.util.Base64
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
class AgentModelSlotStoreHardeningTest {

    private lateinit var context: Context
    private lateinit var tempDir: File
    private lateinit var legacyConfigStore: SecureConfigStore

    private class FakeSecretCipher(
        var failEncrypt: Boolean = false
    ) : SecretCipher {
        override fun encrypt(plainText: String): String {
            if (failEncrypt) {
                throw IllegalStateException("Simulated cipher encrypt failure")
            }
            val encoded = Base64.getEncoder().encodeToString(plainText.toByteArray(Charsets.UTF_8))
            return "ENC_HARDEN:$encoded"
        }

        override fun decrypt(cipherText: String): String {
            require(cipherText.startsWith("ENC_HARDEN:")) { "Corrupted ciphertext" }
            val payload = cipherText.removePrefix("ENC_HARDEN:")
            return String(Base64.getDecoder().decode(payload), Charsets.UTF_8)
        }
    }

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        tempDir = File(context.cacheDir, "slot_store_harden_${UUID.randomUUID().toString().take(8)}").apply {
            mkdirs()
        }
        legacyConfigStore = SecureConfigStore(
            context = context,
            cipher = AndroidKeystoreCipher(allowPlaintextFallback = true)
        )
        runBlocking {
            legacyConfigStore.clearAllForTest()
        }
    }

    @After
    fun tearDown() {
        runBlocking {
            legacyConfigStore.clearAllForTest()
        }
        tempDir.deleteRecursively()
    }

    @Test
    fun sharedSecretsStayBoundToProviderAndCaseSensitiveTenantUntilSaved() = runTest {
        val cipher = FakeSecretCipher()
        val store = AgentModelSlotStore(tempDir, cipher)
        val original = AgentModelProfile("original", "one", AgentProviderKind.OPENAI_COMPATIBLE,
            "https://EXAMPLE.com/v1/Tenant/", "gpt-4o", "shared")
        store.upsertProfile(original, "stored")
        val sibling = original.copy(id = "sibling", baseUrl = "https://example.com/v1/Tenant", modelName = "gpt-5")
        store.upsertProfile(sibling)
        for (bad in listOf(sibling.copy(baseUrl = "https://example.com/v1/tenant"),
            sibling.copy(providerKind = AgentProviderKind.ANTHROPIC))) {
            try {
                store.upsertProfile(bad, "")
                fail("A foreign connection must not clear a shared key")
            } catch (_: IllegalArgumentException) { }
            try {
                store.saveRegistry(AgentModelRegistryState(profiles = listOf(bad)))
                fail("Replacing the registry must preserve credential ownership")
            } catch (_: IllegalArgumentException) { }
            assertEquals("stored", AgentModelSlotStore(tempDir, cipher).getApiKey("shared"))
        }
        store.upsertProfile(sibling.copy(baseUrl = "https://new.example/v1", apiKeyAlias = "independent"))
        assertFalse(store.hasApiKey("independent"))
        assertEquals("stored", store.getApiKey("shared"))
        store.upsertProfile(original, "")
        assertFalse(AgentModelSlotStore(tempDir, cipher).hasApiKey("shared"))
        store.upsertProfile(original, "replacement")
        store.saveRegistry(AgentModelRegistryState())
        val reopened = AgentModelSlotStore(tempDir, cipher)
        reopened.upsertProfile(original.copy(baseUrl = "https://other.example/v1"))
        assertFalse(reopened.hasApiKey("shared"))
    }

    @Test
    fun fishLanProtocolSurvivesSiblingCreationAndAcceptsOptionalCredentials() = runTest {
        val store = AgentModelSlotStore(tempDir, FakeSecretCipher())
        val profile = AgentModelProfile("voice", "fish", AgentProviderKind.CLOUD_TTS,
            "http://192.168.0.10:8080", "fish", "voice-key",
            voiceProvider = com.huangguo.drama.domain.model.TtsProviderType.FISH_SPEECH)
        val group = AgentProviderCatalog.groupProfilesByConnection(listOf(profile), emptySet()).single()
        assertEquals(profile.voiceProvider, AgentProviderCatalog.buildSiblingProfileForConnection(group).voiceProvider)
        assertTrue(store.isProfileConfigured(profile))
        assertFalse(store.isProfileConfigured(profile.copy(baseUrl = "https://example.com")))
        assertFalse(store.isProfileConfigured(profile.copy(voiceProvider = null)))
        store.upsertProfile(profile, "optional")
        store.assignSlot(AgentModelSlot.VOICE, profile.id)
        store.withExecutionConfig(legacyConfigStore) {
            assertEquals("optional", legacyConfigStore.getTtsConfig().apiKey)
            assertEquals(profile.voiceProvider, legacyConfigStore.getTtsConfig().providerType)
        }
    }

    @Test
    fun `syncBackToLegacyConfig never leaks old provider api key when switching provider or baseUrl`() = runTest {
        // Legacy store holds sensitive keys for previous providers
        legacyConfigStore.saveLlmConfig(
            LlmModelConfig(
                providerLabel = "DeepSeek",
                baseUrl = "https://api.deepseek.com/v1",
                modelName = "deepseek-chat",
                apiKey = "sk-deepseek-secret-001"
            )
        )
        legacyConfigStore.saveImageConfig(
            ImageModelConfig(
                providerType = ImageProviderType.DASHSCOPE_WANX_IMG,
                baseUrl = "https://dashscope.aliyuncs.com/api/v1",
                modelName = "wanx2.1-t2i-turbo",
                apiKey = "sk-dashscope-img-002"
            )
        )
        legacyConfigStore.saveProviderConfig(
            VideoModelConfig(
                providerType = VideoProviderType.CUSTOM_REST,
                enabled = true,
                baseUrl = "https://video-a.example.com/v1",
                modelName = "vid-a",
                apiKey = "sk-video-a-003"
            )
        )
        legacyConfigStore.saveTtsConfig(
            TtsModelConfig(
                providerType = TtsProviderType.DASHSCOPE_COSYVOICE,
                baseUrl = "https://dashscope.aliyuncs.com/api/v1",
                modelName = "cosyvoice-v1",
                apiKey = "sk-dashscope-tts-004"
            )
        )

        val store = AgentModelSlotStore(tempDir, FakeSecretCipher())
        val newScriptProfile = AgentModelProfile(
            id = "p_openai_script",
            name = "OpenAI Script",
            providerKind = AgentProviderKind.OPENAI_COMPATIBLE,
            baseUrl = "https://api.openai.com/v1",
            modelName = "gpt-4o",
            apiKeyAlias = "alias_new_openai"
        )
        val newImageProfile = AgentModelProfile(
            id = "p_openai_image",
            name = "OpenAI Image",
            providerKind = AgentProviderKind.OPENAI_COMPATIBLE,
            baseUrl = "https://api.openai.com/v1/images/generations",
            modelName = "gpt-image-1",
            apiKeyAlias = "alias_new_img"
        )
        val newVideoProfile = AgentModelProfile(
            id = "p_video_b",
            name = "Video Provider B",
            providerKind = AgentProviderKind.OPENAI_COMPATIBLE,
            baseUrl = "https://video-b.example.com/v1",
            modelName = "vid-b",
            apiKeyAlias = "alias_new_vid"
        )
        val newVoiceProfile = AgentModelProfile(
            id = "p_fish_tts",
            name = "Fish Speech",
            providerKind = AgentProviderKind.CLOUD_TTS,
            baseUrl = "https://api.fish.audio/v1",
            modelName = "speech-1.5",
            apiKeyAlias = "alias_new_tts"
        )

        store.upsertProfile(newScriptProfile)
        store.upsertProfile(newImageProfile)
        store.upsertProfile(newVideoProfile)
        store.upsertProfile(newVoiceProfile)
        store.assignSlot(AgentModelSlot.SCRIPT, newScriptProfile.id)
        store.assignSlot(AgentModelSlot.IMAGE, newImageProfile.id)
        store.assignSlot(AgentModelSlot.VIDEO, newVideoProfile.id)
        store.assignSlot(AgentModelSlot.VOICE, newVoiceProfile.id)

        // None of the new aliases have keys configured; legacy keys MUST be cleared to ""
        store.syncBackToLegacyConfig(legacyConfigStore)

        val syncedLlm = legacyConfigStore.getLlmConfig()
        assertEquals("https://api.openai.com/v1", syncedLlm.baseUrl)
        assertEquals("", syncedLlm.apiKey)

        val syncedImg = legacyConfigStore.getImageConfig()
        assertEquals(ImageProviderType.OPENAI_COMPAT, syncedImg.providerType)
        assertEquals("", syncedImg.apiKey)

        val syncedVid = legacyConfigStore.getProviderConfig(VideoProviderType.CUSTOM_REST.id)
        assertEquals("https://video-b.example.com/v1", syncedVid.baseUrl)
        assertEquals("", syncedVid.apiKey)

        val syncedTts = legacyConfigStore.getTtsConfig()
        assertEquals(TtsProviderType.FISH_SPEECH, syncedTts.providerType)
        assertEquals("", syncedTts.apiKey)
    }

    @Test
    fun `syncBackToLegacyConfig retains legacy key only when provider and normalized baseUrl match and alias not cleared`() = runTest {
        legacyConfigStore.saveLlmConfig(
            LlmModelConfig(
                providerLabel = "DeepSeek",
                baseUrl = "https://api.deepseek.com/v1/",
                modelName = "deepseek-chat",
                apiKey = "sk-deepseek-retained"
            )
        )

        val store = AgentModelSlotStore(tempDir, FakeSecretCipher())
        val sameProviderProfile = AgentModelProfile(
            id = "p_deepseek_same",
            name = "DeepSeek Same",
            providerKind = AgentProviderKind.OPENAI_COMPATIBLE,
            baseUrl = "HTTPS://API.DEEPSEEK.COM:443/v1",
            modelName = "deepseek-reasoner",
            apiKeyAlias = AgentModelSlotStore.ALIAS_SCRIPT_KEY
        )
        store.upsertProfile(sameProviderProfile)
        store.assignSlot(AgentModelSlot.SCRIPT, sameProviderProfile.id)

        // Normalized baseUrl and provider match, and alias was never cleared -> retains legacy key
        store.syncBackToLegacyConfig(legacyConfigStore)
        assertEquals("sk-deepseek-retained", legacyConfigStore.getLlmConfig().apiKey)
    }

    @Test
    fun `clearApiKey truly clears legacy key and persists cleared intent across restart`() = runTest {
        legacyConfigStore.saveLlmConfig(
            LlmModelConfig(
                providerLabel = "DeepSeek",
                baseUrl = "https://api.deepseek.com/v1",
                modelName = "deepseek-chat",
                apiKey = "sk-deepseek-to-clear"
            )
        )

        val cipher = FakeSecretCipher()
        val store = AgentModelSlotStore(tempDir, cipher)
        val profile = AgentModelProfile(
            id = "p_script_clear",
            name = "DeepSeek",
            providerKind = AgentProviderKind.OPENAI_COMPATIBLE,
            baseUrl = "https://api.deepseek.com/v1",
            modelName = "deepseek-chat",
            apiKeyAlias = AgentModelSlotStore.ALIAS_SCRIPT_KEY
        )
        store.upsertProfile(profile, apiKey = "sk-deepseek-to-clear")
        store.assignSlot(AgentModelSlot.SCRIPT, profile.id)
        store.syncBackToLegacyConfig(legacyConfigStore)
        assertEquals("sk-deepseek-to-clear", legacyConfigStore.getLlmConfig().apiKey)

        // Explicitly clear the key
        store.clearApiKey(AgentModelSlotStore.ALIAS_SCRIPT_KEY)
        assertFalse(store.hasApiKey(AgentModelSlotStore.ALIAS_SCRIPT_KEY))
        store.syncBackToLegacyConfig(legacyConfigStore)
        assertEquals("", legacyConfigStore.getLlmConfig().apiKey)

        // Even if legacy somehow still holds a key and the app restarts, cleared alias must not revive it
        legacyConfigStore.saveLlmConfig(
            legacyConfigStore.getLlmConfig().copy(apiKey = "sk-stale-resurrect")
        )
        val restartedStore = AgentModelSlotStore(tempDir, cipher)
        restartedStore.syncBackToLegacyConfig(legacyConfigStore)
        assertEquals("", legacyConfigStore.getLlmConfig().apiKey)

        // Saving a fresh key lifts the cleared state and syncs normally
        restartedStore.saveApiKey(AgentModelSlotStore.ALIAS_SCRIPT_KEY, "sk-fresh-key-999")
        restartedStore.syncBackToLegacyConfig(legacyConfigStore)
        assertEquals("sk-fresh-key-999", legacyConfigStore.getLlmConfig().apiKey)
    }

    @Test
    fun `syncBackToLegacyConfig preserves independent hard stops across all agent policies`() = runTest {
        val store = AgentModelSlotStore(tempDir, FakeSecretCipher())
        val original = CostGovernanceConfig(monthlyBudgetCapCny = 80.0, projectBudgetCapCny = 150.0, hardStopEnabled = true)
        legacyConfigStore.saveCostGovernanceConfig(original)

        // Agent pause disabled
        store.saveApprovalPolicy(
            AgentApprovalPolicy(
                pauseOnBudgetLimit = false,
                budgetCapCny = 200.0
            )
        )
        store.syncBackToLegacyConfig(legacyConfigStore)
        assertEquals(original, legacyConfigStore.getCostGovernanceConfig())

        // Agent cap zero
        store.saveApprovalPolicy(
            AgentApprovalPolicy(
                pauseOnBudgetLimit = true,
                budgetCapCny = 0.0
            )
        )
        store.syncBackToLegacyConfig(legacyConfigStore)
        assertEquals(original, legacyConfigStore.getCostGovernanceConfig())

        // Case 3: pauseOnBudgetLimit = true and budgetCapCny > 0 -> hardStopEnabled = true
        store.saveApprovalPolicy(
            AgentApprovalPolicy(
                pauseOnBudgetLimit = true,
                budgetCapCny = 150.0
            )
        )
        store.syncBackToLegacyConfig(legacyConfigStore)
        val costActive = legacyConfigStore.getCostGovernanceConfig()
        assertEquals(150.0, costActive.projectBudgetCapCny, 0.001)
        assertTrue(costActive.hardStopEnabled)

        // Case 4: 一次性审批放行只绑定调用上下文，不再改写共享的持久化硬停开关
        var insideBypass = false
        var insideHardStop = false
        var insideCapPreserved = 0.0
        store.withBudgetHardStopBypassed(legacyConfigStore) {
            insideBypass = currentCoroutineContext()[BudgetHardStopBypass] != null
            val during1 = legacyConfigStore.getCostGovernanceConfig()
            insideCapPreserved = during1.projectBudgetCapCny

            // 工具链路内部再次触发常规同步：全局开关必须保持开启，其他项目/Worker 仍受保护
            store.syncBackToLegacyConfig(legacyConfigStore)
            insideHardStop = legacyConfigStore.getCostGovernanceConfig().hardStopEnabled
        }
        assertTrue("放行标记应只在审批块内可见", insideBypass)
        assertTrue("全局硬停开关不得被审批块改写", insideHardStop)
        assertEquals(150.0, insideCapPreserved, 0.001)

        // 退出后上下文标记消失，全局配置未被触碰
        assertNull(currentCoroutineContext()[BudgetHardStopBypass])
        val costRestored = legacyConfigStore.getCostGovernanceConfig()
        assertTrue(costRestored.hardStopEnabled)
        assertEquals(150.0, costRestored.projectBudgetCapCny, 0.001)

        // Even the legacy overload must leave the independent settings intact.
        store.syncBackToLegacyConfig(legacyConfigStore, bypassBudgetHardStop = true)
        assertEquals(original, legacyConfigStore.getCostGovernanceConfig())
    }

    @Test
    fun `bootstrapFromLegacyConfig migrates ALIAS_VISION_KEY only when same baseUrl and preserves custom profiles when assignments empty`() = runTest {
        // Sub-case A: Same-origin Gemini LLM -> ALIAS_VISION_KEY is migrated
        legacyConfigStore.saveLlmConfig(
            LlmModelConfig(
                providerLabel = "Gemini",
                baseUrl = "https://generativelanguage.googleapis.com/v1beta",
                modelName = "gemini-2.5-flash",
                apiKey = "sk-gemini-shared-vision"
            )
        )
        legacyConfigStore.saveCostGovernanceConfig(
            CostGovernanceConfig(projectBudgetCapCny = 120.0, hardStopEnabled = false)
        )

        val geminiDir = File(tempDir, "gemini_case").apply { mkdirs() }
        val geminiStore = AgentModelSlotStore(geminiDir, FakeSecretCipher())
        geminiStore.bootstrapFromLegacyConfig(legacyConfigStore)
        assertEquals("sk-gemini-shared-vision", geminiStore.getApiKey(AgentModelSlotStore.ALIAS_VISION_KEY))
        assertEquals("sk-gemini-shared-vision", geminiStore.getApiKey(AgentModelSlotStore.ALIAS_DIRECTOR_KEY))

        // Sub-case B: DeepSeek LLM (Vision defaults to OpenAI) -> ALIAS_VISION_KEY MUST NOT get DeepSeek key
        legacyConfigStore.saveLlmConfig(
            LlmModelConfig(
                providerLabel = "DeepSeek",
                baseUrl = "https://api.deepseek.com/v1",
                modelName = "deepseek-chat",
                apiKey = "sk-deepseek-only"
            )
        )
        val deepSeekDir = File(tempDir, "deepseek_case").apply { mkdirs() }
        val deepSeekStore = AgentModelSlotStore(deepSeekDir, FakeSecretCipher())
        deepSeekStore.bootstrapFromLegacyConfig(legacyConfigStore)
        assertEquals("sk-deepseek-only", deepSeekStore.getApiKey(AgentModelSlotStore.ALIAS_DIRECTOR_KEY))
        assertEquals("", deepSeekStore.getApiKey(AgentModelSlotStore.ALIAS_VISION_KEY))

        // Sub-case C: Existing custom profiles with empty assignments -> must NOT wipe custom profiles
        val customDir = File(tempDir, "custom_profiles_case").apply { mkdirs() }
        val customCipher = FakeSecretCipher()
        val customStore = AgentModelSlotStore(customDir, customCipher)
        val userCustomProfile = AgentModelProfile(
            id = "custom_claude_sonnet",
            name = "我的自定义 Claude",
            providerKind = AgentProviderKind.ANTHROPIC,
            baseUrl = "https://api.anthropic.com/v1",
            modelName = "claude-sonnet-4-20250514",
            apiKeyAlias = "alias_my_claude"
        )
        customStore.upsertProfile(userCustomProfile, apiKey = "sk-my-claude-secret")
        assertTrue(customStore.registryState.value.assignments.isEmpty())

        val afterBootstrap = customStore.bootstrapFromLegacyConfig(legacyConfigStore)
        val preserved = afterBootstrap.profiles.firstOrNull { it.id == "custom_claude_sonnet" }
        assertNotNull("用户自定义 profile 不得被 bootstrap 覆盖或清空", preserved)
        assertEquals("我的自定义 Claude", preserved?.name)
        assertEquals("sk-my-claude-secret", customStore.getApiKey("alias_my_claude"))
        // All 6 default slots are now populated
        assertEquals(AgentModelSlot.entries.size, afterBootstrap.assignments.size)
        for (slot in AgentModelSlot.entries) {
            assertNotNull("槽位 $slot 应补齐映射", afterBootstrap.profileFor(slot))
        }
    }

    @Test
    fun `upsertProfile deleteProfile and assignSlot keep memory StateFlow consistent with disk on write failure`() = runTest {
        val cipher = FakeSecretCipher()
        val store = AgentModelSlotStore(tempDir, cipher)

        val baseProfile = AgentModelProfile(
            id = "p_base",
            name = "Base Profile",
            providerKind = AgentProviderKind.OPENAI_COMPATIBLE,
            baseUrl = "https://api.openai.com/v1",
            modelName = "gpt-4o-mini",
            apiKeyAlias = "alias_base"
        )
        store.upsertProfile(baseProfile, apiKey = "sk-base-initial")
        store.assignSlot(AgentModelSlot.DIRECTOR, baseProfile.id)
        val snapshotBeforeFailure = store.registryState.value

        // 1. Secret encryption failure must NOT mutate registryState or persist registryFile
        cipher.failEncrypt = true
        val failingProfile = baseProfile.copy(
            id = "p_fail_secret",
            name = "Should Not Persist",
            apiKeyAlias = "alias_fail"
        )
        try {
            store.upsertProfile(failingProfile, apiKey = "sk-should-fail")
            fail("Expected cipher encryption failure")
        } catch (_: IllegalStateException) {
            // expected
        }
        cipher.failEncrypt = false

        assertEquals(snapshotBeforeFailure, store.registryState.value)
        assertEquals(snapshotBeforeFailure, AgentModelSlotStore(tempDir, cipher).registryState.value)
        assertEquals("sk-base-initial", store.getApiKey("alias_base"))
        assertFalse(store.hasApiKey("alias_fail"))

        // 2. Registry atomic disk write failure must NOT update memory and must rollback secrets file
        val blockedDir = File(tempDir, "blocked_disk").apply { mkdirs() }
        val blockedStore = AgentModelSlotStore(blockedDir, cipher)
        blockedStore.upsertProfile(baseProfile, apiKey = "sk-stable-key")
        val stableRegistry = blockedStore.registryState.value

        // Replace registry file with a non-empty directory so atomic move to registryFile fails
        val registryFile = File(blockedDir, AgentModelSlotStore.REGISTRY_FILE_NAME)
        assertTrue(registryFile.delete())
        assertTrue(registryFile.mkdirs())
        File(registryFile, "blocker.txt").writeText("block")

        try {
            blockedStore.upsertProfile(
                baseProfile.copy(id = "p_disk_fail", apiKeyAlias = "alias_disk_fail"),
                apiKey = "sk-must-rollback"
            )
            fail("Expected disk write failure when registry target is a non-empty directory")
        } catch (_: Exception) {
            // expected
        }

        // Memory StateFlow must remain unchanged and secrets file must be rolled back
        assertEquals(stableRegistry, blockedStore.registryState.value)
        assertEquals("sk-stable-key", blockedStore.getApiKey("alias_base"))
        assertFalse(blockedStore.hasApiKey("alias_disk_fail"))

        // assignSlot (unassign path hits atomic disk write directly) must fail and leave memory unchanged
        try {
            blockedStore.assignSlot(AgentModelSlot.DIRECTOR, "")
            fail("Expected disk write failure on assignSlot")
        } catch (_: Exception) {
            // expected
        }
        assertEquals(stableRegistry, blockedStore.registryState.value)

        // deleteProfile hits atomic disk write directly and must fail without mutating memory or secrets
        try {
            blockedStore.deleteProfile(baseProfile.id)
            fail("Expected disk write failure on deleteProfile")
        } catch (_: Exception) {
            // expected
        }
        assertEquals(stableRegistry, blockedStore.registryState.value)
        assertEquals("sk-stable-key", blockedStore.getApiKey("alias_base"))
    }
}
