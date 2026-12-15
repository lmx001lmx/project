package com.huangguo.drama.ui.comic

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.huangguo.drama.comic.ComicBookProductionPlan
import com.huangguo.drama.comic.ComicChapter
import com.huangguo.drama.comic.ComicPanelStatus
import com.huangguo.drama.comic.comicReadingOrder
import com.huangguo.drama.ui.theme.HuangguoColors
import java.util.Locale

enum class ComicWorksChapterStage(
    val label: String,
    val accent: Color,
    val softBackground: Color
) {
    READY("已就绪", HuangguoColors.EmeraldDone, HuangguoColors.SuccessSoftBg),
    PARTIAL("部分就绪", HuangguoColors.WarningInk, HuangguoColors.WarningSoftBg),
    NEEDS_ATTENTION("待修", HuangguoColors.ErrorInk, HuangguoColors.ErrorSoftBg),
    STORYBOARD("纯分镜", HuangguoColors.MangoGold, HuangguoColors.AccentSoftBg),
    EMPTY("待建分镜", HuangguoColors.TextMuted, HuangguoColors.InsetSurface)
}

data class ComicWorksChapterSnapshot(
    val readyCount: Int,
    val totalPanels: Int,
    val attentionCount: Int,
    val stage: ComicWorksChapterStage,
    val versionCount: Int,
    val thumbnailPath: String
) {
    val progressFraction: Float
        get() = if (totalPanels <= 0) 0f else (readyCount.toFloat() / totalPanels.toFloat()).coerceIn(0f, 1f)

    val waitingPanels: Int
        get() = (totalPanels - readyCount).coerceAtLeast(0)

    fun progressSummary(): String = when (stage) {
        ComicWorksChapterStage.EMPTY -> "尚无分镜，先建分镜再出图"
        ComicWorksChapterStage.STORYBOARD -> "就绪 0/$totalPanels · 待出图 $totalPanels 格"
        ComicWorksChapterStage.PARTIAL -> "就绪 $readyCount/$totalPanels · 待出图 $waitingPanels 格"
        ComicWorksChapterStage.NEEDS_ATTENTION ->
            if (attentionCount > 0) "就绪 $readyCount/$totalPanels · 待修 $attentionCount 格"
            else "就绪 $readyCount/$totalPanels"
        ComicWorksChapterStage.READY -> "就绪 $totalPanels/$totalPanels 格"
    }
}

fun ComicChapter.toComicWorksSnapshot(readyCount: Int?, versionCount: Int): ComicWorksChapterSnapshot {
    val total = panels.size
    val ready = (readyCount ?: 0).coerceIn(0, total)
    val attention = panels.count { it.needsRedraw || it.status == ComicPanelStatus.FAILED }
    val stage = when {
        total == 0 -> ComicWorksChapterStage.EMPTY
        attention > 0 -> ComicWorksChapterStage.NEEDS_ATTENTION
        ready >= total -> ComicWorksChapterStage.READY
        ready > 0 -> ComicWorksChapterStage.PARTIAL
        else -> ComicWorksChapterStage.STORYBOARD
    }
    val thumbnail = panels.firstOrNull { it.imagePath.isNotBlank() }?.imagePath.orEmpty()
    return ComicWorksChapterSnapshot(
        readyCount = ready,
        totalPanels = total,
        attentionCount = attention,
        stage = stage,
        versionCount = versionCount.coerceAtLeast(1),
        thumbnailPath = thumbnail
    )
}

internal fun formatComicCostCny(value: Double): String = String.format(Locale.US, "%.2f", value)

@Composable
internal fun ComicWorksCompactAction(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    textColor: Color = HuangguoColors.MangoGold,
    background: Color = Color.Transparent,
    borderColor: Color? = HuangguoColors.BorderSubtle
) {
    val shape = RoundedCornerShape(999.dp)
    Box(
        modifier = modifier
            .clip(shape)
            .background(background)
            .then(if (borderColor != null) Modifier.border(1.dp, borderColor, shape) else Modifier)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 5.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = text,
            color = if (enabled) textColor else HuangguoColors.TextMuted,
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1
        )
    }
}

