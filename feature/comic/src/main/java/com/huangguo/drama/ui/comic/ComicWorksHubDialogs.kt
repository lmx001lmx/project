package com.huangguo.drama.ui.comic

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.huangguo.drama.comic.ComicBatchDeleteResult
import com.huangguo.drama.comic.ComicBatchRestoreResult
import com.huangguo.drama.comic.ComicBookRetryPlan
import com.huangguo.drama.comic.ComicBookRetryReport
import com.huangguo.drama.comic.ComicChapter
import com.huangguo.drama.comic.ComicRetryCategory
import com.huangguo.drama.comic.ComicTrashBatchInfo
import com.huangguo.drama.ui.theme.HuangguoColors
import java.util.Locale

@Composable
internal fun ComicWorksDeleteConfirmDialog(
    selected: List<ComicChapter>,
    onDismiss: () -> Unit,
    onConfirm: (ids: List<String>, expected: Map<String, ComicChapter>) -> Unit
) {
    val ids = selected.map { it.id }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = HuangguoColors.SurfaceCard,
        title = { Text("确认移入回收站？", color = HuangguoColors.TextPrimary, fontWeight = FontWeight.Bold) },
        text = {
            Column(
                modifier = Modifier.heightIn(max = 280.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    "将删除 ${ids.size} 话：移入回收站后可随时恢复，不会立即物理清除；若某话版本已变化或删除失败，将保留原话并在结果中列出原因。",
                    color = HuangguoColors.TextSecondary,
                    fontSize = 12.sp
                )
                selected.forEach { ch ->
                    Text(
                        "· 第 ${ch.chapterNumber} 话《${ch.title}》${if (ch.editionLabel.isNotBlank()) " · ${ch.editionLabel}" else ""}",
                        color = HuangguoColors.TextPrimary,
                        fontSize = 12.sp
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    val expected = selected.associateBy { it.id }
                    onConfirm(ids, expected)
                }
            ) {
                Text("移入回收站(${ids.size})", color = HuangguoColors.CrimsonHot, fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("取消", color = HuangguoColors.TextSecondary)
            }
        }
    )
}

@Composable
internal fun ComicWorksBatchDeleteResultDialog(
    result: ComicBatchDeleteResult,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = HuangguoColors.SurfaceCard,
        title = { Text("批量删除结果", color = HuangguoColors.TextPrimary, fontWeight = FontWeight.Bold) },
        text = {
            Column(
                modifier = Modifier.heightIn(max = 300.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    "请求 ${result.requested} 话 · 成功移入回收站 ${result.successCount} 话 · 失败 ${result.failureCount} 话",
                    color = HuangguoColors.TextPrimary,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold
                )
                if (result.successCount > 0) {
                    Text(
                        "成功项已保存在回收站，可在页面右上角「回收站」按批次恢复。",
                        color = HuangguoColors.TextSecondary,
                        fontSize = 12.sp
                    )
                }
                if (result.failures.isNotEmpty()) {
                    HorizontalDivider(color = HuangguoColors.BorderSubtle)
                    Text("失败 / 跳过项（原文件保留）：", color = HuangguoColors.ErrorInk, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    result.failures.forEach { failure ->
                        Text(
                            "· ${failure.title.ifBlank { failure.chapterId }}：${failure.reason}",
                            color = HuangguoColors.TextSecondary,
                            fontSize = 11.5.sp
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("知道了", color = HuangguoColors.MangoGold, fontWeight = FontWeight.Bold)
            }
        }
    )
}

@Composable
internal fun ComicWorksBatchRestoreResultDialog(
    result: ComicBatchRestoreResult,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = HuangguoColors.SurfaceCard,
        title = { Text("回收站恢复结果", color = HuangguoColors.TextPrimary, fontWeight = FontWeight.Bold) },
        text = {
            Column(
                modifier = Modifier.heightIn(max = 280.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    "已恢复 ${result.restoredCount} 话 · 失败 ${result.failureCount} 话",
                    color = HuangguoColors.TextPrimary,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold
                )
                if (result.failures.isNotEmpty()) {
                    Text("失败项（未覆盖已有章节）：", color = HuangguoColors.ErrorInk, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    result.failures.forEach { failure ->
                        Text(
                            "· ${failure.title.ifBlank { failure.chapterId.ifBlank { "未知话次" } }}：${failure.reason}",
                            color = HuangguoColors.TextSecondary,
                            fontSize = 11.5.sp
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("知道了", color = HuangguoColors.MangoGold, fontWeight = FontWeight.Bold)
            }
        }
    )
}

@Composable
internal fun ComicWorksTrashDialog(
    trashBatches: List<ComicTrashBatchInfo>,
    onDismiss: () -> Unit,
    onRestore: (String) -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = HuangguoColors.SurfaceCard,
        title = { Text("回收站 · 可恢复删除批次", color = HuangguoColors.TextPrimary, fontWeight = FontWeight.Bold) },
        text = {
            Column(
                modifier = Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (trashBatches.isEmpty()) {
                    Text("当前没有可恢复的删除批次。", color = HuangguoColors.TextSecondary, fontSize = 12.sp)
                } else {
                    Text(
                        "恢复会把批次内章节移回原项目；若目标已存在同 ID 章节则跳过并保留现场，不覆盖现有内容。",
                        color = HuangguoColors.TextSecondary,
                        fontSize = 11.5.sp
                    )
                    trashBatches.forEach { batch ->
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(HuangguoColors.InsetSurface)
                                .padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "批次 ${batch.batchId.takeLast(8)} · ${batch.chapterIds.size} 话",
                                        color = HuangguoColors.TextPrimary,
                                        fontSize = 12.5.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                    Text(
                                        text = "章节 ID：${batch.chapterIds.joinToString("、")}",
                                        color = HuangguoColors.TextSecondary,
                                        fontSize = 11.sp
                                    )
                                }
                                OutlinedButton(
                                    onClick = {
                                        onRestore(batch.batchId)
                                    },
                                    shape = RoundedCornerShape(999.dp),
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                                ) {
                                    Text("恢复", color = HuangguoColors.MangoGold, fontSize = 11.5.sp, fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("关闭", color = HuangguoColors.MangoGold, fontWeight = FontWeight.Bold)
            }
        }
    )
}

@Composable
internal fun ComicWorksRetryConfirmDialog(
    plan: ComicBookRetryPlan,
    retryCostCny: Double?,
    retryCostLoading: Boolean,
    isBusy: Boolean,
    onDismiss: () -> Unit,
    onConfirm: (Double) -> Unit
) {
    val failedCount = plan.failedItems.size
    val skippedTotal = plan.items.count { it.category != ComicRetryCategory.FAILED }
    val quoted = retryCostCny
    val costText = when {
        retryCostLoading -> "正在估算费用…"
        quoted == null -> "暂时无法核实费用，请刷新作品库后重试"
        else -> "预计费用上限 ¥${String.format(Locale.US, "%.2f", quoted)}（含失败重试和已启用的质检）"
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = HuangguoColors.SurfaceCard,
        title = { Text("确认重试实际失败分格？", color = HuangguoColors.TextPrimary, fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    "将只重绘 ${failedCount} 格实际失败分格（按章节逐项校验版本）；待审/未选/待重绘共 $skippedTotal 格本次跳过。",
                    color = HuangguoColors.TextPrimary,
                    fontSize = 12.5.sp
                )
                ComicRetryCategory.entries.forEach { category ->
                    val count = plan.count(category)
                    if (count > 0) {
                        Text(
                            "· ${category.label}：$count 格${if (category != ComicRetryCategory.FAILED) "（跳过）" else "（重试）"}",
                            color = if (category == ComicRetryCategory.FAILED) HuangguoColors.ErrorInk else HuangguoColors.TextSecondary,
                            fontSize = 12.sp
                        )
                    }
                }
                if (retryCostLoading) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        CircularProgressIndicator(color = HuangguoColors.MangoGold, strokeWidth = 2.dp, modifier = Modifier.size(16.dp))
                        Text(costText, color = HuangguoColors.TextSecondary, fontSize = 12.sp)
                    }
                } else {
                    Text(costText, color = HuangguoColors.MangoGold, fontSize = 12.5.sp, fontWeight = FontWeight.Bold)
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    onDismiss()
                    if (quoted != null) onConfirm(quoted)
                },
                enabled = !retryCostLoading && quoted != null && !isBusy
            ) {
                Text("确认并开始重试", color = HuangguoColors.MangoGold, fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("取消", color = HuangguoColors.TextSecondary)
            }
        }
    )
}

@Composable
internal fun ComicWorksBookRetryReportDialog(
    report: ComicBookRetryReport,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = HuangguoColors.SurfaceCard,
        title = { Text("全书重试结果", color = HuangguoColors.TextPrimary, fontWeight = FontWeight.Bold) },
        text = {
            Column(
                modifier = Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(report.summaryText(), color = HuangguoColors.TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                Text(
                    "尝试 ${report.attemptedPanels} 格 · 成功 ${report.succeededPanels} 格 · 失败 ${report.failedPanels} 格 · 跳过 ${report.skippedPanels} 格",
                    color = HuangguoColors.TextSecondary,
                    fontSize = 12.sp
                )
                if (report.skippedByCategory.isNotEmpty()) {
                    val labels = report.skippedByCategory.entries.joinToString("，") { (category, count) ->
                        "${category.label} $count 格"
                    }
                    Text("跳过分类：$labels", color = HuangguoColors.TextSecondary, fontSize = 11.5.sp)
                }
                if (report.remainingFailedPanels > 0) {
                    Text(
                        "复核后仍剩 ${report.remainingFailedPanels} 格实际失败，请打开对应话次处理。",
                        color = HuangguoColors.ErrorInk,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
                if (report.failureMessages.isNotEmpty()) {
                    HorizontalDivider(color = HuangguoColors.BorderSubtle)
                    Text("失败详情：", color = HuangguoColors.ErrorInk, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    report.failureMessages.forEach { message ->
                        Text("· $message", color = HuangguoColors.TextSecondary, fontSize = 11.5.sp)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("知道了", color = HuangguoColors.MangoGold, fontWeight = FontWeight.Bold)
            }
        }
    )
}
