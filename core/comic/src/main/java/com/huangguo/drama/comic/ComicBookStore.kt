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

class CorruptedComicHistoryException(message: String, cause: Throwable? = null) : IOException(message, cause)

/** 批量可恢复删除的单项失败信息。 */
data class ComicBatchDeleteFailure(
    val chapterId: String,
    val title: String = "",
    val reason: String
)

/** 批量可恢复删除的结果：成功项移入回收站，失败项保留并逐条说明原因。 */
data class ComicBatchDeleteResult(
    val requested: Int = 0,
    val succeededIds: List<String> = emptyList(),
    val failures: List<ComicBatchDeleteFailure> = emptyList(),
    val trashBatchId: String = ""
) {
    val successCount: Int get() = succeededIds.size
    val failureCount: Int get() = failures.size
    val allSucceeded: Boolean get() = failures.isEmpty() && succeededIds.size == requested
}

/** 回收站批次恢复结果。 */
data class ComicBatchRestoreResult(
    val batchId: String = "",
    val restoredIds: List<String> = emptyList(),
    val failures: List<ComicBatchDeleteFailure> = emptyList()
) {
    val restoredCount: Int get() = restoredIds.size
    val failureCount: Int get() = failures.size
}

/** 项目可恢复删除批次摘要（用于作品架回收站入口）。 */
data class ComicTrashBatchInfo(
    val batchId: String,
    val projectId: String,
    val chapterIds: List<String>,
    val createdAtMs: Long
)

private data class FidelityExpectedDialogue(
    val dialogue: String,
    val speaker: String,
    val line: String
)

private data class FidelityRawNorm(
    val raw: String,
    val norm: String,
    val rawIndexAtNorm: List<Int>?,
    val fallbackOffset: Int
) {
    fun rawBoundary(offset: Int): Int {
        if (offset <= 0) return 0
        if (offset >= norm.length) return raw.length
        val map = rawIndexAtNorm
        if (map != null && offset < map.size) {
            return map[offset].coerceIn(1, (raw.length - 1).coerceAtLeast(1))
        }
        return (fallbackOffset + offset).coerceIn(1, (raw.length - 1).coerceAtLeast(1))
    }
}

private data class FidelitySlot(
    val panelId: String,
    val bubbleIndex: Int,
    val bubble: ComicSpeechBubble,
    val rawNorm: FidelityRawNorm
)

private class FidelityStream(
    val text: String,
    val speakers: List<String>,
    val panelIdsAt: List<String>,
    val slotStarts: IntArray,
    val slotEnds: IntArray,
    val slots: List<FidelitySlot>
)

private class FidelitySimulation(
    val matches: List<IntRange?>,
    val cursorBefore: List<Int>
)

