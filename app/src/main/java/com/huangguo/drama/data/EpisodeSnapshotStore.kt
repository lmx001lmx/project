package com.huangguo.drama.data

import com.huangguo.drama.domain.model.CameraMovement
import com.huangguo.drama.domain.model.ShotScale
import com.huangguo.drama.domain.model.ShotStatus
import com.huangguo.drama.domain.model.ShotTake
import com.huangguo.drama.domain.model.StoryboardShot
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
 * 分镜版本快照中的单条镜头记录，完整无损映射 [StoryboardShot] 全部字段。
 * 所有新增字段均提供默认值，保证历史快照 JSON 向下兼容。
 */
@Serializable
data class SnapshotShotRecord(
    val id: String,
    val episodeId: String,
    val projectId: String,
    val shotIndex: Int,
    val scale: String = ShotScale.MS.name,
    val cameraMovement: String = CameraMovement.PUSH_IN.name,
    val characterIds: List<String> = emptyList(),
    val visualPrompt: String = "",
    val dialogue: String = "",
    val emotionMood: String = "紧张悬念",
    val durationSeconds: Int = 5,
    val firstFrameUrl: String = "",
    val lastFrameUrl: String = "",
    val providerId: String = "local_demo",
    val modelName: String = "",
    val status: String = ShotStatus.DRAFT.name,
    val progressPercent: Int = 0,
    val remoteTaskId: String = "",
    val remoteVideoUrl: String = "",
    val localVideoPath: String = "",
    val errorMessage: String = "",
    val updatedAt: Long = 0L,
    val sceneId: String = "",
    val keyframeLocalPath: String = "",
    val localAudioPath: String = "",
    val audioDurationMs: Long = 0L,
    val lipSyncedVideoPath: String = "",
    val remotePollEndpoint: String = "",
    val sfxCue: String = "",
    val transitionType: String = "cut",
    val trimStartMs: Long = 0L,
    val trimEndMs: Long = 0L,
    val audioOffsetMs: Long = 0L,
    val narration: String = ""
) {
    fun toStoryboardShot(): StoryboardShot = StoryboardShot(
        id = id,
        episodeId = episodeId,
        projectId = projectId,
        shotIndex = shotIndex,
        scale = ShotScale.entries.firstOrNull { it.name == scale } ?: ShotScale.MS,
        cameraMovement = CameraMovement.entries.firstOrNull { it.name == cameraMovement } ?: CameraMovement.PUSH_IN,
        characterIds = characterIds,
        visualPrompt = visualPrompt,
        dialogue = dialogue,
        emotionMood = emotionMood,
        durationSeconds = durationSeconds,
        firstFrameUrl = firstFrameUrl,
        lastFrameUrl = lastFrameUrl,
        providerId = providerId,
        modelName = modelName,
        status = ShotStatus.entries.firstOrNull { it.name == status } ?: ShotStatus.DRAFT,
        progressPercent = progressPercent,
        remoteTaskId = remoteTaskId,
        remoteVideoUrl = remoteVideoUrl,
        localVideoPath = localVideoPath,
        errorMessage = errorMessage,
        updatedAt = updatedAt,
        sceneId = sceneId,
        keyframeLocalPath = keyframeLocalPath,
        localAudioPath = localAudioPath,
        audioDurationMs = audioDurationMs,
        lipSyncedVideoPath = lipSyncedVideoPath,
        remotePollEndpoint = remotePollEndpoint,
        sfxCue = sfxCue,
        transitionType = transitionType,
        trimStartMs = trimStartMs,
        trimEndMs = trimEndMs,
        audioOffsetMs = audioOffsetMs,
        narration = narration
    )

    companion object {
        fun fromShot(shot: StoryboardShot): SnapshotShotRecord = SnapshotShotRecord(
            id = shot.id,
            episodeId = shot.episodeId,
            projectId = shot.projectId,
            shotIndex = shot.shotIndex,
            scale = shot.scale.name,
            cameraMovement = shot.cameraMovement.name,
            characterIds = shot.characterIds,
            visualPrompt = shot.visualPrompt,
            dialogue = shot.dialogue,
            emotionMood = shot.emotionMood,
            durationSeconds = shot.durationSeconds,
            firstFrameUrl = shot.firstFrameUrl,
            lastFrameUrl = shot.lastFrameUrl,
            providerId = shot.providerId,
            modelName = shot.modelName,
            status = shot.status.name,
            progressPercent = shot.progressPercent,
            remoteTaskId = shot.remoteTaskId,
            remoteVideoUrl = shot.remoteVideoUrl,
            localVideoPath = shot.localVideoPath,
            errorMessage = shot.errorMessage,
            updatedAt = shot.updatedAt,
            sceneId = shot.sceneId,
            keyframeLocalPath = shot.keyframeLocalPath,
            localAudioPath = shot.localAudioPath,
            audioDurationMs = shot.audioDurationMs,
            lipSyncedVideoPath = shot.lipSyncedVideoPath,
            remotePollEndpoint = shot.remotePollEndpoint,
            sfxCue = shot.sfxCue,
            transitionType = shot.transitionType,
            trimStartMs = shot.trimStartMs,
            trimEndMs = shot.trimEndMs,
            audioOffsetMs = shot.audioOffsetMs,
            narration = shot.narration
        )
    }
}

