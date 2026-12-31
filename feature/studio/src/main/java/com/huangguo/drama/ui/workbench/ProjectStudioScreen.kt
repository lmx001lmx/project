package com.huangguo.drama.ui.workbench

import android.content.ActivityNotFoundException
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.huangguo.drama.data.ChapterAdaptationInput
import com.huangguo.drama.data.ComicProjectProgressSummary
import com.huangguo.drama.data.CompiledPromptPreview
import com.huangguo.drama.data.ProjectBackupSummary
import com.huangguo.drama.data.ProjectGlossaryConfig
import com.huangguo.drama.data.ProjectModelRoutingConfig
import com.huangguo.drama.data.UnusedProjectAssets
import com.huangguo.drama.data.local.EpisodeShotProgressRow
import com.huangguo.drama.data.remote.PreflightCheckItem
import com.huangguo.drama.data.remote.ScriptGenerationOutput
import com.huangguo.drama.domain.NovelFidelityReport
import com.huangguo.drama.domain.ProductionCostEstimate
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.SceneAsset
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.ui.components.MangoGradientButton
import com.huangguo.drama.ui.theme.HuangguoColors
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun ProjectStudioScreen(
    project: DramaProject,
    characters: List<CharacterAsset>,
    episodes: List<Episode>,
    allShots: List<StoryboardShot>,
    comicProgress: ComicProjectProgressSummary? = null,
    agentSessionBanner: (@Composable () -> Unit)? = null,
    onOpenGlobalStyle: (() -> Unit)? = null,
    onOpenDirector: (() -> Unit)? = null,
    onBack: () -> Unit,
    onGenerateScript: suspend (premise: String, epCount: Int, shotsPerEp: Int) -> ScriptGenerationOutput,
    onSaveCharacter: (CharacterAsset) -> Unit,
    onDeleteCharacter: (String) -> Unit,
    onSaveShot: (StoryboardShot) -> Unit,
    onDeleteShot: (String) -> Unit,
    onBatchGenerateEpisode: suspend (String) -> Pair<Int, Int>,
    onGoToModelHub: () -> Unit,
    scenes: List<SceneAsset> = emptyList(),
    onSaveScene: (SceneAsset) -> Unit = {},
    onDeleteScene: (String) -> Unit = {},
    onGenerateKeyframe: suspend (String) -> Result<StoryboardShot>,
    onUploadLocalImage: suspend (File) -> Result<String> = { Result.failure(UnsupportedOperationException()) },
    onOpenQueue: () -> Unit,
    onGenerateCharacterPortrait: suspend (String) -> Result<CharacterAsset> = { Result.failure(UnsupportedOperationException("未配置定妆照服务")) },
    onGenerateSceneConceptArt: suspend (String) -> Result<SceneAsset> = { Result.failure(UnsupportedOperationException("未配置场景生图服务")) },
    onReorderShot: suspend (episodeId: String, shotId: String, moveUp: Boolean) -> Boolean = { _, _, _ -> false },
    onUpdateCharacterOutfitState: suspend (characterId: String, outfitState: String) -> Unit = { _, _ -> },
    onGenerateNextEpisode: suspend (projectId: String) -> Result<Episode> = { Result.failure(UnsupportedOperationException("未配置连续剧续写")) },
    onBatchGenerateCharactersAndScenes: suspend (projectId: String) -> Result<Pair<Int, Int>> = { Result.failure(UnsupportedOperationException("未配置批量定妆生图")) },
    onImportNovelSplitEpisodes: suspend (projectId: String, novelText: String, episodeCount: Int, targetShots: Int) -> Result<List<Episode>> = { _, _, _, _ -> Result.failure(UnsupportedOperationException("未配置小说拆集")) },
    onUpdateProjectSettings: suspend (String, String, String) -> Unit,
    onOpenComicStudio: () -> Unit,
    onEstimateEpisodeCost: (suspend (episodeId: String) -> ProductionCostEstimate)? = null,
    onExportProjectBackup: (suspend (projectId: String) -> Result<ProjectBackupSummary>)? = null,
    onRetryFailedShots: (suspend (episodeId: String) -> Result<Int>)? = null,
    onRetryFailedShotsWithFallback: (suspend (episodeId: String) -> Result<Int>)? = null,
    onImportNovelFile: (suspend (projectId: String, file: File) -> Result<String>)? = null,
    onAdaptChapterFaithfully: (suspend (input: ChapterAdaptationInput, targetShotCount: Int) -> Result<List<StoryboardShot>>)? = null,
    onExtractStoryBible: (suspend (projectId: String) -> Result<Pair<Int, Int>>)? = null,
    onBatchAdaptChaptersFaithfully: (suspend (projectId: String, episodeIds: List<String>, targetShotCount: Int, maxConcurrency: Int) -> Result<Int>)? = null,
    onBatchGenerateVisualAssets: (suspend (projectId: String) -> Result<Pair<Int, Int>>)? = null,
    onUpdateEpisodeNovelSource: (suspend (episodeId: String, title: String, sourceNovelText: String) -> Episode?)? = null,
    onBindCharacterRefImage: (suspend (characterId: String, imageFile: File) -> Result<CharacterAsset>)? = null,
    onBindSceneRefImage: (suspend (sceneId: String, imageFile: File) -> Result<SceneAsset>)? = null,
    onExportStoryboardMarkdown: (suspend (projectId: String, episodeId: String?) -> Result<File>)? = null,
    bookRemainingCost: ProductionCostEstimate? = null,
    projectActualCostCny: Double? = null,
    longFormReadinessItems: List<PreflightCheckItem> = emptyList(),
    lockedShotIds: Set<String> = emptySet(),
    onToggleShotLocked: (suspend (shotId: String) -> Boolean)? = null,
    onSplitEpisodeInHalf: (suspend (episodeId: String) -> Result<Pair<Episode, Episode>>)? = null,
    onMergeEpisodeWithNext: (suspend (episodeId: String) -> Result<Episode>)? = null,
    onMergeCharacters: (suspend (projectId: String, sourceCharacterId: String, targetCharacterId: String) -> Result<CharacterAsset>)? = null,
    onExportPortableZip: suspend (String) -> Result<File>,
    onExportStoryboardHtml: suspend (String) -> Result<File>,
    initialEpisodeId: String? = null,
    /** 宿主持有的章节选择。独立使用时由界面保存选择。 */
    activeEpisodeId: String? = null,
    onActiveEpisodeChanged: ((episodeId: String) -> Unit)? = null,
    availableDiskSpaceBytes: Long = -1L,
    characterAppearanceIndex: Map<String, Pair<List<Int>, Int>> = emptyMap(),
    unusedProjectAssets: UnusedProjectAssets? = null,
    onCleanupUnusedAssets: (suspend (projectId: String) -> Result<Int>)? = null,
    onDuplicateShot: (suspend (shotId: String) -> Result<StoryboardShot>)? = null,
    onPreviewCompiledPrompt: (suspend (projectId: String, shotId: String) -> Result<CompiledPromptPreview>)? = null,
    onAnalyzeNovelFidelity: (suspend (episodeId: String) -> Result<NovelFidelityReport>)? = null,
    onUpdateEpisodeStoryMemory: (suspend (episodeId: String, summary: String) -> Result<Episode>)? = null,
    onBatchDeleteEpisodes: (suspend (projectId: String, episodeIds: List<String>) -> Result<Int>)? = null,
    onDeriveSceneVariant: (suspend (projectId: String, sceneId: String, variantLabel: String) -> Result<SceneAsset>)? = null,
    projectGlossary: ProjectGlossaryConfig? = null,
    onSaveProjectGlossary: (suspend (projectId: String, config: ProjectGlossaryConfig) -> Unit)? = null,
    episodeProgressById: Map<String, EpisodeShotProgressRow> = emptyMap(),
    wave2Actions: ProjectStudioWave2Actions = ProjectStudioWave2Actions(),
    wave3Actions: ProjectStudioWave3Actions = ProjectStudioWave3Actions(),
    modifier: Modifier = Modifier,
    wave8Actions: StudioWave8Actions = StudioWave8Actions.noop(),
    projectRoutingConfig: ProjectModelRoutingConfig = ProjectModelRoutingConfig(projectId = ""),
    isRoutingCorrupted: Boolean = false,
    jumpToEpisodeAndShot: Pair<String, String>? = null,
    onConsumedJumpTarget: () -> Unit = {},
    onEnqueueBackgroundBatchAdapt: (suspend (projectId: String, episodeIds: List<String>, targetShotCount: Int, maxConcurrency: Int) -> Unit)? = null,
    onAutoBindMissingCharacters: (() -> Unit)? = null,
    onRepairMissingDialogues: (() -> Unit)? = null,
    onImportStoryboardMarkdown: ((String) -> Unit)? = null,
    onMoveEpisode: ((fromIndex: Int, toIndex: Int) -> Unit)? = null,
    onOpenProducerDashboard: (() -> Unit)? = null,
    jumpToStudioTarget: Triple<Int, String?, String?>? = null,
    onConsumedStudioTarget: () -> Unit = {},
    onCreateShot: (suspend (StoryboardShot) -> Result<StoryboardShot>)? = null,
    onSaveEditedShot: (suspend (StoryboardShot, StoryboardShot) -> Result<StoryboardShot>)? = null,
    onBatchGenerateTurnarounds: (() -> Unit)? = null,
    onOpenGlobalAssetLibrary: (() -> Unit)? = null,
    onSaveCharacterToGlobalLibrary: ((String) -> Unit)? = null,
    onOpenCharacterVariants: ((String) -> Unit)? = null,
    onSaveSceneToGlobalLibrary: ((String) -> Unit)? = null,
    activeImageProviderLabel: String = "",
    activeImageModelName: String = "",
    imageMaxConcurrency: Int = 2,
    imageMaxConsecutiveFailures: Int = 4
) {
    val parentScope = rememberCoroutineScope()
    val scope = remember(project.id, parentScope) {
        kotlinx.coroutines.CoroutineScope(
            parentScope.coroutineContext + kotlinx.coroutines.SupervisorJob(parentScope.coroutineContext[kotlinx.coroutines.Job])
        )
    }
    androidx.compose.runtime.DisposableEffect(scope) {
        onDispose { scope.coroutineContext[kotlinx.coroutines.Job]?.cancel() }
    }
    var studioExporting by remember(project.id) { mutableStateOf(false) }
    var selectedTab by rememberSaveable(project.id) { mutableIntStateOf(2) }
    val tabs = listOf("剧本拆解", "设定与画风", "剧本分镜", "漫画成稿")

    var standaloneEpisodeId by rememberSaveable(project.id, initialEpisodeId) {
        val preferred = initialEpisodeId?.takeIf { id -> episodes.any { it.id == id } }
        mutableStateOf(preferred ?: episodes.firstOrNull()?.id.orEmpty())
    }
    val requestedEpisodeId = activeEpisodeId ?: standaloneEpisodeId
    val selectedEpisodeId = requestedEpisodeId.takeIf { id -> episodes.any { it.id == id } }
        ?: initialEpisodeId?.takeIf { id -> episodes.any { it.id == id } }
        ?: episodes.firstOrNull()?.id.orEmpty()
    LaunchedEffect(activeEpisodeId, selectedEpisodeId) {
        if (activeEpisodeId == null && standaloneEpisodeId != selectedEpisodeId) {
            standaloneEpisodeId = selectedEpisodeId
            onActiveEpisodeChanged?.invoke(selectedEpisodeId)
        }
    }
    val selectEpisode: (String) -> Unit = { epId ->
        if (epId.isNotBlank()) {
            if (activeEpisodeId == null) standaloneEpisodeId = epId
            onActiveEpisodeChanged?.invoke(epId)
        }
    }
    var pendingHighlightShotId by remember(project.id) { mutableStateOf<String?>(null) }
    LaunchedEffect(jumpToEpisodeAndShot) {
        val target = jumpToEpisodeAndShot
        if (target != null && target.first.isNotBlank()) {
            selectEpisode(target.first)
            pendingHighlightShotId = target.second.takeIf { it.isNotBlank() }
            selectedTab = 2
            onConsumedJumpTarget()
        }
    }
    LaunchedEffect(jumpToStudioTarget) {
        val target = jumpToStudioTarget
        if (target != null) {
            val (targetTab, epId, shotId) = target
            selectedTab = targetTab.coerceIn(0, tabs.lastIndex)
            if (!epId.isNullOrBlank()) {
                selectEpisode(epId)
            }
            pendingHighlightShotId = shotId?.takeIf { it.isNotBlank() }
            onConsumedStudioTarget()
        }
    }

    val session = remember(project.id) { ProjectStudioSessionState() }
    val episodeState = remember(project.id, selectedEpisodeId) { ProjectStudioEpisodeState() }
    StudioSessionEffects(session, episodeState, project.id, selectedEpisodeId, characters.size, wave2Actions)

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(HuangguoColors.ObsidianBg)
            .imePadding()
    ) {
        ProjectStudioTopChrome(
            project = project,
            availableDiskSpaceBytes = availableDiskSpaceBytes,
            statusBanner = session.statusBanner,
            tabs = tabs,
            selectedTab = selectedTab,
            projectRoutingConfig = projectRoutingConfig,
            isRoutingCorrupted = isRoutingCorrupted,
            onOpenGlobalSearch = { wave8Actions.onOpenGlobalSearch() },
            onOpenProjectModelRouting = { wave8Actions.onOpenProjectModelRouting(project.id) },
            onOpenProducerDashboard = onOpenProducerDashboard,
            onOpenDirector = onOpenDirector,
            onBack = onBack,
            onGoToModelHub = onGoToModelHub,
            onDismissBanner = { session.statusBanner = null },
            onSelectTab = { selectedTab = it }
        )

        agentSessionBanner?.invoke()

        when (selectedTab) {
            0 -> ProjectStudioScriptTabHost(
                allShots = allShots,
                project = project,
                episodes = episodes,
                onGenerateScript = onGenerateScript,
                onGenerateNextEpisode = onGenerateNextEpisode,
                onImportNovelSplitEpisodes = onImportNovelSplitEpisodes,
                onImportNovelFile = onImportNovelFile,
                onUpdateProjectSettings = onUpdateProjectSettings,
                onAdaptChapterFaithfully = onAdaptChapterFaithfully,
                onBatchAdaptChaptersFaithfully = onBatchAdaptChaptersFaithfully,
                onUpdateEpisodeNovelSource = onUpdateEpisodeNovelSource,
                onOpenQueue = onOpenQueue,
                bookRemainingCost = bookRemainingCost,
                projectActualCostCny = projectActualCostCny,
                longFormReadinessItems = longFormReadinessItems,
                onSplitEpisodeInHalf = onSplitEpisodeInHalf,
                onMergeEpisodeWithNext = onMergeEpisodeWithNext,
                onAnalyzeNovelFidelity = onAnalyzeNovelFidelity,
                onUpdateEpisodeStoryMemory = onUpdateEpisodeStoryMemory,
                onBatchDeleteEpisodes = onBatchDeleteEpisodes,
                projectGlossary = projectGlossary,
                onSaveProjectGlossary = onSaveProjectGlossary,
                episodeProgressById = episodeProgressById,
                wave2Actions = wave2Actions,
                wave3Actions = wave3Actions,
                scope = scope,
                session = session,
                selectedEpisodeId = selectedEpisodeId,
                selectEpisode = selectEpisode,
                onSelectTab = { selectedTab = it },
                onEnqueueBackgroundBatchAdapt = onEnqueueBackgroundBatchAdapt?.let { enqueue ->
                    { episodeIds, targetShotCount, maxConcurrency ->
                        enqueue(project.id, episodeIds, targetShotCount, maxConcurrency)
                    }
                },
                onAutoBindMissingCharacters = onAutoBindMissingCharacters,
                onRepairMissingDialogues = onRepairMissingDialogues,
                onImportStoryboardMarkdown = onImportStoryboardMarkdown,
                onMoveEpisode = onMoveEpisode,
                onOpenGlobalStyle = onOpenGlobalStyle,
                characters = characters,
                wave8Actions = wave8Actions
            )
            1 -> ProjectStudioAssetsTabHost(
                project = project,
                characters = characters,
                onSaveCharacter = onSaveCharacter,
                onDeleteCharacter = onDeleteCharacter,
                scenes = scenes,
                onSaveScene = onSaveScene,
                onDeleteScene = onDeleteScene,
                onGenerateCharacterPortrait = onGenerateCharacterPortrait,
                onGenerateSceneConceptArt = onGenerateSceneConceptArt,
                onUpdateCharacterOutfitState = onUpdateCharacterOutfitState,
                onBatchGenerateCharactersAndScenes = onBatchGenerateCharactersAndScenes,
                onUpdateProjectSettings = onUpdateProjectSettings,
                onExtractStoryBible = onExtractStoryBible,
                onBatchGenerateVisualAssets = onBatchGenerateVisualAssets,
                onBindCharacterRefImage = onBindCharacterRefImage,
                onBindSceneRefImage = onBindSceneRefImage,
                onMergeCharacters = onMergeCharacters,
                characterAppearanceIndex = characterAppearanceIndex,
                unusedProjectAssets = unusedProjectAssets,
                onCleanupUnusedAssets = onCleanupUnusedAssets,
                onDeriveSceneVariant = onDeriveSceneVariant,
                wave2Actions = wave2Actions,
                wave3Actions = wave3Actions,
                scope = scope,
                session = session,
                onBatchGenerateTurnarounds = onBatchGenerateTurnarounds,
                onOpenGlobalAssetLibrary = onOpenGlobalAssetLibrary,
                onSaveCharacterToGlobalLibrary = onSaveCharacterToGlobalLibrary,
                onOpenCharacterVariants = onOpenCharacterVariants,
                onSaveSceneToGlobalLibrary = onSaveSceneToGlobalLibrary,
                onOpenGlobalStyle = onOpenGlobalStyle,
                imageMaxConcurrency = imageMaxConcurrency,
                imageMaxConsecutiveFailures = imageMaxConsecutiveFailures
            )
            2 -> ProjectStudioStoryboardTabHost(
                onOpenQueue = onOpenQueue,
                onSaveEditedShot = onSaveEditedShot,
                project = project,
                onCreateShot = onCreateShot,
                projectImageOverride = activeImageProviderLabel.trim().ifBlank { projectRoutingConfig.imageProviderId.trim() },
                projectModelOverride = activeImageModelName.trim().ifBlank { projectRoutingConfig.imageModelName.trim() },
                estimateConfigKey = remember(projectRoutingConfig, activeImageModelName, lockedShotIds) { Triple(projectRoutingConfig, activeImageModelName, lockedShotIds) },
                characters = characters,
                episodes = episodes,
                allShots = allShots,
                onSaveShot = onSaveShot,
                onDeleteShot = onDeleteShot,
                onBatchGenerateEpisode = onBatchGenerateEpisode,
                scenes = scenes,
                onGenerateKeyframe = onGenerateKeyframe,
                onUploadLocalImage = onUploadLocalImage,
                onReorderShot = onReorderShot,
                onEstimateEpisodeCost = onEstimateEpisodeCost,
                onRetryFailedShots = onRetryFailedShots,
                onRetryFailedShotsWithFallback = onRetryFailedShotsWithFallback,
                lockedShotIds = lockedShotIds,
                onToggleShotLocked = onToggleShotLocked,
                onDuplicateShot = onDuplicateShot,
                onPreviewCompiledPrompt = onPreviewCompiledPrompt,
                episodeProgressById = episodeProgressById,
                wave2Actions = wave2Actions,
                wave3Actions = wave3Actions,
                scope = scope,
                session = session,
                episodeState = episodeState,
                selectedEpisodeId = selectedEpisodeId,
                selectEpisode = selectEpisode,
                wave8Actions = wave8Actions,
                highlightShotId = pendingHighlightShotId,
                onConsumedHighlightShot = { pendingHighlightShotId = null }
            )
            3 -> ProjectStudioComicExportTab(
                project = project,
                selectedEpisodeId = selectedEpisodeId,
                episodes = episodes,
                comicProgress = comicProgress,
                exportScope = scope,
                exporting = studioExporting,
                onExportingChanged = { studioExporting = it },
                onExportStoryboardMarkdown = onExportStoryboardMarkdown,
                onExportProjectBackup = onExportProjectBackup,
                onExportPortableZip = onExportPortableZip,
                onExportStoryboardHtml = onExportStoryboardHtml,
                onOpenComicStudio = onOpenComicStudio,
                onStatusMessage = { session.statusBanner = it }
            )
        }
    }

    ProjectStudioPreviewOverlay(episodeState)
}

