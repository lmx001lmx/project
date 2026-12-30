package com.huangguo.drama.ui.workbench

import com.huangguo.drama.domain.model.ComicAspectRatio

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.TabRowDefaults
import androidx.compose.material3.TabRowDefaults.tabIndicatorOffset
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.huangguo.drama.data.ProjectModelRoutingConfig
import com.huangguo.drama.data.ReviewIssueTag
import com.huangguo.drama.data.ShotReviewNote
import com.huangguo.drama.data.local.EpisodeShotProgressRow
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.ui.theme.HuangguoColors
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

@Composable
internal fun ProjectStudioTopChrome(
    project: DramaProject,
    availableDiskSpaceBytes: Long,
    statusBanner: String?,
    tabs: List<String>,
    selectedTab: Int,
    projectRoutingConfig: ProjectModelRoutingConfig = ProjectModelRoutingConfig(projectId = ""),
    isRoutingCorrupted: Boolean = false,
    onOpenGlobalSearch: () -> Unit = {},
    onOpenProjectModelRouting: () -> Unit = {},
    onOpenProducerDashboard: (() -> Unit)? = null,
    onOpenDirector: (() -> Unit)? = null,
    onBack: () -> Unit,
    onGoToModelHub: () -> Unit,
    onDismissBanner: () -> Unit,
    onSelectTab: (Int) -> Unit
) {
    // Top Header
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .statusBarsPadding()
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        IconButton(onClick = onBack) {
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                contentDescription = "返回",
                tint = HuangguoColors.TextPrimary
            )
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = project.title,
                color = HuangguoColors.TextPrimary,
                fontSize = 17.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = "${project.genre.label} · ${ComicAspectRatio.fromRatio(project.aspectRatio).displayName}",
                color = HuangguoColors.TextMuted,
                fontSize = 11.sp,
                maxLines = 1
            )
        }
        if (onOpenDirector != null) {
            Text(
                text = "AI 导演",
                color = HuangguoColors.SkyProcessing,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                modifier = Modifier
                    .padding(end = 6.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(HuangguoColors.SurfaceElevated)
                    .border(1.dp, HuangguoColors.SkyProcessing.copy(alpha = 0.45f), RoundedCornerShape(10.dp))
                    .clickable { onOpenDirector() }
                    .padding(horizontal = 8.dp, vertical = 6.dp)
            )
        }
        if (onOpenProducerDashboard != null) {
            Text(
                text = "制片看板",
                color = HuangguoColors.SkyProcessing,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                modifier = Modifier
                    .padding(end = 6.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(HuangguoColors.SurfaceElevated)
                    .border(1.dp, HuangguoColors.SkyProcessing.copy(alpha = 0.45f), RoundedCornerShape(10.dp))
                    .clickable { onOpenProducerDashboard() }
                    .padding(horizontal = 8.dp, vertical = 6.dp)
            )
        }
        Text(
            text = "搜全剧",
            color = HuangguoColors.TextPrimary,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier
                .padding(end = 6.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(HuangguoColors.SurfaceElevated)
                .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(10.dp))
                .clickable { onOpenGlobalSearch() }
                .padding(horizontal = 8.dp, vertical = 6.dp)
        )
        Text(
            text = "模型设置",
            color = HuangguoColors.MangoGold,
            fontSize = 12.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier
                .clip(RoundedCornerShape(10.dp))
                .background(HuangguoColors.AccentSoftBg)
                .clickable { onGoToModelHub() }
                .padding(horizontal = 10.dp, vertical = 6.dp)
        )
    }

    if (availableDiskSpaceBytes in 0L until (500L * 1024L * 1024L)) {
        val availMb = (availableDiskSpaceBytes / (1024L * 1024L)).coerceAtLeast(0L)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(HuangguoColors.ErrorSoftBg)
                .border(1.dp, HuangguoColors.CrimsonHot.copy(alpha = 0.35f))
                .padding(horizontal = 16.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "存储空间不足预警：剩余仅 ${availMb} MB（低于 500 MB），建议先清理缓存再渲染导出",
                color = HuangguoColors.ErrorInk,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f)
            )
        }
    }

    if (!statusBanner.isNullOrBlank()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(HuangguoColors.AccentSoftBg)
                .padding(horizontal = 16.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = statusBanner.orEmpty(),
                color = HuangguoColors.MangoGold,
                fontSize = 12.sp,
                modifier = Modifier.weight(1f)
            )
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .defaultMinSize(minWidth = 40.dp, minHeight = 40.dp)
                    .clickable(
                        role = Role.Button,
                        onClickLabel = "关闭提示横幅",
                        onClick = onDismissBanner
                    )
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "关闭",
                    color = HuangguoColors.TextMuted,
                    fontSize = 11.sp
                )
            }
        }
    }

    val safeSelectedTab = if (tabs.isEmpty()) 0 else selectedTab.coerceIn(0, tabs.lastIndex)
    TabRow(
        selectedTabIndex = safeSelectedTab,
        containerColor = HuangguoColors.SurfaceDark,
        contentColor = HuangguoColors.MangoGold,
        indicator = { positions ->
            if (safeSelectedTab in positions.indices) {
                TabRowDefaults.SecondaryIndicator(
                    modifier = Modifier.tabIndicatorOffset(positions[safeSelectedTab]),
                    color = HuangguoColors.MangoGold
                )
            }
        }
    ) {
        tabs.forEachIndexed { idx, label ->
            val isSelected = safeSelectedTab == idx
            Tab(
                selected = isSelected,
                onClick = { onSelectTab(idx) },
                text = {
                    Text(
                        text = label,
                        fontSize = 13.sp,
                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
                        color = if (isSelected) HuangguoColors.MangoGold else HuangguoColors.TextSecondary
                    )
                }
            )
        }
    }
}

