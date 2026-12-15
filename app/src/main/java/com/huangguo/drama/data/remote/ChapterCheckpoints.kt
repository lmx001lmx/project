package com.huangguo.drama.data.remote

import com.huangguo.drama.data.ScriptRequestBudget
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okio.ByteString.Companion.encodeUtf8
import java.io.File
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.coroutineContext

/** Only validated responses, never prompts, raw HTTP envelopes, credentials or approvals. */
@Serializable
internal data class ChapterResponse(val bundle: GeneratedStoryboardBundle, val truncated: Boolean)

internal class ChapterCheckpoint(
    val responses: MutableMap<String, ChapterResponse>,
    private val onPersist: (suspend () -> Unit)? = null
) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<ChapterCheckpoint>

    suspend fun record(requestKey: String, response: ChapterResponse) {
        synchronized(responses) {
            responses[requestKey] = response
        }
        withContext(NonCancellable) {
            onPersist?.invoke()
        }
        currentCoroutineContext().ensureActive()
    }
}

/** Defer deleting script LLM checkpoints until the surrounding Room transaction succeeds. */
internal class ScriptCheckpointCommit : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<ScriptCheckpointCommit>

    private val cleanups = java.util.Collections.synchronizedList(mutableListOf<suspend () -> Unit>())

    internal fun registerCleanup(cleanup: suspend () -> Unit) {
        cleanups.add(cleanup)
    }

    suspend fun markCommitted() {
        val pending = synchronized(cleanups) { cleanups.toList().also { cleanups.clear() } }
        withContext(NonCancellable) {
            pending.forEach { it() }
        }
    }
}

/** An interrupted split may contain several chapters, each with several chunks and tail continuations. */
internal class ChapterCheckpoints {
    private val paused = mutableMapOf<String, LinkedHashMap<String, ChapterCheckpoint>>()
    private val running = mutableSetOf<String>()
    private val persistMutex = Mutex()

    private fun projectBucket(projectId: String): String =
        projectId.trim().takeIf { it.isNotEmpty() }?.encodeUtf8()?.sha256()?.hex()?.take(24) ?: "_global"

    suspend fun <T> resume(vararg inputs: String, work: suspend () -> T): T {
        if (coroutineContext[ChapterCheckpoint] != null) return work()
        val projectId = inputs.getOrNull(1)?.takeIf { inputs.firstOrNull() in setOf("novel", "chapter") }.orEmpty()
        val bucket = projectBucket(projectId)
        val key = Json.encodeToString(inputs.toList()).encodeUtf8().sha256().hex()
        val activeRunKey = "$bucket:$key"
        val budgetRoot = coroutineContext[ScriptRequestBudget]?.checkpointDir
        val file = budgetRoot?.let {
            if (bucket == "_global") File(it, "script_resume/$key.json")
            else File(it, "script_resume/$bucket/$key.json")
        }
        val legacyFile = if (bucket == "_global" || budgetRoot == null) null else File(budgetRoot, "script_resume/$key.json")
        val commitHandle = coroutineContext[ScriptCheckpointCommit]
        val memory = synchronized(paused) {
            if (!running.add(activeRunKey)) throw BudgetExceededException("相同章节正在改编，已阻止重复付费请求")
            paused[bucket]?.get(key)
        }
        try {
            val existingResponses = (memory?.let { synchronized(it.responses) { it.responses.toMutableMap() } })
                ?: read(file?.takeIf { Files.exists(it.toPath()) } ?: legacyFile)
            lateinit var checkpoint: ChapterCheckpoint
            checkpoint = ChapterCheckpoint(existingResponses) {
                if (synchronized(checkpoint.responses) { checkpoint.responses.isNotEmpty() }) {
                    rememberInMemory(bucket, key, checkpoint)
                    if (file != null) saveStrict(file, checkpoint)
                }
            }
            val result = try {
                withContext(checkpoint) { work() }
            } catch (stop: Throwable) {
                if (synchronized(checkpoint.responses) { checkpoint.responses.isNotEmpty() }) {
                    rememberInMemory(bucket, key, checkpoint)
                    if (file != null) {
                        withContext(NonCancellable) {
                            runCatching { saveStrict(file, checkpoint) }
                        }
                    }
                }
                throw stop
            }
            if (commitHandle != null) {
                if (synchronized(checkpoint.responses) { checkpoint.responses.isNotEmpty() }) {
                    rememberInMemory(bucket, key, checkpoint)
                    if (file != null) {
                        withContext(NonCancellable) { saveStrict(file, checkpoint) }
                    }
                }
                commitHandle.registerCleanup {
                    synchronized(paused) {
                        paused[bucket]?.remove(key)
                        if (paused[bucket]?.isEmpty() == true) paused.remove(bucket)
                    }
                    withContext(Dispatchers.IO) {
                        persistMutex.withLock {
                            file?.let { Files.deleteIfExists(it.toPath()) }
                            legacyFile?.let { Files.deleteIfExists(it.toPath()) }
                        }
                    }
                }
            } else {
                synchronized(paused) {
                    paused[bucket]?.remove(key)
                    if (paused[bucket]?.isEmpty() == true) paused.remove(bucket)
                }
                if (file != null || legacyFile != null) withContext(Dispatchers.IO) {
                    persistMutex.withLock {
                        file?.let { Files.deleteIfExists(it.toPath()) }
                        legacyFile?.let { Files.deleteIfExists(it.toPath()) }
                    }
                }
            }
            return result
        } finally {
            synchronized(paused) { running.remove(activeRunKey) }
        }
    }

