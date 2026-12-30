package com.huangguo.drama.comic

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.huangguo.drama.data.PORTABLE_ARCHIVE_LIMIT_BYTES
import kotlin.math.abs
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.media.StorageSpaceGuard
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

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

// -----------------------------------------------------------------------------
// Feature 12: 发布前规范预检 & 多平台打包导出中心
// -----------------------------------------------------------------------------

@Serializable
enum class ComicPreflightSeverity(val label: String) {
    ERROR("阻断错误"),
    WARNING("建议检查")
}

@Serializable
data class ComicPreflightFinding(
    val chapterId: String,
    val chapterNumber: Int,
    val chapterTitle: String,
    val severity: ComicPreflightSeverity,
    val code: String,
    val message: String
)

@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class ComicBookPublishConfig(
    val seriesTitle: String = "",
    val authorName: String = "",
    val publisher: String = "黄果漫画工作室",
    val volumeNumber: Int = 1,
    val synopsis: String = "",
    val copyrightNotice: String = "",
    val customCoverPath: String = "",
    val exportWidthPx: Int = 1080,
    val maxStripHeightPx: Int = 8192,
    val exportFormat: ComicExportFormat = ComicExportFormat.PNG,
    val compressionQuality: Int = 95,
    val allowOldImages: Boolean = false,
    val exportPdf: Boolean = true,
    val exportCbz: Boolean = true,
    val includeCoverAndToc: Boolean = true,
    val orderedChapterIds: List<String> = emptyList(),
    @EncodeDefault(EncodeDefault.Mode.NEVER) val maxSliceBytes: Long = 0L
)

/**
 * 轻量级发行中心偏好记忆（按项目落盘到 `filesDir/comic_publish_prefs/`，零 Room DB 迁移）。
 * 仅保存可复用的导出规格与署名字段，不缓存 `customCoverPath`、`orderedChapterIds` 与 `allowOldImages`。
 */
object ComicPublishPreferencesStore {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    private fun prefsFile(rootFilesDir: File, projectId: String): File {
        val key = projectId.trim().ifBlank { "default" }
        val safeName = key.replace(Regex("[^A-Za-z0-9._-]"), "_").take(40)
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(key.toByteArray(StandardCharsets.UTF_8))
            .joinToString("") { String.format(Locale.ROOT, "%02x", it) }
            .take(12)
        return File(File(rootFilesDir, "comic_publish_prefs"), "${safeName}_$digest.json")
    }

    fun load(rootFilesDir: File, projectId: String): ComicBookPublishConfig? {
        if (projectId.isBlank()) return null
        val file = prefsFile(rootFilesDir, projectId)
        if (!file.isFile || file.length() !in 2L..65_536L) return null
        return runCatching {
            json.decodeFromString(ComicBookPublishConfig.serializer(), file.readText(StandardCharsets.UTF_8))
        }.getOrNull()
    }

    fun save(rootFilesDir: File, projectId: String, config: ComicBookPublishConfig) {
        if (projectId.isBlank()) return
        val sanitized = config.copy(
            seriesTitle = "",
            customCoverPath = "",
            allowOldImages = false,
            orderedChapterIds = emptyList()
        )
        val target = prefsFile(rootFilesDir, projectId)
        target.parentFile?.mkdirs()
        val encoded = json.encodeToString(ComicBookPublishConfig.serializer(), sanitized)
            .toByteArray(StandardCharsets.UTF_8)
        ComicExporter.writeFileAtomically(target) { out -> out.write(encoded) }
    }
}

object ComicPublishPreflightChecker {

    fun requireReady(
        chapters: List<ComicChapter>, allowOldImages: Boolean = false,
        requireVision: Boolean = false, completeSelection: Boolean = true,
        customCoverPath: String = "",
        requireUniformReadingDirection: Boolean = false
    ) {
        val error = checkChapters(
            chapters, allowOldImages, requireVision, completeSelection,
            checkDuplicates = false, customCoverPath = customCoverPath,
            requireUniformReadingDirection = requireUniformReadingDirection
        ).firstOrNull { it.severity == ComicPreflightSeverity.ERROR }
        if (error != null) throw IllegalStateException(error.message)
    }

    fun checkChapters(
        chapters: List<ComicChapter>,
        allowOldImages: Boolean = false,
        requireVision: Boolean = false,
        completeSelection: Boolean = true,
        checkDuplicates: Boolean = true,
        customCoverPath: String = "",
        requireUniformReadingDirection: Boolean = false,
        exportWidthPx: Int = 0
    ): List<ComicPreflightFinding> {
        if (chapters.isEmpty()) {
            return listOf(
                ComicPreflightFinding(
                    chapterId = "",
                    chapterNumber = 0,
                    chapterTitle = "",
                    severity = ComicPreflightSeverity.ERROR,
                    code = "EMPTY_SELECTION",
                    message = "未选择任何待发布章节"
                )
            )
        }
        val findings = mutableListOf<ComicPreflightFinding>()
        val ordered = chapters.sortedWith(comicReadingOrder)
        require(ordered.all { it.projectId == ordered.first().projectId }) { "不能合并不同项目的漫画" }
        ordered.groupBy { it.parentChapterNumber ?: it.chapterNumber }.forEach { (number, siblings) ->
            if (siblings.any { it.subEpisodeIndex != null || it.subEpisodeTotal != null }) {
                val total = siblings.map { it.subEpisodeTotal }.distinct().singleOrNull()
                val indices = siblings.mapNotNull { it.subEpisodeIndex }.toSet()
                if (total == null || total < 1 || siblings.any { it.subEpisodeIndex == null } ||
                    indices.any { it !in 1..total } || (completeSelection && indices.size != total)) {
                    findings += ComicPreflightFinding(siblings.first().id, number, siblings.first().title,
                        ComicPreflightSeverity.ERROR, "MISSING_SUB_EPISODES",
                        "第 $number 章子话不全或编号冲突，请核对分话和主稿后再发布")
                }
            }
        }
        val directions = ordered.map { it.readingDirection }.distinct()
        if (directions.size > 1) {
            findings += ComicPreflightFinding(
                chapterId = ordered.first().id,
                chapterNumber = ordered.first().chapterNumber,
                chapterTitle = ordered.first().title,
                severity = if (requireUniformReadingDirection) ComicPreflightSeverity.ERROR else ComicPreflightSeverity.WARNING,
                code = "MIXED_READING_DIRECTION",
                message = if (requireUniformReadingDirection) {
                    "合集各话阅读方向必须一致：${
                        ordered.joinToString("、") { "第 ${it.chapterNumber} 话 ${it.readingDirection}" }
                    }"
                } else {
                    "所选话次同时包含左向右(LTR)与日漫右向左(RTL)，建议统一后再合并出版"
                }
            )
        }
        if (ordered.map { it.includeCoverPage }.distinct().size > 1) {
            val withCover = ordered.filter { it.includeCoverPage }
                .joinToString("、") { "第 ${it.chapterNumber} 话" }
            findings += ComicPreflightFinding(
                chapterId = ordered.first().id,
                chapterNumber = ordered.first().chapterNumber,
                chapterTitle = ordered.first().title,
                severity = ComicPreflightSeverity.WARNING,
                code = "MIXED_CHAPTER_COVER_PAGE",
                message = "所选话次的单话封面设置不一致（$withCover 含单话封面页，其余不含），合集导出会按各话设置混排单话封面"
            )
        }
        if (ordered.map { it.format }.distinct().size > 1) {
            findings += ComicPreflightFinding(
                chapterId = ordered.first().id,
                chapterNumber = ordered.first().chapterNumber,
                chapterTitle = ordered.first().title,
                severity = ComicPreflightSeverity.WARNING,
                code = "MIXED_COMIC_FORMAT",
                message = "所选话次同时包含条漫与页漫两种排版格式，合集导出可能出现版式割裂"
            )
        }
        if (ordered.map { it.artStyle.isMonochrome }.distinct().size > 1) {
            findings += ComicPreflightFinding(
                chapterId = ordered.first().id,
                chapterNumber = ordered.first().chapterNumber,
                chapterTitle = ordered.first().title,
                severity = ComicPreflightSeverity.WARNING,
                code = "MIXED_MONOCHROME_STYLE",
                message = "所选话次同时包含黑白漫画与彩色漫画风格，合集视觉风格可能不统一"
            )
        }
        val duplicateSlots = ordered
            .groupBy { (it.parentChapterNumber ?: it.chapterNumber) to (it.subEpisodeIndex ?: 0) }
            .filterValues { it.size > 1 }
        if (duplicateSlots.isNotEmpty()) {
            val dupNumbers = duplicateSlots.keys.map { it.first }.distinct().sorted()
            findings += ComicPreflightFinding(
                chapterId = ordered.first().id,
                chapterNumber = dupNumbers.first(),
                chapterTitle = "",
                severity = ComicPreflightSeverity.ERROR,
                code = "DUPLICATE_CHAPTER_NUMBER",
                message = "存在重复话次/版本槽位（第 ${dupNumbers.joinToString("、")} 话），请先指定唯一主稿或取消同槽位分支版本"
            )
        }

