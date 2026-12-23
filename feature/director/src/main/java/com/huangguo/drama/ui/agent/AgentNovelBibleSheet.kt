package com.huangguo.drama.ui.agent

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Place
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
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
import com.huangguo.drama.ui.theme.HuangguoColors

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AgentNovelBibleSheet(
    activeProject: DramaProject?,
    characters: List<CharacterAsset>,
    scenes: List<SceneAsset>,
    episodes: List<Episode>,
    onOpenComicFile: (String) -> Unit,
    studio: com.huangguo.drama.ui.comic.ComicStudioCallbacks,
    onEditOutfits: () -> Unit,
    onOpenGlobalStyle: () -> Unit = onEditOutfits,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var selectedTab by rememberSaveable { mutableIntStateOf(0) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        sheetMaxWidth = androidx.compose.ui.unit.Dp.Unspecified,
        containerColor = HuangguoColors.ObsidianBg,
        dragHandle = { BottomSheetDefaults.DragHandle(color = HuangguoColors.BorderSubtle) }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Sheet header
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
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
                        text = activeProject?.visualStyle?.ifBlank { "全书角色设定、场景资产与漫画章节进度" }
                            ?: "全书角色设定、场景资产与漫画章节进度",
                        color = HuangguoColors.TextMuted,
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                TextButton(onClick = onOpenGlobalStyle) {
                    Text("全局画风", color = HuangguoColors.MangoGold, fontWeight = FontWeight.Bold)
                }
                IconButton(onClick = onDismiss) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = "关闭设定集",
                        tint = HuangguoColors.TextSecondary
                    )
                }
            }

            val cards: @Composable (Boolean) -> Unit = { wide ->
                Column(Modifier.padding(horizontal = 10.dp)) {
                    val tabs = listOf(
                        "角色定妆 (${characters.size})",
                        "场景设定 (${scenes.size})",
                        "章节进度 (${episodes.size})"
                    ) + if (wide) emptyList() else listOf("人物图谱")
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(HuangguoColors.SurfaceElevated)
                            .padding(4.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        tabs.forEachIndexed { index, label ->
                            val active = selectedTab.coerceAtMost(tabs.lastIndex) == index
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

                    if (!wide && selectedTab == 3) {
                        ProjectTimeline(activeProject?.id, characters, episodes, studio, onEditOutfits)
                    } else LazyColumn(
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
                                            subtitle = "可在对话中让总导演“提取全书角色并出定妆照”，锁定主角外貌与画风设定。"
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
                                            subtitle = "导入小说 TXT / EPUB 后，这里会展示每章的原著字数与漫画导出状态。"
                                        )
                                    }
                                } else {
                                    items(
                                        episodes.sortedBy { it.episodeNumber },
                                        key = { it.id }
                                    ) { episode ->
                                        EpisodeBibleCard(
                                            episode = episode,
                                            onOpenComicFile = { path ->
                                                onDismiss()
                                                onOpenComicFile(path)
                                            }
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
            com.huangguo.drama.ui.components.StudioColumns(rail = { cards(true) }) { wide ->
                if (wide) ProjectTimeline(activeProject?.id, characters, episodes, studio, onEditOutfits)
                else cards(false)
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
    onOpenComicFile: (String) -> Unit
) {
    val isExported = episode.exportedComicPath.isNotBlank()
    val hasSource = episode.sourceNovelText.isNotBlank()
    val (badgeBg, badgeFg, badgeText) = when {
        isExported -> Triple(HuangguoColors.SuccessSoftBg, HuangguoColors.EmeraldDone, "已导出")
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
                        .clickable { onOpenComicFile(episode.exportedComicPath) }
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
                        text = "查看漫画",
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
