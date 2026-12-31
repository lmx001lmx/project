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

@kotlinx.serialization.Serializable
internal data class ComicChapterSnapshot(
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
internal data class EditableBundleInstallJournal(
    val projectId: String,
    val createdPaths: List<String> = emptyList(),
    val createdDirs: List<String> = emptyList(),
    val bibleFilePath: String? = null,
    val hadBibleBefore: Boolean = false,
    val previousBibleContent: String? = null,
    val createdSettingsPath: String? = null
)

internal fun ComicBookStore.bundleImportJournalDir(projectId: String): File =
    safeChild(comicsRootDir, ".bundle_imports/${validateSegment(projectId, "projectId")}")

internal fun ComicBookStore.recoverBundleInstallsImpl(projectId: String) = lock.withLock { recoverBundleInstallsLocked(projectId) }

internal fun ComicBookStore.recoverBundleInstallsLocked(projectId: String) {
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

internal fun ComicBookStore.rollbackBundleInstallJournalLocked(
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

internal fun ComicBookStore.cleanupEmptyBundleJournalDirLocked(journalDir: File) {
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

private fun ComicBookStore.snapshotsDir(projectId: String, chapterId: String): File =
    safeChild(chapterDir(projectId, chapterId), "snapshots")

private fun ComicBookStore.undoFile(dir: File): File = File(dir, "undo_stack.json")
private fun ComicBookStore.redoFile(dir: File): File = File(dir, "redo_stack.json")
private fun ComicBookStore.pendingTxFile(dir: File): File = File(dir, "pending_tx.json")

private fun ComicBookStore.chapterDigest(bytes: ByteArray): String = java.security.MessageDigest.getInstance("SHA-256")
    .digest(bytes).joinToString("") { "%02x".format(it) }

private fun ComicChapter.belongsTo(dir: File) = id == dir.name && projectId == dir.parentFile?.name

// Once the journal is durable, recovery owns the new files even if a later stack write fails.
internal fun ComicBookStore.discardUncommittedMedia(target: File, files: List<File>) {
    val journal = pendingTxFile(File(target.parentFile, "snapshots"))
    if (Files.notExists(journal.toPath())) files.forEach { it.delete() }
}

internal fun ComicBookStore.recoverPendingTxIfAnyLocked(chapterDir: File) {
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

private fun ComicBookStore.applyPendingTransactionLocked(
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

private fun ComicBookStore.readStackLocked(file: File): List<ComicChapterSnapshot> {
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

private fun ComicBookStore.writeStackLocked(file: File, items: List<ComicChapterSnapshot>) {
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

internal fun ComicBookStore.commitChapterTransactionLocked(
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

internal fun ComicBookStore.pushUndoAndWriteLocked(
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

internal fun ComicBookStore.clearRedoAndWriteLocked(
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

internal fun ComicBookStore.snapshotMediaPathsLocked(chapterDir: File): Set<String> {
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

internal fun ComicBookStore.canUndoImpl(projectId: String, chapterId: String): Boolean = lock.withLock {
    readStackLocked(undoFile(snapshotsDir(projectId, chapterId))).isNotEmpty()
}

internal fun ComicBookStore.canRedoImpl(projectId: String, chapterId: String): Boolean = lock.withLock {
    readStackLocked(redoFile(snapshotsDir(projectId, chapterId))).isNotEmpty()
}

internal fun ComicBookStore.listSnapshotsImpl(projectId: String, chapterId: String): List<ComicSnapshotEntry> = lock.withLock {
    val undo = readStackLocked(undoFile(snapshotsDir(projectId, chapterId)))
    undo.asReversed().map { ComicSnapshotEntry(it.snapshotId, it.label, it.timestampMs, it.chapter.panels.size) }
}

internal fun ComicBookStore.undoChapterImpl(projectId: String, chapterId: String, expected: ComicChapter? = null): ComicChapter? = lock.withLock {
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

internal fun ComicBookStore.redoChapterImpl(projectId: String, chapterId: String, expected: ComicChapter? = null): ComicChapter? = lock.withLock {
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

internal fun ComicBookStore.restoreSnapshotImpl(projectId: String, chapterId: String, snapshotId: String, expected: ComicChapter? = null): ComicChapter? = lock.withLock {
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
