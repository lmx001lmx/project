package com.huangguo.drama.comic

import com.huangguo.drama.media.moveFileAtomically
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Locale
import java.util.concurrent.locks.ReentrantLock
import java.util.concurrent.ConcurrentHashMap
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.joinAll
import kotlin.concurrent.withLock

import com.huangguo.drama.comic.ComicBookStore.ComicSnapshotEntry
import com.huangguo.drama.comic.ComicBookStore.Task
import com.huangguo.drama.comic.ComicBookStore.Companion.activeBundleJournals
import com.huangguo.drama.comic.ComicBookStore.Companion.tasks
import com.huangguo.drama.comic.ComicBookStore.Companion.MAX_PANEL_CANDIDATES
import com.huangguo.drama.comic.ComicBookStore.Companion.MAX_SNAPSHOT_DEPTH
import com.huangguo.drama.comic.ComicBookStore.Companion.CHAPTER_FILE_NAME
import com.huangguo.drama.comic.ComicBookStore.Companion.MEDIA_DIR_NAME
import com.huangguo.drama.comic.ComicBookStore.Companion.EXPORTS_DIR_NAME
import com.huangguo.drama.comic.ComicBookStore.Companion.TRASH_DIR_NAME
import com.huangguo.drama.comic.ComicBookStore.Companion.FIDELITY_DIALOGUE_REGEX
import com.huangguo.drama.comic.ComicBookStore.Companion.FIDELITY_STRIP_REGEX
import com.huangguo.drama.comic.ComicBookStore.Companion.SAFE_SEGMENT_REGEX
import com.huangguo.drama.comic.ComicBookStore.Companion.REVISION_FILE_REGEX
import com.huangguo.drama.comic.ComicBookStore.Companion.CANDIDATE_FILE_REGEX

internal fun ComicBookStore.chapterMediaDirImpl(projectId: String, chapterId: String): File = lock.withLock {
    val dir = safeChild(chapterDir(projectId, chapterId), MEDIA_DIR_NAME)
    ensureDirectory(dir)
    dir
}

