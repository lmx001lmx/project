package com.huangguo.drama.agent

import com.huangguo.drama.data.local.AndroidKeystoreCipher
import com.huangguo.drama.data.local.SecretCipher
import com.huangguo.drama.data.local.SecureConfigStore
import com.huangguo.drama.domain.model.ImageProviderType
import com.huangguo.drama.domain.model.LlmModelConfig
import com.huangguo.drama.domain.model.TtsProviderType
import com.huangguo.drama.domain.model.VideoProviderType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import java.io.File
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

@Serializable
private data class PersistedAgentModelStore(
    val schemaVersion: Int = 1,
    val registry: AgentModelRegistryState = AgentModelRegistryState(),
    val approvalPolicy: AgentApprovalPolicy = AgentApprovalPolicy()
)

/**
 * 6 槽位模型路由器与审批策略持久化存储：
 * - 非敏感模型配置与审批策略原子写入 `filesDir/agent_model_registry.json`（绝不写明文 API Key）。
 * - API Key 仅通过 [SecretCipher] 加密存储，并支持与 [SecureConfigStore] 双向同步。
 */
class AgentModelSlotStore(
    private val filesDir: File,
    private val cipher: SecretCipher = AndroidKeystoreCipher(),
    private val json: Json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        coerceInputValues = true
        isLenient = true
        prettyPrint = true
    }
) {
    private val ioMutex = Mutex()
    private val registryFile: File = File(filesDir, REGISTRY_FILE_NAME)
    private val encryptedSecretsFile: File = File(filesDir, SECRETS_FILE_NAME)
    private val stringMapSerializer = MapSerializer(String.serializer(), String.serializer())

    private val initialStore: PersistedAgentModelStore = readPersistedStoreBlocking()

    private val _registryState = MutableStateFlow(initialStore.registry)
    val registryState: StateFlow<AgentModelRegistryState> = _registryState.asStateFlow()

    private val _approvalPolicyState = MutableStateFlow(initialStore.approvalPolicy.sanitized())
    val approvalPolicyState: StateFlow<AgentApprovalPolicy> = _approvalPolicyState.asStateFlow()

    fun loadRegistry(): AgentModelRegistryState {
        val loaded = readPersistedStoreBlocking().registry
        _registryState.value = loaded
        return loaded
    }

    fun loadApprovalPolicy(): AgentApprovalPolicy {
        val loaded = readPersistedStoreBlocking().approvalPolicy.sanitized()
        _approvalPolicyState.value = loaded
        return loaded
    }

    suspend fun saveRegistry(state: AgentModelRegistryState) {
        ioMutex.withLock {
            withContext(Dispatchers.IO) {
                val current = readPersistedStoreBlocking()
                val updated = current.copy(registry = state)
                writePersistedStoreAtomically(updated)
                _registryState.value = state
            }
        }
    }

    suspend fun saveApprovalPolicy(policy: AgentApprovalPolicy) {
        val safePolicy = policy.sanitized()
        ioMutex.withLock {
            withContext(Dispatchers.IO) {
                val current = readPersistedStoreBlocking()
                val updated = current.copy(approvalPolicy = safePolicy)
                writePersistedStoreAtomically(updated)
                _approvalPolicyState.value = safePolicy
            }
        }
    }

    suspend fun upsertProfile(
        profile: AgentModelProfile,
        apiKey: String? = null
    ): AgentModelRegistryState {
        return ioMutex.withLock {
            withContext(Dispatchers.IO) {
                val current = readPersistedStoreBlocking()
                val mutableProfiles = current.registry.profiles.toMutableList()
                val idx = mutableProfiles.indexOfFirst { it.id == profile.id }
                if (idx >= 0) {
                    mutableProfiles[idx] = profile
                } else {
                    mutableProfiles.add(profile)
                }
                val updatedRegistry = current.registry.copy(profiles = mutableProfiles)
                writePersistedStoreAtomically(current.copy(registry = updatedRegistry))
                if (apiKey != null && profile.apiKeyAlias.isNotBlank()) {
                    saveApiKeyLocked(profile.apiKeyAlias, apiKey)
                }
                _registryState.value = updatedRegistry
                updatedRegistry
            }
        }
    }

    suspend fun deleteProfile(profileId: String): AgentModelRegistryState {
        return ioMutex.withLock {
            withContext(Dispatchers.IO) {
                val current = readPersistedStoreBlocking()
                val target = current.registry.profiles.firstOrNull { it.id == profileId }
                val remainingProfiles = current.registry.profiles.filterNot { it.id == profileId }
                val cleanedAssignments = current.registry.assignments.filterValues { it != profileId }
                val updatedRegistry = AgentModelRegistryState(
                    profiles = remainingProfiles,
                    assignments = cleanedAssignments
                )
                writePersistedStoreAtomically(current.copy(registry = updatedRegistry))
                if (target != null && target.apiKeyAlias.isNotBlank()) {
                    val aliasStillUsed = remainingProfiles.any { it.apiKeyAlias == target.apiKeyAlias }
                    if (!aliasStillUsed) {
                        deleteApiKeyLocked(target.apiKeyAlias)
                    }
                }
                _registryState.value = updatedRegistry
                updatedRegistry
            }
        }
    }

    suspend fun assignSlot(slot: AgentModelSlot, profileId: String): AgentModelRegistryState {
        return ioMutex.withLock {
            withContext(Dispatchers.IO) {
                val current = readPersistedStoreBlocking()
                val updatedAssignments = current.registry.assignments.toMutableMap()
                if (profileId.isBlank()) {
                    updatedAssignments.remove(slot)
                } else {
                    require(current.registry.profiles.any { it.id == profileId }) {
                        "未找到模型配置: $profileId"
                    }
                    updatedAssignments[slot] = profileId
                }
                val updatedRegistry = current.registry.copy(assignments = updatedAssignments)
                writePersistedStoreAtomically(current.copy(registry = updatedRegistry))
                _registryState.value = updatedRegistry
                updatedRegistry
            }
        }
    }

    fun resolveProfile(slot: AgentModelSlot): AgentModelProfile? =
        _registryState.value.profileFor(slot)

    fun resolveProfileWithApiKey(slot: AgentModelSlot): Pair<AgentModelProfile, String>? {
        val profile = resolveProfile(slot) ?: return null
        val key = if (profile.requiresApiKey) getApiKey(profile.apiKeyAlias) else ""
        return profile to key
    }

    fun getApiKey(apiKeyAlias: String): String {
        val cleanAlias = apiKeyAlias.trim()
        if (cleanAlias.isEmpty()) return ""
        return readSecretsMapBlocking()[cleanAlias].orEmpty()
    }

    fun hasApiKey(apiKeyAlias: String): Boolean = getApiKey(apiKeyAlias).isNotBlank()

    suspend fun saveApiKey(apiKeyAlias: String, apiKey: String) {
        val cleanAlias = apiKeyAlias.trim()
        if (cleanAlias.isEmpty()) return
        ioMutex.withLock {
            withContext(Dispatchers.IO) {
                saveApiKeyLocked(cleanAlias, apiKey)
            }
        }
    }

    suspend fun deleteApiKey(apiKeyAlias: String) {
        val cleanAlias = apiKeyAlias.trim()
        if (cleanAlias.isEmpty()) return
        ioMutex.withLock {
            withContext(Dispatchers.IO) {
                deleteApiKeyLocked(cleanAlias)
            }
        }
    }

    /**
     * 首次启动时从旧版 [SecureConfigStore] 预填充 6 槽位配置，确保老用户已有 API Key 开箱即用。
     */
    suspend fun bootstrapFromLegacyConfig(
        secureConfigStore: SecureConfigStore,
        forceOverwrite: Boolean = false
    ): AgentModelRegistryState {
        val existing = loadRegistry()
        if (!forceOverwrite && existing.profiles.isNotEmpty() && existing.assignments.isNotEmpty()) {
            return existing
        }

        val llmCfg = secureConfigStore.getLlmConfig()
        val imageCfg = secureConfigStore.getImageConfig()
        val ttsCfg = secureConfigStore.getTtsConfig()
        val activeVideoId = secureConfigStore.activeProviderIdFlow.first()
        val videoCfg = secureConfigStore.getProviderConfig(activeVideoId)
        val costCfg = secureConfigStore.getCostGovernanceConfig()

        val directorProfile = AgentModelProfile(
            id = "profile_director_default",
            name = llmCfg.providerLabel.ifBlank { "总控导演模型" },
            providerKind = inferLlmProviderKind(llmCfg.baseUrl, llmCfg.modelName),
            baseUrl = llmCfg.baseUrl.ifBlank { "https://api.deepseek.com/v1" },
            modelName = llmCfg.modelName.ifBlank { "deepseek-chat" },
            apiKeyAlias = ALIAS_DIRECTOR_KEY,
            maxConcurrency = 2,
            rpmLimit = 30,
            timeoutSec = 120,
            temperature = 0.2,
            maxTokens = 8192
        )

        val scriptProfile = AgentModelProfile(
            id = "profile_script_default",
            name = llmCfg.providerLabel.ifBlank { "编剧改编模型" },
            providerKind = inferLlmProviderKind(llmCfg.baseUrl, llmCfg.modelName),
            baseUrl = llmCfg.baseUrl.ifBlank { "https://api.deepseek.com/v1" },
            modelName = llmCfg.modelName.ifBlank { "deepseek-chat" },
            apiKeyAlias = ALIAS_SCRIPT_KEY,
            maxConcurrency = 2,
            rpmLimit = 30,
            timeoutSec = 120,
            temperature = llmCfg.temperature.toDouble().coerceIn(0.0, 1.5),
            maxTokens = 8192
        )

        val imageProfile = AgentModelProfile(
            id = "profile_image_default",
            name = imageCfg.providerType.displayName,
            providerKind = mapImageProviderKind(imageCfg.providerType),
            baseUrl = imageCfg.baseUrl.ifBlank { imageCfg.providerType.defaultBaseUrl },
            modelName = imageCfg.modelName.ifBlank { imageCfg.providerType.defaultModel },
            apiKeyAlias = ALIAS_IMAGE_KEY,
            maxConcurrency = 2,
            rpmLimit = 20,
            timeoutSec = 120
        )

        val videoProfile = AgentModelProfile(
            id = "profile_video_default",
            name = videoCfg.providerType.displayName,
            providerKind = mapVideoProviderKind(videoCfg.providerType),
            baseUrl = videoCfg.baseUrl.ifBlank { videoCfg.providerType.defaultBaseUrl },
            modelName = videoCfg.modelName.ifBlank { videoCfg.providerType.defaultModel },
            apiKeyAlias = ALIAS_VIDEO_KEY,
            maxConcurrency = secureConfigStore.getMaxVideoConcurrency().coerceIn(1, 4),
            rpmLimit = 10,
            timeoutSec = 240
        )

        val voiceProfile = AgentModelProfile(
            id = "profile_voice_default",
            name = ttsCfg.providerType.displayName,
            providerKind = mapTtsProviderKind(ttsCfg.providerType),
            baseUrl = ttsCfg.baseUrl.ifBlank { ttsCfg.providerType.defaultBaseUrl },
            modelName = ttsCfg.modelName.ifBlank { ttsCfg.providerType.defaultModel },
            apiKeyAlias = ALIAS_VOICE_KEY,
            maxConcurrency = 3,
            rpmLimit = 40,
            timeoutSec = 90
        )

        val visionProfile = AgentModelProfile(
            id = "profile_vision_default",
            name = "视觉质检模型 (Vision)",
            providerKind = AgentProviderKind.OPENAI_COMPATIBLE,
            baseUrl = llmCfg.baseUrl.ifBlank { "https://api.openai.com/v1" },
            modelName = "gpt-4o-mini",
            apiKeyAlias = ALIAS_VISION_KEY,
            maxConcurrency = 2,
            rpmLimit = 20,
            timeoutSec = 90,
            temperature = 0.1,
            maxTokens = 2048
        )

        val profiles = listOf(
            directorProfile,
            scriptProfile,
            imageProfile,
            videoProfile,
            voiceProfile,
            visionProfile
        )
        val assignments = mapOf(
            AgentModelSlot.DIRECTOR to directorProfile.id,
            AgentModelSlot.SCRIPT to scriptProfile.id,
            AgentModelSlot.IMAGE to imageProfile.id,
            AgentModelSlot.VIDEO to videoProfile.id,
            AgentModelSlot.VOICE to voiceProfile.id,
            AgentModelSlot.VISION to visionProfile.id
        )
        val bootstrappedState = AgentModelRegistryState(
            profiles = profiles,
            assignments = assignments
        )

        ioMutex.withLock {
            withContext(Dispatchers.IO) {
                val current = readPersistedStoreBlocking()
                val updatedPolicy = if (costCfg.projectBudgetCapCny > 0.0 && current.registry.profiles.isEmpty()) {
                    current.approvalPolicy.copy(budgetCapCny = costCfg.projectBudgetCapCny).sanitized()
                } else {
                    current.approvalPolicy.sanitized()
                }
                writePersistedStoreAtomically(
                    current.copy(
                        registry = bootstrappedState,
                        approvalPolicy = updatedPolicy
                    )
                )
                if (llmCfg.apiKey.isNotBlank()) {
                    saveApiKeyLocked(ALIAS_DIRECTOR_KEY, llmCfg.apiKey)
                    saveApiKeyLocked(ALIAS_SCRIPT_KEY, llmCfg.apiKey)
                }
                if (imageCfg.apiKey.isNotBlank()) {
                    saveApiKeyLocked(ALIAS_IMAGE_KEY, imageCfg.apiKey)
                }
                if (videoCfg.apiKey.isNotBlank()) {
                    saveApiKeyLocked(ALIAS_VIDEO_KEY, videoCfg.apiKey)
                }
                if (ttsCfg.apiKey.isNotBlank()) {
                    saveApiKeyLocked(ALIAS_VOICE_KEY, ttsCfg.apiKey)
                }
                _registryState.value = bootstrappedState
                _approvalPolicyState.value = updatedPolicy
            }
        }
        return bootstrappedState
    }

    /**
     * 将当前 6 槽位模型配置同步回 [SecureConfigStore]，确保底层
     * `DramaRepository` / `LlmScriptGenerator` / `ImageGenerationService` / `VideoGenerationCoordinator` / `CloudTtsService`
     * 自动使用槽位指定的模型与密钥。
     */
    suspend fun syncBackToLegacyConfig(secureConfigStore: SecureConfigStore) {
        val registry = _registryState.value
        val policy = _approvalPolicyState.value

        val scriptProfile = registry.profileFor(AgentModelSlot.SCRIPT)
            ?: registry.profileFor(AgentModelSlot.DIRECTOR)
        if (scriptProfile != null) {
            val existingLlm = secureConfigStore.getLlmConfig()
            val resolvedKey = getApiKey(scriptProfile.apiKeyAlias).ifBlank { existingLlm.apiKey }
            secureConfigStore.saveLlmConfig(
                LlmModelConfig(
                    providerLabel = scriptProfile.name.ifBlank { existingLlm.providerLabel },
                    baseUrl = scriptProfile.baseUrl.ifBlank { existingLlm.baseUrl },
                    modelName = scriptProfile.modelName.ifBlank { existingLlm.modelName },
                    apiKey = resolvedKey,
                    temperature = scriptProfile.temperature.toFloat().coerceIn(0f, 1.5f)
                )
            )
        }

        val imageProfile = registry.profileFor(AgentModelSlot.IMAGE)
        if (imageProfile != null) {
            val existingImg = secureConfigStore.getImageConfig()
            val targetType = toLegacyImageProviderType(imageProfile.providerKind)
            val resolvedKey = if (targetType == ImageProviderType.LOCAL_KEYFRAME) {
                ""
            } else {
                getApiKey(imageProfile.apiKeyAlias).ifBlank { existingImg.apiKey }
            }
            secureConfigStore.saveImageConfig(
                existingImg.copy(
                    providerType = targetType,
                    baseUrl = imageProfile.baseUrl.ifBlank { targetType.defaultBaseUrl },
                    modelName = imageProfile.modelName.ifBlank { targetType.defaultModel },
                    apiKey = resolvedKey
                )
            )
        }

        val videoProfile = registry.profileFor(AgentModelSlot.VIDEO)
        if (videoProfile != null) {
            val targetType = toLegacyVideoProviderType(videoProfile.providerKind)
            val existingVideo = secureConfigStore.getProviderConfig(targetType.id)
            val resolvedKey = if (targetType == VideoProviderType.LOCAL_DEMO) {
                ""
            } else {
                getApiKey(videoProfile.apiKeyAlias).ifBlank { existingVideo.apiKey }
            }
            secureConfigStore.saveProviderConfig(
                existingVideo.copy(
                    providerType = targetType,
                    enabled = true,
                    baseUrl = videoProfile.baseUrl.ifBlank { targetType.defaultBaseUrl },
                    modelName = videoProfile.modelName.ifBlank { targetType.defaultModel },
                    apiKey = resolvedKey
                )
            )
            secureConfigStore.setActiveDefaultProvider(targetType.id)
            secureConfigStore.saveMaxVideoConcurrency(videoProfile.maxConcurrency.coerceIn(1, 3))
        }

        val voiceProfile = registry.profileFor(AgentModelSlot.VOICE)
        if (voiceProfile != null) {
            val existingTts = secureConfigStore.getTtsConfig()
            val targetType = toLegacyTtsProviderType(voiceProfile.providerKind, voiceProfile.baseUrl)
            val resolvedKey = if (targetType == TtsProviderType.LOCAL_SYNTH_TTS) {
                ""
            } else {
                getApiKey(voiceProfile.apiKeyAlias).ifBlank { existingTts.apiKey }
            }
            secureConfigStore.saveTtsConfig(
                existingTts.copy(
                    providerType = targetType,
                    baseUrl = voiceProfile.baseUrl.ifBlank { targetType.defaultBaseUrl },
                    modelName = voiceProfile.modelName.ifBlank { targetType.defaultModel },
                    apiKey = resolvedKey
                )
            )
        }

        val existingCost = secureConfigStore.getCostGovernanceConfig()
        if (policy.budgetCapCny > 0.0 && existingCost.projectBudgetCapCny != policy.budgetCapCny) {
            secureConfigStore.saveCostGovernanceConfig(
                existingCost.copy(
                    projectBudgetCapCny = policy.budgetCapCny,
                    hardStopEnabled = policy.pauseOnBudgetLimit
                ).sanitized()
            )
        }
    }

    private fun readPersistedStoreBlocking(): PersistedAgentModelStore {
        if (!registryFile.exists() || !registryFile.isFile) {
            return PersistedAgentModelStore()
        }
        return runCatching {
            val raw = registryFile.readText(Charsets.UTF_8).trim()
            if (raw.isEmpty()) {
                PersistedAgentModelStore()
            } else {
                json.decodeFromString(PersistedAgentModelStore.serializer(), raw)
            }
        }.getOrElse {
            PersistedAgentModelStore()
        }
    }

    private fun writePersistedStoreAtomically(store: PersistedAgentModelStore) {
        filesDir.mkdirs()
        val encoded = json.encodeToString(PersistedAgentModelStore.serializer(), store)
        writeFileAtomically(registryFile, encoded)
    }

    private fun readSecretsMapBlocking(): Map<String, String> {
        if (!encryptedSecretsFile.exists() || !encryptedSecretsFile.isFile) {
            return emptyMap()
        }
        return runCatching {
            val cipherText = encryptedSecretsFile.readText(Charsets.UTF_8).trim()
            if (cipherText.isEmpty()) {
                emptyMap()
            } else {
                val plain = cipher.decrypt(cipherText).trim()
                if (plain.isEmpty()) {
                    emptyMap()
                } else {
                    json.decodeFromString(stringMapSerializer, plain)
                }
            }
        }.getOrElse {
            emptyMap()
        }
    }

    private fun saveApiKeyLocked(alias: String, apiKey: String) {
        val map = readSecretsMapBlocking().toMutableMap()
        if (apiKey.isBlank()) {
            map.remove(alias)
        } else {
            map[alias] = apiKey.trim()
        }
        writeSecretsMapLocked(map)
    }

    private fun deleteApiKeyLocked(alias: String) {
        val map = readSecretsMapBlocking().toMutableMap()
        if (map.remove(alias) != null) {
            writeSecretsMapLocked(map)
        }
    }

    private fun writeSecretsMapLocked(map: Map<String, String>) {
        filesDir.mkdirs()
        if (map.isEmpty()) {
            if (encryptedSecretsFile.exists()) {
                encryptedSecretsFile.delete()
            }
            return
        }
        val plain = json.encodeToString(stringMapSerializer, map)
        val encrypted = cipher.encrypt(plain)
        writeFileAtomically(encryptedSecretsFile, encrypted)
    }

    private fun writeFileAtomically(target: File, content: String) {
        val parent = target.parentFile ?: filesDir
        parent.mkdirs()
        val tmp = File(parent, "${target.name}.tmp")
        tmp.writeText(content, Charsets.UTF_8)
        try {
            Files.move(
                tmp.toPath(),
                target.toPath(),
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING
            )
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }

    private fun inferLlmProviderKind(baseUrl: String, modelName: String): AgentProviderKind {
        val lowerUrl = baseUrl.lowercase()
        val lowerModel = modelName.lowercase()
        return when {
            lowerUrl.contains("generativelanguage.googleapis.com") || lowerModel.startsWith("gemini") ->
                AgentProviderKind.GEMINI
            lowerUrl.contains("anthropic.com") || lowerModel.startsWith("claude") ->
                AgentProviderKind.ANTHROPIC
            else -> AgentProviderKind.OPENAI_COMPATIBLE
        }
    }

    private fun mapImageProviderKind(type: ImageProviderType): AgentProviderKind = when (type) {
        ImageProviderType.OPENAI_COMPAT -> AgentProviderKind.OPENAI_COMPATIBLE
        ImageProviderType.DASHSCOPE_WANX_IMG -> AgentProviderKind.DASHSCOPE_WANX
        ImageProviderType.LOCAL_KEYFRAME -> AgentProviderKind.LOCAL_BUILTIN
    }

    private fun toLegacyImageProviderType(kind: AgentProviderKind): ImageProviderType = when (kind) {
        AgentProviderKind.LOCAL_BUILTIN -> ImageProviderType.LOCAL_KEYFRAME
        AgentProviderKind.DASHSCOPE_WANX -> ImageProviderType.DASHSCOPE_WANX_IMG
        else -> ImageProviderType.OPENAI_COMPAT
    }

    private fun mapVideoProviderKind(type: VideoProviderType): AgentProviderKind = when (type) {
        VideoProviderType.SEEDANCE -> AgentProviderKind.SEEDANCE
        VideoProviderType.KLING -> AgentProviderKind.KLING
        VideoProviderType.HAILUO -> AgentProviderKind.MINIMAX_HAILUO
        VideoProviderType.WANX -> AgentProviderKind.DASHSCOPE_WANX
        VideoProviderType.RUNWAY -> AgentProviderKind.RUNWAY
        VideoProviderType.CUSTOM_REST -> AgentProviderKind.OPENAI_COMPATIBLE
        VideoProviderType.LOCAL_DEMO -> AgentProviderKind.LOCAL_BUILTIN
    }

    private fun toLegacyVideoProviderType(kind: AgentProviderKind): VideoProviderType = when (kind) {
        AgentProviderKind.SEEDANCE -> VideoProviderType.SEEDANCE
        AgentProviderKind.KLING -> VideoProviderType.KLING
        AgentProviderKind.MINIMAX_HAILUO -> VideoProviderType.HAILUO
        AgentProviderKind.DASHSCOPE_WANX -> VideoProviderType.WANX
        AgentProviderKind.RUNWAY -> VideoProviderType.RUNWAY
        AgentProviderKind.LOCAL_BUILTIN -> VideoProviderType.LOCAL_DEMO
        else -> VideoProviderType.CUSTOM_REST
    }

    private fun mapTtsProviderKind(type: TtsProviderType): AgentProviderKind = when (type) {
        TtsProviderType.LOCAL_SYNTH_TTS -> AgentProviderKind.LOCAL_BUILTIN
        TtsProviderType.DASHSCOPE_COSYVOICE -> AgentProviderKind.DASHSCOPE_WANX
        TtsProviderType.MINIMAX_TTS -> AgentProviderKind.MINIMAX_HAILUO
        TtsProviderType.OPENAI_COMPAT_TTS,
        TtsProviderType.FISH_SPEECH -> AgentProviderKind.CLOUD_TTS
    }

    private fun toLegacyTtsProviderType(kind: AgentProviderKind, baseUrl: String): TtsProviderType {
        val lowerUrl = baseUrl.lowercase()
        return when (kind) {
            AgentProviderKind.LOCAL_BUILTIN -> TtsProviderType.LOCAL_SYNTH_TTS
            AgentProviderKind.DASHSCOPE_WANX -> TtsProviderType.DASHSCOPE_COSYVOICE
            AgentProviderKind.MINIMAX_HAILUO -> TtsProviderType.MINIMAX_TTS
            else -> when {
                lowerUrl.contains("fish.audio") -> TtsProviderType.FISH_SPEECH
                lowerUrl.contains("dashscope") -> TtsProviderType.DASHSCOPE_COSYVOICE
                lowerUrl.contains("minimaxi") -> TtsProviderType.MINIMAX_TTS
                else -> TtsProviderType.OPENAI_COMPAT_TTS
            }
        }
    }

    companion object {
        const val REGISTRY_FILE_NAME = "agent_model_registry.json"
        private const val SECRETS_FILE_NAME = "agent_model_secrets.enc"

        const val ALIAS_DIRECTOR_KEY = "slot_director_api_key"
        const val ALIAS_SCRIPT_KEY = "slot_script_api_key"
        const val ALIAS_IMAGE_KEY = "slot_image_api_key"
        const val ALIAS_VIDEO_KEY = "slot_video_api_key"
        const val ALIAS_VOICE_KEY = "slot_voice_api_key"
        const val ALIAS_VISION_KEY = "slot_vision_api_key"
    }
}
