package com.huangguo.drama.agent

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileOutputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * Agent 会话状态原子持久化存储：`filesDir/agent_sessions/<sessionId>.json`。
 * - 使用按目录路径索引的进程内锁串行化读写与删除；
 * - 写入采用唯一 `.tmp` 临时文件 + `fd.sync()` + `renameTo` 原子替换；
 * - 加载损坏 JSON 时安全回退并将损坏副本隔离为 `.corrupt` 避免静默覆盖；
 * - 加载异常中断会话时自动规范化并回写落盘；
 * - 删除会话时同步清理私有附件目录内的关联小说附件，绝不误删外部路径。
 */
class AgentSessionStore(
    private val filesDir: File,
    private val json: Json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        coerceInputValues = true
        isLenient = true
        prettyPrint = true
    }
) {
    private val sessionsDir: File = File(filesDir, SESSIONS_DIR_NAME)
    private val attachmentsDir: File = File(sessionsDir, ATTACHMENTS_DIR_NAME)
    private val ioMutex: Mutex = lockForDirectory(sessionsDir)

    suspend fun listSessions(): List<AgentSessionSummary> = listSessionSummaries()

    suspend fun listSessionSummaries(): List<AgentSessionSummary> = ioMutex.withLock {
        withContext(Dispatchers.IO) {
            listSessionSummariesLocked()
        }
    }

    suspend fun loadSession(sessionId: String): AgentSessionState? = ioMutex.withLock {
        withContext(Dispatchers.IO) {
            val file = sessionFileFor(sessionId) ?: return@withContext null
            readSessionFileLocked(file, persistNormalized = true)
        }
    }

    suspend fun saveSession(state: AgentSessionState) {
        val file = sessionFileFor(state.sessionId)
            ?: throw IllegalArgumentException("无效的会话 ID: ${state.sessionId}")
        ioMutex.withLock {
            withContext(Dispatchers.IO) {
                sessionsDir.mkdirs()
                val persisted = normalizeForSave(state)
                val encoded = json.encodeToString(AgentSessionState.serializer(), persisted)
                writeFileAtomically(file, encoded)
            }
        }
    }

    suspend fun deleteSession(sessionId: String): Boolean = ioMutex.withLock {
        withContext(Dispatchers.IO) {
            val file = sessionFileFor(sessionId) ?: return@withContext false
            if (!file.exists() || !file.isFile) return@withContext false
            val candidateAttachment = readAttachedNovelPathSilently(file)
            val deleted = file.delete()
            if (deleted && candidateAttachment != null) {
                cleanupUnreferencedPrivateAttachmentsLocked(setOf(candidateAttachment))
            }
            deleted
        }
    }

    suspend fun deleteSessions(sessionIds: Collection<String>): Set<String> = ioMutex.withLock {
        withContext(Dispatchers.IO) {
            if (sessionIds.isEmpty()) return@withContext emptySet()
            val deletedIds = LinkedHashSet<String>()
            val seenFileNames = HashSet<String>()
            val candidateAttachments = LinkedHashSet<String>()

            for (rawId in sessionIds) {
                val trimmedId = rawId.trim()
                val file = sessionFileFor(trimmedId) ?: continue
                if (!seenFileNames.add(file.name)) continue
                if (!file.exists() || !file.isFile) continue
                val attachedPath = readAttachedNovelPathSilently(file)
                if (file.delete()) {
                    deletedIds.add(trimmedId)
                    if (attachedPath != null) {
                        candidateAttachments.add(attachedPath)
                    }
                }
            }

            if (candidateAttachments.isNotEmpty()) {
                cleanupUnreferencedPrivateAttachmentsLocked(candidateAttachments)
            }
            deletedIds
        }
    }

    suspend fun findLatestSessionForProject(projectId: String): AgentSessionState? {
        val cleanProjectId = projectId.trim()
        if (cleanProjectId.isEmpty()) return null
        return ioMutex.withLock {
            withContext(Dispatchers.IO) {
                val match = listSessionSummariesLocked().firstOrNull { it.projectId == cleanProjectId }
                    ?: return@withContext null
                val file = sessionFileFor(match.sessionId) ?: return@withContext null
                readSessionFileLocked(file, persistNormalized = true)
            }
        }
    }

    /**
     * 将大篇幅附带小说正文落盘至会话附件目录，避免撑爆 UI 与每轮 LLM 上下文。
     */
    suspend fun saveAttachedNovelText(
        sessionId: String,
        title: String,
        novelText: String
    ): File = ioMutex.withLock {
        withContext(Dispatchers.IO) {
            attachmentsDir.mkdirs()
            val safeSession = sanitizeSessionId(sessionId).ifEmpty { "session" }
            val safeTitle = sanitizeSessionId(title).take(32).ifEmpty { "novel" }
            val seq = attachmentSeq.incrementAndGet()
            val target = File(
                attachmentsDir,
                "${safeSession}_${safeTitle}_${System.currentTimeMillis()}_$seq.txt"
            )
            writeFileAtomically(target, novelText)
            target
        }
    }

    private fun listSessionSummariesLocked(): List<AgentSessionSummary> {
        if (!sessionsDir.exists() || !sessionsDir.isDirectory) {
            return emptyList()
        }
        val files = sessionsDir.listFiles { file ->
            file.isFile &&
                file.name.endsWith(".json") &&
                !file.name.startsWith(".") &&
                !file.name.endsWith(".tmp")
        } ?: return emptyList()

        return files.mapNotNull { file ->
            readSessionFileLocked(file, persistNormalized = false)?.toSummary()
        }.sortedWith(
            compareByDescending<AgentSessionSummary> { it.updatedAtMs }
                .thenBy { it.sessionId }
        )
    }

    private fun readSessionFileLocked(
        file: File,
        persistNormalized: Boolean
    ): AgentSessionState? {
        if (!file.exists() || !file.isFile) return null
        return try {
            val raw = file.readText(Charsets.UTF_8).trim()
            if (raw.isEmpty()) {
                quarantineCorruptedFile(file, IllegalStateException("Empty session JSON file"))
                null
            } else {
                val decoded = json.decodeFromString(AgentSessionState.serializer(), raw)
                val normalized = normalizeLoadedState(decoded, file)
                if (persistNormalized && normalized != decoded) {
                    runCatching {
                        val encoded = json.encodeToString(AgentSessionState.serializer(), normalized)
                        writeFileAtomically(file, encoded)
                    }
                }
                normalized
            }
        } catch (e: Exception) {
            quarantineCorruptedFile(file, e)
            null
        }
    }

    private fun normalizeForSave(state: AgentSessionState): AgentSessionState {
        val safeSpent = if (!state.spentCny.isFinite() || state.spentCny < 0.0) 0.0 else state.spentCny
        val safeUpdatedAt = if (state.updatedAtMs > 0L) state.updatedAtMs else System.currentTimeMillis()
        val safeAttachedPath = state.attachedNovelFilePath?.trim()?.takeIf { it.isNotEmpty() }
        return state.copy(
            approvalPolicy = state.approvalPolicy.sanitized(),
            spentCny = safeSpent,
            attachedNovelFilePath = safeAttachedPath,
            updatedAtMs = safeUpdatedAt
        )
    }

    private fun normalizeLoadedState(
        state: AgentSessionState,
        sourceFile: File
    ): AgentSessionState {
        val now = System.currentTimeMillis()
        val safeSessionId = state.sessionId.trim().ifEmpty { sourceFile.nameWithoutExtension }
        val safePolicy = state.approvalPolicy.sanitized()
        val safeSpent = if (!state.spentCny.isFinite() || state.spentCny < 0.0) 0.0 else state.spentCny
        val safeAttachedPath = state.attachedNovelFilePath?.trim()?.takeIf { it.isNotEmpty() }
        val fallbackUpdatedAt = sourceFile.lastModified().takeIf { it > 0L } ?: now
        val safeUpdatedAt = if (state.updatedAtMs > 0L) state.updatedAtMs else fallbackUpdatedAt

        val hasDanglingInvocations = state.messages.any { msg ->
            msg.toolInvocations.any {
                it.status == ToolCallStatus.PENDING || it.status == ToolCallStatus.RUNNING
            }
        }
        val normalizedMessages = if (!hasDanglingInvocations) {
            state.messages
        } else {
            state.messages.map { msg ->
                if (msg.toolInvocations.none {
                        it.status == ToolCallStatus.PENDING || it.status == ToolCallStatus.RUNNING
                    }
                ) {
                    msg
                } else {
                    msg.copy(
                        toolInvocations = msg.toolInvocations.map { inv ->
                            if (inv.status == ToolCallStatus.PENDING || inv.status == ToolCallStatus.RUNNING) {
                                inv.copy(
                                    status = ToolCallStatus.FAILED,
                                    summary = inv.summary.ifBlank { "执行已中断（recovered）" },
                                    payloadJson = inv.payloadJson.ifBlank { INTERRUPTED_PAYLOAD_JSON },
                                    finishedAtMs = if (inv.finishedAtMs > 0L) inv.finishedAtMs else now
                                )
                            } else {
                                inv
                            }
                        }
                    )
                }
            }
        }

        return state.copy(
            sessionId = safeSessionId,
            messages = normalizedMessages,
            isRunning = false,
            approvalPolicy = safePolicy,
            spentCny = safeSpent,
            attachedNovelFilePath = safeAttachedPath,
            updatedAtMs = safeUpdatedAt
        )
    }

    private fun readAttachedNovelPathSilently(file: File): String? = runCatching {
        val raw = file.readText(Charsets.UTF_8).trim()
        if (raw.isEmpty()) return@runCatching null
        json.decodeFromString(AgentSessionState.serializer(), raw)
            .attachedNovelFilePath
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
    }.getOrNull()

    private fun cleanupUnreferencedPrivateAttachmentsLocked(candidatePaths: Set<String>) {
        if (candidatePaths.isEmpty()) return
        val remainingReferencedCanonicalPaths = collectRemainingAttachmentCanonicalPathsLocked()
        for (path in candidatePaths) {
            val candidateFile = File(path)
            if (!isSafePrivateAttachment(candidateFile)) continue
            val canonicalKey = canonicalPathOf(candidateFile)
            if (canonicalKey in remainingReferencedCanonicalPaths) continue
            runCatching { candidateFile.delete() }
        }
    }

    private fun collectRemainingAttachmentCanonicalPathsLocked(): Set<String> {
        if (!sessionsDir.exists() || !sessionsDir.isDirectory) return emptySet()
        val files = sessionsDir.listFiles { file ->
            file.isFile &&
                file.name.endsWith(".json") &&
                !file.name.startsWith(".") &&
                !file.name.endsWith(".tmp")
        } ?: return emptySet()

        val referenced = HashSet<String>()
        for (file in files) {
            val attachedPath = readAttachedNovelPathSilently(file) ?: continue
            referenced.add(canonicalPathOf(File(attachedPath)))
        }
        return referenced
    }

    private fun isSafePrivateAttachment(candidate: File): Boolean {
        if (!candidate.exists() || !candidate.isFile) return false
        if (runCatching { Files.isSymbolicLink(candidate.toPath()) }.getOrDefault(true)) {
            return false
        }
        val basePath = runCatching { attachmentsDir.canonicalFile.toPath() }
            .getOrElse { attachmentsDir.absoluteFile.toPath().normalize() }
        val targetPath = runCatching { candidate.canonicalFile.toPath() }
            .getOrElse { candidate.absoluteFile.toPath().normalize() }
        return targetPath != basePath && targetPath.startsWith(basePath)
    }

    private fun quarantineCorruptedFile(file: File, reason: Throwable? = null): File? {
        return runCatching {
            if (!file.exists()) return null
            val parent = file.parentFile ?: sessionsDir
            val uniqueToken = "${System.currentTimeMillis()}_${corruptFileSeq.incrementAndGet()}"
            val quarantined = File(parent, "${file.name}.$uniqueToken.corrupt")
            val moved = file.renameTo(quarantined) || runCatching {
                Files.move(
                    file.toPath(),
                    quarantined.toPath(),
                    StandardCopyOption.REPLACE_EXISTING
                )
                true
            }.getOrElse {
                file.copyTo(quarantined, overwrite = true)
                file.delete()
            }
            if (moved) {
                val detail = reason?.message?.take(120).orEmpty()
                System.err.println(
                    "[AgentSessionStore] Quarantined corrupt session file ${file.name} -> ${quarantined.name}" +
                        if (detail.isNotEmpty()) " ($detail)" else ""
                )
                quarantined
            } else {
                null
            }
        }.getOrNull()
    }

    private fun writeFileAtomically(target: File, content: String) {
        val parent = target.parentFile ?: sessionsDir
        if (!parent.exists()) {
            parent.mkdirs()
        }
        val uniqueToken = "${System.nanoTime()}_${tempFileSeq.incrementAndGet()}"
        val tmp = File(parent, ".${target.name}.$uniqueToken.tmp")
        var moved = false
        try {
            FileOutputStream(tmp).use { fos ->
                fos.write(content.toByteArray(Charsets.UTF_8))
                fos.flush()
                runCatching { fos.fd.sync() }
            }
            if (tmp.renameTo(target)) {
                moved = true
            } else {
                try {
                    Files.move(
                        tmp.toPath(),
                        target.toPath(),
                        StandardCopyOption.ATOMIC_MOVE,
                        StandardCopyOption.REPLACE_EXISTING
                    )
                    moved = true
                } catch (_: AtomicMoveNotSupportedException) {
                    Files.move(
                        tmp.toPath(),
                        target.toPath(),
                        StandardCopyOption.REPLACE_EXISTING
                    )
                    moved = true
                }
            }
        } finally {
            if (!moved && tmp.exists()) {
                runCatching { tmp.delete() }
            }
        }
    }

    private fun sessionFileFor(sessionId: String): File? {
        val sanitized = sanitizeSessionId(sessionId)
        if (sanitized.isEmpty()) return null
        return File(sessionsDir, "$sanitized.json")
    }

    private fun sanitizeSessionId(raw: String): String =
        raw.trim().replace(Regex("[^a-zA-Z0-9_-]"), "_")

    private fun AgentSessionState.toSummary(): AgentSessionSummary {
        val lastVisible = messages.lastOrNull { it.content.isNotBlank() }?.content.orEmpty()
        return AgentSessionSummary(
            sessionId = sessionId,
            projectId = projectId,
            projectTitle = projectTitle,
            messageCount = messages.size,
            lastMessagePreview = lastVisible.take(120),
            hasPendingApproval = pendingApproval != null,
            latestPreviewVideoPath = latestPreviewVideoPath,
            updatedAtMs = updatedAtMs
        )
    }

    companion object {
        const val SESSIONS_DIR_NAME = "agent_sessions"
        const val ATTACHMENTS_DIR_NAME = "attachments"

        private const val INTERRUPTED_PAYLOAD_JSON = """{"skipped":true,"reason":"recovered"}"""
        private val directoryLocks = ConcurrentHashMap<String, Mutex>()
        private val tempFileSeq = AtomicLong(0L)
        private val corruptFileSeq = AtomicLong(0L)
        private val attachmentSeq = AtomicLong(0L)

        private fun lockForDirectory(dir: File): Mutex =
            directoryLocks.computeIfAbsent(canonicalPathOf(dir)) { Mutex() }

        private fun canonicalPathOf(file: File): String =
            runCatching { file.canonicalPath }.getOrElse { file.absoluteFile.normalize().path }
    }
}
