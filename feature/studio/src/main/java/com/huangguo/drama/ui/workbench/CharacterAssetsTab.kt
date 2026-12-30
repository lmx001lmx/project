package com.huangguo.drama.ui.workbench

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.huangguo.drama.data.UnusedProjectAssets
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.CharacterNameMatcher
import com.huangguo.drama.domain.model.SceneAsset
import com.huangguo.drama.ui.components.DirectorDisclosureCard
import com.huangguo.drama.ui.components.HuangguoIcons
import com.huangguo.drama.ui.components.MangoGradientButton
import com.huangguo.drama.ui.theme.HuangguoColors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun CharacterAssetsTab(
    projectId: String,
    characters: List<CharacterAsset>,
    scenes: List<SceneAsset>,
    busyAssetActions: Set<String>,
    storyBibleNotes: String = "",
    isExtractingStoryBible: Boolean = false,
    onSaveStoryBible: (String) -> Unit = {},
    onExtractStoryBible: () -> Unit = {},
    onSaveCharacter: (CharacterAsset) -> Unit,
    onDeleteCharacter: (String) -> Unit,
    onSaveScene: (SceneAsset) -> Unit,
    onDeleteScene: (String) -> Unit,
    onGenerateCharacterPortrait: (String) -> Unit,
    onGenerateSceneConceptArt: (String) -> Unit,
    onUpdateCharacterOutfitState: (characterId: String, outfitState: String) -> Unit,
    isBatchGeneratingAssets: Boolean = false,
    isMergingCharacters: Boolean = false,
    onMergeCharacters: (sourceCharacterId: String, targetCharacterId: String) -> Unit = { _, _ -> },
    onBatchGenerateVisualAssets: () -> Unit = {},
    onBindCharacterRefImage: suspend (characterId: String, imageFile: File) -> Unit = { _, _ -> },
    onBindSceneRefImage: suspend (sceneId: String, imageFile: File) -> Unit = { _, _ -> },
    characterAppearanceIndex: Map<String, Pair<List<Int>, Int>> = emptyMap(),
    unusedProjectAssets: UnusedProjectAssets? = null,
    isCleaningUnusedAssets: Boolean = false,
    onCleanupUnusedAssets: () -> Unit = {},
    onDeriveSceneVariant: (sceneId: String, variantLabel: String) -> Unit = { _, _ -> },
    turnaroundCharacterIds: Set<String> = emptySet(),
    onGenerateCharacterTurnaround: (characterId: String) -> Unit = {},
    characterAnalyticsSummary: String = "",
    onStatusMessage: (String) -> Unit,
    turnaroundFilePaths: Map<String, String> = emptyMap(),
    onBatchGenerateTurnarounds: (() -> Unit)? = null,
    onOpenGlobalAssetLibrary: (() -> Unit)? = null,
    onSaveCharacterToGlobalLibrary: ((String) -> Unit)? = null,
    onOpenCharacterVariants: ((String) -> Unit)? = null,
    onSaveSceneToGlobalLibrary: ((String) -> Unit)? = null,
    onOpenGlobalStyle: (() -> Unit)? = null
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var storyBibleDraft by remember(projectId, storyBibleNotes) { mutableStateOf(storyBibleNotes) }
    var showAddDialog by remember(projectId) { mutableStateOf(false) }
    var showAddSceneDialog by remember(projectId) { mutableStateOf(false) }
    var editingCharacter by remember(projectId) { mutableStateOf<CharacterAsset?>(null) }
    var editingScene by remember(projectId) { mutableStateOf<SceneAsset?>(null) }
    var showCleanupConfirmation by remember(projectId) { mutableStateOf(false) }
    var previewTurnaroundChar by remember(projectId) { mutableStateOf<CharacterAsset?>(null) }
    var editingOutfitCharId by remember(projectId) { mutableStateOf<String?>(null) }
    var mergingSourceCharId by remember(projectId) { mutableStateOf<String?>(null) }
    var outfitDraft by remember(projectId) { mutableStateOf("") }
    var pendingRefImageTarget by remember(projectId) { mutableStateOf<Pair<Boolean, String>?>(null) }
    var isCopyingRefImage by remember(projectId) { mutableStateOf(false) }

    val refImagePicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        val target = pendingRefImageTarget
        pendingRefImageTarget = null
        if (uri != null && target != null && !isCopyingRefImage) {
            isCopyingRefImage = true
            scope.launch {
                try {
                    val ext = withContext(Dispatchers.IO) {
                        val mime = context.contentResolver.getType(uri).orEmpty().lowercase(Locale.US)
                        when {
                            mime.contains("png") -> "png"
                            mime.contains("webp") -> "webp"
                            else -> "jpg"
                        }
                    }
                    val prefix = if (target.first) "char_ref" else "scene_ref"
                    cacheStudioMedia(context, uri, prefix, ".$ext", StudioMediaLimit.IMAGE).useStagedMedia { copied ->
                        if (target.first) onBindCharacterRefImage(target.second, copied)
                        else onBindSceneRefImage(target.second, copied)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    onStatusMessage("读取相册参考图失败：${e.message}")
                } finally {
                    isCopyingRefImage = false
                }
            }
        }
    }

    val unusedCount = (unusedProjectAssets?.unusedCharacterIds?.size ?: 0) +
        (unusedProjectAssets?.unusedSceneIds?.size ?: 0)
    val duplicateCandidates = remember(characters) {
        CharacterNameMatcher.findDuplicateCandidates(characters)
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        if (duplicateCandidates.isNotEmpty()) {
            item(key = "duplicate_characters_banner") {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(HuangguoColors.InfoSoftBg)
                        .border(1.dp, HuangguoColors.SkyProcessing.copy(alpha = 0.35f), RoundedCornerShape(12.dp))
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = "发现 ${duplicateCandidates.size} 组疑似重复/别名角色（可一键合并并保留别名）",
                        color = HuangguoColors.SkyProcessing,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        duplicateCandidates.take(6).forEach { candidate ->
                            ChipButton(
                                label = "将「${candidate.sourceName}」并入「${candidate.targetName}」",
                                selected = false,
                                enabled = !isMergingCharacters
                            ) {
                                onMergeCharacters(candidate.sourceId, candidate.targetId)
                            }
                        }
                    }
                }
            }
        }
        if (unusedCount > 0) {
            item(key = "unused_assets_banner") {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(HuangguoColors.WarningSoftBg)
                        .border(1.dp, HuangguoColors.FlameOrange.copy(alpha = 0.4f), RoundedCornerShape(12.dp))
                        .clickable(enabled = !isCleaningUnusedAssets) { showCleanupConfirmation = true }
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = if (isCleaningUnusedAssets) {
                            "正在清理未引用角色/场景..."
                        } else {
                            "发现 $unusedCount 个未引用角色/场景 · 一键清理"
                        },
                        color = HuangguoColors.WarningInk,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }
        item(key = "story_bible_card") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(HuangguoColors.SurfaceCard)
                    .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(16.dp))
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = "全书设定圣经 (Story Bible)",
                    color = HuangguoColors.TextPrimary,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold
                )
                OutlinedTextField(
                    value = storyBibleDraft,
                    onValueChange = { storyBibleDraft = it },
                    label = { Text("世界观 / 时代背景 / 人物与场景视觉规范") },
                    minLines = 2,
                    maxLines = 5,
                    colors = studioFieldColors(),
                    modifier = Modifier.fillMaxWidth()
                )
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    ChipButton(
                        label = "保存全书设定",
                        selected = true
                    ) {
                        onSaveStoryBible(storyBibleDraft)
                    }
                    ChipButton(
                        label = if (isExtractingStoryBible) "正在提取人物与场景..." else "从小说自动提取人物与场景",
                        selected = !isExtractingStoryBible,
                        enabled = !isExtractingStoryBible
                    ) {
                        onExtractStoryBible()
                    }
                }
            }
        }
        onOpenGlobalStyle?.let { openGlobalStyle ->
            item(key = "global_style_bible_card") {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(HuangguoColors.SurfaceCard)
                        .border(1.dp, HuangguoColors.MangoGold.copy(alpha = 0.45f), RoundedCornerShape(16.dp))
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = "画风与视觉基准",
                        color = HuangguoColors.TextPrimary,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "编辑全局画风圣经（ComicBible）。未配置时使用项目视觉风格；情绪板和 Seed 会补充到生图提示词。",
                        color = HuangguoColors.TextMuted,
                        fontSize = 11.5.sp,
                        lineHeight = 16.sp
                    )
                    MangoGradientButton(
                        text = "编辑全局画风圣经",
                        onClick = openGlobalStyle,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        }

        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "角色一致性锁定库",
                        color = HuangguoColors.TextPrimary,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "绑定外貌锚点与参考图，生成角色与漫画分格时自动注入防止串脸",
                        color = HuangguoColors.TextMuted,
                        fontSize = 11.sp
                    )
                }
                MangoGradientButton(
                    text = "添加角色",
                    onClick = { showAddDialog = true },
                    icon = {
                        Icon(
                            imageVector = HuangguoIcons.PersonAdd,
                            contentDescription = null,
                            tint = Color.White,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                )
            }
            Spacer(modifier = Modifier.height(8.dp))
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                ChipButton(
                    label = if (isBatchGeneratingAssets) "补齐角色与场景图中..." else "一键补齐全部角色与场景图",
                    selected = !isBatchGeneratingAssets,
                    enabled = !isBatchGeneratingAssets && (characters.isNotEmpty() || scenes.isNotEmpty())
                ) {
                    onBatchGenerateVisualAssets()
                }
            }
            Spacer(modifier = Modifier.height(8.dp))
            DirectorDisclosureCard(
                title = "批量生成角色与场景图",
                summary = "${characters.size} 位角色 · ${scenes.size} 处场景 · 定妆、四视图与场景参考"
            ) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (onBatchGenerateTurnarounds != null) {
                        ChipButton(
                            label = "一键补齐四视图",
                            selected = false,
                            enabled = !isBatchGeneratingAssets && characters.isNotEmpty()
                        ) {
                            onBatchGenerateTurnarounds()
                        }
                    }
                    if (onOpenGlobalAssetLibrary != null) {
                        ChipButton(
                            label = "从全局库导入",
                            selected = false,
                            enabled = true
                        ) {
                            onOpenGlobalAssetLibrary()
                        }
                    }
                }
            }
            if (characterAnalyticsSummary.isNotBlank()) {
                Spacer(modifier = Modifier.height(8.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(HuangguoColors.InsetSurface)
                        .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(10.dp))
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = characterAnalyticsSummary,
                        color = HuangguoColors.TextSecondary,
                        fontSize = 11.5.sp,
                        lineHeight = 16.sp
                    )
                }
            }
        }

        if (characters.isEmpty()) {
            item(key = "empty_characters") {
                Text(
                    text = "暂无角色资产，点击「添加角色」锁定主角外貌与服装",
                    color = HuangguoColors.TextMuted,
                    fontSize = 12.sp
                )
            }
        }

        items(characters, key = { it.id }) { char ->
            CharacterAssetCard(
                char = char,
                characters = characters,
                busyAssetActions = busyAssetActions,
                characterAppearanceIndex = characterAppearanceIndex,
                turnaroundCharacterIds = turnaroundCharacterIds,
                editingOutfitCharId = editingOutfitCharId,
                outfitDraft = outfitDraft,
                mergingSourceCharId = mergingSourceCharId,
                isCopyingRefImage = isCopyingRefImage,
                isMergingCharacters = isMergingCharacters,
                isBatchGeneratingAssets = isBatchGeneratingAssets,
                onGenerateCharacterPortrait = onGenerateCharacterPortrait,
                onGenerateCharacterTurnaround = onGenerateCharacterTurnaround,
                onPickRefImage = { charId ->
                    pendingRefImageTarget = true to charId
                    refImagePicker.launch("image/*")
                },
                onToggleOutfitEditor = { target ->
                    if (editingOutfitCharId == target.id) {
                        editingOutfitCharId = null
                    } else {
                        editingOutfitCharId = target.id
                        outfitDraft = target.outfitState
                    }
                },
                onOutfitDraftChange = { outfitDraft = it },
                onCancelOutfitEdit = { editingOutfitCharId = null },
                onSaveOutfitEdit = { target ->
                    val nextOutfit = outfitDraft.trim()
                    editingOutfitCharId = null
                    onUpdateCharacterOutfitState(target.id, nextOutfit)
                },
                onToggleMergeSource = { charId ->
                    mergingSourceCharId = if (mergingSourceCharId == charId) null else charId
                },
                onMergeInto = { sourceId, targetId ->
                    mergingSourceCharId = null
                    onMergeCharacters(sourceId, targetId)
                },
                onOpenTurnaroundPreview = { previewTurnaroundChar = it },
                onSaveCharacterToGlobalLibrary = onSaveCharacterToGlobalLibrary,
                onOpenCharacterVariants = onOpenCharacterVariants,
                onDeleteCharacter = onDeleteCharacter,
                onEditCharacter = { editingCharacter = it }
            )
        }
        item {
            Spacer(modifier = Modifier.height(6.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "场景一致性资产库 (${scenes.size})",
                        color = HuangguoColors.TextPrimary,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "锁定固定场景环境与布光，避免切镜头换背景",
                        color = HuangguoColors.TextMuted,
                        fontSize = 11.sp
                    )
                }
                ChipButton(label = "+ 添加场景", selected = true) { showAddSceneDialog = true }
            }
        }

        if (scenes.isEmpty()) {
            item(key = "empty_scenes") {
                Text(
                    text = "暂无场景资产，点击「+ 添加场景」固定背景与布光",
                    color = HuangguoColors.TextMuted,
                    fontSize = 12.sp
                )
            }
        }

        items(scenes, key = { it.id }) { sc ->
            SceneAssetCard(
                sc = sc,
                busyAssetActions = busyAssetActions,
                isCopyingRefImage = isCopyingRefImage,
                onGenerateSceneConceptArt = onGenerateSceneConceptArt,
                onPickRefImage = { sceneId ->
                    pendingRefImageTarget = false to sceneId
                    refImagePicker.launch("image/*")
                },
                onDeriveSceneVariant = onDeriveSceneVariant,
                onSaveSceneToGlobalLibrary = onSaveSceneToGlobalLibrary,
                onDeleteScene = onDeleteScene,
                onEditScene = { editingScene = it }
            )
        }
    }

    if (showCleanupConfirmation) {
        DestructiveActionDialog(
            title = "清理未引用资产？",
            message = "将删除当前未被分镜引用的 $unusedCount 个角色或场景及其项目内图片。此操作无法撤销。",
            onDismiss = { showCleanupConfirmation = false },
            onConfirm = {
                showCleanupConfirmation = false
                if (!isCleaningUnusedAssets && unusedCount > 0) onCleanupUnusedAssets()
            },
            confirmLabel = "确认清理"
        )
    }

    if (showAddSceneDialog || editingScene != null) {
        AddSceneDialog(
            projectId = projectId,
            onDismiss = { showAddSceneDialog = false; editingScene = null },
            onSaveScene = onSaveScene,
            initial = editingScene
        )
    }

    if (showAddDialog || editingCharacter != null) {
        AddCharacterDialog(
            projectId = projectId,
            onDismiss = { showAddDialog = false; editingCharacter = null },
            onSaveCharacter = onSaveCharacter,
            initial = editingCharacter
        )
    }

    previewTurnaroundChar?.let { target ->
        TurnaroundPreviewDialog(
            target = target,
            explicitPath = turnaroundFilePaths[target.id],
            isBusy = "turnaround:${target.id}" in busyAssetActions,
            onDismiss = { previewTurnaroundChar = null },
            onRegenerate = { charId ->
                previewTurnaroundChar = null
                onGenerateCharacterTurnaround(charId)
            }
        )
    }
}
