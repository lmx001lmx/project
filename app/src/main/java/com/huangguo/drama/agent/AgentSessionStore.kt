package com.huangguo.drama.agent

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import java.io.File
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * Agent 会话状态原子持久化存储：`filesDir/agent_sessions/<sessionId>.json`。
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
                val tmp = File(sessionsDir, "${file.name}.tmp")
                tmp.writeText(encoded, Charsets.UTF_8)
                try {
                    Files.move(
                        tmp.toPath(),
                        file.toPath(),
                        StandardCopyOption.ATOMIC_MOVE,
                        StandardCopyOption.REPLACE_EXISTING
                    )
                } catch (_: AtomicMoveNotSupportedException) {
                    Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
                }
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

    private fun readSessionFile(file: File): AgentSessionState? {
        if (!file.exists() || !file.isFile) return null
        return runCatching {
            val raw = file.readText(Charsets.UTF_8).trim()
            if (raw.isEmpty()) null else json.decodeFromString(AgentSessionState.serializer(), raw)
        }.getOrNull()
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
    }
}
