package com.huangguo.drama.data.local

import com.huangguo.drama.data.EpisodeSnapshot
import com.huangguo.drama.data.EpisodeSnapshotStore
import kotlinx.serialization.encodeToString
import com.huangguo.drama.data.ContinuityStateStore
import com.huangguo.drama.data.ProjectLifecycleStore
import com.huangguo.drama.data.ProjectModelRoutingStore
import com.huangguo.drama.data.PromptPresetStore
import com.huangguo.drama.data.ShotReviewNote
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileOutputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Ownership scope of a local sidecar store.
 */
enum class SidecarScope {
    PROJECT_SCOPED,
    GLOBAL_APP
}

/**
 * On-disk storage layout of a sidecar store.
 */
enum class SidecarStorageLayout {
    /** Dedicated per-project file: `<subdirectory>/<filePrefix><safeProjectId><fileSuffix>`. */
    PER_PROJECT_FILE,

    /** Dedicated per-episode file storing `projectId` metadata inside JSON. */
    PER_EPISODE_FILE,

    /** Single shared JSON file holding records for multiple projects (requires record-level pruning). */
    SHARED_MULTI_PROJECT_FILE,

    /** App-global file or directory independent of any single project. */
    APP_GLOBAL_FILE,

    /** Android Jetpack Preferences DataStore file. */
    DATASTORE_PREFERENCES
}

/**
 * Structured metadata descriptor for a registered sidecar store.
 */
data class SidecarStoreDescriptor(
    val id: String,
    val storeClassName: String,
    val displayName: String,
    val scope: SidecarScope,
    val storageLayout: SidecarStorageLayout,
    val subdirectory: String,
    val filePattern: String,
    val filePrefix: String = "",
    val fileSuffix: String = ".json",
    val includeInPortableBackup: Boolean,
    val cascadeDeleteWithProject: Boolean
)

/**
 * Outcome report for [ProjectSidecarRegistry.purgeProjectSidecars].
 */
data class SidecarPurgeReport(
    val projectId: String,
    val deletedCount: Int,
    val freedBytes: Long,
    val deletedPaths: List<String> = emptyList(),
    val errors: List<String> = emptyList(),
    val prunedSharedRecordCount: Int = 0
) {
    val hasErrors: Boolean
        get() = errors.isNotEmpty()
}

/**
 * Outcome report for [ProjectSidecarRegistry.restorePortableBackupEntries].
 */
data class SidecarRestoreReport(
    val projectId: String,
    val restoredCount: Int,
    val restoredBytes: Long,
    val restoredPaths: List<String> = emptyList(),
    val rejectedPaths: List<String> = emptyList(),
    val errors: List<String> = emptyList()
) {
    val hasErrors: Boolean
        get() = errors.isNotEmpty() || rejectedPaths.isNotEmpty()
}

/**
 * Single orphaned sidecar file detected by [ProjectSidecarRegistry.auditOrphanedSidecars].
 */
data class OrphanedSidecarEntry(
    val storeId: String,
    val file: File,
    val inferredProjectId: String?,
    val sizeBytes: Long
)

/**
 * Outcome report for [ProjectSidecarRegistry.auditOrphanedSidecars].
 */
data class SharedSidecarOrphan(val storeId: String, val projectId: String, val recordId: String)

data class SidecarAuditReport(
    val scannedFileCount: Int,
    val orphanedEntries: List<OrphanedSidecarEntry>,
    val totalOrphanedBytes: Long,
    val sharedOrphanedRecords: List<SharedSidecarOrphan> = emptyList(),
    val auditErrors: List<String> = emptyList()
) {
    val orphanedCount: Int
        get() = orphanedEntries.size

    val orphanedFiles: List<File>
        get() = orphanedEntries.map { it.file }
}

/**
 * Unified registry & lifecycle manager for all 10 sidecar stores in Huangguo Drama Studio.
 *
 * Centralizes store metadata, canonical project-scoped file resolution, cascade deletion on
 * project purge, portable backup collection/atomic restore with path-traversal protection,
 * and orphaned sidecar auditing against active Room project IDs.
 */
object ProjectSidecarRegistry {

    const val ID_CHARACTER_VARIANTS = "character_variants"
    const val ID_CONTINUITY_STATE = "continuity_state"
    const val ID_EPISODE_SNAPSHOTS = "episode_snapshots"
    const val ID_GLOBAL_ASSET_LIBRARY = "global_asset_library"
    const val ID_PROJECT_ARCS = "project_arcs"
    const val ID_PROJECT_LIFECYCLE = "project_lifecycle"
    const val ID_PROJECT_MODEL_ROUTING = "project_model_routing"
    const val ID_PROMPT_PRESETS = "prompt_presets"
    const val ID_SECURE_CONFIG = "secure_config"
    const val ID_SHOT_REVIEW_NOTES = "shot_review_notes"