        ordered.forEach { ch ->
            if (ch.truncated) {
                findings += ComicPreflightFinding(
                    ch.id, ch.chapterNumber, ch.title, ComicPreflightSeverity.ERROR,
                    "TRUNCATED_CHAPTER",
                    "第 ${ch.chapterNumber} 话原文改编被截断（仅处理 ${ch.processedChars} 字），请重新改编完整章节后再导出"
                )
            }
            if (ch.panels.isEmpty()) {
                findings += ComicPreflightFinding(
                    ch.id, ch.chapterNumber, ch.title, ComicPreflightSeverity.ERROR,
                    "EMPTY_PANELS", "第 ${ch.chapterNumber} 话没有任何分格"
                )
                return@forEach
            }
            val unready = ch.panels.filterNot { it.hasReadableImage() }
            if (unready.isNotEmpty()) {
                findings += ComicPreflightFinding(
                    ch.id, ch.chapterNumber, ch.title, ComicPreflightSeverity.ERROR,
                    "MISSING_PANEL_IMAGE",
                    "第 ${ch.chapterNumber} 话有 ${unready.size} 格尚未成图或文件损坏（如第 ${unready.take(3).joinToString("、") { (it.panelIndex + 1).toString() }} 格）"
                )
            }
            if (ch.format.isPaged) {
                val pagesError = runCatching { ch.checkedPages() }.exceptionOrNull()
                if (pagesError != null) {
                    findings += ComicPreflightFinding(
                        ch.id, ch.chapterNumber, ch.title, ComicPreflightSeverity.ERROR,
                        "INVALID_PAGE_LAYOUT",
                        "第 ${ch.chapterNumber} 话分页缺格或超出模板容量，请重新排版后再导出"
                    )
                }
            }
            val needsRedraw = ch.panels.filter { it.needsRedraw }
            if (needsRedraw.isNotEmpty()) {
                findings += ComicPreflightFinding(
                    ch.id, ch.chapterNumber, ch.title,
                    if (allowOldImages) ComicPreflightSeverity.WARNING else ComicPreflightSeverity.ERROR,
                    "PENDING_REDRAW_PROMPT",
                    if (allowOldImages) {
                        "第 ${ch.chapterNumber} 话有 ${needsRedraw.size} 格提示词已改但尚未重绘（已明确选择沿用旧底图）"
                    } else {
                        "第 ${ch.chapterNumber} 话有 ${needsRedraw.size} 格提示词已改但尚未重绘；请先重绘，或明确允许沿用旧底图"
                    }
                )
            }
            val staleQuality = ch.panels.filter {
                it.needsVisionReview() || it.qualityStatus == ComicQualityStatus.VISION_FAILED ||
                    (ch.enableQualityGate && !it.hasPassingScore(requireVision))
            }
            if (staleQuality.isNotEmpty()) {
                findings += ComicPreflightFinding(
                    ch.id, ch.chapterNumber, ch.title, ComicPreflightSeverity.ERROR,
                    "UNCHECKED_QUALITY",
                    "第 ${ch.chapterNumber} 话仍有 ${staleQuality.size} 格未完成或未通过质检（如第 ${staleQuality.take(3).joinToString("、") { (it.panelIndex + 1).toString() }} 格），请先复核后再导出"
                )
            }
            val orderedPanels = if (checkDuplicates) ch.panels.sortedBy { it.panelIndex } else emptyList()
            var prevDigest: String? = null
            var prevPanelIndex: Int? = null
            orderedPanels.forEach { panel ->
                val file = panel.imagePath.takeIf { it.isNotBlank() }?.let(::File)
                val digest = file?.takeIf { it.isFile }?.let(::sha1Hex)
                if (digest != null && digest == prevDigest) {
                    val prevDisplay = (prevPanelIndex ?: panel.panelIndex) + 1
                    findings += ComicPreflightFinding(
                        ch.id, ch.chapterNumber, ch.title, ComicPreflightSeverity.WARNING,
                        "CONSECUTIVE_DUPLICATE_IMAGE",
                        "第 ${ch.chapterNumber} 话第 $prevDisplay 格与第 ${panel.panelIndex + 1} 格原图内容完全一致，疑似重复图"
                    )
                }
                prevDigest = digest
                prevPanelIndex = panel.panelIndex
            }
            val lowResPanels = mutableListOf<Int>()
            val upscaledPanels = mutableListOf<Int>()
            val aspectMismatchPanels = mutableListOf<Int>()
            val bubbleOverflowPanels = mutableListOf<Int>()
            val bubbleCollisionPanels = mutableListOf<Int>()
            val missingSecondaryPanels = mutableListOf<Int>()
            val invalidSecondaryPanels = mutableListOf<Int>()
            val secondaryAspectMismatchPanels = mutableListOf<Int>()
            ch.panels.sortedBy { it.panelIndex }.forEach { panel ->
                val file = panel.imagePath.takeIf { it.isNotBlank() }?.let(::File)?.takeIf { it.isFile }
                if (file != null) {
                    val dims = probeImageDimensions(file)
                    if (dims != null) {
                        val (w, h) = dims
                        if (minOf(w, h) < 480 || maxOf(w, h) < 640) {
                            lowResPanels += panel.panelIndex + 1
                        }
                        if (exportWidthPx > 0 && w > 0 && w < (exportWidthPx * 0.72f)) {
                            upscaledPanels += panel.panelIndex + 1
                        }
                        val expectedRatio = panel.aspect.aspectRatio
                        val actualRatio = w.toFloat() / h.toFloat()
                        if (expectedRatio > 0f && abs(actualRatio - expectedRatio) / expectedRatio > 0.35f) {
                            aspectMismatchPanels += panel.panelIndex + 1
                        }
                    }
                }
                val activeComposite = panel.compositeLayout?.takeIf {
                    it != com.huangguo.drama.domain.model.WebtoonCompositeLayout.NONE
                }
                if (activeComposite != null) {
                    val secPath = panel.secondaryImagePath.trim()
                    if (secPath.isEmpty()) {
                        missingSecondaryPanels += panel.panelIndex + 1
                    } else {
                        val secFile = File(secPath)
                        if (!secFile.isFile || !ComicExporter.isDecodableImage(secFile)) {
                            invalidSecondaryPanels += panel.panelIndex + 1
                        } else {
                            val secDims = probeImageDimensions(secFile)
                            if (secDims != null) {
                                val (sw, sh) = secDims
                                val secRatio = sw.toFloat() / sh.toFloat()
                                val targetRatio = when (activeComposite) {
                                    com.huangguo.drama.domain.model.WebtoonCompositeLayout.INSET_BOTTOM_RIGHT,
                                    com.huangguo.drama.domain.model.WebtoonCompositeLayout.INSET_BOTTOM_LEFT ->
                                        (panel.aspect.aspectRatio * (0.36f / 0.30f))
                                    com.huangguo.drama.domain.model.WebtoonCompositeLayout.SPLIT_VERTICAL_LR ->
                                        panel.aspect.aspectRatio * 0.5f
                                    com.huangguo.drama.domain.model.WebtoonCompositeLayout.DIAGONAL_SPLIT_LR ->
                                        panel.aspect.aspectRatio
                                    com.huangguo.drama.domain.model.WebtoonCompositeLayout.NONE -> panel.aspect.aspectRatio
                                }
                                if (targetRatio > 0f && abs(secRatio - targetRatio) / targetRatio > 0.50f) {
                                    secondaryAspectMismatchPanels += panel.panelIndex + 1
                                }
                            }
                        }
                    }
                }
                val activeBubbles = panel.bubbles.filter { it.text.isNotBlank() }
                if (activeBubbles.isNotEmpty()) {
                    val inPanelBubbles = activeBubbles.filter { it.placementZone == ComicBubblePlacementZone.IN_PANEL }
                    val hasOverflow = inPanelBubbles.any { b ->
                        val len = b.text.trim().length
                        val scale = b.fontScale.coerceIn(0.6f, 2.0f)
                        val halfW = ((0.08f + len.coerceAtMost(40) * 0.009f) * scale).coerceAtMost(0.45f)
                        val halfH = ((0.06f + (len / 12) * 0.035f) * scale).coerceAtMost(0.35f)
                        b.normalizedX < 0.03f || b.normalizedX > 0.97f ||
                            b.normalizedY < 0.03f || b.normalizedY > 0.97f ||
                            b.normalizedX - halfW < -0.05f || b.normalizedX + halfW > 1.05f ||
                            b.normalizedY - halfH < -0.05f || b.normalizedY + halfH > 1.05f
                    }
                    if (hasOverflow) bubbleOverflowPanels += panel.panelIndex + 1
                    var hasCollision = false
                    val collisionGroups = activeBubbles.groupBy { it.placementZone to it.targetSubPanel }
                    outer@ for (group in collisionGroups.values) {
                        for (i in group.indices) {
                            for (j in i + 1 until group.size) {
                                val a = group[i]
                                val b = group[j]
                                if (abs(a.normalizedX - b.normalizedX) < 0.14f &&
                                    abs(a.normalizedY - b.normalizedY) < 0.10f) {
                                    hasCollision = true
                                    break@outer
                                }
                            }
                        }
                    }
                    if (hasCollision) bubbleCollisionPanels += panel.panelIndex + 1
                }
            }
            if (lowResPanels.isNotEmpty()) {
                findings += ComicPreflightFinding(
                    ch.id, ch.chapterNumber, ch.title, ComicPreflightSeverity.WARNING,
                    "LOW_PANEL_RESOLUTION",
                    "第 ${ch.chapterNumber} 话有 ${lowResPanels.size} 格分辨率偏低（如第 ${lowResPanels.take(3).joinToString("、")} 格），放大或高清导出可能模糊"
                )
            }
            if (upscaledPanels.isNotEmpty()) {
                findings += ComicPreflightFinding(
                    ch.id, ch.chapterNumber, ch.title, ComicPreflightSeverity.WARNING,
                    "PANEL_UPSCALED_FOR_EXPORT",
                    "第 ${ch.chapterNumber} 话有 ${upscaledPanels.size} 格原图宽度显著低于导出宽度 ${exportWidthPx}px（如第 ${upscaledPanels.take(3).joinToString("、")} 格），放大导出可能模糊"
                )
            }
            if (aspectMismatchPanels.isNotEmpty()) {
                findings += ComicPreflightFinding(
                    ch.id, ch.chapterNumber, ch.title, ComicPreflightSeverity.WARNING,
                    "PANEL_ASPECT_MISMATCH",
                    "第 ${ch.chapterNumber} 话有 ${aspectMismatchPanels.size} 格成图画幅与分格比例偏差较大（如第 ${aspectMismatchPanels.take(3).joinToString("、")} 格），排版裁切可能损失主体"
                )
            }
            if (bubbleOverflowPanels.isNotEmpty()) {
                findings += ComicPreflightFinding(
                    ch.id, ch.chapterNumber, ch.title, ComicPreflightSeverity.WARNING,
                    "BUBBLE_OVERFLOW",
                    "第 ${ch.chapterNumber} 话有 ${bubbleOverflowPanels.size} 格对白气泡靠近边缘或字数过多可能溢出（如第 ${bubbleOverflowPanels.take(3).joinToString("、")} 格）"
                )
            }
            if (bubbleCollisionPanels.isNotEmpty()) {
                findings += ComicPreflightFinding(
                    ch.id, ch.chapterNumber, ch.title, ComicPreflightSeverity.WARNING,
                    "BUBBLE_COLLISION",
                    "第 ${ch.chapterNumber} 话有 ${bubbleCollisionPanels.size} 格存在多个气泡位置过近可能重叠（如第 ${bubbleCollisionPanels.take(3).joinToString("、")} 格）"
                )
            }
            if (invalidSecondaryPanels.isNotEmpty()) {
                findings += ComicPreflightFinding(
                    ch.id, ch.chapterNumber, ch.title, ComicPreflightSeverity.ERROR,
                    "INVALID_SECONDARY_IMAGE",
                    "第 ${ch.chapterNumber} 话有 ${invalidSecondaryPanels.size} 格复合副格图缺失或无法解码（如第 ${invalidSecondaryPanels.take(3).joinToString("、")} 格）"
                )
            }
            if (missingSecondaryPanels.isNotEmpty()) {
                findings += ComicPreflightFinding(
                    ch.id, ch.chapterNumber, ch.title, ComicPreflightSeverity.WARNING,
                    "MISSING_SECONDARY_IMAGE",
                    "第 ${ch.chapterNumber} 话有 ${missingSecondaryPanels.size} 格复合分镜尚未绑定副格图（如第 ${missingSecondaryPanels.take(3).joinToString("、")} 格），导出时将绘制占位框"
                )
            }
            if (secondaryAspectMismatchPanels.isNotEmpty()) {
                findings += ComicPreflightFinding(
                    ch.id, ch.chapterNumber, ch.title, ComicPreflightSeverity.WARNING,
                    "SECONDARY_ASPECT_MISMATCH",
                    "第 ${ch.chapterNumber} 话有 ${secondaryAspectMismatchPanels.size} 格复合副格图宽高比与插格/分屏槽位偏差较大（如第 ${secondaryAspectMismatchPanels.take(3).joinToString("、")} 格），CenterCrop 裁切可能损失细节"
                )
            }
            ch.fidelityReport?.let { fid ->
                if (fid.missingSnippets.isNotEmpty() || fid.issues.isNotEmpty()) {
                    findings += ComicPreflightFinding(
                        ch.id, ch.chapterNumber, ch.title, ComicPreflightSeverity.WARNING,
                        "UNREPAIRED_DIALOGUE",
                        "第 ${ch.chapterNumber} 话尚有 ${maxOf(fid.missingSnippets.size, fid.issues.size)} 条原著对白未修复"
                    )
                }
            }
            checkPanelConsistencyAndTone(ch, checkDuplicates, findings)
        }
        val cover = customCoverPath.trim()
        if (cover.isNotEmpty() && !ComicExporter.isDecodableImage(File(cover))) {
            findings += ComicPreflightFinding(
                chapterId = ordered.first().id,
                chapterNumber = ordered.first().chapterNumber,
                chapterTitle = ordered.first().title,
                severity = ComicPreflightSeverity.ERROR,
                code = "INVALID_CUSTOM_COVER",
                message = "独立封面不可用或已损坏，请重新选择"
            )
        }
        return findings
    }

    /**
     * 出版级分格一致性增强预检（全部为非阻断 WARNING）：
     * 1. `panelIndex` 断号/跳号与重复编号；
     * 2. 相邻 READY 成格分辨率突变（双模型 sunburst / flash 混排清晰度跳变）；
     * 3. 非相邻重复成图（相同路径或内容 SHA-256 相同，避开紧邻回指）；
     * 4. 同场相邻分格色调/肤色均值突变粗筛（≤128px 缩略采样 + 异常兜底）。
     */
    private fun checkPanelConsistencyAndTone(
        ch: ComicChapter,
        checkDuplicates: Boolean,
        findings: MutableList<ComicPreflightFinding>
    ) {
        val sorted = ch.panels.sortedBy { it.panelIndex }
        if (sorted.isEmpty()) return

        // 1. panelIndex gaps and duplicates
        val indices = sorted.map { it.panelIndex }
        val counts = indices.groupingBy { it }.eachCount()
        val duplicated = counts.filterValues { it > 1 }.keys.sorted()
        if (duplicated.isNotEmpty()) {
            findings += ComicPreflightFinding(
                ch.id, ch.chapterNumber, ch.title, ComicPreflightSeverity.WARNING,
                "DUPLICATE_PANEL_INDEX",
                "第 ${ch.chapterNumber} 话存在重复的分格编号 panelIndex=${duplicated.joinToString("、")}（共 ${duplicated.size} 组），导出排序或分页可能出现错乱，请检查分格顺序"
            )
        }
        val distinctSorted = indices.distinct().sorted()
        val expectedStart = distinctSorted.first()
        val expectedEnd = distinctSorted.last()
        val missing = if (expectedEnd - expectedStart < 100_000) {
            val present = distinctSorted.toHashSet()
            (expectedStart..expectedEnd).filterNot { it in present }
        } else emptyList()
        val nonZeroStartGap = expectedStart > 1
        if (missing.isNotEmpty() || nonZeroStartGap) {
            val missingText = when {
                nonZeroStartGap && missing.isEmpty() -> "起始编号从 $expectedStart 开始（非 0/1）"
                nonZeroStartGap -> "起始编号从 $expectedStart 开始，且缺少 ${missing.take(8).joinToString("、")}"
                else -> "缺少编号 ${missing.take(8).joinToString("、")}${if (missing.size > 8) " 等" else ""}"
            }
            findings += ComicPreflightFinding(
                ch.id, ch.chapterNumber, ch.title, ComicPreflightSeverity.WARNING,
                "PANEL_INDEX_GAP",
                "第 ${ch.chapterNumber} 话分格编号 panelIndex 不连续：$missingText（共 ${sorted.size} 格，编号范围 $expectedStart..$expectedEnd），请确认是否有分格被误删或调换了顺序"
            )
        }

        // Cache image dimensions per path for O(N) lookups across resolution/tone checks.
        val dimsCache = HashMap<String, Pair<Int, Int>?>()
        fun dimsOf(path: String): Pair<Int, Int>? = dimsCache.getOrPut(path) {
            val f = File(path)
            if (!f.isFile) null else probeImageDimensions(f)
        }

        val readyPanels = sorted.filter { it.status == ComicPanelStatus.READY && it.imagePath.isNotBlank() }

        // 2. Adjacent resolution jump (dual-model sunburst vs flash mixing).
        val resolutionJumpPairs = mutableListOf<Pair<ComicPanel, String>>()
        for (i in 0 until readyPanels.size - 1) {
            val a = readyPanels[i]
            val b = readyPanels[i + 1]
            val da = dimsOf(a.imagePath)
            val db = dimsOf(b.imagePath)
            if (da == null || db == null) continue
            val wDiffRatio = abs(da.first - db.first).toDouble() / minOf(da.first, db.first).coerceAtLeast(1)
            val areaA = da.first.toDouble() * da.second
            val areaB = db.first.toDouble() * db.second
            val areaRatio = maxOf(areaA, areaB) / minOf(areaA, areaB).coerceAtLeast(1.0)
            if (areaRatio > 2.5 || wDiffRatio > 0.40) {
                resolutionJumpPairs += a to "${da.first}x${da.second}"
                resolutionJumpPairs += b to "${db.first}x${db.second}"
            }
        }
        if (resolutionJumpPairs.isNotEmpty()) {
            val sample = resolutionJumpPairs.distinctBy { it.first.id }.take(4)
                .joinToString("、") { "panelIndex ${it.first.panelIndex}(${it.second})" }
            findings += ComicPreflightFinding(
                ch.id, ch.chapterNumber, ch.title, ComicPreflightSeverity.WARNING,
                "PANEL_RESOLUTION_JUMP",
                "第 ${ch.chapterNumber} 话相邻分格像素分辨率跳变较大（$sample 等 ${resolutionJumpPairs.distinctBy { it.first.id }.size} 格），疑似 sunburst 高清格与 flash 标准格双模型混排导致清晰度或条漫宽度不一致，建议统一模型或重绘低清格"
            )
        }

        // 3. Non-adjacent duplicate images (path equality + size-prefiltered SHA-256 cache).
        if (checkDuplicates) {
            val byPath = readyPanels.filter { it.imagePath.isNotBlank() }
                .groupBy { runCatching { File(it.imagePath).canonicalPath }.getOrDefault(it.imagePath) }
            val nonAdjPairs = linkedSetOf<String>()
            val reportedIndices = sortedSetOf<Int>()
            // Identical paths first (cheap, no hashing).
            byPath.values.filter { it.size > 1 }.forEach { group ->
                reportNonAdjacentGroup(group) { a, b ->
                    if (nonAdjPairs.add("${minOf(a.panelIndex, b.panelIndex)}:${maxOf(a.panelIndex, b.panelIndex)}")) {
                        reportedIndices += a.panelIndex
                        reportedIndices += b.panelIndex
                    }
                    nonAdjPairs.size < 32
                }
            }
            // Same file length candidates -> SHA-256 hash cache (avoids O(N^2) large-file reads).
            val sizeBuckets = readyPanels.mapNotNull { p ->
                val f = File(p.imagePath)
                if (f.isFile && f.length() > 0L) Triple(p, f, f.length()) else null
            }.groupBy { it.third }.filterValues { it.size > 1 }
            val hashCache = HashMap<String, String?>()
            fun cachedDigest(path: String): String? = hashCache.getOrPut(path) { sha256Hex(File(path)) }
            for (bucket in sizeBuckets.values) {
                val byHash = HashMap<String, MutableList<ComicPanel>>()
                for (entry in bucket) {
                    val digest = cachedDigest(entry.second.absolutePath) ?: continue
                    byHash.getOrPut(digest) { mutableListOf() } += entry.first
                }
                for ((hash, panelsInGroup) in byHash) {
                    if (hash.isBlank() || panelsInGroup.size < 2) continue
                    reportNonAdjacentGroup(panelsInGroup) { a, b ->
                        if (nonAdjPairs.add("${minOf(a.panelIndex, b.panelIndex)}:${maxOf(a.panelIndex, b.panelIndex)}")) {
                            reportedIndices += a.panelIndex
                            reportedIndices += b.panelIndex
                        }
                        nonAdjPairs.size < 32
                    }
                }
            }
            if (reportedIndices.isNotEmpty()) {
                val preview = reportedIndices.take(8).joinToString("、")
                findings += ComicPreflightFinding(
                    ch.id, ch.chapterNumber, ch.title, ComicPreflightSeverity.WARNING,
                    "NON_ADJACENT_DUPLICATE_IMAGE",
                    "第 ${ch.chapterNumber} 话有 ${reportedIndices.size} 格非相邻分格（panelIndex $preview${if (reportedIndices.size > 8) " 等" else ""}）使用了完全相同的成图，可能误复用了其他格的图片，请核对分镜画面"
                )
            }
        }

        // 4. Same-scene tone / skin saturation shift coarse screen (<=128px thumbnail, exception-safe).
        val toneShiftPairs = mutableListOf<String>()
        for (i in 0 until sorted.size - 1) {
            val a = sorted[i]
            val b = sorted[i + 1]
            if (a.status != ComicPanelStatus.READY || b.status != ComicPanelStatus.READY) continue
            if (!ComicToneHarmonizer.canHarmonizePair(a, b)) continue
            val delta = runCatching {
                val sa = thumbnailToneStats(File(a.imagePath))
                val sb = thumbnailToneStats(File(b.imagePath))
                if (sa == null || sb == null) null else {
                    val meanDelta = (abs(sa.meanR - sb.meanR) + abs(sa.meanG - sb.meanG) + abs(sa.meanB - sb.meanB)) / 3f
                    val satA = saturationOf(sa)
                    val satB = saturationOf(sb)
                    Pair(meanDelta, abs(satA - satB))
                }
            }.getOrNull() ?: continue
            if (delta.first >= 36f || (delta.first >= 24f && delta.second >= 0.20f)) {
                toneShiftPairs += "${a.panelIndex}/${b.panelIndex}(Δ${delta.first.toInt()})"
            }
        }
        if (toneShiftPairs.isNotEmpty()) {
            findings += ComicPreflightFinding(
                ch.id, ch.chapterNumber, ch.title, ComicPreflightSeverity.WARNING,
                "PANEL_TONE_SHIFT",
                "第 ${ch.chapterNumber} 话同场景相邻分格存在色调/肤色冷暖或饱和度突变（如 panelIndex ${toneShiftPairs.take(4).joinToString("、")} 格），建议开启色调统一或复核跨模型偏色"
            )
        }
    }

    private inline fun reportNonAdjacentGroup(
        group: List<ComicPanel>,
        onPair: (ComicPanel, ComicPanel) -> Boolean
    ) {
        outer@ for (i in group.indices) {
            for (j in i + 1 until group.size) {
                val a = group[i]
                val b = group[j]
                if (abs(a.panelIndex - b.panelIndex) <= 1) continue
                if (!onPair(a, b)) break@outer
            }
        }
    }

    private fun saturationOf(stats: ComicToneHarmonizer.ChannelStats): Float {
        val maxC = maxOf(stats.meanR, maxOf(stats.meanG, stats.meanB))
        val minC = minOf(stats.meanR, minOf(stats.meanG, stats.meanB))
        return if (maxC <= 1f) 0f else ((maxC - minC) / maxC).coerceIn(0f, 1f)
    }

    private fun thumbnailToneStats(file: File): ComicToneHarmonizer.ChannelStats? = runCatching {
        if (!file.isFile || file.length() <= 0L) return@runCatching null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        val bw = bounds.outWidth
        val bh = bounds.outHeight
        if (bw <= 0 || bh <= 0 || bw > 131072 || bh > 131072) return@runCatching null
        var sample = 1
        while (maxOf(bw, bh) / sample > 128) sample *= 2
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val bmp = BitmapFactory.decodeFile(file.absolutePath, opts) ?: return@runCatching null
        try {
            val scale = minOf(1f, 128f / maxOf(bmp.width, bmp.height).toFloat())
            val targetW = (bmp.width * scale).toInt().coerceAtLeast(1)
            val targetH = (bmp.height * scale).toInt().coerceAtLeast(1)
            val scaled = if (targetW != bmp.width || targetH != bmp.height) {
                runCatching { Bitmap.createScaledBitmap(bmp, targetW, targetH, true) }.getOrNull() ?: bmp
            } else bmp
            try {
                val pixels = IntArray(scaled.width * scaled.height)
                scaled.getPixels(pixels, 0, scaled.width, 0, 0, scaled.width, scaled.height)
                ComicToneHarmonizer.computeStats(pixels)
            } finally {
                if (scaled !== bmp) scaled.recycle()
            }
        } finally {
            bmp.recycle()
        }
    }.getOrNull()

    private fun sha256Hex(file: File): String? = runCatching {
        val md = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { input ->
            val buf = ByteArray(16 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                md.update(buf, 0, n)
            }
        }
        md.digest().joinToString("") { String.format(Locale.ROOT, "%02x", it) }
    }.getOrNull()

    private fun sha1Hex(file: File): String? = runCatching {
        val md = MessageDigest.getInstance("SHA-1")
        FileInputStream(file).use { input ->
            val buf = ByteArray(8192)
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                md.update(buf, 0, n)
            }
        }
        md.digest().joinToString("") { "%02x".format(it) }
    }.getOrNull()

    private fun probeImageDimensions(file: File): Pair<Int, Int>? {
        val androidDims = runCatching {
            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.absolutePath, opts)
            if (opts.outWidth > 0 && opts.outHeight > 0) opts.outWidth to opts.outHeight else null
        }.getOrNull()
        if (androidDims != null) return androidDims
        return runCatching {
            val imageIo = Class.forName("javax.imageio.ImageIO")
            val read = imageIo.getMethod("read", File::class.java)
            val img = read.invoke(null, file) ?: return@runCatching null
            val w = (img.javaClass.getMethod("getWidth").invoke(img) as? Number)?.toInt() ?: 0
            val h = (img.javaClass.getMethod("getHeight").invoke(img) as? Number)?.toInt() ?: 0
            if (w > 0 && h > 0) w to h else null
        }.getOrNull()
    }
}

