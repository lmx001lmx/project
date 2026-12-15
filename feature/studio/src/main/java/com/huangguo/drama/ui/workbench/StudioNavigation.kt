package com.huangguo.drama.ui.workbench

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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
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
import com.huangguo.drama.domain.model.VideoAspectRatio
import com.huangguo.drama.domain.model.VideoProviderType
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
            val defaultBadge = VideoProviderType.entries
                .firstOrNull { it.id == project.defaultProviderId }?.displayName ?: project.defaultProviderId
            Text(
                text = "${project.genre.label} · ${VideoAspectRatio.fromRatio(project.aspectRatio).displayName} · $defaultBadge",
                color = HuangguoColors.TextMuted,
                fontSize = 11.sp,
                maxLines = 1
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
        ProjectRoutingStatusBadge(
            routingConfig = projectRoutingConfig,
            onClick = onOpenProjectModelRouting,
            modifier = Modifier.padding(end = 6.dp),
            isCorrupted = isRoutingCorrupted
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

    TabRow(
        selectedTabIndex = selectedTab,
        containerColor = HuangguoColors.SurfaceDark,
        contentColor = HuangguoColors.MangoGold,
        indicator = { positions ->
            if (selectedTab < positions.size) {
                TabRowDefaults.SecondaryIndicator(
                    modifier = Modifier.tabIndicatorOffset(positions[selectedTab]),
                    color = HuangguoColors.MangoGold
                )
            }
        }
    ) {
        tabs.forEachIndexed { idx, label ->
            Tab(
                selected = selectedTab == idx,
                onClick = { onSelectTab(idx) },
                text = {
                    Text(
                        text = label,
                        fontSize = 13.sp,
                        fontWeight = if (selectedTab == idx) FontWeight.Bold else FontWeight.Normal,
                        color = if (selectedTab == idx) HuangguoColors.MangoGold else HuangguoColors.TextSecondary
                    )
                }
            )
        }
    }
}

@Composable
internal fun ProjectStudioPreviewOverlay(
    project: DramaProject,
    selectedEpisodeId: String,
    scope: CoroutineScope,
    session: ProjectStudioSessionState,
    episodeState: ProjectStudioEpisodeState,
    onAddShotReviewNote: (suspend (projectId: String, episodeId: String, shotId: String, tag: ReviewIssueTag, comment: String) -> ShotReviewNote)?,
    onAddShotReviewNoteWithTimestamp: (suspend (projectId: String, episodeId: String, shotId: String, tag: ReviewIssueTag, comment: String, timestampMs: Long) -> ShotReviewNote)? = null,
    onExtractShotFrameAtMs: (suspend (shotId: String, timestampMs: Long, setAsNextShotFirstFrame: Boolean) -> Result<File>)? = null
) {
    episodeState.preview?.let { preview ->
        VideoSequencePreviewDialog(
            preview = preview,
            aspectRatio = project.aspectRatio,
            onAddQuickReviewNote = onAddShotReviewNote?.let { addReviewNote ->
                { shotId, tag, comment ->
                    if (selectedEpisodeId.isNotBlank()) {
                        scope.launch {
                            try {
                                val created = addReviewNote(project.id, selectedEpisodeId, shotId, tag, comment)
                                episodeState.episodeReviewNotes = listOf(created) + episodeState.episodeReviewNotes.filterNot { it.id == created.id }
                                session.statusBanner = "已添加审片批注（${tag.label}）"
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                session.statusBanner = "添加批注失败：${e.message ?: "未知错误"}"
                            }
                        }
                    }
                }
            },
            reviewNotes = episodeState.episodeReviewNotes,
            onAddQuickReviewNoteWithTimestamp = onAddShotReviewNoteWithTimestamp?.let { addReviewNoteWithTs ->
                { shotId, tag, comment, timestampMs ->
                    if (selectedEpisodeId.isNotBlank()) {
                        scope.launch {
                            try {
                                val created = addReviewNoteWithTs(project.id, selectedEpisodeId, shotId, tag, comment, timestampMs)
                                episodeState.episodeReviewNotes = listOf(created) + episodeState.episodeReviewNotes.filterNot { it.id == created.id }
                                session.statusBanner = "已添加审片批注（${tag.label} · ${timestampMs}ms）"
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                session.statusBanner = "添加批注失败：${e.message ?: "未知错误"}"
                            }
                        }
                    }
                }
            },
            onCaptureCurrentFrameAsNextFirstFrame = onExtractShotFrameAtMs?.let { extractFrame ->
                { shotId, sourceTimestampMs ->
                    scope.launch {
                        try {
                            extractFrame(shotId, sourceTimestampMs, true).fold(
                                onSuccess = { file ->
                                    session.statusBanner = "已截取当前帧设为下一镜首帧：${file.name}"
                                },
                                onFailure = { err ->
                                    session.statusBanner = "截帧设为下一镜首帧失败：${err.message ?: "未知错误"}"
                                }
                            )
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            session.statusBanner = "截帧设为下一镜首帧失败：${e.message ?: "未知错误"}"
                        }
                    }
                }
            },
            onDismiss = { episodeState.preview = null }
        )
    }
}

@Composable
internal fun EpisodeQuickNavigatorBar(
    episodes: List<Episode>,
    selectedEpisodeId: String,
    onSelectEpisode: (String) -> Unit,
    onStatusMessage: (String) -> Unit = {},
    episodeProgressById: Map<String, EpisodeShotProgressRow> = emptyMap()
) {
    var searchQuery by remember { mutableStateOf("") }
    val filteredEpisodes = remember(episodes, searchQuery) {
        val q = searchQuery.trim()
        if (q.isEmpty()) {
            episodes
        } else {
            episodes.filter { ep ->
                ep.title.contains(q, ignoreCase = true) ||
                    "第${ep.episodeNumber}集".contains(q, ignoreCase = true) ||
                    "第${ep.episodeNumber}章".contains(q, ignoreCase = true) ||
                    ep.episodeNumber.toString() == q
            }
        }
    }
    val firstUnexportedEp = remember(episodes) {
        episodes.firstOrNull { it.exportedVideoPath.isBlank() }
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            OutlinedTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                placeholder = { Text("章节快搜", fontSize = 12.sp, color = HuangguoColors.TextMuted) },
                singleLine = true,
                colors = studioFieldColors(),
                modifier = Modifier.weight(1f)
            )
            ChipButton(
                label = "跳至首个未成片章",
                selected = false,
                enabled = firstUnexportedEp != null
            ) {
                if (firstUnexportedEp != null) {
                    searchQuery = ""
                    onSelectEpisode(firstUnexportedEp.id)
                    onStatusMessage("已定位至首个未成片章：第${firstUnexportedEp.episodeNumber}集 ${firstUnexportedEp.title}")
                }
            }
        }
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(filteredEpisodes, key = { it.id }) { ep ->
                val epRow = episodeProgressById[ep.id]
                val epLabel = if (epRow != null && epRow.totalShots > 0) {
                    "第${ep.episodeNumber}集 (${epRow.completedShots}/${epRow.totalShots})"
                } else {
                    "第${ep.episodeNumber}集"
                }
                ChipButton(
                    label = epLabel,
                    selected = ep.id == selectedEpisodeId
                ) { onSelectEpisode(ep.id) }
            }
        }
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
