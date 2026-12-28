package com.huangguo.drama.ui.agent

import android.widget.Toast
import com.huangguo.drama.agent.AgentModelSlot
import com.huangguo.drama.agent.ComicCallBudget
import com.huangguo.drama.agent.NovelAgentComicTools
import com.huangguo.drama.comic.ComicGenerationPipeline
import com.huangguo.drama.comic.ComicPanelStatus
import com.huangguo.drama.comic.ComicQualityGate
import com.huangguo.drama.comic.ComicRenderReferenceContext
import com.huangguo.drama.comic.ComicQualityStatus
import com.huangguo.drama.comic.canInspectDrawing
import com.huangguo.drama.comic.hasReadableImage
import com.huangguo.drama.comic.isUsable
import com.huangguo.drama.comic.meetsQuality
import com.huangguo.drama.comic.needsVisionReview
import com.huangguo.drama.data.estimateImageCallCostCny
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext

internal fun AgentComicRuntime.regenerateComicPanel(panelId: String, promptOverride: String?) {
    val pipeline = comicGenerationPipeline ?: return
    val store = comicBookStore ?: return
    val current = activeComicChapter ?: return
    launchComicTask("单格重绘", paid = true) { progress ->
        val expected = checkNotNull(current.panels.singleOrNull { it.id == panelId }) { "目标分格不存在或已删除" }
        val config = withContext(Dispatchers.IO) { repository.resolveImageConfigForProject(pid) }
        val ctx = currentComicContext(current)
        val suggested = ComicGenerationPipeline.suggestedRepairPromptFor(expected)
        val useGate = current.enableQualityGate || (promptOverride != null && promptOverride == suggested)
        val vision = if (useGate && comicRequiresVision) withContext(Dispatchers.IO) {
            modelSlotStore.resolveProfileWithApiKey(AgentModelSlot.VISION)
        } else null
        val gate = if (useGate) ComicQualityGate(llmBackend = agentClient) else null
        val visionCost = ComicGenerationPipeline.estimateVisionCheckCny(expected, vision,
            promptOverride?.takeIf { it.isNotBlank() } ?: expected.visualPrompt)
        val attempts = if (current.enableQualityGate) 2 else 1
        val label = "${config.modelName} · 《${current.title}》第 ${expected.panelIndex + 1} 格重绘"
        progress(label)
        val updated = paidChapter(
            NovelAgentComicTools.TOOL_REGENERATE_COMIC_PANEL,
            label,
            attempts * (2 * repository.estimateImageCallCostCny(config) + visionCost),
            current
        ) {
            pipeline.regenerateSinglePanel(
                projectId = pid,
                chapterId = current.id,
                expectedChapter = current,
                panelId = panelId,
                promptOverride = promptOverride,
                characterPortraitMap = ctx.characterPortraitMap,
                sceneReferenceMap = ctx.sceneReferenceMap,
                characterAppearanceAnchors = ctx.characterAppearanceAnchors,
                sceneConsistencyAnchors = ctx.sceneConsistencyAnchors,
                referenceContext = ComicRenderReferenceContext.from(ctx),
                seed = current.seed,
                qualityGate = gate,
                qualityLlmProfile = vision?.first,
                qualityApiKey = vision?.second.orEmpty(),
                autoHealFailedPanels = current.enableQualityGate
            )
        }
        currentCoroutineContext()[ComicCallBudget]?.verify()
        activeComicChapter = updated
        refreshComicSummaries(store)
        val result = checkNotNull(updated.panels.singleOrNull { it.id == panelId }) { "重绘结果中未找到目标分格" }
        if (result.revision > expected.revision && result.needsVisionReview() &&
            withContext(Dispatchers.IO) { result.hasReadableImage() }) {
            Toast.makeText(context, "已保留底图，请仅补做视觉质检，无需重绘", Toast.LENGTH_LONG).show()
            return@launchComicTask
        }
        check(withContext(Dispatchers.IO) { result.isUsable() } && result.revision > expected.revision &&
            result.imagePath.isNotBlank() && result.failureReason.isBlank()) {
            result.failureReason.ifBlank { result.errorMessage.ifBlank { "未生成新图片" } }
        }
        Toast.makeText(context, "该分格已重绘完成", Toast.LENGTH_SHORT).show()
    }
}

