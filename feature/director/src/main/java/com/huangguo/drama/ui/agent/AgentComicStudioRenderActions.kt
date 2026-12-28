package com.huangguo.drama.ui.agent

import android.widget.Toast
import com.huangguo.drama.agent.AgentModelSlot
import com.huangguo.drama.agent.ComicCallBudget
import com.huangguo.drama.agent.NovelAgentComicTools
import com.huangguo.drama.domain.model.ImageModelConfig
import com.huangguo.drama.comic.ComicBookPublishConfig
import com.huangguo.drama.comic.ComicBookRetryPlan
import com.huangguo.drama.comic.ComicBookRetryReport
import com.huangguo.drama.comic.ComicExporter
import com.huangguo.drama.comic.ComicGenerationPipeline
import com.huangguo.drama.comic.ComicPageRenderer
import com.huangguo.drama.comic.ComicPanel
import com.huangguo.drama.comic.ComicPanelStatus
import com.huangguo.drama.comic.ComicPublicationSelection
import com.huangguo.drama.comic.ComicPublishExporter
import com.huangguo.drama.comic.ComicPublishManifest
import com.huangguo.drama.comic.ComicPublishPreflightChecker
import com.huangguo.drama.comic.ComicQualityGate
import com.huangguo.drama.comic.ComicRenderReferenceContext
import com.huangguo.drama.comic.ComicQualityStatus
import com.huangguo.drama.comic.ComicRetryCategory
import com.huangguo.drama.comic.ComicShareHelper
import com.huangguo.drama.comic.buildComicBookRetryPlan
import com.huangguo.drama.comic.comicReadingOrder
import com.huangguo.drama.comic.isUsable
import com.huangguo.drama.comic.meetsQuality
import com.huangguo.drama.comic.rethrowComicStop
import com.huangguo.drama.comic.withComicCancellation
import com.huangguo.drama.ui.comic.ComicPublicationExportState
import com.huangguo.drama.data.estimateImageCallCostCny
import com.huangguo.drama.ui.comic.ComicPublishBundleAction
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

internal fun AgentComicRuntime.renderSelectedPanels(selectedIds: Set<String>) {
    val pipeline = comicGenerationPipeline ?: return
    val store = comicBookStore ?: return
    val current = activeComicChapter ?: return
    launchComicTask("选格渲染", paid = true) { progress ->
        val config = repository.resolveImageConfigForProject(pid)
        val ctx = currentComicContext(current)
        val vision = if (current.enableQualityGate && comicRequiresVision) modelSlotStore.resolveProfileWithApiKey(AgentModelSlot.VISION) else null
        val gate = if (current.enableQualityGate) ComicQualityGate(llmBackend = agentClient) else null
        val subset = current.panels.filter { it.id in selectedIds }
        require(subset.isNotEmpty() && subset.size == selectedIds.size) { "所选分格已变化，请重新选择" }
        val estimate = withContext(Dispatchers.IO) { ComicGenerationPipeline.estimateChapterRenderAndRepairCostCny(
            subset, repository.estimateImageCallCostCny(config),
            current.enableQualityGate, vision?.first, vision?.second.orEmpty()
        ) }
        val updated = paidChapter(
            NovelAgentComicTools.TOOL_RENDER_COMIC_PANELS,
            "${config.modelName} · 《${current.title}》渲染勾选 ${selectedIds.size} 格",
            estimate, current
        ) {
            val rendered = pipeline.renderChapterPanels(
                projectId = pid,
                chapterId = current.id,
                expectedChapter = current,
                characterPortraitMap = ctx.characterPortraitMap,
                onProgress = { done, total, _ -> progress("已绘制 $done/$total 格…") },
                sceneReferenceMap = ctx.sceneReferenceMap,
                characterAppearanceAnchors = ctx.characterAppearanceAnchors,
                sceneConsistencyAnchors = ctx.sceneConsistencyAnchors,
                referenceContext = ComicRenderReferenceContext.from(ctx),
                seed = current.seed,
                qualityGate = gate,
                qualityLlmProfile = vision?.first,
                qualityApiKey = vision?.second.orEmpty(),
                autoHealFailedPanels = current.enableQualityGate,
                maxConcurrency = configuredImageGenerationConcurrency(),
                panelIds = selectedIds
            )
            if (rendered.panels.all { it.meetsQuality(gate, vision?.first) && !it.needsRedraw }) {
                pipeline.composeAndExportChapter(pid, rendered.id, requireVision = comicRequiresVision, expectedChapter = rendered)
            } else rendered
        }
        activeComicChapter = updated
        refreshComicSummaries(store)
        val done = withContext(Dispatchers.IO) {
            updated.panels.count { it.id in selectedIds && !it.needsRedraw && it.meetsQuality(gate, vision?.first) }
        }
        val message = if (done == selectedIds.size) "已完成选定 $done 格绘制"
            else "选定 ${selectedIds.size} 格，完成 $done 格，仍有 ${selectedIds.size - done} 格待处理"
        Toast.makeText(context, message, Toast.LENGTH_LONG).show()
    }
}