    private const val EPISODE_SNAPSHOTS_SUBDIR = "episode_snapshots"
    private const val PROJECT_ARCS_SUBDIR = "project_arcs"
    private const val DATASTORE_SUBDIR = "datastore"

    private val ARC_SAFE_TOKEN_REGEX = Regex("[^a-zA-Z0-9._-]")
    private val canonicalPathLocks = ConcurrentHashMap<String, Any>()

    internal fun lockForPath(file: File): Any {
        val key = runCatching { file.canonicalPath }.getOrElse { file.absolutePath }
        return canonicalPathLocks.computeIfAbsent(key) { Any() }
    }

    internal inline fun <T> withCanonicalPathLock(file: File, block: () -> T): T =
        synchronized(lockForPath(file)) { block() }
    private val WINDOWS_DRIVE_PREFIX_REGEX = Regex("^[A-Za-z]:")

    private val auditJson = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    private val prettySidecarJson = Json {
        ignoreUnknownKeys = true
        isLenient = true
        encodeDefaults = true
        prettyPrint = true
    }

    @Serializable
    private data class EpisodeSnapshotProjectHeader(
        val projectId: String = ""
    )

    /**
     * Authoritative catalog of all 11 sidecar stores in the project.
     */
    val descriptors: List<SidecarStoreDescriptor> = listOf(
        SidecarStoreDescriptor(
            id = ID_CHARACTER_VARIANTS,
            storeClassName = "CharacterVariantStore",
            displayName = "角色视觉变体 (CharacterVariantStore)",
            scope = SidecarScope.PROJECT_SCOPED,
            storageLayout = SidecarStorageLayout.PER_PROJECT_FILE,
            subdirectory = CharacterVariantStore.DEFAULT_SUBDIR,
            filePattern = "variants_<projectId>.json",
            filePrefix = "variants_",
            fileSuffix = ".json",
            includeInPortableBackup = true,
            cascadeDeleteWithProject = true
        ),
        SidecarStoreDescriptor(
            id = ID_CONTINUITY_STATE,
            storeClassName = "ContinuityStateStore",
            displayName = "跨集连续性台账 (ContinuityStateStore)",
            scope = SidecarScope.PROJECT_SCOPED,
            storageLayout = SidecarStorageLayout.PER_PROJECT_FILE,
            subdirectory = ContinuityStateStore.DEFAULT_SUBDIR,
            filePattern = "continuity_<projectId>.json",
            filePrefix = "continuity_",
            fileSuffix = ".json",
            includeInPortableBackup = true,
            cascadeDeleteWithProject = true
        ),
        SidecarStoreDescriptor(
            id = ID_EPISODE_SNAPSHOTS,
            storeClassName = "EpisodeSnapshotStore",
            displayName = "章节分镜版本快照 (EpisodeSnapshotStore)",
            scope = SidecarScope.PROJECT_SCOPED,
            storageLayout = SidecarStorageLayout.PER_EPISODE_FILE,
            subdirectory = EPISODE_SNAPSHOTS_SUBDIR,
            filePattern = "snapshot_<episodeId>.json",
            filePrefix = "snapshot_",
            fileSuffix = ".json",
            includeInPortableBackup = true,
            cascadeDeleteWithProject = true
        ),
        SidecarStoreDescriptor(
            id = ID_GLOBAL_ASSET_LIBRARY,
            storeClassName = "GlobalAssetLibraryStore",
            displayName = "全局演员与场景资产库 (GlobalAssetLibraryStore)",
            scope = SidecarScope.GLOBAL_APP,
            storageLayout = SidecarStorageLayout.APP_GLOBAL_FILE,
            subdirectory = GlobalAssetLibraryStore.DEFAULT_SUBDIR,
            filePattern = "library_index.json",
            filePrefix = "",
            fileSuffix = ".json",
            includeInPortableBackup = false,
            cascadeDeleteWithProject = false
        ),
        SidecarStoreDescriptor(
            id = ID_PROJECT_ARCS,
            storeClassName = "ProjectArcStore",
            displayName = "项目分卷与故事弧 (ProjectArcStore)",
            scope = SidecarScope.PROJECT_SCOPED,
            storageLayout = SidecarStorageLayout.PER_PROJECT_FILE,
            subdirectory = PROJECT_ARCS_SUBDIR,
            filePattern = "project_arcs_<projectId>.json",
            filePrefix = "project_arcs_",
            fileSuffix = ".json",
            includeInPortableBackup = true,
            cascadeDeleteWithProject = true
        ),
        SidecarStoreDescriptor(
            id = ID_PROJECT_LIFECYCLE,
            storeClassName = "ProjectLifecycleStore",
            displayName = "项目生命周期与回收站状态 (ProjectLifecycleStore)",
            scope = SidecarScope.PROJECT_SCOPED,
            storageLayout = SidecarStorageLayout.SHARED_MULTI_PROJECT_FILE,
            subdirectory = "",
            filePattern = ProjectLifecycleStore.DEFAULT_FILE_NAME,
            filePrefix = "",
            fileSuffix = ".json",
            includeInPortableBackup = true,
            cascadeDeleteWithProject = false
        ),
        SidecarStoreDescriptor(
            id = ID_PROJECT_MODEL_ROUTING,
            storeClassName = "ProjectModelRoutingStore",
            displayName = "项目级模型路由覆盖 (ProjectModelRoutingStore)",
            scope = SidecarScope.PROJECT_SCOPED,
            storageLayout = SidecarStorageLayout.PER_PROJECT_FILE,
            subdirectory = ProjectModelRoutingStore.DEFAULT_SUBDIR,
            filePattern = "routing_<projectId>.json",
            filePrefix = "routing_",
            fileSuffix = ".json",
            includeInPortableBackup = true,
            cascadeDeleteWithProject = true
        ),
        SidecarStoreDescriptor(
            id = ID_PROMPT_PRESETS,
            storeClassName = "PromptPresetStore",
            displayName = "漫画画面预设库 (PromptPresetStore)",
            scope = SidecarScope.GLOBAL_APP,
            storageLayout = SidecarStorageLayout.APP_GLOBAL_FILE,
            subdirectory = "",
            filePattern = PromptPresetStore.PRESETS_FILE_NAME,
            filePrefix = "",
            fileSuffix = ".json",
            includeInPortableBackup = false,
            cascadeDeleteWithProject = false
        ),
        SidecarStoreDescriptor(
            id = ID_SECURE_CONFIG,
            storeClassName = "SecureConfigStore",
            displayName = "加密模型与密钥配置 (SecureConfigStore)",
            scope = SidecarScope.GLOBAL_APP,
            storageLayout = SidecarStorageLayout.DATASTORE_PREFERENCES,
            subdirectory = DATASTORE_SUBDIR,
            filePattern = "huangguo_model_configs.preferences_pb",
            filePrefix = "",
            fileSuffix = ".preferences_pb",
            includeInPortableBackup = false,
            cascadeDeleteWithProject = false
        ),
        SidecarStoreDescriptor(
            id = ID_SHOT_REVIEW_NOTES,
            storeClassName = "ShotReviewNoteStore",
            displayName = "导演审片批注与修订清单 (ShotReviewNoteStore)",
            scope = SidecarScope.PROJECT_SCOPED,
            storageLayout = SidecarStorageLayout.SHARED_MULTI_PROJECT_FILE,
            subdirectory = "",
            filePattern = "shot_review_notes.json",
            filePrefix = "",
            fileSuffix = ".json",
            includeInPortableBackup = true,
            cascadeDeleteWithProject = false
        )
    )

