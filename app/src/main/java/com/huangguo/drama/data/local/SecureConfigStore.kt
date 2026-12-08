package com.huangguo.drama.data.local

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.huangguo.drama.domain.model.LlmModelConfig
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
        val raw = prefs[llmConfigKey]
        if (raw.isNullOrBlank()) {
            LlmModelConfig()
        } else {
            runCatching {
                json.decodeFromString<LlmModelConfig>(cipher.decrypt(raw))
            }.getOrDefault(LlmModelConfig())
        }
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
