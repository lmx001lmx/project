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
import com.huangguo.drama.agent.AgentConfigBackup
import com.huangguo.drama.agent.AgentModelSlotStore
import com.huangguo.drama.data.remote.BudgetExceededException
import com.huangguo.drama.domain.model.ImageHostConfig
import com.huangguo.drama.domain.model.ImageModelConfig
import com.huangguo.drama.domain.model.LipSyncModelConfig
import com.huangguo.drama.domain.model.LlmModelConfig
import com.huangguo.drama.domain.model.TtsModelConfig
import com.huangguo.drama.domain.model.VideoModelConfig
import com.huangguo.drama.domain.model.VideoProviderType
import com.huangguo.drama.work.BackgroundNetworkPolicy
import com.huangguo.drama.work.BackgroundWorkPolicy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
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

private val videoConfigsKey = stringPreferencesKey("video_model_configs_encrypted")
private val llmConfigKey = stringPreferencesKey("llm_model_config_encrypted")
private val imageConfigKey = stringPreferencesKey("image_model_config_encrypted")
private val ttsConfigKey = stringPreferencesKey("tts_model_config_encrypted")
private val lipSyncConfigKey = stringPreferencesKey("lipsync_model_config_encrypted")
private val imageHostConfigKey = stringPreferencesKey("image_host_config_encrypted")
private val audioHostConfigKey = stringPreferencesKey("audio_host_config_encrypted")
private val costGovernanceConfigKey = stringPreferencesKey("cost_governance_config_encrypted")
private val encryptedPreferenceKeys: List<Preferences.Key<String>> = listOf(
    videoConfigsKey,
    llmConfigKey,
    imageConfigKey,
    ttsConfigKey,
    lipSyncConfigKey,
    imageHostConfigKey,
    audioHostConfigKey,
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
internal class LegacyConfigMigration(private val cipher: SecretCipher) : DataMigration<Preferences> {
    private fun isCandidate(raw: String?) = raw?.trimStart()?.firstOrNull() in listOf('{', '[')

    override suspend fun shouldMigrate(currentData: Preferences) =
        encryptedPreferenceKeys.any { isCandidate(currentData[it]) }

    override suspend fun migrate(currentData: Preferences): Preferences {
        val updated = currentData.toMutablePreferences()
        for (key in encryptedPreferenceKeys) {
            val raw = currentData[key]?.takeIf(::isCandidate) ?: continue
            try {
                when (key) {
                    videoConfigsKey -> Json.decodeFromString<List<VideoModelConfig>>(raw)
                    llmConfigKey -> Json.decodeFromString<LlmModelConfig>(raw)
                    imageConfigKey -> Json.decodeFromString<ImageModelConfig>(raw)
                    ttsConfigKey -> Json.decodeFromString<TtsModelConfig>(raw)
                    lipSyncConfigKey -> Json.decodeFromString<LipSyncModelConfig>(raw)
                    imageHostConfigKey -> Json.decodeFromString<ImageHostConfig>(raw)
                    audioHostConfigKey -> Json.decodeFromString<AudioHostConfig>(raw)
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

enum class ProductionProfilePreset(val id: String, val label: String, val description: String) {
    DRAFT_LOW_COST("draft", "低成本草稿档", "本地演练/轻量快速出片，关闭口型同步省费"),
    CINEMA_PRODUCTION("cinema", "电影级正式出片档", "优先云端影视引擎与完整配音链路")
}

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
    val networkPolicyId: String = BackgroundNetworkPolicy.UNMETERED_ONLY.id,
    val requireCharging: Boolean = true,
    val requireBatteryNotLow: Boolean = true,
    val minBatteryPercent: Int = BackgroundWorkPolicy.DEFAULT_MIN_BATTERY_PERCENT
) {
    fun toDomain(): BackgroundWorkPolicy = BackgroundWorkPolicy(
        network = BackgroundNetworkPolicy.fromId(networkPolicyId),
        requireCharging = requireCharging,
        requireBatteryNotLow = requireBatteryNotLow,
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

/**
 * 独立音频托管配置（用于对口型/云端音频链路上传 WAV/MP3 获取公网直链）。
 */
@Serializable
data class AudioHostConfig(
    val enabled: Boolean = false,
    val uploadUrl: String = "",
    val apiKey: String = "",
    val authHeaderName: String = "Authorization",
    val authValuePrefix: String = "Bearer ",
    val formFieldName: String = "file",
    val responseUrlJsonPath: String = "data.url",
    val publicUrlOverride: String = ""
) {
    fun isConfigured(): Boolean = enabled && uploadUrl.isNotBlank()
}

/**
 * 成本治理配置（月度/项目预算上限与预警阈值）。
 */
@Serializable
data class CostGovernanceConfig(
    val monthlyBudgetCapCny: Double = 0.0,
    val projectBudgetCapCny: Double = 0.0,
    val warningThresholdPercent: Int = DEFAULT_WARNING_THRESHOLD_PERCENT,
    val hardStopEnabled: Boolean = false
) {
    fun sanitized(): CostGovernanceConfig = copy(
        monthlyBudgetCapCny = if (monthlyBudgetCapCny.isNaN() || monthlyBudgetCapCny < 0.0) 0.0 else monthlyBudgetCapCny,
        projectBudgetCapCny = if (projectBudgetCapCny.isNaN() || projectBudgetCapCny < 0.0) 0.0 else projectBudgetCapCny,
        warningThresholdPercent = warningThresholdPercent.coerceIn(MIN_WARNING_THRESHOLD_PERCENT, MAX_WARNING_THRESHOLD_PERCENT)
    )

    companion object {
        const val MIN_WARNING_THRESHOLD_PERCENT = 10
        const val MAX_WARNING_THRESHOLD_PERCENT = 100
        const val DEFAULT_WARNING_THRESHOLD_PERCENT = 80
    }
}

@Serializable
data class ExportedConfigBundle(
    val schemaVersion: Int = 2,
    val includesSecrets: Boolean = false,
    val activeDefaultProviderId: String = VideoProviderType.LOCAL_DEMO.id,
    val maxVideoConcurrency: Int = 2,
    val videoConfigs: List<VideoModelConfig> = emptyList(),
    val llmConfig: LlmModelConfig? = null,
    val imageConfig: ImageModelConfig? = null,
    val ttsConfig: TtsModelConfig? = null,
    val lipSyncConfig: LipSyncModelConfig? = null,
    val imageHostConfig: ImageHostConfig? = null,
    val audioHostConfig: AudioHostConfig? = null,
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

    @Volatile
    private var agentSlots: AgentModelSlotStore? = null

    fun bindAgentSlots(store: AgentModelSlotStore) {
        agentSlots = store
    }

    private val activeProviderIdKey = stringPreferencesKey("active_default_provider_id")
    private val maxVideoConcurrencyKey = intPreferencesKey("max_video_concurrency")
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
            "无法读取配置，已暂停付费调用，请检查存储后重试。"))
    }

    val videoConfigsFlow: Flow<List<VideoModelConfig>> = safeDataFlow.map { prefs ->
        val video = currentCoroutineContext()[AgentExecutionConfig]?.selectedVideo
        if (video == null) decodeVideoConfigs(prefs[videoConfigsKey]) else listOf(video)
    }

    val llmConfigFlow: Flow<LlmModelConfig> = safeDataFlow.map { prefs ->
        val execution = currentCoroutineContext()[AgentExecutionConfig]
        if (execution == null) decodeOrDefault(prefs[llmConfigKey], LlmModelConfig())
        else checkNotNull(execution.script) { "请先为编剧槽绑定支持 /chat/completions 的 OpenAI 兼容模型" }
    }

    val imageConfigFlow: Flow<ImageModelConfig> = safeDataFlow.map { prefs ->
        currentCoroutineContext()[AgentExecutionConfig]?.selectedImage ?: decodeOrDefault(prefs[imageConfigKey], ImageModelConfig())
    }

    val ttsConfigFlow: Flow<TtsModelConfig> = safeDataFlow.map { prefs ->
        currentCoroutineContext()[AgentExecutionConfig]?.selectedVoice ?: decodeOrDefault(prefs[ttsConfigKey], TtsModelConfig())
    }

    val lipSyncConfigFlow: Flow<LipSyncModelConfig> = safeDataFlow.map { prefs ->
        decodeOrDefault(prefs[lipSyncConfigKey], LipSyncModelConfig())
    }

    val imageHostConfigFlow: Flow<ImageHostConfig> = safeDataFlow.map { prefs ->
        decodeOrDefault(prefs[imageHostConfigKey], ImageHostConfig())
    }

    val audioHostConfigFlow: Flow<AudioHostConfig> = safeDataFlow.map { prefs ->
        decodeOrDefault(prefs[audioHostConfigKey], AudioHostConfig())
    }

    val costGovernanceConfigFlow: Flow<CostGovernanceConfig> = safeDataFlow.map { prefs ->
        decodeOrDefault(prefs[costGovernanceConfigKey], CostGovernanceConfig()).sanitized()
    }

    val maxVideoConcurrencyFlow: Flow<Int> = safeDataFlow.map {
        currentCoroutineContext()[AgentExecutionConfig]?.let { config -> config.concurrency ?: DEFAULT_MAX_VIDEO_CONCURRENCY } ?: videoConcurrency(it)
    }

    private fun videoConcurrency(prefs: Preferences): Int =
        (prefs[maxVideoConcurrencyKey] ?: DEFAULT_MAX_VIDEO_CONCURRENCY)
            .coerceIn(MIN_MAX_VIDEO_CONCURRENCY, MAX_MAX_VIDEO_CONCURRENCY)

    val activeProviderIdFlow: Flow<String> = safeDataFlow.map {
        currentCoroutineContext()[AgentExecutionConfig]?.selectedVideo?.providerType?.id ?: activeProvider(it)
    }

    private fun activeProvider(prefs: Preferences): String {
        val normalized = prefs[activeProviderIdKey]?.trim().orEmpty()
        return if (normalized.isNotEmpty() && VideoProviderType.entries.any { it.id == normalized }) {
            normalized
        } else {
            VideoProviderType.LOCAL_DEMO.id
        }
    }

    val backgroundWorkPolicyFlow: Flow<BackgroundWorkPolicy> = safeDataFlow.map { backgroundPolicy(it) }

    private fun backgroundPolicy(prefs: Preferences): BackgroundWorkPolicy =
        BackgroundWorkPolicy(
            network = BackgroundNetworkPolicy.fromId(prefs[backgroundNetworkPolicyKey]),
            requireCharging = prefs[backgroundRequireChargingKey] ?: true,
            requireBatteryNotLow = prefs[backgroundRequireBatteryNotLowKey] ?: true,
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
            for (key in encryptedPreferenceKeys) {
                val raw = prefs[key]
                if (!raw.isNullOrBlank()) {
                    val result = cipher.decryptWithStatus(raw)
                    if (result.isKeystoreFailure) {
                        if (key == costGovernanceConfigKey) prefs[budgetRecoveryRequired] = true
                        prefs.remove(key)
                        cleared++
                    }
                }
            }
        }
        // The agent vault also owns this alias. Corruption of a preference cannot authorize key rotation.
        return cleared
    }

    internal suspend fun clearAllForTest() {
        appContext.modelConfigDataStore.edit { prefs ->
            prefs.clear()
        }
    }

    suspend fun getVideoConfigs(): List<VideoModelConfig> = videoConfigsFlow.first()

    suspend fun getProviderConfig(providerId: String): VideoModelConfig {
        currentCoroutineContext()[AgentExecutionConfig]?.let { return it.selectedVideo }
        val normalized = providerId.trim()
        val all = getVideoConfigs()
        return all.firstOrNull { it.providerType.id == normalized }
            ?: all.firstOrNull { it.providerType == VideoProviderType.LOCAL_DEMO }
            ?: VideoModelConfig(providerType = VideoProviderType.LOCAL_DEMO)
    }

    /** Only for polling/downloading a task already accepted by this provider. */
    internal suspend fun getResumeProviderConfig(providerId: String): VideoModelConfig {
        val selected = getProviderConfig(providerId)
        if (selected.providerType.id == providerId || currentCoroutineContext()[AgentExecutionConfig] == null) return selected
        return decodeVideoConfigs(safeDataFlow.first()[videoConfigsKey]).firstOrNull { it.providerType.id == providerId }
            ?: VideoModelConfig(VideoProviderType.LOCAL_DEMO)
    }

    suspend fun saveProviderConfig(updated: VideoModelConfig) {
        saveProviderConfigInternal(updated, allowOverwriteInvalidated = false)
    }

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

    private suspend fun saveProviderConfigInternal(
        updated: VideoModelConfig,
        allowOverwriteInvalidated: Boolean
    ) {
        appContext.modelConfigDataStore.edit { prefs ->
            ensureKeystoreHealthyForWrite(
                prefs = prefs,
                targetKey = videoConfigsKey,
                allowOverwriteInvalidated = allowOverwriteInvalidated
            )
            val existingRaw = prefs[videoConfigsKey]
            val current = decodeVideoConfigs(existingRaw).toMutableList()
            val idx = current.indexOfFirst { it.providerType == updated.providerType }
            if (idx >= 0) {
                current[idx] = updated
            } else {
                current.add(updated)
            }
            prefs[videoConfigsKey] = cipher.encrypt(json.encodeToString(current))
        }
    }

    suspend fun setActiveDefaultProvider(providerId: String) {
        val normalized = providerId.trim()
        val validId = VideoProviderType.entries.firstOrNull { it.id == normalized }?.id
            ?: VideoProviderType.LOCAL_DEMO.id
        appContext.modelConfigDataStore.edit { prefs ->
            prefs[activeProviderIdKey] = validId
        }
    }

    suspend fun getLlmConfig(): LlmModelConfig = llmConfigFlow.first()

    suspend fun saveLlmConfig(config: LlmModelConfig) {
        saveEncryptedConfigInternal(llmConfigKey, config, allowOverwriteInvalidated = false)
    }

    suspend fun getImageConfig(): ImageModelConfig = imageConfigFlow.first()

    suspend fun saveImageConfig(config: ImageModelConfig) {
        saveEncryptedConfigInternal(imageConfigKey, config, allowOverwriteInvalidated = false)
    }

    suspend fun getTtsConfig(): TtsModelConfig = ttsConfigFlow.first()

    suspend fun saveTtsConfig(config: TtsModelConfig) {
        saveEncryptedConfigInternal(ttsConfigKey, config, allowOverwriteInvalidated = false)
    }

    suspend fun getLipSyncConfig(): LipSyncModelConfig = lipSyncConfigFlow.first()

    suspend fun saveLipSyncConfig(config: LipSyncModelConfig) {
        saveEncryptedConfigInternal(lipSyncConfigKey, config, allowOverwriteInvalidated = false)
    }

    suspend fun getImageHostConfig(): ImageHostConfig = imageHostConfigFlow.first()

    suspend fun saveImageHostConfig(config: ImageHostConfig) {
        saveEncryptedConfigInternal(imageHostConfigKey, config, allowOverwriteInvalidated = false)
    }

    suspend fun getAudioHostConfig(): AudioHostConfig = audioHostConfigFlow.first()

    suspend fun saveAudioHostConfig(config: AudioHostConfig) {
        saveEncryptedConfigInternal(audioHostConfigKey, config, allowOverwriteInvalidated = false)
    }

    suspend fun getCostGovernanceConfig(): CostGovernanceConfig = costGovernanceConfigFlow.first()

    /** Billing must never mistake a failed DataStore read or an unreadable policy for first use. */
    suspend fun requireCostGovernanceConfig(): CostGovernanceConfig = try {
        readBudget(appContext.modelConfigDataStore.data.first())
    } catch (ce: CancellationException) {
        throw ce
    } catch (_: Exception) {
        throw BudgetExceededException("无法核实预算配置，已暂停付费调用，请检查存储、恢复备份或重新设置预算。")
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

    suspend fun saveMaxVideoConcurrency(limit: Int) {
        val clamped = limit.coerceIn(MIN_MAX_VIDEO_CONCURRENCY, MAX_MAX_VIDEO_CONCURRENCY)
        appContext.modelConfigDataStore.edit { prefs ->
            prefs[maxVideoConcurrencyKey] = clamped
        }
    }

    suspend fun getMaxVideoConcurrency(): Int = maxVideoConcurrencyFlow.first()

    suspend fun getBackgroundWorkPolicy(): BackgroundWorkPolicy = backgroundWorkPolicyFlow.first()

    suspend fun saveBackgroundWorkPolicy(policy: BackgroundWorkPolicy) {
        val safe = policy.sanitized()
        appContext.modelConfigDataStore.edit { prefs ->
            prefs[backgroundNetworkPolicyKey] = safe.network.id
            prefs[backgroundRequireChargingKey] = safe.requireCharging
            prefs[backgroundRequireBatteryNotLowKey] = safe.requireBatteryNotLow
            prefs[backgroundMinBatteryPercentKey] = safe.minBatteryPercent
        }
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
        val stored = decodeForExport(prefs, videoConfigsKey, emptyList<VideoModelConfig>(), includeSecrets)
        val videoConfigs = mergeWithDefaults(stored).map { cfg ->
            if (includeSecrets) cfg else cfg.copy(apiKey = "", secondaryKey = "")
        }
        val llmCfg = decodeForExport(prefs, llmConfigKey, LlmModelConfig(), includeSecrets)
            .let { if (includeSecrets) it else it.copy(apiKey = "") }
        val imgCfg = decodeForExport(prefs, imageConfigKey, ImageModelConfig(), includeSecrets)
            .let { if (includeSecrets) it else it.copy(apiKey = "") }
        val ttsCfg = decodeForExport(prefs, ttsConfigKey, TtsModelConfig(), includeSecrets)
            .let { if (includeSecrets) it else it.copy(apiKey = "") }
        val lipCfg = decodeForExport(prefs, lipSyncConfigKey, LipSyncModelConfig(), includeSecrets).let {
            if (includeSecrets) it else it.copy(apiKey = "", secondaryKey = "")
        }
        val hostCfg = decodeForExport(prefs, imageHostConfigKey, ImageHostConfig(), includeSecrets)
            .let { if (includeSecrets) it else it.copy(apiKey = "") }
        val audioHostCfg = decodeForExport(prefs, audioHostConfigKey, AudioHostConfig(), includeSecrets)
            .let { if (includeSecrets) it else it.copy(apiKey = "") }
        val costCfg = readBudget(prefs)
        val bgPolicy = ExportedBackgroundWorkPolicy.fromDomain(backgroundPolicy(prefs))
        val activeId = activeProvider(prefs)
        val concurrency = videoConcurrency(prefs)

        val bundle = ExportedConfigBundle(
            schemaVersion = 2,
            includesSecrets = includeSecrets,
            activeDefaultProviderId = activeId,
            maxVideoConcurrency = concurrency,
            videoConfigs = videoConfigs,
            llmConfig = llmCfg,
            imageConfig = imgCfg,
            ttsConfig = ttsCfg,
            lipSyncConfig = lipCfg,
            imageHostConfig = hostCfg,
            audioHostConfig = audioHostCfg,
            costGovernanceConfig = costCfg,
            backgroundWorkPolicy = bgPolicy
        )
        val prettyJson = Json(json) { prettyPrint = true }
        return prettyJson.encodeToString(bundle)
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
                    "agentConfig" to Json(json) { encodeDefaults = true }.encodeToJsonElement(agent)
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
            val bundle = Json { ignoreUnknownKeys = true }.decodeFromString<ExportedConfigBundle>(jsonText)
            require(bundle.schemaVersion == 3 && bundle.includesSecrets) { "不支持的加密备份版本" }
            val slots = checkNotNull(agentSlots) { "Agent 模型库未初始化，已取消恢复" }
            val agentFields = fields.getValue("agentConfig") as JsonObject
            require((agentFields.getValue("registry") as JsonObject).keys.containsAll(listOf("profiles", "assignments")))
            require((agentFields.getValue("approvalPolicy") as JsonObject).keys.containsAll(listOf(
                "pauseAfterCharacterPortraits", "pauseOnBudgetLimit", "pauseAfterChapterStoryboard", "budgetCapCny"
            )))
            val agent = Json.decodeFromString<AgentConfigBackup>(agentFields.toString())
            val budget = decodeBudget(fields.getValue("costGovernanceConfig").toString())
            val background = requireNotNull(bundle.backgroundWorkPolicy).toDomain().sanitized()
            require(bundle.videoConfigs.map { it.providerType }.toSet() == VideoProviderType.entries.toSet() &&
                bundle.videoConfigs.size == VideoProviderType.entries.size &&
                bundle.videoConfigs.any { it.providerType.id == bundle.activeDefaultProviderId } &&
                bundle.maxVideoConcurrency in MIN_MAX_VIDEO_CONCURRENCY..MAX_MAX_VIDEO_CONCURRENCY &&
                "activeDefaultProviderId" in fields && "maxVideoConcurrency" in fields) { "视频路由备份不完整" }
            // A full encrypted snapshot replaces even blank keys. Never inherit credentials from the target device.
            val encrypted = buildMap<Preferences.Key<String>, String> {
                put(videoConfigsKey, cipher.encrypt(json.encodeToString(bundle.videoConfigs)))
                put(llmConfigKey, cipher.encrypt(json.encodeToString(requireNotNull(bundle.llmConfig))))
                put(imageConfigKey, cipher.encrypt(json.encodeToString(requireNotNull(bundle.imageConfig))))
                put(ttsConfigKey, cipher.encrypt(json.encodeToString(requireNotNull(bundle.ttsConfig))))
                put(lipSyncConfigKey, cipher.encrypt(json.encodeToString(requireNotNull(bundle.lipSyncConfig))))
                put(imageHostConfigKey, cipher.encrypt(json.encodeToString(requireNotNull(bundle.imageHostConfig))))
                put(audioHostConfigKey, cipher.encrypt(json.encodeToString(requireNotNull(bundle.audioHostConfig))))
                put(costGovernanceConfigKey, cipher.encrypt(budgetJson.encodeToString(budget)))
            }
            slots.restoreEncryptedBackup(agent) {
                appContext.modelConfigDataStore.edit { prefs ->
                    encrypted.forEach { (key, value) -> prefs[key] = value }
                    prefs.remove(budgetRecoveryRequired)
                    prefs[activeProviderIdKey] = bundle.activeDefaultProviderId
                    prefs[maxVideoConcurrencyKey] = bundle.maxVideoConcurrency
                    prefs[backgroundNetworkPolicyKey] = background.network.id
                    prefs[backgroundRequireChargingKey] = background.requireCharging
                    prefs[backgroundRequireBatteryNotLowKey] = background.requireBatteryNotLow
                    prefs[backgroundMinBatteryPercentKey] = background.minBatteryPercent
                }
            }
            Result.success(EncryptedRestoreReport(encrypted.size + 4, true))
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
            val knownKeys = setOf(
                "videoConfigs",
                "llmConfig",
                "imageConfig",
                "ttsConfig",
                "lipSyncConfig",
                "imageHostConfig",
                "audioHostConfig",
                "costGovernanceConfig",
                "backgroundWorkPolicy",
                "maxVideoConcurrency",
                "activeDefaultProviderId"
            )
            if (obj.keys.none { it in knownKeys }) {
                return Result.failure(IllegalArgumentException("未在 JSON 中识别到有效的引擎配置字段"))
            }

            val bundle = json.decodeFromString<ExportedConfigBundle>(trimmed)
            if (bundle.costGovernanceConfig != null) decodeBudget(obj.getValue("costGovernanceConfig").toString())
            // An authenticated restore may overwrite the imported settings, but it must never
            // rotate the alias shared with the agent store or erase unrelated unreadable settings.
            var updatedCount = 0

            appContext.modelConfigDataStore.edit { prefs ->
                if (bundle.videoConfigs.isNotEmpty()) {
                    val existingByType = decodeVideoConfigs(prefs[videoConfigsKey]).associateBy { it.providerType }.toMutableMap()
                    bundle.videoConfigs.forEach { imported ->
                        val existing = existingByType[imported.providerType]
                        val merged = imported.copy(
                            apiKey = inheritSecretIfSameEndpoint(
                                importedSecret = imported.apiKey,
                                importedEndpoint = imported.baseUrl,
                                existingSecret = existing?.apiKey.orEmpty(),
                                existingEndpoint = existing?.baseUrl.orEmpty()
                            ),
                            secondaryKey = inheritSecretIfSameEndpoint(
                                importedSecret = imported.secondaryKey,
                                importedEndpoint = imported.baseUrl,
                                existingSecret = existing?.secondaryKey.orEmpty(),
                                existingEndpoint = existing?.baseUrl.orEmpty()
                            )
                        )
                        existingByType[merged.providerType] = merged
                    }
                    putEncrypted(prefs, videoConfigsKey, existingByType.values.toList(), allowOverwriteInvalidated)
                    updatedCount++
                }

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

                bundle.ttsConfig?.let { imported ->
                    val existing = decodeOrDefault(prefs[ttsConfigKey], TtsModelConfig())
                    putEncrypted(
                        prefs,
                        key = ttsConfigKey,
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

                bundle.lipSyncConfig?.let { imported ->
                    val existing = decodeOrDefault(prefs[lipSyncConfigKey], LipSyncModelConfig())
                    putEncrypted(
                        prefs,
                        key = lipSyncConfigKey,
                        value = imported.copy(
                            apiKey = inheritSecretIfSameEndpoint(
                                importedSecret = imported.apiKey,
                                importedEndpoint = imported.baseUrl,
                                existingSecret = existing.apiKey,
                                existingEndpoint = existing.baseUrl
                            ),
                            secondaryKey = inheritSecretIfSameEndpoint(
                                importedSecret = imported.secondaryKey,
                                importedEndpoint = imported.baseUrl,
                                existingSecret = existing.secondaryKey,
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

                bundle.audioHostConfig?.let { imported ->
                    val existing = decodeOrDefault(prefs[audioHostConfigKey], AudioHostConfig())
                    putEncrypted(
                        prefs,
                        key = audioHostConfigKey,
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
                    val safe = imported.toDomain().sanitized()
                    prefs[backgroundNetworkPolicyKey] = safe.network.id
                    prefs[backgroundRequireChargingKey] = safe.requireCharging
                    prefs[backgroundRequireBatteryNotLowKey] = safe.requireBatteryNotLow
                    prefs[backgroundMinBatteryPercentKey] = safe.minBatteryPercent
                    updatedCount++
                }

                if ("activeDefaultProviderId" in obj && bundle.activeDefaultProviderId.isNotBlank()) {
                    prefs[activeProviderIdKey] = VideoProviderType.entries.firstOrNull {
                        it.id == bundle.activeDefaultProviderId.trim()
                    }?.id ?: VideoProviderType.LOCAL_DEMO.id
                    updatedCount++
                }

                if ("maxVideoConcurrency" in obj) {
                    prefs[maxVideoConcurrencyKey] = bundle.maxVideoConcurrency.coerceIn(MIN_MAX_VIDEO_CONCURRENCY, MAX_MAX_VIDEO_CONCURRENCY)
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
                    "无法核实预算，已暂停付费调用。请恢复 .hgcfg 备份或重新保存预算设置。"
                } else "检测到 ${corruptedKeys.size} 项加密配置密文损坏，请通过 .hgcfg 备份恢复或显式重置。"
            )
            else -> ConfigHealthState(status = ConfigHealthStatus.HEALTHY)
        }
    }

    private fun decodeVideoConfigs(raw: String?): List<VideoModelConfig> {
        val stored = if (raw.isNullOrBlank()) {
            emptyList()
        } else {
            try {
                val decoded = cipher.decrypt(raw).trim()
                if (decoded.isEmpty()) {
                    emptyList()
                } else {
                    json.decodeFromString<List<VideoModelConfig>>(decoded)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                emptyList()
            }
        }
        return mergeWithDefaults(stored)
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

    private fun mergeWithDefaults(stored: List<VideoModelConfig>): List<VideoModelConfig> {
        val byType = stored.associateBy { it.providerType }
        return VideoProviderType.entries.map { type ->
            byType[type] ?: VideoModelConfig(
                providerType = type,
                enabled = type == VideoProviderType.LOCAL_DEMO || type == VideoProviderType.SEEDANCE || type == VideoProviderType.KLING
            )
        }
    }

    companion object {
        private const val MIN_MAX_VIDEO_CONCURRENCY = 1
        private const val MAX_MAX_VIDEO_CONCURRENCY = 3
        private const val DEFAULT_MAX_VIDEO_CONCURRENCY = 2
    }
}
