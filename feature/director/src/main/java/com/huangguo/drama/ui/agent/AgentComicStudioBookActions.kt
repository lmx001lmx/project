package com.huangguo.drama.ui.agent

import android.widget.Toast
import com.huangguo.drama.comic.ComicBatchJobMetadata
import com.huangguo.drama.comic.ComicBookPlanner
import com.huangguo.drama.comic.ComicBookProductionPlan
import com.huangguo.drama.comic.ComicChapter
import com.huangguo.drama.comic.ComicProjectQualityReport
import com.huangguo.drama.comic.ComicTrashBatchInfo
import com.huangguo.drama.data.estimateImageCallCostCny
import com.huangguo.drama.runCatchingCancellable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal suspend fun AgentComicRuntime.loadAllProjectChapters(): List<ComicChapter> = withContext(Dispatchers.IO) {
    comicBookStore?.archiveChapters(pid).orEmpty()
}

internal suspend fun AgentComicRuntime.loadBookProductionPlan(chs: List<ComicChapter>): ComicBookProductionPlan? {
    val remembered = comicBookStore?.loadProductionSettings(pid) ?: ComicBookPlanner.rememberedProductionSettings(pid)
    val costPerPanel = repository.estimateImageCallCostCny(comicImageConfig())
    val plan = ComicBookPlanner.buildBookProductionPlan(
        projectId = pid,
        episodes = episodes,
        existingChapters = chs,
        costPerPanelCny = costPerPanel,
        productionSettings = remembered,
        maxBudgetCny = remembered?.maxBudgetCny ?: 0.0,
        requireVision = comicRequiresVision
    )
    ComicBookPlanner.rememberProductionSettings(pid, plan.productionSettings)
    return plan
}

internal fun AgentComicRuntime.loadProjectQualityReport(chs: List<ComicChapter>): ComicProjectQualityReport? =
    ComicBookPlanner.buildProjectQualityReport(pid, chs, comicRequiresVision)

internal fun AgentComicRuntime.deleteChaptersRecoverably(targetIds: List<String>, expectedChapters: Map<String, ComicChapter>) {
    val store = comicBookStore ?: return
    launchComicTask("批量删除漫画话次") {
        val protectedPaths = repository.comicDeletionProtectedPaths()
        val result = withContext(Dispatchers.IO) {
            store.deleteChaptersRecoverably(pid, targetIds, protectedPaths, expectedChapters)
        }
        if (isCurrent()) {
            comicBatchDeleteResult = result
            val activeId = activeComicChapter?.id
            if (activeId != null && activeId in result.succeededIds) activeComicChapter = null
            reloadComicChapters(activeComicChapter?.id)
            val msg = if (result.failures.isEmpty()) {
                "已将 ${result.successCount} 话移入回收站，可随时恢复"
            } else {
                "已移入回收站 ${result.successCount} 话，${result.failureCount} 话未删除"
            }
            Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
        }
    }
}

internal suspend fun AgentComicRuntime.loadRecoverableDeleteBatches(): List<ComicTrashBatchInfo> = withContext(Dispatchers.IO) {
    comicBookStore?.listRecoverableBatches(pid).orEmpty()
}

internal fun AgentComicRuntime.restoreDeletedChapters(batchId: String) {
    val store = comicBookStore ?: return
    launchComicTask("恢复回收站漫画话次") {
        val result = withContext(Dispatchers.IO) { store.restoreDeletedChapters(pid, batchId) }
        if (isCurrent()) {
            comicBatchRestoreResult = result
            reloadComicChapters(activeComicChapter?.id)
            val msg = if (result.failures.isEmpty()) {
                "已恢复 ${result.restoredCount} 话"
            } else {
                "已恢复 ${result.restoredCount} 话，${result.failureCount} 话失败"
            }
            Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
        }
    }
}

internal fun AgentComicRuntime.branchEdition(original: ComicChapter) {
    val store = comicBookStore ?: return
    launchComicTask("创建漫画分支稿") {
        check(original.projectId == pid) { "漫画项目已切换" }
        val branch = withContext(Dispatchers.IO) { store.branchEdition(original) }
        if (isCurrent()) {
            activeComicChapter = branch
            Toast.makeText(context, "已复制分支稿，可单独编辑", Toast.LENGTH_SHORT).show()
        }
    }
}

