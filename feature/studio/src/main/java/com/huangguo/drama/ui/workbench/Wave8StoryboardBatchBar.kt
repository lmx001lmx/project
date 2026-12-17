package com.huangguo.drama.ui.workbench

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowDropDown
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.huangguo.drama.domain.model.ImageProviderType
import com.huangguo.drama.ui.components.HuangguoIcons
import com.huangguo.drama.ui.theme.HuangguoColors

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

            val availableProviders = ImageProviderType.entries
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
                                        text = provider.displayName,
                                        color = HuangguoColors.TextPrimary,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                    Text(
                                        text = provider.defaultModel,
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

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 6.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(HuangguoColors.SurfaceCard)
            .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(12.dp))
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text(
            text = "批量修改分镜时长",
            color = HuangguoColors.TextPrimary,
            fontSize = 14.sp,
            fontWeight = FontWeight.Bold
        )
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
                val isPicked = durationInput.trim().toIntOrNull() == preset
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
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End,
            verticalAlignment = Alignment.CenterVertically
        ) {
            TextButton(onClick = onDismiss) {
                Text(
                    text = "取消",
                    color = HuangguoColors.TextSecondary
                )
            }
            TextButton(
                enabled = validation.isValid,
                modifier = Modifier.testTag(WAVE8_BATCH_DURATION_CONFIRM_TAG),
                onClick = {
                    val parsed = durationInput.trim().toIntOrNull()
                    if (parsed != null && validateWave8BatchDuration(parsed).isValid) {
                        onConfirm(parsed)
                    }
                }
            ) {
                Text(
                    text = "应用时长",
                    color = if (validation.isValid) HuangguoColors.MangoGold else HuangguoColors.TextMuted,
                    fontWeight = FontWeight.Bold
                )
            }
        }
    }
}