    private val descriptorsById: Map<String, SidecarStoreDescriptor> =
        descriptors.associateBy { it.id }

    private val backupSubdirectoryMap: Map<String, SidecarStoreDescriptor> =
        descriptors
            .filter {
                it.scope == SidecarScope.PROJECT_SCOPED &&
                    it.includeInPortableBackup &&
                    it.subdirectory.isNotEmpty()
            }
            .associateBy { it.subdirectory }

    fun findDescriptor(id: String): SidecarStoreDescriptor? = descriptorsById[id.trim()]

    fun projectScopedDescriptors(): List<SidecarStoreDescriptor> =
        descriptors.filter { it.scope == SidecarScope.PROJECT_SCOPED }

    fun globalDescriptors(): List<SidecarStoreDescriptor> =
        descriptors.filter { it.scope == SidecarScope.GLOBAL_APP }

    fun portableBackupDescriptors(): List<SidecarStoreDescriptor> =
        descriptors.filter { it.includeInPortableBackup }

    fun cascadeDeletableDescriptors(): List<SidecarStoreDescriptor> =
        descriptors.filter { it.cascadeDeleteWithProject }

    /**
     * Resolves the canonical on-disk file for a [SidecarStorageLayout.PER_PROJECT_FILE] store,
     * delegating to each store's exact project-ID sanitization logic.
     */
    fun resolveProjectSidecarFile(
        baseDir: File,
        descriptorId: String,
        projectId: String
    ): File? {
        val cleanProjectId = projectId.trim()
        if (cleanProjectId.isEmpty()) return null
        val descriptor = descriptorsById[descriptorId] ?: return null
        if (descriptor.storageLayout != SidecarStorageLayout.PER_PROJECT_FILE) return null

        val storeDir = File(baseDir, descriptor.subdirectory)
        val fileName = expectedProjectFileName(descriptor, cleanProjectId) ?: return null
        return File(storeDir, fileName)
    }

