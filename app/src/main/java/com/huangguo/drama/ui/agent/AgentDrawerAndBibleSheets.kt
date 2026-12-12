package com.huangguo.drama.ui.agent

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Place
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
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
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.SceneAsset
import com.huangguo.drama.ui.components.HuangguoIcons
import com.huangguo.drama.ui.theme.HuangguoColors
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

internal fun resolveAgentImageModel(rawPathOrUrl: String?): Any? {
    val trimmed = rawPathOrUrl?.trim().orEmpty()
    if (trimmed.isEmpty()) return null
    return when {
        trimmed.startsWith("/") -> File(trimmed)
        trimmed.startsWith("file://", ignoreCase = true) -> {
            val path = trimmed.removePrefix("file://")
            if (path.isNotBlank()) File(path) else null
        }
        trimmed.startsWith("http://", ignoreCase = true) ||
            trimmed.startsWith("https://", ignoreCase = true) ||
            trimmed.startsWith("content://", ignoreCase = true) -> trimmed
        else -> File(trimmed)
    }
}

private fun formatDrawerTimestamp(epochMs: Long): String {
    if (epochMs <= 0L) return "刚刚"
    return runCatching {
        SimpleDateFormat("MM-dd HH:mm", Locale.US).format(Date(epochMs))
    }.getOrDefault("刚刚")
}