    suspend fun clearProject(rootDir: File?, projectId: String) {
        val cleanId = projectId.trim()
        if (cleanId.isEmpty()) return
        val bucket = projectBucket(cleanId)
        synchronized(paused) {
            paused.remove(bucket)
        }
        if (rootDir != null) {
            withContext(Dispatchers.IO) {
                persistMutex.withLock {
                    File(rootDir, "script_resume/$bucket").deleteRecursively()
                }
            }
        }
    }

    private fun rememberInMemory(bucket: String, key: String, checkpoint: ChapterCheckpoint) {
        synchronized(paused) {
            val map = paused.getOrPut(bucket) { LinkedHashMap() }
            map.remove(key)
            map[key] = checkpoint
            while (map.size > LIMIT) map.remove(map.keys.first())
        }
    }

    private suspend fun read(file: File?): MutableMap<String, ChapterResponse> = withContext(Dispatchers.IO) {
        if (file == null || Files.notExists(file.toPath())) return@withContext mutableMapOf()
        try {
            Json.decodeFromString<MutableMap<String, ChapterResponse>>(file.readText())
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            throw BudgetExceededException("无法读取改编断点，已暂停重复付费请求，请检查存储或清理应用缓存")
        }
    }

    private suspend fun saveStrict(file: File, checkpoint: ChapterCheckpoint) = withContext(Dispatchers.IO) {
        persistMutex.withLock {
            try {
                val snapshot = synchronized(checkpoint.responses) { checkpoint.responses.toMap() }
                val encoded = Json.encodeToString(snapshot)
                val dir = checkNotNull(file.parentFile)
                Files.createDirectories(dir.toPath())
                val tmp = File.createTempFile("resume", ".tmp", dir)
                try {
                    tmp.writeText(encoded)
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
                } finally {
                    tmp.delete()
                }
                dir.listFiles()?.filter { it.extension == "json" && it != file }
                    ?.sortedByDescending { it.lastModified() }?.drop(LIMIT - 1)?.forEach { it.delete() }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                throw BudgetExceededException("无法保存改编断点，已阻止继续付费请求：${e.message ?: "io_error"}")
            }
        }
    }

    private companion object { const val LIMIT = 8 }
}
