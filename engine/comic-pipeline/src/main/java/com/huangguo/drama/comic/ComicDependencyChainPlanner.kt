package com.huangguo.drama.comic

import com.huangguo.drama.data.remote.isModerationRefusal
import com.huangguo.drama.media.moveFileAtomically
import android.graphics.Bitmap
import com.huangguo.drama.agent.AgentLlmBackend
import com.huangguo.drama.agent.incompleteReason
import com.huangguo.drama.agent.AgentModelProfile
import com.huangguo.drama.agent.ComicStyleExtractionDraft
import com.huangguo.drama.data.remote.ImageGenerationService
import com.huangguo.drama.data.DramaRepository
import com.huangguo.drama.data.OperationCosts
import com.huangguo.drama.data.estimateImageCallCostCny
import com.huangguo.drama.data.estimateModelRequestCny
import com.huangguo.drama.data.enrichWebtoonPanelsFromShotSettings
import com.huangguo.drama.data.readDirectorOverlayForComicPanel
import com.huangguo.drama.data.readComicScriptDirectorContext
import com.huangguo.drama.data.readWebtoonLayoutHintsForChapter
import com.huangguo.drama.data.requireProductionAllowed
import com.huangguo.drama.data.withMediaBudgetReservation
import com.huangguo.drama.data.remote.BudgetExceededException
import com.huangguo.drama.data.remote.ImageGenerationFailureGate
import com.huangguo.drama.data.remote.isDeterministicImageRejection
import com.huangguo.drama.data.remote.CloudImagePanelContext
import com.huangguo.drama.data.remote.ComfyUiPanelContext
import com.huangguo.drama.data.remote.isNaturalLanguageCloudModel
import com.huangguo.drama.domain.ProductionCostEstimator
import com.huangguo.drama.domain.model.WebtoonCloudSafetyTier
import com.huangguo.drama.data.remote.AdapterException
import com.huangguo.drama.data.remote.ModelSubmission
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import com.huangguo.drama.domain.model.ActualCostLedgerEntry
import com.huangguo.drama.domain.model.SceneTransitionType
import com.huangguo.drama.domain.model.ImageProviderType
import kotlinx.coroutines.NonCancellable
import java.util.UUID
import java.io.IOException
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.data.remote.hasReplacementOutfit
import com.huangguo.drama.domain.model.ImageModelConfig
import com.huangguo.drama.domain.model.SceneAsset
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

internal fun normalizedCharacterSelection(selectedCharacterNames: List<String>?): Set<String>? =
    selectedCharacterNames
        ?.map { it.trim().lowercase(Locale.ROOT) }
        ?.filter { it.isNotEmpty() }
        ?.toSet()

internal fun resolveCharacterPinnedSeed(
    panel: ComicPanel,
    bible: ComicBibleState?,
    selectedCharacterNames: List<String>?
): Long? {
    val bibleCharacters = bible?.characters.orEmpty()
    if (bibleCharacters.isEmpty()) return null
    val allowed = normalizedCharacterSelection(selectedCharacterNames)
    val byName = bibleCharacters.associateBy { it.characterName.trim().lowercase(Locale.ROOT) }
    return panel.characterNames.firstNotNullOfOrNull { rawName ->
        val lower = rawName.trim().lowercase(Locale.ROOT)
        if (lower.isEmpty() || (allowed != null && lower !in allowed)) return@firstNotNullOfOrNull null
        val entry = byName[lower] ?: return@firstNotNullOfOrNull null
        if (entry.locked) entry.pinnedSeed else null
    }
}

internal fun resolveContextCharacterSeed(
    panel: ComicPanel,
    characterSeedMap: Map<String, Long>,
    selectedCharacterNames: List<String>?
): Long? {
    if (characterSeedMap.isEmpty()) return null
    val allowed = normalizedCharacterSelection(selectedCharacterNames)
    val byName = characterSeedMap.entries.associate { (k, v) -> k.trim().lowercase(Locale.ROOT) to v }
    return panel.characterNames.firstNotNullOfOrNull { rawName ->
        val lower = rawName.trim().lowercase(Locale.ROOT)
        if (lower.isEmpty() || (allowed != null && lower !in allowed)) return@firstNotNullOfOrNull null
        byName[lower]
    }
}

