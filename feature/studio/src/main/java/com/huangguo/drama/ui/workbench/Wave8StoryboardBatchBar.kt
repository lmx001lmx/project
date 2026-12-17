package com.huangguo.drama.ui.workbench

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material3.AlertDialog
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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
    onBatchDelete: (List<String>) -> Unit,
    modifier: Modifier = Modifier,
    lockedShotIds: Set<String> = emptySet(),
    isBusy: Boolean = false,
    onExitSelectionMode: () -> Unit = {}
) {
    if (!selectionState.isSelectionMode) return

    val orderedSelectedIds = remember(selectionState.selectedShotIds, allShotIds) {
        selectionState.orderedSelectedIds(allShotIds)
    }
    var showDeleteConfirmDialog by remember(orderedSelectedIds, lockedShotIds) { mutableStateOf(false) }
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

            Wave8CompactPillButton(
                label = "批量删除",
                icon = Icons.Rounded.Delete,
                selected = false,
                enabled = actionEnabled && lockedSelectedCount < orderedSelectedIds.size,
                isDestructive = true,
                modifier = Modifier.testTag(WAVE8_BATCH_DELETE_TAG),
                onClick = { showDeleteConfirmDialog = true }
            )
        }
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
                    enabled = actionEnabled && deletableCount > 0,
                    onClick = {
                        showDeleteConfirmDialog = false
                        onBatchDelete(orderedSelectedIds.filterNot { it in lockedShotIds })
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