internal fun AgentComicRuntime.setPrimaryEdition(chapterId: String, expectedChapter: ComicChapter) {
    val store = comicBookStore ?: return
    launchComicTask("设置主版本") {
        val updated = withContext(Dispatchers.IO) {
            store.setPrimaryEdition(pid, chapterId, expectedChapter = expectedChapter)
        }
        if (isCurrent()) {
            if (activeComicChapter?.id == chapterId && updated != null) activeComicChapter = updated
            reloadComicChapters(activeComicChapter?.id)
            Toast.makeText(context, "已更新主版本标记", Toast.LENGTH_SHORT).show()
        }
    }
}

internal fun AgentComicRuntime.updateEditionLabel(chapterId: String, label: String, expectedChapter: ComicChapter) {
    val store = comicBookStore ?: return
    launchComicTask("修改版本名称") {
        val updated = withContext(Dispatchers.IO) {
            store.updateEditionLabel(pid, chapterId, label, expectedChapter = expectedChapter)
        }
        if (isCurrent()) {
            if (activeComicChapter?.id == chapterId && updated != null) activeComicChapter = updated
            reloadComicChapters(activeComicChapter?.id)
            Toast.makeText(context, "已保存版本名称", Toast.LENGTH_SHORT).show()
        }
    }
}

internal fun AgentComicRuntime.normalizePrimaryEditions() {
    val store = comicBookStore ?: return
    launchComicTask("整理唯一主版本") {
        val changed = withContext(Dispatchers.IO) { store.normalizePrimaryEditions(pid) }
        if (isCurrent()) {
            reloadComicChapters(activeComicChapter?.id)
            Toast.makeText(
                context,
                if (changed > 0) "已整理 $changed 个版本的主稿标记" else "各版本组主稿标记已唯一",
                Toast.LENGTH_SHORT
            ).show()
        }
    }
}

internal fun AgentComicRuntime.startPlannedBatch(chapterNumbers: List<Int>, runInBg: Boolean, confirmed: ComicBookProductionPlan) {
    val store = comicBookStore ?: return
    comicScope.launch {
        val (settings, inputs) = runCatchingCancellable {
            withContext(Dispatchers.IO) {
                val existing = store.archiveChapters(pid)
                val remembered = store.loadProductionSettings(pid) ?: ComicBookPlanner.rememberedProductionSettings(pid)
                val selectedEpisodes = episodes.filter { it.episodeNumber in chapterNumbers }
                val requireVision = comicRequiresVision
                val latest = ComicBookPlanner.buildBookProductionPlan(pid, selectedEpisodes, existing, costPerPanelCny = 0.0,
                    productionSettings = remembered, requireVision = requireVision)
                check(latest.matchesSelectedProduction(confirmed, chapterNumbers)) {
                    "制作设置或稿件已变化，请重新打开制作计划核对"
                }
                val confirmedBudget = confirmed.productionSettings.maxBudgetCny
                val latestBudget = latest.productionSettings.maxBudgetCny
                val budget = when {
                    confirmedBudget.isFinite() && confirmedBudget > 0.0 -> confirmedBudget
                    latestBudget.isFinite() && latestBudget > 0.0 -> latestBudget
                    else -> 0.0
                }
                val options = latest.productionSettings.copy(maxBudgetCny = budget)
                options to ComicBookPlanner.buildPendingBatchInputs(pid, selectedEpisodes, existing, chapterNumbers,
                    options, maxBudgetCny = budget, requireVision = requireVision)
            }
        }.getOrElse {
            Toast.makeText(context, "无法读取制作计划：${it.message}", Toast.LENGTH_LONG).show()
            return@launch
        }
        if (inputs.isEmpty()) {
            Toast.makeText(context, "所选章节没有待生成的子话", Toast.LENGTH_SHORT).show()
            return@launch
        }
        val meta = ComicBatchJobMetadata(
            projectId = pid,
            projectTitle = activeProject?.title.orEmpty(),
            format = settings.format,
            artStyle = settings.artStyle,
            readingDirection = settings.readingDirection,
            targetPanelCount = settings.targetPanelCount,
            enableQualityGate = settings.enableQualityGate,
            selectedCharacterNames = settings.selectedCharacterNames,
            maxBudgetCny = settings.maxBudgetCny,
            draftOnly = settings.draftOnly,
            seed = settings.seed,
            aspectOverride = settings.aspectOverride,
            chapters = inputs
        )
        if (runInBg) enqueueBackgroundComicBatch(meta) else launchForegroundComicBatch(meta)
    }
}