/**
 * 章节分镜版本快照。
 */
@Serializable
data class EpisodeSnapshot(
    val id: String,
    val projectId: String,
    val episodeId: String,
    val label: String,
    val shotCount: Int,
    val totalDurationSeconds: Int,
    val createdAt: Long = System.currentTimeMillis(),
    val shots: List<SnapshotShotRecord> = emptyList(),
    // null denotes snapshots written before Take history was recorded.
    val takes: List<ShotTake>? = null
) {
    internal fun hasValidTakes(): Boolean {
        val records = takes ?: return true
        val shotIds = shots.mapTo(hashSetOf()) { it.id }
        val ids = hashSetOf<String>()
        val selected = hashSetOf<String>()
        return records.all { take ->
            take.projectId == projectId && take.shotId in shotIds && take.id.isNotBlank() &&
                ids.add(take.id) && (!take.isSelected || selected.add(take.shotId))
        }
    }
}

/**
 * 「章节分镜版本快照与一键回滚」端侧原子存储引擎。
 *
 * 按章节隔离文件存储（`snapshot_<safeEpisodeId>.json`），使用 [Mutex] 串行化并发读写，
 * 并通过同目录 `.tmp` + `fsync` + 原子替换落盘；遇到损坏 JSON 文件时安全降级为空列表。
 */
