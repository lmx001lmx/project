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
    backgroundPolicy: BackgroundWorkPolicy,
    undoRedoManager: StoryboardUndoRedoManager,
    availableStyleTemplates: List<Pair<String, String>>,
    onTemplateRefresh: () -> Unit,
    onBack: () -> Unit,
        onGoToModelHub: () -> Unit,
    onRenderingActiveChanged: (Boolean) -> Unit,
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
    val eps by repository.observeEpisodes(projectId).collectAsState(initial = emptyList())
    val shots by repository.observeProjectShots(projectId).collectAsState(initial = emptyList())
    var bibleCoverage by rememberSaveable(projectId) { mutableStateOf<String?>(null) }
    bibleCoverage?.let { coverage ->
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { bibleCoverage = null },
            containerColor = HuangguoColors.SurfaceCard,
            title = { Text("原著设定提取范围", color = HuangguoColors.TextPrimary) },
            text = { Text(coverage, Modifier.verticalScroll(rememberScrollState()), color = HuangguoColors.TextSecondary) },
            confirmButton = { TextButton(onClick = { bibleCoverage = null }) { Text("知道了") } }
        )
    }
    var showWave8GlobalSearch by rememberSaveable(projectId) { mutableStateOf(false) }
    var wave8RewriteShotId by rememberSaveable(projectId) { mutableStateOf<String?>(null) }
    var showWave8ModelRouting by rememberSaveable(projectId) { mutableStateOf(false) }
    var wave8JumpTarget by remember(projectId) { mutableStateOf<Pair<String, String>?>(null) }
    var wave8ProjectRouting by remember(projectId) {
        mutableStateOf(ProjectModelRoutingConfig(projectId = projectId))
    }
    var routingHealthError by rememberSaveable(projectId) { mutableStateOf<String?>(null) }
    var reviewNotesByShotId by remember(projectId) {
        mutableStateOf<Map<String, List<ShotReviewNote>>>(emptyMap())
    }
    val studioLlmConfig by repository.llmConfigFlow.collectAsState(initial = LlmModelConfig())
    val studioImageConfig by repository.imageConfigFlow.collectAsState(initial = ImageModelConfig())
    var initialEpisodeId by rememberSaveable(projectId) { mutableStateOf<String?>(null) }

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
        projectId = projectId,
        repository = repository,
        project = project,
        eps = eps,
        shots = shots,
        chars = chars,
        scenes = scenes,
        wave8ProjectRouting = wave8ProjectRouting,
        studioImageConfig = studioImageConfig,
        studioLlmConfig = studioLlmConfig,
        ledgerVersion = ledgerVersion,
    )

    val activeProj = project
    if (activeProj != null) {
        val episodeState = rememberStudioEpisodeState(projectId, repository)
        val activeStudioEpisodeId = resolveActiveEpisodeIdForUndo(
            episodeState.selectedId.ifBlank { initialEpisodeId.orEmpty() }, eps
        )
        var finishingCoverAspect by rememberSaveable(projectId) {
            mutableStateOf(activeProj.aspectRatio.ifBlank { "3:4" })
        }
        val episodeProgressById by repository
            .observeProjectEpisodeProgress(activeProj.id)
            .collectAsState(initial = emptyMap())
        val assetPreview = status.unusedProjectAssets
        ProjectStudioScreen(
            project = activeProj,
            characters = chars,
            episodes = eps,
            allShots = shots,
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
            onBatchGenerateEpisode = { epId ->
                val epShots = shots.filter { it.episodeId == epId && it.id !in status.lockedShotIds }
                val targets = epShots.filter { it.keyframeLocalPath.isBlank() }.ifEmpty { epShots }
                var ok = 0
                var fail = 0
                for (shot in targets) {
                    if (repository.generateShotKeyframe(shot.id).isSuccess) ok++ else fail++
                }
                ok to fail
            },
            onPublishToTheater = { _ ->
                Result.failure(UnsupportedOperationException("当前版本专注 AI 漫画创作，不支持剧场发布"))
            },
            onGoToModelHub = onGoToModelHub,
            scenes = scenes,
            takes = takes,
            onSaveScene = { sc -> launchEdit { repository.saveScene(sc) } },
            onDeleteScene = { scId -> launchEdit { repository.deleteScene(scId) } },
            onGenerateKeyframe = { shotId -> repository.generateShotKeyframe(shotId) },
            onUploadLocalImage = { file -> repository.uploadLocalImageToHost(file) },
            onEnqueueBackgroundBatch = { _ ->
                throw UnsupportedOperationException("当前版本专注 AI 漫画创作，请使用「一键生成本集」批量生成分镜关键帧")
            },
            onExportJianyingDraft = { _ -> Result.failure(UnsupportedOperationException("当前版本专注 AI 漫画创作")) },
            onGenerateCharacterPortrait = { charId -> repository.generateCharacterPortrait(charId) },
            onGenerateSceneConceptArt = { sceneId -> repository.generateSceneConceptArt(sceneId) },
            onAssembleEpisodeWithBgmVolume = { _, _, _, _, _ -> Result.failure(UnsupportedOperationException("当前版本专注 AI 漫画创作")) },
            onAssembleEpisodeWithOptions = { _, _, _, _, _, _ -> Result.failure(UnsupportedOperationException("当前版本专注 AI 漫画创作")) },
            onReorderShot = { epId, shotId, moveUp ->
                repository.reorderShot(epId, shotId, moveUp) { step ->
                    undoRedoManager.recordEdit(step)
                    episodeState.undoVersion++
                }
            },
            onUpdateCharacterOutfitState = { charId, outfitState ->
                repository.updateCharacterOutfitState(projectId, charId, outfitState)
            },
            onGenerateCoverPoster = { _ -> Result.failure(UnsupportedOperationException("当前版本专注 AI 漫画创作")) },
            onExportJianyingZip = { _, _ -> Result.failure(UnsupportedOperationException("当前版本专注 AI 漫画创作")) },
            onGenerateNextEpisode = { projId ->
                repository.generateNextEpisode(projId)
            },
            onBatchGenerateCharactersAndScenes = { projId ->
                repository.generateAllProjectCharacterPortraitsAndScenes(projId)
            },
            onImportNovelSplitEpisodes = { projId, novelText, episodeCount ->
                repository.importNovelAndSplitEpisodes(projId, novelText, episodeCount)
            },
            onEnqueueProductionWithOptions = { _, _ -> "" },
            onEstimateEpisodeWithOptions = null,
            onExportProjectBackup = { projId ->
                repository.exportProjectBackupJson(projId)
            },
            onRetryFailedShots = { epId ->
                runCatchingCancellable {
                    val failedShots = shots.filter { it.episodeId == epId && it.status == ShotStatus.FAILED }
                    var retried = 0
                    var lastError: Throwable? = null
                    for (shot in failedShots) {
                        repository.generateShotKeyframe(shot.id)
                            .onSuccess { retried++ }
                            .onFailure { lastError = it }
                    }
                    if (retried == 0 && lastError != null) throw lastError!!
                    retried
                }
            },
            onImportNovelFile = { projId, file ->
                repository.importNovelFile(projId, file).map { book ->
                    "已导入《${book.bookTitle}》共 ${book.chapters.size} 章（${book.totalWordCount} 字）"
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
            onEnqueueAutoProduceProject = { _, _ -> "" },
            onAssembleEpisodeFull = { _, _, _, _, _, _, _, _ -> Result.failure(UnsupportedOperationException("当前版本专注 AI 漫画创作")) },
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
            onEnqueueAutoProduceProjectWithBudget = { _, _, _ -> "" },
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
            onApplyPrevShotLastFrame = { _ -> Result.failure(UnsupportedOperationException("当前版本专注 AI 漫画创作")) },
            onListShotTakes = { _ -> emptyList() },
            onRestoreShotTake = { _, _ -> Result.failure(UnsupportedOperationException("当前版本专注 AI 漫画创作")) },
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
            onExportStoryboardHtml = { epId ->
                repository.exportStoryboardHtml(epId)
            },
            onGenerateCustomLongFilmCover = { _, _, _, _ -> Result.failure(UnsupportedOperationException("当前版本专注 AI 漫画创作")) },
            onBuildPublishMetadataKit = { _, _ -> Result.failure(UnsupportedOperationException("当前版本专注 AI 漫画创作")) },
            onAssembleEpisodePro = { _, _, _, _, _, _, _, _, _, _ -> Result.failure(UnsupportedOperationException("当前版本专注 AI 漫画创作")) },
            onRenderingActiveChanged = onRenderingActiveChanged,
            episodeProgressById = episodeProgressById,
            onAssembleEpisodeWithCache = { _, _, _, _, _, _, _, _, _, _, _ -> Result.failure(UnsupportedOperationException("当前版本专注 AI 漫画创作")) },
            wave2Actions = remember(repository) { buildStudioWave2Actions(repository) },
            wave3Actions = studioProductionActions(
                projectId = projectId,
                repository = repository,
                context = context,
                eps = eps,
                chars = chars,
                shots = shots,
                undoRedoManager = undoRedoManager,
                episodeState = episodeState,
                activeEpisodeId = activeStudioEpisodeId,
                availableStyleTemplates = availableStyleTemplates,
                finishingCoverAspect = finishingCoverAspect,
                onTemplateRefresh = onTemplateRefresh,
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
            globalDefaultVideoProviderId = "",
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