@Composable
internal fun ProjectStudioPreviewOverlay(episodeState: ProjectStudioEpisodeState) {
    val preview = episodeState.preview ?: return
    var failed by remember(preview) { mutableStateOf(false) }
    val close = { episodeState.preview = null }
    androidx.compose.material3.AlertDialog(
        onDismissRequest = close,
        title = { Text("分镜 ${preview.number}") },
        text = {
            if (failed) Text("无法打开分镜图片，请检查文件或重新生成。")
            else coil.compose.AsyncImage(
                model = File(preview.path),
                contentDescription = "分镜 ${preview.number} 预览",
                modifier = Modifier.fillMaxWidth(),
                onError = { failed = true }
            )
        },
        confirmButton = { androidx.compose.material3.TextButton(onClick = close) { Text("关闭") } }
    )
}

@Composable
internal fun EpisodeQuickNavigatorBar(
    episodes: List<Episode>,
    selectedEpisodeId: String,
    onSelectEpisode: (String) -> Unit,
    onStatusMessage: (String) -> Unit = {},
    episodeProgressById: Map<String, EpisodeShotProgressRow> = emptyMap()
) {
    var showDirectorySheet by remember { mutableStateOf(false) }
    val currentIndex = remember(episodes, selectedEpisodeId) {
        episodes.indexOfFirst { it.id == selectedEpisodeId }
    }
    val currentEp = episodes.getOrNull(currentIndex) ?: episodes.firstOrNull()
    val firstUnexportedEp = remember(episodes) {
        episodes.firstOrNull { it.exportedComicPath.isBlank() }
    }
    val canGoPrev = currentIndex > 0
    val canGoNext = currentIndex in 0 until episodes.lastIndex
    val jumpFirstUnexported = {
        if (firstUnexportedEp != null) {
            onSelectEpisode(firstUnexportedEp.id)
            onStatusMessage("已定位至首个未导出章：第${firstUnexportedEp.episodeNumber}章 ${firstUnexportedEp.title}")
        }
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(42.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(if (canGoPrev) HuangguoColors.SurfaceElevated else HuangguoColors.InsetSurface)
                .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(12.dp))
                .clickable(enabled = canGoPrev, role = Role.Button) {
                    episodes.getOrNull(currentIndex - 1)?.let { onSelectEpisode(it.id) }
                },
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowLeft,
                contentDescription = "上一章",
                tint = if (canGoPrev) HuangguoColors.TextPrimary else HuangguoColors.TextMuted.copy(alpha = 0.45f),
                modifier = Modifier.size(20.dp)
            )
        }

        val currentProgress = currentEp?.let { episodeProgressById[it.id] }
        Row(
            modifier = Modifier
                .weight(1f)
                .defaultMinSize(minHeight = 42.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(HuangguoColors.SurfaceCard)
                .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(12.dp))
                .clickable(enabled = episodes.isNotEmpty(), role = Role.Button) {
                    showDirectorySheet = true
                }
                .padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Column(modifier = Modifier.weight(1f)) {
                val primaryLabel = if (currentEp == null) {
                    "选择章节"
                } else {
                    val cleanTitle = currentEp.title.trim()
                    if (cleanTitle.isNotEmpty()) "第${currentEp.episodeNumber}章 · $cleanTitle"
                    else "第${currentEp.episodeNumber}章"
                }
                Text(
                    text = primaryLabel,
                    color = HuangguoColors.TextPrimary,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                val metaParts = buildList {
                    if (currentProgress != null && currentProgress.totalShots > 0) {
                        add("${currentProgress.completedShots}/${currentProgress.totalShots}镜")
                    }
                    if (currentEp != null) {
                        add(if (currentEp.exportedComicPath.isNotBlank()) "已导出" else "未导出")
                    }
                    add("共${episodes.size}章 · 点选目录")
                }
                Text(
                    text = metaParts.joinToString(" · "),
                    color = HuangguoColors.TextMuted,
                    fontSize = 10.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Icon(
                imageVector = Icons.Rounded.KeyboardArrowDown,
                contentDescription = "展开章节目录",
                tint = HuangguoColors.TextSecondary,
                modifier = Modifier.size(18.dp)
            )
        }

        Box(
            modifier = Modifier
                .size(42.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(if (canGoNext) HuangguoColors.SurfaceElevated else HuangguoColors.InsetSurface)
                .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(12.dp))
                .clickable(enabled = canGoNext, role = Role.Button) {
                    episodes.getOrNull(currentIndex + 1)?.let { onSelectEpisode(it.id) }
                },
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                contentDescription = "下一章",
                tint = if (canGoNext) HuangguoColors.TextPrimary else HuangguoColors.TextMuted.copy(alpha = 0.45f),
                modifier = Modifier.size(20.dp)
            )
        }

        if (firstUnexportedEp != null && firstUnexportedEp.id != selectedEpisodeId) {
            ChipButton(
                label = "未导出",
                selected = false,
                onClick = jumpFirstUnexported
            )
        }
    }

    if (showDirectorySheet && episodes.isNotEmpty()) {
        EpisodeDirectorySheet(
            episodes = episodes,
            selectedEpisodeId = selectedEpisodeId,
            episodeProgressById = episodeProgressById,
            onSelectEpisode = onSelectEpisode,
            onJumpFirstUnexported = jumpFirstUnexported,
            onDismiss = { showDirectorySheet = false }
        )
    }
}

@Composable
internal fun ChipButton(
    label: String,
    selected: Boolean,
    enabled: Boolean = true,
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .defaultMinSize(minHeight = 40.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(if (selected && enabled) HuangguoColors.MangoGold else HuangguoColors.SurfaceElevated)
            .semantics { this.selected = selected }
            .clickable(
                enabled = enabled,
                role = Role.Button,
                onClick = onClick
            )
            .padding(horizontal = 10.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            color = when {
                !enabled -> HuangguoColors.TextMuted
                selected -> Color.White
                else -> HuangguoColors.TextSecondary
            },
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold
        )
    }
}
