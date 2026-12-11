package com.huangguo.drama.ui.workbench

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowDropDown
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.huangguo.drama.domain.model.ShotTake
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.domain.model.VideoProviderType
import com.huangguo.drama.ui.components.HuangguoIcons
import com.huangguo.drama.ui.theme.HuangguoColors

const val WAVE8_MIN_SHOT_DURATION_SECONDS = 1
const val WAVE8_MAX_SHOT_DURATION_SECONDS = 30
val WAVE8_PRESET_DURATIONS_SECONDS: List<Int> = listOf(3, 5, 8, 10, 15)

const val WAVE8_BATCH_BAR_TAG = "wave8_storyboard_batch_bar"
const val WAVE8_BATCH_SELECT_ALL_TAG = "wave8_batch_select_all"
const val WAVE8_BATCH_CLEAR_TAG = "wave8_batch_clear"
const val WAVE8_BATCH_EXIT_TAG = "wave8_batch_exit"
const val WAVE8_BATCH_LOCK_TAG = "wave8_batch_lock"
const val WAVE8_BATCH_UNLOCK_TAG = "wave8_batch_unlock"
const val WAVE8_BATCH_PROVIDER_TAG = "wave8_batch_provider"
const val WAVE8_BATCH_DURATION_TAG = "wave8_batch_duration"
const val WAVE8_BATCH_DELETE_TAG = "wave8_batch_delete"
const val WAVE8_BATCH_DURATION_INPUT_TAG = "wave8_batch_duration_input"
const val WAVE8_BATCH_DURATION_CONFIRM_TAG = "wave8_batch_duration_confirm"
const val WAVE8_BATCH_DELETE_CONFIRM_TAG = "wave8_batch_delete_confirm"

const val WAVE8_SHOT_ACTION_ROW_TAG = "wave8_shot_action_row"
const val WAVE8_ACTION_SPLIT_TAG = "wave8_action_split"
const val WAVE8_ACTION_MERGE_NEXT_TAG = "wave8_action_merge_next"
const val WAVE8_ACTION_MOVE_UP_TAG = "wave8_action_move_up"
const val WAVE8_ACTION_MOVE_DOWN_TAG = "wave8_action_move_down"
const val WAVE8_ACTION_AI_REWRITE_TAG = "wave8_action_ai_rewrite"
const val WAVE8_ACTION_IMPORT_AUDIO_TAG = "wave8_action_import_audio"
const val WAVE8_ACTION_ROLLBACK_LIPSYNC_TAG = "wave8_action_rollback_lipsync"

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
 * 批量时长输入校验结果。
 */
data class Wave8DurationValidationResult(
    val isValid: Boolean,
    val durationSeconds: Int? = null,
    val errorMessage: String? = null
)

/**
 * 校验整数形式的分镜时长是否在合法范围（1..30 秒）。
 */
fun validateWave8BatchDuration(durationSeconds: Int): Wave8DurationValidationResult = when {
    durationSeconds < WAVE8_MIN_SHOT_DURATION_SECONDS -> Wave8DurationValidationResult(
        isValid = false,
        durationSeconds = null,
        errorMessage = "分镜时长必须不少于 ${WAVE8_MIN_SHOT_DURATION_SECONDS} 秒"
    )
    durationSeconds > WAVE8_MAX_SHOT_DURATION_SECONDS -> Wave8DurationValidationResult(
        isValid = false,
        durationSeconds = null,
        errorMessage = "分镜时长不能超过 ${WAVE8_MAX_SHOT_DURATION_SECONDS} 秒"
    )
    else -> Wave8DurationValidationResult(
        isValid = true,
        durationSeconds = durationSeconds,
        errorMessage = null
    )
}

/**
 * 校验文本输入形式的分镜时长。
 */
fun validateWave8BatchDuration(rawInput: String): Wave8DurationValidationResult {
    val trimmed = rawInput.trim()
    if (trimmed.isEmpty()) {
        return Wave8DurationValidationResult(
            isValid = false,
            durationSeconds = null,
            errorMessage = "请输入时长（${WAVE8_MIN_SHOT_DURATION_SECONDS}–${WAVE8_MAX_SHOT_DURATION_SECONDS} 秒）"
        )
    }
    val parsed = trimmed.toIntOrNull()
        ?: return Wave8DurationValidationResult(
            isValid = false,
            durationSeconds = null,
            errorMessage = "请输入有效整数秒数"
        )
    return validateWave8BatchDuration(parsed)
}

