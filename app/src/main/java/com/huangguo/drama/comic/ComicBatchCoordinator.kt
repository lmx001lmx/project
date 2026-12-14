package com.huangguo.drama.comic

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.util.UUID

/**
 * 批量漫画生成任务中的单章输入。
 */
data class ComicBatchChapterInput(
    val chapterNumber: Int,
    val title: String,
    val text: String,
    val chapterId: String = ""
)

/**
 * 多章漫画批量生成进度快照。
 */
data class ComicBatchProgress(
    val isRunning: Boolean = false,
    val totalChapters: Int = 0,
    val completedChapters: Int = 0,
    val currentChapterNumber: Int = 0,
    val currentStage: String = "",
    val failedChapterNumbers: List<Int> = emptyList(),
    val completedChapterIds: List<String> = emptyList(),
    val taskId: String = ""
)

@Serializable
private data class ComicBatchManifest(val fingerprint: String, val chapterIds: List<String>,
                                      val completed: Map<Int, String> = emptyMap(),
                                      val revisions: Map<String, ComicBatchRevision> = emptyMap())

@Serializable
internal data class ComicBatchRevision(val createdAtMs: Long, val contentVersion: Long)

private fun ComicChapter.revision() = ComicBatchRevision(createdAtMs, contentVersion)

internal class ComicResumeConflict : IllegalStateException("漫画断点与当前稿件不一致，已暂停续作并保留原稿，请在漫画阅读器中继续编辑")

/** Updated under the chapter lock only by writes belonging to this batch. */
internal class ComicBatchGuard(val id: String, initial: ComicBatchRevision?) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<ComicBatchGuard>
    @Volatile var revision = initial
        private set

    fun verify(chapter: ComicChapter?) {
        if (chapter?.revision() != revision || (chapter != null && (chapter.id != id || chapter.panels.isEmpty()))) {
            throw ComicResumeConflict()
        }
    }

    fun saved(chapter: ComicChapter) { revision = chapter.revision() }
}

private fun batchFingerprint(chapters: List<ComicBatchChapterInput>) = UUID.nameUUIDFromBytes(
    chapters.joinToString("\u0000") { "${it.chapterNumber}:${it.chapterId}:${it.title.length}:${it.title}:${it.text}" }.toByteArray()
).toString()

private val checkpointJson = Json { ignoreUnknownKeys = true }

private fun readCheckpoint(file: File): ComicBatchManifest? {
    if (!file.isFile) return null
    // Never treat transient read failures as an empty batch. Keep damaged input for recovery.
    val raw = file.readText()
    return try {
        checkpointJson.decodeFromString(ComicBatchManifest.serializer(), raw).also { data ->
            require(data.chapterIds.none { it.isBlank() } && data.chapterIds.distinct().size == data.chapterIds.size)
            require(data.completed.all { (index, id) -> data.chapterIds.getOrNull(index) == id })
        }
    } catch (_: IllegalArgumentException) {
        check(file.renameTo(File(file.parentFile, "${file.name}.${UUID.randomUUID()}.corrupt"))) {
            "无法隔离损坏的漫画批次断点"
        }
        null
    }
}

internal fun comicBatchFile(legacy: File, chapters: List<ComicBatchChapterInput>): File {
    val fingerprint = batchFingerprint(chapters)
    val file = File(legacy.parentFile, "${legacy.nameWithoutExtension}_$fingerprint.json")
    if (!file.exists() && legacy.isFile &&
        readCheckpoint(legacy)?.fingerprint == fingerprint) {
        check(legacy.renameTo(file)) { "无法迁移漫画批次断点" }
    }
    return file
}

/**
 * 管理多章漫画顺序批量生成与取消协调：
 * - 通过 [progress] ([StateFlow]) 实时汇报当前章节、阶段、成功列表与失败章号。
 * - 单章非取消异常会被捕获并记录到 [ComicBatchProgress.failedChapterNumbers]，不中断后续章节。
 * - 严格透传 [CancellationException]，支持通过 [cancelCurrentBatch] 随时干净中止当前批次。
 */