@Composable
internal fun ComicWorksManagerTile(
    label: String,
    hint: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 4.dp, vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(1.dp)
    ) {
        Text(
            text = label,
            color = HuangguoColors.MangoGold,
            fontSize = 11.5.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Text(
            text = hint,
            color = HuangguoColors.TextMuted,
            fontSize = 9.5.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
internal fun ComicWorksHubSelectionModeBar(
    selectedCount: Int,
    filteredCount: Int,
    allFilteredSelected: Boolean,
    onToggleSelectAllFiltered: () -> Unit,
    onExitSelectionMode: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(HuangguoColors.AccentSoftBg)
            .padding(horizontal = 16.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(999.dp))
                .background(HuangguoColors.MangoGold)
                .padding(horizontal = 7.dp, vertical = 2.dp)
        ) {
            Text("多选模式", color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.Bold)
        }
        Text(
            text = if (selectedCount == 0) "点按话次勾选" else "已选 $selectedCount 话",
            color = HuangguoColors.TextPrimary,
            fontSize = 11.5.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.weight(1f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        if (filteredCount > 0) {
            ComicWorksCompactAction(
                text = if (allFilteredSelected) "取消全选" else "全选筛选($filteredCount)",
                onClick = onToggleSelectAllFiltered,
                textColor = HuangguoColors.MangoGold,
                background = HuangguoColors.SurfaceCard,
                borderColor = null
            )
        }
        ComicWorksCompactAction(
            text = "退出多选",
            onClick = onExitSelectionMode,
            textColor = HuangguoColors.TextSecondary,
            background = HuangguoColors.SurfaceCard,
            borderColor = null
        )
    }
}

@Composable
internal fun ComicWorksHubOverviewCard(
    chapters: List<ComicChapter>,
    snapshots: Map<String, ComicWorksChapterSnapshot>,
    productionPlan: ComicBookProductionPlan?,
    missingPrimaryGroups: Int,
    onOpenEditionManager: () -> Unit,
    onOpenPlanTab: () -> Unit
) {
    val orderedSnapshots = remember(chapters, snapshots) {
        chapters.sortedWith(comicReadingOrder).mapNotNull { snapshots[it.id] }
    }
    val totalChapters = chapters.size
    val readyChapters = orderedSnapshots.count { it.stage == ComicWorksChapterStage.READY }
    val readyPanels = orderedSnapshots.sumOf { it.readyCount }
    val totalPanels = orderedSnapshots.sumOf { it.totalPanels }
    val progress = if (totalPanels == 0) 0f else readyPanels.toFloat() / totalPanels.toFloat()
    val nextStep = when {
        totalChapters == 0 -> "新建第一话：选小说章节 → 选漫画样式 → 先审分镜 → 按需出图"
        missingPrimaryGroups > 0 -> "先在版本管理为 $missingPrimaryGroups 组话次指定唯一主稿，再发布全书"
        totalPanels == 0 || orderedSnapshots.all { it.stage == ComicWorksChapterStage.EMPTY } ->
            "进入话次的「审分镜」拆分镜并审阅，再按需出图"
        orderedSnapshots.any {
            it.stage == ComicWorksChapterStage.NEEDS_ATTENTION || it.stage == ComicWorksChapterStage.PARTIAL
        } -> "先处理待出图 / 待修分格，或进入「审分镜」按需出图"
        readyChapters == totalChapters && totalPanels > 0 -> "全书已就绪：发布全书主稿，或点选话次导出 / 分享"
        else -> "先审分镜：进入话次的「审分镜」确认分镜，再按需出图"
    }
    val progressText = if (totalPanels == 0) {
        "共 $totalChapters 话 · 尚无分镜格"
    } else {
        "已就绪 $readyChapters/$totalChapters 话 · $readyPanels/$totalPanels 格已出图"
    }
    val cardShape = RoundedCornerShape(16.dp)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(cardShape)
            .background(HuangguoColors.SurfaceCard)
            .border(1.dp, HuangguoColors.BorderSubtle, cardShape)
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = "作品进度",
                color = HuangguoColors.TextPrimary,
                fontSize = 12.5.sp,
                fontWeight = FontWeight.Bold
            )
            Spacer(modifier = Modifier.weight(1f))
            ComicWorksCompactAction(
                text = "全书计划",
                onClick = onOpenPlanTab,
                textColor = HuangguoColors.TextSecondary,
                background = HuangguoColors.InsetSurface,
                borderColor = null
            )
        }
        Text(
            text = progressText,
            color = HuangguoColors.TextSecondary,
            fontSize = 11.5.sp,
            fontWeight = FontWeight.SemiBold
        )
        LinearProgressIndicator(
            progress = { progress.coerceIn(0f, 1f) },
            modifier = Modifier
                .fillMaxWidth()
                .height(4.dp)
                .clip(RoundedCornerShape(999.dp)),
            color = HuangguoColors.MangoGold,
            trackColor = HuangguoColors.SandContainer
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
                text = nextStep,
                color = HuangguoColors.TextSecondary,
                fontSize = 11.5.sp,
                modifier = Modifier.weight(1f)
            )
        }
        productionPlan?.let { plan ->
            val settings = plan.productionSettings
            val cap = if (settings.maxBudgetCny > 0.0) {
                " · 每批上限 ¥${formatComicCostCny(settings.maxBudgetCny)}"
            } else ""
            Text(
                text = "全书计划：待产 ${plan.pendingEpisodes} 话 · 预计基础绘图 " +
                    "¥${formatComicCostCny(plan.totalEstimatedCostCny)}$cap",
                color = HuangguoColors.TextMuted,
                fontSize = 11.sp
            )
        }
        if (missingPrimaryGroups > 0) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(HuangguoColors.WarningSoftBg)
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = "有 $missingPrimaryGroups 组话次缺少唯一主稿",
                    color = HuangguoColors.WarningInk,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f)
                )
                ComicWorksCompactAction(
                    text = "去版本管理",
                    onClick = onOpenEditionManager,
                    textColor = HuangguoColors.WarningInk,
                    background = HuangguoColors.WarningSoftBg,
                    borderColor = HuangguoColors.DecisionStroke
                )
            }
        }
    }
}
