package com.huangguo.drama.ui.workbench

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.huangguo.drama.data.BatchReplaceFieldScope
import com.huangguo.drama.data.BatchReplacePreview
import com.huangguo.drama.data.EpisodeSnapshot
import com.huangguo.drama.ui.theme.HuangguoColors
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
internal fun EpisodeSnapshotsPanel(
    selectedEpisodeId: String,
    episodeSnapshots: List<EpisodeSnapshot>,
    snapshotLabelDraft: String,
    onSnapshotLabelDraftChange: (String) -> Unit,
    isSavingSnapshot: Boolean,
    isRestoringSnapshot: Boolean,
    onSaveSnapshot: (label: String) -> Unit,
    onRestoreSnapshot: (snapshotId: String) -> Unit,
    onDeleteSnapshot: (snapshotId: String) -> Unit
) {
    val snapDateFmt = remember { SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()) }
    var restoreTarget by remember(selectedEpisodeId) { mutableStateOf<EpisodeSnapshot?>(null) }
    var deleteTarget by remember(selectedEpisodeId) { mutableStateOf<EpisodeSnapshot?>(null) }
    restoreTarget?.let { snapshot ->
        DestructiveActionDialog(
            title = "回滚整章分镜？",
            message = "将用「${snapshot.label.ifBlank { "版本快照" }}」替换本章当前分镜。请先保存当前快照，以免丢失修改。",
            confirmLabel = "确认回滚",
            onDismiss = { restoreTarget = null },
            onConfirm = {
                restoreTarget = null
                if (!isSavingSnapshot && !isRestoringSnapshot && episodeSnapshots.any { it.id == snapshot.id }) {
                    onRestoreSnapshot(snapshot.id)
                }
            }
        )
    }
    deleteTarget?.let { snapshot ->
        DestructiveActionDialog(
            title = "删除历史快照？",
            message = "「${snapshot.label.ifBlank { "版本快照" }}」删除后无法恢复，不会修改当前分镜。",
            onDismiss = { deleteTarget = null },
            onConfirm = {
                deleteTarget = null
                if (!isSavingSnapshot && !isRestoringSnapshot && episodeSnapshots.any { it.id == snapshot.id }) {
                    onDeleteSnapshot(snapshot.id)
                }
            }
        )
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(HuangguoColors.SurfaceCard)
            .border(1.dp, HuangguoColors.MangoGold.copy(alpha = 0.35f), RoundedCornerShape(14.dp))
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "分镜历史快照（最多保留 5 条）",
                color = HuangguoColors.TextPrimary,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold
            )
            ChipButton(
                label = if (isSavingSnapshot) "保存中..." else "保存当前快照",
                selected = true,
                enabled = !isSavingSnapshot && selectedEpisodeId.isNotBlank()
            ) {
                val lbl = snapshotLabelDraft.trim().ifBlank {
                    "快照 ${snapDateFmt.format(Date())}"
                }
                onSnapshotLabelDraftChange("")
                onSaveSnapshot(lbl)
            }
        }
        OutlinedTextField(
            value = snapshotLabelDraft,
            onValueChange = onSnapshotLabelDraftChange,
            label = { Text("快照备注（选填）") },
            singleLine = true,
            colors = studioFieldColors(),
            modifier = Modifier.fillMaxWidth()
        )
        if (episodeSnapshots.isEmpty()) {
            Text(
                text = "暂无历史快照，点击「保存当前快照」留存当前分镜版本",
                color = HuangguoColors.TextMuted,
                fontSize = 11.5.sp
            )
        } else {
            episodeSnapshots.take(5).forEach { snap ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(HuangguoColors.InsetSurface)
                        .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(10.dp))
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                        Text(
                            text = snap.label.ifBlank { "版本快照" },
                            color = HuangguoColors.TextPrimary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "${snapDateFmt.format(Date(snap.createdAt))} · ${snap.shotCount}镜 · ${snap.totalDurationSeconds}s",
                            color = HuangguoColors.TextMuted,
                            fontSize = 10.5.sp
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        ChipButton(
                            label = if (isRestoringSnapshot) "回滚中..." else "一键回滚",
                            selected = true,
                            enabled = !isSavingSnapshot && !isRestoringSnapshot
                        ) {
                            restoreTarget = snap
                        }
                        ChipButton(
                            label = "删除",
                            selected = false,
                            enabled = !isSavingSnapshot && !isRestoringSnapshot
                        ) {
                            deleteTarget = snap
                        }
                    }
                }
            }
        }
    }
}

private data class ConfirmedBatchReplacement(
    val episodeId: String?,
    val findText: String,
    val replaceText: String,
    val scope: BatchReplaceFieldScope
)