internal fun AgentComicRuntime.composeComicPages() {
    val pipeline = comicGenerationPipeline ?: return
    val store = comicBookStore ?: return
    val current = activeComicChapter ?: return
    launchComicTask("合成页漫") { progress ->
        progress("正在本地合成《${current.title}》…")
        val composed = withContext(Dispatchers.IO) {
            pipeline.composeAndExportChapter(pid, current.id, requireVision = comicRequiresVision, expectedChapter = current)
        }
        currentCoroutineContext()[ComicCallBudget]?.verify()
        activeComicChapter = composed
        refreshComicSummaries(store)
        Toast.makeText(context, "页漫排版已合成", Toast.LENGTH_LONG).show()
    }
}

internal fun AgentComicRuntime.renderMissingComicPanels() {
    val pipeline = comicGenerationPipeline ?: return
    val store = comicBookStore ?: return
    val current = activeComicChapter ?: return
    launchComicTask("补绘分格", paid = true) { progress ->
        val vision = if (current.enableQualityGate && comicRequiresVision) withContext(Dispatchers.IO) {
            modelSlotStore.resolveProfileWithApiKey(AgentModelSlot.VISION)
        } else null
        val gate = if (current.enableQualityGate) ComicQualityGate(llmBackend = agentClient) else null
        val missingPanels = withContext(Dispatchers.IO) { current.panels.filter { it.needsRedraw || !it.meetsQuality(gate, vision?.first) } }
        if (missingPanels.isEmpty()) {
            Toast.makeText(context, "本话没有待补绘分格", Toast.LENGTH_SHORT).show()
            return@launchComicTask
        }
        val config = withContext(Dispatchers.IO) { repository.resolveImageConfigForProject(pid) }
        val ctx = currentComicContext(current)
        val estimate = withContext(Dispatchers.IO) { ComicGenerationPipeline.estimateChapterRenderAndRepairCostCny(
            panels = missingPanels,
            imageCostCny = repository.estimateImageCallCostCny(config),
            enableQualityGate = current.enableQualityGate,
            visionProfile = vision?.first,
            visionApiKey = vision?.second.orEmpty()
        ) }
        val label = "${config.modelName} · 《${current.title}》补绘/重绘 ${missingPanels.size} 格"
        progress(label)
        val composed = paidChapter(
            NovelAgentComicTools.TOOL_RENDER_COMIC_PANELS,
            label,
            estimate,
            current
        ) {
            val rendered = pipeline.renderChapterPanels(
                projectId = pid,
                chapterId = current.id,
                expectedChapter = current,
                characterPortraitMap = ctx.characterPortraitMap,
                onProgress = { done, total, _ -> progress("$label ($done/$total)…") },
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
                panelIds = missingPanels.mapTo(mutableSetOf()) { it.id }
            )
            if (rendered.panels.all { !it.needsRedraw && it.meetsQuality(gate, vision?.first) }) {
                pipeline.composeAndExportChapter(pid, rendered.id, requireVision = comicRequiresVision, expectedChapter = rendered)
            } else rendered
        }
        currentCoroutineContext()[ComicCallBudget]?.verify()
        activeComicChapter = composed
        refreshComicSummaries(store)
        val unfinished = withContext(Dispatchers.IO) {
            composed.panels.filter { it.needsRedraw || !it.meetsQuality(gate, vision?.first) }
        }
        val review = unfinished.count { !it.needsRedraw && it.status == ComicPanelStatus.READY && it.needsVisionReview() }
        val message = when {
            unfinished.isEmpty() -> "漫画页面合成完成"
            review > 0 -> "仍有 ${unfinished.size} 格未完成，其中 $review 格已留底图，请仅补做视觉质检"
            else -> "仍有 ${unfinished.size} 格未完成，请检查失败原因"
        }
        Toast.makeText(context, message, Toast.LENGTH_LONG).show()
    }
}