    /**
     * Locates all existing project-scoped sidecar files for [projectId] across all registered
     * per-project and per-episode sidecar stores.
     */
    fun listProjectSidecarFiles(baseDir: File, projectId: String): List<File> {
        val cleanProjectId = projectId.trim()
        if (cleanProjectId.isEmpty() || !baseDir.exists()) return emptyList()

        val found = linkedMapOf<String, File>()
        for (descriptor in descriptors) {
            if (descriptor.scope != SidecarScope.PROJECT_SCOPED) continue
            when (descriptor.storageLayout) {
                SidecarStorageLayout.PER_PROJECT_FILE -> {
                    val file = resolveProjectSidecarFile(baseDir, descriptor.id, cleanProjectId)
                    if (file != null && file.exists() && file.isFile) {
                        found[file.absolutePath] = file
                    }
                }

                SidecarStorageLayout.PER_EPISODE_FILE -> {
                    val dir = File(baseDir, descriptor.subdirectory)
                    if (!dir.exists() || !dir.isDirectory) continue
                    val candidates = dir.listFiles().orEmpty()
                        .filter { isMatchingDataFile(it, descriptor) }
                        .sortedBy { it.name }
                    for (candidate in candidates) {
                        val referencedProjectIds = extractEpisodeSnapshotProjectIds(candidate)
                        if (cleanProjectId in referencedProjectIds) {
                            found[candidate.absolutePath] = candidate
                        }
                    }
                }

                else -> Unit
            }
        }
        return found.values.sortedBy { it.absolutePath }
    }

    /**
     * Safely deletes all cascade-deletable project-scoped sidecar files for [projectId] and
     * prunes project-owned entries from shared multi-project sidecar stores.
     */
    fun purgeProjectSidecars(baseDir: File, projectId: String): SidecarPurgeReport =
        purgeProjectSidecars(baseDir = baseDir, projectId = projectId, shotIds = emptyList())

    /**
     * Safely deletes all cascade-deletable project-scoped sidecar files for [projectId] and
     * prunes project-owned records from all shared multi-project sidecar stores
     */
    fun purgeProjectSidecars(
        baseDir: File,
        projectId: String,
        shotIds: Collection<String>
    ): SidecarPurgeReport {
        val cleanProjectId = projectId.trim()
        if (cleanProjectId.isEmpty()) {
            return SidecarPurgeReport(
                projectId = "",
                deletedCount = 0,
                freedBytes = 0L,
                errors = listOf("projectId must not be blank")
            )
        }

        val canonicalBase = runCatching { baseDir.canonicalFile }.getOrElse { baseDir.absoluteFile }
        val targets = listCascadeDeletableProjectFiles(baseDir, cleanProjectId)

        var deletedCount = 0
        var freedBytes = 0L
        val deletedPaths = mutableListOf<String>()
        val errors = mutableListOf<String>()

        for (file in targets) {
            val canonicalTarget = runCatching { file.canonicalFile }.getOrNull()
            if (canonicalTarget == null || !isWithinDirectory(canonicalBase, canonicalTarget)) {
                errors += "Refused to delete file outside baseDir: ${file.path}"
                continue
            }
            withCanonicalPathLock(file) {
                if (file.parentFile?.name == "episode_snapshots" && file.isFile &&
                    extractEpisodeSnapshotProjectIds(file) != setOf(cleanProjectId)) {
                    errors += "Snapshot owner changed: ${file.name}"
                    return@withCanonicalPathLock
                }
                val size = file.length().coerceAtLeast(0L)
                val deleted = runCatching { file.delete() }.getOrElse { err ->
                    errors += "Failed to delete ${file.name}: ${err.message}"
                    false
                }
                if (deleted) {
                    deletedCount++
                    freedBytes += size
                    deletedPaths += toRelativePosixPath(canonicalBase, canonicalTarget)
                    // Clean up any leftover sibling .tmp file if present
                    val tmpSibling = File(file.parentFile, "${file.name}.tmp")
                    if (tmpSibling.exists() && tmpSibling.isFile) {
                        runCatching { tmpSibling.delete() }
                    }
                } else if (file.exists()) {
                    errors += "Unable to delete sidecar file: ${file.name}"
                }
            }
        }

        var prunedSharedRecordCount = 0

        // Prune shared multi-project ProjectLifecycleStore record for this project
        val lifecycleFile = File(baseDir, ProjectLifecycleStore.DEFAULT_FILE_NAME)
        withCanonicalPathLock(lifecycleFile) {
            if (lifecycleFile.exists() && lifecycleFile.isFile) {
                val canonicalLifecycle = runCatching { lifecycleFile.canonicalFile }.getOrNull()
                if (canonicalLifecycle != null && isWithinDirectory(canonicalBase, canonicalLifecycle)) {
                    runCatching {
                        if (ProjectLifecycleStore(lifecycleFile).purgeRecord(cleanProjectId)) {
                            prunedSharedRecordCount++
                        }
                    }.onFailure { err ->
                        errors += "Failed to prune ${lifecycleFile.name}: ${err.message}"
                    }
                }
            }
        }

        // Prune shared multi-project ShotReviewNoteStore records for this project
        val reviewNotesFile = File(baseDir, "shot_review_notes.json")
        withCanonicalPathLock(reviewNotesFile) {
            if (reviewNotesFile.exists() && reviewNotesFile.isFile) {
                val canonicalNotes = runCatching { reviewNotesFile.canonicalFile }.getOrNull()
                if (canonicalNotes != null && isWithinDirectory(canonicalBase, canonicalNotes)) {
                    runCatching {
                        prunedSharedRecordCount += pruneShotReviewNotesForProject(reviewNotesFile, cleanProjectId)
                    }.onFailure { err ->
                        errors += "Failed to prune ${reviewNotesFile.name}: ${err.message}"
                    }
                }
            }
        }

        return SidecarPurgeReport(
            projectId = cleanProjectId,
            deletedCount = deletedCount,
            freedBytes = freedBytes,
            deletedPaths = deletedPaths,
            errors = errors,
            prunedSharedRecordCount = prunedSharedRecordCount
        )
    }

