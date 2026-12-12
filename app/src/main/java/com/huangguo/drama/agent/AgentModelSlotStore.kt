package com.huangguo.drama.agent

import com.huangguo.drama.data.local.AndroidKeystoreCipher
import com.huangguo.drama.data.local.SecretCipher
import com.huangguo.drama.data.local.SecureConfigStore
import com.huangguo.drama.domain.model.ImageProviderType
import com.huangguo.drama.domain.model.LlmModelConfig
import com.huangguo.drama.domain.model.TtsProviderType
import com.huangguo.drama.domain.model.VideoProviderType
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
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
import java.io.FileOutputStream
import java.io.IOException
import java.net.URI
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

@Serializable
private data class PersistedAgentModelStore(
    val schemaVersion: Int = 1,
    val registry: AgentModelRegistryState = AgentModelRegistryState(),
    val approvalPolicy: AgentApprovalPolicy = AgentApprovalPolicy(),
    val clearedKeyAliases: Set<String> = emptySet()
)

/**
 * 6 槽位模型路由器与审批策略持久化存储：
 * - 非敏感模型配置与审批策略原子写入 `filesDir/agent_model_registry.json`（绝不写明文 API Key）。
 * - API Key 仅通过 [SecretCipher] 加密存储，并缓存在内存中减少重复加解密。
 * - 损坏的持久化文件自动备份为 `.corrupted.<ts>`，且密钥损坏时拒绝静默覆盖直至显式重置。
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
    private val costSyncMutex = Mutex()
    // Legacy governance is shared by all agent sessions. Do not overlap paid operations.
    internal val mediaOperationMutex = Mutex()
    private val registryFile: File = File(filesDir, REGISTRY_FILE_NAME)
    private val encryptedSecretsFile: File = File(filesDir, SECRETS_FILE_NAME)
    private val stringMapSerializer = MapSerializer(String.serializer(), String.serializer())

    @Volatile
    var registryCorrupted: Boolean = false
        private set

    @Volatile
    var secretsCorrupted: Boolean = false
        private set

    private val _secretsCorruptedState = MutableStateFlow(false)
    val secretsCorruptedState: StateFlow<Boolean> = _secretsCorruptedState.asStateFlow()

    @Volatile
    private var cachedSecrets: Map<String, String>? = null

    private val bootstrapDeferredRef = AtomicReference<CompletableDeferred<Unit>?>(null)

    /**
     * 记录由 [withBudgetHardStopBypassed] 激活的一次性预算放行重入计数。
     * 计数大于 0 期间，即使工具链路内部再次触发 [syncBackToLegacyConfig]，
     * 也不会将底层 `CostGovernanceConfig.hardStopEnabled` 重新写回 `true`，避免与 Agent 单次审批死锁。
     */
    private val activeBudgetBypassCount = AtomicInteger(0)

    private val initialStore: PersistedAgentModelStore = readPersistedStoreBlocking()
    private val initialSecrets: Map<String, String> = loadSecretsIntoCacheBlocking()

    /**
     * 记录用户显式清空过的 API Key alias（持久化在 [PersistedAgentModelStore.clearedKeyAliases] 中），
     * 防止 [syncBackToLegacyConfig] 将旧 [SecureConfigStore] 中的残留密钥重新回填。
     */
    private val explicitlyClearedAliases: MutableSet<String> = ConcurrentHashMap.newKeySet<String>().apply {
        addAll(initialStore.clearedKeyAliases.mapNotNull { it.trim().takeIf(String::isNotEmpty) })
    }

    private val _registryState = MutableStateFlow(initialStore.registry)
    val registryState: StateFlow<AgentModelRegistryState> = _registryState.asStateFlow()

    private val _approvalPolicyState = MutableStateFlow(initialStore.approvalPolicy.sanitized())
    val approvalPolicyState: StateFlow<AgentApprovalPolicy> = _approvalPolicyState.asStateFlow()

    private val _configuredKeyAliasesState = MutableStateFlow(extractConfiguredAliases(initialSecrets))
    val configuredKeyAliasesState: StateFlow<Set<String>> = _configuredKeyAliasesState.asStateFlow()

    /**
     * 标记启动阶段的旧配置迁移即将开始，确保 [awaitBootstrap] 在冷启动竞态下可靠等待。
     */
    fun markBootstrapPending() {
        bootstrapDeferredRef.compareAndSet(null, CompletableDeferred())
    }

    /**
     * 标记启动阶段旧配置迁移已结束（无论成功或跳过），释放所有等待协程。
     */
    fun completeBootstrap() {
        bootstrapDeferredRef.get()?.complete(Unit)
    }

    /**
     * 若启动阶段触发了旧配置迁移，则挂起等待其完成；未触发时立即返回。
     */
    suspend fun awaitBootstrap() {
        bootstrapDeferredRef.get()?.await()
    }

    fun loadRegistry(): AgentModelRegistryState {
        val loadedStore = readPersistedStoreBlocking()
        syncClearedAliasesInMemory(loadedStore.clearedKeyAliases)
        _registryState.value = loadedStore.registry
        return loadedStore.registry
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
                val cleanAlias = profile.apiKeyAlias.trim()
                val shouldTouchSecret = apiKey != null && cleanAlias.isNotEmpty()
                val updatedCleared = current.clearedKeyAliases.toMutableSet().apply {
                    if (shouldTouchSecret) {
                        if (apiKey.isNullOrBlank()) {
                            add(cleanAlias)
                        } else {
                            remove(cleanAlias)
                        }
                    }
                }

                val previousSecrets: Map<String, String>? = if (shouldTouchSecret) {
                    ensureSecretsNotCorrupted()
                    val loaded = cachedSecrets ?: loadSecretsIntoCacheBlocking()
                    ensureSecretsNotCorrupted()
                    loaded.toMap()
                } else {
                    null
                }

                var updatedSecretsSnapshot: Map<String, String>? = null
                if (shouldTouchSecret && previousSecrets != null) {
                    val nextSecrets = previousSecrets.toMutableMap()
                    if (apiKey.isNullOrBlank()) {
                        nextSecrets.remove(cleanAlias)
                    } else {
                        nextSecrets[cleanAlias] = apiKey.trim()
                    }
                    writeSecretsFileOnlyLocked(nextSecrets)
                    updatedSecretsSnapshot = nextSecrets.toMap()
                }

                try {
                    writePersistedStoreAtomically(
                        current.copy(
                            registry = updatedRegistry,
                            clearedKeyAliases = updatedCleared
                        )
                    )
                } catch (err: Throwable) {
                    if (shouldTouchSecret && previousSecrets != null) {
                        runCatching { writeSecretsFileOnlyLocked(previousSecrets) }
                    }
                    throw err
                }

                if (updatedSecretsSnapshot != null) {
                    cachedSecrets = updatedSecretsSnapshot
                    _configuredKeyAliasesState.value = extractConfiguredAliases(updatedSecretsSnapshot)
                }
                syncClearedAliasesInMemory(updatedCleared)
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

                val targetAlias = target?.apiKeyAlias?.trim().orEmpty()
                val aliasStillUsed = targetAlias.isNotEmpty() &&
                    remainingProfiles.any { it.apiKeyAlias.trim() == targetAlias }
                val shouldCleanSecret = targetAlias.isNotEmpty() && !aliasStillUsed && !secretsCorrupted
                val updatedCleared = current.clearedKeyAliases.toMutableSet().apply {
                    if (targetAlias.isNotEmpty() && !aliasStillUsed) {
                        add(targetAlias)
                    }
                }

                var previousSecrets: Map<String, String>? = null
                var updatedSecretsSnapshot: Map<String, String>? = null
                if (shouldCleanSecret) {
                    val loaded = cachedSecrets ?: loadSecretsIntoCacheBlocking()
                    if (!secretsCorrupted && targetAlias in loaded) {
                        previousSecrets = loaded.toMap()
                        val nextSecrets = loaded.toMutableMap().apply { remove(targetAlias) }
                        writeSecretsFileOnlyLocked(nextSecrets)
                        updatedSecretsSnapshot = nextSecrets.toMap()
                    }
                }

                try {
                    writePersistedStoreAtomically(
                        current.copy(
                            registry = updatedRegistry,
                            clearedKeyAliases = updatedCleared
                        )
                    )
                } catch (err: Throwable) {
                    if (previousSecrets != null) {
                        runCatching { writeSecretsFileOnlyLocked(previousSecrets) }
                    }
                    throw err
                }

                if (updatedSecretsSnapshot != null) {
                    cachedSecrets = updatedSecretsSnapshot
                    _configuredKeyAliasesState.value = extractConfiguredAliases(updatedSecretsSnapshot)
                }
                syncClearedAliasesInMemory(updatedCleared)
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
        val map = cachedSecrets ?: loadSecretsIntoCacheBlocking()
        return map[cleanAlias].orEmpty()
    }

    fun hasApiKey(alias: String): Boolean {
        val cleanAlias = alias.trim()
        if (cleanAlias.isEmpty()) return false
        return getApiKey(cleanAlias).isNotBlank()
    }

    fun isProfileConfigured(
        profile: AgentModelProfile,
        configuredAliases: Set<String> = configuredKeyAliasesState.value
    ): Boolean {
        if (!profile.requiresApiKey) return true
        val cleanAlias = profile.apiKeyAlias.trim()
        return cleanAlias.isNotEmpty() && cleanAlias in configuredAliases
    }

    suspend fun saveApiKey(apiKeyAlias: String, apiKey: String) {
        val cleanAlias = apiKeyAlias.trim()
        if (cleanAlias.isEmpty()) return
        ioMutex.withLock {
            withContext(Dispatchers.IO) {
                saveApiKeyLocked(cleanAlias, apiKey)
            }
        }
    }

    suspend fun clearApiKey(alias: String) {
        deleteApiKey(alias)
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
     * 当加密密钥文件损坏并被隔离备份后，用户显式确认重置密钥库，允许重新保存新密钥。
     */
    suspend fun resetCorruptedSecrets() {
        ioMutex.withLock {
            withContext(Dispatchers.IO) {
                if (encryptedSecretsFile.exists() && !encryptedSecretsFile.delete()) {
                    throw IOException("无法删除已损坏的加密密钥文件: ${encryptedSecretsFile.name}")
                }
                secretsCorrupted = false
                _secretsCorruptedState.value = false
                cachedSecrets = emptyMap()
                _configuredKeyAliasesState.value = emptySet()
            }
        }
    }

    /**
     * 首次启动时从旧版 [SecureConfigStore] 预填充 6 槽位配置，确保老用户已有 API Key 开箱即用。
     * 判空与写入均在 [ioMutex] 内完成，并通过 [CompletableDeferred] 消除冷启动竞态。
     *
     * 加固策略：
     * - 完整补齐 [ALIAS_VISION_KEY] 的迁移与检测（仅当 Vision 槽位与旧 LLM `baseUrl` 归一化一致时复用密钥，防止跨供应商串 Key）。
     * - 若持久化文件中已有自定义 `profiles` 但 `assignments` 为空，严禁覆盖或清空用户自定义 `profiles`，仅补全缺失的默认槽位映射。
     */
    suspend fun bootstrapFromLegacyConfig(
        secureConfigStore: SecureConfigStore,
        forceOverwrite: Boolean = false
    ): AgentModelRegistryState {
        markBootstrapPending()
        return try {
            ioMutex.withLock {
                val current = withContext(Dispatchers.IO) { readPersistedStoreBlocking() }
                syncClearedAliasesInMemory(current.clearedKeyAliases)

                if (!forceOverwrite && current.registry.profiles.isNotEmpty() && current.registry.assignments.isNotEmpty()) {
                    migrateVisionKeyIfEligibleLocked(
                        registry = current.registry,
                        clearedAliases = current.clearedKeyAliases,
                        secureConfigStore = secureConfigStore
                    )
                    _registryState.value = current.registry
                    _approvalPolicyState.value = current.approvalPolicy.sanitized()
                    return@withLock current.registry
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
                    providerKind = inferLlmProviderKind(llmCfg.baseUrl),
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
                    providerKind = inferLlmProviderKind(llmCfg.baseUrl),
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

                val visionProfile = buildDefaultVisionProfile(llmCfg.baseUrl, llmCfg.modelName)

                val defaultSlotProfiles = linkedMapOf(
                    AgentModelSlot.DIRECTOR to directorProfile,
                    AgentModelSlot.SCRIPT to scriptProfile,
                    AgentModelSlot.IMAGE to imageProfile,
                    AgentModelSlot.VIDEO to videoProfile,
                    AgentModelSlot.VOICE to voiceProfile,
                    AgentModelSlot.VISION to visionProfile
                )

                val preservingCustomProfiles = !forceOverwrite && current.registry.profiles.isNotEmpty()
                val bootstrappedState = if (preservingCustomProfiles) {
                    val existingIds = current.registry.profiles.map { it.id }.toSet()
                    val mergedProfiles = current.registry.profiles.toMutableList()
                    val mergedAssignments = current.registry.assignments.toMutableMap()
                    for ((slot, defaultProfile) in defaultSlotProfiles) {
                        val existingAssignedId = mergedAssignments[slot]?.trim().orEmpty()
                        val hasValidAssignment = existingAssignedId.isNotEmpty() &&
                            mergedProfiles.any { it.id == existingAssignedId }
                        if (!hasValidAssignment) {
                            if (defaultProfile.id !in existingIds) {
                                mergedProfiles.add(defaultProfile)
                            }
                            mergedAssignments[slot] = defaultProfile.id
                        }
                    }
                    AgentModelRegistryState(
                        profiles = mergedProfiles,
                        assignments = mergedAssignments
                    )
                } else {
                    AgentModelRegistryState(
                        profiles = defaultSlotProfiles.values.toList(),
                        assignments = defaultSlotProfiles.mapValues { (_, profile) -> profile.id }
                    )
                }

                withContext(Dispatchers.IO) {
                    val updatedPolicy = if (costCfg.projectBudgetCapCny > 0.0 && current.registry.profiles.isEmpty()) {
                        current.approvalPolicy.copy(budgetCapCny = costCfg.projectBudgetCapCny).sanitized()
                    } else {
                        current.approvalPolicy.sanitized()
                    }
                    val activeVisionProfile = bootstrappedState.profileFor(AgentModelSlot.VISION) ?: visionProfile
                    val canMigrateVisionFromLlm = llmCfg.apiKey.isNotBlank() &&
                        activeVisionProfile.requiresApiKey &&
                        normalizeBaseUrl(activeVisionProfile.baseUrl).isNotEmpty() &&
                        normalizeBaseUrl(activeVisionProfile.baseUrl) == normalizeBaseUrl(llmCfg.baseUrl)

                    val keysToMigrate = linkedMapOf<String, String>()
                    if (!secretsCorrupted) {
                        val existingSecrets = cachedSecrets ?: loadSecretsIntoCacheBlocking()
                        if (!secretsCorrupted) {
                            fun maybeQueueMigration(alias: String, legacyKey: String) {
                                if (legacyKey.isBlank()) return
                                if (!forceOverwrite && alias in current.clearedKeyAliases) return
                                if (preservingCustomProfiles && existingSecrets[alias].orEmpty().isNotBlank()) return
                                keysToMigrate[alias] = legacyKey.trim()
                            }

                            maybeQueueMigration(ALIAS_DIRECTOR_KEY, llmCfg.apiKey)
                            maybeQueueMigration(ALIAS_SCRIPT_KEY, llmCfg.apiKey)
                            maybeQueueMigration(ALIAS_IMAGE_KEY, imageCfg.apiKey)
                            maybeQueueMigration(ALIAS_VIDEO_KEY, videoCfg.apiKey)
                            maybeQueueMigration(ALIAS_VOICE_KEY, ttsCfg.apiKey)
                            if (canMigrateVisionFromLlm) {
                                val visionAlias = activeVisionProfile.apiKeyAlias.trim().ifBlank { ALIAS_VISION_KEY }
                                maybeQueueMigration(visionAlias, llmCfg.apiKey)
                            }
                        }
                    }

                    val updatedCleared = current.clearedKeyAliases.toMutableSet().apply {
                        removeAll(keysToMigrate.keys)
                    }

                    var previousSecrets: Map<String, String>? = null
                    var updatedSecretsSnapshot: Map<String, String>? = null
                    if (keysToMigrate.isNotEmpty() && !secretsCorrupted) {
                        val existingSecrets = (cachedSecrets ?: loadSecretsIntoCacheBlocking()).toMap()
                        if (!secretsCorrupted) {
                            previousSecrets = existingSecrets
                            val mergedSecrets = existingSecrets.toMutableMap().apply {
                                putAll(keysToMigrate)
                            }
                            writeSecretsFileOnlyLocked(mergedSecrets)
                            updatedSecretsSnapshot = mergedSecrets.toMap()
                        }
                    }

                    try {
                        writePersistedStoreAtomically(
                            current.copy(
                                registry = bootstrappedState,
                                approvalPolicy = updatedPolicy,
                                clearedKeyAliases = updatedCleared
                            )
                        )
                    } catch (err: Throwable) {
                        if (previousSecrets != null) {
                            runCatching { writeSecretsFileOnlyLocked(previousSecrets) }
                        }
                        throw err
                    }

                    if (updatedSecretsSnapshot != null) {
                        cachedSecrets = updatedSecretsSnapshot
                        _configuredKeyAliasesState.value = extractConfiguredAliases(updatedSecretsSnapshot)
                    }
                    syncClearedAliasesInMemory(updatedCleared)
                    _registryState.value = bootstrappedState
                    _approvalPolicyState.value = updatedPolicy
                }
                bootstrappedState
            }
        } finally {
            completeBootstrap()
        }
    }

    /**
     * 计算应同步到底层 [com.huangguo.drama.data.local.CostGovernanceConfig.hardStopEnabled] 的有效值。
     *
     * 策略说明：
     * - 当 Agent 侧关闭 `pauseOnBudgetLimit` 或 `budgetCapCny <= 0.0` 时，必须返回 `false` 允许放行，
     *   避免底层硬停与 Agent 审批策略冲突。
     * - 当处于一次性预算审批放行窗口（[bypassBudgetHardStop] 为 `true` 或正在 [withBudgetHardStopBypassed] 内执行）时，
     *   返回 `false` 以确保用户刚刚批准的单次超预算操作不会被底层 `DramaRepository` 硬熔断立即打回。
     */
    fun resolveLegacyHardStopEnabled(
        policy: AgentApprovalPolicy = _approvalPolicyState.value,
        bypassBudgetHardStop: Boolean = false
    ): Boolean {
        val safePolicy = policy.sanitized()
        if (!safePolicy.pauseOnBudgetLimit) return false
        if (safePolicy.budgetCapCny <= 0.0) return false
        if (bypassBudgetHardStop || activeBudgetBypassCount.get() > 0) return false
        return true
    }

    /**
     * 在 Agent 侧用户一次性审批通过预算超限后执行受保护代码块：
     * - 进入前临时关闭底层 `CostGovernanceConfig.hardStopEnabled`（保留 `projectBudgetCapCny` 供统计与展示），
     *   且在 [block] 执行期间即使内部再次触发 [syncBackToLegacyConfig] 也不会重新开启硬停；
     * - 退出后（无论成功或异常）自动按当前 [approvalPolicyState] 恢复底层预算治理同步。
     */
    suspend fun <T> withBudgetHardStopBypassed(
        secureConfigStore: SecureConfigStore,
        block: suspend () -> T
    ): T {
        activeBudgetBypassCount.incrementAndGet()
        try {
            syncCostGovernanceToLegacy(
                secureConfigStore = secureConfigStore,
                policy = _approvalPolicyState.value.sanitized(),
                bypassBudgetHardStop = true
            )
            return block()
        } finally {
            withContext(NonCancellable) {
                activeBudgetBypassCount.decrementAndGet()
                syncCostGovernanceToLegacy(
                    secureConfigStore = secureConfigStore,
                    policy = _approvalPolicyState.value.sanitized(),
                    bypassBudgetHardStop = false
                )
            }
        }
    }

    /**
     * 将当前 6 槽位模型配置同步回 [SecureConfigStore]，确保底层
     * `DramaRepository` / `LlmScriptGenerator` / `ImageGenerationService` / `VideoGenerationCoordinator` / `CloudTtsService`
     * 自动使用槽位指定的模型与密钥。
     */
    suspend fun syncBackToLegacyConfig(secureConfigStore: SecureConfigStore) {
        syncBackToLegacyConfig(secureConfigStore = secureConfigStore, bypassBudgetHardStop = false)
    }

    /**
     * 将当前 6 槽位模型配置与预算治理策略同步回 [SecureConfigStore]。
     *
     * 密钥隔离策略：
     * - 严禁盲目使用旧配置密钥回填新供应商或新 `baseUrl`。
     * - 仅当新旧配置的 `provider` 与归一化后的 `baseUrl` 完全一致，且用户未显式清空该 alias 时才保留旧密钥；
     *   否则当槽位密钥为空时必须明确写回 `""`。
     *
     * @param bypassBudgetHardStop 为 `true` 时强制将底层 `hardStopEnabled` 置为 `false`，用于一次性预算审批放行。
     */
    suspend fun syncBackToLegacyConfig(
        secureConfigStore: SecureConfigStore,
        bypassBudgetHardStop: Boolean
    ) {
        val registry = _registryState.value
        val policy = _approvalPolicyState.value.sanitized()

        val scriptProfile = registry.profileFor(AgentModelSlot.SCRIPT)
            ?: registry.profileFor(AgentModelSlot.DIRECTOR)
        if (scriptProfile != null) {
            val existingLlm = secureConfigStore.getLlmConfig()
            val targetBaseUrl = scriptProfile.baseUrl.trim().ifBlank { existingLlm.baseUrl.trim() }
            val existingProviderKind = inferLlmProviderKind(existingLlm.baseUrl)
            val resolvedKey = resolveLegacySyncApiKey(
                profile = scriptProfile,
                targetBaseUrl = targetBaseUrl,
                existingBaseUrl = existingLlm.baseUrl,
                providerMatches = scriptProfile.providerKind == existingProviderKind,
                existingApiKey = existingLlm.apiKey
            )
            secureConfigStore.saveLlmConfig(
                LlmModelConfig(
                    providerLabel = scriptProfile.name.ifBlank { existingLlm.providerLabel },
                    baseUrl = targetBaseUrl,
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
            val targetBaseUrl = imageProfile.baseUrl.trim().ifBlank { targetType.defaultBaseUrl }
            val existingBaseUrl = existingImg.baseUrl.trim().ifBlank { existingImg.providerType.defaultBaseUrl }
            val resolvedKey = if (targetType == ImageProviderType.LOCAL_KEYFRAME) {
                ""
            } else {
                resolveLegacySyncApiKey(
                    profile = imageProfile,
                    targetBaseUrl = targetBaseUrl,
                    existingBaseUrl = existingBaseUrl,
                    providerMatches = existingImg.providerType == targetType,
                    existingApiKey = existingImg.apiKey
                )
            }
            secureConfigStore.saveImageConfig(
                existingImg.copy(
                    providerType = targetType,
                    baseUrl = targetBaseUrl,
                    modelName = imageProfile.modelName.ifBlank { targetType.defaultModel },
                    apiKey = resolvedKey
                )
            )
        }

        val videoProfile = registry.profileFor(AgentModelSlot.VIDEO)
        if (videoProfile != null) {
            val targetType = toLegacyVideoProviderType(videoProfile.providerKind)
            val existingVideo = secureConfigStore.getProviderConfig(targetType.id)
            val targetBaseUrl = videoProfile.baseUrl.trim().ifBlank { targetType.defaultBaseUrl }
            val existingBaseUrl = existingVideo.baseUrl.trim().ifBlank { existingVideo.providerType.defaultBaseUrl }
            val resolvedKey = if (targetType == VideoProviderType.LOCAL_DEMO) {
                ""
            } else {
                resolveLegacySyncApiKey(
                    profile = videoProfile,
                    targetBaseUrl = targetBaseUrl,
                    existingBaseUrl = existingBaseUrl,
                    providerMatches = existingVideo.providerType == targetType,
                    existingApiKey = existingVideo.apiKey
                )
            }
            secureConfigStore.saveProviderConfig(
                existingVideo.copy(
                    providerType = targetType,
                    enabled = true,
                    baseUrl = targetBaseUrl,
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
            val targetBaseUrl = voiceProfile.baseUrl.trim().ifBlank { targetType.defaultBaseUrl }
            val existingBaseUrl = existingTts.baseUrl.trim().ifBlank { existingTts.providerType.defaultBaseUrl }
            val resolvedKey = if (targetType == TtsProviderType.LOCAL_SYNTH_TTS) {
                ""
            } else {
                resolveLegacySyncApiKey(
                    profile = voiceProfile,
                    targetBaseUrl = targetBaseUrl,
                    existingBaseUrl = existingBaseUrl,
                    providerMatches = existingTts.providerType == targetType,
                    existingApiKey = existingTts.apiKey
                )
            }
            secureConfigStore.saveTtsConfig(
                existingTts.copy(
                    providerType = targetType,
                    baseUrl = targetBaseUrl,
                    modelName = voiceProfile.modelName.ifBlank { targetType.defaultModel },
                    apiKey = resolvedKey
                )
            )
        }

        syncCostGovernanceToLegacy(
            secureConfigStore = secureConfigStore,
            policy = policy,
            bypassBudgetHardStop = bypassBudgetHardStop
        )
    }

    private suspend fun syncCostGovernanceToLegacy(
        secureConfigStore: SecureConfigStore,
        policy: AgentApprovalPolicy,
        bypassBudgetHardStop: Boolean
    ) = costSyncMutex.withLock {
        val existingCost = secureConfigStore.getCostGovernanceConfig().sanitized()
        val desiredCap = policy.sanitized().budgetCapCny
        val desiredHardStop = resolveLegacyHardStopEnabled(
            policy = policy,
            bypassBudgetHardStop = bypassBudgetHardStop
        )
        if (existingCost.projectBudgetCapCny != desiredCap || existingCost.hardStopEnabled != desiredHardStop) {
            secureConfigStore.saveCostGovernanceConfig(
                existingCost.copy(
                    projectBudgetCapCny = desiredCap,
                    hardStopEnabled = desiredHardStop
                ).sanitized()
            )
        }
    }

    private fun resolveLegacySyncApiKey(
        profile: AgentModelProfile,
        targetBaseUrl: String,
        existingBaseUrl: String,
        providerMatches: Boolean,
        existingApiKey: String
    ): String {
        if (!profile.requiresApiKey) return ""
        val cleanAlias = profile.apiKeyAlias.trim()
        val slotKey = getApiKey(cleanAlias).trim()
        if (slotKey.isNotEmpty()) return slotKey
        if (cleanAlias.isNotEmpty() && cleanAlias in explicitlyClearedAliases) return ""
        if (!providerMatches) return ""
        val normalizedTarget = normalizeBaseUrl(targetBaseUrl)
        val normalizedExisting = normalizeBaseUrl(existingBaseUrl)
        if (normalizedTarget.isEmpty() || normalizedExisting.isEmpty()) return ""
        return if (normalizedTarget == normalizedExisting) existingApiKey else ""
    }

    private suspend fun migrateVisionKeyIfEligibleLocked(
        registry: AgentModelRegistryState,
        clearedAliases: Set<String>,
        secureConfigStore: SecureConfigStore
    ) {
        if (secretsCorrupted) return
        val visionProfile = registry.profileFor(AgentModelSlot.VISION) ?: return
        if (!visionProfile.requiresApiKey) return
        val visionAlias = visionProfile.apiKeyAlias.trim()
        if (visionAlias != ALIAS_VISION_KEY) return
        if (visionAlias in clearedAliases || visionAlias in explicitlyClearedAliases) return
        val existingSecrets = withContext(Dispatchers.IO) {
            cachedSecrets ?: loadSecretsIntoCacheBlocking()
        }
        if (secretsCorrupted || existingSecrets[visionAlias].orEmpty().isNotBlank()) return

        val llmCfg = secureConfigStore.getLlmConfig()
        if (llmCfg.apiKey.isBlank()) return
        val normalizedVisionBase = normalizeBaseUrl(visionProfile.baseUrl)
        val normalizedLlmBase = normalizeBaseUrl(llmCfg.baseUrl)
        if (normalizedVisionBase.isEmpty() || normalizedVisionBase != normalizedLlmBase) return

        withContext(Dispatchers.IO) {
            saveApiKeyLocked(ALIAS_VISION_KEY, llmCfg.apiKey)
        }
    }

    private fun normalizeBaseUrl(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return ""
        val normalized = runCatching {
            val uri = URI(trimmed)
            val scheme = uri.scheme?.lowercase(Locale.ROOT)
            val host = uri.host?.lowercase(Locale.ROOT)
            if (scheme.isNullOrBlank() || host.isNullOrBlank()) {
                trimmed.trimEnd('/').lowercase(Locale.ROOT)
            } else {
                val portPart = when {
                    uri.port <= 0 -> ""
                    scheme == "https" && uri.port == 443 -> ""
                    scheme == "http" && uri.port == 80 -> ""
                    else -> ":${uri.port}"
                }
                val pathPart = (uri.rawPath ?: "").trimEnd('/')
                "$scheme://$host$portPart$pathPart"
            }
        }.getOrElse {
            trimmed.trimEnd('/').lowercase(Locale.ROOT)
        }
        return normalized.trimEnd('/')
    }

    private fun buildDefaultVisionProfile(legacyLlmBaseUrl: String, legacyModel: String): AgentModelProfile {
        val cleanBase = legacyLlmBaseUrl.trim()
        val lower = cleanBase.lowercase(Locale.ROOT)
        val protocol = inferLlmProviderKind(cleanBase)
        val (providerKind, resolvedBaseUrl, resolvedModel) = when {
            lower.contains("deepseek") || cleanBase.isEmpty() -> Triple(
                AgentProviderKind.OPENAI_COMPATIBLE,
                "https://api.openai.com/v1",
                "gpt-4o-mini"
            )
            protocol == AgentProviderKind.ANTHROPIC -> Triple(
                protocol,
                cleanBase,
                legacyModel.trim().takeIf { it.startsWith("claude-", ignoreCase = true) } ?: "claude-sonnet-4-20250514"
            )
            protocol == AgentProviderKind.GEMINI -> Triple(
                protocol,
                cleanBase,
                "gemini-2.5-flash"
            )
            lower.contains("dashscope") -> Triple(
                AgentProviderKind.OPENAI_COMPATIBLE,
                cleanBase,
                "qwen-vl-max"
            )
            else -> Triple(
                AgentProviderKind.OPENAI_COMPATIBLE,
                cleanBase,
                "gpt-4o-mini"
            )
        }
        return AgentModelProfile(
            id = "profile_vision_default",
            name = "视觉质检模型 (Vision)",
            providerKind = providerKind,
            baseUrl = resolvedBaseUrl,
            modelName = resolvedModel,
            apiKeyAlias = ALIAS_VISION_KEY,
            maxConcurrency = 2,
            rpmLimit = 20,
            timeoutSec = 90,
            temperature = 0.1,
            maxTokens = 2048
        )
    }

    private fun readPersistedStoreBlocking(): PersistedAgentModelStore {
        if (!registryFile.exists() || !registryFile.isFile) {
            return PersistedAgentModelStore()
        }
        return try {
            val raw = registryFile.readText(Charsets.UTF_8).trim()
            if (raw.isEmpty()) {
                PersistedAgentModelStore()
            } else {
                json.decodeFromString(PersistedAgentModelStore.serializer(), raw)
            }
        } catch (_: Exception) {
            quarantineCorruptedFile(registryFile)
            registryCorrupted = true
            PersistedAgentModelStore()
        }
    }

    private fun writePersistedStoreAtomically(store: PersistedAgentModelStore) {
        filesDir.mkdirs()
        val encoded = json.encodeToString(PersistedAgentModelStore.serializer(), store)
        writeFileAtomically(registryFile, encoded)
    }

    private fun loadSecretsIntoCacheBlocking(): Map<String, String> {
        val loaded = readSecretsMapBlocking()
        cachedSecrets = loaded
        return loaded
    }

    private fun readSecretsMapBlocking(): Map<String, String> {
        if (!encryptedSecretsFile.exists() || !encryptedSecretsFile.isFile) {
            return emptyMap()
        }
        return try {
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
        } catch (_: Exception) {
            quarantineCorruptedFile(encryptedSecretsFile)
            secretsCorrupted = true
            _secretsCorruptedState.value = true
            emptyMap()
        }
    }

    private fun saveApiKeyLocked(alias: String, apiKey: String) {
        ensureSecretsNotCorrupted()
        val currentMap = cachedSecrets ?: loadSecretsIntoCacheBlocking()
        ensureSecretsNotCorrupted()
        val cleanAlias = alias.trim()
        if (cleanAlias.isEmpty()) return

        val previousSecrets = currentMap.toMap()
        val map = currentMap.toMutableMap()
        val isClearing = apiKey.isBlank()
        if (isClearing) {
            map.remove(cleanAlias)
        } else {
            map[cleanAlias] = apiKey.trim()
        }

        val snapshot = map.toMap()
        writeSecretsFileOnlyLocked(snapshot)

        val currentStore = readPersistedStoreBlocking()
        val updatedCleared = currentStore.clearedKeyAliases.toMutableSet().apply {
            if (isClearing) add(cleanAlias) else remove(cleanAlias)
        }
        if (updatedCleared != currentStore.clearedKeyAliases) {
            try {
                writePersistedStoreAtomically(currentStore.copy(clearedKeyAliases = updatedCleared))
            } catch (err: Throwable) {
                runCatching { writeSecretsFileOnlyLocked(previousSecrets) }
                throw err
            }
        }

        cachedSecrets = snapshot
        _configuredKeyAliasesState.value = extractConfiguredAliases(snapshot)
        syncClearedAliasesInMemory(updatedCleared)
    }

    private fun deleteApiKeyLocked(alias: String) {
        ensureSecretsNotCorrupted()
        val currentMap = cachedSecrets ?: loadSecretsIntoCacheBlocking()
        ensureSecretsNotCorrupted()
        val cleanAlias = alias.trim()
        if (cleanAlias.isEmpty()) return

        val previousSecrets = currentMap.toMap()
        val map = currentMap.toMutableMap()
        val removedFromSecrets = map.remove(cleanAlias) != null
        val snapshot = map.toMap()
        if (removedFromSecrets) {
            writeSecretsFileOnlyLocked(snapshot)
        }

        val currentStore = readPersistedStoreBlocking()
        val updatedCleared = currentStore.clearedKeyAliases.toMutableSet().apply {
            add(cleanAlias)
        }
        if (updatedCleared != currentStore.clearedKeyAliases) {
            try {
                writePersistedStoreAtomically(currentStore.copy(clearedKeyAliases = updatedCleared))
            } catch (err: Throwable) {
                if (removedFromSecrets) {
                    runCatching { writeSecretsFileOnlyLocked(previousSecrets) }
                }
                throw err
            }
        }

        if (removedFromSecrets) {
            cachedSecrets = snapshot
            _configuredKeyAliasesState.value = extractConfiguredAliases(snapshot)
        }
        syncClearedAliasesInMemory(updatedCleared)
    }

    private fun ensureSecretsNotCorrupted() {
        if (secretsCorrupted) {
            throw IllegalStateException(
                "加密密钥存储文件已损坏并已备份，为避免覆盖其它已有密钥已拒绝写入；请先调用 resetCorruptedSecrets() 显式重置后再保存。"
            )
        }
    }

    private fun writeSecretsFileOnlyLocked(map: Map<String, String>) {
        filesDir.mkdirs()
        val snapshot = map.toMap()
        if (snapshot.isEmpty()) {
            if (encryptedSecretsFile.exists() && !encryptedSecretsFile.delete()) {
                throw IOException("无法删除空密钥存储文件: ${encryptedSecretsFile.name}")
            }
        } else {
            val plain = json.encodeToString(stringMapSerializer, snapshot)
            val encrypted = cipher.encrypt(plain)
            writeFileAtomically(encryptedSecretsFile, encrypted)
        }
    }

    private fun syncClearedAliasesInMemory(persistedCleared: Set<String>) {
        explicitlyClearedAliases.clear()
        persistedCleared.forEach { alias ->
            val trimmed = alias.trim()
            if (trimmed.isNotEmpty()) {
                explicitlyClearedAliases.add(trimmed)
            }
        }
    }

    private fun extractConfiguredAliases(map: Map<String, String>): Set<String> =
        map.entries
            .filter { (k, v) -> k.isNotBlank() && v.isNotBlank() }
            .map { (k, _) -> k.trim() }
            .toSet()

    private fun quarantineCorruptedFile(file: File) {
        runCatching {
            if (!file.exists()) return
            val parent = file.parentFile ?: filesDir
            val backup = File(parent, "${file.name}.corrupted.${System.currentTimeMillis()}")
            try {
                Files.move(
                    file.toPath(),
                    backup.toPath(),
                    StandardCopyOption.REPLACE_EXISTING
                )
            } catch (_: Exception) {
                file.copyTo(backup, overwrite = true)
                file.delete()
            }
        }
    }

    private fun writeFileAtomically(target: File, content: String) {
        val parent = target.parentFile ?: filesDir
        if (!parent.exists() && !parent.mkdirs() && !parent.exists()) {
            throw IOException("无法创建持久化目录: ${parent.absolutePath}")
        }
        val tmp = File(parent, "${target.name}.tmp")
        try {
            FileOutputStream(tmp).use { fos ->
                fos.write(content.toByteArray(Charsets.UTF_8))
                fos.flush()
                runCatching { fos.fd.sync() }
            }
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
        } catch (err: Throwable) {
            runCatching { if (tmp.exists()) tmp.delete() }
            throw err
        }
    }

    private fun inferLlmProviderKind(baseUrl: String): AgentProviderKind {
        // Compatible gateways can serve both Claude and Gemini through chat/completions.
        val uri = runCatching { URI(baseUrl.trim()) }.getOrNull()
        val host = uri?.host?.lowercase(Locale.ROOT)
        val path = uri?.path.orEmpty().trimEnd('/').lowercase(Locale.ROOT)
        return when {
            path.endsWith("/openai") || path.endsWith("/chat/completions") -> AgentProviderKind.OPENAI_COMPATIBLE
            host == "generativelanguage.googleapis.com" -> AgentProviderKind.GEMINI
            host == "api.anthropic.com" || path.endsWith("/v1/messages") -> AgentProviderKind.ANTHROPIC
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
        val lowerUrl = baseUrl.lowercase(Locale.ROOT)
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
        const val SECRETS_FILE_NAME = "agent_model_secrets.enc"

        const val ALIAS_DIRECTOR_KEY = "slot_director_api_key"
        const val ALIAS_SCRIPT_KEY = "slot_script_api_key"
        const val ALIAS_IMAGE_KEY = "slot_image_api_key"
        const val ALIAS_VIDEO_KEY = "slot_video_api_key"
        const val ALIAS_VOICE_KEY = "slot_voice_api_key"
        const val ALIAS_VISION_KEY = "slot_vision_api_key"
    }
}
