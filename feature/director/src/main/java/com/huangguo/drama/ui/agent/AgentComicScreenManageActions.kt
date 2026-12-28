package com.huangguo.drama.ui.agent

import android.widget.Toast
import com.huangguo.drama.agent.ComicCallBudget
import com.huangguo.drama.comic.ComicBatchCoordinator
import com.huangguo.drama.comic.ComicBatchJobMetadata
import com.huangguo.drama.comic.ComicBookPlanner
import com.huangguo.drama.comic.ComicChapter
import com.huangguo.drama.comic.ComicFormat
import com.huangguo.drama.comic.ComicIncompleteBatch
import com.huangguo.drama.comic.ComicPageLayoutTemplate
import com.huangguo.drama.comic.ComicPageRenderer
import com.huangguo.drama.comic.ComicPanel
import com.huangguo.drama.comic.ComicProductionSettings
import com.huangguo.drama.comic.ComicReadingDirection
import com.huangguo.drama.comic.ComicScriptAdapter
import com.huangguo.drama.comic.ComicShareHelper
import com.huangguo.drama.comic.isProductionReady
import com.huangguo.drama.comic.mergeEditorDraft
import com.huangguo.drama.runCatchingCancellable
import com.huangguo.drama.ui.comic.ComicCreationRequest
import com.huangguo.drama.work.BatchGenerationScheduler
import com.huangguo.drama.work.WorkerCheckpointStore
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal suspend fun AgentComicRuntime.createComicRequest(request: ComicCreationRequest) {
    val store = checkNotNull(comicBookStore) { "漫画存储暂不可用" }
    val custom = request.customText.isNotBlank()
    val readingDirection = if (request.rightToLeft) ComicReadingDirection.RTL else ComicReadingDirection.LTR
    val meta = withContext(Dispatchers.IO) {
        val live = ComicCallBudget(repository, pid, ::isCurrent)
        live.verify()
        val existing = store.archiveChapters(pid)
        val targets = if (custom) {
            val last = existing.maxOfOrNull { it.parentChapterNumber ?: it.chapterNumber } ?: 0
            listOf(maxOf(last, episodes.filter { it.projectId == pid }.maxOfOrNull { it.episodeNumber } ?: 0) + 1)
        } else request.chapterNumbers.distinct()
        require(targets.isNotEmpty()) { "请选择有正文的章节或填写自定义剧情" }
        val settings = ComicProductionSettings(
            format = request.format,
            artStyle = request.artStyle,
            readingDirection = readingDirection,
            targetPanelCount = request.targetPanelCount,
            enableQualityGate = request.enableQualityGate,
            selectedCharacterNames = request.selectedCharacterNames,
            seed = request.seed,
            aspectOverride = request.aspectOverride,
            draftOnly = request.draftOnly,
            maxBudgetCny = request.maxBudgetCny,
            splitUltraLongChapters = request.splitUltraLongChapters
        )
        val inputs = targets.sorted().flatMap { number ->
            val episode = if (custom) null else episodes.singleOrNull { it.projectId == pid && it.episodeNumber == number }
            val text = request.customText.trim().ifBlank { episode?.let(ComicBookPlanner::sourceText).orEmpty() }
            require(text.isNotBlank()) { "第 $number 章没有正文或摘要，请填写自定义剧情" }
            val title = request.customTitle.trim().ifBlank { episode?.title.orEmpty().ifBlank { "第 $number 话" } }
            ComicScriptAdapter.splitChapterIntoEpisodes(number, title, text,
                targetPanelsPerEpisode = settings.targetPanelCount,
                splitUltraLongChapters = settings.splitUltraLongChapters).map { part ->
                val matched = ComicBookPlanner.findExistingChapterForPart(part, existing, pid)
                ComicBookPlanner.batchInput(part, matched, settings)
            }
        }
        live.verify()
        store.saveProductionSettings(pid, settings)
        ComicBookPlanner.rememberProductionSettings(pid, settings)
        ComicBatchJobMetadata(
            projectId = pid,
            projectTitle = activeProject?.title.orEmpty(),
            format = request.format,
            artStyle = request.artStyle,
            readingDirection = readingDirection,
            targetPanelCount = request.targetPanelCount,
            enableQualityGate = request.enableQualityGate,
            selectedCharacterNames = request.selectedCharacterNames,
            maxBudgetCny = request.maxBudgetCny,
            draftOnly = request.draftOnly,
            seed = request.seed,
            aspectOverride = request.aspectOverride,
            chapters = inputs
        )
    }
    if (!isCurrent()) throw CancellationException("漫画工程已切换")
    check(tasks[pid] == null) { "请等待当前漫画任务完成或取消" }
    if (request.runInBackground) enqueueBackgroundComicBatch(meta) else launchForegroundComicBatch(meta)
}