    /**
     * Collects all portable-backup-eligible project-scoped sidecar files for [projectId] as a
     * deterministic map of safe POSIX relative paths to raw file bytes.
     */
    fun collectPortableBackupEntries(baseDir: File, projectId: String): Map<String, ByteArray> {
        val cleanProjectId = projectId.trim()
        if (cleanProjectId.isEmpty() || !baseDir.exists()) return emptyMap()

        val canonicalBase = runCatching { baseDir.canonicalFile }.getOrElse { baseDir.absoluteFile }
        val entries = linkedMapOf<String, ByteArray>()

        for (descriptor in descriptors) {
            if (descriptor.scope != SidecarScope.PROJECT_SCOPED || !descriptor.includeInPortableBackup) {
                continue
            }
            val files = when (descriptor.storageLayout) {
                SidecarStorageLayout.PER_PROJECT_FILE -> {
                    val f = resolveProjectSidecarFile(baseDir, descriptor.id, cleanProjectId)
                    if (f != null && f.exists() && f.isFile) listOf(f) else emptyList()
                }

                SidecarStorageLayout.PER_EPISODE_FILE -> {
                    val dir = File(baseDir, descriptor.subdirectory)
                    if (!dir.exists() || !dir.isDirectory) {
                        emptyList()
                    } else {
                        dir.listFiles().orEmpty()
                            .filter { isMatchingDataFile(it, descriptor) }
                            .sortedBy { it.name }
                            .filter { cleanProjectId in extractEpisodeSnapshotProjectIds(it) }
                    }
                }

                else -> emptyList()
            }

            for (file in files) {
                val canonicalFile = runCatching { file.canonicalFile }.getOrNull() ?: continue
                if (!isWithinDirectory(canonicalBase, canonicalFile)) continue
                val relPath = toRelativePosixPath(canonicalBase, canonicalFile)
                val bytes = runCatching { file.readBytes() }.getOrNull() ?: continue
                entries[relPath] = bytes
            }
        }

        return entries
    }

