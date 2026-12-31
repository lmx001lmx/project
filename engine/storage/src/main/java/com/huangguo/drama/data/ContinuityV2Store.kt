package com.huangguo.drama.data

import android.content.Context
import com.huangguo.drama.domain.model.ArcBaselineCheckpoint
import com.huangguo.drama.domain.model.ChapterContinuityEvents
import com.huangguo.drama.domain.model.CharacterContinuityProfile
import com.huangguo.drama.domain.model.ContinuityV2ProjectSnapshot
import com.huangguo.drama.domain.model.ForeshadowingEntry
import com.huangguo.drama.domain.model.SceneSpatialAnchor
import com.huangguo.drama.domain.model.ShotContinuityOverride
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileOutputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.Instant
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * 跨章连续性 V2 原子侧车 JSON 存储引擎（零 Room 数据库 Schema 迁移）。
 *
 * 按项目隔离存储于 `filesDir/continuity_v2/continuity_v2_<safeProjectId>.json`，
 * 使用同目录 `.tmp` + `fsync` + `ATOMIC_MOVE` 保证落盘原子性；若文件损坏则隔离为 `.corrupt.*`
 * 并安全回退为空快照，绝不静默丢弃或抛出解析异常阻断主流程。
 */
class ContinuityV2Store(private val baseDir: File) {

    constructor(context: Context) : this(File(context.filesDir, DEFAULT_SUBDIR))

    private data class CachedSnapshot(
        val lastModifiedInstant: Instant?,
        val fileLength: Long,
        val snapshot: ContinuityV2ProjectSnapshot
    )

    private val lock = Any()
    private val memoryCache = HashMap<String, CachedSnapshot>()

    fun hasSnapshot(projectId: String): Boolean = synchronized(lock) {
        val normalizedProjectId = projectId.trim()
        if (normalizedProjectId.isEmpty()) return@synchronized false
        val file = storeFileFor(normalizedProjectId)
        file.exists() && file.isFile
    }

    fun loadSnapshot(projectId: String): ContinuityV2ProjectSnapshot = synchronized(lock) {
        val normalizedProjectId = projectId.trim()
        if (normalizedProjectId.isEmpty()) {
            return@synchronized ContinuityV2ProjectSnapshot(projectId = "")
        }
        readSnapshotLocked(storeFileFor(normalizedProjectId), normalizedProjectId)
    }

    fun saveSnapshot(snapshot: ContinuityV2ProjectSnapshot) = synchronized(lock) {
        val normalizedProjectId = snapshot.projectId.trim()
        require(normalizedProjectId.isNotEmpty()) { "projectId 不能为空" }
        val normalized = snapshot.copy(
            projectId = normalizedProjectId,
            visualStandards = snapshot.visualStandards.copy(projectId = normalizedProjectId),
            updatedAtMs = if (snapshot.updatedAtMs > 0L) snapshot.updatedAtMs else System.currentTimeMillis()
        )
        writeSnapshotAtomicallyLocked(storeFileFor(normalizedProjectId), normalized)
    }

    /** 原子化读-改-写，避免高并发（如 16 路并行改写）下的 TOCTOU 竞态与多轮重复 fsync。 */
    fun mutateSnapshot(
        projectId: String,
        transform: (ContinuityV2ProjectSnapshot) -> ContinuityV2ProjectSnapshot
    ): ContinuityV2ProjectSnapshot = synchronized(lock) {
        val normalizedProjectId = projectId.trim()
        require(normalizedProjectId.isNotEmpty()) { "projectId 不能为空" }
        val file = storeFileFor(normalizedProjectId)
        val current = readSnapshotLocked(file, normalizedProjectId, failOnIoError = true)
        val mutated = transform(current)
        val normalized = mutated.copy(
            projectId = normalizedProjectId,
            visualStandards = mutated.visualStandards.copy(projectId = normalizedProjectId),
            updatedAtMs = System.currentTimeMillis()
        )
        writeSnapshotAtomicallyLocked(file, normalized)
        normalized
    }

