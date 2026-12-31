package com.huangguo.drama.comic

import com.huangguo.drama.domain.model.Episode
import kotlinx.serialization.Serializable
import java.util.Locale

// -----------------------------------------------------------------------------
// Feature 11: 全书制片计划 & 批量质检总览
// -----------------------------------------------------------------------------

@Serializable
data class ComicPlannedSubEpisode(
    val parentChapterNumber: Int,
    val subEpisodeIndex: Int,
    val subEpisodeTotal: Int,
    val title: String,
    val charRangeLabel: String = "",
    val startCharIndex: Int = 0,
    val endCharIndex: Int = 0,
    val charCount: Int = 0,
    val estimatedPanels: Int = 0,
    val pendingPanels: Int = 0,
    val estimatedCostCny: Double = 0.0,
    val alreadyComicized: Boolean = false,
    val readyPanels: Int = 0,
    val totalExistingPanels: Int = 0,
    val existingChapterId: String = "",
    val existingChapterTitle: String = "",
    val existingCreatedAtMs: Long? = null,
    val existingContentVersion: Long? = null,
    val sourceFingerprint: String = "",
    val completedBranchIds: List<String> = emptyList()
)

@Serializable
data class ComicProductionSettings(
    val format: ComicFormat = ComicFormat.WEBTOON_STRIP,
    val artStyle: ComicArtStyle = ComicArtStyle.ANIME_CEL,
    val readingDirection: ComicReadingDirection = ComicReadingDirection.LTR,
    val targetPanelCount: Int? = null,
    val enableQualityGate: Boolean = false,
    val selectedCharacterNames: List<String>? = null,
    val seed: Long? = null,
    val aspectOverride: ComicPanelAspect? = ComicPanelAspect.WIDE_16_9,
    val draftOnly: Boolean = false,
    val maxBudgetCny: Double = 0.0,
    val splitUltraLongChapters: Boolean = true
)

@Serializable
data class ComicBookPlanItem(
    val episodeNumber: Int,
    val title: String,
    val charCount: Int,
    val subEpisodesCount: Int,
    val estimatedPanels: Int,
    val estimatedCostCny: Double,
    val alreadyComicized: Boolean,
    val readyPanels: Int = 0,
    val totalExistingPanels: Int = 0,
    val pendingSubEpisodes: Int = 0,
    val subEpisodes: List<ComicPlannedSubEpisode> = emptyList()
)

@Serializable
data class ComicSuggestedBatchChunk(
    val label: String,
    val chapterNumbers: List<Int>,
    val estimatedPanels: Int,
    val estimatedCostCny: Double
)

@Serializable
data class ComicBookProductionPlan(
    val projectId: String,
    val totalBookEpisodes: Int,
    val coveredEpisodes: Int,
    val pendingEpisodes: Int,
    val totalEstimatedPanels: Int,
    val totalEstimatedCostCny: Double,
    val items: List<ComicBookPlanItem>,
    val suggestedBatches: List<ComicSuggestedBatchChunk>,
    val productionSettings: ComicProductionSettings = ComicProductionSettings(),
    val maxBudgetCny: Double = 0.0
) {
    fun matchesSelectedProduction(confirmed: ComicBookProductionPlan, chapterNumbers: List<Int>): Boolean {
        val selected = chapterNumbers.toSet()
        if (projectId != confirmed.projectId || selected.isEmpty() || items.map { it.episodeNumber }.toSet() != selected ||
            productionSettings.copy(maxBudgetCny = 0.0) != confirmed.productionSettings.copy(maxBudgetCny = 0.0)) return false
        val expected = confirmed.items.filter { it.episodeNumber in selected }
        return items.size == expected.size && items.indices.all { index ->
            items[index].withoutEstimates() == expected[index].withoutEstimates()
        }
    }

    private fun ComicBookPlanItem.withoutEstimates() = copy(
        estimatedCostCny = 0.0,
        subEpisodes = subEpisodes.map { it.copy(estimatedCostCny = 0.0) }
    )
}

@Serializable
data class ComicQualityProblemItem(
    val chapterId: String,
    val chapterNumber: Int,
    val chapterTitle: String,
    val panelId: String,
    val panelIndex: Int,
    val score: Int,
    val status: ComicQualityStatus,
    val reason: String,
    val needsRedraw: Boolean
)