    /**
     * Atomically restores portable backup sidecar entries into [baseDir] using `.tmp` + `fsync`
     * + atomic rename, rejecting path-traversal attempts, absolute paths, and unregistered
     * target directories.
     */
    fun restorePortableBackupEntries(
        baseDir: File,
        projectId: String,
        entries: Map<String, ByteArray>,
        sourceProjectId: String = projectId,
        episodeIdMap: Map<String, String> = emptyMap()
    ): SidecarRestoreReport {
        val cleanProjectId = projectId.trim()
        if (cleanProjectId.isEmpty()) {
            return SidecarRestoreReport(
                projectId = "",
                restoredCount = 0,
                restoredBytes = 0L,
                errors = listOf("projectId must not be blank")
            )
        }
        if (entries.isEmpty()) {
            return SidecarRestoreReport(
                projectId = cleanProjectId,
                restoredCount = 0,
                restoredBytes = 0L
            )
        }

        if (!baseDir.exists()) {
            baseDir.mkdirs()
        }
        val canonicalBase = runCatching { baseDir.canonicalFile }.getOrElse { baseDir.absoluteFile }

        var restoredCount = 0
        var restoredBytes = 0L
        val restoredPaths = mutableListOf<String>()
        val rejectedPaths = mutableListOf<String>()
        val errors = mutableListOf<String>()

        for ((rawPath, bytes) in entries) {
            val normalizedSegments = parseSafeRelativeSegments(rawPath)
            if (normalizedSegments == null || normalizedSegments.size != 2) {
                rejectedPaths += rawPath
                continue
            }

            val subdir = normalizedSegments[0]
            val fileName = normalizedSegments[1]
            val descriptor = backupSubdirectoryMap[subdir]
            if (descriptor == null) {
                rejectedPaths += rawPath
                continue
            }

            if (!fileName.startsWith(descriptor.filePrefix) ||
                !fileName.endsWith(descriptor.fileSuffix) ||
                fileName.endsWith(".tmp")
            ) {
                rejectedPaths += rawPath
                continue
            }

            var content = bytes
            val targetFile = when (descriptor.storageLayout) {
                SidecarStorageLayout.PER_PROJECT_FILE -> {
                    resolveProjectSidecarFile(baseDir, descriptor.id, cleanProjectId)
                }

                SidecarStorageLayout.PER_EPISODE_FILE -> {
                    try {
                        val snapshots = auditJson.decodeFromString<List<EpisodeSnapshot>>(bytes.decodeToString())
                        val old = snapshots.first().episodeId
                        val id = episodeIdMap[old] ?: old.takeIf { sourceProjectId == cleanProjectId && episodeIdMap.isEmpty() }
                        require(!id.isNullOrBlank() && old.isNotBlank() && sourceProjectId.isNotBlank())
                        fun name(value: String) = "snapshot_${EpisodeSnapshotStore.toSafeEpisodeId(value)}.json"
                        require(fileName == name(old) && snapshots.all { snapshot ->
                            snapshot.projectId == sourceProjectId && snapshot.episodeId == old &&
                                snapshot.shots.all { it.projectId == sourceProjectId && it.episodeId == old }
                        })
                        if (old != id || cleanProjectId != sourceProjectId) {
                            content = prettySidecarJson.encodeToString(snapshots.map { snapshot ->
                                snapshot.copy(projectId = cleanProjectId, episodeId = id,
                                    shots = snapshot.shots.map { it.copy(projectId = cleanProjectId, episodeId = id) })
                            }).encodeToByteArray()
                        }
                        File(File(baseDir, descriptor.subdirectory), name(id))
                    } catch (_: Exception) {
                        null
                    }
                }

                else -> null
            }

            if (targetFile == null) {
                rejectedPaths += rawPath
                continue
            }

            val canonicalTarget = runCatching { targetFile.canonicalFile }.getOrNull()
            if (canonicalTarget == null || !isWithinDirectory(canonicalBase, canonicalTarget)) {
                rejectedPaths += rawPath
                continue
            }

            try {
                withCanonicalPathLock(targetFile) {
                    if (descriptor.storageLayout == SidecarStorageLayout.PER_EPISODE_FILE) {
                        require(Files.notExists(targetFile.toPath())) { "分集快照已存在，拒绝覆盖" }
                    }
                    writeBytesAtomically(targetFile, content)
                }
                restoredCount++
                restoredBytes += content.size.toLong()
                restoredPaths += toRelativePosixPath(canonicalBase, canonicalTarget)
            } catch (e: Exception) {
                errors += "Failed to restore $rawPath: ${e.message}"
            }
        }

        return SidecarRestoreReport(
            projectId = cleanProjectId,
            restoredCount = restoredCount,
            restoredBytes = restoredBytes,
            restoredPaths = restoredPaths,
            rejectedPaths = rejectedPaths,
            errors = errors
        )
    }

