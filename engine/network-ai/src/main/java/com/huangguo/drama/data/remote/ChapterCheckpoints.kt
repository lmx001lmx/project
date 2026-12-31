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
data class ChapterResponse(
    val bundle: GeneratedStoryboardBundle,
    val truncated: Boolean,
    // A short novel split also has per-episode characters, scenes and title aliases.
    val split: SplitNovelBundle? = null,
    // Optional raw JSON of the `continuityDelta` object so malformed deltas never fail script parsing.
    val continuityDeltaJson: String? = null
)

private class ConfirmedRequest(val digest: String) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<ConfirmedRequest>
}

class ChangedChapterRequest internal constructor(private val digest: String, position: String, count: Int) :
    IllegalArgumentException("$position 起的输入与已付费断点不同，还有 $count 个旧响应未复用。继续将重新请求不匹配的片段，可能再次计费。") {
    suspend fun <T> confirm(work: suspend () -> T): T = withContext(ConfirmedRequest(digest)) { work() }
}

class ChapterCheckpoint(
    val responses: MutableMap<String, ChapterResponse>,
    private val onPersist: (suspend () -> Unit)? = null
) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<ChapterCheckpoint>

    // Chunks run in order. A cache miss before all previous responses have
    // been consumed can replay an already paid step with different inputs.
    private val pending = responses.keys.toMutableSet()

    internal suspend fun lookup(digest: String, position: String?): ChapterResponse? {
        val confirmed = coroutineContext[ConfirmedRequest]?.digest == digest
        return synchronized(responses) {
            val cached = responses[digest]
            if (cached != null) pending.remove(digest)
            else if (position != null && pending.isNotEmpty()) {
                if (!confirmed) throw ChangedChapterRequest(digest, position, pending.size)
                pending.clear()
            }
            cached
        }
    }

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
class ScriptCheckpointCommit : AbstractCoroutineContextElement(Key) {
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
class ChapterCheckpoints {
    private val paused = mutableMapOf<String, LinkedHashMap<String, ChapterCheckpoint>>()
    private val running = mutableSetOf<String>()
    private val invalidated = mutableSetOf<String>()
    private val persistMutex = Mutex()

    private fun projectBucket(projectId: String): String =
        projectId.trim().takeIf { it.isNotEmpty() }?.encodeUtf8()?.sha256()?.hex()?.take(24) ?: "_global"

    suspend fun <T> resume(kind: String, projectId: String, vararg inputs: String, work: suspend () -> T): T {
        if (coroutineContext[ChapterCheckpoint] != null) return work()
        val bucket = projectBucket(projectId)
        // Preserve the original key for legacy chapter and novel files.
        val key = Json.encodeToString(listOf(kind, projectId, *inputs)).encodeUtf8().sha256().hex()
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
            val existingResponses = memory?.let { synchronized(it.responses) { it.responses.toMutableMap() } }
                ?: read(file, legacyFile)
            lateinit var checkpoint: ChapterCheckpoint
            suspend fun persist() {
                synchronized(paused) {
                    if (activeRunKey in invalidated) throw BudgetExceededException("项目已删除，已停止改编")
                    rememberInMemory(bucket, key, checkpoint)
                }
                if (file != null) saveStrict(file, checkpoint, activeRunKey)
            }
            checkpoint = ChapterCheckpoint(existingResponses) { persist() }
            // A previous disk write may have failed after payment. Repair it before
            // allowing another paid chunk, even when this retry is served from RAM.
            if (memory != null && file != null) persist()
            val result = try {
                withContext(checkpoint) { work() }
            } catch (stop: Throwable) {
                if (synchronized(checkpoint.responses) { checkpoint.responses.isNotEmpty() }) {
                    withContext(NonCancellable) { runCatching { persist() } }
                }
                throw stop
            }
            suspend fun cleanup() = withContext(Dispatchers.IO) {
                persistMutex.withLock {
                    synchronized(paused) {
                        paused[bucket]?.remove(key)
                        if (paused[bucket]?.isEmpty() == true) paused.remove(bucket)
                    }
                    legacyFile?.let { Files.deleteIfExists(it.toPath()) }
                    file?.let { Files.deleteIfExists(it.toPath()) }
                }
                Unit
            }
            if (commitHandle != null) {
                if (synchronized(checkpoint.responses) { checkpoint.responses.isNotEmpty() }) {
                    withContext(NonCancellable) { persist() }
                }
                commitHandle.registerCleanup { cleanup() }
            } else {
                cleanup()
            }
            return result
        } finally {
            synchronized(paused) {
                running.remove(activeRunKey)
                invalidated.remove(activeRunKey)
            }
        }
    }

    suspend fun clearProject(rootDir: File?, projectId: String) {
        val cleanId = projectId.trim()
        if (cleanId.isEmpty()) return
        val bucket = projectBucket(cleanId)
        synchronized(paused) {
            running.filterTo(invalidated) { it.startsWith("$bucket:") }
            paused.remove(bucket)
        }
        if (rootDir != null) {
            withContext(Dispatchers.IO) {
                persistMutex.withLock {
                    val parent = File(rootDir, "script_resume")
                    val directory = File(parent, bucket)
                    check((Files.notExists(parent.toPath()) || parent.isDirectory) &&
                        directory.deleteRecursively() && Files.notExists(directory.toPath())) {
                        "无法清理项目改编断点，请检查存储后重试"
                    }
                }
            }
        }
    }

    /** Caller holds the paused lock. Only evict RAM copies, not unpaid or uncommitted files. */
    private fun rememberInMemory(bucket: String, key: String, checkpoint: ChapterCheckpoint) {
        val map = paused.getOrPut(bucket) { LinkedHashMap() }
        map.remove(key)
        map[key] = checkpoint
        while (map.size > LIMIT) map.remove(map.keys.first())
    }

    private suspend fun read(file: File?, legacy: File?): MutableMap<String, ChapterResponse> = withContext(Dispatchers.IO) {
        // Unknown (e.g. a non-directory parent) must not be treated as a cache miss.
        val source = listOfNotNull(file, legacy).firstOrNull { !Files.notExists(it.toPath()) }
            ?: return@withContext mutableMapOf()
        val text = try {
            source.readText()
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            throw BudgetExceededException("无法读取改编断点，已暂停重复付费请求，请检查存储后重试")
        }
        // A real empty map has no paid responses. An unreadable map may be the only
        // copy of a paid chunk. Keep it in place so a restart cannot turn it into a miss.
        try {
            Json.decodeFromString<MutableMap<String, ChapterResponse>>(text)
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            throw BudgetExceededException("改编断点损坏或版本不兼容，已保留文件并暂停付费请求。请恢复断点或使用本地无损草稿")
        }
    }

    private suspend fun saveStrict(file: File, checkpoint: ChapterCheckpoint, activeRunKey: String) = withContext(Dispatchers.IO) {
        persistMutex.withLock {
            if (synchronized(paused) { activeRunKey in invalidated }) throw BudgetExceededException("项目已删除，已停止改编")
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
                // Only the in-memory cache is bounded. Other files may be the only copy
                // of an uncommitted, paid response; remove them on commit or project deletion.
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                throw BudgetExceededException("无法保存改编断点，已阻止继续付费请求：${e.message ?: "io_error"}")
            }
        }
    }

    private companion object { const val LIMIT = 8 }
}
