package com.huangguo.drama.data.local

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.huangguo.drama.domain.model.ImageHostConfig
import com.huangguo.drama.domain.model.ImageModelConfig
import com.huangguo.drama.domain.model.LipSyncModelConfig
import com.huangguo.drama.domain.model.LlmModelConfig
import com.huangguo.drama.domain.model.TtsModelConfig
import com.huangguo.drama.domain.model.VideoModelConfig
import com.huangguo.drama.domain.model.VideoProviderType
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

private val Context.modelConfigDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "huangguo_model_configs"
)

class SecureConfigStore(
    private val context: Context,
    private val cipher: SecretCipher = AndroidKeystoreCipher(),
    private val json: Json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }
) {
    private val videoConfigsKey = stringPreferencesKey("video_model_configs_encrypted")
    private val llmConfigKey = stringPreferencesKey("llm_model_config_encrypted")
    private val activeProviderIdKey = stringPreferencesKey("active_default_provider_id")
    private val imageConfigKey = stringPreferencesKey("image_model_config_encrypted")
    private val ttsConfigKey = stringPreferencesKey("tts_model_config_encrypted")
    private val lipSyncConfigKey = stringPreferencesKey("lipsync_model_config_encrypted")
    private val imageHostConfigKey = stringPreferencesKey("image_host_config_encrypted")

    val videoConfigsFlow: Flow<List<VideoModelConfig>> = context.modelConfigDataStore.data.map { prefs ->
        val raw = prefs[videoConfigsKey]
        val stored = if (raw.isNullOrBlank()) {
            emptyList()
        } else {
            runCatching {
                val decoded = cipher.decrypt(raw)
                json.decodeFromString<List<VideoModelConfig>>(decoded)
            }.getOrDefault(emptyList())
        }
        mergeWithDefaults(stored)
    }

    val llmConfigFlow: Flow<LlmModelConfig> = context.modelConfigDataStore.data.map { prefs ->
        decodeOrDefault(prefs[llmConfigKey], LlmModelConfig())
    }

    val imageConfigFlow: Flow<ImageModelConfig> = context.modelConfigDataStore.data.map { prefs ->
        decodeOrDefault(prefs[imageConfigKey], ImageModelConfig())
    }

    val ttsConfigFlow: Flow<TtsModelConfig> = context.modelConfigDataStore.data.map { prefs ->
        decodeOrDefault(prefs[ttsConfigKey], TtsModelConfig())
    }

    val lipSyncConfigFlow: Flow<LipSyncModelConfig> = context.modelConfigDataStore.data.map { prefs ->
        decodeOrDefault(prefs[lipSyncConfigKey], LipSyncModelConfig())
    }

    val imageHostConfigFlow: Flow<ImageHostConfig> = context.modelConfigDataStore.data.map { prefs ->
        decodeOrDefault(prefs[imageHostConfigKey], ImageHostConfig())
    }

    val activeProviderIdFlow: Flow<String> = context.modelConfigDataStore.data.map { prefs ->
        prefs[activeProviderIdKey] ?: VideoProviderType.LOCAL_DEMO.id
    }

    suspend fun getVideoConfigs(): List<VideoModelConfig> = videoConfigsFlow.first()

    suspend fun getProviderConfig(providerId: String): VideoModelConfig {
        val all = getVideoConfigs()
        return all.firstOrNull { it.providerType.id == providerId }
            ?: VideoModelConfig(providerType = VideoProviderType.LOCAL_DEMO)
    }

    suspend fun saveProviderConfig(updated: VideoModelConfig) {
        val current = getVideoConfigs().toMutableList()
        val idx = current.indexOfFirst { it.providerType == updated.providerType }
        if (idx >= 0) {
            current[idx] = updated
        } else {
            current.add(updated)
        }
        val payload = cipher.encrypt(json.encodeToString(current))
        context.modelConfigDataStore.edit { prefs ->
            prefs[videoConfigsKey] = payload
        }
    }

    suspend fun setActiveDefaultProvider(providerId: String) {
        context.modelConfigDataStore.edit { prefs ->
            prefs[activeProviderIdKey] = providerId
        }
    }

    suspend fun getLlmConfig(): LlmModelConfig = llmConfigFlow.first()

    suspend fun saveLlmConfig(config: LlmModelConfig) {
        val payload = cipher.encrypt(json.encodeToString(config))
        context.modelConfigDataStore.edit { prefs ->
            prefs[llmConfigKey] = payload
        }
    }

    suspend fun getImageConfig(): ImageModelConfig = imageConfigFlow.first()

    suspend fun saveImageConfig(config: ImageModelConfig) {
        val payload = cipher.encrypt(json.encodeToString(config))
        context.modelConfigDataStore.edit { prefs ->
            prefs[imageConfigKey] = payload
        }
    }

    suspend fun getTtsConfig(): TtsModelConfig = ttsConfigFlow.first()

    suspend fun saveTtsConfig(config: TtsModelConfig) {
        val payload = cipher.encrypt(json.encodeToString(config))
        context.modelConfigDataStore.edit { prefs ->
            prefs[ttsConfigKey] = payload
        }
    }

    suspend fun getLipSyncConfig(): LipSyncModelConfig = lipSyncConfigFlow.first()

    suspend fun saveLipSyncConfig(config: LipSyncModelConfig) {
        val payload = cipher.encrypt(json.encodeToString(config))
        context.modelConfigDataStore.edit { prefs ->
            prefs[lipSyncConfigKey] = payload
        }
    }

    suspend fun getImageHostConfig(): ImageHostConfig = imageHostConfigFlow.first()

    suspend fun saveImageHostConfig(config: ImageHostConfig) {
        val payload = cipher.encrypt(json.encodeToString(config))
        context.modelConfigDataStore.edit { prefs ->
            prefs[imageHostConfigKey] = payload
        }
    }

    private inline fun <reified T> decodeOrDefault(raw: String?, default: T): T {
        if (raw.isNullOrBlank()) return default
        return runCatching {
            json.decodeFromString<T>(cipher.decrypt(raw))
        }.getOrDefault(default)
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