internal fun AgentComicRuntime.selectComicChapter(chapterId: String) {
    if (tasks[pid] == null) reloadComicChapters(preferredChapterId = chapterId)
}

internal suspend fun AgentComicRuntime.saveComicPanel(expected: ComicPanel, draft: ComicPanel): Result<Unit> {
    return runCatchingCancellable {
        val store = checkNotNull(comicBookStore)
        val current = checkNotNull(activeComicChapter)
        check(tasks[pid] == null && current.projectId == pid && expected.id == draft.id) { "漫画任务正在运行" }
        val updated = withContext(Dispatchers.IO) {
            ComicCallBudget(repository, pid, ::isCurrent).verify()
            checkNotNull(store.updatePanel(pid, current.id, expected.id, current.createdAtMs) { panel ->
                panel.mergeEditorDraft(expected, draft)
            }) { "分格已删除" }
        }
        check(isCurrent() && activeComicChapter?.id == current.id && activeComicChapter?.createdAtMs == current.createdAtMs)
        activeComicChapter = updated
        reloadComicChapters(current.id)
    }
}

internal suspend fun AgentComicRuntime.saveRepairNote(expected: ComicChapter, panelId: String, note: String?) {
    check(isCurrent() && expected.projectId == pid && activeComicChapter?.id == expected.id) { "漫画已切换" }
    val saved = withContext(Dispatchers.IO) {
        checkNotNull(comicBookStore).updateRepairNote(expected, panelId, note)
    }
    val active = activeComicChapter
    if (!isCurrent() || active == null || active.id != saved.id || active.createdAtMs != saved.createdAtMs) {
        throw CancellationException("漫画已切换")
    }
    activeComicChapter = active.copy(repairNotes = saved.repairNotes)
}

internal fun AgentComicRuntime.onComicReadingProgress(chapterId: String, index: Int, offsetPx: Int) {
    val chapter = activeComicChapter
    if (isCurrent() && chapter?.id == chapterId) {
        comicScope.launch {
            fun sameChapter() = isCurrent() && activeComicChapter?.let {
                it.id == chapter.id && it.createdAtMs == chapter.createdAtMs && it.contentVersion == chapter.contentVersion
            } == true
            progressWriter.save(chapter, write = {
                withContext(Dispatchers.IO) {
                    if (!isCurrent()) throw CancellationException("漫画工程已切换")
                    comicBookStore?.updateReadingProgress(pid, chapterId, index, expectedChapter = chapter, panelOffsetPx = offsetPx)
                }
            }, onSaved = { saved ->
                if (sameChapter()) {
                    activeComicChapter = activeComicChapter?.copy(lastReadPageIndex = saved.lastReadPageIndex,
                        lastReadPanelOffsetPx = saved.lastReadPanelOffsetPx)
                    if (comicStatusMessage.startsWith("保存阅读进度失败")) comicStatusMessage = ""
                }
            }, onFailure = { err ->
                if (sameChapter()) comicStatusMessage = "保存阅读进度失败：${err.message.orEmpty()}"
            })
        }
    }
}

internal fun AgentComicRuntime.moveComicPanelUp(panelId: String) {
    val store = comicBookStore ?: return
    val current = activeComicChapter ?: return
    if (!isComicBusy) {
        val ids = current.panels.sortedBy { it.panelIndex }.map { it.id }.toMutableList()
        val idx = ids.indexOf(panelId)
        if (idx > 0) {
            ids.removeAt(idx)
            ids.add(idx - 1, panelId)
            launchComicTask("更新漫画") {
                val updated = withContext(Dispatchers.IO) {
                    store.reorderPanels(current.projectId, current.id, ids, current)
                }
                if (isCurrent() && updated != null) activeComicChapter = updated
            }
        }
    }
}