internal fun AgentComicRuntime.submitRegionInpaint(panelId: String, maskPng: File, instruction: String, regionSummary: String) {
    val pipeline = comicGenerationPipeline
    val store = comicBookStore
    val current = activeComicChapter
    if (pipeline == null || store == null || current == null) {
        runCatching { maskPng.delete() }
        return
    }
    launchComicTask("局部涂抹重绘", paid = true, onFinally = { runCatching { maskPng.delete() } }) { progress ->
        val expected = current.panels.singleOrNull { it.id == panelId } ?: error("目标分格已变化，请刷新后重试")
        val config = repository.resolveImageConfigForProject(pid)
        val ctx = currentComicContext(current)
        val vision = if (current.enableQualityGate && comicRequiresVision) modelSlotStore.resolveProfileWithApiKey(AgentModelSlot.VISION) else null
        val gate = if (current.enableQualityGate) ComicQualityGate(llmBackend = agentClient) else null
        val est = 2 * repository.estimateImageCallCostCny(config) +
            ComicGenerationPipeline.estimateVisionCheckCny(expected, vision, expected.visualPrompt + instruction + regionSummary)
        progress("正在局部精修第 ${panelId.takeLast(6)} 格…")
        var regionReport: com.huangguo.drama.comic.ComicRegionEditReport? = null
        val updated = paidChapter(NovelAgentComicTools.TOOL_REGENERATE_COMIC_PANEL,
            "${config.modelName} · 局部重绘分格", est, current) {
            pipeline.generatePanelRegionEdit(
                projectId = pid,
                chapterId = current.id,
                expectedChapter = current,
                panelId = panelId,
                editInstruction = instruction,
                maskPngFile = maskPng,
                maskCoverageDescription = regionSummary,
                characterPortraitMap = ctx.characterPortraitMap,
                sceneReferenceMap = ctx.sceneReferenceMap,
                characterAppearanceAnchors = ctx.characterAppearanceAnchors,
                sceneConsistencyAnchors = ctx.sceneConsistencyAnchors,
                referenceContext = ComicRenderReferenceContext.from(ctx),
                seed = null,
                qualityGate = gate,
                qualityLlmProfile = vision?.first,
                qualityApiKey = vision?.second.orEmpty(),
                onRegionEditResolved = { regionReport = it }
            )
        }
        currentCoroutineContext()[ComicCallBudget]?.verify()
        activeComicChapter = updated
        refreshComicSummaries(store)
        val result = updated.panels.single { it.id == panelId }
        val succeeded = withContext(Dispatchers.IO) { result.isUsable() } &&
            result.revision > expected.revision &&
            result.imagePath.isNotBlank() &&
            result.imagePath != expected.imagePath &&
            result.failureReason.isBlank() &&
            regionReport?.succeeded != false
        check(succeeded) {
            val reason = result.failureReason.ifBlank {
                result.errorMessage.ifBlank {
                    regionReport?.message?.takeIf { it.isNotBlank() } ?: "未生成新的局部重绘版本，原图已保留"
                }
            }
            "局部重绘未成功：$reason"
        }
        val report = regionReport
        val successNotice = if (report != null) {
            val base = report.message.ifBlank {
                when {
                    report.fullFrameRefinement -> "未检测到有效涂抹选区，已按整图重绘"
                    report.mode == com.huangguo.drama.comic.ComicRegionEditMode.MASK_NATIVE -> "蒙版原生编辑完成"
                    else -> "参考重绘完成"
                }
            }
            "$base（旧图已保留在历史记录）"
        } else {
            "局部重绘已完成（旧图已保留在历史记录）"
        }
        Toast.makeText(context, successNotice, Toast.LENGTH_LONG).show()
    }
}

