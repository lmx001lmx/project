package com.huangguo.drama.data.local

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileOutputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID

@Serializable
data class StoryArcGroup(
    val id: String,
    val title: String,
    val summary: String = "",
    val episodeIds: List<String> = emptyList(),
    val collapsed: Boolean = false
)

@Serializable
data class ProjectArcConfig(
    val projectId: String = "",
    val arcs: List<StoryArcGroup> = emptyList(),
    val updatedAtMs: Long = System.currentTimeMillis()
)

/**
 * 项目卷/弧（Volume / Story Arc）侧车 JSON 存储，位于 `sidecarRootDir/project_arcs/`，零 Room Schema 变更。
 *
 * 每个项目独立持久化至 `project_arcs_<projectId>.json`，采用 `.tmp` + `fsync` + 原子重命名，
 * 损坏 JSON 仅在展示时降级为空配置，修改前必须读取成功。
 */
class ProjectArcStore(sidecarRootDir: File) {

    private val arcsDir: File = File(sidecarRootDir, DIR_NAME)

    fun getArcFile(projectId: String): File {
        val safeToken = sanitizeProjectToken(projectId)
        return File(arcsDir, "project_arcs_${safeToken}.json")
    }

    fun getArcConfig(projectId: String): ProjectArcConfig {
        val cleanId = projectId.trim()
        if (cleanId.isEmpty()) return ProjectArcConfig(projectId = "")
        return ProjectSidecarRegistry.withCanonicalPathLock(getArcFile(cleanId)) {
            readConfigLocked(cleanId)
        }
    }

    fun saveArcConfig(config: ProjectArcConfig): ProjectArcConfig {
        val cleanId = config.projectId.trim()
        require(cleanId.isNotEmpty()) { "项目 ID 不能为空" }
        return ProjectSidecarRegistry.withCanonicalPathLock(getArcFile(cleanId)) {
            readConfigForMutationLocked(cleanId)
            val normalized = normalizeConfig(config.copy(projectId = cleanId), System.currentTimeMillis())
            writeConfigAtomicallyLocked(cleanId, normalized)
            normalized
        }
    }

    fun upsertArc(projectId: String, arc: StoryArcGroup): ProjectArcConfig {
        val cleanProjectId = projectId.trim()
        require(cleanProjectId.isNotEmpty()) { "项目 ID 不能为空" }
        val cleanArcId = arc.id.trim().ifEmpty { "arc_${UUID.randomUUID().toString().take(8)}" }
        val cleanTitle = arc.title.trim().ifEmpty { "未命名分卷" }
        val cleanEpIds = arc.episodeIds.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        val claimedEpSet = cleanEpIds.toSet()

        return ProjectSidecarRegistry.withCanonicalPathLock(getArcFile(cleanProjectId)) {
            val current = readConfigForMutationLocked(cleanProjectId)
            val sanitizedArc = arc.copy(
                id = cleanArcId,
                title = cleanTitle,
                summary = arc.summary.trim(),
                episodeIds = cleanEpIds
            )

            val updatedArcs = mutableListOf<StoryArcGroup>()
            var replaced = false
            for (existing in current.arcs) {
                if (existing.id == cleanArcId) {
                    updatedArcs.add(sanitizedArc)
                    replaced = true
                } else {
                    val remaining = if (claimedEpSet.isEmpty()) {
                        existing.episodeIds
                    } else {
                        existing.episodeIds.filterNot { it in claimedEpSet }
                    }
                    updatedArcs.add(existing.copy(episodeIds = remaining))
                }
            }
            if (!replaced) {
                updatedArcs.add(sanitizedArc)
            }

            val updated = ProjectArcConfig(
                projectId = cleanProjectId,
                arcs = updatedArcs,
                updatedAtMs = System.currentTimeMillis()
            )
            writeConfigAtomicallyLocked(cleanProjectId, updated)
            updated
        }
    }