/**
 * 将时长安全钳位到 1..30 秒区间。
 */
fun clampWave8DurationSeconds(durationSeconds: Int): Int =
    durationSeconds.coerceIn(WAVE8_MIN_SHOT_DURATION_SECONDS, WAVE8_MAX_SHOT_DURATION_SECONDS)

/**
 * 单镜操作可用性快照（供卡片渲染与纯逻辑单测共用）。
 */
data class Wave8ShotActionEligibility(
    val canSplit: Boolean,
    val canMergeNext: Boolean,
    val canMoveUp: Boolean,
    val canMoveDown: Boolean,
    val hasPreLipSyncBackup: Boolean,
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
 * 判断指定分镜是否具备可回滚的对口型前原始视频备份。
 */
fun hasPreLipSyncBackupForShot(
    shot: StoryboardShot,
    takes: List<ShotTake> = emptyList()
): Boolean {
    val lipSyncPath = shot.lipSyncedVideoPath.trim()
    if (lipSyncPath.isEmpty()) return false

    val hasBackupTake = takes.any { take ->
        take.shotId == shot.id &&
            take.localVideoPath.trim().let { path ->
                path.isNotEmpty() && path != lipSyncPath
            }
    }
    if (hasBackupTake) return true

    val originalLocalPath = shot.localVideoPath.trim()
    return originalLocalPath.isNotEmpty() && originalLocalPath != lipSyncPath
}

/**
 * 一次性计算单镜在 Wave-8 操作条中的所有可用性状态。
 */
fun resolveWave8ShotActionEligibility(
    shots: List<StoryboardShot>,
    shot: StoryboardShot,
    lockedShotIds: Set<String> = emptySet(),
    takes: List<ShotTake> = emptyList(),
    isBusy: Boolean = false
): Wave8ShotActionEligibility {
    val isLocked = shot.id in lockedShotIds
    return Wave8ShotActionEligibility(
        canSplit = canSplitShot(shot.id, lockedShotIds, isBusy),
        canMergeNext = canMergeShotWithNext(shots, shot.id, lockedShotIds, isBusy),
        canMoveUp = canMoveShotUp(shots, shot.id, isBusy),
        canMoveDown = canMoveShotDown(shots, shot.id, isBusy),
        hasPreLipSyncBackup = hasPreLipSyncBackupForShot(shot, takes),
        isLocked = isLocked
    )
}

/**
 * Wave-8 吸顶批量操作工具条（多选模式下展示）。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun Wave8StoryboardBatchBar(
    selectionState: Wave8StoryboardSelectionState,
    allShotIds: List<String>,
    onSelectAll: () -> Unit,
    onClearSelection: () -> Unit,
    onBatchLock: (List<String>, Boolean) -> Unit,
    onBatchChangeProvider: (List<String>, String) -> Unit,
    onBatchChangeDuration: (List<String>, Int) -> Unit,
    onBatchDelete: (List<String>) -> Unit,
    modifier: Modifier = Modifier,
    lockedShotIds: Set<String> = emptySet(),
    availableProviders: List<VideoProviderType> = VideoProviderType.entries,
    isBusy: Boolean = false,
    onExitSelectionMode: () -> Unit = {}
) {
    if (!selectionState.isSelectionMode) return

    var providerMenuExpanded by remember { mutableStateOf(false) }
    var showDurationDialog by remember { mutableStateOf(false) }
    var showDeleteConfirmDialog by remember { mutableStateOf(false) }

    val orderedSelectedIds = remember(selectionState.selectedShotIds, allShotIds) {
        selectionState.orderedSelectedIds(allShotIds)
    }
    val hasSelection = orderedSelectedIds.isNotEmpty()
    val allSelected = remember(selectionState.selectedShotIds, allShotIds) {
        selectionState.isAllSelected(allShotIds)
    }
    val lockedSelectedCount = remember(orderedSelectedIds, lockedShotIds) {
        orderedSelectedIds.count { it in lockedShotIds }
    }
    val actionEnabled = hasSelection && !isBusy

    Column(
        modifier = modifier
            .fillMaxWidth()
            .testTag(WAVE8_BATCH_BAR_TAG)
            .clip(RoundedCornerShape(14.dp))
            .background(HuangguoColors.SurfaceCard)
            .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(14.dp))
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        // 顶部状态与全选/清空/退出
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.weight(1f)
            ) {
                Text(
                    text = "已选 ${selectionState.selectionCount}/${allShotIds.size} 镜",
                    color = HuangguoColors.MangoGold,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(HuangguoColors.AccentSoftBg)
                        .padding(horizontal = 8.dp, vertical = 3.dp)
                )
                if (lockedSelectedCount > 0) {
                    Text(
                        text = "含${lockedSelectedCount}已锁",
                        color = HuangguoColors.WarningInk,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(HuangguoColors.WarningSoftBg)
                            .padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                }
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Wave8CompactPillButton(
                    label = "全选",
                    selected = allSelected,
                    enabled = allShotIds.isNotEmpty() && !allSelected && !isBusy,
                    modifier = Modifier.testTag(WAVE8_BATCH_SELECT_ALL_TAG),
                    onClick = onSelectAll
                )
                Wave8CompactPillButton(
                    label = "清空",
                    selected = false,
                    enabled = hasSelection && !isBusy,
                    modifier = Modifier.testTag(WAVE8_BATCH_CLEAR_TAG),
                    onClick = onClearSelection
                )
                Wave8CompactPillButton(
                    label = "完成",
                    icon = Icons.Rounded.Close,
                    selected = false,
                    enabled = !isBusy,
                    modifier = Modifier.testTag(WAVE8_BATCH_EXIT_TAG),
                    onClick = onExitSelectionMode
                )
            }
        }

        // 批量操作动作行
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Wave8CompactPillButton(
                label = "批量锁定",
                icon = Icons.Rounded.Lock,
                selected = false,
                enabled = actionEnabled,
                modifier = Modifier.testTag(WAVE8_BATCH_LOCK_TAG),
                onClick = { onBatchLock(orderedSelectedIds, true) }
            )
            Wave8CompactPillButton(
                label = "批量解锁",
                selected = false,
                enabled = actionEnabled,
                modifier = Modifier.testTag(WAVE8_BATCH_UNLOCK_TAG),
                onClick = { onBatchLock(orderedSelectedIds, false) }
            )

            Box {
                Wave8CompactPillButton(
                    label = "切换厂商",
                    trailingIcon = Icons.Rounded.ArrowDropDown,
                    selected = providerMenuExpanded,
                    enabled = actionEnabled && availableProviders.isNotEmpty(),
                    modifier = Modifier.testTag(WAVE8_BATCH_PROVIDER_TAG),
                    onClick = { providerMenuExpanded = true }
                )
                DropdownMenu(
                    expanded = providerMenuExpanded,
                    onDismissRequest = { providerMenuExpanded = false },
                    modifier = Modifier.background(HuangguoColors.SurfaceCard)
                ) {
                    availableProviders.forEach { provider ->
                        DropdownMenuItem(
                            text = {
                                Column {
                                    Text(
                                        text = provider.shortBadge,
                                        color = HuangguoColors.TextPrimary,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                    Text(
                                        text = provider.displayName,
                                        color = HuangguoColors.TextMuted,
                                        fontSize = 10.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            },
                            onClick = {
                                providerMenuExpanded = false
                                onBatchChangeProvider(orderedSelectedIds, provider.id)
                            }
                        )
                    }
                }
            }

            Wave8CompactPillButton(
                label = "改时长",
                icon = HuangguoIcons.Speed,
                selected = showDurationDialog,
                enabled = actionEnabled,
                modifier = Modifier.testTag(WAVE8_BATCH_DURATION_TAG),
                onClick = { showDurationDialog = true }
            )

            Wave8CompactPillButton(
                label = "批量删除",
                icon = Icons.Rounded.Delete,
                selected = false,
                enabled = actionEnabled,
                isDestructive = true,
                modifier = Modifier.testTag(WAVE8_BATCH_DELETE_TAG),
                onClick = { showDeleteConfirmDialog = true }
            )
        }
    }

    if (showDurationDialog) {
        Wave8BatchDurationDialog(
            selectedCount = orderedSelectedIds.size,
            lockedCount = lockedSelectedCount,
            onDismiss = { showDurationDialog = false },
            onConfirm = { seconds ->
                showDurationDialog = false
                onBatchChangeDuration(orderedSelectedIds, seconds)
            }
        )
    }

    if (showDeleteConfirmDialog) {
        val deletableCount = (orderedSelectedIds.size - lockedSelectedCount).coerceAtLeast(0)
        AlertDialog(
            onDismissRequest = { showDeleteConfirmDialog = false },
            containerColor = HuangguoColors.SurfaceCard,
            title = {
                Text(
                    text = "确认批量删除分镜？",
                    color = HuangguoColors.TextPrimary,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                val detail = if (lockedSelectedCount > 0) {
                    "已选择 ${orderedSelectedIds.size} 个分镜，其中 $lockedSelectedCount 个已锁定将自动跳过，预计删除 $deletableCount 个分镜并重排镜号。此操作不可撤销。"
                } else {
                    "将删除已选择的 ${orderedSelectedIds.size} 个分镜并自动重排剩余镜号。此操作不可撤销。"
                }
                Text(
                    text = detail,
                    color = HuangguoColors.TextSecondary,
                    fontSize = 13.sp,
                    lineHeight = 19.sp
                )
            },
            confirmButton = {
                TextButton(
                    modifier = Modifier.testTag(WAVE8_BATCH_DELETE_CONFIRM_TAG),
                    onClick = {
                        showDeleteConfirmDialog = false
                        onBatchDelete(orderedSelectedIds)
                    }
                ) {
                    Text(
                        text = "确认删除",
                        color = HuangguoColors.CrimsonHot,
                        fontWeight = FontWeight.Bold
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteConfirmDialog = false }) {
                    Text(
                        text = "取消",
                        color = HuangguoColors.TextSecondary
                    )
                }
            }
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Wave8BatchDurationDialog(
    selectedCount: Int,
    lockedCount: Int,
    onDismiss: () -> Unit,
    onConfirm: (Int) -> Unit
) {
    var durationInput by remember { mutableStateOf("5") }
    val validation = remember(durationInput) { validateWave8BatchDuration(durationInput) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = HuangguoColors.SurfaceCard,
        title = {
            Text(
                text = "批量修改分镜时长",
                color = HuangguoColors.TextPrimary,
                fontSize = 16.sp,
                fontWeight = FontWeight.Bold
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = if (lockedCount > 0) {
                        "将应用于已选 $selectedCount 镜（自动跳过 $lockedCount 个已锁分镜）"
                    } else {
                        "将应用于已选 $selectedCount 个分镜（范围 1–30 秒）"
                    },
                    color = HuangguoColors.TextSecondary,
                    fontSize = 12.sp
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    WAVE8_PRESET_DURATIONS_SECONDS.forEach { preset ->
                        val isPicked = validation.durationSeconds == preset
                        Wave8CompactPillButton(
                            label = "${preset}s",
                            selected = isPicked,
                            onClick = { durationInput = preset.toString() }
                        )
                    }
                }
                OutlinedTextField(
                    value = durationInput,
                    onValueChange = { next ->
                        durationInput = next.filter { it.isDigit() || it == '-' }.take(4)
                    },
                    label = { Text("自定义时长（秒）") },
                    singleLine = true,
                    isError = !validation.isValid,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    supportingText = {
                        val msg = validation.errorMessage
                        if (msg != null) {
                            Text(
                                text = msg,
                                color = HuangguoColors.ErrorInk,
                                fontSize = 11.sp
                            )
                        }
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag(WAVE8_BATCH_DURATION_INPUT_TAG)
                )
            }
        },
        confirmButton = {
            TextButton(
                enabled = validation.isValid,
                modifier = Modifier.testTag(WAVE8_BATCH_DURATION_CONFIRM_TAG),
                onClick = {
                    validation.durationSeconds?.let(onConfirm)
                }
            ) {
                Text(
                    text = "应用时长",
                    color = if (validation.isValid) HuangguoColors.MangoGold else HuangguoColors.TextMuted,
                    fontWeight = FontWeight.Bold
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(
                    text = "取消",
                    color = HuangguoColors.TextSecondary
                )
            }
        }
    )
}

/**
 * Wave-8 单镜紧凑操作条（拆分、与下镜合并、上下移排序、AI 精修、导入音频/音效、口型回滚）。
 */
@Composable
fun Wave8ShotCardActionRow(
    shotId: String,
    canMergeNext: Boolean,
    canMoveUp: Boolean,
    canMoveDown: Boolean,
    hasPreLipSyncBackup: Boolean,
    onSplitShot: (String) -> Unit,
    onMergeWithNext: (String) -> Unit,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
    onOpenAiRewrite: (String) -> Unit,
    onImportCustomAudio: (String) -> Unit,
    onRollbackLipSync: (String) -> Unit,
    modifier: Modifier = Modifier,
    canSplit: Boolean = true,
    isBusy: Boolean = false
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .testTag(WAVE8_SHOT_ACTION_ROW_TAG)
            .clip(RoundedCornerShape(10.dp))
            .background(HuangguoColors.ObsidianBg)
            .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(10.dp))
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 8.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Wave8CompactPillButton(
            label = "拆分分镜",
            selected = false,
            enabled = canSplit && !isBusy,
            modifier = Modifier.testTag(WAVE8_ACTION_SPLIT_TAG),
            onClick = { onSplitShot(shotId) }
        )

        Wave8CompactPillButton(
            label = "合并下镜",
            selected = false,
            enabled = canMergeNext && !isBusy,
            modifier = Modifier.testTag(WAVE8_ACTION_MERGE_NEXT_TAG),
            onClick = { onMergeWithNext(shotId) }
        )

        Wave8CompactPillButton(
            label = "上移",
            icon = Icons.Rounded.KeyboardArrowUp,
            selected = false,
            enabled = canMoveUp && !isBusy,
            modifier = Modifier.testTag(WAVE8_ACTION_MOVE_UP_TAG),
            onClick = onMoveUp
        )

        Wave8CompactPillButton(
            label = "下移",
            icon = Icons.Rounded.KeyboardArrowDown,
            selected = false,
            enabled = canMoveDown && !isBusy,
            modifier = Modifier.testTag(WAVE8_ACTION_MOVE_DOWN_TAG),
            onClick = onMoveDown
        )

        Wave8CompactPillButton(
            label = "AI精修",
            icon = HuangguoIcons.AutoAwesome,
            selected = false,
            accentStyle = true,
            enabled = !isBusy,
            modifier = Modifier.testTag(WAVE8_ACTION_AI_REWRITE_TAG),
            onClick = { onOpenAiRewrite(shotId) }
        )

        Wave8CompactPillButton(
            label = "导入音频",
            icon = HuangguoIcons.RecordVoiceOver,
            selected = false,
            enabled = !isBusy,
            modifier = Modifier.testTag(WAVE8_ACTION_IMPORT_AUDIO_TAG),
            onClick = { onImportCustomAudio(shotId) }
        )

        if (hasPreLipSyncBackup) {
            Wave8CompactPillButton(
                label = "口型回滚",
                icon = HuangguoIcons.History,
                selected = false,
                warningStyle = true,
                enabled = !isBusy,
                modifier = Modifier.testTag(WAVE8_ACTION_ROLLBACK_LIPSYNC_TAG),
                onClick = { onRollbackLipSync(shotId) }
            )
        }
    }
}