internal fun resolveEffectiveSeed(
    explicitSeed: Long?,
    panel: ComicPanel,
    chapter: ComicChapter,
    bible: ComicBibleState?,
    fallbackToNow: Boolean,
    referenceContext: ComicRenderReferenceContext = ComicRenderReferenceContext()
): Long? = explicitSeed
    ?: panel.seed
    ?: resolveCharacterPinnedSeed(panel, bible, chapter.selectedCharacterNames)
    ?: resolveContextCharacterSeed(panel, referenceContext.characterSeedMap, chapter.selectedCharacterNames)
    ?: chapter.seed
    ?: bible?.seriesSeed
    ?: referenceContext.seriesSeed
    ?: if (fallbackToNow) System.currentTimeMillis() else null

internal fun candidateStatusSummary(status: ComicQualityStatus): String = when (status) {
    ComicQualityStatus.VISION_PASSED -> "视觉模型质检通过"
    ComicQualityStatus.VISION_FAILED -> "视觉模型质检未通过"
    ComicQualityStatus.LOCAL_ONLY -> "仅本地基础检查，未启用视觉模型抽检"
    ComicQualityStatus.VISION_ERROR -> "视觉质检调用异常，未评分"
    ComicQualityStatus.NOT_CHECKED -> "未评分（未启用质量检查）"
}


internal fun filterPanelCharacters(panel: ComicPanel, selectedCharacterNames: List<String>?): ComicPanel {
    val allowed = normalizedCharacterSelection(selectedCharacterNames) ?: return panel
    if (panel.characterNames.isEmpty()) return panel
    val filtered = panel.characterNames.filter { it.trim().lowercase(Locale.ROOT) in allowed }
    return if (filtered == panel.characterNames) panel else panel.copy(characterNames = filtered)
}


internal object ComicDependencyChainPlanner {
    fun suggestedRepairPromptFor(panel: ComicPanel): String? {
        if (panel.needsVisionReview()) return null
        panel.recheckResult?.takeIf { !it.passed && it.status != ComicQualityStatus.VISION_ERROR }?.let {
            return ComicRepair.prompt(panel, it)
        }
        return panel.repairPrompt.trim().takeIf { it.isNotEmpty() }
    }

    fun filterCharactersForComic(
        characters: List<CharacterAsset>,
        selectedCharacterNames: List<String>?
    ): List<CharacterAsset> {
        if (selectedCharacterNames == null) return characters
        val allowedNames = selectedCharacterNames
            .map { it.trim().lowercase(Locale.ROOT) }
            .filter { it.isNotEmpty() }
            .toSet()
        return if (allowedNames.isEmpty()) emptyList() else characters.filter {
            it.name.trim().lowercase(Locale.ROOT) in allowedNames
        }
    }

    /** 为生图、重绘与补全构建统一的角色立绘、场景概念与外貌服饰锚定上下文。 */

