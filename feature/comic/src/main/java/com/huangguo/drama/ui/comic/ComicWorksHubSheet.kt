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
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Menu
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.huangguo.drama.comic.ComicBatchDeleteResult
import com.huangguo.drama.comic.ComicBatchRestoreResult
import com.huangguo.drama.comic.ComicBookProductionPlan
import com.huangguo.drama.comic.ComicBookRetryPlan
import com.huangguo.drama.comic.ComicBookRetryReport
import com.huangguo.drama.comic.ComicChapter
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

private fun matchesHubFilter(snapshot: ComicWorksChapterSnapshot?, filter: HubStatusFilter): Boolean {
    val stage = snapshot?.stage ?: ComicWorksChapterStage.EMPTY
    return when (filter) {
        HubStatusFilter.ALL -> true
        HubStatusFilter.DRAFT -> stage == ComicWorksChapterStage.STORYBOARD || stage == ComicWorksChapterStage.EMPTY
        HubStatusFilter.RENDERING -> stage == ComicWorksChapterStage.PARTIAL || stage == ComicWorksChapterStage.NEEDS_ATTENTION
        HubStatusFilter.DONE -> stage == ComicWorksChapterStage.READY
    }
}

/**
 * 漫画作品库工作区（Feature 10）与全书制片计划/批量质检总览（Feature 11）统一入口。
 * 主路径：选话次阅读 / 新建话次 → 审分镜按需出图 → 发布与合集导出；多选与批量操作有独立模式与退出方式。
 * 成本、进度与下一步同屏展示，版本管理/回收站/视觉圣经等高级项默认收起。
 */
