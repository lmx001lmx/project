package com.huangguo.drama

import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.huangguo.drama.data.ProjectModelRoutingConfig
import com.huangguo.drama.data.ShotReviewNote
import com.huangguo.drama.data.projectModelRoutingStore
import com.huangguo.drama.ui.workbench.Wave8StudioModalHost
import com.huangguo.drama.ui.workbench.buildStudioWave8Actions
import com.huangguo.drama.data.DramaRepository
import com.huangguo.drama.data.ContinuityCategory
import com.huangguo.drama.data.ContinuityEntry
import com.huangguo.drama.data.ContinuityStateStore
import com.huangguo.drama.data.PresetCategory
import com.huangguo.drama.data.PromptPreset
import com.huangguo.drama.data.analyzeProjectCharacterRelations
import com.huangguo.drama.data.applyPromptPresetToEpisodeShots
import com.huangguo.drama.data.autoCastProjectVoices
import com.huangguo.drama.data.buildProjectProducerDashboard
import com.huangguo.drama.data.buildProjectPublishPackage
import com.huangguo.drama.domain.ProjectProducerDashboardReport
import com.huangguo.drama.ui.workbench.ProjectProducerDashboardSheet
import com.huangguo.drama.data.cleanupObsoleteShotTakes
import com.huangguo.drama.data.continuityStore
import com.huangguo.drama.data.exportEpisodeAssSubtitles
import com.huangguo.drama.data.exportEpisodeFcpXmlBundle
import com.huangguo.drama.data.exportProjectFcpXmlBundle
import com.huangguo.drama.data.exportEpisodeStoryboardPdfBundle
import com.huangguo.drama.data.listShotTakeCandidates
import com.huangguo.drama.data.presetStore
import com.huangguo.drama.data.selectShotFinalTake
import com.huangguo.drama.data.ProjectTemplateManager
import com.huangguo.drama.data.StoryboardUndoRedoManager
import com.huangguo.drama.data.UndoRedoState
import com.huangguo.drama.data.analyzeEpisodePacing
import com.huangguo.drama.data.applyProjectStyleTemplate
import com.huangguo.drama.data.autoOptimizeEpisodePacing
import com.huangguo.drama.data.autoSanitizeEpisodePrompts
import com.huangguo.drama.data.autoBindMissingCharactersFromFidelity
import com.huangguo.drama.data.exportCurrentProjectAsTemplate
import com.huangguo.drama.data.importStoryboardScriptMarkdown
import com.huangguo.drama.data.moveEpisode
import com.huangguo.drama.data.repairEpisodeFidelityDialogues
import com.huangguo.drama.data.resolveBestCoverBackdrop
import com.huangguo.drama.data.lintEpisodePrompts
import com.huangguo.drama.data.local.toEntity
import com.huangguo.drama.media.AssStyleConfig
import com.huangguo.drama.media.AssSubtitleExporter
import com.huangguo.drama.media.CoverAspectPreset
import com.huangguo.drama.media.DramaCoverPosterGenerator
import com.huangguo.drama.media.PublishPlatformPreset
import com.huangguo.drama.media.SubtitleBurnInConfig
import com.huangguo.drama.media.TransitionDurationPreset
import com.huangguo.drama.media.WatermarkConfig
import com.huangguo.drama.ui.workbench.ContinuityCategoryUi
import com.huangguo.drama.ui.workbench.ContinuityStateUiItem
import com.huangguo.drama.ui.workbench.ProjectStudioWave3Actions
import com.huangguo.drama.ui.workbench.PromptPresetUiItem
import kotlinx.coroutines.CancellationException
import com.huangguo.drama.data.ProjectGlossaryConfig
import com.huangguo.drama.data.UnusedProjectAssets
import com.huangguo.drama.data.remote.PreflightCheckItem
import com.huangguo.drama.domain.ProductionCostEstimate
import com.huangguo.drama.domain.model.ImageModelConfig
import com.huangguo.drama.domain.model.LlmModelConfig
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.domain.model.VideoModelConfig
import kotlinx.coroutines.CoroutineScope
import com.huangguo.drama.ui.theme.HuangguoColors
import com.huangguo.drama.ui.workbench.ProjectStudioScreen
import com.huangguo.drama.ui.workbench.ProjectStudioWave2Actions
import com.huangguo.drama.work.BackgroundWorkPolicy
import com.huangguo.drama.work.BatchGenerationScheduler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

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
    onOpenTheater: () -> Unit,
    onRenderingActiveChanged: (Boolean) -> Unit
) {
    val project by repository.observeProject(projectId).collectAsState(initial = null)
    val chars by repository.observeCharacters(projectId).collectAsState(initial = emptyList())
    val scenes by repository.observeScenes(projectId).collectAsState(initial = emptyList())
    val takes by repository.observeProjectTakes(projectId).collectAsState(initial = emptyList())
    val eps by repository.observeEpisodes(projectId).collectAsState(initial = emptyList())
    val shots by repository.observeProjectShots(projectId).collectAsState(initial = emptyList())
    var bookRemainingCost by remember(projectId) { mutableStateOf<ProductionCostEstimate?>(null) }
    var projectActualCostCny by remember(projectId) { mutableStateOf<Double?>(null) }
    var longFormReadinessItems by remember(projectId) { mutableStateOf<List<PreflightCheckItem>>(emptyList()) }
    var lockedShotIds by remember(projectId) { mutableStateOf<Set<String>>(emptySet()) }
    var availableDiskSpaceBytes by remember(projectId) { mutableLongStateOf(-1L) }
    var characterAppearanceIndex by remember(projectId) {
        mutableStateOf<Map<String, Pair<List<Int>, Int>>>(emptyMap())
    }
    var unusedProjectAssets by remember(projectId) { mutableStateOf<UnusedProjectAssets?>(null) }
    var projectGlossary by remember(projectId) { mutableStateOf<ProjectGlossaryConfig?>(null) }
    var showWave8GlobalSearch by remember(projectId) { mutableStateOf(false) }
    var wave8RewriteShotId by remember(projectId) { mutableStateOf<String?>(null) }
    var showWave8ModelRouting by remember(projectId) { mutableStateOf(false) }
    var wave8JumpTarget by remember(projectId) { mutableStateOf<Pair<String, String>?>(null) }
    var showProducerDashboard by remember(projectId) { mutableStateOf(false) }
    var producerDashboardReport by remember(projectId) { mutableStateOf<ProjectProducerDashboardReport?>(null) }
    var isProducerDashboardLoading by remember(projectId) { mutableStateOf(false) }
    var producerDashboardError by remember(projectId) { mutableStateOf<String?>(null) }
    var producerDashboardRefreshTick by remember(projectId) { mutableIntStateOf(0) }
    var producerJumpTarget by remember(projectId) { mutableStateOf<Triple<Int, String?, String?>?>(null) }
    var wave8ProjectRouting by remember(projectId) {
        mutableStateOf(ProjectModelRoutingConfig(projectId = projectId))
    }
    var reviewNotesByShotId by remember(projectId) {
        mutableStateOf<Map<String, List<ShotReviewNote>>>(emptyMap())
    }
    val studioLlmConfig by repository.llmConfigFlow.collectAsState(initial = LlmModelConfig())
    val studioImageConfig by repository.imageConfigFlow.collectAsState(initial = ImageModelConfig())
    var initialEpisodeId by remember(projectId) { mutableStateOf<String?>(null) }

    LaunchedEffect(projectId) {
        if (projectId.isNotBlank()) {
            val (loadedRouting, loadedEpisodeId) = withContext(Dispatchers.IO) {
                val routing = runCatchingCancellable {
                    repository.projectModelRoutingStore(context.filesDir).getEffectiveRouting(projectId)
                }.getOrElse { ProjectModelRoutingConfig(projectId = projectId) }
                val lastEpId = runCatchingCancellable {
                    repository.getLastActiveEpisodeId(projectId)
                }.getOrNull()
                routing to lastEpId
            }
            wave8ProjectRouting = loadedRouting
            initialEpisodeId = loadedEpisodeId
        } else {
            wave8ProjectRouting = ProjectModelRoutingConfig(projectId = projectId)
            initialEpisodeId = null
        }
    }

    DisposableEffect(projectId) {
        onDispose { onRenderingActiveChanged(false) }
    }

    LaunchedEffect(projectId, showProducerDashboard, producerDashboardRefreshTick) {
        if (showProducerDashboard && projectId.isNotBlank()) {
            isProducerDashboardLoading = true
            producerDashboardError = null
            try {
                producerDashboardReport = withContext(Dispatchers.IO) {
                    repository.buildProjectProducerDashboard(projectId)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                producerDashboardError = e.message ?: "加载制片人总览失败"
            } finally {
                isProducerDashboardLoading = false
            }
        }
    }

    LaunchedEffect(projectId, showWave8GlobalSearch, shots.size) {
        if (projectId.isNotBlank()) {
            reviewNotesByShotId = runCatchingCancellable {
                repository.getShotReviewNotesForProject(projectId).groupBy { it.shotId }
            }.getOrElse { emptyMap() }
        }
    }

    LaunchedEffect(projectId, eps.size, shots.size, chars.size, scenes.size) {
        if (projectId.isNotBlank()) {
            bookRemainingCost = runCatchingCancellable {
                repository.estimateBookRemainingCost(projectId)
            }.getOrNull()
            projectActualCostCny = runCatchingCancellable {
                repository.getProjectActualCostCny(projectId)
            }.getOrNull()
            longFormReadinessItems = runCatchingCancellable {
                repository.checkProjectLongFormReadiness(projectId)
            }.getOrElse { emptyList() }
            lockedShotIds = runCatchingCancellable {
                repository.getLockedShotIds()
            }.getOrElse { emptySet() }
            availableDiskSpaceBytes = runCatchingCancellable {
                repository.checkAvailableDiskSpaceBytes()
            }.getOrDefault(-1L)
            characterAppearanceIndex = runCatchingCancellable {
                repository.buildCharacterAppearanceIndex(projectId)
            }.getOrElse { emptyMap() }
            unusedProjectAssets = runCatchingCancellable {
                repository.findUnusedProjectAssets(projectId)
            }.getOrNull()
            projectGlossary = runCatchingCancellable {
                repository.getProjectGlossary(projectId)
            }.getOrNull()
        }
    }

    val activeProj = project
    if (activeProj != null) {
        var wave3RefreshTick by remember(projectId) { mutableIntStateOf(0) }
        var wave3ContinuityItems by remember(projectId) { mutableStateOf<List<ContinuityStateUiItem>>(emptyList()) }
        var wave3ContinuityWarningCount by remember(projectId) { mutableIntStateOf(0) }
        var wave3ContinuityWarningSummary by remember(projectId) { mutableStateOf("") }
        var wave3PromptPresets by remember(projectId) { mutableStateOf<List<PromptPresetUiItem>>(emptyList()) }
        var wave3CharAnalyticsSummary by remember(projectId) { mutableStateOf("") }
        var activeStudioEpisodeId by remember(projectId) { mutableStateOf(initialEpisodeId.orEmpty()) }
        LaunchedEffect(projectId, initialEpisodeId) {
            if (activeStudioEpisodeId.isBlank() && !initialEpisodeId.isNullOrBlank()) {
                activeStudioEpisodeId = initialEpisodeId.orEmpty()
            }
        }
        LaunchedEffect(projectId, eps) {
            if (eps.isNotEmpty() && activeStudioEpisodeId.isNotBlank() && eps.none { it.id == activeStudioEpisodeId }) {
                activeStudioEpisodeId = eps.first().id
            }
        }
        var finishingSubtitleConfig by remember(projectId) { mutableStateOf(SubtitleBurnInConfig()) }
        var finishingTransitionPreset by remember(projectId) { mutableStateOf(TransitionDurationPreset.STANDARD) }
        var finishingWatermarkConfig by remember(projectId) { mutableStateOf(WatermarkConfig()) }
        var finishingCoverAspect by remember(projectId) {
            mutableStateOf(CoverAspectPreset.fromRatio(activeProj.aspectRatio))
        }
        var undoStateVersion by remember(projectId) { mutableIntStateOf(0) }
        var wave5PromptLintSummary by remember(projectId) { mutableStateOf("") }
        var wave5PromptRiskyCount by remember(projectId) { mutableIntStateOf(0) }
        var wave5PromptHighRiskCount by remember(projectId) { mutableIntStateOf(0) }
        var wave5PacingScore by remember(projectId) { mutableStateOf<Int?>(null) }
        var wave5PacingSummary by remember(projectId) { mutableStateOf("") }
        val currentEpisodeIdForUndo = resolveActiveEpisodeIdForUndo(activeStudioEpisodeId, eps)
        val undoRedoState = remember(currentEpisodeIdForUndo, undoStateVersion) {
            if (currentEpisodeIdForUndo.isNotBlank()) {
                undoRedoManager.getState(currentEpisodeIdForUndo)
            } else {
                UndoRedoState()
            }
        }

        LaunchedEffect(projectId, eps.size, shots.size, chars.size, wave3RefreshTick) {
            val cStore = repository.continuityStore(File(context.filesDir, ContinuityStateStore.DEFAULT_SUBDIR))
            val epEntities = eps.sortedBy { it.episodeNumber }.map { it.toEntity() }
            val entries = cStore.listEntries(projectId)
            val warnings = cStore.detectContinuityWarnings(projectId, epEntities)
            wave3ContinuityWarningCount = warnings.size
            wave3ContinuityWarningSummary = warnings.firstOrNull()?.let { "${it.title}：${it.detail}" }.orEmpty()
            wave3ContinuityItems = entries.map { entry ->
                ContinuityStateUiItem(
                    id = entry.id,
                    category = mapContinuityCategoryToUi(entry.category),
                    subject = entry.subjectName,
                    description = entry.description,
                    startEpisodeIndex = entry.startEpisodeIndex,
                    endEpisodeIndex = entry.endEpisodeIndex,
                    isWarning = warnings.any { w -> w.detail.contains(entry.subjectName) },
                    warningMessage = warnings.firstOrNull { w -> w.detail.contains(entry.subjectName) }?.detail.orEmpty()
                )
            }
            val pStore = repository.presetStore(context.filesDir)
            wave3PromptPresets = pStore.listAllPresets().map { p ->
                PromptPresetUiItem(
                    id = p.id,
                    name = p.name,
                    category = p.category.label,
                    promptSnippet = p.promptSuffix,
                    cameraSpec = formatPromptPresetCameraSpec(p.lensSpec, p.lightingSpec),
                    isBuiltIn = p.isBuiltIn
                )
            }
            wave3CharAnalyticsSummary = runCatchingCancellable {
                repository.analyzeProjectCharacterRelations(projectId).summaryText
            }.getOrDefault("")
        }
        val episodeProgressById by repository
            .observeProjectEpisodeProgress(activeProj.id)
            .collectAsState(initial = emptyMap())
        ProjectStudioScreen(
            project = activeProj,
            characters = chars,
            episodes = eps,
            allShots = shots,
            videoConfigs = videoConfigs,
            onBack = onBack,
            onGenerateScript = { premise, epCount, shotsPerEp ->
                repository.generateScriptAndStoryboard(projectId, premise, epCount, shotsPerEp)
            },
            onSaveCharacter = { ch -> scope.launch { repository.saveCharacter(ch) } },
            onDeleteCharacter = { chId -> scope.launch { repository.deleteCharacter(chId) } },
            onSaveShot = { shot ->
                val epId = shot.episodeId
                val beforeShots = shots.filter { it.episodeId == epId }.sortedBy { it.shotIndex }
                val afterShots = beforeShots.map { if (it.id == shot.id) shot else it }
                if (epId.isNotBlank() && beforeShots.isNotEmpty() && beforeShots != afterShots) {
                    undoRedoManager.recordEdit(
                        episodeId = epId,
                        label = "编辑分镜 #${shot.shotIndex}",
                        beforeShots = beforeShots,
                        afterShots = afterShots
                    )
                    activeStudioEpisodeId = epId
                    undoStateVersion++
                }
                scope.launch { repository.saveShot(shot) }
            },
            onDeleteShot = { shotId ->
                val target = shots.firstOrNull { it.id == shotId }
                if (target != null) {
                    val epId = target.episodeId
                    val beforeShots = shots.filter { it.episodeId == epId }.sortedBy { it.shotIndex }
                    val afterShots = beforeShots.filterNot { it.id == shotId }
                    if (epId.isNotBlank() && beforeShots != afterShots) {
                        undoRedoManager.recordEdit(
                            episodeId = epId,
                            label = "删除分镜 #${target.shotIndex}",
                            beforeShots = beforeShots,
                            afterShots = afterShots
                        )
                        activeStudioEpisodeId = epId
                        undoStateVersion++
                    }
                }
                scope.launch { repository.deleteShot(shotId) }
            },
            onGenerateShotVideo = { shotId -> repository.generateShotVideo(shotId) },
            onBatchGenerateEpisode = { epId -> repository.generateAllShotsInEpisode(epId) },
            onAssembleEpisode = { epId, burnSubtitles, bgmFile, onProgress ->
                repository.assembleEpisodeVideo(
                    episodeId = epId,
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
            onOpenTheater = onOpenTheater,
            scenes = scenes,
            takes = takes,
            onSaveScene = { sc -> scope.launch { repository.saveScene(sc) } },
            onDeleteScene = { scId -> scope.launch { repository.deleteScene(scId) } },
            onGenerateKeyframe = { shotId -> repository.generateShotKeyframe(shotId) },
            onExtractPrevTailFrame = { shotId -> repository.extractPreviousTailFrameToShot(shotId) },
            onGenerateShotAudio = { shotId -> repository.generateShotAudio(shotId) },
            onApplyLipSync = { shotId -> repository.applyLipSyncToShot(shotId) },
            onUploadLocalImage = { file -> repository.uploadLocalImageToHost(file) },
            onAutoProduceEpisode = { epId, onProg ->
                repository.produceEpisodeAuto(episodeId = epId, onProgress = onProg)
            },
            onSelectShotTake = { shotId, take -> scope.launch { repository.selectShotTake(shotId, take) } },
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
                val beforeShots = shots.filter { it.episodeId == epId }.sortedBy { it.shotIndex }
                repository.reorderShot(epId, shotId, moveUp).also { res ->
                    if (res && beforeShots.isNotEmpty()) {
                        val afterShots = runCatchingCancellable { repository.observeEpisodeShots(epId).first().sortedBy { it.shotIndex } }.getOrElse { beforeShots }
                        if (beforeShots != afterShots) {
                            undoRedoManager.recordEdit(
                                episodeId = epId,
                                label = if (moveUp) "上移分镜" else "下移分镜",
                                beforeShots = beforeShots,
                                afterShots = afterShots
                            )
                            activeStudioEpisodeId = epId
                            undoStateVersion++
                        }
                    }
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
                repository.updateEpisodeBgmPath(epId, bgmPath)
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
            onEnqueueBackgroundProduction = { epId ->
                BatchGenerationScheduler.enqueueAutoProduceEpisode(
                    context = context,
                    episodeId = epId,
                    policy = backgroundPolicy
                )
            },
            onEstimateEpisodeCost = { epId ->
                repository.estimateEpisodeProductionCost(epId)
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
                scope.launch {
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
                repository.extractStoryBibleFromNovel(projId)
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
                    policy = backgroundPolicy
                )
            },
            onPreviewNarratorVoice = { sampleText, _ ->
                onSpeakDialogue(sampleText)
            },
            onAssembleEpisodeFull = { epId, burnSubtitles, bgmFile, bgmVolume, includeCliffhangerEndCard, includeChapterTitleCard, filmColorGrade, onProgress ->
                repository.assembleEpisodeVideo(
                    episodeId = epId,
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
            bookRemainingCost = bookRemainingCost,
            projectActualCostCny = projectActualCostCny,
            longFormReadinessItems = longFormReadinessItems,
            lockedShotIds = lockedShotIds,
            onToggleShotLocked = { shotId ->
                val locked = repository.toggleShotLocked(shotId)
                lockedShotIds = repository.getLockedShotIds()
                locked
            },
            onSplitEpisodeInHalf = { epId ->
                repository.splitEpisodeInHalf(epId)
            },
            onMergeEpisodeWithNext = { epId ->
                repository.mergeEpisodeWithNext(epId)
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
                    maxBudgetCny = maxBudgetCny,
                    policy = backgroundPolicy
                )
            },
            onExportPortableZip = { projId ->
                repository.exportPortableProjectZip(projId)
            },
            initialEpisodeId = initialEpisodeId,
            onActiveEpisodeChanged = { epId ->
                if (activeStudioEpisodeId != epId) {
                    activeStudioEpisodeId = epId
                    wave5PromptLintSummary = ""
                    wave5PromptRiskyCount = 0
                    wave5PromptHighRiskCount = 0
                    wave5PacingScore = null
                    wave5PacingSummary = ""
                }
                if (projectId.isNotBlank()) {
                    repository.saveLastActiveEpisodeId(projectId, epId)
                }
            },
            availableDiskSpaceBytes = availableDiskSpaceBytes,
            characterAppearanceIndex = characterAppearanceIndex,
            unusedProjectAssets = unusedProjectAssets,
            onCleanupUnusedAssets = { projId ->
                repository.cleanupUnusedProjectAssets(projId).also {
                    unusedProjectAssets = runCatchingCancellable {
                        repository.findUnusedProjectAssets(projId)
                    }.getOrNull()
                }
            },
            onDuplicateShot = { shotId ->
                val srcShot = shots.firstOrNull { it.id == shotId }
                val epId = srcShot?.episodeId.orEmpty()
                val beforeShots = if (epId.isNotBlank()) shots.filter { it.episodeId == epId }.sortedBy { it.shotIndex } else emptyList()
                repository.duplicateStoryboardShot(shotId).also { res ->
                    if (res.isSuccess && epId.isNotBlank()) {
                        val afterShots = runCatchingCancellable { repository.observeEpisodeShots(epId).first().sortedBy { it.shotIndex } }.getOrElse { beforeShots }
                        if (beforeShots != afterShots) {
                            undoRedoManager.recordEdit(
                                episodeId = epId,
                                label = "克隆分镜 #${srcShot?.shotIndex ?: 0}",
                                beforeShots = beforeShots,
                                afterShots = afterShots
                            )
                            activeStudioEpisodeId = epId
                            undoStateVersion++
                        }
                    }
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
            projectGlossary = projectGlossary,
            onSaveProjectGlossary = { projId, config ->
                repository.saveProjectGlossary(projId, config)
                projectGlossary = runCatchingCancellable {
                    repository.getProjectGlossary(projId)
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
            wave3Actions = buildStudioWave3Actions(
                projectId = projectId,
                repository = repository,
                context = context,
                eps = eps,
                chars = chars,
                shots = shots,
                undoRedoManager = undoRedoManager,
                undoRedoState = undoRedoState,
                wave3ContinuityItems = wave3ContinuityItems,
                wave3ContinuityWarningCount = wave3ContinuityWarningCount,
                wave3ContinuityWarningSummary = wave3ContinuityWarningSummary,
                wave3PromptPresets = wave3PromptPresets,
                wave3CharAnalyticsSummary = wave3CharAnalyticsSummary,
                availableStyleTemplates = availableStyleTemplates,
                selectedPublishPlatform = selectedPublishPlatform,
                onSelectPublishPlatform = onSelectPublishPlatform,
                onWave3Refresh = { wave3RefreshTick++ },
                onTemplateRefresh = onTemplateRefresh,
                onActiveStudioEpisodeChange = { activeStudioEpisodeId = it },
                onUndoStateBump = { undoStateVersion++ },
                wave5PromptLintSummary = wave5PromptLintSummary,
                wave5PromptRiskyCount = wave5PromptRiskyCount,
                wave5PromptHighRiskCount = wave5PromptHighRiskCount,
                wave5PacingScore = wave5PacingScore,
                wave5PacingSummary = wave5PacingSummary,
                onUpdatePromptLint = { summaryText, risky, highRisk ->
                    wave5PromptLintSummary = summaryText
                    wave5PromptRiskyCount = risky
                    wave5PromptHighRiskCount = highRisk
                },
                onUpdatePacing = { score, summaryText ->
                    wave5PacingScore = score
                    wave5PacingSummary = summaryText
                },
                finishingSubtitleConfig = finishingSubtitleConfig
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
                val episodeShots = runCatchingCancellable {
                    repository.observeEpisodeShots(epId).first().sortedBy { it.shotIndex }
                }.getOrElse {
                    shots.filter { it.episodeId == epId }.sortedBy { it.shotIndex }
                }
                episodeShots.forEach { shot ->
                    repository.updateShotSfxAndTransition(shot.id, shot.sfxCue, transitionType)
                }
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
                        val ratioSlug = preset.ratio.replace(":", "x")
                        val outFile = File(exportsDir, "cover_${activeProj.id}_ep${targetEp.episodeNumber}_${ratioSlug}.png")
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
            onOpenProducerDashboard = { showProducerDashboard = true },
            jumpToStudioTarget = producerJumpTarget,
            onConsumedStudioTarget = { producerJumpTarget = null }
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
            onProjectRoutingUpdated = { updated -> wave8ProjectRouting = updated },
            onDismissModelRouting = { showWave8ModelRouting = false },
            reviewNotesByShotId = reviewNotesByShotId,
            onMessage = { msg -> Toast.makeText(context, msg, Toast.LENGTH_SHORT).show() }
        )
        if (showProducerDashboard) {
            ProjectProducerDashboardSheet(
                report = producerDashboardReport,
                isLoading = isProducerDashboardLoading,
                errorMessage = producerDashboardError,
                onRefresh = { producerDashboardRefreshTick++ },
                onDismiss = { showProducerDashboard = false },
                onJumpToTarget = { targetTab, episodeId, shotId ->
                    showProducerDashboard = false
                    if (!episodeId.isNullOrBlank()) {
                        activeStudioEpisodeId = episodeId
                    }
                    producerJumpTarget = Triple(targetTab, episodeId, shotId)
                }
            )
        }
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

internal fun buildStudioWave2Actions(
    repository: DramaRepository
): ProjectStudioWave2Actions {
    return ProjectStudioWave2Actions(
        onLoadEpisodeReviewNotes = { epId ->
            repository.getShotReviewNotesForEpisode(epId)
        },
        onAddShotReviewNote = { projId, epId, shotId, tag, comment ->
            repository.addShotReviewNote(projId, epId, shotId, tag, comment)
        },
        onAddShotReviewNoteWithTimestamp = { projId, epId, shotId, tag, comment, timestampMs ->
            repository.addShotReviewNote(projId, epId, shotId, tag, comment, timestampMs)
        },
        onToggleShotReviewNoteResolved = { noteId, resolved ->
            repository.toggleShotReviewNoteResolved(noteId, resolved)
        },
        onDeleteShotReviewNote = { noteId ->
            repository.deleteShotReviewNote(noteId)
        },
        onGenerateCharacterTurnaround = { projId, charId ->
            repository.generateCharacterTurnaroundSheet(projId, charId)
        },
        onLoadTurnaroundCharacterIds = { projId ->
            repository.getTurnaroundCharacterIds(projId)
        },
        onLoadEpisodeSnapshots = { epId ->
            repository.listEpisodeSnapshots(epId)
        },
        onSaveEpisodeSnapshot = { projId, epId, label ->
            repository.saveEpisodeSnapshot(projId, epId, label)
        },
        onRestoreEpisodeSnapshot = { epId, snapshotId ->
            repository.restoreEpisodeSnapshot(epId, snapshotId)
        },
        onDeleteEpisodeSnapshot = { epId, snapshotId ->
            repository.deleteEpisodeSnapshot(epId, snapshotId)
        },
        onPreviewBatchReplace = { projId, epId, findText, replaceText, fieldScope, ignoreCase ->
            repository.previewBatchReplaceShots(projId, epId, findText, replaceText, fieldScope, ignoreCase)
        },
        onApplyBatchReplace = { projId, epId, findText, replaceText, fieldScope, ignoreCase ->
            repository.applyBatchReplaceShots(projId, epId, findText, replaceText, fieldScope, ignoreCase)
        },
        onLoadStyleControls = { projId ->
            repository.getProjectStyleControls(projId)
        },
        onUpdateStyleControls = { projId, moodboardLocalPath, moodboardUrl, globalSeed ->
            repository.updateProjectStyleControls(projId, moodboardLocalPath, moodboardUrl, globalSeed)
        },
        onLoadCharacterVoiceSpeeds = {
            repository.getCharacterVoiceSpeedMap()
        },
        onUpdateCharacterVoiceSpeed = { charId, speed ->
            repository.updateCharacterVoiceSpeed(charId, speed)
        },
        onExtractShotFrameAtMs = { shotId, timestampMs, setAsNextShotFirstFrame ->
            repository.extractShotFrameAtMs(shotId, timestampMs, setAsNextShotFirstFrame)
        }
    )
}

internal fun buildStudioWave3Actions(
    projectId: String,
    repository: DramaRepository,
    context: Context,
    eps: List<Episode>,
    chars: List<CharacterAsset>,
    shots: List<StoryboardShot>,
    undoRedoManager: StoryboardUndoRedoManager,
    undoRedoState: UndoRedoState,
    wave3ContinuityItems: List<ContinuityStateUiItem>,
    wave3ContinuityWarningCount: Int,
    wave3ContinuityWarningSummary: String,
    wave3PromptPresets: List<PromptPresetUiItem>,
    wave3CharAnalyticsSummary: String,
    availableStyleTemplates: List<Pair<String, String>>,
    selectedPublishPlatform: PublishPlatformPreset,
    onSelectPublishPlatform: (PublishPlatformPreset) -> Unit,
    onWave3Refresh: () -> Unit,
    onTemplateRefresh: () -> Unit,
    onActiveStudioEpisodeChange: (String) -> Unit,
    onUndoStateBump: () -> Unit,
    wave5PromptLintSummary: String,
    wave5PromptRiskyCount: Int,
    wave5PromptHighRiskCount: Int,
    wave5PacingScore: Int?,
    wave5PacingSummary: String,
    onUpdatePromptLint: (String, Int, Int) -> Unit,
    onUpdatePacing: (Int?, String) -> Unit,
    finishingSubtitleConfig: SubtitleBurnInConfig = SubtitleBurnInConfig()
): ProjectStudioWave3Actions {
    return ProjectStudioWave3Actions(
        continuityStates = wave3ContinuityItems,
        continuityWarningsCount = wave3ContinuityWarningCount,
        continuityWarningSummary = wave3ContinuityWarningSummary,
        onAddContinuityState = { projId, epId, catUi, subject, desc ->
            try {
                val epIdx = eps.firstOrNull { it.id == epId }?.episodeNumber ?: 1
                val mappedCat = mapContinuityCategoryFromUi(catUi)
                repository.continuityStore(File(context.filesDir, ContinuityStateStore.DEFAULT_SUBDIR)).upsertEntry(
                    ContinuityEntry(
                        id = "cont_${System.currentTimeMillis()}",
                        projectId = projId,
                        category = mappedCat,
                        subjectName = subject.trim(),
                        description = desc.trim(),
                        startEpisodeIndex = epIdx
                    )
                )
                onWave3Refresh()
                Result.success(Unit)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
        },
        onDeleteContinuityState = { stateId ->
            try {
                repository.continuityStore(File(context.filesDir, ContinuityStateStore.DEFAULT_SUBDIR)).deleteEntry(projectId, stateId)
                onWave3Refresh()
                Result.success(Unit)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
        },
        onAutoExtractContinuity = { projId, epId ->
            try {
                val ep = eps.firstOrNull { it.id == epId }
                val rawText = ep?.sourceNovelText?.ifBlank { ep.synopsis }.orEmpty()
                val cStore = repository.continuityStore(File(context.filesDir, ContinuityStateStore.DEFAULT_SUBDIR))
                val candidates = cStore.extractRuleBasedCandidates(
                    projectId = projId,
                    episodeIndex = ep?.episodeNumber ?: 1,
                    chapterText = rawText,
                    characterNames = chars.map { it.name }
                )
                candidates.forEach { cStore.upsertEntry(it) }
                onWave3Refresh()
                Result.success(candidates.size)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
        },
        promptPresets = wave3PromptPresets,
        onApplyPresetToShot = { shotId, presetUi ->
            try {
                val shot = shots.firstOrNull { it.id == shotId }
                    ?: error("未找到指定分镜")
                val pStore = repository.presetStore(context.filesDir)
                val preset = pStore.getPresetById(presetUi.id) ?: PromptPreset(
                    id = presetUi.id,
                    name = presetUi.name,
                    category = PresetCategory.CUSTOM,
                    lensSpec = presetUi.cameraSpec,
                    lightingSpec = "",
                    colorGradeSpec = "",
                    promptSuffix = presetUi.promptSnippet
                )
                val isLocked = repository.isShotLocked(shotId)
                if (isLocked) {
                    error("该分镜已定稿锁定，请先解锁后再套用预设")
                }
                val beforeShots = shots.filter { it.episodeId == shot.episodeId }.sortedBy { it.shotIndex }
                val updated = pStore.applyPresetToShot(shot, preset, isLocked = false)
                repository.saveShot(updated)
                val afterShots = beforeShots.map { if (it.id == updated.id) updated else it }
                if (beforeShots != afterShots) {
                    undoRedoManager.recordEdit(
                        episodeId = shot.episodeId,
                        label = "套用预设「${preset.name}」",
                        beforeShots = beforeShots,
                        afterShots = afterShots
                    )
                    onActiveStudioEpisodeChange(shot.episodeId)
                    onUndoStateBump()
                }
                Result.success(updated)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
        },
        onApplyPresetToEpisode = { epId, presetUi ->
            try {
                val pStore = repository.presetStore(context.filesDir)
                val preset = pStore.getPresetById(presetUi.id) ?: PromptPreset(
                    id = presetUi.id,
                    name = presetUi.name,
                    category = PresetCategory.CUSTOM,
                    lensSpec = presetUi.cameraSpec,
                    lightingSpec = "",
                    colorGradeSpec = "",
                    promptSuffix = presetUi.promptSnippet
                )
                val beforeShots = shots.filter { it.episodeId == epId }.sortedBy { it.shotIndex }
                val count = repository.applyPromptPresetToEpisodeShots(projectId, epId, preset)
                if (count > 0) {
                    val afterShots = runCatchingCancellable { repository.observeEpisodeShots(epId).first().sortedBy { it.shotIndex } }.getOrElse { beforeShots }
                    if (beforeShots != afterShots) {
                        undoRedoManager.recordEdit(
                            episodeId = epId,
                            label = "全集套用预设「${preset.name}」",
                            beforeShots = beforeShots,
                            afterShots = afterShots
                        )
                        onActiveStudioEpisodeChange(epId)
                        onUndoStateBump()
                    }
                }
                Result.success(count)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
        },
        onSaveCustomPresetFromShot = { _, name, _, snippet ->
            try {
                val saved = repository.presetStore(context.filesDir).saveCustomPreset(
                    PromptPreset(
                        id = "custom_${System.currentTimeMillis()}",
                        name = name.trim(),
                        category = PresetCategory.CUSTOM,
                        lensSpec = "自定义",
                        lightingSpec = "",
                        colorGradeSpec = "",
                        promptSuffix = snippet.trim(),
                        isBuiltIn = false
                    )
                )
                onWave3Refresh()
                Result.success(
                    PromptPresetUiItem(
                        id = saved.id,
                        name = saved.name,
                        category = saved.category.label,
                        promptSnippet = saved.promptSuffix,
                        cameraSpec = saved.lensSpec,
                        isBuiltIn = false
                    )
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
        },
        onDeleteCustomPreset = { presetId ->
            try {
                val deleted = repository.presetStore(context.filesDir).deleteCustomPreset(presetId)
                if (deleted) onWave3Refresh()
                Result.success(deleted)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
        },
        onLoadShotTakes = { shotId ->
            repository.listShotTakeCandidates(shotId)
        },
        onSelectFinalTake = { shotId, takeId ->
            try {
                check(repository.selectShotFinalTake(shotId, takeId)) { "未能切换定稿 Take" }
                Result.success(Unit)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
        },
        onCleanupObsoleteTakes = { shotId, keepTakeId ->
            try {
                Result.success(repository.cleanupObsoleteShotTakes(shotId, keepTakeId))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
        },
        onExportFcpXml = { epId ->
            try {
                val exportDir = File(context.filesDir, "exports").apply { mkdirs() }
                val out = File(exportDir, "fcpxml_${epId}.fcpxml")
                Result.success(repository.exportEpisodeFcpXmlBundle(projectId, epId, out).xmlFile)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
        },
        onExportProjectFcpXml = { projId ->
            try {
                val exportDir = File(context.filesDir, "exports").apply { mkdirs() }
                val out = File(exportDir, "fcpxml_project_${projId}.fcpxml")
                val res = repository.exportProjectFcpXmlBundle(projId, out)
                Result.success(res.xmlFile.absolutePath)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
        },
        onExportAssSubtitles = { epId ->
            try {
                val exportDir = File(context.filesDir, "exports").apply { mkdirs() }
                val out = File(exportDir, "subtitles_${epId}.ass")
                val assConfig = AssStyleConfig.fromBurnInConfig(AssStyleConfig(), finishingSubtitleConfig)
                Result.success(repository.exportEpisodeAssSubtitles(projectId, epId, out, config = assConfig))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
        },
        onExportBilingualSubtitles = { epId ->
            try {
                val exportDir = File(context.filesDir, "exports").apply { mkdirs() }
                val epShots = shots.filter { it.episodeId == epId }.sortedBy { it.shotIndex }.map { it.toEntity() }
                val srtOut = File(exportDir, "bilingual_${epId}.srt")
                val vttOut = File(exportDir, "bilingual_${epId}.vtt")
                AssSubtitleExporter.exportBilingualSrt(epShots, emptyMap(), srtOut)
                AssSubtitleExporter.exportBilingualVtt(epShots, emptyMap(), vttOut)
                Result.success(srtOut to vttOut)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
        },
        onGeneratePublishPack = { projId, epId ->
            try {
                val exportDir = File(context.filesDir, "exports/publish_${epId}").apply { mkdirs() }
                val ep = eps.firstOrNull { it.id == epId }
                val videoFile = ep?.exportedVideoPath?.takeIf { it.isNotBlank() }?.let { File(it) }?.takeIf { it.exists() }
                val coverFile = repository.findLatestProjectCoverFile(projId, ep?.episodeNumber)
                    ?: File(context.filesDir, "covers/${projId}_cover.png").takeIf { it.exists() }
                val subtitleFiles = repository.findEpisodeSubtitleFiles(projId, epId)
                val res = repository.buildProjectPublishPackage(
                    projectId = projId,
                    platform = selectedPublishPlatform,
                    videoFile = videoFile,
                    coverFile = coverFile,
                    subtitleFiles = subtitleFiles,
                    outputRootDir = exportDir
                )
                Result.success(res.zipFile ?: res.packageDir)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
        },
        onExportStoryboardPdf = { epId ->
            try {
                val exportDir = File(context.filesDir, "exports").apply { mkdirs() }
                val out = File(exportDir, "storyboard_${epId}.pdf")
                Result.success(repository.exportEpisodeStoryboardPdfBundle(projectId, epId, out).pdfFile)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
        },
        onAutoCastVoices = { projId ->
            try {
                Result.success(repository.autoCastProjectVoices(projId).assignedCount)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
        },
        characterAnalyticsSummary = wave3CharAnalyticsSummary,
        availableTemplates = availableStyleTemplates,
        onApplyStyleTemplate = { projId, templateId ->
            try {
                val templatesDir = File(context.filesDir, "templates")
                val allTemplates = ProjectTemplateManager.builtInTemplates() +
                    ProjectTemplateManager.listSavedTemplates(templatesDir)
                val matched = allTemplates.firstOrNull { it.templateId == templateId }
                    ?: error("未找到指定风格模板: $templateId")
                val applied = repository.applyProjectStyleTemplate(
                    projectId = projId,
                    template = matched,
                    baseDir = context.filesDir
                )
                check(applied) { "套用风格模板失败" }
                onWave3Refresh()
                Result.success("已套用风格模板「${matched.name}」")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
        },
        onExportCurrentTemplate = { projId, templateName ->
            try {
                val templatesDir = File(context.filesDir, "templates").apply { mkdirs() }
                val outFile = repository.exportCurrentProjectAsTemplate(
                    projectId = projId,
                    templateName = templateName,
                    templatesDir = templatesDir,
                    baseDir = context.filesDir
                )
                onTemplateRefresh()
                Result.success(outFile)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
        },
        selectedPublishPlatform = selectedPublishPlatform,
        onSelectPublishPlatform = { preset ->
            onSelectPublishPlatform(preset)
        },
        canUndo = undoRedoState.canUndo,
        canRedo = undoRedoState.canRedo,
        undoCount = undoRedoState.undoCount,
        redoCount = undoRedoState.redoCount,
        nextUndoLabel = undoRedoState.nextUndoLabel,
        nextRedoLabel = undoRedoState.nextRedoLabel,
        onUndoShotEdit = { epId ->
            try {
                val undone = undoRedoManager.undo(epId)
                if (undone == null) {
                    Result.failure(IllegalStateException("当前无可撤销的分镜编辑"))
                } else {
                    val (step, _) = undone
                    repository.replaceEpisodeShotsAtomically(epId, step.beforeShots)
                    onActiveStudioEpisodeChange(epId)
                    onUndoStateBump()
                    Result.success("已撤销：${step.label}")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
        },
        onRedoShotEdit = { epId ->
            try {
                val redone = undoRedoManager.redo(epId)
                if (redone == null) {
                    Result.failure(IllegalStateException("当前无可重做的分镜编辑"))
                } else {
                    val (step, _) = redone
                    repository.replaceEpisodeShotsAtomically(epId, step.afterShots)
                    onActiveStudioEpisodeChange(epId)
                    onUndoStateBump()
                    Result.success("已重做：${step.label}")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
        },
        promptLintSummary = wave5PromptLintSummary,
        promptRiskyShotCount = wave5PromptRiskyCount,
        promptHighRiskCount = wave5PromptHighRiskCount,
        pacingScore = wave5PacingScore,
        pacingSummary = wave5PacingSummary,
        onRunPromptLint = { epId ->
            try {
                val summary = repository.lintEpisodePrompts(epId)
                onUpdatePromptLint(summary.summaryText, summary.riskyShotCount, summary.highRiskCount)
                Result.success(summary.summaryText)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
        },
        onAutoSanitizePrompts = { epId ->
            try {
                val beforeShots = shots.filter { it.episodeId == epId }.sortedBy { it.shotIndex }
                val count = repository.autoSanitizeEpisodePrompts(projectId, epId)
                if (count > 0) {
                    val afterShots = runCatchingCancellable { repository.observeEpisodeShots(epId).first().sortedBy { it.shotIndex } }.getOrElse { beforeShots }
                    if (beforeShots != afterShots) {
                        undoRedoManager.recordEdit(
                            episodeId = epId,
                            label = "一键过审改写（$count 镜）",
                            beforeShots = beforeShots,
                            afterShots = afterShots
                        )
                        onActiveStudioEpisodeChange(epId)
                        onUndoStateBump()
                    }
                }
                val updatedSummary = repository.lintEpisodePrompts(epId)
                onUpdatePromptLint(updatedSummary.summaryText, updatedSummary.riskyShotCount, updatedSummary.highRiskCount)
                Result.success(count)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
        },
        onAnalyzePacing = { epId ->
            try {
                val report = repository.analyzeEpisodePacing(epId)
                onUpdatePacing(report.rhythmScore, report.summaryText)
                Result.success(report.summaryText)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
        },
        onAutoOptimizePacing = { epId ->
            try {
                val beforeShots = shots.filter { it.episodeId == epId }.sortedBy { it.shotIndex }
                val opt = repository.autoOptimizeEpisodePacing(projectId, epId)
                if (opt.modifiedCount > 0) {
                    val afterShots = runCatchingCancellable { repository.observeEpisodeShots(epId).first().sortedBy { it.shotIndex } }.getOrElse { beforeShots }
                    if (beforeShots != afterShots) {
                        undoRedoManager.recordEdit(
                            episodeId = epId,
                            label = "一键节奏优化（${opt.modifiedCount} 镜）",
                            beforeShots = beforeShots,
                            afterShots = afterShots
                        )
                        onActiveStudioEpisodeChange(epId)
                        onUndoStateBump()
                    }
                }
                val updatedReport = repository.analyzeEpisodePacing(epId)
                onUpdatePacing(updatedReport.rhythmScore, updatedReport.summaryText)
                Result.success(opt.modifiedCount)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
        }
    )
}

internal fun mapContinuityCategoryToUi(category: ContinuityCategory): ContinuityCategoryUi = when (category) {
    ContinuityCategory.COSTUME -> ContinuityCategoryUi.COSTUME
    ContinuityCategory.INJURY_MAKEUP -> ContinuityCategoryUi.INJURY
    ContinuityCategory.PROP -> ContinuityCategoryUi.PROP
    ContinuityCategory.WEATHER_TIME -> ContinuityCategoryUi.WEATHER
    ContinuityCategory.LOCATION_STATE,
    ContinuityCategory.AGE_STAGE -> ContinuityCategoryUi.OTHER
}

internal fun mapContinuityCategoryFromUi(categoryUi: ContinuityCategoryUi): ContinuityCategory = when (categoryUi) {
    ContinuityCategoryUi.COSTUME -> ContinuityCategory.COSTUME
    ContinuityCategoryUi.INJURY -> ContinuityCategory.INJURY_MAKEUP
    ContinuityCategoryUi.PROP -> ContinuityCategory.PROP
    ContinuityCategoryUi.WEATHER -> ContinuityCategory.WEATHER_TIME
    ContinuityCategoryUi.OTHER -> ContinuityCategory.LOCATION_STATE
}

internal fun resolveActiveEpisodeIdForUndo(
    activeEpisodeId: String,
    episodes: List<Episode>
): String = activeEpisodeId.trim().takeIf { id -> episodes.any { it.id == id } }
    ?: episodes.firstOrNull()?.id.orEmpty()

internal fun formatPromptPresetCameraSpec(
    lensSpec: String,
    lightingSpec: String
): String = listOf(lensSpec.trim(), lightingSpec.trim())
    .filter { it.isNotBlank() }
    .joinToString(" · ")

internal fun resolveStudioEmptyStateMessage(projectId: String): String =
    if (projectId.isBlank()) "项目参数缺失" else "正在加载项目或项目不存在"
