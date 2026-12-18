package com.huangguo.drama.agent

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromStream
import kotlinx.serialization.json.encodeToStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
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
@OptIn(ExperimentalSerializationApi::class)
class AgentSessionStore(
    private val filesDir: File,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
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
    private val reader = Json(json) {
        ignoreUnknownKeys = true
        // 旧数据中的非有限金额在读取后立即规范化，写入仍使用严格 JSON。
        allowSpecialFloatingPointValues = true
    }

    @Serializable
    private data class SessionHeader(val sessionId: String, val attachedNovelFilePath: String? = null)

    @Serializable
    private data class MessagePreview(val content: String)

    @Serializable
    private data class ApprovalPreview(val id: String, val kind: String? = null)

    @Serializable
    private data class SessionPreview(
        val sessionId: String,
        val projectId: String = "",
        val projectTitle: String = "",
        val messages: List<MessagePreview> = emptyList(),
        val pendingApproval: ApprovalPreview? = null,
        val updatedAtMs: Long = 0L
    )

    suspend fun listSessions(): List<AgentSessionSummary> = listSessionSummaries()

    suspend fun listSessionSummaries(query: String = ""): List<AgentSessionSummary> = ioMutex.withLock {
        withContext(ioDispatcher) {
            listSessionSummariesLocked(query.trim())
        }
    }

    suspend fun loadSession(sessionId: String): AgentSessionState? = ioMutex.withLock {
        withContext(ioDispatcher) {
            readSessionLocked(sessionId)
        }
    }

    suspend fun saveSession(state: AgentSessionState) {
        val id = state.sessionId.trim()
        require(id.isNotEmpty()) { "无效的会话 ID" }
        ioMutex.withLock {
            withContext(ioDispatcher) {
                sessionsDir.mkdirs()
                val file = sessionFileFor(id)
                // 旧版可能将 sess.1 存到 sess_1.json。先迁移旧文件，绝不覆盖别的会话。
                val existing = if (file.exists()) {
                    readHeaderOrNull(file) ?: run {
                        quarantineCorruptedFile(file)
                        null
                    }
                } else {
                    null
                }
                if (existing != null && existing.sessionId != id) {
                    val destination = sessionFileFor(existing.sessionId)
                    check(destination != file && legacyFileFor(existing.sessionId) == file)
                    Files.move(file.toPath(), destination.toPath())
                }
                val legacy = legacyFileFor(id)?.takeIf { it != file && it.isFile && !file.exists() }
                val legacyHeader = legacy?.let { legacyFile ->
                    readHeaderOrNull(legacyFile) ?: run {
                        quarantineCorruptedFile(legacyFile)
                        null
                    }
                }?.takeIf { it.sessionId == id }
                val previous = existing?.takeIf { it.sessionId == id } ?: legacyHeader
                val persisted = normalizeForSave(state.copy(sessionId = id))
                if (legacyHeader != null) Files.move(requireNotNull(legacy).toPath(), file.toPath())
                writeSession(file, persisted)
                previous?.attachedNovelFilePath?.takeIf { it != persisted.attachedNovelFilePath }?.let {
                    cleanupUnreferencedPrivateAttachmentsLocked(setOf(it))
                }
            }
        }
    }

    suspend fun deleteSession(sessionId: String): Boolean = deleteSessions(listOf(sessionId)).isNotEmpty()

    suspend fun deleteSessions(sessionIds: Collection<String>): Set<String> = ioMutex.withLock {
        withContext(ioDispatcher) {
            if (sessionIds.isEmpty()) return@withContext emptySet()
            val deletedIds = LinkedHashSet<String>()
            val candidateAttachments = LinkedHashSet<String>()

            for (trimmedId in sessionIds.map { it.trim() }.distinct()) {
                val file = existingFileFor(trimmedId) ?: continue
                val header = readHeaderOrNull(file) ?: continue
                if (header.sessionId != trimmedId) continue
                if (file.delete()) {
                    deletedIds.add(trimmedId)
                    header.attachedNovelFilePath?.let { candidateAttachments.add(it) }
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
            withContext(ioDispatcher) {
                val match = listSessionSummariesLocked().firstOrNull { it.projectId == cleanProjectId }
                    ?: return@withContext null
                readSessionLocked(match.sessionId)
            }
        }
    }

    /**
     * 将大篇幅附带小说正文落盘至会话附件目录，避免撑爆 UI 与每轮 LLM 上下文。
     */
    suspend fun saveAttachedNovelText(
        sessionId: String,
        title: String,
        novelText: String,
        book: com.huangguo.drama.domain.ParsedNovelBook? = null
    ): File = ioMutex.withLock {
        withContext(ioDispatcher) {
            attachmentsDir.mkdirs()
            val safeSession = sessionFileFor(sessionId.trim().ifEmpty { "session" }).nameWithoutExtension.take(72)
            val safeTitle = sanitizeSessionId(title.take(32)).ifEmpty { "novel" }
            val seq = attachmentSeq.incrementAndGet()
            val target = File(
                attachmentsDir,
                "${safeSession}_${safeTitle}_${System.currentTimeMillis()}_$seq" + if (book == null) ".txt" else ".book"
            )
            writeFileAtomically(target) { stream ->
                if (book != null) writeReviewedBook(stream, book)
                else stream.bufferedWriter().apply { write(novelText); flush() }
            }
            target
        }
    }

    suspend fun discardUnreferencedAttachment(path: String) = ioMutex.withLock {
        withContext(ioDispatcher) { cleanupUnreferencedPrivateAttachmentsLocked(setOf(path)) }
    }

    private fun listSessionSummariesLocked(query: String = ""): List<AgentSessionSummary> {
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
            val preview = readJsonOrNull<SessionPreview>(file) ?: return@mapNotNull null
            val match = if (query.isEmpty()) null else preview.messages.lastOrNull {
                it.content.contains(query, ignoreCase = true)
            }
            if (match == null && !preview.projectTitle.contains(query, ignoreCase = true)) return@mapNotNull null
            val summary = preview.toSummary(file)
            if (match == null) summary else {
                val index = match.content.indexOf(query, ignoreCase = true)
                summary.copy(lastMessagePreview = AgentContextCompactor.safeHeadSlice(
                    match.content.drop((index - 12).coerceAtLeast(0)), 120))
            }
        }.sortedWith(
            compareByDescending<AgentSessionSummary> { it.updatedAtMs }
                .thenBy { it.sessionId }
        )
    }

    private inline fun <reified T> readJsonOrNull(file: File): T? = try {
        file.inputStream().buffered().use { reader.decodeFromStream<T>(it) }
    } catch (e: SerializationException) {
        if (e.cause !is IOException) quarantineCorruptedFile(file, e)
        null
    } catch (_: IOException) {
        null
    } catch (_: SecurityException) {
        null
    }

    private fun readSessionLocked(sessionId: String): AgentSessionState? {
        val id = sessionId.trim()
        val file = existingFileFor(id) ?: return null
        val decoded = readJsonOrNull<AgentSessionState>(file) ?: return null
        if (decoded.sessionId.trim().ifEmpty { file.nameWithoutExtension } != id) return null
        val normalized = normalizeLoadedState(decoded.sanitizedCosts(), file)
        if (normalized != decoded) {
            runCatching { writeSession(file, normalized) }
        }
        return normalized
    }

    private fun normalizeForSave(state: AgentSessionState): AgentSessionState {
        val safeUpdatedAt = if (state.updatedAtMs > 0L) state.updatedAtMs else System.currentTimeMillis()
        val safeAttachedPath = state.attachedNovelFilePath?.trim()?.takeIf { it.isNotEmpty() }
        return state.sanitizedCosts().copy(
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
            attachedNovelFilePath = safeAttachedPath,
            updatedAtMs = safeUpdatedAt
        )
    }

    private fun readHeader(file: File): SessionHeader {
        val header = file.inputStream().buffered().use { reader.decodeFromStream<SessionHeader>(it) }
        return SessionHeader(
            header.sessionId.trim().ifEmpty { file.nameWithoutExtension },
            header.attachedNovelFilePath?.trim()?.takeIf { it.isNotEmpty() }
        )
    }

    private fun readHeaderOrNull(file: File): SessionHeader? = try {
        readHeader(file)
    } catch (_: Exception) {
        null
    }

    private fun cleanupUnreferencedPrivateAttachmentsLocked(candidatePaths: Set<String>) {
        if (candidatePaths.isEmpty()) return
        val remainingReferencedCanonicalPaths = collectRemainingAttachmentCanonicalPathsLocked() ?: return
        for (path in candidatePaths) {
            val candidateFile = File(path)
            if (!isSafePrivateAttachment(candidateFile)) continue
            val canonicalKey = canonicalPathOf(candidateFile)
            if (canonicalKey in remainingReferencedCanonicalPaths) continue
            runCatching { candidateFile.delete() }
        }
    }

    private fun collectRemainingAttachmentCanonicalPathsLocked(): Set<String>? {
        if (!sessionsDir.isDirectory) return null
        val files = sessionsDir.listFiles { file ->
            file.isFile &&
                file.name.endsWith(".json") &&
                !file.name.startsWith(".") &&
                !file.name.endsWith(".tmp")
        } ?: return null

        val referenced = HashSet<String>()
        for (file in files) {
            val header = readHeaderOrNull(file) ?: return null
            val attachedPath = header.attachedNovelFilePath ?: continue
            referenced.add(canonicalPathOf(File(attachedPath)))
        }
        return referenced
    }

    private fun isSafePrivateAttachment(candidate: File): Boolean {
        if (!candidate.exists() || !candidate.isFile) return false
        if (runCatching { Files.isSymbolicLink(sessionsDir.toPath()) }.getOrDefault(true) ||
            runCatching { Files.isSymbolicLink(candidate.toPath()) }.getOrDefault(true) ||
            runCatching { Files.isSymbolicLink(attachmentsDir.toPath()) }.getOrDefault(true)
        ) {
            return false
        }
        val sessionsPath = runCatching { sessionsDir.canonicalFile.toPath() }.getOrNull() ?: return false
        val basePath = runCatching { attachmentsDir.canonicalFile.toPath() }.getOrNull() ?: return false
        val expectedBasePath = sessionsPath.resolve(ATTACHMENTS_DIR_NAME).normalize()
        if (basePath != expectedBasePath) return false
        val targetPath = runCatching { candidate.canonicalFile.toPath() }.getOrNull() ?: return false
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

    private fun writeSession(file: File, state: AgentSessionState) {
        writeFileAtomically(file) { json.encodeToStream(state, it) }
    }

    private fun writeFileAtomically(target: File, write: (FileOutputStream) -> Unit) {
        val parent = target.parentFile ?: sessionsDir
        if (!parent.exists()) {
            parent.mkdirs()
        }
        val uniqueToken = "${System.nanoTime()}_${tempFileSeq.incrementAndGet()}"
        val tmp = File(parent, ".${target.name}.$uniqueToken.tmp")
        var moved = false
        try {
            FileOutputStream(tmp).use { fos ->
                write(fos)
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

    private fun existingFileFor(id: String): File? {
        if (id.isEmpty()) return null
        return sessionFileFor(id).takeIf { it.isFile } ?: legacyFileFor(id)?.takeIf { it.isFile }
    }

    private fun legacyFileFor(id: String): File? = sanitizeSessionId(id).takeIf { it.length <= 250 }
        ?.let { File(sessionsDir, "$it.json") }

    private fun sessionFileFor(id: String): File {
        if (id.length <= 160 && id == sanitizeSessionId(id)) return File(sessionsDir, "$id.json")
        // 点号使散列文件名与所有旧版文件名分属不同命名空间。
        val digest = MessageDigest.getInstance("SHA-256").digest(id.toByteArray(Charsets.UTF_8))
        val key = digest.joinToString("") { (it.toInt() and 255).toString(16).padStart(2, '0') }
        return File(sessionsDir, "id.$key.json")
    }

    private fun sanitizeSessionId(raw: String): String =
        raw.trim().replace(Regex("[^a-zA-Z0-9_-]"), "_")

    private fun SessionPreview.toSummary(file: File): AgentSessionSummary {
        val lastVisible = messages.lastOrNull { it.content.isNotBlank() }?.content.orEmpty()
        return AgentSessionSummary(
            sessionId = sessionId.trim().ifEmpty { file.nameWithoutExtension },
            projectId = projectId,
            projectTitle = projectTitle,
            messageCount = messages.size,
            lastMessagePreview = AgentContextCompactor.safeHeadSlice(lastVisible, 120),
            hasPendingApproval = pendingApproval != null && pendingApproval.kind != ApprovalKind.BUDGET_LIMIT.name,
            updatedAtMs = updatedAtMs.takeIf { it > 0 } ?: file.lastModified()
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
            runCatching { file.canonicalPath }.getOrElse { file.absoluteFile.toPath().normalize().toString() }
    }
}