internal suspend fun AgentComicRuntime.configuredImageGenerationConcurrency(): Int =
    repository.resolveImageGenerationConcurrency().coerceIn(1, ImageModelConfig.MAX_CONCURRENCY_LIMIT)

internal fun AgentComicRuntime.generatePanelCandidates(panelId: String, count: Int) {
    val pipeline = comicGenerationPipeline ?: return
    val store = comicBookStore ?: return
    val current = activeComicChapter ?: return
    launchComicTask("多方案抽卡", paid = true) { progress ->
        val expectedPanel = current.panels.single { it.id == panelId }
        val oldCandidateIds = expectedPanel.candidates.map { it.id }.toSet()
        val config = repository.resolveImageConfigForProject(pid)
        val ctx = currentComicContext(current)
        val vision = if (current.enableQualityGate && comicRequiresVision) modelSlotStore.resolveProfileWithApiKey(AgentModelSlot.VISION) else null
        val gate = if (current.enableQualityGate) ComicQualityGate(llmBackend = agentClient) else null
        val est = count * (repository.estimateImageCallCostCny(config) +
            ComicGenerationPipeline.estimateVisionCheckCny(expectedPanel, vision))
        progress("正在绘制 ${count} 套候选方案…")
        val updated = paidChapter(
            NovelAgentComicTools.TOOL_RENDER_COMIC_PANELS,
            "${config.modelName} · 抽卡 ${count} 张候选方案",
            est, current
        ) {
            pipeline.generatePanelCandidates(
                projectId = pid,
                chapterId = current.id,
                expectedChapter = current,
                panelId = panelId,
                candidateCount = count,
                characterPortraitMap = ctx.characterPortraitMap,
                sceneReferenceMap = ctx.sceneReferenceMap,
                characterAppearanceAnchors = ctx.characterAppearanceAnchors,
                sceneConsistencyAnchors = ctx.sceneConsistencyAnchors,
                referenceContext = ComicRenderReferenceContext.from(ctx),
                baseSeed = null,
                qualityGate = gate,
                qualityLlmProfile = vision?.first,
                qualityApiKey = vision?.second.orEmpty(),
                maxConcurrency = configuredImageGenerationConcurrency()
            )
        }
        currentCoroutineContext()[ComicCallBudget]?.verify()
        activeComicChapter = updated
        refreshComicSummaries(store)
        val updatedPanel = updated.panels.single { it.id == panelId }
        val fresh = updatedPanel.candidates.filter { it.id !in oldCandidateIds }
        val succeeded = fresh.size == count && withContext(Dispatchers.IO) {
            fresh.all { it.imagePath.isNotBlank() && ComicExporter.isDecodableImage(File(it.imagePath)) }
        }
        check(succeeded) {
            "候选图批次结束：已生成并保留 ${fresh.size}/$count 张，失败或跳过 ${maxOf(count - fresh.size, 0)} 张；可检查绘图模型设置后重试"
        }
        val visionScored = fresh.count {
            it.qualityStatus == ComicQualityStatus.VISION_PASSED ||
                it.qualityStatus == ComicQualityStatus.VISION_FAILED
        }
        val localOnly = fresh.count { it.qualityStatus == ComicQualityStatus.LOCAL_ONLY }
        val errors = fresh.count { it.qualityStatus == ComicQualityStatus.VISION_ERROR }
        val scoreNote = buildList {
            if (visionScored > 0) add("视觉评分 $visionScored 张")
            if (localOnly > 0) add("仅本地基础检查 $localOnly 张")
            if (errors > 0) add("视觉检查异常，$errors 张未评分")
            if (isEmpty()) add("未评分（未启用视觉检查）")
        }.joinToString("，")
        Toast.makeText(
            context,
            "已生成 ${fresh.size} 张候选图（$scoreNote），请在对比框挑选正式版本",
            Toast.LENGTH_LONG
        ).show()
    }
}

