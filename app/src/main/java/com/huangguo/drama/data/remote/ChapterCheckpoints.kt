package com.huangguo.drama.data.remote

import com.huangguo.drama.data.ScriptRequestBudget
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okio.ByteString.Companion.encodeUtf8
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.coroutineContext

/** Only validated responses, never prompts, raw HTTP envelopes, credentials or approvals. */
@Serializable
internal data class ChapterResponse(val bundle: GeneratedStoryboardBundle, val truncated: Boolean)

internal class ChapterCheckpoint(val responses: MutableMap<String, ChapterResponse>) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<ChapterCheckpoint>
}

/** An interrupted split may contain several chapters, each with several chunks and tail continuations. */
internal class ChapterCheckpoints {
    private val paused = LinkedHashMap<String, ChapterCheckpoint>()
    private val running = mutableSetOf<String>()

    suspend fun <T> resume(vararg inputs: String, work: suspend () -> T): T {
        if (coroutineContext[ChapterCheckpoint] != null) return work()
        val key = Json.encodeToString(inputs.toList()).encodeUtf8().sha256().hex()
        val file = coroutineContext[ScriptRequestBudget]?.checkpointDir?.let { File(it, "script_resume/$key.json") }
        val memory = synchronized(paused) {
            if (!running.add(key)) throw BudgetExceededException("相同章节正在改编，已阻止重复付费请求")
            paused[key]
        }
        try {
            val checkpoint = memory ?: read(file)
            val result = try {
                withContext(checkpoint) { work() }
            } catch (stop: BudgetExceededException) {
                if (checkpoint.responses.isNotEmpty()) {
                    synchronized(paused) {
                        paused[key] = checkpoint
                        while (paused.size > LIMIT) paused.remove(paused.keys.first())
                    }
                    if (file != null) save(file, checkpoint)
                }
                throw stop
            }
            synchronized(paused) { paused.remove(key) }
            if (file != null) withContext(Dispatchers.IO) { file.delete() }
            return result
        } finally {
            synchronized(paused) { running.remove(key) }
        }
    }

    private suspend fun read(file: File?): ChapterCheckpoint = withContext(Dispatchers.IO) {
        if (file == null || Files.notExists(file.toPath())) return@withContext ChapterCheckpoint(mutableMapOf())
        try {
            ChapterCheckpoint(Json.decodeFromString<MutableMap<String, ChapterResponse>>(file.readText()))
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            throw BudgetExceededException("无法读取改编断点，已暂停重复付费请求，请检查存储或清理应用缓存")
        }
    }

    private suspend fun save(file: File, checkpoint: ChapterCheckpoint) = withContext(Dispatchers.IO) {
        try {
            val dir = checkNotNull(file.parentFile)
            Files.createDirectories(dir.toPath())
            val tmp = File.createTempFile("resume", ".tmp", dir)
            try {
                tmp.writeText(Json.encodeToString(checkpoint.responses))
                Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            } finally {
                tmp.delete()
            }
            dir.listFiles()?.filter { it.extension == "json" && it != file }
                ?.sortedByDescending { it.lastModified() }?.drop(LIMIT - 1)?.forEach { it.delete() }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            // The process-local checkpoint is still available. Preserve the original budget stop.
        }
    }

    private companion object { const val LIMIT = 8 }
}
