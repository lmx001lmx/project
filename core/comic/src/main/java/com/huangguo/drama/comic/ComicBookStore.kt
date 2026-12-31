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

    internal val comicsRootDir: File = File(rootFilesDir, ROOT_DIR_NAME)
    internal val lock = rootLock(comicsRootDir)
    internal val json: Json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        coerceInputValues = true
        isLenient = true
        prettyPrint = true
    }

    internal fun emitChange(projectId: String, kind: ComicStoreEvent.Kind, chapterId: String? = null) {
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

    internal fun checkOwner(task: Task) {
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
                    observedStates = candidate.observedStates,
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
                // Diagnostics describe the attempted redraw. The review belongs to the retained artwork.
                panel.copy(failureReason = candidate.failureReason, repairPrompt = candidate.repairPrompt)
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
                // With no artwork to retain, record the failed attempt so the worker can distinguish a fallback refusal.
                val route = if (fallbackPath.isBlank()) candidate else retained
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
                    actualModelName = route.actualModelName,
                    routeReason = route.routeReason,
                    plannedStates = retained.plannedStates,
                    observedStates = retained.observedStates,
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
    internal fun publishNewMedia(source: File, destination: File) {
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
        require(files.isNotEmpty()) { "合集导出文件不能为空" }
        val directory = safeChild(projectDir(projectId), "omnibus").also(::ensureDirectory)
        val published = mutableListOf<File>()
        val manifestFile = safeChild(directory, "${files.first().nameWithoutExtension}.json")
        var wroteManifest = false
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
            wroteManifest = true
            job?.ensureActive()
            published
        } catch (error: Throwable) {
            published.forEach { it.delete() }
            if (wroteManifest) manifestFile.delete()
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

    internal fun scanChapterFilesLocked(projectId: String, onDamaged: (String, IOException) -> Unit): List<ComicChapter> {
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
    internal data class PreviewStamp(val path: String, val length: Long, val modified: Long)
    internal data class CachedSummary(val created: Long, val media: List<PreviewStamp>, val summary: ComicChapterSummary,
                                     val requireVision: Boolean)
    internal val summaryCache = object : LinkedHashMap<Pair<String, String>, CachedSummary>(128, .75f, true) {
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
                review = recheckResult?.copy(observedStates = observedStates),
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
            require(report.panelId == panel.id) { "质检报告与分格不匹配" }
            panel.copy(qualityScore = report.score, qualityStatus = report.status, recheckResult = report,
                observedStates = report.observedStates.ifEmpty { panel.observedStates },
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

    internal fun matchesExpectedChapter(live: ComicChapter, expected: ComicChapter): Boolean =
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
        val candidate = currentPanel.candidates.firstOrNull { it.imagePath == trimmedTarget && !currentPanel.needsRedraw }
        updatedPanels[panelIndex] = candidate?.let { currentPanel.withCandidateArtwork(it, updatedHistory) } ?: currentPanel.copy(
            revision = currentPanel.revision + 1,
            imagePath = trimmedTarget,
            actualModelName = "", routeReason = "", observedStates = emptyList(),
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
            actualModelName = "", routeReason = "", observedStates = emptyList(),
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

    internal fun otherChapterPaths(targetFile: File): Set<String> =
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


    internal fun syncPanelIndices(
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

    internal fun nextUpdatedAtMs(existingUpdatedAtMs: Long): Long {
        val now = System.currentTimeMillis()
        return if (now >= existingUpdatedAtMs) now else existingUpdatedAtMs
    }

    // A restored ID must not revive a queued approval for a deleted edition, even if the
    // backup has exactly the same version. The artwork and its publication version are intact.
    internal fun ComicChapter.asRestoredEdition(): ComicChapter {
        check(createdAtMs < Long.MAX_VALUE) { "漫画版本时间无效" }
        val created = maxOf(System.currentTimeMillis(), createdAtMs + 1)
        return copy(createdAtMs = created, updatedAtMs = maxOf(updatedAtMs, created), lastProductionBatchId = "")
    }

    internal fun canonicalPathOrRaw(path: String): String =
        runCatching { File(path.removePrefix("file://")).canonicalPath }.getOrElse { path }

    internal fun projectDir(projectId: String): File {
        val safeProjectId = validateSegment(projectId, "projectId")
        return safeChild(comicsRootDir, safeProjectId)
    }

    internal fun chapterDir(projectId: String, chapterId: String): File {
        val safeChapterId = validateSegment(chapterId, "chapterId")
        return safeChild(projectDir(projectId), safeChapterId)
    }

    internal fun chapterJsonFile(projectId: String, chapterId: String): File =
        safeChild(chapterDir(projectId, chapterId), CHAPTER_FILE_NAME)

    internal fun readChapterLocked(file: File): ComicChapter? {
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

    internal fun prepareChapterWriteLocked(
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

    internal fun writeChapterLocked(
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

    internal fun writeFileAtomically(target: File, content: String, task: Task?) {
        com.huangguo.drama.media.writeFileAtomically(
            target,
            replace = replaceRecord,
            withCommit = { commit ->
                if (task != null) checkOwner(task)
                commit()
            }
        ) { it.write(content.toByteArray(Charsets.UTF_8)) }
    }

    internal fun ensureDirectory(dir: File) {
        if (!dir.exists() && !dir.mkdirs() && !dir.exists()) {
            throw IOException("Failed to create directory: ${dir.absolutePath}")
        }
    }

    internal fun validateSegment(value: String, fieldName: String): String {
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

    internal fun safeChild(parent: File, childName: String): File {
        val candidate = File(parent, childName)
        val rootCanonical = comicsRootDir.canonicalFile.toPath()
        val candidateCanonical = candidate.canonicalFile.toPath()
        require(candidateCanonical.startsWith(rootCanonical) && candidateCanonical != rootCanonical) {
            "Resolved path escapes comics root directory: $childName"
        }
        return candidate
    }


    @kotlinx.serialization.Serializable
    data class ComicSnapshotEntry(
        val snapshotId: String,
        val label: String,
        val timestampMs: Long,
        val panelCount: Int
    )


    fun deleteChaptersRecoverably(
        projectId: String,
        chapterIds: List<String>,
        protectedPaths: Set<String> = emptySet(),
        expectedChapters: Map<String, ComicChapter>? = null
    ): ComicBatchDeleteResult = deleteChaptersRecoverablyImpl(projectId = projectId, chapterIds = chapterIds, protectedPaths = protectedPaths, expectedChapters = expectedChapters)

    fun restoreDeletedChapters(projectId: String, batchId: String): ComicBatchRestoreResult = restoreDeletedChaptersImpl(projectId = projectId, batchId = batchId)

    fun listRecoverableBatches(projectId: String): List<ComicTrashBatchInfo> = listRecoverableBatchesImpl(projectId = projectId)

    fun purgeTrashBatch(projectId: String, batchId: String): Boolean = purgeTrashBatchImpl(projectId = projectId, batchId = batchId)

    fun emptyTrash(projectId: String): Int = emptyTrashImpl(projectId = projectId)

    fun branchEdition(expected: ComicChapter): ComicChapter = branchEditionImpl(expected = expected)

    fun setPrimaryEdition(
        projectId: String,
        chapterId: String,
        expectedChapter: ComicChapter? = null
    ): ComicChapter? = setPrimaryEditionImpl(projectId = projectId, chapterId = chapterId, expectedChapter = expectedChapter)

    fun updateEditionLabel(
        projectId: String,
        chapterId: String,
        editionLabel: String,
        expectedChapter: ComicChapter? = null
    ): ComicChapter? = updateEditionLabelImpl(projectId = projectId, chapterId = chapterId, editionLabel = editionLabel, expectedChapter = expectedChapter)

    fun normalizePrimaryEditions(projectId: String, preferredChapterId: String? = null): Int = normalizePrimaryEditionsImpl(projectId = projectId, preferredChapterId = preferredChapterId)

    fun chapterMediaDir(projectId: String, chapterId: String): File = chapterMediaDirImpl(projectId = projectId, chapterId = chapterId)

    fun panelImageFile(
        projectId: String,
        chapterId: String,
        panelId: String,
        revision: Int = 1
    ): File = panelImageFileImpl(projectId = projectId, chapterId = chapterId, panelId = panelId, revision = revision)

    fun currentPreviewPath(chapter: ComicChapter): String? = currentPreviewPathImpl(chapter = chapter)

    fun exportsDir(projectId: String, chapterId: String): File = exportsDirImpl(projectId = projectId, chapterId = chapterId)

    internal fun recoverBundleInstalls(projectId: String) = recoverBundleInstallsImpl(projectId = projectId)

    fun canUndo(projectId: String, chapterId: String): Boolean = canUndoImpl(projectId = projectId, chapterId = chapterId)

    fun canRedo(projectId: String, chapterId: String): Boolean = canRedoImpl(projectId = projectId, chapterId = chapterId)

    fun listSnapshots(projectId: String, chapterId: String): List<ComicSnapshotEntry> = listSnapshotsImpl(projectId = projectId, chapterId = chapterId)

    fun undoChapter(projectId: String, chapterId: String, expected: ComicChapter? = null): ComicChapter? = undoChapterImpl(projectId = projectId, chapterId = chapterId, expected = expected)

    fun redoChapter(projectId: String, chapterId: String, expected: ComicChapter? = null): ComicChapter? = redoChapterImpl(projectId = projectId, chapterId = chapterId, expected = expected)

    fun restoreSnapshot(projectId: String, chapterId: String, snapshotId: String, expected: ComicChapter? = null): ComicChapter? = restoreSnapshotImpl(projectId = projectId, chapterId = chapterId, snapshotId = snapshotId, expected = expected)

    fun commitPanelCandidates(
        task: Task,
        original: ComicPanel,
        candidates: List<ComicPanelCandidate>,
        protectedPaths: Set<String>?
    ): ComicChapter = commitPanelCandidatesImpl(task = task, original = original, candidates = candidates, protectedPaths = protectedPaths)

    fun selectPanelCandidate(
        projectId: String,
        chapterId: String,
        panelId: String,
        candidateId: String,
        expectedChapter: ComicChapter? = null
    ): ComicChapter? = selectPanelCandidateImpl(projectId = projectId, chapterId = chapterId, panelId = panelId, candidateId = candidateId, expectedChapter = expectedChapter)

    fun splitPanel(
        projectId: String,
        chapterId: String,
        panelId: String,
        expectedChapter: ComicChapter? = null
    ): ComicChapter? = splitPanelImpl(projectId = projectId, chapterId = chapterId, panelId = panelId, expectedChapter = expectedChapter)

    fun mergeAdjacentPanels(
        projectId: String,
        chapterId: String,
        firstPanelId: String,
        secondPanelId: String,
        expectedChapter: ComicChapter? = null
    ): ComicChapter? = mergeAdjacentPanelsImpl(projectId = projectId, chapterId = chapterId, firstPanelId = firstPanelId, secondPanelId = secondPanelId, expectedChapter = expectedChapter)

    fun repairFidelityIssue(
        projectId: String,
        chapterId: String,
        issue: ComicFidelityIssue,
        targetPanelId: String? = null,
        novelSourceText: String? = null,
        expectedChapter: ComicChapter? = null
    ): ComicChapter? = repairFidelityIssueImpl(projectId = projectId, chapterId = chapterId, issue = issue, targetPanelId = targetPanelId, novelSourceText = novelSourceText, expectedChapter = expectedChapter)

    fun updateChapterAspect(
        projectId: String,
        chapterId: String,
        aspect: ComicPanelAspect,
        panelId: String? = null,
        expectedChapter: ComicChapter? = null
    ): ComicChapter? = updateChapterAspectImpl(projectId = projectId, chapterId = chapterId, aspect = aspect, panelId = panelId, expectedChapter = expectedChapter)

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
    ): ComicChapter? = updatePageAdvancedLayoutImpl(projectId = projectId, chapterId = chapterId, pageIndex = pageIndex, template = template, isDoubleSpread = isDoubleSpread, borderless = borderless, bleedOut = bleedOut, customPanelWeights = customPanelWeights, gutterScale = gutterScale, marginScale = marginScale, expectedChapter = expectedChapter)

    fun applyBubblePlacement(expected: ComicChapter, plan: Map<String, List<ComicSpeechBubble>>): ComicChapter = applyBubblePlacementImpl(expected = expected, plan = plan)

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
    ): ComicChapter? = applyBubbleStyleToChapterImpl(projectId = projectId, chapterId = chapterId, fontScale = fontScale, verticalTextOverride = verticalTextOverride, onlySameType = onlySameType, expectedChapter = expectedChapter, caption = caption, updateCaption = updateCaption, captionStyle = captionStyle, sfxStyle = sfxStyle, placementZone = placementZone, updateCaptionStyle = updateCaptionStyle, updateSfxStyle = updateSfxStyle)

    fun recheckChapterFidelity(
        projectId: String,
        chapterId: String,
        novelSourceText: String? = null,
        expectedChapter: ComicChapter? = null
    ): ComicChapter? = recheckChapterFidelityImpl(projectId = projectId, chapterId = chapterId, novelSourceText = novelSourceText, expectedChapter = expectedChapter)

    companion object {
        internal val activeBundleJournals = ConcurrentHashMap.newKeySet<File>()
        internal val rootLocks = ConcurrentHashMap<String, ReentrantLock>()
        internal fun rootLock(root: File): ReentrantLock = rootLocks.computeIfAbsent(root.canonicalPath) { ReentrantLock() }
        internal val tasks = ConcurrentHashMap<File, Task>()
        internal val projectJobs = ConcurrentHashMap<File, MutableSet<Job>>()
        internal const val ROOT_DIR_NAME = "agent_comics"
        const val MAX_PANEL_CANDIDATES = 8
        internal const val MAX_SNAPSHOT_DEPTH = 15
        internal const val CHAPTER_FILE_NAME = "chapter.json"
        internal const val MEDIA_DIR_NAME = "media"
        internal const val EXPORTS_DIR_NAME = "exports"
        internal const val TRASH_DIR_NAME = ".trash"
        internal val FIDELITY_DIALOGUE_REGEX = ComicDialogueRules.dialogueRegex
        internal val FIDELITY_STRIP_REGEX = ComicDialogueRules.stripRegex
        internal val SAFE_SEGMENT_REGEX = Regex("^[A-Za-z0-9._-]+$")
        internal val REVISION_FILE_REGEX = Regex("^(.+)_r(\\d+)(?:_[a-f0-9-]+)?\\.(png|jpg|jpeg|webp)$")
        internal val CANDIDATE_FILE_REGEX = Regex("^(.+)_cand_[A-Za-z0-9-]+\\.(png|jpg|jpeg|webp)$")
    }
}