    /** 删除项目的 V2 侧车快照及 .corrupt.* 隔离文件，并清理内存缓存。 */
    fun deleteSnapshot(projectId: String) {
        val normalizedProjectId = projectId.trim()
        if (normalizedProjectId.isEmpty()) return
        val cacheKey: String
        synchronized(lock) {
            val file = storeFileFor(normalizedProjectId)
            cacheKey = file.absolutePath
            memoryCache.remove(cacheKey)
            runCatching { if (file.exists()) file.delete() }
            val corruptPrefix = "${file.name}.corrupt."
            baseDir.listFiles()?.filter { it.isFile && it.name.startsWith(corruptPrefix) }?.forEach {
                runCatching { it.delete() }
            }
        }
        // 在释放 this.lock 后清理其他实例缓存，避免并发 deleteSnapshot 触发 AB-BA 死锁
        sharedInstances.values.forEach { other ->
            if (other !== this) {
                synchronized(other.lock) { other.memoryCache.remove(cacheKey) }
            }
        }
    }

    /** 章节重排时同步重映射话数，并返回可用于回滚的恢复函数。 */
    fun reorderEpisodes(
        projectId: String,
        oldNumbersInNewOrder: List<Int>
    ): () -> Unit = synchronized(lock) {
        val normalizedProjectId = projectId.trim()
        if (normalizedProjectId.isEmpty() || oldNumbersInNewOrder.isEmpty()) return@synchronized {}
        val file = storeFileFor(normalizedProjectId)
        if (!file.exists() || !file.isFile) return@synchronized {}
        val previous = readSnapshotLocked(file, normalizedProjectId, failOnIoError = true)
        val oldToNew = HashMap<Int, Int>(oldNumbersInNewOrder.size)
        val newToOld = HashMap<Int, Int>(oldNumbersInNewOrder.size)
        oldNumbersInNewOrder.forEachIndexed { idx, oldEp ->
            val newEp = idx + 1
            oldToNew[oldEp] = newEp
            newToOld[newEp] = oldEp
        }
        fun applyMapping(src: ContinuityV2ProjectSnapshot, mapping: Map<Int, Int>): ContinuityV2ProjectSnapshot {
            fun remap(ep: Int): Int = mapping[ep] ?: ep
            return src.copy(
                chapters = src.chapters.map { ch ->
                    ch.copy(
                        episodeNumber = remap(ch.episodeNumber),
                        events = ch.events.map { ev -> ev.copy(episodeNumber = remap(ev.episodeNumber)) }
                    )
                }.sortedWith(compareBy<ChapterContinuityEvents>({ it.episodeNumber }, { it.sourceChapterId }, { it.episodeId })),
                baselines = src.baselines.map { cp ->
                    cp.copy(effectiveFromEpisode = remap(cp.effectiveFromEpisode))
                }.sortedWith(compareBy<ArcBaselineCheckpoint>({ it.effectiveFromEpisode }, { it.updatedAtMs }, { it.id })),
                shotOverrides = src.shotOverrides.map { ov ->
                    ov.copy(episodeNumber = remap(ov.episodeNumber))
                }.sortedWith(compareBy<ShotContinuityOverride>({ it.episodeNumber }, { it.shotIndex }, { it.updatedAtMs }, { it.id })),
                foreshadowings = src.foreshadowings.map { fs ->
                    fs.copy(
                        plantedEpisode = remap(fs.plantedEpisode),
                        resolvedEpisode = fs.resolvedEpisode?.let(::remap)
                    )
                }.sortedWith(compareBy<ForeshadowingEntry>({ it.plantedEpisode }, { it.id })),
                updatedAtMs = System.currentTimeMillis()
            )
        }
        writeSnapshotAtomicallyLocked(file, applyMapping(previous, oldToNew))
        return@synchronized {
            mutateSnapshot(normalizedProjectId) { latest ->
                applyMapping(latest, newToOld)
            }
        }
    }