private class FidelityWorkingBubble(
    val panelId: String,
    val bubble: ComicSpeechBubble,
    val origStart: Int?,
    val origEnd: Int?
)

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
    val rootFilesDir: File,
    private val replaceRecord: (File, File) -> Unit
) {
    constructor(rootFilesDir: File) : this(rootFilesDir, ::moveFileAtomically)

    private val comicsRootDir: File = File(rootFilesDir, ROOT_DIR_NAME)
    private val lock = rootLock(comicsRootDir)
    private val json: Json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        coerceInputValues = true
        isLenient = true
        prettyPrint = true
    }

    private fun emitChange(projectId: String, kind: ComicStoreEvent.Kind, chapterId: String? = null) {
        val cleanId = projectId.trim()
        if (cleanId.isEmpty()) return
        ComicStoreEventBus.emit(comicsRootDir, ComicStoreEvent(cleanId, kind, chapterId))
    }

    fun saveProductionSettings(projectId: String, settings: ComicProductionSettings) = lock.withLock {
        require(settings.maxBudgetCny.isFinite() && settings.maxBudgetCny >= 0)
        recoverBundleInstallsLocked(projectId)
        val file = safeChild(projectDir(projectId), "production_settings.json")
        writeFileAtomically(file, json.encodeToString(ComicProductionSettings.serializer(), settings), null)
        emitChange(projectId, ComicStoreEvent.Kind.SETTINGS_SAVED)
    }

    fun loadProductionSettings(projectId: String): ComicProductionSettings? = lock.withLock {
        recoverBundleInstallsLocked(projectId)
        val file = safeChild(projectDir(projectId), "production_settings.json")
        if (Files.notExists(file.toPath())) return@withLock null
        json.decodeFromString(ComicProductionSettings.serializer(), file.readText()).also {
            check(it.maxBudgetCny.isFinite() && it.maxBudgetCny >= 0) { "漫画制作预算无效，请重新设置" }
        }
    }

    internal fun commitEditableBundle(
        projectId: String,
        chapters: List<ComicChapter>,
        bible: ComicBibleState?,
        productionSettings: ComicProductionSettings?,
        commit: () -> Unit
    ) = lock.withLock {
        check(ComicPublishManifest.sourceSnapshots(archiveChapters(projectId)) == ComicPublishManifest.sourceSnapshots(chapters) &&
            ComicBibleStore(rootFilesDir).archiveBible(projectId) == bible &&
            loadProductionSettings(projectId) == productionSettings) {
            "备份期间漫画或设定已修改，请重新导出"
        }
        commit()
    }

    fun updateContinuity(expected: ComicChapter, notes: String): ComicChapter = lock.withLock {
        require(notes.length <= 200) { "承接设定请控制在 200 字以内" }
        val file = chapterJsonFile(expected.projectId, expected.id)
        val live = checkNotNull(readChapterLocked(file)) { "漫画话次已删除" }
        check(matchesExpectedChapter(live, expected)) { "漫画版本已变化，请重新核对承接设定" }
        if (live.continuityNotes == notes.trim()) return@withLock live
        pushUndoAndWriteLocked(file, live, live.copy(continuityNotes = notes.trim(), updatedAtMs = nextUpdatedAtMs(live.updatedAtMs)), "修改章末承接设定")
    }

    fun updateEndSnapshot(
        expected: ComicChapter,
        snapshot: ComicChapterEndSnapshot?,
        manuallyEdited: Boolean = true
    ): ComicChapter = lock.withLock {
        val file = chapterJsonFile(expected.projectId, expected.id)
        val live = checkNotNull(readChapterLocked(file)) { "漫画话次已删除" }
        check(matchesExpectedChapter(live, expected)) { "漫画版本已变化，请重新核对话末状态快照" }
        val normalized = snapshot?.normalized()?.copy(manuallyEdited = manuallyEdited)?.let { snap ->
            if (snap.updatedAtMs > 0L) snap else snap.copy(updatedAtMs = System.currentTimeMillis())
        }
        val comparableLive = live.endSnapshot?.copy(updatedAtMs = 0L)
        val comparableNew = normalized?.copy(updatedAtMs = 0L)
        if (comparableLive == comparableNew) return@withLock live
        pushUndoAndWriteLocked(
            file,
            live,
            live.copy(endSnapshot = normalized, updatedAtMs = nextUpdatedAtMs(live.updatedAtMs)),
            if (manuallyEdited) "更新话末状态快照" else "自动记录话末状态快照"
        )
    }

    /** Persist an automatically refreshed chapter-end snapshot without pushing an undo frame. */
    fun recordAutoEndSnapshot(task: Task, snapshot: ComicChapterEndSnapshot): ComicChapter = lock.withLock {
        checkOwner(task)
        val live = checkNotNull(readChapterLocked(task.file)) { "漫画话次已删除" }
        val incoming = snapshot.normalized().let { snap ->
            if (snap.updatedAtMs > 0L) snap else snap.copy(updatedAtMs = System.currentTimeMillis())
        }
        val existing = live.endSnapshot
        val effective = if (existing?.manuallyEdited == true) {
            val existingAnchorValid = existing.anchorImagePath.isNotBlank() &&
                ComicContinuity.isUsableRefPath(existing.anchorImagePath)
            if (existingAnchorValid || incoming.anchorImagePath.isBlank()) {
                return@withLock live
            }
            existing.copy(
                anchorPanelId = incoming.anchorPanelId,
                anchorImagePath = incoming.anchorImagePath,
                updatedAtMs = incoming.updatedAtMs
            )
        } else {
            incoming
        }
        val comparableLive = existing?.copy(updatedAtMs = 0L)
        val comparableNew = effective.copy(updatedAtMs = 0L)
        if (comparableLive == comparableNew) return@withLock live
        writeChapterLocked(
            task.file,
            live.copy(endSnapshot = effective, updatedAtMs = nextUpdatedAtMs(live.updatedAtMs)),
            task = task
        )
    }

    fun revisePanelSource(expected: ComicChapter, panelId: String, replacement: String): ComicChapter = lock.withLock {
        val file = chapterJsonFile(expected.projectId, expected.id)
        val live = checkNotNull(readChapterLocked(file)) { "漫画话次已删除" }
        check(matchesExpectedChapter(live, expected)) { "漫画已修改，请重新核对原文" }
        val revised = ComicSourceMap.revise(live, panelId, replacement)
        pushUndoAndWriteLocked(file, live, revised.copy(updatedAtMs = nextUpdatedAtMs(live.updatedAtMs)), "按修订原文重新改编一格")
    }

    fun saveChapter(chapter: ComicChapter): ComicChapter = lock.withLock {
        val targetFile = chapterJsonFile(chapter.projectId, chapter.id)
        val existing = readChapterLocked(targetFile)
        require(existing == null || chapter.contentVersion == existing.contentVersion) { "漫画已修改，请重新加载" }
        if (existing != null) {
            clearRedoAndWriteLocked(targetFile, chapter)
        } else {
            writeChapterLocked(targetFile, chapter)
        }
    }

    // Candidates stay outside the committed chapter until their owner wins the compare-and-set.
    class Task(val file: File, val initial: ComicChapter?, val job: Job?, val batch: ComicBatchGuard? = null) {
        val id = UUID.randomUUID().toString()
    }

    fun beginTask(projectId: String, chapterId: String, create: Boolean = false, job: Job? = null,
                           batch: ComicBatchGuard? = null, expectedChapter: ComicChapter? = null,
                           verifyInitial: (ComicChapter?) -> Unit = {}): Task = lock.withLock {
        val file = chapterJsonFile(projectId, chapterId).canonicalFile
        val initial = readChapterLocked(file)
        check(create || initial != null) { "找不到漫画章节 $chapterId" }
        check(expectedChapter == null || (initial != null && matchesExpectedChapter(initial, expectedChapter))) {
            "漫画已变更，请重新确认"
        }
        batch?.verify(initial)
        if (create && batch != null && initial != null) throw ComicResumeConflict()
        job?.ensureActive()
        verifyInitial(initial)
        Task(file, initial, job, batch).also { tasks.put(file, it)?.job?.cancel(CancellationException("漫画任务已替换")) }
    }

    fun finishTask(task: Task) = lock.withLock { tasks.remove(task.file, task) }

    /** A cancelled caller can still save a paid result, but never overwrite a replacement task's checkpoint. */
    fun withCheckpointOwner(task: Task, action: () -> Unit) = lock.withLock {
        if (tasks[task.file] !== task) throw CancellationException("漫画任务已被替换")
        action()
    }

    fun stagingDir(task: Task): File = lock.withLock {
        checkOwner(task)
        safeChild(comicsRootDir, ".staging/${task.id}").also(::ensureDirectory)
    }

    private fun checkOwner(task: Task) {
        task.job?.ensureActive()
        if (tasks[task.file] !== task) throw CancellationException("漫画任务已取消或被替换")
    }

    fun current(task: Task): ComicChapter = lock.withLock {
        checkOwner(task)
        val live = readChapterLocked(task.file) ?: throw CancellationException("漫画章节已删除")
        task.batch?.verify(live)
        live
    }

    fun commitAdaptation(task: Task, chapter: ComicChapter): ComicChapter = lock.withLock {
        checkOwner(task)
        val initial = task.initial
        check(readChapterLocked(task.file) == initial) { "改编期间章节已变更" }
        val alreadyAssigned = initial == null && listChapters(chapter.projectId).any {
            it.isPrimaryEdition && it.editionGroupKey() == chapter.editionGroupKey()
        }
        val target = if (alreadyAssigned) chapter.copy(isPrimaryEdition = false) else chapter
        if (initial != null) {
            pushUndoAndWriteLocked(task.file, initial, target, "更新漫画编排或版式", task = task)
        } else {
            writeChapterLocked(task.file, target, task = task)
        }
    }

    fun verifyPanel(task: Task, original: ComicPanel): ComicChapter = lock.withLock {
        val live = current(task)
        val panel = live.panels.singleOrNull { it.id == original.id } ?: throw CancellationException("漫画分格已删除")
        // Bubble and ordering edits are independent of the image. Other changes require a new request.
        if (panel.copy(bubbles = original.bubbles, panelIndex = original.panelIndex, pageIndex = original.pageIndex,
                renderedPath = original.renderedPath) != original ||
            live.artStyle != task.initial?.artStyle || live.seed != task.initial?.seed || live.createdAtMs != task.initial?.createdAtMs) {
            throw CancellationException("漫画分格已变更")
        }
        live
    }

    fun commitPanel(
        task: Task,
        original: ComicPanel,
        candidate: ComicPanel,
        recordUndo: Boolean = false,
        undoLabel: String = "局部重绘"
    ): ComicPanel = lock.withLock {
        val live = verifyPanel(task, original)
        val index = live.panels.indexOfFirst { it.id == original.id }
        val panel = live.panels[index]
        val published = mutableListOf<File>()
        fun publish(path: String, revision: Int): String {
            val source = File(path)
            require(source.canonicalFile.parentFile == stagingDir(task).canonicalFile)
            val target = panelImageFile(live.projectId, live.id, panel.id, revision.coerceAtLeast(1))
            val destination = if (target.exists()) File(target.parentFile, "${target.nameWithoutExtension}_${UUID.randomUUID()}.png") else target
            publishNewMedia(source, destination)
            published.add(destination)
            return destination.absolutePath
        }
        try {
            val result = if (candidate.imagePath == panel.imagePath && candidate.imagePath.isNotBlank() &&
                candidate.revision == panel.revision && candidate.status == ComicPanelStatus.READY) {
                panel.copy(qualityStatus = candidate.qualityStatus, qualityScore = candidate.qualityScore,
                    failureReason = candidate.failureReason, errorMessage = candidate.errorMessage,
                    repairPrompt = candidate.repairPrompt.ifBlank { panel.repairPrompt },
                    originalScore = candidate.originalScore, recheckResult = candidate.recheckResult).syncSelectedCandidateReview()
            } else if (candidate.status == ComicPanelStatus.READY) {
                val history = panel.historyImagePaths.toMutableList()
                if (ComicExporter.isDecodableImage(File(panel.imagePath))) history.add(panel.imagePath)
                candidate.historyImagePaths.forEach { history.add(publish(it, candidate.revision - 1)) }
                candidate.copy(imagePath = publish(candidate.imagePath, candidate.revision), renderedPath = "", bubbles = panel.bubbles,
                    panelIndex = panel.panelIndex, pageIndex = panel.pageIndex,
                    candidates = if (panel.visualPrompt == candidate.visualPrompt) panel.candidates else emptyList(),
                    historyImagePaths = history.distinct(),
                    historyStyles = panel.stylesForHistory(history.distinct()) { candidate.drawnStyle })
            } else if (panel.hasReadableImage()) {
                // A failed redraw must not replace an accepted image, prompt, seed or quality score.
                panel.copy(failureReason = candidate.failureReason, repairPrompt = candidate.repairPrompt,
                    originalScore = candidate.originalScore, recheckResult = candidate.recheckResult)
            } else {
                val staging = stagingDir(task).canonicalFile
                val history = panel.historyImagePaths.toMutableList()
                if (ComicExporter.isDecodableImage(File(panel.imagePath))) history.add(panel.imagePath)
                candidate.historyImagePaths.forEach { path ->
                    val file = File(path)
                    if (ComicExporter.isDecodableImage(file)) {
                        history.add(if (file.canonicalFile.parentFile == staging) publish(path, candidate.revision - 1) else path)
                    }
                }
                val fallbackPath = candidate.imagePath.trim().takeIf { path ->
                    path.isNotEmpty() &&
                        ComicExporter.isDecodableImage(File(path)) &&
                        File(path).canonicalFile.parentFile == staging
                }?.let { publish(it, candidate.revision) } ?: panel.imagePath
                val retained = if (fallbackPath != panel.imagePath) candidate else panel
                val review = if (retained.visualPrompt != panel.visualPrompt) {
                    candidate.recheckResult?.copy(originalVisualPrompt = panel.recheckResult?.originalVisualPrompt ?: panel.visualPrompt)
                } else candidate.recheckResult
                panel.copy(
                    status = ComicPanelStatus.FAILED,
                    imagePath = fallbackPath,
                    revision = retained.revision,
                    seed = retained.seed,
                    visualPrompt = retained.visualPrompt,
                    drawnStyle = retained.drawnStyle,
                    historyImagePaths = history.distinct(),
                    historyStyles = panel.stylesForHistory(history.distinct()) { candidate.drawnStyle },
                    usedRemote = retained.usedRemote,
                    errorMessage = candidate.errorMessage,
                    failureReason = candidate.failureReason,
                    repairPrompt = candidate.repairPrompt,
                    originalScore = candidate.originalScore,
                    recheckResult = review,
                    qualityScore = candidate.qualityScore,
                    qualityStatus = candidate.qualityStatus
                )
            }
            val panels = live.panels.toMutableList().apply { set(index, result) }
            val updated = live.copy(panels = panels, updatedAtMs = nextUpdatedAtMs(live.updatedAtMs))
            checkOwner(task)
            val saved = if (recordUndo && result != panel) {
                pushUndoAndWriteLocked(task.file, live, updated, undoLabel, task = task)
            } else {
                clearRedoAndWriteLocked(task.file, updated, task = task)
            }
            if (panel.visualPrompt != result.visualPrompt && panel.candidates.isNotEmpty()) {
                cleanupDroppedCandidatesLocked(task, saved, panel, panel.candidates)
            }
            result
        } catch (error: Throwable) {
            discardUncommittedMedia(task.file, published)
            throw error
        }
    }

    private fun cleanupDroppedCandidatesLocked(
        task: Task,
        savedChapter: ComicChapter,
        panel: ComicPanel,
        dropped: List<ComicPanelCandidate>
    ) {
        runCatching {
            val keepPaths = mutableSetOf<String>()
            keepPaths += otherChapterPaths(task.file)
            keepPaths += snapshotMediaPathsLocked(chapterDir(savedChapter.projectId, savedChapter.id))
            savedChapter.mediaPaths().forEach { keepPaths += canonicalPathOrRaw(it) }
            tasks.values.filter { it !== task }.forEach { active ->
                active.initial?.mediaPaths()?.forEach { keepPaths += canonicalPathOrRaw(it) }
            }
            val mediaCanonical = chapterMediaDir(savedChapter.projectId, savedChapter.id).canonicalFile
            dropped.forEach { cand ->
                val file = File(cand.imagePath)
                if (file.name.startsWith("${panel.id}_cand_") && !Files.isSymbolicLink(file.toPath()) &&
                    file.canonicalFile.parentFile == mediaCanonical && file.canonicalPath !in keepPaths
                ) {
                    file.delete()
                }
            }
        }
    }

    // Called under the store lock. Never replace a published revision during rollback.
    private fun publishNewMedia(source: File, destination: File) {
        check(Files.notExists(destination.toPath())) { "目标漫画素材已存在" }
        try {
            moveFileAtomically(source, destination)
            return
        } catch (_: AtomicMoveNotSupportedException) {
            // Cross-volume rename. Finish a private copy on the destination volume first.
        }
        val stage = File(destination.parentFile, ".copy_${UUID.randomUUID()}")
        try {
            for (item in source.walkTopDown().onFail { _, error -> throw error }) {
                check(!Files.isSymbolicLink(item.toPath())) { "不支持链接素材" }
                val copy = if (item == source) stage else File(stage, item.relativeTo(source).path)
                if (item.isDirectory) {
                    check(copy.mkdir()) { "无法创建素材目录" }
                } else {
                    item.copyTo(copy)
                    check(item.length() == copy.length()) { "漫画素材复制不完整" }
                }
            }
            moveFileAtomically(stage, destination)
            source.deleteRecursively()
        } finally {
            stage.deleteRecursively()
        }
    }

    fun createOmnibusStaging(): File = lock.withLock {
        safeChild(comicsRootDir, ".staging/${UUID.randomUUID()}").also(::ensureDirectory)
    }

    fun publishOmnibus(
        projectId: String,
        chapters: List<ComicChapter>,
        files: List<File>,
        job: Job?,
        frontMatterPageCount: Int = 0,
        wholeBook: ComicPublicationSelection? = null
    ): List<File> = lock.withLock {
        job?.ensureActive()
        val primaries = wholeBook?.reload(this, projectId)?.associateBy { it.id }
        for (source in chapters) {
            val live = if (primaries == null) loadChapter(projectId, source.id) else primaries[source.id]
            check(live != null && live.createdAtMs == source.createdAtMs && live.contentVersion == source.contentVersion &&
                live.exportPaths() == source.exportPaths()) { "合集导出期间章节已变更：${source.id}" }
        }
        val directory = safeChild(projectDir(projectId), "omnibus").also(::ensureDirectory)
        val published = mutableListOf<File>()
        val manifestFile = safeChild(directory, "${files.first().nameWithoutExtension}.json")
        try {
            for (file in files) {
                job?.ensureActive()
                check(file.isFile && file.length() > 0L) { "合集导出失败：${file.name}" }
                val destination = safeChild(directory, file.name)
                publishNewMedia(file, destination)
                published += destination
            }
            job?.ensureActive()
            val manifest = ComicOmnibusManifest(
                projectId = projectId,
                sources = chapters.map {
                    ComicOmnibusSource(it.id, it.createdAtMs, it.contentVersion, it.exportPaths())
                },
                pageCount = chapters.sumOf { it.renderedImagePaths().size },
                fileNames = published.map { it.name },
                frontMatterPageCount = frontMatterPageCount.coerceAtLeast(0),
                allPrimaries = wholeBook?.allPrimaries == true,
                primarySources = if (wholeBook?.allPrimaries == true) ComicPublishManifest.sourceSnapshots(chapters) else emptyList()
            )
            writeFileAtomically(manifestFile, json.encodeToString(ComicOmnibusManifest.serializer(), manifest), task = null)
            job?.ensureActive()
            published
        } catch (error: Throwable) {
            published.forEach { it.delete() }
            manifestFile.delete()
            throw error
        }
    }

    /** A bundle is deliverable only while every source still matches its published version. */
    fun currentOmnibusPageCount(file: File): Int? = lock.withLock {
        val source = file.canonicalFile
        val project = source.parentFile?.takeIf { it.name == "omnibus" }?.parentFile ?: return@withLock null
        if (project.parentFile != comicsRootDir.canonicalFile) return@withLock null
        val directory = safeChild(projectDir(project.name), "omnibus").canonicalFile
        if (source.parentFile != directory) return@withLock null
        val manifestFile = safeChild(directory, "${source.nameWithoutExtension}.json")
        if (!manifestFile.isFile) return@withLock null
        val manifest = json.decodeFromString(ComicOmnibusManifest.serializer(), manifestFile.readText())
        if (manifest.projectId != project.name || source.name !in manifest.fileNames || manifest.sources.isEmpty() ||
            manifest.sources.map { it.chapterId }.distinct().size != manifest.sources.size || manifest.pageCount <= 0) return@withLock null
        if (manifest.allPrimaries) {
            val current = archiveChapters(project.name).groupBy { it.editionGroupKey() }.values.map { versions ->
                versions.singleOrNull { it.isPrimaryEdition } ?: return@withLock null
            }
            if (ComicPublishManifest.sourceSnapshots(current) != manifest.primarySources ||
                manifest.primarySources.map { it.chapterId }.toSet() != manifest.sources.map { it.chapterId }.toSet()) return@withLock null
        }
        var pages = 0
        for (expected in manifest.sources) {
            val live = loadChapter(project.name, expected.chapterId) ?: return@withLock null
            if (live.createdAtMs != expected.createdAtMs || live.contentVersion != expected.contentVersion ||
                live.exportPaths() != expected.exportPaths || live.exportedVersion != live.contentVersion) return@withLock null
            pages += live.renderedImagePaths().size
        }
        if (manifest.pageCount != pages) return@withLock null
        pages + manifest.frontMatterPageCount.coerceAtLeast(0)
    }

    fun commitExport(task: Task, staging: File, images: List<File>, pdf: File?, cbz: File?,
                              cover: File? = null, optionsKey: String = "", protectedPaths: Set<String>? = emptySet()): ComicChapter = lock.withLock {
        val live = current(task)
        check(live.contentVersion == task.initial?.contentVersion) { "导出期间漫画已修改" }
        val manga = live.format.isPaged
        val pages = if (manga) live.checkedPages() else live.pages
        val files = images + listOfNotNull(pdf, cbz, cover)
        check(images.isNotEmpty() && files.distinctBy { it.canonicalPath }.size == files.size && files.all {
            it.isFile && it.length() > 0 && it.canonicalFile.parentFile == staging.canonicalFile
        }) { "漫画导出文件清单不完整" }
        check(!manga || images.size == pages.size) { "漫画导出页数不完整" }
        val destination = safeChild(exportsDir(live.projectId, live.id), "v${live.contentVersion}_${task.id}")
        fun path(file: File) = File(destination, file.name).absolutePath
        fun retained(previous: String) = previous.takeIf { live.contentVersion == live.exportedVersion &&
            live.exportOptionsKey == optionsKey && it.isNotBlank() && File(it).run { isFile && length() > 0 } }.orEmpty()
        val exported = live.copy(
            pages = if (manga) pages.mapIndexed { i, page -> page.copy(renderedPagePath = path(images[i])) }
                else pages.map { it.copy(renderedPagePath = "") },
            exportedStripPaths = if (manga) emptyList() else images.map(::path),
            exportedCoverPath = cover?.let(::path).orEmpty(),
            exportedPdfPath = pdf?.let(::path) ?: retained(live.exportedPdfPath),
            exportedCbzPath = cbz?.let(::path) ?: retained(live.exportedCbzPath), exportOptionsKey = optionsKey,
            exportedVersion = live.contentVersion, updatedAtMs = nextUpdatedAtMs(live.updatedAtMs))
        publishNewMedia(staging, destination)
        val saved = try {
            checkOwner(task)
            writeChapterLocked(task.file, exported, publishing = true, task = task)
        } catch (error: Throwable) {
            destination.deleteRecursively()
            throw error
        }
        // Reclaim only directories created by this publisher and only after the new index is durable.
        if (protectedPaths != null) runCatching {
            val keep = protectedPaths + allMediaPaths(includeTrash = true) +
                ComicBibleStore(rootFilesDir).allProtectedCanonicalPathsForAllProjects()
            val parent = destination.parentFile ?: return@runCatching
            parent.listFiles()?.filter { dir -> dir != destination && dir.isDirectory &&
                dir.name.matches(Regex("v[0-9]+_[a-f0-9-]{36}")) && !Files.isSymbolicLink(dir.toPath())
            }?.forEach { dir ->
                val filesInDir = dir.listFiles() ?: return@forEach
                if (filesInDir.all { it.isFile && it.canonicalPath !in keep }) {
                    filesInDir.forEach { it.delete() }
                    dir.delete()
                }
            }
        }
        saved
    }

    fun loadChapter(projectId: String, chapterId: String): ComicChapter? = lock.withLock {
        recoverBundleInstallsLocked(projectId)
        reconcilePrimaryIntentsLocked(projectId)
        val targetFile = chapterJsonFile(projectId, chapterId)
        readChapterLocked(targetFile)
    }

    fun listChapters(projectId: String): List<ComicChapter> = scanChapters(projectId) { _, _ -> }

    /** A partial listing is useful to readers, but must never be used to create a backup. */
    fun archiveChapters(projectId: String): List<ComicChapter> = scanChapters(projectId) { _, error -> throw error }

    internal fun scanChapters(projectId: String, onDamaged: (String, IOException) -> Unit): List<ComicChapter> = lock.withLock {
        recoverBundleInstallsLocked(projectId)
        reconcilePrimaryIntentsLocked(projectId)
        scanChapterFilesLocked(projectId, onDamaged)
    }

    private fun scanChapterFilesLocked(projectId: String, onDamaged: (String, IOException) -> Unit): List<ComicChapter> {
        val projectDir = projectDir(projectId)
        val children = projectDir.listFiles() ?: if (Files.notExists(projectDir.toPath())) return emptyList()
            else throw IOException("无法读取漫画目录：$projectId")
        return children
            .asSequence()
            .filter { it.isDirectory }
            .mapNotNull { dir ->
                val file = File(dir, CHAPTER_FILE_NAME)
                try {
                    readChapterLocked(file)
                } catch (error: IOException) {
                    onDamaged(dir.name, error)
                    null
                }
            }
            .sortedWith(comicReadingOrder)
            .toList()
    }

    // UI summaries only. Actual rendering, approval and publication revalidate each source file.
    private data class PreviewStamp(val path: String, val length: Long, val modified: Long)
    private data class CachedSummary(val created: Long, val media: List<PreviewStamp>, val summary: ComicChapterSummary,
                                     val requireVision: Boolean)
    private val summaryCache = object : LinkedHashMap<Pair<String, String>, CachedSummary>(128, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Pair<String, String>, CachedSummary>): Boolean = size > 256
    }

    fun listChapterSummaries(projectId: String, requireVision: Boolean = false,
                             onDamaged: (String, IOException) -> Unit = { _, _ -> }): List<ComicChapterSummary> =
        scanChapters(projectId, onDamaged).map { chapter ->
            val key = projectId to chapter.id
            val stamps = chapter.panels.mapNotNull { panel ->
                if (panel.imagePath.isBlank()) null else File(panel.imagePath).let {
                    PreviewStamp(panel.imagePath, it.length(), it.lastModified())
                }
            }
            val cached = synchronized(summaryCache) { summaryCache[key] }
            if (cached != null && cached.created == chapter.createdAtMs && cached.requireVision == requireVision &&
                cached.summary.contentVersion == chapter.contentVersion && cached.media == stamps) {
                cached.summary.copy(updatedAtMs = chapter.updatedAtMs)
            } else chapter.toSummary(requireVision).also {
                synchronized(summaryCache) { summaryCache[key] = CachedSummary(chapter.createdAtMs, stamps, it, requireVision) }
            }
        }

    fun requireImportDestination(projectId: String) = lock.withLock {
        check(Files.notExists(projectDir(projectId).toPath())) { "漫画导入目录已存在" }
    }

    /** Publish the verified extraction in one rename. The import journal owns it until Room commits. */
    fun installArchive(
        projectId: String,
        chapters: List<ComicChapter>,
        assetsDir: File,
        bible: ComicBibleState? = null,
        productionSettings: ComicProductionSettings? = null
    ) = lock.withLock {
        requireImportDestination(projectId)
        val staging = File(assetsDir, COMIC_MEDIA_PREFIX).canonicalFile
        val destination = projectDir(projectId)
        if (bible != null || chapters.isNotEmpty() || productionSettings != null) ensureDirectory(staging)
        productionSettings?.let { settings ->
            require(settings.maxBudgetCny.isFinite() && settings.maxBudgetCny >= 0.0) { "工程包制作预算配置无效" }
            writeFileAtomically(File(staging, "production_settings.json"),
                json.encodeToString(ComicProductionSettings.serializer(), settings), null)
        }
        for (chapter in chapters) {
            require(chapter.projectId == projectId)
            val finalDir = chapterDir(projectId, chapter.id)
            val stagedDir = File(staging, chapter.id)
            val restored = chapter.asRestoredEdition().mapArchiveMedia { path, folder ->
                val asset = File(path).canonicalFile
                require(asset.parentFile == File(stagedDir, folder) && asset.isFile) { "漫画素材未完整解压" }
                File(File(finalDir, folder), asset.name).absolutePath
            }
            writeFileAtomically(File(stagedDir, CHAPTER_FILE_NAME), json.encodeToString(ComicChapter.serializer(), restored), null)
        }
        if (bible != null) {
            require(bible.projectId == projectId) { "导入的角色视觉圣经归属不匹配" }
            val bibleStaged = File(assetsDir, COMIC_BIBLE_MEDIA_PREFIX).canonicalFile
            val finalBibleMediaDir = File(destination, "bible_media")
            val stagedBibleMediaDir = File(staging, "bible_media")
            val moved = mutableMapOf<File, File>()
            val restoredBible = bible.mapArchiveMedia { path ->
                val asset = File(path).canonicalFile
                require(asset.parentFile == bibleStaged && asset.isFile) { "角色视觉圣经素材未完整解压" }
                moved.getOrPut(asset) {
                    val stagedTarget = File(stagedBibleMediaDir, asset.name)
                    ensureDirectory(stagedBibleMediaDir)
                    publishNewMedia(asset, stagedTarget)
                    File(finalBibleMediaDir, asset.name)
                }.absolutePath
            }
            writeFileAtomically(File(staging, "comic_bible.json"), json.encodeToString(ComicBibleState.serializer(), restoredBible), null)
        }
        ensureDirectory(comicsRootDir)
        publishNewMedia(staging, destination)
        Unit
    }

    fun rollbackArchive(projectId: String) = lock.withLock {
        check(projectDir(projectId).deleteRecursively()) { "无法回滚导入的漫画" }
    }

    /** Publish only after every chapter and reference has been checked. Roll back only our own new files. */
    internal fun installEditableBundle(
        projectId: String, chapters: List<ComicChapter>, media: Map<File, File>, bible: ComicBibleState?,
        checkActive: () -> Unit, productionSettings: ComicProductionSettings? = null
    ) = lock.withLock {
        recoverBundleInstallsLocked(projectId)
        val root = projectDir(projectId).canonicalFile.toPath()
        chapters.checkArchive(projectId)
        val primary = archiveChapters(projectId).filter { it.isPrimaryEdition }.mapTo(mutableSetOf()) { it.editionGroupKey() }
        val records = chapters.map { chapter ->
            val file = chapterJsonFile(projectId, chapter.id)
            check(Files.notExists(file.toPath()) && !tasks.containsKey(file)) { "目标漫画已变化，请重新导入" }
            check(!chapter.isPrimaryEdition || primary.add(chapter.editionGroupKey())) { "主稿已变化，请重新导入" }
            file to chapter.asRestoredEdition()
        }
        val destinations = media.keys.map { dest ->
            val canonical = dest.canonicalFile
            require(canonical.toPath().startsWith(root)) { "工程素材目标路径无效" }
            check(Files.notExists(canonical.toPath())) { "工程包素材目标文件已存在：${canonical.name}" }
            canonical
        }
        val bibleFile = if (bible != null) safeChild(projectDir(projectId), "comic_bible.json") else null
        val previousBibleContent = bibleFile?.takeUnless { Files.notExists(it.toPath()) }?.let { existing ->
            require(existing.isFile) { "角色视觉圣经目标路径异常：${existing.name}" }
            existing.readText(Charsets.UTF_8)
        }
        val settingsFile = if (productionSettings != null && loadProductionSettings(projectId) == null) {
            safeChild(projectDir(projectId), "production_settings.json")
        } else null
        val plannedFiles = buildList {
            destinations.forEach { add(it.absolutePath) }
            records.forEach { (file, _) -> add(file.absolutePath) }
        }
        val projectRootCanonical = projectDir(projectId).canonicalFile
        val plannedNewDirs = buildSet {
            val allParents = destinations.mapNotNull { it.parentFile } +
                records.mapNotNull { it.first.parentFile } +
                listOfNotNull(settingsFile?.parentFile, bibleFile?.parentFile)
            for (parent in allParents) {
                var cur: File? = parent.canonicalFile
                while (cur != null && cur != comicsRootDir.canonicalFile && cur.toPath().startsWith(comicsRootDir.canonicalFile.toPath())) {
                    if (Files.notExists(cur.toPath())) add(cur.absolutePath)
                    if (cur == projectRootCanonical) break
                    cur = cur.parentFile
                }
            }
        }.sortedByDescending { it.length }
        val journalDir = bundleImportJournalDir(projectId).also(::ensureDirectory)
        val journalFile = File(journalDir, "${UUID.randomUUID()}.json")
        val journal = EditableBundleInstallJournal(
            projectId = projectId,
            createdPaths = plannedFiles,
            createdDirs = plannedNewDirs,
            bibleFilePath = bibleFile?.absolutePath,
            hadBibleBefore = previousBibleContent != null,
            previousBibleContent = previousBibleContent,
            createdSettingsPath = settingsFile?.absolutePath
        )
        writeFileAtomically(journalFile, json.encodeToString(EditableBundleInstallJournal.serializer(), journal), null)
        // A cancellation/progress callback may re-enter the same root lock and read the library.
        // Such a read must never undo this in-flight install as if the process had died.
        activeBundleJournals.add(journalFile)
        try {
            media.forEach { (destination, staged) ->
                checkActive()
                ensureDirectory(checkNotNull(destination.parentFile))
                publishNewMedia(staged, destination)
            }
            records.forEach { (file, chapter) ->
                checkActive()
                writeChapterLocked(file, chapter)
            }
            if (settingsFile != null && productionSettings != null) {
                checkActive()
                writeFileAtomically(settingsFile, json.encodeToString(ComicProductionSettings.serializer(), productionSettings), null)
            }
            // Last cancellation point: the atomic bible merge commits the installation.
            checkActive()
            if (bible != null) ComicBibleStore(rootFilesDir).mergeImportedBible(bible)
            emitChange(projectId, ComicStoreEvent.Kind.BUNDLE_INSTALLED)
            check(Files.deleteIfExists(journalFile.toPath()) || !journalFile.exists()) {
                "无法清理工程包导入事务日志"
            }
            cleanupEmptyBundleJournalDirLocked(journalDir)
        } catch (error: Throwable) {
            runCatching { rollbackBundleInstallJournalLocked(journalFile, journal, journalDir) }
                .exceptionOrNull()?.let(error::addSuppressed)
            emitChange(projectId, ComicStoreEvent.Kind.BUNDLE_ROLLED_BACK)
            throw error
        } finally {
            activeBundleJournals.remove(journalFile)
        }
    }

    fun trackProjectJob(projectId: String, job: Job) {
        val key = projectDir(projectId).canonicalFile
        lock.withLock { projectJobs.getOrPut(key) { mutableSetOf() }.add(job) }
        job.invokeOnCompletion {
            lock.withLock {
                projectJobs[key]?.let { jobs ->
                    jobs.remove(job)
                    if (jobs.isEmpty()) projectJobs.remove(key, jobs)
                }
            }
        }
    }

    /** Called only after the project deletion commits. Stop late publishers before removing checkpoints. */
    suspend fun detachDeletedProject(projectId: String) {
        val dir = projectDir(projectId).canonicalFile
        val (uiJobs, chapterJobs) = lock.withLock {
            val chapters = tasks.keys.filter { it.parentFile?.parentFile == dir }
            projectJobs[dir].orEmpty().toList() to chapters.mapNotNull { tasks.remove(it)?.job }
        }
        (uiJobs + chapterJobs).distinct().forEach { it.cancel(CancellationException("漫画工程已删除")) }
        // A cancelled batch can persist its final checkpoint in finally. Never join while holding the store lock.
        uiJobs.joinAll()
        lock.withLock {
            emitChange(projectId, ComicStoreEvent.Kind.PROJECT_DETACHED)
            listRecoverableBatches(projectId).forEach { batch ->
                val recycled = safeChild(comicsRootDir, "$TRASH_DIR_NAME/${batch.batchId}/$projectId")
                check(recycled.deleteRecursively()) { "无法清理已删除项目的漫画回收站" }
            }
            val batches = File(rootFilesDir, "comic_batches")
            val suffix = Regex("[0-9a-fA-F-]{36}(?:_[0-9a-fA-F-]{36})?\\.json")
            if (!Files.notExists(batches.toPath())) {
                val files = batches.listFiles() ?: throw IOException("无法扫描漫画断点目录")
                files.filter { it.isFile && it.name.startsWith("${projectId}_") &&
                    suffix.matches(it.name.removePrefix("${projectId}_")) }.forEach { Files.deleteIfExists(it.toPath()) }
            }
            if (!Files.notExists(dir.toPath())) {
                val chapters = dir.listFiles() ?: throw IOException("无法扫描已删除的漫画目录")
                for (chapter in chapters) {
                    if (chapter.isDirectory && !Files.isSymbolicLink(chapter.toPath())) {
                        Files.deleteIfExists(File(chapter, CHAPTER_FILE_NAME).toPath())
                    }
                }
            }
        }
    }

    /** Only sweep the deleted project's own directory. Other projects may still share individual files. */
    fun purgeDeletedMedia(projectId: String, retained: Set<String>) = lock.withLock {
        val safeProject = validateSegment(projectId, "projectId")
        for (parentName in listOf(".adapt_resume", ".candidate_resume", ".bundle_imports")) {
            val parent = safeChild(comicsRootDir, parentName)
            if (Files.notExists(parent.toPath())) continue
            check(parent.isDirectory && !Files.isSymbolicLink(parent.toPath())) { "漫画恢复目录不可用：$parentName" }
            val bucket = safeChild(parent, safeProject)
            // Preserve the repository deletion journal until removal is verified. Never follow
            // stale directory links while deleting one project's private recovery records.
            if (!Files.notExists(bucket.toPath())) {
                Files.walk(bucket.toPath()).use { paths ->
                    paths.sorted(Comparator.reverseOrder()).forEach { Files.deleteIfExists(it) }
                }
            }
        }
        val dir = projectDir(projectId)
        if (Files.notExists(dir.toPath())) return@withLock
        Files.walk(dir.toPath()).use { paths ->
            paths.sorted(Comparator.reverseOrder()).forEach { path ->
                val file = path.toFile()
                if (Files.isSymbolicLink(path)) Files.deleteIfExists(path)
                else if (file.isDirectory) {
                    if (file.list()?.isEmpty() == true) Files.deleteIfExists(path)
                } else if (file.canonicalPath !in retained) Files.deleteIfExists(path)
            }
        }
    }

    fun adaptationResumeFile(projectId: String, chapterId: String): File {
        val safeProj = validateSegment(projectId, "projectId")
        val safeChapter = validateSegment(chapterId, "chapterId")
        return safeChild(comicsRootDir, ".adapt_resume/$safeProj/$safeChapter.json")
    }

    internal fun agentDraftResumeFile(projectId: String, digest: String): File {
        val safeProj = validateSegment(projectId, "projectId")
        require(digest.matches(Regex("[a-f0-9]{64}")))
        return safeChild(comicsRootDir, ".adapt_resume/$safeProj/agent/$digest.json")
    }

    fun candidateResumeDir(projectId: String, chapterId: String, panelId: String): File {
        val safeProj = validateSegment(projectId, "projectId")
        val safeChapter = validateSegment(chapterId, "chapterId")
        val safePanel = validateSegment(panelId, "panelId")
        return safeChild(comicsRootDir, ".candidate_resume/$safeProj/$safeChapter/$safePanel")
    }

    fun renameChapter(
        projectId: String,
        chapterId: String,
        newTitle: String,
        expectedChapter: ComicChapter? = null
    ): ComicChapter? = lock.withLock {
        val trimmedTitle = newTitle.trim()
        require(trimmedTitle.isNotEmpty()) { "newTitle must not be blank" }
        val targetFile = chapterJsonFile(projectId, chapterId)
        val existing = readChapterLocked(targetFile) ?: return@withLock null
        check(expectedChapter == null || (existing.createdAtMs == expectedChapter.createdAtMs &&
            existing.title == expectedChapter.title)) { "标题已修改，请刷新" }
        if (existing.title == trimmedTitle) return@withLock existing
        val updated = existing.copy(
            title = trimmedTitle,
            updatedAtMs = nextUpdatedAtMs(existing.updatedAtMs)
        )
        pushUndoAndWriteLocked(targetFile, existing, updated, "重命名漫画标题")
    }

    fun updatePanel(
        projectId: String,
        chapterId: String,
        panelId: String,
        expectedCreatedAtMs: Long? = null,
        transform: (ComicPanel) -> ComicPanel
    ): ComicChapter? = lock.withLock {
        validateSegment(panelId, "panelId")
        val targetFile = chapterJsonFile(projectId, chapterId)
        val existing = readChapterLocked(targetFile) ?: return@withLock null
        check(expectedCreatedAtMs == null || existing.createdAtMs == expectedCreatedAtMs) { "漫画版本已替换，请重新打开分格" }
        val panelIndex = existing.panels.indexOfFirst { it.id == panelId }
        if (panelIndex < 0) return@withLock null

        val updatedPanels = existing.panels.toMutableList()
        updatedPanels[panelIndex] = transform(updatedPanels[panelIndex])
        if (updatedPanels == existing.panels) return@withLock existing
        val updated = existing.copy(
            panels = updatedPanels,
            updatedAtMs = nextUpdatedAtMs(existing.updatedAtMs)
        )
        pushUndoAndWriteLocked(targetFile, existing, updated, "修改第 ${panelIndex + 1} 格属性")
    }

    private fun ComicPanel.syncSelectedCandidateReview(): ComicPanel {
        if (imagePath.isBlank() || candidates.isEmpty()) return this
        return copy(candidates = candidates.map { candidate ->
            if (candidate.imagePath != imagePath) candidate else candidate.copy(
                qualityScore = qualityScore,
                qualityStatus = qualityStatus,
                summary = recheckResult?.summary.orEmpty().ifBlank { qualityStatus.label }
            )
        })
    }

    /** Apply one inspection to the exact edition that was quoted, or leave every score intact. */
    fun saveQualityReports(expected: ComicChapter, reports: Map<String, ComicPanelQualityReport>): ComicChapter = lock.withLock {
        val file = chapterJsonFile(expected.projectId, expected.id)
        val live = checkNotNull(readChapterLocked(file)) { "质检期间漫画已删除" }
        check(matchesExpectedChapter(live, expected)) { "质检期间漫画已修改，请重新质检" }
        val panels = live.panels.map { panel ->
            val report = reports[panel.id] ?: return@map panel
            panel.copy(qualityScore = report.score, qualityStatus = report.status, recheckResult = report,
                failureReason = if (report.passed) "" else report.summary).syncSelectedCandidateReview()
        }
        if (panels == live.panels) return@withLock live
        pushUndoAndWriteLocked(file, live, live.copy(panels = panels, updatedAtMs = nextUpdatedAtMs(live.updatedAtMs)), "更新分格质检报告")
    }

    fun updatePublicationSettings(
        projectId: String,
        chapterId: String,
        authorName: String,
        includeCoverPage: Boolean,
        expectedChapter: ComicChapter? = null
    ): ComicChapter? = lock.withLock {
        val targetFile = chapterJsonFile(projectId, chapterId)
        val existing = readChapterLocked(targetFile) ?: return@withLock null
        check(expectedChapter == null || matchesExpectedChapter(existing, expectedChapter)) { "漫画已变化，请重新打开出版设置" }
        val author = authorName.trim()
        require(author.length <= 100) { "作者署名最多 100 字" }
        if (existing.authorName == author && existing.includeCoverPage == includeCoverPage) return@withLock existing
        val updated = existing.copy(
            authorName = author,
            includeCoverPage = includeCoverPage,
            updatedAtMs = nextUpdatedAtMs(existing.updatedAtMs)
        )
        pushUndoAndWriteLocked(targetFile, existing, updated, "更新出版设置")
    }

    fun updateReadingDirection(
        projectId: String,
        chapterId: String,
        readingDirection: ComicReadingDirection,
        expectedChapter: ComicChapter? = null
    ): ComicChapter? = lock.withLock {
        val targetFile = chapterJsonFile(projectId, chapterId)
        val existing = readChapterLocked(targetFile) ?: return@withLock null
        check(expectedChapter == null || (matchesExpectedChapter(existing, expectedChapter) &&
            existing.readingDirection == expectedChapter.readingDirection)) {
            "漫画已变化，请刷新后再切换阅读方向"
        }
        if (existing.readingDirection == readingDirection) return@withLock existing
        val updated = existing.copy(
            readingDirection = readingDirection,
            pages = existing.pages.map { it.copy(renderedPagePath = "") },
            updatedAtMs = nextUpdatedAtMs(existing.updatedAtMs)
        )
        pushUndoAndWriteLocked(targetFile, existing, updated, "切换阅读方向", invalidate = true)
    }

    fun updatePanelBubbles(
        projectId: String,
        chapterId: String,
        panelId: String,
        bubbles: List<ComicSpeechBubble>,
        expectedChapter: ComicChapter? = null
    ): ComicChapter? = lock.withLock {
        validateSegment(panelId, "panelId")
        val targetFile = chapterJsonFile(projectId, chapterId)
        val existing = readChapterLocked(targetFile) ?: return@withLock null
        val panelIndex = existing.panels.indexOfFirst { it.id == panelId }
        if (panelIndex < 0) return@withLock null

        check(expectedChapter == null || (existing.createdAtMs == expectedChapter.createdAtMs &&
            expectedChapter.panels.singleOrNull { it.id == panelId }?.bubbles == existing.panels[panelIndex].bubbles)) {
            "气泡已修改，请刷新"
        }
        if (existing.panels[panelIndex].bubbles == bubbles) return@withLock existing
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
        pushUndoAndWriteLocked(targetFile, existing, updated, "编辑第 ${panelIndex + 1} 格对白气泡")
    }

    fun addPanel(
        projectId: String,
        chapterId: String,
        panel: ComicPanel,
        insertAtIndex: Int? = null,
        expectedChapter: ComicChapter? = null
    ): ComicChapter? = lock.withLock {
        validateSegment(panel.id, "panelId")
        val targetFile = chapterJsonFile(projectId, chapterId)
        val existing = readChapterLocked(targetFile) ?: return@withLock null
        check(expectedChapter == null || matchesExpectedChapter(existing, expectedChapter)) { "漫画已变化，请重新插入分格" }
        require(insertAtIndex == null || insertAtIndex in 0..existing.panels.size) { "插入位置越界" }
        require(existing.panels.none { it.id == panel.id }) {
            "Panel id already exists: ${panel.id}"
        }

        val insertIdx = (insertAtIndex ?: existing.panels.size).coerceIn(0, existing.panels.size)
        val updatedPanels = existing.panels.toMutableList()
        updatedPanels.add(insertIdx, panel)

        val updatedPages: List<ComicPage> = when {
            existing.format == ComicFormat.WEBTOON_STRIP -> {
                // Strips follow panel order even when old pages grouped multiple panels.
                updatedPanels.mapIndexed { idx, p ->
                    ComicPage(
                        pageIndex = idx,
                        layoutTemplate = ComicPageLayoutTemplate.STRIP_VERTICAL,
                        panelIds = listOf(p.id),
                        renderedPagePath = ""
                    )
                }
            }

            existing.pages.isEmpty() -> ComicScriptAdapter.autoAssignPages(updatedPanels, existing.format)

            else -> {
                val pagesMutable = existing.pages.sortedBy { it.pageIndex }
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
                                layoutTemplate = if (existing.format == ComicFormat.ILLUSTRATION_PAGE)
                                    ComicPageLayoutTemplate.FULL_PAGE else ComicPageLayoutTemplate.GRID_2X2,
                                marginScale = if (existing.format == ComicFormat.ILLUSTRATION_PAGE) 1.48f else 1f,
                                panelIds = listOf(panel.id),
                                renderedPagePath = ""
                            )
                        )
                    }
                }
                // Inserting into a full page creates another page of the same capacity.
                pagesMutable.flatMap { page ->
                    page.panelIds.chunked(page.layoutTemplate.panelCount).map { ids -> page.copy(panelIds = ids) }
                }.mapIndexed { idx, page ->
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
        pushUndoAndWriteLocked(targetFile, existing, updated, "插入新分格")
    }

    private fun matchesExpectedChapter(live: ComicChapter, expected: ComicChapter): Boolean =
        live.projectId == expected.projectId &&
            live.id == expected.id &&
            live.createdAtMs == expected.createdAtMs &&
            live.contentVersion == expected.contentVersion &&
            live.panels == expected.panels

    fun deletePanel(
        projectId: String,
        chapterId: String,
        panelId: String,
        expectedChapter: ComicChapter? = null
    ): ComicChapter? = lock.withLock {
        validateSegment(panelId, "panelId")
        val targetFile = chapterJsonFile(projectId, chapterId)
        val existing = readChapterLocked(targetFile) ?: if (expectedChapter != null) {
            error("漫画已更新，请重新确认")
        } else {
            return@withLock null
        }
        if (expectedChapter != null) {
            check(matchesExpectedChapter(existing, expectedChapter)) {
                "漫画已更新，请重新确认"
            }
        }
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
        val updated = existing.copy(
            panels = syncedPanels,
            pages = updatedPages,
            updatedAtMs = nextUpdatedAtMs(existing.updatedAtMs)
        )
        pushUndoAndWriteLocked(targetFile, existing, updated, "删除分格")
    }

    fun reorderPanels(
        projectId: String,
        chapterId: String,
        orderedPanelIds: List<String>,
        expectedChapter: ComicChapter? = null
    ): ComicChapter? = lock.withLock {
        val targetFile = chapterJsonFile(projectId, chapterId)
        val existing = readChapterLocked(targetFile) ?: return@withLock null

        check(expectedChapter == null || (existing.createdAtMs == expectedChapter.createdAtMs &&
            existing.panels.map { it.id } == expectedChapter.panels.map { it.id } &&
            existing.pages.map { it.panelIds } == expectedChapter.pages.map { it.panelIds })) { "分格顺序已修改，请刷新" }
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
        pushUndoAndWriteLocked(targetFile, existing, updated, "调整分格顺序")
    }

    fun updatePageLayout(
        projectId: String,
        chapterId: String,
        pageIndex: Int,
        template: ComicPageLayoutTemplate,
        expectedChapter: ComicChapter? = null
    ): ComicChapter? = lock.withLock {
        val targetFile = chapterJsonFile(projectId, chapterId)
        val existing = readChapterLocked(targetFile) ?: return@withLock null
        val targetIdx = existing.pages.indexOfFirst { it.pageIndex == pageIndex }
        if (targetIdx < 0) return@withLock null
        check(expectedChapter == null || (existing.createdAtMs == expectedChapter.createdAtMs &&
            existing.pages[targetIdx].copy(renderedPagePath = "") == expectedChapter.pages.singleOrNull {
                it.pageIndex == pageIndex
            }?.copy(renderedPagePath = ""))) { "页面分格或模板已修改，请刷新" }

        val updatedPages = existing.pages.toMutableList()
        if (existing.pages[targetIdx].layoutTemplate == template) return@withLock existing
        updatedPages[targetIdx] = updatedPages[targetIdx].copy(
            layoutTemplate = template,
            renderedPagePath = ""
        )
        val updated = existing.copy(
            pages = updatedPages,
            updatedAtMs = nextUpdatedAtMs(existing.updatedAtMs)
        )
        pushUndoAndWriteLocked(targetFile, existing, updated, "切换第 ${pageIndex + 1} 页版式")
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
        writeChapterLocked(targetFile, updated, invalidate = true)
    }

    fun applyStoryboardPanel(expected: ComicChapter, draft: ComicPanel): ComicChapter = lock.withLock {
        val live = checkNotNull(loadChapter(expected.projectId, expected.id)) { "漫画已删除" }
        check(matchesExpectedChapter(live, expected) && live.shotLinks == expected.shotLinks && draft.id in live.shotLinks) {
            "分格或关联已变化，请重新核对"
        }
        checkNotNull(updatePanel(live.projectId, live.id, draft.id, live.createdAtMs) { it.mergeEditorDraft(it, draft) })
    }

    fun bindStoryboardShot(expected: ComicChapter, panelId: String, shotId: String?): ComicChapter = lock.withLock {
        val file = chapterJsonFile(expected.projectId, expected.id)
        val live = checkNotNull(readChapterLocked(file)) { "漫画已删除" }
        check(matchesExpectedChapter(live, expected) && live.shotLinks == expected.shotLinks) { "分镜关联已变化，请重新核对" }
        require(live.panels.count { it.id == panelId } == 1)
        val links = live.shotLinks - panelId
        if (shotId != null) require(shotId.isNotBlank() && shotId !in links.values) { "分镜已关联其他格" }
        val bound = live.copy(shotLinks = if (shotId == null) links else links + (panelId to shotId))
        writeFileAtomically(file, json.encodeToString(ComicChapter.serializer(), bound), task = null)
        emitChange(expected.projectId, ComicStoreEvent.Kind.CHAPTER_SAVED, expected.id)
        bound
    }

    /** Reader annotations are independent of image approval, rendered media and edit history. */
    fun updateRepairNote(expected: ComicChapter, panelId: String, note: String?): ComicChapter = lock.withLock {
        val file = chapterJsonFile(expected.projectId, expected.id)
        val live = checkNotNull(readChapterLocked(file)) { "漫画已删除" }
        check(live.createdAtMs == expected.createdAtMs && live.repairNotes[panelId] == expected.repairNotes[panelId] &&
            live.panels.singleOrNull { it.id == panelId }?.let { it in expected.panels } == true) {
            "该分格或批注已变化，请重新打开"
        }
        require(note == null || note.length <= 500) { "批注最多 500 字" }
        val updated = if (note == null) live.repairNotes - panelId else live.repairNotes + (panelId to note.trim())
        if (live.repairNotes == updated) return@withLock live
        writeChapterLocked(file, live.copy(repairNotes = updated))
    }

    fun updateReadingProgress(
        projectId: String,
        chapterId: String,
        lastReadPageIndex: Int,
        bookmarkedPageIndices: List<Int>? = null,
        expectedChapter: ComicChapter? = null,
        panelOffsetPx: Int? = null
    ): ComicChapter? = lock.withLock {
        val targetFile = chapterJsonFile(projectId, chapterId)
        val existing = readChapterLocked(targetFile) ?: return@withLock null

        if (expectedChapter != null && (expectedChapter.createdAtMs != existing.createdAtMs ||
                expectedChapter.format != existing.format ||
                expectedChapter.readingPanelIdsByPosition() != existing.readingPanelIdsByPosition())) {
            return@withLock null
        }
        val pageIndices = existing.readingPanelIdsByPosition().keys
        val sanitizedPageIndex = pageIndices.filter { it <= lastReadPageIndex }.maxOrNull()
            ?: pageIndices.minOrNull() ?: lastReadPageIndex.coerceAtLeast(0)
        val sanitizedBookmarks = if (bookmarkedPageIndices == null) {
            existing.bookmarkedPageIndices
        } else {
            bookmarkedPageIndices
                .filter { idx ->
                    idx >= 0 && (pageIndices.isEmpty() || idx in pageIndices)
                }
                .distinct()
                .sorted()
        }

        val updated = existing.copy(
            lastReadPageIndex = sanitizedPageIndex,
            lastReadPanelOffsetPx = when {
                existing.format != ComicFormat.WEBTOON_STRIP || lastReadPageIndex !in pageIndices -> 0
                panelOffsetPx != null -> panelOffsetPx.coerceAtLeast(0)
                existing.lastReadPageIndex == sanitizedPageIndex -> existing.lastReadPanelOffsetPx
                else -> 0
            },
            bookmarkedPageIndices = sanitizedBookmarks,
            updatedAtMs = nextUpdatedAtMs(existing.updatedAtMs)
        )
        writeChapterLocked(targetFile, updated)
    }

    fun revertPanelRevision(
        projectId: String,
        chapterId: String,
        panelId: String,
        targetImagePath: String,
        expectedChapter: ComicChapter? = null
    ): ComicChapter? = lock.withLock {
        validateSegment(panelId, "panelId")
        val trimmedTarget = targetImagePath.trim()
        require(trimmedTarget.isNotEmpty()) { "targetImagePath must not be blank" }

        val targetFile = chapterJsonFile(projectId, chapterId)
        val existing = readChapterLocked(targetFile) ?: return@withLock null
        check(expectedChapter == null || matchesExpectedChapter(existing, expectedChapter)) { "漫画已变化，请重新选择历史成图" }
        val panelIndex = existing.panels.indexOfFirst { it.id == panelId }
        if (panelIndex < 0) return@withLock null

        val currentPanel = existing.panels[panelIndex]
        val isInHistory = trimmedTarget in currentPanel.historyImagePaths
        val isCurrent = trimmedTarget == currentPanel.imagePath
        if (!isInHistory && !isCurrent) return@withLock null
        if (!ComicExporter.isDecodableImage(File(trimmedTarget))) return@withLock null
        if (isCurrent) return@withLock existing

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
            revision = currentPanel.revision + 1,
            imagePath = trimmedTarget,
            drawnStyle = currentPanel.styleForImage(trimmedTarget),
            replacementRevision = (currentPanel.revision + 1).takeIf { currentPanel.needsRedraw },
            renderedPath = "",
            status = ComicPanelStatus.READY,
            errorMessage = "",
            historyStyles = currentPanel.stylesForHistory(updatedHistory),
            historyImagePaths = updatedHistory, qualityScore = 0, qualityStatus = ComicQualityStatus.NOT_CHECKED,
            repairPrompt = "", originalScore = null, recheckResult = null, failureReason = "",
            usedRemote = null, isPlaceholder = false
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
        pushUndoAndWriteLocked(targetFile, existing, updated, "切换第 ${panelIndex + 1} 格历史版本")
    }

    fun confirmReplacement(expected: ComicChapter, panelId: String): ComicChapter = lock.withLock {
        val file = chapterJsonFile(expected.projectId, expected.id)
        val live = checkNotNull(readChapterLocked(file)) { "漫画已删除" }
        check(matchesExpectedChapter(live, expected)) { "漫画已变化，请重新核对替换图" }
        val panel = live.panels.single { it.id == panelId }
        check(panel.canConfirmReplacement && panel.hasReadableImage()) { "替换图无效，请重新选择" }
        val panels = live.panels.map {
            if (it.id == panelId) it.copy(needsRedraw = false, replacementRevision = null) else it
        }
        pushUndoAndWriteLocked(file, live, live.copy(panels = panels), "确认第 ${panel.panelIndex + 1} 格替换图", invalidate = true)
    }

    fun replacePanelImageFromFile(
        projectId: String,
        chapterId: String,
        panelId: String,
        imageFile: File,
        expectedChapter: ComicChapter? = null
    ): ComicChapter? = lock.withLock {
        val safePanelId = validateSegment(panelId, "panelId")
        val targetFile = chapterJsonFile(projectId, chapterId)
        val existing = readChapterLocked(targetFile) ?: return@withLock null
        check(expectedChapter == null || matchesExpectedChapter(existing, expectedChapter)) {
            "漫画已变化，请重新选择图片"
        }
        val panelIndex = existing.panels.indexOfFirst { it.id == safePanelId }
        if (panelIndex < 0) return@withLock null
        check(imageFile.isFile && !Files.isSymbolicLink(imageFile.toPath()) && ComicExporter.isDecodableImage(imageFile)) {
            "所选图片无法解码或不受支持"
        }
        val ext = ComicExporter.imageExtension(imageFile)
            ?: throw IOException("不支持的图片格式：${imageFile.name}")
        val currentPanel = existing.panels[panelIndex]
        val nextRev = (currentPanel.revision + 1).coerceAtLeast(1)
        val mediaDir = chapterMediaDir(projectId, chapterId)
        val primaryTarget = safeChild(mediaDir, "${safePanelId}_r${nextRev}.$ext")
        val destination = if (primaryTarget.exists()) {
            safeChild(mediaDir, "${safePanelId}_r${nextRev}_${UUID.randomUUID().toString().replace("-", "").take(8)}.$ext")
        } else {
            primaryTarget
        }
        val stagedCopy = File(mediaDir, ".replace_${UUID.randomUUID()}.tmp")
        try {
            imageFile.inputStream().use { input ->
                FileOutputStream(stagedCopy).use { out ->
                    input.copyTo(out)
                    out.flush()
                    out.fd.sync()
                }
            }
            check(stagedCopy.length() == imageFile.length() && ComicExporter.isDecodableImage(stagedCopy)) {
                "复制相册图片失败或文件不完整"
            }
            moveFileAtomically(stagedCopy, destination)
        } finally {
            if (stagedCopy.exists()) stagedCopy.delete()
        }

        val updatedHistory = buildList {
            currentPanel.historyImagePaths.forEach { path ->
                if (path.isNotBlank() && path != destination.absolutePath && path !in this) {
                    add(path)
                }
            }
            if (currentPanel.imagePath.isNotBlank() &&
                currentPanel.imagePath != destination.absolutePath &&
                ComicExporter.isDecodableImage(File(currentPanel.imagePath)) &&
                currentPanel.imagePath !in this
            ) {
                add(currentPanel.imagePath)
            }
        }
        val updatedPanels = existing.panels.toMutableList()
        updatedPanels[panelIndex] = currentPanel.copy(
            revision = nextRev,
            replacementRevision = nextRev.takeIf { currentPanel.needsRedraw },
            imagePath = destination.absolutePath,
            drawnStyle = null,
            renderedPath = "",
            status = ComicPanelStatus.READY,
            errorMessage = "",
            historyStyles = currentPanel.stylesForHistory(updatedHistory),
            historyImagePaths = updatedHistory,
            qualityScore = 0,
            qualityStatus = ComicQualityStatus.NOT_CHECKED,
            repairPrompt = "",
            originalScore = null,
            recheckResult = null,
            failureReason = "",
            usedRemote = null,
            isPlaceholder = false
        )
        val updatedPages = existing.pages.map { page ->
            if (safePanelId in page.panelIds && page.renderedPagePath.isNotEmpty()) {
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
        try {
            pushUndoAndWriteLocked(targetFile, existing, updated, "替换第 ${panelIndex + 1} 格图片")
        } catch (error: Throwable) {
            discardUncommittedMedia(targetFile, listOf(destination))
            throw error
        }
    }

    fun cleanupOldPanelRevisions(
        projectId: String,
        chapterId: String,
        keepLatestCount: Int = 2,
        protectedPaths: Set<String> = emptySet()
    ): Int = lock.withLock {
        require(keepLatestCount >= 0) { "keepLatestCount must be >= 0, got $keepLatestCount" }
        val targetFile = chapterJsonFile(projectId, chapterId)
        val existing = readChapterLocked(targetFile) ?: return@withLock 0

        val mediaDir = safeChild(chapterDir(projectId, chapterId), MEDIA_DIR_NAME)
        if (!mediaDir.isDirectory) return@withLock 0

        val protectedCanonicalPaths = mutableSetOf<String>()
        protectedCanonicalPaths += protectedPaths
        protectedCanonicalPaths += otherChapterPaths(targetFile)
        snapshotMediaPathsLocked(chapterDir(projectId, chapterId)).forEach { protectedCanonicalPaths += it }
        existing.panels.forEach { panel ->
            if (panel.imagePath.isNotBlank()) {
                protectedCanonicalPaths += canonicalPathOrRaw(panel.imagePath)
            }
            if (panel.renderedPath.isNotBlank()) {
                protectedCanonicalPaths += canonicalPathOrRaw(panel.renderedPath)
            }
            if (panel.secondaryImagePath.isNotBlank()) {
                protectedCanonicalPaths += canonicalPathOrRaw(panel.secondaryImagePath)
            }
            panel.candidates.forEach { cand ->
                if (cand.imagePath.isNotBlank()) {
                    protectedCanonicalPaths += canonicalPathOrRaw(cand.imagePath)
                }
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

        for (file in mediaFiles) {
            if (REVISION_FILE_REGEX.matchEntire(file.name) != null) continue
            if (CANDIDATE_FILE_REGEX.matchEntire(file.name) == null) continue
            val canonical = canonicalPathOrRaw(file.path)
            if (canonical in protectedCanonicalPaths) continue
            if (file.delete()) {
                deletedCanonicalPaths += canonical
                deletedCount++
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
                    panel.copy(historyImagePaths = filteredHistory, historyStyles = panel.stylesForHistory(filteredHistory))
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

    private fun otherChapterPaths(targetFile: File): Set<String> =
        allMediaPaths(targetFile.canonicalFile, includeTrash = true) +
            ComicBibleStore(rootFilesDir).allProtectedCanonicalPathsForAllProjects()

    fun allMediaPaths(
        exclude: File? = null,
        includeTrash: Boolean = false,
        excludedProjectId: String? = null
    ): Set<String> = lock.withLock {
        val paths = mutableSetOf<String>()
        val excluded = excludedProjectId?.trim()?.takeIf { it.isNotEmpty() }
        fun directories(parent: File): List<File> = parent.listFiles()?.filter { it.isDirectory }
            ?: if (Files.notExists(parent.toPath())) emptyList() else throw IOException("无法扫描漫画目录：$parent")
        val projects = directories(comicsRootDir).filterNot {
            it.name.startsWith(".") || it.name == excluded
        }.toMutableList()
        if (includeTrash) directories(File(comicsRootDir, TRASH_DIR_NAME)).forEach { batch ->
            projects.addAll(directories(batch).filterNot { it.name == excluded })
        }
        for (project in projects) {
            for (chapter in directories(project)) {
                val file = File(chapter, CHAPTER_FILE_NAME).canonicalFile
                if (file != exclude) {
                    readChapterLocked(file)?.mediaPaths()?.forEach {
                        paths += File(it.removePrefix("file://")).canonicalPath
                    }
                    snapshotMediaPathsLocked(chapter).forEach { paths += it }
                }
            }
        }
        paths
    }

    fun deleteChapter(
        projectId: String,
        chapterId: String,
        protectedPaths: Set<String> = emptySet(),
        expectedChapter: ComicChapter? = null
    ): Boolean = lock.withLock {
        val dir = chapterDir(projectId, chapterId)
        val target = chapterJsonFile(projectId, chapterId).canonicalFile
        if (expectedChapter != null) {
            val existing = readChapterLocked(target)
            check(existing != null && matchesExpectedChapter(existing, expectedChapter)) {
                "漫画版本已变化，请重新确认"
            }
        }
        tasks.remove(target)?.job?.cancel(CancellationException("漫画章节已删除"))
        if (!dir.exists()) return@withLock false
        val keep = protectedPaths + otherChapterPaths(target)
        if (!target.delete()) return@withLock false
        runCatching { adaptationResumeFile(projectId, chapterId).delete() }
        runCatching {
            val safeProj = validateSegment(projectId, "projectId")
            val safeChapter = validateSegment(chapterId, "chapterId")
            safeChild(comicsRootDir, ".candidate_resume/$safeProj/$safeChapter").deleteRecursively()
        }
        Files.walk(dir.toPath()).use { files ->
            files.sorted(Comparator.reverseOrder()).forEach { path ->
                val file = path.toFile()
                if (file.canonicalPath !in keep) file.delete()
            }
        }
        emitChange(projectId, ComicStoreEvent.Kind.CHAPTER_DELETED, chapterId)
        true
    }

    private fun moveDirectoryForTrashOrRestore(source: File, destination: File) {
        ensureDirectory(destination.parentFile ?: throw IOException("目标目录缺少父目录"))
        try {
            Files.move(source.toPath(), destination.toPath(), StandardCopyOption.ATOMIC_MOVE)
            return
        } catch (_: AtomicMoveNotSupportedException) {
            // Fall back to a regular same-volume move below.
        } catch (_: UnsupportedOperationException) {
            // Some Android filesystems do not support ATOMIC_MOVE; use renameTo fallback.
        }
        try {
            Files.move(source.toPath(), destination.toPath())
        } catch (error: IOException) {
            if (!source.renameTo(destination)) throw error
        }
    }

    // Media paths can be shared with other editions, snapshots, the visual bible and the comic library.
    // Only move the chapter record and its private history. The record is the visibility boundary.
    private fun moveChapterRecords(source: File, destination: File) {
        val record = File(destination, CHAPTER_FILE_NAME)
        val history = File(source, "snapshots")
        val movedHistory = File(destination, "snapshots")
        check(!record.exists() && !movedHistory.exists()) { "目标章节或历史已存在，未覆盖" }
        ensureDirectory(destination)
        val hasHistory = history.isDirectory
        if (hasHistory) moveDirectoryForTrashOrRestore(history, movedHistory)
        try {
            Files.move(File(source, CHAPTER_FILE_NAME).toPath(), record.toPath())
        } catch (error: Exception) {
            if (hasHistory) moveDirectoryForTrashOrRestore(movedHistory, history)
            throw error
        }
    }

    /** 逐项校验版本，原地保留所有素材，包括尚在被其他工程使用的文件。 */
    fun deleteChaptersRecoverably(
        projectId: String,
        chapterIds: List<String>,
        protectedPaths: Set<String> = emptySet(),
        expectedChapters: Map<String, ComicChapter>? = null
    ): ComicBatchDeleteResult = lock.withLock {
        val uniqueIds = chapterIds.distinct()
        val safeProject = runCatching { validateSegment(projectId, "projectId") }.getOrNull()
            ?: return@withLock ComicBatchDeleteResult(
                requested = uniqueIds.size,
                failures = uniqueIds.map { ComicBatchDeleteFailure(it, "", "项目 ID 非法") }
            )
        val batchId = "del_${System.currentTimeMillis()}_${UUID.randomUUID().toString().replace("-", "").take(6)}"
        val failures = mutableListOf<ComicBatchDeleteFailure>()
        val succeeded = mutableListOf<String>()
        for (rawChapterId in uniqueIds) {
            val safeChapterId = runCatching { validateSegment(rawChapterId, "chapterId") }.getOrNull()
            if (safeChapterId == null) {
                failures += ComicBatchDeleteFailure(rawChapterId, "", "章节 ID 非法")
                continue
            }
            val dir = chapterDir(projectId, safeChapterId)
            val targetFile = chapterJsonFile(projectId, safeChapterId).canonicalFile
            val existing = runCatching { readChapterLocked(targetFile) }.getOrNull()
            if (!dir.isDirectory || existing == null) {
                failures += ComicBatchDeleteFailure(safeChapterId, "", "章节不存在或无法读取")
                continue
            }
            val expected = expectedChapters?.get(rawChapterId) ?: expectedChapters?.get(safeChapterId)
            if (expectedChapters != null && (expected == null || !matchesExpectedChapter(existing, expected))) {
                failures += ComicBatchDeleteFailure(safeChapterId, existing.title, "章节版本已变化，请刷新后重试")
                continue
            }
            val trashRoot = safeChild(comicsRootDir, "$TRASH_DIR_NAME/$batchId")
            val trashProjectDir = safeChild(trashRoot, safeProject)
            val destination = safeChild(trashProjectDir, safeChapterId)
            try {
                if (destination.exists()) {
                    failures += ComicBatchDeleteFailure(safeChapterId, existing.title, "回收站目标已存在")
                    continue
                }
                ensureDirectory(trashProjectDir)
                check(targetFile.path !in protectedPaths) { "章节记录正在被其他项目使用" }
                moveChapterRecords(dir, destination)
                tasks.remove(targetFile)?.job?.cancel(CancellationException("漫画章节已删除"))
                succeeded += safeChapterId
                synchronized(summaryCache) { summaryCache.remove(projectId to safeChapterId) }
            } catch (error: Exception) {
                failures += ComicBatchDeleteFailure(safeChapterId, existing.title, error.message ?: "移入回收站失败")
            }
        }
        val result = ComicBatchDeleteResult(
            requested = uniqueIds.size,
            succeededIds = succeeded,
            failures = failures,
            trashBatchId = if (succeeded.isEmpty()) "" else batchId
        )
        if (succeeded.isNotEmpty()) emitChange(projectId, ComicStoreEvent.Kind.CHAPTER_DELETED)
        result
    }

    /** 恢复已删除的记录，保留删除期间用户新指定的主稿。 */
    fun restoreDeletedChapters(projectId: String, batchId: String): ComicBatchRestoreResult = lock.withLock {
        val safeProject = runCatching { validateSegment(projectId, "projectId") }.getOrNull()
        val safeBatch = runCatching { validateSegment(batchId, "batchId") }.getOrNull()
        if (safeProject == null || safeBatch == null) {
            return@withLock ComicBatchRestoreResult(
                batchId = batchId,
                failures = listOf(ComicBatchDeleteFailure("", "", "回收批次无效"))
            )
        }
        val trashProjectDir = safeChild(safeChild(safeChild(comicsRootDir, TRASH_DIR_NAME), safeBatch), safeProject)
        if (!trashProjectDir.isDirectory) {
            return@withLock ComicBatchRestoreResult(
                batchId = batchId,
                failures = listOf(ComicBatchDeleteFailure("", "", "回收批次不存在或已恢复"))
            )
        }
        val restored = mutableListOf<String>()
        val failures = mutableListOf<ComicBatchDeleteFailure>()
        ensureDirectory(projectDir(projectId))
        val children = trashProjectDir.listFiles()?.filter { File(it, CHAPTER_FILE_NAME).isFile }?.sortedBy { it.name }.orEmpty()
        val primarySlots = listChapters(projectId).filter { it.isPrimaryEdition }.mapTo(mutableSetOf()) { it.editionGroupKey() }
        for (child in children) {
            val safeChapterId = runCatching { validateSegment(child.name, "chapterId") }.getOrNull()
            if (safeChapterId == null) {
                failures += ComicBatchDeleteFailure(child.name, "", "回收目录名称非法")
                continue
            }
            val destination = chapterDir(projectId, safeChapterId)
            if (File(destination, CHAPTER_FILE_NAME).exists()) {
                failures += ComicBatchDeleteFailure(safeChapterId, "", "目标章节已存在，未覆盖")
                continue
            }
            val record = File(child, CHAPTER_FILE_NAME)
            val chapter = runCatching { readChapterLocked(record) }.getOrNull()
            try {
                checkNotNull(chapter) { "回收站章节损坏" }
                val slot = chapter.editionGroupKey()
                val restoredChapter = chapter.asRestoredEdition().copy(isPrimaryEdition = chapter.isPrimaryEdition && slot !in primarySlots)
                writeFileAtomically(record, json.encodeToString(ComicChapter.serializer(), restoredChapter), null)
                // Older recycle batches stored the entire directory, including its media.
                if (child.list().orEmpty().any { it != CHAPTER_FILE_NAME && it != "snapshots" }) {
                    check(!destination.exists()) { "目标目录已存在，未覆盖" }
                    moveDirectoryForTrashOrRestore(child, destination)
                } else moveChapterRecords(child, destination)
                if (restoredChapter.isPrimaryEdition) primarySlots += slot
                child.delete()
                restored += safeChapterId
                synchronized(summaryCache) { summaryCache.remove(projectId to safeChapterId) }
            } catch (error: Exception) {
                failures += ComicBatchDeleteFailure(safeChapterId, chapter?.title.orEmpty(), error.message ?: "恢复章节失败")
            }
        }
        runCatching {
            if (trashProjectDir.list()?.isEmpty() == true) trashProjectDir.delete()
            val batchDir = trashProjectDir.parentFile
            if (batchDir?.list()?.isEmpty() == true) batchDir.delete()
            val trashRoot = File(comicsRootDir, TRASH_DIR_NAME)
            if (trashRoot.list()?.isEmpty() == true) trashRoot.delete()
        }
        if (restored.isNotEmpty()) emitChange(projectId, ComicStoreEvent.Kind.CHAPTER_RESTORED)
        return ComicBatchRestoreResult(batchId = batchId, restoredIds = restored, failures = failures)
    }

    /** 列出当前项目在回收站中的可恢复删除批次（按批次时间倒序）。 */
    fun listRecoverableBatches(projectId: String): List<ComicTrashBatchInfo> = lock.withLock {
        val safeProject = runCatching { validateSegment(projectId, "projectId") }.getOrNull() ?: return@withLock emptyList()
        val trashRoot = File(comicsRootDir, TRASH_DIR_NAME)
        if (!trashRoot.isDirectory) return@withLock emptyList()
        trashRoot.listFiles()
            ?.asSequence()
            ?.filter { it.isDirectory }
            ?.mapNotNull { batchDir ->
                val safeBatch = runCatching { validateSegment(batchDir.name, "batchId") }.getOrNull() ?: return@mapNotNull null
                val projectTrash = File(batchDir, safeProject)
                if (!projectTrash.isDirectory) return@mapNotNull null
                val chapters = projectTrash.listFiles()
                    ?.asSequence()
                    ?.filter { File(it, CHAPTER_FILE_NAME).isFile && SAFE_SEGMENT_REGEX.matches(it.name) }
                    ?.map { it.name }
                    ?.sorted()
                    ?.toList()
                    .orEmpty()
                if (chapters.isEmpty()) null else ComicTrashBatchInfo(
                    batchId = safeBatch,
                    projectId = safeProject,
                    chapterIds = chapters,
                    createdAtMs = batchDir.lastModified()
                )
            }
            ?.sortedWith(
                compareByDescending<ComicTrashBatchInfo> { it.createdAtMs }
                    .thenByDescending { it.batchId }
            )
            ?.toList()
            .orEmpty()
    }

    /** 永久清理某批回收站中当前项目的章节副本，不触碰共享媒体与项目其他批次。 */
    fun purgeTrashBatch(projectId: String, batchId: String): Boolean = lock.withLock {
        val safeProject = runCatching { validateSegment(projectId, "projectId") }.getOrNull() ?: return@withLock false
        val safeBatch = runCatching { validateSegment(batchId, "batchId") }.getOrNull() ?: return@withLock false
        val trashRoot = File(comicsRootDir, TRASH_DIR_NAME)
        if (!trashRoot.isDirectory || Files.isSymbolicLink(trashRoot.toPath())) return@withLock false
        val batchDir = runCatching { safeChild(trashRoot, safeBatch) }.getOrNull() ?: return@withLock false
        if (!batchDir.isDirectory || Files.isSymbolicLink(batchDir.toPath())) return@withLock false
        val projectTrash = runCatching { safeChild(batchDir, safeProject) }.getOrNull() ?: return@withLock false
        if (!projectTrash.isDirectory || Files.isSymbolicLink(projectTrash.toPath())) return@withLock false
        if (!deleteTreeNoFollow(projectTrash)) return@withLock false
        cleanupEmptyTrashParents(batchDir, trashRoot)
        true
    }

    /** 永久清空当前项目在回收站中的全部批次副本，返回清理的批次数。 */
    fun emptyTrash(projectId: String): Int = lock.withLock {
        val safeProject = runCatching { validateSegment(projectId, "projectId") }.getOrNull() ?: return@withLock 0
        val trashRoot = File(comicsRootDir, TRASH_DIR_NAME)
        if (!trashRoot.isDirectory || Files.isSymbolicLink(trashRoot.toPath())) return@withLock 0
        val batchDirs = trashRoot.listFiles()
            ?.filter { it.isDirectory && !Files.isSymbolicLink(it.toPath()) }
            .orEmpty()
        var purgedBatches = 0
        for (batchDir in batchDirs) {
            val projectTrash = runCatching { safeChild(batchDir, safeProject) }.getOrNull() ?: continue
            if (!projectTrash.isDirectory || Files.isSymbolicLink(projectTrash.toPath())) continue
            if (deleteTreeNoFollow(projectTrash)) purgedBatches++
        }
        batchDirs.forEach { batchDir ->
            if (batchDir.list()?.isEmpty() == true) runCatching { batchDir.delete() }
        }
        if (trashRoot.list()?.isEmpty() == true) runCatching { trashRoot.delete() }
        purgedBatches
    }

    private fun deleteTreeNoFollow(root: File): Boolean = runCatching {
        val stream = Files.walk(root.toPath())
        try {
            stream.sorted(compareByDescending<java.nio.file.Path> { it.nameCount })
                .forEach { Files.deleteIfExists(it) }
        } finally {
            stream.close()
        }
        true
    }.getOrDefault(false)

    private fun cleanupEmptyTrashParents(batchDir: File, trashRoot: File) {
        runCatching {
            if (batchDir.list()?.isEmpty() == true) batchDir.delete()
            if (trashRoot.list()?.isEmpty() == true) trashRoot.delete()
        }
    }

    /** Each editable branch owns its files so recycling either edition cannot break the other. */
    fun branchEdition(expected: ComicChapter): ComicChapter = lock.withLock {
        val source = checkNotNull(readChapterLocked(chapterJsonFile(expected.projectId, expected.id))) { "原稿已删除" }
        check(matchesExpectedChapter(source, expected)) { "原稿有变化，请刷新后再创建分支" }
        val id = "branch_${UUID.randomUUID()}"
        val destination = chapterDir(source.projectId, id)
        check(Files.notExists(destination.toPath()))
        val media = chapterMediaDir(source.projectId, id)
        val copies = mutableMapOf<String, String>()
        fun duplicate(path: String): String {
            if (path.isBlank()) return ""
            return copies.getOrPut(path) {
                val file = File(path.removePrefix("file://"))
                check(file.isFile) { "原稿素材缺失：${file.name}" }
                val ext = file.extension.lowercase().takeIf { it in setOf("png", "jpeg", "jpg", "webp") } ?: "png"
                file.copyTo(File(media, "source_${copies.size}.$ext")).absolutePath
            }
        }
        try {
            val now = System.currentTimeMillis()
            val branch = source.copy(id = id, groupId = source.groupId.ifBlank { source.id },
                isPrimaryEdition = false, editionLabel = "分支稿", createdAtMs = now, updatedAtMs = now,
                contentVersion = 0, lastReadPageIndex = 0, lastReadPanelOffsetPx = 0, bookmarkedPageIndices = emptyList(),
                panels = source.panels.map { panel -> panel.copy(imagePath = duplicate(panel.imagePath), renderedPath = "",
                    historyImagePaths = panel.historyImagePaths.map(::duplicate),
                    candidates = panel.candidates.map { it.copy(imagePath = duplicate(it.imagePath)) }) },
                pages = source.pages.map { it.copy(renderedPagePath = "") }, exportedVersion = null,
                exportedStripPaths = emptyList(), exportedCoverPath = "", exportedPdfPath = "", exportedCbzPath = "", exportOptionsKey = "")
            writeChapterLocked(chapterJsonFile(source.projectId, id), branch)
        } catch (error: Exception) {
            destination.deleteRecursively()
            throw error
        }
    }

    @kotlinx.serialization.Serializable
    private data class PrimaryElectionIntent(
        val groupKey: String,
        val primaryChapterId: String
    )

    private fun primaryIntentFile(projectId: String, groupKey: String): File {
        val digest = java.security.MessageDigest.getInstance("SHA-256")
            .digest(groupKey.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
            .take(16)
        return safeChild(projectDir(projectId), ".primary_$digest.json")
    }

    /** All peers come from one strict scan under the root lock. Never elect from a partial listing. */
    private fun applyPrimarySelectionLocked(group: List<ComicChapter>, target: ComicChapter): Pair<Int, ComicChapter> {
        fun setPrimary(chapter: ComicChapter, primary: Boolean) = writeChapterLocked(
            chapterJsonFile(chapter.projectId, chapter.id),
            chapter.copy(isPrimaryEdition = primary, updatedAtMs = nextUpdatedAtMs(chapter.updatedAtMs))
        )
        val peers = group.filter { it.id != target.id && it.isPrimaryEdition }
        peers.forEach { setPrimary(it, false) }
        return if (target.isPrimaryEdition) peers.size to target
            else (peers.size + 1) to setPrimary(target, true)
    }

    private fun electPrimaryLocked(group: List<ComicChapter>, target: ComicChapter): Pair<Int, ComicChapter> {
        if (target.isPrimaryEdition && group.none { it.id != target.id && it.isPrimaryEdition }) return 0 to target
        val intent = PrimaryElectionIntent(target.editionGroupKey(), target.id)
        val file = primaryIntentFile(target.projectId, intent.groupKey)
        writeFileAtomically(file, json.encodeToString(PrimaryElectionIntent.serializer(), intent), task = null)
        val result = applyPrimarySelectionLocked(group, target)
        Files.deleteIfExists(file.toPath())
        return result
    }

    private fun reconcilePrimaryIntentsLocked(projectId: String) {
        val dir = projectDir(projectId)
        if (Files.notExists(dir.toPath())) return
        val intents = dir.listFiles { f -> f.name.startsWith(".primary_") && f.name.endsWith(".json") }
            ?: throw IOException("无法读取漫画目录：$projectId")
        if (intents.isEmpty()) return
        val groups = scanChapterFilesLocked(projectId) { _, error -> throw error }.groupBy { it.editionGroupKey() }
        for (intentFile in intents) {
            val intent = try {
                json.decodeFromString(PrimaryElectionIntent.serializer(), intentFile.readText(Charsets.UTF_8)).also {
                    require(it.primaryChapterId.isNotBlank() && primaryIntentFile(projectId, it.groupKey) == intentFile)
                }
            } catch (err: IllegalArgumentException) {
                throw IOException("主稿切换日志损坏，已保留：${intentFile.name}", err)
            }
            val group = groups[intent.groupKey].orEmpty()
            // Only a strictly absent target can fall back to a surviving edition in the same slot.
            val target = group.firstOrNull { it.id == intent.primaryChapterId }
                ?: group.firstOrNull { it.isPrimaryEdition } ?: group.firstOrNull()
            if (target != null) applyPrimarySelectionLocked(group, target)
            Files.deleteIfExists(intentFile.toPath())
        }
    }

    /** 指定同一版本组内唯一主稿；其余同组版本自动取消主稿标记。 */
    fun setPrimaryEdition(
        projectId: String,
        chapterId: String,
        expectedChapter: ComicChapter? = null
    ): ComicChapter? = lock.withLock {
        validateSegment(chapterId, "chapterId")
        val all = archiveChapters(projectId)
        val existing = all.firstOrNull { it.id == chapterId } ?: return@withLock null
        check(expectedChapter == null || matchesExpectedChapter(existing, expectedChapter)) {
            "漫画版本已变化，请刷新后重试"
        }
        val groupKey = existing.editionGroupKey()
        electPrimaryLocked(all.filter { it.editionGroupKey() == groupKey }, existing).second
    }

    /** 修改版本展示名（如「原版」「重制版」「导演剪辑版」）。 */
    fun updateEditionLabel(
        projectId: String,
        chapterId: String,
        editionLabel: String,
        expectedChapter: ComicChapter? = null
    ): ComicChapter? = lock.withLock {
        val targetFile = chapterJsonFile(projectId, chapterId)
        val existing = readChapterLocked(targetFile) ?: return@withLock null
        check(expectedChapter == null || matchesExpectedChapter(existing, expectedChapter)) {
            "漫画版本已变化，请刷新后重试"
        }
        val normalized = editionLabel.trim().take(40)
        if (normalized == existing.editionLabel) return@withLock existing
        pushUndoAndWriteLocked(
            targetFile,
            existing,
            existing.copy(editionLabel = normalized, updatedAtMs = nextUpdatedAtMs(existing.updatedAtMs)),
            "修改版本名称"
        )
    }

    /** 整理全书每个版本组，确保唯一主稿；返回实际改动的章节数。 */
    fun normalizePrimaryEditions(projectId: String, preferredChapterId: String? = null): Int = lock.withLock {
        val all = archiveChapters(projectId)
        if (all.isEmpty()) return@withLock 0
        var changedCount = 0
        all.groupBy { it.editionGroupKey() }.values.forEach { rawGroup ->
            val group = rawGroup.sortedWith(comicReadingOrder)
            val existingPrimary = group.filter { it.isPrimaryEdition }
            val target = preferredChapterId?.let { id -> group.firstOrNull { it.id == id } }
                ?: existingPrimary.minWithOrNull(comicReadingOrder)
                ?: group.first()
            changedCount += electPrimaryLocked(group, target).first
        }
        changedCount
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

    fun currentPreviewPath(chapter: ComicChapter): String? {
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

    // A restored ID must not revive a queued approval for a deleted edition, even if the
    // backup has exactly the same version. The artwork and its publication version are intact.
    private fun ComicChapter.asRestoredEdition(): ComicChapter {
        check(createdAtMs < Long.MAX_VALUE) { "漫画版本时间无效" }
        val created = maxOf(System.currentTimeMillis(), createdAtMs + 1)
        return copy(createdAtMs = created, updatedAtMs = maxOf(updatedAtMs, created), lastProductionBatchId = "")
    }

    private fun canonicalPathOrRaw(path: String): String =
        runCatching { File(path.removePrefix("file://")).canonicalPath }.getOrElse { path }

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
        file.parentFile?.let { recoverPendingTxIfAnyLocked(it) }
        if (Files.notExists(file.toPath())) return null
        return try {
            json.decodeFromString(ComicChapter.serializer(), file.readText(Charsets.UTF_8)).also { chapter ->
                require(chapter.id == file.parentFile?.name && chapter.projectId == file.parentFile?.parentFile?.name) {
                    "漫画章节与存储目录不匹配"
                }
            }
        } catch (error: IllegalArgumentException) {
            throw IOException("漫画章节损坏：${file.path}", error)
        }
    }

    private fun prepareChapterWriteLocked(
        targetFile: File,
        chapter: ComicChapter,
        invalidate: Boolean = false,
        publishing: Boolean = false,
        task: Task? = null
    ): ComicChapter {
        val prior = readChapterLocked(targetFile)
        val overflow = chapter.pages.any { it.panelIds.size > it.layoutTemplate.panelCount }
        val pages = if (!overflow) chapter.pages else chapter.pages.sortedBy { it.pageIndex }.flatMap { page ->
            page.panelIds.chunked(page.layoutTemplate.panelCount).map { page.copy(panelIds = it) }
        }.mapIndexed { index, page -> page.copy(pageIndex = index) }
        fun ComicChapter.content() = copy(
            panels = panels.map { it.copy(historyImagePaths = emptyList(), historyStyles = emptyList(), failureReason = "", repairPrompt = "",
                originalScore = null, recheckResult = null, renderedPath = "") },
            pages = this.pages.map { it.copy(renderedPagePath = "") }, exportedStripPaths = emptyList(), exportOptionsKey = "",
            exportedPdfPath = "", exportedCbzPath = "", exportedCoverPath = "", createdAtMs = 0, updatedAtMs = 0, exportedVersion = null,
            lastReadPageIndex = 0, lastReadPanelOffsetPx = 0, bookmarkedPageIndices = emptyList(),
            repairNotes = emptyMap(), shotLinks = emptyMap(), contentVersion = 0, lastProductionBatchId = "")
        val changed = invalidate || overflow || (!publishing && prior != null && prior.content() != chapter.content())
        val version = (prior?.contentVersion ?: chapter.contentVersion) + if (changed) 1 else 0
        val basePanels = if (overflow) syncPanelIndices(chapter.panels, pages) else chapter.panels
        val priorPanelsById = prior?.panels?.associateBy { it.id }.orEmpty()
        fun canKeepPanelRender(panel: ComicPanel): Boolean {
            if (invalidate || overflow || prior == null) return false
            val before = priorPanelsById[panel.id] ?: return false
            return before.copy(renderedPath = "") == panel.copy(renderedPath = "")
        }
        var saved = if (changed || chapter.panels.isEmpty()) chapter.copy(
            panels = basePanels.map { panel ->
                if (canKeepPanelRender(panel)) panel else panel.copy(renderedPath = "")
            },
            pages = if (chapter.panels.isEmpty()) emptyList() else pages.map { it.copy(renderedPagePath = "") },
            exportedStripPaths = emptyList(), exportedPdfPath = "", exportedCbzPath = "", exportedCoverPath = "", exportedVersion = null,
            contentVersion = version, exportOptionsKey = ""
        ) else chapter.copy(contentVersion = version)
        if (prior != null && changed) {
            fun ComicChapter.dialogue() = panels.sortedBy { it.panelIndex }.flatMap { panel ->
                panel.bubbles.map { Triple(it.type, it.speaker, it.text) }
            }
            if (prior.fidelityReport == chapter.fidelityReport && prior.dialogue() != chapter.dialogue()) {
                saved = saved.copy(fidelityReport = null)
            }
            saved = saved.withReadingProgressFrom(prior)
        } else if (prior != null) {
            // A stale export or metadata-only save cannot undo an explicit association.
            saved = saved.copy(shotLinks = prior.shotLinks)
        }
        // Keep an automatic snapshot tied to the selected artwork, including candidate swaps and undo.
        val snapshot = saved.endSnapshot
        if (changed && snapshot != null && !snapshot.manuallyEdited && snapshot.anchorPanelId.isNotBlank()) {
            val tail = saved.panels.maxByOrNull { it.panelIndex }
            val updated = when {
                tail == null || tail.id != snapshot.anchorPanelId || tail.needsRedraw || !tail.isUsable() -> null
                tail.imagePath == snapshot.anchorImagePath -> snapshot
                else -> snapshot.copy(anchorImagePath = tail.imagePath, updatedAtMs = saved.updatedAtMs)
            }
            saved = saved.copy(endSnapshot = updated)
        }
        return saved.copy(lastProductionBatchId = task?.batch?.batchId
            ?: if (changed) "" else prior?.lastProductionBatchId.orEmpty())
    }

    private fun writeChapterLocked(
        targetFile: File,
        chapter: ComicChapter,
        invalidate: Boolean = false,
        publishing: Boolean = false,
        task: Task? = null
    ): ComicChapter {
        val saved = prepareChapterWriteLocked(targetFile, chapter, invalidate, publishing, task)
        writeFileAtomically(targetFile, json.encodeToString(ComicChapter.serializer(), saved), task)
        task?.batch?.saved(saved)
        emitChange(saved.projectId, ComicStoreEvent.Kind.CHAPTER_SAVED, saved.id)
        return saved
    }

    private fun writeFileAtomically(target: File, content: String, task: Task?) {
        com.huangguo.drama.media.writeFileAtomically(
            target,
            replace = replaceRecord,
            withCommit = { commit ->
                if (task != null) checkOwner(task)
                commit()
            }
        ) { it.write(content.toByteArray(Charsets.UTF_8)) }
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

    /**
     * 将第 [panelId] 格一分为二（均分气泡到新格，并插入紧接在后的 PENDING 格），自动更新分格索引与页码。
     */
    fun splitPanel(
        projectId: String,
        chapterId: String,
        panelId: String,
        expectedChapter: ComicChapter? = null
    ): ComicChapter? = lock.withLock {
        val safePanelId = validateSegment(panelId, "panelId")
        val targetFile = chapterJsonFile(projectId, chapterId)
        val existing = readChapterLocked(targetFile) ?: return@withLock null
        check(expectedChapter == null || matchesExpectedChapter(existing, expectedChapter)) {
            "漫画分镜已变化，请刷新后再拆格"
        }
        val ordered = existing.panels.sortedBy { it.panelIndex }
        val targetIdx = ordered.indexOfFirst { it.id == safePanelId }
        if (targetIdx < 0) return@withLock null
        val target = ordered[targetIdx]

        val splitAt = (target.bubbles.size + 1) / 2
        val firstBubbles = target.bubbles.take(splitAt)
        val secondBubbles = target.bubbles.drop(splitAt)

        val secondId = "${safePanelId}_s${UUID.randomUUID().toString().replace("-", "").take(6)}"
        val sharedRange = target.sourceRange?.copy(matchedText = false)
        val firstUpdated = target.copy(bubbles = firstBubbles, renderedPath = "", sourceRange = sharedRange)
        val secondPanel = ComicPanel(
            id = secondId,
            sourceRange = sharedRange,
            panelIndex = target.panelIndex + 1,
            pageIndex = target.pageIndex,
            aspect = target.aspect,
            visualPrompt = target.visualPrompt,
            safeZoneHint = target.safeZoneHint,
            cameraAngle = target.cameraAngle,
            characterNames = target.characterNames,
            sceneName = target.sceneName,
            bubbles = secondBubbles.mapIndexed { idx, b -> b.copy(id = "${secondId}_b${idx + 1}") },
            status = ComicPanelStatus.PENDING,
            seed = target.seed
        )
        val rawPanels = ordered.toMutableList().apply {
            set(targetIdx, firstUpdated)
            add(targetIdx + 1, secondPanel)
        }
        val existingPages = existing.pages.sortedBy { it.pageIndex }
        val updatedPages: List<ComicPage> = if (existingPages.isEmpty()) {
            ComicScriptAdapter.autoAssignPages(rawPanels, existing.format)
        } else {
            val pagesMutable = existingPages.map { it.copy(renderedPagePath = "") }.toMutableList()
            val targetPageIdx = pagesMutable.indexOfFirst { safePanelId in it.panelIds }
            if (targetPageIdx < 0) {
                ComicScriptAdapter.autoAssignPages(rawPanels, existing.format)
            } else {
                val page = pagesMutable[targetPageIdx]
                val targetPos = page.panelIds.indexOf(safePanelId)
                if (existing.format == ComicFormat.WEBTOON_STRIP && page.panelIds.size == 1) {
                    pagesMutable.add(
                        targetPageIdx + 1,
                        page.copy(panelIds = listOf(secondId), renderedPagePath = "")
                    )
                } else {
                    val ids = page.panelIds.toMutableList()
                    ids.add(targetPos + 1, secondId)
                    // Spill the last slot, never the newly inserted panel ahead of its neighbours.
                    val capacity = page.layoutTemplate.panelCount
                    pagesMutable[targetPageIdx] = page.copy(panelIds = ids.take(capacity), renderedPagePath = "")
                    if (ids.size > capacity) pagesMutable.add(targetPageIdx + 1,
                        page.copy(panelIds = ids.drop(capacity), renderedPagePath = "", isDoubleSpread = false))
                }
                pagesMutable.mapIndexed { idx, p -> p.copy(pageIndex = idx) }
            }
        }
        val synced = syncPanelIndices(rawPanels, updatedPages)
        val updated = existing.copy(
            panels = synced,
            pages = updatedPages,
            updatedAtMs = nextUpdatedAtMs(existing.updatedAtMs)
        )
        pushUndoAndWriteLocked(targetFile, existing, updated, "拆分第 ${targetIdx + 1} 格")
    }

    /**
     * 合并相邻两格（[firstPanelId] 与紧随其后的 [secondPanelId]），合并画面提示词与对白气泡并重排索引。
     */
    fun mergeAdjacentPanels(
        projectId: String,
        chapterId: String,
        firstPanelId: String,
        secondPanelId: String,
        expectedChapter: ComicChapter? = null
    ): ComicChapter? = lock.withLock {
        val safeFirst = validateSegment(firstPanelId, "firstPanelId")
        val safeSecond = validateSegment(secondPanelId, "secondPanelId")
        require(safeFirst != safeSecond) { "不能合并同一分格" }
        val targetFile = chapterJsonFile(projectId, chapterId)
        val existing = readChapterLocked(targetFile) ?: return@withLock null
        check(expectedChapter == null || matchesExpectedChapter(existing, expectedChapter)) {
            "漫画分镜已变化，请刷新后再合并"
        }
        val ordered = existing.panels.sortedBy { it.panelIndex }
        val firstIdx = ordered.indexOfFirst { it.id == safeFirst }
        val secondIdx = ordered.indexOfFirst { it.id == safeSecond }
        if (firstIdx < 0 || secondIdx != firstIdx + 1) return@withLock null
        val first = ordered[firstIdx]
        val second = ordered[secondIdx]

        val combinedPrompt = listOf(first.visualPrompt.trim(), second.visualPrompt.trim())
            .filter { it.isNotEmpty() }
            .distinct()
            .joinToString("；")
        val combinedBubbles = (first.bubbles + second.bubbles).mapIndexed { idx, b ->
            b.copy(id = "${first.id}_m${idx + 1}")
        }
        val mergedHistory = (first.historyImagePaths + listOfNotNull(
            second.imagePath.takeIf { it.isNotBlank() }
        ) + second.historyImagePaths).distinct()

        val mergedPanel = first.copy(
            sourceRange = ComicSourceMap.mergeRanges(first.sourceRange, second.sourceRange),
            visualPrompt = combinedPrompt,
            characterNames = (first.characterNames + second.characterNames).map { it.trim() }.filter { it.isNotEmpty() }.distinct(),
            bubbles = combinedBubbles,
            historyStyles = first.stylesForHistory(mergedHistory, second::styleForImage),
            historyImagePaths = mergedHistory,
            renderedPath = "",
            needsRedraw = first.needsRedraw || second.needsRedraw
        ).let { merged ->
            if (merged.visualPrompt != first.visualPrompt || merged.characterNames != first.characterNames) {
                merged.invalidateDrawing()
            } else merged
        }
        val rawPanels = ordered.toMutableList().apply {
            set(firstIdx, mergedPanel)
            removeAt(secondIdx)
        }
        val existingPages = existing.pages.sortedBy { it.pageIndex }
        val updatedPages: List<ComicPage> = if (existingPages.isEmpty()) {
            ComicScriptAdapter.autoAssignPages(rawPanels, existing.format)
        } else if (existingPages.none { safeFirst in it.panelIds }) {
            ComicScriptAdapter.autoAssignPages(rawPanels, existing.format)
        } else {
            existingPages
                .map { it.copy(renderedPagePath = "") }
                .mapNotNull { page ->
                    if (safeSecond !in page.panelIds) page
                    else {
                        val ids = page.panelIds.filterNot { it == safeSecond }
                        if (ids.isEmpty()) null else page.copy(panelIds = ids, renderedPagePath = "")
                    }
                }
                .mapIndexed { idx, p -> p.copy(pageIndex = idx) }
        }
        val synced = syncPanelIndices(rawPanels, updatedPages)
        val updated = existing.copy(
            panels = synced,
            pages = updatedPages,
            updatedAtMs = nextUpdatedAtMs(existing.updatedAtMs)
        )
        pushUndoAndWriteLocked(targetFile, existing, updated, "合并相邻分格")
    }

    private fun normalizeFidelityText(text: String): String =
        ComicDialogueRules.normalize(text)

    private fun fidelityRawNorm(raw: String): FidelityRawNorm {
        val normalized = normalizeFidelityText(raw)
        if (normalized.isBlank()) {
            val trimmed = raw.trim()
            val offset = if (trimmed.isEmpty()) 0 else raw.indexOf(trimmed).coerceAtLeast(0)
            return FidelityRawNorm(raw, trimmed, null, offset)
        }
        val built = StringBuilder()
        val map = ArrayList<Int>(normalized.length)
        raw.forEachIndexed { rawIdx, ch ->
            val lower = ch.toString().lowercase(Locale.ROOT)
            for (c in lower) {
                if (FIDELITY_STRIP_REGEX.matches(c.toString())) continue
                built.append(c)
                map += rawIdx
            }
        }
        if (built.toString() == normalized) {
            return FidelityRawNorm(raw, normalized, map, 0)
        }
        return FidelityRawNorm(raw, normalized, null, raw.indexOf(normalized).coerceAtLeast(0))
    }

    private fun extractExpectedFidelity(sourceText: String): List<FidelityExpectedDialogue> =
        FIDELITY_DIALOGUE_REGEX.findAll(sourceText).mapNotNull { match ->
            val dialogue = match.groupValues[2].trim()
            if (dialogue.isEmpty()) return@mapNotNull null
            val end = match.range.first
            val prefix = sourceText.substring((end - 40).coerceAtLeast(0), end)
            val speaker = ComicDialogueRules.namedSpeaker(prefix)
            val line = normalizeFidelityText(dialogue).ifBlank { dialogue }
            FidelityExpectedDialogue(dialogue = dialogue, speaker = speaker, line = line)
        }.toList()

    private fun buildFidelityStream(panels: List<ComicPanel>): FidelityStream {
        val ordered = panels.sortedBy { it.panelIndex }
        val text = StringBuilder()
        val speakers = ArrayList<String>()
        val panelIdsAt = ArrayList<String>()
        val slots = ArrayList<FidelitySlot>()
        val starts = ArrayList<Int>()
        val ends = ArrayList<Int>()
        for (panel in ordered) {
            panel.bubbles.forEachIndexed { bubbleIndex, bubble ->
                if (bubble.type == ComicBubbleType.NARRATION || bubble.type == ComicBubbleType.SFX) {
                    return@forEachIndexed
                }
                val rawNorm = fidelityRawNorm(bubble.text)
                starts += text.length
                slots += FidelitySlot(panel.id, bubbleIndex, bubble, rawNorm)
                text.append(rawNorm.norm)
                val speaker = bubble.speaker.trim()
                repeat(rawNorm.norm.length) {
                    speakers += speaker
                    panelIdsAt += panel.id
                }
                ends += text.length
            }
        }
        return FidelityStream(
            text = text.toString(),
            speakers = speakers,
            panelIdsAt = panelIdsAt,
            slotStarts = starts.toIntArray(),
            slotEnds = ends.toIntArray(),
            slots = slots
        )
    }

    private fun simulateFidelity(
        expected: List<FidelityExpectedDialogue>,
        stream: FidelityStream
    ): FidelitySimulation {
        val matches = MutableList<IntRange?>(expected.size) { null }
        val cursorBefore = IntArray(expected.size)
        var cursor = 0
        for ((idx, exp) in expected.withIndex()) {
            cursorBefore[idx] = cursor
            val line = exp.line
            if (line.isEmpty()) continue
            var start = stream.text.indexOf(line, cursor)
            while (start >= 0) {
                var owner = exp.speaker
                var compatible = true
                var i = start
                val end = start + line.length
                while (i < end) {
                    val sp = stream.speakers.getOrElse(i) { "" }
                    if (owner.isBlank()) owner = sp
                    if (sp.isNotBlank() && !sp.equals(owner, ignoreCase = true)) {
                        compatible = false
                        break
                    }
                    i++
                }
                if (compatible) break
                start = stream.text.indexOf(line, start + 1)
            }
            if (start >= 0) {
                matches[idx] = start until (start + line.length)
                cursor = start + line.length
            }
        }
        return FidelitySimulation(matches = matches, cursorBefore = cursorBefore.toList())
    }

    private fun resolveFidelityExpectedIndex(
        expected: List<FidelityExpectedDialogue>,
        issue: ComicFidelityIssue,
        simulation: FidelitySimulation
    ): Int? {
        val issueLine = normalizeFidelityText(issue.dialogueText).ifBlank { issue.dialogueText.trim() }
        val issueDialogue = issue.dialogueText.trim()
        val issueSpeaker = issue.speaker.trim()
        val sameLine = expected.indices.filter { idx ->
            expected[idx].line == issueLine || expected[idx].dialogue.trim() == issueDialogue
        }
        if (sameLine.isEmpty()) return null
        val sameSpeaker = sameLine.filter {
            expected[it].speaker.trim().equals(issueSpeaker, ignoreCase = true)
        }
        val pool = sameSpeaker.ifEmpty { sameLine }
        return pool.firstOrNull { simulation.matches[it] == null } ?: pool.first()
    }

    private fun fidelityOccurrences(
        stream: FidelityStream,
        line: String,
        excludeSpans: List<IntRange>
    ): List<IntRange> {
        if (line.isEmpty()) return emptyList()
        val result = ArrayList<IntRange>()
        var start = stream.text.indexOf(line, 0)
        while (start >= 0) {
            val range = start until (start + line.length)
            val overlaps = excludeSpans.any { other ->
                range.first < other.last + 1 && other.first < range.last + 1
            }
            if (!overlaps) result += range
            start = stream.text.indexOf(line, start + 1)
        }
        return result
    }

    private fun fidelitySpeakersCompatible(
        stream: FidelityStream,
        range: IntRange,
        expectedSpeaker: String
    ): Boolean {
        if (expectedSpeaker.isBlank()) return true
        var i = range.first
        val end = range.last + 1
        while (i < end) {
            val sp = stream.speakers.getOrElse(i) { "" }
            if (sp.isNotBlank() && !sp.equals(expectedSpeaker, ignoreCase = true)) return false
            i++
        }
        return true
    }

    private fun determineFidelityOccurrence(
        stream: FidelityStream,
        line: String,
        excludeSpans: List<IntRange>,
        expectedSpeaker: String,
        kind: ComicFidelityIssueKind,
        cursorBefore: Int,
        targetPanelId: String?
    ): IntRange? {
        val all = fidelityOccurrences(stream, line, emptyList())
        if (all.isEmpty()) return null
        fun prefersPanel(range: IntRange): Boolean {
            if (targetPanelId == null) return true
            var i = range.first
            val end = range.last + 1
            while (i < end) {
                if (stream.panelIdsAt.getOrNull(i) == targetPanelId) return true
                i++
            }
            return false
        }
        fun choose(pool: List<IntRange>): IntRange? {
            if (pool.isEmpty()) return null
            val scoped = if (targetPanelId != null) pool.filter(::prefersPanel).ifEmpty { pool } else pool
            val compatible = scoped.filter { fidelitySpeakersCompatible(stream, it, expectedSpeaker) }
            val mismatched = scoped.filterNot { fidelitySpeakersCompatible(stream, it, expectedSpeaker) }
            return when (kind) {
                ComicFidelityIssueKind.WRONG_SPEAKER ->
                    mismatched.filter { it.first < cursorBefore }.firstOrNull()
                        ?: mismatched.firstOrNull()
                        ?: compatible.filter { it.first < cursorBefore }.firstOrNull()
                        ?: compatible.firstOrNull()
                        ?: scoped.first()
                ComicFidelityIssueKind.OUT_OF_ORDER ->
                    compatible.filter { it.first < cursorBefore }.firstOrNull()
                        ?: mismatched.filter { it.first < cursorBefore }.firstOrNull()
                        ?: compatible.firstOrNull()
                        ?: mismatched.firstOrNull()
                        ?: scoped.first()
                ComicFidelityIssueKind.MISSING_DIALOGUE ->
                    compatible.firstOrNull()
                        ?: mismatched.firstOrNull()
                        ?: scoped.first()
            }
        }
        val unused = fidelityOccurrences(stream, line, excludeSpans)
        return choose(unused)
    }

    private fun fidelityInsertionWindow(
        simulation: FidelitySimulation,
        targetIdx: Int
    ): Pair<Int?, Int?> {
        var prevEnd: Int? = null
        for (i in targetIdx - 1 downTo 0) {
            val match = simulation.matches[i] ?: continue
            prevEnd = match.last + 1
            break
        }
        var nextStart: Int? = null
        for (i in targetIdx + 1 until simulation.matches.size) {
            val match = simulation.matches[i] ?: continue
            nextStart = match.first
            break
        }
        return prevEnd to nextStart
    }

    private fun newFidelityBubbleId(): String =
        "fb_${UUID.randomUUID().toString().replace("-", "").take(8)}"

    private fun fixFidelitySpeakers(
        orderedPanels: List<ComicPanel>,
        stream: FidelityStream,
        occurrence: IntRange,
        speaker: String
    ): Map<String, ComicPanel> {
        if (speaker.isBlank()) return emptyMap()
        val working = LinkedHashMap<String, MutableList<ComicSpeechBubble>>()
        orderedPanels.forEach { panel -> working[panel.id] = panel.bubbles.toMutableList() }
        var changed = false
        stream.slots.forEachIndexed { idx, slot ->
            val start = stream.slotStarts[idx]
            val end = stream.slotEnds[idx]
            if (end <= start) return@forEachIndexed
            val overlaps = start < occurrence.last + 1 && occurrence.first < end
            if (!overlaps) return@forEachIndexed
            val list = working[slot.panelId] ?: return@forEachIndexed
            val current = list.getOrNull(slot.bubbleIndex) ?: return@forEachIndexed
            if (current.speaker == speaker) return@forEachIndexed
            list[slot.bubbleIndex] = current.copy(speaker = speaker)
            changed = true
        }
        if (!changed) return emptyMap()
        val result = LinkedHashMap<String, ComicPanel>()
        orderedPanels.forEach { panel ->
            val nextBubbles = working[panel.id] ?: return@forEach
            if (nextBubbles != panel.bubbles) {
                result[panel.id] = panel.copy(bubbles = nextBubbles, renderedPath = "")
            }
        }
        return result
    }

    private fun editFidelityPanels(
        orderedPanels: List<ComicPanel>,
        stream: FidelityStream,
        occurrence: IntRange?,
        boundary: Int?,
        expectedSpeaker: String,
        appendText: String?,
        targetPanelId: String?,
        suggestedPanelIndex: Int
    ): Map<String, ComicPanel> {
        val cutOffsetsBySlot = mutableMapOf<Int, MutableSet<Int>>()
        fun registerCut(globalOffset: Int) {
            val idx = stream.slots.indices.firstOrNull { i ->
                stream.slotStarts[i] < globalOffset && globalOffset < stream.slotEnds[i]
            }
            if (idx != null) {
                cutOffsetsBySlot.getOrPut(idx) { mutableSetOf() }
                    .add(globalOffset - stream.slotStarts[idx])
            }
        }
        if (occurrence != null) {
            registerCut(occurrence.first)
            registerCut(occurrence.last + 1)
        }
        if (boundary != null) registerCut(boundary)

        val slotByLocation = HashMap<Pair<String, Int>, Int>()
        stream.slots.forEachIndexed { idx, slot -> slotByLocation[slot.panelId to slot.bubbleIndex] = idx }

        val panelsWorking = LinkedHashMap<String, MutableList<FidelityWorkingBubble>>()
        val movedParts = ArrayList<String>()
        var movedTemplate: ComicSpeechBubble? = null
        var movedSourceCount = 0
        var movedReusableId: String? = null

        for (panel in orderedPanels) {
            val working = ArrayList<FidelityWorkingBubble>()
            panel.bubbles.forEachIndexed { bubbleIndex, bubble ->
                val slotIdx = slotByLocation[panel.id to bubbleIndex]
                if (slotIdx == null) {
                    working += FidelityWorkingBubble(panel.id, bubble, null, null)
                    return@forEachIndexed
                }
                val slot = stream.slots[slotIdx]
                val start = stream.slotStarts[slotIdx]
                val end = stream.slotEnds[slotIdx]
                val normLen = end - start
                val cuts = cutOffsetsBySlot[slotIdx].orEmpty()
                val offsets = (listOf(0) + cuts + listOf(normLen))
                    .filter { it in 0..normLen }
                    .distinct()
                    .sorted()
                if (normLen <= 0 || offsets.size < 2) {
                    working += FidelityWorkingBubble(panel.id, bubble, start, end)
                    return@forEachIndexed
                }
                val rawBounds = offsets.map { slot.rawNorm.rawBoundary(it) }
                val kept = ArrayList<Triple<Int, Int, String>>()
                var removedCount = 0
                for (k in 0 until offsets.size - 1) {
                    val a = offsets[k]
                    val b = offsets[k + 1]
                    if (b <= a) continue
                    val gs = start + a
                    val ge = start + b
                    val rawText = slot.rawNorm.raw.substring(rawBounds[k], rawBounds[k + 1])
                    val isRemoved = occurrence != null &&
                        gs >= occurrence.first && ge <= occurrence.last + 1
                    if (isRemoved) {
                        if (rawText.isNotEmpty()) movedParts += rawText
                        if (movedTemplate == null) movedTemplate = bubble
                        removedCount++
                    } else {
                        kept += Triple(a, b, rawText)
                    }
                }
                if (removedCount > 0) {
                    movedSourceCount++
                    val fullSingle = removedCount == 1 && kept.isEmpty() && offsets.size == 2 &&
                        occurrence != null &&
                        start >= occurrence.first && end <= occurrence.last + 1
                    if (movedSourceCount == 1 && fullSingle) {
                        movedReusableId = bubble.id
                    } else {
                        movedReusableId = null
                    }
                }
                when {
                    kept.isEmpty() -> Unit
                    kept.size == 1 && kept[0].first == 0 && kept[0].second == normLen &&
                        kept[0].third == bubble.text ->
                        working += FidelityWorkingBubble(panel.id, bubble, start, end)
                    else -> kept.forEachIndexed { idx, seg ->
                        val id = if (idx == 0) bubble.id else newFidelityBubbleId()
                        val copy = bubble.copy(id = id, text = seg.third)
                        working += FidelityWorkingBubble(
                            panel.id,
                            copy,
                            start + seg.first,
                            start + seg.second
                        )
                    }
                }
            }
            panelsWorking[panel.id] = working
        }

        val streamPieces = panelsWorking.values.flatten().filter {
            val s = it.origStart
            val e = it.origEnd
            s != null && e != null && e > s
        }
        fun fallbackPanelId(): String {
            val target = targetPanelId?.takeIf { id -> orderedPanels.any { it.id == id } }
            if (target != null) return target
            val idx = suggestedPanelIndex.coerceIn(0, orderedPanels.lastIndex)
            return orderedPanels[idx].id
        }
        var anchorPanelId: String? = null
        var insertAfter: FidelityWorkingBubble? = null
        var insertBefore: FidelityWorkingBubble? = null
        if (boundary != null) {
            val before = streamPieces.lastOrNull { (it.origEnd ?: -1) <= boundary }
            val after = streamPieces.firstOrNull { (it.origStart ?: Int.MAX_VALUE) >= boundary }
            if (before != null) {
                anchorPanelId = before.panelId
                insertAfter = before
            } else if (after != null) {
                anchorPanelId = after.panelId
                insertBefore = after
            }
        }
        val resolvedPanelId = anchorPanelId ?: fallbackPanelId()
        val targetList = panelsWorking.getOrPut(resolvedPanelId) { ArrayList<FidelityWorkingBubble>() }
        val insertIndex = when {
            insertAfter != null -> {
                val idx = targetList.indexOfFirst { it === insertAfter }
                if (idx >= 0) idx + 1 else targetList.size
            }
            insertBefore != null -> {
                val idx = targetList.indexOfFirst { it === insertBefore }
                if (idx >= 0) idx else targetList.size
            }
            else -> targetList.size
        }
        val insertedBubble: ComicSpeechBubble? = if (occurrence != null) {
            val rawText = movedParts.joinToString("")
            val template = movedTemplate
            if (rawText.isEmpty() || template == null) {
                null
            } else {
                val id = movedReusableId ?: newFidelityBubbleId()
                template.copy(
                    id = id,
                    text = rawText,
                    speaker = expectedSpeaker.ifBlank { template.speaker }
                )
            }
        } else {
            val text = appendText.orEmpty()
            if (text.isBlank()) {
                null
            } else {
                val anchor = if (targetList.isEmpty()) ComicBubbleAnchor.TOP_LEFT
                else ComicBubbleAnchor.BOTTOM_CENTER
                ComicSpeechBubble(
                    id = newFidelityBubbleId(),
                    speaker = expectedSpeaker,
                    text = text,
                    type = ComicBubbleType.SPEECH,
                    anchor = anchor
                )
            }
        }
        if (insertedBubble != null) {
            targetList.add(
                insertIndex.coerceIn(0, targetList.size),
                FidelityWorkingBubble(resolvedPanelId, insertedBubble, null, null)
            )
        }

        val changedPanels = LinkedHashMap<String, ComicPanel>()
        orderedPanels.forEach { panel ->
            val working = panelsWorking[panel.id] ?: return@forEach
            val nextBubbles = working.map { it.bubble }
            if (nextBubbles != panel.bubbles) {
                changedPanels[panel.id] = panel.copy(bubbles = nextBubbles, renderedPath = "")
            }
        }
        return changedPanels
    }

    private fun legacyRepairFidelityPanels(
        ordered: List<ComicPanel>,
        issue: ComicFidelityIssue,
        targetPanelId: String?
    ): List<ComicPanel> = when (issue.kind) {
        ComicFidelityIssueKind.WRONG_SPEAKER -> {
            val matchPanelId = targetPanelId ?: issue.matchedPanelId
            val normalizedTarget = issue.dialogueText.lowercase().replace(Regex("[\\s\\p{P}]"), "")
            ordered.map { panel ->
                if (matchPanelId != null && panel.id != matchPanelId) {
                    panel
                } else {
                    var fixed = false
                    val nextBubbles = panel.bubbles.map { bubble ->
                        val normBubble = bubble.text.lowercase().replace(Regex("[\\s\\p{P}]"), "")
                        if (!fixed && normBubble == normalizedTarget && issue.speaker.isNotBlank()) {
                            fixed = true
                            bubble.copy(speaker = issue.speaker)
                        } else bubble
                    }
                    if (fixed) panel.copy(bubbles = nextBubbles, renderedPath = "") else panel
                }
            }
        }
        ComicFidelityIssueKind.MISSING_DIALOGUE, ComicFidelityIssueKind.OUT_OF_ORDER -> {
            val chosenPanel = (targetPanelId?.let { id -> ordered.firstOrNull { it.id == id } }
                ?: ordered.getOrNull(issue.suggestedInsertAfterPanelIndex.coerceIn(0, ordered.lastIndex))
                ?: ordered.last())
            ordered.map { panel ->
                if (panel.id != chosenPanel.id) panel else {
                    val bubbleId = "${panel.id}_fix_${UUID.randomUUID().toString().replace("-", "").take(6)}"
                    val anchor = if (panel.bubbles.isEmpty()) ComicBubbleAnchor.TOP_LEFT else ComicBubbleAnchor.BOTTOM_CENTER
                    panel.copy(
                        bubbles = panel.bubbles + ComicSpeechBubble(
                            id = bubbleId,
                            speaker = issue.speaker,
                            text = issue.dialogueText,
                            type = ComicBubbleType.SPEECH,
                            anchor = anchor
                        ),
                        renderedPath = ""
                    )
                }
            }
        }
    }

    /**
     * 一键修复原著对白核对问题（说话人错位 / 漏台词插入 / 顺序倒置移动）并自动重算忠实度报告。
     */
    fun repairFidelityIssue(
        projectId: String,
        chapterId: String,
        issue: ComicFidelityIssue,
        targetPanelId: String? = null,
        novelSourceText: String? = null,
        expectedChapter: ComicChapter? = null
    ): ComicChapter? = lock.withLock {
        val targetFile = chapterJsonFile(projectId, chapterId)
        val existing = readChapterLocked(targetFile) ?: return@withLock null
        check(expectedChapter == null || matchesExpectedChapter(existing, expectedChapter)) {
            "漫画章节已变化，请刷新后再修复对白"
        }
        val ordered = existing.panels.sortedBy { it.panelIndex }
        if (ordered.isEmpty()) return@withLock existing

        val sourceText = novelSourceText?.takeIf { it.isNotBlank() } ?: existing.sourceNovelText
        val expected = if (sourceText.isNotBlank()) extractExpectedFidelity(sourceText) else emptyList()
        val updatedPanels: List<ComicPanel> = if (sourceText.isBlank() || expected.isEmpty()) {
            legacyRepairFidelityPanels(ordered, issue, targetPanelId)
        } else {
            val stream = buildFidelityStream(ordered)
            val simulation = simulateFidelity(expected, stream)
            val targetIdx = resolveFidelityExpectedIndex(expected, issue, simulation)
            if (targetIdx == null) {
                legacyRepairFidelityPanels(ordered, issue, targetPanelId)
            } else if (simulation.matches[targetIdx] != null) {
                existing.panels
            } else {
                val exp = expected[targetIdx]
                val expectedSpeaker = exp.speaker.ifBlank { issue.speaker.trim() }
                val otherSpans = simulation.matches.mapIndexedNotNull { idx, range ->
                    if (idx != targetIdx) range else null
                }
                val targetPanelIdValid = targetPanelId?.takeIf { id -> ordered.any { it.id == id } }
                val line = exp.line.ifBlank {
                    normalizeFidelityText(issue.dialogueText).ifBlank { issue.dialogueText.trim() }
                }
                val chosen = determineFidelityOccurrence(
                    stream = stream,
                    line = line,
                    excludeSpans = otherSpans,
                    expectedSpeaker = expectedSpeaker,
                    kind = issue.kind,
                    cursorBefore = simulation.cursorBefore.getOrElse(targetIdx) { 0 },
                    targetPanelId = targetPanelIdValid
                )
                val (prevEnd, nextStart) = fidelityInsertionWindow(simulation, targetIdx)
                val boundary = prevEnd ?: nextStart
                val fixedById: Map<String, ComicPanel> = when {
                    issue.kind == ComicFidelityIssueKind.WRONG_SPEAKER &&
                        chosen != null && expectedSpeaker.isNotBlank() ->
                        fixFidelitySpeakers(ordered, stream, chosen, expectedSpeaker)
                    issue.kind == ComicFidelityIssueKind.WRONG_SPEAKER -> editFidelityPanels(
                        orderedPanels = ordered,
                        stream = stream,
                        occurrence = null,
                        boundary = boundary,
                        expectedSpeaker = expectedSpeaker,
                        appendText = exp.dialogue.ifBlank { issue.dialogueText },
                        targetPanelId = targetPanelIdValid,
                        suggestedPanelIndex = issue.suggestedInsertAfterPanelIndex
                    )
                    chosen != null -> {
                        val placedInWindow = (prevEnd == null || chosen.first >= prevEnd) &&
                            (nextStart == null || chosen.last < nextStart)
                        if (placedInWindow) {
                            if (expectedSpeaker.isNotBlank() &&
                                !fidelitySpeakersCompatible(stream, chosen, expectedSpeaker)
                            ) {
                                fixFidelitySpeakers(ordered, stream, chosen, expectedSpeaker)
                            } else {
                                emptyMap()
                            }
                        } else {
                            editFidelityPanels(
                                orderedPanels = ordered,
                                stream = stream,
                                occurrence = chosen,
                                boundary = boundary,
                                expectedSpeaker = expectedSpeaker,
                                appendText = null,
                                targetPanelId = targetPanelIdValid,
                                suggestedPanelIndex = issue.suggestedInsertAfterPanelIndex
                            )
                        }
                    }
                    else -> editFidelityPanels(
                        orderedPanels = ordered,
                        stream = stream,
                        occurrence = null,
                        boundary = boundary,
                        expectedSpeaker = expectedSpeaker,
                        appendText = exp.dialogue.ifBlank { issue.dialogueText },
                        targetPanelId = targetPanelIdValid,
                        suggestedPanelIndex = issue.suggestedInsertAfterPanelIndex
                    )
                }
                if (fixedById.isEmpty()) existing.panels
                else existing.panels.map { panel -> fixedById[panel.id] ?: panel }
            }
        }
        val draftChapter = existing.copy(panels = updatedPanels)
        val nextReport = if (sourceText.isNotBlank()) {
            ComicScriptAdapter.evaluateDialogueCoverage(sourceText, draftChapter)
        } else {
            existing.fidelityReport
        }
        if (updatedPanels == existing.panels &&
            nextReport == existing.fidelityReport &&
            sourceText == existing.sourceNovelText
        ) {
            return@withLock existing
        }
        val updated = draftChapter.copy(
            fidelityReport = nextReport,
            sourceNovelText = sourceText,
            updatedAtMs = nextUpdatedAtMs(existing.updatedAtMs)
        )
        pushUndoAndWriteLocked(targetFile, existing, updated, "修复原著对白问题")
    }

    @kotlinx.serialization.Serializable
    data class ComicSnapshotEntry(
        val snapshotId: String,
        val label: String,
        val timestampMs: Long,
        val panelCount: Int
    )

    @kotlinx.serialization.Serializable
    private data class ComicChapterSnapshot(
        val snapshotId: String,
        val label: String,
        val timestampMs: Long,
        val chapter: ComicChapter
    )

    @kotlinx.serialization.Serializable
    private data class PendingHistoryTransaction(
        val chapter: ComicChapter,
        val undo: List<ComicChapterSnapshot>,
        val redo: List<ComicChapterSnapshot>,
        val previousChapterDigest: String? = null
    )

    @kotlinx.serialization.Serializable
    private data class EditableBundleInstallJournal(
        val projectId: String,
        val createdPaths: List<String> = emptyList(),
        val createdDirs: List<String> = emptyList(),
        val bibleFilePath: String? = null,
        val hadBibleBefore: Boolean = false,
        val previousBibleContent: String? = null,
        val createdSettingsPath: String? = null
    )

    private fun bundleImportJournalDir(projectId: String): File =
        safeChild(comicsRootDir, ".bundle_imports/${validateSegment(projectId, "projectId")}")

    internal fun recoverBundleInstalls(projectId: String) = lock.withLock { recoverBundleInstallsLocked(projectId) }

    private fun recoverBundleInstallsLocked(projectId: String) {
        val journalDir = bundleImportJournalDir(projectId)
        if (Files.notExists(journalDir.toPath())) return
        val files = journalDir.listFiles()?.sortedBy { it.name } ?: throw IOException("无法读取工程包导入日志目录")
        for (file in files) {
            if (!file.isFile) throw IOException("工程包导入日志文件异常：${file.name}")
            if (file in activeBundleJournals) continue
            if (file.name.endsWith(".tmp")) {
                Files.deleteIfExists(file.toPath())
                continue
            }
            if (!file.name.endsWith(".json")) continue
            val journal = try {
                json.decodeFromString(EditableBundleInstallJournal.serializer(), file.readText(Charsets.UTF_8))
            } catch (err: Exception) {
                throw IOException("工程包导入事务日志损坏：${file.name}", err)
            }
            rollbackBundleInstallJournalLocked(file, journal, journalDir)
        }
        cleanupEmptyBundleJournalDirLocked(journalDir)
    }

    private fun rollbackBundleInstallJournalLocked(
        journalFile: File,
        journal: EditableBundleInstallJournal,
        journalDir: File
    ) {
        // Validate the entire plan before deleting its first record. Never let a misplaced
        // or partially damaged journal consume another project's settings or artwork.
        val projectId = journalDir.name
        val root = projectDir(projectId).canonicalFile
        fun underProject(path: String, allowRoot: Boolean = false): Boolean {
            val file = File(path).canonicalFile
            return (allowRoot || file != root) && file.toPath().startsWith(root.toPath())
        }
        val valid = journal.projectId == projectId &&
            journal.createdPaths.all { underProject(it) } &&
            journal.createdDirs.all { underProject(it, allowRoot = true) } &&
            journal.createdSettingsPath?.let { File(it).canonicalFile == File(root, "production_settings.json") } != false &&
            journal.bibleFilePath?.let { File(it).canonicalFile == File(root, "comic_bible.json") } != false &&
            (!journal.hadBibleBefore || (journal.bibleFilePath != null && journal.previousBibleContent != null))
        if (!valid) throw IOException("工程包导入日志与项目不匹配：${journalFile.name}")
        journal.createdPaths.asReversed().forEach { path ->
            Files.deleteIfExists(File(path).toPath())
        }
        journal.createdSettingsPath?.takeIf { it.isNotBlank() }?.let { path ->
            Files.deleteIfExists(File(path).toPath())
        }
        journal.bibleFilePath?.takeIf { it.isNotBlank() }?.let { path ->
            val bibleFile = File(path)
            if (!journal.hadBibleBefore) {
                Files.deleteIfExists(bibleFile.toPath())
            } else if (journal.previousBibleContent != null) {
                bibleFile.parentFile?.let(::ensureDirectory)
                writeFileAtomically(bibleFile, journal.previousBibleContent, null)
            }
        }
        journal.createdDirs.forEach { dirPath ->
            val dir = File(dirPath)
            if (dir.isDirectory && dir.list()?.isEmpty() == true) {
                Files.deleteIfExists(dir.toPath())
            }
        }
        check(Files.deleteIfExists(journalFile.toPath()) || !journalFile.exists()) {
            "无法清理工程包导入事务日志：${journalFile.name}"
        }
        cleanupEmptyBundleJournalDirLocked(journalDir)
    }

    private fun cleanupEmptyBundleJournalDirLocked(journalDir: File) {
        if (journalDir.isDirectory && journalDir.list()?.isEmpty() == true) {
            Files.deleteIfExists(journalDir.toPath())
        }
        val rootImportDir = journalDir.parentFile
        if (rootImportDir != null && rootImportDir.name == ".bundle_imports" &&
            rootImportDir.isDirectory && rootImportDir.list()?.isEmpty() == true
        ) {
            Files.deleteIfExists(rootImportDir.toPath())
        }
    }

    private fun snapshotsDir(projectId: String, chapterId: String): File =
        safeChild(chapterDir(projectId, chapterId), "snapshots")

    private fun undoFile(dir: File): File = File(dir, "undo_stack.json")
    private fun redoFile(dir: File): File = File(dir, "redo_stack.json")
    private fun pendingTxFile(dir: File): File = File(dir, "pending_tx.json")

    private fun chapterDigest(bytes: ByteArray): String = java.security.MessageDigest.getInstance("SHA-256")
        .digest(bytes).joinToString("") { "%02x".format(it) }

    private fun ComicChapter.belongsTo(dir: File) = id == dir.name && projectId == dir.parentFile?.name

    // Once the journal is durable, recovery owns the new files even if a later stack write fails.
    private fun discardUncommittedMedia(target: File, files: List<File>) {
        val journal = pendingTxFile(File(target.parentFile, "snapshots"))
        if (Files.notExists(journal.toPath())) files.forEach { it.delete() }
    }

    private fun recoverPendingTxIfAnyLocked(chapterDir: File) {
        val dir = File(chapterDir, "snapshots")
        val pendingFile = pendingTxFile(dir)
        if (Files.notExists(pendingFile.toPath())) return
        val target = File(chapterDir, CHAPTER_FILE_NAME)
        val tx = try {
            val pending = json.decodeFromString(PendingHistoryTransaction.serializer(), pendingFile.readText(Charsets.UTF_8))
            require(pending.chapter.belongsTo(chapterDir) &&
                pending.undo.all { it.chapter.belongsTo(chapterDir) } && pending.redo.all { it.chapter.belongsTo(chapterDir) })
            // Never replay an old journal over a different edition or resurrect a removed chapter.
            val current = target.readBytes()
            if (pending.previousChapterDigest == null || chapterDigest(current) != pending.previousChapterDigest) {
                val live = json.decodeFromString(ComicChapter.serializer(), current.toString(Charsets.UTF_8))
                // Legacy journals have no digest. Only accept an update to the same creation
                // and a version that could follow the one still on disk.
                require(live == pending.chapter || (pending.previousChapterDigest == null && live.belongsTo(chapterDir) &&
                    live.createdAtMs == pending.chapter.createdAtMs &&
                    pending.chapter.contentVersion in live.contentVersion..(live.contentVersion + 1)))
            }
            pending
        } catch (err: Exception) {
            throw CorruptedComicHistoryException("漫画撤销/重做事务日志损坏或版本不符：${pendingFile.path}", err)
        }
        applyPendingTransactionLocked(target, dir, tx, pendingFile)
    }

    private fun applyPendingTransactionLocked(
        targetFile: File,
        dir: File,
        tx: PendingHistoryTransaction,
        pendingFile: File
    ) {
        writeStackLocked(undoFile(dir), tx.undo)
        writeStackLocked(redoFile(dir), tx.redo)
        writeFileAtomically(targetFile, json.encodeToString(ComicChapter.serializer(), tx.chapter), task = null)
        check(Files.deleteIfExists(pendingFile.toPath()) || !pendingFile.exists()) {
            "无法清理撤销/重做事务日志：${pendingFile.name}"
        }
    }

    private fun readStackLocked(file: File): List<ComicChapterSnapshot> {
        val chapterDir = checkNotNull(file.parentFile?.parentFile)
        recoverPendingTxIfAnyLocked(chapterDir)
        if (Files.notExists(file.toPath())) return emptyList()
        return try {
            json.decodeFromString(
                kotlinx.serialization.builtins.ListSerializer(ComicChapterSnapshot.serializer()),
                file.readText(Charsets.UTF_8)
            ).also { stack -> require(stack.all { it.chapter.belongsTo(chapterDir) }) }
        } catch (err: Exception) {
            throw CorruptedComicHistoryException("漫画撤销/重做历史损坏，已阻止覆盖或清理：${file.path}", err)
        }
    }

    private fun writeStackLocked(file: File, items: List<ComicChapterSnapshot>) {
        if (items.isEmpty()) {
            check(Files.deleteIfExists(file.toPath()) || !file.exists()) {
                "无法删除空历史堆栈：${file.path}"
            }
            return
        }
        writeFileAtomically(
            file,
            json.encodeToString(
                kotlinx.serialization.builtins.ListSerializer(ComicChapterSnapshot.serializer()),
                items.takeLast(MAX_SNAPSHOT_DEPTH)
            ),
            task = null
        )
    }

    private fun commitChapterTransactionLocked(
        targetFile: File,
        dir: File,
        preparedChapter: ComicChapter,
        nextUndo: List<ComicChapterSnapshot>,
        nextRedo: List<ComicChapterSnapshot>,
        task: Task? = null
    ): ComicChapter {
        ensureDirectory(dir)
        val pendingFile = pendingTxFile(dir)
        val tx = PendingHistoryTransaction(
            chapter = preparedChapter,
            undo = nextUndo.takeLast(MAX_SNAPSHOT_DEPTH),
            redo = nextRedo.takeLast(MAX_SNAPSHOT_DEPTH),
            previousChapterDigest = chapterDigest(targetFile.readBytes())
        )
        writeFileAtomically(pendingFile, json.encodeToString(PendingHistoryTransaction.serializer(), tx), task)
        applyPendingTransactionLocked(targetFile, dir, tx, pendingFile)
        task?.batch?.saved(preparedChapter)
        emitChange(preparedChapter.projectId, ComicStoreEvent.Kind.CHAPTER_SAVED, preparedChapter.id)
        return preparedChapter
    }

    private fun pushUndoAndWriteLocked(
        targetFile: File,
        existing: ComicChapter,
        newChapter: ComicChapter,
        label: String,
        invalidate: Boolean = false,
        task: Task? = null
    ): ComicChapter {
        val dir = snapshotsDir(existing.projectId, existing.id)
        val undo = readStackLocked(undoFile(dir)).toMutableList()
        readStackLocked(redoFile(dir)) // Never discard a damaged branch as if it were empty.
        undo += ComicChapterSnapshot(
            snapshotId = "snap_${UUID.randomUUID().toString().replace("-", "").take(8)}",
            label = label,
            timestampMs = System.currentTimeMillis(),
            chapter = existing
        )
        val prepared = prepareChapterWriteLocked(targetFile, newChapter, invalidate, publishing = false, task = task)
        return commitChapterTransactionLocked(targetFile, dir, prepared, undo.takeLast(MAX_SNAPSHOT_DEPTH), emptyList(), task)
    }

    private fun clearRedoAndWriteLocked(
        targetFile: File,
        newChapter: ComicChapter,
        invalidate: Boolean = false,
        task: Task? = null
    ): ComicChapter {
        val dir = snapshotsDir(newChapter.projectId, newChapter.id)
        val redo = redoFile(dir)
        if (Files.notExists(redo.toPath()) && Files.notExists(pendingTxFile(dir).toPath())) {
            return writeChapterLocked(targetFile, newChapter, invalidate = invalidate, task = task)
        }
        readStackLocked(redo)
        val undo = readStackLocked(undoFile(dir))
        val prepared = prepareChapterWriteLocked(targetFile, newChapter, invalidate, publishing = false, task = task)
        return commitChapterTransactionLocked(targetFile, dir, prepared, undo, emptyList(), task)
    }

    private fun snapshotMediaPathsLocked(chapterDir: File): Set<String> {
        recoverPendingTxIfAnyLocked(chapterDir)
        val dir = File(chapterDir, "snapshots")
        if (Files.notExists(dir.toPath())) return emptySet()
        if (!dir.isDirectory) throw IOException("无法扫描漫画历史：$dir")
        val paths = mutableSetOf<String>()
        listOf(undoFile(dir), redoFile(dir)).forEach { file ->
            readStackLocked(file).forEach { snap ->
                snap.chapter.mediaPaths().forEach { path ->
                    paths += canonicalPathOrRaw(path)
                }
            }
        }
        return paths
    }

    fun canUndo(projectId: String, chapterId: String): Boolean = lock.withLock {
        readStackLocked(undoFile(snapshotsDir(projectId, chapterId))).isNotEmpty()
    }

    fun canRedo(projectId: String, chapterId: String): Boolean = lock.withLock {
        readStackLocked(redoFile(snapshotsDir(projectId, chapterId))).isNotEmpty()
    }

    fun listSnapshots(projectId: String, chapterId: String): List<ComicSnapshotEntry> = lock.withLock {
        val undo = readStackLocked(undoFile(snapshotsDir(projectId, chapterId)))
        undo.asReversed().map { ComicSnapshotEntry(it.snapshotId, it.label, it.timestampMs, it.chapter.panels.size) }
    }

    fun undoChapter(projectId: String, chapterId: String, expected: ComicChapter? = null): ComicChapter? = lock.withLock {
        val targetFile = chapterJsonFile(projectId, chapterId)
        val existing = readChapterLocked(targetFile) ?: return@withLock null
        check(expected == null || matchesExpectedChapter(existing, expected)) { "漫画已修改，请核对后再撤销" }
        val dir = snapshotsDir(projectId, chapterId)
        val undo = readStackLocked(undoFile(dir)).toMutableList()
        if (undo.isEmpty()) return@withLock null
        val restored = undo.removeAt(undo.lastIndex)
        val redo = readStackLocked(redoFile(dir)).toMutableList()
        redo += ComicChapterSnapshot(
            snapshotId = "redo_${UUID.randomUUID().toString().replace("-", "").take(8)}",
            label = "重做：${restored.label}",
            timestampMs = System.currentTimeMillis(),
            chapter = existing
        )
        val merged = restored.chapter.copy(
            createdAtMs = existing.createdAtMs,
            isPrimaryEdition = existing.isPrimaryEdition,
            contentVersion = existing.contentVersion,
            exportedVersion = null,
            exportedPdfPath = "",
            exportedCbzPath = "",
            exportedCoverPath = "",
            exportedStripPaths = emptyList(),
            updatedAtMs = nextUpdatedAtMs(existing.updatedAtMs)
        )
        val prepared = prepareChapterWriteLocked(targetFile, merged, invalidate = true)
        commitChapterTransactionLocked(targetFile, dir, prepared, undo, redo)
    }

    fun redoChapter(projectId: String, chapterId: String, expected: ComicChapter? = null): ComicChapter? = lock.withLock {
        val targetFile = chapterJsonFile(projectId, chapterId)
        val existing = readChapterLocked(targetFile) ?: return@withLock null
        check(expected == null || matchesExpectedChapter(existing, expected)) { "漫画已修改，请核对后再重做" }
        val dir = snapshotsDir(projectId, chapterId)
        val redo = readStackLocked(redoFile(dir)).toMutableList()
        if (redo.isEmpty()) return@withLock null
        val restored = redo.removeAt(redo.lastIndex)
        val undo = readStackLocked(undoFile(dir)).toMutableList()
        undo += ComicChapterSnapshot(
            snapshotId = "undo_${UUID.randomUUID().toString().replace("-", "").take(8)}",
            label = "撤销前状态",
            timestampMs = System.currentTimeMillis(),
            chapter = existing
        )
        val merged = restored.chapter.copy(
            createdAtMs = existing.createdAtMs,
            isPrimaryEdition = existing.isPrimaryEdition,
            contentVersion = existing.contentVersion,
            exportedVersion = null,
            exportedPdfPath = "",
            exportedCbzPath = "",
            exportedCoverPath = "",
            exportedStripPaths = emptyList(),
            updatedAtMs = nextUpdatedAtMs(existing.updatedAtMs)
        )
        val prepared = prepareChapterWriteLocked(targetFile, merged, invalidate = true)
        commitChapterTransactionLocked(targetFile, dir, prepared, undo, redo)
    }

    fun restoreSnapshot(projectId: String, chapterId: String, snapshotId: String, expected: ComicChapter? = null): ComicChapter? = lock.withLock {
        val targetFile = chapterJsonFile(projectId, chapterId)
        val existing = readChapterLocked(targetFile) ?: return@withLock null
        check(expected == null || matchesExpectedChapter(existing, expected)) { "漫画已修改，请核对后再恢复快照" }
        val dir = snapshotsDir(projectId, chapterId)
        val undo = readStackLocked(undoFile(dir))
        val targetSnap = undo.firstOrNull { it.snapshotId == snapshotId } ?: return@withLock null
        val merged = targetSnap.chapter.copy(
            createdAtMs = existing.createdAtMs,
            isPrimaryEdition = existing.isPrimaryEdition,
            contentVersion = existing.contentVersion,
            exportedVersion = null,
            exportedPdfPath = "",
            exportedCbzPath = "",
            exportedCoverPath = "",
            exportedStripPaths = emptyList(),
            updatedAtMs = nextUpdatedAtMs(existing.updatedAtMs)
        )
        pushUndoAndWriteLocked(targetFile, existing, merged, "恢复至「${targetSnap.label}」前", invalidate = true)
    }

    /**
     * 提交单格的多候选抽卡结果到安全媒体目录，保留原正式图不变直到用户点选替换。
     */
    fun commitPanelCandidates(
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

    /**
     * 从多候选中选定一张晋升为正式成图（将旧图压入 historyImagePaths，递增 revision）。
     */
    fun selectPanelCandidate(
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
            set(
                idx,
                panel.copy(
                    imagePath = chosen.imagePath,
                    drawnStyle = chosen.drawnStyle,
                    renderedPath = "",
                    status = ComicPanelStatus.READY,
                    revision = panel.revision + 1,
                    seed = chosen.seed ?: panel.seed,
                    qualityScore = chosen.qualityScore,
                    qualityStatus = chosen.qualityStatus,
                    isPlaceholder = false,
                    usedRemote = true,
                    originalScore = null,
                    recheckResult = null,
                    repairPrompt = "",
                    needsRedraw = false,
                    failureReason = "",
                    errorMessage = "",
                    historyStyles = panel.stylesForHistory(updatedHistory),
                    historyImagePaths = updatedHistory
                )
            )
        }
        val updated = existing.copy(
            panels = updatedPanels,
            pages = existing.pages.map { p -> if (safePanelId in p.panelIds) p.copy(renderedPagePath = "") else p },
            updatedAtMs = nextUpdatedAtMs(existing.updatedAtMs)
        )
        pushUndoAndWriteLocked(targetFile, existing, updated, "选定第 ${idx + 1} 格候选方案")
    }

    /** Feature 08: 全章或单格默认画幅更新（支持 16:9 / 21:9 / 9:16 等）。 */
    fun updateChapterAspect(
        projectId: String,
        chapterId: String,
        aspect: ComicPanelAspect,
        panelId: String? = null,
        expectedChapter: ComicChapter? = null
    ): ComicChapter? = lock.withLock {
        val targetFile = chapterJsonFile(projectId, chapterId)
        val existing = readChapterLocked(targetFile) ?: return@withLock null
        check(expectedChapter == null || matchesExpectedChapter(existing, expectedChapter)) {
            "漫画已变化，请刷新"
        }
        require(panelId == null || existing.panels.any { it.id == panelId }) { "找不到待修改画幅的分格" }
        val updatedPanels = existing.panels.map { p ->
            if ((panelId == null || p.id == panelId) && p.aspect != aspect) p.copy(aspect = aspect).invalidateDrawing() else p
        }
        if (updatedPanels == existing.panels && (panelId != null || existing.defaultAspect == aspect)) return@withLock existing
        val updated = existing.copy(
            panels = updatedPanels,
            defaultAspect = if (panelId == null) aspect else existing.defaultAspect,
            pages = existing.pages.map { it.copy(renderedPagePath = "") },
            updatedAtMs = nextUpdatedAtMs(existing.updatedAtMs)
        )
        pushUndoAndWriteLocked(targetFile, existing, updated, "切换分格画幅至 ${aspect.ratioLabel}", invalidate = true)
    }

    /** Feature 08: 高级页漫排版参数（跨页跨幅 / 无边框出血 / 自定义分格权重 / 留白比例）。 */
    fun updatePageAdvancedLayout(
        projectId: String,
        chapterId: String,
        pageIndex: Int,
        template: ComicPageLayoutTemplate,
        isDoubleSpread: Boolean = false,
        borderless: Boolean = false,
        bleedOut: Boolean = false,
        customPanelWeights: List<Float> = emptyList(),
        gutterScale: Float = 1.0f,
        marginScale: Float = 1.0f,
        expectedChapter: ComicChapter? = null
    ): ComicChapter? = lock.withLock {
        val targetFile = chapterJsonFile(projectId, chapterId)
        val existing = readChapterLocked(targetFile) ?: return@withLock null
        val targetIdx = existing.pages.indexOfFirst { it.pageIndex == pageIndex }
        if (targetIdx < 0) return@withLock null
        check(expectedChapter == null || matchesExpectedChapter(existing, expectedChapter)) {
            "漫画已变化，请刷新"
        }
        require(customPanelWeights.all { it.isFinite() }) { "分格权重无效" }
        val safeGutter = gutterScale.takeIf { it.isFinite() }?.coerceIn(0f, 2.5f) ?: 1.0f
        val safeMargin = marginScale.takeIf { it.isFinite() }?.coerceIn(0f, 2.5f) ?: 1.0f
        val updatedPages = existing.pages.toMutableList()
        updatedPages[targetIdx] = updatedPages[targetIdx].copy(
            layoutTemplate = template,
            isDoubleSpread = isDoubleSpread,
            borderless = borderless,
            bleedOut = bleedOut,
            customPanelWeights = customPanelWeights.map { it.coerceIn(0.25f, 4.0f) },
            gutterScale = safeGutter,
            marginScale = safeMargin,
            renderedPagePath = ""
        )
        if (updatedPages[targetIdx] == existing.pages[targetIdx].copy(renderedPagePath = "")) return@withLock existing
        val updated = existing.copy(
            pages = updatedPages,
            updatedAtMs = nextUpdatedAtMs(existing.updatedAtMs)
        )
        pushUndoAndWriteLocked(targetFile, existing, updated, "调整第 ${pageIndex + 1} 页高级版式", invalidate = true)
    }

    fun applyBubblePlacement(expected: ComicChapter, plan: Map<String, List<ComicSpeechBubble>>): ComicChapter = lock.withLock {
        val file = chapterJsonFile(expected.projectId, expected.id)
        val live = checkNotNull(readChapterLocked(file)) { "漫画已删除" }
        check(matchesExpectedChapter(live, expected)) { "排版过程中漫画已修改，请重新排版" }
        val panels = live.panels.map { panel ->
            val bubbles = plan[panel.id] ?: return@map panel
            if (panel.bubbles == bubbles) return@map panel
            require(bubbles.map { it.id } == panel.bubbles.map { it.id }) { "气泡已变化" }
            panel.copy(bubbles = bubbles, renderedPath = "")
        }
        if (panels == live.panels) return@withLock live
        pushUndoAndWriteLocked(file, live, live.copy(panels = panels, updatedAtMs = nextUpdatedAtMs(live.updatedAtMs)),
            "整话气泡智能避让", invalidate = true)
    }

    /** Feature 09: 将参考气泡的字号、竖排偏好及可选描边/音效/落位样式批量同步到全章同类型气泡。 */
    fun applyBubbleStyleToChapter(
        projectId: String,
        chapterId: String,
        fontScale: Float,
        verticalTextOverride: Boolean?,
        onlySameType: ComicBubbleType? = null,
        expectedChapter: ComicChapter? = null,
        caption: ComicCaption? = null,
        updateCaption: Boolean = caption != null,
        captionStyle: ComicCaptionStyle? = null,
        sfxStyle: ComicSfxStyle? = null,
        placementZone: ComicBubblePlacementZone? = null,
        updateCaptionStyle: Boolean = captionStyle != null,
        updateSfxStyle: Boolean = sfxStyle != null
    ): ComicChapter? = lock.withLock {
        val targetFile = chapterJsonFile(projectId, chapterId)
        val existing = readChapterLocked(targetFile) ?: return@withLock null
        check(expectedChapter == null || matchesExpectedChapter(existing, expectedChapter)) { "漫画已变化，请重新选择气泡样式" }
        require(fontScale.isFinite()) { "字号无效" }
        val clampedScale = fontScale.coerceIn(0.6f, 1.8f)
        val updatedPanels = existing.panels.map { panel ->
            val nextBubbles = panel.bubbles.map { bubble ->
                if (onlySameType != null && bubble.type != onlySameType) bubble else {
                    val nextZone = placementZone ?: bubble.placementZone
                    val syncedAnchor = when {
                        placementZone == null || placementZone == bubble.placementZone -> bubble.anchor
                        placementZone == ComicBubblePlacementZone.GUTTER_ABOVE -> ComicBubbleAnchor.GUTTER_TOP
                        placementZone == ComicBubblePlacementZone.GUTTER_BELOW -> ComicBubbleAnchor.GUTTER_BOTTOM
                        bubble.anchor == ComicBubbleAnchor.GUTTER_TOP || bubble.anchor == ComicBubbleAnchor.GUTTER_BOTTOM -> ComicBubbleAnchor.TOP_LEFT
                        else -> bubble.anchor
                    }
                    bubble.copy(
                        fontScale = clampedScale,
                        verticalTextOverride = verticalTextOverride,
                        caption = if (updateCaption) caption else bubble.caption,
                        captionStyle = if (updateCaptionStyle) captionStyle else bubble.captionStyle,
                        sfxStyle = if (updateSfxStyle) sfxStyle else bubble.sfxStyle,
                        placementZone = nextZone,
                        anchor = syncedAnchor
                    )
                }
            }
            if (nextBubbles == panel.bubbles) panel else panel.copy(bubbles = nextBubbles, renderedPath = "")
        }
        if (updatedPanels == existing.panels) return@withLock existing
        val updated = existing.copy(
            panels = updatedPanels,
            pages = existing.pages.map { it.copy(renderedPagePath = "") },
            updatedAtMs = nextUpdatedAtMs(existing.updatedAtMs)
        )
        pushUndoAndWriteLocked(targetFile, existing, updated, "批量应用气泡样式到全章", invalidate = true)
    }

    fun recheckChapterFidelity(
        projectId: String,
        chapterId: String,
        novelSourceText: String? = null,
        expectedChapter: ComicChapter? = null
    ): ComicChapter? = lock.withLock {
        val targetFile = chapterJsonFile(projectId, chapterId)
        val existing = readChapterLocked(targetFile) ?: return@withLock null
        check(expectedChapter == null || matchesExpectedChapter(existing, expectedChapter)) {
            "漫画已修改，请刷新后再重新核对原著忠实度"
        }
        val sourceText = existing.sourceNovelText.ifBlank { novelSourceText?.trim().orEmpty() }
        if (sourceText.isBlank()) return@withLock existing
        val nextReport = ComicScriptAdapter.evaluateDialogueCoverage(sourceText, existing)
        if (nextReport == existing.fidelityReport && sourceText == existing.sourceNovelText) {
            return@withLock existing
        }
        val updated = existing.copy(
            fidelityReport = nextReport,
            sourceNovelText = sourceText,
            updatedAtMs = nextUpdatedAtMs(existing.updatedAtMs)
        )
        pushUndoAndWriteLocked(targetFile, existing, updated, "重新核对原著忠实度")
    }

    companion object {
        private val activeBundleJournals = ConcurrentHashMap.newKeySet<File>()
        private val rootLocks = ConcurrentHashMap<String, ReentrantLock>()
        internal fun rootLock(root: File): ReentrantLock = rootLocks.computeIfAbsent(root.canonicalPath) { ReentrantLock() }
        private val tasks = ConcurrentHashMap<File, Task>()
        private val projectJobs = ConcurrentHashMap<File, MutableSet<Job>>()
        private const val ROOT_DIR_NAME = "agent_comics"
        const val MAX_PANEL_CANDIDATES = 8
        private const val MAX_SNAPSHOT_DEPTH = 15
        private const val CHAPTER_FILE_NAME = "chapter.json"
        private const val MEDIA_DIR_NAME = "media"
        private const val EXPORTS_DIR_NAME = "exports"
        internal const val TRASH_DIR_NAME = ".trash"
        private val FIDELITY_DIALOGUE_REGEX = ComicDialogueRules.dialogueRegex
        private val FIDELITY_STRIP_REGEX = ComicDialogueRules.stripRegex
        private val SAFE_SEGMENT_REGEX = Regex("^[A-Za-z0-9._-]+$")
        private val REVISION_FILE_REGEX = Regex("^(.+)_r(\\d+)(?:_[a-f0-9-]+)?\\.(png|jpg|jpeg|webp)$")
        private val CANDIDATE_FILE_REGEX = Regex("^(.+)_cand_[A-Za-z0-9-]+\\.(png|jpg|jpeg|webp)$")
    }
}
