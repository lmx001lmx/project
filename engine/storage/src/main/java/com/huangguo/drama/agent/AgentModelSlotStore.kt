package com.huangguo.drama.agent

import com.huangguo.drama.data.local.AndroidKeystoreCipher
import com.huangguo.drama.data.local.SecretCipher
import com.huangguo.drama.data.local.SecureConfigStore
import com.huangguo.drama.domain.model.ImageModelConfig
import com.huangguo.drama.domain.model.ImageModelFamily
import com.huangguo.drama.domain.model.ModelTimeout
import com.huangguo.drama.domain.model.ImageProviderType
import com.huangguo.drama.domain.model.LlmModelConfig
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
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicReference

@Serializable
class AgentConfigBackup(
    val registry: AgentModelRegistryState,
    val approvalPolicy: AgentApprovalPolicy,
    val clearedKeyAliases: Set<String>,
    val secrets: Map<String, String>
) {
    fun validate() {
        registry.requireValidBindings()
        registry.requireConsistentConnections()
        require(secrets.none { (alias, value) -> alias.isBlank() || value.isBlank() || alias in clearedKeyAliases }) {
            "Agent 密钥备份与清除记录冲突"
        }
        require(approvalPolicy.budgetCapCny.isFinite() && approvalPolicy.budgetCapCny >= 0.0) {
            "备份中的旧版费用配置无效"
        }
    }
}

private fun AgentModelRegistryState.requireConsistentConnections(previous: AgentModelRegistryState? = null) {
    val owners = (previous?.profiles.orEmpty() + profiles).filter { it.apiKeyAlias.isNotBlank() }
        .groupBy { it.apiKeyAlias.trim() }
    require(owners.values.all { group ->
        group.all { it.sameConnection(group.first().providerKind, group.first().baseUrl) }
    }) { "连接已变化，请使用独立密钥别名" }
}