internal fun AgentComicRuntime.retryAllBookFailedPanels(confirmed: ComicBookRetryPlan) {
    val pipeline = comicGenerationPipeline ?: return
    val store = comicBookStore ?: return
    launchComicTask("重试全书实际失败分格", paid = true) { progress ->
        val (all, plan) = withContext(Dispatchers.IO) {
            val current = store.archiveChapters(pid)
            current to buildComicBookRetryPlan(current, comicRequiresVision)
        }
        check(plan.versions == confirmed.versions && plan.failedItems == confirmed.failedItems) {
            "失败分格或稿件已变化，请重新核对重试范围"
        }
        val skippedByCategory = plan.items
            .filter { it.category != ComicRetryCategory.FAILED }
            .groupingBy { it.category }
            .eachCount()
        val skippedPanels = plan.items.count { it.category != ComicRetryCategory.FAILED }
        val failedItems = plan.failedItems
        if (failedItems.isEmpty()) {
            val skippedCategories = plan.items.groupingBy { it.category }.eachCount()
            comicBookRetryReport = ComicBookRetryReport(
                attemptedPanels = 0,
                succeededPanels = 0,
                failedPanels = 0,
                skippedPanels = plan.items.size,
                skippedByCategory = skippedCategories,
                failureMessages = if (plan.items.isNotEmpty()) {
                    listOf("没有实际失败分格；待审/未选/待重绘分格已跳过")
                } else emptyList(),
                remainingFailedPanels = 0
            )
            Toast.makeText(context, "当前没有实际失败的分格可重试", Toast.LENGTH_LONG).show()
            return@launchComicTask
        }
        val targetsByChapter = plan.defaultTargetPanelIdsByChapter()
        val targetChapters = all
            .filter { ch -> targetsByChapter[ch.id]?.isNotEmpty() == true }
            .sortedWith(comicReadingOrder)
        val config = repository.resolveImageConfigForProject(pid)
        val imageCost = repository.estimateImageCallCostCny(config)
        val estimates = retryEstimates(plan, all, imageCost)
        val succeededIds = mutableListOf<String>()
        val failedIds = mutableListOf<String>()
        val failureMessages = mutableListOf<String>()
        for (ch in targetChapters) {
            val targetIds = targetsByChapter[ch.id].orEmpty()
            if (targetIds.isEmpty()) continue
            val ctx = currentComicContext(ch)
            val vision = if (ch.enableQualityGate && comicRequiresVision) modelSlotStore.resolveProfileWithApiKey(AgentModelSlot.VISION) else null
            val gate = if (ch.enableQualityGate) ComicQualityGate(llmBackend = agentClient) else null
            val est = estimates.getValue(ch.id)
            suspend fun isPanelFixed(panel: ComicPanel?): Boolean = withContext(Dispatchers.IO) {
                panel != null && panel.status == ComicPanelStatus.READY && !panel.needsRedraw &&
                    panel.failureReason.isBlank() && panel.meetsQuality(gate, vision?.first)
            }
            try {
                val rendered = paidChapter(
                    NovelAgentComicTools.TOOL_RENDER_COMIC_PANELS,
                    "重试第 ${ch.chapterNumber} 话实际失败分格（${targetIds.size}格）",
                    est,
                    ch
                ) {
                    check(repository.resolveImageConfigForProject(pid).sameBillingRoute(config)) { "绘图模型已变化，请重新核对模型设置" }
                    progress("正在重试第 ${ch.chapterNumber} 话 ${targetIds.size} 格实际失败分格…")
                    pipeline.renderChapterPanels(
                        projectId = pid,
                        chapterId = ch.id,
                        expectedChapter = ch,
                        characterPortraitMap = ctx.characterPortraitMap,
                        sceneReferenceMap = ctx.sceneReferenceMap,
                        characterAppearanceAnchors = ctx.characterAppearanceAnchors,
                        sceneConsistencyAnchors = ctx.sceneConsistencyAnchors,
                        referenceContext = ComicRenderReferenceContext.from(ctx),
                        seed = ch.seed,
                        qualityGate = gate,
                        qualityLlmProfile = vision?.first,
                        qualityApiKey = vision?.second.orEmpty(),
                        autoHealFailedPanels = ch.enableQualityGate,
                        maxConcurrency = configuredImageGenerationConcurrency(),
                        panelIds = targetIds
                    )
                }
                val panelById = rendered.panels.associateBy { it.id }
                targetIds.forEach { panelId ->
                    val panel = panelById[panelId]
                    if (isPanelFixed(panel)) {
                        succeededIds += panelId
                    } else {
                        failedIds += panelId
                        val reason = panel?.failureReason?.takeIf { it.isNotBlank() }
                            ?: panel?.errorMessage?.takeIf { it.isNotBlank() }
                            ?: "重试后仍未生成可用成图"
                        failureMessages += "第 ${ch.chapterNumber} 话第 ${(panel?.panelIndex ?: 0) + 1} 格：$reason"
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (err: Exception) {
                err.rethrowComicStop()
                val latestById = try {
                    withContext(Dispatchers.IO) { store.loadChapter(pid, ch.id) }
                        ?.panels?.associateBy { it.id }.orEmpty()
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Exception) {
                    emptyMap()
                }
                targetIds.forEach { panelId ->
                    val panel = latestById[panelId]
                    if (isPanelFixed(panel)) {
                        succeededIds += panelId
                    } else {
                        failedIds += panelId
                        val panelNo = (panel?.panelIndex
                            ?: ch.panels.firstOrNull { it.id == panelId }?.panelIndex)?.let { it + 1 }
                        failureMessages += "第 ${ch.chapterNumber} 话《${ch.title}》" +
                            (panelNo?.let { "第 $it 格" } ?: panelId) +
                            "：${err.message ?: "重试失败"}"
                    }
                }
            }
        }
        val remainingFailed = withContext(Dispatchers.IO) {
            buildComicBookRetryPlan(store.archiveChapters(pid), comicRequiresVision).count(ComicRetryCategory.FAILED)
        }
        val report = ComicBookRetryReport(
            attemptedPanels = failedItems.size,
            succeededPanels = succeededIds.size,
            failedPanels = failedIds.size,
            skippedPanels = skippedPanels,
            skippedByCategory = skippedByCategory,
            failureMessages = failureMessages,
            succeededPanelIds = succeededIds,
            failedPanelIds = failedIds,
            remainingFailedPanels = remainingFailed
        )
        comicBookRetryReport = report
        reloadComicChapters(activeComicChapter?.id)
        Toast.makeText(context, "重试完成：${report.summaryText()}", Toast.LENGTH_LONG).show()
    }
}

internal suspend fun AgentComicRuntime.estimateBookRetryCostCny(plan: ComicBookRetryPlan): Double? {
    val store = comicBookStore ?: return null
    return withContext(Dispatchers.IO) {
        val config = comicImageConfig()
        retryEstimates(plan, store.archiveChapters(pid), repository.estimateImageCallCostCny(config)).values.sum()
    }
}

internal fun AgentComicRuntime.exportPublishBundle(expected: ComicPublicationSelection, action: ComicPublishBundleAction, config: ComicBookPublishConfig) {
    if (action == ComicPublishBundleAction.EDITABLE_PROJECT_BUNDLE) {
        backupComicProject(config.seriesTitle.ifBlank { activeProject?.title.orEmpty() }, publication = true)
        return
    }
    val store = comicBookStore
    val pipeline = comicGenerationPipeline
    if (store == null || pipeline == null || !ComicPublishManifest.isSafeProjectId(pid)) {
        state.publicationExport = ComicPublicationExportState(error =
            if (store == null || pipeline == null) "漫画导出服务不可用"
            else "工程 ID 含有不支持的文件名字符，无法导出"
        )
        return
    }
    fun startBundleExport() {
        launchComicTask("发行打包导出", publication = true) { progress ->
            val requireVision = comicRequiresVision
            val chapters = withContext(Dispatchers.IO) {
                val current = expected.reload(store, pid)
                val coverPath = when (action) {
                    ComicPublishBundleAction.UNLETTERED_RAW_ZIP,
                    ComicPublishBundleAction.LAYERED_EXPORT_ZIP,
                    ComicPublishBundleAction.OFFLINE_HTML -> ""
                    else -> config.customCoverPath
                }
                ComicPublishPreflightChecker.requireReady(
                    current, config.allowOldImages, requireVision,
                    customCoverPath = coverPath,
                    requireUniformReadingDirection = action == ComicPublishBundleAction.STANDARD_PDF_CBZ
                )
                current
            }
            require(chapters.isNotEmpty()) { "请选择至少一个章节后导出" }
            val exportDir = File(context.filesDir, "agent_comics/$pid/exports_center").apply { mkdirs() }
            val safeName = ComicPublishManifest.sanitizeZipFileName(
                config.seriesTitle.ifBlank { activeProject?.title ?: "comic" },
                "comic"
            ).take(60)
            if (action == ComicPublishBundleAction.STANDARD_PDF_CBZ) {
                progress("正在合成标准合集 PDF / CBZ…")
                val result = withContext(Dispatchers.IO) {
                    pipeline.composeOmnibusExport(
                        projectId = pid,
                        chapterIds = config.orderedChapterIds.ifEmpty { chapters.map { it.id } }.also { ids ->
                            require(ids.size == chapters.size && ids.toSet() == chapters.map { it.id }.toSet()) {
                                "待发行话次已变化，请重新选择"
                            }
                        },
                        omnibusTitle = config.seriesTitle.ifBlank { activeProject?.title.orEmpty() },
                        exportPdf = config.exportPdf,
                        exportCbz = config.exportCbz,
                        includeCoverAndToc = config.includeCoverAndToc,
                        authorWatermark = config.authorName,
                        publishConfig = config,
                        requireVision = requireVision,
                        expectedChapters = chapters,
                        allPrimaries = expected.allPrimaries
                    )
                }
                omnibusFiles = listOf(result.exportedPdfPath, result.exportedCbzPath)
                    .filter { it.isNotBlank() }.map(::File)
                withContext(Dispatchers.IO) {
                    check(omnibusFiles.isNotEmpty() && omnibusFiles.all(ComicShareHelper::isSafeExportFile)) {
                        "标准合集导出校验失败，请重新导出"
                    }
                }
                completePublicationExport(omnibusFiles, "标准发行包已合成，可打开或分享 PDF / CBZ")
            } else {
                val renderer = ComicPageRenderer()
                progress("正在打包 ${action.label}…")
                val ext = if (action == ComicPublishBundleAction.OFFLINE_HTML) "html" else "zip"
                val outFile = File(exportDir, "${safeName}_${action.name.lowercase()}_${System.currentTimeMillis()}.$ext")
                var completed = false
                try {
                    val producedFile = withContext(Dispatchers.IO) {
                        withComicCancellation {
                            when (action) {
                                ComicPublishBundleAction.UNLETTERED_RAW_ZIP ->
                                    ComicPublishExporter.exportUnletteredZip(chapters, renderer, outFile, config, requireVision = requireVision)
                                ComicPublishBundleAction.LAYERED_EXPORT_ZIP ->
                                    ComicPublishExporter.exportLayeredZip(chapters, renderer, outFile, config, requireVision = requireVision)
                                ComicPublishBundleAction.WEBTOON_ZIP ->
                                    ComicPublishExporter.exportPlatformRenamedPanelsZip(chapters, renderer, outFile, config, asWebtoon = true, requireVision = requireVision)
                                ComicPublishBundleAction.RENAMED_FLAT_ZIP ->
                                    ComicPublishExporter.exportPlatformRenamedPanelsZip(chapters, renderer, outFile, config, requireVision = requireVision)
                                ComicPublishBundleAction.OFFLINE_HTML ->
                                    ComicPublishExporter.exportOfflineHtml(chapters, renderer, outFile, config, requireVision = requireVision)
                                ComicPublishBundleAction.EDITABLE_PROJECT_BUNDLE,
                                ComicPublishBundleAction.STANDARD_PDF_CBZ -> error("当前导出类型不是成品交付包")
                            }
                        }
                    }
                    progress("正在校验并保存到下载目录…")
                    val saved = withContext(Dispatchers.IO) {
                        val ctx = coroutineContext
                        expected.reload(store, pid)
                        check(ComicShareHelper.isSafeExportFile(producedFile)) { "导出产物校验失败，请重新导出" }
                        ComicShareHelper.saveDocumentToDownloads(context, producedFile, displayName = producedFile.name) {
                            ctx.ensureActive()
                        }
                    }
                    completePublicationExport(listOf(producedFile), formatComicDocumentDelivery(action.label, producedFile, saved))
                    completed = true
                } finally {
                    if (!completed) withContext(kotlinx.coroutines.NonCancellable + Dispatchers.IO) {
                        outFile.delete()
                        ComicPublishManifest.manifestFileFor(outFile).delete()
                    }
                }
            }
        }
    }
    if (action == ComicPublishBundleAction.STANDARD_PDF_CBZ) {
        startBundleExport()
    } else {
        runWithLegacyStoragePermission { startBundleExport() }
    }
}
