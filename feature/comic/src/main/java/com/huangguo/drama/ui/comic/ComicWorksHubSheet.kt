package com.huangguo.drama.ui.comic

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Menu
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.huangguo.drama.comic.ComicBatchDeleteResult
import com.huangguo.drama.comic.ComicBatchRestoreResult
import com.huangguo.drama.comic.ComicBookProductionPlan
import com.huangguo.drama.comic.ComicBookRetryPlan
import com.huangguo.drama.comic.ComicBookRetryReport
import com.huangguo.drama.comic.ComicChapter
import com.huangguo.drama.comic.ComicPanelStatus
import com.huangguo.drama.comic.ComicProjectQualityReport
import com.huangguo.drama.comic.ComicRetryCategory
import com.huangguo.drama.comic.ComicTrashBatchInfo
import com.huangguo.drama.comic.comicReadingOrder
import com.huangguo.drama.comic.editionGroupKey
import com.huangguo.drama.ui.components.StudioBottomSheet
import com.huangguo.drama.ui.theme.HuangguoColors
import java.util.Locale

private enum class HubStatusFilter(val label: String) {
    ALL("全部"),
    DRAFT("纯分镜草稿"),
    RENDERING("部分出图/待修"),
    DONE("已就绪")
}

/**
 * 漫画作品架总览（Feature 10）与全书制片计划/批量质检总览（Feature 11）统一入口。
 * 支持可恢复批量删除与回收站恢复、多版本主稿管理、以及按问题分类确认费用的安全重试。
 */
