package com.huangguo.drama.data

import com.huangguo.drama.data.local.ProjectSidecarRegistry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileOutputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID

/**
 * 导演审片批注问题分类标签。
 */
@Serializable
enum class ReviewIssueTag(val id: String, val label: String) {
    ARTIFACT("artifact", "穿帮"),
    LIP_SYNC("lip_sync", "口型"),
    PACING("pacing", "节奏"),
    OUTFIT("outfit", "服装"),
    COMPOSITION("composition", "构图"),
    DIALOGUE("dialogue", "台词"),
    OTHER("other", "其他");

    companion object {
        fun fromId(id: String?): ReviewIssueTag =
            entries.firstOrNull { it.id.equals(id?.trim(), ignoreCase = true) } ?: OTHER
    }
}

/**
 * 单条导演审片批注记录。
 */
@Serializable
data class ShotReviewNote(
    val id: String,
    val shotId: String,
    val episodeId: String,
    val projectId: String,
    val tagId: String = ReviewIssueTag.ARTIFACT.id,
    val comment: String,
    val resolved: Boolean = false,
    val createdAt: Long = System.currentTimeMillis(),
    val resolvedAt: Long = 0L,
    val timestampMs: Long = -1L
) {
    val tag: ReviewIssueTag get() = ReviewIssueTag.fromId(tagId)
}

/**
 * 「导演审片批注 & 修订清单」端侧原子存储引擎。
 *
 * 与 [ProjectSidecarRegistry] 共享文件锁，并通过同目录 `.tmp` + 原子重命名落盘，避免半写损坏；
 * 遇到损坏 JSON 文件时安全降级为空列表。
 */
class ShotReviewNoteStore(private val storageFile: File) {

    private inline fun <T> withLock(block: () -> T): T =
        ProjectSidecarRegistry.withCanonicalPathLock(storageFile, block)

    suspend fun loadAll(): List<ShotReviewNote> = withContext(Dispatchers.IO) {
        withLock {
            readNotesLocked()
        }
    }

    suspend fun getNotesForProject(projectId: String): List<ShotReviewNote> = withContext(Dispatchers.IO) {
        withLock {
            readNotesLocked()
                .filter { it.projectId == projectId }
                .sortedByDescending { it.createdAt }
        }
    }

    suspend fun getNotesForEpisode(episodeId: String): List<ShotReviewNote> = withContext(Dispatchers.IO) {
        withLock {
            readNotesLocked()
                .filter { it.episodeId == episodeId }
                .sortedByDescending { it.createdAt }
        }
    }

    suspend fun getNotesForShot(shotId: String): List<ShotReviewNote> = withContext(Dispatchers.IO) {
        withLock {
            readNotesLocked()
                .filter { it.shotId == shotId }
                .sortedByDescending { it.createdAt }
        }
    }

    suspend fun getUnresolvedShotIds(episodeId: String): Set<String> = withContext(Dispatchers.IO) {
        withLock {
            readNotesLocked()
                .asSequence()
                .filter { it.episodeId == episodeId && !it.resolved }
                .map { it.shotId }
                .toSet()
        }
    }

    suspend fun addNote(
        projectId: String,
        episodeId: String,
        shotId: String,
        tag: ReviewIssueTag,
        comment: String,
        timestampMs: Long = -1L
    ): ShotReviewNote {
        val trimmedComment = comment.trim()
        require(trimmedComment.isNotEmpty()) { "批注内容不能为空" }
        val normalizedTimestampMs = normalizeTimestampMs(timestampMs)

        return withContext(Dispatchers.IO) {
            withLock {
                val existing = readNotesLocked()
                val note = ShotReviewNote(
                    id = UUID.randomUUID().toString(),
                    shotId = shotId.trim(),
                    episodeId = episodeId.trim(),
                    projectId = projectId.trim(),
                    tagId = tag.id,
                    comment = trimmedComment,
                    resolved = false,
                    createdAt = System.currentTimeMillis(),
                    resolvedAt = 0L,
                    timestampMs = normalizedTimestampMs
                )
                writeNotesAtomicallyLocked(existing + note)
                note
            }
        }
    }

    /** One atomic sidecar rewrite, preserving annotation identity, timing and resolution history. */
    internal suspend fun moveNotes(
        fromEpisodeId: String, toEpisodeId: String, shotIds: Set<String>, mergedShotId: String? = null
    ) = withContext(Dispatchers.IO) {
        if (shotIds.isEmpty()) return@withContext
        withLock {
            val existing = readNotesLocked()
            val moved = existing.map { note ->
                if (note.episodeId != fromEpisodeId || note.shotId !in shotIds) note
                else note.copy(episodeId = toEpisodeId, shotId = mergedShotId ?: note.shotId)
            }
            if (moved != existing) writeNotesAtomicallyLocked(moved)
        }
    }

    suspend fun toggleResolved(noteId: String, resolved: Boolean): ShotReviewNote? = withContext(Dispatchers.IO) {
        withLock {
            val existing = readNotesLocked()
            val index = existing.indexOfFirst { it.id == noteId }
            if (index < 0) return@withLock null

            val current = existing[index]
            val updated = current.copy(
                resolved = resolved,
                resolvedAt = if (resolved) {
                    if (current.resolved && current.resolvedAt > 0L) current.resolvedAt else System.currentTimeMillis()
                } else {
                    0L
                }
            )
            val nextList = existing.toMutableList().apply { set(index, updated) }
            writeNotesAtomicallyLocked(nextList)
            updated
        }
    }