@Serializable
data class ComicProjectQualityReport(
    val projectId: String,
    val totalChapters: Int,
    val totalPanels: Int,
    val readyPanels: Int,
    val failedPanels: Int,
    val pendingOrRedrawPanels: Int,
    val uncheckedPanels: Int,
    val averageScore: Int,
    val problemItems: List<ComicQualityProblemItem>
)

object ComicBookPlanner {

    private val settingsMemory = java.util.concurrent.ConcurrentHashMap<String, ComicProductionSettings>()

    fun rememberProductionSettings(projectId: String, settings: ComicProductionSettings) {
        if (projectId.isNotBlank()) settingsMemory[projectId] = settings
    }

    fun rememberProductionSettings(
        projectId: String,
        format: ComicFormat,
        artStyle: ComicArtStyle,
        readingDirection: ComicReadingDirection,
        targetPanelCount: Int?,
        enableQualityGate: Boolean,
        selectedCharacterNames: List<String>?,
        seed: Long?,
        aspectOverride: ComicPanelAspect?,
        draftOnly: Boolean,
        maxBudgetCny: Double,
        splitUltraLongChapters: Boolean = true
    ) {
        rememberProductionSettings(
            projectId,
            ComicProductionSettings(
                format = format,
                artStyle = artStyle,
                readingDirection = readingDirection,
                targetPanelCount = targetPanelCount,
                enableQualityGate = enableQualityGate,
                selectedCharacterNames = selectedCharacterNames,
                seed = seed,
                aspectOverride = aspectOverride,
                draftOnly = draftOnly,
                maxBudgetCny = maxBudgetCny.coerceAtLeast(0.0),
                splitUltraLongChapters = splitUltraLongChapters
            )
        )
    }

    fun rememberedProductionSettings(projectId: String): ComicProductionSettings? =
        settingsMemory[projectId]

    private fun resolveProductionSettings(
        projectId: String,
        existingChapters: List<ComicChapter>,
        requested: ComicProductionSettings?,
        maxBudgetCny: Double
    ): ComicProductionSettings {
        val budgetOverride = if (maxBudgetCny.isFinite() && maxBudgetCny > 0.0) maxBudgetCny else null
        val base = requested ?: rememberedProductionSettings(projectId)
        if (base != null) {
            val cap = budgetOverride ?: base.maxBudgetCny
            return base.copy(maxBudgetCny = cap.coerceAtLeast(0.0))
        }
        val template = existingChapters
            .filter { it.panels.isNotEmpty() && it.isPrimaryEdition }
            .maxWithOrNull(compareBy<ComicChapter>({ it.updatedAtMs }, { it.createdAtMs }, { it.id }))
        val defaults = ComicProductionSettings()
        if (template == null) {
            return defaults.copy(maxBudgetCny = (budgetOverride ?: 0.0).coerceAtLeast(0.0))
        }
        return defaults.copy(
            format = template.format,
            artStyle = template.artStyle,
            readingDirection = template.readingDirection,
            targetPanelCount = template.requestedPanelCount,
            enableQualityGate = template.enableQualityGate,
            selectedCharacterNames = template.selectedCharacterNames,
            seed = template.seed,
            aspectOverride = template.defaultAspect.takeUnless { template.mixedAspectRequested },
            maxBudgetCny = (budgetOverride ?: defaults.maxBudgetCny).coerceAtLeast(0.0)
        )
    }

    fun normalizeSourceText(text: String): String = text
        .replace("\r\n", "\n")
        .replace("\r", "\n")
        .trim()

    private fun pickExisting(candidates: List<ComicChapter>): ComicChapter? =
        candidates.minWithOrNull(
            compareBy<ComicChapter>(
                { !it.isPrimaryEdition },
                { -it.contentVersion },
                { -it.updatedAtMs },
                { it.id }
            )
        )

    /**
     * 旧稿的编号可能与真实的第 101 章等相撞。只按原章、分话槽位和正文复用主稿。
     * 顺序稳定且优先主版本 / 高内容版本 / 最近更新 / 稿件 ID。
     */
    fun findExistingChapterForPart(
        part: ComicEpisodeSplitPart,
        existingChapters: List<ComicChapter>,
        projectId: String? = null
    ): ComicChapter? {
        return pickExisting(matchingEditions(part, existingChapters, projectId).filter { it.isPrimaryEdition })
    }

