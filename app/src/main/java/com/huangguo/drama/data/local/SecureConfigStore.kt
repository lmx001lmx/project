package com.huangguo.drama.data.local

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.huangguo.drama.domain.model.ImageHostConfig
import com.huangguo.drama.domain.model.ImageModelConfig
import com.huangguo.drama.domain.model.LipSyncModelConfig
import com.huangguo.drama.domain.model.LlmModelConfig
import com.huangguo.drama.domain.model.TtsModelConfig
import com.huangguo.drama.domain.model.VideoModelConfig
import com.huangguo.drama.domain.model.VideoProviderType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.IOException

private val Context.modelConfigDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "huangguo_model_configs",
    corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() }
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

    val activeProviderIdFlow: Flow<String> = safeDataFlow.map { prefs ->
        val normalized = prefs[activeProviderIdKey]?.trim().orEmpty()
        if (normalized.isNotEmpty() && VideoProviderType.entries.any { it.id == normalized }) {
            normalized
        } else {
            VideoProviderType.LOCAL_DEMO.id
        }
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
}
