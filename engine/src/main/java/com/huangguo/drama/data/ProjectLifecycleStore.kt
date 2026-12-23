package com.huangguo.drama.data

import android.content.Context
import com.huangguo.drama.data.local.ProjectSidecarRegistry
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileOutputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * 单个项目的生命周期与工作台组织状态（软删除回收站 / 冷归档 / 置顶 / 自定义标签）。
 *
 * 独立存储于 `project_lifecycle.json` 侧车文件，零 Room schema 变更。
 */
@Serializable
data class ProjectLifecycleRecord(
    val projectId: String,
    val deletedAtMs: Long? = null,
    val isArchived: Boolean = false,
    val archivedAtMs: Long? = null,
    val isPinned: Boolean = false,
    val pinnedAtMs: Long? = null,
    val tags: List<String> = emptyList(),
    val updatedAtMs: Long = 0L
) {
    val isTrashed: Boolean
        get() = deletedAtMs != null && deletedAtMs > 0L
}

class CorruptedProjectLifecycleException(
    message: String,
    cause: Throwable? = null
) : IllegalStateException(message, cause)

/**
 * 项目生命周期原子侧车存储引擎（`project_lifecycle.json`）。
 *
 * 支持：
 * - 项目软删除进入回收站（[softDeleteProject]）、从回收站恢复（[restoreProject]）、
 *   查询回收站列表（[listTrashedProjectIds]）与过期回收站清理筛选（[listExpiredTrashProjectIds]）
 * - 项目冷归档（[setArchived]）
 * - 项目置顶与多标签管理（[setPinned] / [setTags]）
 *
 * 读写使用进程内互斥锁与同目录 `.tmp` + `fsync` + 原子重命名。
 * 仅在侧车文件不存在时视为空表；若文件存在但内容为空、损坏或不可读，则抛出 [CorruptedProjectLifecycleException] 并保留原文件。
 */
class ProjectLifecycleStore(storagePath: File) {

    constructor(context: Context) : this(File(context.filesDir, DEFAULT_FILE_NAME))

    private val storageFile: File =
        if (storagePath.isDirectory || !storagePath.name.endsWith(".json", ignoreCase = true)) {
            File(storagePath, DEFAULT_FILE_NAME)
        } else {
            storagePath
        }

    fun getStorageFile(): File = storageFile

    /**
     * 共享的响应式生命周期快照：所有指向同一规范化路径的 [ProjectLifecycleStore] 实例共享同一数据源。
     */
    fun observeAll(): StateFlow<Map<String, ProjectLifecycleRecord>> =
        stateFlowForFile(storageFile)

    fun loadAll(): Map<String, ProjectLifecycleRecord> = ProjectSidecarRegistry.withCanonicalPathLock(storageFile) {
        readAllLocked().also { publishLocked(it) }
    }

    fun getRecord(projectId: String): ProjectLifecycleRecord? = ProjectSidecarRegistry.withCanonicalPathLock(storageFile) {
        val cleanId = projectId.trim()
        if (cleanId.isEmpty()) return@withCanonicalPathLock null
        readAllLocked()[cleanId]
    }

    fun isTrashed(projectId: String): Boolean = getRecord(projectId)?.isTrashed == true

    fun isArchived(projectId: String): Boolean {
        val rec = getRecord(projectId) ?: return false
        return rec.isArchived && !rec.isTrashed
    }

    fun isPinned(projectId: String): Boolean {
        val rec = getRecord(projectId) ?: return false
        return rec.isPinned && !rec.isTrashed
    }

    /**
     * 将项目移入软删除回收站（同时取消置顶）。
     */
    fun softDeleteProject(
        projectId: String,
        nowMs: Long = System.currentTimeMillis()
    ): ProjectLifecycleRecord = ProjectSidecarRegistry.withCanonicalPathLock(storageFile) {
        val cleanId = projectId.trim()
        require(cleanId.isNotEmpty()) { "项目 ID 不能为空" }
        val ts = if (nowMs > 0L) nowMs else System.currentTimeMillis()

        val current = readAllLocked().toMutableMap()
        val existing = current[cleanId] ?: ProjectLifecycleRecord(projectId = cleanId)
        val updated = existing.copy(
            projectId = cleanId,
            deletedAtMs = ts,
            isPinned = false,
            pinnedAtMs = null,
            updatedAtMs = ts
        )
        current[cleanId] = updated
        writeAllAtomicallyLocked(current)
        updated
    }

    /**
     * 从回收站恢复项目；若记录不存在则返回 `null`。
     */
    fun restoreProject(
        projectId: String,
        nowMs: Long = System.currentTimeMillis()
    ): ProjectLifecycleRecord? = ProjectSidecarRegistry.withCanonicalPathLock(storageFile) {
        val cleanId = projectId.trim()
        if (cleanId.isEmpty()) return@withCanonicalPathLock null
        val ts = if (nowMs > 0L) nowMs else System.currentTimeMillis()

        val current = readAllLocked().toMutableMap()
        val existing = current[cleanId] ?: return@withCanonicalPathLock null
        val updated = existing.copy(
            deletedAtMs = null,
            updatedAtMs = ts
        )
        current[cleanId] = updated
        writeAllAtomicallyLocked(current)
        updated
    }

