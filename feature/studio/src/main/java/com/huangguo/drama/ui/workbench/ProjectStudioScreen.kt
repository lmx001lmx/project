package com.huangguo.drama.ui.workbench

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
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
import com.huangguo.drama.data.AudioVideoSyncIssue
import com.huangguo.drama.data.CompiledPromptPreview
import com.huangguo.drama.data.ProjectBackupSummary
import com.huangguo.drama.data.ProjectGlossaryConfig
import com.huangguo.drama.data.ProjectModelRoutingConfig
import com.huangguo.drama.data.ShotTakeRecord
import com.huangguo.drama.data.UnusedProjectAssets
import com.huangguo.drama.data.local.EpisodeShotProgressRow
import com.huangguo.drama.data.remote.AutoProductionProgress
import com.huangguo.drama.data.remote.AutoProductionSummary
import com.huangguo.drama.data.remote.MultiEpisodeProductionReport
import com.huangguo.drama.data.remote.PreflightCheckItem
import com.huangguo.drama.data.remote.ScriptGenerationOutput
import com.huangguo.drama.domain.NovelFidelityReport
import com.huangguo.drama.domain.ProductionCostEstimate
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.SceneAsset
import com.huangguo.drama.domain.model.ShotTake
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.domain.model.VideoModelConfig
import com.huangguo.drama.media.BgmMoodPreset
import com.huangguo.drama.media.CoverAspectPreset
import com.huangguo.drama.media.EpisodeQaReport
import com.huangguo.drama.media.ExportQualityPreset
import com.huangguo.drama.media.FilmColorGrade
import com.huangguo.drama.media.ReframeMode
import com.huangguo.drama.media.SubtitleBurnInConfig
import com.huangguo.drama.media.TransitionDurationPreset
import com.huangguo.drama.media.WatermarkConfig
import com.huangguo.drama.ui.theme.HuangguoColors
import java.io.File
import kotlinx.coroutines.launch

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
    onEnqueueBackgroundBatch: suspend (String) -> Unit = {},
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
    onGenerateCoverPoster: suspend (episodeId: String) -> Result<File> = { Result.failure(UnsupportedOperationException("未配置封面海报生成")) },
    onExportJianyingZip: suspend (episodeId: String, bgmFile: File?) -> Result<File> = { _, _ -> Result.failure(UnsupportedOperationException("未配置剪映草稿打包")) },
    onUpdateShotTimeline: suspend (shotId: String, trimStartMs: Long, trimEndMs: Long, audioOffsetMs: Long) -> Unit = { _, _, _, _ -> },
    onUpdateEpisodeSubtitleStyle: suspend (episodeId: String, subtitleStyleId: String) -> Unit = { _, _ -> },
    onUpdateEpisodeBgmPath: suspend (episodeId: String, bgmPath: String) -> Unit = { _, _ -> },
    onLoadEpisodeBgmPath: suspend (episodeId: String) -> String = { "" },
    onGenerateNextEpisode: suspend (projectId: String) -> Result<Episode> = { Result.failure(UnsupportedOperationException("未配置连续剧续写")) },
    onInspectExportedEpisode: suspend (episodeId: String) -> Result<EpisodeQaReport> = { Result.failure(UnsupportedOperationException("未配置成片质检")) },
    onApplyLiveActionPreset: suspend (projectId: String) -> Unit = {},
    onBatchGenerateCharactersAndScenes: suspend (projectId: String) -> Result<Pair<Int, Int>> = { Result.failure(UnsupportedOperationException("未配置批量定妆生图")) },
    onAutoProduceAllEpisodes: suspend (projectId: String, burnSubtitles: Boolean, enableAutoLipSync: Boolean, onProgress: (AutoProductionProgress) -> Unit) -> Result<MultiEpisodeProductionReport> = { _, _, _, _ -> Result.failure(UnsupportedOperationException("未配置全剧多集连产")) },
    onAuditionCharacterVoice: suspend (characterId: String, sampleLine: String) -> Result<File> = { _, _ -> Result.failure(UnsupportedOperationException("未配置声纹试听")) },
    onImportNovelSplitEpisodes: suspend (projectId: String, novelText: String, episodeCount: Int) -> Result<List<Episode>> = { _, _, _ -> Result.failure(UnsupportedOperationException("未配置小说拆集")) },
    onUpdateShotLastFrame: suspend (shotId: String, lastFrameUrl: String) -> Unit = { _, _ -> },
    onEnqueueBackgroundProduction: suspend (episodeId: String) -> String = { "" },
    onEstimateEpisodeCost: (suspend (episodeId: String) -> ProductionCostEstimate)? = null,
    onExportProjectBackup: (suspend (projectId: String) -> Result<ProjectBackupSummary>)? = null,
    onRetryFailedShots: (suspend (episodeId: String) -> Result<Int>)? = null,
    onImportNovelFile: (suspend (projectId: String, file: File) -> Result<String>)? = null,
    onUpdateProjectSettings: ((projectId: String, aspectRatio: String, narratorVoiceId: String, storyBibleNotes: String) -> Unit)? = null,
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
    onEnqueueAutoProduceProject: (suspend (projectId: String, episodeIds: List<String>) -> Unit)? = null,
    onPreviewNarratorVoice: ((sampleText: String, voiceId: String) -> Unit)? = null,
    onAssembleEpisodeFull: (suspend (episodeId: String, burnSubtitles: Boolean, bgmFile: File?, bgmVolume: Float, includeCliffhangerEndCard: Boolean, includeChapterTitleCard: Boolean, filmColorGrade: FilmColorGrade, onProgress: (Int) -> Unit) -> Result<String>)? = null,
    bookRemainingCost: ProductionCostEstimate? = null,
    projectActualCostCny: Double? = null,
    longFormReadinessItems: List<PreflightCheckItem> = emptyList(),
    lockedShotIds: Set<String> = emptySet(),
    onToggleShotLocked: (suspend (shotId: String) -> Boolean)? = null,
    onSplitEpisodeInHalf: (suspend (episodeId: String) -> Result<Pair<Episode, Episode>>)? = null,
    onMergeEpisodeWithNext: (suspend (episodeId: String) -> Result<Episode>)? = null,
    onMergeCharacters: (suspend (projectId: String, sourceCharacterId: String, targetCharacterId: String) -> Result<CharacterAsset>)? = null,
    onAutoAssignCharacterVoices: (suspend (projectId: String) -> Result<Int>)? = null,
    onEnqueueAutoProduceProjectWithBudget: (suspend (projectId: String, episodeIds: List<String>, maxBudgetCny: Double) -> Unit)? = null,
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
    onListShotTakes: ((shotId: String) -> List<ShotTakeRecord>)? = null,
    onRestoreShotTake: (suspend (shotId: String, takePath: String) -> Result<StoryboardShot>)? = null,
    onPreviewCompiledPrompt: (suspend (projectId: String, shotId: String) -> Result<CompiledPromptPreview>)? = null,
    onAnalyzeNovelFidelity: (suspend (episodeId: String) -> Result<NovelFidelityReport>)? = null,
    onUpdateEpisodeStoryMemory: (suspend (episodeId: String, summary: String) -> Result<Episode>)? = null,
    onBatchDeleteEpisodes: (suspend (projectId: String, episodeIds: List<String>) -> Result<Int>)? = null,
    onDeriveSceneVariant: (suspend (projectId: String, sceneId: String, variantLabel: String) -> Result<SceneAsset>)? = null,
    projectGlossary: ProjectGlossaryConfig? = null,
    onSaveProjectGlossary: (suspend (projectId: String, config: ProjectGlossaryConfig) -> Unit)? = null,
    onInspectAudioVideoSync: (suspend (episodeId: String) -> List<AudioVideoSyncIssue>)? = null,
    onCalibrateShotDurations: (suspend (episodeId: String) -> Result<Int>)? = null,
    onExportAudiobook: (suspend (episodeId: String) -> Result<Pair<File, File>>)? = null,
    onExportWebVtt: (suspend (episodeId: String) -> Result<File>)? = null,
    onImportEditedSrt: (suspend (episodeId: String, srtContent: String) -> Result<Int>)? = null,
    onExportStoryboardHtml: (suspend (episodeId: String) -> Result<File>)? = null,
    onExportMultiChapterJianying: (suspend (projectId: String, episodeIds: List<String>) -> Result<File>)? = null,
    onGenerateCustomLongFilmCover: (suspend (projectId: String, customTitle: String, customSubtitle: String, badgeText: String) -> Result<File>)? = null,
    onBuildPublishMetadataKit: (suspend (projectId: String, episodeIds: List<String>) -> Result<String>)? = null,
    onAssembleEpisodePro: (suspend (episodeId: String, burnSubtitles: Boolean, bgmFile: File?, bgmVolume: Float, includeCliffhangerEndCard: Boolean, includeChapterTitleCard: Boolean, filmColorGrade: FilmColorGrade, watermarkText: String, qualityPreset: ExportQualityPreset, onProgress: (Int) -> Unit) -> Result<String>)? = null,
    onRenderingActiveChanged: ((Boolean) -> Unit)? = null,
    episodeProgressById: Map<String, EpisodeShotProgressRow> = emptyMap(),
    onImportAudioFirstChapter: suspend (title: String, audioFile: File?, subtitleText: String?, subtitleFormat: String?) -> Result<Episode> = { _, _, _, _ -> Result.failure(UnsupportedOperationException("未配置有声书自动切镜")) },
    onAssembleEpisodeWithCache: (suspend (episodeId: String, burnSubtitles: Boolean, bgmFile: File?, bgmVolume: Float, includeCliffhangerEndCard: Boolean, includeChapterTitleCard: Boolean, filmColorGrade: FilmColorGrade, watermarkText: String, qualityPreset: ExportQualityPreset, reuseCachedIfUnchanged: Boolean, onProgress: (Int) -> Unit) -> Result<String>)? = null,
    wave2Actions: ProjectStudioWave2Actions = ProjectStudioWave2Actions(),
    wave3Actions: ProjectStudioWave3Actions = ProjectStudioWave3Actions(),
    modifier: Modifier = Modifier,
    wave8Actions: StudioWave8Actions = StudioWave8Actions.noop(),
    projectRoutingConfig: ProjectModelRoutingConfig = ProjectModelRoutingConfig(projectId = ""),
    isRoutingCorrupted: Boolean = false,
    jumpToEpisodeAndShot: Pair<String, String>? = null,
    onConsumedJumpTarget: () -> Unit = {},
    onEnqueueBackgroundBatchAdapt: (suspend (projectId: String, episodeIds: List<String>, targetShotCount: Int) -> Unit)? = null,
    onUpdateEpisodeDefaultTransition: (suspend (episodeId: String, transitionType: String) -> Unit)? = null,
    onGenerateCoverPosterWithAspect: (suspend (episodeId: String, preset: CoverAspectPreset) -> Result<File>)? = null,
    onFinishingConfigChanged: ((subtitleBurnInConfig: SubtitleBurnInConfig, transitionDurationPreset: TransitionDurationPreset, watermarkConfig: WatermarkConfig, coverAspectPreset: CoverAspectPreset) -> Unit)? = null,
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
    autoLipSync: Boolean = false,
    onAutoLipSyncChange: ((Boolean) -> Unit)? = null,
    onSaveEditedShot: (suspend (StoryboardShot, StoryboardShot) -> Result<StoryboardShot>)? = null
) {
    val scope = rememberCoroutineScope()
    var selectedTab by rememberSaveable(project.id) { mutableIntStateOf(2) }
    val tabs = listOf("剧本拆解", "角色场景", "分镜出片", "合成发布")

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
    var assembleFinishingState by rememberAssembleFinishingState(project, selectedEpisodeId, episodes)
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
                onPreviewNarratorVoice = onPreviewNarratorVoice,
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
                autoLipSync = autoLipSync,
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
                videoConfigs = videoConfigs,
                onSaveShot = onSaveShot,
                onDeleteShot = onDeleteShot,
                onGenerateShotVideo = onGenerateShotVideo,
                onBatchGenerateEpisode = onBatchGenerateEpisode,
                onSpeakDialogue = onSpeakDialogue,
                scenes = scenes,
                takes = takes,
                onGenerateKeyframe = onGenerateKeyframe,
                onExtractPrevTailFrame = onExtractPrevTailFrame,
                onGenerateShotAudio = onGenerateShotAudio,
                onApplyLipSync = onApplyLipSync,
                onUploadLocalImage = onUploadLocalImage,
                onAutoProduceEpisode = onAutoProduceEpisode,
                onSelectShotTake = onSelectShotTake,
                onEnqueueBackgroundBatch = onEnqueueBackgroundBatch,
                onAutoProduceEpisodeWithOptions = onAutoProduceEpisodeWithOptions,
                onReorderShot = onReorderShot,
                onUpdateShotSfxTransition = onUpdateShotSfxTransition,
                onUpdateShotTimeline = onUpdateShotTimeline,
                onAutoProduceAllEpisodes = onAutoProduceAllEpisodes,
                onUpdateShotLastFrame = onUpdateShotLastFrame,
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
            3 -> ProjectStudioAssembleTabHost(
                project = project,
                characters = characters,
                episodes = episodes,
                allShots = allShots,
                onAssembleEpisode = onAssembleEpisode,
                onPublishToTheater = onPublishToTheater,
                onOpenTheater = onOpenTheater,
                onExportJianyingDraft = onExportJianyingDraft,
                onExportEpisodeSrt = onExportEpisodeSrt,
                onAssembleEpisodeWithBgmVolume = onAssembleEpisodeWithBgmVolume,
                onAssembleEpisodeWithOptions = onAssembleEpisodeWithOptions,
                onReorderShot = onReorderShot,
                onGenerateBuiltInBgm = onGenerateBuiltInBgm,
                onGenerateCoverPoster = onGenerateCoverPoster,
                onExportJianyingZip = onExportJianyingZip,
                onUpdateShotTimeline = onUpdateShotTimeline,
                onUpdateEpisodeSubtitleStyle = onUpdateEpisodeSubtitleStyle,
                onUpdateEpisodeBgmPath = onUpdateEpisodeBgmPath,
                onLoadEpisodeBgmPath = onLoadEpisodeBgmPath,
                onInspectExportedEpisode = onInspectExportedEpisode,
                onExportProjectBackup = onExportProjectBackup,
                onMergeChaptersToLongFilm = onMergeChaptersToLongFilm,
                onCleanupProjectCache = onCleanupProjectCache,
                onBuildLongFilmChapters = onBuildLongFilmChapters,
                onExportStoryboardMarkdown = onExportStoryboardMarkdown,
                onExportLongFilmToGallery = onExportLongFilmToGallery,
                onAssembleEpisodeFull = onAssembleEpisodeFull,
                lockedShotIds = lockedShotIds,
                onExportPortableZip = onExportPortableZip,
                onInspectAudioVideoSync = onInspectAudioVideoSync,
                onCalibrateShotDurations = onCalibrateShotDurations,
                onExportAudiobook = onExportAudiobook,
                onExportWebVtt = onExportWebVtt,
                onImportEditedSrt = onImportEditedSrt,
                onExportStoryboardHtml = onExportStoryboardHtml,
                onExportMultiChapterJianying = onExportMultiChapterJianying,
                onGenerateCustomLongFilmCover = onGenerateCustomLongFilmCover,
                onBuildPublishMetadataKit = onBuildPublishMetadataKit,
                onAssembleEpisodePro = onAssembleEpisodePro,
                onRenderingActiveChanged = onRenderingActiveChanged,
                episodeProgressById = episodeProgressById,
                onAssembleEpisodeWithCache = onAssembleEpisodeWithCache,
                wave2Actions = wave2Actions,
                wave3Actions = wave3Actions,
                scope = scope,
                session = session,
                episodeState = episodeState,
                selectedEpisodeId = selectedEpisodeId,
                selectEpisode = selectEpisode,
                onReframeEpisodeVideo = { targetAspect ->
                    scope.launch {
                        val (w, h) = if (targetAspect == "9:16") 720 to 1280 else 1280 to 720
                        wave8Actions.onReframeEpisodeVideo(selectedEpisodeId, w, h, ReframeMode.CENTER_CROP, 0f)
                            .onSuccess {
                                session.lastWave8ExportFile = it
                                session.lastWave8ExportLabel = "${targetAspect} 重构图成片"
                                session.statusBanner = "已生成 ${targetAspect} 重构图成片：${it.name}"
                            }
                            .onFailure { session.statusBanner = "重构图导出失败：${it.message ?: "未知错误"}" }
                    }
                },
                onReframeEpisodeVideoWithMode = { targetAspect, mode ->
                    scope.launch {
                        val (w, h) = if (targetAspect == "9:16") 720 to 1280 else 1280 to 720
                        wave8Actions.onReframeEpisodeVideo(selectedEpisodeId, w, h, mode, 0f)
                            .onSuccess {
                                session.lastWave8ExportFile = it
                                session.lastWave8ExportLabel = "${targetAspect} 重构图成片"
                                session.statusBanner = "已生成 ${targetAspect} 重构图成片：${it.name}"
                            }
                            .onFailure { session.statusBanner = "重构图导出失败：${it.message ?: "未知错误"}" }
                    }
                },
                onExportFcpXmlPackageZip = {
                    scope.launch {
                        wave8Actions.onExportFcpXmlZip(selectedEpisodeId)
                            .onSuccess {
                                session.lastWave8ExportFile = it
                                session.lastWave8ExportLabel = "FCPXML 自包含素材包"
                                session.statusBanner = "已导出 FCPXML 自包含素材包：${it.name}"
                            }
                            .onFailure { session.statusBanner = "导出 FCPXML 自包含包失败：${it.message ?: "未知错误"}" }
                    }
                },
                onRenderEpisode = wave8Actions.onRenderEpisode,
                onQueueEpisodeRender = { epId, burnSubtitles, options ->
                    scope.enqueueStudioWork(session) {
                        val workName = wave8Actions.onQueueEpisodeRender?.invoke(epId, burnSubtitles, options)
                            ?: wave8Actions.onEnqueueBackgroundAssemble(epId, burnSubtitles)
                        if (workName.isNotBlank()) "已入队后台单集成片：$workName" else "未配置后台成片队列"
                    }
                },
                onEnqueueBackgroundMergeLongFilm = { selectedIds ->
                    val ids = selectedIds
                    if (ids.isEmpty()) {
                        session.statusBanner = "未勾选任何章节，未入队后台长片合集"
                    } else scope.enqueueStudioWork(session) {
                        val workName = wave8Actions.onEnqueueBackgroundMergeLongFilm(project.id, ids)
                        if (workName.isNotBlank()) {
                            "已入队后台长片合集（${ids.size} 章）：$workName"
                        } else {
                            "未配置后台长片合集队列"
                        }
                    }
                },
                onBatchAssembleAndArchiveEpisodes = { episodeIds ->
                    scope.launch {
                        wave8Actions.onBatchArchiveEpisodes(project.id, episodeIds, "mp4_dir")
                            .onSuccess {
                                if (it.isFile && it.length() > 0L && it.extension == "zip") {
                                    session.lastWave8ExportFile = it
                                    session.lastWave8ExportLabel = "多集批量归档包"
                                    session.statusBanner = "所选 ${episodeIds.size} 集归档完成：${it.absolutePath}"
                                } else session.statusBanner = "归档失败：未生成完整 ZIP"
                            }
                            .onFailure { session.statusBanner = "多集批量归档失败：${it.message ?: "未知错误"}" }
                    }
                },
                onUpdateEpisodeDefaultTransition = onUpdateEpisodeDefaultTransition ?: { epId, transitionType ->
                    allShots
                        .filter { it.episodeId == epId }
                        .forEach { shot ->
                            onUpdateShotSfxTransition(shot.id, shot.sfxCue, transitionType)
                        }
                },
                onGenerateCoverPosterWithAspect = onGenerateCoverPosterWithAspect,
                onFinishingConfigChanged = { burnInConfig, transitionPreset, watermarkConfig, coverAspect ->
                    session.lastFinishingSubtitleConfig = burnInConfig
                    session.lastFinishingTransitionPreset = transitionPreset
                    session.lastFinishingWatermarkConfig = watermarkConfig
                    session.lastFinishingCoverAspect = coverAspect
                    onFinishingConfigChanged?.invoke(
                        burnInConfig,
                        transitionPreset,
                        watermarkConfig,
                        coverAspect
                    )
                },
                finishingState = assembleFinishingState,
                onFinishingStateChange = { assembleFinishingState = it }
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
