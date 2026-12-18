package com.huangguo.drama.ui.agent

import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.lifecycle.ViewModel
import com.huangguo.drama.agent.AgentModelProfile
import kotlinx.serialization.json.Json

internal val AgentModelProfileStateSaver = Saver<MutableState<AgentModelProfile?>, String>(
    save = { state -> state.value?.let { Json.encodeToString(AgentModelProfile.serializer(), it) }.orEmpty() },
    restore = { encoded ->
        mutableStateOf(encoded.takeIf { it.isNotEmpty() }?.let { Json.decodeFromString(AgentModelProfile.serializer(), it) })
    }
)

internal class AgentModelEditorMemory : ViewModel() {
    private var identity: Triple<String, String, String>? = null
    private val apiKey = mutableStateOf("")

    fun keyFor(editorId: String, provider: String, baseUrl: String): MutableState<String> {
        val next = Triple(editorId, provider, baseUrl)
        if (identity != next) {
            apiKey.value = ""
            identity = next
        }
        return apiKey
    }

    fun clear() {
        apiKey.value = ""
        identity = null
    }

    override fun onCleared() = clear()
}