@Composable
fun AgentBookshelfDrawerContent(
    projects: List<DramaProject>,
    activeProjectId: String?,
    episodes: List<Episode>,
    onSelectProject: (String) -> Unit,
    onCreateNewNovelChat: () -> Unit,
    onPlayVideo: (String) -> Unit,
    onMergeLongFilm: () -> Unit,
    onOpenLegacyStudio: (() -> Unit)? = null,
    onCloseDrawer: () -> Unit,
    modifier: Modifier = Modifier,
    onDeleteProject: ((String) -> Unit)? = null
) {
    var pendingDeleteProject by remember { mutableStateOf<DramaProject?>(null) }
    val completedEpisodes = remember(episodes) {
        episodes.filter { it.exportedVideoPath.isNotBlank() }.sortedBy { it.episodeNumber }
    }

    ModalDrawerSheet(
        drawerContainerColor = HuangguoColors.SurfaceCard,
        drawerContentColor = HuangguoColors.TextPrimary,
        modifier = modifier.widthIn(max = 324.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxHeight()
                .fillMaxWidth()
        ) {
            // Drawer header
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 8.dp, top = 14.dp, bottom = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(HuangguoColors.MangoGradient),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = HuangguoIcons.MovieCreation,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(18.dp)
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "小说影视书架",
                        color = HuangguoColors.TextPrimary,
                        fontSize = 15.5.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "${projects.size} 部作品 · 总导演工作空间",
                        color = HuangguoColors.TextMuted,
                        fontSize = 11.5.sp,
                        maxLines = 1
                    )
                }
                IconButton(onClick = onCloseDrawer) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = "关闭书架",
                        tint = HuangguoColors.TextSecondary,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }

            // New session CTA
            Button(
                onClick = {
                    onCreateNewNovelChat()
                    onCloseDrawer()
                },
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = HuangguoColors.MangoGold,
                    contentColor = Color.White
                ),
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 11.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 6.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.Add,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = "新建小说影视会话",
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }

            Spacer(modifier = Modifier.height(6.dp))
            HorizontalDivider(color = HuangguoColors.BorderSubtle)

            LazyColumn(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                item(key = "section_projects") {
                    Text(
                        text = "全部小说项目",
                        color = HuangguoColors.TextMuted,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp)
                    )
                }

                if (projects.isEmpty()) {
                    item(key = "empty_projects") {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(HuangguoColors.InsetSurface)
                                .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(12.dp))
                                .padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text(
                                text = "暂未创建小说项目",
                                color = HuangguoColors.TextPrimary,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = "点击上方按钮或在对话中导入 TXT / EPUB 小说即可开始制作。",
                                color = HuangguoColors.TextMuted,
                                fontSize = 12.sp,
                                lineHeight = 17.sp
                            )
                        }
                    }
                } else {
                    items(projects, key = { it.id }) { project ->
                        val isSelected = project.id == activeProjectId
                        val cardBg = if (isSelected) HuangguoColors.AccentSoftBg else HuangguoColors.InsetSurface
                        val cardBorder = if (isSelected) {
                            HuangguoColors.MangoGold.copy(alpha = 0.45f)
                        } else {
                            HuangguoColors.BorderSubtle
                        }

                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(cardBg)
                                .border(1.dp, cardBorder, RoundedCornerShape(12.dp))
                                .clickable {
                                    onSelectProject(project.id)
                                    onCloseDrawer()
                                }
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Text(
                                    text = project.title.ifBlank { "未命名小说" },
                                    color = if (isSelected) HuangguoColors.MangoGold else HuangguoColors.TextPrimary,
                                    fontSize = 13.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                                if (isSelected && episodes.isNotEmpty()) {
                                    Text(
                                        text = "${episodes.size} 章",
                                        color = HuangguoColors.MangoGold,
                                        fontSize = 10.5.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(6.dp))
                                            .background(Color.White)
                                            .padding(horizontal = 6.dp, vertical = 2.dp)
                                    )
                                }
                                if (onDeleteProject != null) {
                                    IconButton(
                                        onClick = { pendingDeleteProject = project },
                                        modifier = Modifier.size(28.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.Delete,
                                            contentDescription = "删除项目",
                                            tint = HuangguoColors.TextMuted,
                                            modifier = Modifier.size(16.dp)
                                        )
                                    }
                                }
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                DrawerMetaPill(text = project.aspectRatio)
                                DrawerMetaPill(text = project.genre.label)
                                Spacer(modifier = Modifier.weight(1f))
                                Text(
                                    text = formatDrawerTimestamp(project.updatedAt),
                                    color = HuangguoColors.TextMuted,
                                    fontSize = 11.sp
                                )
                            }
                        }
                    }
                }

                // Completed chapter videos quick list
                if (completedEpisodes.isNotEmpty()) {
                    item(key = "section_completed_videos") {
                        Spacer(modifier = Modifier.height(6.dp))
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 4.dp, vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "已成片章节 (${completedEpisodes.size})",
                                color = HuangguoColors.TextMuted,
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }

                    items(completedEpisodes, key = { "video_${it.id}" }) { ep ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(HuangguoColors.SurfaceCard)
                                .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(10.dp))
                                .clickable {
                                    onPlayVideo(ep.exportedVideoPath)
                                    onCloseDrawer()
                                }
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(28.dp)
                                    .clip(CircleShape)
                                    .background(HuangguoColors.SuccessSoftBg),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.PlayArrow,
                                    contentDescription = "播放",
                                    tint = HuangguoColors.EmeraldDone,
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "第 ${ep.episodeNumber} 章 · ${ep.title.ifBlank { "未命名章节" }}",
                                    color = HuangguoColors.TextPrimary,
                                    fontSize = 12.5.sp,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = "点击立即播放成片",
                                    color = HuangguoColors.EmeraldDone,
                                    fontSize = 10.5.sp
                                )
                            }
                        }
                    }

                    item(key = "merge_long_film_button") {
                        OutlinedButton(
                            onClick = {
                                onMergeLongFilm()
                                onCloseDrawer()
                            },
                            shape = RoundedCornerShape(12.dp),
                            border = androidx.compose.foundation.BorderStroke(
                                1.dp,
                                HuangguoColors.MangoGold.copy(alpha = 0.45f)
                            ),
                            colors = ButtonDefaults.outlinedButtonColors(
                                contentColor = HuangguoColors.MangoGold,
                                containerColor = HuangguoColors.AccentSoftBg
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 4.dp)
                        ) {
                            Icon(
                                imageVector = HuangguoIcons.VideoLibrary,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = "合并整部长片 (${completedEpisodes.size} 章)",
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                }
            }

            if (onOpenLegacyStudio != null) {
                HorizontalDivider(color = HuangguoColors.BorderSubtle)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable {
                            onOpenLegacyStudio()
                            onCloseDrawer()
                        }
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = HuangguoIcons.Tune,
                        contentDescription = null,
                        tint = HuangguoColors.TextMuted,
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        text = "切换到高级手动工作台",
                        color = HuangguoColors.TextSecondary,
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.weight(1f)
                    )
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                        contentDescription = null,
                        tint = HuangguoColors.TextMuted,
                        modifier = Modifier.size(16.dp)
                    )
                }
            }
        }
    }

    val projectToDelete = pendingDeleteProject
    if (projectToDelete != null && onDeleteProject != null) {
        AlertDialog(
            onDismissRequest = { pendingDeleteProject = null },
            containerColor = HuangguoColors.SurfaceCard,
            title = {
                Text(
                    text = "删除小说项目",
                    color = HuangguoColors.TextPrimary,
                    fontWeight = FontWeight.Bold,
                    fontSize = 16.sp
                )
            },
            text = {
                Text(
                    text = "确定要删除「${projectToDelete.title.ifBlank { "未命名小说" }}」吗？该项目下的章节、角色和分镜数据将一并删除，且无法恢复。",
                    color = HuangguoColors.TextSecondary,
                    fontSize = 13.5.sp,
                    lineHeight = 19.sp
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        onDeleteProject(projectToDelete.id)
                        pendingDeleteProject = null
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = HuangguoColors.CrimsonHot,
                        contentColor = Color.White
                    )
                ) {
                    Text("确认删除")
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDeleteProject = null }) {
                    Text("取消", color = HuangguoColors.TextSecondary)
                }
            }
        )
    }
}

