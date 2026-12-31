package com.huangguo.drama.data

import com.huangguo.drama.comic.observeComicStoreEvents
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map

data class ComicProjectProgressSummary(
    val projectId: String,
    val chapterCount: Int = 0,
    val readyPanelCount: Int = 0,
    val totalPanelCount: Int = 0,
    val linkedPanelCount: Int = 0
) {
    val hasComic: Boolean get() = chapterCount > 0 || totalPanelCount > 0
}

/**
 * 监听 `agent_comics` 侧车变更，实时汇总每个项目已生成漫画章节/分格进度，
 * 供工作台书架与项目工作区展示真实数据。
 */
fun DramaRepository.observeComicProjectProgress(
    projectIds: List<String>,
    requireVision: Boolean = false
): Flow<Map<String, ComicProjectProgressSummary>> {
    val snapshotIds = projectIds.asSequence().map { it.trim() }.filter { it.isNotEmpty() }.distinct().toList()
    val events = observeComicStoreEvents(comicBookStore.rootFilesDir)
    return flow {
        emit(loadComicProjectProgress(snapshotIds, requireVision))
        emitAll(events.map { loadComicProjectProgress(snapshotIds, requireVision) })
    }.distinctUntilChanged().flowOn(Dispatchers.IO)
}

private fun DramaRepository.loadComicProjectProgress(
    projectIds: List<String>,
    requireVision: Boolean
): Map<String, ComicProjectProgressSummary> {
    if (projectIds.isEmpty()) return emptyMap()
    return projectIds.mapNotNull { projectId ->
        val chapters = runCatching { comicBookStore.listChapters(projectId) }.getOrNull()
        if (chapters.isNullOrEmpty()) return@mapNotNull null
        val summaries = runCatching { comicBookStore.listChapterSummaries(projectId, requireVision) }.getOrNull() ?: return@mapNotNull null
        val totalPanels = summaries.sumOf { it.panelCount }
        val readyPanels = summaries.sumOf { it.readyPanelCount }
        val linkedPanels = chapters.sumOf { it.shotLinks.size }
        projectId to ComicProjectProgressSummary(
            projectId = projectId,
            chapterCount = summaries.size,
            readyPanelCount = readyPanels,
            totalPanelCount = totalPanels,
            linkedPanelCount = linkedPanels
        )
    }.toMap()
}
