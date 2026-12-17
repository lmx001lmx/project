package com.huangguo.drama.ui.workbench

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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
import kotlinx.coroutines.launch

@Composable
fun ProjectStudioScreen(
    project: DramaProject,
    characters: List<CharacterAsset>,
    episodes: List<Episode>,
    allShots: List<StoryboardShot>,
    onBack: () -> Unit,
    onGenerateScript: suspend (premise: String, epCount: Int, shotsPerEp: Int) -> ScriptGenerationOutput,
    onSaveCharacter: (CharacterAsset) -> Unit,
    onDeleteCharacter: (String) -> Unit,
    onSaveShot: (StoryboardShot) -> Unit,
    onDeleteShot: (String) -> Unit,
    onGenerateShotVideo: suspend (String) -> Result<StoryboardShot> = { Result.failure(UnsupportedOperationException()) },
    onBatchGenerateEpisode: suspend (String) -> Pair<Int, Int>,
    onAssembleEpisode: suspend (episodeId: String, burnSubtitles: Boolean, bgmFile: File?, onProgress: (Int) -> Unit) -> Result<String> = { _, _, _, _ -> Result.failure(UnsupportedOperationException()) },
    onPublishToTheater: suspend (episodeId: String) -> Result<Unit>,
    onSpeakDialogue: (String) -> Unit = {},
    onGoToModelHub: () -> Unit,
    onOpenTheater: () -> Unit = {},
    scenes: List<SceneAsset> = emptyList(),
    onSaveScene: (SceneAsset) -> Unit = {},
    onDeleteScene: (String) -> Unit = {},
    onGenerateKeyframe: suspend (String) -> Result<StoryboardShot> = { Result.failure(UnsupportedOperationException()) },
    onExtractPrevTailFrame: suspend (shotId: String) -> Result<StoryboardShot> = { Result.failure(UnsupportedOperationException("未配置尾帧提取")) },
    onGenerateShotAudio: suspend (String) -> Result<StoryboardShot> = { Result.failure(UnsupportedOperationException()) },
    onApplyLipSync: suspend (String) -> Result<StoryboardShot> = { Result.failure(UnsupportedOperationException()) },
    onUploadLocalImage: suspend (File) -> Result<String> = { Result.failure(UnsupportedOperationException()) },
    onEnqueueBackgroundBatch: suspend (String) -> Unit = {},
    onExportJianyingDraft: suspend (String) -> Result<String> = { Result.failure(UnsupportedOperationException()) },
    onGenerateCharacterPortrait: suspend (String) -> Result<CharacterAsset> = { Result.failure(UnsupportedOperationException("未配置定妆照服务")) },
    onGenerateSceneConceptArt: suspend (String) -> Result<SceneAsset> = { Result.failure(UnsupportedOperationException("未配置场景生图服务")) },
    onExportEpisodeSrt: suspend (String) -> Result<File> = { Result.failure(UnsupportedOperationException("未配置SRT导出")) },
    onAssembleEpisodeWithBgmVolume: (suspend (episodeId: String, burnSubtitles: Boolean, bgmFile: File?, bgmVolume: Float, onProgress: (Int) -> Unit) -> Result<String>)? = null,
    onReorderShot: suspend (episodeId: String, shotId: String, moveUp: Boolean) -> Boolean = { _, _, _ -> false },
    onUpdateCharacterOutfitState: suspend (characterId: String, outfitState: String) -> Unit = { _, _ -> },
    onBindCharacterVoiceRef: suspend (characterId: String, audioFile: File) -> Result<CharacterAsset> = { _, _ -> Result.failure(UnsupportedOperationException("未配置声纹绑定")) },
    onGenerateCoverPoster: suspend (episodeId: String) -> Result<File> = { Result.failure(UnsupportedOperationException("未配置封面海报生成")) },
    onExportJianyingZip: suspend (episodeId: String, bgmFile: File?) -> Result<File> = { _, _ -> Result.failure(UnsupportedOperationException("未配置剪映草稿打包")) },
    onUpdateEpisodeBgmPath: suspend (episodeId: String, bgmPath: String) -> Unit = { _, _ -> },
    onLoadEpisodeBgmPath: suspend (episodeId: String) -> String = { "" },
    onGenerateNextEpisode: suspend (projectId: String) -> Result<Episode> = { Result.failure(UnsupportedOperationException("未配置连续剧续写")) },
    onApplyLiveActionPreset: suspend (projectId: String) -> Unit = {},
    onBatchGenerateCharactersAndScenes: suspend (projectId: String) -> Result<Pair<Int, Int>> = { Result.failure(UnsupportedOperationException("未配置批量定妆生图")) },
    onAuditionCharacterVoice: suspend (characterId: String, sampleLine: String) -> Result<File> = { _, _ -> Result.failure(UnsupportedOperationException("未配置声纹试听")) },
    onImportNovelSplitEpisodes: suspend (projectId: String, novelText: String, episodeCount: Int) -> Result<List<Episode>> = { _, _, _ -> Result.failure(UnsupportedOperationException("未配置小说拆集")) },
    onUpdateProjectSettings: suspend (String, String, String) -> Unit = { _, _, _ -> },
    onEnqueueBackgroundProduction: suspend (episodeId: String) -> String = { "" },
    onEstimateEpisodeCost: (suspend (episodeId: String) -> ProductionCostEstimate)? = null,
    onExportProjectBackup: (suspend (projectId: String) -> Result<ProjectBackupSummary>)? = null,
    onRetryFailedShots: (suspend (episodeId: String) -> Result<Int>)? = null,
    onImportNovelFile: (suspend (projectId: String, file: File) -> Result<String>)? = null,
    onAdaptChapterFaithfully: (suspend (episodeId: String, targetShotCount: Int) -> Result<List<StoryboardShot>>)? = null,
    onExtractStoryBible: (suspend (projectId: String) -> Result<Pair<Int, Int>>)? = null,
    onMergeChaptersToLongFilm: (suspend (projectId: String, episodeIds: List<String>) -> Result<Pair<File, File>>)? = null,
    onCleanupProjectCache: (suspend (projectId: String) -> Result<Long>)? = null,
    onBatchAdaptChaptersFaithfully: (suspend (projectId: String, episodeIds: List<String>, targetShotCount: Int) -> Result<Int>)? = null,
    onBuildLongFilmChapters: (suspend (projectId: String, episodeIds: List<String>) -> Result<String>)? = null,
    onBatchGenerateVisualAssets: (suspend (projectId: String) -> Result<Pair<Int, Int>>)? = null,
    onUpdateEpisodeNovelSource: (suspend (episodeId: String, title: String, sourceNovelText: String) -> Episode?)? = null,
    onBindCharacterRefImage: (suspend (characterId: String, imageFile: File) -> Result<CharacterAsset>)? = null,
    onBindSceneRefImage: (suspend (sceneId: String, imageFile: File) -> Result<SceneAsset>)? = null,
    onInsertStoryboardShot: (suspend (episodeId: String, afterShotNumber: Int?, narration: String, dialogue: String, visualPrompt: String) -> Result<StoryboardShot>)? = null,
    onUpdateShotAssetBindings: (suspend (shotId: String, characterIds: List<String>, sceneId: String) -> StoryboardShot?)? = null,
    onExportStoryboardMarkdown: (suspend (projectId: String, episodeId: String?) -> Result<File>)? = null,
    onExportLongFilmToGallery: (suspend (videoPath: String, displayTitle: String) -> Result<String>)? = null,
    onEnqueueAutoProduceProject: (suspend (projectId: String, episodeIds: List<String>) -> String)? = null,
    bookRemainingCost: ProductionCostEstimate? = null,
    projectActualCostCny: Double? = null,
    longFormReadinessItems: List<PreflightCheckItem> = emptyList(),
    lockedShotIds: Set<String> = emptySet(),
    onToggleShotLocked: (suspend (shotId: String) -> Boolean)? = null,
    onSplitEpisodeInHalf: (suspend (episodeId: String) -> Result<Pair<Episode, Episode>>)? = null,
    onMergeEpisodeWithNext: (suspend (episodeId: String) -> Result<Episode>)? = null,
    onMergeCharacters: (suspend (projectId: String, sourceCharacterId: String, targetCharacterId: String) -> Result<CharacterAsset>)? = null,
    onAutoAssignCharacterVoices: (suspend (projectId: String) -> Result<Int>)? = null,
    onEnqueueAutoProduceProjectWithBudget: (suspend (projectId: String, episodeIds: List<String>, maxBudgetCny: Double) -> String)? = null,
    onExportPortableZip: (suspend (projectId: String) -> Result<File>)? = null,
    initialEpisodeId: String? = null,
    /** 宿主持有的章节选择。独立使用时由界面保存选择。 */
    activeEpisodeId: String? = null,
    onActiveEpisodeChanged: ((episodeId: String) -> Unit)? = null,
    availableDiskSpaceBytes: Long = -1L,
    characterAppearanceIndex: Map<String, Pair<List<Int>, Int>> = emptyMap(),
    unusedProjectAssets: UnusedProjectAssets? = null,
    onCleanupUnusedAssets: (suspend (projectId: String) -> Result<Int>)? = null,
    onDuplicateShot: (suspend (shotId: String) -> Result<StoryboardShot>)? = null,
    onBindLocalShotVideo: (suspend (shotId: String, videoFile: File) -> Result<StoryboardShot>)? = null,
    onApplyPrevShotLastFrame: (suspend (shotId: String) -> Result<StoryboardShot>)? = null,
    onListShotTakes: ((shotId: String) -> List<Any>)? = null,
    onRestoreShotTake: (suspend (shotId: String, takePath: String) -> Result<StoryboardShot>)? = null,
    onPreviewCompiledPrompt: (suspend (projectId: String, shotId: String) -> Result<CompiledPromptPreview>)? = null,
    onAnalyzeNovelFidelity: (suspend (episodeId: String) -> Result<NovelFidelityReport>)? = null,
    onUpdateEpisodeStoryMemory: (suspend (episodeId: String, summary: String) -> Result<Episode>)? = null,
    onBatchDeleteEpisodes: (suspend (projectId: String, episodeIds: List<String>) -> Result<Int>)? = null,
    onDeriveSceneVariant: (suspend (projectId: String, sceneId: String, variantLabel: String) -> Result<SceneAsset>)? = null,
    projectGlossary: ProjectGlossaryConfig? = null,
    onSaveProjectGlossary: (suspend (projectId: String, config: ProjectGlossaryConfig) -> Unit)? = null,
    onCalibrateShotDurations: (suspend (episodeId: String) -> Result<Int>)? = null,
    onExportAudiobook: (suspend (episodeId: String) -> Result<Pair<File, File>>)? = null,
    onExportWebVtt: (suspend (episodeId: String) -> Result<File>)? = null,
    onImportEditedSrt: (suspend (episodeId: String, srtContent: String) -> Result<Int>)? = null,
    onExportStoryboardHtml: (suspend (episodeId: String) -> Result<File>)? = null,
    onExportMultiChapterJianying: (suspend (projectId: String, episodeIds: List<String>) -> Result<File>)? = null,
    onGenerateCustomLongFilmCover: (suspend (projectId: String, customTitle: String, customSubtitle: String, badgeText: String) -> Result<File>)? = null,
    onBuildPublishMetadataKit: (suspend (projectId: String, episodeIds: List<String>) -> Result<String>)? = null,
    onRenderingActiveChanged: ((Boolean) -> Unit)? = null,
    episodeProgressById: Map<String, EpisodeShotProgressRow> = emptyMap(),
    onImportAudioFirstChapter: suspend (title: String, audioFile: File?, subtitleText: String?, subtitleFormat: String?) -> Result<Episode> = { _, _, _, _ -> Result.failure(UnsupportedOperationException("未配置有声书自动切镜")) },
    wave2Actions: ProjectStudioWave2Actions = ProjectStudioWave2Actions(),
    wave3Actions: ProjectStudioWave3Actions = ProjectStudioWave3Actions(),
    modifier: Modifier = Modifier,
    wave8Actions: StudioWave8Actions = StudioWave8Actions.noop(),
    projectRoutingConfig: ProjectModelRoutingConfig = ProjectModelRoutingConfig(projectId = ""),
    isRoutingCorrupted: Boolean = false,
    jumpToEpisodeAndShot: Pair<String, String>? = null,
    onConsumedJumpTarget: () -> Unit = {},
    onEnqueueBackgroundBatchAdapt: (suspend (projectId: String, episodeIds: List<String>, targetShotCount: Int) -> Unit)? = null,
    onAutoBindMissingCharacters: (() -> Unit)? = null,
    onRepairMissingDialogues: (() -> Unit)? = null,
    onImportStoryboardMarkdown: ((String) -> Unit)? = null,
    onMoveEpisode: ((fromIndex: Int, toIndex: Int) -> Unit)? = null,
    onOpenProducerDashboard: (() -> Unit)? = null,
    jumpToStudioTarget: Triple<Int, String?, String?>? = null,
    onConsumedStudioTarget: () -> Unit = {},
    onCreateShot: (suspend (StoryboardShot) -> Result<StoryboardShot>)? = null,
    onEstimateEpisodeWithOptions: (suspend (String, Boolean) -> ProductionCostEstimate)? = null,
    onEnqueueProductionWithOptions: (suspend (String, Boolean) -> String)? = null,
    onAutoLipSyncChange: ((Boolean) -> Unit)? = null,
    onSaveEditedShot: (suspend (StoryboardShot, StoryboardShot) -> Result<StoryboardShot>)? = null
) {
    val scope = rememberCoroutineScope()
    var selectedTab by rememberSaveable(project.id) { mutableIntStateOf(2) }
    val tabs = listOf("剧本拆解", "角色场景", "漫画分格", "漫画导出")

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
    var pendingHighlightShotId by remember { mutableStateOf<String?>(null) }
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
            onBack = onBack,
            onGoToModelHub = onGoToModelHub,
            onDismissBanner = { session.statusBanner = null },
            onSelectTab = { selectedTab = it }
        )

        when (selectedTab) {
            0 -> ProjectStudioScriptTabHost(
                project = project,
                episodes = episodes,
                onGenerateScript = onGenerateScript,
                onSpeakDialogue = onSpeakDialogue,
                onGenerateNextEpisode = onGenerateNextEpisode,
                onApplyLiveActionPreset = onApplyLiveActionPreset,
                onImportNovelSplitEpisodes = onImportNovelSplitEpisodes,
                onImportNovelFile = onImportNovelFile,
                onUpdateProjectSettings = onUpdateProjectSettings,
                onAdaptChapterFaithfully = onAdaptChapterFaithfully,
                onBatchAdaptChaptersFaithfully = onBatchAdaptChaptersFaithfully,
                onUpdateEpisodeNovelSource = onUpdateEpisodeNovelSource,
                onEnqueueAutoProduceProject = onEnqueueAutoProduceProject,
                bookRemainingCost = bookRemainingCost,
                projectActualCostCny = projectActualCostCny,
                longFormReadinessItems = longFormReadinessItems,
                onSplitEpisodeInHalf = onSplitEpisodeInHalf,
                onMergeEpisodeWithNext = onMergeEpisodeWithNext,
                onEnqueueAutoProduceProjectWithBudget = onEnqueueAutoProduceProjectWithBudget,
                onAnalyzeNovelFidelity = onAnalyzeNovelFidelity,
                onUpdateEpisodeStoryMemory = onUpdateEpisodeStoryMemory,
                onBatchDeleteEpisodes = onBatchDeleteEpisodes,
                projectGlossary = projectGlossary,
                onSaveProjectGlossary = onSaveProjectGlossary,
                episodeProgressById = episodeProgressById,
                onImportAudioFirstChapter = onImportAudioFirstChapter,
                wave2Actions = wave2Actions,
                wave3Actions = wave3Actions,
                scope = scope,
                session = session,
                selectedEpisodeId = selectedEpisodeId,
                selectEpisode = selectEpisode,
                onSelectTab = { selectedTab = it },
                onEnqueueBackgroundBatchAdapt = onEnqueueBackgroundBatchAdapt?.let { enqueue ->
                    { episodeIds, targetShotCount ->
                        enqueue(project.id, episodeIds, targetShotCount)
                    }
                },
                onAutoBindMissingCharacters = onAutoBindMissingCharacters,
                onRepairMissingDialogues = onRepairMissingDialogues,
                onImportStoryboardMarkdown = onImportStoryboardMarkdown,
                onMoveEpisode = onMoveEpisode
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
                onBindCharacterVoiceRef = onBindCharacterVoiceRef,
                onBatchGenerateCharactersAndScenes = onBatchGenerateCharactersAndScenes,
                onAuditionCharacterVoice = onAuditionCharacterVoice,
                onUpdateProjectSettings = onUpdateProjectSettings,
                onExtractStoryBible = onExtractStoryBible,
                onBatchGenerateVisualAssets = onBatchGenerateVisualAssets,
                onBindCharacterRefImage = onBindCharacterRefImage,
                onBindSceneRefImage = onBindSceneRefImage,
                onMergeCharacters = onMergeCharacters,
                onAutoAssignCharacterVoices = onAutoAssignCharacterVoices,
                characterAppearanceIndex = characterAppearanceIndex,
                unusedProjectAssets = unusedProjectAssets,
                onCleanupUnusedAssets = onCleanupUnusedAssets,
                onDeriveSceneVariant = onDeriveSceneVariant,
                wave2Actions = wave2Actions,
                wave3Actions = wave3Actions,
                scope = scope,
                session = session
            )
            2 -> ProjectStudioStoryboardTabHost(
                onAutoLipSyncChange = onAutoLipSyncChange,
                onSaveEditedShot = onSaveEditedShot,
                project = project,
                onCreateShot = onCreateShot,
                projectVideoOverride = projectRoutingConfig.videoProviderId.trim(),
                projectModelOverride = projectRoutingConfig.videoModelName.trim(),
                estimateConfigKey = remember(projectRoutingConfig, bookRemainingCost, lockedShotIds) { Any() },
                characters = characters,
                episodes = episodes,
                allShots = allShots,
                onSaveShot = onSaveShot,
                onDeleteShot = onDeleteShot,
                onGenerateShotVideo = onGenerateShotVideo,
                onBatchGenerateEpisode = onBatchGenerateEpisode,
                onSpeakDialogue = onSpeakDialogue,
                scenes = scenes,
                onGenerateKeyframe = onGenerateKeyframe,
                onExtractPrevTailFrame = onExtractPrevTailFrame,
                onGenerateShotAudio = onGenerateShotAudio,
                onApplyLipSync = onApplyLipSync,
                onUploadLocalImage = onUploadLocalImage,
                onEnqueueBackgroundBatch = onEnqueueBackgroundBatch,
                onReorderShot = onReorderShot,
                onEnqueueBackgroundProduction = onEnqueueBackgroundProduction,
                onEstimateEpisodeCost = onEstimateEpisodeCost,
                onEstimateEpisodeWithOptions = onEstimateEpisodeWithOptions,
                onEnqueueProductionWithOptions = onEnqueueProductionWithOptions,
                onRetryFailedShots = onRetryFailedShots,
                onInsertStoryboardShot = onInsertStoryboardShot,
                onUpdateShotAssetBindings = onUpdateShotAssetBindings,
                lockedShotIds = lockedShotIds,
                onToggleShotLocked = onToggleShotLocked,
                onDuplicateShot = onDuplicateShot,
                onBindLocalShotVideo = onBindLocalShotVideo,
                onApplyPrevShotLastFrame = onApplyPrevShotLastFrame,
                onListShotTakes = onListShotTakes,
                onRestoreShotTake = onRestoreShotTake,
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
                onExportStoryboardMarkdown = onExportStoryboardMarkdown,
                onExportProjectBackup = onExportProjectBackup,
                onOpenComicStudio = onBack,
                onStatusMessage = { session.statusBanner = it }
            )
        }
    }

    ProjectStudioPreviewOverlay(
        project = project,
        selectedEpisodeId = selectedEpisodeId,
        scope = scope,
        session = session,
        episodeState = episodeState,
        onAddShotReviewNote = wave2Actions.onAddShotReviewNote,
        onAddShotReviewNoteWithTimestamp = wave2Actions.onAddShotReviewNoteWithTimestamp,
        onExtractShotFrameAtMs = wave2Actions.onExtractShotFrameAtMs
    )
}