    fun upsertChapterEvents(projectId: String, chapter: ChapterContinuityEvents) = synchronized(lock) {
        val normalizedProjectId = projectId.trim()
        require(normalizedProjectId.isNotEmpty()) { "projectId 不能为空" }
        val file = storeFileFor(normalizedProjectId)
        val current = readSnapshotLocked(file, normalizedProjectId, failOnIoError = true)
        val now = if (chapter.updatedAtMs > 0L) chapter.updatedAtMs else System.currentTimeMillis()
        val normalizedChapter = chapter.copy(
            projectId = normalizedProjectId,
            updatedAtMs = now
        )
        val remaining = current.chapters.filterNot { existing ->
            if (normalizedChapter.episodeId.isNotBlank() && existing.episodeId.isNotBlank()) {
                existing.episodeId == normalizedChapter.episodeId
            } else {
                existing.sourceChapterId == normalizedChapter.sourceChapterId &&
                    existing.episodeNumber == normalizedChapter.episodeNumber
            }
        }
        val sortedChapters = (remaining + normalizedChapter).sortedWith(
            compareBy<ChapterContinuityEvents>(
                { it.episodeNumber },
                { it.sourceChapterId },
                { it.episodeId }
            )
        )
        val updated = current.copy(
            chapters = sortedChapters,
            updatedAtMs = System.currentTimeMillis()
        )
        writeSnapshotAtomicallyLocked(file, updated)
    }

    fun upsertShotOverride(projectId: String, override: ShotContinuityOverride) = synchronized(lock) {
        val normalizedProjectId = projectId.trim()
        require(normalizedProjectId.isNotEmpty()) { "projectId 不能为空" }
        val file = storeFileFor(normalizedProjectId)
        val current = readSnapshotLocked(file, normalizedProjectId, failOnIoError = true)
        val normalizedId = override.id.trim().ifEmpty { UUID.randomUUID().toString() }
        val normalizedOverride = override.copy(
            id = normalizedId,
            projectId = normalizedProjectId,
            updatedAtMs = if (override.updatedAtMs > 0L) override.updatedAtMs else System.currentTimeMillis()
        )
        val sortedOverrides = (current.shotOverrides.filterNot { it.id == normalizedId } + normalizedOverride)
            .sortedWith(
                compareBy<ShotContinuityOverride>(
                    { it.episodeNumber },
                    { it.shotIndex },
                    { it.updatedAtMs },
                    { it.id }
                )
            )
        val updated = current.copy(
            shotOverrides = sortedOverrides,
            updatedAtMs = System.currentTimeMillis()
        )
        writeSnapshotAtomicallyLocked(file, updated)
    }

    fun removeShotOverride(projectId: String, overrideId: String) = synchronized(lock) {
        val normalizedProjectId = projectId.trim()
        val normalizedId = overrideId.trim()
        if (normalizedProjectId.isEmpty() || normalizedId.isEmpty()) return@synchronized
        val file = storeFileFor(normalizedProjectId)
        if (!file.exists() || !file.isFile) return@synchronized
        val current = readSnapshotLocked(file, normalizedProjectId, failOnIoError = true)
        val filtered = current.shotOverrides.filterNot { it.id == normalizedId }
        if (filtered.size == current.shotOverrides.size) return@synchronized
        val updated = current.copy(
            shotOverrides = filtered,
            updatedAtMs = System.currentTimeMillis()
        )
        writeSnapshotAtomicallyLocked(file, updated)
    }

    fun saveArcBaseline(projectId: String, baseline: ArcBaselineCheckpoint) = synchronized(lock) {
        val normalizedProjectId = projectId.trim()
        require(normalizedProjectId.isNotEmpty()) { "projectId 不能为空" }
        val file = storeFileFor(normalizedProjectId)
        val current = readSnapshotLocked(file, normalizedProjectId, failOnIoError = true)
        val normalizedId = baseline.id.trim().ifEmpty { UUID.randomUUID().toString() }
        val normalizedBaseline = baseline.copy(
            id = normalizedId,
            projectId = normalizedProjectId,
            updatedAtMs = if (baseline.updatedAtMs > 0L) baseline.updatedAtMs else System.currentTimeMillis()
        )
        val sortedBaselines = (current.baselines.filterNot { it.id == normalizedId } + normalizedBaseline)
            .sortedWith(
                compareBy<ArcBaselineCheckpoint>(
                    { it.effectiveFromEpisode },
                    { it.updatedAtMs },
                    { it.id }
                )
            )
        val updated = current.copy(
            baselines = sortedBaselines,
            updatedAtMs = System.currentTimeMillis()
        )
        writeSnapshotAtomicallyLocked(file, updated)
    }

