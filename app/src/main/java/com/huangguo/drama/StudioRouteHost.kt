package com.huangguo.drama

import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.huangguo.drama.data.DramaRepository
import com.huangguo.drama.data.EpisodeFinishingOptions
import com.huangguo.drama.data.ProjectModelRoutingConfig
import com.huangguo.drama.data.ShotReviewNote
import com.huangguo.drama.data.StoryboardUndoRedoManager
import com.huangguo.drama.data.autoBindMissingCharactersFromFidelity
import com.huangguo.drama.data.importStoryboardScriptMarkdown
import com.huangguo.drama.data.moveEpisode
import com.huangguo.drama.data.projectModelRoutingStore
import com.huangguo.drama.data.remote.BudgetLedgerCoordinator
import com.huangguo.drama.data.repairEpisodeFidelityDialogues
import com.huangguo.drama.data.resolveBestCoverBackdrop
import com.huangguo.drama.data.storyBibleCoverage
import com.huangguo.drama.data.updateEpisodeTransitions
import com.huangguo.drama.domain.hasPendingRemoteTask
import com.huangguo.drama.domain.model.ImageModelConfig
import com.huangguo.drama.domain.model.LlmModelConfig
import com.huangguo.drama.domain.model.ShotStatus
import com.huangguo.drama.domain.model.VideoModelConfig
import com.huangguo.drama.media.CoverAspectPreset
import com.huangguo.drama.media.DramaCoverPosterGenerator
import com.huangguo.drama.media.PublishPlatformPreset
import com.huangguo.drama.media.SubtitleBurnInConfig
import com.huangguo.drama.media.TransitionDurationPreset
import com.huangguo.drama.media.WatermarkConfig
import com.huangguo.drama.ui.theme.HuangguoColors
import com.huangguo.drama.ui.workbench.ProjectStudioScreen
import com.huangguo.drama.ui.workbench.Wave8StudioModalHost
import com.huangguo.drama.ui.workbench.buildStudioWave8Actions
import com.huangguo.drama.work.BackgroundWorkPolicy
import com.huangguo.drama.work.BatchGenerationScheduler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun StudioRouteContent(
    projectId: String,
    repository: DramaRepository,
    context: Context,
    scope: CoroutineScope,
    videoConfigs: List<VideoModelConfig>,
    backgroundPolicy: BackgroundWorkPolicy,
    undoRedoManager: StoryboardUndoRedoManager,
    availableStyleTemplates: List<Pair<String, String>>,
    selectedPublishPlatform: PublishPlatformPreset,
    onSelectPublishPlatform: (PublishPlatformPreset) -> Unit,
    onTemplateRefresh: () -> Unit,
    onBack: () -> Unit,
    onSpeakDialogue: (String) -> Unit,
    onGoToModelHub: () -> Unit,
    onOpenTheater: (String) -> Unit,
    onRenderingActiveChanged: (Boolean) -> Unit,
    onPreviewNarratorVoice: (String, String) -> Unit = { text, _ -> onSpeakDialogue(text) }
) {
    fun launchEdit(action: suspend () -> Unit) {
        scope.launch {
            runCatchingCancellable { action() }.onFailure { error ->
                Toast.makeText(context, error.message ?: "更改未保存，请重试", Toast.LENGTH_LONG).show()
            }
        }
    }
    val project by repository.observeProject(projectId).collectAsState(initial = null)
    val chars by repository.observeCharacters(projectId).collectAsState(initial = emptyList())
    val scenes by repository.observeScenes(projectId).collectAsState(initial = emptyList())
    val takes by repository.observeProjectTakes(projectId).collectAsState(initial = emptyList())
    val eps by repository.observeEpisodes(projectId).collectAsState(initial = emptyList())
    val shots by repository.observeProjectShots(projectId).collectAsState(initial = emptyList())
    var autoLipSync by rememberSaveable(projectId) { mutableStateOf(false) }
    var bibleCoverage by remember(projectId) { mutableStateOf<String?>(null) }
    bibleCoverage?.let { coverage ->
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { bibleCoverage = null },
            containerColor = HuangguoColors.SurfaceCard,
            title = { Text("原著设定提取范围", color = HuangguoColors.TextPrimary) },
            text = { Text(coverage, Modifier.verticalScroll(rememberScrollState()), color = HuangguoColors.TextSecondary) },
            confirmButton = { TextButton(onClick = { bibleCoverage = null }) { Text("知道了") } }
        )
    }
    var showWave8GlobalSearch by remember(projectId) { mutableStateOf(false) }
    var wave8RewriteShotId by remember(projectId) { mutableStateOf<String?>(null) }
    var showWave8ModelRouting by remember(projectId) { mutableStateOf(false) }
    var wave8JumpTarget by remember(projectId) { mutableStateOf<Pair<String, String>?>(null) }
    var wave8ProjectRouting by remember(projectId) {
        mutableStateOf(ProjectModelRoutingConfig(projectId = projectId))
    }
    var routingHealthError by remember(projectId) { mutableStateOf<String?>(null) }
    var reviewNotesByShotId by remember(projectId) {
        mutableStateOf<Map<String, List<ShotReviewNote>>>(emptyMap())
    }
    val studioLlmConfig by repository.llmConfigFlow.collectAsState(initial = LlmModelConfig())
    val studioImageConfig by repository.imageConfigFlow.collectAsState(initial = ImageModelConfig())
    var initialEpisodeId by remember(projectId) { mutableStateOf<String?>(null) }

    LaunchedEffect(projectId) {
        if (projectId.isNotBlank()) {
            routingHealthError = null
            val loadedRoutingResult = withContext(Dispatchers.IO) {
                runCatchingCancellable {
                    repository.projectModelRoutingStore(context.filesDir).getEffectiveRouting(projectId)
                }
            }
            val loadedEpisodeId = withContext(Dispatchers.IO) {
                runCatchingCancellable {
                    repository.getLastActiveEpisodeId(projectId)
                }.getOrNull()
            }
            wave8ProjectRouting = loadedRoutingResult.getOrElse {
                ProjectModelRoutingConfig(projectId = projectId)
            }
            loadedRoutingResult.exceptionOrNull()?.let { err ->
                val message = err.message ?: "项目模型路由文件已损坏，请修复或清除覆盖"
                routingHealthError = message
                Toast.makeText(context, message, Toast.LENGTH_LONG).show()
            }
            initialEpisodeId = loadedEpisodeId
        } else {
            routingHealthError = null
            wave8ProjectRouting = ProjectModelRoutingConfig(projectId = projectId)
            initialEpisodeId = null
        }
    }

    DisposableEffect(projectId) {
        onDispose { onRenderingActiveChanged(false) }
    }

    val ledgerVersion by BudgetLedgerCoordinator.ledgerChanges.collectAsState()
    val dashboard = rememberProducerDashboardState(projectId, repository, eps, shots, chars, ledgerVersion)

    LaunchedEffect(projectId, showWave8GlobalSearch) {
        if (projectId.isNotBlank()) {
            reviewNotesByShotId = runCatchingCancellable {
                withContext(Dispatchers.IO) { repository.getShotReviewNotesForProject(projectId).groupBy { it.shotId } }
            }.getOrElse { emptyMap() }
        }
    }

    val status = rememberStudioProjectStatus(
        projectId, repository, project, eps, shots, chars, scenes, wave8ProjectRouting,
        videoConfigs, studioImageConfig, studioLlmConfig, autoLipSync, ledgerVersion
    )

    val activeProj = project
    if (activeProj != null) {
        val episodeState = rememberStudioEpisodeState(projectId, repository)
        val activeStudioEpisodeId = resolveActiveEpisodeIdForUndo(
            episodeState.selectedId.ifBlank { initialEpisodeId.orEmpty() }, eps
        )
        var finishingSubtitleConfig by remember(projectId) { mutableStateOf(SubtitleBurnInConfig()) }
        var finishingTransitionPreset by remember(projectId) { mutableStateOf(TransitionDurationPreset.STANDARD) }
        var finishingWatermarkConfig by remember(projectId) { mutableStateOf(WatermarkConfig()) }
        fun finishingOptions() = EpisodeFinishingOptions(finishingSubtitleConfig, finishingTransitionPreset, finishingWatermarkConfig)
        var finishingCoverAspect by remember(projectId) {
            mutableStateOf(CoverAspectPreset.fromRatio(activeProj.aspectRatio))
        }
        val episodeProgressById by repository
            .observeProjectEpisodeProgress(activeProj.id)
            .collectAsState(initial = emptyMap())
        val assetPreview = status.unusedProjectAssets
        ProjectStudioScreen(
            autoLipSync = autoLipSync,
            onAutoLipSyncChange = { autoLipSync = it },
            project = activeProj,
            characters = chars,
            episodes = eps,
            allShots = shots,
            videoConfigs = videoConfigs,
            onBack = onBack,
            onGenerateScript = { premise, epCount, shotsPerEp ->
                repository.generateScriptAndStoryboard(projectId, premise, epCount, shotsPerEp)
            },
            onSaveCharacter = { ch -> launchEdit { repository.saveCharacter(ch) } },
            onDeleteCharacter = { chId -> launchEdit { repository.deleteCharacter(chId) } },
            onCreateShot = { draft ->
                runCatchingCancellable {
                    val (before, created, after) = repository.captureShotEdit(draft.episodeId) {
                        repository.createStoryboardShot(draft).getOrThrow()
                    }
                    undoRedoManager.recordEdit(draft.episodeId, "新增分镜 #${created.shotIndex}", before, after)
                    episodeState.undoVersion++
                    created
                }
            },
            onSaveEditedShot = { base, edited ->
                runCatchingCancellable {
                    val (before, saved, after) = repository.captureShotEdit(base.episodeId) {
                        repository.saveDialogEdit(base, edited)
                    }
                    if (before != after) {
                        undoRedoManager.recordEdit(base.episodeId, "编辑分镜 #${saved.shotIndex}", before, after)
                        episodeState.undoVersion++
                    }
                    saved
                }
            },
            onSaveShot = { shot ->
                launchEdit {
                    val epId = shot.episodeId
                    require(epId.isNotBlank()) { "章节不存在" }
                    val (beforeShots, savedShot, afterShots) = repository.captureShotEdit(epId) {
                        repository.saveShotEditableFields(shot)
                    }
                    checkNotNull(savedShot) { "分镜已删除或归属已变更" }
                    if (beforeShots != afterShots) {
                        undoRedoManager.recordEdit(
                            episodeId = epId,
                            label = "编辑分镜 #${savedShot.shotIndex}",
                            beforeShots = beforeShots,
                            afterShots = afterShots
                        )
                        episodeState.undoVersion++
                    }
                }
            },
            onDeleteShot = { shotId ->
                val target = shots.firstOrNull { it.id == shotId }
                launchEdit {
                    repository.deleteShot(shotId)
                    if (target != null && target.episodeId.isNotBlank()) {
                        // Deletion removes Takes and local media; it cannot be safely
                        // represented by the in-memory storyboard snapshot history.
                        undoRedoManager.clearEpisode(target.episodeId)
                        episodeState.undoVersion++
                    }
                }
            },
            onGenerateShotVideo = { shotId ->
                val target = shots.firstOrNull { it.id == shotId }
                if (target == null) Result.failure(IllegalStateException("分镜已删除"))
                else repository.generateShotVideo(
                    shotId, forceNewSubmit = target.status == ShotStatus.COMPLETED && !target.hasPendingRemoteTask(),
                    expected = target
                )
            },
            onBatchGenerateEpisode = { epId -> repository.generateAllShotsInEpisode(epId) },
            onAssembleEpisode = { epId, burnSubtitles, bgmFile, onProgress ->
                repository.assembleEpisodeVideo(
                    episodeId = epId,
                    finishing = finishingOptions(),
                    exportToGallery = true,
                    burnSubtitles = burnSubtitles,
                    bgmFile = bgmFile,
                    watermarkText = finishingWatermarkConfig.text.trim(),
                    onProgress = onProgress
                )
            },
            onPublishToTheater = { epId ->
                repository.publishEpisodeToTheater(projectId, epId).map { }
            },
            onSpeakDialogue = onSpeakDialogue,
            onGoToModelHub = onGoToModelHub,
            onOpenTheater = { onOpenTheater(activeStudioEpisodeId) },
            scenes = scenes,
            takes = takes,
            onSaveScene = { sc -> launchEdit { repository.saveScene(sc) } },
            onDeleteScene = { scId -> launchEdit { repository.deleteScene(scId) } },
            onGenerateKeyframe = { shotId -> repository.generateShotKeyframe(shotId) },
            onExtractPrevTailFrame = { shotId -> repository.extractPreviousTailFrameToShot(shotId) },
            onGenerateShotAudio = { shotId -> repository.generateShotAudio(shotId) },
            onApplyLipSync = { shotId -> repository.applyLipSyncToShot(shotId) },
            onUploadLocalImage = { file -> repository.uploadLocalImageToHost(file) },
            onAutoProduceEpisode = { epId, onProg ->
                repository.produceEpisodeAuto(episodeId = epId, onProgress = onProg)
            },
            onSelectShotTake = { shotId, take -> launchEdit { repository.selectShotTake(shotId, take) } },
            onEnqueueBackgroundBatch = { epId ->
                BatchGenerationScheduler.enqueueEpisode(context, epId, policy = backgroundPolicy)
            },
            onExportJianyingDraft = { epId -> repository.exportJianyingDraft(epId) },
            onGenerateCharacterPortrait = { charId -> repository.generateCharacterPortrait(charId) },
            onGenerateSceneConceptArt = { sceneId -> repository.generateSceneConceptArt(sceneId) },
            onExportEpisodeSrt = { epId -> repository.exportEpisodeSrt(epId) },
            onAutoProduceEpisodeWithOptions = { epId, enableAutoLipSync, onProg ->
                repository.produceEpisodeAuto(
                    episodeId = epId,
                    enableAutoLipSync = enableAutoLipSync,
                    onProgress = onProg
                )
            },
            onAssembleEpisodeWithBgmVolume = { epId, burnSubtitles, bgmFile, bgmVolume, onProgress ->
                repository.assembleEpisodeVideo(
                    episodeId = epId,
                    finishing = finishingOptions(),
                    exportToGallery = true,
                    burnSubtitles = burnSubtitles,
                    bgmFile = bgmFile,
                    bgmVolume = bgmVolume,
                    watermarkText = finishingWatermarkConfig.text.trim(),
                    onProgress = onProgress
                )
            },
            onAssembleEpisodeWithOptions = { epId, burnSubtitles, bgmFile, bgmVolume, includeCliffhangerEndCard, filmColorGrade ->
                repository.assembleEpisodeVideo(
                    episodeId = epId,
                    finishing = finishingOptions(),
                    exportToGallery = true,
                    burnSubtitles = burnSubtitles,
                    bgmFile = bgmFile,
                    bgmVolume = bgmVolume,
                    includeCliffhangerEndCard = includeCliffhangerEndCard,
                    filmColorGrade = filmColorGrade,
                    watermarkText = finishingWatermarkConfig.text.trim()
                )
            },
            onReorderShot = { epId, shotId, moveUp ->
                repository.reorderShot(epId, shotId, moveUp) { step ->
                    undoRedoManager.recordEdit(step)
                    episodeState.undoVersion++
                }
            },
            onGenerateBuiltInBgm = { epId, preset ->
                repository.generateBuiltInBgm(epId, preset)
            },
            onUpdateCharacterOutfitState = { charId, outfitState ->
                repository.updateCharacterOutfitState(projectId, charId, outfitState)
            },
            onBindCharacterVoiceRef = { charId, audioFile ->
                repository.bindCharacterVoiceReference(projectId, charId, audioFile)
            },
            onUpdateShotSfxTransition = { shotId, sfxCue, transitionType ->
                repository.updateShotSfxAndTransition(shotId, sfxCue, transitionType)
            },
            onGenerateCoverPoster = { epId ->
                repository.generateEpisodeCoverPoster(epId)
            },
            onExportJianyingZip = { epId, bgmFile ->
                repository.exportJianyingDraftZip(epId, bgmFile)
            },
            onUpdateShotTimeline = { shotId, trimStartMs, trimEndMs, audioOffsetMs ->
                repository.updateShotTimeline(shotId, trimStartMs, trimEndMs, audioOffsetMs)
            },
            onUpdateEpisodeSubtitleStyle = { epId, styleId ->
                repository.updateEpisodeSubtitleStyle(epId, styleId)
            },
            onUpdateEpisodeBgmPath = { epId, bgmPath ->
                checkNotNull(repository.updateEpisodeBgmPath(epId, bgmPath)) { "剧集不存在，无法保存配乐" }
            },
            onLoadEpisodeBgmPath = { epId -> repository.getEpisodeBgmPath(epId) },
            onGenerateNextEpisode = { projId ->
                repository.generateNextEpisode(projId)
            },
            onInspectExportedEpisode = { epId ->
                repository.inspectExportedEpisode(epId)
            },
            onApplyLiveActionPreset = { projId ->
                repository.applyLiveActionStylePreset(projId)
            },
            onBatchGenerateCharactersAndScenes = { projId ->
                repository.generateAllProjectCharacterPortraitsAndScenes(projId)
            },
            onAutoProduceAllEpisodes = { projId, burnSubtitles, enableAutoLipSync, onProg ->
                repository.autoProduceAllEpisodes(
                    projectId = projId,
                    burnSubtitles = burnSubtitles,
                    enableAutoLipSync = enableAutoLipSync,
                    onProgress = onProg
                )
            },
            onAuditionCharacterVoice = { charId, sampleLine ->
                repository.auditionCharacterVoice(charId, sampleLine)
            },
            onImportNovelSplitEpisodes = { projId, novelText, episodeCount ->
                repository.importNovelAndSplitEpisodes(projId, novelText, episodeCount)
            },
            onUpdateShotLastFrame = { shotId, lastFrameUrl ->
                repository.updateShotLastFrame(shotId, lastFrameUrl)
            },
            onEnqueueProductionWithOptions = { epId, lipSync ->
                BatchGenerationScheduler.enqueueAutoProduceEpisode(
                    context = context,
                    episodeId = epId,
                    enableAutoLipSync = lipSync,
                    policy = backgroundPolicy
                )
            },
            onEstimateEpisodeWithOptions = { epId, lipSync ->
                withContext(Dispatchers.IO) { repository.estimateEpisodeProductionCost(epId, lipSync) }
            },
            onExportProjectBackup = { projId ->
                repository.exportProjectBackupJson(projId)
            },
            onRetryFailedShots = { epId ->
                repository.retryFailedShotsInEpisode(epId)
            },
            onImportNovelFile = { projId, file ->
                repository.importNovelFile(projId, file).map { book ->
                    "已导入《${book.bookTitle}》共 ${book.chapters.size} 章（${book.totalWordCount} 字）"
                }
            },
            onUpdateProjectSettings = { projId, aspectRatio, narratorVoiceId, storyBibleNotes ->
                launchEdit {
                    repository.updateProjectProductionSettings(
                        projId,
                        aspectRatio,
                        narratorVoiceId,
                        storyBibleNotes
                    )
                }
            },
            onAdaptChapterFaithfully = { epId, targetShotCount ->
                repository.adaptImportedChapterFaithfully(epId, targetShotCount)
            },
            onExtractStoryBible = { projId ->
                repository.extractStoryBibleFromNovel(projId).onSuccess {
                    bibleCoverage = runCatchingCancellable { withContext(Dispatchers.IO) { repository.storyBibleCoverage(projId) } }
                        .getOrDefault("设定覆盖范围暂不可用，请检查已提取章节")
                }
            },
            onMergeChaptersToLongFilm = { projId, episodeIds ->
                repository.mergeChaptersToLongFilm(projId, episodeIds)
            },
            onCleanupProjectCache = { projId ->
                repository.cleanupCompletedEpisodeTempCache(projId)
            },
            onBatchAdaptChaptersFaithfully = { projId, episodeIds, targetShotCount ->
                repository.batchAdaptChaptersFaithfully(
                    projectId = projId,
                    episodeIds = episodeIds,
                    targetShotCount = targetShotCount
                )
            },
            onBuildLongFilmChapters = { projId, episodeIds ->
                repository.buildLongFilmChapterTimestamps(projId, episodeIds)
            },
            onBatchGenerateVisualAssets = { projId ->
                repository.batchGenerateProjectVisualAssets(
                    projectId = projId
                )
            },
            onUpdateEpisodeNovelSource = { epId, title, sourceNovelText ->
                repository.updateEpisodeNovelSource(
                    episodeId = epId,
                    title = title,
                    sourceNovelText = sourceNovelText
                )
            },
            onBindCharacterRefImage = { charId, localImageFile ->
                repository.bindCharacterReferenceImage(
                    projectId = projectId,
                    characterId = charId,
                    localImageFile = localImageFile
                )
            },
            onBindSceneRefImage = { sceneId, localImageFile ->
                repository.bindSceneReferenceImage(
                    projectId = projectId,
                    sceneId = sceneId,
                    localImageFile = localImageFile
                )
            },
            onInsertStoryboardShot = { epId, afterShotNumber, narration, dialogue, visualPrompt ->
                repository.insertStoryboardShot(
                    episodeId = epId,
                    afterShotNumber = afterShotNumber,
                    narration = narration,
                    dialogue = dialogue,
                    visualPrompt = visualPrompt
                )
            },
            onUpdateShotAssetBindings = { shotId, characterIds, sceneId ->
                repository.updateShotAssetBindings(
                    shotId = shotId,
                    characterIds = characterIds,
                    sceneId = sceneId
                )
            },
            onExportStoryboardMarkdown = { projId, epId ->
                repository.exportStoryboardScriptMarkdown(
                    projectId = projId,
                    episodeId = epId
                )
            },
            onExportLongFilmToGallery = { videoPath, displayTitle ->
                repository.exportLongFilmToGallery(
                    videoPath = videoPath,
                    displayTitle = displayTitle
                )
            },
            onEnqueueAutoProduceProject = { projId, episodeIds ->
                repository.enqueueAutoProduceProjectWork(
                    projectId = projId,
                    episodeIds = episodeIds,
                    enableLipSync = autoLipSync,
                    policy = backgroundPolicy
                )
            },
            onPreviewNarratorVoice = onPreviewNarratorVoice,
            onAssembleEpisodeFull = { epId, burnSubtitles, bgmFile, bgmVolume, includeCliffhangerEndCard, includeChapterTitleCard, filmColorGrade, onProgress ->
                repository.assembleEpisodeVideo(
                    episodeId = epId,
                    finishing = finishingOptions(),
                    exportToGallery = true,
                    burnSubtitles = burnSubtitles,
                    bgmFile = bgmFile,
                    bgmVolume = bgmVolume,
                    includeCliffhangerEndCard = includeCliffhangerEndCard,
                    filmColorGrade = filmColorGrade,
                    includeChapterTitleCard = includeChapterTitleCard,
                    watermarkText = finishingWatermarkConfig.text.trim(),
                    onProgress = onProgress
                )
            },
            bookRemainingCost = status.bookRemainingCost,
            projectActualCostCny = status.projectActualCostCny,
            longFormReadinessItems = status.longFormReadinessItems,
            lockedShotIds = status.lockedShotIds,
            onToggleShotLocked = { shotId ->
                val locked = repository.toggleShotLocked(shotId)
                status.lockedShotIds = repository.getLockedShotIds()
                locked
            },
            onSplitEpisodeInHalf = { epId ->
                repository.splitEpisodeInHalf(epId).onSuccess { episodeState.undoVersion++ }
            },
            onMergeEpisodeWithNext = { epId ->
                repository.mergeEpisodeWithNext(epId).onSuccess { episodeState.undoVersion++ }
            },
            onMergeCharacters = { projId, sourceCharacterId, targetCharacterId ->
                repository.mergeCharacters(
                    projectId = projId,
                    sourceCharacterId = sourceCharacterId,
                    targetCharacterId = targetCharacterId
                )
            },
            onAutoAssignCharacterVoices = { projId ->
                repository.autoAssignCharacterVoices(projId)
            },
            onEnqueueAutoProduceProjectWithBudget = { projId, episodeIds, maxBudgetCny ->
                repository.enqueueAutoProduceProjectWork(
                    projectId = projId,
                    episodeIds = episodeIds,
                    enableLipSync = autoLipSync,
                    maxBudgetCny = maxBudgetCny,
                    policy = backgroundPolicy
                )
            },
            onExportPortableZip = { projId ->
                repository.exportPortableProjectZip(projId)
            },
            initialEpisodeId = initialEpisodeId,
            activeEpisodeId = activeStudioEpisodeId,
            onActiveEpisodeChanged = { episodeState.select(activeStudioEpisodeId, it) },
            availableDiskSpaceBytes = status.availableDiskSpaceBytes,
            characterAppearanceIndex = status.characterAppearanceIndex,
            unusedProjectAssets = assetPreview,
            onCleanupUnusedAssets = { projId ->
                if (assetPreview == null) Result.failure(IllegalStateException("请先刷新待清理资产"))
                else repository.cleanupUnusedProjectAssets(projId, assetPreview).also {
                    status.unusedProjectAssets = runCatchingCancellable {
                        repository.findUnusedProjectAssets(projId)
                    }.getOrNull()
                }
            },
            onDuplicateShot = { shotId ->
                repository.duplicateStoryboardShot(shotId) { step ->
                    undoRedoManager.recordEdit(step)
                    episodeState.undoVersion++
                }
            },
            onBindLocalShotVideo = { shotId, videoFile ->
                repository.bindLocalShotVideo(shotId, videoFile)
            },
            onApplyPrevShotLastFrame = { shotId ->
                repository.applyPreviousShotLastFrameAsStartFrame(shotId)
            },
            onListShotTakes = { shotId ->
                repository.listShotTakes(shotId)
            },
            onRestoreShotTake = { shotId, takePath ->
                repository.restoreShotTake(shotId, takePath)
            },
            onPreviewCompiledPrompt = { projId, shotId ->
                repository.previewCompiledShotPrompt(projId, shotId)
            },
            onAnalyzeNovelFidelity = { epId ->
                repository.analyzeEpisodeNovelFidelity(epId)
            },
            onUpdateEpisodeStoryMemory = { epId, summary ->
                repository.updateEpisodeStoryMemory(epId, summary)
            },
            onBatchDeleteEpisodes = { projId, episodeIds ->
                repository.batchDeleteEpisodes(projId, episodeIds)
            },
            onDeriveSceneVariant = { projId, sceneId, variantLabel ->
                repository.deriveSceneVariant(projId, sceneId, variantLabel)
            },
            projectGlossary = status.projectGlossary,
            onSaveProjectGlossary = { projId, config ->
                repository.saveProjectGlossary(projId, config)
                status.projectGlossary = runCatchingCancellable {
                    withContext(Dispatchers.IO) { repository.getProjectGlossary(projId) }
                }.getOrNull()
            },
            onInspectAudioVideoSync = { epId ->
                repository.inspectAudioVideoDurationSync(epId)
            },
            onCalibrateShotDurations = { epId ->
                repository.calibrateShotDurationsToAudio(epId)
            },
            onExportAudiobook = { epId ->
                repository.exportEpisodeAudiobook(epId)
            },
            onExportWebVtt = { epId ->
                repository.exportEpisodeWebVtt(epId)
            },
            onImportEditedSrt = { epId, srtContent ->
                repository.importEditedSrtToEpisode(epId, srtContent)
            },
            onExportStoryboardHtml = { epId ->
                repository.exportStoryboardHtml(epId)
            },
            onExportMultiChapterJianying = { projId, episodeIds ->
                repository.exportMultiChapterJianyingDraft(projId, episodeIds)
            },
            onGenerateCustomLongFilmCover = { projId, customTitle, customSubtitle, badgeText ->
                repository.generateCustomLongFilmCover(projId, customTitle, customSubtitle, badgeText)
            },
            onBuildPublishMetadataKit = { projId, episodeIds ->
                repository.buildPublishMetadataKit(projId, episodeIds)
            },
            onAssembleEpisodePro = { epId, burnSubtitles, bgmFile, bgmVolume, includeCliffhangerEndCard, includeChapterTitleCard, filmColorGrade, watermarkText, qualityPreset, onProgress ->
                repository.assembleEpisodeVideo(
                    episodeId = epId,
                    finishing = finishingOptions(),
                    exportToGallery = true,
                    burnSubtitles = burnSubtitles,
                    bgmFile = bgmFile,
                    bgmVolume = bgmVolume,
                    includeCliffhangerEndCard = includeCliffhangerEndCard,
                    filmColorGrade = filmColorGrade,
                    includeChapterTitleCard = includeChapterTitleCard,
                    watermarkText = watermarkText.trim().ifBlank { finishingWatermarkConfig.text.trim() },
                    qualityPreset = qualityPreset,
                    onProgress = onProgress
                )
            },
            onRenderingActiveChanged = onRenderingActiveChanged,
            episodeProgressById = episodeProgressById,
            onImportAudioFirstChapter = { title, audioFile, subtitleText, subtitleFormat ->
                repository.importAudioFirstChapter(
                    projectId = activeProj.id,
                    title = title,
                    audioFile = audioFile,
                    subtitleText = subtitleText,
                    subtitleFormat = subtitleFormat
                )
            },
            onAssembleEpisodeWithCache = { epId, burnSubtitles, bgmFile, bgmVolume, includeCliffhangerEndCard, includeChapterTitleCard, filmColorGrade, watermarkText, qualityPreset, reuseCachedIfUnchanged, onProgress ->
                repository.assembleEpisodeVideo(
                    episodeId = epId,
                    finishing = finishingOptions(),
                    exportToGallery = true,
                    burnSubtitles = burnSubtitles,
                    bgmFile = bgmFile,
                    bgmVolume = bgmVolume,
                    includeCliffhangerEndCard = includeCliffhangerEndCard,
                    filmColorGrade = filmColorGrade,
                    includeChapterTitleCard = includeChapterTitleCard,
                    watermarkText = watermarkText.trim().ifBlank { finishingWatermarkConfig.text.trim() },
                    qualityPreset = qualityPreset,
                    onProgress = onProgress,
                    reuseCachedIfUnchanged = reuseCachedIfUnchanged
                )
            },
            wave2Actions = remember(repository) { buildStudioWave2Actions(repository) },
            wave3Actions = studioProductionActions(
                projectId, repository, context, eps, chars, shots, undoRedoManager,
                episodeState, activeStudioEpisodeId, availableStyleTemplates, selectedPublishPlatform,
                finishingCoverAspect, onSelectPublishPlatform, onTemplateRefresh, finishingSubtitleConfig
            ),
            wave8Actions = buildStudioWave8Actions(
                context = context,
                repo = repository,
                allShotsProvider = { shots },
                onOpenGlobalSearch = { showWave8GlobalSearch = true },
                onOpenSingleShotRewrite = { shotId -> wave8RewriteShotId = shotId },
                onOpenProjectModelRouting = { showWave8ModelRouting = true },
                backgroundPolicy = backgroundPolicy
            ),
            projectRoutingConfig = wave8ProjectRouting,
            isRoutingCorrupted = routingHealthError != null,
            jumpToEpisodeAndShot = wave8JumpTarget,
            onConsumedJumpTarget = { wave8JumpTarget = null },
            onEnqueueBackgroundBatchAdapt = { projId, episodeIds, targetShotCount ->
                repository.enqueueBatchAdaptChaptersWork(
                    projectId = projId,
                    episodeIds = episodeIds,
                    targetShotCount = targetShotCount,
                    policy = backgroundPolicy
                )
            },
            onUpdateEpisodeDefaultTransition = { epId, transitionType ->
                repository.updateEpisodeTransitions(projectId, epId, transitionType)
            },
            onGenerateCoverPosterWithAspect = { epId, preset ->
                finishingCoverAspect = preset
                runCatchingCancellable {
                    withContext(Dispatchers.IO) {
                        val targetEp = eps.firstOrNull { it.id == epId } ?: error("剧集不存在")
                        val epShots = shots.filter { it.episodeId == epId }.sortedBy { it.shotIndex }
                        val backdrop = repository.resolveBestCoverBackdrop(epShots, chars, scenes)
                        val exportsDir = repository.exportsDir
                        if (!exportsDir.exists()) exportsDir.mkdirs()
                        val outFile = com.huangguo.drama.data.episodeCoverFile(exportsDir, activeProj.id, targetEp.id, preset.ratio)
                        DramaCoverPosterGenerator.generateCoverPoster(
                            project = activeProj,
                            episode = targetEp,
                            outputFile = outFile,
                            backdropImageFile = backdrop,
                            width = preset.width,
                            height = preset.height,
                            aspectRatio = preset.ratio
                        )
                    }
                }
            },
            onFinishingConfigChanged = { burnInConfig, transitionPreset, watermarkConfig, coverAspect ->
                finishingSubtitleConfig = burnInConfig.normalized()
                finishingTransitionPreset = transitionPreset
                finishingWatermarkConfig = watermarkConfig
                finishingCoverAspect = coverAspect
            },
            onAutoBindMissingCharacters = {
                val targetEpId = resolveActiveEpisodeIdForUndo(activeStudioEpisodeId, eps)
                if (targetEpId.isNotBlank()) {
                    scope.launch {
                        repository.autoBindMissingCharactersFromFidelity(targetEpId)
                            .onSuccess { count ->
                                val msg = if (count > 0) {
                                    "已自动补绑 $count 个分镜的漏绑角色"
                                } else {
                                    "当前章节暂无可自动补绑的漏绑角色"
                                }
                                Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                            }
                            .onFailure { err ->
                                Toast.makeText(
                                    context,
                                    "自动补绑角色失败：${err.message ?: "未知错误"}",
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                    }
                }
            },
            onRepairMissingDialogues = {
                val targetEpId = resolveActiveEpisodeIdForUndo(activeStudioEpisodeId, eps)
                if (targetEpId.isNotBlank()) {
                    scope.launch {
                        repository.repairEpisodeFidelityDialogues(targetEpId)
                            .onSuccess { count ->
                                val msg = if (count > 0) {
                                    "已自动修复 $count 处缺失原著对白"
                                } else {
                                    "当前章节无需修复原著对白"
                                }
                                Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                            }
                            .onFailure { err ->
                                Toast.makeText(
                                    context,
                                    "修复缺失对白失败：${err.message ?: "未知错误"}",
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                    }
                }
            },
            onImportStoryboardMarkdown = { markdown ->
                val targetEpId = resolveActiveEpisodeIdForUndo(activeStudioEpisodeId, eps)
                if (targetEpId.isNotBlank()) {
                    scope.launch {
                        repository.importStoryboardScriptMarkdown(projectId, targetEpId, markdown)
                            .onSuccess { preview ->
                                val msg = "已回导分镜脚本：更新 ${preview.updatedCount} 镜，新增 ${preview.addedCount} 镜" +
                                    if (preview.skippedLockedCount > 0) "（跳过锁定 ${preview.skippedLockedCount} 镜）" else ""
                                Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                            }
                            .onFailure { err ->
                                Toast.makeText(
                                    context,
                                    "回导分镜脚本失败：${err.message ?: "未知错误"}",
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                    }
                }
            },
            onMoveEpisode = { fromIndex, toIndex ->
                scope.launch {
                    repository.moveEpisode(projectId, fromIndex, toIndex)
                        .onFailure { err ->
                            Toast.makeText(
                                context,
                                "调整章节顺序失败：${err.message ?: "未知错误"}",
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                }
            },
            onOpenProducerDashboard = { dashboard.visible = true },
            jumpToStudioTarget = dashboard.jumpTarget,
            onConsumedStudioTarget = { dashboard.jumpTarget = null }
        )
        Wave8StudioModalHost(
            context = context,
            repo = repository,
            scope = scope,
            project = activeProj,
            episodes = eps,
            allShots = shots,
            characters = chars,
            scenes = scenes,
            llmConfig = studioLlmConfig,
            globalDefaultVideoProviderId = videoConfigs.firstOrNull { it.enabled }?.providerType?.id.orEmpty(),
            globalDefaultImageModel = studioImageConfig.modelName,
            showGlobalSearch = showWave8GlobalSearch,
            onDismissGlobalSearch = { showWave8GlobalSearch = false },
            onJumpToEpisodeShot = { epId, shotId -> wave8JumpTarget = epId to shotId },
            rewriteTargetShotId = wave8RewriteShotId,
            onDismissSingleShotRewrite = { wave8RewriteShotId = null },
            showModelRouting = showWave8ModelRouting,
            projectRoutingConfig = wave8ProjectRouting,
            routingCorruptionNotice = routingHealthError,
            onProjectRoutingUpdated = { updated ->
                routingHealthError = null
                wave8ProjectRouting = updated
            },
            onDismissModelRouting = { showWave8ModelRouting = false },
            reviewNotesByShotId = reviewNotesByShotId,
            onMessage = { msg -> Toast.makeText(context, msg, Toast.LENGTH_SHORT).show() }
        )
        ProducerDashboardDialog(dashboard)
    } else {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(HuangguoColors.ObsidianBg),
            contentAlignment = Alignment.Center
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    text = resolveStudioEmptyStateMessage(projectId),
                    color = HuangguoColors.TextSecondary,
                    fontSize = 14.sp
                )
                Spacer(modifier = Modifier.height(12.dp))
                TextButton(onClick = onBack) {
                    Text("返回工作台", color = HuangguoColors.MangoGold, fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

internal fun resolveStudioEmptyStateMessage(projectId: String): String =
    if (projectId.isBlank()) "项目参数缺失" else "正在加载项目或项目不存在"