@Composable
private fun ProjectStudioComicExportTab(
    project: DramaProject,
    selectedEpisodeId: String,
    episodes: List<Episode>,
    onExportStoryboardMarkdown: (suspend (projectId: String, episodeId: String?) -> Result<File>)?,
    onExportProjectBackup: (suspend (projectId: String) -> Result<ProjectBackupSummary>)?,
    onOpenComicStudio: () -> Unit,
    onStatusMessage: (String) -> Unit
) {
    val scope = rememberCoroutineScope()
    var isExportingMarkdown by remember { mutableStateOf(false) }
    var isExportingBackup by remember { mutableStateOf(false) }
    var lastMarkdownPath by remember { mutableStateOf<String?>(null) }
    var lastBackupSummary by remember { mutableStateOf<ProjectBackupSummary?>(null) }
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
                text = "当前版本专注 AI 漫画创作。如需排版条漫/页漫、生成漫画分格图或导出 PDF / CBZ 漫画包，请返回工作台打开「AI 漫画工坊」。",
                color = HuangguoColors.TextSecondary,
                fontSize = 12.sp,
                lineHeight = 18.sp
            )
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
                text = "分镜脚本 Markdown 导出",
                color = HuangguoColors.TextPrimary,
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = currentEp?.let { "当前章节：第${it.episodeNumber}章 ${it.title}" } ?: "导出全书分镜脚本",
                color = HuangguoColors.TextMuted,
                fontSize = 12.sp
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = {
                        val exporter = onExportStoryboardMarkdown
                        if (exporter == null) {
                            onStatusMessage("当前环境暂未接入分镜 Markdown 导出服务")
                        } else if (!isExportingMarkdown) {
                            scope.launch {
                                isExportingMarkdown = true
                                try {
                                    exporter(project.id, currentEp?.id).fold(
                                        onSuccess = { file ->
                                            lastMarkdownPath = file.absolutePath
                                            onStatusMessage("已导出分镜 Markdown：${file.name}")
                                        },
                                        onFailure = { err ->
                                            onStatusMessage("导出分镜 Markdown 失败：${err.message ?: "未知错误"}")
                                        }
                                    )
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: Exception) {
                                    onStatusMessage("导出分镜 Markdown 失败：${e.message ?: "未知错误"}")
                                } finally {
                                    isExportingMarkdown = false
                                }
                            }
                        }
                    },
                    enabled = !isExportingMarkdown,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Text(
                        text = if (isExportingMarkdown) "导出中..." else "导出当前章 Markdown",
                        fontSize = 12.sp,
                        color = HuangguoColors.TextPrimary
                    )
                }
                OutlinedButton(
                    onClick = {
                        val exporter = onExportStoryboardMarkdown
                        if (exporter == null) {
                            onStatusMessage("当前环境暂未接入分镜 Markdown 导出服务")
                        } else if (!isExportingMarkdown) {
                            scope.launch {
                                isExportingMarkdown = true
                                try {
                                    exporter(project.id, null).fold(
                                        onSuccess = { file ->
                                            lastMarkdownPath = file.absolutePath
                                            onStatusMessage("已导出全书分镜 Markdown：${file.name}")
                                        },
                                        onFailure = { err ->
                                            onStatusMessage("导出全书分镜 Markdown 失败：${err.message ?: "未知错误"}")
                                        }
                                    )
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: Exception) {
                                    onStatusMessage("导出全书分镜 Markdown 失败：${e.message ?: "未知错误"}")
                                } finally {
                                    isExportingMarkdown = false
                                }
                            }
                        }
                    },
                    enabled = !isExportingMarkdown,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Text(
                        text = if (isExportingMarkdown) "导出中..." else "导出全书 Markdown",
                        fontSize = 12.sp,
                        color = HuangguoColors.TextPrimary
                    )
                }
            }
            lastMarkdownPath?.let { path ->
                Text(
                    text = "最近导出：$path",
                    color = HuangguoColors.EmeraldDone,
                    fontSize = 11.sp
                )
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
                text = "导出包含剧本、角色设定、场景资产与分镜数据的完整 JSON 备份包。",
                color = HuangguoColors.TextMuted,
                fontSize = 12.sp
            )
            OutlinedButton(
                onClick = {
                    val exporter = onExportProjectBackup
                    if (exporter == null) {
                        onStatusMessage("当前环境暂未接入项目备份导出服务")
                    } else if (!isExportingBackup) {
                        scope.launch {
                            isExportingBackup = true
                            try {
                                exporter(project.id).fold(
                                    onSuccess = { summary ->
                                        lastBackupSummary = summary
                                        onStatusMessage("项目备份已导出：${summary.backupFile.name}")
                                    },
                                    onFailure = { err ->
                                        onStatusMessage("项目备份导出失败：${err.message ?: "未知错误"}")
                                    }
                                )
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                onStatusMessage("项目备份导出失败：${e.message ?: "未知错误"}")
                            } finally {
                                isExportingBackup = false
                            }
                        }
                    }
                },
                enabled = !isExportingBackup,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = if (isExportingBackup) "备份导出中..." else "导出项目 JSON 备份",
                    fontSize = 12.sp,
                    color = HuangguoColors.MangoGold,
                    fontWeight = FontWeight.SemiBold
                )
            }
            lastBackupSummary?.let { summary ->
                Text(
                    text = "最近备份：${summary.backupFile.absolutePath}",
                    color = HuangguoColors.EmeraldDone,
                    fontSize = 11.sp
                )
            }
        }
        Spacer(modifier = Modifier.height(16.dp))
    }
}
