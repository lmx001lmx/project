package com.huangguo.drama.ui.workbench

import com.huangguo.drama.domain.model.StoryboardShot

const val WAVE8_BATCH_BAR_TAG = "wave8_storyboard_batch_bar"
const val WAVE8_BATCH_SELECT_ALL_TAG = "wave8_batch_select_all"
const val WAVE8_BATCH_CLEAR_TAG = "wave8_batch_clear"
const val WAVE8_BATCH_EXIT_TAG = "wave8_batch_exit"
const val WAVE8_BATCH_LOCK_TAG = "wave8_batch_lock"
const val WAVE8_BATCH_UNLOCK_TAG = "wave8_batch_unlock"
const val WAVE8_BATCH_DELETE_TAG = "wave8_batch_delete"
const val WAVE8_BATCH_DELETE_CONFIRM_TAG = "wave8_batch_delete_confirm"

const val WAVE8_SHOT_ACTION_ROW_TAG = "wave8_shot_action_row"
const val WAVE8_ACTION_SPLIT_TAG = "wave8_action_split"
const val WAVE8_ACTION_MERGE_NEXT_TAG = "wave8_action_merge_next"
const val WAVE8_ACTION_MOVE_UP_TAG = "wave8_action_move_up"
const val WAVE8_ACTION_MOVE_DOWN_TAG = "wave8_action_move_down"
const val WAVE8_ACTION_AI_REWRITE_TAG = "wave8_action_ai_rewrite"

/**
 * Wave-8 分镜多选状态容器（纯不可变值对象，便于单测与 Compose 状态驱动）。
 */
data class Wave8StoryboardSelectionState(
    val isSelectionMode: Boolean = false,
    val selectedShotIds: Set<String> = emptySet()
) {
    val selectionCount: Int
        get() = selectedShotIds.size

    val hasSelection: Boolean
        get() = selectedShotIds.isNotEmpty()

    fun isSelected(shotId: String): Boolean {
        val cleanId = shotId.trim()
        return cleanId.isNotEmpty() && cleanId in selectedShotIds
    }

    fun enterSelectionMode(initialShotId: String? = null): Wave8StoryboardSelectionState {
        val cleanId = initialShotId?.trim().orEmpty()
        val nextIds = if (cleanId.isNotEmpty()) selectedShotIds + cleanId else selectedShotIds
        return copy(isSelectionMode = true, selectedShotIds = nextIds)
    }

    fun exitSelectionMode(): Wave8StoryboardSelectionState =
        Wave8StoryboardSelectionState(isSelectionMode = false, selectedShotIds = emptySet())

    fun toggle(shotId: String): Wave8StoryboardSelectionState {
        val cleanId = shotId.trim()
        if (cleanId.isEmpty()) return this
        val nextIds = if (cleanId in selectedShotIds) {
            selectedShotIds - cleanId
        } else {
            selectedShotIds + cleanId
        }
        return copy(
            isSelectionMode = true,
            selectedShotIds = nextIds
        )
    }

    fun selectAll(shotIds: Collection<String>): Wave8StoryboardSelectionState {
        val normalized = LinkedHashSet<String>()
        for (raw in shotIds) {
            val clean = raw.trim()
            if (clean.isNotEmpty()) normalized.add(clean)
        }
        return copy(
            isSelectionMode = isSelectionMode || normalized.isNotEmpty(),
            selectedShotIds = normalized
        )
    }

    fun clear(): Wave8StoryboardSelectionState = copy(selectedShotIds = emptySet())

    fun pruneMissing(validShotIds: Collection<String>): Wave8StoryboardSelectionState {
        val validSet = validShotIds.asSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .toSet()
        val retained = selectedShotIds.filterTo(LinkedHashSet()) { it in validSet }
        return if (retained.size == selectedShotIds.size) this else copy(selectedShotIds = retained)
    }

    fun isAllSelected(allShotIds: Collection<String>): Boolean {
        val validSet = allShotIds.asSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .toSet()
        return validSet.isNotEmpty() && validSet.all { it in selectedShotIds }
    }

    fun orderedSelectedIds(orderedShotIds: List<String>): List<String> {
        if (selectedShotIds.isEmpty()) return emptyList()
        val result = ArrayList<String>(selectedShotIds.size)
        val seen = HashSet<String>()
        for (raw in orderedShotIds) {
            val clean = raw.trim()
            if (clean in selectedShotIds && seen.add(clean)) {
                result.add(clean)
            }
        }
        for (id in selectedShotIds) {
            if (seen.add(id)) {
                result.add(id)
            }
        }
        return result
    }
}

