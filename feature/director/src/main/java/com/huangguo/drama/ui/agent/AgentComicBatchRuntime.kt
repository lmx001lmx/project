package com.huangguo.drama.ui.agent

import android.widget.Toast
import com.huangguo.drama.agent.AgentModelSlot
import com.huangguo.drama.agent.ComicCallBudget
import com.huangguo.drama.comic.ComicBatchCoordinator
import com.huangguo.drama.comic.ComicBatchJobMetadata
import com.huangguo.drama.comic.ComicGenerationPipeline
import com.huangguo.drama.comic.ComicQualityGate
import com.huangguo.drama.comic.ComicScriptAdapter
import com.huangguo.drama.comic.comicRouteDigest
import com.huangguo.drama.comic.normalizeComicBatchId
import com.huangguo.drama.data.BatchCostLimit
import com.huangguo.drama.data.OperationCosts
import com.huangguo.drama.data.batchCostCny
import com.huangguo.drama.data.estimateImageCallCostCny
import com.huangguo.drama.data.requireProductionAllowed
import com.huangguo.drama.work.BatchGenerationScheduler
import com.huangguo.drama.work.WorkerCheckpointStore
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext

internal fun AgentComicRuntime.launchForegroundComicBatch(
    meta: ComicBatchJobMetadata,
    overrideManifestFile: File? = null
) {
    val pipeline = comicGenerationPipeline ?: return
    val store = comicBookStore ?: return
    launchComicTask("生成漫画", paid = true) { progress ->
        val inputs = meta.chapters
        require(inputs.isNotEmpty()) { "请选择有正文的章节或填写自定义剧情" }
        val readingDirection = meta.readingDirection
        val projectChars = characters.filter { it.projectId == pid }
        val sceneSnapshot = scenes.filter { it.projectId == pid }
        val creationCtx = ComicGenerationPipeline.buildCreationContextMaps(
            characters = projectChars,
            scenes = sceneSnapshot,
            selectedCharacterNames = meta.selectedCharacterNames
        )
        val slot = modelSlotStore.resolveProfileWithApiKey(AgentModelSlot.SCRIPT)?.takeIf {
            !it.first.requiresApiKey || it.second.isNotBlank()
        } ?: modelSlotStore.resolveProfileWithApiKey(AgentModelSlot.DIRECTOR)
        val vision = if (meta.enableQualityGate) modelSlotStore.resolveProfileWithApiKey(AgentModelSlot.VISION) else null
        val gate = if (meta.enableQualityGate) ComicQualityGate(llmBackend = agentClient) else null
        val imageConfig = repository.resolveImageConfigForProject(pid)
        val model = imageConfig.modelName
        val imageCost = repository.estimateImageCallCostCny(imageConfig)
        val (manifestFile, savedMeta) = prepareComicBatch(meta, overrideManifestFile)
        val batchId = normalizeComicBatchId(savedMeta.batchId)
            ?: error("漫画批次身份无效")
        val checkpoints = WorkerCheckpointStore(context)
        val (workerCheckpoint, carried, effectiveMeta) = withContext(Dispatchers.IO) {
            val checkpoint = checkpoints.comicCheckpoint(manifestFile, savedMeta)
            val recorded = repository.batchCostCny(batchId)
            val balance = checkpoint?.carriedCostCny ?: ((checkpoint?.accumulatedCostCny ?: 0.0) - recorded).coerceAtLeast(0.0)
            val (approved, frozen) = ComicBatchCoordinator.admitBudget(manifestFile, savedMeta,
                meta.maxBudgetCny, recorded, balance, loadChapter = { store.loadChapter(pid, it) }) { spent ->
                check(checkpoints.comicCheckpoint(manifestFile, savedMeta) == checkpoint) { "漫画队列断点已变化，请重新确认" }
                checkpoint?.requireComicResumeBudget(meta.maxBudgetCny, spent)
            }
            Triple(checkpoint, frozen, approved)
        }
        val batchLimit = BatchCostLimit(batchId, effectiveMeta.maxBudgetCny, carried)
        val batchCosts = OperationCosts(batchId)
        val coordinator = ComicBatchCoordinator(
            manifestFile = manifestFile,
            loadChapter = { id -> store.loadChapter(pid, id) },
            isChapterComplete = { id ->
                ComicGenerationPipeline.isBatchChapterComplete(
                    chapter = store.loadChapter(pid, id),
                    meta = effectiveMeta,
                    gate = gate,
                    visionProfile = vision?.first
                )
            }
        )
        batchCoordinators[pid] = coordinator
        var previousContinuity = ""
        val batchResult = try {
            withContext(Dispatchers.IO + batchCosts + batchLimit) {
                coordinator.runBatchChapters(
                    chapters = inputs,
                    metadata = effectiveMeta,
                    onStageUpdate = { _, stage -> progress(stage) }
                ) { input, reportStage ->
                    val composed = pipeline.executeBatchChapterLifecycle(
                        projectId = pid,
                        input = input,
                        meta = effectiveMeta,
                        characters = projectChars,
                        scenes = sceneSnapshot,
                        creationCtx = creationCtx,
                        scriptSlot = slot,
                        visionSlot = vision,
                        gate = gate,
                        imageCostCny = imageCost,
                        modelDisplayLabel = model,
                        previousContinuity = previousContinuity,
                        reportStage = reportStage,
                        onRenderProgress = { done, total -> progress("$model · 第 ${input.chapterNumber} 话绘制分格 ($done/$total)") },
                        onChapterUpdated = { updated ->
                            withContext(Dispatchers.Main.immediate) {
                                if (!isCurrent()) throw CancellationException()
                                activeComicChapter = updated
                            }
                        }
                    ) { tool, label, estimate, expected, block ->
                        withContext(Dispatchers.Main.immediate) {
                            if (!isCurrent()) throw CancellationException()
                            paidChapter(tool, label, estimate, expected) {
                                check(repository.resolveImageConfigForProject(pid) == imageConfig) { "绘图模型已改变" }
                                block()
                            }
                        }
                    }
                    previousContinuity = ComicScriptAdapter.summarizePreviousChapterContinuity(composed)
                    composed.id
                }
            }
        } finally {
            if (batchCoordinators[pid] === coordinator) batchCoordinators.remove(pid)
            reloadIncompleteComicBatches()
        }
        if (!isCurrent()) throw CancellationException()
        val completedChapters = withContext(Dispatchers.IO) {
            batchResult.completedChapterIds.mapNotNull { cid -> store.loadChapter(pid, cid) }
        }
        completedChapters.lastOrNull()?.let { lastChapter ->
            if (activeComicChapter?.id != lastChapter.id) {
                activeComicChapter = lastChapter
            }
        }
        check(batchResult.failedChapterNumbers.isEmpty()) {
            "第 ${batchResult.failedChapterNumbers.joinToString("、")} 话未完成，再次提交可断点续作"
        }
        withContext(Dispatchers.IO) {
            if (ComicBatchCoordinator.removeFinishedManifest(manifestFile, batchId)) {
                workerCheckpoint?.let { checkpoints.removeCompletedComicCheckpoint(it) }
            }
        }
        reloadIncompleteComicBatches()
        val quality = completedChapters.flatMap { it.panels }
        val notices = buildList {
            completedChapters.forEach { ch ->
                if (ch.truncated) add("第 ${ch.chapterNumber} 话原文截断至 ${ch.processedChars} 字")
                ch.fidelityReport?.let { report ->
                    if (report.missingSnippets.isNotEmpty()) {
                        add("第 ${ch.chapterNumber} 话 ${report.missingSnippets.size} 条对白待补充")
                    }
                } ?: add("第 ${ch.chapterNumber} 话对白覆盖率待复核")
            }
        }
        val suffix = buildList {
            if (meta.enableQualityGate && quality.isNotEmpty()) add(qualitySummary(quality))
            if (notices.isNotEmpty()) add(notices.joinToString("；"))
        }.joinToString("；")
        Toast.makeText(
            context,
            if (meta.draftOnly) {
                "已编排 ${inputs.size} 话分镜草稿（0 生图费用），可在「分镜预审工作台」挑选分格绘制"
            } else {
                "漫画生成完成（共 ${inputs.size} 话）${if (suffix.isNotEmpty()) "：$suffix" else ""}"
            },
            Toast.LENGTH_LONG
        ).show()
    }
}

