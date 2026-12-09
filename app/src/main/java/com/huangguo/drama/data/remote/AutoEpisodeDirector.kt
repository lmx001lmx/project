package com.huangguo.drama.data.remote

import com.huangguo.drama.domain.model.ShotScale
import com.huangguo.drama.domain.model.StoryboardShot
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File
import kotlin.math.ceil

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
    val lipSyncedShots: Int = 0
)

typealias AutoDirectorProgress = AutoProductionProgress
typealias AutoDirectorReport = AutoProductionSummary

class AutoEpisodeDirector {

    suspend fun produceEpisodeEndToEnd(
        episodeId: String,
        burnSubtitles: Boolean = true,
        bgmFile: File? = null,
        enableAutoLipSync: Boolean = false,
        loadShots: suspend (String) -> List<StoryboardShot>,
        generateAudio: suspend (String) -> Result<StoryboardShot>,
        generateKeyframe: suspend (String) -> Result<StoryboardShot>,
        extractPrevTailFrame: suspend (String) -> Result<StoryboardShot>,
        generateVideo: suspend (String) -> Result<StoryboardShot>,
        applyLipSync: (suspend (String) -> Result<StoryboardShot>)? = null,
        updateShotDuration: (suspend (String, Int) -> Unit)? = null,
        assembleEpisode: suspend (String, Boolean, File?, (Int) -> Unit) -> Result<String>,
        onProgress: (AutoDirectorProgress) -> Unit = {}
    ): AutoDirectorReport {
        val shots = loadShots(episodeId)
        return produceEpisodeEndToEnd(
            shots = shots,
            generateAudio = generateAudio,
            generateKeyframe = generateKeyframe,
            extractPrevTailFrame = extractPrevTailFrame,
            generateVideo = { shotId, _ -> generateVideo(shotId) },
            assembleEpisode = { assembleEpisode(episodeId, burnSubtitles, bgmFile) { _ -> } },
            isVideoValid = ::defaultIsVideoValid,
            onProgress = onProgress,
            enableAutoLipSync = enableAutoLipSync,
            applyLipSync = applyLipSync,
            updateShotDuration = updateShotDuration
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
        onProgress: (AutoProductionProgress) -> Unit = {},
        enableAutoLipSync: Boolean = false,
        applyLipSync: (suspend (String) -> Result<StoryboardShot>)? = null,
        updateShotDuration: (suspend (String, Int) -> Unit)? = null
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

        val totalSteps = orderedShots.size * 3 + 1
        var currentStep = 0
        var audioGenerated = 0
        var keyframesReady = 0
        var videosSucceeded = 0
        var videosFailed = 0
        var lipSyncedShots = 0
        var prevShotHasValidVideo = false

        orderedShots.forEachIndexed { index, initialShot ->
            currentCoroutineContext().ensureActive()
            var currentShot = initialShot
            val shotLabel = "第 ${index + 1}/${orderedShots.size} 镜"

            // 1) Audio generation when dialogue is present and no valid local audio exists
            currentStep++
            onProgress(AutoProductionProgress("$shotLabel：配音检查与生成", currentStep, totalSteps))
            if (currentShot.dialogue.isNotBlank() && !hasValidLocalAudio(currentShot)) {
                val audioResult = safeCall { generateAudio(currentShot.id) }
                audioResult.getOrNull()?.let { updated ->
                    currentShot = updated
                    if (updated.localAudioPath.isNotBlank()) {
                        audioGenerated++
                    }
                }
            }

            // 1.5) Align video duration to audio duration so dialogue is never truncated
            if (currentShot.audioDurationMs > 0L && updateShotDuration != null) {
                val recommendedSec = ceil(currentShot.audioDurationMs / 1000.0).toInt().coerceIn(5, 10)
                if (recommendedSec > currentShot.durationSeconds) {
                    safeUnitCall { updateShotDuration(currentShot.id, recommendedSec) }
                    currentShot = currentShot.copy(durationSeconds = recommendedSec)
                }
            }

            // 2) Keyframe preparation: prefer tail-frame continuation from previous valid video
            currentCoroutineContext().ensureActive()
            currentStep++
            onProgress(AutoProductionProgress("$shotLabel：首帧图准备", currentStep, totalSteps))
            if (hasValidKeyframe(currentShot)) {
                keyframesReady++
            } else {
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
            val existingVideoPath = currentShot.lipSyncedVideoPath.ifBlank { currentShot.localVideoPath }
            if (isVideoValid(existingVideoPath)) {
                videosSucceeded++
                prevShotHasValidVideo = true
                shotVideoReady = true
            } else {
                val firstAttempt = safeCall { generateVideo(currentShot.id, false) }
                val firstShot = firstAttempt.getOrNull()
                val firstVideoPath = firstShot?.let { it.lipSyncedVideoPath.ifBlank { it.localVideoPath } }.orEmpty()
                if (firstShot != null && isVideoValid(firstVideoPath)) {
                    currentShot = firstShot
                    videosSucceeded++
                    prevShotHasValidVideo = true
                    shotVideoReady = true
                } else {
                    currentCoroutineContext().ensureActive()
                    onProgress(
                        AutoProductionProgress("$shotLabel：视频质检未通过，自动重试", currentStep, totalSteps)
                    )
                    val retryAttempt = safeCall { generateVideo(currentShot.id, true) }
                    val retryShot = retryAttempt.getOrNull()
                    val retryVideoPath = retryShot?.let { it.lipSyncedVideoPath.ifBlank { it.localVideoPath } }.orEmpty()
                    if (retryShot != null && isVideoValid(retryVideoPath)) {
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
                val syncedShot = lipResult.getOrNull()
                if (syncedShot != null &&
                    syncedShot.lipSyncedVideoPath.isNotBlank() &&
                    isVideoValid(syncedShot.lipSyncedVideoPath)
                ) {
                    currentShot = syncedShot
                    lipSyncedShots++
                }
            }
        }

        // Assemble final episode if at least one shot produced a valid video
        currentCoroutineContext().ensureActive()
        val exportedVideoPath = if (videosSucceeded > 0) {
            currentStep++
            onProgress(AutoProductionProgress("合成多轨带字幕单集 MP4", currentStep, totalSteps))
            safeCall { assembleEpisode() }.getOrNull()?.takeIf { it.isNotBlank() }
        } else {
            currentStep++
            onProgress(AutoProductionProgress("无可用分镜视频，跳过成片合成", currentStep, totalSteps))
            null
        }

        return AutoProductionSummary(
            totalShots = orderedShots.size,
            audioGenerated = audioGenerated,
            keyframesReady = keyframesReady,
            videosSucceeded = videosSucceeded,
            videosFailed = videosFailed,
            exportedVideoPath = exportedVideoPath,
            lipSyncedShots = lipSyncedShots
        )
    }

    private fun defaultIsVideoValid(path: String): Boolean {
        return path.isNotBlank() && File(path).let { it.exists() && it.length() >= MIN_VALID_VIDEO_BYTES }
    }

    private fun hasValidLocalAudio(shot: StoryboardShot): Boolean {
        return shot.localAudioPath.isNotBlank() &&
            File(shot.localAudioPath).let { it.exists() && it.length() > 0L }
    }

    private fun isEligibleForLipSync(shot: StoryboardShot): Boolean {
        return shot.dialogue.isNotBlank() &&
            hasValidLocalAudio(shot) &&
            shot.scale in LIP_SYNC_ELIGIBLE_SCALES &&
            shot.lipSyncedVideoPath.isBlank()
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
        private val LIP_SYNC_ELIGIBLE_SCALES = setOf(ShotScale.ECU, ShotScale.CU, ShotScale.MS)
    }
}
