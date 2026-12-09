package com.huangguo.drama.ui.workbench

import android.content.Context
import android.content.Intent
import android.media.MediaPlayer
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.layout.ContentScale
import coil.compose.AsyncImage
import com.huangguo.drama.data.remote.AutoEpisodeDirector
import com.huangguo.drama.data.remote.AutoProductionProgress
import com.huangguo.drama.data.remote.AutoProductionSummary
import com.huangguo.drama.data.remote.MultiEpisodeProductionReport
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.imePadding
import androidx.compose.material3.Surface
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import com.huangguo.drama.ui.components.HuangguoIcons
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.TabRowDefaults
import androidx.compose.material3.TabRowDefaults.tabIndicatorOffset
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import com.huangguo.drama.data.ProjectBackupSummary
import com.huangguo.drama.data.remote.ScriptGenerationOutput
import com.huangguo.drama.domain.DramaPacingDoctor
import com.huangguo.drama.domain.PacingDiagnosticReport
import com.huangguo.drama.domain.ProductionCostEstimate
import com.huangguo.drama.domain.model.CameraMovement
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.SceneAsset
import com.huangguo.drama.domain.model.ShotScale
import com.huangguo.drama.domain.model.ShotTake
import com.huangguo.drama.domain.model.ShotStatus
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.domain.model.SubtitleStylePreset
import com.huangguo.drama.domain.model.VideoModelConfig
import com.huangguo.drama.domain.model.VideoProviderType
import com.huangguo.drama.media.BgmMoodPreset
import com.huangguo.drama.media.EpisodeQaReport
import com.huangguo.drama.media.FilmColorGrade
import com.huangguo.drama.media.SfxCueType
import com.huangguo.drama.media.ShotTransitionType
import com.huangguo.drama.ui.components.MangoGradientButton
import com.huangguo.drama.ui.components.ShotStatusBadge
import com.huangguo.drama.ui.theme.HuangguoColors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import java.util.UUID

