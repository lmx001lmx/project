package com.huangguo.drama.ui.workbench

import com.huangguo.drama.data.withScriptBilling
import com.huangguo.drama.data.remote.SingleShotAiRewriter

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import com.huangguo.drama.runCatchingCancellable
import com.huangguo.drama.data.DramaRepository
import com.huangguo.drama.data.ProjectModelRoutingConfig
import com.huangguo.drama.data.ShotAudioImportKind
import com.huangguo.drama.data.ShotReviewNote
import com.huangguo.drama.data.applySingleShotRewrite
import com.huangguo.drama.data.batchArchiveAssembledEpisodes
import com.huangguo.drama.data.batchDeleteShots
import com.huangguo.drama.data.batchSetShotsLocked
import com.huangguo.drama.data.batchUpdateShotsDuration
import com.huangguo.drama.data.batchUpdateShotsProvider
import com.huangguo.drama.data.exportEpisodeFcpXmlZip
import com.huangguo.drama.data.importCustomAudioForShot
import com.huangguo.drama.data.mergeAdjacentStoryboardShots
import com.huangguo.drama.data.projectModelRoutingStore
import com.huangguo.drama.data.reframeEpisodeVideo
import com.huangguo.drama.data.renderEpisode
import com.huangguo.drama.data.reorderStoryboardShot
import com.huangguo.drama.data.rollbackLipSyncToOriginal
import com.huangguo.drama.data.splitStoryboardShot
import com.huangguo.drama.data.remote.ShotRewriteContext
import com.huangguo.drama.data.remote.ShotRewriteProposal
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.LlmModelConfig
import com.huangguo.drama.domain.model.SceneAsset
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.ui.queue.BatchCheckpointUiItem
import com.huangguo.drama.ui.queue.toBatchCheckpointUiItem
import com.huangguo.drama.work.BackgroundWorkPolicy
import com.huangguo.drama.work.BatchGenerationScheduler
import com.huangguo.drama.work.BatchGenerationWorker
import com.huangguo.drama.work.WorkerCheckpointStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 构建 Wave-8 工作室动作桥接包。
 * 抽离为独立顶层函数，避免 `MainActivity` 字节码膨胀触发 `MethodTooLargeException`。
 */