object ComicPublishExporter {

    private val bundleJson = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = true
    }

    fun compressFormatFor(format: ComicExportFormat): Bitmap.CompressFormat = when (format) {
        ComicExportFormat.PNG -> Bitmap.CompressFormat.PNG
        ComicExportFormat.JPEG -> Bitmap.CompressFormat.JPEG
        ComicExportFormat.WEBP -> if (android.os.Build.VERSION.SDK_INT >= 30) {
            Bitmap.CompressFormat.WEBP_LOSSY
        } else {
            @Suppress("DEPRECATION")
            Bitmap.CompressFormat.WEBP
        }
    }

    fun buildRichComicInfoXml(
        config: ComicBookPublishConfig,
        pageCount: Int,
        rightToLeft: Boolean,
        isManga: Boolean
    ): String {
        fun esc(s: String) = ComicExporter.escapeXml(s)

        val title = esc(config.seriesTitle.ifBlank { "Huangguo Comic Release" })
        val notes = esc(listOfNotNull(
            config.copyrightNotice.trim().takeIf { it.isNotEmpty() },
            "Published by ${config.publisher.ifBlank { "Huangguo Comic Studio" }}"
        ).joinToString(" | "))
        val mangaTag = if (rightToLeft) "YesAndRightToLeft" else "Yes"

        return buildString {
            append("<?xml version=\"1.0\" encoding=\"utf-8\"?>\n")
            append("<ComicInfo xmlns:xsi=\"http://www.w3.org/2001/XMLSchema-instance\" xmlns:xsd=\"http://www.w3.org/2001/XMLSchema\">\n")
            append("  <Title>").append(title).append("</Title>\n")
            append("  <Series>").append(title).append("</Series>\n")
            append("  <Volume>").append(config.volumeNumber.coerceAtLeast(1)).append("</Volume>\n")
            if (config.authorName.isNotBlank()) {
                append("  <Writer>").append(esc(config.authorName.trim())).append("</Writer>\n")
            }
            if (config.publisher.isNotBlank()) {
                append("  <Publisher>").append(esc(config.publisher.trim())).append("</Publisher>\n")
            }
            if (config.synopsis.isNotBlank()) {
                append("  <Summary>").append(esc(config.synopsis.trim())).append("</Summary>\n")
            }
            append("  <PageCount>").append(pageCount).append("</PageCount>\n")
            append("  <Manga>").append(if (isManga) mangaTag else "No").append("</Manga>\n")
            append("  <Notes>").append(notes).append("</Notes>\n")
            append("</ComicInfo>\n")
        }
    }

    /** 导出无字纯图原始分格 ZIP 包（不带对白气泡）。 */
    fun exportUnletteredZip(
        chapters: List<ComicChapter>,
        pageRenderer: ComicPageRenderer,
        outputZip: File,
        config: ComicBookPublishConfig,
        requireVision: Boolean = false,
        requireUniformReadingDirection: Boolean = false
    ): File {
        ComicPublishPreflightChecker.requireReady(
            chapters,
            config.allowOldImages,
            requireVision = requireVision,
            requireUniformReadingDirection = requireUniformReadingDirection
        )
        val sorted = chapters.sortedWith(comicReadingOrder)
        val projectId = sorted.first().projectId
        val tempDir = File(outputZip.parentFile, ".raw_stage_${java.util.UUID.randomUUID()}").apply { mkdirs() }
        val fmt = compressFormatFor(config.exportFormat)
        try {
            val entries = linkedMapOf<String, File>()
            val chDigits = maxOf(3, sorted.size.toString().length)
            sorted.forEachIndexed { index, ch ->
                val seq = index + 1
                val seqTag = String.format(Locale.ROOT, "ch%0${chDigits}d", seq)
                val chDir = File(tempDir, seqTag).apply { mkdirs() }
                val rawFiles = pageRenderer.exportUnletteredPanels(
                    chapter = ch,
                    outputDir = chDir,
                    targetWidth = config.exportWidthPx.coerceIn(480, 2160),
                    compressionFormat = fmt,
                    compressionQuality = config.compressionQuality,
                    fileNamePrefix = "raw_$seqTag"
                )
                rawFiles.forEach { file ->
                    require(file.name !in entries) { "ZIP 存在重复导出条目：${file.name}" }
                    entries[file.name] = file
                }
            }
            writeZipFromFiles(entries, emptyMap(), outputZip)
            ComicPublishManifest.writeManifest(
                outputZip,
                ComicPublishManifest.ACTION_UNLETTERED_RAW_ZIP,
                projectId,
                sorted
            )
            return outputZip
        } finally {
            tempDir.deleteRecursively()
        }
    }

    /** 导出分层资源 ZIP 包：raw_panels/ + bubbles.json + pages/（方便外部设计工具二次精修）。 */
    fun exportLayeredZip(
        chapters: List<ComicChapter>,
        pageRenderer: ComicPageRenderer,
        outputZip: File,
        config: ComicBookPublishConfig,
        requireVision: Boolean = false,
        requireUniformReadingDirection: Boolean = false
    ): File {
        ComicPublishPreflightChecker.requireReady(
            chapters,
            config.allowOldImages,
            requireVision = requireVision,
            requireUniformReadingDirection = requireUniformReadingDirection
        )
        val sorted = chapters.sortedWith(comicReadingOrder)
        val projectId = sorted.first().projectId
        val tempDir = File(outputZip.parentFile, ".layered_stage_${java.util.UUID.randomUUID()}").apply { mkdirs() }
        val fmt = compressFormatFor(config.exportFormat)
        try {
            val entries = linkedMapOf<String, File>()
            val textEntries = linkedMapOf<String, ByteArray>()
            val layeredChapters = mutableListOf<ComicLayeredChapterExport>()
            val chDigits = maxOf(3, sorted.size.toString().length)

            sorted.forEachIndexed { index, ch ->
                val seqTag = String.format(Locale.ROOT, "ch%0${chDigits}d", index + 1)
                val chDir = File(tempDir, seqTag).apply { mkdirs() }
                val rawDir = File(chDir, "raw").apply { mkdirs() }
                val rawFiles = pageRenderer.exportUnletteredPanels(
                    chapter = ch,
                    outputDir = rawDir,
                    targetWidth = config.exportWidthPx.coerceIn(480, 2160),
                    compressionFormat = fmt,
                    compressionQuality = config.compressionQuality,
                    fileNamePrefix = "raw_$seqTag"
                )
                rawFiles.forEach { f ->
                    addZipFileEntry(entries, "raw_panels/${f.name}", f)
                }

                val pageDir = File(chDir, "pages").apply { mkdirs() }
                val rawPageFiles = if (ch.format == ComicFormat.WEBTOON_STRIP) {
                    pageRenderer.renderWebtoonStrips(
                        ch, pageDir,
                        stripWidth = config.exportWidthPx.coerceIn(480, 2160),
                        maxStripHeightPx = config.maxStripHeightPx.coerceIn(1280, 16384),
                        compressionFormat = fmt,
                        compressionQuality = config.compressionQuality,
                        authorWatermark = config.authorName,
                        maxSliceBytes = config.maxSliceBytes.coerceAtLeast(0L)
                    )
                } else {
                    val mangaWidth = config.exportWidthPx.coerceIn(720, 4096)
                    val mangaHeight = ((mangaWidth * 2048f) / 1440f).toInt().coerceIn(960, 4096)
                    pageRenderer.renderMangaPages(
                        ch, pageDir,
                        pageWidth = mangaWidth,
                        pageHeight = mangaHeight,
                        rightToLeft = ch.rightToLeft,
                        verticalText = ch.rightToLeft,
                        compressionFormat = fmt,
                        compressionQuality = config.compressionQuality,
                        authorWatermark = config.authorName
                    )
                }
                val pageEntryNames = rawPageFiles.map { f ->
                    val entryName = "pages/${seqTag}_${f.name}"
                    addZipFileEntry(entries, entryName, f)
                    entryName
                }
                val rawEntryByPanelIndex = rawFiles.mapIndexed { panelPos, f ->
                    panelPos to "raw_panels/${f.name}"
                }.toMap()
                val secondaryEntryByPanelIndex = linkedMapOf<Int, String>()
                ch.panels.sortedBy { it.panelIndex }.forEachIndexed { panelPos, panel ->
                    val secPath = panel.secondaryImagePath.trim()
                    if (secPath.isNotEmpty()) {
                        val secFile = File(secPath)
                        if (secFile.isFile && ComicExporter.isDecodableImage(secFile)) {
                            val ext = ComicExporter.imageExtension(secFile) ?: "png"
                            val entryName = String.format(Locale.ROOT, "secondary_panels/sec_%s_p%03d.%s", seqTag, panelPos + 1, ext)
                            addZipFileEntry(entries, entryName, secFile)
                            secondaryEntryByPanelIndex[panelPos] = entryName
                        }
                    }
                }
                layeredChapters += ch.toLayeredExportDto(
                    rawEntryByPanelIndex = rawEntryByPanelIndex,
                    pageEntryNames = pageEntryNames,
                    secondaryEntryByPanelIndex = secondaryEntryByPanelIndex
                )
            }
            val metaBytes = bundleJson.encodeToString(
                ListSerializer(ComicLayeredChapterExport.serializer()),
                layeredChapters
            ).toByteArray(StandardCharsets.UTF_8)
            addZipTextEntry(textEntries, entries, "bubbles_and_chapters.json", metaBytes)
            val comicInfo = buildRichComicInfoXml(
                config = config,
                pageCount = entries.keys.count { it.startsWith("pages/") },
                rightToLeft = sorted.any { it.rightToLeft },
                isManga = sorted.any { it.format.isPaged }
            ).toByteArray(StandardCharsets.UTF_8)
            addZipTextEntry(textEntries, entries, "ComicInfo.xml", comicInfo)

            writeZipFromFiles(entries, textEntries, outputZip)
            ComicPublishManifest.writeManifest(
                outputZip,
                ComicPublishManifest.ACTION_LAYERED_EXPORT_ZIP,
                projectId,
                sorted
            )
            return outputZip
        } finally {
            tempDir.deleteRecursively()
        }
    }

    fun exportOfflineHtml(
        chapters: List<ComicChapter>,
        pageRenderer: ComicPageRenderer,
        outputHtml: File,
        config: ComicBookPublishConfig,
        requireVision: Boolean = false,
        requireUniformReadingDirection: Boolean = false
    ): File {
        ComicPublishPreflightChecker.requireReady(
            chapters,
            config.allowOldImages,
            requireVision = requireVision,
            requireUniformReadingDirection = requireUniformReadingDirection
        )
        val sorted = chapters.sortedWith(comicReadingOrder)
        val projectId = sorted.first().projectId
        val tempDir = File(outputHtml.parentFile, ".html_stage_${java.util.UUID.randomUUID()}").apply { mkdirs() }
        val fmt = compressFormatFor(config.exportFormat)
        try {
            val renderedImages = mutableListOf<File>()
            val chDigits = maxOf(3, sorted.size.toString().length)
            sorted.forEachIndexed { index, ch ->
                val seqTag = String.format(Locale.ROOT, "ch%0${chDigits}d", index + 1)
                val pageDir = File(tempDir, seqTag).apply { mkdirs() }
                val pageFiles = if (ch.format == ComicFormat.WEBTOON_STRIP) {
                    pageRenderer.renderWebtoonStrips(
                        ch, pageDir,
                        stripWidth = config.exportWidthPx.coerceIn(480, 2160),
                        maxStripHeightPx = config.maxStripHeightPx.coerceIn(1280, 16384),
                        compressionFormat = fmt,
                        compressionQuality = config.compressionQuality,
                        authorWatermark = config.authorName,
                        maxSliceBytes = config.maxSliceBytes.coerceAtLeast(0L)
                    )
                } else {
                    val mangaWidth = config.exportWidthPx.coerceIn(720, 4096)
                    val mangaHeight = ((mangaWidth * 2048f) / 1440f).toInt().coerceIn(960, 4096)
                    pageRenderer.renderMangaPages(
                        ch, pageDir,
                        pageWidth = mangaWidth,
                        pageHeight = mangaHeight,
                        rightToLeft = ch.rightToLeft,
                        verticalText = ch.rightToLeft,
                        compressionFormat = fmt,
                        compressionQuality = config.compressionQuality,
                        authorWatermark = config.authorName
                    )
                }
                renderedImages += pageFiles
            }
            ComicExporter.exportImagesToOfflineHtml(
                imageFiles = renderedImages,
                outputHtml = outputHtml,
                title = config.seriesTitle.ifBlank { sorted.first().title },
                isWebtoon = sorted.all { it.format == ComicFormat.WEBTOON_STRIP },
                rightToLeft = sorted.any { it.rightToLeft },
                author = config.authorName
            )
            ComicPublishManifest.writeHtmlManifest(outputHtml, projectId, sorted)
            return outputHtml
        } finally {
            tempDir.deleteRecursively()
        }
    }

    /** 导出按 `ch001_p001.png` 规范扁平命名的平台上传图片 ZIP 包。 */
    fun exportPlatformRenamedPanelsZip(
        chapters: List<ComicChapter>,
        pageRenderer: ComicPageRenderer,
        outputZip: File,
        config: ComicBookPublishConfig,
        asWebtoon: Boolean = false,
        requireVision: Boolean = false,
        requireUniformReadingDirection: Boolean = false
    ): File {
        ComicPublishPreflightChecker.requireReady(
            chapters,
            config.allowOldImages,
            requireVision = requireVision,
            customCoverPath = config.customCoverPath,
            requireUniformReadingDirection = requireUniformReadingDirection
        )
        val sorted = chapters.sortedWith(comicReadingOrder)
        val projectId = sorted.first().projectId
        val tempDir = File(outputZip.parentFile, ".flat_stage_${java.util.UUID.randomUUID()}").apply { mkdirs() }
        val fmt = compressFormatFor(config.exportFormat)
        try {
            val entries = linkedMapOf<String, File>()
            config.customCoverPath.trim().takeIf { it.isNotEmpty() }?.let { coverPath ->
                val cover = File(coverPath)
                require(cover.isFile && ComicExporter.isDecodableImage(cover)) { "独立封面不可用，请重新选择" }
                val ext = ComicExporter.imageExtension(cover) ?: "png"
                addZipFileEntry(entries, "ch000_cover.$ext", cover)
            }
            val chDigits = maxOf(3, sorted.size.toString().length)
            sorted.forEachIndexed { index, ch ->
                val seqTag = String.format(Locale.ROOT, "ch%0${chDigits}d", index + 1)
                val chDir = File(tempDir, seqTag).apply { mkdirs() }
                val rendered = if (asWebtoon || ch.format == ComicFormat.WEBTOON_STRIP) {
                    pageRenderer.renderWebtoonStrips(
                        ch, chDir,
                        stripWidth = config.exportWidthPx.coerceIn(480, 2160),
                        maxStripHeightPx = config.maxStripHeightPx.coerceIn(1280, 16384),
                        compressionFormat = fmt,
                        compressionQuality = config.compressionQuality,
                        authorWatermark = config.authorName,
                        maxSliceBytes = config.maxSliceBytes.coerceAtLeast(0L)
                    )
                } else {
                    pageRenderer.renderMangaPages(
                        ch, chDir,
                        pageWidth = config.exportWidthPx.coerceIn(720, 4096),
                        pageHeight = ((config.exportWidthPx.coerceIn(720, 4096) * 2048f) / 1440f).toInt().coerceIn(960, 4096),
                        rightToLeft = ch.rightToLeft,
                        verticalText = ch.rightToLeft,
                        compressionFormat = fmt,
                        compressionQuality = config.compressionQuality,
                        authorWatermark = config.authorName
                    )
                }
                check(rendered.isNotEmpty()) { "${ch.title} 没有可导出的图像" }
                val pageDigits = maxOf(3, rendered.size.toString().length)
                rendered.forEachIndexed { idx, file ->
                    val name = String.format(
                        Locale.ROOT,
                        "%s_p%0${pageDigits}d.%s",
                        seqTag,
                        idx + 1,
                        file.extension.ifBlank { config.exportFormat.extension }
                    )
                    addZipFileEntry(entries, name, file)
                }
            }
            writeZipFromFiles(entries, emptyMap(), outputZip)
            ComicPublishManifest.writeManifest(
                outputZip,
                if (asWebtoon) ComicPublishManifest.ACTION_WEBTOON_ZIP else ComicPublishManifest.ACTION_RENAMED_FLAT_ZIP,
                projectId,
                sorted
            )
            return outputZip
        } finally {
            tempDir.deleteRecursively()
        }
    }

    /** 导出可编辑 `.hgcomic.zip` 整项目工程包（含章节 JSON、原始分格图片及视觉圣经），支持跨设备恢复迁移。 */
    fun exportEditableProjectBundle(
        projectId: String,
        comicStore: ComicBookStore,
        outputZip: File
    ): File = exportEditableProjectBundle(projectId, comicStore, outputZip, MAX_BUNDLE_JSON_ENTRY_BYTES)

    fun exportEditableProjectBundle(
        projectId: String,
        comicStore: ComicBookStore,
        outputZip: File,
        maxJsonChunkBytes: Long,
        maxArchiveBytes: Long = PORTABLE_ARCHIVE_LIMIT_BYTES
    ): File {
        require(maxArchiveBytes in 1L..PORTABLE_ARCHIVE_LIMIT_BYTES)
        require(maxJsonChunkBytes in 1024L..MAX_BUNDLE_JSON_ENTRY_BYTES) {
            "工程包 JSON 分块上限无效：$maxJsonChunkBytes"
        }
        require(ComicPublishManifest.isSafeProjectId(projectId)) { "无效的工程 ID：$projectId" }
        val chapters = comicStore.archiveChapters(projectId).sortedWith(comicReadingOrder)
        chapters.checkArchive(projectId)
        val bible = ComicBibleStore(comicStore.rootFilesDir).archiveBible(projectId)
        val productionSettings = comicStore.loadProductionSettings(projectId)
        require(chapters.isNotEmpty() || bible != null || productionSettings != null) {
            "没有可备份的漫画章节、制作偏好或视觉设定"
        }
        val fileEntries = linkedMapOf<String, File>()
        val textEntries = linkedMapOf<String, ByteArray>()
        val indexEntries = mutableListOf<ComicEditableBundleFile>()
        val mappedPaths = mutableSetOf<String>()

        fun addMedia(rawPath: String, baseDir: String, kind: String) {
            val original = rawPath.trim()
            if (original.isEmpty()) return
            val normalized = ComicPublishManifest.normalizeMediaPath(original)
            if (normalized.isEmpty() || normalized.startsWith("http://") || normalized.startsWith("https://")) return
            if (!mappedPaths.add(normalized)) return
            val file = File(normalized)
            require(file.isFile && file.length() > 0L) { "工程包素材缺失：${file.name}" }
            require(file.length() <= MAX_BUNDLE_ENTRY_BYTES) { "工程包素材超过单条目大小上限：${file.name}" }
            if (kind == "BIBLE_MEDIA" || isImageMediaName(file.name)) {
                require(ComicExporter.isDecodableImage(file)) { "工程包图片损坏：${file.name}" }
            }
            val safeName = ComicPublishManifest.sanitizeZipFileName(file.name, "media")
            val stem = if (safeName.contains('.')) safeName.substringBeforeLast('.') else safeName
            val ext = if (safeName.contains('.')) ".${safeName.substringAfterLast('.')}" else ""
            var entryName = "$baseDir/$safeName"
            var suffix = 2
            while (entryName in fileEntries) {
                entryName = "$baseDir/${stem}_$suffix$ext"
                suffix++
            }
            require(ComicPublishManifest.isSafeZipEntryName(entryName)) { "工程包媒体路径不安全：$entryName" }
            fileEntries[entryName] = file
            indexEntries += ComicEditableBundleFile(
                originalPath = original,
                normalizedPath = normalized,
                entryName = entryName,
                kind = kind
            )
        }

        chapters.forEachIndexed { index, ch ->
            val seqTag = String.format(Locale.ROOT, "ch%03d", index + 1)
            val safeId = ComicPublishManifest.sanitizeZipFileName(ch.id, "chapter")
            ch.mediaPaths().forEach { path ->
                addMedia(path, "media/chapters/${seqTag}_$safeId", "CHAPTER_MEDIA")
            }
        }
        bible?.allMediaPaths()?.forEach { path ->
            addMedia(path, "media/bible", "BIBLE_MEDIA")
        }

        // Size each chapter once. Summing individually wrapped lists is a conservative
        // bound; never build a single huge JSON string just to discover it needs splitting.
        val chapterSerializer = ListSerializer(ComicChapter.serializer())
        val chunkFiles = mutableListOf<String>()
        val currentChunk = mutableListOf<ComicChapter>()
        var chunkBytes = 0L
        fun flushChunk(last: Boolean) {
            val name = if (last && chunkFiles.isEmpty()) "chapters.json" else
                String.format(Locale.ROOT, "chapters/ch_%03d.json", chunkFiles.size)
            val bytes = bundleJson.encodeToString(chapterSerializer, currentChunk).toByteArray(StandardCharsets.UTF_8)
            require(bytes.size.toLong() <= maxJsonChunkBytes) { "工程包章节分片超过 JSON 大小上限" }
            textEntries[name] = bytes
            chunkFiles += name
            currentChunk.clear()
            chunkBytes = 0L
        }
        for (ch in chapters) {
            val size = bundleJson.encodeToString(chapterSerializer, listOf(ch)).toByteArray(StandardCharsets.UTF_8).size
            require(size <= maxJsonChunkBytes) { "单话章节数据超过工程包 JSON 上限：${ch.id}" }
            if (chunkBytes + size > maxJsonChunkBytes) flushChunk(last = false)
            currentChunk += ch
            chunkBytes += size
        }
        flushChunk(last = true)
        if (chunkFiles.size > 1) {
            textEntries["chapters_manifest.json"] = bundleJson.encodeToString(
                ComicEditableChaptersManifest.serializer(),
                ComicEditableChaptersManifest(files = chunkFiles, totalChapters = chapters.size)
            ).toByteArray(StandardCharsets.UTF_8)
        }
        if (bible != null) {
            textEntries["comic_bible.json"] = bundleJson.encodeToString(ComicBibleState.serializer(), bible)
                .toByteArray(StandardCharsets.UTF_8)
        }
        if (productionSettings != null) {
            textEntries["production_settings.json"] = bundleJson.encodeToString(
                ComicProductionSettings.serializer(),
                productionSettings
            ).toByteArray(StandardCharsets.UTF_8)
        }
        textEntries["bundle_index.json"] = bundleJson.encodeToString(
            ComicEditableBundleIndex.serializer(),
            ComicEditableBundleIndex(files = indexEntries, projectId = projectId, chapterCount = chapters.size)
        ).toByteArray(StandardCharsets.UTF_8)

        require(fileEntries.size + textEntries.size <= MAX_BUNDLE_ENTRY_COUNT) { "工程包条目过多，超出导出上限" }
        textEntries.forEach { (name, bytes) ->
            require(bytes.size.toLong() <= MAX_BUNDLE_JSON_ENTRY_BYTES) { "工程包 JSON 条目过大：$name" }
        }
        val mediaBytes = fileEntries.values.sumOf { it.length() }
        val jsonBytes = textEntries.values.sumOf { it.size.toLong() }
        val usable = StorageSpaceGuard.getAvailableBytes(checkNotNull(outputZip.absoluteFile.parentFile))
        require(mediaBytes + jsonBytes <= usable) { "目标磁盘空间不足，无法安全导出工程包" }

        writeZipFromFiles(fileEntries, textEntries, outputZip, maxArchiveBytes) { commit ->
            comicStore.commitEditableBundle(projectId, chapters, bible, productionSettings, commit)
        }
        ComicPublishManifest.writeManifest(outputZip, ComicPublishManifest.ACTION_EDITABLE_PROJECT_BUNDLE,
            projectId, chapters, bible, productionSettings)
        return outputZip
    }

    /**
     * 从 `.hgcomic.zip` 工程包安全解包导入（严格防范 ZIP-Slip 路径穿越与重复条目），
     * 将全部章节/候选/历史/圣经媒体迁移到目标工程目录并返回导入的章节数量。
     */
    fun importEditableProjectBundle(
        bundleZip: File,
        targetProjectId: String,
        comicStore: ComicBookStore,
        conflictPolicy: ComicImportConflictPolicy = ComicImportConflictPolicy.SAVE_AS_NEW_VERSION,
        checkActive: () -> Unit = {}
    ): Int {
        require(ComicPublishManifest.isSafeProjectId(targetProjectId)) { "无效的目标工程 ID：$targetProjectId" }
        require(bundleZip.isFile) { "工程包不存在" }
        require(bundleZip.length() <= PORTABLE_ARCHIVE_LIMIT_BYTES) { "工程包超过导入大小上限" }
        val tempRoot = File(
            comicStore.rootFilesDir,
            "agent_comics/.import_${System.currentTimeMillis()}_${java.util.UUID.randomUUID().toString().take(8)}"
        ).apply { mkdirs() }
        val canonicalRoot = tempRoot.canonicalFile.toPath()
        val extracted = linkedMapOf<String, File>()
        try {
            ZipInputStream(FileInputStream(bundleZip)).use { zin ->
                val buf = ByteArray(16_384)
                val seenEntries = mutableSetOf<String>()
                val byteLimit = (StorageSpaceGuard.getAvailableBytes(tempRoot) / 2 - 16L * 1024 * 1024).coerceAtLeast(0L)
                var extractedBytes = 0L
                while (true) {
                    val entry = zin.nextEntry ?: break
                    require(seenEntries.size < MAX_BUNDLE_ENTRY_COUNT) { "工程包条目过多" }
                    val rawName = entry.name
                    val isDirectory = entry.isDirectory || rawName.endsWith("/")
                    val checkName = if (isDirectory) rawName.removeSuffix("/") else rawName
                    require(ComicPublishManifest.isSafeZipEntryName(checkName)) {
                        "检测到非法压缩包路径：$rawName"
                    }
                    if (isDirectory) {
                        require(seenEntries.add("$checkName/")) { "工程包包含重复条目：$rawName" }
                        zin.closeEntry()
                        continue
                    }
                    require(seenEntries.add(checkName)) { "工程包包含重复条目：$checkName" }
                    val target = File(tempRoot, checkName).canonicalFile
                    require(target.toPath().startsWith(canonicalRoot) && target.toPath() != canonicalRoot) {
                        "检测到非法压缩包路径：$rawName"
                    }
                    target.parentFile?.mkdirs()
                    var written = 0L
                    target.outputStream().use { out ->
                        while (true) {
                            checkActive()
                            val n = zin.read(buf)
                            if (n <= 0) break
                            written += n
                            extractedBytes += n
                            require(extractedBytes <= byteLimit) { "存储空间不足，无法安全导入工程包" }
                            if (checkName.endsWith(".json")) require(written <= MAX_BUNDLE_JSON_ENTRY_BYTES) { "工程包描述文件过大" }
                            require(written <= MAX_BUNDLE_ENTRY_BYTES) { "工程包条目过大：$rawName" }
                            out.write(buf, 0, n)
                        }
                    }
                    zin.closeEntry()
                    extracted[checkName] = target
                }
            }

            val singleChaptersFile = extracted["chapters.json"] ?: File(tempRoot, "chapters.json").takeIf { it.isFile }
            val chaptersManifestFile = extracted["chapters_manifest.json"] ?: File(tempRoot, "chapters_manifest.json").takeIf { it.isFile }
            require(singleChaptersFile == null || chaptersManifestFile == null) { "工程包章节索引冲突" }
            val parsedChapters = when {
                singleChaptersFile != null -> bundleJson.decodeFromString(
                    ListSerializer(ComicChapter.serializer()),
                    singleChaptersFile.readText(StandardCharsets.UTF_8)
                )
                chaptersManifestFile != null -> {
                    val manifest = bundleJson.decodeFromString(
                        ComicEditableChaptersManifest.serializer(),
                        chaptersManifestFile.readText(StandardCharsets.UTF_8)
                    )
                    require(manifest.files.isNotEmpty() && manifest.files.distinct().size == manifest.files.size) {
                        "工程包章节分片清单无效"
                    }
                    manifest.files.flatMap { chunkPath ->
                        require(ComicPublishManifest.isSafeZipEntryName(chunkPath) && chunkPath.startsWith("chapters/") && chunkPath.endsWith(".json")) {
                            "工程包章节分片路径非法：$chunkPath"
                        }
                        val chunkFile = extracted[chunkPath] ?: error("工程包缺少章节分片：$chunkPath")
                        bundleJson.decodeFromString(
                            ListSerializer(ComicChapter.serializer()),
                            chunkFile.readText(StandardCharsets.UTF_8)
                        )
                    }.also { decoded ->
                        require(decoded.size == manifest.totalChapters) { "工程包章节数量与分片清单不一致" }
                    }
                }
                else -> error("工程包缺少 chapters.json")
            }
            val indexFile = extracted["bundle_index.json"]
            val index = indexFile?.let {
                bundleJson.decodeFromString(ComicEditableBundleIndex.serializer(), it.readText(StandardCharsets.UTF_8))
            }
            val sourceId = parsedChapters.firstOrNull()?.projectId ?: index?.projectId
            require(sourceId != null && ComicPublishManifest.isSafeProjectId(sourceId)) { "工程包缺少有效的源项目" }
            require(index?.projectId == null || index.projectId == sourceId) { "工程包索引与章节归属不一致" }
            require(index?.chapterCount == null || index.chapterCount == parsedChapters.size) { "工程包章节数量与索引不一致" }
            // Only a new, explicitly zero-chapter index may describe a template. A truncated
            // chapter list in an ordinary or legacy bundle must not turn into a valid import.
            require(parsedChapters.isNotEmpty() || (index?.chapterCount == 0 && singleChaptersFile != null &&
                ("production_settings.json" in extracted || "comic_bible.json" in extracted))) { "工程包内没有漫画章节或设定" }
            parsedChapters.checkArchive(sourceId)

            val settingsFile = extracted["production_settings.json"] ?: File(tempRoot, "production_settings.json").takeIf { it.isFile }
            val parsedProductionSettings = settingsFile?.let { file ->
                bundleJson.decodeFromString(
                    ComicProductionSettings.serializer(),
                    file.readText(StandardCharsets.UTF_8)
                ).also {
                    require(it.maxBudgetCny.isFinite() && it.maxBudgetCny >= 0.0) { "工程包制作预算配置无效" }
                }
            }

            val indexByPath = mutableMapOf<String, String>()
            if (index != null) {
                val seenIndexEntries = mutableSetOf<String>()
                index.files.forEach { item ->
                    require(ComicPublishManifest.isSafeZipEntryName(item.entryName) && item.entryName.startsWith("media/") &&
                        extracted.containsKey(item.entryName)) {
                        "工程包索引包含非法条目：${item.entryName}"
                    }
                    require(seenIndexEntries.add(item.entryName)) { "工程包索引包含重复条目：${item.entryName}" }
                    val normalizedOriginal = ComicPublishManifest.normalizeMediaPath(item.originalPath)
                    val normalizedPath = ComicPublishManifest.normalizeMediaPath(item.normalizedPath)
                    for (key in listOf(normalizedPath, normalizedOriginal, item.entryName).filter { it.isNotBlank() }) {
                        val prior = indexByPath.put(key, item.entryName)
                        require(prior == null || prior == item.entryName) { "工程包媒体索引冲突" }
                    }
                }
            }

            val bibleFile = extracted["comic_bible.json"] ?: File(tempRoot, "comic_bible.json").takeIf { it.isFile }
            val parsedBible = if (bibleFile != null) {
                val parsed = bundleJson.decodeFromString(
                    ComicBibleState.serializer(),
                    bibleFile.readText(StandardCharsets.UTF_8)
                )
                require(parsed.projectId == sourceId) { "工程包视觉设定与章节归属不一致" }
                parsed
            } else null

            fun slotKey(chapter: ComicChapter): Pair<Int, Int> =
                (chapter.parentChapterNumber ?: chapter.chapterNumber) to (chapter.subEpisodeIndex ?: 0)

            val existingChapters = comicStore.archiveChapters(targetProjectId)
            val usedIds = existingChapters.map { it.id }.toMutableSet()
            val existingSlots = existingChapters.map(::slotKey).toSet()
            val primarySlots = existingChapters.filter { it.isPrimaryEdition }.mapTo(mutableSetOf(), ::slotKey)
            val plans = parsedChapters.sortedWith(comicReadingOrder).map { rawCh ->
                val slot = slotKey(rawCh)
                // A bundle can contain several editions of one slot. Only the destination can
                // conflict with an incoming edition; preserve sibling IDs on a clean restore.
                val conflict = rawCh.id in usedIds || slot in existingSlots
                if (conflict && conflictPolicy == ComicImportConflictPolicy.FAIL) {
                    throw IllegalArgumentException("导入冲突：目标工程已存在第 ${rawCh.chapterNumber} 话或同槽位版本《${rawCh.title}》")
                }
                val finalId = if (conflict) generateImportChapterId(usedIds) else rawCh.id
                usedIds += finalId
                val primary = !conflict && rawCh.isPrimaryEdition && primarySlots.add(slot)
                Triple(rawCh, finalId, primary)
            }

            val copiedPaths = mutableMapOf<String, String>()
            val reservedDestPaths = mutableSetOf<String>()
            val stagedMedia = linkedMapOf<File, File>()

            fun resolveEntry(rawPath: String, legacyChapterId: String?): String? {
                val trimmed = rawPath.trim()
                if (trimmed.isEmpty()) return null
                val normalized = ComicPublishManifest.normalizeMediaPath(trimmed)
                indexByPath[normalized]?.let { entry ->
                    if (entry in extracted) return entry
                }
                if (indexFile != null) return null
                val fileName = File(normalized).name
                if (fileName.isEmpty()) return null
                if (legacyChapterId != null) {
                    val direct = "media/$legacyChapterId/$fileName"
                    if (direct in extracted) return direct
                }
                val matches = extracted.keys.filter { key ->
                    key.startsWith("media/") && File(key).name == fileName
                }
                return matches.singleOrNull()
            }

            fun rewritePath(
                rawPath: String,
                legacyChapterId: String?,
                destDir: File,
                requireImage: Boolean,
                onLegacyMissing: (() -> Unit)? = null
            ): String {
                val trimmed = rawPath.trim()
                if (trimmed.isEmpty()) return ""
                if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) return trimmed
                val entryName = resolveEntry(trimmed, legacyChapterId)
                if (entryName == null) {
                    // Only derived previews/exports can be discarded and generated again.
                    if (indexFile == null && onLegacyMissing != null) {
                        onLegacyMissing()
                        return ""
                    }
                    error("工程包缺少素材或无法唯一定位：${File(trimmed).name}")
                }
                val source = extracted.getValue(entryName)
                val imageLike = requireImage || isImageMediaName(source.name)
                require(source.length() > 0L && (!imageLike || ComicExporter.isDecodableImage(source))) { "工程包素材损坏：$entryName" }
                val cacheKey = "${destDir.canonicalPath}|$entryName"
                copiedPaths[cacheKey]?.let { return it }
                val safeName = ComicPublishManifest.sanitizeZipFileName(source.name, "media")
                val stem = if (safeName.contains('.')) safeName.substringBeforeLast('.') else safeName
                val ext = if (safeName.contains('.')) ".${safeName.substringAfterLast('.')}" else ""
                var destFile = File(destDir, safeName)
                var suffix = 2
                while (destFile.exists() || destFile.absolutePath in reservedDestPaths) {
                    destFile = File(destDir, "${stem}_$suffix$ext")
                    suffix++
                }
                checkActive()
                val staged = File.createTempFile("import-", ".asset", tempRoot)
                source.copyTo(staged, overwrite = true)
                stagedMedia[destFile] = staged
                reservedDestPaths += destFile.absolutePath
                copiedPaths[cacheKey] = destFile.absolutePath
                return destFile.absolutePath
            }

            val imported = mutableListOf<ComicChapter>()
            plans.forEach { (rawCh, finalId, primary) ->
                val mediaDir = safeChapterSubdir(comicStore.rootFilesDir, targetProjectId, finalId, "media")
                val exportsDir = safeChapterSubdir(comicStore.rootFilesDir, targetProjectId, finalId, "exports")
                var legacyExportsIncomplete = false
                val panels = rawCh.panels.map { panel ->
                    val importedImage = rewritePath(panel.imagePath, rawCh.id, mediaDir, requireImage = true)
                    val importedRendered = rewritePath(panel.renderedPath, rawCh.id, mediaDir, requireImage = true) {
                        legacyExportsIncomplete = true
                    }
                    val importedSecondary = rewritePath(panel.secondaryImagePath, rawCh.id, mediaDir, requireImage = true)
                    val importedHistory = panel.historyImagePaths.mapIndexedNotNull { index, path ->
                        rewritePath(path, rawCh.id, mediaDir, requireImage = true).takeIf { it.isNotBlank() }
                            ?.let { it to panel.historyStyles.getOrNull(index) }
                    }
                    val importedCandidates = panel.candidates.mapNotNull { candidate ->
                        val path = rewritePath(candidate.imagePath, rawCh.id, mediaDir, requireImage = true)
                        if (path.isBlank()) null else candidate.copy(imagePath = path)
                    }
                    panel.copy(
                        imagePath = importedImage,
                        renderedPath = importedRendered,
                        secondaryImagePath = importedSecondary,
                        historyImagePaths = importedHistory.map { it.first },
                        historyStyles = importedHistory.map { it.second }.dropLastWhile { it == null },
                        candidates = importedCandidates,
                        status = when {
                            panel.status == ComicPanelStatus.RENDERING -> ComicPanelStatus.PENDING
                            panel.status == ComicPanelStatus.READY && importedImage.isBlank() -> ComicPanelStatus.PENDING
                            else -> panel.status
                        }
                    )
                }
                val pages = rawCh.pages.map { page ->
                    page.copy(
                        renderedPagePath = rewritePath(page.renderedPagePath, rawCh.id, exportsDir, requireImage = false) {
                            legacyExportsIncomplete = true
                        }
                    )
                }
                val exportedCover = rewritePath(rawCh.exportedCoverPath, rawCh.id, exportsDir, requireImage = true) {
                    legacyExportsIncomplete = true
                }
                val exportedStrips = rawCh.exportedStripPaths.mapNotNull { path ->
                    rewritePath(path, rawCh.id, exportsDir, requireImage = true) {
                        legacyExportsIncomplete = true
                    }.takeIf { it.isNotBlank() }
                }
                val exportedPdf = rewritePath(rawCh.exportedPdfPath, rawCh.id, exportsDir, requireImage = false) {
                    legacyExportsIncomplete = true
                }
                val exportedCbz = rewritePath(rawCh.exportedCbzPath, rawCh.id, exportsDir, requireImage = false) {
                    legacyExportsIncomplete = true
                }
                val rewritten = rawCh.copy(
                    id = finalId,
                    projectId = targetProjectId,
                    shotLinks = if (targetProjectId == rawCh.projectId) rawCh.shotLinks else emptyMap(),
                    lastProductionBatchId = "",
                    isPrimaryEdition = primary,
                    panels = panels,
                    pages = if (legacyExportsIncomplete) pages.map { it.copy(renderedPagePath = "") } else pages,
                    exportedCoverPath = if (legacyExportsIncomplete) "" else exportedCover,
                    exportedStripPaths = if (legacyExportsIncomplete) emptyList() else exportedStrips,
                    exportedPdfPath = if (legacyExportsIncomplete) "" else exportedPdf,
                    exportedCbzPath = if (legacyExportsIncomplete) "" else exportedCbz,
                    exportedVersion = if (legacyExportsIncomplete) null else rawCh.exportedVersion,
                    exportOptionsKey = if (legacyExportsIncomplete) "" else rawCh.exportOptionsKey
                )
                imported += rewritten
            }

            val importedBible = parsedBible?.let { parsed ->
                val bibleMediaDir = safeBibleMediaDir(comicStore.rootFilesDir, targetProjectId)
                parsed.mapArchiveMedia { path ->
                    rewritePath(path, null, bibleMediaDir, requireImage = true)
                }.copy(projectId = targetProjectId)
            }
            checkActive()
            comicStore.installEditableBundle(
                targetProjectId, imported, stagedMedia, importedBible, checkActive, parsedProductionSettings
            )
            return imported.size
        } finally {
            tempRoot.deleteRecursively()
        }
    }

    private const val MAX_BUNDLE_ENTRY_BYTES = 512L * 1024L * 1024L
    private const val MAX_BUNDLE_JSON_ENTRY_BYTES = 32L * 1024L * 1024L
    private const val MAX_BUNDLE_ENTRY_COUNT = 100_000

    @Serializable
    private data class ComicEditableChaptersManifest(
        val files: List<String> = emptyList(),
        val totalChapters: Int = 0
    )

    @OptIn(ExperimentalSerializationApi::class)
    @Serializable
    private data class ComicLayeredBubbleExport(
        val id: String,
        val speaker: String = "",
        val text: String,
        val type: ComicBubbleType = ComicBubbleType.SPEECH,
        val anchor: ComicBubbleAnchor = ComicBubbleAnchor.TOP_LEFT,
        val normalizedX: Float = anchor.defaultX,
        val normalizedY: Float = anchor.defaultY,
        val tailTowardX: Float? = null,
        val tailTowardY: Float? = null,
        val fontScale: Float = 1.0f,
        val verticalTextOverride: Boolean? = null,
        @EncodeDefault(EncodeDefault.Mode.NEVER) val sfxStyle: ComicSfxStyle? = null,
        val caption: ComicCaption? = null,
        @EncodeDefault(EncodeDefault.Mode.NEVER) val captionStyle: ComicCaptionStyle? = null,
        @EncodeDefault(EncodeDefault.Mode.NEVER) val placementZone: ComicBubblePlacementZone = ComicBubblePlacementZone.IN_PANEL,
        @EncodeDefault(EncodeDefault.Mode.NEVER) val targetSubPanel: ComicBubbleSubPanel = ComicBubbleSubPanel.PRIMARY
    )

    @OptIn(ExperimentalSerializationApi::class)
    @Serializable
    private data class ComicLayeredPanelExport(
        val id: String,
        val panelIndex: Int,
        val pageIndex: Int = 0,
        val aspect: ComicPanelAspect = ComicPanelAspect.WIDE_16_9,
        val relativeRawFile: String = "",
        val relativeSecondaryFile: String = "",
        val gutterTransition: String? = null,
        val gutterHeightMultiplier: Float = 1.0f,
        val compositeLayout: String? = null,
        val secondaryCropFocusX: Float = 0.5f,
        val secondaryCropFocusY: Float = 0.5f,
        val compositeSecondaryRatio: Float = 0.36f,
        val compositeDiagonalAngleOffset: Float = 0.08f,
        @EncodeDefault(EncodeDefault.Mode.NEVER) val insetFocusPrompt: String = "",
        val actionBeat: String? = null,
        val eyeLine: String? = null,
        val poseTemplateTag: String = "",
        val lightingKey: String? = null,
        val accentColorHint: String = "",
        @EncodeDefault(EncodeDefault.Mode.NEVER) val safeZoneHint: String = "",
        @EncodeDefault(EncodeDefault.Mode.NEVER) val cameraAngle: String = "",
        @EncodeDefault(EncodeDefault.Mode.NEVER) val characterNames: List<String> = emptyList(),
        @EncodeDefault(EncodeDefault.Mode.NEVER) val sceneName: String = "",
        @EncodeDefault(EncodeDefault.Mode.NEVER) val visualPrompt: String = "",
        @EncodeDefault(EncodeDefault.Mode.NEVER) val modelOverride: String = "",
        @EncodeDefault(EncodeDefault.Mode.NEVER) val effects: ComicPanelEffects? = null,
        @EncodeDefault(EncodeDefault.Mode.NEVER) val drawnStyle: ComicStyleSnapshot? = null,
        @EncodeDefault(EncodeDefault.Mode.NEVER) val director: com.huangguo.drama.domain.model.ComicDirectorSnapshot? = null,
        @EncodeDefault(EncodeDefault.Mode.NEVER) val occlusionRegions: List<ComicOcclusionRegion> = emptyList(),
        val bubbles: List<ComicLayeredBubbleExport> = emptyList()
    )

    @Serializable
    private data class ComicLayeredPageExport(
        val pageIndex: Int,
        val layoutTemplate: ComicPageLayoutTemplate = ComicPageLayoutTemplate.GRID_2X2,
        val panelIds: List<String> = emptyList(),
        val relativePageFile: String = "",
        val isDoubleSpread: Boolean = false,
        val borderless: Boolean = false,
        val bleedOut: Boolean = false,
        val customPanelWeights: List<Float> = emptyList(),
        val gutterScale: Float = 1.0f,
        val marginScale: Float = 1.0f
    )

    @OptIn(ExperimentalSerializationApi::class)
    @Serializable
    private data class ComicLayeredChapterExport(
        val chapterNumber: Int,
        val parentChapterNumber: Int? = null,
        val subEpisodeIndex: Int? = null,
        val subEpisodeTotal: Int? = null,
        val title: String,
        val format: ComicFormat = ComicFormat.WEBTOON_STRIP,
        val artStyle: ComicArtStyle = ComicArtStyle.MANHWA_PAINTED,
        val readingDirection: ComicReadingDirection = ComicReadingDirection.LTR,
        val defaultAspect: ComicPanelAspect = ComicPanelAspect.WIDE_16_9,
        @EncodeDefault(EncodeDefault.Mode.NEVER) val authorName: String = "",
        @EncodeDefault(EncodeDefault.Mode.NEVER) val tonePostProcess: ComicTonePostProcess? = null,
        @EncodeDefault(EncodeDefault.Mode.NEVER) val typography: ComicTypographyConfig? = null,
        @EncodeDefault(EncodeDefault.Mode.NEVER) val hookEnding: String = "",
        @EncodeDefault(EncodeDefault.Mode.NEVER) val editionLabel: String = "",
        val isPrimaryEdition: Boolean = true,
        @EncodeDefault(EncodeDefault.Mode.NEVER) val groupId: String = "",
        @EncodeDefault(EncodeDefault.Mode.NEVER) val continuityNotes: String = "",
        val layers: List<String> = listOf("raw_panels", "pages", "bubbles_and_chapters.json"),
        val relativePageFiles: List<String> = emptyList(),
        val panels: List<ComicLayeredPanelExport> = emptyList(),
        val pages: List<ComicLayeredPageExport> = emptyList()
    )

    private fun ComicChapter.toLayeredExportDto(
        rawEntryByPanelIndex: Map<Int, String>,
        pageEntryNames: List<String>,
        secondaryEntryByPanelIndex: Map<Int, String> = emptyMap()
    ): ComicLayeredChapterExport {
        val sortedPanels = panels.sortedBy { it.panelIndex }
        val exportedPanels = sortedPanels.mapIndexed { idx, panel ->
            ComicLayeredPanelExport(
                id = panel.id,
                panelIndex = panel.panelIndex,
                pageIndex = panel.pageIndex,
                aspect = panel.aspect,
                relativeRawFile = rawEntryByPanelIndex[idx].orEmpty(),
                relativeSecondaryFile = secondaryEntryByPanelIndex[idx].orEmpty(),
                gutterTransition = panel.gutterTransition?.name,
                gutterHeightMultiplier = panel.gutterHeightMultiplier,
                compositeLayout = panel.compositeLayout?.name,
                secondaryCropFocusX = panel.secondaryCropFocusX,
                secondaryCropFocusY = panel.secondaryCropFocusY,
                compositeSecondaryRatio = panel.compositeSecondaryRatio,
                compositeDiagonalAngleOffset = panel.compositeDiagonalAngleOffset,
                insetFocusPrompt = panel.insetFocusPrompt,
                actionBeat = panel.actionBeat.name.takeIf { it != "NONE" },
                eyeLine = panel.eyeLine.name.takeIf { it != "NONE" },
                poseTemplateTag = panel.poseTemplateTag,
                lightingKey = panel.lightingKey?.name,
                accentColorHint = panel.accentColorHint,
                safeZoneHint = panel.safeZoneHint,
                cameraAngle = panel.cameraAngle,
                characterNames = panel.characterNames,
                sceneName = panel.sceneName,
                visualPrompt = panel.visualPrompt,
                modelOverride = panel.modelOverride,
                effects = panel.effects,
                drawnStyle = panel.drawnStyle,
                director = panel.director,
                occlusionRegions = panel.occlusionRegions,
                bubbles = panel.bubbles.map { bubble ->
                    ComicLayeredBubbleExport(
                        id = bubble.id,
                        speaker = bubble.speaker,
                        text = bubble.text,
                        type = bubble.type,
                        anchor = bubble.anchor,
                        normalizedX = bubble.normalizedX,
                        normalizedY = bubble.normalizedY,
                        tailTowardX = bubble.tailTowardX,
                        tailTowardY = bubble.tailTowardY,
                        fontScale = bubble.fontScale,
                        verticalTextOverride = bubble.verticalTextOverride,
                        sfxStyle = bubble.sfxStyle,
                        caption = bubble.caption,
                        captionStyle = bubble.captionStyle,
                        placementZone = bubble.placementZone,
                        targetSubPanel = bubble.targetSubPanel
                    )
                }
            )
        }
        val exportedPages = if (format.isPaged) {
            pages.sortedBy { it.pageIndex }.mapIndexed { idx, page ->
                ComicLayeredPageExport(
                    pageIndex = page.pageIndex,
                    layoutTemplate = page.layoutTemplate,
                    panelIds = page.panelIds,
                    relativePageFile = pageEntryNames.getOrNull(idx).orEmpty(),
                    isDoubleSpread = page.isDoubleSpread,
                    borderless = page.borderless,
                    bleedOut = page.bleedOut,
                    customPanelWeights = page.customPanelWeights,
                    gutterScale = page.gutterScale,
                    marginScale = page.marginScale
                )
            }
        } else {
            emptyList()
        }
        val layers = buildList {
            add("raw_panels")
            if (secondaryEntryByPanelIndex.isNotEmpty()) add("secondary_panels")
            add("pages")
            add("bubbles_and_chapters.json")
        }
        return ComicLayeredChapterExport(
            chapterNumber = chapterNumber,
            parentChapterNumber = parentChapterNumber,
            subEpisodeIndex = subEpisodeIndex,
            subEpisodeTotal = subEpisodeTotal,
            title = title,
            format = format,
            artStyle = artStyle,
            readingDirection = readingDirection,
            defaultAspect = defaultAspect,
            authorName = authorName,
            tonePostProcess = tonePostProcess,
            typography = typography,
            hookEnding = hookEnding,
            editionLabel = editionLabel,
            isPrimaryEdition = isPrimaryEdition,
            groupId = groupId,
            continuityNotes = continuityNotes,
            layers = layers,
            relativePageFiles = pageEntryNames,
            panels = exportedPanels,
            pages = exportedPages
        )
    }

    private fun isImageMediaName(name: String): Boolean {
        val ext = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
        return ext in setOf("png", "jpg", "jpeg", "webp")
    }

    private fun generateImportChapterId(usedIds: Set<String>): String {
        while (true) {
            val candidate = "import_${java.util.UUID.randomUUID().toString().replace("-", "").take(16)}"
            if (candidate !in usedIds) return candidate
        }
    }

    private fun safeChapterSubdir(
        rootFilesDir: File,
        projectId: String,
        chapterId: String,
        dirName: String
    ): File {
        require(ComicPublishManifest.isSafeProjectId(projectId)) { "无效的目标工程 ID：$projectId" }
        require(ComicPublishManifest.isSafeProjectId(chapterId)) { "无效的章节 ID：$chapterId" }
        require(dirName == "media" || dirName == "exports") { "无效的章节子目录：$dirName" }
        val comicsRoot = File(rootFilesDir, "agent_comics").canonicalFile
        val projectDir = File(comicsRoot, projectId).canonicalFile
        val chapterDir = File(projectDir, chapterId).canonicalFile
        val dir = File(chapterDir, dirName).canonicalFile
        require(projectDir.toPath().startsWith(comicsRoot.toPath()) && projectDir.toPath() != comicsRoot.toPath() &&
            chapterDir.toPath().startsWith(projectDir.toPath()) && chapterDir.toPath() != projectDir.toPath() &&
            dir.toPath().startsWith(chapterDir.toPath()) && dir.toPath() != chapterDir.toPath()) {
            "工程包素材目标路径超出工程范围"
        }
        return dir
    }

    private fun safeBibleMediaDir(rootFilesDir: File, projectId: String): File {
        require(ComicPublishManifest.isSafeProjectId(projectId)) { "无效的目标工程 ID：$projectId" }
        val comicsRoot = File(rootFilesDir, "agent_comics").canonicalFile
        val dir = File(comicsRoot, "$projectId/bible_media").canonicalFile
        require(dir.toPath().startsWith(comicsRoot.toPath()) && dir.toPath() != comicsRoot.toPath()) {
            "视觉圣经媒体目录超出工程范围"
        }
        return dir
    }

    private fun addZipFileEntry(entries: MutableMap<String, File>, name: String, file: File) {
        require(ComicPublishManifest.isSafeZipEntryName(name)) { "非法 ZIP 条目路径：$name" }
        require(name !in entries) { "ZIP 存在重复导出条目：$name" }
        entries[name] = file
    }

    private fun addZipTextEntry(
        textEntries: MutableMap<String, ByteArray>,
        fileEntries: Map<String, File>,
        name: String,
        bytes: ByteArray
    ) {
        require(ComicPublishManifest.isSafeZipEntryName(name)) { "非法 ZIP 条目路径：$name" }
        require(name !in textEntries && name !in fileEntries) { "ZIP 存在重复导出条目：$name" }
        textEntries[name] = bytes
    }

    private fun writeZipFromFiles(
        fileEntries: Map<String, File>,
        byteEntries: Map<String, ByteArray>,
        outputZip: File,
        maxArchiveBytes: Long = Long.MAX_VALUE,
        withCommit: (() -> Unit) -> Unit = { commit -> commit() }
    ) {
        val allNames = fileEntries.keys + byteEntries.keys
        require(allNames.size == fileEntries.size + byteEntries.size) { "ZIP 存在重复导出条目" }
        allNames.forEach { name ->
            require(ComicPublishManifest.isSafeZipEntryName(name)) { "非法 ZIP 条目路径：$name" }
        }
        ComicExporter.writeFileAtomically(outputZip, withCommit = { commit ->
            checkRenderActive()
            withCommit {
                checkRenderActive()
                commit()
            }
        }) { rawOut ->
            // Count the actual ZIP stream (including its central directory) before atomic rename.
            ZipOutputStream(object : java.io.FilterOutputStream(rawOut) {
                private var remaining = maxArchiveBytes
                private fun count(bytes: Int) {
                    checkRenderActive()
                    require(bytes <= remaining) { "工程包超过导入大小上限，请减少素材后重试" }
                    remaining -= bytes
                }
                override fun close() = flush()
                override fun write(b: Int) {
                    count(1)
                    rawOut.write(b)
                }
                override fun write(b: ByteArray, off: Int, len: Int) {
                    count(len)
                    rawOut.write(b, off, len)
                }
            }).use { zip ->
                val buf = ByteArray(16_384)
                fileEntries.forEach { (name, file) ->
                    if (!file.isFile) throw IOException("缺失导出文件：${file.name}")
                    zip.putNextEntry(ZipEntry(name))
                    FileInputStream(file).use { input ->
                        while (true) {
                            val n = input.read(buf)
                            if (n <= 0) break
                            zip.write(buf, 0, n)
                        }
                    }
                    zip.closeEntry()
                }
                byteEntries.forEach { (name, bytes) ->
                    zip.putNextEntry(ZipEntry(name))
                    zip.write(bytes)
                    zip.closeEntry()
                }
                zip.finish()
            }
        }
    }
}