@Composable
fun ProjectStudioScreen(
    project: DramaProject,
    characters: List<CharacterAsset>,
    episodes: List<Episode>,
    allShots: List<StoryboardShot>,
    videoConfigs: List<VideoModelConfig>,
    onBack: () -> Unit,
    onGenerateScript: suspend (premise: String, epCount: Int, shotsPerEp: Int) -> ScriptGenerationOutput,
    onSaveCharacter: (CharacterAsset) -> Unit,
    onDeleteCharacter: (String) -> Unit,
    onSaveShot: (StoryboardShot) -> Unit,
    onDeleteShot: (String) -> Unit,
    onGenerateShotVideo: suspend (String) -> Result<StoryboardShot>,
    onBatchGenerateEpisode: suspend (String) -> Pair<Int, Int>,
    onAssembleEpisode: suspend (episodeId: String, burnSubtitles: Boolean, bgmFile: File?, onProgress: (Int) -> Unit) -> Result<String>,
    onPublishToTheater: suspend (episodeId: String) -> Result<Unit>,
    onSpeakDialogue: (String) -> Unit,
    onGoToModelHub: () -> Unit,
    onOpenTheater: () -> Unit,
    scenes: List<SceneAsset> = emptyList(),
    takes: List<ShotTake> = emptyList(),
    onSaveScene: (SceneAsset) -> Unit = {},
    onDeleteScene: (String) -> Unit = {},
    onGenerateKeyframe: suspend (String) -> Result<StoryboardShot> = { Result.failure(UnsupportedOperationException()) },
    onExtractPrevTailFrame: suspend (shotId: String) -> Result<StoryboardShot> = { Result.failure(UnsupportedOperationException("未配置尾帧提取")) },
    onGenerateShotAudio: suspend (String) -> Result<StoryboardShot> = { Result.failure(UnsupportedOperationException()) },
    onApplyLipSync: suspend (String) -> Result<StoryboardShot> = { Result.failure(UnsupportedOperationException()) },
    onUploadLocalImage: suspend (File) -> Result<String> = { Result.failure(UnsupportedOperationException()) },
    onAutoProduceEpisode: suspend (episodeId: String, onProgress: (AutoProductionProgress) -> Unit) -> Result<AutoProductionSummary> = { _, _ -> Result.failure(UnsupportedOperationException()) },
    onSelectShotTake: (String, ShotTake) -> Unit = { _, _ -> },
    onEnqueueBackgroundBatch: (String) -> Unit = {},
    onExportJianyingDraft: suspend (String) -> Result<String> = { Result.failure(UnsupportedOperationException()) },
    onGenerateCharacterPortrait: suspend (String) -> Result<CharacterAsset> = { Result.failure(UnsupportedOperationException("未配置定妆照服务")) },
    onGenerateSceneConceptArt: suspend (String) -> Result<SceneAsset> = { Result.failure(UnsupportedOperationException("未配置场景生图服务")) },
    onExportEpisodeSrt: suspend (String) -> Result<File> = { Result.failure(UnsupportedOperationException("未配置SRT导出")) },
    onAutoProduceEpisodeWithOptions: (suspend (episodeId: String, enableAutoLipSync: Boolean, onProgress: (AutoProductionProgress) -> Unit) -> Result<AutoProductionSummary>)? = null,
    onAssembleEpisodeWithBgmVolume: (suspend (episodeId: String, burnSubtitles: Boolean, bgmFile: File?, bgmVolume: Float, onProgress: (Int) -> Unit) -> Result<String>)? = null,
    onAssembleEpisodeWithOptions: (suspend (episodeId: String, burnSubtitles: Boolean, bgmFile: File?, bgmVolume: Float, includeCliffhangerEndCard: Boolean, filmColorGrade: FilmColorGrade) -> Result<String>)? = null,
    onReorderShot: suspend (episodeId: String, shotId: String, moveUp: Boolean) -> Boolean = { _, _, _ -> false },
    onGenerateBuiltInBgm: suspend (episodeId: String, preset: BgmMoodPreset) -> Result<File> = { _, _ -> Result.failure(UnsupportedOperationException("未配置内置情绪BGM")) },
    onUpdateCharacterOutfitState: suspend (characterId: String, outfitState: String) -> Unit = { _, _ -> },
    onBindCharacterVoiceRef: suspend (characterId: String, audioFile: File) -> Result<CharacterAsset> = { _, _ -> Result.failure(UnsupportedOperationException("未配置声纹绑定")) },
    onUpdateShotSfxTransition: suspend (shotId: String, sfxCue: String, transitionType: String) -> Unit = { _, _, _ -> },
    onAutoOptimizePacing: suspend (episodeId: String) -> Result<PacingDiagnosticReport> = { Result.failure(UnsupportedOperationException("未配置一键节奏优化")) },
    onGenerateCoverPoster: suspend (episodeId: String) -> Result<File> = { Result.failure(UnsupportedOperationException("未配置封面海报生成")) },
    onExportJianyingZip: suspend (episodeId: String, bgmFile: File?) -> Result<File> = { _, _ -> Result.failure(UnsupportedOperationException("未配置剪映草稿打包")) },
    onUpdateShotTimeline: suspend (shotId: String, trimStartMs: Long, trimEndMs: Long, audioOffsetMs: Long) -> Unit = { _, _, _, _ -> },
    onUpdateEpisodeSubtitleStyle: suspend (episodeId: String, subtitleStyleId: String) -> Unit = { _, _ -> },
    onGenerateNextEpisode: suspend (projectId: String) -> Result<Episode> = { Result.failure(UnsupportedOperationException("未配置连续剧续写")) },
    onInspectExportedEpisode: suspend (episodeId: String) -> Result<EpisodeQaReport> = { Result.failure(UnsupportedOperationException("未配置成片质检")) },
    onApplyLiveActionPreset: suspend (projectId: String) -> Unit = {},
    onBatchGenerateCharactersAndScenes: suspend (projectId: String) -> Result<Pair<Int, Int>> = { Result.failure(UnsupportedOperationException("未配置批量定妆生图")) },
    onAutoProduceAllEpisodes: suspend (projectId: String, burnSubtitles: Boolean, enableAutoLipSync: Boolean, onProgress: (AutoProductionProgress) -> Unit) -> Result<MultiEpisodeProductionReport> = { _, _, _, _ -> Result.failure(UnsupportedOperationException("未配置全剧多集连产")) },
    onAuditionCharacterVoice: suspend (characterId: String, sampleLine: String) -> Result<File> = { _, _ -> Result.failure(UnsupportedOperationException("未配置声纹试听")) },
    onImportNovelSplitEpisodes: suspend (projectId: String, novelText: String, episodeCount: Int) -> Result<List<Episode>> = { _, _, _ -> Result.failure(UnsupportedOperationException("未配置小说拆集")) },
    onUpdateShotLastFrame: suspend (shotId: String, lastFrameUrl: String) -> Unit = { _, _ -> },
    onEnqueueBackgroundProduction: (episodeId: String) -> String = { "" },
    onEstimateEpisodeCost: (suspend (episodeId: String) -> ProductionCostEstimate)? = null,
    onExportProjectBackup: (suspend (projectId: String) -> Result<ProjectBackupSummary>)? = null,
    onRetryFailedShots: (suspend (episodeId: String) -> Result<Int>)? = null,
    modifier: Modifier = Modifier
) {
    val scope = rememberCoroutineScope()
    var selectedTab by remember { mutableIntStateOf(2) } // Default to Storyboard Pipeline for quick action
    val tabs = listOf("剧本拆解", "角色场景", "分镜出片", "合成发布")

    var selectedEpisodeId by remember(project.id) {
        mutableStateOf(episodes.firstOrNull()?.id.orEmpty())
    }
    LaunchedEffect(episodes) {
        if (selectedEpisodeId.isBlank() || episodes.none { it.id == selectedEpisodeId }) {
            selectedEpisodeId = episodes.firstOrNull()?.id.orEmpty()
        }
    }

    var previewClipFiles by remember { mutableStateOf<List<String>?>(null) }
    var statusBanner by remember { mutableStateOf<String?>(null) }
    var isGeneratingScript by remember { mutableStateOf(false) }
    var isImportingNovel by remember { mutableStateOf(false) }
    var isContinuingNextEpisode by remember { mutableStateOf(false) }
    var isInspectingQa by remember { mutableStateOf(false) }
    var qaReportsByEpisode by remember(project.id) { mutableStateOf<Map<String, EpisodeQaReport>>(emptyMap()) }
    var isEstimatingCost by remember { mutableStateOf(false) }
    var productionCostByEpisode by remember(project.id) { mutableStateOf<Map<String, ProductionCostEstimate>>(emptyMap()) }
    var isExportingBackup by remember { mutableStateOf(false) }
    var lastProjectBackup by remember(project.id) { mutableStateOf<ProjectBackupSummary?>(null) }
    var isBatchGenerating by remember { mutableStateOf(false) }
    var isBatchGeneratingAssets by remember { mutableStateOf(false) }
    var isAutoProducingAll by remember { mutableStateOf(false) }
    var activeVoicePlayer by remember { mutableStateOf<MediaPlayer?>(null) }
    DisposableEffect(Unit) {
        onDispose {
            runCatching { activeVoicePlayer?.release() }
            activeVoicePlayer = null
        }
    }
    var isAssembling by remember { mutableStateOf(false) }
    var isExportingJianying by remember { mutableStateOf(false) }
    var isExportingSrt by remember { mutableStateOf(false) }
    var isPublishing by remember { mutableStateOf(false) }
    var isReorderingShots by remember { mutableStateOf(false) }
    var isOptimizingPacing by remember { mutableStateOf(false) }
    var isGeneratingCover by remember { mutableStateOf(false) }
    var isExportingZip by remember { mutableStateOf(false) }
    var lastExportedSrtFile by remember(selectedEpisodeId) { mutableStateOf<File?>(null) }
    var lastCoverPosterFile by remember(selectedEpisodeId) { mutableStateOf<File?>(null) }
    var lastJianyingZipFile by remember(selectedEpisodeId) { mutableStateOf<File?>(null) }
    var busyShotActions by remember { mutableStateOf(emptySet<String>()) }
    var busyAssetActions by remember { mutableStateOf(emptySet<String>()) }
    var mergeProgress by remember { mutableIntStateOf(0) }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(HuangguoColors.ObsidianBg)
            .imePadding()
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
                    text = "${project.genre.label} · ${project.aspectRatio} · $defaultBadge",
                    color = HuangguoColors.TextMuted,
                    fontSize = 11.sp,
                    maxLines = 1
                )
            }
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
                Text(
                    text = "关闭",
                    color = HuangguoColors.TextMuted,
                    fontSize = 11.sp,
                    modifier = Modifier.clickable { statusBanner = null }
                )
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
                    onClick = { selectedTab = idx },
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

        when (selectedTab) {
            0 -> ScriptAndAiSplitTab(
                project = project,
                episodes = episodes,
                isGenerating = isGeneratingScript,
                isImportingNovel = isImportingNovel,
                isContinuingNext = isContinuingNextEpisode,
                onApplyLiveActionPreset = {
                    scope.launch {
                        try {
                            onApplyLiveActionPreset(project.id)
                            statusBanner = "已切换为真人影视级写实画风预设"
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            statusBanner = "切换画风失败：${e.message}"
                        }
                    }
                },
                onContinueNext = {
                    if (!isContinuingNextEpisode && !isGeneratingScript) {
                        scope.launch {
                            isContinuingNextEpisode = true
                            statusBanner = "正在基于前情记忆续写下一集..."
                            try {
                                val res = onGenerateNextEpisode(project.id)
                                statusBanner = res.fold(
                                    onSuccess = { ep ->
                                        selectedEpisodeId = ep.id
                                        "已续写生成 ${ep.title}！"
                                    },
                                    onFailure = { "续写下一集失败：${it.message}" }
                                )
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                statusBanner = "续写下一集失败：${e.message}"
                            } finally {
                                isContinuingNextEpisode = false
                            }
                        }
                    }
                },
                onGenerate = { premise, epCount, shotsPerEp ->
                    if (!isGeneratingScript) {
                        scope.launch {
                            isGeneratingScript = true
                            try {
                                val out = onGenerateScript(premise, epCount, shotsPerEp)
                                statusBanner = out.note
                                out.episodes.firstOrNull()?.let { selectedEpisodeId = it.id }
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                statusBanner = "剧本生成失败：${e.message}"
                            } finally {
                                isGeneratingScript = false
                            }
                        }
                    }
                },
                onImportNovelSplit = { novelText, count ->
                    if (!isImportingNovel && !isGeneratingScript && !isContinuingNextEpisode) {
                        scope.launch {
                            isImportingNovel = true
                            statusBanner = "正在拆解长小说为多集分镜..."
                            try {
                                val res = onImportNovelSplitEpisodes(project.id, novelText, count)
                                statusBanner = res.fold(
                                    onSuccess = { eps ->
                                        eps.firstOrNull()?.let { selectedEpisodeId = it.id }
                                        "已从长小说拆出 ${eps.size} 集剧本与分镜！"
                                    },
                                    onFailure = { "长小说拆集失败：${it.message}" }
                                )
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                statusBanner = "长小说拆集失败：${e.message}"
                            } finally {
                                isImportingNovel = false
                            }
                        }
                    }
                },
                onJumpToStoryboard = { epId ->
                    selectedEpisodeId = epId
                    selectedTab = 2
                }
            )

            1 -> CharacterAssetsTab(
                projectId = project.id,
                characters = characters,
                scenes = scenes,
                busyAssetActions = busyAssetActions,
                onSaveCharacter = onSaveCharacter,
                onDeleteCharacter = onDeleteCharacter,
                onSaveScene = onSaveScene,
                onDeleteScene = onDeleteScene,
                onGenerateCharacterPortrait = { charId ->
                    val lockKey = "portrait:$charId"
                    if (lockKey !in busyAssetActions) {
                        scope.launch {
                            busyAssetActions = busyAssetActions + lockKey
                            statusBanner = "正在生成角色定妆照..."
                            try {
                                val res = onGenerateCharacterPortrait(charId)
                                statusBanner = res.fold(
                                    onSuccess = { "角色「${it.name}」定妆照已生成！" },
                                    onFailure = { "定妆照生成失败：${it.message}" }
                                )
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                statusBanner = "定妆照生成失败：${e.message}"
                            } finally {
                                busyAssetActions = busyAssetActions - lockKey
                            }
                        }
                    }
                },
                onGenerateSceneConceptArt = { sceneId ->
                    val lockKey = "scene_art:$sceneId"
                    if (lockKey !in busyAssetActions) {
                        scope.launch {
                            busyAssetActions = busyAssetActions + lockKey
                            statusBanner = "正在生成场景概念图..."
                            try {
                                val res = onGenerateSceneConceptArt(sceneId)
                                statusBanner = res.fold(
                                    onSuccess = { "场景「${it.name}」概念图已生成！" },
                                    onFailure = { "概念图生成失败：${it.message}" }
                                )
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                statusBanner = "概念图生成失败：${e.message}"
                            } finally {
                                busyAssetActions = busyAssetActions - lockKey
                            }
                        }
                    }
                },
                onUpdateCharacterOutfitState = { charId, outfitState ->
                    val lockKey = "outfit:$charId"
                    if (lockKey !in busyAssetActions) {
                        scope.launch {
                            busyAssetActions = busyAssetActions + lockKey
                            try {
                                onUpdateCharacterOutfitState(charId, outfitState)
                                statusBanner = "角色本集着装/状态已更新"
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                statusBanner = "更新着装状态失败：${e.message}"
                            } finally {
                                busyAssetActions = busyAssetActions - lockKey
                            }
                        }
                    }
                },
                onBindCharacterVoiceRef = { charId, audioFile ->
                    val lockKey = "voice:$charId"
                    if (lockKey !in busyAssetActions) {
                        scope.launch {
                            busyAssetActions = busyAssetActions + lockKey
                            statusBanner = "正在绑定角色参考干声..."
                            try {
                                val res = onBindCharacterVoiceRef(charId, audioFile)
                                statusBanner = res.fold(
                                    onSuccess = { "角色「${it.name}」参考干声已绑定！" },
                                    onFailure = { "参考干声绑定失败：${it.message}" }
                                )
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                statusBanner = "参考干声绑定失败：${e.message}"
                            } finally {
                                busyAssetActions = busyAssetActions - lockKey
                            }
                        }
                    }
                },
                isBatchGeneratingAssets = isBatchGeneratingAssets,
                onBatchGenerateCharactersAndScenes = {
                    if (!isBatchGeneratingAssets) {
                        scope.launch {
                            isBatchGeneratingAssets = true
                            statusBanner = "正在批量生成全员定妆照与场景概念图..."
                            try {
                                val res = onBatchGenerateCharactersAndScenes(project.id)
                                statusBanner = res.fold(
                                    onSuccess = { (charCount, sceneCount) ->
                                        "已完成批量生图：角色定妆照 $charCount 张、场景概念图 $sceneCount 张"
                                    },
                                    onFailure = { "批量定妆/场景生图失败：${it.message}" }
                                )
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                statusBanner = "批量定妆/场景生图失败：${e.message}"
                            } finally {
                                isBatchGeneratingAssets = false
                            }
                        }
                    }
                },
                onAuditionCharacterVoice = { charId ->
                    val lockKey = "audition:$charId"
                    if (lockKey !in busyAssetActions) {
                        scope.launch {
                            busyAssetActions = busyAssetActions + lockKey
                            val charName = characters.firstOrNull { it.id == charId }?.name.orEmpty().ifBlank { "角色" }
                            statusBanner = "正在生成角色「$charName」声纹试听..."
                            try {
                                val res = onAuditionCharacterVoice(charId, "")
                                statusBanner = res.fold(
                                    onSuccess = { audioFile ->
                                        runCatching {
                                            activeVoicePlayer?.release()
                                            activeVoicePlayer = MediaPlayer().apply {
                                                setDataSource(audioFile.absolutePath)
                                                setOnCompletionListener { mp ->
                                                    runCatching { mp.release() }
                                                    if (activeVoicePlayer === mp) {
                                                        activeVoicePlayer = null
                                                    }
                                                }
                                                prepare()
                                                start()
                                            }
                                        }
                                        "已生成角色「$charName」声纹试听"
                                    },
                                    onFailure = { "声纹试听失败：${it.message}" }
                                )
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                statusBanner = "声纹试听失败：${e.message}"
                            } finally {
                                busyAssetActions = busyAssetActions - lockKey
                            }
                        }
                    }
                },
                onStatusMessage = { msg -> statusBanner = msg }
            )

            2 -> StoryboardPipelineTab(
                project = project,
                episodes = episodes,
                selectedEpisodeId = selectedEpisodeId,
                onSelectEpisode = { selectedEpisodeId = it },
                shots = allShots.filter { it.episodeId == selectedEpisodeId }.sortedBy { it.shotIndex },
                characters = characters,
                videoConfigs = videoConfigs,
                busyShotActions = busyShotActions,
                onSaveShot = onSaveShot,
                onDeleteShot = onDeleteShot,
                onGenerateShot = { shotId ->
                    val lockKey = "video:$shotId"
                    if (lockKey !in busyShotActions) {
                        scope.launch {
                            busyShotActions = busyShotActions + lockKey
                            try {
                                val res = onGenerateShotVideo(shotId)
                                statusBanner = res.fold(
                                    onSuccess = { "镜 #${it.shotIndex} 视频生成成功！" },
                                    onFailure = { "生成失败：${it.message}" }
                                )
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                statusBanner = "生成失败：${e.message}"
                            } finally {
                                busyShotActions = busyShotActions - lockKey
                            }
                        }
                    }
                },
                isBatchGenerating = isBatchGenerating,
                onBatchGenerate = { epId ->
                    if (!isBatchGenerating) {
                        scope.launch {
                            isBatchGenerating = true
                            statusBanner = "正在批量调度本集分镜视频任务..."
                            try {
                                val (ok, fail) = onBatchGenerateEpisode(epId)
                                statusBanner = "批量生成结束：成功 $ok 镜，失败 $fail 镜"
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                statusBanner = "批量生成失败：${e.message}"
                            } finally {
                                isBatchGenerating = false
                            }
                        }
                    }
                },
                takes = takes,
                onGenerateKeyframe = { shotId ->
                    val lockKey = "keyframe:$shotId"
                    if (lockKey !in busyShotActions) {
                        scope.launch {
                            busyShotActions = busyShotActions + lockKey
                            statusBanner = "正在生成分镜关键帧首图..."
                            try {
                                val res = onGenerateKeyframe(shotId)
                                statusBanner = res.fold(
                                    onSuccess = { "镜 #${it.shotIndex} 首帧图已就绪！" },
                                    onFailure = { "生图失败：${it.message}" }
                                )
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                statusBanner = "生图失败：${e.message}"
                            } finally {
                                busyShotActions = busyShotActions - lockKey
                            }
                        }
                    }
                },
                onExtractPrevTailFrame = { shotId ->
                    val lockKey = "tail:$shotId"
                    if (lockKey !in busyShotActions) {
                        scope.launch {
                            busyShotActions = busyShotActions + lockKey
                            try {
                                val res = onExtractPrevTailFrame(shotId)
                                statusBanner = res.fold(
                                    onSuccess = { "已提取上一镜尾帧作为镜 #${it.shotIndex} 首帧！" },
                                    onFailure = { "尾帧提取失败：${it.message}" }
                                )
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                statusBanner = "尾帧提取失败：${e.message}"
                            } finally {
                                busyShotActions = busyShotActions - lockKey
                            }
                        }
                    }
                },
                onGenerateShotAudio = { shotId ->
                    val lockKey = "audio:$shotId"
                    if (lockKey !in busyShotActions) {
                        scope.launch {
                            busyShotActions = busyShotActions + lockKey
                            statusBanner = "正在合成角色情感配音..."
                            try {
                                val res = onGenerateShotAudio(shotId)
                                statusBanner = res.fold(
                                    onSuccess = { "镜 #${it.shotIndex} 配音已生成 (${it.audioDurationMs}ms)！" },
                                    onFailure = { "配音失败：${it.message}" }
                                )
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                statusBanner = "配音失败：${e.message}"
                            } finally {
                                busyShotActions = busyShotActions - lockKey
                            }
                        }
                    }
                },
                onSelectTake = onSelectShotTake,
                scenes = scenes,
                onApplyLipSync = { shotId ->
                    val lockKey = "lipsync:$shotId"
                    if (lockKey !in busyShotActions) {
                        scope.launch {
                            busyShotActions = busyShotActions + lockKey
                            statusBanner = "正在提交对口型任务 (Lip-Sync)..."
                            try {
                                val res = onApplyLipSync(shotId)
                                statusBanner = res.fold(
                                    onSuccess = { "镜 #${it.shotIndex} 对口型视频已生成！" },
                                    onFailure = { "对口型失败：${it.message}" }
                                )
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                statusBanner = "对口型失败：${e.message}"
                            } finally {
                                busyShotActions = busyShotActions - lockKey
                            }
                        }
                    }
                },
                onUploadLocalImage = onUploadLocalImage,
                onAutoProduceEpisode = { epId, enableAutoLipSync ->
                    if (!isBatchGenerating) {
                        scope.launch {
                            isBatchGenerating = true
                            try {
                                val progressCb: (AutoProductionProgress) -> Unit = { prog ->
                                    scope.launch {
                                        statusBanner = "[${prog.currentStep}/${prog.totalSteps}] ${prog.stage}"
                                    }
                                }
                                val res = if (onAutoProduceEpisodeWithOptions != null) {
                                    onAutoProduceEpisodeWithOptions(epId, enableAutoLipSync, progressCb)
                                } else {
                                    onAutoProduceEpisode(epId, progressCb)
                                }
                                statusBanner = res.fold(
                                    onSuccess = { s ->
                                        "一键全自动制片完成：成片 ${s.videosSucceeded}/${s.totalShots} 镜，配音 ${s.audioGenerated} 镜" +
                                            if (!s.exportedVideoPath.isNullOrBlank()) "，已导出单集MP4！" else ""
                                    },
                                    onFailure = { "全自动制片失败：${it.message}" }
                                )
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                statusBanner = "全自动制片失败：${e.message}"
                            } finally {
                                isBatchGenerating = false
                            }
                        }
                    }
                },
                onEnqueueBackgroundBatch = { epId ->
                    onEnqueueBackgroundBatch(epId)
                    statusBanner = "已加入 WorkManager 后台队列，切后台/锁屏也能继续出片！"
                },
                onEnqueueBackgroundProduction = { epId ->
                    val workId = onEnqueueBackgroundProduction(epId)
                    statusBanner = if (workId.isNotBlank()) {
                        "已加入后台制片队列（任务ID：$workId），切后台/锁屏不中断！"
                    } else {
                        "已加入后台制片队列，切后台/锁屏不中断！"
                    }
                },
                onUpdateShotLastFrame = { shotId, lastFrameUrl ->
                    val lockKey = "lastframe:$shotId"
                    if (lockKey !in busyShotActions) {
                        scope.launch {
                            busyShotActions = busyShotActions + lockKey
                            try {
                                onUpdateShotLastFrame(shotId, lastFrameUrl)
                                statusBanner = if (lastFrameUrl.isNotBlank()) {
                                    "已锁定分镜尾帧参考图"
                                } else {
                                    "已清除分镜尾帧锁定"
                                }
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                statusBanner = "锁定尾帧失败：${e.message}"
                            } finally {
                                busyShotActions = busyShotActions - lockKey
                            }
                        }
                    }
                },
                isReorderingShots = isReorderingShots,
                onReorderShot = { epId, shotId, moveUp ->
                    if (!isReorderingShots) {
                        scope.launch {
                            isReorderingShots = true
                            try {
                                val moved = onReorderShot(epId, shotId, moveUp)
                                if (moved) {
                                    statusBanner = if (moveUp) "已上移分镜顺序" else "已下移分镜顺序"
                                }
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                statusBanner = "调整分镜顺序失败：${e.message}"
                            } finally {
                                isReorderingShots = false
                            }
                        }
                    }
                },
                onUpdateShotTimeline = { shotId, trimStartMs, trimEndMs, audioOffsetMs ->
                    scope.launch {
                        try {
                            onUpdateShotTimeline(shotId, trimStartMs, trimEndMs, audioOffsetMs)
                            val offsetStr = if (audioOffsetMs >= 0L) "+${audioOffsetMs}ms" else "${audioOffsetMs}ms"
                            statusBanner = "已更新分镜时间轴：入点 ${trimStartMs}ms · 口型偏移 $offsetStr"
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            statusBanner = "更新时间轴失败：${e.message}"
                        }
                    }
                },
                onUpdateShotSfxTransition = { shotId, sfxCue, transitionType ->
                    scope.launch {
                        try {
                            onUpdateShotSfxTransition(shotId, sfxCue, transitionType)
                            val sfxLabel = if (sfxCue.isBlank()) "自动" else SfxCueType.fromId(sfxCue).label
                            val transLabel = ShotTransitionType.fromId(transitionType).label
                            statusBanner = "已更新分镜音效($sfxLabel)与转场($transLabel)"
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            statusBanner = "更新音效/转场失败：${e.message}"
                        }
                    }
                },
                isOptimizingPacing = isOptimizingPacing,
                onAutoOptimizePacing = { epId ->
                    if (!isOptimizingPacing) {
                        scope.launch {
                            isOptimizingPacing = true
                            statusBanner = "正在执行红果节奏体检与优化..."
                            try {
                                val res = onAutoOptimizePacing(epId)
                                statusBanner = res.fold(
                                    onSuccess = { report ->
                                        "已完成红果节奏优化：最新评分 ${report.score} 分"
                                    },
                                    onFailure = { "红果节奏优化失败：${it.message}" }
                                )
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                statusBanner = "红果节奏优化失败：${e.message}"
                            } finally {
                                isOptimizingPacing = false
                            }
                        }
                    }
                },
                isEstimatingCost = isEstimatingCost,
                productionCostEstimate = productionCostByEpisode[selectedEpisodeId],
                onRetryFailed = { epId ->
                    val retrier = onRetryFailedShots
                    if (retrier != null && !isBatchGenerating) {
                        scope.launch {
                            isBatchGenerating = true
                            statusBanner = "正在重试本集失败分镜..."
                            try {
                                retrier(epId).fold(
                                    onSuccess = { count ->
                                        statusBanner = if (count > 0) "已重试 $count 个失败分镜" else "本集暂无需要重试的失败分镜"
                                    },
                                    onFailure = { err ->
                                        statusBanner = "重试失败分镜异常：${err.message ?: "未知错误"}"
                                    }
                                )
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                statusBanner = "重试失败分镜异常：${e.message ?: "未知错误"}"
                            } finally {
                                isBatchGenerating = false
                            }
                        }
                    }
                },
                onEstimateEpisodeCost = { epId ->
                    val estimator = onEstimateEpisodeCost
                    if (estimator == null) {
                        statusBanner = "未配置出片成本预估服务"
                    } else if (!isEstimatingCost) {
                        scope.launch {
                            isEstimatingCost = true
                            statusBanner = "正在核算本集出片成本与预计耗时..."
                            try {
                                val estimate = estimator(epId)
                                productionCostByEpisode = productionCostByEpisode + (epId to estimate)
                                val costLabel = formatProductionCostCny(estimate.estimatedCostCny)
                                val durationLabel = formatEstimatedDuration(estimate.estimatedDurationSeconds)
                                statusBanner = "出片成本预估完成（${estimate.providerLabel}）：$costLabel · 预计 $durationLabel"
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                statusBanner = "出片成本预估失败：${e.message}"
                            } finally {
                                isEstimatingCost = false
                            }
                        }
                    }
                },
                isAutoProducingAll = isAutoProducingAll,
                onAutoProduceAllEpisodes = {
                    if (!isBatchGenerating && !isAutoProducingAll) {
                        scope.launch {
                            isAutoProducingAll = true
                            statusBanner = "正在启动全剧多集连产..."
                            try {
                                val progressCb: (AutoProductionProgress) -> Unit = { prog ->
                                    scope.launch {
                                        statusBanner = "[${prog.currentStep}/${prog.totalSteps}] ${prog.stage}"
                                    }
                                }
                                val res = onAutoProduceAllEpisodes(project.id, true, false, progressCb)
                                statusBanner = res.fold(
                                    onSuccess = { report ->
                                        "全剧多集连产完成：成功 ${report.succeededEpisodes}/${report.totalEpisodes} 集，成片 ${report.totalShotsSucceeded} 镜"
                                    },
                                    onFailure = { "全剧多集连产失败：${it.message}" }
                                )
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                statusBanner = "全剧多集连产失败：${e.message}"
                            } finally {
                                isAutoProducingAll = false
                            }
                        }
                    }
                },
                onPreviewShot = { path -> previewClipFiles = listOf(path) },
                onSpeakDialogue = onSpeakDialogue
            )

            3 -> AssembleAndPublishTab(
                episodes = episodes,
                selectedEpisodeId = selectedEpisodeId,
                onSelectEpisode = { selectedEpisodeId = it },
                shots = allShots.filter { it.episodeId == selectedEpisodeId }.sortedBy { it.shotIndex },
                isMerging = isAssembling,
                isExportingJianying = isExportingJianying,
                isExportingSrt = isExportingSrt,
                isGeneratingCover = isGeneratingCover,
                isExportingZip = isExportingZip,
                isPublishing = isPublishing,
                mergeProgress = mergeProgress,
                onPreviewSequence = { paths -> previewClipFiles = paths },
                onAssemble = { epId, burnSubtitles, bgmFile, bgmVolume, includeCliffhangerEndCard, filmColorGrade ->
                    if (!isAssembling) {
                        scope.launch {
                            isAssembling = true
                            mergeProgress = 0
                            try {
                                val progressCb: (Int) -> Unit = { pct ->
                                    scope.launch { mergeProgress = pct }
                                }
                                val res = when {
                                    onAssembleEpisodeWithOptions != null -> {
                                        onAssembleEpisodeWithOptions(
                                            epId,
                                            burnSubtitles,
                                            bgmFile,
                                            bgmVolume,
                                            includeCliffhangerEndCard,
                                            filmColorGrade
                                        )
                                    }
                                    onAssembleEpisodeWithBgmVolume != null -> {
                                        onAssembleEpisodeWithBgmVolume(epId, burnSubtitles, bgmFile, bgmVolume, progressCb)
                                    }
                                    else -> {
                                        onAssembleEpisode(epId, burnSubtitles, bgmFile, progressCb)
                                    }
                                }
                                statusBanner = res.fold(
                                    onSuccess = { "单集多轨 MP4（音画+字幕）已合成并保存到 Movies/HuangguoDrama！" },
                                    onFailure = { "合成失败：${it.message}" }
                                )
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                statusBanner = "合成失败：${e.message}"
                            } finally {
                                isAssembling = false
                                mergeProgress = 0
                            }
                        }
                    }
                },
                lastExportedSrtFile = lastExportedSrtFile,
                lastCoverPosterFile = lastCoverPosterFile,
                lastJianyingZipFile = lastJianyingZipFile,
                onGenerateBuiltInBgm = onGenerateBuiltInBgm,
                onStatusMessage = { msg -> statusBanner = msg },
                onExportSrt = { epId ->
                    if (!isExportingSrt) {
                        scope.launch {
                            isExportingSrt = true
                            statusBanner = "正在导出 SRT 字幕文件..."
                            try {
                                val res = onExportEpisodeSrt(epId)
                                statusBanner = res.fold(
                                    onSuccess = { file ->
                                        if (selectedEpisodeId == epId) {
                                            lastExportedSrtFile = file
                                        }
                                        "SRT 字幕已导出：${file.name}"
                                    },
                                    onFailure = { "SRT 导出失败：${it.message}" }
                                )
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                statusBanner = "SRT 导出失败：${e.message}"
                            } finally {
                                isExportingSrt = false
                            }
                        }
                    }
                },
                onExportJianying = { epId ->
                    if (!isExportingJianying) {
                        scope.launch {
                            isExportingJianying = true
                            statusBanner = "正在导出剪映草稿包..."
                            try {
                                val res = onExportJianyingDraft(epId)
                                statusBanner = res.fold(
                                    onSuccess = { "剪映草稿包已导出：$it" },
                                    onFailure = { "草稿导出失败：${it.message}" }
                                )
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                statusBanner = "草稿导出失败：${e.message}"
                            } finally {
                                isExportingJianying = false
                            }
                        }
                    }
                },
                onPublish = { epId ->
                    if (!isPublishing) {
                        scope.launch {
                            isPublishing = true
                            try {
                                val res = onPublishToTheater(epId)
                                statusBanner = res.fold(
                                    onSuccess = { "已发布到「黄果剧场」，现在即可全屏刷剧观看！" },
                                    onFailure = { "发布失败：${it.message}" }
                                )
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                statusBanner = "发布失败：${e.message}"
                            } finally {
                                isPublishing = false
                            }
                        }
                    }
                },
                onGenerateCoverPoster = { epId ->
                    if (!isGeneratingCover) {
                        scope.launch {
                            isGeneratingCover = true
                            statusBanner = "正在生成 9:16 封面海报..."
                            try {
                                val res = onGenerateCoverPoster(epId)
                                statusBanner = res.fold(
                                    onSuccess = { file ->
                                        if (selectedEpisodeId == epId) {
                                            lastCoverPosterFile = file
                                        }
                                        "9:16 封面海报已生成：${file.absolutePath}"
                                    },
                                    onFailure = { "封面海报生成失败：${it.message}" }
                                )
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                statusBanner = "封面海报生成失败：${e.message}"
                            } finally {
                                isGeneratingCover = false
                            }
                        }
                    }
                },
                onUpdateSubtitleStyle = { epId, styleId ->
                    scope.launch {
                        try {
                            onUpdateEpisodeSubtitleStyle(epId, styleId)
                            statusBanner = "字幕模板已切换：${SubtitleStylePreset.fromId(styleId).label}"
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            statusBanner = "切换字幕模板失败：${e.message}"
                        }
                    }
                },
                onExportJianyingZip = { epId, bgmFile ->
                    if (!isExportingZip) {
                        scope.launch {
                            isExportingZip = true
                            statusBanner = "正在打包剪映草稿 ZIP..."
                            try {
                                val res = onExportJianyingZip(epId, bgmFile)
                                statusBanner = res.fold(
                                    onSuccess = { file ->
                                        if (selectedEpisodeId == epId) {
                                            lastJianyingZipFile = file
                                        }
                                        "剪映草稿 ZIP 已打包：${file.name}"
                                    },
                                    onFailure = { "剪映草稿 ZIP 打包失败：${it.message}" }
                                )
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                statusBanner = "剪映草稿 ZIP 打包失败：${e.message}"
                            } finally {
                                isExportingZip = false
                            }
                        }
                    }
                },
                onUpdateShotTimeline = { shotId, trimStartMs, trimEndMs, audioOffsetMs ->
                    scope.launch {
                        try {
                            onUpdateShotTimeline(shotId, trimStartMs, trimEndMs, audioOffsetMs)
                            val offsetStr = if (audioOffsetMs >= 0L) "+${audioOffsetMs}ms" else "${audioOffsetMs}ms"
                            statusBanner = "已更新分镜时间轴：入点 ${trimStartMs}ms · 口型偏移 $offsetStr"
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            statusBanner = "更新时间轴失败：${e.message}"
                        }
                    }
                },
                onReorderShots = { epId, fromIndex, toIndex ->
                    val epShots = allShots.filter { it.episodeId == epId }.sortedBy { it.shotIndex }
                    if (!isReorderingShots && fromIndex in epShots.indices && toIndex in epShots.indices && fromIndex != toIndex) {
                        val movingShotId = epShots[fromIndex].id
                        val moveUp = toIndex < fromIndex
                        val steps = kotlin.math.abs(toIndex - fromIndex)
                        scope.launch {
                            isReorderingShots = true
                            try {
                                var movedAny = false
                                repeat(steps) {
                                    if (onReorderShot(epId, movingShotId, moveUp)) {
                                        movedAny = true
                                    }
                                }
                                if (movedAny) {
                                    statusBanner = if (moveUp) "已在时间轴上移分镜顺序" else "已在时间轴下移分镜顺序"
                                }
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                statusBanner = "调整分镜顺序失败：${e.message}"
                            } finally {
                                isReorderingShots = false
                            }
                        }
                    }
                },
                isExportingBackup = isExportingBackup,
                lastProjectBackup = lastProjectBackup,
                onExportProjectBackup = {
                    val exporter = onExportProjectBackup
                    if (exporter == null) {
                        statusBanner = "未配置项目工程备份导出服务"
                    } else if (!isExportingBackup) {
                        scope.launch {
                            isExportingBackup = true
                            statusBanner = "正在导出项目工程备份 (.json)..."
                            try {
                                val res = exporter(project.id)
                                statusBanner = res.fold(
                                    onSuccess = { summary ->
                                        lastProjectBackup = summary
                                        "项目工程备份已导出：${summary.filePath}（${summary.episodeCount}集 · ${summary.characterCount}角色 · ${summary.sceneCount}场景 · ${summary.shotCount}镜）"
                                    },
                                    onFailure = { "项目工程备份导出失败：${it.message}" }
                                )
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                statusBanner = "项目工程备份导出失败：${e.message}"
                            } finally {
                                isExportingBackup = false
                            }
                        }
                    }
                },
                isInspectingQa = isInspectingQa,
                qaReport = qaReportsByEpisode[selectedEpisodeId],
                onInspectQa = { epId ->
                    if (!isInspectingQa) {
                        scope.launch {
                            isInspectingQa = true
                            statusBanner = "正在执行成片发布前质检验收..."
                            try {
                                val res = onInspectExportedEpisode(epId)
                                statusBanner = res.fold(
                                    onSuccess = { report ->
                                        qaReportsByEpisode = qaReportsByEpisode + (epId to report)
                                        report.summary
                                    },
                                    onFailure = { "成片质检失败：${it.message}" }
                                )
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                statusBanner = "成片质检失败：${e.message}"
                            } finally {
                                isInspectingQa = false
                            }
                        }
                    }
                },
                onOpenTheater = onOpenTheater
            )
        }
    }

    previewClipFiles?.let { files ->
        VideoSequencePreviewDialog(
            videoPaths = files,
            onDismiss = { previewClipFiles = null }
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ScriptAndAiSplitTab(
    project: DramaProject,
    episodes: List<Episode>,
    isGenerating: Boolean,
    isImportingNovel: Boolean,
    isContinuingNext: Boolean,
    onApplyLiveActionPreset: () -> Unit,
    onContinueNext: () -> Unit,
    onGenerate: (String, Int, Int) -> Unit,
    onImportNovelSplit: (novelText: String, episodeCount: Int) -> Unit,
    onJumpToStoryboard: (String) -> Unit
) {
    var premise by remember(project.id) { mutableStateOf(project.logline) }
    var isNovelMode by remember(project.id) { mutableStateOf(false) }
    var showNovelSplitPanel by remember(project.id) { mutableStateOf(false) }
    var longNovelText by remember(project.id) { mutableStateOf("") }
    var splitEpisodeCount by remember(project.id) { mutableIntStateOf(3) }
    var epCount by remember { mutableIntStateOf(2) }
    var shotsPerEp by remember { mutableIntStateOf(4) }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(HuangguoColors.SurfaceCard)
                    .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(16.dp))
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "AI 剧本大纲与自动分镜拆解",
                    color = HuangguoColors.TextPrimary,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "当前画风：${project.visualStyle}",
                        color = HuangguoColors.TextMuted,
                        fontSize = 11.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .weight(1f)
                            .padding(end = 8.dp)
                    )
                    ChipButton(
                        label = "切换真人影视画风",
                        selected = project.visualStyle.contains("ARRI"),
                        enabled = !isGenerating && !isContinuingNext
                    ) {
                        onApplyLiveActionPreset()
                    }
                }
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    ChipButton(
                        label = "一句话创意",
                        selected = !isNovelMode
                    ) { isNovelMode = false }
                    ChipButton(
                        label = "网文/小说章节拆解",
                        selected = isNovelMode
                    ) { isNovelMode = true }
                    ChipButton(
                        label = "导入长小说拆集",
                        selected = showNovelSplitPanel,
                        enabled = !isImportingNovel
                    ) { showNovelSplitPanel = !showNovelSplitPanel }
                }
                if (showNovelSplitPanel) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(HuangguoColors.SurfaceDark)
                            .border(1.dp, HuangguoColors.MangoGold.copy(alpha = 0.4f), RoundedCornerShape(12.dp))
                            .padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedTextField(
                            value = longNovelText,
                            onValueChange = { longNovelText = it },
                            label = { Text("粘贴小说或长剧本正文") },
                            minLines = 4,
                            colors = studioFieldColors(),
                            modifier = Modifier.fillMaxWidth()
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("拆分集数：${splitEpisodeCount}集", color = HuangguoColors.TextSecondary, fontSize = 12.sp)
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                listOf(2, 3, 5).forEach { count ->
                                    ChipButton(
                                        label = "${count}集",
                                        selected = splitEpisodeCount == count,
                                        enabled = !isImportingNovel
                                    ) { splitEpisodeCount = count }
                                }
                            }
                        }
                        MangoGradientButton(
                            text = if (isImportingNovel) "正在拆分为多集..." else "一键拆分为多集",
                            enabled = !isImportingNovel && longNovelText.isNotBlank(),
                            onClick = { onImportNovelSplit(longNovelText, splitEpisodeCount) },
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
                if (isNovelMode) {
                    Text(
                        text = "网文拆解模式：将自动提取角色库、场景库、黄金 3 秒钩子与卡点断章，建议粘贴章节正文。",
                        color = HuangguoColors.WarningInk,
                        fontSize = 11.sp
                    )
                }
                OutlinedTextField(
                    value = premise,
                    onValueChange = { premise = it },
                    label = {
                        Text(
                            if (isNovelMode) {
                                "粘贴网文/小说章节正文（自动拆解为竖屏短剧分集分镜）"
                            } else {
                                "输入故事核心爽点 / 反转设定"
                            }
                        )
                    },
                    minLines = if (isNovelMode) 6 else 3,
                    colors = studioFieldColors(),
                    modifier = Modifier.fillMaxWidth()
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("生成集数：$epCount 集", color = HuangguoColors.TextSecondary, fontSize = 12.sp)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(1, 2, 3, 4).forEach { n ->
                            ChipButton(label = "${n}集", selected = epCount == n) { epCount = n }
                        }
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("每集分镜：$shotsPerEp 镜", color = HuangguoColors.TextSecondary, fontSize = 12.sp)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(3, 4, 5, 6).forEach { n ->
                            ChipButton(label = "${n}镜", selected = shotsPerEp == n) { shotsPerEp = n }
                        }
                    }
                }
                MangoGradientButton(
                    text = if (isGenerating) "正在生成分镜..." else "AI 一键拆解剧本与分镜",
                    enabled = !isGenerating,
                    onClick = {
                        onGenerate(premise, epCount, shotsPerEp)
                    },
                    icon = {
                        Icon(
                            imageVector = HuangguoIcons.AutoAwesome,
                            contentDescription = null,
                            tint = Color.White,
                            modifier = Modifier.size(18.dp)
                        )
                    },
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }

        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "已生成剧集 (${episodes.size})",
                    color = HuangguoColors.TextPrimary,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold
                )
                ChipButton(
                    label = if (isContinuingNext) "续写中..." else "续写下一集",
                    selected = episodes.isNotEmpty(),
                    enabled = episodes.isNotEmpty() && !isContinuingNext && !isGenerating
                ) {
                    onContinueNext()
                }
            }
        }

        items(episodes, key = { it.id }) { ep ->
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(HuangguoColors.SurfaceCard)
                    .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(14.dp))
                    .clickable { onJumpToStoryboard(ep.id) }
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = ep.title,
                        color = HuangguoColors.MangoGold,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.weight(1f)
                    )
                    Text(
                        text = "去生成分镜 >",
                        color = HuangguoColors.SkyProcessing,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
                Text(text = ep.synopsis, color = HuangguoColors.TextSecondary, fontSize = 12.sp)
                if (ep.hookEnding.isNotBlank()) {
                    Text(
                        text = "卡点悬念：${ep.hookEnding}",
                        color = HuangguoColors.WarningInk,
                        fontSize = 11.sp
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CharacterAssetsTab(
    projectId: String,
    characters: List<CharacterAsset>,
    scenes: List<SceneAsset>,
    busyAssetActions: Set<String>,
    onSaveCharacter: (CharacterAsset) -> Unit,
    onDeleteCharacter: (String) -> Unit,
    onSaveScene: (SceneAsset) -> Unit,
    onDeleteScene: (String) -> Unit,
    onGenerateCharacterPortrait: (String) -> Unit,
    onGenerateSceneConceptArt: (String) -> Unit,
    onUpdateCharacterOutfitState: (characterId: String, outfitState: String) -> Unit,
    onBindCharacterVoiceRef: (characterId: String, audioFile: File) -> Unit,
    isBatchGeneratingAssets: Boolean = false,
    onBatchGenerateCharactersAndScenes: () -> Unit = {},
    onAuditionCharacterVoice: (String) -> Unit = {},
    onStatusMessage: (String) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var showAddDialog by remember { mutableStateOf(false) }
    var showAddSceneDialog by remember { mutableStateOf(false) }
    var editingOutfitCharId by remember { mutableStateOf<String?>(null) }
    var outfitDraft by remember { mutableStateOf("") }
    var pendingVoiceCharId by remember { mutableStateOf<String?>(null) }
    var isCopyingVoice by remember { mutableStateOf(false) }

    val voicePicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        val targetCharId = pendingVoiceCharId
        pendingVoiceCharId = null
        if (uri != null && targetCharId != null && !isCopyingVoice) {
            scope.launch {
                isCopyingVoice = true
                try {
                    val copied = withContext(Dispatchers.IO) {
                        val mime = context.contentResolver.getType(uri).orEmpty().lowercase(Locale.US)
                        val ext = when {
                            mime.contains("wav") -> "wav"
                            mime.contains("mp3") || mime.contains("mpeg") -> "mp3"
                            mime.contains("ogg") -> "ogg"
                            else -> "m4a"
                        }
                        val dest = File(context.cacheDir, "voice_ref_${targetCharId}_${System.currentTimeMillis()}.$ext")
                        val ok = runCatching {
                            context.contentResolver.openInputStream(uri)?.use { input ->
                                dest.outputStream().use { out -> input.copyTo(out) }
                            } != null
                        }.getOrDefault(false)
                        if (ok && dest.exists() && dest.length() > 0L) {
                            dest
                        } else {
                            runCatching { dest.delete() }
                            null
                        }
                    }
                    if (copied != null) {
                        onBindCharacterVoiceRef(targetCharId, copied)
                    } else {
                        onStatusMessage("读取本地参考干声失败")
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    onStatusMessage("读取本地参考干声失败：${e.message}")
                } finally {
                    isCopyingVoice = false
                }
            }
        }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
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
                        text = "绑定外貌锚点与参考图，调用可灵/Seedance/海螺时自动注入防止串脸",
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
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End
            ) {
                ChipButton(
                    label = if (isBatchGeneratingAssets) "全员定妆+场景生图中..." else "一键全员定妆+场景图",
                    selected = !isBatchGeneratingAssets,
                    enabled = !isBatchGeneratingAssets && (characters.isNotEmpty() || scenes.isNotEmpty())
                ) {
                    onBatchGenerateCharactersAndScenes()
                }
            }
        }

        if (characters.isEmpty()) {
            item(key = "empty_characters") {
                Text(
                    text = "暂无角色资产，点击「添加角色」锁定主角外貌与音色",
                    color = HuangguoColors.TextMuted,
                    fontSize = 12.sp
                )
            }
        }

        items(characters, key = { it.id }) { char ->
            val portraitModel = resolveImageModel(char.referenceImageUrl)
            val portraitBusy = "portrait:${char.id}" in busyAssetActions
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(HuangguoColors.SurfaceCard)
                    .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(14.dp))
                    .padding(12.dp),
                verticalAlignment = Alignment.Top
            ) {
                Box(
                    modifier = Modifier
                        .size(54.dp)
                        .clip(if (portraitModel != null) RoundedCornerShape(10.dp) else CircleShape)
                        .background(Color(char.accentColor))
                        .then(
                            if (portraitModel != null) {
                                Modifier.border(
                                    1.dp,
                                    HuangguoColors.MangoGold.copy(alpha = 0.5f),
                                    RoundedCornerShape(10.dp)
                                )
                            } else {
                                Modifier
                            }
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = char.name.take(1),
                        color = Color.White,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.ExtraBold
                    )
                    if (portraitModel != null) {
                        AsyncImage(
                            model = portraitModel,
                            contentDescription = "${char.name}定妆照",
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                }
                Spacer(modifier = Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(char.name, color = HuangguoColors.TextPrimary, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                        Text(
                            text = char.roleTag,
                            color = HuangguoColors.MangoGold,
                            fontSize = 10.sp,
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .background(HuangguoColors.AccentSoftBg)
                                .padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                    val outfitBusy = "outfit:${char.id}" in busyAssetActions
                    val voiceBusy = "voice:${char.id}" in busyAssetActions
                    val hasVoiceRef = char.voiceReferencePath.isNotBlank() || char.voiceReferenceUrl.isNotBlank()
                    Text("外貌锚点：${char.appearancePrompt}", color = HuangguoColors.TextSecondary, fontSize = 12.sp)
                    Text("服饰造型：${char.wardrobePrompt} · 音色ID：${char.voiceId}", color = HuangguoColors.TextMuted, fontSize = 11.sp)
                    Text(
                        text = "本集着装/状态：${char.outfitState.ifBlank { "默认造型" }}",
                        color = HuangguoColors.WarningInk,
                        fontSize = 11.sp
                    )
                    Text(
                        text = if (hasVoiceRef) "已绑定参考干声" else "未绑定参考干声",
                        color = if (hasVoiceRef) HuangguoColors.EmeraldDone else HuangguoColors.TextMuted,
                        fontSize = 11.sp
                    )
                    if (char.referenceImageUrl.isNotBlank()) {
                        Text("参考图：${char.referenceImageUrl}", color = HuangguoColors.SkyProcessing, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    FlowRow(
                        modifier = Modifier.padding(top = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        ChipButton(
                            label = if (portraitBusy) "生成定妆照中..." else "一键定妆照",
                            selected = portraitModel != null,
                            enabled = !portraitBusy
                        ) { onGenerateCharacterPortrait(char.id) }
                        ChipButton(
                            label = if (outfitBusy) "更新着装中..." else "更新着装状态",
                            selected = editingOutfitCharId == char.id,
                            enabled = !outfitBusy
                        ) {
                            if (editingOutfitCharId == char.id) {
                                editingOutfitCharId = null
                            } else {
                                editingOutfitCharId = char.id
                                outfitDraft = char.outfitState
                            }
                        }
                        ChipButton(
                            label = if (voiceBusy) "绑定干声中..." else "绑定参考干声 (5-10s)",
                            selected = hasVoiceRef,
                            enabled = !voiceBusy && !isCopyingVoice
                        ) {
                            pendingVoiceCharId = char.id
                            voicePicker.launch("audio/*")
                        }
                        val auditionBusy = "audition:${char.id}" in busyAssetActions
                        ChipButton(
                            label = if (auditionBusy) "生成试听中..." else "试听声纹",
                            selected = false,
                            enabled = !auditionBusy
                        ) {
                            onAuditionCharacterVoice(char.id)
                        }
                    }
                    if (editingOutfitCharId == char.id) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 6.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(HuangguoColors.SurfaceDark)
                                .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(10.dp))
                                .padding(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            OutlinedTextField(
                                value = outfitDraft,
                                onValueChange = { outfitDraft = it },
                                label = { Text("本集服装/状态") },
                                singleLine = true,
                                colors = studioFieldColors(),
                                modifier = Modifier.fillMaxWidth()
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.End,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                TextButton(onClick = { editingOutfitCharId = null }) {
                                    Text("取消", color = HuangguoColors.TextSecondary, fontSize = 12.sp)
                                }
                                TextButton(
                                    enabled = !outfitBusy,
                                    onClick = {
                                        val nextOutfit = outfitDraft.trim()
                                        editingOutfitCharId = null
                                        onUpdateCharacterOutfitState(char.id, nextOutfit)
                                    }
                                ) {
                                    Text("保存", color = HuangguoColors.MangoGold, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                    }
                }
                IconButton(onClick = { onDeleteCharacter(char.id) }) {
                    Icon(Icons.Rounded.Delete, contentDescription = "删除", tint = HuangguoColors.TextMuted)
                }
            }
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
            val sceneImageModel = resolveImageModel(sc.localImagePath.ifBlank { sc.referenceImageUrl })
            val sceneArtBusy = "scene_art:${sc.id}" in busyAssetActions
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(HuangguoColors.SurfaceCard)
                    .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(14.dp))
                    .padding(12.dp),
                verticalAlignment = Alignment.Top
            ) {
                if (sceneImageModel != null) {
                    AsyncImage(
                        model = sceneImageModel,
                        contentDescription = "${sc.name}概念图",
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .width(72.dp)
                            .height(54.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .border(1.dp, HuangguoColors.MangoGold.copy(alpha = 0.45f), RoundedCornerShape(10.dp))
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                }
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(sc.name, color = HuangguoColors.MangoGold, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                    Text("环境：${sc.environmentPrompt}", color = HuangguoColors.TextSecondary, fontSize = 12.sp)
                    Text("布光：${sc.lightingStyle}", color = HuangguoColors.TextMuted, fontSize = 11.sp)
                    Row(
                        modifier = Modifier.padding(top = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        ChipButton(
                            label = if (sceneArtBusy) "生成概念图中..." else "一键概念图",
                            selected = sceneImageModel != null,
                            enabled = !sceneArtBusy
                        ) { onGenerateSceneConceptArt(sc.id) }
                    }
                }
                IconButton(onClick = { onDeleteScene(sc.id) }) {
                    Icon(Icons.Rounded.Delete, contentDescription = "删除场景", tint = HuangguoColors.TextMuted)
                }
            }
        }
    }

    if (showAddSceneDialog) {
        var sceneName by remember(projectId) { mutableStateOf("") }
        var envPrompt by remember(projectId) { mutableStateOf("") }
        var lighting by remember(projectId) { mutableStateOf("霓虹冷青与暖金强对比") }
        var sceneRefUrl by remember(projectId) { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showAddSceneDialog = false },
            containerColor = HuangguoColors.SurfaceDark,
            title = { Text("新建场景一致性卡片", color = HuangguoColors.TextPrimary, fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = sceneName, onValueChange = { sceneName = it }, label = { Text("场景名 (如：暴雨天穹大厦门口)") }, singleLine = true, colors = studioFieldColors())
                    OutlinedTextField(value = envPrompt, onValueChange = { envPrompt = it }, label = { Text("环境与建筑细节描述") }, minLines = 2, colors = studioFieldColors())
                    OutlinedTextField(value = lighting, onValueChange = { lighting = it }, label = { Text("固定布光与色调") }, singleLine = true, colors = studioFieldColors())
                    OutlinedTextField(value = sceneRefUrl, onValueChange = { sceneRefUrl = it }, label = { Text("场景参考图 URL (选填)") }, singleLine = true, colors = studioFieldColors())
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    if (sceneName.isNotBlank()) {
                        onSaveScene(
                            SceneAsset(
                                id = "scene_${UUID.randomUUID().toString().take(8)}",
                                projectId = projectId,
                                name = sceneName.trim(),
                                environmentPrompt = envPrompt.ifBlank { sceneName.trim() },
                                lightingStyle = lighting.trim(),
                                referenceImageUrl = sceneRefUrl.trim()
                            )
                        )
                    }
                    showAddSceneDialog = false
                }) { Text("保存场景", color = HuangguoColors.MangoGold, fontWeight = FontWeight.Bold) }
            },
            dismissButton = {
                TextButton(onClick = { showAddSceneDialog = false }) { Text("取消", color = HuangguoColors.TextSecondary) }
            }
        )
    }

    if (showAddDialog) {
        var name by remember(projectId) { mutableStateOf("") }
        var roleTag by remember(projectId) { mutableStateOf("主角") }
        var appearance by remember(projectId) { mutableStateOf("") }
        var wardrobe by remember(projectId) { mutableStateOf("") }
        var refUrl by remember(projectId) { mutableStateOf("") }
        var voiceId by remember(projectId) { mutableStateOf("zh_male_calm") }

        AlertDialog(
            onDismissRequest = { showAddDialog = false },
            containerColor = HuangguoColors.SurfaceDark,
            title = { Text("新建角色一致性卡片", color = HuangguoColors.TextPrimary, fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("角色名") }, singleLine = true, colors = studioFieldColors())
                    OutlinedTextField(value = roleTag, onValueChange = { roleTag = it }, label = { Text("角色定位 (如：男主/反派)") }, singleLine = true, colors = studioFieldColors())
                    OutlinedTextField(value = appearance, onValueChange = { appearance = it }, label = { Text("外貌特征锚点 (脸型/发型/气质)") }, minLines = 2, colors = studioFieldColors())
                    OutlinedTextField(value = wardrobe, onValueChange = { wardrobe = it }, label = { Text("固定服饰描述") }, singleLine = true, colors = studioFieldColors())
                    OutlinedTextField(value = refUrl, onValueChange = { refUrl = it }, label = { Text("角色参考图 URL (图生视频选填)") }, singleLine = true, colors = studioFieldColors())
                    OutlinedTextField(value = voiceId, onValueChange = { voiceId = it }, label = { Text("角色配音音色 ID (如 zh_male_calm / alloy)") }, singleLine = true, colors = studioFieldColors())
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    if (name.isNotBlank()) {
                        onSaveCharacter(
                            CharacterAsset(
                                id = "char_${UUID.randomUUID().toString().take(8)}",
                                projectId = projectId,
                                name = name.trim(),
                                roleTag = roleTag.trim(),
                                appearancePrompt = appearance.ifBlank { "高颜值东亚角色，轮廓清晰" },
                                wardrobePrompt = wardrobe.ifBlank { "精致现代服装" },
                                referenceImageUrl = refUrl.trim(),
                                voiceId = voiceId.trim().ifBlank { "zh_male_calm" }
                            )
                        )
                    }
                    showAddDialog = false
                }) {
                    Text("保存角色", color = HuangguoColors.MangoGold, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showAddDialog = false }) { Text("取消", color = HuangguoColors.TextSecondary) }
            }
        )
    }
}

@Composable
private fun StoryboardPipelineTab(
    project: DramaProject,
    episodes: List<Episode>,
    selectedEpisodeId: String,
    onSelectEpisode: (String) -> Unit,
    shots: List<StoryboardShot>,
    characters: List<CharacterAsset>,
    videoConfigs: List<VideoModelConfig>,
    busyShotActions: Set<String>,
    onSaveShot: (StoryboardShot) -> Unit,
    onDeleteShot: (String) -> Unit,
    onGenerateShot: (String) -> Unit,
    isBatchGenerating: Boolean,
    onBatchGenerate: (String) -> Unit,
    takes: List<ShotTake>,
    scenes: List<SceneAsset>,
    onGenerateKeyframe: (String) -> Unit,
    onExtractPrevTailFrame: (String) -> Unit,
    onGenerateShotAudio: (String) -> Unit,
    onApplyLipSync: (String) -> Unit,
    onUploadLocalImage: suspend (File) -> Result<String>,
    onAutoProduceEpisode: (String, Boolean) -> Unit,
    onSelectTake: (String, ShotTake) -> Unit,
    onEnqueueBackgroundBatch: (String) -> Unit,
    onEnqueueBackgroundProduction: (String) -> Unit = {},
    onUpdateShotLastFrame: (shotId: String, lastFrameUrl: String) -> Unit = { _, _ -> },
    isReorderingShots: Boolean,
    onReorderShot: (episodeId: String, shotId: String, moveUp: Boolean) -> Unit,
    onUpdateShotTimeline: (shotId: String, trimStartMs: Long, trimEndMs: Long, audioOffsetMs: Long) -> Unit = { _, _, _, _ -> },
    onUpdateShotSfxTransition: (shotId: String, sfxCue: String, transitionType: String) -> Unit,
    isOptimizingPacing: Boolean,
    onAutoOptimizePacing: (episodeId: String) -> Unit,
    isEstimatingCost: Boolean = false,
    productionCostEstimate: ProductionCostEstimate? = null,
    onRetryFailed: (episodeId: String) -> Unit = {},
    onEstimateEpisodeCost: (episodeId: String) -> Unit = {},
    isAutoProducingAll: Boolean = false,
    onAutoProduceAllEpisodes: () -> Unit = {},
    onPreviewShot: (String) -> Unit,
    onSpeakDialogue: (String) -> Unit
) {
    val currentEp = episodes.firstOrNull { it.id == selectedEpisodeId }
    var editingShot by remember { mutableStateOf<StoryboardShot?>(null) }
    var editingLastFrameShotId by remember { mutableStateOf<String?>(null) }
    var lastFrameUrlDraft by remember { mutableStateOf("") }
    var enableAutoLipSync by remember(selectedEpisodeId) { mutableStateOf(false) }

    Box(modifier = Modifier.fillMaxSize()) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Episode Picker Strip
        item {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(episodes, key = { it.id }) { ep ->
                    ChipButton(
                        label = "第${ep.episodeNumber}集",
                        selected = ep.id == selectedEpisodeId
                    ) { onSelectEpisode(ep.id) }
                }
            }
        }

        // Batch Actions
        if (selectedEpisodeId.isNotBlank()) {
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    MangoGradientButton(
                        text = if (isBatchGenerating) "批量生成中..." else "一键生成本集 (${shots.size}镜)",
                        enabled = !isBatchGenerating && shots.isNotEmpty(),
                        onClick = { onBatchGenerate(selectedEpisodeId) },
                        icon = {
                            Icon(
                                imageVector = HuangguoIcons.AutoAwesome,
                                contentDescription = null,
                                tint = Color.White,
                                modifier = Modifier.size(17.dp)
                            )
                        },
                        modifier = Modifier.weight(1f)
                    )
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(14.dp))
                            .background(HuangguoColors.SurfaceCard)
                            .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(14.dp))
                            .clickable {
                                val nextIndex = (shots.maxOfOrNull { it.shotIndex } ?: 0) + 1
                                editingShot = StoryboardShot(
                                    id = "shot_${UUID.randomUUID().toString().take(8)}",
                                    episodeId = selectedEpisodeId,
                                    projectId = project.id,
                                    shotIndex = nextIndex,
                                    visualPrompt = "",
                                    dialogue = "",
                                    providerId = project.defaultProviderId
                                )
                            }
                            .padding(horizontal = 14.dp, vertical = 11.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(Icons.Rounded.Add, contentDescription = null, tint = HuangguoColors.MangoGold, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("加镜头", color = HuangguoColors.TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
                val failedShotCount = remember(shots) { shots.count { it.status == ShotStatus.FAILED } }
                if (failedShotCount > 0) {
                    Spacer(modifier = Modifier.height(8.dp))
                    ChipButton(
                        label = if (isBatchGenerating) "重试中..." else "重试失败分镜 ($failedShotCount)",
                        selected = true,
                        enabled = !isBatchGenerating
                    ) { onRetryFailed(selectedEpisodeId) }
                }
                Spacer(modifier = Modifier.height(8.dp))
                val defaultProvider = remember(project.defaultProviderId) {
                    VideoProviderType.entries.firstOrNull { it.id == project.defaultProviderId }
                        ?: VideoProviderType.LOCAL_DEMO
                }
                val costEstimate = remember(shots, project.defaultProviderId, enableAutoLipSync) {
                    AutoEpisodeDirector.estimateEpisodeCost(
                        shots = shots,
                        videoProvider = defaultProvider,
                        enableLipSync = enableAutoLipSync
                    )
                }
                if (currentEp != null && (shots.isNotEmpty() || productionCostEstimate != null)) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(HuangguoColors.InsetSurface)
                            .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(10.dp))
                            .padding(horizontal = 12.dp, vertical = 7.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                Text(
                                    text = "预算预估：${costEstimate.shotCount}镜 / ${costEstimate.totalDurationSeconds}s · 约 ¥${String.format(Locale.US, "%.2f", costEstimate.estimatedCostCny)} · 预计 ${costEstimate.estimatedMinutes} 分钟",
                                    color = HuangguoColors.WarningInk,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                                if (productionCostEstimate == null && costEstimate.breakdown.isNotBlank()) {
                                    Text(
                                        text = costEstimate.breakdown,
                                        color = HuangguoColors.TextMuted,
                                        fontSize = 10.sp,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                            ChipButton(
                                label = if (isEstimatingCost) "预估中..." else "预估出片成本",
                                selected = productionCostEstimate != null,
                                enabled = !isEstimatingCost
                            ) {
                                onEstimateEpisodeCost(currentEp.id)
                            }
                        }
                        if (productionCostEstimate != null) {
                            val formattedCost = formatProductionCostCny(productionCostEstimate.estimatedCostCny)
                            val formattedDuration = formatEstimatedDuration(productionCostEstimate.estimatedDurationSeconds)
                            Text(
                                text = "${productionCostEstimate.providerLabel} · 预估费用 $formattedCost · 预计耗时 $formattedDuration",
                                color = HuangguoColors.MangoGold,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold
                            )
                            val lipSyncSuffix = if (productionCostEstimate.estimatedLipSyncShots > 0) {
                                " · 对口型 ${productionCostEstimate.estimatedLipSyncShots} 镜"
                            } else {
                                ""
                            }
                            Text(
                                text = "待生成 ${productionCostEstimate.pendingVideoShots}/${productionCostEstimate.shotCount} 镜 (${productionCostEstimate.totalVideoSeconds}s) · 生图 ${productionCostEstimate.estimatedImageCalls} 次 · 配音 ${productionCostEstimate.estimatedTtsChars} 字$lipSyncSuffix",
                                color = HuangguoColors.TextSecondary,
                                fontSize = 10.sp
                            )
                            productionCostEstimate.breakdown.forEach { detailLine ->
                                Text(
                                    text = "• $detailLine",
                                    color = HuangguoColors.TextMuted,
                                    fontSize = 10.sp
                                )
                            }
                        }
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                }
                if (currentEp != null && shots.isNotEmpty()) {
                    val pacingReport = remember(currentEp, shots) {
                        DramaPacingDoctor.diagnose(currentEp, shots)
                    }
                    val pacingTip = pacingReport.suggestions.firstOrNull()?.takeIf { it.isNotBlank() }
                        ?: pacingReport.highlightSummary
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(HuangguoColors.InsetSurface)
                            .border(1.dp, HuangguoColors.MangoGold.copy(alpha = 0.35f), RoundedCornerShape(10.dp))
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            Text(
                                text = "红果节奏体检 · 节奏评分：${pacingReport.score}分 · ${pacingReport.grade}",
                                color = HuangguoColors.MangoGold,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            if (pacingTip.isNotBlank()) {
                                Text(
                                    text = pacingTip,
                                    color = HuangguoColors.TextMuted,
                                    fontSize = 10.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                        ChipButton(
                            label = if (isOptimizingPacing) "优化中..." else "一键优化节奏",
                            selected = !isOptimizingPacing,
                            enabled = !isOptimizingPacing
                        ) { onAutoOptimizePacing(currentEp.id) }
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(10.dp))
                            .background(HuangguoColors.AccentSoftBg)
                            .border(1.dp, HuangguoColors.MangoGold.copy(alpha = 0.55f), RoundedCornerShape(10.dp))
                            .clickable(enabled = !isBatchGenerating && shots.isNotEmpty()) {
                                onAutoProduceEpisode(selectedEpisodeId, enableAutoLipSync)
                            }
                            .padding(horizontal = 12.dp, vertical = 9.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = if (isBatchGenerating) "全自动导演制片中..." else "一键全自动拍完本集 (配音→首尾帧→出片→质检→成片)",
                            color = HuangguoColors.MangoGold,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.ExtraBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    ChipButton(
                        label = if (isAutoProducingAll) "全剧连产中..." else "全剧多集连产",
                        selected = !isAutoProducingAll,
                        enabled = !isBatchGenerating && !isAutoProducingAll && episodes.isNotEmpty()
                    ) {
                        onAutoProduceAllEpisodes()
                    }
                    ChipButton(
                        label = "后台挂起制片",
                        selected = false,
                        enabled = currentEp != null
                    ) {
                        currentEp?.let { ep -> onEnqueueBackgroundProduction(ep.id) }
                    }
                }
                Spacer(modifier = Modifier.height(6.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    ChipButton(
                        label = if (enableAutoLipSync) "自动对口型：开" else "自动对口型：关",
                        selected = enableAutoLipSync,
                        enabled = !isBatchGenerating
                    ) { enableAutoLipSync = !enableAutoLipSync }
                    if (enableAutoLipSync) {
                        Text(
                            text = "自动为近景/特写台词镜触发口型同步",
                            color = HuangguoColors.WarningInk,
                            fontSize = 11.sp,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
                Spacer(modifier = Modifier.height(6.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(if (shots.isNotEmpty()) HuangguoColors.InfoSoftBg else HuangguoColors.SurfaceElevated)
                        .clickable(enabled = shots.isNotEmpty()) { onEnqueueBackgroundBatch(selectedEpisodeId) }
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "后台持久化队列出片 (WorkManager · 切后台/锁屏不中断)",
                        color = HuangguoColors.SkyProcessing,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }

        if (episodes.isEmpty()) {
            item(key = "empty_episodes_sb") {
                Text(
                    text = "暂无剧集，请先前往「剧本拆解」生成分集与分镜",
                    color = HuangguoColors.TextMuted,
                    fontSize = 13.sp,
                    modifier = Modifier.padding(vertical = 24.dp)
                )
            }
        } else if (shots.isEmpty()) {
            item(key = "empty_shots_sb") {
                Text(
                    text = "本集暂无分镜，点击上方「加镜头」添加分镜脚本",
                    color = HuangguoColors.TextMuted,
                    fontSize = 13.sp,
                    modifier = Modifier.padding(vertical = 24.dp)
                )
            }
        }

        itemsIndexed(shots, key = { _, it -> it.id }) { index, shot ->
            val providerCfg = videoConfigs.firstOrNull { it.providerType.id == shot.providerId }
            val providerBadge = providerCfg?.providerType?.shortBadge ?: shot.providerId
            val isBusy = shot.status in listOf(ShotStatus.SUBMITTING, ShotStatus.POLLING, ShotStatus.DOWNLOADING) ||
                "video:${shot.id}" in busyShotActions
            val canMoveUp = index > 0
            val canMoveDown = index < shots.lastIndex

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(HuangguoColors.SurfaceCard)
                    .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(16.dp))
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        modifier = Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = "镜 #${shot.shotIndex}",
                            color = HuangguoColors.MangoGold,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.ExtraBold
                        )
                        Text(
                            text = "${shot.scale.label} · ${shot.cameraMovement.label} · ${shot.durationSeconds}s",
                            color = HuangguoColors.TextSecondary,
                            fontSize = 11.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        ChipButton(
                            label = "上移",
                            selected = false,
                            enabled = canMoveUp && !isReorderingShots
                        ) {
                            onReorderShot(selectedEpisodeId, shot.id, true)
                        }
                        ChipButton(
                            label = "下移",
                            selected = false,
                            enabled = canMoveDown && !isReorderingShots
                        ) {
                            onReorderShot(selectedEpisodeId, shot.id, false)
                        }
                        ShotStatusBadge(status = shot.status, progressPercent = shot.progressPercent)
                    }
                }

                if (isBusy) {
                    LinearProgressIndicator(
                        progress = { (shot.progressPercent / 100f).coerceIn(0.05f, 1f) },
                        color = HuangguoColors.MangoGold,
                        trackColor = HuangguoColors.SurfaceElevated,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(4.dp)
                            .clip(RoundedCornerShape(2.dp))
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.Top
                ) {
                    val kfExists = shot.keyframeLocalPath.isNotBlank() && File(shot.keyframeLocalPath).exists()
                    if (kfExists) {
                        AsyncImage(
                            model = File(shot.keyframeLocalPath),
                            contentDescription = "首帧图预览",
                            contentScale = ContentScale.Crop,
                            modifier = Modifier
                                .width(56.dp)
                                .height(96.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .border(1.dp, HuangguoColors.MangoGold.copy(alpha = 0.4f), RoundedCornerShape(8.dp))
                        )
                    }
                    Text(
                        text = shot.visualPrompt,
                        color = HuangguoColors.TextPrimary,
                        fontSize = 13.sp,
                        lineHeight = 18.sp,
                        modifier = Modifier.weight(1f)
                    )
                }
                if (shot.dialogue.isNotBlank()) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(HuangguoColors.SurfaceDark)
                            .padding(horizontal = 10.dp, vertical = 6.dp)
                    ) {
                        Text(
                            text = shot.dialogue,
                            color = HuangguoColors.WarningInk,
                            fontSize = 12.sp,
                            modifier = Modifier.weight(1f)
                        )
                        IconButton(
                            onClick = { onSpeakDialogue(shot.dialogue) },
                            modifier = Modifier.size(26.dp)
                        ) {
                            Icon(
                                imageVector = HuangguoIcons.RecordVoiceOver,
                                contentDescription = "试听台词",
                                tint = HuangguoColors.MangoGold,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                }

                // Inline provider selector row
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(VideoProviderType.entries, key = { it.id }) { p ->
                        val active = shot.providerId == p.id
                        val cfg = videoConfigs.firstOrNull { it.providerType == p }
                        val ready = cfg?.isReadyForRemote() == true
                        Text(
                            text = if (ready) p.shortBadge else "${p.shortBadge}(未配Key)",
                            color = when {
                                active -> Color.White
                                ready -> HuangguoColors.TextSecondary
                                else -> HuangguoColors.TextMuted
                            },
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .background(if (active) HuangguoColors.MangoGold else HuangguoColors.SurfaceElevated)
                                .clickable { onSaveShot(shot.copy(providerId = p.id)) }
                                .padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                    }
                }

                if (shot.errorMessage.isNotBlank()) {
                    Text(
                        text = "提示：${shot.errorMessage}",
                        color = HuangguoColors.ErrorInk,
                        fontSize = 11.sp
                    )
                }

                // Two-stage T2I Keyframe + Tail-frame continuity + Voiceover Audio pipeline row
                val hasKeyframe = shot.keyframeLocalPath.isNotBlank() && File(shot.keyframeLocalPath).exists()
                val hasAudio = shot.localAudioPath.isNotBlank() && File(shot.localAudioPath).exists()
                val kfBusy = "keyframe:${shot.id}" in busyShotActions
                val tailBusy = "tail:${shot.id}" in busyShotActions
                val audioBusy = "audio:${shot.id}" in busyShotActions
                val lipBusy = "lipsync:${shot.id}" in busyShotActions
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    item {
                        ChipButton(
                            label = when {
                                kfBusy -> "生图中..."
                                hasKeyframe -> "首帧图✓(重绘)"
                                else -> "1.出首帧图"
                            },
                            selected = hasKeyframe,
                            enabled = !kfBusy
                        ) { onGenerateKeyframe(shot.id) }
                    }
                    if (shot.shotIndex > 1) {
                        item {
                            ChipButton(
                                label = if (tailBusy) "提取中..." else "衔接上一镜尾帧",
                                selected = false,
                                enabled = !tailBusy
                            ) {
                                onExtractPrevTailFrame(shot.id)
                            }
                        }
                    }
                    item {
                        val lastFrameLocked = shot.lastFrameUrl.isNotBlank()
                        val lastFrameBusy = "lastframe:${shot.id}" in busyShotActions
                        ChipButton(
                            label = when {
                                lastFrameBusy -> "保存尾帧中..."
                                lastFrameLocked -> "已锁尾帧"
                                else -> "锁定尾帧"
                            },
                            selected = lastFrameLocked || editingLastFrameShotId == shot.id,
                            enabled = !lastFrameBusy
                        ) {
                            if (editingLastFrameShotId == shot.id) {
                                editingLastFrameShotId = null
                            } else {
                                editingLastFrameShotId = shot.id
                                lastFrameUrlDraft = shot.lastFrameUrl
                            }
                        }
                    }
                    if (shot.dialogue.isNotBlank()) {
                        item {
                            ChipButton(
                                label = when {
                                    audioBusy -> "配音中..."
                                    hasAudio -> "配音✓(${shot.audioDurationMs / 1000}s)"
                                    else -> "2.生成配音"
                                },
                                selected = hasAudio,
                                enabled = !audioBusy
                            ) { onGenerateShotAudio(shot.id) }
                        }
                    }
                    if (hasAudio && shot.remoteVideoUrl.isNotBlank()) {
                        item {
                            ChipButton(
                                label = when {
                                    lipBusy -> "对口型中..."
                                    shot.lipSyncedVideoPath.isNotBlank() -> "口型✓"
                                    else -> "3.对口型"
                                },
                                selected = shot.lipSyncedVideoPath.isNotBlank(),
                                enabled = !lipBusy
                            ) { onApplyLipSync(shot.id) }
                        }
                    }
                }

                if (editingLastFrameShotId == shot.id) {
                    val lastFrameBusy = "lastframe:${shot.id}" in busyShotActions
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(HuangguoColors.SurfaceDark)
                            .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(10.dp))
                            .padding(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        OutlinedTextField(
                            value = lastFrameUrlDraft,
                            onValueChange = { lastFrameUrlDraft = it },
                            label = { Text("尾帧参考图 URL") },
                            singleLine = true,
                            colors = studioFieldColors(),
                            modifier = Modifier.fillMaxWidth()
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            TextButton(onClick = { editingLastFrameShotId = null }) {
                                Text("取消", color = HuangguoColors.TextSecondary, fontSize = 12.sp)
                            }
                            TextButton(
                                enabled = !lastFrameBusy,
                                onClick = {
                                    val url = lastFrameUrlDraft.trim()
                                    editingLastFrameShotId = null
                                    onUpdateShotLastFrame(shot.id, url)
                                }
                            ) {
                                Text("保存尾帧", color = HuangguoColors.MangoGold, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }

                // SFX & Transition quick toggle row
                val currentSfxLabel = if (shot.sfxCue.isBlank()) "自动" else SfxCueType.fromId(shot.sfxCue).label
                val currentTransitionLabel = ShotTransitionType.fromId(shot.transitionType).label
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    ChipButton(
                        label = "音效：$currentSfxLabel",
                        selected = shot.sfxCue.isNotBlank() && shot.sfxCue != "none"
                    ) {
                        val curIdx = SFX_CUE_CYCLE.indexOf(shot.sfxCue.lowercase(Locale.US))
                        val nextSfx = SFX_CUE_CYCLE[(curIdx + 1) % SFX_CUE_CYCLE.size]
                        onUpdateShotSfxTransition(shot.id, nextSfx, shot.transitionType)
                    }
                    ChipButton(
                        label = "转场：$currentTransitionLabel",
                        selected = shot.transitionType.lowercase(Locale.US) != "cut"
                    ) {
                        val curIdx = TRANSITION_TYPE_CYCLE.indexOf(shot.transitionType.lowercase(Locale.US))
                        val nextTrans = TRANSITION_TYPE_CYCLE[(curIdx + 1) % TRANSITION_TYPE_CYCLE.size]
                        onUpdateShotSfxTransition(shot.id, shot.sfxCue, nextTrans)
                    }
                    val trimLabel = if (shot.trimStartMs > 0L) "入点：+${shot.trimStartMs}ms" else "入点：0ms"
                    ChipButton(
                        label = trimLabel,
                        selected = shot.trimStartMs > 0L
                    ) {
                        val trimCycle = listOf(0L, 300L, 600L, 1000L)
                        val idx = trimCycle.indexOf(shot.trimStartMs)
                        val nextTrim = trimCycle[(idx + 1) % trimCycle.size]
                        onUpdateShotTimeline(shot.id, nextTrim, shot.trimEndMs, shot.audioOffsetMs)
                    }
                    val offsetLabel = when {
                        shot.audioOffsetMs > 0L -> "口型：+${shot.audioOffsetMs}ms"
                        shot.audioOffsetMs < 0L -> "口型：${shot.audioOffsetMs}ms"
                        else -> "口型：0ms"
                    }
                    ChipButton(
                        label = offsetLabel,
                        selected = shot.audioOffsetMs != 0L
                    ) {
                        val offsetCycle = listOf(0L, 150L, 300L, -150L, -300L)
                        val idx = offsetCycle.indexOf(shot.audioOffsetMs)
                        val nextOffset = offsetCycle[(idx + 1) % offsetCycle.size]
                        onUpdateShotTimeline(shot.id, shot.trimStartMs, shot.trimEndMs, nextOffset)
                    }
                    if (shot.characterIds.size >= 2) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .background(HuangguoColors.MangoGold.copy(alpha = 0.16f))
                                .padding(horizontal = 8.dp, vertical = 4.dp)
                        ) {
                            Text(
                                text = "多角色锁定(${shot.characterIds.size}人)",
                                color = HuangguoColors.MangoGold,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                }

                // Multi-version Gacha Takes Pool
                val shotTakes = takes.filter { it.shotId == shot.id }
                if (shotTakes.size > 1) {
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(shotTakes.withIndex().toList(), key = { it.value.id }) { (idx, take) ->
                            ChipButton(
                                label = "版本#${shotTakes.size - idx}" + if (take.isSelected) "✓" else "",
                                selected = take.isSelected
                            ) { onSelectTake(shot.id, take) }
                        }
                    }
                }

                // Action Row
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    val hasVideo = shot.localVideoPath.isNotBlank() && File(shot.localVideoPath).exists()
                    if (hasVideo) {
                        Row(
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .background(HuangguoColors.SuccessSoftBg)
                                .clickable { onPreviewShot(shot.localVideoPath) }
                                .padding(horizontal = 10.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(Icons.Rounded.PlayArrow, contentDescription = null, tint = HuangguoColors.EmeraldDone, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(3.dp))
                            Text("预览", color = HuangguoColors.EmeraldDone, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        }
                    }

                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(10.dp))
                            .background(if (isBusy) HuangguoColors.SurfaceElevated else HuangguoColors.AccentSoftBg)
                            .border(1.dp, HuangguoColors.MangoGold.copy(alpha = 0.5f), RoundedCornerShape(10.dp))
                            .clickable(enabled = !isBusy) { onGenerateShot(shot.id) }
                            .padding(horizontal = 10.dp, vertical = 7.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (isBusy) {
                            CircularProgressIndicator(color = HuangguoColors.MangoGold, strokeWidth = 2.dp, modifier = Modifier.size(14.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("生成中...", color = HuangguoColors.MangoGold, fontSize = 12.sp)
                        } else {
                            Icon(Icons.Rounded.Refresh, contentDescription = null, tint = HuangguoColors.MangoGold, modifier = Modifier.size(15.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(
                                text = if (hasVideo) "用 $providerBadge 重绘" else "用 $providerBadge 生成",
                                color = HuangguoColors.MangoGold,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }

                    Text(
                        text = "编辑",
                        color = HuangguoColors.TextSecondary,
                        fontSize = 12.sp,
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .background(HuangguoColors.SurfaceElevated)
                            .clickable { editingShot = shot }
                            .padding(horizontal = 10.dp, vertical = 7.dp)
                    )
                    IconButton(onClick = { onDeleteShot(shot.id) }, modifier = Modifier.size(30.dp)) {
                        Icon(Icons.Rounded.Delete, contentDescription = "删除分镜", tint = HuangguoColors.TextMuted, modifier = Modifier.size(18.dp))
                    }
                }
            }
        }
    }

    editingShot?.let { target ->
        EditShotDialog(
            shot = target,
            characters = characters,
            scenes = scenes,
            onUploadLocalImage = onUploadLocalImage,
            onDismiss = { editingShot = null },
            onSave = { updated ->
                onSaveShot(updated)
                editingShot = null
            }
        )
    }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AssembleAndPublishTab(
    episodes: List<Episode>,
    selectedEpisodeId: String,
    onSelectEpisode: (String) -> Unit,
    shots: List<StoryboardShot>,
    isMerging: Boolean,
    isExportingJianying: Boolean,
    isExportingSrt: Boolean,
    isGeneratingCover: Boolean,
    isExportingZip: Boolean,
    isPublishing: Boolean,
    mergeProgress: Int,
    onPreviewSequence: (List<String>) -> Unit,
    lastExportedSrtFile: File?,
    lastCoverPosterFile: File?,
    lastJianyingZipFile: File?,
    onGenerateBuiltInBgm: suspend (episodeId: String, preset: BgmMoodPreset) -> Result<File>,
    onStatusMessage: (String) -> Unit,
    onAssemble: (
        episodeId: String,
        burnSubtitles: Boolean,
        bgmFile: File?,
        bgmVolume: Float,
        includeCliffhangerEndCard: Boolean,
        filmColorGrade: FilmColorGrade
    ) -> Unit,
    onExportSrt: (episodeId: String) -> Unit,
    onExportJianying: (episodeId: String) -> Unit,
    onPublish: (episodeId: String) -> Unit,
    onGenerateCoverPoster: (episodeId: String) -> Unit,
    onUpdateSubtitleStyle: (episodeId: String, subtitleStyleId: String) -> Unit = { _, _ -> },
    onExportJianyingZip: (episodeId: String, bgmFile: File?) -> Unit,
    onUpdateShotTimeline: (shotId: String, trimStartMs: Long, trimEndMs: Long, audioOffsetMs: Long) -> Unit = { _, _, _, _ -> },
    onReorderShots: (episodeId: String, fromIndex: Int, toIndex: Int) -> Unit = { _, _, _ -> },
    isExportingBackup: Boolean = false,
    lastProjectBackup: ProjectBackupSummary? = null,
    onExportProjectBackup: () -> Unit = {},
    isInspectingQa: Boolean = false,
    qaReport: EpisodeQaReport? = null,
    onInspectQa: (episodeId: String) -> Unit = {},
    onOpenTheater: () -> Unit
) {
    val currentEp = episodes.firstOrNull { it.id == selectedEpisodeId }
    val readyClips = shots.filter { it.status == ShotStatus.COMPLETED && it.localVideoPath.isNotBlank() && File(it.localVideoPath).exists() }
    val audioReadyCount = shots.count { it.localAudioPath.isNotBlank() && File(it.localAudioPath).exists() }
    var burnSubtitles by remember(currentEp?.id) { mutableStateOf(currentEp?.burnSubtitles ?: true) }
    var enableSuspenseEndCard by remember(currentEp?.id) { mutableStateOf(true) }
    var selectedColorGrade by remember(currentEp?.id) { mutableStateOf(FilmColorGrade.NATURAL) }
    var selectedBgmFile by remember(currentEp?.id) { mutableStateOf<File?>(null) }
    var selectedBgmPreset by remember(currentEp?.id) { mutableStateOf<BgmMoodPreset?>(null) }
    var bgmVolume by remember(currentEp?.id) { mutableFloatStateOf(0.30f) }
    var selectedTimelineShotId by remember(currentEp?.id) { mutableStateOf(shots.firstOrNull()?.id) }
    LaunchedEffect(shots) {
        if (selectedTimelineShotId == null || shots.none { it.id == selectedTimelineShotId }) {
            selectedTimelineShotId = shots.firstOrNull()?.id
        }
    }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var isCopyingBgm by remember(currentEp?.id) { mutableStateOf(false) }
    var isGeneratingBgm by remember(currentEp?.id) { mutableStateOf(false) }
    val bgmPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null && !isCopyingBgm) {
            scope.launch {
                isCopyingBgm = true
                try {
                    val copied = withContext(Dispatchers.IO) {
                        val dest = File(context.cacheDir, "bgm_${System.currentTimeMillis()}.mp3")
                        val ok = runCatching {
                            context.contentResolver.openInputStream(uri)?.use { input ->
                                dest.outputStream().use { out -> input.copyTo(out) }
                            } != null
                        }.getOrDefault(false)
                        if (ok && dest.exists() && dest.length() > 0L) {
                            dest
                        } else {
                            runCatching { dest.delete() }
                            null
                        }
                    }
                    if (copied != null) {
                        selectedBgmFile = copied
                        selectedBgmPreset = null
                    } else {
                        onStatusMessage("读取本地 BGM 失败")
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    onStatusMessage("读取本地 BGM 失败：${e.message}")
                } finally {
                    isCopyingBgm = false
                }
            }
        }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(episodes, key = { it.id }) { ep ->
                    ChipButton("第${ep.episodeNumber}集", ep.id == selectedEpisodeId) { onSelectEpisode(ep.id) }
                }
            }
        }

        if (currentEp != null) {
            if (shots.isNotEmpty()) {
                item(key = "visual_timeline_${currentEp.id}") {
                    VisualTimelineCard(
                        shots = shots,
                        selectedShotId = selectedTimelineShotId,
                        hasBgm = selectedBgmFile != null,
                        onSelectShot = { shotId -> selectedTimelineShotId = shotId },
                        onUpdateTrimAndOffset = { shotId, trimStartMs, trimEndMs, audioOffsetMs ->
                            onUpdateShotTimeline(shotId, trimStartMs, trimEndMs, audioOffsetMs)
                        },
                        onMoveShot = { fromIndex, toIndex ->
                            onReorderShots(currentEp.id, fromIndex, toIndex)
                        }
                    )
                }
            }
            item(key = "assemble_delivery_${currentEp.id}") {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(HuangguoColors.SurfaceCard)
                        .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(16.dp))
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(currentEp.title, color = HuangguoColors.TextPrimary, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                        Text(
                            text = "成片导出与工程交付",
                            color = HuangguoColors.MangoGold,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    Text(
                        text = "已就绪分镜：${readyClips.size} / ${shots.size} 镜 · 已配音：$audioReadyCount 镜（多轨音画+字幕混剪）",
                        color = HuangguoColors.TextSecondary,
                        fontSize = 12.sp
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        ChipButton(
                            label = if (burnSubtitles) "烧录黄果描边字幕：开" else "烧录黄果描边字幕：关",
                            selected = burnSubtitles
                        ) { burnSubtitles = !burnSubtitles }
                        val activeSubtitlePreset = SubtitleStylePreset.fromId(currentEp.subtitleStyleId)
                        SubtitleStylePreset.entries.forEach { preset ->
                            ChipButton(
                                label = "字幕：${preset.label}",
                                selected = activeSubtitlePreset == preset
                            ) {
                                onUpdateSubtitleStyle(currentEp.id, preset.id)
                            }
                        }
                        ChipButton(
                            label = if (enableSuspenseEndCard) "片尾悬念尾卡：开" else "片尾悬念尾卡：关",
                            selected = enableSuspenseEndCard
                        ) {
                            enableSuspenseEndCard = !enableSuspenseEndCard
                            onStatusMessage(
                                if (enableSuspenseEndCard) "已开启片尾悬念尾卡（成片末尾自动叠加下集悬念卡）"
                                else "已关闭片尾悬念尾卡"
                            )
                        }
                        ChipButton(
                            label = "胶片调色：${selectedColorGrade.label}",
                            selected = selectedColorGrade != FilmColorGrade.NATURAL
                        ) {
                            val grades = FilmColorGrade.entries
                            val nextIdx = (grades.indexOf(selectedColorGrade) + 1) % grades.size
                            selectedColorGrade = grades[nextIdx]
                            onStatusMessage("胶片调色已切换：${selectedColorGrade.label}")
                        }
                        ChipButton(
                            label = when {
                                isCopyingBgm -> "导入BGM中..."
                                selectedBgmFile != null -> "BGM已选✓"
                                else -> "选本地BGM"
                            },
                            selected = selectedBgmFile != null,
                            enabled = !isCopyingBgm
                        ) { bgmPicker.launch("audio/*") }
                        ChipButton(
                            label = if (isExportingSrt) "导出SRT中..." else "导出 SRT 字幕",
                            selected = false,
                            enabled = shots.isNotEmpty() && !isExportingSrt
                        ) { onExportSrt(currentEp.id) }
                        ChipButton(
                            label = if (isExportingJianying) "导出中..." else "导出剪映草稿包",
                            selected = false,
                            enabled = shots.isNotEmpty() && !isExportingJianying
                        ) { onExportJianying(currentEp.id) }
                        val exportedMp4File = currentEp.exportedVideoPath
                            .takeIf { it.isNotBlank() }
                            ?.let { File(it) }
                        val hasExportedMp4 = exportedMp4File != null && exportedMp4File.exists() && exportedMp4File.length() > 0L
                        val hasExportedSrt = lastExportedSrtFile != null && lastExportedSrtFile.exists() && lastExportedSrtFile.length() > 0L
                        ChipButton(
                            label = "分享成片 MP4",
                            selected = hasExportedMp4
                        ) {
                            shareFileWithSystem(
                                context = context,
                                file = exportedMp4File,
                                mimeType = "video/mp4",
                                chooserTitle = "分享成片 MP4",
                                missingFileMessage = "尚未生成可分享的成片 MP4，请先点击「合成导出 MP4」",
                                onStatusMessage = onStatusMessage
                            )
                        }
                        if (hasExportedMp4 && exportedMp4File != null) {
                            ChipButton(
                                label = "预览成片 MP4",
                                selected = true
                            ) {
                                onPreviewSequence(listOf(exportedMp4File.absolutePath))
                            }
                        }
                        ChipButton(
                            label = "分享 SRT 字幕",
                            selected = hasExportedSrt
                        ) {
                            shareFileWithSystem(
                                context = context,
                                file = lastExportedSrtFile,
                                mimeType = "application/x-subrip",
                                chooserTitle = "分享 SRT 字幕",
                                missingFileMessage = "尚未导出 SRT 字幕，请先点击「导出 SRT 字幕」",
                                onStatusMessage = onStatusMessage
                            )
                        }
                        val hasCoverPoster = lastCoverPosterFile != null && lastCoverPosterFile.exists() && lastCoverPosterFile.length() > 0L
                        val hasJianyingZip = lastJianyingZipFile != null && lastJianyingZipFile.exists() && lastJianyingZipFile.length() > 0L
                        ChipButton(
                            label = if (isGeneratingCover) "生成海报中..." else "生成 9:16 封面海报",
                            selected = false,
                            enabled = !isGeneratingCover
                        ) { onGenerateCoverPoster(currentEp.id) }
                        ChipButton(
                            label = "分享封面海报",
                            selected = hasCoverPoster
                        ) {
                            shareFileWithSystem(
                                context = context,
                                file = lastCoverPosterFile,
                                mimeType = "image/png",
                                chooserTitle = "分享 9:16 封面海报",
                                missingFileMessage = "尚未生成 9:16 封面海报，请先点击「生成 9:16 封面海报」",
                                onStatusMessage = onStatusMessage
                            )
                        }
                        ChipButton(
                            label = if (isExportingZip) "打包ZIP中..." else "打包剪映草稿 ZIP",
                            selected = false,
                            enabled = shots.isNotEmpty() && !isExportingZip
                        ) { onExportJianyingZip(currentEp.id, selectedBgmFile) }
                        ChipButton(
                            label = "分享草稿 ZIP",
                            selected = hasJianyingZip
                        ) {
                            shareFileWithSystem(
                                context = context,
                                file = lastJianyingZipFile,
                                mimeType = "application/zip",
                                chooserTitle = "分享剪映草稿 ZIP",
                                missingFileMessage = "尚未打包剪映草稿 ZIP，请先点击「打包剪映草稿 ZIP」",
                                onStatusMessage = onStatusMessage
                            )
                        }
                        ChipButton(
                            label = if (isInspectingQa) "质检验收中..." else "成片质检验收",
                            selected = qaReport?.passed == true,
                            enabled = !isInspectingQa
                        ) {
                            onInspectQa(currentEp.id)
                        }
                        ChipButton(
                            label = if (isExportingBackup) "导出备份中..." else "导出项目工程备份 (.json)",
                            selected = lastProjectBackup != null,
                            enabled = !isExportingBackup
                        ) {
                            onExportProjectBackup()
                        }
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = if (isGeneratingBgm) "内置情绪 BGM（生成中...）" else "内置情绪 BGM（免版权）",
                            color = HuangguoColors.TextSecondary,
                            fontSize = 11.sp
                        )
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            items(BgmMoodPreset.entries, key = { it.name }) { preset ->
                                ChipButton(
                                    label = preset.uiLabel(),
                                    selected = selectedBgmPreset == preset && selectedBgmFile != null,
                                    enabled = !isGeneratingBgm && !isCopyingBgm
                                ) {
                                    if (!isGeneratingBgm) {
                                        scope.launch {
                                            isGeneratingBgm = true
                                            onStatusMessage("正在生成内置情绪 BGM：${preset.uiLabel()}...")
                                            try {
                                                val res = onGenerateBuiltInBgm(currentEp.id, preset)
                                                res.fold(
                                                    onSuccess = { file ->
                                                        selectedBgmFile = file
                                                        selectedBgmPreset = preset
                                                        onStatusMessage("已选用内置情绪 BGM：${preset.uiLabel()}（支持人声闪避）")
                                                    },
                                                    onFailure = { err ->
                                                        onStatusMessage("内置情绪 BGM 生成失败：${err.message}")
                                                    }
                                                )
                                            } catch (e: CancellationException) {
                                                throw e
                                            } catch (e: Exception) {
                                                onStatusMessage("内置情绪 BGM 生成失败：${e.message}")
                                            } finally {
                                                isGeneratingBgm = false
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = "BGM音量(人声闪避)",
                            color = HuangguoColors.TextSecondary,
                            fontSize = 11.sp
                        )
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            listOf(
                                "轻柔 20%" to 0.20f,
                                "标准 30%" to 0.30f,
                                "浓郁 45%" to 0.45f
                            ).forEach { (label, level) ->
                                ChipButton(
                                    label = label,
                                    selected = kotlin.math.abs(bgmVolume - level) < 0.01f
                                ) { bgmVolume = level }
                            }
                        }
                    }

                }
            }
            item(key = "assemble_actions_${currentEp.id}") {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(HuangguoColors.SurfaceCard)
                        .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(16.dp))
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    if (isMerging || mergeProgress in 1..99) {
                        LinearProgressIndicator(
                            progress = { (mergeProgress / 100f).coerceIn(0f, 1f) },
                            color = HuangguoColors.MangoGold,
                            trackColor = HuangguoColors.SurfaceElevated,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }

                    MangoGradientButton(
                        text = if (isMerging) "合成导出中..." else "合成导出 MP4",
                        enabled = readyClips.isNotEmpty() && !isMerging,
                        onClick = {
                            onAssemble(
                                currentEp.id,
                                burnSubtitles,
                                selectedBgmFile,
                                bgmVolume,
                                enableSuspenseEndCard,
                                selectedColorGrade
                            )
                        },
                        icon = {
                            Icon(HuangguoIcons.MovieCreation, contentDescription = null, tint = Color.White, modifier = Modifier.size(18.dp))
                        },
                        modifier = Modifier.fillMaxWidth()
                    )

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(HuangguoColors.SurfaceElevated)
                            .clickable(enabled = readyClips.isNotEmpty()) {
                                onPreviewSequence(readyClips.map { it.localVideoPath })
                            }
                            .padding(vertical = 10.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(HuangguoIcons.VideoLibrary, contentDescription = null, tint = HuangguoColors.MangoGold, modifier = Modifier.size(17.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("时间轴连播预演", color = HuangguoColors.TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    }

                    if (currentEp.exportedVideoPath.isNotBlank() && File(currentEp.exportedVideoPath).exists()) {
                        Text(
                            text = "已导出成片：${File(currentEp.exportedVideoPath).name}",
                            color = HuangguoColors.EmeraldDone,
                            fontSize = 12.sp
                        )
                    }

                    if (qaReport != null) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(HuangguoColors.SurfaceDark)
                                .border(
                                    1.dp,
                                    if (qaReport.passed) HuangguoColors.EmeraldDone.copy(alpha = 0.5f) else Color(0xFFF59E0B).copy(alpha = 0.6f),
                                    RoundedCornerShape(12.dp)
                                )
                                .padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = if (qaReport.passed) "质检通过" else "质检警告",
                                    color = if (qaReport.passed) Color.White else Color.White,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(if (qaReport.passed) HuangguoColors.EmeraldDone else Color(0xFFF59E0B))
                                        .padding(horizontal = 8.dp, vertical = 3.dp)
                                )
                                val resText = if (qaReport.width > 0 && qaReport.height > 0) {
                                    "${qaReport.width}x${qaReport.height}"
                                } else {
                                    "未知分辨率"
                                }
                                Text(
                                    text = "时长 ${qaReport.durationMs}ms · $resText · ${formatQaFileSize(qaReport.fileSizeBytes)}",
                                    color = HuangguoColors.TextSecondary,
                                    fontSize = 11.sp
                                )
                            }
                            Text(
                                text = qaReport.summary,
                                color = HuangguoColors.TextPrimary,
                                fontSize = 12.sp
                            )
                            qaReport.issues.forEach { issue ->
                                Text(
                                    text = "• $issue",
                                    color = if (qaReport.passed) HuangguoColors.TextMuted else HuangguoColors.WarningInk,
                                    fontSize = 11.sp
                                )
                            }
                        }
                    }

                    if (lastProjectBackup != null) {
                        Text(
                            text = "最近工程备份：${lastProjectBackup.filePath}（${lastProjectBackup.episodeCount}集 · ${lastProjectBackup.shotCount}镜）",
                            color = HuangguoColors.EmeraldDone,
                            fontSize = 11.sp
                        )
                    }


                }
            }
        } else {
            item(key = "empty_assemble_ep") {
                Text(
                    text = "暂无可合成剧集，请先在「剧本拆解」生成分集并出片",
                    color = HuangguoColors.TextMuted,
                    fontSize = 13.sp,
                    modifier = Modifier.padding(vertical = 24.dp)
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun EditShotDialog(
    shot: StoryboardShot,
    characters: List<CharacterAsset>,
    scenes: List<SceneAsset>,
    onUploadLocalImage: suspend (File) -> Result<String>,
    onDismiss: () -> Unit,
    onSave: (StoryboardShot) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var visualPrompt by remember(shot.id) { mutableStateOf(shot.visualPrompt) }
    var dialogue by remember(shot.id) { mutableStateOf(shot.dialogue) }
    var firstFrameUrl by remember(shot.id) { mutableStateOf(shot.firstFrameUrl) }
    var keyframeLocalPath by remember(shot.id) { mutableStateOf(shot.keyframeLocalPath) }
    var uploadNotice by remember(shot.id) { mutableStateOf<String?>(null) }
    var isUploadingImage by remember(shot.id) { mutableStateOf(false) }
    var camera by remember(shot.id) { mutableStateOf(shot.cameraMovement) }
    var scale by remember(shot.id) { mutableStateOf(shot.scale) }
    var duration by remember(shot.id) { mutableIntStateOf(shot.durationSeconds) }
    var selectedCharIds by remember(shot.id) { mutableStateOf(shot.characterIds.toSet()) }
    var selectedSceneId by remember(shot.id) { mutableStateOf(shot.sceneId) }

    val photoPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null && !isUploadingImage) {
            scope.launch {
                isUploadingImage = true
                uploadNotice = "正在读取相册图片..."
                try {
                    val copied = withContext(Dispatchers.IO) {
                        val dest = File(context.cacheDir, "picked_frame_${System.currentTimeMillis()}.jpg")
                        val ok = runCatching {
                            context.contentResolver.openInputStream(uri)?.use { input ->
                                dest.outputStream().use { out -> input.copyTo(out) }
                            } != null
                        }.getOrDefault(false)
                        if (ok && dest.exists() && dest.length() > 0L) {
                            dest
                        } else {
                            runCatching { dest.delete() }
                            null
                        }
                    }
                    if (copied != null) {
                        keyframeLocalPath = copied.absolutePath
                        uploadNotice = "已选相册图片，正在上传图床..."
                        val up = onUploadLocalImage(copied)
                        uploadNotice = up.fold(
                            onSuccess = { url ->
                                firstFrameUrl = url
                                "图床上传成功，已填入首帧 URL"
                            },
                            onFailure = { "已保存本地预览（${it.message}）" }
                        )
                    } else {
                        uploadNotice = "读取相册图片失败"
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    uploadNotice = "图片处理失败：${e.message}"
                } finally {
                    isUploadingImage = false
                }
            }
        }
    }

    BackHandler { onDismiss() }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xB8000000))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null
            ) { onDismiss() }
            .padding(horizontal = 18.dp, vertical = 24.dp)
            .imePadding(),
        contentAlignment = Alignment.Center
    ) {
        Surface(
            color = HuangguoColors.SurfaceDark,
            shape = RoundedCornerShape(20.dp),
            modifier = Modifier
                .fillMaxWidth()
                .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(20.dp))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null
                ) {}
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text("编辑镜 #${shot.shotIndex}", color = HuangguoColors.TextPrimary, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                OutlinedTextField(value = visualPrompt, onValueChange = { visualPrompt = it }, label = { Text("画面 Prompt 描述") }, minLines = 2, colors = studioFieldColors(), modifier = Modifier.fillMaxWidth())
                OutlinedTextField(value = dialogue, onValueChange = { dialogue = it }, label = { Text("字幕台词") }, singleLine = true, colors = studioFieldColors(), modifier = Modifier.fillMaxWidth())
                OutlinedTextField(value = firstFrameUrl, onValueChange = { firstFrameUrl = it }, label = { Text("首帧参考图 URL (图生视频选填)") }, singleLine = true, colors = studioFieldColors(), modifier = Modifier.fillMaxWidth())
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    ChipButton(
                        label = if (isUploadingImage) "上传中..." else "从相册选首帧图并上传",
                        selected = false,
                        enabled = !isUploadingImage
                    ) {
                        photoPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                    }
                    if (!uploadNotice.isNullOrBlank()) {
                        Text(uploadNotice.orEmpty(), color = HuangguoColors.MangoGold, fontSize = 10.sp)
                    }
                }
                Text("景别与运镜", color = HuangguoColors.TextSecondary, fontSize = 11.sp)
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    ShotScale.entries.forEach { s ->
                        ChipButton(s.label, scale == s) { scale = s }
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    CameraMovement.entries.forEach { c ->
                        ChipButton(c.label, camera == c) { camera = c }
                    }
                }
                if (characters.isNotEmpty()) {
                    Text("出场角色一致性绑定", color = HuangguoColors.TextSecondary, fontSize = 11.sp)
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        characters.forEach { ch ->
                            val picked = ch.id in selectedCharIds
                            ChipButton(ch.name, picked) {
                                selectedCharIds = if (picked) selectedCharIds - ch.id else selectedCharIds + ch.id
                            }
                        }
                    }
                }
                if (scenes.isNotEmpty()) {
                    Text("绑定场景一致性资产", color = HuangguoColors.TextSecondary, fontSize = 11.sp)
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        ChipButton("不绑定", selectedSceneId.isBlank()) { selectedSceneId = "" }
                        scenes.forEach { sc ->
                            ChipButton(sc.name, selectedSceneId == sc.id) { selectedSceneId = sc.id }
                        }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("时长：", color = HuangguoColors.TextSecondary, fontSize = 12.sp)
                    listOf(5, 6, 8, 10).forEach { sec ->
                        ChipButton("${sec}s", duration == sec) { duration = sec }
                    }
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End
            ) {
                TextButton(onClick = onDismiss) { Text("取消", color = HuangguoColors.TextSecondary) }
                TextButton(onClick = {
                onSave(
                    shot.copy(
                        visualPrompt = visualPrompt,
                        dialogue = dialogue,
                        firstFrameUrl = firstFrameUrl,
                        keyframeLocalPath = keyframeLocalPath,
                        sceneId = selectedSceneId,
                        cameraMovement = camera,
                        scale = scale,
                        durationSeconds = duration,
                        characterIds = selectedCharIds.toList()
                    )
                )
                }) {
                    Text("保存", color = HuangguoColors.MangoGold, fontWeight = FontWeight.Bold)
                }
            }
        }
        }
    }
}

@Composable
private fun VideoSequencePreviewDialog(
    videoPaths: List<String>,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val validFiles = remember(videoPaths) {
        videoPaths.map { File(it) }.filter { it.exists() && it.length() > 0L }
    }

    Dialog(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(18.dp))
                .background(HuangguoColors.SurfaceDark)
                .padding(12.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                text = "分镜预演 (${validFiles.size} 段连播)",
                color = HuangguoColors.MangoGold,
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold
            )
            Spacer(modifier = Modifier.height(10.dp))
            if (validFiles.isEmpty()) {
                Text(
                    text = "没有可播放的本地分镜视频文件",
                    color = HuangguoColors.TextSecondary,
                    fontSize = 13.sp,
                    modifier = Modifier.padding(vertical = 32.dp)
                )
            } else {
                val player = remember(validFiles) {
                    ExoPlayer.Builder(context).build().apply {
                        setMediaItems(validFiles.map { MediaItem.fromUri(Uri.fromFile(it)) })
                        repeatMode = Player.REPEAT_MODE_ALL
                        prepare()
                        playWhenReady = true
                    }
                }
                DisposableEffect(lifecycleOwner, player) {
                    val observer = LifecycleEventObserver { _, event ->
                        if (event == Lifecycle.Event.ON_PAUSE || event == Lifecycle.Event.ON_STOP) {
                            player.pause()
                        }
                    }
                    lifecycleOwner.lifecycle.addObserver(observer)
                    onDispose {
                        lifecycleOwner.lifecycle.removeObserver(observer)
                        player.stop()
                        player.clearMediaItems()
                        player.release()
                    }
                }
                AndroidView(
                    factory = { ctx ->
                        PlayerView(ctx).apply {
                            this.player = player
                            useController = true
                        }
                    },
                    update = { view ->
                        if (view.player !== player) view.player = player
                    },
                    onRelease = { view ->
                        view.player = null
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(9f / 16f)
                        .clip(RoundedCornerShape(12.dp))
                )
            }
            Spacer(modifier = Modifier.height(8.dp))
            TextButton(onClick = onDismiss) {
                Text("关闭预演", color = HuangguoColors.TextPrimary)
            }
        }
    }
}

@Composable
private fun ChipButton(
    label: String,
    selected: Boolean,
    enabled: Boolean = true,
    onClick: () -> Unit
) {
    Text(
        text = label,
        color = when {
            !enabled -> HuangguoColors.TextMuted
            selected -> Color.White
            else -> HuangguoColors.TextSecondary
        },
        fontSize = 11.sp,
        fontWeight = FontWeight.Bold,
        modifier = Modifier
            .clip(RoundedCornerShape(10.dp))
            .background(if (selected && enabled) HuangguoColors.MangoGold else HuangguoColors.SurfaceElevated)
            .clickable(enabled = enabled) { onClick() }
            .padding(horizontal = 10.dp, vertical = 5.dp)
    )
}

@Composable
private fun studioFieldColors() = OutlinedTextFieldDefaults.colors(
    focusedBorderColor = HuangguoColors.MangoGold,
    unfocusedBorderColor = HuangguoColors.BorderSubtle,
    focusedContainerColor = Color.White,
    unfocusedContainerColor = HuangguoColors.InsetSurface,
    focusedLabelColor = HuangguoColors.MangoGold,
    unfocusedLabelColor = HuangguoColors.TextSecondary,
    focusedTextColor = HuangguoColors.TextPrimary,
    unfocusedTextColor = HuangguoColors.TextPrimary,
    cursorColor = HuangguoColors.MangoGold
)

private fun resolveImageModel(raw: String): Any? {
    val trimmed = raw.trim()
    if (trimmed.isBlank()) return null
    return if (
        trimmed.startsWith("http://", ignoreCase = true) ||
        trimmed.startsWith("https://", ignoreCase = true) ||
        trimmed.startsWith("content://", ignoreCase = true) ||
        trimmed.startsWith("file://", ignoreCase = true)
    ) {
        trimmed
    } else {
        File(trimmed)
    }
}

private fun BgmMoodPreset.uiLabel(): String = when (this) {
    BgmMoodPreset.TENSE_SUSPENSE -> "悬疑紧张"
    BgmMoodPreset.EPIC_REVENGE -> "战神燃向"
    BgmMoodPreset.SWEET_ROMANCE -> "甜宠钢琴"
    BgmMoodPreset.CYBER_PULSE -> "赛博脉冲"
}

private fun shareFileWithSystem(
    context: Context,
    file: File?,
    mimeType: String,
    chooserTitle: String,
    missingFileMessage: String,
    onStatusMessage: (String) -> Unit
) {
    if (file == null || !file.exists() || file.length() <= 0L) {
        onStatusMessage(missingFileMessage)
        return
    }
    runCatching {
        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            file
        )
        val sendIntent = Intent(Intent.ACTION_SEND).apply {
            type = mimeType
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val chooser = Intent.createChooser(sendIntent, chooserTitle).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(chooser)
    }.onFailure { err ->
        onStatusMessage("系统分享失败或暂无可用分享目标：${err.message ?: "未知错误"}")
    }
}

private fun formatQaFileSize(bytes: Long): String = when {
    bytes >= 1024L * 1024L -> String.format(Locale.US, "%.2f MB", bytes / (1024.0 * 1024.0))
    bytes >= 1024L -> String.format(Locale.US, "%.1f KB", bytes / 1024.0)
    else -> "$bytes B"
}

private fun formatProductionCostCny(costCny: Double): String =
    if (costCny <= 0.0) "免费演练 ¥0.00" else String.format(Locale.US, "¥%.2f", costCny)

private fun formatEstimatedDuration(seconds: Int): String {
    val safeSec = seconds.coerceAtLeast(0)
    val mins = safeSec / 60
    val remSec = safeSec % 60
    return when {
        mins > 0 && remSec > 0 -> "${mins}分${remSec}秒"
        mins > 0 -> "${mins}分钟"
        else -> "${safeSec}秒"
    }
}

private val SFX_CUE_CYCLE = listOf("", "slap", "boom", "heartbeat", "shatter", "whoosh", "none")
private val TRANSITION_TYPE_CYCLE = listOf("cut", "flash_white", "fade_black")