    fun resolvePreviousChapterContinuity(
        store: ComicBookStore,
        projectId: String,
        chapterNumber: Int,
        subEpisodeIndex: Int? = null
    ): String {
        val targetParent = chapterNumber
        val candidates = store.listChapters(projectId)
            .filter { it.projectId == projectId && it.panels.isNotEmpty() }
            .filter { chapter ->
                val parent = chapter.parentChapterNumber ?: chapter.chapterNumber
                when {
                    parent < targetParent -> true
                    parent > targetParent -> false
                    subEpisodeIndex != null -> {
                        val sub = chapter.subEpisodeIndex ?: 0
                        sub in 1 until subEpisodeIndex
                    }
                    else -> false
                }
            }
            .sortedWith(Comparator<ComicChapter> { left, right ->
                val leftSlot = (left.parentChapterNumber ?: left.chapterNumber) to (left.subEpisodeIndex ?: 0)
                val rightSlot = (right.parentChapterNumber ?: right.chapterNumber) to (right.subEpisodeIndex ?: 0)
                val slotOrder = rightSlot.first.compareTo(leftSlot.first)
                    .takeIf { it != 0 } ?: rightSlot.second.compareTo(leftSlot.second)
                if (slotOrder != 0) slotOrder else comicReadingOrder.compare(left, right)
            })
        for (chapter in candidates) {
            val summary = ComicScriptAdapter.summarizePreviousChapterContinuity(chapter)
            if (summary.isNotBlank()) return summary
        }
        return ""
    }
    /** 查找同一项目内距离当前 `(chapterNumber, subEpisodeIndex)` 最近的上一话章节。 */
    fun resolvePreviousChapter(
        store: ComicBookStore,
        projectId: String,
        chapterNumber: Int,
        subEpisodeIndex: Int? = null
    ): ComicChapter? = ComicContinuity.previousChapter(
        chapters = store.listChapters(projectId),
        projectId = projectId,
        targetParentChapterNumber = chapterNumber,
        targetSubEpisodeIndex = subEpisodeIndex
    )

    /** Each dependency joins two panels. Sort each connected component once, including scene returns. */
    fun buildDependencyChains(
        panels: List<ComicPanel>,
        harmonizeSameSceneTone: Boolean = false,
        observationContext: List<ComicPanel>? = null,
        usePreviousPanel: Boolean = true
    ): List<List<ComicPanel>> {
        val ordered = panels.sortedBy { it.panelIndex }
        val parent = IntArray(ordered.size) { it }
        fun root(index: Int): Int {
            var current = index
            while (parent[current] != current) {
                parent[current] = parent[parent[current]]
                current = parent[current]
            }
            return current
        }
        fun join(first: Int, second: Int) {
            parent[root(first)] = root(second)
        }
        val sceneIndices = mutableMapOf<String, Int>()
        ordered.forEachIndexed { index, panel ->
            val scene = panel.sceneName.trim().lowercase(Locale.ROOT)
            if (harmonizeSameSceneTone && scene.isNotEmpty()) {
                sceneIndices.put(scene, index)?.let { join(it, index) }
            }
            if (usePreviousPanel && index > 0 && shouldCarryPreviousPanelReference(ordered[index - 1], panel)) {
                join(index - 1, index)
            }
        }
        if (observationContext != null) {
            val selected = ordered.indices.associateBy { ordered[it].id }
            SceneStateTracker.forEachObservationDependency(observationContext, selected, ::join)
        }
        return ordered.indices.groupBy({ root(it) }, { ordered[it] }).values.toList()
    }

    /** 返修后若分数低于初稿且仍未通过，保留更高分初稿，避免越修越差（同分保持既有恢复语义）。 */
    fun chooseRepairedOrKeepOriginal(
        evaluated: ComicPanel,
        firstReport: ComicPanelQualityReport,
        repairedResult: ComicPanel,
        recheck: ComicPanelQualityReport,
        repairPrompt: String
    ): ComicPanel = when {
        recheck.passed -> repairedResult.copy(historyImagePaths = listOf(evaluated.imagePath))
        recheck.status != ComicQualityStatus.VISION_ERROR && recheck.score < firstReport.score ->
            evaluated.copy(
                status = ComicPanelStatus.FAILED,
                failureReason = "返修后分数下降（${firstReport.score}→${recheck.score}），已保留初稿：${firstReport.summary}",
                errorMessage = "返修后分数下降（${firstReport.score}→${recheck.score}），已保留初稿",
                repairPrompt = repairPrompt,
                historyImagePaths = listOf(repairedResult.imagePath)
            )
        else -> repairedResult.copy(
            status = ComicPanelStatus.FAILED,
            failureReason = recheck.summary.ifBlank { "漫画质检未通过" },
            errorMessage = recheck.summary.ifBlank { "漫画质检未通过" },
            historyImagePaths = listOf(evaluated.imagePath)
        )
    }

    /** 为云端多模态双人/三人镜头显式绑定去重后的参考图槽位、站位与各自着装状态，降低串脸与衣物互串。 */
}