internal fun AgentComicRuntime.enqueueBackgroundComicBatch(
    meta: ComicBatchJobMetadata,
    overrideManifestFile: File? = null
) {
    launchComicTask("准备后台漫画任务") {
        val live = checkNotNull(currentCoroutineContext()[ComicCallBudget])
        val targetFile = withContext(Dispatchers.IO) {
            repository.requireProductionAllowed(pid)
            val store = checkNotNull(comicBookStore) { "漫画存储暂不可用" }
            fun configured(slot: AgentModelSlot) = modelSlotStore.resolveProfileWithApiKey(slot)
                ?.takeIf { !it.first.requiresApiKey || it.second.isNotBlank() }
            fun scriptRoute() = configured(AgentModelSlot.SCRIPT) ?: configured(AgentModelSlot.DIRECTOR)
            fun visionRoute() = if (meta.enableQualityGate) modelSlotStore.resolveProfileWithApiKey(AgentModelSlot.VISION) else null
            val imageConfig = comicImageConfig()
            val scriptSlot = scriptRoute()
            val visionSlot = visionRoute()
            val imageCost = repository.estimateImageCallCostCny(imageConfig)
            val quoteInputs = overrideManifestFile?.let { ComicBatchCoordinator.inputsForResumeQuote(it, meta) } ?: meta.chapters
            val existingById = quoteInputs.mapNotNull { input ->
                val id = input.chapterId.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                store.loadChapter(pid, id)?.let { id to it }
            }.toMap()
            val estimate = ComicGenerationPipeline.estimateBatchComicCostCny(
                chapters = quoteInputs,
                meta = meta,
                characters = characters.filter { it.projectId == pid },
                scenes = scenes.filter { it.projectId == pid },
                scriptProfile = scriptSlot?.first,
                scriptApiKey = scriptSlot?.second.orEmpty(),
                imageCostCny = imageCost,
                visionProfile = visionSlot?.first,
                visionApiKey = visionSlot?.second.orEmpty(),
                existingChapters = existingById
            )
            val priorId = overrideManifestFile?.let { ComicBatchCoordinator.readJobPayload(it)?.batchId }?.trim().orEmpty()
            val priorBatchCost = if (priorId.isEmpty()) 0.0 else repository.batchCostCny(priorId)
            val budgetAuth = agentCore.requestComicBatchApproval(
                projectId = pid,
                label = "后台批量漫画 ${meta.chapters.size} 话（预计上限）",
                estimate = estimate,
                confirm = payments::confirm
            )
            live.verify()
            check(comicImageConfig() == imageConfig) { "绘图模型已变化，请重新核价" }
            check(scriptSlot == scriptRoute() && visionSlot == visionRoute()) { "编剧或视觉模型已变化，请重新核价" }
            val (file, saved) = prepareComicBatch(meta, overrideManifestFile)
            check(priorId.isBlank() || priorId == saved.batchId) { "漫画批次已变化，请重新核价" }
            val policy = repository.getBackgroundWorkPolicy()
            live.verify()
            BatchGenerationScheduler.enqueueBatchComicGeneration(
                context = context,
                projectId = pid,
                manifestFile = file,
                policy = policy,
                maxBudgetCny = meta.maxBudgetCny,
                expectedBatchId = saved.batchId,
                routeDigest = comicRouteDigest(imageConfig, imageCost, scriptSlot, visionSlot),
                authorizedOperationCapCny = budgetAuth.operationCapCny?.let { priorBatchCost + it },
                authorizedProjectCapCny = budgetAuth.projectCapCny,
                approvedByUser = budgetAuth.approvedByUser
            )
            file
        }
        live.verify()
        Toast.makeText(
            context,
            "已将 ${meta.chapters.size} 话加入后台漫画队列（${targetFile.name.take(18)}），可在任务队列查看进度",
            Toast.LENGTH_LONG
        ).show()
    }
}
