package com.huangguo.drama

import com.huangguo.drama.data.estimateRemainingProduction
import com.huangguo.drama.data.getLastChapterAdaptationFallback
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
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.huangguo.drama.data.ComicProjectProgressSummary
import com.huangguo.drama.data.DramaRepository
import com.huangguo.drama.data.ShotReviewNote
import com.huangguo.drama.data.StoryboardUndoRedoManager
import com.huangguo.drama.data.autoBindMissingCharactersFromFidelity
import com.huangguo.drama.data.importStoryboardScriptMarkdown
import com.huangguo.drama.data.moveEpisode
import com.huangguo.drama.data.saveCharacterToGlobalLibrary
import com.huangguo.drama.data.saveSceneToGlobalLibrary
import com.huangguo.drama.ui.workbench.StudioGlobalAssetLibraryDialog
import com.huangguo.drama.ui.workbench.StudioCharacterVariantsDialog
import com.huangguo.drama.data.remote.BudgetLedgerCoordinator
import com.huangguo.drama.data.remote.SingleShotAiRewriter
import com.huangguo.drama.data.repairEpisodeFidelityDialogues
import com.huangguo.drama.data.storyBibleCoverage
import com.huangguo.drama.domain.model.ImageModelConfig
import com.huangguo.drama.domain.model.LlmModelConfig
import com.huangguo.drama.domain.model.ShotStatus
import com.huangguo.drama.ui.theme.HuangguoColors
import com.huangguo.drama.ui.workbench.ProjectStudioScreen
import com.huangguo.drama.ui.workbench.Wave8StudioModalHost
import com.huangguo.drama.ui.workbench.buildStudioWave8Actions
import com.huangguo.drama.work.BackgroundWorkPolicy
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext


@Composable
internal fun StudioRouteContent(
    projectId: String,
    repository: DramaRepository,
    singleShotAiRewriter: SingleShotAiRewriter?,
    comicProgress: ComicProjectProgressSummary? = null,
    agentSessionBanner: (@Composable () -> Unit)? = null,
    onOpenGlobalStyle: (() -> Unit)? = null,
    onOpenDirector: (() -> Unit)? = null,
    context: Context,
    scope: CoroutineScope,
    backgroundPolicy: BackgroundWorkPolicy,
    undoRedoManager: StoryboardUndoRedoManager,
    availableStyleTemplates: List<Pair<String, String>>,
    onTemplateRefresh: () -> Unit,
    onBack: () -> Unit,
    onGoToModelHub: () -> Unit,
    onOpenQueue: () -> Unit,
    onOpenComicStudio: (String?, String?) -> Unit,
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
    var showGlobalAssetLibrary by rememberSaveable(projectId) { mutableStateOf(false) }
    var variantCharacterId by rememberSaveable(projectId) { mutableStateOf<String?>(null) }
    var savingLibraryAssets by remember(projectId) { mutableStateOf(emptySet<String>()) }
    fun saveLibraryAsset(key: String, action: suspend () -> Unit) {
        if (key in savingLibraryAssets) return
        savingLibraryAssets = savingLibraryAssets + key
        scope.launch {
            try {
                runCatchingCancellable { action() }.fold(
                    onSuccess = { Toast.makeText(context, "已保存到全局资产库", Toast.LENGTH_SHORT).show() },
                    onFailure = { Toast.makeText(context, it.message ?: "全局资产保存失败", Toast.LENGTH_LONG).show() }
                )
            } finally { savingLibraryAssets = savingLibraryAssets - key }
        }
    }
    if (showGlobalAssetLibrary) StudioGlobalAssetLibraryDialog(repository, projectId) { showGlobalAssetLibrary = false }
    chars.firstOrNull { it.id == variantCharacterId }?.let { character ->
        StudioCharacterVariantsDialog(repository, character) { variantCharacterId = null }
    }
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
    var wave8JumpTarget by remember(projectId) { mutableStateOf<Pair<String, String>?>(null) }
    var reviewNotesByShotId by remember(projectId) {
        mutableStateOf<Map<String, List<ShotReviewNote>>>(emptyMap())
    }
    val studioLlmConfig by repository.llmConfigFlow.collectAsState(initial = LlmModelConfig())
    val shotModels by repository.configStore.shotImageModels.collectAsState(initial = emptyList())
    val studioImageConfig by repository.imageConfigFlow.collectAsState(initial = ImageModelConfig())
    var initialEpisodeId by rememberSaveable(projectId) { mutableStateOf<String?>(null) }

    LaunchedEffect(projectId) {
        if (projectId.isNotBlank()) {
            val loadedEpisodeId = withContext(Dispatchers.IO) {
                runCatchingCancellable {
                    repository.getLastActiveEpisodeId(projectId)
                }.getOrNull()
            }
            initialEpisodeId = loadedEpisodeId
        } else {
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
        val episodeProgressById by repository
            .observeProjectEpisodeProgress(activeProj.id)
            .collectAsState(initial = emptyMap())
        val assetPreview = status.unusedProjectAssets
        ProjectStudioScreen(
            project = activeProj,
            activeImageProviderLabel = studioImageConfig.providerType.displayName,
            activeImageModelName = studioImageConfig.modelName,
            characters = chars,
            episodes = eps,
            allShots = shots,
            comicProgress = comicProgress,
            agentSessionBanner = agentSessionBanner,
            onOpenGlobalStyle = onOpenGlobalStyle,
            onOpenDirector = onOpenDirector,
            onBack = onBack,
            onUpdateProjectSettings = { id, ratio, notes -> repository.updateProjectProductionSettings(id, ratio, notes) },
            onOpenQueue = onOpenQueue,
            onOpenComicStudio = {
                scope.launch {
                    runCatchingCancellable {
                        withContext(Dispatchers.IO) {
                            val app = context.applicationContext as? HuangguoApp
                                ?: error("漫画工坊尚未就绪")
                            val number = eps.firstOrNull { it.id == activeStudioEpisodeId }?.episodeNumber
                            val chapters = app.comicBookStore.listChapters(projectId)
                            chapters.filter { (it.parentChapterNumber ?: it.chapterNumber) == number }
                                .sortedWith(compareByDescending<com.huangguo.drama.comic.ComicChapter> { it.isPrimaryEdition }
                                    .thenBy { it.subEpisodeIndex ?: 0 })
                                .firstOrNull()?.id
                        }
                    }.onSuccess { chapterId -> onOpenComicStudio(chapterId, null) }
                        .onFailure { Toast.makeText(context, "无法定位漫画章节，请重试", Toast.LENGTH_SHORT).show() }
                }
            },
            onGenerateScript = { premise, epCount, shotsPerEp ->
                repository.generateScriptAndStoryboard(projectId, premise, epCount, shotsPerEp)
            },
            onSaveCharacter = { ch -> launchEdit { repository.saveCharacter(ch) } },
            onDeleteCharacter = { chId -> launchEdit { repository.deleteCharacter(chId) } },
            onOpenGlobalAssetLibrary = { showGlobalAssetLibrary = true },
            onSaveCharacterToGlobalLibrary = { characterId ->
                saveLibraryAsset("character:$characterId") { repository.saveCharacterToGlobalLibrary(projectId, characterId) }
            },
            onSaveSceneToGlobalLibrary = { sceneId ->
                saveLibraryAsset("scene:$sceneId") { repository.saveSceneToGlobalLibrary(projectId, sceneId) }
            },
            onOpenCharacterVariants = { variantCharacterId = it },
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
                val targets = epShots.filter {
                    it.status != ShotStatus.COMPLETED || it.keyframeLocalPath.isBlank()
                }.ifEmpty { epShots }
                val result = repository.batchGenerateShotKeyframes(targets.map { it.id })
                result.requireNotInterrupted()
                val lastError = result.lastError
                if (result.successCount == 0 && result.failureCount > 0 && lastError != null) {
                    throw IllegalStateException(
                        "共 ${result.failureCount} 镜失败：${lastError.message ?: "请检查绘图模型配置与网络"}"
                    )
                }
                result.successCount to result.failureCount
            },
            onGoToModelHub = onGoToModelHub,
            scenes = scenes,
            onSaveScene = { sc -> launchEdit { repository.saveScene(sc) } },
            onDeleteScene = { scId -> launchEdit { repository.deleteScene(scId) } },
            onGenerateKeyframe = { shotId -> repository.generateShotKeyframe(shotId) },
            onUploadLocalImage = { file -> repository.uploadLocalImageToHost(file) },
            onGenerateCharacterPortrait = { charId -> repository.generateCharacterPortrait(charId) },
            onGenerateSceneConceptArt = { sceneId -> repository.generateSceneConceptArt(sceneId) },
            onReorderShot = { epId, shotId, moveUp ->
                repository.reorderShot(epId, shotId, moveUp) { step ->
                    undoRedoManager.recordEdit(step)
                    episodeState.undoVersion++
                }
            },
            onUpdateCharacterOutfitState = { charId, outfitState ->
                repository.updateCharacterOutfitState(projectId, charId, outfitState)
            },
            onGenerateNextEpisode = { projId ->
                repository.generateNextEpisode(projId)
            },
            onBatchGenerateCharactersAndScenes = { projId ->
                repository.generateAllProjectCharacterPortraitsAndScenes(projId)
            },
            onImportNovelSplitEpisodes = { projId, novelText, episodeCount, targetShots ->
                repository.importNovelAndSplitEpisodes(projId, novelText, episodeCount, targetShots).onSuccess { imported ->
                    if (imported.any { repository.getLastChapterAdaptationFallback(it.id) != null }) {
                        Toast.makeText(context, "未配置编剧模型，已生成本地草稿", Toast.LENGTH_LONG).show()
                    }
                }
            },
            onEstimateEpisodeCost = { episodeId -> repository.estimateRemainingProduction(projectId, episodeId) },
            onExportProjectBackup = { projId ->
                repository.exportProjectBackupJson(projId)
            },
            onRetryFailedShots = { epId ->
                runCatchingCancellable {
                    val failedShots = shots.filter { it.episodeId == epId && it.status == ShotStatus.FAILED && it.id !in status.lockedShotIds }
                    val result = repository.batchGenerateShotKeyframes(failedShots.map { it.id })
                    result.requireNotInterrupted()
                    val lastError = result.lastError
                    if (result.successCount == 0 && lastError != null) throw lastError
                    result.successCount
                }
            },
            onRetryFailedShotsWithFallback = { epId ->
                runCatchingCancellable {
                    val failedShots = shots.filter { it.episodeId == epId && it.status == ShotStatus.FAILED && it.id !in status.lockedShotIds }
                    val result = repository.batchGenerateShotKeyframes(failedShots.map { it.id }, useFallbackModel = true)
                    result.requireNotInterrupted()
                    val lastError = result.lastError
                    if (result.successCount == 0 && lastError != null) throw lastError
                    result.successCount
                }
            },
            onImportNovelFile = { projId, file ->
                repository.importNovelFile(projId, file).map { book ->
                    "已导入《${book.bookTitle}》共 ${book.chapters.size} 章（${book.totalWordCount} 字）"
                }
            },
            onAdaptChapterFaithfully = { input, targetShotCount ->
                repository.adaptImportedChapterFaithfully(input.episode.id, targetShotCount,
                    expectedProjectId = projectId, expectedInput = input).onSuccess {
                    repository.getLastChapterAdaptationFallback(input.episode.id)?.let { note ->
                        Toast.makeText(context, note, Toast.LENGTH_LONG).show()
                    }
                }
            },
            onExtractStoryBible = { projId ->
                repository.extractStoryBibleFromNovel(projId).onSuccess {
                    bibleCoverage = runCatchingCancellable { withContext(Dispatchers.IO) { repository.storyBibleCoverage(projId) } }
                        .getOrDefault("设定覆盖范围暂不可用，请检查已提取章节")
                }
            },
            onBatchAdaptChaptersFaithfully = { projId, episodeIds, targetShotCount, maxConcurrency, progress ->
                repository.batchAdaptChaptersFaithfully(
                    projectId = projId,
                    episodeIds = episodeIds,
                    targetShotCount = targetShotCount,
                    maxConcurrency = maxConcurrency,
                    onProgress = progress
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

            onExportStoryboardMarkdown = { projId, epId ->
                repository.exportStoryboardScriptMarkdown(
                    projectId = projId,
                    episodeId = epId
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
            onExportStoryboardHtml = repository::exportStoryboardHtml,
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
            episodeProgressById = episodeProgressById,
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
                onTemplateRefresh = onTemplateRefresh,
            ),
            wave8Actions = run {
                val latestShots by rememberUpdatedState(shots)
                remember(repository, shotModels, onGoToModelHub) {
                    buildStudioWave8Actions(
                        repo = repository,
                        allShotsProvider = { latestShots },
                        onLocksChanged = { status.lockedShotIds = it },
                        shotModels = shotModels,
                        onOpenModelHub = onGoToModelHub,
                        onOpenGlobalSearch = { showWave8GlobalSearch = true },
                        onOpenSingleShotRewrite = { shotId -> wave8RewriteShotId = shotId },
                    )
                }
            },
            imageMaxConcurrency = studioImageConfig.effectiveMaxConcurrency(),
            imageMaxConsecutiveFailures = studioImageConfig.effectiveMaxConsecutiveFailures(),
            jumpToEpisodeAndShot = wave8JumpTarget,
            onConsumedJumpTarget = { wave8JumpTarget = null },
            onEnqueueBackgroundBatchAdapt = { projId, episodeIds, targetShotCount, maxConcurrency ->
                repository.enqueueBatchAdaptChaptersWork(
                    projectId = projId,
                    episodeIds = episodeIds,
                    targetShotCount = targetShotCount,
                    maxConcurrency = maxConcurrency,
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
            repo = repository,
            rewriter = singleShotAiRewriter,
            scope = scope,
            project = activeProj,
            episodes = eps,
            allShots = shots,
            characters = chars,
            scenes = scenes,
            llmConfig = studioLlmConfig,
            showGlobalSearch = showWave8GlobalSearch,
            onDismissGlobalSearch = { showWave8GlobalSearch = false },
            onJumpToComic = onOpenComicStudio,
            onJumpToEpisodeShot = { epId, shotId -> wave8JumpTarget = epId to shotId },
            rewriteTargetShotId = wave8RewriteShotId,
            onDismissSingleShotRewrite = { wave8RewriteShotId = null },
            onRewriteApplied = { episodeState.undoVersion++ },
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