    private fun matchingEditions(
        part: ComicEpisodeSplitPart, chapters: List<ComicChapter>, projectId: String?
    ): List<ComicChapter> {
        val split = part.subEpisodeTotal > 1
        val source = normalizeSourceText(part.text)
        if (source.isEmpty()) return emptyList()
        return chapters.filter { chapter ->
            (projectId == null || chapter.projectId == projectId) &&
                (chapter.parentChapterNumber ?: chapter.chapterNumber) == part.parentChapterNumber &&
                chapter.subEpisodeIndex == part.subEpisodeIndex.takeIf { split } &&
                chapter.subEpisodeTotal == part.subEpisodeTotal.takeIf { split } &&
                normalizeSourceText(chapter.sourceNovelText) == source
        }
    }

    fun sourceText(episode: Episode): String =
        episode.sourceNovelText.ifBlank { episode.synopsis }.trim()

    private fun partsForEpisode(
        episode: Episode,
        settings: ComicProductionSettings
    ): List<ComicEpisodeSplitPart> {
        val rawText = sourceText(episode)
        val title = episode.title.trim().ifBlank { "第 ${episode.episodeNumber} 话" }
        val splitParts = ComicScriptAdapter.splitChapterIntoEpisodes(
            chapterNumber = episode.episodeNumber,
            chapterTitle = episode.title,
            chapterText = rawText,
            targetPanelsPerEpisode = settings.targetPanelCount,
            splitUltraLongChapters = settings.splitUltraLongChapters
        )
        return if (splitParts.isNotEmpty()) splitParts else listOf(
            ComicEpisodeSplitPart(
                chapterNumber = episode.episodeNumber,
                displayLabel = "第 ${episode.episodeNumber} 话",
                title = title,
                text = "",
                startCharIndex = 0,
                endCharIndex = 0,
                estimatedPanels = settings.targetPanelCount?.coerceIn(4, ComicScriptAdapter.MAX_LLM_PANELS) ?: 6,
                parentChapterNumber = episode.episodeNumber,
                subEpisodeIndex = 1,
                subEpisodeTotal = 1,
                charRangeLabel = "全文 0 字"
            )
        )
    }

    private fun chapterMatchesSettings(chapter: ComicChapter, settings: ComicProductionSettings): Boolean =
        chapter.artStyle == settings.artStyle &&
            chapter.format == settings.format &&
            chapter.readingDirection == settings.readingDirection &&
            chapter.enableQualityGate == settings.enableQualityGate &&
            chapter.selectedCharacterNames?.map { it.trim().lowercase(Locale.ROOT) }?.filter { it.isNotEmpty() }?.toSet() ==
            settings.selectedCharacterNames?.map { it.trim().lowercase(Locale.ROOT) }?.filter { it.isNotEmpty() }?.toSet() &&
            chapter.seed == settings.seed &&
            ((!chapter.productionRequestRecorded && chapter.requestedPanelCount == null) ||
                chapter.requestedPanelCount == settings.targetPanelCount) &&
            chapter.mixedAspectRequested == (settings.aspectOverride == null) &&
            (chapter.mixedAspectRequested || chapter.defaultAspect == settings.aspectOverride)

    fun isExistingReusable(chapter: ComicChapter?, settings: ComicProductionSettings): Boolean =
        chapter != null && !chapter.truncated && chapter.panels.isNotEmpty() &&
            chapterMatchesSettings(chapter, settings)

    fun batchInput(part: ComicEpisodeSplitPart, matched: ComicChapter?, settings: ComicProductionSettings): ComicBatchChapterInput {
        val split = part.subEpisodeTotal > 1
        val draft = matched?.takeIf { it.isPrimaryEdition && isExistingReusable(it, settings) }
        if (draft == null) ComicScriptAdapter.completeChunks(part.text)
        return ComicBatchChapterInput(
            chapterNumber = part.chapterNumber, title = part.title, text = part.text,
            chapterId = draft?.id.orEmpty(),
            expectedCreatedAtMs = draft?.createdAtMs,
            expectedContentVersion = draft?.contentVersion,
            parentChapterNumber = part.parentChapterNumber.takeIf { split },
            subEpisodeIndex = part.subEpisodeIndex.takeIf { split },
            subEpisodeTotal = part.subEpisodeTotal.takeIf { split },
            sourceCharRangeLabel = if (split) part.charRangeLabel else ""
        )
    }