internal fun buildStudioWave8Actions(
    context: Context,
    repo: DramaRepository,
    allShotsProvider: () -> List<StoryboardShot>,
    onOpenGlobalSearch: () -> Unit,
    onOpenSingleShotRewrite: (String) -> Unit,
    onOpenProjectModelRouting: (String) -> Unit,
    backgroundPolicy: BackgroundWorkPolicy = BackgroundWorkPolicy()
): StudioWave8Actions = StudioWave8Actions(
    onSplitShot = { shotId ->
        withContext(Dispatchers.IO) { repo.splitStoryboardShot(shotId) }
    },
    onMergeWithNextShot = { firstShotId, secondShotId ->
        withContext(Dispatchers.IO) { repo.mergeAdjacentStoryboardShots(firstShotId, secondShotId) }
    },
    onMoveShot = { episodeId, shotId, targetIndex ->
        withContext(Dispatchers.IO) {
            val episodeShots = allShotsProvider()
                .filter { it.episodeId == episodeId }
                .sortedBy { it.shotIndex }
            val fromIndex = episodeShots.indexOfFirst { it.id == shotId }
            if (fromIndex < 0) {
                Result.failure(IllegalArgumentException("未找到分镜：$shotId"))
            } else {
                repo.reorderStoryboardShot(episodeId, fromIndex, targetIndex).map { Unit }
            }
        }
    },
    onBatchLockShots = { shotIds, locked ->
        withContext(Dispatchers.IO) {
            runCatchingCancellable { repo.batchSetShotsLocked(shotIds, locked) }
        }
    },
    onBatchChangeProvider = { episodeId, shotIds, providerId, modelName ->
        withContext(Dispatchers.IO) {
            runCatchingCancellable { repo.batchUpdateShotsProvider(episodeId, shotIds, providerId, modelName) }
        }
    },
    onBatchChangeDuration = { episodeId, shotIds, durationSeconds ->
        withContext(Dispatchers.IO) {
            runCatchingCancellable { repo.batchUpdateShotsDuration(episodeId, shotIds, durationSeconds) }
        }
    },
    onBatchDeleteShots = { episodeId, shotIds ->
        withContext(Dispatchers.IO) {
            runCatchingCancellable { repo.batchDeleteShots(episodeId, shotIds) }
        }
    },
    onRollbackLipSync = { shotId ->
        withContext(Dispatchers.IO) { repo.rollbackLipSyncToOriginal(shotId) }
    },
    onImportShotAudio = { shotId, audioFile ->
        withContext(Dispatchers.IO) {
            repo.importCustomAudioForShot(shotId, audioFile, ShotAudioImportKind.VOICEOVER).mapCatching {
                allShotsProvider().firstOrNull { it.id == shotId }
                    ?: throw IllegalStateException("导入音频成功但未找到更新后的分镜")
            }
        }
    },
    onOpenGlobalSearch = onOpenGlobalSearch,
    onOpenSingleShotRewrite = onOpenSingleShotRewrite,
    onOpenProjectModelRouting = onOpenProjectModelRouting,
    onReframeEpisodeVideo = { episodeId, targetWidth, targetHeight, mode, horizontalOffsetFraction ->
        withContext(Dispatchers.IO) {
            val aspect = if (targetHeight > targetWidth) "9:16" else "16:9"
            repo.reframeEpisodeVideo(
                episodeId = episodeId,
                targetAspectRatio = aspect,
                mode = mode,
                horizontalOffsetFraction = horizontalOffsetFraction
            )
        }
    },
    onExportFcpXmlZip = { episodeId ->
        withContext(Dispatchers.IO) { repo.exportEpisodeFcpXmlZip(episodeId) }
    },
    onRenderEpisode = { episodeId, burn, options, bgm, progress ->
        repo.renderEpisode(episodeId, burn, options, bgm, progress)
    },
    onQueueEpisodeRender = { episodeId, burn, options ->
        BatchGenerationScheduler.enqueueAssembleEpisode(context, episodeId, burn, backgroundPolicy, assembly = options)
    },
    onEnqueueBackgroundAssemble = { episodeId, burnSubtitles ->
        BatchGenerationScheduler.enqueueAssembleEpisode(
            context = context,
            episodeId = episodeId,
            burnSubtitles = burnSubtitles,
            policy = backgroundPolicy
        )
    },
    onEnqueueBackgroundMergeLongFilm = { projectId, episodeIds ->
        BatchGenerationScheduler.enqueueMergeLongFilm(
            context = context,
            projectId = projectId,
            episodeIds = episodeIds,
            policy = backgroundPolicy
        )
    },
    onBatchArchiveEpisodes = { projectId, episodeIds, _ ->
        withContext(Dispatchers.IO) {
            val outDir = File(context.filesDir, "exports/batch_archive_${System.currentTimeMillis()}")
            repo.batchArchiveAssembledEpisodes(projectId, episodeIds, outDir).mapCatching { report ->
                val zip = File(report.archiveZipPath)
                check(report.succeededEpisodes.map { it.episodeId }.toSet() == episodeIds.toSet() &&
                    report.requestedCount > 0 && report.failedCount == 0 && report.missingCount == 0 &&
                    zip.isFile && zip.length() > 0L) {
                    buildList {
                        add("未生成完整 ZIP（${report.succeededCount}/${report.requestedCount} 集可用）")
                        report.failedEpisodes.forEach { (id, reason) -> add("$id：$reason") }
                        report.missingEpisodeIds.forEach { add("$it：剧集或成片缺失") }
                        report.succeededEpisodes.forEach { add("第${it.episodeNumber}集：已复制") }
                    }.joinToString("；")
                }
                zip
            }
        }
    }
)

/**
 * 读取本地 WorkManager 断点记录并映射为队列 UI 展示模型。
 */
internal fun loadWorkerCheckpointUiItems(context: Context): List<BatchCheckpointUiItem> {
    val store = WorkerCheckpointStore(context)
    return runCatching {
        store.listAll().map { cp ->
            cp.toBatchCheckpointUiItem(cp.lastStage)
        }
    }.getOrElse { emptyList() }
}

/** A paused comic can have accrued additional charges while continuing in the foreground. */
internal suspend fun loadCurrentWorkerCheckpointUiItems(context: Context): List<BatchCheckpointUiItem> =
    WorkerCheckpointStore(context).listAll().map { cp ->
        val item = cp.toBatchCheckpointUiItem(cp.lastStage)
        if (cp.mode != BatchGenerationWorker.MODE_BATCH_COMIC || !cp.paused) item
        else item.copy(accumulatedCostCny = BatchGenerationScheduler.latestCumulativeSpendCny(context, cp))
    }

/**
 * 删除指定后台任务的本地断点记录。
 */
internal suspend fun discardWorkerCheckpoint(context: Context, workName: String) =
    BatchGenerationScheduler.discardCheckpoint(context, workName)

/**
 * 统一承载 Wave-8 工作室三大弹窗：全剧全局搜索、单镜 AI 精修、单项目级模型路由覆写。
 */
