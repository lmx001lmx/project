package com.huangguo.drama.data.remote

import com.huangguo.drama.domain.hasPendingRemoteTask
import com.huangguo.drama.domain.alignedForVoiceover
import com.huangguo.drama.domain.hasReadableVoiceover
import com.huangguo.drama.domain.needsDialogueLipSync
import com.huangguo.drama.domain.needsVoiceover
import com.huangguo.drama.domain.model.ShotStatus
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.domain.model.VideoProviderType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.round

data class AutoProductionProgress(
    val stage: String,
    val currentStep: Int,
    val totalSteps: Int
)

data class AutoProductionSummary(
    val totalShots: Int,
    val audioGenerated: Int,
    val keyframesReady: Int,
    val videosSucceeded: Int,
    val videosFailed: Int,
    val exportedVideoPath: String?,
    val lipSyncedShots: Int = 0,
    val notes: List<String> = emptyList(),
    val lipSyncFailures: Map<Int, String> = emptyMap(),
    val lipSyncCompleted: List<Int> = emptyList(),
    val lipSyncSkipped: Map<Int, String> = emptyMap(),
    val budgetPauseReason: String? = null
) {
    fun lipSyncSummary(): String = when {
        lipSyncFailures.isNotEmpty() -> "，口型成功 $lipSyncedShots 镜，失败 ${lipSyncFailures.size} 镜已回退原片"
        lipSyncCompleted.isNotEmpty() || lipSyncSkipped.isNotEmpty() -> "，口型成功 $lipSyncedShots 镜，跳过 ${lipSyncSkipped.size} 镜"
        else -> ""
    }

    fun lipSyncDetails(): List<String> = buildList {
        if (lipSyncFailures.isEmpty() && lipSyncCompleted.isEmpty() && lipSyncSkipped.isEmpty()) return@buildList
        add("口型尝试 ${lipSyncCompleted.size + lipSyncFailures.size} 镜，成功 ${lipSyncCompleted.size} 镜，失败 ${lipSyncFailures.size} 镜，跳过 ${lipSyncSkipped.size} 镜")
        lipSyncFailures.forEach { (number, reason) -> add("第 $number 镜 · 保留原片 · $reason") }
        if (lipSyncCompleted.isNotEmpty()) add("成功镜号 ${lipSyncCompleted.joinToString()}")
        lipSyncSkipped.entries.groupBy({ it.value }, { it.key }).forEach { (reason, numbers) ->
            add("跳过镜号 ${numbers.joinToString()} · $reason")
        }
    }
}

data class EpisodeBatchItemResult(
    val episodeId: String,
    val success: Boolean,
    val summary: AutoProductionSummary? = null,
    val errorMessage: String = ""
)

data class MultiEpisodeProductionReport(
    val totalEpisodes: Int,
    val succeededEpisodes: Int,
    val failedEpisodes: Int,
    val totalShotsSucceeded: Int,
    val totalVideosFailed: Int,
    val episodeResults: List<EpisodeBatchItemResult>,
    val notes: List<String> = emptyList()
)

data class ProductionCostEstimate(
    val shotCount: Int,
    val totalDurationSeconds: Int,
    val estimatedCostCny: Double,
    val estimatedMinutes: Int,
    val breakdown: String
)

typealias AutoDirectorProgress = AutoProductionProgress
typealias AutoDirectorReport = AutoProductionSummary