internal fun AgentComicRuntime.moveComicPanelDown(panelId: String) {
    val store = comicBookStore ?: return
    val current = activeComicChapter ?: return
    if (!isComicBusy) {
        val ids = current.panels.sortedBy { it.panelIndex }.map { it.id }.toMutableList()
        val idx = ids.indexOf(panelId)
        if (idx in 0 until ids.lastIndex) {
            ids.removeAt(idx)
            ids.add(idx + 1, panelId)
            launchComicTask("更新漫画") {
                val updated = withContext(Dispatchers.IO) {
                    store.reorderPanels(current.projectId, current.id, ids, current)
                }
                if (isCurrent() && updated != null) activeComicChapter = updated
            }
        }
    }
}

internal fun AgentComicRuntime.deleteComicPanel(current: ComicChapter, panelId: String) {
    val store = comicBookStore ?: return
    if (!isComicBusy) {
        launchComicTask("删除分格") {
            val updated = withContext(Dispatchers.IO) {
                store.deletePanel(pid, current.id, panelId, expectedChapter = current)
            }
            if (isCurrent() && updated != null) {
                activeComicChapter = updated
                refreshComicSummaries(store)
                Toast.makeText(context, "已删除该分格", Toast.LENGTH_SHORT).show()
            }
        }
    }
}

internal fun AgentComicRuntime.changeComicPageLayout(pageIndex: Int, template: ComicPageLayoutTemplate) {
    val store = comicBookStore ?: return
    val current = activeComicChapter ?: return
    if (!isComicBusy) {
        launchComicTask("更新漫画") {
            val updated = withContext(Dispatchers.IO) {
                store.updatePageLayout(current.projectId, current.id, pageIndex, template, current)
            }
            if (isCurrent() && updated != null) {
                activeComicChapter = updated
                Toast.makeText(context, "已切换为「${template.label}」", Toast.LENGTH_SHORT).show()
            }
        }
    }
}

internal fun AgentComicRuntime.toggleComicBookmark(pageIndex: Int) {
    val store = comicBookStore ?: return
    val current = activeComicChapter ?: return
    if (!isComicBusy) {
        launchComicTask("更新漫画") {
            val updatedBookmarks = current.bookmarkedPageIndices.toMutableSet().apply {
                if (!add(pageIndex)) remove(pageIndex)
            }.sorted()
            val updated = withContext(Dispatchers.IO) {
                store.updateReadingProgress(current.projectId, current.id, pageIndex, updatedBookmarks, current)
            }
            if (isCurrent() && updated != null) activeComicChapter = updated
        }
    }
}

internal fun AgentComicRuntime.renameComicChapter(newTitle: String) {
    val store = comicBookStore ?: return
    val current = activeComicChapter ?: return
    launchComicTask("更新漫画") {
        val updated = withContext(Dispatchers.IO) {
            store.renameChapter(current.projectId, current.id, newTitle, current)
        }
        if (isCurrent() && updated != null) {
            activeComicChapter = updated
            refreshComicSummaries(store)
            Toast.makeText(context, "已重命名为《${updated.title}》", Toast.LENGTH_SHORT).show()
        }
    }
}

internal fun AgentComicRuntime.deleteComicChapter(expected: ComicChapter) {
    val store = comicBookStore ?: return
    val chapterId = expected.id
    launchComicTask("删除漫画") {
        val deleted = withContext(Dispatchers.IO) {
            val paths = repository.comicDeletionProtectedPaths()
            store.deleteChapter(pid, chapterId, paths, expectedChapter = expected)
        }
        if (isCurrent() && deleted) {
            if (activeComicChapter?.id == chapterId) activeComicChapter = null
            reloadComicChapters()
            Toast.makeText(context, "已删除该漫画章节", Toast.LENGTH_SHORT).show()
        }
    }
}

internal fun AgentComicRuntime.cancelComicBusy() {
    batchCoordinators.remove(pid)?.let { coordinator ->
        coordinator.cancelCurrentBatch(coordinator.progress.value.taskId.ifBlank { null })
    }
    tasks[pid]?.let { task ->
        comicStatusMessage = "正在取消${task.type}…"
        comicScope.launch { task.job.cancelAndJoin() }
    }
}