    suspend fun deleteNote(noteId: String): Boolean = withContext(Dispatchers.IO) {
        withLock {
            val existing = readNotesLocked()
            val nextList = existing.filterNot { it.id == noteId }
            if (nextList.size == existing.size) return@withLock false
            writeNotesAtomicallyLocked(nextList)
            true
        }
    }

    suspend fun deleteNotesForProject(projectId: String) {
        withContext(Dispatchers.IO) {
            withLock {
                val existing = readNotesLocked()
                val nextList = existing.filterNot { it.projectId == projectId }
                if (nextList.size != existing.size) {
                    writeNotesAtomicallyLocked(nextList)
                }
            }
        }
    }

    suspend fun deleteNotesForEpisode(episodeId: String) {
        withContext(Dispatchers.IO) {
            withLock {
                val existing = readNotesLocked()
                val nextList = existing.filterNot { it.episodeId == episodeId }
                if (nextList.size != existing.size) {
                    writeNotesAtomicallyLocked(nextList)
                }
            }
        }
    }

    suspend fun deleteNotesForShot(shotId: String) = deleteNotesForShots(setOf(shotId))

    internal suspend fun deleteNotesForShots(shotIds: Set<String>) {
        withContext(Dispatchers.IO) {
            withLock {
                val existing = readNotesLocked()
                val nextList = existing.filterNot { it.shotId in shotIds }
                if (nextList.size != existing.size) {
                    writeNotesAtomicallyLocked(nextList)
                }
            }
        }
    }

    suspend fun exportProjectNotesJson(projectId: String): String? = withContext(Dispatchers.IO) {
        withLock {
            val projectNotes = readNotesLocked()
                .filter { it.projectId == projectId }
                .sortedByDescending { it.createdAt }
            if (projectNotes.isEmpty()) return@withLock null
            encodeNotesJson(projectNotes)
        }
    }

    suspend fun mergeImportedNotesJson(json: String): Int {
        val imported = parseNotesJson(json)
        if (imported.isEmpty()) return 0

        return withContext(Dispatchers.IO) {
            withLock {
                val existing = readNotesLocked()
                val seenIds = existing.map { it.id }.toMutableSet()
                val toAdd = mutableListOf<ShotReviewNote>()

                for (candidate in imported) {
                    val normalizedId = candidate.id.trim()
                    val normalizedComment = candidate.comment.trim()
                    if (normalizedId.isEmpty() || normalizedComment.isEmpty()) continue
                    if (seenIds.add(normalizedId)) {
                        toAdd += candidate.copy(
                            id = normalizedId,
                            shotId = candidate.shotId.trim(),
                            episodeId = candidate.episodeId.trim(),
                            projectId = candidate.projectId.trim(),
                            tagId = ReviewIssueTag.fromId(candidate.tagId).id,
                            comment = normalizedComment,
                            timestampMs = normalizeTimestampMs(candidate.timestampMs)
                        )
                    }
                }

                if (toAdd.isEmpty()) return@withLock 0
                writeNotesAtomicallyLocked(existing + toAdd)
                toAdd.size
            }
        }
    }

    private fun readNotesLocked(): List<ShotReviewNote> {
        if (!storageFile.exists() || !storageFile.isFile) return emptyList()
        return try {
            val raw = storageFile.readText(Charsets.UTF_8)
            parseNotesJson(raw)
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            emptyList()
        }
    }

    private fun writeNotesAtomicallyLocked(notes: List<ShotReviewNote>) {
        val parent = storageFile.parentFile
        if (parent != null && !parent.exists()) {
            parent.mkdirs()
        }
        val tmpFile = File(parent ?: File("."), "${storageFile.name}.tmp")
        val encodedBytes = encodeNotesJson(notes).toByteArray(Charsets.UTF_8)
        try {
            FileOutputStream(tmpFile).use { fos ->
                fos.write(encodedBytes)
                fos.flush()
                try {
                    fos.fd.sync()
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    // 某些虚拟文件系统不支持 fsync，忽略即可
                }
            }
            try {
                Files.move(
                    tmpFile.toPath(),
                    storageFile.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE
                )
            } catch (e: AtomicMoveNotSupportedException) {
                Files.move(
                    tmpFile.toPath(),
                    storageFile.toPath(),
                    StandardCopyOption.REPLACE_EXISTING
                )
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            try {
                if (tmpFile.exists()) {
                    tmpFile.delete()
                }
            } catch (cleanupError: Exception) {
                if (cleanupError is CancellationException) throw cleanupError
            }
            throw e
        }
    }

    companion object {
        private val notesJson = Json {
            ignoreUnknownKeys = true
            isLenient = true
            coerceInputValues = true
            encodeDefaults = true
        }

        private val notesListSerializer = ListSerializer(ShotReviewNote.serializer())

        private fun normalizeTimestampMs(raw: Long): Long = if (raw >= 0L) raw else -1L

        fun parseNotesJson(json: String): List<ShotReviewNote> {
            val trimmed = json.trim()
            if (trimmed.isEmpty()) return emptyList()
            return try {
                notesJson.decodeFromString(notesListSerializer, trimmed).map { note ->
                    val normalized = normalizeTimestampMs(note.timestampMs)
                    if (normalized == note.timestampMs) note else note.copy(timestampMs = normalized)
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                emptyList()
            }
        }

        fun encodeNotesJson(notes: List<ShotReviewNote>): String =
            notesJson.encodeToString(notesListSerializer, notes)
    }
}