class EpisodeSnapshotStore(
    private val storageDir: File,
    private val maxSnapshotsPerEpisode: Int = 5
) {
    init {
        require(maxSnapshotsPerEpisode > 0) { "maxSnapshotsPerEpisode must be positive" }
    }

    suspend fun saveSnapshot(
        projectId: String,
        episodeId: String,
        label: String,
        shots: List<StoryboardShot>,
        preserveHistory: Boolean = false,
        takes: List<ShotTake>? = null,
        deferRetention: Boolean = false
    ): EpisodeSnapshot = withContext(Dispatchers.IO) {
        val normalizedProjectId = projectId.trim()
        val normalizedEpisodeId = episodeId.trim()
        val normalizedLabel = label.trim().ifEmpty { "分镜快照" }
        val file = snapshotFileFor(normalizedEpisodeId)
        ProjectSidecarRegistry.withCanonicalPathLock(file) {
            val existing = if (preserveHistory) {
                require(shots.all { it.projectId == normalizedProjectId && it.episodeId == normalizedEpisodeId }) {
                    "分镜与快照归属不符"
                }
                readCheckedLocked(file, normalizedProjectId, normalizedEpisodeId)
            } else readSnapshotsLocked(file)

            val now = System.currentTimeMillis()
            val maxExistingCreatedAt = existing.maxOfOrNull { it.createdAt } ?: 0L
            val createdAt = if (now <= maxExistingCreatedAt) maxExistingCreatedAt + 1L else now

            val snapshot = EpisodeSnapshot(
                id = UUID.randomUUID().toString(),
                projectId = normalizedProjectId,
                episodeId = normalizedEpisodeId,
                label = normalizedLabel,
                shotCount = shots.size,
                totalDurationSeconds = shots.sumOf { it.durationSeconds.coerceAtLeast(0) },
                createdAt = createdAt,
                shots = shots.map { SnapshotShotRecord.fromShot(it) },
                takes = takes
            )
            require(snapshot.hasValidTakes()) { "快照中的分镜版本归属或定稿异常" }

            val retained = (existing + snapshot)
                .sortedByDescending { it.createdAt }
                .let { if (deferRetention) it else it.take(maxSnapshotsPerEpisode) }

            writeSnapshotsAtomicallyLocked(file, retained)
            snapshot
        }
    }

    /** Only the completed Room transaction may evict an older snapshot. */
    internal suspend fun finishDeferredSnapshot(snapshot: EpisodeSnapshot, committed: Boolean) = withContext(Dispatchers.IO) {
        val file = snapshotFileFor(snapshot.episodeId)
        ProjectSidecarRegistry.withCanonicalPathLock(file) {
            val current = readCheckedLocked(file, snapshot.projectId, snapshot.episodeId)
            if (snapshot in current) {
                val retained = if (committed) current.sortedByDescending { it.createdAt }.take(maxSnapshotsPerEpisode)
                    else current.filterNot { it.id == snapshot.id }
                if (retained != current) writeSnapshotsAtomicallyLocked(file, retained)
            }
        }
    }

    suspend fun listSnapshots(episodeId: String): List<EpisodeSnapshot> = withContext(Dispatchers.IO) {
        val file = snapshotFileFor(episodeId.trim())
        ProjectSidecarRegistry.withCanonicalPathLock(file) {
            readSnapshotsLocked(file).sortedByDescending { it.createdAt }
        }
    }

    /** Cleanup and backup must distinguish a missing file from an unreadable reference list. */
    internal suspend fun snapshotsForReferences(projectId: String, episodeId: String): List<EpisodeSnapshot> =
        withContext(Dispatchers.IO) {
            val file = snapshotFileFor(episodeId)
            ProjectSidecarRegistry.withCanonicalPathLock(file) {
                readCheckedLocked(file, projectId, episodeId).sortedByDescending { it.createdAt }
            }
        }

    /** A structural edit migrates existing history; applying the normal save limit here would evict it. */
    internal suspend fun replaceChapterHistory(
        projectId: String, episodeId: String, expected: List<EpisodeSnapshot>, updated: List<EpisodeSnapshot>
    ) = withContext(Dispatchers.IO) {
        val file = snapshotFileFor(episodeId)
        ProjectSidecarRegistry.withCanonicalPathLock(file) {
            check(readCheckedLocked(file, projectId, episodeId).sortedByDescending { it.createdAt } == expected) {
                "章节快照已变更，请重试"
            }
            require(updated.all { snapshot ->
                snapshot.projectId == projectId && snapshot.episodeId == episodeId && snapshot.hasValidTakes() &&
                    snapshot.shotCount == snapshot.shots.size && snapshot.shots.all {
                        it.projectId == projectId && it.episodeId == episodeId
                    } && snapshot.shots.distinctBy { it.id }.size == snapshot.shots.size
            }) { "拆合章节快照归属异常" }
            if (updated.isEmpty()) {
                Files.deleteIfExists(file.toPath())
            } else {
                writeSnapshotsAtomicallyLocked(file, updated.sortedByDescending { it.createdAt })
            }
            Unit
        }
    }

    private fun readCheckedLocked(file: File, projectId: String, episodeId: String): List<EpisodeSnapshot> {
        if (Files.notExists(file.toPath())) return emptyList()
        val snapshots = snapshotJson.decodeFromString(snapshotListSerializer, file.readText())
        check(snapshots.all { snapshot ->
            snapshot.projectId == projectId && snapshot.episodeId == episodeId &&
                snapshot.shotCount == snapshot.shots.size && snapshot.hasValidTakes() &&
                snapshot.shots.all { it.projectId == projectId && it.episodeId == episodeId }
        }) { "章节快照不完整或归属异常，无法核对素材引用" }
        return snapshots
    }

    suspend fun getSnapshot(episodeId: String, snapshotId: String): EpisodeSnapshot? = withContext(Dispatchers.IO) {
        val file = snapshotFileFor(episodeId.trim())
        ProjectSidecarRegistry.withCanonicalPathLock(file) {
            readSnapshotsLocked(file).firstOrNull { it.id == snapshotId }
        }
    }

    suspend fun restoreShots(episodeId: String, snapshotId: String): List<StoryboardShot>? = withContext(Dispatchers.IO) {
        val file = snapshotFileFor(episodeId.trim())
        ProjectSidecarRegistry.withCanonicalPathLock(file) {
            val snapshot = readSnapshotsLocked(file).firstOrNull { it.id == snapshotId }
                ?: return@withCanonicalPathLock null
            snapshot.shots.map { it.toStoryboardShot() }
        }
    }

    suspend fun deleteSnapshot(episodeId: String, snapshotId: String): Boolean = withContext(Dispatchers.IO) {
        val file = snapshotFileFor(episodeId.trim())
        ProjectSidecarRegistry.withCanonicalPathLock(file) {
            val existing = readSnapshotsLocked(file)
            val remaining = existing.filterNot { it.id == snapshotId }
            if (remaining.size == existing.size) return@withCanonicalPathLock false

            if (remaining.isEmpty()) {
                deleteFileQuietlyLocked(file)
            } else {
                writeSnapshotsAtomicallyLocked(file, remaining.sortedByDescending { it.createdAt })
            }
            true
        }
    }

    suspend fun deleteSnapshotsForEpisode(episodeId: String) {
        withContext(Dispatchers.IO) {
            val file = snapshotFileFor(episodeId.trim())
            ProjectSidecarRegistry.withCanonicalPathLock(file) {
                deleteFileQuietlyLocked(file)
            }
        }
    }

    suspend fun deleteSnapshotsForProject(projectId: String) {
        withContext(Dispatchers.IO) {
            val normalizedProjectId = projectId.trim()
            if (!storageDir.exists() || !storageDir.isDirectory) return@withContext

            val files = storageDir.listFiles { candidate ->
                candidate.isFile &&
                    candidate.name.startsWith(FILE_PREFIX) &&
                    candidate.name.endsWith(FILE_SUFFIX)
            } ?: return@withContext

            for (file in files) {
                ProjectSidecarRegistry.withCanonicalPathLock(file) {
                    val existing = readSnapshotsLocked(file)
                    if (existing.isEmpty()) return@withCanonicalPathLock
                    val remaining = existing.filterNot { it.projectId == normalizedProjectId }
                    if (remaining.size != existing.size) {
                        if (remaining.isEmpty()) {
                            deleteFileQuietlyLocked(file)
                        } else {
                            writeSnapshotsAtomicallyLocked(file, remaining.sortedByDescending { it.createdAt })
                        }
                    }
                }
            }
        }
    }

    private fun snapshotFileFor(episodeId: String): File =
        File(storageDir, "$FILE_PREFIX${toSafeEpisodeId(episodeId)}$FILE_SUFFIX")

    private fun readSnapshotsLocked(file: File): List<EpisodeSnapshot> {
        if (!file.exists() || !file.isFile) return emptyList()
        return try {
            val raw = file.readText(Charsets.UTF_8)
            parseSnapshotsJson(raw)
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            emptyList()
        }
    }

    private fun writeSnapshotsAtomicallyLocked(targetFile: File, snapshots: List<EpisodeSnapshot>) {
        val parent = targetFile.parentFile
        if (parent != null && !parent.exists()) {
            parent.mkdirs()
        }
        val tmpFile = File(parent ?: File("."), "${targetFile.name}.${UUID.randomUUID().toString().take(8)}.tmp")
        val encodedBytes = encodeSnapshotsJson(snapshots).toByteArray(Charsets.UTF_8)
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
                    targetFile.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE
                )
            } catch (e: AtomicMoveNotSupportedException) {
                Files.move(
                    tmpFile.toPath(),
                    targetFile.toPath(),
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

    private fun deleteFileQuietlyLocked(targetFile: File) {
        try {
            if (targetFile.exists()) {
                targetFile.delete()
            }
            val tmpFile = File(targetFile.parentFile ?: File("."), "${targetFile.name}.tmp")
            if (tmpFile.exists()) {
                tmpFile.delete()
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
        }
    }

    companion object {
        private const val FILE_PREFIX = "snapshot_"
        private const val FILE_SUFFIX = ".json"
        private val SAFE_ID_REGEX = Regex("[^A-Za-z0-9_-]")

        private val snapshotJson = Json {
            ignoreUnknownKeys = true
            isLenient = true
            coerceInputValues = true
            encodeDefaults = true
        }

        private val snapshotListSerializer = ListSerializer(EpisodeSnapshot.serializer())

        fun toSafeEpisodeId(episodeId: String): String {
            val trimmed = episodeId.trim()
            if (trimmed.isEmpty()) return "unknown"
            val sanitized = SAFE_ID_REGEX.replace(trimmed, "_").take(64)
            return if (sanitized == trimmed) {
                sanitized
            } else {
                val suffix = trimmed.hashCode().toUInt().toString(16)
                "${sanitized.ifEmpty { "ep" }}_$suffix"
            }
        }

        fun parseSnapshotsJson(json: String): List<EpisodeSnapshot> {
            val trimmed = json.trim()
            if (trimmed.isEmpty()) return emptyList()
            return try {
                snapshotJson.decodeFromString(snapshotListSerializer, trimmed)
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                emptyList()
            }
        }

        fun encodeSnapshotsJson(snapshots: List<EpisodeSnapshot>): String =
            snapshotJson.encodeToString(snapshotListSerializer, snapshots)
    }
}