    /**
     * Scans project-scoped sidecar directories under [baseDir] and detects files belonging to
     * projects no longer present in [activeProjectIds].
     */
    fun auditOrphanedSidecars(
        baseDir: File,
        activeProjectIds: Set<String>
    ): SidecarAuditReport {
        if (!baseDir.exists() || !baseDir.isDirectory) {
            return SidecarAuditReport(
                scannedFileCount = 0,
                orphanedEntries = emptyList(),
                totalOrphanedBytes = 0L
            )
        }

        val normalizedActiveIds = activeProjectIds
            .asSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .toSet()

        var scannedCount = 0
        val orphaned = mutableListOf<OrphanedSidecarEntry>()

        for (descriptor in descriptors) {
            if (descriptor.scope != SidecarScope.PROJECT_SCOPED || !descriptor.cascadeDeleteWithProject) {
                continue
            }
            val dir = File(baseDir, descriptor.subdirectory)
            if (!dir.exists() || !dir.isDirectory) continue

            val files = dir.listFiles().orEmpty()
                .filter { isMatchingDataFile(it, descriptor) }
                .sortedBy { it.name }

            when (descriptor.storageLayout) {
                SidecarStorageLayout.PER_PROJECT_FILE -> {
                    val activeFileNames = normalizedActiveIds
                        .mapNotNull { expectedProjectFileName(descriptor, it) }
                        .toSet()

                    for (file in files) {
                        scannedCount++
                        if (file.name !in activeFileNames) {
                            val inferredId = file.name
                                .removePrefix(descriptor.filePrefix)
                                .removeSuffix(descriptor.fileSuffix)
                                .ifBlank { null }
                            orphaned += OrphanedSidecarEntry(
                                storeId = descriptor.id,
                                file = file,
                                inferredProjectId = inferredId,
                                sizeBytes = file.length().coerceAtLeast(0L)
                            )
                        }
                    }
                }

                SidecarStorageLayout.PER_EPISODE_FILE -> {
                    for (file in files) {
                        scannedCount++
                        val referencedProjectIds = extractEpisodeSnapshotProjectIds(file)
                        if (referencedProjectIds.isNotEmpty() &&
                            referencedProjectIds.none { it in normalizedActiveIds }
                        ) {
                            orphaned += OrphanedSidecarEntry(
                                storeId = descriptor.id,
                                file = file,
                                inferredProjectId = referencedProjectIds.firstOrNull(),
                                sizeBytes = file.length().coerceAtLeast(0L)
                            )
                        }
                    }
                }

                else -> Unit
            }
        }

        val sharedOrphans = mutableListOf<SharedSidecarOrphan>()
        val auditErrors = mutableListOf<String>()
        for (descriptor in descriptors.filter { it.storageLayout == SidecarStorageLayout.SHARED_MULTI_PROJECT_FILE }) {
            val file = File(File(baseDir, descriptor.subdirectory), descriptor.filePattern)
            if (!file.isFile) continue
            scannedCount++
            try {
                withCanonicalPathLock(file) {
                    check(file.length() <= 16L * 1024 * 1024) { "共享侧车文件超过审计上限" }
                    val root = Json.parseToJsonElement(file.readText())
                    when (descriptor.id) {
                        ID_PROJECT_LIFECYCLE -> (root as? kotlinx.serialization.json.JsonObject
                            ?: error("生命周期文件不是对象")).keys.filter { it !in normalizedActiveIds }.forEach {
                            sharedOrphans.add(SharedSidecarOrphan(descriptor.id, it, it))
                        }
                        ID_SHOT_REVIEW_NOTES -> (root as? kotlinx.serialization.json.JsonArray
                            ?: error("批注文件不是数组")).forEach { element ->
                            val record = element as? kotlinx.serialization.json.JsonObject ?: error("批注记录无效")
                            val pid = (record["projectId"] as? kotlinx.serialization.json.JsonPrimitive)?.content.orEmpty()
                            if (pid.isNotBlank() && pid !in normalizedActiveIds) sharedOrphans.add(
                                SharedSidecarOrphan(descriptor.id, pid,
                                    (record["id"] as? kotlinx.serialization.json.JsonPrimitive)?.content.orEmpty()))
                        }
                    }
                }
            } catch (error: Exception) { auditErrors.add("${descriptor.id}: ${error.message}") }
        }
        val totalBytes = orphaned.sumOf { it.sizeBytes }
        return SidecarAuditReport(
            scannedFileCount = scannedCount,
            orphanedEntries = orphaned,
            totalOrphanedBytes = totalBytes,
            sharedOrphanedRecords = sharedOrphans,
            auditErrors = auditErrors
        )
    }

    private fun listCascadeDeletableProjectFiles(baseDir: File, cleanProjectId: String): List<File> {
        val found = linkedMapOf<String, File>()
        for (descriptor in descriptors) {
            if (descriptor.scope != SidecarScope.PROJECT_SCOPED || !descriptor.cascadeDeleteWithProject) {
                continue
            }
            when (descriptor.storageLayout) {
                SidecarStorageLayout.PER_PROJECT_FILE -> {
                    val file = resolveProjectSidecarFile(baseDir, descriptor.id, cleanProjectId)
                    if (file != null && file.exists() && file.isFile) {
                        found[file.absolutePath] = file
                    }
                }

                SidecarStorageLayout.PER_EPISODE_FILE -> {
                    val dir = File(baseDir, descriptor.subdirectory)
                    if (!dir.exists() || !dir.isDirectory) continue
                    val candidates = dir.listFiles().orEmpty()
                        .filter { isMatchingDataFile(it, descriptor) }
                        .sortedBy { it.name }
                    for (candidate in candidates) {
                        val referencedProjectIds = extractEpisodeSnapshotProjectIds(candidate)
                        if (cleanProjectId in referencedProjectIds) {
                            found[candidate.absolutePath] = candidate
                        }
                    }
                }

                else -> Unit
            }
        }
        return found.values.sortedBy { it.absolutePath }
    }