@Composable
internal fun BatchReplacePanel(
    selectedEpisodeId: String,
    batchFindText: String,
    onBatchFindTextChange: (String) -> Unit,
    batchReplaceText: String,
    onBatchReplaceTextChange: (String) -> Unit,
    batchReplaceScope: BatchReplaceFieldScope,
    onBatchReplaceScopeChange: (BatchReplaceFieldScope) -> Unit,
    batchReplaceWholeBook: Boolean,
    onBatchReplaceWholeBookChange: (Boolean) -> Unit,
    isBatchReplacing: Boolean,
    batchReplacePreview: BatchReplacePreview?,
    onPreviewBatchReplace: (episodeId: String?, findText: String, replaceText: String, scope: BatchReplaceFieldScope) -> Unit,
    onApplyBatchReplace: (episodeId: String?, findText: String, replaceText: String, scope: BatchReplaceFieldScope) -> Unit
) {
    var pendingReplacement by remember(selectedEpisodeId) { mutableStateOf<ConfirmedBatchReplacement?>(null) }
    pendingReplacement?.let { request ->
        DestructiveActionDialog(
            title = if (request.episodeId == null) "替换全书分镜文本？" else "替换本章分镜文本？",
            message = "将把${if (request.episodeId == null) "全书" else "本章"}${request.scope.label}中的「${request.findText}」替换为「${request.replaceText}」。已锁定分镜会跳过，请先预览命中范围并保存快照。",
            confirmLabel = "确认替换",
            onDismiss = { pendingReplacement = null },
            onConfirm = {
                pendingReplacement = null
                if (!isBatchReplacing) {
                    onApplyBatchReplace(request.episodeId, request.findText, request.replaceText, request.scope)
                }
            }
        )
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(HuangguoColors.SurfaceCard)
            .border(1.dp, HuangguoColors.MangoGold.copy(alpha = 0.35f), RoundedCornerShape(14.dp))
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "分镜文本批量查找替换",
                color = HuangguoColors.TextPrimary,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold
            )
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                ChipButton(
                    label = "本集",
                    selected = !batchReplaceWholeBook
                ) { onBatchReplaceWholeBookChange(false) }
                ChipButton(
                    label = "全书",
                    selected = batchReplaceWholeBook
                ) { onBatchReplaceWholeBookChange(true) }
            }
        }
        OutlinedTextField(
            value = batchFindText,
            onValueChange = onBatchFindTextChange,
            label = { Text("查找词") },
            singleLine = true,
            colors = studioFieldColors(),
            modifier = Modifier.fillMaxWidth()
        )
        OutlinedTextField(
            value = batchReplaceText,
            onValueChange = onBatchReplaceTextChange,
            label = { Text("替换为") },
            singleLine = true,
            colors = studioFieldColors(),
            modifier = Modifier.fillMaxWidth()
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            BatchReplaceFieldScope.entries.forEach { scopeOption ->
                ChipButton(
                    label = scopeOption.label,
                    selected = batchReplaceScope == scopeOption
                ) {
                    onBatchReplaceScopeChange(scopeOption)
                }
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            ChipButton(
                label = if (isBatchReplacing) "处理中..." else "预览命中",
                selected = false,
                enabled = !isBatchReplacing && batchFindText.isNotEmpty()
            ) {
                val targetEpId = if (batchReplaceWholeBook) null else selectedEpisodeId.takeIf { it.isNotBlank() }
                onPreviewBatchReplace(targetEpId, batchFindText, batchReplaceText, batchReplaceScope)
            }
            ChipButton(
                label = if (isBatchReplacing) "替换中..." else "执行替换",
                selected = true,
                enabled = !isBatchReplacing && batchFindText.isNotEmpty()
            ) {
                val targetEpId = if (batchReplaceWholeBook) null else selectedEpisodeId.takeIf { it.isNotBlank() }
                if (batchReplaceWholeBook || targetEpId != null) {
                    pendingReplacement = ConfirmedBatchReplacement(targetEpId, batchFindText, batchReplaceText, batchReplaceScope)
                }
            }
        }
        batchReplacePreview?.let { preview ->
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(HuangguoColors.InsetSurface)
                    .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(10.dp))
                    .padding(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = "命中 ${preview.matchedShotCount} 镜（共 ${preview.totalOccurrences} 处）· 跳过已锁定 ${preview.skippedLockedShotCount} 镜",
                    color = HuangguoColors.MangoGold,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.SemiBold
                )
                preview.samplePreviews.take(3).forEach { sample ->
                    Text(
                        text = "• $sample",
                        color = HuangguoColors.TextSecondary,
                        fontSize = 10.5.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}
