package com.huangguo.drama.data.local

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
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
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import java.io.IOException

private val Context.modelConfigDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "huangguo_model_configs",
    corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() }
)

enum class ProductionProfilePreset(val id: String, val label: String, val description: String) {
    DRAFT_LOW_COST("draft", "低成本草稿档", "本地演练/轻量快速出片，关闭口型同步省费"),
    CINEMA_PRODUCTION("cinema", "电影级正式出片档", "优先云端影视引擎与完整配音链路")
}

@Serializable
data class ExportedConfigBundle(
    val schemaVersion: Int = 1,
    val includesSecrets: Boolean = false,
    val activeDefaultProviderId: String = VideoProviderType.LOCAL_DEMO.id,
    val maxVideoConcurrency: Int = 2,
    val videoConfigs: List<VideoModelConfig> = emptyList(),
    val llmConfig: LlmModelConfig? = null,
    val imageConfig: ImageModelConfig? = null,
    val ttsConfig: TtsModelConfig? = null,
    val lipSyncConfig: LipSyncModelConfig? = null,
    val imageHostConfig: ImageHostConfig? = null
)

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

    private val videoConfigsKey = stringPreferencesKey("video_model_configs_encrypted")
    private val llmConfigKey = stringPreferencesKey("llm_model_config_encrypted")
    private val activeProviderIdKey = stringPreferencesKey("active_default_provider_id")
    private val imageConfigKey = stringPreferencesKey("image_model_config_encrypted")
    private val ttsConfigKey = stringPreferencesKey("tts_model_config_encrypted")
    private val lipSyncConfigKey = stringPreferencesKey("lipsync_model_config_encrypted")
    private val imageHostConfigKey = stringPreferencesKey("image_host_config_encrypted")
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

    val videoConfigsFlow: Flow<List<VideoModelConfig>> = safeDataFlow.map { prefs ->
        decodeVideoConfigs(prefs[videoConfigsKey])
    }

    val llmConfigFlow: Flow<LlmModelConfig> = safeDataFlow.map { prefs ->
        decodeOrDefault(prefs[llmConfigKey], LlmModelConfig())
    }

    val imageConfigFlow: Flow<ImageModelConfig> = safeDataFlow.map { prefs ->
        decodeOrDefault(prefs[imageConfigKey], ImageModelConfig())
    }

    val ttsConfigFlow: Flow<TtsModelConfig> = safeDataFlow.map { prefs ->
        decodeOrDefault(prefs[ttsConfigKey], TtsModelConfig())
    }

    val lipSyncConfigFlow: Flow<LipSyncModelConfig> = safeDataFlow.map { prefs ->
        decodeOrDefault(prefs[lipSyncConfigKey], LipSyncModelConfig())
    }

    val imageHostConfigFlow: Flow<ImageHostConfig> = safeDataFlow.map { prefs ->
        decodeOrDefault(prefs[imageHostConfigKey], ImageHostConfig())
    }

    val maxVideoConcurrencyFlow: Flow<Int> = safeDataFlow.map { prefs ->
        (prefs[maxVideoConcurrencyKey] ?: DEFAULT_MAX_VIDEO_CONCURRENCY)
            .coerceIn(MIN_MAX_VIDEO_CONCURRENCY, MAX_MAX_VIDEO_CONCURRENCY)
    }

    val activeProviderIdFlow: Flow<String> = safeDataFlow.map { prefs ->
        val normalized = prefs[activeProviderIdKey]?.trim().orEmpty()
        if (normalized.isNotEmpty() && VideoProviderType.entries.any { it.id == normalized }) {
            normalized
        } else {
            VideoProviderType.LOCAL_DEMO.id
        }
    }

    val backgroundWorkPolicyFlow: Flow<BackgroundWorkPolicy> = safeDataFlow.map { prefs ->
        BackgroundWorkPolicy(
            network = BackgroundNetworkPolicy.fromId(prefs[backgroundNetworkPolicyKey]),
            requireCharging = prefs[backgroundRequireChargingKey] ?: true,
            requireBatteryNotLow = prefs[backgroundRequireBatteryNotLowKey] ?: true,
            minBatteryPercent = prefs[backgroundMinBatteryPercentKey]
                ?: BackgroundWorkPolicy.DEFAULT_MIN_BATTERY_PERCENT
        ).sanitized()
    }

    suspend fun getVideoConfigs(): List<VideoModelConfig> = videoConfigsFlow.first()

    suspend fun getProviderConfig(providerId: String): VideoModelConfig {
        val normalized = providerId.trim()
        val all = getVideoConfigs()
        return all.firstOrNull { it.providerType.id == normalized }
            ?: all.firstOrNull { it.providerType == VideoProviderType.LOCAL_DEMO }
            ?: VideoModelConfig(providerType = VideoProviderType.LOCAL_DEMO)
    }

    suspend fun saveProviderConfig(updated: VideoModelConfig) {
        appContext.modelConfigDataStore.edit { prefs ->
            val current = decodeVideoConfigs(prefs[videoConfigsKey]).toMutableList()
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
        val payload = cipher.encrypt(json.encodeToString(config))
        appContext.modelConfigDataStore.edit { prefs ->
            prefs[llmConfigKey] = payload
        }
    }

    suspend fun getImageConfig(): ImageModelConfig = imageConfigFlow.first()

    suspend fun saveImageConfig(config: ImageModelConfig) {
        val payload = cipher.encrypt(json.encodeToString(config))
        appContext.modelConfigDataStore.edit { prefs ->
            prefs[imageConfigKey] = payload
        }
    }

    suspend fun getTtsConfig(): TtsModelConfig = ttsConfigFlow.first()

    suspend fun saveTtsConfig(config: TtsModelConfig) {
        val payload = cipher.encrypt(json.encodeToString(config))
        appContext.modelConfigDataStore.edit { prefs ->
            prefs[ttsConfigKey] = payload
        }
    }

    suspend fun getLipSyncConfig(): LipSyncModelConfig = lipSyncConfigFlow.first()

    suspend fun saveLipSyncConfig(config: LipSyncModelConfig) {
        val payload = cipher.encrypt(json.encodeToString(config))
        appContext.modelConfigDataStore.edit { prefs ->
            prefs[lipSyncConfigKey] = payload
        }
    }

    suspend fun getImageHostConfig(): ImageHostConfig = imageHostConfigFlow.first()

    suspend fun saveImageHostConfig(config: ImageHostConfig) {
        val payload = cipher.encrypt(json.encodeToString(config))
        appContext.modelConfigDataStore.edit { prefs ->
            prefs[imageHostConfigKey] = payload
        }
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

    suspend fun exportSanitizedConfigJson(includeSecrets: Boolean = false): String {
        val videoConfigs = getVideoConfigs().map { cfg ->
            if (includeSecrets) cfg else cfg.copy(apiKey = "", secondaryKey = "")
        }
        val llmCfg = getLlmConfig().let { if (includeSecrets) it else it.copy(apiKey = "") }
        val imgCfg = getImageConfig().let { if (includeSecrets) it else it.copy(apiKey = "") }
        val ttsCfg = getTtsConfig().let { if (includeSecrets) it else it.copy(apiKey = "") }
        val lipCfg = getLipSyncConfig().let {
            if (includeSecrets) it else it.copy(apiKey = "", secondaryKey = "")
        }
        val hostCfg = getImageHostConfig().let { if (includeSecrets) it else it.copy(apiKey = "") }
        val activeId = activeProviderIdFlow.first()
        val concurrency = getMaxVideoConcurrency()

        val bundle = ExportedConfigBundle(
            schemaVersion = 1,
            includesSecrets = includeSecrets,
            activeDefaultProviderId = activeId,
            maxVideoConcurrency = concurrency,
            videoConfigs = videoConfigs,
            llmConfig = llmCfg,
            imageConfig = imgCfg,
            ttsConfig = ttsCfg,
            lipSyncConfig = lipCfg,
            imageHostConfig = hostCfg
        )
        val prettyJson = Json(json) { prettyPrint = true }
        return prettyJson.encodeToString(bundle)
    }

    suspend fun importConfigJson(jsonText: String): Result<Int> {
        val trimmed = jsonText.trim()
        if (trimmed.isEmpty()) {
            return Result.failure(IllegalArgumentException("配置 JSON 不能为空"))
        }
        return try {
            val element = json.parseToJsonElement(trimmed)
            val obj = element as? JsonObject
                ?: return Result.failure(IllegalArgumentException("配置 JSON 顶层必须是对象"))
            val knownKeys = setOf(
                "videoConfigs",
                "llmConfig",
                "imageConfig",
                "ttsConfig",
                "lipSyncConfig",
                "imageHostConfig",
                "maxVideoConcurrency",
                "activeDefaultProviderId"
            )
            if (obj.keys.none { it in knownKeys }) {
                return Result.failure(IllegalArgumentException("未在 JSON 中识别到有效的引擎配置字段"))
            }

            val bundle = json.decodeFromString<ExportedConfigBundle>(trimmed)
            var updatedCount = 0

            if (bundle.videoConfigs.isNotEmpty()) {
                val existingByType = getVideoConfigs().associateBy { it.providerType }
                bundle.videoConfigs.forEach { imported ->
                    val existing = existingByType[imported.providerType]
                    val merged = imported.copy(
                        apiKey = imported.apiKey.ifBlank { existing?.apiKey.orEmpty() },
                        secondaryKey = imported.secondaryKey.ifBlank { existing?.secondaryKey.orEmpty() }
                    )
                    saveProviderConfig(merged)
                }
                updatedCount++
            }

            bundle.llmConfig?.let { imported ->
                val existing = getLlmConfig()
                saveLlmConfig(imported.copy(apiKey = imported.apiKey.ifBlank { existing.apiKey }))
                updatedCount++
            }

            bundle.imageConfig?.let { imported ->
                val existing = getImageConfig()
                saveImageConfig(imported.copy(apiKey = imported.apiKey.ifBlank { existing.apiKey }))
                updatedCount++
            }

            bundle.ttsConfig?.let { imported ->
                val existing = getTtsConfig()
                saveTtsConfig(imported.copy(apiKey = imported.apiKey.ifBlank { existing.apiKey }))
                updatedCount++
            }

            bundle.lipSyncConfig?.let { imported ->
                val existing = getLipSyncConfig()
                saveLipSyncConfig(
                    imported.copy(
                        apiKey = imported.apiKey.ifBlank { existing.apiKey },
                        secondaryKey = imported.secondaryKey.ifBlank { existing.secondaryKey }
                    )
                )
                updatedCount++
            }

            bundle.imageHostConfig?.let { imported ->
                val existing = getImageHostConfig()
                saveImageHostConfig(imported.copy(apiKey = imported.apiKey.ifBlank { existing.apiKey }))
                updatedCount++
            }

            if ("activeDefaultProviderId" in obj && bundle.activeDefaultProviderId.isNotBlank()) {
                setActiveDefaultProvider(bundle.activeDefaultProviderId)
                updatedCount++
            }

            if ("maxVideoConcurrency" in obj) {
                saveMaxVideoConcurrency(bundle.maxVideoConcurrency)
                updatedCount++
            }

            Result.success(updatedCount)
        } catch (ce: CancellationException) {
            throw ce
        } catch (err: Exception) {
            Result.failure(err)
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