    fun assignEpisodesToArc(
        projectId: String,
        arcId: String,
        episodeIds: List<String>
    ): ProjectArcConfig {
        val cleanProjectId = projectId.trim()
        val cleanArcId = arcId.trim()
        require(cleanProjectId.isNotEmpty()) { "项目 ID 不能为空" }
        require(cleanArcId.isNotEmpty()) { "分卷 ID 不能为空" }

        val targetEpIds = episodeIds.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        val targetEpSet = targetEpIds.toSet()
        return ProjectSidecarRegistry.withCanonicalPathLock(getArcFile(cleanProjectId)) {
            val current = readConfigForMutationLocked(cleanProjectId)

            var foundArc = false
            val updatedArcs = current.arcs.map { arc ->
                if (arc.id == cleanArcId) {
                    foundArc = true
                    arc.copy(episodeIds = (arc.episodeIds + targetEpIds).distinct())
                } else {
                    arc.copy(episodeIds = arc.episodeIds.filterNot { it in targetEpSet })
                }
            }
            require(foundArc) { "未找到指定分卷: $cleanArcId" }

            val updated = ProjectArcConfig(
                projectId = cleanProjectId,
                arcs = updatedArcs,
                updatedAtMs = System.currentTimeMillis()
            )
            writeConfigAtomicallyLocked(cleanProjectId, updated)
            updated
        }
    }

    /**
     * 当章节 [sourceEpisodeId] 拆分为多个子章节 [newEpisodeIds] 时，自动将新章节插入源章节所在分卷的紧邻位置。
     * 兼容两种调用约定：
     * - [newEpisodeIds] 仅包含新增子章节 ID（保留 [sourceEpisodeId] 并在其后追加）
     * - [newEpisodeIds] 包含完整替换列表（含 [sourceEpisodeId] 时原地展开去重）
     */
    fun syncAfterEpisodeSplit(
        projectId: String,
        sourceEpisodeId: String,
        newEpisodeIds: List<String>
    ): ProjectArcConfig {
        val cleanProjectId = projectId.trim()
        val cleanSourceId = sourceEpisodeId.trim()
        if (cleanProjectId.isEmpty() || cleanSourceId.isEmpty()) {
            return getArcConfig(cleanProjectId)
        }
        val cleanNewIds = newEpisodeIds.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        return ProjectSidecarRegistry.withCanonicalPathLock(getArcFile(cleanProjectId)) {
            if (cleanNewIds.isEmpty()) {
                return@withCanonicalPathLock readConfigLocked(cleanProjectId)
            }

            val current = readConfigForMutationLocked(cleanProjectId)
            val newIdSet = cleanNewIds.toSet()
            val replacement = if (cleanSourceId in newIdSet) {
                cleanNewIds
            } else {
                listOf(cleanSourceId) + cleanNewIds
            }

            var changed = false
            val updatedArcs = current.arcs.map { arc ->
                if (cleanSourceId in arc.episodeIds) {
                    val rebuilt = mutableListOf<String>()
                    for (epId in arc.episodeIds) {
                        if (epId == cleanSourceId) {
                            rebuilt.addAll(replacement)
                        } else if (epId !in newIdSet) {
                            rebuilt.add(epId)
                        }
                    }
                    val deduped = rebuilt.distinct()
                    if (deduped != arc.episodeIds) {
                        changed = true
                    }
                    arc.copy(episodeIds = deduped)
                } else {
                    val filtered = arc.episodeIds.filterNot { it in newIdSet }
                    if (filtered != arc.episodeIds) {
                        changed = true
                    }
                    arc.copy(episodeIds = filtered)
                }
            }

            if (!changed) return@withCanonicalPathLock current
            val updated = current.copy(
                arcs = updatedArcs,
                updatedAtMs = System.currentTimeMillis()
            )
            writeConfigAtomicallyLocked(cleanProjectId, updated)
            updated
        }
    }

    /** Keep the surviving chapter's arc, or inherit the removed chapter's arc when unassigned. */
    internal fun syncAfterEpisodeMerge(projectId: String, survivor: String, removed: String) {
        ProjectSidecarRegistry.withCanonicalPathLock(getArcFile(projectId)) {
            val current = readConfigForMutationLocked(projectId)
            val assigned = current.arcs.any { survivor in it.episodeIds }
            val arcs = current.arcs.map { arc ->
                arc.copy(episodeIds = arc.episodeIds.mapNotNull { id ->
                    when {
                        id != removed -> id
                        assigned -> null
                        else -> survivor
                    }
                })
            }
            if (arcs != current.arcs) writeConfigAtomicallyLocked(projectId,
                current.copy(arcs = arcs, updatedAtMs = System.currentTimeMillis()))
        }
    }