internal fun AgentComicRuntime.shareComic(chapterId: String, paths: List<String>) {
    launchComicTask("检查漫画成品") {
        if (chapterId.isBlank()) {
            val files = withContext(Dispatchers.IO) {
                val directory = File(context.filesDir, "agent_comics/$pid/omnibus").canonicalFile
                check(paths.isNotEmpty()) { "请先导出漫画合集" }
                paths.distinct().map { File(it).canonicalFile }.onEach {
                    check(it.parentFile == directory && ComicShareHelper.isSafeExportFile(it)) {
                        "合集来源已变更或文件不可用，请重新导出"
                    }
                }
            }
            currentCoroutineContext()[ComicCallBudget]?.verify()
            if (isCurrent()) omnibusFiles = files
        } else {
            val chapter = loadExact(chapterId)
            check(chapter.shareFormats().isNotEmpty()) { "请先导出当前版本的 PDF、CBZ 或图片" }
            if (isCurrent()) shareChapter = chapter
        }
    }
}

internal fun AgentComicRuntime.shareComicPanel(panelId: String) {
    val store = comicBookStore ?: return
    val current = activeComicChapter ?: return
    launchComicTask("分享分格") {
        val intent = withContext(Dispatchers.IO) {
            val chapter = loadExact(current.id)
            val panel = checkNotNull(chapter.panels.singleOrNull { it.id == panelId }) { "目标分格不存在或已变更" }
            check(panel.isProductionReady(chapter.enableQualityGate, comicRequiresVision)) {
                "请先完成该分格的绘制和质检再分享"
            }
            val out = File(store.exportsDir(pid, chapter.id), "share_${panel.id}_${chapter.contentVersion}.png")
            val file = ComicPageRenderer().renderSinglePanelWithBubbles(
                panel = panel,
                artStyle = chapter.artStyle,
                outputFile = out,
                fullPage = chapter.isFullPage(panel),
                verticalText = chapter.readingDirection == ComicReadingDirection.RTL,
                style = com.huangguo.drama.comic.ComicPageRenderStyle.fromTypography(chapter.typography),
                chapterPostProcess = chapter.tonePostProcess
            )
            check(ComicShareHelper.isSafeExportFile(file)) { "分格尚未生成" }
            ComicShareHelper.buildShareIntent(context = context, files = listOf(file), chooserTitle = "分享第 ${panel.panelIndex + 1} 格").getOrThrow()
        }
        currentCoroutineContext()[ComicCallBudget]?.verify()
        if (isCurrent()) context.startActivity(intent)
    }
}


internal fun AgentComicRuntime.toggleComicFormat(newFormat: ComicFormat) {
    val store = comicBookStore ?: return
    val current = activeComicChapter ?: return
    if (!isComicBusy) {
        launchComicTask("切换漫画格式") {
            val updated = withContext(Dispatchers.IO) {
                val live = loadExact(current.id)
                check(live.contentVersion == current.contentVersion && live.createdAtMs == current.createdAtMs)
                val pages = ComicScriptAdapter.autoAssignPages(live.panels, newFormat)
                val pageByPanel = pages.flatMap { page -> page.panelIds.map { it to page.pageIndex } }.toMap()
                val panels = live.panels.map { it.copy(pageIndex = pageByPanel[it.id] ?: it.pageIndex) }
                val changed = live.copy(format = newFormat, panels = panels, pages = pages,
                    updatedAtMs = System.currentTimeMillis())
                currentCoroutineContext()[ComicCallBudget]?.verify()
                val task = store.beginTask(pid, current.id, job = currentCoroutineContext()[Job]) { initial ->
                    check(initial == live) { "漫画已更新，请重新切换格式" }
                }
                try {
                    store.commitAdaptation(task, changed)
                } finally {
                    store.finishTask(task)
                }
            }
            if (isCurrent()) {
                activeComicChapter = updated
                refreshComicSummaries(store)
            }
        }
    }
}