@Serializable
private data class PersistedAgentModelStore(
    val schemaVersion: Int = 1,
    val registry: AgentModelRegistryState = AgentModelRegistryState(),
    val approvalPolicy: AgentApprovalPolicy = AgentApprovalPolicy(),
    val clearedKeyAliases: Set<String> = emptySet(),
    val usesIdleTimeout: Boolean = false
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
    },
    deferInitialRead: Boolean = false
) {
    private val ioMutex = Mutex()
    private val fileReadLock = Any()
    // Legacy governance is shared by all agent sessions. Do not overlap paid operations.
    val mediaOperationMutex = Mutex()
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

    private val secretsLock = Any()

    @Volatile
    private var cachedSecrets: Map<String, String>? = null

    private val bootstrapDeferredRef = AtomicReference<CompletableDeferred<Unit>?>(null)

    private val initialStore = if (deferInitialRead) PersistedAgentModelStore() else readPersistedStoreBlocking()
    private val initialSecrets = if (deferInitialRead) emptyMap() else loadSecretsIntoCacheBlocking()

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

    suspend fun encryptedBackupSnapshot(): AgentConfigBackup {
        awaitBootstrap()
        return ioMutex.withLock {
            synchronized(secretsLock) {
                ensureSecretsNotCorrupted()
                check(!registryCorrupted) { "Agent 配置损坏，无法导出完整备份" }
                AgentConfigBackup(
                    registryState.value, approvalPolicyState.value, explicitlyClearedAliases.toSet(),
                    cachedSecrets.orEmpty().toMap()
                ).also { it.validate() }
            }
        }
    }

    /** Stage agent files before the single DataStore edit; publish state only after both succeed. */
    suspend fun restoreEncryptedBackup(backup: AgentConfigBackup, commitWorkbench: suspend () -> Unit) {
        backup.validate()
        awaitBootstrap()
        ioMutex.withLock {
            withContext(Dispatchers.IO + NonCancellable) {
                val previousRegistry = registryFile.takeIf { it.isFile }?.readText()
                val previousSecrets = synchronized(secretsLock) {
                    encryptedSecretsFile.takeIf { it.isFile }?.readText()
                }
                val restored = PersistedAgentModelStore(2, backup.registry, backup.approvalPolicy.sanitized(), backup.clearedKeyAliases)
                fun rollback(file: File, text: String?) {
                    if (text == null) check(!file.exists() || file.delete()) else writeFileAtomically(file, text)
                }
                try {
                    synchronized(secretsLock) {
                        writeSecretsFileOnlyLocked(backup.secrets)
                    }
                    writePersistedStoreAtomically(restored)
                    commitWorkbench()
                } catch (error: Throwable) {
                    runCatching {
                        synchronized(secretsLock) { rollback(encryptedSecretsFile, previousSecrets) }
                    }.onFailure { error.addSuppressed(it) }
                    runCatching { rollback(registryFile, previousRegistry) }.onFailure { error.addSuppressed(it) }
                    throw error
                }
                synchronized(secretsLock) {
                    cachedSecrets = backup.secrets.toMap()
                    secretsCorrupted = false
                    _secretsCorruptedState.value = false
                    _configuredKeyAliasesState.value = extractConfiguredAliases(backup.secrets)
                }
                syncClearedAliasesInMemory(backup.clearedKeyAliases)
                registryCorrupted = false
                _approvalPolicyState.value = restored.approvalPolicy
                _registryState.value = restored.registry
            }
        }
    }

    fun loadRegistry(): AgentModelRegistryState = synchronized(fileReadLock) {
        val loadedStore = readPersistedStoreBlocking()
        syncClearedAliasesInMemory(loadedStore.clearedKeyAliases)
        _registryState.value = loadedStore.registry
        loadedStore.registry
    }

    fun loadApprovalPolicy(): AgentApprovalPolicy = synchronized(fileReadLock) {
        val loaded = readPersistedStoreBlocking().approvalPolicy.sanitized()
        _approvalPolicyState.value = loaded
        loaded
    }

    suspend fun saveRegistry(state: AgentModelRegistryState) {
        ioMutex.withLock {
            withContext(Dispatchers.IO) {
                val current = readPersistedStoreBlocking()
                state.requireValidBindings()
                state.requireConsistentConnections(current.registry)
                persistProfilesLocked(current, state)
            }
        }
    }

    suspend fun saveApprovalPolicy(policy: AgentApprovalPolicy) {
        val safePolicy = policy.sanitized()
        ioMutex.withLock {
            withContext(Dispatchers.IO) {
                val current = readPersistedStoreBlocking()
                val updated = current.copy(approvalPolicy = safePolicy)
                synchronized(fileReadLock) {
                    writePersistedStoreAtomically(updated)
                    _approvalPolicyState.value = safePolicy
                }
            }
        }
    }

    /** Save the new connection and its bindings together, retaining all existing profiles. */
    suspend fun setupDirector(preset: AgentProviderPreset, key: String, includeScript: Boolean) {
        require(preset in AgentProviderCatalog.PRESETS && key.isNotBlank() && '\n' !in key && '\r' !in key)
        val profile = AgentProviderCatalog.buildTemplateProfileFromPreset(preset)
        awaitBootstrap()
        ioMutex.withLock {
            withContext(Dispatchers.IO) {
                val current = readPersistedStoreBlocking()
                check(!registryCorrupted)
                val assignments = current.registry.assignments.toMutableMap()
                assignments[AgentModelSlot.DIRECTOR] = profile.id
                if (includeScript) assignments[AgentModelSlot.SCRIPT] = profile.id
                val registry = current.registry.copy(
                    profiles = current.registry.profiles + profile,
                    assignments = assignments
                )
                registry.requireValidBindings()
                persistProfilesLocked(current, registry, profile.apiKeyAlias, key)
            }
        }
    }

    suspend fun updateDirectorThinking(enabled: Boolean, effort: AgentThinkingEffort) {
        ioMutex.withLock {
            withContext(Dispatchers.IO) {
                val current = readPersistedStoreBlocking()
                val profile = current.registry.profileFor(AgentModelSlot.DIRECTOR) ?: error("尚未绑定导演模型")
                val registry = current.registry.copy(profiles = current.registry.profiles.map {
                    if (it.id == profile.id) it.copy(thinkingEnabled = enabled, thinkingEffort = effort) else it
                })
                persistProfilesLocked(current, registry, profile.apiKeyAlias.trim(), null)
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
                val cleanAlias = profile.apiKeyAlias.trim()
                require(cleanAlias.isEmpty() || mutableProfiles.none {
                    it.apiKeyAlias.trim() == cleanAlias && !it.sameConnection(profile.providerKind, profile.baseUrl)
                }) { "连接已变化，请使用独立密钥别名" }
                if (idx >= 0) {
                    mutableProfiles[idx] = profile
                } else {
                    mutableProfiles.add(profile)
                }
                val updatedRegistry = current.registry.copy(profiles = mutableProfiles)
                updatedRegistry.requireValidBindings()
                persistProfilesLocked(current, updatedRegistry, cleanAlias, apiKey)
                updatedRegistry
            }
        }
    }

    private fun persistProfilesLocked(
        current: PersistedAgentModelStore,
        registry: AgentModelRegistryState,
        alias: String = "",
        apiKey: String? = null
    ) {
        val retained = registry.profiles.mapTo(hashSetOf()) { it.apiKeyAlias.trim() }
        val retired = current.registry.profiles.map { it.apiKeyAlias.trim() }.filter { it.isNotEmpty() && it !in retained }
        val cleared = current.clearedKeyAliases.toMutableSet().apply { addAll(retired) }
        val edit = apiKey != null && alias.isNotBlank()
        val previous = if (edit || retired.isNotEmpty()) {
            synchronized(secretsLock) {
                ensureSecretsNotCorrupted()
                (cachedSecrets ?: loadSecretsIntoCacheBlocking()).also { ensureSecretsNotCorrupted() }
            }
        } else null
        val next = previous?.toMutableMap()?.apply {
            keys.removeAll(retired.toSet())
            if (edit) {
                if (apiKey.isNullOrBlank()) {
                    remove(alias)
                    cleared.add(alias)
                } else {
                    put(alias, apiKey.trim())
                    cleared.remove(alias)
                }
            }
        }
        if (next != null) synchronized(secretsLock) { writeSecretsFileOnlyLocked(next) }
        synchronized(fileReadLock) {
            try {
                writePersistedStoreAtomically(current.copy(registry = registry, clearedKeyAliases = cleared))
            } catch (err: Throwable) {
                if (previous != null) runCatching { synchronized(secretsLock) { writeSecretsFileOnlyLocked(previous) } }
                throw err
            }
            synchronized(secretsLock) {
                if (next != null) {
                    cachedSecrets = next.toMap()
                    _configuredKeyAliasesState.value = extractConfiguredAliases(next)
                } else if (cachedSecrets != null) {
                    _configuredKeyAliasesState.value = extractConfiguredAliases(cachedSecrets.orEmpty())
                }
            }
            syncClearedAliasesInMemory(cleared)
            _registryState.value = registry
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
                val updatedCleared = current.clearedKeyAliases.toMutableSet().apply {
                    if (targetAlias.isNotEmpty() && !aliasStillUsed) {
                        add(targetAlias)
                    }
                }

                var previousSecrets: Map<String, String>? = null
                var updatedSecretsSnapshot: Map<String, String>? = null
                if (targetAlias.isNotEmpty() && !aliasStillUsed) {
                    synchronized(secretsLock) {
                        if (!secretsCorrupted) {
                            val loaded = cachedSecrets ?: loadSecretsIntoCacheBlocking()
                            if (!secretsCorrupted && targetAlias in loaded) {
                                previousSecrets = loaded.toMap()
                                val nextSecrets = loaded.toMutableMap().apply { remove(targetAlias) }
                                writeSecretsFileOnlyLocked(nextSecrets)
                                updatedSecretsSnapshot = nextSecrets.toMap()
                            }
                        }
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
                        runCatching { synchronized(secretsLock) { writeSecretsFileOnlyLocked(previousSecrets) } }
                    }
                    throw err
                }

                if (updatedSecretsSnapshot != null) {
                    synchronized(secretsLock) {
                        cachedSecrets = updatedSecretsSnapshot
                        _configuredKeyAliasesState.value = extractConfiguredAliases(updatedSecretsSnapshot)
                    }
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
                updatedRegistry.requireValidBindings()
                writePersistedStoreAtomically(current.copy(registry = updatedRegistry))
                _registryState.value = updatedRegistry
                updatedRegistry
            }
        }
    }

    suspend fun syncImageSlotMaxConcurrency(maxConcurrency: Int) {
        syncImageSlotGenerationSettings(maxConcurrency = maxConcurrency)
    }

    suspend fun syncImageSlotGenerationSettings(
        maxConcurrency: Int,
        maxConsecutiveFailures: Int? = null,
        image: ImageModelConfig? = null
    ) {
        val targetConcurrency = maxConcurrency.coerceIn(1, ImageModelConfig.MAX_CONCURRENCY_LIMIT)
        val targetFailureLimit = maxConsecutiveFailures?.coerceIn(1, ImageModelConfig.MAX_CONSECUTIVE_FAILURES_LIMIT)
        awaitBootstrap()
        ioMutex.withLock {
            withContext(Dispatchers.IO) {
                val current = readPersistedStoreBlocking()
                if (registryCorrupted) return@withContext
                val targetIds = listOf(AgentModelSlot.IMAGE, AgentModelSlot.IMAGE_FALLBACK)
                    .mapNotNull { slot -> current.registry.assignments[slot]?.trim()?.takeIf { it.isNotEmpty() } }
                    .distinct()
                if (targetIds.isEmpty()) return@withContext
                val updatedProfiles = current.registry.profiles.toMutableList()
                var changed = false
                for (assignedId in targetIds) {
                    val idx = updatedProfiles.indexOfFirst { it.id == assignedId }
                    if (idx < 0) continue
                    val existing = updatedProfiles[idx]
                    // Never copy a gateway choice to a different provider or model when the active slot changes.
                    val route = image?.takeIf {
                        it.providerType == ImageProviderType.OPENAI_COMPAT && existing.providerKind == AgentProviderKind.OPENAI_COMPATIBLE &&
                            existing.sameConnection(existing.providerKind, it.baseUrl) && existing.modelName.trim() == it.modelName.trim()
                    }
                    val updated = existing.copy(
                        imageMagpieMode = route?.magpieMode ?: existing.imageMagpieMode,
                        imageModelFamily = route?.modelFamily ?: existing.imageModelFamily,
                        imageUseEditsDirectUpload = route?.useEditsDirectUpload ?: existing.imageUseEditsDirectUpload,
                        imageUseImageArray = route?.useImageArray ?: existing.imageUseImageArray,
                        imageMaxReferenceImages = route?.effectiveReferenceLimit() ?: existing.imageMaxReferenceImages,
                        imageSize = route?.size ?: existing.imageSize,
                        imageQuality = route?.quality?.takeIf { it.isNotBlank() } ?: existing.imageQuality,
                        imageOutputFormat = route?.outputFormat?.takeIf { it.isNotBlank() } ?: existing.imageOutputFormat,
                        imageInputFidelity = route?.inputFidelity?.takeIf { it.isNotBlank() } ?: existing.imageInputFidelity,
                        maxRetries = route?.effectiveMaxRetries() ?: existing.maxRetries,
                        maxConcurrency = targetConcurrency,
                        maxConsecutiveFailures = targetFailureLimit ?: existing.maxConsecutiveFailures
                    )
                    if (existing != updated) {
                        updatedProfiles[idx] = updated
                        changed = true
                    }
                }
                if (!changed) return@withContext
                val updatedRegistry = current.registry.copy(profiles = updatedProfiles)
                synchronized(fileReadLock) {
                    writePersistedStoreAtomically(current.copy(registry = updatedRegistry))
                    _registryState.value = updatedRegistry
                }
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
        // Legacy registries may contain one alias bound to several different endpoints.
        val owners = _registryState.value.profiles.filter { it.apiKeyAlias.trim() == cleanAlias }
        if (owners.any { !it.sameConnection(owners.first().providerKind, owners.first().baseUrl) }) return ""
        val map = synchronized(secretsLock) {
            cachedSecrets ?: loadSecretsIntoCacheBlocking()
        }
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
        return profile.credentialsReady(configuredAliases)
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
                synchronized(secretsLock) {
                    check(cipher.resetKeyAlias()) { "无法创建恢复密钥，原密钥文件已保留" }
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

                _registryState.value = current.registry
                _approvalPolicyState.value = current.approvalPolicy.sanitized()
                _configuredKeyAliasesState.value = extractConfiguredAliases(withContext(Dispatchers.IO) {
                    synchronized(secretsLock) {
                        cachedSecrets ?: loadSecretsIntoCacheBlocking()
                    }
                })
                if (!forceOverwrite && current.schemaVersion >= 2) return@withLock current.registry
                if (!forceOverwrite && current.registry.profiles.isNotEmpty() && current.registry.assignments.isNotEmpty()) {
                    val registry = current.registry.withCompatibleAssignments()
                    migrateVisionKeyIfEligibleLocked(
                        registry = registry,
                        clearedAliases = current.clearedKeyAliases,
                        secureConfigStore = secureConfigStore
                    )
                    withContext(Dispatchers.IO) {
                        writePersistedStoreAtomically(current.copy(schemaVersion = 2, registry = registry))
                    }
                    _registryState.value = registry
                    _approvalPolicyState.value = current.approvalPolicy.sanitized()
                    return@withLock registry
                }

                val llmCfg = secureConfigStore.getLegacyLlmConfig()
                val imageCfg = secureConfigStore.getLegacyImageConfig()

                val directorProfile = AgentModelProfile(
                    id = "profile_director_default",
                    name = llmCfg.providerLabel.ifBlank { "总控导演模型" },
                    providerKind = inferLlmProviderKind(llmCfg.baseUrl, llmCfg.providerKindId),
                    baseUrl = llmCfg.baseUrl.ifBlank { "https://api.deepseek.com/v1" },
                    modelName = llmCfg.modelName.ifBlank { "deepseek-chat" },
                    apiKeyAlias = ALIAS_DIRECTOR_KEY,
                    maxConcurrency = 2,
                    rpmLimit = 30,
                    timeoutSec = ModelTimeout.DEFAULT_SECONDS,
                    temperature = 0.2,
                    maxTokens = 8192
                )

                val scriptProfile = AgentModelProfile(
                    id = "profile_script_default",
                    name = llmCfg.providerLabel.ifBlank { "编剧改编模型" },
                    providerKind = inferLlmProviderKind(llmCfg.baseUrl, llmCfg.providerKindId),
                    baseUrl = llmCfg.baseUrl.ifBlank { "https://api.deepseek.com/v1" },
                    modelName = llmCfg.modelName.ifBlank { "deepseek-chat" },
                    apiKeyAlias = ALIAS_SCRIPT_KEY,
                    maxConcurrency = 2,
                    rpmLimit = 30,
                    timeoutSec = ModelTimeout.DEFAULT_SECONDS,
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
                    imageMagpieMode = imageCfg.usesMagpie(),
                    imageModelFamily = imageCfg.modelFamily,
                    imageUseEditsDirectUpload = imageCfg.useEditsDirectUpload,
                    imageUseImageArray = imageCfg.useImageArray,
                    imageMaxReferenceImages = imageCfg.maxReferenceImages,
                    imageSize = imageCfg.size,
                    imageQuality = imageCfg.quality.ifBlank { null },
                    imageOutputFormat = imageCfg.outputFormat.ifBlank { null },
                    imageInputFidelity = imageCfg.inputFidelity.ifBlank { null },
                    maxRetries = imageCfg.effectiveMaxRetries(),
                    maxConcurrency = imageCfg.effectiveMaxConcurrency(),
                    maxConsecutiveFailures = imageCfg.effectiveMaxConsecutiveFailures(),
                    rpmLimit = 20,
                    timeoutSec = ModelTimeout.DEFAULT_SECONDS
                )

                val visionProfile = buildDefaultVisionProfile(llmCfg.baseUrl, llmCfg.modelName)

                val defaultSlotProfiles = linkedMapOf(
                    AgentModelSlot.DIRECTOR to directorProfile,
                    AgentModelSlot.SCRIPT to scriptProfile,
                    AgentModelSlot.IMAGE to imageProfile,
                    AgentModelSlot.VISION to visionProfile
                )

                val preservingCustomProfiles = !forceOverwrite && current.registry.profiles.isNotEmpty()
                val merged = if (preservingCustomProfiles) {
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

                val bootstrappedState = merged.withCompatibleAssignments()
                withContext(Dispatchers.IO) {
                    val updatedPolicy = current.approvalPolicy.sanitized()
                    val activeVisionProfile = bootstrappedState.profileFor(AgentModelSlot.VISION) ?: visionProfile
                    val canMigrateVisionFromLlm = llmCfg.apiKey.isNotBlank() &&
                        activeVisionProfile.requiresApiKey &&
                        normalizeBaseUrl(activeVisionProfile.baseUrl).isNotEmpty() &&
                        normalizeBaseUrl(activeVisionProfile.baseUrl) == normalizeBaseUrl(llmCfg.baseUrl)

                    val keysToMigrate = linkedMapOf<String, String>()
                    synchronized(secretsLock) {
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
                                if (canMigrateVisionFromLlm) {
                                    val visionAlias = activeVisionProfile.apiKeyAlias.trim().ifBlank { ALIAS_VISION_KEY }
                                    maybeQueueMigration(visionAlias, llmCfg.apiKey)
                                }
                            }
                        }
                    }

                    val updatedCleared = current.clearedKeyAliases.toMutableSet().apply {
                        removeAll(keysToMigrate.keys)
                    }

                    var previousSecrets: Map<String, String>? = null
                    var updatedSecretsSnapshot: Map<String, String>? = null
                    if (keysToMigrate.isNotEmpty()) {
                        synchronized(secretsLock) {
                            if (!secretsCorrupted) {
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
                        }
                    }

                    try {
                        writePersistedStoreAtomically(
                            current.copy(
                                schemaVersion = 2,
                                registry = bootstrappedState,
                                approvalPolicy = updatedPolicy,
                                clearedKeyAliases = updatedCleared
                            )
                        )
                    } catch (err: Throwable) {
                        if (previousSecrets != null) {
                            runCatching { synchronized(secretsLock) { writeSecretsFileOnlyLocked(previousSecrets) } }
                        }
                        throw err
                    }

                    if (updatedSecretsSnapshot != null) {
                        synchronized(secretsLock) {
                            cachedSecrets = updatedSecretsSnapshot
                            _configuredKeyAliasesState.value = extractConfiguredAliases(updatedSecretsSnapshot)
                        }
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

    /** Explicit export only. Normal tool execution must never persist its overrides. */
    suspend fun syncBackToLegacyConfig(secureConfigStore: SecureConfigStore) {
        val config = executionConfig(secureConfigStore, inheritMatchingKeys = true)
        config.script?.let { secureConfigStore.saveLlmConfig(it) }
        config.image?.let { secureConfigStore.saveImageConfig(it, syncToAgentSlots = false) }
    }

    suspend fun <T> withExecutionConfig(secureConfigStore: SecureConfigStore, block: suspend () -> T): T {
        awaitBootstrap()
        val config = executionConfig(secureConfigStore, inheritMatchingKeys = false)
        return withContext(config) { block() }
    }

    /**
     * Atomically resolves the SCRIPT slot (falling back to DIRECTOR if SCRIPT is unbound) under
     * ioMutex so thinking settings apply without TOCTOU races or crashing legacy setups.
     */
    suspend fun <T> withScriptExecutionConfig(secureConfigStore: SecureConfigStore, block: suspend () -> T): T {
        awaitBootstrap()
        val config = ioMutex.withLock {
            val registry = _registryState.value.withCompatibleAssignments()
            val scriptProfile = registry.profileFor(AgentModelSlot.SCRIPT)
                ?: registry.profileFor(AgentModelSlot.DIRECTOR)?.takeIf { it.supportsSlot(AgentModelSlot.SCRIPT) }
                ?: return@withLock null
            val existingLlm = secureConfigStore.getLegacyLlmConfig()
            val targetBaseUrl = scriptProfile.baseUrl.trim().ifBlank { existingLlm.baseUrl.trim() }
            if (targetBaseUrl.isBlank()) return@withLock null
            val existingProviderKind = inferLlmProviderKind(existingLlm.baseUrl, existingLlm.providerKindId)
            val resolvedKey = resolveLegacySyncApiKey(
                profile = scriptProfile,
                targetBaseUrl = targetBaseUrl,
                existingBaseUrl = existingLlm.baseUrl,
                providerMatches = scriptProfile.providerKind == existingProviderKind,
                existingApiKey = ""
            )
            val script = LlmModelConfig(
                providerLabel = scriptProfile.name.ifBlank { existingLlm.providerLabel },
                baseUrl = targetBaseUrl,
                modelName = scriptProfile.modelName.ifBlank { existingLlm.modelName },
                apiKey = resolvedKey,
                temperature = scriptProfile.temperature.toFloat().coerceIn(0f, 1.5f),
                providerKindId = scriptProfile.providerKind.name,
                timeoutSec = scriptProfile.timeoutSec
            )
            AgentExecutionConfig(script, image = null, scriptProfile = scriptProfile)
        }
        return if (config != null) withContext(config) { block() } else block()
    }

    private suspend fun executionConfig(
        secureConfigStore: SecureConfigStore,
        inheritMatchingKeys: Boolean
    ): AgentExecutionConfig = ioMutex.withLock {
        val registry = _registryState.value.withCompatibleAssignments()
        val scriptProfile = registry.profileFor(AgentModelSlot.SCRIPT)
            ?: registry.profileFor(AgentModelSlot.DIRECTOR)?.takeIf { it.supportsSlot(AgentModelSlot.SCRIPT) }
        val script = scriptProfile?.let {
            val existingLlm = secureConfigStore.getLegacyLlmConfig()
            val targetBaseUrl = scriptProfile.baseUrl.trim().ifBlank { existingLlm.baseUrl.trim() }
            val existingProviderKind = inferLlmProviderKind(existingLlm.baseUrl, existingLlm.providerKindId)
            val resolvedKey = resolveLegacySyncApiKey(
                profile = scriptProfile,
                targetBaseUrl = targetBaseUrl,
                existingBaseUrl = existingLlm.baseUrl,
                providerMatches = scriptProfile.providerKind == existingProviderKind,
                existingApiKey = if (inheritMatchingKeys) existingLlm.apiKey else ""
            )
            LlmModelConfig(
                providerLabel = scriptProfile.name.ifBlank { existingLlm.providerLabel },
                baseUrl = targetBaseUrl,
                modelName = scriptProfile.modelName.ifBlank { existingLlm.modelName },
                apiKey = resolvedKey,
                temperature = scriptProfile.temperature.toFloat().coerceIn(0f, 1.5f),
                providerKindId = scriptProfile.providerKind.name,
                timeoutSec = scriptProfile.timeoutSec
            )
        }

        val imageProfile = registry.profileFor(AgentModelSlot.IMAGE)
        val image = imageProfile?.let {
            val existingImg = secureConfigStore.getLegacyImageConfig()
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
                    existingApiKey = if (inheritMatchingKeys) existingImg.apiKey else ""
                )
            }
            val magpie = targetType == ImageProviderType.OPENAI_COMPAT && imageProfile.imageMagpieMode
            val directUpload = magpie || (imageProfile.imageUseEditsDirectUpload ?: (existingImg.useEditsDirectUpload && !existingImg.magpieMode))
            val imageArray = imageProfile.imageUseImageArray ?: existingImg.useImageArray
            val maxRefs = (imageProfile.imageMaxReferenceImages ?: existingImg.maxReferenceImages)
                .coerceIn(0, ImageModelConfig.MAX_DIRECT_EDIT_REFERENCE_LIMIT)
            val mergedComfy = existingImg.comfyUi.copy(
                workflowJson = imageProfile.comfyUiWorkflowJson ?: existingImg.comfyUi.workflowJson,
                costPerCallCny = imageProfile.imageCostPerCallCny?.takeIf { it.isFinite() && it >= 0.0 }
                    ?: existingImg.comfyUi.costPerCallCny
            )
            val targetModelName = imageProfile.modelName.ifBlank { targetType.defaultModel }
            val targetFamily = if (targetType == ImageProviderType.OPENAI_COMPAT) imageProfile.imageModelFamily else ImageModelFamily.AUTO
            val omitGptDefaults = targetType == ImageProviderType.OPENAI_COMPAT &&
                com.huangguo.drama.domain.model.ImageModelCapabilityRegistry.isAgnesImage(targetModelName, targetFamily)
            existingImg.copy(
                providerType = targetType,
                baseUrl = targetBaseUrl,
                modelName = targetModelName,
                apiKey = resolvedKey,
                size = existingImg.sizeForProfile(imageProfile.imageSize, magpie, targetIsAgnes = omitGptDefaults),
                quality = imageProfile.imageQuality?.trim() ?: if (omitGptDefaults) "" else existingImg.quality,
                outputFormat = imageProfile.imageOutputFormat?.trim() ?: if (omitGptDefaults) "" else existingImg.outputFormat,
                inputFidelity = imageProfile.imageInputFidelity?.trim() ?: if (omitGptDefaults) "" else existingImg.inputFidelity,
                magpieMode = magpie,
                modelFamily = targetFamily,
                useImageArray = targetType == ImageProviderType.OPENAI_COMPAT && !directUpload && imageArray,
                useEditsDirectUpload = targetType == ImageProviderType.OPENAI_COMPAT && directUpload,
                maxReferenceImages = if (targetType == ImageProviderType.OPENAI_COMPAT) maxRefs.coerceIn(0, ImageModelConfig.MAX_DIRECT_EDIT_REFERENCE_LIMIT) else maxRefs.coerceIn(0, ImageModelConfig.DEFAULT_CLOUD_REFERENCE_LIMIT),
                comfyUi = mergedComfy,
                maxRetries = imageProfile.maxRetries?.coerceIn(0, ImageModelConfig.MAX_RETRIES_LIMIT)
                    ?: existingImg.effectiveMaxRetries(),
                maxConcurrency = imageProfile.maxConcurrency.coerceIn(1, ImageModelConfig.MAX_CONCURRENCY_LIMIT),
                rpmBucketKey = imageProfile.id.trim(),
                rpmLimit = imageProfile.rpmLimit,
                timeoutSec = imageProfile.timeoutSec,
                maxConsecutiveFailures = imageProfile.maxConsecutiveFailures
                    ?.coerceIn(1, ImageModelConfig.MAX_CONSECUTIVE_FAILURES_LIMIT)
                    ?: existingImg.effectiveMaxConsecutiveFailures()
            )
        }

        AgentExecutionConfig(script, image, scriptProfile)
    }

    private fun resolveLegacySyncApiKey(
        profile: AgentModelProfile,
        targetBaseUrl: String,
        existingBaseUrl: String,
        providerMatches: Boolean,
        existingApiKey: String
    ): String {
        if (!profile.requiresApiKey && profile.providerKind != AgentProviderKind.COMFYUI) return ""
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
        if (synchronized(secretsLock) { secretsCorrupted }) return
        val visionProfile = registry.profileFor(AgentModelSlot.VISION) ?: return
        if (!visionProfile.requiresApiKey) return
        val visionAlias = visionProfile.apiKeyAlias.trim()
        if (visionAlias != ALIAS_VISION_KEY) return
        if (visionAlias in clearedAliases || visionAlias in explicitlyClearedAliases) return
        val (corrupted, existingSecrets) = withContext(Dispatchers.IO) {
            synchronized(secretsLock) {
                secretsCorrupted to (cachedSecrets ?: loadSecretsIntoCacheBlocking())
            }
        }
        if (corrupted || existingSecrets[visionAlias].orEmpty().isNotBlank()) return

        val llmCfg = secureConfigStore.getLegacyLlmConfig()
        if (llmCfg.apiKey.isBlank()) return
        val normalizedVisionBase = normalizeBaseUrl(visionProfile.baseUrl)
        val normalizedLlmBase = normalizeBaseUrl(llmCfg.baseUrl)
        if (normalizedVisionBase.isEmpty() || normalizedVisionBase != normalizedLlmBase) return

        withContext(Dispatchers.IO) {
            saveApiKeyLocked(ALIAS_VISION_KEY, llmCfg.apiKey)
        }
    }

    private fun normalizeBaseUrl(raw: String) = AgentProviderCatalog.normalizeConnectionUrl(raw)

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
            timeoutSec = ModelTimeout.DEFAULT_SECONDS,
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
                val saved = json.decodeFromString(PersistedAgentModelStore.serializer(), raw)
                // Old versions serialized 120 even when the user never edited the default.
                // A separate marker keeps the existing slot bootstrap version independent.
                if (saved.usesIdleTimeout) saved else saved.copy(
                    registry = saved.registry.copy(profiles = saved.registry.profiles.map { profile ->
                        if (profile.timeoutSec == 120) profile.copy(timeoutSec = ModelTimeout.DEFAULT_SECONDS) else profile
                    }),
                    usesIdleTimeout = true
                )
            }
        } catch (io: java.io.IOException) {
            throw io
        } catch (_: Exception) {
            quarantineCorruptedFile(registryFile)
            registryCorrupted = true
            PersistedAgentModelStore()
        }
    }

    private fun writePersistedStoreAtomically(store: PersistedAgentModelStore) {
        filesDir.mkdirs()
        val encoded = json.encodeToString(PersistedAgentModelStore.serializer(), store.copy(usesIdleTimeout = true))
        writeFileAtomically(registryFile, encoded)
    }

    private fun loadSecretsIntoCacheBlocking(): Map<String, String> = synchronized(secretsLock) {
        val loaded = readSecretsMapBlocking()
        cachedSecrets = loaded
        loaded
    }

    private fun readSecretsMapBlocking(): Map<String, String> = synchronized(secretsLock) {
        if (!encryptedSecretsFile.exists() || !encryptedSecretsFile.isFile) {
            return@synchronized emptyMap()
        }
        try {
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
        } catch (io: java.io.IOException) {
            throw io
        } catch (_: Exception) {
            quarantineCorruptedFile(encryptedSecretsFile)
            secretsCorrupted = true
            _secretsCorruptedState.value = true
            emptyMap()
        }
    }

    private fun saveApiKeyLocked(alias: String, apiKey: String) {
        val cleanAlias = alias.trim()
        if (cleanAlias.isEmpty()) return
        val isClearing = apiKey.isBlank()

        val (previousSecrets, snapshot) = synchronized(secretsLock) {
            ensureSecretsNotCorrupted()
            val currentMap = cachedSecrets ?: loadSecretsIntoCacheBlocking()
            ensureSecretsNotCorrupted()

            val prev = currentMap.toMap()
            val map = currentMap.toMutableMap()
            if (isClearing) {
                map.remove(cleanAlias)
            } else {
                map[cleanAlias] = apiKey.trim()
            }

            val nextSnapshot = map.toMap()
            writeSecretsFileOnlyLocked(nextSnapshot)
            prev to nextSnapshot
        }

        val currentStore = readPersistedStoreBlocking()
        val updatedCleared = currentStore.clearedKeyAliases.toMutableSet().apply {
            if (isClearing) add(cleanAlias) else remove(cleanAlias)
        }
        if (updatedCleared != currentStore.clearedKeyAliases) {
            try {
                writePersistedStoreAtomically(currentStore.copy(clearedKeyAliases = updatedCleared))
            } catch (err: Throwable) {
                runCatching { synchronized(secretsLock) { writeSecretsFileOnlyLocked(previousSecrets) } }
                throw err
            }
        }

        synchronized(secretsLock) {
            cachedSecrets = snapshot
            _configuredKeyAliasesState.value = extractConfiguredAliases(snapshot)
        }
        syncClearedAliasesInMemory(updatedCleared)
    }

    private fun deleteApiKeyLocked(alias: String) {
        val cleanAlias = alias.trim()
        if (cleanAlias.isEmpty()) return

        val (previousSecrets, snapshot, removedFromSecrets) = synchronized(secretsLock) {
            ensureSecretsNotCorrupted()
            val currentMap = cachedSecrets ?: loadSecretsIntoCacheBlocking()
            ensureSecretsNotCorrupted()

            val prev = currentMap.toMap()
            val map = currentMap.toMutableMap()
            val removed = map.remove(cleanAlias) != null
            val nextSnapshot = map.toMap()
            if (removed) {
                writeSecretsFileOnlyLocked(nextSnapshot)
            }
            Triple(prev, nextSnapshot, removed)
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
                    runCatching { synchronized(secretsLock) { writeSecretsFileOnlyLocked(previousSecrets) } }
                }
                throw err
            }
        }

        if (removedFromSecrets) {
            synchronized(secretsLock) {
                cachedSecrets = snapshot
                _configuredKeyAliasesState.value = extractConfiguredAliases(snapshot)
            }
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

    private fun writeSecretsFileOnlyLocked(map: Map<String, String>) = synchronized(secretsLock) {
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

    private fun mapImageProviderKind(type: ImageProviderType): AgentProviderKind = when (type) {
        ImageProviderType.OPENAI_COMPAT -> AgentProviderKind.OPENAI_COMPATIBLE
        ImageProviderType.DASHSCOPE_WANX_IMG -> AgentProviderKind.DASHSCOPE_WANX
        ImageProviderType.COMFYUI -> AgentProviderKind.COMFYUI
        ImageProviderType.LOCAL_KEYFRAME -> AgentProviderKind.LOCAL_BUILTIN
    }

    private fun toLegacyImageProviderType(kind: AgentProviderKind): ImageProviderType = when (kind) {
        AgentProviderKind.LOCAL_BUILTIN -> ImageProviderType.LOCAL_KEYFRAME
        AgentProviderKind.DASHSCOPE_WANX -> ImageProviderType.DASHSCOPE_WANX_IMG
        AgentProviderKind.COMFYUI -> ImageProviderType.COMFYUI
        else -> ImageProviderType.OPENAI_COMPAT
    }

    companion object {
        const val REGISTRY_FILE_NAME = "agent_model_registry.json"
        const val SECRETS_FILE_NAME = "agent_model_secrets.enc"

        const val ALIAS_DIRECTOR_KEY = "slot_director_api_key"
        const val ALIAS_SCRIPT_KEY = "slot_script_api_key"
        const val ALIAS_IMAGE_KEY = "slot_image_api_key"
        const val ALIAS_VISION_KEY = "slot_vision_api_key"
    }
}