@Composable
private fun ProjectStudioComicExportTab(
    project: DramaProject,
    selectedEpisodeId: String,
    episodes: List<Episode>,
    comicProgress: ComicProjectProgressSummary?,
    exportScope: kotlinx.coroutines.CoroutineScope,
    exporting: Boolean,
    onExportingChanged: (Boolean) -> Unit,
    onExportStoryboardMarkdown: (suspend (projectId: String, episodeId: String?) -> Result<File>)?,
    onExportProjectBackup: (suspend (projectId: String) -> Result<ProjectBackupSummary>)?,
    onExportPortableZip: suspend (String) -> Result<File>,
    onExportStoryboardHtml: suspend (String) -> Result<File>,
    onOpenComicStudio: () -> Unit,
    onStatusMessage: (String) -> Unit
) {
    val title = project.title.replace('/', '_').take(80).ifBlank { "漫画" }
    val currentEp = episodes.firstOrNull { it.id == selectedEpisodeId } ?: episodes.firstOrNull()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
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
                text = "AI 漫画工坊导出 (PDF / CBZ)",
                color = HuangguoColors.MangoGold,
                fontSize = 15.sp,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = "在漫画工坊中生成分格、排版条漫或页漫，并导出 PDF、CBZ 或拼接长图。",
                color = HuangguoColors.TextSecondary,
                fontSize = 12.sp,
                lineHeight = 18.sp
            )
            if (comicProgress?.hasComic == true) {
                Text(
                    text = "当前漫画：${comicProgress.chapterCount} 话 · ${comicProgress.readyPanelCount}/${comicProgress.totalPanelCount} 格就绪" +
                        if (comicProgress.linkedPanelCount > 0) " · 已关联分镜 ${comicProgress.linkedPanelCount} 格" else "",
                    color = HuangguoColors.SkyProcessing,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }
            MangoGradientButton(
                text = "前往 AI 漫画工坊导出 PDF / CBZ",
                onClick = onOpenComicStudio,
                modifier = Modifier.fillMaxWidth()
            )
        }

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
                text = "分镜脚本导出",
                color = HuangguoColors.TextPrimary,
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = currentEp?.let { "当前章节：第${it.episodeNumber}章 ${it.title}" } ?: "导出全书分镜脚本",
                color = HuangguoColors.TextMuted,
                fontSize = 12.sp
            )
            if (currentEp != null) {
                val chapter = "${title}_第${currentEp.episodeNumber}章"
                onExportStoryboardMarkdown?.let { export ->
                    StudioExportButton("导出当前章 Markdown", "$chapter.md", "text/markdown", exportScope, exporting, onExportingChanged, onStatusMessage) {
                        export(project.id, currentEp.id).getOrThrow()
                    }
                }
                StudioExportButton("导出当前章 HTML", "$chapter.html", "text/html", exportScope, exporting, onExportingChanged, onStatusMessage) {
                    onExportStoryboardHtml(currentEp.id).getOrThrow()
                }
            }
            onExportStoryboardMarkdown?.let { export ->
                StudioExportButton("导出全书 Markdown", "$title.md", "text/markdown", exportScope, exporting, onExportingChanged, onStatusMessage) {
                    export(project.id, null).getOrThrow()
                }
            }
        }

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
                text = "项目备份导出",
                color = HuangguoColors.TextPrimary,
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = "迁移漫画工程请选择 ZIP，包含漫画章节、设定集和图片。JSON 仅备份项目文本与配置。",
                color = HuangguoColors.TextMuted,
                fontSize = 12.sp
            )
            StudioExportButton("导出漫画工程 ZIP", "$title.zip", "application/zip", exportScope, exporting, onExportingChanged, onStatusMessage) {
                onExportPortableZip(project.id).getOrThrow()
            }
            onExportProjectBackup?.let { export ->
                StudioExportButton("导出项目 JSON", "$title.json", "application/json", exportScope, exporting, onExportingChanged, onStatusMessage) {
                    File(export(project.id).getOrThrow().filePath)
                }
            }
        }
        Spacer(modifier = Modifier.height(16.dp))
    }
}