class AutoEpisodeDirector(
    // Repository renders already include a quality retry. Only a reused clip can need a new render.
    private val regenerateReusedVideo: (suspend (StoryboardShot) -> Result<StoryboardShot>)? = null
) {

    suspend fun produceMultipleEpisodesEndToEnd(
        episodeIds: List<String>,
        burnSubtitles: Boolean = true,
        bgmFile: File? = null,
        enableAutoLipSync: Boolean = false,
        loadShots: suspend (String) -> List<StoryboardShot>,
        generateAudio: suspend (String) -> Result<StoryboardShot>,
        generateKeyframe: suspend (String) -> Result<StoryboardShot>,
        extractPrevTailFrame: suspend (String) -> Result<StoryboardShot>,
        generateVideo: suspend (shotId: String, forceNewSubmit: Boolean) -> Result<StoryboardShot>,
        applyLipSync: (suspend (String) -> Result<StoryboardShot>)? = null,
        updateShotDuration: (suspend (String, Int) -> Unit)? = null,
        assembleEpisode: suspend (String, Boolean, File?, (Int) -> Unit) -> Result<String>,
        videoQualityChecker: ((File) -> Pair<Boolean, String>)? = null,
        onProgress: (episodeId: String, AutoDirectorProgress) -> Unit = { _, _ -> },
        adaptChapterFaithfully: (suspend (episodeId: String) -> Result<List<StoryboardShot>>)? = null,
        maxBudgetCny: Double = 0.0,
        estimatedCostPerEpisodeCny: Double = 0.0,
        lockedShotIds: Set<String> = emptySet(),
        checkEpisodePlan: suspend (String) -> Unit = {}
    ): MultiEpisodeProductionReport {
        val episodeResults = mutableListOf<EpisodeBatchItemResult>()
        val notes = mutableListOf<String>()
        var totalShotsSucceeded = 0
        var totalVideosFailed = 0
        require(maxBudgetCny.isFinite() && maxBudgetCny >= 0 && estimatedCostPerEpisodeCny.isFinite() &&
            estimatedCostPerEpisodeCny >= 0) { "预算与单集预估费用必须为非负有限数值" }
        val budget = maxBudgetCny.toBigDecimal()
        val perEpisode = estimatedCostPerEpisodeCny.coerceAtLeast(0.0).toBigDecimal()

        for (episodeId in episodeIds) {
            currentCoroutineContext().ensureActive()
            if (maxBudgetCny > 0.0 && perEpisode * (episodeResults.size + 1).toBigDecimal() > budget) {
                notes.add("已触达预算熔断上限（¥${formatCny(maxBudgetCny)}），已安全暂停并保留已完成章节")
                break
            }

            var stopForBudget = false
            val itemResult = try {
                val summary = produceEpisodeEndToEnd(
                    episodeId = episodeId,
                    burnSubtitles = burnSubtitles,
                    bgmFile = bgmFile,
                    enableAutoLipSync = enableAutoLipSync,
                    loadShots = loadShots,
                    generateAudio = generateAudio,
                    generateKeyframe = generateKeyframe,
                    extractPrevTailFrame = extractPrevTailFrame,
                    generateVideo = generateVideo,
                    applyLipSync = applyLipSync,
                    updateShotDuration = updateShotDuration,
                    assembleEpisode = assembleEpisode,
                    videoQualityChecker = videoQualityChecker,
                    onProgress = { progress -> onProgress(episodeId, progress) },
                    adaptChapterFaithfully = adaptChapterFaithfully,
                    checkEpisodePlan = checkEpisodePlan,
                    lockedShotIds = lockedShotIds
                )
                totalShotsSucceeded += summary.videosSucceeded
                totalVideosFailed += summary.videosFailed
                if (summary.notes.isNotEmpty()) {
                    notes.addAll(summary.notes)
                }

                when {
                    summary.budgetPauseReason != null -> EpisodeBatchItemResult(
                        episodeId, success = false, summary = summary, errorMessage = summary.budgetPauseReason
                    )
                    summary.totalShots == 0 -> EpisodeBatchItemResult(
                        episodeId = episodeId,
                        success = false,
                        summary = summary,
                        errorMessage = "该集暂无可制作的分镜"
                    )
                    summary.videosSucceeded == 0 -> EpisodeBatchItemResult(
                        episodeId = episodeId,
                        success = false,
                        summary = summary,
                        errorMessage = "本集所有分镜视频生成失败"
                    )
                    summary.exportedVideoPath.isNullOrBlank() -> EpisodeBatchItemResult(
                        episodeId = episodeId,
                        success = false,
                        summary = summary,
                        errorMessage = "单集成片合成失败"
                    )
                    else -> EpisodeBatchItemResult(
                        episodeId = episodeId,
                        success = true,
                        summary = summary,
                        errorMessage = ""
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                stopForBudget = isBudgetExceededError(e)
                if (stopForBudget) notes.add(e.message ?: "已触达预算上限")
                EpisodeBatchItemResult(
                    episodeId = episodeId,
                    success = false,
                    summary = null,
                    errorMessage = e.message?.takeIf { it.isNotBlank() } ?: "单集制片异常"
                )
            }
            episodeResults.add(itemResult)
            if (stopForBudget || itemResult.summary?.budgetPauseReason != null ||
                itemResult.summary?.notes?.any { isBudgetExceededMessage(it) } == true ||
                isBudgetExceededMessage(itemResult.errorMessage)
            ) {
                break
            }
        }

        val succeededEpisodes = episodeResults.count { it.success }
        val failedEpisodes = episodeResults.count { !it.success }
        return MultiEpisodeProductionReport(
            totalEpisodes = episodeIds.size,
            succeededEpisodes = succeededEpisodes,
            failedEpisodes = failedEpisodes,
            totalShotsSucceeded = totalShotsSucceeded,
            totalVideosFailed = totalVideosFailed,
            episodeResults = episodeResults,
            notes = notes
        )
    }

    suspend fun produceEpisodeEndToEnd(
        episodeId: String,
        burnSubtitles: Boolean = true,
        bgmFile: File? = null,
        enableAutoLipSync: Boolean = false,
        loadShots: suspend (String) -> List<StoryboardShot>,
        generateAudio: suspend (String) -> Result<StoryboardShot>,
        generateKeyframe: suspend (String) -> Result<StoryboardShot>,
        extractPrevTailFrame: suspend (String) -> Result<StoryboardShot>,
        generateVideo: suspend (shotId: String, forceNewSubmit: Boolean) -> Result<StoryboardShot>,
        applyLipSync: (suspend (String) -> Result<StoryboardShot>)? = null,
        updateShotDuration: (suspend (String, Int) -> Unit)? = null,
        assembleEpisode: suspend (String, Boolean, File?, (Int) -> Unit) -> Result<String>,
        videoQualityChecker: ((File) -> Pair<Boolean, String>)? = null,
        onProgress: (AutoDirectorProgress) -> Unit = {},
        adaptChapterFaithfully: (suspend (episodeId: String) -> Result<List<StoryboardShot>>)? = null,
        episodeSourceNovelText: String = "",
        lockedShotIds: Set<String> = emptySet(),
        checkEpisodePlan: suspend (String) -> Unit = {}
    ): AutoDirectorReport {
        var shots = loadShots(episodeId)
        if (shots.isEmpty() && adaptChapterFaithfully != null) {
            currentCoroutineContext().ensureActive()
            val stageLabel = if (episodeSourceNovelText.isNotBlank()) {
                "忠实拆解原著章节分镜（${episodeSourceNovelText.length}字）"
            } else {
                "忠实拆解原著章节分镜"
            }
            onProgress(AutoProductionProgress(stageLabel, 0, 1))
            val adaptedShots = safeCall { adaptChapterFaithfully(episodeId) }.getOrThrow()
            shots = loadShots(episodeId).ifEmpty { adaptedShots }
        }
        if (shots.isNotEmpty()) checkEpisodePlan(episodeId)
        return produceEpisodeEndToEnd(
            shots = shots,
            generateAudio = generateAudio,
            generateKeyframe = generateKeyframe,
            extractPrevTailFrame = extractPrevTailFrame,
            generateVideo = generateVideo,
            assembleEpisode = {
                val plannedIds = shots.sortedBy { it.shotIndex }.map { it.id }
                val currentShots = loadShots(episodeId).sortedBy { it.shotIndex }
                require(currentShots.map { it.id } == plannedIds) {
                    "合成前分镜计划已变化，已停止交付，请重新检查完整性"
                }
                require(currentShots.all { shot ->
                    val videoFile = File(shot.lipSyncedVideoPath.ifBlank { shot.localVideoPath })
                    shot.status == ShotStatus.COMPLETED &&
                        videoFile.isFile && videoFile.canRead() && videoFile.length() >= MIN_VALID_VIDEO_BYTES &&
                        !shot.needsVoiceover()
                }) { "计划分镜的视频或必需配音不完整，已停止交付" }
                assembleEpisode(episodeId, burnSubtitles, bgmFile) { _ -> }
            },
            isVideoValid = ::defaultIsVideoValid,
            videoQualityChecker = videoQualityChecker,
            onProgress = onProgress,
            enableAutoLipSync = enableAutoLipSync,
            applyLipSync = applyLipSync,
            updateShotDuration = updateShotDuration,
            lockedShotIds = lockedShotIds
        )
    }

    suspend fun produceEpisodeEndToEnd(
        shots: List<StoryboardShot>,
        generateAudio: suspend (String) -> Result<StoryboardShot>,
        generateKeyframe: suspend (String) -> Result<StoryboardShot>,
        extractPrevTailFrame: suspend (String) -> Result<StoryboardShot>,
        generateVideo: suspend (shotId: String, forceNewSubmit: Boolean) -> Result<StoryboardShot>,
        assembleEpisode: suspend () -> Result<String>,
        isVideoValid: (String) -> Boolean = ::defaultIsVideoValid,
        videoQualityChecker: ((File) -> Pair<Boolean, String>)? = null,
        onProgress: (AutoProductionProgress) -> Unit = {},
        enableAutoLipSync: Boolean = false,
        applyLipSync: (suspend (String) -> Result<StoryboardShot>)? = null,
        updateShotDuration: (suspend (String, Int) -> Unit)? = null,
        lockedShotIds: Set<String> = emptySet()
    ): AutoProductionSummary {
        val orderedShots = shots.sortedBy { it.shotIndex }
        if (orderedShots.isEmpty()) {
            return AutoProductionSummary(
                totalShots = 0,
                audioGenerated = 0,
                keyframesReady = 0,
                videosSucceeded = 0,
                videosFailed = 0,
                exportedVideoPath = null,
                lipSyncedShots = 0
            )
        }

        fun evaluateVideo(path: String): Pair<Boolean, String> {
            if (path.isBlank()) return false to "视频路径为空"
            if (videoQualityChecker != null) {
                return try {
                    videoQualityChecker(File(path))
                } catch (ce: CancellationException) {
                    throw ce
                } catch (e: Exception) {
                    false to (e.message ?: "视频帧级质检异常")
                }
            }
            return try {
                if (isVideoValid(path)) true to "" else false to ""
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                false to (e.message ?: "视频校验异常")
            }
        }

        val totalSteps = orderedShots.size * 3 + 1
        var currentStep = 0
        var audioGenerated = 0
        var keyframesReady = 0
        var videosSucceeded = 0
        var videosFailed = 0
        var lipSyncedShots = 0
        val lipSyncFailures = linkedMapOf<Int, String>()
        val lipSyncCompleted = mutableListOf<Int>()
        val lipSyncSkipped = linkedMapOf<Int, String>()
        var budgetPauseReason: String? = null
        fun pauseForBudget(error: Throwable?): Boolean {
            if (!isBudgetExceededError(error)) return false
            budgetPauseReason = error?.message?.takeIf { it.isNotBlank() } ?: "已触达预算上限"
            return true
        }
        var prevShotHasValidVideo = false
        val notes = mutableListOf<String>()

        for ((index, initialShot) in orderedShots.withIndex()) {
            currentCoroutineContext().ensureActive()
            var currentShot = initialShot
            val shotLabel = "第 ${index + 1}/${orderedShots.size} 镜"

            if (currentShot.id in lockedShotIds) {
                if (enableAutoLipSync) lipSyncSkipped[currentShot.shotIndex] = "已锁定"
                currentStep += 3
                onProgress(AutoProductionProgress("$shotLabel：已定稿锁定，保留现有素材", currentStep, totalSteps))
                if (hasValidKeyframe(currentShot)) {
                    keyframesReady++
                }
                val lockedVideoPath = currentShot.lipSyncedVideoPath.ifBlank { currentShot.localVideoPath }
                if (currentShot.status == ShotStatus.COMPLETED && evaluateVideo(lockedVideoPath).first &&
                    !currentShot.needsVoiceover()) {
                    videosSucceeded++
                    prevShotHasValidVideo = true
                } else {
                    videosFailed++
                    notes += "$shotLabel：锁定分镜缺少有效视频或必需配音，不能纳入完整成片"
                    prevShotHasValidVideo = false
                }
                continue
            }

            // 1) Audio generation when dialogue or narration is present and no valid local audio exists
            currentStep++
            onProgress(AutoProductionProgress("$shotLabel：配音检查与生成", currentStep, totalSteps))
            val resumingVideo = currentShot.hasPendingRemoteTask()
            if (currentShot.needsVoiceover()) {
                // Do not mutate a row owned by a remote video task. Finish it before adding voice.
                if (resumingVideo) {
                    val resumed = safeCall { generateVideo(currentShot.id, false) }
                    val ready = resumed.getOrNull()
                    if (ready == null || ready.status != ShotStatus.COMPLETED ||
                        !evaluateVideo(ready.lipSyncedVideoPath.ifBlank { ready.localVideoPath }).first) {
                        videosFailed++
                        currentStep += 2
                        prevShotHasValidVideo = false
                        notes += "$shotLabel：视频续接失败（${resumed.exceptionOrNull()?.message ?: "视频未通过质检"}）"
                        if (enableAutoLipSync) lipSyncSkipped[currentShot.shotIndex] = "视频续接失败"
                        if (pauseForBudget(resumed.exceptionOrNull())) break
                        continue
                    }
                    currentShot = ready
                }
                val audioResult = safeCall { generateAudio(currentShot.id) }
                audioResult.getOrNull()?.let { updated ->
                    currentShot = updated
                    if (updated.hasReadableVoiceover()) {
                        audioGenerated++
                    }
                }
                if (!currentShot.hasReadableVoiceover()) {
                    val reason = audioResult.exceptionOrNull()?.message?.takeIf { it.isNotBlank() }
                        ?: "配音生成未返回可读取的音频文件"
                    videosFailed++
                    notes += "$shotLabel：必需配音失败（$reason），保留断点并跳过该镜头"
                    currentStep += 2
                    onProgress(AutoProductionProgress("$shotLabel：必需配音失败，跳过视频生成", currentStep, totalSteps))
                    prevShotHasValidVideo = false
                    if (enableAutoLipSync) lipSyncSkipped[currentShot.shotIndex] = "缺少配音"
                    if (pauseForBudget(audioResult.exceptionOrNull())) break
                    continue
                }
            }

            // 1.5) Align video duration to audio duration so dialogue is never truncated
            if (currentShot.audioDurationMs > 0L && updateShotDuration != null && !resumingVideo && !currentShot.hasPendingRemoteTask()) {
                val aligned = currentShot.alignedForVoiceover()
                if (aligned.durationSeconds > currentShot.durationSeconds) {
                    updateShotDuration(currentShot.id, aligned.durationSeconds)
                    currentShot = aligned
                }
            }

            // 2) Keyframe preparation: prefer tail-frame continuation from previous valid video
            currentCoroutineContext().ensureActive()
            currentStep++
            onProgress(AutoProductionProgress("$shotLabel：首帧图准备", currentStep, totalSteps))
            val reusableVideo = currentShot.status == ShotStatus.COMPLETED &&
                evaluateVideo(currentShot.lipSyncedVideoPath.ifBlank { currentShot.localVideoPath }).first
            if (hasValidKeyframe(currentShot)) {
                keyframesReady++
            } else if (!reusableVideo && !currentShot.hasPendingRemoteTask()) {
                var keyframePrepared = false
                if (index > 0 && prevShotHasValidVideo) {
                    val tailResult = safeCall { extractPrevTailFrame(currentShot.id) }
                    val tailShot = tailResult.getOrNull()
                    if (tailShot != null && hasKeyframeReference(tailShot)) {
                        currentShot = tailShot
                        keyframePrepared = true
                    }
                }
                if (!keyframePrepared) {
                    val kfResult = safeCall { generateKeyframe(currentShot.id) }
                    if (pauseForBudget(kfResult.exceptionOrNull())) {
                        notes += "$shotLabel：首帧生成因预算暂停（${kfResult.exceptionOrNull()?.message.orEmpty()}）"
                        videosFailed++
                        break
                    }
                    val kfShot = kfResult.getOrNull()
                    if (kfShot != null && hasKeyframeReference(kfShot)) {
                        currentShot = kfShot
                        keyframePrepared = true
                    }
                }
                if (keyframePrepared) {
                    keyframesReady++
                }
            }

            // 3) & 4) Video generation with automated quality check and 1 retry on failure
            currentCoroutineContext().ensureActive()
            currentStep++
            onProgress(AutoProductionProgress("$shotLabel：视频生成与质检", currentStep, totalSteps))
            var shotVideoReady = false
            if (reusableVideo) {
                videosSucceeded++
                prevShotHasValidVideo = true
                shotVideoReady = true
            } else {
                val firstAttempt = safeCall { generateVideo(currentShot.id, false) }
                val firstError = firstAttempt.exceptionOrNull()
                if (firstAttempt.isFailure && pauseForBudget(firstError)) {
                    val stopReason = firstError?.message?.takeIf { it.isNotBlank() }
                        ?: "已超出项目预算上限，立即停止本集后续分镜制作"
                    videosFailed++
                    prevShotHasValidVideo = false
                    notes.add(stopReason)
                    onProgress(
                        AutoProductionProgress("$shotLabel：已触达预算熔断，立即停止本集制作", currentStep, totalSteps)
                    )
                    break
                }
                val firstShot = firstAttempt.getOrNull()
                val firstVideoPath = firstShot?.let { it.lipSyncedVideoPath.ifBlank { it.localVideoPath } }.orEmpty()
                val (firstPassed, firstReason) = if (firstShot != null) {
                    evaluateVideo(firstVideoPath)
                } else {
                    false to (firstError?.message.orEmpty())
                }
                if (firstShot != null && firstPassed) {
                    currentShot = firstShot
                    videosSucceeded++
                    prevShotHasValidVideo = true
                    shotVideoReady = true
                } else if (firstShot == null || resumingVideo || (regenerateReusedVideo != null &&
                        (firstShot != currentShot || firstShot.status != ShotStatus.COMPLETED))) {
                    // The coordinator owns submission retries and preserves accepted remote tasks.
                    videosFailed++
                    prevShotHasValidVideo = false
                    notes += "$shotLabel：视频生成失败（$firstReason）"
                } else {
                    currentCoroutineContext().ensureActive()
                    val retryMsg = if (firstReason.isNotBlank()) {
                        "$shotLabel：视频质检未通过（$firstReason），自动重试"
                    } else {
                        "$shotLabel：视频质检未通过，自动重试"
                    }
                    onProgress(
                        AutoProductionProgress(retryMsg, currentStep, totalSteps)
                    )
                    // Only retry a returned file that independently failed the director's quality check.
                    val retryAttempt = safeCall {
                        regenerateReusedVideo?.invoke(firstShot) ?: generateVideo(currentShot.id, true)
                    }
                    val retryError = retryAttempt.exceptionOrNull()
                    if (retryAttempt.isFailure && pauseForBudget(retryError)) {
                        val stopReason = retryError?.message?.takeIf { it.isNotBlank() }
                            ?: "已超出项目预算上限，立即停止本集后续分镜制作"
                        videosFailed++
                        prevShotHasValidVideo = false
                        notes.add(stopReason)
                        onProgress(
                            AutoProductionProgress("$shotLabel：重试触达预算熔断，立即停止本集制作", currentStep, totalSteps)
                        )
                        break
                    }
                    val retryShot = retryAttempt.getOrNull()
                    val retryVideoPath = retryShot?.let { it.lipSyncedVideoPath.ifBlank { it.localVideoPath } }.orEmpty()
                    if (retryShot != null && evaluateVideo(retryVideoPath).first) {
                        currentShot = retryShot
                        videosSucceeded++
                        prevShotHasValidVideo = true
                        shotVideoReady = true
                    } else {
                        if (retryShot != null) {
                            currentShot = retryShot
                        } else if (firstShot != null) {
                            currentShot = firstShot
                        }
                        videosFailed++
                        prevShotHasValidVideo = false
                    }
                }
            }

            // 5) Optional automated lip-sync for speaking close/medium shots (safe fallback on failure)
            if (shotVideoReady && enableAutoLipSync && applyLipSync != null && isEligibleForLipSync(currentShot)) {
                currentCoroutineContext().ensureActive()
                onProgress(AutoProductionProgress("$shotLabel：人物口型同步", currentStep, totalSteps))
                val lipResult = safeCall { applyLipSync(currentShot.id) }
                if (pauseForBudget(lipResult.exceptionOrNull())) {
                    notes += "$shotLabel：口型同步因预算暂停（${lipResult.exceptionOrNull()?.message.orEmpty()}）"
                    lipSyncSkipped[currentShot.shotIndex] = "预算暂停，待恢复"
                    videosSucceeded--
                    videosFailed++
                    break
                }
                val syncedShot = lipResult.getOrNull()
                val validation = evaluateVideo(syncedShot?.lipSyncedVideoPath.orEmpty())
                if (syncedShot != null && validation.first) {
                    lipSyncCompleted += currentShot.shotIndex
                    lipSyncedShots++
                } else {
                    val reason = lipResult.exceptionOrNull()?.message?.takeIf { it.isNotBlank() }
                        ?: validation.second.ifBlank { "口型视频未通过质检" }
                    lipSyncFailures[currentShot.shotIndex] = reason
                    notes += "$shotLabel：口型同步失败，保留原片（$reason）"
                }
            } else if (enableAutoLipSync) {
                lipSyncSkipped[currentShot.shotIndex] = when {
                    !shotVideoReady -> "视频尚未就绪"
                    currentShot.lipSyncedVideoPath.isNotBlank() -> "已有口型视频"
                    !currentShot.needsDialogueLipSync() -> "非对白近景或中景"
                    !currentShot.hasReadableVoiceover() -> "缺少配音"
                    else -> "未配置口型服务"
                }
            }
        }

        // A partial render must never be reported as a completed episode. Keep the
        // generated shots available for resume, but require every planned shot.
        currentCoroutineContext().ensureActive()
        val allShotsReady = budgetPauseReason == null && videosSucceeded == orderedShots.size && videosFailed == 0
        val exportedVideoPath = if (allShotsReady && orderedShots.isNotEmpty()) {
            currentStep++
            onProgress(AutoProductionProgress("合成多轨带字幕单集 MP4", currentStep, totalSteps))
            val assemblyResult = safeCall { assembleEpisode() }
            val path = assemblyResult.getOrNull()?.trim().orEmpty()
            if (path.isBlank()) {
                val reason = assemblyResult.exceptionOrNull()?.message?.takeIf { it.isNotBlank() }
                    ?: "合片未返回成片路径"
                notes += "完整成片合成失败：$reason"
                onProgress(AutoProductionProgress("完整成片合成失败：$reason", currentStep, totalSteps))
                null
            } else {
                path
            }
        } else {
            currentStep++
            onProgress(AutoProductionProgress("分镜未全部完成，保留断点并跳过完整成片合成", currentStep, totalSteps))
            null
        }

        return AutoProductionSummary(
            totalShots = orderedShots.size,
            audioGenerated = audioGenerated,
            keyframesReady = keyframesReady,
            videosSucceeded = videosSucceeded,
            videosFailed = videosFailed,
            exportedVideoPath = exportedVideoPath,
            lipSyncedShots = lipSyncedShots,
            lipSyncFailures = lipSyncFailures,
            lipSyncCompleted = lipSyncCompleted,
            lipSyncSkipped = lipSyncSkipped,
            budgetPauseReason = budgetPauseReason,
            notes = notes
        )
    }

    private fun isBudgetExceededError(error: Throwable?): Boolean {
        return generateSequence(error) { it.cause }.take(6).any {
            it is BudgetExceededException || isBudgetExceededMessage(it.message)
        }
    }

    private fun isBudgetExceededMessage(message: String?): Boolean {
        val text = message.orEmpty()
        if (text.isBlank()) return false
        val lower = text.lowercase(Locale.ROOT)
        return listOf("已触达预算", "预算已达上限", "预算熔断", "超出项目预算", "超出预算", "因预算暂停").any(text::contains) ||
            lower.contains("budget_guard") ||
            lower.contains("budget exceeded") ||
            lower.contains("budgetexceeded")
    }

    private fun defaultIsVideoValid(path: String): Boolean {
        return path.isNotBlank() && File(path).let { it.exists() && it.length() >= MIN_VALID_VIDEO_BYTES }
    }

    private fun isEligibleForLipSync(shot: StoryboardShot): Boolean {
        return shot.needsDialogueLipSync() && shot.hasReadableVoiceover()
    }

    private fun hasValidKeyframe(shot: StoryboardShot): Boolean {
        val hasLocalFile = shot.keyframeLocalPath.isNotBlank() &&
            File(shot.keyframeLocalPath).let { it.exists() && it.length() > 0L }
        return hasLocalFile || shot.firstFrameUrl.isNotBlank()
    }

    private fun hasKeyframeReference(shot: StoryboardShot): Boolean {
        return shot.keyframeLocalPath.isNotBlank() || shot.firstFrameUrl.isNotBlank()
    }

    private suspend inline fun <T> safeCall(block: suspend () -> Result<T>): Result<T> {
        return try {
            val result = block()
            val failure = result.exceptionOrNull()
            if (failure is CancellationException) {
                throw failure
            }
            result
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private suspend inline fun safeUnitCall(block: suspend () -> Unit) {
        try {
            block()
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            // Non-critical hook failure should not interrupt episode production
        }
    }

    companion object {
        const val MIN_VALID_VIDEO_BYTES = 16L
        private const val REMOTE_IMAGE_UNIT_PRICE_CNY = 0.15
        private const val REMOTE_TTS_UNIT_PRICE_CNY = 0.03
        private const val LIP_SYNC_UNIT_PRICE_CNY = 0.80

        fun estimateEpisodeCost(
            shots: List<StoryboardShot>,
            videoProvider: VideoProviderType,
            hasRemoteImage: Boolean = false,
            hasRemoteTts: Boolean = false,
            enableLipSync: Boolean = false
        ): ProductionCostEstimate {
            val shotCount = shots.size
            val totalDurationSeconds = shots.sumOf { it.durationSeconds.coerceAtLeast(0) }
            if (shotCount == 0) {
                return ProductionCostEstimate(
                    shotCount = 0,
                    totalDurationSeconds = 0,
                    estimatedCostCny = 0.0,
                    estimatedMinutes = 0,
                    breakdown = "暂无分镜，预计费用 ¥0.00，预计耗时 0 分钟"
                )
            }

            val videoUnitPrice = when (videoProvider) {
                VideoProviderType.LOCAL_DEMO -> 0.0
                VideoProviderType.WANX -> 1.20
                VideoProviderType.CUSTOM_REST -> 1.50
                VideoProviderType.SEEDANCE -> 1.80
                VideoProviderType.HAILUO -> 2.00
                VideoProviderType.KLING -> 2.40
                VideoProviderType.RUNWAY -> 2.80
            }

            val videoCost = shotCount * videoUnitPrice
            val imageCost = if (hasRemoteImage) shotCount * REMOTE_IMAGE_UNIT_PRICE_CNY else 0.0
            val ttsCount = shots.count { it.needsVoiceover() }
            val lipSyncCount = if (enableLipSync) shots.count { it.needsDialogueLipSync() } else 0
            val ttsCost = if (hasRemoteTts) ttsCount * REMOTE_TTS_UNIT_PRICE_CNY else 0.0
            val lipSyncCost = lipSyncCount * LIP_SYNC_UNIT_PRICE_CNY
            val totalCost = round((videoCost + imageCost + ttsCost + lipSyncCost) * 100.0) / 100.0

            val videoSecondsPerShot = when (videoProvider) {
                VideoProviderType.LOCAL_DEMO -> 4.0
                VideoProviderType.WANX, VideoProviderType.SEEDANCE -> 45.0
                VideoProviderType.HAILUO, VideoProviderType.KLING, VideoProviderType.RUNWAY, VideoProviderType.CUSTOM_REST -> 60.0
            }
            val imageSecondsPerShot = if (hasRemoteImage) 8.0 else 1.0
            val ttsSecondsPerShot = if (hasRemoteTts) 3.0 else 1.0
            val lipSyncSecondsPerShot = if (enableLipSync) 40.0 else 0.0
            val totalSeconds = shotCount * (videoSecondsPerShot + imageSecondsPerShot) +
                ttsCount * ttsSecondsPerShot + lipSyncCount * lipSyncSecondsPerShot
            val estimatedMinutes = ceil(totalSeconds / 60.0).toInt().coerceAtLeast(1)

            val parts = mutableListOf<String>()
            parts.add("共 ${shotCount} 镜（${totalDurationSeconds}秒）")
            if (videoProvider == VideoProviderType.LOCAL_DEMO) {
                parts.add("视频(${videoProvider.shortBadge}) ¥0.00")
            } else {
                parts.add("视频(${videoProvider.shortBadge}) ¥${formatCny(videoCost)}")
            }
            if (hasRemoteImage) {
                parts.add("云端生图 ¥${formatCny(imageCost)}")
            }
            if (hasRemoteTts) {
                parts.add("云端配音 ¥${formatCny(ttsCost)}")
            }
            if (enableLipSync) {
                parts.add("对口型 ¥${formatCny(lipSyncCost)}")
            }
            parts.add("合计 ¥${formatCny(totalCost)}，预计 ${estimatedMinutes} 分钟")

            return ProductionCostEstimate(
                shotCount = shotCount,
                totalDurationSeconds = totalDurationSeconds,
                estimatedCostCny = totalCost,
                estimatedMinutes = estimatedMinutes,
                breakdown = parts.joinToString("｜")
            )
        }

        private fun formatCny(amount: Double): String =
            String.format(Locale.US, "%.2f", amount)
    }
}
