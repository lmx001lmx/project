package com.huangguo.drama.ui.workbench

import com.huangguo.drama.domain.model.ComicAspectRatio

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.huangguo.drama.data.ComicProjectProgressSummary
import com.huangguo.drama.data.ProjectLifecycleRecord
import com.huangguo.drama.data.local.ProjectShotProgressRow
import com.huangguo.drama.domain.model.DramaGenre
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.ui.components.HuangguoIcons
import com.huangguo.drama.ui.theme.HuangguoColors

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun WorkbenchProjectCard(
    proj: DramaProject,
    progressPair: Pair<Int, Int>?,
    shotProgressRow: ProjectShotProgressRow?,
    lifecycleRecord: ProjectLifecycleRecord?,
    comicProgress: ComicProjectProgressSummary? = null,
    effectiveSelectedTag: String?,
    isEditingThis: Boolean,
    isDuplicating: Boolean,
    editTitle: String,
    editGenre: DramaGenre,
    editAspectRatio: String,
    editVisualStyle: String,
    isSavingMetadata: Boolean,
    onEditTitleChange: (String) -> Unit,
    onEditGenreChange: (DramaGenre) -> Unit,
    onEditAspectRatioChange: (String) -> Unit,
    onEditVisualStyleChange: (String) -> Unit,
    onOpenProject: () -> Unit,
    onTrashedCardClick: () -> Unit,
    onToggleTagFilter: (String) -> Unit,
    onRestoreProject: () -> Unit,
    onRequestPurgeProject: () -> Unit,
    onToggleEdit: () -> Unit,
    onDuplicateClick: () -> Unit,
    onTogglePin: (Boolean) -> Unit,
    onToggleArchive: (Boolean) -> Unit,
    onOpenTagsEditor: (List<String>) -> Unit,
    onSoftDelete: () -> Unit,
    onRequestPermanentDelete: () -> Unit,
    onCancelEdit: () -> Unit,
    onSaveMetadata: () -> Unit
) {
    val aspectRatioPreset = ComicAspectRatio.fromRatio(proj.aspectRatio)
    val doneChapters = progressPair?.first ?: 0
    val totalChapters = progressPair?.second ?: 0
    val totalShotCount = shotProgressRow?.totalShots ?: 0
    val completedShotCount = shotProgressRow?.completedShots ?: 0
    val failedShotCount = shotProgressRow?.failedShots ?: 0
    val progressRatio = computeProjectProgressRatio(
        doneChapters = doneChapters,
        totalChapters = totalChapters,
        shotProgress = shotProgressRow
    )
    val isTrashed = lifecycleRecord?.isTrashed == true
    val isArchived = lifecycleRecord?.isArchived == true && !isTrashed
    val isPinned = lifecycleRecord?.isPinned == true && !isTrashed
    val projectTags = lifecycleRecord?.tags.orEmpty()
    val cardBorderColor = when {
        isEditingThis -> HuangguoColors.MangoGold.copy(alpha = 0.55f)
        isTrashed -> HuangguoColors.CrimsonHot.copy(alpha = 0.35f)
        isPinned -> HuangguoColors.MangoGold.copy(alpha = 0.42f)
        else -> HuangguoColors.BorderSubtle
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(HuangguoColors.SurfaceCard)
            .border(1.dp, cardBorderColor, RoundedCornerShape(16.dp))
            .clickable {
                if (isTrashed) onTrashedCardClick() else onOpenProject()
            }
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .width(66.dp)
                    .height(92.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(
                        Brush.linearGradient(
                            listOf(Color(proj.coverColorStart), Color(proj.coverColorEnd))
                        )
                    ),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = HuangguoIcons.Bookmark,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(28.dp)
                )
            }

            Spacer(modifier = Modifier.width(12.dp))

            Column(modifier = Modifier.weight(1f)) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    if (isPinned) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .background(HuangguoColors.AccentSoftBg)
                                .border(1.dp, HuangguoColors.MangoGold.copy(alpha = 0.45f), RoundedCornerShape(6.dp))
                                .padding(horizontal = 5.dp, vertical = 2.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Star,
                                contentDescription = "已置顶",
                                tint = HuangguoColors.MangoGold,
                                modifier = Modifier.size(10.dp)
                            )
                            Spacer(modifier = Modifier.width(2.dp))
                            Text(
                                text = "置顶",
                                color = HuangguoColors.MangoGold,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                    if (isArchived) {
                        Text(
                            text = "已归档",
                            color = HuangguoColors.TextSecondary,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .background(HuangguoColors.SurfaceElevated)
                                .padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                    if (isTrashed) {
                        Text(
                            text = "回收站",
                            color = HuangguoColors.CrimsonHot,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .background(HuangguoColors.CrimsonHot.copy(alpha = 0.14f))
                                .padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                    Text(
                        text = proj.genre.label,
                        color = HuangguoColors.MangoGold,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(HuangguoColors.AccentSoftBg)
                            .padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                    Text(
                        text = aspectRatioPreset.displayName,
                        color = HuangguoColors.SkyProcessing,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(HuangguoColors.InfoSoftBg)
                            .padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                }
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = proj.title,
                    color = HuangguoColors.TextPrimary,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(modifier = Modifier.height(3.dp))
                Text(
                    text = proj.logline,
                    color = HuangguoColors.TextSecondary,
                    fontSize = 12.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = "画幅：${proj.aspectRatio} · ${aspectRatioPreset.displayName}",
                    color = HuangguoColors.TextMuted,
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(modifier = Modifier.height(6.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    val shotSuffix = if (totalShotCount > 0) {
                        val failPart = if (failedShotCount > 0) " · 失败 $failedShotCount" else ""
                        " · 分镜 $completedShotCount/$totalShotCount$failPart"
                    } else {
                        ""
                    }
                    Text(
                        text = "已导出 $doneChapters / $totalChapters 章$shotSuffix",
                        color = if ((totalChapters > 0 && doneChapters >= totalChapters) ||
                            (totalChapters == 0 && totalShotCount > 0 && completedShotCount >= totalShotCount)
                        ) {
                            HuangguoColors.EmeraldDone
                        } else {
                            HuangguoColors.TextSecondary
                        },
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    if (totalChapters > 0 || totalShotCount > 0) {
                        Text(
                            text = "${(progressRatio * 100).toInt()}%",
                            color = HuangguoColors.MangoGold,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
                Spacer(modifier = Modifier.height(3.dp))
                if (comicProgress?.hasComic == true) {
                    val comicText = buildString {
                        append("漫画 ${comicProgress.chapterCount} 话 · ${comicProgress.readyPanelCount}/${comicProgress.totalPanelCount} 格就绪")
                        if (comicProgress.linkedPanelCount > 0) {
                            append(" · 已关联分镜 ${comicProgress.linkedPanelCount} 格")
                        }
                    }
                    Text(
                        text = comicText,
                        color = HuangguoColors.SkyProcessing,
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(modifier = Modifier.height(3.dp))
                }
                LinearProgressIndicator(
                    progress = { progressRatio },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(4.dp)
                        .clip(RoundedCornerShape(2.dp)),
                    color = if (totalChapters > 0 && doneChapters >= totalChapters) {
                        HuangguoColors.EmeraldDone
                    } else {
                        HuangguoColors.MangoGold
                    },
                    trackColor = HuangguoColors.SurfaceElevated
                )
                if (projectTags.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(6.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        projectTags.forEach { tag ->
                            val isTagActive = effectiveSelectedTag?.equals(tag, ignoreCase = true) == true
                            Text(
                                text = "#$tag",
                                color = if (isTagActive) Color.White else HuangguoColors.SkyProcessing,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(if (isTagActive) HuangguoColors.SkyProcessing else HuangguoColors.InfoSoftBg)
                                    .border(
                                        1.dp,
                                        HuangguoColors.SkyProcessing.copy(alpha = if (isTagActive) 1f else 0.25f),
                                        RoundedCornerShape(6.dp)
                                    )
                                    .clickable(enabled = !isTrashed) { onToggleTagFilter(tag) }
                                    .padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                    }
                }
            }

            ProjectCardActionColumn(
                projectId = proj.id,
                isTrashed = isTrashed,
                isArchived = isArchived,
                isPinned = isPinned,
                isEditingThis = isEditingThis,
                isDuplicating = isDuplicating,
                projectTags = projectTags,
                onRestoreProject = onRestoreProject,
                onRequestPurgeProject = onRequestPurgeProject,
                onToggleEdit = onToggleEdit,
                onDuplicateClick = onDuplicateClick,
                onTogglePin = onTogglePin,
                onToggleArchive = onToggleArchive,
                onOpenTagsEditor = onOpenTagsEditor,
                onSoftDelete = onSoftDelete,
                onRequestPermanentDelete = onRequestPermanentDelete
            )
        }

        if (isEditingThis) {
            ProjectInlineMetadataEditor(
                editTitle = editTitle,
                editGenre = editGenre,
                editAspectRatio = editAspectRatio,
                editVisualStyle = editVisualStyle,
                isSavingMetadata = isSavingMetadata,
                onEditTitleChange = onEditTitleChange,
                onEditGenreChange = onEditGenreChange,
                onEditAspectRatioChange = onEditAspectRatioChange,
                onEditVisualStyleChange = onEditVisualStyleChange,
                onCancelEdit = onCancelEdit,
                onSaveMetadata = onSaveMetadata
            )
        }
    }
}

@Composable
internal fun ProjectCardActionColumn(
    projectId: String,
    isTrashed: Boolean,
    isArchived: Boolean,
    isPinned: Boolean,
    isEditingThis: Boolean,
    isDuplicating: Boolean,
    projectTags: List<String>,
    onRestoreProject: () -> Unit,
    onRequestPurgeProject: () -> Unit,
    onToggleEdit: () -> Unit,
    onDuplicateClick: () -> Unit,
    onTogglePin: (Boolean) -> Unit,
    onToggleArchive: (Boolean) -> Unit,
    onOpenTagsEditor: (List<String>) -> Unit,
    onSoftDelete: () -> Unit,
    onRequestPermanentDelete: () -> Unit
) {
    var showOverflowMenu by remember(projectId) { mutableStateOf(false) }

    if (isTrashed) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(HuangguoColors.SuccessSoftBg)
                    .border(1.dp, HuangguoColors.EmeraldDone.copy(alpha = 0.4f), RoundedCornerShape(8.dp))
                    .clickable { onRestoreProject() }
                    .padding(horizontal = 9.dp, vertical = 5.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.Refresh,
                    contentDescription = null,
                    tint = HuangguoColors.EmeraldDone,
                    modifier = Modifier.size(12.dp)
                )
                Spacer(modifier = Modifier.width(3.dp))
                Text(
                    text = "恢复项目",
                    color = HuangguoColors.EmeraldDone,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold
                )
            }
            Text(
                text = "彻底删除",
                color = HuangguoColors.CrimsonHot,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(HuangguoColors.CrimsonHot.copy(alpha = 0.12f))
                    .border(1.dp, HuangguoColors.CrimsonHot.copy(alpha = 0.4f), RoundedCornerShape(8.dp))
                    .clickable { onRequestPurgeProject() }
                    .padding(horizontal = 9.dp, vertical = 5.dp)
            )
        }
    } else {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Text(
                text = if (isEditingThis) "收起" else "编辑",
                color = if (isEditingThis) Color.White else HuangguoColors.MangoGold,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(if (isEditingThis) HuangguoColors.MangoGold else HuangguoColors.AccentSoftBg)
                    .border(1.dp, HuangguoColors.MangoGold.copy(alpha = 0.35f), RoundedCornerShape(8.dp))
                    .clickable { onToggleEdit() }
                    .padding(horizontal = 9.dp, vertical = 5.dp)
            )
            Text(
                text = if (isDuplicating) "克隆中" else "克隆",
                color = if (isDuplicating) HuangguoColors.TextMuted else HuangguoColors.SkyProcessing,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(if (isDuplicating) HuangguoColors.SurfaceElevated else HuangguoColors.InfoSoftBg)
                    .border(
                        1.dp,
                        if (isDuplicating) HuangguoColors.BorderSubtle else HuangguoColors.SkyProcessing.copy(alpha = 0.35f),
                        RoundedCornerShape(8.dp)
                    )
                    .clickable(enabled = !isDuplicating) { onDuplicateClick() }
                    .padding(horizontal = 9.dp, vertical = 5.dp)
            )
            Box {
                IconButton(onClick = { showOverflowMenu = true }) {
                    Icon(
                        imageVector = Icons.Rounded.MoreVert,
                        contentDescription = "项目更多操作",
                        tint = HuangguoColors.TextSecondary
                    )
                }
                DropdownMenu(
                    expanded = showOverflowMenu,
                    onDismissRequest = { showOverflowMenu = false },
                    containerColor = HuangguoColors.SurfaceCard
                ) {
                    DropdownMenuItem(
                        text = {
                            Text(
                                text = if (isPinned) "取消置顶" else "置顶项目",
                                color = HuangguoColors.TextPrimary,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Medium
                            )
                        },
                        onClick = {
                            showOverflowMenu = false
                            onTogglePin(!isPinned)
                        }
                    )
                    DropdownMenuItem(
                        text = {
                            Text(
                                text = if (isArchived) "恢复活跃" else "归档项目",
                                color = HuangguoColors.TextPrimary,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Medium
                            )
                        },
                        onClick = {
                            showOverflowMenu = false
                            onToggleArchive(!isArchived)
                        }
                    )
                    DropdownMenuItem(
                        text = {
                            Text(
                                text = "编辑标签",
                                color = HuangguoColors.SkyProcessing,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Medium
                            )
                        },
                        onClick = {
                            showOverflowMenu = false
                            onOpenTagsEditor(projectTags)
                        }
                    )
                    DropdownMenuItem(
                        text = {
                            Text(
                                text = "移入回收站",
                                color = HuangguoColors.CrimsonHot,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        },
                        onClick = {
                            showOverflowMenu = false
                            onSoftDelete()
                        }
                    )
                    DropdownMenuItem(
                        text = {
                            Text(
                                text = "直接永久删除",
                                color = HuangguoColors.TextMuted,
                                fontSize = 12.sp
                            )
                        },
                        onClick = {
                            showOverflowMenu = false
                            onRequestPermanentDelete()
                        }
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ProjectInlineMetadataEditor(
    editTitle: String,
    editGenre: DramaGenre,
    editAspectRatio: String,
    editVisualStyle: String,
    isSavingMetadata: Boolean,
    onEditTitleChange: (String) -> Unit,
    onEditGenreChange: (DramaGenre) -> Unit,
    onEditAspectRatioChange: (String) -> Unit,
    onEditVisualStyleChange: (String) -> Unit,
    onCancelEdit: () -> Unit,
    onSaveMetadata: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(HuangguoColors.InsetSurface)
            .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(12.dp))
            .padding(12.dp)
            .imePadding(),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(
            text = "编辑项目元数据",
            color = HuangguoColors.TextPrimary,
            fontSize = 13.sp,
            fontWeight = FontWeight.Bold
        )
        OutlinedTextField(
            value = editTitle,
            onValueChange = onEditTitleChange,
            label = { Text("项目书名") },
            singleLine = true,
            colors = workbenchFieldColors(),
            modifier = Modifier.fillMaxWidth()
        )
        Text("题材分类", color = HuangguoColors.TextSecondary, fontSize = 11.sp)
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            val selectableGenres = DramaGenre.entries.filter { it != DramaGenre.ALL && it != DramaGenre.MY_WORKS }
            selectableGenres.forEach { g ->
                val selected = g == editGenre
                Text(
                    text = g.label,
                    color = if (selected) Color.White else HuangguoColors.TextSecondary,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(if (selected) HuangguoColors.MangoGold else HuangguoColors.SurfaceCard)
                        .border(
                            1.dp,
                            if (selected) HuangguoColors.MangoGold else HuangguoColors.BorderSubtle,
                            RoundedCornerShape(8.dp)
                        )
                        .clickable { onEditGenreChange(g) }
                        .padding(horizontal = 9.dp, vertical = 4.dp)
                )
            }
        }
        Text("漫画画幅", color = HuangguoColors.TextSecondary, fontSize = 11.sp)
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            ComicAspectRatio.entries.forEach { ratio ->
                val selected = ratio.ratio == editAspectRatio
                Text(
                    text = ratio.displayName,
                    color = if (selected) Color.White else HuangguoColors.TextSecondary,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(if (selected) HuangguoColors.MangoGold else HuangguoColors.SurfaceCard)
                        .border(
                            1.dp,
                            if (selected) HuangguoColors.MangoGold else HuangguoColors.BorderSubtle,
                            RoundedCornerShape(8.dp)
                        )
                        .clickable { onEditAspectRatioChange(ratio.ratio) }
                        .padding(horizontal = 9.dp, vertical = 4.dp)
                )
            }
        }
        OutlinedTextField(
            value = editVisualStyle,
            onValueChange = onEditVisualStyleChange,
            label = { Text("全局画风描述") },
            placeholder = { Text("例如：清晰漫画线稿、柔和光影、统一角色造型") },
            modifier = Modifier.fillMaxWidth(),
            minLines = 2,
            maxLines = 4,
            colors = workbenchFieldColors()
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "取消编辑",
                color = HuangguoColors.TextSecondary,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .clickable { onCancelEdit() }
                    .padding(horizontal = 10.dp, vertical = 6.dp)
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = if (isSavingMetadata) "保存中..." else "保存修改",
                color = Color.White,
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(if (isSavingMetadata) HuangguoColors.TextMuted else HuangguoColors.MangoGold)
                    .clickable(enabled = !isSavingMetadata) { onSaveMetadata() }
                    .padding(horizontal = 12.dp, vertical = 6.dp)
            )
        }
    }
}