@Composable
private fun Wave8CompactPillButton(
    label: String,
    selected: Boolean,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    trailingIcon: ImageVector? = null,
    enabled: Boolean = true,
    accentStyle: Boolean = false,
    warningStyle: Boolean = false,
    isDestructive: Boolean = false,
    onClick: () -> Unit
) {
    val bgColor = when {
        selected -> HuangguoColors.MangoGold
        isDestructive -> HuangguoColors.ErrorSoftBg
        warningStyle -> HuangguoColors.WarningSoftBg
        accentStyle -> HuangguoColors.AccentSoftBg
        else -> HuangguoColors.SurfaceCard
    }
    val borderColor = when {
        selected -> HuangguoColors.MangoGold
        isDestructive -> HuangguoColors.CrimsonHot.copy(alpha = 0.35f)
        warningStyle -> HuangguoColors.FlameOrange.copy(alpha = 0.35f)
        accentStyle -> HuangguoColors.MangoGold.copy(alpha = 0.35f)
        else -> HuangguoColors.BorderSubtle
    }
    val contentColor = when {
        selected -> Color.White
        isDestructive -> HuangguoColors.ErrorInk
        warningStyle -> HuangguoColors.WarningInk
        accentStyle -> HuangguoColors.MangoGold
        else -> HuangguoColors.TextPrimary
    }

    Row(
        modifier = modifier
            .alpha(if (enabled) 1f else 0.45f)
            .clip(RoundedCornerShape(8.dp))
            .background(bgColor)
            .border(1.dp, borderColor, RoundedCornerShape(8.dp))
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center
    ) {
        if (icon != null) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = contentColor,
                modifier = Modifier.size(13.dp)
            )
            Spacer(modifier = Modifier.width(3.dp))
        }
        Text(
            text = label,
            color = contentColor,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            softWrap = false
        )
        if (trailingIcon != null) {
            Spacer(modifier = Modifier.width(1.dp))
            Icon(
                imageVector = trailingIcon,
                contentDescription = null,
                tint = contentColor,
                modifier = Modifier.size(14.dp)
            )
        }
    }
}