    private fun expectedProjectFileName(
        descriptor: SidecarStoreDescriptor,
        cleanProjectId: String
    ): String? {
        val safeToken = when (descriptor.id) {
            ID_CHARACTER_VARIANTS -> CharacterVariantStore.toSafeProjectId(cleanProjectId)
            ID_CONTINUITY_STATE -> ContinuityStateStore.toSafeProjectId(cleanProjectId)
            ID_PROJECT_MODEL_ROUTING -> ProjectModelRoutingStore.sanitizeProjectId(cleanProjectId)
            ID_PROJECT_ARCS -> sanitizeArcProjectToken(cleanProjectId)
            else -> return null
        }
        return "${descriptor.filePrefix}${safeToken}${descriptor.fileSuffix}"
    }

    private fun sanitizeArcProjectToken(projectId: String): String {
        val cleaned = projectId.trim().replace(ARC_SAFE_TOKEN_REGEX, "_")
        return cleaned.ifBlank { "default" }
    }

    private fun isMatchingDataFile(file: File, descriptor: SidecarStoreDescriptor): Boolean {
        if (!file.isFile) return false
        val name = file.name
        if (name.endsWith(".tmp")) return false
        return name.startsWith(descriptor.filePrefix) && name.endsWith(descriptor.fileSuffix)
    }

    private fun pruneShotReviewNotesForProject(file: File, cleanProjectId: String): Int =
        withCanonicalPathLock(file) {
            if (!file.exists() || !file.isFile) return@withCanonicalPathLock 0
            val raw = file.readText(Charsets.UTF_8).trim()
            if (raw.isEmpty()) return@withCanonicalPathLock 0
            val existing = auditJson.decodeFromString(
                ListSerializer(ShotReviewNote.serializer()),
                raw
            )
            val retained = existing.filterNot { it.projectId.trim() == cleanProjectId }
            val removedCount = existing.size - retained.size
            if (removedCount > 0) {
                val encoded = prettySidecarJson.encodeToString(
                    ListSerializer(ShotReviewNote.serializer()),
                    retained
                )
                writeBytesAtomically(file, encoded.toByteArray(Charsets.UTF_8))
            }
            removedCount
        }

    private fun extractEpisodeSnapshotProjectIds(file: File): Set<String> {
        if (!file.exists() || !file.isFile) return emptySet()
        return runCatching {
            val raw = file.readText(Charsets.UTF_8).trim()
            if (raw.isEmpty()) return emptySet()
            val items = auditJson.decodeFromString<List<EpisodeSnapshotProjectHeader>>(raw)
            items.asSequence()
                .map { it.projectId.trim() }
                .filter { it.isNotEmpty() }
                .toSet()
        }.getOrDefault(emptySet())
    }

    private fun parseSafeRelativeSegments(rawPath: String): List<String>? {
        val trimmed = rawPath.trim()
        if (trimmed.isEmpty()) return null
        if (trimmed.indexOf('\u0000') >= 0) return null
        if (trimmed.startsWith("/") || trimmed.startsWith("\\")) return null
        if (WINDOWS_DRIVE_PREFIX_REGEX.containsMatchIn(trimmed)) return null
        if (trimmed.contains("\\")) return null

        val segments = trimmed.split("/")
        if (segments.any { it.isEmpty() || it == "." || it == ".." }) return null
        return segments
    }

    private fun isWithinDirectory(canonicalBase: File, canonicalTarget: File): Boolean {
        val basePath = canonicalBase.path.trimEnd(File.separatorChar)
        val targetPath = canonicalTarget.path
        return targetPath.startsWith(basePath + File.separator)
    }

    private fun toRelativePosixPath(canonicalBase: File, canonicalTarget: File): String {
        val relative = canonicalBase.toPath().relativize(canonicalTarget.toPath()).toString()
        return relative.replace(File.separatorChar, '/')
    }

    private fun writeBytesAtomically(targetFile: File, bytes: ByteArray) {
        val parent = targetFile.parentFile
        if (parent != null && !parent.exists()) {
            parent.mkdirs()
        }
        val tmpFile = File(
            parent ?: File("."),
            ".${targetFile.name}.${UUID.randomUUID().toString().take(8)}.tmp"
        )
        try {
            FileOutputStream(tmpFile).use { fos ->
                fos.write(bytes)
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
        } catch (e: Exception) {
            runCatching { if (tmpFile.exists()) tmpFile.delete() }
            throw e
        }
    }
}
