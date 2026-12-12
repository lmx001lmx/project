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

/**
 * Agent 会话状态原子持久化存储：`filesDir/agent_sessions/<sessionId>.json`。
 * 写入前调用 `fd.sync()` 确保落盘，损坏文件自动隔离为 `.corrupted.<ts>`。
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
    private val ioMutex = Mutex()
    private val sessionsDir: File = File(filesDir, SESSIONS_DIR_NAME)
    private val attachmentsDir: File = File(sessionsDir, ATTACHMENTS_DIR_NAME)

    suspend fun listSessions(): List<AgentSessionSummary> = ioMutex.withLock {
        withContext(Dispatchers.IO) {
            if (!sessionsDir.exists() || !sessionsDir.isDirectory) {
                return@withContext emptyList()
            }
            val files = sessionsDir.listFiles { file ->
                file.isFile && file.name.endsWith(".json") && !file.name.endsWith(".tmp")
            } ?: return@withContext emptyList()

            files.mapNotNull { file ->
                readSessionFile(file)?.toSummary()
            }.sortedByDescending { it.updatedAtMs }
        }
    }

    suspend fun loadSession(sessionId: String): AgentSessionState? = ioMutex.withLock {
        withContext(Dispatchers.IO) {
            val file = sessionFileFor(sessionId) ?: return@withContext null
            readSessionFile(file)
        }
    }

    suspend fun saveSession(state: AgentSessionState) {
        val file = sessionFileFor(state.sessionId)
            ?: throw IllegalArgumentException("无效的会话 ID: ${state.sessionId}")
        ioMutex.withLock {
            withContext(Dispatchers.IO) {
                sessionsDir.mkdirs()
                val persisted = state.copy(
                    updatedAtMs = if (state.updatedAtMs > 0L) state.updatedAtMs else System.currentTimeMillis()
                )
                val encoded = json.encodeToString(AgentSessionState.serializer(), persisted)
                writeFileAtomically(file, encoded)
            }
        }
    }

    suspend fun deleteSession(sessionId: String): Boolean = ioMutex.withLock {
        withContext(Dispatchers.IO) {
            val file = sessionFileFor(sessionId) ?: return@withContext false
            if (!file.exists()) return@withContext false
            file.delete()
        }
    }

    suspend fun findLatestSessionForProject(projectId: String): AgentSessionState? {
        val cleanProjectId = projectId.trim()
        if (cleanProjectId.isEmpty()) return null
        val match = listSessions().firstOrNull { it.projectId == cleanProjectId } ?: return null
        return loadSession(match.sessionId)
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
            val target = File(attachmentsDir, "${safeSession}_${safeTitle}_${System.currentTimeMillis()}.txt")
            writeFileAtomically(target, novelText)
            target
        }
    }

    private fun readSessionFile(file: File): AgentSessionState? {
        if (!file.exists() || !file.isFile) return null
        return try {
            val raw = file.readText(Charsets.UTF_8).trim()
            if (raw.isEmpty()) {
                quarantineCorruptedFile(file)
                null
            } else {
                json.decodeFromString(AgentSessionState.serializer(), raw)
            }
        } catch (_: Exception) {
            quarantineCorruptedFile(file)
            null
        }
    }

    private fun quarantineCorruptedFile(file: File) {
        runCatching {
            if (!file.exists()) return
            val parent = file.parentFile ?: sessionsDir
            val quarantined = File(parent, "${file.name}.corrupted.${System.currentTimeMillis()}")
            try {
                Files.move(
                    file.toPath(),
                    quarantined.toPath(),
                    StandardCopyOption.REPLACE_EXISTING
                )
            } catch (_: Exception) {
                file.copyTo(quarantined, overwrite = true)
                file.delete()
            }
        }
    }

    private fun writeFileAtomically(target: File, content: String) {
        val parent = target.parentFile ?: sessionsDir
        parent.mkdirs()
        val tmp = File(parent, "${target.name}.tmp")
        FileOutputStream(tmp).use { fos ->
            fos.write(content.toByteArray(Charsets.UTF_8))
            fos.flush()
            runCatching { fos.fd.sync() }
        }
        try {
            Files.move(
                tmp.toPath(),
                target.toPath(),
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING
            )
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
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
    }
}
