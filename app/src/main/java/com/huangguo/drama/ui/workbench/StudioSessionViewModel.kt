package com.huangguo.drama.ui.workbench

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Wave-10 Studio session ViewModel backed by [SavedStateHandle] so core workbench navigation,
 * episode selection, shot filter, multi-select state, highlight target, and publish platform
 * survive configuration changes and process death.
 */
class StudioSessionViewModel(
    private val savedStateHandle: SavedStateHandle = SavedStateHandle()
) : ViewModel() {

    val selectedTab: StateFlow<Int> =
        savedStateHandle.getStateFlow(KEY_SELECTED_TAB, DEFAULT_TAB)

    val selectedEpisodeId: StateFlow<String?> =
        savedStateHandle.getStateFlow(KEY_SELECTED_EPISODE_ID, null)

    val shotStatusFilter: StateFlow<String> =
        savedStateHandle.getStateFlow(KEY_SHOT_STATUS_FILTER, DEFAULT_SHOT_STATUS_FILTER)

    val wave8MultiSelectMode: StateFlow<Boolean> =
        savedStateHandle.getStateFlow(KEY_WAVE8_MULTI_SELECT_MODE, false)

    private val _selectedShotIds = MutableStateFlow(readPersistedShotIds())
    val selectedShotIds: StateFlow<Set<String>> = _selectedShotIds.asStateFlow()

    val pendingHighlightShotId: StateFlow<String?> =
        savedStateHandle.getStateFlow(KEY_PENDING_HIGHLIGHT_SHOT_ID, null)

    val selectedPublishPlatform: StateFlow<String> =
        savedStateHandle.getStateFlow(KEY_SELECTED_PUBLISH_PLATFORM, DEFAULT_PUBLISH_PLATFORM)

    fun selectTab(tabIndex: Int) {
        savedStateHandle[KEY_SELECTED_TAB] = tabIndex.coerceAtLeast(0)
    }

    fun selectEpisode(episodeId: String?) {
        val normalized = episodeId?.trim()?.takeIf { it.isNotEmpty() }
        val previous = savedStateHandle.get<String?>(KEY_SELECTED_EPISODE_ID)
        savedStateHandle[KEY_SELECTED_EPISODE_ID] = normalized
        if (previous != normalized) {
            exitMultiSelect()
        }
    }

    fun setShotStatusFilter(filter: String) {
        savedStateHandle[KEY_SHOT_STATUS_FILTER] = filter.trim().ifEmpty { DEFAULT_SHOT_STATUS_FILTER }
    }

    fun enterMultiSelect(initialShotId: String? = null) {
        savedStateHandle[KEY_WAVE8_MULTI_SELECT_MODE] = true
        val normalized = initialShotId?.trim()?.takeIf { it.isNotEmpty() }
        if (normalized != null) {
            persistSelectedShotIds(_selectedShotIds.value + normalized)
        }
    }

    fun exitMultiSelect() {
        savedStateHandle[KEY_WAVE8_MULTI_SELECT_MODE] = false
        persistSelectedShotIds(emptySet())
    }

    fun toggleShotSelection(shotId: String) {
        val normalized = shotId.trim()
        if (normalized.isEmpty()) return
        if (!wave8MultiSelectMode.value) {
            savedStateHandle[KEY_WAVE8_MULTI_SELECT_MODE] = true
        }
        val current = _selectedShotIds.value
        val next = if (normalized in current) current - normalized else current + normalized
        persistSelectedShotIds(next)
    }

    fun selectAllShots(shotIds: Collection<String>) {
        val normalized = shotIds
            .mapNotNull { it.trim().takeIf(String::isNotEmpty) }
            .toCollection(LinkedHashSet())
        if (normalized.isNotEmpty() && !wave8MultiSelectMode.value) {
            savedStateHandle[KEY_WAVE8_MULTI_SELECT_MODE] = true
        }
        persistSelectedShotIds(normalized)
    }

    fun setPendingHighlightShot(shotId: String?) {
        savedStateHandle[KEY_PENDING_HIGHLIGHT_SHOT_ID] = shotId?.trim()?.takeIf { it.isNotEmpty() }
    }

    fun consumePendingHighlightShot(): String? {
        val current = savedStateHandle.get<String?>(KEY_PENDING_HIGHLIGHT_SHOT_ID)
        if (current != null) {
            savedStateHandle[KEY_PENDING_HIGHLIGHT_SHOT_ID] = null
        }
        return current
    }

    fun setPublishPlatform(platform: String) {
        savedStateHandle[KEY_SELECTED_PUBLISH_PLATFORM] = platform.trim().ifEmpty { DEFAULT_PUBLISH_PLATFORM }
    }

    private fun readPersistedShotIds(): Set<String> {
        val stored = savedStateHandle.get<ArrayList<String>>(KEY_SELECTED_SHOT_IDS).orEmpty()
        return stored.mapNotNull { it.trim().takeIf(String::isNotEmpty) }.toCollection(LinkedHashSet())
    }

    private fun persistSelectedShotIds(ids: Set<String>) {
        val ordered = ids.mapNotNull { it.trim().takeIf(String::isNotEmpty) }.toCollection(LinkedHashSet())
        savedStateHandle[KEY_SELECTED_SHOT_IDS] = ArrayList(ordered)
        _selectedShotIds.value = ordered.toSet()
    }

    companion object {
        const val KEY_SELECTED_TAB = "studio_selected_tab"
        const val KEY_SELECTED_EPISODE_ID = "studio_selected_episode_id"
        const val KEY_SHOT_STATUS_FILTER = "studio_shot_status_filter"
        const val KEY_WAVE8_MULTI_SELECT_MODE = "studio_wave8_multi_select_mode"
        const val KEY_SELECTED_SHOT_IDS = "studio_selected_shot_ids"
        const val KEY_PENDING_HIGHLIGHT_SHOT_ID = "studio_pending_highlight_shot_id"
        const val KEY_SELECTED_PUBLISH_PLATFORM = "studio_selected_publish_platform"

        const val DEFAULT_TAB = 0
        const val DEFAULT_SHOT_STATUS_FILTER = "ALL"
        const val DEFAULT_PUBLISH_PLATFORM = "BILIBILI_1080P"
    }
}
