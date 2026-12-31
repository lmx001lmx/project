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

private fun ComicBookStore.moveDirectoryForTrashOrRestore(source: File, destination: File) {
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
private fun ComicBookStore.moveChapterRecords(source: File, destination: File) {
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
internal fun ComicBookStore.deleteChaptersRecoverablyImpl(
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
internal fun ComicBookStore.restoreDeletedChaptersImpl(projectId: String, batchId: String): ComicBatchRestoreResult = lock.withLock {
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
internal fun ComicBookStore.listRecoverableBatchesImpl(projectId: String): List<ComicTrashBatchInfo> = lock.withLock {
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
internal fun ComicBookStore.purgeTrashBatchImpl(projectId: String, batchId: String): Boolean = lock.withLock {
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
internal fun ComicBookStore.emptyTrashImpl(projectId: String): Int = lock.withLock {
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

private fun ComicBookStore.deleteTreeNoFollow(root: File): Boolean = runCatching {
    val stream = Files.walk(root.toPath())
    try {
        stream.sorted(compareByDescending<java.nio.file.Path> { it.nameCount })
            .forEach { Files.deleteIfExists(it) }
    } finally {
        stream.close()
    }
    true
}.getOrDefault(false)

private fun ComicBookStore.cleanupEmptyTrashParents(batchDir: File, trashRoot: File) {
    runCatching {
        if (batchDir.list()?.isEmpty() == true) batchDir.delete()
        if (trashRoot.list()?.isEmpty() == true) trashRoot.delete()
    }
}

/** Each editable branch owns its files so recycling either edition cannot break the other. */
internal fun ComicBookStore.branchEditionImpl(expected: ComicChapter): ComicChapter = lock.withLock {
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

private fun ComicBookStore.primaryIntentFile(projectId: String, groupKey: String): File {
    val digest = java.security.MessageDigest.getInstance("SHA-256")
        .digest(groupKey.toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it) }
        .take(16)
    return safeChild(projectDir(projectId), ".primary_$digest.json")
}

/** All peers come from one strict scan under the root lock. Never elect from a partial listing. */
private fun ComicBookStore.applyPrimarySelectionLocked(group: List<ComicChapter>, target: ComicChapter): Pair<Int, ComicChapter> {
    fun setPrimary(chapter: ComicChapter, primary: Boolean) = writeChapterLocked(
        chapterJsonFile(chapter.projectId, chapter.id),
        chapter.copy(isPrimaryEdition = primary, updatedAtMs = nextUpdatedAtMs(chapter.updatedAtMs))
    )
    val peers = group.filter { it.id != target.id && it.isPrimaryEdition }
    peers.forEach { setPrimary(it, false) }
    return if (target.isPrimaryEdition) peers.size to target
        else (peers.size + 1) to setPrimary(target, true)
}

private fun ComicBookStore.electPrimaryLocked(group: List<ComicChapter>, target: ComicChapter): Pair<Int, ComicChapter> {
    if (target.isPrimaryEdition && group.none { it.id != target.id && it.isPrimaryEdition }) return 0 to target
    val intent = PrimaryElectionIntent(target.editionGroupKey(), target.id)
    val file = primaryIntentFile(target.projectId, intent.groupKey)
    writeFileAtomically(file, json.encodeToString(PrimaryElectionIntent.serializer(), intent), task = null)
    val result = applyPrimarySelectionLocked(group, target)
    Files.deleteIfExists(file.toPath())
    return result
}

internal fun ComicBookStore.reconcilePrimaryIntentsLocked(projectId: String) {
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
internal fun ComicBookStore.setPrimaryEditionImpl(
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
internal fun ComicBookStore.updateEditionLabelImpl(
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
internal fun ComicBookStore.normalizePrimaryEditionsImpl(projectId: String, preferredChapterId: String? = null): Int = lock.withLock {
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
