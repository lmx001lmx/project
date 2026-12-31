package com.huangguo.drama.data.local

import androidx.datastore.core.DataMigration
import androidx.datastore.preferences.core.MutablePreferences
import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.preferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.huangguo.drama.agent.AgentExecutionConfig
import com.huangguo.drama.agent.ImageExecutionOverrideConfig
import com.huangguo.drama.agent.AgentConfigBackup
import com.huangguo.drama.agent.AgentModelProfile
import com.huangguo.drama.agent.supportsSlot
import com.huangguo.drama.agent.AgentModelRegistryState
import com.huangguo.drama.agent.AgentModelSlot
import com.huangguo.drama.agent.AgentModelSlotStore
import com.huangguo.drama.agent.AgentProviderKind
import com.huangguo.drama.data.remote.BudgetExceededException
import com.huangguo.drama.domain.model.ImageHostConfig
import com.huangguo.drama.domain.model.ImageModelConfig
import com.huangguo.drama.domain.model.ImageProviderType
import com.huangguo.drama.domain.model.LlmModelConfig
import com.huangguo.drama.work.BackgroundNetworkPolicy
import com.huangguo.drama.work.BackgroundWorkPolicy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonPrimitive
import java.io.IOException

private val budgetRecoveryRequired = booleanPreferencesKey("budget_recovery_required")
private val budgetJson = Json { encodeDefaults = true }

private val llmConfigKey = stringPreferencesKey("llm_model_config_encrypted")
private val imageConfigKey = stringPreferencesKey("image_model_config_encrypted")
private val imageHostConfigKey = stringPreferencesKey("image_host_config_encrypted")
private val costGovernanceConfigKey = stringPreferencesKey("cost_governance_config_encrypted")
private val encryptedPreferenceKeys: List<Preferences.Key<String>> = listOf(
    llmConfigKey,
    imageConfigKey,
    imageHostConfigKey,
    costGovernanceConfigKey
)

private fun decodeBudget(text: String): CostGovernanceConfig {
    // The store has persisted defaults since budgets were introduced. Missing fields
    // cannot distinguish a partial/corrupt policy from an explicitly disabled cap.
    val obj = budgetJson.parseToJsonElement(text) as JsonObject
    check(obj.keys.containsAll(setOf("monthlyBudgetCapCny", "projectBudgetCapCny", "warningThresholdPercent", "hardStopEnabled")))
    val config = budgetJson.decodeFromString<CostGovernanceConfig>(text)
    check(config.monthlyBudgetCapCny.isFinite() && config.projectBudgetCapCny.isFinite() && config == config.sanitized())
    return config
}

// Only the store's historical typed JSON is eligible. Never accept raw API keys or fallback envelopes.
class LegacyConfigMigration(private val cipher: SecretCipher) : DataMigration<Preferences> {
    private fun isCandidate(raw: String?) = raw?.trimStart()?.firstOrNull() in listOf('{', '[')

    override suspend fun shouldMigrate(currentData: Preferences) =
        encryptedPreferenceKeys.any { isCandidate(currentData[it]) }

    override suspend fun migrate(currentData: Preferences): Preferences {
        val updated = currentData.toMutablePreferences()
        for (key in encryptedPreferenceKeys) {
            val raw = currentData[key]?.takeIf(::isCandidate) ?: continue
            try {
                when (key) {
                    llmConfigKey -> Json.decodeFromString<LlmModelConfig>(raw)
                    imageConfigKey -> Json.decodeFromString<ImageModelConfig>(raw)
                    imageHostConfigKey -> Json.decodeFromString<ImageHostConfig>(raw)
                    costGovernanceConfigKey -> decodeBudget(raw)
                    else -> continue
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                continue // The health check reports the original unreadable preference.
            }
            try {
                updated[key] = cipher.encrypt(raw)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                return currentData // Keep all originals available to explicit recovery.
            }
        }
        return updated.toPreferences()
    }

    override suspend fun cleanUp() = Unit
}

private val Context.modelConfigDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "huangguo_model_configs",
    produceMigrations = { listOf(LegacyConfigMigration(AndroidKeystoreCipher(allowPlaintextFallback = false))) },
    // The replacement survives a restart; only saving/restoring an explicit policy clears it.
    corruptionHandler = ReplaceFileCorruptionHandler { preferencesOf(budgetRecoveryRequired to true) }
)

enum class ConfigHealthStatus {
    HEALTHY,
    KEYSTORE_INVALIDATED,
    CORRUPTED
}

data class ConfigHealthState(
    val status: ConfigHealthStatus = ConfigHealthStatus.HEALTHY,
    val affectedKeys: List<String> = emptyList(),
    val message: String = ""
) {
    val isHealthy: Boolean
        get() = status == ConfigHealthStatus.HEALTHY

    val blocksOverwrite: Boolean
        get() = !isHealthy
}

class KeystoreInvalidatedException(
    message: String,
    val affectedKey: String = ""
) : IllegalStateException(message)

@Serializable
data class ExportedBackgroundWorkPolicy(
    val networkPolicyId: String = BackgroundWorkPolicy.SAFE_DEFAULT.network.id,
    val requireCharging: Boolean = BackgroundWorkPolicy.SAFE_DEFAULT.requireCharging,
    val requireBatteryNotLow: Boolean = BackgroundWorkPolicy.SAFE_DEFAULT.requireBatteryNotLow,
    val minBatteryPercent: Int = BackgroundWorkPolicy.DEFAULT_MIN_BATTERY_PERCENT
) {
    fun toDomain(): BackgroundWorkPolicy = BackgroundWorkPolicy(
        network = BackgroundNetworkPolicy.fromId(networkPolicyId),
        requireCharging = requireCharging,
        requireBatteryNotLow = false,
        minBatteryPercent = minBatteryPercent
    ).sanitized()

    companion object {
        fun fromDomain(policy: BackgroundWorkPolicy): ExportedBackgroundWorkPolicy {
            val safe = policy.sanitized()
            return ExportedBackgroundWorkPolicy(
                networkPolicyId = safe.network.id,
                requireCharging = safe.requireCharging,
                requireBatteryNotLow = safe.requireBatteryNotLow,
                minBatteryPercent = safe.minBatteryPercent
            )
        }
    }
}

@Serializable
data class ExportedConfigBundle(
    val schemaVersion: Int = 2,
    val includesSecrets: Boolean = false,
    val activeDefaultProviderId: String = "",
    val llmConfig: LlmModelConfig? = null,
    val imageConfig: ImageModelConfig? = null,
    val imageHostConfig: ImageHostConfig? = null,
    val costGovernanceConfig: CostGovernanceConfig? = null,
    val backgroundWorkPolicy: ExportedBackgroundWorkPolicy? = null
)