    fun syncAfterEpisodesDeleted(
        projectId: String,
        deletedEpisodeIds: Collection<String>
    ): ProjectArcConfig {
        val cleanProjectId = projectId.trim()
        if (cleanProjectId.isEmpty()) return ProjectArcConfig(projectId = "")
        val deletedSet = deletedEpisodeIds.map { it.trim() }.filter { it.isNotEmpty() }.toSet()
        return ProjectSidecarRegistry.withCanonicalPathLock(getArcFile(cleanProjectId)) {
            val current = readConfigForMutationLocked(cleanProjectId)
            if (deletedSet.isEmpty()) return@withCanonicalPathLock current

            var changed = false
            val updatedArcs = current.arcs.map { arc ->
                val remaining = arc.episodeIds.filterNot { it in deletedSet }
                if (remaining.size != arc.episodeIds.size) {
                    changed = true
                    arc.copy(episodeIds = remaining)
                } else {
                    arc
                }
            }

            if (!changed) return@withCanonicalPathLock current
            val updated = current.copy(
                arcs = updatedArcs,
                updatedAtMs = System.currentTimeMillis()
            )
            writeConfigAtomicallyLocked(cleanProjectId, updated)
            updated
        }
    }

    private fun readConfigForMutationLocked(projectId: String): ProjectArcConfig {
        val file = getArcFile(projectId)
        if (Files.notExists(file.toPath())) {
            return ProjectArcConfig(projectId = projectId, arcs = emptyList(), updatedAtMs = 0L)
        }
        val parsed = json.decodeFromString<ProjectArcConfig>(file.readText(Charsets.UTF_8))
        require(parsed.projectId.isBlank() || parsed.projectId == projectId) { "分卷配置项目归属不符" }
        return normalizeConfig(parsed.copy(projectId = projectId), parsed.updatedAtMs)
    }

    private fun readConfigLocked(projectId: String): ProjectArcConfig {
        val file = getArcFile(projectId)
        if (!file.exists() || !file.isFile || file.length() <= 0L) {
            return ProjectArcConfig(projectId = projectId, arcs = emptyList(), updatedAtMs = 0L)
        }
        return runCatching {
            val raw = file.readText(Charsets.UTF_8)
            val parsed = json.decodeFromString<ProjectArcConfig>(raw)
            normalizeConfig(parsed.copy(projectId = projectId), parsed.updatedAtMs)
        }.getOrElse {
            ProjectArcConfig(projectId = projectId, arcs = emptyList(), updatedAtMs = 0L)
        }
    }

    private fun writeConfigAtomicallyLocked(projectId: String, config: ProjectArcConfig) {
        val targetFile = getArcFile(projectId)
        val parent = targetFile.parentFile
        if (parent != null && !parent.exists()) {
            parent.mkdirs()
        }
        val tmpFile = File(parent ?: arcsDir, "${targetFile.name}.${UUID.randomUUID().toString().take(8)}.tmp")
        val payload = json.encodeToString(config)
        try {
            FileOutputStream(tmpFile).use { fos ->
                fos.write(payload.toByteArray(Charsets.UTF_8))
                fos.flush()
                runCatching { fos.fd.sync() }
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
        } finally {
            if (tmpFile.exists()) {
                runCatching { tmpFile.delete() }
            }
        }
    }

    private fun normalizeConfig(config: ProjectArcConfig, updatedAtMs: Long): ProjectArcConfig {
        val seenEpisodeIds = mutableSetOf<String>()
        val normalizedArcs = config.arcs.map { arc ->
            val uniqueEpisodes = arc.episodeIds
                .map { it.trim() }
                .filter { it.isNotEmpty() && seenEpisodeIds.add(it) }
            arc.copy(
                id = arc.id.trim().ifEmpty { "arc_${UUID.randomUUID().toString().take(8)}" },
                title = arc.title.trim().ifEmpty { "未命名分卷" },
                summary = arc.summary.trim(),
                episodeIds = uniqueEpisodes
            )
        }
        return ProjectArcConfig(
            projectId = config.projectId.trim(),
            arcs = normalizedArcs,
            updatedAtMs = if (updatedAtMs > 0L) updatedAtMs else System.currentTimeMillis()
        )
    }

    private fun sanitizeProjectToken(projectId: String): String {
        val cleaned = projectId.trim().replace(Regex("[^a-zA-Z0-9._-]"), "_")
        return cleaned.ifBlank { "default" }
    }

    companion object {
        private const val DIR_NAME = "project_arcs"
        private val json = Json {
            ignoreUnknownKeys = true
            isLenient = true
            encodeDefaults = true
            prettyPrint = true
        }
    }
}