    fun upsertCharacterProfile(projectId: String, profile: CharacterContinuityProfile) = synchronized(lock) {
        val normalizedProjectId = projectId.trim()
        val normalizedCharId = profile.characterId.trim()
        require(normalizedProjectId.isNotEmpty()) { "projectId 不能为空" }
        require(normalizedCharId.isNotEmpty()) { "characterId 不能为空" }
        val file = storeFileFor(normalizedProjectId)
        val current = readSnapshotLocked(file, normalizedProjectId, failOnIoError = true)
        val normalizedProfile = profile.copy(characterId = normalizedCharId)
        val sortedProfiles = (current.characterProfiles.filterNot { it.characterId == normalizedCharId } + normalizedProfile)
            .sortedBy { it.characterId }
        val updated = current.copy(
            characterProfiles = sortedProfiles,
            updatedAtMs = System.currentTimeMillis()
        )
        writeSnapshotAtomicallyLocked(file, updated)
    }

    fun upsertSceneSpatialAnchor(projectId: String, anchor: SceneSpatialAnchor) = synchronized(lock) {
        val normalizedProjectId = projectId.trim()
        val normalizedSceneId = anchor.sceneId.trim()
        require(normalizedProjectId.isNotEmpty()) { "projectId 不能为空" }
        require(normalizedSceneId.isNotEmpty()) { "sceneId 不能为空" }
        val file = storeFileFor(normalizedProjectId)
        val current = readSnapshotLocked(file, normalizedProjectId, failOnIoError = true)
        val cleanAnchor = anchor.copy(
            sceneId = normalizedSceneId,
            sceneName = anchor.sceneName.trim(),
            leftAnchorProps = anchor.leftAnchorProps.trim(),
            rightAnchorProps = anchor.rightAnchorProps.trim(),
            centerOrTableProps = anchor.centerOrTableProps.trim(),
            fixedLightSource = anchor.fixedLightSource.trim(),
            updatedAtMs = if (anchor.updatedAtMs > 0L) anchor.updatedAtMs else System.currentTimeMillis()
        )
        val sortedAnchors = (current.sceneSpatialAnchors.filterNot { it.sceneId == normalizedSceneId } + cleanAnchor)
            .sortedBy { it.sceneId }
        val updated = current.copy(
            sceneSpatialAnchors = sortedAnchors,
            updatedAtMs = System.currentTimeMillis()
        )
        writeSnapshotAtomicallyLocked(file, updated)
    }

    fun upsertForeshadowing(projectId: String, entry: ForeshadowingEntry) = synchronized(lock) {
        val normalizedProjectId = projectId.trim()
        require(normalizedProjectId.isNotEmpty()) { "projectId 不能为空" }
        val file = storeFileFor(normalizedProjectId)
        val current = readSnapshotLocked(file, normalizedProjectId, failOnIoError = true)
        val normalizedId = entry.id.trim().ifEmpty { UUID.randomUUID().toString() }
        val normalizedEntry = entry.copy(
            id = normalizedId,
            projectId = normalizedProjectId
        )
        val sortedEntries = (current.foreshadowings.filterNot { it.id == normalizedId } + normalizedEntry)
            .sortedWith(compareBy<ForeshadowingEntry>({ it.plantedEpisode }, { it.id }))
        val updated = current.copy(
            foreshadowings = sortedEntries,
            updatedAtMs = System.currentTimeMillis()
        )
        writeSnapshotAtomicallyLocked(file, updated)
    }

    private fun storeFileFor(projectId: String): File =
        File(baseDir, "$FILE_PREFIX${ContinuityStateStore.toSafeProjectId(projectId)}$FILE_SUFFIX")

    private fun readSnapshotLocked(file: File, fallbackProjectId: String, failOnIoError: Boolean = false): ContinuityV2ProjectSnapshot {
        val cacheKey = file.absolutePath
        if (!file.exists() || !file.isFile) {
            memoryCache.remove(cacheKey)
            return ContinuityV2ProjectSnapshot(projectId = fallbackProjectId)
        }
        val currentMtime = lastModifiedInstantOf(file)
        val currentLength = file.length()
        val cached = memoryCache[cacheKey]
        if (cached != null &&
            cached.lastModifiedInstant == currentMtime &&
            cached.fileLength == currentLength
        ) {
            return cached.snapshot
        }
        val raw = try {
            file.readText(Charsets.UTF_8)
        } catch (err: java.io.IOException) {
            if (cached != null) return cached.snapshot
            if (failOnIoError) throw err
            return ContinuityV2ProjectSnapshot(projectId = fallbackProjectId)
        }
        val decoded = parseSnapshotJsonOrNull(raw, fallbackProjectId)
        if (decoded == null) {
            quarantineCorruptFileQuietly(file)
            memoryCache.remove(cacheKey)
            return ContinuityV2ProjectSnapshot(projectId = fallbackProjectId)
        }
        memoryCache[cacheKey] = CachedSnapshot(
            lastModifiedInstant = currentMtime,
            fileLength = currentLength,
            snapshot = decoded
        )
        return decoded
    }