    private fun isPlannedPanelComplete(panel: ComicPanel, settings: ComicProductionSettings, requireVision: Boolean): Boolean {
        if (settings.draftOnly) return true
        return panel.isProductionReady(settings.enableQualityGate, requireVision)
    }

    private data class PartEvaluation(
        val matched: ComicChapter?,
        val totalExisting: Int,
        val readyPanels: Int,
        val pendingPanels: Int,
        val complete: Boolean,
        val reusable: Boolean,
        val completedBranchIds: List<String> = emptyList()
    )

    private fun evaluatePart(
        part: ComicEpisodeSplitPart,
        scopedExisting: List<ComicChapter>,
        projectId: String,
        settings: ComicProductionSettings,
        requireVision: Boolean
    ): PartEvaluation {
        val editions = matchingEditions(part, scopedExisting, projectId)
        val matched = pickExisting(editions.filter { it.isPrimaryEdition })
        val panels = matched?.panels.orEmpty()
        val totalExisting = panels.size
        val reusable = isExistingReusable(matched, settings)
        val pending = if (reusable) panels.filterNot { isPlannedPanelComplete(it, settings, requireVision) } else emptyList()
        // Existing images may need only a quality check. Keep the episode in the queue without
        // counting it as a fresh image request in the basic drawing quote.
        val pendingPanels = if (reusable) pending.count {
            it.needsRedraw || !it.hasReadableImage() || it.qualityStatus == ComicQualityStatus.VISION_FAILED
        } else part.estimatedPanels
        val complete = reusable && pending.isEmpty()
        if (!complete) {
            // A finished branch covers production only. Choosing a primary remains a separate user action.
            val branches = editions.filter { edition ->
                !edition.isPrimaryEdition && isExistingReusable(edition, settings) &&
                    edition.panels.all { isPlannedPanelComplete(it, settings, requireVision) }
            }.map { it.id }.sorted()
            if (branches.isNotEmpty()) return PartEvaluation(null, 0, 0, 0, complete = true,
                reusable = false, completedBranchIds = branches)
        }
        return PartEvaluation(
            matched = matched,
            totalExisting = totalExisting,
            readyPanels = if (reusable) totalExisting - pending.size else 0,
            pendingPanels = pendingPanels,
            complete = complete,
            reusable = reusable
        )
    }