@Composable
fun ComicWorksHubSheet(
    chapters: List<ComicChapter>,
    productionPlan: ComicBookProductionPlan?,
    qualityReport: ComicProjectQualityReport?,
    onDismiss: () -> Unit,
    onOpenChapter: (chapterId: String) -> Unit,
    onOpenDraftWorkbench: (chapterId: String) -> Unit,
    onOpenPublishCenter: (chapters: List<ComicChapter>, allPrimaries: Boolean) -> Unit,
    onCreateNew: () -> Unit,
    onOpenBible: () -> Unit,
    onStartPlannedBatch: (chapterNumbers: List<Int>, runInBackground: Boolean) -> Unit,
    onRetryAllBookFailedPanels: (ComicBookRetryPlan, Double) -> Unit,
    retryPlan: ComicBookRetryPlan,
    readyCounts: Map<String, Int>,
    onBranchEdition: (ComicChapter) -> Unit,
    onDeleteChaptersRecoverably: (
        chapterIds: List<String>,
        expectedChapters: Map<String, ComicChapter>
    ) -> Unit,
    trashBatches: List<ComicTrashBatchInfo> = emptyList(),
    onRestoreDeletedChapters: (batchId: String) -> Unit = {},
    batchDeleteResult: ComicBatchDeleteResult? = null,
    onClearBatchDeleteResult: () -> Unit = {},
    batchRestoreResult: ComicBatchRestoreResult? = null,
    onClearBatchRestoreResult: () -> Unit = {},
    onSetPrimaryEdition: (chapterId: String, expectedChapter: ComicChapter) -> Unit = { _, _ -> },
    onUpdateEditionLabel: (chapterId: String, editionLabel: String, expectedChapter: ComicChapter) -> Unit =
        { _, _, _ -> },
    onNormalizePrimaryEditions: () -> Unit = {},
    estimateBookRetryCostCny: suspend (ComicBookRetryPlan) -> Double? = { null },
    bookRetryReport: ComicBookRetryReport? = null,
    onClearBookRetryReport: () -> Unit = {},
    isBusy: Boolean = false
) {
    var tabIndex by remember { mutableIntStateOf(0) } // 0: 作品架, 1: 全书计划, 2: 质检仪表盘
    var searchQuery by remember { mutableStateOf("") }
    var filter by remember { mutableStateOf(HubStatusFilter.ALL) }
    val selectedIds = remember { mutableStateMapOf<String, Boolean>() }
    var showEditionManager by remember { mutableStateOf(false) }
    var showTrashDialog by remember { mutableStateOf(false) }
    var deleteSelection by remember { mutableStateOf<List<ComicChapter>?>(null) }
    var retryConfirmPlan by remember { mutableStateOf<ComicBookRetryPlan?>(null) }
    var retryCostCny by remember { mutableStateOf<Double?>(null) }
    var retryCostLoading by remember { mutableStateOf(false) }

    LaunchedEffect(chapters) {
        val liveIds = chapters.map { it.id }.toSet()
        selectedIds.keys.filter { it !in liveIds }.forEach { selectedIds.remove(it) }
    }

    LaunchedEffect(retryConfirmPlan) {
        val plan = retryConfirmPlan
        if (plan == null) {
            retryCostCny = null
            retryCostLoading = false
        } else {
            retryCostLoading = true
            retryCostCny = null
            retryCostCny = com.huangguo.drama.runCatchingCancellable { estimateBookRetryCostCny(plan) }
                .getOrNull()?.takeIf { it.isFinite() && it >= 0.0 }
            retryCostLoading = false
        }
    }

    val filteredChapters = remember(chapters, readyCounts, searchQuery, filter) {
        val q = searchQuery.trim().lowercase(Locale.ROOT)
        chapters.sortedWith(comicReadingOrder).filter { ch ->
            val matchesQuery = q.isEmpty() ||
                ch.title.lowercase(Locale.ROOT).contains(q) ||
                ch.editionLabel.lowercase(Locale.ROOT).contains(q) ||
                "第${ch.chapterNumber}话".contains(q)
            val ready = readyCounts[ch.id] ?: 0
            val hasRedrawOrFailed = ch.panels.any { it.needsRedraw || it.status == ComicPanelStatus.FAILED }
            val matchesStatus = when (filter) {
                HubStatusFilter.ALL -> true
                HubStatusFilter.DRAFT -> ready == 0
                HubStatusFilter.RENDERING -> (ready in 1 until ch.panels.size) || hasRedrawOrFailed
                HubStatusFilter.DONE -> ch.panels.isNotEmpty() && ready == ch.panels.size && !hasRedrawOrFailed
            }
            matchesQuery && matchesStatus
        }
    }

    val editionGroupSizes = remember(chapters) {
        chapters.groupingBy { it.editionGroupKey() }.eachCount()
    }
    val editionGroups = remember(chapters) {
        chapters.sortedWith(comicReadingOrder).groupBy { it.editionGroupKey() }.values.toList()
    }
    val chosenChapters = filteredChapters.filter { selectedIds[it.id] == true }
    val chosenIds = chosenChapters.map { it.id }

    StudioBottomSheet(onDismiss = onDismiss) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 690.dp),
            shape = RoundedCornerShape(24.dp),
            color = HuangguoColors.ObsidianBg,
            border = BorderStroke(1.dp, HuangguoColors.BorderSubtle)
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 18.dp, end = 8.dp, top = 14.dp, bottom = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "漫画作品架与制片中心",
                            color = HuangguoColors.MangoGold,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "全书漫改进度 · 多版本管理 · 品质总览",
                            color = HuangguoColors.TextPrimary,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    TextButton(onClick = { showEditionManager = true }) {
                        Text("版本管理", color = HuangguoColors.MangoGold, fontWeight = FontWeight.Bold, fontSize = 11.5.sp)
                    }
                    TextButton(onClick = { showTrashDialog = true }) {
                        Text("回收站(${trashBatches.size})", color = HuangguoColors.MangoGold, fontWeight = FontWeight.Bold, fontSize = 11.5.sp)
                    }
                    TextButton(onClick = onOpenBible) {
                        Text("视觉圣经", color = HuangguoColors.MangoGold, fontWeight = FontWeight.Bold, fontSize = 11.5.sp)
                    }
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Rounded.Close, contentDescription = "关闭", tint = HuangguoColors.TextSecondary)
                    }
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(HuangguoColors.SandContainer)
                        .padding(3.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    listOf("作品架(${chapters.size})", "全书制片计划", "质检报告").forEachIndexed { idx, label ->
                        val active = tabIndex == idx
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(11.dp))
                                .background(if (active) HuangguoColors.SurfaceCard else Color.Transparent)
                                .clickable { tabIndex = idx }
                                .padding(vertical = 8.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = label,
                                color = if (active) HuangguoColors.MangoGold else HuangguoColors.TextSecondary,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }

                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false),
                    contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    when (tabIndex) {
                        0 -> {
                            item {
                                OutlinedTextField(
                                    value = searchQuery,
                                    onValueChange = { searchQuery = it },
                                    placeholder = { Text("搜索漫画话次名称、版本名或编号…") },
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth(),
                                    colors = OutlinedTextFieldDefaults.colors(
                                        focusedBorderColor = HuangguoColors.MangoGold,
                                        unfocusedBorderColor = HuangguoColors.BorderSubtle
                                    )
                                )
                            }
                            item {
                                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    items(HubStatusFilter.entries) { status ->
                                        val active = filter == status
                                        Box(
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(999.dp))
                                                .background(if (active) HuangguoColors.MangoGold else HuangguoColors.SandContainer)
                                                .clickable { filter = status }
                                                .padding(horizontal = 10.dp, vertical = 5.dp)
                                        ) {
                                            Text(
                                                text = status.label,
                                                color = if (active) Color.White else HuangguoColors.TextPrimary,
                                                fontSize = 11.5.sp,
                                                fontWeight = FontWeight.SemiBold
                                            )
                                        }
                                    }
                                }
                            }
                            if (filteredChapters.isEmpty()) {
                                item {
                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(16.dp))
                                            .background(HuangguoColors.InsetSurface)
                                            .padding(20.dp),
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                        verticalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        Icon(Icons.Rounded.Menu, contentDescription = null, tint = HuangguoColors.TextMuted, modifier = Modifier.size(28.dp))
                                        Text("暂无匹配的漫画话次", color = HuangguoColors.TextMuted, fontSize = 12.5.sp)
                                        Button(
                                            onClick = onCreateNew,
                                            colors = ButtonDefaults.buttonColors(containerColor = HuangguoColors.MangoGold)
                                        ) {
                                            Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                                            Text(" 新建漫画话次", color = Color.White)
                                        }
                                    }
                                }
                            } else {
                                items(filteredChapters, key = { it.id }) { ch ->
                                    val thumb = ch.panels.firstOrNull { it.imagePath.isNotBlank() }?.imagePath.orEmpty()
                                    val readyCount = readyCounts[ch.id] ?: 0
                                    val versionCount = editionGroupSizes[ch.editionGroupKey()] ?: 1
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(16.dp))
                                            .background(HuangguoColors.SurfaceCard)
                                            .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(16.dp))
                                            .clickable { onOpenChapter(ch.id) }
                                            .padding(10.dp),
                                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Checkbox(
                                            checked = selectedIds[ch.id] == true,
                                            onCheckedChange = { selectedIds[ch.id] = it },
                                            colors = CheckboxDefaults.colors(checkedColor = HuangguoColors.MangoGold)
                                        )
                                        if (thumb.isNotBlank()) {
                                            AsyncImage(
                                                model = resolveComicImageModel(thumb),
                                                contentDescription = ch.title,
                                                contentScale = ContentScale.Crop,
                                                modifier = Modifier
                                                    .size(56.dp)
                                                    .clip(RoundedCornerShape(10.dp))
                                                    .background(HuangguoColors.InsetSurface)
                                            )
                                        } else {
                                            Box(
                                                modifier = Modifier
                                                    .size(56.dp)
                                                    .clip(RoundedCornerShape(10.dp))
                                                    .background(HuangguoColors.InsetSurface),
                                                contentAlignment = Alignment.Center
                                            ) {
                                                Text("${ch.panels.size}格", fontSize = 11.sp, color = HuangguoColors.TextMuted)
                                            }
                                        }
                                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                                if (ch.isPrimaryEdition) {
                                                    Icon(Icons.Rounded.Star, contentDescription = "主版本", tint = HuangguoColors.MangoGold, modifier = Modifier.size(13.dp))
                                                }
                                                Text(
                                                    text = "第 ${ch.chapterNumber} 话 · ${ch.title}",
                                                    color = HuangguoColors.TextPrimary,
                                                    fontSize = 13.5.sp,
                                                    fontWeight = FontWeight.Bold,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                            }
                                            val editionLine = buildString {
                                                append("${ch.artStyle.label} · ${ch.format.label} · 就绪 $readyCount/${ch.panels.size}")
                                                if (ch.editionLabel.isNotBlank()) append(" · ${ch.editionLabel}")
                                                if (ch.isPrimaryEdition) append(" · 主稿")
                                                if (versionCount > 1) append(" · 共 $versionCount 个版本")
                                            }
                                            Text(
                                                text = editionLine,
                                                color = HuangguoColors.TextSecondary,
                                                fontSize = 11.5.sp,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                        OutlinedButton(
                                            onClick = { onOpenDraftWorkbench(ch.id) },
                                            shape = RoundedCornerShape(999.dp),
                                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                                        ) {
                                            Text("工作台", fontSize = 11.sp, color = HuangguoColors.MangoGold, fontWeight = FontWeight.Bold)
                                        }
                                    }
                                }
                            }
                        }
                        1 -> {
                            if (productionPlan == null) {
                                item { Text("暂无全书章节计划数据", color = HuangguoColors.TextMuted, fontSize = 12.5.sp) }
                            } else {
                                item {
                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(16.dp))
                                            .background(HuangguoColors.SurfaceCard)
                                            .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(16.dp))
                                            .padding(14.dp),
                                        verticalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        Text(
                                            text = "${if (productionPlan.productionSettings.draftOnly) "分镜草稿" else "漫画成稿"}覆盖率：${productionPlan.coveredEpisodes}/${productionPlan.totalBookEpisodes} 话",
                                            color = HuangguoColors.TextPrimary,
                                            fontSize = 14.sp,
                                            fontWeight = FontWeight.Bold
                                        )
                                        Text(
                                            text = "待生成 ${productionPlan.pendingEpisodes} 话（预计 ${productionPlan.totalEstimatedPanels} 格，基础绘图约 ¥${String.format(Locale.US, "%.2f", productionPlan.totalEstimatedCostCny)}，不含编剧、质检与重试）",
                                            color = HuangguoColors.TextSecondary,
                                            fontSize = 12.sp
                                        )
                                        val settings = productionPlan.productionSettings
                                        val cap = if (settings.maxBudgetCny > 0.0) "每批上限 ¥${settings.maxBudgetCny}" else "未设批次上限"
                                        Text("${settings.artStyle.label} · ${settings.format.label} · ${if (settings.enableQualityGate) "开启质检" else "关闭质检"} · $cap",
                                            color = HuangguoColors.TextSecondary, fontSize = 12.sp)
                                    }
                                }
                                items(productionPlan.suggestedBatches, key = { it.label }) { chunk ->
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(14.dp))
                                            .background(HuangguoColors.AccentSoftBg)
                                            .border(1.dp, HuangguoColors.MangoGold.copy(alpha = 0.4f), RoundedCornerShape(14.dp))
                                            .padding(12.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                            Text(chunk.label, color = HuangguoColors.TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                                            Text(
                                                text = "第 ${chunk.chapterNumbers.joinToString("、")} 章 · 预计 ¥${String.format(Locale.US, "%.2f", chunk.estimatedCostCny)}",
                                                color = HuangguoColors.TextSecondary,
                                                fontSize = 11.5.sp
                                            )
                                        }
                                        Button(
                                            onClick = { onStartPlannedBatch(chunk.chapterNumbers, true) },
                                            enabled = !isBusy,
                                            shape = RoundedCornerShape(999.dp),
                                            colors = ButtonDefaults.buttonColors(containerColor = HuangguoColors.MangoGold),
                                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                                        ) {
                                            Text("后台批产", color = Color.White, fontSize = 11.5.sp, fontWeight = FontWeight.Bold)
                                        }
                                    }
                                }
                                items(productionPlan.items, key = { it.episodeNumber }) { item ->
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(12.dp))
                                            .background(HuangguoColors.SurfaceCard)
                                            .padding(10.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = "第 ${item.episodeNumber} 章 · ${item.title}",
                                                color = HuangguoColors.TextPrimary,
                                                fontSize = 12.5.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            val branchCount = item.subEpisodes.sumOf { it.completedBranchIds.size }
                                            if (branchCount > 0) {
                                                TextButton(onClick = { showEditionManager = true }, enabled = !isBusy) {
                                                    Text("已有 $branchCount 份匹配分支，免重复生产 · 选择主稿")
                                                }
                                            }
                                            Text(
                                                text = "${item.charCount} 字 · 预计 ${item.estimatedPanels} 格 · 约 ¥${String.format(Locale.US, "%.2f", item.estimatedCostCny)}",
                                                color = HuangguoColors.TextMuted,
                                                fontSize = 11.sp
                                            )
                                        }
                                        Text(
                                            text = when {
                                                item.charCount == 0 -> "待补正文"
                                                item.alreadyComicized -> "已完成"
                                                else -> "待产 ${item.pendingSubEpisodes} / 共 ${item.subEpisodesCount} 话"
                                            },
                                            color = if (item.alreadyComicized) HuangguoColors.EmeraldDone else HuangguoColors.MangoGold,
                                            fontSize = 11.5.sp,
                                            fontWeight = FontWeight.Bold
                                        )
                                    }
                                }
                            }
                        }
                        2 -> {
                            item {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(16.dp))
                                        .background(HuangguoColors.SurfaceCard)
                                        .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(16.dp))
                                        .padding(14.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Text(
                                        text = "全书分格分类（默认仅重试实际失败分格）",
                                        color = HuangguoColors.TextPrimary,
                                        fontSize = 13.5.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                    if (qualityReport != null) {
                                        Text(
                                            text = "就绪 ${qualityReport.readyPanels}/${qualityReport.totalPanels} 格 · 均值 ${qualityReport.averageScore} 分",
                                            color = HuangguoColors.TextSecondary,
                                            fontSize = 11.5.sp
                                        )
                                    }
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        ComicRetryCategory.entries.forEach { category ->
                                            val count = retryPlan.count(category)
                                            Box(
                                                modifier = Modifier
                                                    .weight(1f)
                                                    .clip(RoundedCornerShape(10.dp))
                                                    .background(
                                                        if (category == ComicRetryCategory.FAILED && count > 0) {
                                                            HuangguoColors.ErrorSoftBg
                                                        } else HuangguoColors.InsetSurface
                                                    )
                                                    .padding(vertical = 6.dp, horizontal = 4.dp),
                                                contentAlignment = Alignment.Center
                                            ) {
                                                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                                    Text(
                                                        text = category.label,
                                                        color = if (category == ComicRetryCategory.FAILED && count > 0) HuangguoColors.ErrorInk else HuangguoColors.TextSecondary,
                                                        fontSize = 10.5.sp,
                                                        fontWeight = FontWeight.SemiBold
                                                    )
                                                    Text(
                                                        text = "${count}格",
                                                        color = if (category == ComicRetryCategory.FAILED && count > 0) HuangguoColors.ErrorInk else HuangguoColors.TextPrimary,
                                                        fontSize = 12.sp,
                                                        fontWeight = FontWeight.Bold
                                                    )
                                                }
                                            }
                                        }
                                    }
                                    val skippedTotal = retryPlan.items.count { it.category != ComicRetryCategory.FAILED }
                                    if (retryPlan.hasDefaultTargets()) {
                                        Text(
                                            text = "本次默认只重试 ${retryPlan.failedItems.size} 格实际失败分格；另有 $skippedTotal 格待审/未选/待重绘将跳过。执行前会再次展示格数与费用估算。",
                                            color = HuangguoColors.TextSecondary,
                                            fontSize = 11.5.sp
                                        )
                                        Button(
                                            onClick = { retryConfirmPlan = retryPlan },
                                            shape = RoundedCornerShape(999.dp),
                                            colors = ButtonDefaults.buttonColors(containerColor = HuangguoColors.MangoGold)
                                        ) {
                                            Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                                            Text(
                                                " 重试实际失败 (${retryPlan.failedItems.size})",
                                                color = Color.White,
                                                fontSize = 12.sp,
                                                fontWeight = FontWeight.Bold
                                            )
                                        }
                                    } else {
                                        Text(
                                            text = if (skippedTotal > 0) {
                                                "当前没有实际失败分格；$skippedTotal 格待审/未选/待重绘不会默认重试。"
                                            } else {
                                                "当前全书没有需要重试的分格。"
                                            },
                                            color = HuangguoColors.TextSecondary,
                                            fontSize = 12.sp
                                        )
                                    }
                                }
                            }
                            ComicRetryCategory.entries.forEach { category ->
                                val categoryItems = retryPlan.itemsOf(category)
                                if (categoryItems.isNotEmpty()) {
                                    item(key = "retry_header_${category.name}") {
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(top = 2.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            Text(
                                                text = "${category.label} · ${categoryItems.size} 格",
                                                color = if (category == ComicRetryCategory.FAILED) HuangguoColors.ErrorInk else HuangguoColors.TextPrimary,
                                                fontSize = 12.5.sp,
                                                fontWeight = FontWeight.Bold
                                            )
                                            Text(
                                                text = when (category) {
                                                    ComicRetryCategory.FAILED -> "默认可重试目标"
                                                    ComicRetryCategory.PENDING_REVIEW -> "草稿/待复核，不自动重试"
                                                    ComicRetryCategory.UNSELECTED -> "已有候选待选定，不自动重试"
                                                    ComicRetryCategory.NEEDS_REDRAW -> "提示词已修改，需人工确认"
                                                },
                                                color = HuangguoColors.TextMuted,
                                                fontSize = 10.5.sp
                                            )
                                        }
                                    }
                                    items(
                                        categoryItems,
                                        key = { "${category.name}_${it.chapterId}_${it.panelId}" }
                                    ) { entry ->
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .clip(RoundedCornerShape(12.dp))
                                                .background(
                                                    if (category == ComicRetryCategory.FAILED) HuangguoColors.ErrorSoftBg
                                                    else HuangguoColors.SurfaceCard
                                                )
                                                .clickable { onOpenChapter(entry.chapterId) }
                                                .padding(10.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(
                                                    text = "第 ${entry.chapterNumber} 话 · 第 ${entry.panelIndex + 1} 格",
                                                    color = if (category == ComicRetryCategory.FAILED) HuangguoColors.ErrorInk else HuangguoColors.TextPrimary,
                                                    fontSize = 12.5.sp,
                                                    fontWeight = FontWeight.Bold
                                                )
                                                Text(entry.reason, color = HuangguoColors.TextSecondary, fontSize = 11.5.sp)
                                            }
                                            Text("查看", color = HuangguoColors.MangoGold, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                HorizontalDivider(color = HuangguoColors.BorderSubtle)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (chosenIds.isNotEmpty()) {
                        OutlinedButton(
                            onClick = { deleteSelection = chapters.filter { it.id in chosenIds } },
                            shape = RoundedCornerShape(999.dp)
                        ) {
                            Text("删选中(${chosenIds.size})", color = HuangguoColors.CrimsonHot, fontSize = 12.sp)
                        }
                        Button(
                            onClick = { onOpenPublishCenter(chosenChapters, false) },
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(999.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = HuangguoColors.MangoGold)
                        ) {
                            Text("发布预检与导出 (${chosenIds.size})", color = Color.White, fontSize = 12.5.sp, fontWeight = FontWeight.Bold)
                        }
                    } else {
                        TextButton(onClick = onDismiss) { Text("关闭", color = HuangguoColors.TextSecondary) }
                        Spacer(modifier = Modifier.weight(1f))
                        Button(
                            onClick = {
                                val target = editionGroups.mapNotNull { versions -> versions.singleOrNull { it.isPrimaryEdition } }
                                when {
                                    chapters.isEmpty() -> onCreateNew()
                                    target.size != editionGroups.size -> showEditionManager = true
                                    else -> onOpenPublishCenter(target, true)
                                }
                            },
                            shape = RoundedCornerShape(999.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = HuangguoColors.MangoGold)
                        ) {
                            Text(if (chapters.isNotEmpty()) "发布全书主稿" else "创建第一话", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        }
    }

    deleteSelection?.let { selected ->
        ComicWorksDeleteConfirmDialog(
            selected = selected,
            onDismiss = { deleteSelection = null },
            onConfirm = { ids, expected ->
                deleteSelection = null
                selectedIds.clear()
                onDeleteChaptersRecoverably(ids, expected)
            }
        )
    }

    batchDeleteResult?.let { result ->
        ComicWorksBatchDeleteResultDialog(
            result = result,
            onDismiss = onClearBatchDeleteResult
        )
    }

    batchRestoreResult?.let { result ->
        ComicWorksBatchRestoreResultDialog(
            result = result,
            onDismiss = onClearBatchRestoreResult
        )
    }

    if (showTrashDialog) {
        ComicWorksTrashDialog(
            trashBatches = trashBatches,
            onDismiss = { showTrashDialog = false },
            onRestore = { batchId ->
                showTrashDialog = false
                onRestoreDeletedChapters(batchId)
            }
        )
    }

    if (showEditionManager) {
        EditionManagerDialog(
            groups = editionGroups,
            onBranch = { original ->
                showEditionManager = false
                onBranchEdition(original)
                onDismiss()
            },
            onDismiss = { showEditionManager = false },
            onSetPrimary = { chapter -> onSetPrimaryEdition(chapter.id, chapter) },
            onUpdateLabel = { chapter, label -> onUpdateEditionLabel(chapter.id, label, chapter) },
            onNormalizePrimaryEditions = {
                showEditionManager = false
                onNormalizePrimaryEditions()
            }
        )
    }

    retryConfirmPlan?.let { plan ->
        ComicWorksRetryConfirmDialog(
            plan = plan,
            retryCostCny = retryCostCny,
            retryCostLoading = retryCostLoading,
            isBusy = isBusy,
            onDismiss = { retryConfirmPlan = null },
            onConfirm = { quoted -> onRetryAllBookFailedPanels(plan, quoted) }
        )
    }

    bookRetryReport?.let { report ->
        ComicWorksBookRetryReportDialog(
            report = report,
            onDismiss = onClearBookRetryReport
        )
    }
}