    /**
     * 列出当前处于回收站中的所有项目 ID。
     */
    fun listTrashedProjectIds(): Set<String> = ProjectSidecarRegistry.withCanonicalPathLock(storageFile) {
        readAllLocked()
            .values
            .asSequence()
            .filter { it.isTrashed }
            .sortedByDescending { it.deletedAtMs ?: 0L }
            .map { it.projectId }
            .toCollection(LinkedHashSet())
    }

    /**
     * 列出回收站中已超过保留期（默认 14 天）的项目 ID（按删除时间从早到晚排序）。
     */
    fun listExpiredTrashProjectIds(
        retentionDays: Int = DEFAULT_RETENTION_DAYS,
        nowMs: Long = System.currentTimeMillis()
    ): List<String> = expiredTrashRecords(retentionDays, nowMs).map { it.projectId }

    fun expiredTrashRecords(
        retentionDays: Int,
        nowMs: Long = System.currentTimeMillis()
    ): List<ProjectLifecycleRecord> = ProjectSidecarRegistry.withCanonicalPathLock(storageFile) {
        val safeDays = retentionDays.coerceAtLeast(0)
        val cutoffMs = nowMs - safeDays.toLong() * MILLIS_PER_DAY
        readAllLocked()
            .values
            .asSequence()
            .filter { rec ->
                val deletedAt = rec.deletedAtMs
                deletedAt != null && deletedAt > 0L && deletedAt <= cutoffMs
            }
            .sortedBy { it.deletedAtMs ?: Long.MAX_VALUE }
            .toList()
    }

    /**
     * 设置或取消项目冷归档状态。
     */
    fun setArchived(
        projectId: String,
        archived: Boolean,
        nowMs: Long = System.currentTimeMillis()
    ): ProjectLifecycleRecord = ProjectSidecarRegistry.withCanonicalPathLock(storageFile) {
        val cleanId = projectId.trim()
        require(cleanId.isNotEmpty()) { "项目 ID 不能为空" }
        val ts = if (nowMs > 0L) nowMs else System.currentTimeMillis()

        val current = readAllLocked().toMutableMap()
        val existing = current[cleanId] ?: ProjectLifecycleRecord(projectId = cleanId)
        val updated = existing.copy(
            projectId = cleanId,
            isArchived = archived,
            archivedAtMs = if (archived) ts else null,
            updatedAtMs = ts
        )
        current[cleanId] = updated
        writeAllAtomicallyLocked(current)
        updated
    }

    fun listArchivedProjectIds(): Set<String> = ProjectSidecarRegistry.withCanonicalPathLock(storageFile) {
        readAllLocked()
            .values
            .asSequence()
            .filter { it.isArchived && !it.isTrashed }
            .sortedByDescending { it.archivedAtMs ?: 0L }
            .map { it.projectId }
            .toCollection(LinkedHashSet())
    }

    /**
     * 设置或取消项目置顶状态。
     */
    fun setPinned(
        projectId: String,
        pinned: Boolean,
        nowMs: Long = System.currentTimeMillis()
    ): ProjectLifecycleRecord = ProjectSidecarRegistry.withCanonicalPathLock(storageFile) {
        val cleanId = projectId.trim()
        require(cleanId.isNotEmpty()) { "项目 ID 不能为空" }
        val ts = if (nowMs > 0L) nowMs else System.currentTimeMillis()

        val current = readAllLocked().toMutableMap()
        val existing = current[cleanId] ?: ProjectLifecycleRecord(projectId = cleanId)
        val updated = existing.copy(
            projectId = cleanId,
            isPinned = pinned,
            pinnedAtMs = if (pinned) ts else null,
            updatedAtMs = ts
        )
        current[cleanId] = updated
        writeAllAtomicallyLocked(current)
        updated
    }

    fun listPinnedProjectIds(): Set<String> = ProjectSidecarRegistry.withCanonicalPathLock(storageFile) {
        readAllLocked()
            .values
            .asSequence()
            .filter { it.isPinned && !it.isTrashed }
            .sortedByDescending { it.pinnedAtMs ?: 0L }
            .map { it.projectId }
            .toCollection(LinkedHashSet())
    }

    /**
     * 设置项目自定义标签列表（自动去空白、去重并限制上限）。
     */
    fun setTags(
        projectId: String,
        tags: List<String>,
        nowMs: Long = System.currentTimeMillis()
    ): ProjectLifecycleRecord = ProjectSidecarRegistry.withCanonicalPathLock(storageFile) {
        val cleanId = projectId.trim()
        require(cleanId.isNotEmpty()) { "项目 ID 不能为空" }
        val ts = if (nowMs > 0L) nowMs else System.currentTimeMillis()
        val normalizedTags = tags
            .asSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
            .take(MAX_TAGS_PER_PROJECT)
            .toList()

        val current = readAllLocked().toMutableMap()
        val existing = current[cleanId] ?: ProjectLifecycleRecord(projectId = cleanId)
        val updated = existing.copy(
            projectId = cleanId,
            tags = normalizedTags,
            updatedAtMs = ts
        )
        current[cleanId] = updated
        writeAllAtomicallyLocked(current)
        updated
    }

