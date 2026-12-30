package com.huangguo.drama.data

import com.huangguo.drama.data.remote.BudgetExceededException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

suspend fun DramaRepository.isProjectTrashed(projectId: String): Boolean =
    projectId.isNotBlank() && withContext(Dispatchers.IO) {
        projectLifecycleStore(primarySidecarStoreDir()).isTrashed(projectId)
    }

suspend fun DramaRepository.requireProductionAllowed(projectId: String) {
    val trashed = try {
        isProjectTrashed(projectId)
    } catch (e: CorruptedProjectLifecycleException) {
        throw BudgetExceededException(e.message ?: "项目生命周期文件已损坏，已阻止继续生产")
    }
    if (trashed) throw BudgetExceededException("项目已移入回收站，请恢复后手动继续生产")
}

private val checkpointMigrationLock = Any()

/** Move pre-upgrade checkpoints before either the Agent or the studio opens a chapter. */
suspend fun DramaRepository.scriptCheckpointRoot(): File = withContext(Dispatchers.IO) {
    val root = primarySidecarStoreDir()
    val legacy = appContext?.cacheDir?.let { File(it, "script_resume") } ?: return@withContext root
    val managed = File(root, "script_resume")
    synchronized(checkpointMigrationLock) {
        if (legacy.canonicalFile != managed.canonicalFile && !Files.notExists(legacy.toPath())) {
            Files.createDirectories(managed.toPath())
            val files = checkNotNull(legacy.listFiles()) { "无法读取旧版拆章断点" }
            for (old in files.filter { it.isFile && it.extension == "json" }) {
                val target = File(managed, old.name)
                if (Files.notExists(target.toPath())) {
                    try {
                        Files.move(old.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE)
                    } catch (_: java.nio.file.AtomicMoveNotSupportedException) {
                        Files.move(old.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
                    }
                } else {
                    // A managed copy supersedes the cache; never resurrect it after completion.
                    Files.delete(old.toPath())
                }
            }
        }
    }
    root
}