internal fun AgentComicRuntime.toggleComicReadingDirection(direction: ComicReadingDirection) {
    val store = comicBookStore ?: return
    val current = activeComicChapter ?: return
    if (!isComicBusy) {
        launchComicTask("切换阅读方向") {
            val updated = withContext(Dispatchers.IO) {
                val live = loadExact(current.id)
                checkNotNull(store.updateReadingDirection(pid, live.id, direction, expectedChapter = live))
            }
            if (isCurrent()) {
                activeComicChapter = updated
                refreshComicSummaries(store)
                val dirLabel = if (direction == ComicReadingDirection.RTL) "从右到左（日漫）" else "从左到右"
                Toast.makeText(context, "已切换阅读方向：$dirLabel", Toast.LENGTH_SHORT).show()
            }
        }
    }
}

internal fun AgentComicRuntime.replaceComicPanelImage(panelId: String) {
    val current = activeComicChapter
    if (!isComicBusy && current != null) {
        pendingImageReplaceTarget = Triple(current, panelId, current.createdAtMs)
        launchGalleryPicker("image/*")
    }
}

internal fun AgentComicRuntime.resumeIncompleteComicBatch(batch: ComicIncompleteBatch, background: Boolean) {
    if (background) {
        enqueueBackgroundComicBatch(batch.metadata, batch.manifestFile)
    } else {
        launchForegroundComicBatch(batch.metadata, batch.manifestFile)
    }
}

internal fun AgentComicRuntime.discardIncompleteComicBatch(batch: ComicIncompleteBatch) {
    val key = batch.manifestFile.absolutePath
    if (!state.discardingBatchPaths.add(key)) return
    scope.launch {
        try {
            val removed = withContext(Dispatchers.IO) {
                val activePaths = runCatchingCancellable {
                    BatchGenerationScheduler.activeComicManifestPaths(context, pid)
                }.getOrElse { return@withContext false }
                runCatchingCancellable {
                    val checkpoints = WorkerCheckpointStore(context)
                    val checkpoint = if (batch.metadata.batchId.isBlank()) null else
                        checkpoints.comicCheckpoint(batch.manifestFile, batch.metadata)
                    val removed = ComicBatchCoordinator.discardBatchManifest(context.filesDir,
                        batch.manifestFile, activePaths, batch.metadata)
                    if (removed && checkpoint != null) checkpoints.removeCompletedComicCheckpoint(checkpoint)
                    removed
                }.getOrDefault(false)
            }
            if (isCurrent()) {
                reloadIncompleteComicBatches()
                val msg = if (removed) "已放弃该未完成漫画断点" else "该后台漫画任务仍在队列或运行中，请先取消后再删除断点"
                Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
            }
        } finally {
            state.discardingBatchPaths.remove(key)
        }
    }
}

internal fun AgentComicRuntime.saveComicPublicationSettings(expected: ComicChapter, author: String, cover: Boolean) {
    launchComicTask("保存出版设置") {
        val updated = withContext(Dispatchers.IO) {
            checkNotNull(comicBookStore?.updatePublicationSettings(pid, expected.id, author, cover, expected))
        }
        if (isCurrent()) {
            activeComicChapter = updated
            Toast.makeText(context, "已保存，重新导出即可应用封面与署名", Toast.LENGTH_SHORT).show()
        }
    }
}

internal fun AgentComicRuntime.insertComicPanel(expected: ComicChapter, panel: ComicPanel, index: Int) {
    launchComicTask("插入分格") {
        val updated = withContext(Dispatchers.IO) {
            checkNotNull(comicBookStore?.addPanel(pid, expected.id, panel, index, expected))
        }
        if (isCurrent()) {
            activeComicChapter = updated
            Toast.makeText(context, "已插入待绘制分格，可编辑气泡并单独生成图片", Toast.LENGTH_LONG).show()
        }
    }
}

internal fun AgentComicRuntime.restoreComicPanelImage(expected: ComicChapter, panelId: String, path: String) {
    launchComicTask("恢复历史成图") {
        val updated = withContext(Dispatchers.IO) {
            checkNotNull(comicBookStore?.revertPanelRevision(pid, expected.id, panelId, path, expected)) {
                "历史成图不存在或已损坏"
            }
        }
        if (isCurrent()) {
            activeComicChapter = updated
            Toast.makeText(context, "已恢复历史底图，请重新质检后导出", Toast.LENGTH_LONG).show()
        }
    }
}
