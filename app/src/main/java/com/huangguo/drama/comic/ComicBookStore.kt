package com.huangguo.drama.comic

import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * 漫画章节与媒体资产文件存储层。
 *
 * 目录结构：
 * - `<rootFilesDir>/agent_comics/<projectId>/<chapterId>/chapter.json`
 * - `<rootFilesDir>/agent_comics/<projectId>/<chapterId>/media/<panelId>_r<revision>.png`
 * - `<rootFilesDir>/agent_comics/<projectId>/<chapterId>/exports/`
 *
 * 特性：
 * - 严格路径段校验与规范路径边界检查，阻断 `..`、`/`、`\` 等路径穿越。
 * - 先写 `.tmp` 并同步落盘，再原子替换目标文件，防止半写损坏。
 * - 使用 [ReentrantLock] 保证多线程读写与局部更新一致。
 */
class ComicBookStore(
    private val rootFilesDir: File
) {
    private val comicsRootDir: File = File(rootFilesDir, ROOT_DIR_NAME)
    private val lock = ReentrantLock()
    private val json: Json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        coerceInputValues = true
        isLenient = true
        prettyPrint = true
    }

    fun saveChapter(chapter: ComicChapter): ComicChapter = lock.withLock {
        val targetFile = chapterJsonFile(chapter.projectId, chapter.id)
        writeChapterLocked(targetFile, chapter)
    }

    fun loadChapter(projectId: String, chapterId: String): ComicChapter? = lock.withLock {
        val targetFile = chapterJsonFile(projectId, chapterId)
        readChapterLocked(targetFile)
    }

    fun listChapters(projectId: String): List<ComicChapter> = lock.withLock {
        val projectDir = projectDir(projectId)
        val children = projectDir.listFiles() ?: return@withLock emptyList()
        children
            .asSequence()
            .filter { it.isDirectory }
            .mapNotNull { dir ->
                val file = File(dir, CHAPTER_FILE_NAME)
                readChapterLocked(file)
            }
            .sortedWith(
                compareBy<ComicChapter>(
                    { it.chapterNumber },
                    { it.createdAtMs },
                    { it.id }
                )
            )
            .toList()
    }

    fun listChapterSummaries(projectId: String): List<ComicChapterSummary> =
        listChapters(projectId).map { it.toSummary() }

    fun renameChapter(
        projectId: String,
        chapterId: String,
        newTitle: String
    ): ComicChapter? = lock.withLock {
        val trimmedTitle = newTitle.trim()
        require(trimmedTitle.isNotEmpty()) { "newTitle must not be blank" }
        val targetFile = chapterJsonFile(projectId, chapterId)
        val existing = readChapterLocked(targetFile) ?: return@withLock null
        val updated = existing.copy(
            title = trimmedTitle,
            updatedAtMs = nextUpdatedAtMs(existing.updatedAtMs)
        )
        writeChapterLocked(targetFile, updated)
    }

    fun updatePanel(
        projectId: String,
        chapterId: String,
        panelId: String,
        transform: (ComicPanel) -> ComicPanel
    ): ComicChapter? = lock.withLock {
        validateSegment(panelId, "panelId")
        val targetFile = chapterJsonFile(projectId, chapterId)
        val existing = readChapterLocked(targetFile) ?: return@withLock null
        val panelIndex = existing.panels.indexOfFirst { it.id == panelId }
        if (panelIndex < 0) return@withLock null

        val updatedPanels = existing.panels.toMutableList()
        updatedPanels[panelIndex] = transform(updatedPanels[panelIndex])
        val updated = existing.copy(
            panels = updatedPanels,
            updatedAtMs = nextUpdatedAtMs(existing.updatedAtMs)
        )
        writeChapterLocked(targetFile, updated)
    }

    fun updatePanelBubbles(
        projectId: String,
        chapterId: String,
        panelId: String,
        bubbles: List<ComicSpeechBubble>
    ): ComicChapter? = lock.withLock {
        validateSegment(panelId, "panelId")
        val targetFile = chapterJsonFile(projectId, chapterId)
        val existing = readChapterLocked(targetFile) ?: return@withLock null
        val panelIndex = existing.panels.indexOfFirst { it.id == panelId }
        if (panelIndex < 0) return@withLock null

        val updatedPanels = existing.panels.toMutableList()
        updatedPanels[panelIndex] = updatedPanels[panelIndex].copy(bubbles = bubbles)
        val updatedPages = existing.pages.map { page ->
            if (panelId in page.panelIds && page.renderedPagePath.isNotEmpty()) {
                page.copy(renderedPagePath = "")
            } else {
                page
            }
        }
        val updated = existing.copy(
            panels = updatedPanels,
            pages = updatedPages,
            updatedAtMs = nextUpdatedAtMs(existing.updatedAtMs)
        )
        writeChapterLocked(targetFile, updated)
    }

    fun addPanel(
        projectId: String,
        chapterId: String,
        panel: ComicPanel,
        insertAtIndex: Int? = null
    ): ComicChapter? = lock.withLock {
        validateSegment(panel.id, "panelId")
        val targetFile = chapterJsonFile(projectId, chapterId)
        val existing = readChapterLocked(targetFile) ?: return@withLock null
        require(existing.panels.none { it.id == panel.id }) {
            "Panel id already exists: ${panel.id}"
        }

        val insertIdx = (insertAtIndex ?: existing.panels.size).coerceIn(0, existing.panels.size)
        val updatedPanels = existing.panels.toMutableList()
        updatedPanels.add(insertIdx, panel)

        val updatedPages: List<ComicPage> = when {
            existing.format == ComicFormat.WEBTOON_STRIP -> {
                if (existing.pages.isEmpty()) {
                    updatedPanels.mapIndexed { idx, p ->
                        ComicPage(
                            pageIndex = idx,
                            layoutTemplate = ComicPageLayoutTemplate.STRIP_VERTICAL,
                            panelIds = listOf(p.id),
                            renderedPagePath = ""
                        )
                    }
                } else {
                    val pagesMutable = existing.pages
                        .map { it.copy(renderedPagePath = "") }
                        .toMutableList()
                    val pageInsertIdx = insertIdx.coerceIn(0, pagesMutable.size)
                    pagesMutable.add(
                        pageInsertIdx,
                        ComicPage(
                            pageIndex = pageInsertIdx,
                            layoutTemplate = ComicPageLayoutTemplate.STRIP_VERTICAL,
                            panelIds = listOf(panel.id),
                            renderedPagePath = ""
                        )
                    )
                    pagesMutable.mapIndexed { idx, page ->
                        page.copy(pageIndex = idx, renderedPagePath = "")
                    }
                }
            }

            existing.pages.isEmpty() -> {
                listOf(
                    ComicPage(
                        pageIndex = 0,
                        layoutTemplate = ComicPageLayoutTemplate.GRID_2X2,
                        panelIds = updatedPanels.map { it.id },
                        renderedPagePath = ""
                    )
                )
            }

            else -> {
                val pagesMutable = existing.pages
                    .map { it.copy(renderedPagePath = "") }
                    .toMutableList()
                val nextPanelId = existing.panels.getOrNull(insertIdx)?.id
                val targetPageIdx = if (nextPanelId != null) {
                    pagesMutable.indexOfFirst { nextPanelId in it.panelIds }
                } else {
                    -1
                }

                if (targetPageIdx >= 0) {
                    val targetPage = pagesMutable[targetPageIdx]
                    val ids = targetPage.panelIds.toMutableList()
                    val pos = ids.indexOf(nextPanelId)
                    ids.add(if (pos >= 0) pos else ids.size, panel.id)
                    pagesMutable[targetPageIdx] = targetPage.copy(panelIds = ids, renderedPagePath = "")
                } else {
                    val lastIdx = pagesMutable.lastIndex
                    val lastPage = pagesMutable[lastIdx]
                    if (lastPage.panelIds.size < lastPage.layoutTemplate.panelCount) {
                        pagesMutable[lastIdx] = lastPage.copy(
                            panelIds = lastPage.panelIds + panel.id,
                            renderedPagePath = ""
                        )
                    } else {
                        pagesMutable.add(
                            ComicPage(
                                pageIndex = pagesMutable.size,
                                layoutTemplate = ComicPageLayoutTemplate.GRID_2X2,
                                panelIds = listOf(panel.id),
                                renderedPagePath = ""
                            )
                        )
                    }
                }
                pagesMutable.mapIndexed { idx, page ->
                    page.copy(pageIndex = idx, renderedPagePath = "")
                }
            }
        }

        val syncedPanels = syncPanelIndices(updatedPanels, updatedPages)
        val updated = existing.copy(
            panels = syncedPanels,
            pages = updatedPages,
            updatedAtMs = nextUpdatedAtMs(existing.updatedAtMs)
        )
        writeChapterLocked(targetFile, updated)
    }

    fun deletePanel(
        projectId: String,
        chapterId: String,
        panelId: String
    ): ComicChapter? = lock.withLock {
        validateSegment(panelId, "panelId")
        val targetFile = chapterJsonFile(projectId, chapterId)
        val existing = readChapterLocked(targetFile) ?: return@withLock null
        if (existing.panels.none { it.id == panelId }) return@withLock null

        val remainingPanels = existing.panels.filterNot { it.id == panelId }
        val updatedPages = existing.pages
            .map { page ->
                page.copy(
                    panelIds = page.panelIds.filterNot { it == panelId },
                    renderedPagePath = ""
                )
            }
            .filter { it.panelIds.isNotEmpty() }
            .mapIndexed { idx, page ->
                page.copy(pageIndex = idx, renderedPagePath = "")
            }

        val syncedPanels = syncPanelIndices(remainingPanels, updatedPages)
        val clampedLastRead = if (updatedPages.isEmpty()) {
            0
        } else {
            existing.lastReadPageIndex.coerceIn(0, updatedPages.lastIndex)
        }
        val filteredBookmarks = if (updatedPages.isEmpty()) {
            emptyList()
        } else {
            existing.bookmarkedPageIndices
                .filter { it in updatedPages.indices }
                .distinct()
                .sorted()
        }

        val updated = existing.copy(
            panels = syncedPanels,
            pages = updatedPages,
            lastReadPageIndex = clampedLastRead,
            bookmarkedPageIndices = filteredBookmarks,
            updatedAtMs = nextUpdatedAtMs(existing.updatedAtMs)
        )
        writeChapterLocked(targetFile, updated)
    }

    fun reorderPanels(
        projectId: String,
        chapterId: String,
        orderedPanelIds: List<String>
    ): ComicChapter? = lock.withLock {
        val targetFile = chapterJsonFile(projectId, chapterId)
        val existing = readChapterLocked(targetFile) ?: return@withLock null

        require(orderedPanelIds.size == existing.panels.size) {
            "orderedPanelIds size (${orderedPanelIds.size}) must match existing panels size (${existing.panels.size})"
        }
        val uniqueIds = orderedPanelIds.toSet()
        require(uniqueIds.size == orderedPanelIds.size) {
            "orderedPanelIds must not contain duplicate panel IDs"
        }
        val panelById = existing.panels.associateBy { it.id }
        require(uniqueIds == panelById.keys) {
            "orderedPanelIds must contain the exact same panel IDs as the chapter"
        }

        val reorderedPanels = orderedPanelIds.map { id -> panelById.getValue(id) }
        val updatedPages = if (existing.pages.isEmpty()) {
            emptyList()
        } else {
            val pagesMutable = mutableListOf<ComicPage>()
            var cursor = 0
            for (page in existing.pages) {
                val count = page.panelIds.size.coerceAtMost(orderedPanelIds.size - cursor)
                if (count > 0) {
                    val slice = orderedPanelIds.subList(cursor, cursor + count)
                    pagesMutable.add(
                        page.copy(
                            pageIndex = pagesMutable.size,
                            panelIds = slice,
                            renderedPagePath = ""
                        )
                    )
                    cursor += count
                }
            }
            if (cursor < orderedPanelIds.size) {
                val remainder = orderedPanelIds.subList(cursor, orderedPanelIds.size)
                if (pagesMutable.isNotEmpty()) {
                    val last = pagesMutable.last()
                    pagesMutable[pagesMutable.lastIndex] = last.copy(
                        panelIds = last.panelIds + remainder,
                        renderedPagePath = ""
                    )
                } else {
                    pagesMutable.add(
                        ComicPage(
                            pageIndex = 0,
                            layoutTemplate = if (existing.format == ComicFormat.WEBTOON_STRIP) {
                                ComicPageLayoutTemplate.STRIP_VERTICAL
                            } else {
                                ComicPageLayoutTemplate.GRID_2X2
                            },
                            panelIds = remainder,
                            renderedPagePath = ""
                        )
                    )
                }
            }
            pagesMutable.mapIndexed { idx, page ->
                page.copy(pageIndex = idx, renderedPagePath = "")
            }
        }

        val syncedPanels = syncPanelIndices(reorderedPanels, updatedPages)
        val updated = existing.copy(
            panels = syncedPanels,
            pages = updatedPages,
            updatedAtMs = nextUpdatedAtMs(existing.updatedAtMs)
        )
        writeChapterLocked(targetFile, updated)
    }

    fun updatePageLayout(
        projectId: String,
        chapterId: String,
        pageIndex: Int,
        template: ComicPageLayoutTemplate
    ): ComicChapter? = lock.withLock {
        val targetFile = chapterJsonFile(projectId, chapterId)
        val existing = readChapterLocked(targetFile) ?: return@withLock null
        val targetIdx = existing.pages.indexOfFirst { it.pageIndex == pageIndex }
        if (targetIdx < 0) return@withLock null

        val updatedPages = existing.pages.toMutableList()
        updatedPages[targetIdx] = updatedPages[targetIdx].copy(
            layoutTemplate = template,
            renderedPagePath = ""
        )
        val updated = existing.copy(
            pages = updatedPages,
            updatedAtMs = nextUpdatedAtMs(existing.updatedAtMs)
        )
        writeChapterLocked(targetFile, updated)
    }

    fun invalidateRenderedPages(
        projectId: String,
        chapterId: String
    ): ComicChapter? = lock.withLock {
        val targetFile = chapterJsonFile(projectId, chapterId)
        val existing = readChapterLocked(targetFile) ?: return@withLock null
        val updatedPages = existing.pages.map { page ->
            if (page.renderedPagePath.isNotEmpty()) page.copy(renderedPagePath = "") else page
        }
        val updated = existing.copy(
            pages = updatedPages,
            updatedAtMs = nextUpdatedAtMs(existing.updatedAtMs)
        )
        writeChapterLocked(targetFile, updated)
    }

    fun updateReadingProgress(
        projectId: String,
        chapterId: String,
        lastReadPageIndex: Int,
        bookmarkedPageIndices: List<Int>? = null
    ): ComicChapter? = lock.withLock {
        val targetFile = chapterJsonFile(projectId, chapterId)
        val existing = readChapterLocked(targetFile) ?: return@withLock null

        val sanitizedPageIndex = if (existing.pages.isNotEmpty()) {
            lastReadPageIndex.coerceIn(0, existing.pages.lastIndex)
        } else {
            lastReadPageIndex.coerceAtLeast(0)
        }
        val sanitizedBookmarks = if (bookmarkedPageIndices == null) {
            existing.bookmarkedPageIndices
        } else {
            bookmarkedPageIndices
                .filter { idx ->
                    idx >= 0 && (existing.pages.isEmpty() || idx <= existing.pages.lastIndex)
                }
                .distinct()
                .sorted()
        }

        val updated = existing.copy(
            lastReadPageIndex = sanitizedPageIndex,
            bookmarkedPageIndices = sanitizedBookmarks,
            updatedAtMs = nextUpdatedAtMs(existing.updatedAtMs)
        )
        writeChapterLocked(targetFile, updated)
    }

    fun revertPanelRevision(
        projectId: String,
        chapterId: String,
        panelId: String,
        targetImagePath: String
    ): ComicChapter? = lock.withLock {
        validateSegment(panelId, "panelId")
        val trimmedTarget = targetImagePath.trim()
        require(trimmedTarget.isNotEmpty()) { "targetImagePath must not be blank" }

        val targetFile = chapterJsonFile(projectId, chapterId)
        val existing = readChapterLocked(targetFile) ?: return@withLock null
        val panelIndex = existing.panels.indexOfFirst { it.id == panelId }
        if (panelIndex < 0) return@withLock null

        val currentPanel = existing.panels[panelIndex]
        val isInHistory = trimmedTarget in currentPanel.historyImagePaths
        val isCurrent = trimmedTarget == currentPanel.imagePath
        if (!isInHistory && !isCurrent) return@withLock null

        val updatedHistory = buildList {
            currentPanel.historyImagePaths.forEach { path ->
                if (path.isNotBlank() && path != trimmedTarget && path !in this) {
                    add(path)
                }
            }
            if (currentPanel.imagePath.isNotBlank() &&
                currentPanel.imagePath != trimmedTarget &&
                currentPanel.imagePath !in this
            ) {
                add(currentPanel.imagePath)
            }
        }

        val updatedPanels = existing.panels.toMutableList()
        updatedPanels[panelIndex] = currentPanel.copy(
            imagePath = trimmedTarget,
            renderedPath = "",
            status = ComicPanelStatus.READY,
            errorMessage = "",
            historyImagePaths = updatedHistory
        )
        val updatedPages = existing.pages.map { page ->
            if (panelId in page.panelIds && page.renderedPagePath.isNotEmpty()) {
                page.copy(renderedPagePath = "")
            } else {
                page
            }
        }
        val updated = existing.copy(
            panels = updatedPanels,
            pages = updatedPages,
            updatedAtMs = nextUpdatedAtMs(existing.updatedAtMs)
        )
        writeChapterLocked(targetFile, updated)
    }

    fun cleanupOldPanelRevisions(
        projectId: String,
        chapterId: String,
        keepLatestCount: Int = 2
    ): Int = lock.withLock {
        require(keepLatestCount >= 0) { "keepLatestCount must be >= 0, got $keepLatestCount" }
        val targetFile = chapterJsonFile(projectId, chapterId)
        val existing = readChapterLocked(targetFile) ?: return@withLock 0

        val mediaDir = safeChild(chapterDir(projectId, chapterId), MEDIA_DIR_NAME)
        if (!mediaDir.isDirectory) return@withLock 0

        val protectedCanonicalPaths = mutableSetOf<String>()
        existing.panels.forEach { panel ->
            if (panel.imagePath.isNotBlank()) {
                protectedCanonicalPaths += canonicalPathOrRaw(panel.imagePath)
            }
            if (panel.renderedPath.isNotBlank()) {
                protectedCanonicalPaths += canonicalPathOrRaw(panel.renderedPath)
            }
            if (keepLatestCount > 0) {
                panel.historyImagePaths
                    .filter { it.isNotBlank() }
                    .takeLast(keepLatestCount)
                    .forEach { protectedCanonicalPaths += canonicalPathOrRaw(it) }
            }
        }
        existing.pages.forEach { page ->
            if (page.renderedPagePath.isNotBlank()) {
                protectedCanonicalPaths += canonicalPathOrRaw(page.renderedPagePath)
            }
        }

        val mediaFiles = mediaDir.listFiles()?.filter { it.isFile } ?: return@withLock 0
        val revisionEntriesByPanel = mutableMapOf<String, MutableList<Pair<Int, File>>>()
        for (file in mediaFiles) {
            val match = REVISION_FILE_REGEX.matchEntire(file.name) ?: continue
            val panelId = match.groupValues[1]
            val revNum = match.groupValues[2].toIntOrNull() ?: continue
            revisionEntriesByPanel.getOrPut(panelId) { mutableListOf() }.add(revNum to file)
        }

        val deletedCanonicalPaths = mutableSetOf<String>()
        var deletedCount = 0

        for ((panelId, entries) in revisionEntriesByPanel) {
            val panel = existing.panels.firstOrNull { it.id == panelId }
            val hasTrackedHistory = panel != null && panel.historyImagePaths.isNotEmpty()
            val sortedDesc = entries.sortedByDescending { it.first }

            val extraProtected = if (!hasTrackedHistory && keepLatestCount > 0) {
                sortedDesc
                    .map { it.second }
                    .filter { canonicalPathOrRaw(it.path) !in protectedCanonicalPaths }
                    .take(keepLatestCount)
                    .map { canonicalPathOrRaw(it.path) }
                    .toSet()
            } else {
                emptySet()
            }

            for ((_, file) in sortedDesc) {
                val canonical = canonicalPathOrRaw(file.path)
                if (canonical in protectedCanonicalPaths || canonical in extraProtected) continue
                if (file.delete()) {
                    deletedCanonicalPaths += canonical
                    deletedCount++
                }
            }
        }

        if (deletedCanonicalPaths.isNotEmpty()) {
            var historyChanged = false
            val prunedPanels = existing.panels.map { panel ->
                val filteredHistory = panel.historyImagePaths.filterNot { path ->
                    canonicalPathOrRaw(path) in deletedCanonicalPaths
                }
                if (filteredHistory.size != panel.historyImagePaths.size) {
                    historyChanged = true
                    panel.copy(historyImagePaths = filteredHistory)
                } else {
                    panel
                }
            }
            if (historyChanged) {
                val updated = existing.copy(
                    panels = prunedPanels,
                    updatedAtMs = nextUpdatedAtMs(existing.updatedAtMs)
                )
                writeChapterLocked(targetFile, updated)
            }
        }

        deletedCount
    }

    fun deleteChapter(projectId: String, chapterId: String): Boolean = lock.withLock {
        val dir = chapterDir(projectId, chapterId)
        if (!dir.exists()) return@withLock false
        dir.deleteRecursively()
    }

    fun chapterMediaDir(projectId: String, chapterId: String): File = lock.withLock {
        val dir = safeChild(chapterDir(projectId, chapterId), MEDIA_DIR_NAME)
        ensureDirectory(dir)
        dir
    }

    fun panelImageFile(
        projectId: String,
        chapterId: String,
        panelId: String,
        revision: Int = 1
    ): File = lock.withLock {
        val safePanelId = validateSegment(panelId, "panelId")
        require(revision >= 1) { "revision must be >= 1, got $revision" }
        val mediaDir = chapterMediaDir(projectId, chapterId)
        safeChild(mediaDir, "${safePanelId}_r${revision}.png")
    }

    fun exportsDir(projectId: String, chapterId: String): File = lock.withLock {
        val dir = safeChild(chapterDir(projectId, chapterId), EXPORTS_DIR_NAME)
        ensureDirectory(dir)
        dir
    }

    private fun syncPanelIndices(
        panels: List<ComicPanel>,
        pages: List<ComicPage>
    ): List<ComicPanel> {
        val pageIndexByPanelId = mutableMapOf<String, Int>()
        pages.forEach { page ->
            page.panelIds.forEach { pid ->
                pageIndexByPanelId[pid] = page.pageIndex
            }
        }
        return panels.mapIndexed { idx, panel ->
            panel.copy(
                panelIndex = idx,
                pageIndex = pageIndexByPanelId[panel.id] ?: panel.pageIndex
            )
        }
    }

    private fun nextUpdatedAtMs(existingUpdatedAtMs: Long): Long {
        val now = System.currentTimeMillis()
        return if (now >= existingUpdatedAtMs) now else existingUpdatedAtMs
    }

    private fun canonicalPathOrRaw(path: String): String =
        runCatching { File(path).canonicalPath }.getOrElse { path }

    private fun projectDir(projectId: String): File {
        val safeProjectId = validateSegment(projectId, "projectId")
        return safeChild(comicsRootDir, safeProjectId)
    }

    private fun chapterDir(projectId: String, chapterId: String): File {
        val safeChapterId = validateSegment(chapterId, "chapterId")
        return safeChild(projectDir(projectId), safeChapterId)
    }

    private fun chapterJsonFile(projectId: String, chapterId: String): File =
        safeChild(chapterDir(projectId, chapterId), CHAPTER_FILE_NAME)

    private fun readChapterLocked(file: File): ComicChapter? {
        if (!file.isFile) return null
        return runCatching {
            val raw = file.readText(Charsets.UTF_8)
            if (raw.isBlank()) return null
            json.decodeFromString(ComicChapter.serializer(), raw)
        }.getOrNull()
    }

    private fun writeChapterLocked(targetFile: File, chapter: ComicChapter): ComicChapter {
        writeFileAtomically(targetFile, json.encodeToString(ComicChapter.serializer(), chapter))
        return chapter
    }

    private fun writeFileAtomically(target: File, content: String) {
        val parent = target.parentFile
            ?: throw IOException("Target file has no parent directory: ${target.path}")
        ensureDirectory(parent)
        val tmp = File(parent, "${target.name}.tmp")
        try {
            FileOutputStream(tmp).use { fos ->
                fos.write(content.toByteArray(Charsets.UTF_8))
                fos.flush()
                runCatching { fos.fd.sync() }
            }
            try {
                Files.move(
                    tmp.toPath(),
                    target.toPath(),
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING
                )
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
            } catch (_: UnsupportedOperationException) {
                if (!tmp.renameTo(target)) {
                    if (target.exists() && !target.delete()) {
                        throw IOException("Failed to delete existing file before rename: ${target.path}")
                    }
                    if (!tmp.renameTo(target)) {
                        throw IOException("Failed to rename temp file ${tmp.path} to ${target.path}")
                    }
                }
            }
        } catch (error: Throwable) {
            runCatching { if (tmp.exists()) tmp.delete() }
            throw error
        }
    }

    private fun ensureDirectory(dir: File) {
        if (!dir.exists() && !dir.mkdirs() && !dir.exists()) {
            throw IOException("Failed to create directory: ${dir.absolutePath}")
        }
    }

    private fun validateSegment(value: String, fieldName: String): String {
        val trimmed = value.trim()
        require(trimmed.isNotEmpty()) { "$fieldName must not be blank" }
        require(trimmed == value) { "$fieldName must not contain leading or trailing whitespace" }
        require(trimmed != "." && trimmed != ".." && !trimmed.contains("..")) {
            "$fieldName contains illegal path traversal sequence: $value"
        }
        require(!trimmed.contains('/') && !trimmed.contains('\\') && !trimmed.contains('\u0000')) {
            "$fieldName contains illegal path separator or null character: $value"
        }
        require(SAFE_SEGMENT_REGEX.matches(trimmed)) {
            "$fieldName contains unsupported characters: $value"
        }
        return trimmed
    }

    private fun safeChild(parent: File, childName: String): File {
        val candidate = File(parent, childName)
        val rootCanonical = comicsRootDir.canonicalFile.toPath()
        val candidateCanonical = candidate.canonicalFile.toPath()
        require(candidateCanonical.startsWith(rootCanonical) && candidateCanonical != rootCanonical) {
            "Resolved path escapes comics root directory: $childName"
        }
        return candidate
    }

    companion object {
        private const val ROOT_DIR_NAME = "agent_comics"
        private const val CHAPTER_FILE_NAME = "chapter.json"
        private const val MEDIA_DIR_NAME = "media"
        private const val EXPORTS_DIR_NAME = "exports"
        private val SAFE_SEGMENT_REGEX = Regex("^[A-Za-z0-9._-]+$")
        private val REVISION_FILE_REGEX = Regex("^(.+)_r(\\d+)\\.png$")
    }
}