    fun buildBookProductionPlan(
        projectId: String,
        episodes: List<Episode>,
        existingChapters: List<ComicChapter>,
        costPerPanelCny: Double = 0.15,
        dailyBudgetCapCny: Double = 5.0,
        productionSettings: ComicProductionSettings? = null,
        maxBudgetCny: Double = 0.0,
        requireVision: Boolean = false
    ): ComicBookProductionPlan {
        val sortedEps = episodes.filter { it.projectId == projectId }.sortedBy { it.episodeNumber }
        val scopedExisting = existingChapters.filter { it.projectId == projectId }
        val settings = resolveProductionSettings(projectId, scopedExisting, productionSettings, maxBudgetCny)
        val safeCostPerPanel = costPerPanelCny.coerceAtLeast(0.0)

        val items = sortedEps.map { ep ->
            val parts = partsForEpisode(ep, settings)
            val subPlans = parts.map { part ->
                val isBlankPart = part.text.isBlank()
                val evaluation = evaluatePart(part, scopedExisting, projectId, settings, requireVision)
                val matched = evaluation.matched
                val pendingPanels = if (isBlankPart) 0 else evaluation.pendingPanels
                val estCost = if (settings.draftOnly || isBlankPart) 0.0 else (pendingPanels * safeCostPerPanel).coerceAtLeast(0.0)
                ComicPlannedSubEpisode(
                    parentChapterNumber = ep.episodeNumber,
                    subEpisodeIndex = part.subEpisodeIndex,
                    subEpisodeTotal = part.subEpisodeTotal,
                    title = part.title,
                    charRangeLabel = part.charRangeLabel,
                    startCharIndex = part.startCharIndex,
                    endCharIndex = part.endCharIndex,
                    charCount = part.text.length,
                    estimatedPanels = if (isBlankPart) 0 else part.estimatedPanels,
                    pendingPanels = pendingPanels,
                    estimatedCostCny = estCost,
                    alreadyComicized = evaluation.complete,
                    completedBranchIds = evaluation.completedBranchIds,
                    readyPanels = evaluation.readyPanels,
                    totalExistingPanels = evaluation.totalExisting,
                    existingChapterId = if (evaluation.reusable) matched?.id.orEmpty() else "",
                    existingChapterTitle = if (evaluation.reusable) matched?.title.orEmpty() else "",
                    existingCreatedAtMs = matched?.createdAtMs,
                    existingContentVersion = matched?.contentVersion,
                    sourceFingerprint = java.util.UUID.nameUUIDFromBytes(part.text.toByteArray()).toString()
                )
            }
            val done = subPlans.isNotEmpty() && subPlans.all { it.alreadyComicized }
            ComicBookPlanItem(
                episodeNumber = ep.episodeNumber,
                title = ep.title.trim().ifBlank { "第 ${ep.episodeNumber} 话" },
                charCount = parts.lastOrNull()?.endCharIndex ?: 0,
                subEpisodesCount = parts.size,
                estimatedPanels = subPlans.sumOf { it.pendingPanels },
                estimatedCostCny = subPlans.sumOf { it.estimatedCostCny },
                alreadyComicized = done,
                readyPanels = subPlans.sumOf { it.readyPanels },
                totalExistingPanels = subPlans.sumOf { it.totalExistingPanels },
                pendingSubEpisodes = subPlans.count { it.charCount > 0 && !it.alreadyComicized },
                subEpisodes = subPlans
            )
        }

        val pendingItems = items.filter { it.pendingSubEpisodes > 0 }
        val suggestedBatches = buildList {
            if (pendingItems.isNotEmpty()) {
                val previewGroup = pendingItems.take(3)
                add(
                    ComicSuggestedBatchChunk(
                        label = "前 ${previewGroup.size} 章试制",
                        chapterNumbers = previewGroup.map { it.episodeNumber },
                        estimatedPanels = previewGroup.sumOf { it.estimatedPanels },
                        estimatedCostCny = previewGroup.sumOf { it.estimatedCostCny }
                    )
                )
            }
            if (pendingItems.size > 3 && dailyBudgetCapCny > 0.0) {
                var running = mutableListOf<ComicBookPlanItem>()
                var runningCost = 0.0
                var batchIdx = 1
                pendingItems.forEach { item ->
                    if (running.isNotEmpty() && runningCost + item.estimatedCostCny > dailyBudgetCapCny) {
                        add(
                            ComicSuggestedBatchChunk(
                                label = "按基础绘图费分组 #$batchIdx",
                                chapterNumbers = running.map { it.episodeNumber },
                                estimatedPanels = running.sumOf { it.estimatedPanels },
                                estimatedCostCny = runningCost
                            )
                        )
                        running = mutableListOf()
                        runningCost = 0.0
                        batchIdx++
                    }
                    running += item
                    runningCost += item.estimatedCostCny
                }
                if (running.isNotEmpty()) {
                    add(
                        ComicSuggestedBatchChunk(
                            label = "按基础绘图费分组 #$batchIdx",
                            chapterNumbers = running.map { it.episodeNumber },
                            estimatedPanels = running.sumOf { it.estimatedPanels },
                            estimatedCostCny = runningCost
                        )
                    )
                }
            }
        }

        val allSubEpisodes = items.flatMap { it.subEpisodes }.filter { it.charCount > 0 }
        return ComicBookProductionPlan(
            projectId = projectId,
            totalBookEpisodes = allSubEpisodes.size,
            coveredEpisodes = allSubEpisodes.count { it.alreadyComicized },
            pendingEpisodes = allSubEpisodes.count { !it.alreadyComicized },
            totalEstimatedPanels = pendingItems.sumOf { it.estimatedPanels },
            totalEstimatedCostCny = pendingItems.sumOf { it.estimatedCostCny },
            items = items,
            suggestedBatches = suggestedBatches,
            productionSettings = settings,
            maxBudgetCny = settings.maxBudgetCny
        )
    }