@Composable
internal fun Wave8StudioModalHost(
    context: Context,
    repo: DramaRepository,
    scope: CoroutineScope,
    project: DramaProject,
    episodes: List<Episode>,
    allShots: List<StoryboardShot>,
    characters: List<CharacterAsset>,
    scenes: List<SceneAsset>,
    llmConfig: LlmModelConfig,
    globalDefaultVideoProviderId: String,
    globalDefaultImageModel: String,
    showGlobalSearch: Boolean,
    onDismissGlobalSearch: () -> Unit,
    onJumpToEpisodeShot: (episodeId: String, shotId: String) -> Unit,
    rewriteTargetShotId: String?,
    onDismissSingleShotRewrite: () -> Unit,
    showModelRouting: Boolean,
    projectRoutingConfig: ProjectModelRoutingConfig,
    routingCorruptionNotice: String? = null,
    onProjectRoutingUpdated: (ProjectModelRoutingConfig) -> Unit,
    onDismissModelRouting: () -> Unit,
    reviewNotesByShotId: Map<String, List<ShotReviewNote>> = emptyMap(),
    onMessage: (String) -> Unit = {}
) {
    if (showGlobalSearch) {
        val shotsByEp = allShots.groupBy { it.episodeId }
        val charNames = characters.associate { it.id to it.name }
        val sceneNames = scenes.associate { it.id to it.name }
        val reviewNoteTextByShotId = reviewNotesByShotId
            .mapValues { (_, notes) ->
                notes.mapNotNull { note ->
                    val comment = note.comment.trim()
                    if (comment.isEmpty()) null else comment
                }.joinToString("；")
            }
            .filterValues { it.isNotEmpty() }
        ProjectGlobalSearchDialog(
            episodes = episodes,
            shotsByEpisodeId = shotsByEp,
            reviewNotesByShotId = reviewNoteTextByShotId,
            characterNamesById = charNames,
            sceneNamesById = sceneNames,
            onDismiss = onDismissGlobalSearch,
            onSelectHit = { epId, shotId ->
                onDismissGlobalSearch()
                onJumpToEpisodeShot(epId, shotId)
            }
        )
    }

    val targetShot = rewriteTargetShotId?.let { id -> allShots.firstOrNull { it.id == id } }
    if (targetShot != null) {
        val ep = episodes.firstOrNull { it.id == targetShot.episodeId }
        val epShots = allShots.filter { it.episodeId == targetShot.episodeId }.sortedBy { it.shotIndex }
        val idx = epShots.indexOfFirst { it.id == targetShot.id }
        val rewriteContext = ShotRewriteContext(
            projectTitle = project.title,
            episodeTitle = ep?.title.orEmpty(),
            previousShot = epShots.getOrNull(idx - 1),
            currentShot = targetShot,
            nextShot = epShots.getOrNull(idx + 1),
            characterNotes = characters.take(6).joinToString("；") { "${it.name}：${it.appearancePrompt.take(40)}" }
        )
        // Dispose the proposal and its generation scope when any source changes.
        androidx.compose.runtime.key(rewriteContext, projectRoutingConfig, llmConfig) {
            val rewriter = remember { SingleShotAiRewriter() }
            SingleShotRewriteDialog(
                context = rewriteContext,
                onGenerateProposal = { preset, instruction ->
                    repo.withScriptBilling(project.id) {
                        val resolved = repo.resolveLlmConfigForProject(project.id)
                        rewriter.rewriteShot(resolved, rewriteContext, preset, instruction) { amount, label ->
                            repo.assertWithinBudget(project.id, amount, label)
                        }
                    }
                },
                onApplyProposal = { proposal: ShotRewriteProposal ->
                    scope.launch {
                        val result = withContext(Dispatchers.IO) {
                            repo.applySingleShotRewrite(
                                shotId = targetShot.id,
                                visualPrompt = proposal.visualPrompt,
                                cameraMovement = proposal.cameraMovement,
                                dialogue = proposal.dialogue,
                                expectedShot = targetShot
                            )
                        }
                        result.onSuccess {
                            onDismissSingleShotRewrite()
                            onMessage("已应用第 ${targetShot.shotIndex} 镜 AI 改写")
                        }.onFailure { error ->
                            onMessage(error.message?.takeIf { it.isNotBlank() } ?: "应用分镜改写失败")
                        }
                    }
                },
                onDismiss = onDismissSingleShotRewrite
            )
        }
    }

    if (showModelRouting) {
        ProjectModelRoutingDialog(
            projectTitle = project.title,
            currentConfig = projectRoutingConfig,
            globalDefaultVideoProviderId = globalDefaultVideoProviderId,
            globalDefaultLlmModel = llmConfig.modelName,
            globalDefaultImageModel = globalDefaultImageModel,
            corruptionNotice = routingCorruptionNotice,
            onSaveRouting = { updated ->
                scope.launch {
                    runCatchingCancellable {
                        withContext(Dispatchers.IO) {
                            repo.projectModelRoutingStore(context.filesDir)
                                .saveRouting(updated.copy(projectId = project.id))
                        }
                    }.onSuccess { saved ->
                        onProjectRoutingUpdated(saved)
                        onDismissModelRouting()
                    }.onFailure { err ->
                        onMessage(err.message ?: "保存项目路由失败，请重试")
                    }
                }
            },
            onClearRouting = {
                scope.launch {
                    runCatchingCancellable {
                        withContext(Dispatchers.IO) {
                            repo.projectModelRoutingStore(context.filesDir).clearRouting(project.id)
                        }
                    }.onSuccess {
                        onProjectRoutingUpdated(ProjectModelRoutingConfig(projectId = project.id))
                        onDismissModelRouting()
                    }.onFailure { err ->
                        onMessage(err.message ?: "清除项目路由失败，请重试")
                    }
                }
            },
            onDismiss = onDismissModelRouting
        )
    }
}