/**
 * 单镜操作可用性快照（供卡片渲染与纯逻辑单测共用）。
 */
data class Wave8ShotActionEligibility(
    val canSplit: Boolean,
    val canMergeNext: Boolean,
    val canMoveUp: Boolean,
    val canMoveDown: Boolean,
    val isLocked: Boolean
)

/**
 * 判断指定分镜是否可上移（按 `shotIndex` 排序后非首镜且非忙碌）。
 */
fun canMoveShotUp(
    shots: List<StoryboardShot>,
    shotId: String,
    isBusy: Boolean = false
): Boolean {
    if (isBusy || shotId.isBlank()) return false
    val ordered = shots.sortedBy { it.shotIndex }
    val idx = ordered.indexOfFirst { it.id == shotId }
    return idx > 0
}

/**
 * 判断指定分镜是否可下移（按 `shotIndex` 排序后非末镜且非忙碌）。
 */
fun canMoveShotDown(
    shots: List<StoryboardShot>,
    shotId: String,
    isBusy: Boolean = false
): Boolean {
    if (isBusy || shotId.isBlank()) return false
    val ordered = shots.sortedBy { it.shotIndex }
    val idx = ordered.indexOfFirst { it.id == shotId }
    return idx in 0 until ordered.lastIndex
}

/**
 * 判断指定分镜是否可与下一镜合并：
 * - 非忙碌且存在同剧集/同项目的下一相邻镜
 * - 当前镜与下一镜均未锁定
 */
fun canMergeShotWithNext(
    shots: List<StoryboardShot>,
    shotId: String,
    lockedShotIds: Set<String> = emptySet(),
    isBusy: Boolean = false
): Boolean {
    if (isBusy || shotId.isBlank()) return false
    val ordered = shots.sortedBy { it.shotIndex }
    val idx = ordered.indexOfFirst { it.id == shotId }
    if (idx < 0 || idx >= ordered.lastIndex) return false
    val current = ordered[idx]
    val next = ordered[idx + 1]
    if (current.episodeId != next.episodeId || current.projectId != next.projectId) return false
    return current.id !in lockedShotIds && next.id !in lockedShotIds
}

/**
 * 判断指定分镜是否可拆分（未锁定且非忙碌）。
 */
fun canSplitShot(
    shotId: String,
    lockedShotIds: Set<String> = emptySet(),
    isBusy: Boolean = false
): Boolean = !isBusy && shotId.isNotBlank() && shotId !in lockedShotIds

/**
 * 一次性计算单镜在 Wave-8 操作条中的所有可用性状态。
 */
fun resolveWave8ShotActionEligibility(
    shots: List<StoryboardShot>,
    shot: StoryboardShot,
    lockedShotIds: Set<String> = emptySet(),
    isBusy: Boolean = false
): Wave8ShotActionEligibility {
    val isLocked = shot.id in lockedShotIds
    return Wave8ShotActionEligibility(
        canSplit = canSplitShot(shot.id, lockedShotIds, isBusy),
        canMergeNext = canMergeShotWithNext(shots, shot.id, lockedShotIds, isBusy),
        canMoveUp = canMoveShotUp(shots, shot.id, isBusy),
        canMoveDown = canMoveShotDown(shots, shot.id, isBusy),
        isLocked = isLocked
    )
}
