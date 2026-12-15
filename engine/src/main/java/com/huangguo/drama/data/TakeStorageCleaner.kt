package com.huangguo.drama.data

import com.huangguo.drama.data.local.ShotTakeEntity
import com.huangguo.drama.data.local.StoryboardShotEntity
import com.huangguo.drama.domain.model.ShotStatus
import com.huangguo.drama.domain.model.ShotTake
import com.huangguo.drama.domain.model.StoryboardShot
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import java.io.File
import java.util.Locale

data class TakeCandidateInfo(
    val takeId: String,
    val videoPath: String,
    val providerName: String,
    val seed: Long?,
    val durationSec: Int,
    val costCny: Double,
    val qaScore: Int?,
    val fileSizeBytes: Long,
    val isCurrentFinal: Boolean,
    val createdAtMs: Long
)

data class TakeCleanupReport(
    val deletedCount: Int,
    val reclaimedBytes: Long,
    val keptVideoPath: String?
)

/**
 * 纯数据与本地存储清理工具，负责解析分镜多版本候选 Take 列表，
 * 以及在保护定稿与共享引用文件的前提下安全清理废弃 Take。
 */
object TakeStorageCleaner {

    private val metaJson = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    private data class ParsedTakeNoteMeta(
        val seed: Long? = null,
        val durationSec: Int? = null,
        val costCny: Double? = null,
        val qaScore: Int? = null
    )

    /**
     * 从真实的 Room 实体 [StoryboardShotEntity]、[ShotTakeEntity] 列表与磁盘侧车 [ShotTakeRecord]
     * 解析统一的候选版本信息列表。
     */
    fun parseCandidates(
        shot: StoryboardShotEntity,
        takes: List<ShotTakeEntity> = emptyList(),
        takeRecords: List<ShotTakeRecord> = emptyList()
    ): List<TakeCandidateInfo> {
        // Selection belongs to the historical Take. It can outlive a creative edit which
        // invalidated the shot, so only the live completed shot can identify a final.
        val completed = shot.statusName == ShotStatus.COMPLETED.name
        val currentLocal = shot.lipSyncedVideoPath.ifBlank { shot.localVideoPath }.trim()
        val currentPathKey = normalizeLocalPath(currentLocal)
        val result = mutableListOf<TakeCandidateInfo>()
        val seenTakeIds = LinkedHashSet<String>()
        val seenPathKeys = LinkedHashSet<String>()

        takes
            .filter { it.shotId.isBlank() || it.shotId == shot.id }
            .forEach { take ->
                val resolvedPath = take.localVideoPath.trim().ifBlank { take.remoteVideoUrl.trim() }
                val pathKey = normalizeLocalPath(resolvedPath)
                val meta = parseTakeNoteMetadata(take.note)
                val providerLabel = take.modelName.trim()
                    .ifBlank { take.providerId.trim() }
                    .ifBlank { shot.modelName.trim().ifBlank { shot.providerId.trim() } }
                    .ifBlank { "未知模型" }
                val isFinal = completed && if (currentLocal.isNotEmpty()) {
                    currentPathKey != null && pathKey == currentPathKey
                } else {
                    take.localVideoPath.isBlank() && shot.remoteVideoUrl.isNotBlank() &&
                        take.remoteVideoUrl.trim() == shot.remoteVideoUrl.trim()
                }

                if (seenTakeIds.add(take.id)) {
                    if (pathKey != null) seenPathKeys.add(pathKey)
                    result += TakeCandidateInfo(
                        takeId = take.id,
                        videoPath = resolvedPath,
                        providerName = providerLabel,
                        seed = meta.seed,
                        durationSec = (meta.durationSec ?: shot.durationSeconds).coerceAtLeast(0),
                        costCny = (meta.costCny ?: 0.0).coerceAtLeast(0.0),
                        qaScore = meta.qaScore?.coerceIn(0, 100),
                        fileSizeBytes = resolveLocalFileSize(resolvedPath),
                        isCurrentFinal = isFinal,
                        createdAtMs = take.createdAt
                    )
                }
            }

        takeRecords.forEachIndexed { index, record ->
            val trimmedPath = record.filePath.trim()
            if (trimmedPath.isEmpty()) return@forEachIndexed
            val pathKey = normalizeLocalPath(trimmedPath)
            if (pathKey != null && pathKey in seenPathKeys) return@forEachIndexed
            if (pathKey != null) seenPathKeys.add(pathKey)

            val candidateId = "disk_${shot.id}_${record.createdAtEpochMs}_$index"
            if (seenTakeIds.add(candidateId)) {
                val isFinal = completed && currentPathKey != null && pathKey == currentPathKey
                result += TakeCandidateInfo(
                    takeId = candidateId,
                    videoPath = trimmedPath,
                    providerName = shot.modelName.trim()
                        .ifBlank { shot.providerId.trim() }
                        .ifBlank { "历史归档" },
                    seed = null,
                    durationSec = shot.durationSeconds.coerceAtLeast(0),
                    costCny = 0.0,
                    qaScore = null,
                    fileSizeBytes = resolveLocalFileSize(trimmedPath),
                    isCurrentFinal = isFinal,
                    createdAtMs = record.createdAtEpochMs
                )
            }
        }

        // 若分镜当前定稿视频不在 takes / takeRecords 中，自动补齐为当前定稿候选
        if (completed && currentLocal.isNotEmpty() && (currentPathKey == null || currentPathKey !in seenPathKeys)) {
            val currentId = "current_${shot.id}"
            if (seenTakeIds.add(currentId)) {
                result += TakeCandidateInfo(
                    takeId = currentId,
                    videoPath = currentLocal,
                    providerName = shot.modelName.trim()
                        .ifBlank { shot.providerId.trim() }
                        .ifBlank { "当前定稿" },
                    seed = null,
                    durationSec = shot.durationSeconds.coerceAtLeast(0),
                    costCny = 0.0,
                    qaScore = null,
                    fileSizeBytes = resolveLocalFileSize(currentLocal),
                    isCurrentFinal = true,
                    createdAtMs = shot.updatedAt
                )
            }
        }

        // 确保至多只有一个定稿标记；若多个标记为 true，仅保留匹配 currentLocal 或最新的一条
        val normalized = normalizeFinalFlags(result, currentPathKey)
        return normalized.sortedWith(
            compareByDescending<TakeCandidateInfo> { it.isCurrentFinal }
                .thenByDescending { it.createdAtMs }
                .thenBy { it.takeId }
        )
    }