data class EncryptedRestoreReport(val count: Int, val restoredAgent: Boolean)

class SecureConfigStore(
    private val context: Context,
    private val cipher: SecretCipher = AndroidKeystoreCipher(),
    private val json: Json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        coerceInputValues = true
        isLenient = true
    }
) {
    private val appContext: Context = context.applicationContext ?: context
    private val agentBackupJson: Json by lazy {
        if (json.configuration.encodeDefaults) json else Json(json) { encodeDefaults = true }
    }

    @Volatile
    private var agentSlots: AgentModelSlotStore? = null
    private val agentSlotsBinding = MutableStateFlow<AgentModelSlotStore?>(null)
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private val boundAgentRegistryFlow: Flow<Pair<AgentModelSlotStore, AgentModelRegistryState>?> =
        agentSlotsBinding.flatMapLatest { store ->
            if (store == null) {
                flowOf(null)
            } else {
                combine(store.registryState, store.configuredKeyAliasesState) { registry, _ ->
                    store to registry
                }
            }
        }

    fun bindAgentSlots(store: AgentModelSlotStore) {
        agentSlots = store
        agentSlotsBinding.value = store
    }

    private val activeProviderIdKey = stringPreferencesKey("active_default_provider_id")
    private val backgroundNetworkPolicyKey = stringPreferencesKey("background_network_policy")
    private val backgroundRequireChargingKey = booleanPreferencesKey("background_require_charging")
    private val backgroundRequireBatteryNotLowKey = booleanPreferencesKey("background_require_battery_not_low")
    private val backgroundMinBatteryPercentKey = intPreferencesKey("background_min_battery_percent")

    private val safeDataFlow: Flow<Preferences> = appContext.modelConfigDataStore.data.catch { err ->
        if (err is IOException) {
            emit(emptyPreferences())
        } else {
            throw err
        }
    }

    val configHealthStateFlow: Flow<ConfigHealthState> = appContext.modelConfigDataStore.data.map { prefs ->
        evaluateHealth(prefs)
    }.catch { error ->
        if (error !is IOException) throw error
        emit(ConfigHealthState(ConfigHealthStatus.CORRUPTED, listOf(costGovernanceConfigKey.name),
            "无法读取模型配置，请检查存储后重试。"))
    }


    val llmConfigFlow: Flow<LlmModelConfig> = combine(safeDataFlow, boundAgentRegistryFlow) { prefs, slotBinding ->
        val execution = currentCoroutineContext()[AgentExecutionConfig]
        if (execution != null) {
            checkNotNull(execution.script) { "请先为编剧槽绑定可用的文本模型" }
        } else {
            val fallback = decodeOrDefault(prefs[llmConfigKey], LlmModelConfig())
            val (slots, registry) = slotBinding ?: return@combine fallback
            val director = registry.profileFor(AgentModelSlot.DIRECTOR) ?: return@combine fallback
            val trimmedBaseUrl = director.baseUrl.trim()
            if (trimmedBaseUrl.isBlank()) return@combine fallback
            fallback.copy(
                providerLabel = director.name.ifBlank { fallback.providerLabel },
                baseUrl = trimmedBaseUrl,
                modelName = director.modelName.trim().ifBlank { fallback.modelName },
                apiKey = if (director.requiresApiKey) slots.getApiKey(director.apiKeyAlias) else "",
                temperature = director.temperature.toFloat().coerceIn(0f, 1.5f),
                providerKindId = director.providerKind.name,
                timeoutSec = director.timeoutSec
            )
        }
    }.flowOn(Dispatchers.IO)

    val imageConfigFlow: Flow<ImageModelConfig> = combine(safeDataFlow, boundAgentRegistryFlow) { prefs, slotBinding ->
        currentCoroutineContext()[ImageExecutionOverrideConfig]?.let { return@combine it.image }
        val execution = currentCoroutineContext()[AgentExecutionConfig]
        val fallback = decodeOrDefault(prefs[imageConfigKey], ImageModelConfig())
        if (execution != null) return@combine execution.selectedImage
        val (slots, registry) = slotBinding ?: return@combine fallback
        val imageProfile = registry.profileFor(AgentModelSlot.IMAGE) ?: return@combine fallback
        slots.resolveShotProfile(imageProfile, fallback)
    }.flowOn(Dispatchers.IO)

    val shotImageModels: Flow<List<ShotImageModel>> = combine(safeDataFlow, boundAgentRegistryFlow) { prefs, binding ->
        val (slots, registry) = binding ?: return@combine emptyList()
        val fallback = decodeOrDefault(prefs[imageConfigKey], ImageModelConfig())
        registry.profiles.filter { it.supportsSlot(AgentModelSlot.IMAGE) }.map { profile ->
            val config = slots.resolveShotProfile(profile, fallback)
            ShotImageModel(profile.id, profile.name, config.modelName, profile.providerKind.label,
                config.isReadyForRemote(), config.usesMagpie(), config.effectiveReferenceLimit(), config.usesLocalAssetUpload())
        }
    }.flowOn(Dispatchers.IO)

    /**
     * 解析单格 modelOverride（支持直接填模型档案 ID、档案名称或 modelName）。
     * 若绘图模型库中存在匹配的 IMAGE 档案（例如为 agnes-image-2.5-flash 与 gpt-image-2.6-sunburst 分别配置了异构网关/双 Key），
     * 则返回该档案完整解析后的生图配置（网关、Key、画质、直传/图床与参考图上限），避免跨中转网关 401/404；
     * 未命中档案时回退为仅在当前生图配置上替换 modelName（自动剥离跨引擎专属参数）。
     */
    suspend fun resolveImageConfigForOverride(modelOverride: String, fallback: ImageModelConfig): ImageModelConfig {
        val ov = modelOverride.trim()
        if (ov.isEmpty()) return fallback
        val slots = agentSlots ?: return applyModelNameOnlyOverride(fallback, ov)
        slots.awaitBootstrap()
        val profiles = slots.registryState.value.profiles.filter { it.supportsSlot(AgentModelSlot.IMAGE) }
        val matched = profiles.singleOrNull { it.id == ov || it.name.trim() == ov }
            ?: profiles.singleOrNull { it.modelName.trim().equals(ov, ignoreCase = true) && it.modelName.isNotBlank() }
        if (matched != null) {
            val resolved = runCatching { slots.resolveShotProfile(matched.id, fallback) }.getOrNull()
            if (resolved != null && resolved.isReadyForRemote()) return resolved
        }
        return applyModelNameOnlyOverride(fallback, ov)
    }

    suspend fun resolveFallbackImageConfig(fallback: ImageModelConfig): ImageModelConfig? {
        val slots = agentSlots ?: return null
        slots.awaitBootstrap()
        val profile = slots.registryState.value.profileFor(AgentModelSlot.IMAGE_FALLBACK) ?: return null
        if (!profile.supportsSlot(AgentModelSlot.IMAGE_FALLBACK)) return null
        return runCatching { slots.resolveShotProfile(profile, fallback) }
            .getOrNull()
            ?.takeIf { it.providerType != ImageProviderType.LOCAL_KEYFRAME && it.isReadyForRemote() }
    }

    /**
     * 按项目级模型路由从模型库原子解析完整的生图档案（网关、Key、modelFamily、画质/直传/参考图上限），
     * 避免只替换 modelName 导致异构中转站 401/404 与参数串漏。
     */
    suspend fun resolveImageConfigForProjectRouting(
        routing: com.huangguo.drama.data.ProjectModelRoutingConfig,
        fallback: ImageModelConfig
    ): ImageModelConfig {
        val provider = routing.imageProviderId.trim()
        val model = routing.imageModelName.trim()
        if (provider.isEmpty() && model.isEmpty()) return fallback
        if (provider == ImageProviderType.LOCAL_KEYFRAME.id) return routing.resolveImage(fallback)
        val slots = agentSlots ?: return routing.resolveImage(fallback)
        slots.awaitBootstrap()
        val candidateProfiles = slots.registryState.value.profiles
            .filter { it.supportsSlot(AgentModelSlot.IMAGE) }
            .filter { profile ->
                provider.isEmpty() || providerIdForAgentKind(profile.providerKind) == provider
            }
        val matched = if (model.isNotEmpty()) {
            candidateProfiles.singleOrNull { it.id == model || it.name.trim() == model }
                ?: candidateProfiles.singleOrNull {
                    it.modelName.trim().equals(model, ignoreCase = true) && it.modelName.isNotBlank()
                }
        } else if (provider.isNotEmpty()) {
            candidateProfiles.singleOrNull()
        } else {
            null
        }
        return routing.resolveImage(fallback) { _, _ ->
            matched?.let { profile ->
                runCatching { slots.resolveShotProfile(profile.id, fallback) }
                    .getOrNull()
                    ?.takeIf { it.providerType == ImageProviderType.LOCAL_KEYFRAME || it.isReadyForRemote() }
            }
        }
    }

    private fun providerIdForAgentKind(kind: com.huangguo.drama.agent.AgentProviderKind): String = when (kind) {
        com.huangguo.drama.agent.AgentProviderKind.LOCAL_BUILTIN -> ImageProviderType.LOCAL_KEYFRAME.id
        com.huangguo.drama.agent.AgentProviderKind.DASHSCOPE_WANX -> ImageProviderType.DASHSCOPE_WANX_IMG.id
        com.huangguo.drama.agent.AgentProviderKind.COMFYUI -> ImageProviderType.COMFYUI.id
        else -> ImageProviderType.OPENAI_COMPAT.id
    }

    private fun applyModelNameOnlyOverride(base: ImageModelConfig, modelOverride: String): ImageModelConfig {
        val ov = modelOverride.trim()
        if (ov.isEmpty() || base.providerType != ImageProviderType.OPENAI_COMPAT) return base
        val changedModel = !ov.equals(base.modelName.trim(), ignoreCase = true)
        val nextFamily = if (changedModel) com.huangguo.drama.domain.model.ImageModelFamily.AUTO else base.modelFamily
        val next = base.copy(modelName = ov, modelFamily = nextFamily)
        val leavingGptImage = base.gptImageGeneration() != null && next.gptImageGeneration() == null
        return if (leavingGptImage) {
            next.copy(quality = "", outputFormat = "", inputFidelity = "")
        } else {
            next
        }
    }

    suspend fun imageConfigForShot(profileId: String): ImageModelConfig {
        if (profileId.isEmpty()) return getImageConfig()
        val slots = checkNotNull(agentSlots) { "绘图模型库未就绪" }
        slots.awaitBootstrap()
        return withContext(Dispatchers.IO) {
            slots.resolveShotProfile(profileId, getLegacyImageConfig())
        }
    }

    val imageHostConfigFlow: Flow<ImageHostConfig> = safeDataFlow.map { prefs ->
        decodeOrDefault(prefs[imageHostConfigKey], ImageHostConfig())
    }


    val costGovernanceConfigFlow: Flow<CostGovernanceConfig> = safeDataFlow.map { prefs ->
        decodeOrDefault(prefs[costGovernanceConfigKey], CostGovernanceConfig()).sanitized()
    }

    val activeProviderIdFlow: Flow<String> = safeDataFlow.map {
        activeProvider(it)
    }

    private fun activeProvider(prefs: Preferences): String {
        return prefs[activeProviderIdKey]?.trim().orEmpty().ifBlank { "local_keyframe" }
    }

    val backgroundWorkPolicyFlow: Flow<BackgroundWorkPolicy> = safeDataFlow.map { backgroundPolicy(it) }

    private fun backgroundPolicy(prefs: Preferences): BackgroundWorkPolicy =
        BackgroundWorkPolicy(
            network = BackgroundNetworkPolicy.fromId(
                prefs[backgroundNetworkPolicyKey] ?: BackgroundWorkPolicy.SAFE_DEFAULT.network.id
            ),
            requireCharging = prefs[backgroundRequireChargingKey] ?: BackgroundWorkPolicy.SAFE_DEFAULT.requireCharging,
            requireBatteryNotLow = false,
            minBatteryPercent = prefs[backgroundMinBatteryPercentKey]
                ?: BackgroundWorkPolicy.DEFAULT_MIN_BATTERY_PERCENT
        ).sanitized()

    suspend fun getConfigHealthState(): ConfigHealthState = configHealthStateFlow.first()

    /**
     * 显式清理无法解密的损坏/失效密文项，仅在用户确认重置或恢复前调用。
     */
    suspend fun resetCorruptedEncryptedConfigs(): Int {
        var cleared = 0
        appContext.modelConfigDataStore.edit { prefs ->
            val damaged = encryptedPreferenceKeys.mapNotNull { key ->
                val raw = prefs[key] ?: return@mapNotNull null
                val result = cipher.decryptWithStatus(raw)
                val decodeFailed = !result.isKeystoreFailure && runCatching {
                    when (key) {
                        llmConfigKey -> json.decodeFromString<LlmModelConfig>(result.plainText)
                        imageConfigKey -> json.decodeFromString<ImageModelConfig>(result.plainText)
                        imageHostConfigKey -> json.decodeFromString<ImageHostConfig>(result.plainText)
                        costGovernanceConfigKey -> decodeBudget(result.plainText)
                        else -> Unit
                    }
                }.isFailure
                if (result.isKeystoreFailure || decodeFailed) key to result.isKeystoreFailure else null
            }
            if (damaged.isNotEmpty()) {
                if (damaged.any { it.second }) {
                    check(cipher.resetKeyAlias()) { "无法创建恢复密钥，原配置已保留" }
                }
                for ((key, _) in damaged) {
                    if (key == costGovernanceConfigKey) prefs[budgetRecoveryRequired] = true
                    prefs.remove(key)
                }
            }
            cleared = damaged.size
        }
        return cleared
    }
    suspend fun clearAllForTest() {
        appContext.modelConfigDataStore.edit { prefs ->
            prefs.clear()
        }
    }



    /** Only for polling/downloading a task already accepted by this provider. */


    private fun ensureKeystoreHealthyForWrite(
        prefs: Preferences,
        targetKey: Preferences.Key<String>,
        allowOverwriteInvalidated: Boolean
    ) {
        if (allowOverwriteInvalidated) return
        val targetRaw = prefs[targetKey]
        if (!targetRaw.isNullOrBlank()) {
            val targetResult = cipher.decryptWithStatus(targetRaw)
            if (targetResult.isKeystoreFailure) {
                throw KeystoreInvalidatedException(
                    message = "检测到 Keystore 密钥失效或密文异常（${targetResult.status}），已阻止保存以防止静默覆盖旧密钥配置；请先通过 .hgcfg 备份恢复或显式重置。",
                    affectedKey = targetKey.name
                )
            }
        }
        for (key in encryptedPreferenceKeys) {
            if (key == targetKey) continue
            val raw = prefs[key]
            if (!raw.isNullOrBlank()) {
                val result = cipher.decryptWithStatus(raw)
                if (result.isKeystoreFailure) {
                    throw KeystoreInvalidatedException(
                        message = "检测到加密配置（${key.name}）存在 Keystore 密钥失效或密文异常（${result.status}），已阻止写入 ${targetKey.name} 以防止触发共享密钥重置并覆盖旧配置；请先通过 .hgcfg 备份恢复或显式重置。",
                        affectedKey = key.name
                    )
                }
            }
        }
    }

    private suspend inline fun <reified T> saveEncryptedConfigInternal(
        key: Preferences.Key<String>,
        value: T,
        allowOverwriteInvalidated: Boolean = false
    ) {
        appContext.modelConfigDataStore.edit { prefs ->
            putEncrypted(prefs, key, value, allowOverwriteInvalidated)
        }
    }

    private inline fun <reified T> putEncrypted(
        prefs: MutablePreferences, key: Preferences.Key<String>, value: T, allowOverwriteInvalidated: Boolean
    ) {
        ensureKeystoreHealthyForWrite(
            prefs = prefs,
            targetKey = key,
            allowOverwriteInvalidated = allowOverwriteInvalidated
        )
        if (key == costGovernanceConfigKey) {
            prefs[key] = cipher.encrypt(budgetJson.encodeToString(value))
            prefs.remove(budgetRecoveryRequired)
        } else {
            prefs[key] = cipher.encrypt(json.encodeToString(value))
        }
    }

    suspend fun setActiveDefaultProvider(providerId: String) {
        val normalized = providerId.trim()
        val provider = ImageProviderType.entries.firstOrNull { it.id == normalized }
        if (provider != null) {
            val targetKind = when (provider) {
                ImageProviderType.LOCAL_KEYFRAME -> AgentProviderKind.LOCAL_BUILTIN
                ImageProviderType.DASHSCOPE_WANX_IMG -> AgentProviderKind.DASHSCOPE_WANX
                ImageProviderType.COMFYUI -> AgentProviderKind.COMFYUI
                ImageProviderType.OPENAI_COMPAT -> AgentProviderKind.OPENAI_COMPATIBLE
            }
            saveImageConfig(getImageConfig().copy(providerType = provider), syncToAgentSlots = false)
            val slots = agentSlots
            if (slots != null) {
                slots.awaitBootstrap()
                val registry = slots.registryState.value
                val currentImage = registry.profileFor(AgentModelSlot.IMAGE)
                if (currentImage?.providerKind != targetKind) {
                    val matching = registry.profiles.firstOrNull { profile ->
                        profile.providerKind == targetKind &&
                            (targetKind != AgentProviderKind.OPENAI_COMPATIBLE ||
                                registry.assignments[AgentModelSlot.DIRECTOR] != profile.id &&
                                registry.assignments[AgentModelSlot.SCRIPT] != profile.id)
                    }
                    if (matching != null) {
                        runCatching { slots.assignSlot(AgentModelSlot.IMAGE, matching.id) }
                    }
                }
            }
        } else {
            appContext.modelConfigDataStore.edit { prefs ->
                prefs[activeProviderIdKey] = normalized.ifBlank { ImageProviderType.LOCAL_KEYFRAME.id }
            }
        }
    }

    suspend fun getLlmConfig(): LlmModelConfig {
        agentSlots?.awaitBootstrap()
        return llmConfigFlow.first()
    }

    internal suspend fun getLegacyLlmConfig(): LlmModelConfig =
        decodeOrDefault(safeDataFlow.first()[llmConfigKey], LlmModelConfig())

    suspend fun saveLlmConfig(config: LlmModelConfig) {
        saveEncryptedConfigInternal(llmConfigKey, config, allowOverwriteInvalidated = false)
    }

    suspend fun getImageConfig(): ImageModelConfig {
        agentSlots?.awaitBootstrap()
        return imageConfigFlow.first()
    }

    internal suspend fun getLegacyImageConfig(): ImageModelConfig =
        decodeOrDefault(safeDataFlow.first()[imageConfigKey], ImageModelConfig())

    suspend fun saveImageConfig(config: ImageModelConfig, syncToAgentSlots: Boolean = true) {
        val normalized = config.copy(
            maxRetries = config.effectiveMaxRetries(),
            maxConcurrency = config.effectiveMaxConcurrency(),
            maxConsecutiveFailures = config.effectiveMaxConsecutiveFailures()
        )
        appContext.modelConfigDataStore.edit { prefs ->
            putEncrypted(prefs, imageConfigKey, normalized, allowOverwriteInvalidated = false)
            prefs[activeProviderIdKey] = normalized.providerType.id
        }
        if (syncToAgentSlots) {
            agentSlots?.syncImageSlotGenerationSettings(
                maxConcurrency = normalized.effectiveMaxConcurrency(),
                maxConsecutiveFailures = normalized.effectiveMaxConsecutiveFailures(),
                image = normalized
            )
        }
    }

    suspend fun resolveImageGenerationConcurrency(): Int {
        val slots = agentSlots
        if (slots != null) {
            slots.awaitBootstrap()
            slots.resolveProfile(AgentModelSlot.IMAGE)?.maxConcurrency?.let {
                return it.coerceIn(1, ImageModelConfig.MAX_CONCURRENCY_LIMIT)
            }
        }
        return getImageConfig().effectiveMaxConcurrency()
    }

    suspend fun resolveImageGenerationFailureThreshold(): Int {
        val slots = agentSlots
        if (slots != null) {
            slots.awaitBootstrap()
            slots.resolveProfile(AgentModelSlot.IMAGE)?.maxConsecutiveFailures?.let {
                return it.coerceIn(1, ImageModelConfig.MAX_CONSECUTIVE_FAILURES_LIMIT)
            }
        }
        return getImageConfig().effectiveMaxConsecutiveFailures()
    }





    suspend fun getImageHostConfig(): ImageHostConfig = imageHostConfigFlow.first()

    suspend fun saveImageHostConfig(config: ImageHostConfig) {
        saveEncryptedConfigInternal(imageHostConfigKey, config, allowOverwriteInvalidated = false)
    }



    suspend fun getCostGovernanceConfig(): CostGovernanceConfig = costGovernanceConfigFlow.first()

    /** Distinguish missing cost settings from corrupt data or a failed DataStore read. */
    suspend fun requireCostGovernanceConfig(): CostGovernanceConfig = try {
        readBudget(appContext.modelConfigDataStore.data.first())
    } catch (ce: CancellationException) {
        throw ce
    } catch (_: Exception) {
        throw BudgetExceededException("费用统计配置无法读取，请检查存储或恢复 .hgcfg 备份。")
    }

    private fun readBudget(prefs: Preferences): CostGovernanceConfig {
        check(prefs[budgetRecoveryRequired] != true)
        val raw = prefs[costGovernanceConfigKey] ?: return CostGovernanceConfig()
        val result = cipher.decryptWithStatus(raw)
        check(result.isHealthy && result.status != DecryptStatus.EMPTY)
        return decodeBudget(result.plainText)
    }

    suspend fun saveCostGovernanceConfig(config: CostGovernanceConfig) {
        require(config.monthlyBudgetCapCny.isFinite() && config.monthlyBudgetCapCny >= 0.0 &&
            config.projectBudgetCapCny.isFinite() && config.projectBudgetCapCny >= 0.0) { "预算上限必须为非负有限金额" }
        saveEncryptedConfigInternal(costGovernanceConfigKey, config.sanitized(), allowOverwriteInvalidated = false)
    }

    suspend fun getBackgroundWorkPolicy(): BackgroundWorkPolicy = backgroundWorkPolicyFlow.first()

    suspend fun saveBackgroundWorkPolicy(policy: BackgroundWorkPolicy) {
        appContext.modelConfigDataStore.edit { prefs ->
            putBackgroundWorkPolicy(prefs, policy)
        }
    }

    private fun putBackgroundWorkPolicy(prefs: MutablePreferences, policy: BackgroundWorkPolicy) {
        val sanitized = policy.sanitized()
        prefs[backgroundNetworkPolicyKey] = sanitized.network.id
        prefs[backgroundRequireChargingKey] = sanitized.requireCharging
        prefs[backgroundRequireBatteryNotLowKey] = sanitized.requireBatteryNotLow
        prefs[backgroundMinBatteryPercentKey] = sanitized.minBatteryPercent
    }

    private inline fun <reified T> decodeForExport(
        prefs: Preferences,
        key: Preferences.Key<String>,
        default: T,
        includeSecrets: Boolean
    ): T {
        val raw = prefs[key] ?: return default
        if (!includeSecrets) return decodeOrDefault(raw, default)
        val result = cipher.decryptWithStatus(raw)
        if (!result.isHealthy || result.plainText.isBlank()) {
            throw KeystoreInvalidatedException("无法解密配置 ${key.name}，已取消导出。", key.name)
        }
        return json.decodeFromString<T>(result.plainText)
    }

    suspend fun exportSanitizedConfigJson(includeSecrets: Boolean = false): String {
        // Read and decrypt each value once. A successful health check cannot guarantee a later read.
        val prefs = appContext.modelConfigDataStore.data.first()
        val llmCfg = decodeForExport(prefs, llmConfigKey, LlmModelConfig(), includeSecrets)
            .let { if (includeSecrets) it else it.copy(apiKey = "", baseUrl = redactSensitiveUrlQueryParams(it.baseUrl)) }
        val imgCfg = decodeForExport(prefs, imageConfigKey, ImageModelConfig(), includeSecrets)
            .let { if (includeSecrets) it else it.copy(apiKey = "", baseUrl = redactSensitiveUrlQueryParams(it.baseUrl)) }
        val hostCfg = decodeForExport(prefs, imageHostConfigKey, ImageHostConfig(), includeSecrets)
            .let {
                if (includeSecrets) {
                    it
                } else {
                    it.copy(
                        apiKey = "",
                        uploadUrl = redactSensitiveUrlQueryParams(it.uploadUrl),
                        publicUrlOverride = redactSensitiveUrlQueryParams(it.publicUrlOverride)
                    )
                }
            }
        var budgetExportError: String? = null
        val costCfg = try { readBudget(prefs) } catch (error: Exception) {
            if (includeSecrets || error is kotlinx.coroutines.CancellationException) throw error
            budgetExportError = "费用配置损坏，未导出预算"
            null
        }
        val bgPolicy = ExportedBackgroundWorkPolicy.fromDomain(backgroundPolicy(prefs))
        val activeId = activeProvider(prefs)

        val bundle = ExportedConfigBundle(
            schemaVersion = 2,
            includesSecrets = includeSecrets,
            activeDefaultProviderId = activeId,
            llmConfig = llmCfg,
            imageConfig = imgCfg,
            imageHostConfig = hostCfg,
            costGovernanceConfig = costCfg,
            backgroundWorkPolicy = bgPolicy
        )
        val prettyJson = Json(json) { prettyPrint = true }
        val encoded = prettyJson.encodeToString(bundle)
        return if (budgetExportError == null) encoded else {
            val fields = prettyJson.parseToJsonElement(encoded) as kotlinx.serialization.json.JsonObject
            kotlinx.serialization.json.JsonObject(fields + ("costGovernanceConfig_error" to
                kotlinx.serialization.json.JsonPrimitive(budgetExportError))).toString()
        }
    }

    private fun redactSensitiveUrlQueryParams(rawUrl: String): String {
        if (rawUrl.isBlank() || '?' !in rawUrl) return rawUrl
        return SENSITIVE_QUERY_PARAM_REGEX.replace(rawUrl, "$1[REDACTED]")
    }

    /**
     * 导出含完整密钥与策略的 `.hgcfg` 口令加密字节流，用于跨设备换机迁移。
     */
    suspend fun exportEncryptedConfigBytes(passphrase: String): Result<ByteArray> {
        if (passphrase.isBlank()) {
            return Result.failure(IllegalArgumentException("导出 .hgcfg 加密配置需要非空口令"))
        }
        return try {
            val agent = agentSlots?.encryptedBackupSnapshot()
            val workbench = exportSanitizedConfigJson(includeSecrets = true)
            val fullJson = if (agent == null) workbench else {
                val fields = json.parseToJsonElement(workbench) as JsonObject
                JsonObject(fields + mapOf(
                    "schemaVersion" to JsonPrimitive(3),
                    "agentConfig" to agentBackupJson.encodeToJsonElement(agent)
                )).toString()
            }
            val encrypted = PassphraseConfigCrypto.encrypt(fullJson, passphrase)
            Result.success(encrypted)
        } catch (ce: CancellationException) {
            throw ce
        } catch (err: Exception) {
            Result.failure(err)
        }
    }

    /**
     * 从 `.hgcfg` 口令加密字节流恢复配置（换机迁移或 Keystore 失效后恢复）。
     */
    suspend fun importEncryptedConfigBytes(bytes: ByteArray, passphrase: String): Result<Int> =
        importEncryptedConfigWithReport(bytes, passphrase).map { it.count }

    suspend fun importEncryptedConfigWithReport(bytes: ByteArray, passphrase: String): Result<EncryptedRestoreReport> {
        val decrypted = PassphraseConfigCrypto.decrypt(bytes, passphrase)
        val jsonText = decrypted.getOrElse { err -> return Result.failure(err) }
        return try {
            val fields = json.parseToJsonElement(jsonText) as JsonObject
            val version = fields["schemaVersion"]?.jsonPrimitive?.int ?: 2
            if (version in 1..2 && "agentConfig" !in fields) {
                return importConfigJsonInternal(jsonText, allowOverwriteInvalidated = true)
                    .map { EncryptedRestoreReport(it, false) }
            }
            val lenientJson = Json { ignoreUnknownKeys = true; isLenient = true }
            val bundle = lenientJson.decodeFromString<ExportedConfigBundle>(jsonText)
            require(bundle.schemaVersion == 3 && bundle.includesSecrets) { "不支持的加密备份版本" }
            val slots = checkNotNull(agentSlots) { "Agent 模型库未初始化，已取消恢复" }
            val agentFields = fields.getValue("agentConfig") as JsonObject
            require((agentFields.getValue("registry") as JsonObject).keys.containsAll(listOf("profiles", "assignments")))
            require((agentFields.getValue("approvalPolicy") as JsonObject).keys.containsAll(listOf(
                "pauseAfterCharacterPortraits", "pauseOnBudgetLimit", "pauseAfterChapterStoryboard", "budgetCapCny"
            )))
            val agent = lenientJson.decodeFromString<AgentConfigBackup>(agentFields.toString())
            val budget = decodeBudget(fields.getValue("costGovernanceConfig").toString())
            requireNotNull(bundle.backgroundWorkPolicy).toDomain()
            // A full encrypted snapshot replaces even blank keys. Never inherit credentials from the target device.
            val encrypted = buildMap<Preferences.Key<String>, String> {
                put(llmConfigKey, cipher.encrypt(json.encodeToString(requireNotNull(bundle.llmConfig))))
                put(imageConfigKey, cipher.encrypt(json.encodeToString(requireNotNull(bundle.imageConfig))))
                put(imageHostConfigKey, cipher.encrypt(json.encodeToString(requireNotNull(bundle.imageHostConfig))))
                put(costGovernanceConfigKey, cipher.encrypt(budgetJson.encodeToString(budget)))
            }
            slots.restoreEncryptedBackup(agent) {
                appContext.modelConfigDataStore.edit { prefs ->
                    encrypted.forEach { (key, value) -> prefs[key] = value }
                    prefs.remove(budgetRecoveryRequired)
                    prefs[activeProviderIdKey] = bundle.activeDefaultProviderId
                    // Decode legacy backups, but do not restore obsolete device restrictions.
                    prefs.remove(backgroundNetworkPolicyKey)
                    prefs.remove(backgroundRequireChargingKey)
                    prefs.remove(backgroundRequireBatteryNotLowKey)
                    prefs.remove(backgroundMinBatteryPercentKey)
                }
            }
            Result.success(EncryptedRestoreReport(encrypted.size + 3, true))
        } catch (ce: CancellationException) {
            throw ce
        } catch (err: Exception) {
            Result.failure(IllegalArgumentException("备份不完整或写入失败，请检查文件及设备存储", err))
        }
    }

    suspend fun importConfigJson(jsonText: String): Result<Int> =
        importConfigJsonInternal(jsonText, allowOverwriteInvalidated = false)

    private suspend fun importConfigJsonInternal(
        jsonText: String,
        allowOverwriteInvalidated: Boolean
    ): Result<Int> {
        val trimmed = jsonText.trim()
        if (trimmed.isEmpty()) {
            return Result.failure(IllegalArgumentException("配置 JSON 不能为空"))
        }
        return try {
            val element = json.parseToJsonElement(trimmed)
            val obj = element as? JsonObject
                ?: return Result.failure(IllegalArgumentException("配置 JSON 顶层必须是对象"))
            require("agentConfig" !in obj) { "含 Agent 配置的备份必须通过 .hgcfg 加密恢复" }
            val bundle = json.decodeFromString<ExportedConfigBundle>(trimmed)
            require(
                bundle.llmConfig != null || bundle.imageConfig != null || bundle.imageHostConfig != null ||
                    bundle.costGovernanceConfig != null || bundle.backgroundWorkPolicy != null ||
                    bundle.activeDefaultProviderId.isNotBlank()
            ) { "未在 JSON 中识别到有效的引擎配置字段" }
            if (bundle.costGovernanceConfig != null) decodeBudget(obj.getValue("costGovernanceConfig").toString())
            // An authenticated restore may overwrite the imported settings, but it must never
            // rotate the alias shared with the agent store or erase unrelated unreadable settings.
            var updatedCount = 0

            appContext.modelConfigDataStore.edit { prefs ->
                bundle.llmConfig?.let { imported ->
                    val existing = decodeOrDefault(prefs[llmConfigKey], LlmModelConfig())
                    putEncrypted(
                        prefs,
                        key = llmConfigKey,
                        value = imported.copy(
                            apiKey = inheritSecretIfSameEndpoint(
                                importedSecret = imported.apiKey,
                                importedEndpoint = imported.baseUrl,
                                existingSecret = existing.apiKey,
                                existingEndpoint = existing.baseUrl
                            )
                        ),
                        allowOverwriteInvalidated = allowOverwriteInvalidated
                    )
                    updatedCount++
                }

                bundle.imageConfig?.let { imported ->
                    val existing = decodeOrDefault(prefs[imageConfigKey], ImageModelConfig())
                    putEncrypted(
                        prefs,
                        key = imageConfigKey,
                        value = imported.copy(
                            apiKey = inheritSecretIfSameEndpoint(
                                importedSecret = imported.apiKey,
                                importedEndpoint = imported.baseUrl,
                                existingSecret = existing.apiKey,
                                existingEndpoint = existing.baseUrl
                            )
                        ),
                        allowOverwriteInvalidated = allowOverwriteInvalidated
                    )
                    updatedCount++
                }

                bundle.imageHostConfig?.let { imported ->
                    val existing = decodeOrDefault(prefs[imageHostConfigKey], ImageHostConfig())
                    putEncrypted(
                        prefs,
                        key = imageHostConfigKey,
                        value = imported.copy(
                            apiKey = inheritSecretIfSameEndpoint(
                                importedSecret = imported.apiKey,
                                importedEndpoint = imported.uploadUrl,
                                existingSecret = existing.apiKey,
                                existingEndpoint = existing.uploadUrl
                            )
                        ),
                        allowOverwriteInvalidated = allowOverwriteInvalidated
                    )
                    updatedCount++
                }

                bundle.costGovernanceConfig?.let { imported ->
                    putEncrypted(
                        prefs,
                        key = costGovernanceConfigKey,
                        value = imported.sanitized(),
                        allowOverwriteInvalidated = allowOverwriteInvalidated
                    )
                    updatedCount++
                }

                bundle.backgroundWorkPolicy?.let { imported ->
                    putBackgroundWorkPolicy(prefs, imported.toDomain())
                    updatedCount++
                }

                if ("activeDefaultProviderId" in obj && bundle.activeDefaultProviderId.isNotBlank()) {
                    prefs[activeProviderIdKey] = bundle.activeDefaultProviderId.trim()
                    updatedCount++
                }
            }

            Result.success(updatedCount)
        } catch (ce: CancellationException) {
            throw ce
        } catch (err: Exception) {
            Result.failure(err)
        }
    }

    /**
     * 导入配置时继承本机已有密钥，但仅当导入端点与本机端点指向同一服务。
     *
     * 脱敏导出不会携带密钥，若导入文件更换了端点却沿用旧密钥，后续请求会把旧凭据发往
     * 导入文件指定的主机。端点无法比较时一律不继承，要求用户重新填写。
     */
    private fun inheritSecretIfSameEndpoint(
        importedSecret: String,
        importedEndpoint: String,
        existingSecret: String,
        existingEndpoint: String
    ): String {
        if (importedSecret.isNotBlank()) return importedSecret
        if (existingSecret.isBlank()) return ""
        return if (isSameServiceEndpoint(importedEndpoint, existingEndpoint)) existingSecret else ""
    }

    private fun isSameServiceEndpoint(importedEndpoint: String, existingEndpoint: String): Boolean {
        val imported = normalizeEndpointForIdentity(importedEndpoint)
        val existing = normalizeEndpointForIdentity(existingEndpoint)
        return imported.isNotBlank() && imported == existing
    }

    private fun normalizeEndpointForIdentity(rawEndpoint: String): String {
        val trimmed = rawEndpoint.trim()
        if (trimmed.isEmpty()) return ""
        val parsed = runCatching { java.net.URI(trimmed) }.getOrNull()
        val host = parsed?.host?.trim()?.lowercase().orEmpty()
        if (host.isEmpty()) return trimmed.trimEnd('/').lowercase()
        val scheme = parsed?.scheme?.trim()?.lowercase().orEmpty()
        val port = parsed?.port ?: -1
        val path = parsed?.path.orEmpty().trimEnd('/')
        return buildString {
            append(scheme)
            append("://")
            append(host)
            if (port != -1) {
                append(':')
                append(port)
            }
            append(path)
        }
    }

    private fun evaluateHealth(prefs: Preferences): ConfigHealthState {
        val invalidatedKeys = mutableListOf<String>()
        val corruptedKeys = mutableListOf<String>()
        if (prefs[budgetRecoveryRequired] == true) corruptedKeys += costGovernanceConfigKey.name

        for (key in encryptedPreferenceKeys) {
            val raw = prefs[key]
            if (raw == null) continue
            if (raw.isBlank() && key != costGovernanceConfigKey) continue
            val result = cipher.decryptWithStatus(raw)
            when (result.status) {
                DecryptStatus.KEYSTORE_INVALIDATED,
                DecryptStatus.PLAINTEXT_DISALLOWED,
                DecryptStatus.UNSUPPORTED_VERSION -> invalidatedKeys += key.name
                DecryptStatus.CORRUPTED_DATA -> corruptedKeys += key.name
                DecryptStatus.EMPTY,
                DecryptStatus.OK,
                DecryptStatus.LEGACY_PLAINTEXT -> if (key == costGovernanceConfigKey) {
                    try {
                        decodeBudget(result.plainText)
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (_: Exception) {
                        corruptedKeys += key.name
                    }
                }
            }
        }

        return when {
            invalidatedKeys.isNotEmpty() -> ConfigHealthState(
                status = ConfigHealthStatus.KEYSTORE_INVALIDATED,
                affectedKeys = invalidatedKeys + corruptedKeys,
                message = "检测到 ${invalidatedKeys.size} 项加密配置因 Keystore 密钥变更或失效无法解密，已锁定覆盖写入，请使用 .hgcfg 备份恢复。"
            )
            corruptedKeys.isNotEmpty() -> ConfigHealthState(
                status = ConfigHealthStatus.CORRUPTED,
                affectedKeys = corruptedKeys,
                message = if (costGovernanceConfigKey.name in corruptedKeys) {
                    "费用统计配置损坏，请使用 .hgcfg 备份恢复。"
                } else "检测到 ${corruptedKeys.size} 项加密配置密文损坏，请通过 .hgcfg 备份恢复或显式重置。"
            )
            else -> ConfigHealthState(status = ConfigHealthStatus.HEALTHY)
        }
    }


    private inline fun <reified T> decodeOrDefault(raw: String?, default: T): T {
        if (raw.isNullOrBlank()) return default
        return try {
            val decoded = cipher.decrypt(raw).trim()
            if (decoded.isEmpty()) {
                default
            } else {
                json.decodeFromString<T>(decoded)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            default
        }
    }


    companion object {
        private val SENSITIVE_QUERY_PARAM_REGEX = Regex(
            pattern = """(?i)([?&](?:X-Amz-Signature|X-Amz-Credential|X-Amz-Security-Token|OSSAccessKeyId|Signature|X-Cos-Signature|key|token|api_key|apikey|access_token|secret|password|sig)=)([^&\s"']+)"""
        )
    }
}

/** UI-safe projection: never include the connection URL, key or key alias in a shot. */
data class ShotImageModel(
    val id: String, val name: String, val model: String, val provider: String,
    val configured: Boolean, val magpie: Boolean, val referenceLimit: Int, val directUpload: Boolean
)

internal fun AgentModelSlotStore.resolveShotProfile(profileId: String, fallback: ImageModelConfig): ImageModelConfig {
    val profile = registryState.value.profiles.singleOrNull { it.id == profileId }
    check(profile != null && profile.supportsSlot(AgentModelSlot.IMAGE)) {
        "本镜指定的绘图模型已删除或不兼容，请重新选择"
    }
    return resolveShotProfile(profile, fallback).also {
        check(it.isReadyForRemote()) { "本镜指定模型未配置完成，请检查连接或密钥" }
    }
}

private fun AgentModelSlotStore.resolveShotProfile(imageProfile: AgentModelProfile, fallback: ImageModelConfig): ImageModelConfig {
    val targetType = when (imageProfile.providerKind) {
        AgentProviderKind.LOCAL_BUILTIN -> ImageProviderType.LOCAL_KEYFRAME
        AgentProviderKind.DASHSCOPE_WANX -> ImageProviderType.DASHSCOPE_WANX_IMG
        AgentProviderKind.COMFYUI -> ImageProviderType.COMFYUI
        else -> ImageProviderType.OPENAI_COMPAT
    }
    val targetBaseUrl = imageProfile.baseUrl.trim().ifBlank { targetType.defaultBaseUrl }
    val resolvedKey = when {
        targetType == ImageProviderType.LOCAL_KEYFRAME -> ""
        imageProfile.requiresApiKey || imageProfile.providerKind == AgentProviderKind.COMFYUI ->
            getApiKey(imageProfile.apiKeyAlias)
        else -> ""
    }
    val magpie = targetType == ImageProviderType.OPENAI_COMPAT && imageProfile.imageMagpieMode
    val directUpload = magpie || (imageProfile.imageUseEditsDirectUpload ?: (fallback.useEditsDirectUpload && !fallback.magpieMode))
    val imageArray = imageProfile.imageUseImageArray ?: fallback.useImageArray
    val maxRefs = (imageProfile.imageMaxReferenceImages ?: fallback.maxReferenceImages)
        .coerceIn(0, ImageModelConfig.MAX_DIRECT_EDIT_REFERENCE_LIMIT)
    val mergedComfy = fallback.comfyUi.copy(
        workflowJson = imageProfile.comfyUiWorkflowJson ?: fallback.comfyUi.workflowJson,
        costPerCallCny = imageProfile.imageCostPerCallCny?.takeIf { it.isFinite() && it >= 0.0 }
            ?: fallback.comfyUi.costPerCallCny
    )
    val targetModelName = imageProfile.modelName.trim().ifBlank { targetType.defaultModel }
    val targetFamily = if (targetType == ImageProviderType.OPENAI_COMPAT) {
        imageProfile.imageModelFamily
    } else {
        com.huangguo.drama.domain.model.ImageModelFamily.AUTO
    }
    val omitGptDefaults = targetType == ImageProviderType.OPENAI_COMPAT &&
        (targetFamily == com.huangguo.drama.domain.model.ImageModelFamily.AGNES_IMAGE_25_FLASH ||
            (targetFamily == com.huangguo.drama.domain.model.ImageModelFamily.AUTO &&
                targetModelName.lowercase().contains("agnes-image")))
    return fallback.copy(
        providerType = targetType,
        baseUrl = targetBaseUrl,
        modelName = targetModelName,
        apiKey = resolvedKey,
        size = fallback.sizeForProfile(imageProfile.imageSize, magpie),
        quality = imageProfile.imageQuality?.trim() ?: if (omitGptDefaults) "" else fallback.quality,
        outputFormat = imageProfile.imageOutputFormat?.trim() ?: if (omitGptDefaults) "" else fallback.outputFormat,
        inputFidelity = imageProfile.imageInputFidelity?.trim() ?: if (omitGptDefaults) "" else fallback.inputFidelity,
        magpieMode = magpie,
        modelFamily = targetFamily,
        useImageArray = targetType == ImageProviderType.OPENAI_COMPAT && !directUpload && imageArray,
        useEditsDirectUpload = targetType == ImageProviderType.OPENAI_COMPAT && directUpload,
        maxReferenceImages = if (targetType == ImageProviderType.OPENAI_COMPAT) maxRefs.coerceIn(0, ImageModelConfig.MAX_DIRECT_EDIT_REFERENCE_LIMIT) else maxRefs.coerceIn(0, ImageModelConfig.DEFAULT_CLOUD_REFERENCE_LIMIT),
        comfyUi = mergedComfy,
        maxRetries = imageProfile.maxRetries?.coerceIn(0, ImageModelConfig.MAX_RETRIES_LIMIT)
            ?: fallback.effectiveMaxRetries(),
        maxConcurrency = imageProfile.maxConcurrency.coerceIn(1, ImageModelConfig.MAX_CONCURRENCY_LIMIT),
        rpmBucketKey = imageProfile.id.trim(),
        rpmLimit = imageProfile.rpmLimit,
        timeoutSec = imageProfile.timeoutSec,
        maxConsecutiveFailures = imageProfile.maxConsecutiveFailures
            ?.coerceIn(1, ImageModelConfig.MAX_CONSECUTIVE_FAILURES_LIMIT)
            ?: fallback.effectiveMaxConsecutiveFailures()
    )
}