@Composable
internal fun ComicWorksHubSheet(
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
    onRetryAllBookFailedPanels: (ComicBookRetryPlan) -> Unit,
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
    var tabIndex by remember { mutableIntStateOf(0) } // 0: 作品库, 1: 全书计划, 2: 质检仪表盘
    var searchQuery by remember { mutableStateOf("") }
    var filter by remember { mutableStateOf(HubStatusFilter.ALL) }
    var selectionMode by remember { mutableStateOf(false) }
    val selectedIds = remember { mutableStateMapOf<String, Boolean>() }
    var showManageSection by remember { mutableStateOf(false) }
    var showEditionManager by remember { mutableStateOf(false) }
    var showTrashDialog by remember { mutableStateOf(false) }
    var showPlanDetails by remember { mutableStateOf(false) }
    val expandedRetryCategories = remember { mutableStateMapOf<ComicRetryCategory, Boolean>() }
    var deleteSelection by remember { mutableStateOf<List<ComicChapter>?>(null) }
    var publishScope by remember { mutableStateOf<ComicWorksHubPublishScope?>(null) }
    var retryConfirmPlan by remember { mutableStateOf<ComicBookRetryPlan?>(null) }
    var retryCostCny by remember { mutableStateOf<Double?>(null) }
    var retryCostLoading by remember { mutableStateOf(false) }

    LaunchedEffect(chapters) {
        val liveIds = chapters.map { it.id }.toSet()
        selectedIds.keys.filter { it !in liveIds }.forEach { selectedIds.remove(it) }
        if (chapters.isEmpty() && selectionMode) {
            selectionMode = false
            selectedIds.clear()
        }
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

    val sortedChapters = remember(chapters) { chapters.sortedWith(comicReadingOrder) }
    val editionGroupSizes = remember(chapters) {
        chapters.groupingBy { it.editionGroupKey() }.eachCount()
    }
    val editionGroups = remember(chapters) {
        chapters.sortedWith(comicReadingOrder).groupBy { it.editionGroupKey() }.values.toList()
    }
    val snapshots = remember(chapters, readyCounts, editionGroupSizes) {
        chapters.associate { ch ->
            ch.id to ch.toComicWorksSnapshot(readyCounts[ch.id], editionGroupSizes[ch.editionGroupKey()] ?: 1)
        }
    }
    val missingPrimaryGroups = remember(editionGroups) {
        editionGroups.count { group -> group.count { it.isPrimaryEdition } != 1 }
    }
    val queryFiltered = remember(sortedChapters, searchQuery) {
        val q = searchQuery.trim().lowercase(Locale.ROOT)
        if (q.isEmpty()) sortedChapters else sortedChapters.filter { ch ->
            ch.title.lowercase(Locale.ROOT).contains(q) ||
                ch.editionLabel.lowercase(Locale.ROOT).contains(q) ||
                "第${ch.chapterNumber}话".contains(q)
        }
    }
    val statusCounts = remember(queryFiltered, snapshots) {
        HubStatusFilter.entries.associateWith { status ->
            queryFiltered.count { matchesHubFilter(snapshots[it.id], status) }
        }
    }
    val filteredChapters = remember(queryFiltered, filter, snapshots) {
        queryFiltered.filter { matchesHubFilter(snapshots[it.id], filter) }
    }
    val filteredIds = filteredChapters.mapTo(HashSet()) { it.id }
    val chosenChapters = sortedChapters.filter { selectedIds[it.id] == true }
    val hiddenSelectedCount = chosenChapters.count { it.id !in filteredIds }
    val allFilteredSelected = filteredChapters.isNotEmpty() && filteredChapters.all { selectedIds[it.id] == true }
    val exitSelectionMode: () -> Unit = {
        selectionMode = false
        selectedIds.clear()
    }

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
                // 顶部：清晰主操作「新建话次」；高级管理默认收起
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 18.dp, end = 8.dp, top = 12.dp, bottom = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "漫画工作区 · 共 ${chapters.size} 话",
                            color = HuangguoColors.MangoGold,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "作品库",
                            color = HuangguoColors.TextPrimary,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    if (!selectionMode) {
                        ComicWorksCompactAction(
                            text = "＋ 新建话次",
                            enabled = !isBusy,
                                                onClick = onCreateNew,
                            textColor = Color.White,
                            background = HuangguoColors.MangoGold,
                            borderColor = null
                        )
                        ComicWorksCompactAction(
                            text = if (showManageSection) "收起管理" else "管理",
                            onClick = { showManageSection = !showManageSection },
                            textColor = HuangguoColors.TextSecondary,
                            background = HuangguoColors.SandContainer,
                            borderColor = null
                        )
                    }
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Rounded.Close, contentDescription = "关闭", tint = HuangguoColors.TextSecondary)
                    }
                }

                if (showManageSection && !selectionMode) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(HuangguoColors.InsetSurface)
                            .padding(4.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        ComicWorksManagerTile(
                            label = "版本管理",
                            hint = "多版本主稿",
                            onClick = { showEditionManager = true },
                            modifier = Modifier.weight(1f)
                        )
                        ComicWorksManagerTile(
                            label = "回收站(${trashBatches.size})",
                            hint = "可恢复删除",
                            onClick = { showTrashDialog = true },
                            modifier = Modifier.weight(1f)
                        )
                        ComicWorksManagerTile(
                            label = "视觉圣经",
                            hint = "角色与场景",
                            onClick = onOpenBible,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 16.dp, end = 16.dp, top = 8.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(HuangguoColors.SandContainer)
                        .padding(3.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    listOf("作品库(${chapters.size})", "全书计划", "质检报告").forEachIndexed { idx, label ->
                        val active = tabIndex == idx
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(11.dp))
                                .background(if (active) HuangguoColors.SurfaceCard else Color.Transparent)
                                .clickable {
                                    if (idx != 0) {
                                        selectionMode = false
                                        selectedIds.clear()
                                    }
                                    tabIndex = idx
                                }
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

                if (selectionMode && tabIndex == 0) {
                    Spacer(modifier = Modifier.height(6.dp))
                    ComicWorksHubSelectionModeBar(
                        selectedCount = chosenChapters.size,
                        filteredCount = filteredChapters.size,
                        allFilteredSelected = allFilteredSelected,
                        onToggleSelectAllFiltered = {
                            if (allFilteredSelected) {
                                filteredChapters.forEach { selectedIds.remove(it.id) }
                            } else {
                                filteredChapters.forEach { selectedIds[it.id] = true }
                            }
                        },
                        onExitSelectionMode = exitSelectionMode
                    )
                }

                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false),
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    when (tabIndex) {
                        0 -> {
                            item(key = "works_overview") {
                                ComicWorksHubOverviewCard(
                                    chapters = chapters,
                                    snapshots = snapshots,
                                    productionPlan = productionPlan,
                                    missingPrimaryGroups = missingPrimaryGroups,
                                    onOpenEditionManager = { showEditionManager = true },
                                    onOpenPlanTab = {
                                        exitSelectionMode()
                                        tabIndex = 1
                                    }
                                )
                            }
                            item(key = "works_search") {
                                OutlinedTextField(
                                    value = searchQuery,
                                    onValueChange = { searchQuery = it },
                                    placeholder = { Text("搜索话次名称、版本名或编号…") },
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth(),
                                    trailingIcon = {
                                        if (searchQuery.isNotBlank()) {
                                            IconButton(onClick = { searchQuery = "" }) {
                                                Icon(
                                                    Icons.Rounded.Close,
                                                    contentDescription = "清除搜索",
                                                    tint = HuangguoColors.TextSecondary,
                                                    modifier = Modifier.size(16.dp)
                                                )
                                            }
                                        }
                                    },
                                    colors = OutlinedTextFieldDefaults.colors(
                                        focusedBorderColor = HuangguoColors.MangoGold,
                                        unfocusedBorderColor = HuangguoColors.BorderSubtle
                                    )
                                )
                            }
                            item(key = "works_filters") {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    LazyRow(
                                        modifier = Modifier.weight(1f),
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        items(HubStatusFilter.entries) { status ->
                                            val active = filter == status
                                            val count = statusCounts[status] ?: 0
                                            Box(
                                                modifier = Modifier
                                                    .clip(RoundedCornerShape(999.dp))
                                                    .background(if (active) HuangguoColors.MangoGold else HuangguoColors.SandContainer)
                                                    .clickable { filter = status }
                                                    .padding(horizontal = 10.dp, vertical = 5.dp)
                                            ) {
                                                Text(
                                                    text = "${status.label} $count",
                                                    color = if (active) Color.White else HuangguoColors.TextPrimary,
                                                    fontSize = 11.5.sp,
                                                    fontWeight = FontWeight.SemiBold
                                                )
                                            }
                                        }
                                    }
                                    if (!selectionMode) {
                                        ComicWorksCompactAction(
                                            text = "多选",
                                            onClick = {
                                                selectedIds.clear()
                                                showManageSection = false
                                                selectionMode = true
                                            },
                                            enabled = !isBusy && chapters.isNotEmpty(),
                                            textColor = HuangguoColors.MangoGold,
                                            background = HuangguoColors.SurfaceCard,
                                            borderColor = HuangguoColors.BorderSubtle
                                        )
                                    }
                                }
                            }
                            if (filteredChapters.isEmpty()) {
                                item(key = "works_empty") {
                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(16.dp))
                                            .background(HuangguoColors.InsetSurface)
                                            .padding(20.dp),
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                        verticalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        Icon(
                                            Icons.Rounded.Menu,
                                            contentDescription = null,
                                            tint = HuangguoColors.TextMuted,
                                            modifier = Modifier.size(28.dp)
                                        )
                                        if (chapters.isEmpty()) {
                                            Text(
                                                text = "还没有漫画话次",
                                                color = HuangguoColors.TextPrimary,
                                                fontSize = 13.5.sp,
                                                fontWeight = FontWeight.Bold
                                            )
                                            Text(
                                                text = "选小说章节 → 选漫画样式 → 先审分镜 → 按需出图",
                                                color = HuangguoColors.TextMuted,
                                                fontSize = 11.5.sp,
                                                textAlign = TextAlign.Center
                                            )
                                            Button(
                                                enabled = !isBusy,
                                                onClick = onCreateNew,
                                                colors = ButtonDefaults.buttonColors(containerColor = HuangguoColors.MangoGold)
                                            ) {
                                                Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                                                Text(" 新建第一话", color = Color.White)
                                            }
                                        } else {
                                            Text(
                                                text = "当前筛选下没有匹配话次",
                                                color = HuangguoColors.TextSecondary,
                                                fontSize = 12.5.sp
                                            )
                                            if (selectionMode) {
                                                Text(
                                                    text = "已选的话次仍会保留，可切换筛选或退出多选",
                                                    color = HuangguoColors.TextMuted,
                                                    fontSize = 11.5.sp,
                                                    textAlign = TextAlign.Center
                                                )
                                            }
                                            TextButton(onClick = {
                                                searchQuery = ""
                                                filter = HubStatusFilter.ALL
                                            }) {
                                                Text("清除搜索与筛选", color = HuangguoColors.MangoGold, fontWeight = FontWeight.Bold)
                                            }
                                        }
                                    }
                                }
                            } else {
                                items(filteredChapters, key = { it.id }) { ch ->
                                    val snapshot = snapshots[ch.id] ?: ch.toComicWorksSnapshot(null, 1)
                                    val selected = selectedIds[ch.id] == true
                                    ComicWorksChapterCard(
                                        chapter = ch,
                                        snapshot = snapshot,
                                        selected = selected,
                                        selectionMode = selectionMode,
                                        onClick = {
                                            if (isBusy) return@ComicWorksChapterCard
                                            if (selectionMode) {
                                                selectedIds[ch.id] = selectedIds[ch.id] != true
                                            } else {
                                                onOpenChapter(ch.id)
                                            }
                                        },
                                        onToggleSelection = { selectedIds[ch.id] = selectedIds[ch.id] != true },
                                        onOpenWorkbench = { onOpenDraftWorkbench(ch.id) },
                                        onExportSingle = {
                                            publishScope = comicWorksPublishScopeForSingle(ch)
                                        }
                                    )
                                }
                            }
                        }
                        1 -> {
                            val plan = productionPlan
                            if (plan == null) {
                                item(key = "plan_empty") {
                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(16.dp))
                                            .background(HuangguoColors.InsetSurface)
                                            .padding(16.dp),
                                        verticalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        Text("暂无全书章节计划数据", color = HuangguoColors.TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                                        Text(
                                            "下一步：先在作品库新建或补全话次分镜，再回到全书计划安排批次生产。",
                                            color = HuangguoColors.TextSecondary,
                                            fontSize = 11.5.sp
                                        )
                                    }
                                }
                            } else {
                                item(key = "plan_summary") {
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
                                            text = "${if (plan.productionSettings.draftOnly) "分镜草稿" else "漫画成稿"}覆盖率：${plan.coveredEpisodes}/${plan.totalBookEpisodes} 话",
                                            color = HuangguoColors.TextPrimary,
                                            fontSize = 14.sp,
                                            fontWeight = FontWeight.Bold
                                        )
                                        Text(
                                            text = "待生成 ${plan.pendingEpisodes} 话（预计 ${plan.totalEstimatedPanels} 格，基础绘图约 ¥${formatComicCostCny(plan.totalEstimatedCostCny)}，不含编剧、质检与重试）",
                                            color = HuangguoColors.TextSecondary,
                                            fontSize = 12.sp
                                        )
                                        val settings = plan.productionSettings
                                        Text(
                                            text = "${settings.artStyle.label} · ${settings.format.label} · ${if (settings.enableQualityGate) "开启质检" else "关闭质检"}",
                                            color = HuangguoColors.TextSecondary,
                                            fontSize = 12.sp
                                        )
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            verticalAlignment = Alignment.Top,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            Box(
                                                modifier = Modifier
                                                    .clip(RoundedCornerShape(999.dp))
                                                    .background(HuangguoColors.AccentSoftBg)
                                                    .padding(horizontal = 6.dp, vertical = 2.dp)
                                            ) {
                                                Text("下一步", color = HuangguoColors.MangoGold, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                                            }
                                            Text(
                                                text = if (plan.pendingEpisodes == 0) {
                                                    "全书已覆盖：返回作品库发布全书主稿或导出合集。"
                                                } else {
                                                    "选择下方建议批次后台批产（保留断点，可在队列暂停/续跑），或回作品库逐话审分镜后出图。"
                                                },
                                                color = HuangguoColors.TextSecondary,
                                                fontSize = 11.5.sp,
                                                modifier = Modifier.weight(1f)
                                            )
                                        }
                                    }
                                }
                                items(plan.suggestedBatches, key = { "plan_batch_${it.label}" }) { chunk ->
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
                                                text = "第 ${chunk.chapterNumbers.joinToString("、")} 章 · 预计 ${chunk.estimatedPanels} 格 · ¥${formatComicCostCny(chunk.estimatedCostCny)}",
                                                color = HuangguoColors.TextSecondary,
                                                fontSize = 11.5.sp
                                            )
                                            Text(
                                                text = "后台批产会写入队列并保留断点",
                                                color = HuangguoColors.TextMuted,
                                                fontSize = 10.5.sp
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
                                item(key = "plan_details_toggle") {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(12.dp))
                                            .background(HuangguoColors.SurfaceCard)
                                            .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(12.dp))
                                            .clickable { showPlanDetails = !showPlanDetails }
                                            .padding(horizontal = 12.dp, vertical = 9.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                            Text(
                                                text = "逐话计划明细 · ${plan.items.size} 话",
                                                color = HuangguoColors.TextPrimary,
                                                fontSize = 12.5.sp,
                                                fontWeight = FontWeight.Bold
                                            )
                                            Text(
                                                text = if (showPlanDetails) "已展开，点按收起" else "默认收起，点按查看每话字数、预计格数与匹配分支",
                                                color = HuangguoColors.TextMuted,
                                                fontSize = 10.5.sp
                                            )
                                        }
                                        Text(
                                            text = if (showPlanDetails) "收起" else "展开",
                                            color = HuangguoColors.MangoGold,
                                            fontSize = 11.5.sp,
                                            fontWeight = FontWeight.Bold
                                        )
                                    }
                                }
                                if (showPlanDetails) {
                                    items(plan.items, key = { "plan_item_${it.episodeNumber}" }) { item ->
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
                                                    text = "${item.charCount} 字 · 预计 ${item.estimatedPanels} 格 · 约 ¥${formatComicCostCny(item.estimatedCostCny)}",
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
                        }
                        2 -> {
                            item(key = "quality_summary") {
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
                                            enabled = !isBusy,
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
                                    if (retryPlan.items.isNotEmpty()) {
                                        Text(
                                            text = "展开下方分类可查看逐格原因并跳到对应话次阅读。",
                                            color = HuangguoColors.TextMuted,
                                            fontSize = 11.sp
                                        )
                                    }
                                }
                            }
                            ComicRetryCategory.entries.forEach { category ->
                                val categoryItems = retryPlan.itemsOf(category)
                                if (categoryItems.isNotEmpty()) {
                                    val expanded = expandedRetryCategories[category] == true
                                    item(key = "retry_header_${category.name}") {
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .clip(RoundedCornerShape(12.dp))
                                                .background(HuangguoColors.SurfaceCard)
                                                .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(12.dp))
                                                .clickable { expandedRetryCategories[category] = !expanded }
                                                .padding(horizontal = 10.dp, vertical = 8.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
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
                                            Text(
                                                text = if (expanded) "收起" else "展开",
                                                color = HuangguoColors.MangoGold,
                                                fontSize = 11.5.sp,
                                                fontWeight = FontWeight.Bold
                                            )
                                        }
                                    }
                                    if (expanded) {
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
                                                        fontSize = 12.sp,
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
                }

                HorizontalDivider(color = HuangguoColors.BorderSubtle)
                if (selectionMode && tabIndex == 0) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                text = when {
                                    chosenChapters.isEmpty() -> "点选话次加入批量操作"
                                    hiddenSelectedCount > 0 ->
                                        "已选 ${chosenChapters.size} 话 · 共 ${chosenChapters.sumOf { it.panels.size }} 格 · 其中 $hiddenSelectedCount 话不在当前筛选"
                                    else ->
                                        "已选 ${chosenChapters.size} 话 · 共 ${chosenChapters.sumOf { it.panels.size }} 格"
                                },
                                color = if (chosenChapters.isEmpty()) HuangguoColors.TextSecondary else HuangguoColors.TextPrimary,
                                fontSize = 12.sp,
                                fontWeight = if (chosenChapters.isEmpty()) FontWeight.Normal else FontWeight.SemiBold,
                                modifier = Modifier.weight(1f),
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                            TextButton(
                                onClick = exitSelectionMode,
                                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp)
                            ) {
                                Text("退出多选", color = HuangguoColors.TextSecondary, fontSize = 11.5.sp)
                            }
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            OutlinedButton(
                                onClick = { deleteSelection = chosenChapters },
                                enabled = !isBusy && chosenChapters.isNotEmpty(),
                                shape = RoundedCornerShape(999.dp),
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                            ) {
                                Text(
                                    text = if (chosenChapters.size == 1) "移入回收站(1)" else "批量移入回收站(${chosenChapters.size})",
                                    color = if (chosenChapters.isNotEmpty()) HuangguoColors.CrimsonHot else HuangguoColors.TextMuted,
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                            Button(
                                onClick = {
                                    if (chosenChapters.isNotEmpty()) {
                                        publishScope = comicWorksPublishScopeForSelected(chosenChapters)
                                    }
                                },
                                enabled = !isBusy && chosenChapters.isNotEmpty(),
                                modifier = Modifier.weight(1f),
                                shape = RoundedCornerShape(999.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = HuangguoColors.MangoGold),
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                            ) {
                                Text(
                                    text = if (chosenChapters.size == 1) "导出 / 分享本话" else "合集导出 (${chosenChapters.size})",
                                    color = Color.White,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                    }
                } else {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (tabIndex == 0) {
                            OutlinedButton(
                                onClick = {
                                    selectedIds.clear()
                                    showManageSection = false
                                    selectionMode = true
                                },
                                enabled = !isBusy && chapters.isNotEmpty(),
                                shape = RoundedCornerShape(999.dp),
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                            ) {
                                Text(
                                    text = "多选",
                                    color = if (chapters.isNotEmpty()) HuangguoColors.MangoGold else HuangguoColors.TextMuted,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                            Spacer(modifier = Modifier.weight(1f))
                            Button(
                                onClick = {
                                    if (isBusy) return@Button
                                    if (chapters.isEmpty()) {
                                        onCreateNew()
                                    } else {
                                        val target = editionGroups.mapNotNull { versions ->
                                            versions.singleOrNull { it.isPrimaryEdition }
                                        }
                                        if (target.size != editionGroups.size) {
                                            showEditionManager = true
                                        } else {
                                            publishScope = comicWorksPublishScopeForAllPrimaries(target)
                                        }
                                    }
                                },
                                shape = RoundedCornerShape(999.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = HuangguoColors.MangoGold),
                                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp)
                            ) {
                                Text(
                                    text = if (chapters.isNotEmpty()) "发布全书主稿" else "＋ 新建第一话",
                                    color = Color.White,
                                    fontSize = 12.5.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        } else {
                            TextButton(onClick = onDismiss) {
                                Text("关闭", color = HuangguoColors.TextSecondary)
                            }
                            Spacer(modifier = Modifier.weight(1f))
                            OutlinedButton(
                                onClick = { tabIndex = 0 },
                                shape = RoundedCornerShape(999.dp),
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                            ) {
                                Text("返回作品库", color = HuangguoColors.MangoGold, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                            }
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
                if (isBusy) return@ComicWorksDeleteConfirmDialog
                deleteSelection = null
                selectionMode = false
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
                if (!isBusy) {
                    showTrashDialog = false
                    onRestoreDeletedChapters(batchId)
                }
            }
        )
    }

    if (showEditionManager) {
        EditionManagerDialog(
            groups = editionGroups,
            isBusy = isBusy,
            onBranch = branch@{ original ->
                if (isBusy || !showEditionManager) return@branch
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

    publishScope?.let { scope ->
        ComicWorksHubPublishScopeDialog(
            scope = scope,
            snapshots = snapshots,
            onDismiss = { publishScope = null },
            onConfirm = {
                publishScope = null
                onOpenPublishCenter(scope.chapters, scope.allPrimaries)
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
            onConfirm = { onRetryAllBookFailedPanels(plan) }
        )
    }

    bookRetryReport?.let { report ->
        ComicWorksBookRetryReportDialog(
            report = report,
            onDismiss = onClearBookRetryReport
        )
    }
}