    /**
     * 领域模型 [StoryboardShot] / [ShotTake] 便捷重载。
     */
    fun parseCandidates(
        shot: StoryboardShot,
        takes: List<ShotTake> = emptyList(),
        takeRecords: List<ShotTakeRecord> = emptyList()
    ): List<TakeCandidateInfo> {
        val shotEntity = StoryboardShotEntity(
            id = shot.id,
            episodeId = shot.episodeId,
            projectId = shot.projectId,
            shotIndex = shot.shotIndex,
            scaleName = shot.scale.name,
            cameraMovementName = shot.cameraMovement.name,
            characterIdsJson = "[]",
            visualPrompt = shot.visualPrompt,
            dialogue = shot.dialogue,
            emotionMood = shot.emotionMood,
            durationSeconds = shot.durationSeconds,
            firstFrameUrl = shot.firstFrameUrl,
            lastFrameUrl = shot.lastFrameUrl,
            providerId = shot.providerId,
            modelName = shot.modelName,
            statusName = shot.status.name,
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
        val takeEntities = takes.map { take ->
            ShotTakeEntity(
                id = take.id,
                shotId = take.shotId,
                projectId = take.projectId,
                providerId = take.providerId,
                modelName = take.modelName,
                remoteVideoUrl = take.remoteVideoUrl,
                localVideoPath = take.localVideoPath,
                isSelected = take.isSelected,
                createdAt = take.createdAt,
                note = take.note
            )
        }
        return parseCandidates(shotEntity, takeEntities, takeRecords)
    }

    /**
     * 安全删除非 [keepTakeId] 且未被其他位置引用的本地废弃 Take 视频文件，
     * 保持原有 [StoryboardShotEntity] 不变，返回清理报告 [TakeCleanupReport]。
     */
    fun cleanupObsoleteTakes(
        shot: StoryboardShotEntity,
        candidates: List<TakeCandidateInfo>,
        keepTakeId: String,
        protectedPaths: Set<String> = emptySet()
    ): Pair<StoryboardShotEntity, TakeCleanupReport> {
        val keptCandidate = candidates.firstOrNull { it.takeId == keepTakeId && it.isCurrentFinal }
            ?.takeIf { candidate ->
                if (shot.statusName != ShotStatus.COMPLETED.name) return@takeIf false
                val path = normalizeLocalPath(candidate.videoPath)
                if (path != null) {
                    (path == normalizeLocalPath(shot.localVideoPath) || path == normalizeLocalPath(shot.lipSyncedVideoPath)) &&
                        resolveLocalFileSize(candidate.videoPath) > 0L
                } else {
                    shot.localVideoPath.isBlank() && shot.lipSyncedVideoPath.isBlank() &&
                        shot.remoteVideoUrl.isNotBlank() && candidate.videoPath.trim() == shot.remoteVideoUrl.trim()
                }
            }
            ?: return shot to TakeCleanupReport(
                deletedCount = 0,
                reclaimedBytes = 0L,
                keptVideoPath = shot.localVideoPath.trim().takeIf { it.isNotEmpty() }
            )

        val protectedCanonicalPaths = buildProtectedPathSet(
            keptVideoPath = keptCandidate.videoPath,
            extraProtectedPaths = protectedPaths + setOf(
                shot.localVideoPath,
                shot.lipSyncedVideoPath,
                shot.keyframeLocalPath,
                shot.localAudioPath
            )
        )

        var deletedCount = 0
        var reclaimedBytes = 0L
        val deletedPathKeys = LinkedHashSet<String>()

        candidates
            .filter { it.takeId != keepTakeId }
            .forEach { obsolete ->
                val rawPath = obsolete.videoPath.trim()
                if (!isLocalFilesystemPath(rawPath)) return@forEach
                val pathKey = normalizeLocalPath(rawPath) ?: return@forEach
                if (pathKey in protectedCanonicalPaths) return@forEach
                if (!deletedPathKeys.add(pathKey)) return@forEach

                val file = File(rawPath)
                if (file.exists() && file.isFile) {
                    val fileSize = file.length().coerceAtLeast(0L)
                    val deleted = runCatching { file.delete() }.getOrDefault(false)
                    if (deleted) {
                        deletedCount += 1
                        reclaimedBytes += fileSize
                    }
                }
            }

        val keptPath = keptCandidate.videoPath.trim().takeIf { it.isNotEmpty() }
        return shot to TakeCleanupReport(
            deletedCount = deletedCount,
            reclaimedBytes = reclaimedBytes,
            keptVideoPath = keptPath
        )
    }

    /**
     * 领域模型 [StoryboardShot] 便捷重载。
     */
    fun cleanupObsoleteTakes(
        shot: StoryboardShot,
        candidates: List<TakeCandidateInfo>,
        keepTakeId: String,
        protectedPaths: Set<String> = emptySet()
    ): Pair<StoryboardShot, TakeCleanupReport> {
        val shotEntity = StoryboardShotEntity(
            id = shot.id,
            episodeId = shot.episodeId,
            projectId = shot.projectId,
            shotIndex = shot.shotIndex,
            scaleName = shot.scale.name,
            cameraMovementName = shot.cameraMovement.name,
            characterIdsJson = "[]",
            visualPrompt = shot.visualPrompt,
            dialogue = shot.dialogue,
            emotionMood = shot.emotionMood,
            durationSeconds = shot.durationSeconds,
            firstFrameUrl = shot.firstFrameUrl,
            lastFrameUrl = shot.lastFrameUrl,
            providerId = shot.providerId,
            modelName = shot.modelName,
            statusName = shot.status.name,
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
        val (_, report) = cleanupObsoleteTakes(
            shot = shotEntity,
            candidates = candidates,
            keepTakeId = keepTakeId,
            protectedPaths = protectedPaths
        )
        return shot to report
    }

    /**
     * 计算若保留 [keepTakeId]，清理其余废弃 Take 可释放的估算字节数（自动去重与排除受保护路径）。
     */
    fun estimateReclaimableBytes(
        candidates: List<TakeCandidateInfo>,
        keepTakeId: String,
        protectedPaths: Set<String> = emptySet()
    ): Long {
        val kept = candidates.firstOrNull { it.takeId == keepTakeId && it.isCurrentFinal } ?: return 0L
        val protectedCanonicalPaths = buildProtectedPathSet(
            keptVideoPath = kept.videoPath,
            extraProtectedPaths = protectedPaths
        )
        val countedPathKeys = LinkedHashSet<String>()
        var totalBytes = 0L

        candidates
            .filter { it.takeId != keepTakeId }
            .forEach { candidate ->
                val rawPath = candidate.videoPath.trim()
                val pathKey = normalizeLocalPath(rawPath)
                if (pathKey != null) {
                    if (pathKey in protectedCanonicalPaths) return@forEach
                    if (!countedPathKeys.add(pathKey)) return@forEach
                }
                val diskSize = resolveLocalFileSize(rawPath)
                val effectiveSize = if (diskSize > 0L) diskSize else candidate.fileSizeBytes.coerceAtLeast(0L)
                totalBytes += effectiveSize
            }
        return totalBytes
    }

    fun formatMegabytes(bytes: Long): String {
        val safeBytes = bytes.coerceAtLeast(0L)
        val mb = safeBytes.toDouble() / (1024.0 * 1024.0)
        return String.format(Locale.US, "%.1f MB", mb)
    }

    fun formatFileSize(bytes: Long): String {
        val safeBytes = bytes.coerceAtLeast(0L)
        return when {
            safeBytes >= 1024L * 1024L -> String.format(Locale.US, "%.1f MB", safeBytes / (1024.0 * 1024.0))
            safeBytes >= 1024L -> String.format(Locale.US, "%.1f KB", safeBytes / 1024.0)
            else -> "$safeBytes B"
        }
    }

    private fun parseTakeNoteMetadata(note: String): ParsedTakeNoteMeta {
        val trimmed = note.trim()
        if (trimmed.isEmpty()) return ParsedTakeNoteMeta()

        if (trimmed.startsWith("{") && trimmed.endsWith("}")) {
            val parsedObj = runCatching {
                metaJson.parseToJsonElement(trimmed) as? JsonObject
            }.getOrNull()
            if (parsedObj != null) {
                val seed = (parsedObj["seed"] as? JsonPrimitive)?.longOrNull
                val durationSec = (parsedObj["durationSec"] as? JsonPrimitive)?.intOrNull
                    ?: (parsedObj["duration"] as? JsonPrimitive)?.intOrNull
                val costCny = (parsedObj["costCny"] as? JsonPrimitive)?.doubleOrNull
                    ?: (parsedObj["cost"] as? JsonPrimitive)?.doubleOrNull
                val qaScore = (parsedObj["qaScore"] as? JsonPrimitive)?.intOrNull
                    ?: (parsedObj["qa"] as? JsonPrimitive)?.intOrNull
                return ParsedTakeNoteMeta(
                    seed = seed,
                    durationSec = durationSec,
                    costCny = costCny,
                    qaScore = qaScore
                )
            }
        }

        val seed = Regex("""(?i)\bseed\s*[=:]\s*(-?\d+)""").find(trimmed)?.groupValues?.getOrNull(1)?.toLongOrNull()
        val duration = Regex("""(?i)\b(?:durationSec|duration)\s*[=:]\s*(\d+)""").find(trimmed)?.groupValues?.getOrNull(1)?.toIntOrNull()
        val cost = Regex("""(?i)\b(?:costCny|cost)\s*[=:]\s*(\d+(?:\.\d+)?)""").find(trimmed)?.groupValues?.getOrNull(1)?.toDoubleOrNull()
        val qa = Regex("""(?i)\b(?:qaScore|qa)\s*[=:]\s*(\d+)""").find(trimmed)?.groupValues?.getOrNull(1)?.toIntOrNull()
        return ParsedTakeNoteMeta(
            seed = seed,
            durationSec = duration,
            costCny = cost,
            qaScore = qa
        )
    }

    private fun normalizeFinalFlags(
        candidates: List<TakeCandidateInfo>,
        currentPathKey: String?
    ): List<TakeCandidateInfo> {
        val finalIndices = candidates.indices.filter { candidates[it].isCurrentFinal }
        if (finalIndices.size <= 1) return candidates

        val preferredIndex = finalIndices.firstOrNull { idx ->
            currentPathKey != null && normalizeLocalPath(candidates[idx].videoPath) == currentPathKey
        } ?: finalIndices.maxByOrNull { candidates[it].createdAtMs } ?: finalIndices.first()

        return candidates.mapIndexed { idx, item ->
            item.copy(isCurrentFinal = idx == preferredIndex)
        }
    }

    private fun buildProtectedPathSet(
        keptVideoPath: String,
        extraProtectedPaths: Set<String>
    ): Set<String> = buildSet {
        normalizeLocalPath(keptVideoPath)?.let { add(it) }
        extraProtectedPaths.forEach { path ->
            normalizeLocalPath(path)?.let { add(it) }
        }
    }

    private fun isLocalFilesystemPath(path: String): Boolean {
        if (path.isBlank()) return false
        val lower = path.lowercase(Locale.US)
        if (lower.startsWith("http://") || lower.startsWith("https://") || lower.startsWith("content://")) {
            return false
        }
        return true
    }

    private fun normalizeLocalPath(path: String): String? {
        val trimmed = path.trim()
        if (!isLocalFilesystemPath(trimmed)) return null
        return runCatching { File(trimmed).canonicalPath }
            .getOrElse { File(trimmed).absolutePath }
    }

    private fun resolveLocalFileSize(path: String): Long {
        val trimmed = path.trim()
        if (!isLocalFilesystemPath(trimmed)) return 0L
        val file = File(trimmed)
        return if (file.exists() && file.isFile) file.length().coerceAtLeast(0L) else 0L
    }
}