internal fun ComicBookStore.panelImageFileImpl(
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

internal fun ComicBookStore.currentPreviewPathImpl(chapter: ComicChapter): String? {
    if (chapter.exportedVersion != chapter.contentVersion || !chapter.hasCompleteLayout()) return null
    val images = chapter.renderedImagePaths()
    val body = if (chapter.exportedCoverPath.isBlank()) images else images.drop(1)
    val root = runCatching {
        val dir = safeChild(chapterDir(chapter.projectId, chapter.id), EXPORTS_DIR_NAME)
        val expected = comicsRootDir.canonicalFile.resolve(chapter.projectId).resolve(chapter.id).resolve(EXPORTS_DIR_NAME)
        require(dir.canonicalFile == expected)
        expected.toPath()
    }.getOrNull() ?: return null
    val seen = mutableSetOf<File>()
    if (chapter.exportedCoverPath.isNotBlank()) {
        seen.add(runCatching { File(chapter.exportedCoverPath).canonicalFile }.getOrNull() ?: return null)
    }
    fun valid(path: String, extensions: Set<String>): Boolean = runCatching {
        if (path.isBlank()) return@runCatching false
        val file = File(path).canonicalFile
        file.toPath().startsWith(root) && file.extension.lowercase() in extensions &&
            seen.add(file) && ComicShareHelper.isValidComicFile(file, images.size)
    }.getOrDefault(false)
    if (valid(chapter.exportedPdfPath, setOf("pdf"))) return chapter.exportedPdfPath
    if (body.isNotEmpty() && valid(chapter.exportedCbzPath, setOf("cbz"))) return chapter.exportedCbzPath
    val formats = setOf("png", "jpg", "jpeg", "webp")
    return body.firstOrNull()?.takeIf { body.all { valid(it, formats) } }
}

internal fun ComicBookStore.exportsDirImpl(projectId: String, chapterId: String): File = lock.withLock {
    val dir = safeChild(chapterDir(projectId, chapterId), EXPORTS_DIR_NAME)
    ensureDirectory(dir)
    dir
}

/**
 * 提交单格的多候选抽卡结果到安全媒体目录，保留原正式图不变直到用户点选替换。
 */
internal fun ComicBookStore.commitPanelCandidatesImpl(
    task: Task,
    original: ComicPanel,
    candidates: List<ComicPanelCandidate>,
    protectedPaths: Set<String>?
): ComicChapter = lock.withLock {
    val live = verifyPanel(task, original)
    val idx = live.panels.indexOfFirst { it.id == original.id }
    val panel = live.panels[idx]
    val mediaDir = chapterMediaDir(live.projectId, live.id)
    val published = mutableListOf<File>()
    try {
        val savedCandidates = candidates.map { cand ->
            val src = File(cand.imagePath)
            require(src.isFile && ComicExporter.isDecodableImage(src)) { "候选图损坏：${cand.id}" }
            // The resume manifest still owns src until the chapter commit succeeds.
            val dest = safeChild(mediaDir, "${panel.id}_cand_${UUID.randomUUID()}.png")
            ComicExporter.writeFileAtomically(dest) { sink -> src.inputStream().use { it.copyTo(sink) } }
            published += dest
            cand.copy(imagePath = dest.absolutePath)
        }
        val mergedCandidates = (savedCandidates + panel.candidates)
            .distinctBy { it.id }
            .take(MAX_PANEL_CANDIDATES)
        val keptCandidateIds = mergedCandidates.mapTo(hashSetOf()) { it.id }
        val evictedCandidates = panel.candidates.filter { it.id !in keptCandidateIds }
        val updatedPanels = live.panels.toMutableList().apply {
            set(idx, panel.copy(candidates = mergedCandidates))
        }
        checkOwner(task)
        val savedChapter = clearRedoAndWriteLocked(
            task.file,
            live.copy(panels = updatedPanels, updatedAtMs = nextUpdatedAtMs(live.updatedAtMs)),
            task = task
        )
        if (protectedPaths != null && evictedCandidates.isNotEmpty()) runCatching {
            val keepPaths = protectedPaths.toMutableSet()
            keepPaths += otherChapterPaths(task.file)
            keepPaths += snapshotMediaPathsLocked(chapterDir(savedChapter.projectId, savedChapter.id))
            savedChapter.mediaPaths().forEach { keepPaths += canonicalPathOrRaw(it) }
            tasks.values.filter { it !== task }.forEach { active ->
                active.initial?.mediaPaths()?.forEach { keepPaths += canonicalPathOrRaw(it) }
            }
            val mediaCanonical = mediaDir.canonicalFile
            evictedCandidates.forEach { cand ->
                val file = File(cand.imagePath)
                if (file.name.startsWith("${panel.id}_cand_") && !Files.isSymbolicLink(file.toPath()) &&
                    file.canonicalFile.parentFile == mediaCanonical && file.canonicalPath !in keepPaths
                ) {
                    file.delete()
                }
            }
        }
        savedChapter
    } catch (err: Throwable) {
        discardUncommittedMedia(task.file, published)
        throw err
    }
}

internal fun ComicPanel.withCandidateArtwork(
    chosen: ComicPanelCandidate,
    updatedHistory: List<String>
): ComicPanel = copy(
    imagePath = chosen.imagePath,
    actualModelName = chosen.actualModelName, routeReason = chosen.routeReason,
    observedStates = chosen.review?.observedStates.orEmpty(),
    drawnStyle = chosen.drawnStyle,
    renderedPath = "",
    status = ComicPanelStatus.READY,
    revision = revision + 1,
    seed = chosen.seed,
    qualityScore = chosen.qualityScore,
    qualityStatus = chosen.qualityStatus,
    isPlaceholder = false,
    usedRemote = true,
    originalScore = null,
    recheckResult = chosen.review?.copy(panelIndex = panelIndex),
    repairPrompt = "",
    needsRedraw = false, replacementRevision = null,
    failureReason = chosen.review?.takeUnless { it.passed }?.summary.orEmpty(),
    errorMessage = "",
    historyStyles = stylesForHistory(updatedHistory),
    historyImagePaths = updatedHistory
)

/**
 * 从多候选中选定一张晋升为正式成图（将旧图压入 historyImagePaths，递增 revision）。
 */
internal fun ComicBookStore.selectPanelCandidateImpl(
    projectId: String,
    chapterId: String,
    panelId: String,
    candidateId: String,
    expectedChapter: ComicChapter? = null
): ComicChapter? = lock.withLock {
    val safePanelId = validateSegment(panelId, "panelId")
    val targetFile = chapterJsonFile(projectId, chapterId)
    val existing = readChapterLocked(targetFile) ?: return@withLock null
    check(expectedChapter == null || matchesExpectedChapter(existing, expectedChapter)) {
        "漫画已变化，请刷新后再选定候选"
    }
    val idx = existing.panels.indexOfFirst { it.id == safePanelId }
    if (idx < 0) return@withLock null
    val panel = existing.panels[idx]
    val chosen = panel.candidates.firstOrNull { it.id == candidateId } ?: return@withLock null
    check(ComicExporter.isDecodableImage(File(chosen.imagePath))) { "所选候选图文件缺失或损坏" }

    if (panel.imagePath == chosen.imagePath && panel.status == ComicPanelStatus.READY && !panel.needsRedraw) return@withLock existing
    val updatedHistory = buildList {
        addAll(panel.historyImagePaths.filter { it.isNotBlank() && it != chosen.imagePath })
        if (panel.imagePath.isNotBlank() &&
            panel.imagePath != chosen.imagePath &&
            ComicExporter.isDecodableImage(File(panel.imagePath))
        ) {
            add(panel.imagePath)
        }
    }.distinct()
    val updatedPanels = existing.panels.toMutableList().apply {
        set(idx, panel.withCandidateArtwork(chosen, updatedHistory))
    }
    val updated = existing.copy(
        panels = updatedPanels,
        pages = existing.pages.map { p -> if (safePanelId in p.panelIds) p.copy(renderedPagePath = "") else p },
        updatedAtMs = nextUpdatedAtMs(existing.updatedAtMs)
    )
    pushUndoAndWriteLocked(targetFile, existing, updated, "选定第 ${idx + 1} 格候选方案")
}