internal fun AgentComicRuntime.inspectComicQuality(autoHeal: Boolean, panelId: String?) {
    val pipeline = comicGenerationPipeline ?: return
    val store = comicBookStore ?: return
    val current = activeComicChapter ?: return
    launchComicTask(if (autoHeal) "视觉质检并自愈" else "画质体检", paid = true) { progress ->
        val ctx = currentComicContext(current)
        val configuredVision = withContext(Dispatchers.IO) { modelSlotStore.resolveProfileWithApiKey(AgentModelSlot.VISION) }
        val vision = configuredVision.takeIf { comicRequiresVision }
        val effectiveVision = if (panelId != null) configuredVision else vision
        val gate = ComicQualityGate(llmBackend = agentClient)
        val config = withContext(Dispatchers.IO) { repository.resolveImageConfigForProject(pid) }
        val selected = withContext(Dispatchers.IO) {
            current.panels.filter { (panelId == null || it.id == panelId) && it.canInspectDrawing() }
        }
        check(selected.isNotEmpty()) { "暂无可检查的成图，待审、待选候选和待重绘分格已跳过" }
        val targetPanel = if (panelId != null) checkNotNull(selected.singleOrNull()) { "目标分格不存在或已变化" } else null
        if (targetPanel != null) {
            val panel = targetPanel
            check(!autoHeal && (panel.needsVisionReview() || panel.qualityStatus == ComicQualityStatus.NOT_CHECKED)) {
                "分格已变化，请刷新后重新选择"
            }
            check(withContext(Dispatchers.IO) { panel.hasReadableImage() }) { "底图缺失或损坏，请先恢复图片" }
            check(configuredVision != null) { "请先配置视觉模型，补检会沿用现有底图" }
            gate.requireAvailableForDrawing(configuredVision.first, configuredVision.second)
        }
        val ids = selected.mapTo(mutableSetOf()) { it.id }
        val compare = !autoHeal && panelId == null && vision != null && withContext(Dispatchers.IO) {
            com.huangguo.drama.comic.ComicBibleStore(store.rootFilesDir).loadBible(pid)?.compareVisionReferences == true
        }
        val inspectEstimate = withContext(Dispatchers.IO) {
            selected.filter { it.hasReadableImage() && (compare || (!gate.accepts(it, effectiveVision?.first) &&
                it.qualityStatus != ComicQualityStatus.VISION_FAILED)) }
                .sumOf { ComicGenerationPipeline.estimateVisionCheckCny(it, effectiveVision) }
        }
        val healEstimate = if (!autoHeal) 0.0 else {
            withContext(Dispatchers.IO) {
                ComicGenerationPipeline.estimateChapterRenderAndRepairCostCny(selected,
                    repository.estimateImageCallCostCny(config), true, vision?.first, vision?.second.orEmpty())
            }
        }
        val label = if (targetPanel != null) "《${current.title}》第 ${targetPanel.panelIndex + 1} 格仅补检，不重绘"
            else "《${current.title}》${if (autoHeal) "视觉质检并自愈" else "画质体检"} · ${ids.size} 格"
        progress(label)
        val updated = paidChapter(
            NovelAgentComicTools.TOOL_INSPECT_COMIC_QUALITY,
            label,
            if (autoHeal) healEstimate else inspectEstimate,
            current
        ) {
            val res = pipeline.renderChapterPanels(
                projectId = pid,
                chapterId = current.id,
                expectedChapter = current,
                characterPortraitMap = ctx.characterPortraitMap,
                onProgress = { done, total, _ -> progress("$label ($done/$total)…") },
                sceneReferenceMap = ctx.sceneReferenceMap,
                characterAppearanceAnchors = ctx.characterAppearanceAnchors,
                sceneConsistencyAnchors = ctx.sceneConsistencyAnchors,
                referenceContext = ComicRenderReferenceContext.from(ctx),
                seed = current.seed,
                qualityGate = gate,
                qualityLlmProfile = effectiveVision?.first,
                qualityApiKey = effectiveVision?.second.orEmpty(),
                autoHealFailedPanels = autoHeal,
                inspectExistingOnly = !autoHeal,
                recheckWithReferences = compare,
                maxConcurrency = configuredImageGenerationConcurrency(),
                panelIds = ids
            )
            if (autoHeal && res.panels.all { !it.needsRedraw && it.meetsQuality(gate, vision?.first) } && res.contentVersion != current.contentVersion) {
                pipeline.composeAndExportChapter(pid, res.id, requireVision = comicRequiresVision, expectedChapter = res)
            } else {
                res
            }
        }
        currentCoroutineContext()[ComicCallBudget]?.verify()
        activeComicChapter = updated
        refreshComicSummaries(store)
        val summary = qualitySummary(updated.panels.filter { it.id in ids })
        Toast.makeText(context, summary.ifBlank { "质检完成" }, Toast.LENGTH_LONG).show()
    }
}