    /**
     * 根据当前计划重建指定源章号的待产子话输入，保留尚未完成子话的已有稿件 ID 与制作设置，
     * 避免整章重做或丢失手改草稿。
     */
    fun buildPendingBatchInputs(
        projectId: String,
        episodes: List<Episode>,
        existingChapters: List<ComicChapter>,
        chapterNumbers: Collection<Int>,
        productionSettings: ComicProductionSettings? = null,
        maxBudgetCny: Double = 0.0,
        requireVision: Boolean = false
    ): List<ComicBatchChapterInput> {
        val requested = chapterNumbers.toSet()
        if (requested.isEmpty()) return emptyList()
        val sortedEps = episodes
            .filter { it.projectId == projectId && it.episodeNumber in requested }
            .sortedBy { it.episodeNumber }
        val scopedExisting = existingChapters.filter { it.projectId == projectId }
        val settings = resolveProductionSettings(projectId, scopedExisting, productionSettings, maxBudgetCny)
        val result = mutableListOf<ComicBatchChapterInput>()
        for (ep in sortedEps) {
            val parts = partsForEpisode(ep, settings)
            for (part in parts) {
                if (part.text.isBlank()) continue
                val evaluation = evaluatePart(part, scopedExisting, projectId, settings, requireVision)
                if (evaluation.complete) continue
                result += batchInput(part, evaluation.matched, settings)
            }
        }
        return result
    }

    fun buildProjectQualityReport(
        projectId: String,
        chapters: List<ComicChapter>,
        requireVision: Boolean = false
    ): ComicProjectQualityReport {
        val scoped = chapters.filter { it.projectId == projectId }.sortedWith(comicReadingOrder)
        val problems = mutableListOf<ComicQualityProblemItem>()
        var totalPanels = 0
        var readyPanels = 0
        var failedPanels = 0
        var pendingOrRedraw = 0
        var unchecked = 0
        val scores = mutableListOf<Int>()

        scoped.forEach { ch ->
            ch.panels.sortedBy { it.panelIndex }.forEach { p ->
                totalPanels++
                val qualityPending = ch.enableQualityGate && !p.hasPassingScore(requireVision)
                val usable = p.isProductionReady(ch.enableQualityGate, requireVision)
                if (usable) readyPanels++
                if (p.status == ComicPanelStatus.FAILED || p.qualityStatus == ComicQualityStatus.VISION_FAILED) failedPanels++
                if (p.needsRedraw || p.status == ComicPanelStatus.PENDING || p.status == ComicPanelStatus.RENDERING) pendingOrRedraw++
                if (p.needsVisionReview() || p.qualityStatus == ComicQualityStatus.NOT_CHECKED ||
                    (qualityPending && requireVision && p.qualityStatus == ComicQualityStatus.LOCAL_ONLY)) unchecked++
                if (p.qualityScore > 0) scores += p.qualityScore

                if (!usable || p.qualityScore in 1 until ComicQualityGate.DEFAULT_PASS_THRESHOLD) {
                    problems += ComicQualityProblemItem(
                        chapterId = ch.id,
                        chapterNumber = ch.chapterNumber,
                        chapterTitle = ch.title,
                        panelId = p.id,
                        panelIndex = p.panelIndex,
                        score = p.qualityScore,
                        status = p.qualityStatus,
                        reason = when {
                            p.needsRedraw -> "提示词已修改待重绘"
                            p.failureReason.isNotBlank() -> p.failureReason
                            p.errorMessage.isNotBlank() -> p.errorMessage
                            p.status != ComicPanelStatus.READY -> "未完成生图"
                            !p.hasReadableImage() -> "成图缺失或损坏"
                            qualityPending && p.qualityStatus == ComicQualityStatus.NOT_CHECKED -> "尚未质检"
                            qualityPending && requireVision && p.qualityStatus == ComicQualityStatus.LOCAL_ONLY -> "仅本地检查，待视觉复核"
                            p.qualityStatus == ComicQualityStatus.VISION_ERROR -> "视觉质检异常，待复审"
                            p.qualityStatus == ComicQualityStatus.VISION_FAILED -> "视觉质检未通过"
                            p.needsVisionReview() -> "视觉评分偏低（${p.qualityScore}分），待复核"
                            !usable -> "成图缺失或损坏"
                            else -> "画质评分偏低(${p.qualityScore}分)"
                        },
                        needsRedraw = p.needsRedraw
                    )
                }
            }
        }

        val avgScore = if (scores.isEmpty()) 0 else (scores.sum().toDouble() / scores.size).toInt()
        return ComicProjectQualityReport(
            projectId = projectId,
            totalChapters = scoped.size,
            totalPanels = totalPanels,
            readyPanels = readyPanels,
            failedPanels = failedPanels,
            pendingOrRedrawPanels = pendingOrRedraw,
            uncheckedPanels = unchecked,
            averageScore = avgScore,
            problemItems = problems
        )
    }
}