@Composable
private fun StudioExportButton(
    label: String,
    fileName: String,
    mimeType: String,
    exportScope: kotlinx.coroutines.CoroutineScope,
    exporting: Boolean,
    onBusy: (Boolean) -> Unit,
    onStatusMessage: (String) -> Unit,
    export: suspend () -> File
) {
    val resolver = LocalContext.current.contentResolver
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(mimeType)) { uri ->
        if (uri != null && !exporting) {
            onBusy(true)
            exportScope.launch {
                try {
                    val file = export()
                    withContext(Dispatchers.IO) {
                        file.inputStream().use { input ->
                            checkNotNull(resolver.openOutputStream(uri, "wt")) { "无法打开保存位置" }.use { output ->
                                input.copyTo(output)
                            }
                        }
                    }
                    onStatusMessage("$label 已完成")
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    onStatusMessage("$label 失败：${e.message ?: "无法保存文件"}")
                } finally {
                    onBusy(false)
                }
            }
        }
    }
    OutlinedButton(
        onClick = {
            try {
                save.launch(fileName)
            } catch (_: ActivityNotFoundException) {
                onStatusMessage("设备未提供文件保存服务")
            }
        },
        enabled = !exporting,
        modifier = Modifier.fillMaxWidth()
    ) { Text(label) }
}
