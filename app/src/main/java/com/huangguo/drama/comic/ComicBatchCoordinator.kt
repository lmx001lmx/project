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
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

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
    val completedChapterIds: List<String> = emptyList()
)

/**
 * 管理多章漫画顺序批量生成与取消协调：
 * - 通过 [progress] ([StateFlow]) 实时汇报当前章节、阶段、成功列表与失败章号。
 * - 单章非取消异常会被捕获并记录到 [ComicBatchProgress.failedChapterNumbers]，不中断后续章节。
 * - 严格透传 [CancellationException]，支持通过 [cancelCurrentBatch] 随时干净中止当前批次。
 */
class ComicBatchCoordinator {

    private val _progress = MutableStateFlow(ComicBatchProgress())
    val progress: StateFlow<ComicBatchProgress> = _progress.asStateFlow()

    private val jobLock = Any()

    @Volatile
    private var activeJob: Job? = null

    /**
     * 取消当前正在运行的批量生成任务。
     */
    fun cancelCurrentBatch() {
        val jobToCancel = synchronized(jobLock) {
            val current = activeJob
            activeJob = null
            current
        }
        jobToCancel?.cancel(CancellationException("用户取消批量漫画生成"))
        _progress.update { current ->
            if (current.isRunning) {
                current.copy(
                    isRunning = false,
                    currentStage = "已取消"
                )
            } else {
                current
            }
        }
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
        if (chapters.isEmpty()) {
            val emptyProgress = ComicBatchProgress(
                isRunning = false,
                totalChapters = 0,
                completedChapters = 0,
                currentChapterNumber = 0,
                currentStage = "无待生成章节",
                failedChapterNumbers = emptyList(),
                completedChapterIds = emptyList()
            )
            _progress.value = emptyProgress
            return emptyProgress
        }

        return coroutineScope {
            val batchJob = coroutineContext[Job]
            val previousJob = synchronized(jobLock) {
                val prev = activeJob
                activeJob = batchJob
                prev
            }
            previousJob?.cancel(CancellationException("新批量任务启动，取消旧批次"))

            val failedNumbers = mutableListOf<Int>()
            val completedIds = mutableListOf<String>()

            _progress.value = ComicBatchProgress(
                isRunning = true,
                totalChapters = chapters.size,
                completedChapters = 0,
                currentChapterNumber = chapters.first().chapterNumber,
                currentStage = "准备批量生成",
                failedChapterNumbers = emptyList(),
                completedChapterIds = emptyList()
            )

            try {
                for (input in chapters) {
                    currentCoroutineContext().ensureActive()

                    updateStage(
                        chapterNumber = input.chapterNumber,
                        stage = "开始处理第${input.chapterNumber}章",
                        onStageUpdate = onStageUpdate
                    )

                    try {
                        val chapterId = processChapter(input) { stage ->
                            updateStage(
                                chapterNumber = input.chapterNumber,
                                stage = stage,
                                onStageUpdate = onStageUpdate
                            )
                        }
                        currentCoroutineContext().ensureActive()
                        completedIds += chapterId
                        _progress.update { current ->
                            current.copy(
                                isRunning = true,
                                completedChapters = completedIds.size,
                                currentChapterNumber = input.chapterNumber,
                                currentStage = "第${input.chapterNumber}章已完成",
                                completedChapterIds = completedIds.toList(),
                                failedChapterNumbers = failedNumbers.toList()
                            )
                        }
                    } catch (ce: CancellationException) {
                        _progress.update { current ->
                            current.copy(
                                isRunning = false,
                                currentChapterNumber = input.chapterNumber,
                                currentStage = "已取消",
                                completedChapters = completedIds.size,
                                completedChapterIds = completedIds.toList(),
                                failedChapterNumbers = failedNumbers.toList()
                            )
                        }
                        throw ce
                    } catch (error: Throwable) {
                        failedNumbers += input.chapterNumber
                        val reason = error.message?.takeIf { it.isNotBlank() } ?: "未知错误"
                        _progress.update { current ->
                            current.copy(
                                isRunning = true,
                                currentChapterNumber = input.chapterNumber,
                                currentStage = "第${input.chapterNumber}章失败：$reason",
                                completedChapters = completedIds.size,
                                completedChapterIds = completedIds.toList(),
                                failedChapterNumbers = failedNumbers.toList()
                            )
                        }
                    }
                }

                val finalStage = if (failedNumbers.isEmpty()) {
                    "全部完成"
                } else {
                    "批量完成（失败 ${failedNumbers.size} 章）"
                }

                val finalProgress = ComicBatchProgress(
                    isRunning = false,
                    totalChapters = chapters.size,
                    completedChapters = completedIds.size,
                    currentChapterNumber = chapters.last().chapterNumber,
                    currentStage = finalStage,
                    failedChapterNumbers = failedNumbers.toList(),
                    completedChapterIds = completedIds.toList()
                )
                _progress.value = finalProgress
                finalProgress
            } finally {
                synchronized(jobLock) {
                    if (activeJob === batchJob) {
                        activeJob = null
                    }
                }
                _progress.update { current ->
                    if (current.isRunning) current.copy(isRunning = false) else current
                }
            }
        }
    }

    private fun updateStage(
        chapterNumber: Int,
        stage: String,
        onStageUpdate: ((chapterNumber: Int, stage: String) -> Unit)?
    ) {
        _progress.update { current ->
            current.copy(
                isRunning = true,
                currentChapterNumber = chapterNumber,
                currentStage = stage
            )
        }
        onStageUpdate?.invoke(chapterNumber, stage)
    }
}