class ComicBatchCoordinator(
    private val manifestFile: File? = null,
    private val loadChapter: ((String) -> ComicChapter?)? = null,
    private val isChapterComplete: (String) -> Boolean = { true }
) {

    private val _progress = MutableStateFlow(ComicBatchProgress())
    val progress: StateFlow<ComicBatchProgress> = _progress.asStateFlow()

    private val jobLock = Any()

    @Volatile
    private var activeJob: Job? = null

    /**
     * 取消当前正在运行的批量生成任务。
     */
    fun cancelCurrentBatch(taskId: String? = null) {
        val jobToCancel = synchronized(jobLock) {
            if (taskId != null && taskId != _progress.value.taskId) return
            val current = activeJob
            if (current != null && _progress.value.isRunning) _progress.value = _progress.value.copy(currentStage = "正在取消")
            current
        }
        jobToCancel?.cancel(CancellationException("用户取消批量漫画生成"))
    }

    /**
     * 在给定 [scope] 中启动批量章节生成并返回可观察的 [Job]。
     */
    fun launchBatchChapters(
        scope: CoroutineScope,
        chapters: List<ComicBatchChapterInput>,
        onStageUpdate: ((chapterNumber: Int, stage: String) -> Unit)? = null,
        processChapter: suspend (
            input: ComicBatchChapterInput,
            reportStage: (String) -> Unit
        ) -> String
    ): Job = scope.launch {
        runBatchChapters(
            chapters = chapters,
            onStageUpdate = onStageUpdate,
            processChapter = processChapter
        )
    }

    /**
     * 顺序执行多章漫画生成任务。
     *
     * @param chapters 待生成的章节输入列表。
     * @param onStageUpdate 可选阶段回调，每次阶段切换时触发。
     * @param processChapter 单章执行体，接收章节输入与阶段上报函数，成功时返回生成的 `chapterId`。
     * @return 批次结束时的最终 [ComicBatchProgress] 状态。
     */
    suspend fun runBatchChapters(
        chapters: List<ComicBatchChapterInput>,
        onStageUpdate: ((chapterNumber: Int, stage: String) -> Unit)? = null,
        processChapter: suspend (
            input: ComicBatchChapterInput,
            reportStage: (String) -> Unit
        ) -> String
    ): ComicBatchProgress {
        return coroutineScope {
            val job = checkNotNull(coroutineContext[Job])
            val taskId = UUID.randomUUID().toString()
            val previous = synchronized(jobLock) {
                val old = activeJob
                activeJob = job
                _progress.value = ComicBatchProgress(isRunning = true, totalChapters = chapters.size,
                    currentStage = "准备批量生成", taskId = taskId)
                old
            }
            previous?.cancel(CancellationException("新批量任务已启动"))
            fun publish(update: (ComicBatchProgress) -> ComicBatchProgress) = synchronized(jobLock) {
                job.ensureActive()
                if (activeJob !== job || _progress.value.taskId != taskId) throw CancellationException("批次已替换")
                update(_progress.value).also { _progress.value = it }
            }
            try {
                previous?.join()
                job.ensureActive()
                val fingerprint = batchFingerprint(chapters)
                val prior = manifestFile?.let(::readCheckpoint)?.takeIf { it.fingerprint == fingerprint && it.chapterIds.size == chapters.size }
                var manifest = prior ?: ComicBatchManifest(fingerprint, chapters.map {
                    it.chapterId.ifBlank { "comic_${UUID.randomUUID()}" }
                })
                val guards = if (manifestFile == null || loadChapter == null) emptyMap() else manifest.chapterIds.associateWith { id ->
                    val chapter = loadChapter.invoke(id)
                    // A legacy manifest has no revision. It may reuse a compatible chapter, never replace one.
                    ComicBatchGuard(id, manifest.revisions[id] ?: chapter?.revision()).also { it.verify(chapter) }
                }
                val completed = manifest.completed.filterValues(isChapterComplete).toMutableMap()
                val failed = mutableListOf<Int>()
                fun persist() {
                    manifest = manifest.copy(completed = completed.toMap(), revisions = manifest.revisions +
                        guards.mapNotNull { (id, guard) -> guard.revision?.let { id to it } }.toMap())
                    manifestFile?.let { file ->
                        val bytes = Json.encodeToString(ComicBatchManifest.serializer(), manifest).toByteArray()
                        ComicExporter.writeFileAtomically(file) { it.write(bytes) }
                    }
                }
                fun checkpoint() = publish { state ->
                    persist()
                    state.copy(completedChapters = completed.size, completedChapterIds = completed.toSortedMap().values.toList(),
                        failedChapterNumbers = failed.toList())
                }
                checkpoint()
                chapters.forEachIndexed { index, raw ->
                    currentCoroutineContext().ensureActive()
                    if (index in completed) return@forEachIndexed
                    val input = if (manifestFile == null) raw else raw.copy(chapterId = manifest.chapterIds[index])
                    fun stage(message: String) {
                        publish { it.copy(currentChapterNumber = input.chapterNumber, currentStage = message) }
                        onStageUpdate?.invoke(input.chapterNumber, message)
                    }
                    stage("开始处理第${input.chapterNumber}章")
                    try {
                        val guard = guards[input.chapterId]
                        val id = if (guard == null) processChapter(input, ::stage) else try {
                            withContext(guard) {
                                guard.verify(loadChapter?.invoke(input.chapterId))
                                processChapter(input, ::stage)
                            }
                        } finally {
                            // Cancellation after a partial render must checkpoint only our own successful commits.
                            persist()
                        }
                        currentCoroutineContext().ensureActive()
                        require(id.isNotBlank()) { "批次返回空漫画 ID" }
                        if (manifestFile != null && id != input.chapterId) throw ComicResumeConflict()
                        completed[index] = id
                    } catch (error: Exception) {
                        error.rethrowComicStop()
                        failed += input.chapterNumber
                        stage("第${input.chapterNumber}章失败：${error.message.orEmpty()}")
                    }
                    checkpoint()
                }
                publish { it.copy(isRunning = false, currentChapterNumber = chapters.lastOrNull()?.chapterNumber ?: 0,
                    currentStage = when {
                        chapters.isEmpty() -> "无待生成章节"
                        failed.isEmpty() -> "全部完成"
                        else -> "批量完成（失败 ${failed.size} 章）"
                    }) }
            } catch (error: Throwable) {
                synchronized(jobLock) {
                    if (activeJob === job) _progress.value = _progress.value.copy(isRunning = false,
                        currentStage = if (error is CancellationException) "已取消" else "已停止：${error.message.orEmpty()}")
                }
                throw error
            } finally {
                synchronized(jobLock) {
                    if (activeJob === job) activeJob = null
                }
            }
        }
    }
}