    fun getTags(projectId: String): List<String> = getRecord(projectId)?.tags.orEmpty()

    fun findProjectIdsByTag(tag: String): Set<String> = ProjectSidecarRegistry.withCanonicalPathLock(storageFile) {
        val target = tag.trim()
        if (target.isEmpty()) return@withCanonicalPathLock emptySet()
        readAllLocked()
            .values
            .asSequence()
            .filter { !it.isTrashed && it.tags.any { t -> t.equals(target, ignoreCase = true) } }
            .map { it.projectId }
            .toCollection(LinkedHashSet())
    }

    /**
     * 彻底移除指定项目的生命周期侧车记录（用于从回收站永久删除后清理）。
     */
    fun purgeRecord(projectId: String): Boolean = ProjectSidecarRegistry.withCanonicalPathLock(storageFile) {
        val cleanId = projectId.trim()
        if (cleanId.isEmpty()) return@withCanonicalPathLock false
        val current = readAllLocked().toMutableMap()
        val removed = current.remove(cleanId) != null
        if (removed) {
            writeAllAtomicallyLocked(current)
        }
        removed
    }

    private fun readAllLocked(): Map<String, ProjectLifecycleRecord> {
        if (!storageFile.exists()) return emptyMap()
        if (!storageFile.isFile) {
            throw CorruptedProjectLifecycleException(
                "项目生命周期文件状态异常（${storageFile.name}），已阻止读取与覆盖写入"
            )
        }
        return try {
            val raw = storageFile.readText(Charsets.UTF_8).trim()
            if (raw.isEmpty()) {
                throw CorruptedProjectLifecycleException(
                    "项目生命周期文件为空（${storageFile.name}），已阻止按空表处理与覆盖写入"
                )
            }
            json.decodeFromString(mapSerializer, raw)
                .filterKeys { it.isNotBlank() }
                .mapValues { (k, v) -> if (v.projectId.isBlank()) v.copy(projectId = k) else v }
        } catch (e: CorruptedProjectLifecycleException) {
            throw e
        } catch (e: Exception) {
            throw CorruptedProjectLifecycleException(
                "项目生命周期文件已损坏或不可读（${storageFile.name}），已阻止生产与覆盖写入：${e.message ?: "decode_failed"}",
                e
            )
        }
    }

    private fun writeAllAtomicallyLocked(records: Map<String, ProjectLifecycleRecord>) {
        val parent = storageFile.parentFile
        if (parent != null && !parent.exists()) {
            parent.mkdirs()
        }
        val encoded = json.encodeToString(mapSerializer, records)
        val tempFile = File(
            parent ?: storageFile.absoluteFile.parentFile,
            ".${storageFile.name}.${UUID.randomUUID().toString().take(8)}.tmp"
        )
        try {
            FileOutputStream(tempFile).use { fos ->
                fos.write(encoded.toByteArray(Charsets.UTF_8))
                fos.flush()
                runCatching { fos.fd.sync() }
            }
            try {
                Files.move(
                    tempFile.toPath(),
                    storageFile.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE
                )
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(
                    tempFile.toPath(),
                    storageFile.toPath(),
                    StandardCopyOption.REPLACE_EXISTING
                )
            }
        } finally {
            if (tempFile.exists()) {
                runCatching { tempFile.delete() }
            }
        }
        publishLocked(records)
    }

    private fun publishLocked(records: Map<String, ProjectLifecycleRecord>) {
        stateFlowForFile(storageFile).value = records.toMap()
    }

    companion object {
        const val DEFAULT_FILE_NAME = "project_lifecycle.json"
        const val DEFAULT_RETENTION_DAYS = 14
        const val MAX_TAGS_PER_PROJECT = 20
        private const val MILLIS_PER_DAY = 24L * 60L * 60L * 1000L

        private val json = Json {
            ignoreUnknownKeys = true
            isLenient = true
            encodeDefaults = true
            prettyPrint = true
        }

        private val mapSerializer = MapSerializer(String.serializer(), ProjectLifecycleRecord.serializer())
        private val flowsByCanonicalPath = ConcurrentHashMap<String, MutableStateFlow<Map<String, ProjectLifecycleRecord>>>()

        private fun stateFlowForFile(file: File): MutableStateFlow<Map<String, ProjectLifecycleRecord>> {
            val key = runCatching { file.canonicalPath }.getOrElse { file.absolutePath }
            return flowsByCanonicalPath.computeIfAbsent(key) { MutableStateFlow(emptyMap()) }
        }

        fun inDirectory(baseDir: File): ProjectLifecycleStore =
            ProjectLifecycleStore(File(baseDir, DEFAULT_FILE_NAME))
    }
}