    private fun writeSnapshotAtomicallyLocked(
        targetFile: File,
        snapshot: ContinuityV2ProjectSnapshot
    ) {
        val parent = targetFile.parentFile
        if (parent != null && !parent.exists()) {
            parent.mkdirs()
        }
        val tmpFile = File(
            parent ?: File("."),
            "${targetFile.name}.${System.nanoTime()}.${UUID.randomUUID().toString().take(8)}.tmp"
        )
        val encodedBytes = jsonCodec.encodeToString(ContinuityV2ProjectSnapshot.serializer(), snapshot)
            .toByteArray(Charsets.UTF_8)
        try {
            FileOutputStream(tmpFile).use { fos ->
                fos.write(encodedBytes)
                fos.flush()
                try {
                    fos.fd.sync()
                } catch (_: Exception) {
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
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(
                    tmpFile.toPath(),
                    targetFile.toPath(),
                    StandardCopyOption.REPLACE_EXISTING
                )
            }
            memoryCache[targetFile.absolutePath] = CachedSnapshot(
                lastModifiedInstant = lastModifiedInstantOf(targetFile),
                fileLength = targetFile.length(),
                snapshot = snapshot
            )
        } catch (e: Exception) {
            try {
                if (tmpFile.exists()) {
                    tmpFile.delete()
                }
            } catch (_: Exception) {
                // ignore cleanup failure
            }
            throw e
        }
    }

    private fun quarantineCorruptFileQuietly(file: File) {
        if (!file.exists() || !file.isFile) return
        val quarantineTarget = File(
            file.parentFile ?: File("."),
            "${file.name}.corrupt.${System.currentTimeMillis()}"
        )
        try {
            try {
                Files.move(
                    file.toPath(),
                    quarantineTarget.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE
                )
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(
                    file.toPath(),
                    quarantineTarget.toPath(),
                    StandardCopyOption.REPLACE_EXISTING
                )
            }
        } catch (_: Exception) {
            runCatching { file.renameTo(quarantineTarget) }
        }
    }

    private fun lastModifiedInstantOf(file: File): Instant? =
        runCatching { Files.getLastModifiedTime(file.toPath()).toInstant() }.getOrNull()

    companion object {
        const val DEFAULT_SUBDIR = "continuity_v2"
        private const val FILE_PREFIX = "continuity_v2_"
        private const val FILE_SUFFIX = ".json"

        private val sharedInstances = ConcurrentHashMap<String, ContinuityV2Store>()

        fun shared(baseDir: File): ContinuityV2Store {
            val canonicalKey = runCatching { baseDir.canonicalPath }.getOrElse { baseDir.absolutePath }
            return sharedInstances.computeIfAbsent(canonicalKey) {
                ContinuityV2Store(baseDir)
            }
        }

        fun shared(context: Context): ContinuityV2Store =
            shared(File(context.filesDir, DEFAULT_SUBDIR))

        private val jsonCodec = Json {
            prettyPrint = true
            ignoreUnknownKeys = true
            encodeDefaults = true
            coerceInputValues = true
        }

        internal fun parseSnapshotJsonOrNull(
            raw: String,
            fallbackProjectId: String
        ): ContinuityV2ProjectSnapshot? {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) return null
            return try {
                val decoded = jsonCodec.decodeFromString(ContinuityV2ProjectSnapshot.serializer(), trimmed)
                if (decoded.projectId.isBlank()) {
                    decoded.copy(
                        projectId = fallbackProjectId,
                        visualStandards = decoded.visualStandards.copy(projectId = fallbackProjectId)
                    )
                } else {
                    decoded
                }
            } catch (_: Exception) {
                null
            }
        }
    }
}