@Composable
private fun DrawerMetaPill(text: String) {
    Text(
        text = text,
        color = HuangguoColors.TextSecondary,
        fontSize = 10.5.sp,
        maxLines = 1,
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(HuangguoColors.SurfaceCard)
            .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(6.dp))
            .padding(horizontal = 6.dp, vertical = 2.dp)
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AgentNovelBibleSheet(
    activeProject: DramaProject?,
    characters: List<CharacterAsset>,
    scenes: List<SceneAsset>,
    episodes: List<Episode>,
    onPlayVideo: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var selectedTab by rememberSaveable { mutableIntStateOf(0) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = HuangguoColors.ObsidianBg,
        dragHandle = { BottomSheetDefaults.DragHandle(color = HuangguoColors.BorderSubtle) }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Sheet header
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = activeProject?.title?.ifBlank { "原著设定集" } ?: "原著设定集",
                        color = HuangguoColors.TextPrimary,
                        fontSize = 17.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = activeProject?.visualStyle?.ifBlank { "全书角色定妆、场景资产与章节出片进度" }
                            ?: "全书角色定妆、场景资产与章节出片进度",
                        color = HuangguoColors.TextMuted,
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                IconButton(onClick = onDismiss) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = "关闭设定集",
                        tint = HuangguoColors.TextSecondary
                    )
                }
            }

            // 3-tab segmented switcher
            val tabs = listOf(
                "角色定妆 (${characters.size})",
                "场景设定 (${scenes.size})",
                "章节进度 (${episodes.size})"
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(HuangguoColors.SurfaceElevated)
                    .padding(4.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                tabs.forEachIndexed { index, label ->
                    val active = selectedTab == index
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(9.dp))
                            .background(if (active) HuangguoColors.SurfaceCard else Color.Transparent)
                            .clickable { selectedTab = index }
                            .padding(vertical = 8.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = label,
                            color = if (active) HuangguoColors.MangoGold else HuangguoColors.TextSecondary,
                            fontSize = 12.5.sp,
                            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }

            // Tab body
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 280.dp, max = 520.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                contentPadding = PaddingValues(bottom = 8.dp)
            ) {
                when (selectedTab) {
                    0 -> {
                        if (characters.isEmpty()) {
                            item(key = "empty_chars") {
                                BibleEmptyPlaceholder(
                                    title = "暂未提取角色定妆",
                                    subtitle = "可在对话中让总导演“提取全书角色并出定妆照”，锁定主角外貌与声线。"
                                )
                            }
                        } else {
                            items(characters, key = { it.id }) { character ->
                                CharacterBibleCard(character = character)
                            }
                        }
                    }

                    1 -> {
                        if (scenes.isEmpty()) {
                            item(key = "empty_scenes") {
                                BibleEmptyPlaceholder(
                                    title = "暂未建立场景资产",
                                    subtitle = "总导演在拆解章节时会自动沉淀核心场景的光影与环境锚点。"
                                )
                            }
                        } else {
                            items(scenes, key = { it.id }) { scene ->
                                SceneBibleCard(scene = scene)
                            }
                        }
                    }

                    else -> {
                        if (episodes.isEmpty()) {
                            item(key = "empty_episodes") {
                                BibleEmptyPlaceholder(
                                    title = "暂无章节进度",
                                    subtitle = "导入小说 TXT / EPUB 后，这里会展示每章的原著字数与成片状态。"
                                )
                            }
                        } else {
                            items(
                                episodes.sortedBy { it.episodeNumber },
                                key = { it.id }
                            ) { episode ->
                                EpisodeBibleCard(
                                    episode = episode,
                                    onPlayVideo = { path ->
                                        onDismiss()
                                        onPlayVideo(path)
                                    }
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CharacterBibleCard(character: CharacterAsset) {
    val portraitModel = remember(character.referenceImageUrl) {
        resolveAgentImageModel(character.referenceImageUrl)
    }
    val accentTint = remember(character.accentColor) {
        if (character.accentColor == 0L) HuangguoColors.MangoGold else Color(character.accentColor)
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(HuangguoColors.SurfaceCard)
            .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(14.dp))
            .padding(12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.Top
    ) {
        Box(
            modifier = Modifier
                .width(68.dp)
                .height(88.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(accentTint.copy(alpha = 0.12f))
                .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(10.dp)),
            contentAlignment = Alignment.Center
        ) {
            if (portraitModel != null) {
                AsyncImage(
                    model = portraitModel,
                    contentDescription = character.name,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.matchParentSize()
                )
            } else {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(
                        imageVector = Icons.Rounded.Person,
                        contentDescription = null,
                        tint = accentTint,
                        modifier = Modifier.size(24.dp)
                    )
                    Text(
                        text = "待定妆",
                        color = HuangguoColors.TextMuted,
                        fontSize = 10.sp
                    )
                }
            }
        }

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = character.name.ifBlank { "未命名角色" },
                    color = HuangguoColors.TextPrimary,
                    fontSize = 14.5.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                if (character.roleTag.isNotBlank()) {
                    Text(
                        text = character.roleTag,
                        color = HuangguoColors.MangoGold,
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(HuangguoColors.AccentSoftBg)
                            .padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                }
            }

            if (character.voiceStyle.isNotBlank()) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(HuangguoColors.InsetSurface)
                        .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(6.dp))
                        .padding(horizontal = 7.dp, vertical = 3.dp)
                ) {
                    Icon(
                        imageVector = HuangguoIcons.RecordVoiceOver,
                        contentDescription = null,
                        tint = HuangguoColors.SkyProcessing,
                        modifier = Modifier.size(12.dp)
                    )
                    Text(
                        text = character.voiceStyle,
                        color = HuangguoColors.TextSecondary,
                        fontSize = 11.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            if (character.appearancePrompt.isNotBlank()) {
                Text(
                    text = character.appearancePrompt,
                    color = HuangguoColors.TextSecondary,
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis
                )
            }

            if (character.wardrobePrompt.isNotBlank()) {
                Text(
                    text = "服饰：${character.wardrobePrompt}",
                    color = HuangguoColors.TextMuted,
                    fontSize = 11.5.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
private fun SceneBibleCard(scene: SceneAsset) {
    val imageModel = remember(scene.localImagePath, scene.referenceImageUrl) {
        resolveAgentImageModel(scene.localImagePath.ifBlank { scene.referenceImageUrl })
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(HuangguoColors.SurfaceCard)
            .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(14.dp))
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        if (imageModel != null) {
            AsyncImage(
                model = imageModel,
                contentDescription = scene.name,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(16f / 9f)
                    .clip(RoundedCornerShape(10.dp))
                    .background(HuangguoColors.InsetSurface)
            )
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Icon(
                imageVector = Icons.Rounded.Place,
                contentDescription = null,
                tint = HuangguoColors.MangoGold,
                modifier = Modifier.size(16.dp)
            )
            Text(
                text = scene.name.ifBlank { "未命名场景" },
                color = HuangguoColors.TextPrimary,
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (scene.lightingStyle.isNotBlank()) {
                Text(
                    text = scene.lightingStyle,
                    color = HuangguoColors.TextSecondary,
                    fontSize = 10.5.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(HuangguoColors.InsetSurface)
                        .padding(horizontal = 6.dp, vertical = 2.dp)
                )
            }
        }
        if (scene.environmentPrompt.isNotBlank()) {
            Text(
                text = scene.environmentPrompt,
                color = HuangguoColors.TextSecondary,
                fontSize = 12.sp,
                lineHeight = 17.sp,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun EpisodeBibleCard(
    episode: Episode,
    onPlayVideo: (String) -> Unit
) {
    val isExported = episode.exportedVideoPath.isNotBlank()
    val hasSource = episode.sourceNovelText.isNotBlank()
    val (badgeBg, badgeFg, badgeText) = when {
        isExported -> Triple(HuangguoColors.SuccessSoftBg, HuangguoColors.EmeraldDone, "已成片")
        hasSource -> Triple(HuangguoColors.AccentSoftBg, HuangguoColors.MangoGold, "原著已载入")
        else -> Triple(HuangguoColors.SurfaceElevated, HuangguoColors.TextSecondary, "待编排")
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(HuangguoColors.SurfaceCard)
            .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(14.dp))
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = "第 ${episode.episodeNumber} 章",
                color = HuangguoColors.MangoGold,
                fontSize = 11.5.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .background(HuangguoColors.AccentSoftBg)
                    .padding(horizontal = 7.dp, vertical = 2.dp)
            )
            Text(
                text = episode.title.ifBlank { "未命名章节" },
                color = HuangguoColors.TextPrimary,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            Text(
                text = badgeText,
                color = badgeFg,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .background(badgeBg)
                    .padding(horizontal = 7.dp, vertical = 2.dp)
            )
        }

        if (episode.synopsis.isNotBlank()) {
            Text(
                text = episode.synopsis,
                color = HuangguoColors.TextSecondary,
                fontSize = 12.sp,
                lineHeight = 17.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = if (hasSource) {
                    "原著 ${episode.sourceNovelText.length} 字 · 忠实校验就绪"
                } else {
                    "等待导入原著正文"
                },
                color = HuangguoColors.TextMuted,
                fontSize = 11.5.sp
            )
            if (isExported) {
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(HuangguoColors.SuccessSoftBg)
                        .clickable { onPlayVideo(episode.exportedVideoPath) }
                        .padding(horizontal = 10.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.PlayArrow,
                        contentDescription = null,
                        tint = HuangguoColors.EmeraldDone,
                        modifier = Modifier.size(14.dp)
                    )
                    Text(
                        text = "播放成片",
                        color = HuangguoColors.EmeraldDone,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        }
    }
}

@Composable
private fun BibleEmptyPlaceholder(
    title: String,
    subtitle: String
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(HuangguoColors.SurfaceCard)
            .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(14.dp))
            .padding(20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Text(
            text = title,
            color = HuangguoColors.TextPrimary,
            fontSize = 14.sp,
            fontWeight = FontWeight.SemiBold
        )
        Text(
            text = subtitle,
            color = HuangguoColors.TextMuted,
            fontSize = 12.5.sp,
            lineHeight = 18.sp
        )
    }
}
