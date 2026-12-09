package com.huangguo.drama.data.remote

import com.huangguo.drama.domain.model.ShotScale
import com.huangguo.drama.domain.model.ShotStatus
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.domain.model.VideoProviderType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.nio.file.Files

class AutoEpisodeDirectorTest {

    private fun createShot(
        id: String,
        shotIndex: Int,
        dialogue: String = "台词 $shotIndex",
        scale: ShotScale = ShotScale.MS,
        durationSeconds: Int = 5
    ): StoryboardShot {
        return StoryboardShot(
            id = id,
            episodeId = "ep_1",
            projectId = "proj_1",
            shotIndex = shotIndex,
            scale = scale,
            visualPrompt = "视觉提示词 $shotIndex",
            dialogue = dialogue,
            durationSeconds = durationSeconds
        )
    }

    @Test
    fun produceEpisodeEndToEnd_chainsTailFrame_retriesInvalidVideo_andAssembles() = runTest {
        val director = AutoEpisodeDirector()
        // Intentionally pass shots out of order to verify sorting by shotIndex
        val shot2 = createShot(id = "shot_2", shotIndex = 2, dialogue = "第二镜台词")
        val shot1 = createShot(id = "shot_1", shotIndex = 1, dialogue = "第一镜台词")

        val stateMap = mutableMapOf(
            shot1.id to shot1,
            shot2.id to shot2
        )

        val audioCalls = mutableListOf<String>()
        val keyframeCalls = mutableListOf<String>()
        val tailFrameCalls = mutableListOf<String>()
        val videoCalls = mutableListOf<Pair<String, Boolean>>()
        val progressEvents = mutableListOf<AutoProductionProgress>()
        var assembleCallCount = 0

        val validVideoPaths = setOf("/mock/shot_1_ok.mp4", "/mock/shot_2_retry_ok.mp4")

        val summary = director.produceEpisodeEndToEnd(
            shots = listOf(shot2, shot1),
            generateAudio = { shotId ->
                audioCalls.add(shotId)
                val updated = stateMap.getValue(shotId).copy(localAudioPath = "/mock/$shotId.wav")
                stateMap[shotId] = updated
                Result.success(updated)
            },
            generateKeyframe = { shotId ->
                keyframeCalls.add(shotId)
                val updated = stateMap.getValue(shotId).copy(keyframeLocalPath = "/mock/${shotId}_kf.png")
                stateMap[shotId] = updated
                Result.success(updated)
            },
            extractPrevTailFrame = { shotId ->
                tailFrameCalls.add(shotId)
                val updated = stateMap.getValue(shotId).copy(keyframeLocalPath = "/mock/${shotId}_tail.png")
                stateMap[shotId] = updated
                Result.success(updated)
            },
            generateVideo = { shotId, forceNewSubmit ->
                videoCalls.add(shotId to forceNewSubmit)
                val videoPath = when {
                    shotId == "shot_1" -> "/mock/shot_1_ok.mp4"
                    shotId == "shot_2" && !forceNewSubmit -> "/mock/shot_2_corrupted.mp4"
                    else -> "/mock/shot_2_retry_ok.mp4"
                }
                val updated = stateMap.getValue(shotId).copy(
                    localVideoPath = videoPath,
                    status = ShotStatus.COMPLETED
                )
                stateMap[shotId] = updated
                Result.success(updated)
            },
            assembleEpisode = {
                assembleCallCount++
                Result.success("/mock/episode_1_final.mp4")
            },
            isVideoValid = { path -> path in validVideoPaths },
            onProgress = { progressEvents.add(it) }
        )

        // Verify execution order & tail-frame chaining
        assertEquals(listOf("shot_1", "shot_2"), audioCalls)
        assertEquals(listOf("shot_1"), keyframeCalls)
        assertEquals(listOf("shot_2"), tailFrameCalls)

        // Verify shot_2 failed initial QC and triggered retry with forceNewSubmit = true
        assertEquals(
            listOf(
                "shot_1" to false,
                "shot_2" to false,
                "shot_2" to true
            ),
            videoCalls
        )

        // Verify final assembly and summary counts
        assertEquals(1, assembleCallCount)
        assertEquals(
            AutoProductionSummary(
                totalShots = 2,
                audioGenerated = 2,
                keyframesReady = 2,
                videosSucceeded = 2,
                videosFailed = 0,
                exportedVideoPath = "/mock/episode_1_final.mp4"
            ),
            summary
        )
        assertTrue(progressEvents.isNotEmpty())
        assertEquals(progressEvents.last().totalSteps, progressEvents.last().currentStep)
    }

    @Test
    fun produceEpisodeEndToEnd_fallsBackToGenerateKeyframeWhenTailExtractFails() = runTest {
        val director = AutoEpisodeDirector()
        val shot1 = createShot(id = "shot_1", shotIndex = 1, dialogue = "")
        val shot2 = createShot(id = "shot_2", shotIndex = 2, dialogue = "有台词")

        val stateMap = mutableMapOf(
            shot1.id to shot1,
            shot2.id to shot2
        )

        val audioCalls = mutableListOf<String>()
        val keyframeCalls = mutableListOf<String>()
        val tailFrameCalls = mutableListOf<String>()

        val summary = director.produceEpisodeEndToEnd(
            shots = listOf(shot1, shot2),
            generateAudio = { shotId ->
                audioCalls.add(shotId)
                val updated = stateMap.getValue(shotId).copy(localAudioPath = "/mock/$shotId.wav")
                stateMap[shotId] = updated
                Result.success(updated)
            },
            generateKeyframe = { shotId ->
                keyframeCalls.add(shotId)
                val updated = stateMap.getValue(shotId).copy(keyframeLocalPath = "/mock/${shotId}_kf.png")
                stateMap[shotId] = updated
                Result.success(updated)
            },
            extractPrevTailFrame = { shotId ->
                tailFrameCalls.add(shotId)
                Result.failure(IllegalStateException("extract failed"))
            },
            generateVideo = { shotId, _ ->
                val updated = stateMap.getValue(shotId).copy(localVideoPath = "/mock/$shotId.mp4")
                stateMap[shotId] = updated
                Result.success(updated)
            },
            assembleEpisode = { Result.success("/mock/ep_out.mp4") },
            isVideoValid = { it.endsWith(".mp4") }
        )

        // Blank dialogue shot skipped audio generation
        assertEquals(listOf("shot_2"), audioCalls)
        // Shot 2 attempted tail extraction first, then fell back to generateKeyframe
        assertEquals(listOf("shot_2"), tailFrameCalls)
        assertEquals(listOf("shot_1", "shot_2"), keyframeCalls)
        assertEquals(1, summary.audioGenerated)
        assertEquals(2, summary.keyframesReady)
        assertEquals(2, summary.videosSucceeded)
        assertEquals(0, summary.videosFailed)
        assertEquals("/mock/ep_out.mp4", summary.exportedVideoPath)
    }

    @Test
    fun produceEpisodeEndToEnd_skipsAssembleWhenAllVideosFail_andCompletesProgress() = runTest {
        val director = AutoEpisodeDirector()
        val shot1 = createShot(id = "shot_1", shotIndex = 1)
        var assembleCalled = false
        val videoCalls = mutableListOf<Pair<String, Boolean>>()
        val progressEvents = mutableListOf<AutoProductionProgress>()

        val summary = director.produceEpisodeEndToEnd(
            shots = listOf(shot1),
            generateAudio = { Result.success(shot1.copy(localAudioPath = "/mock/a.wav")) },
            generateKeyframe = { Result.success(shot1.copy(keyframeLocalPath = "/mock/k.png")) },
            extractPrevTailFrame = { Result.failure(UnsupportedOperationException()) },
            generateVideo = { shotId, forceNewSubmit ->
                videoCalls.add(shotId to forceNewSubmit)
                Result.failure(RuntimeException("render failed"))
            },
            assembleEpisode = {
                assembleCalled = true
                Result.success("/mock/should_not_exist.mp4")
            },
            isVideoValid = { false },
            onProgress = { progressEvents.add(it) }
        )

        assertEquals(listOf("shot_1" to false, "shot_1" to true), videoCalls)
        assertFalse(assembleCalled)
        assertEquals(0, summary.videosSucceeded)
        assertEquals(1, summary.videosFailed)
        assertNull(summary.exportedVideoPath)
        assertTrue(progressEvents.isNotEmpty())
        assertEquals(progressEvents.last().totalSteps, progressEvents.last().currentStep)
    }

    @Test
    fun produceEpisodeEndToEnd_rethrowsCancellationWrappedInResultFailure() = runTest {
        val director = AutoEpisodeDirector()
        val shot1 = createShot(id = "shot_1", shotIndex = 1)
        var videoCalled = false

        try {
            director.produceEpisodeEndToEnd(
                shots = listOf(shot1),
                generateAudio = { Result.failure(CancellationException("cancelled in repo runCatching")) },
                generateKeyframe = { Result.success(shot1.copy(keyframeLocalPath = "/mock/k.png")) },
                extractPrevTailFrame = { Result.failure(UnsupportedOperationException()) },
                generateVideo = { _, _ ->
                    videoCalled = true
                    Result.success(shot1.copy(localVideoPath = "/mock/v.mp4"))
                },
                assembleEpisode = { Result.success("/mock/ep.mp4") },
                isVideoValid = { true }
            )
            fail("Expected CancellationException to be rethrown")
        } catch (_: CancellationException) {
            assertFalse(videoCalled)
        }
    }

    @Test
    fun produceEpisodeEndToEnd_skipsTailExtractForNextShotWhenPrevShotFailed() = runTest {
        val director = AutoEpisodeDirector()
        val shot1 = createShot(id = "shot_1", shotIndex = 1, dialogue = "")
        val shot2 = createShot(id = "shot_2", shotIndex = 2, dialogue = "")
        val tailCalls = mutableListOf<String>()
        val keyframeCalls = mutableListOf<String>()

        val summary = director.produceEpisodeEndToEnd(
            shots = listOf(shot1, shot2),
            generateAudio = { Result.success(shot1) },
            generateKeyframe = { id ->
                keyframeCalls.add(id)
                val target = if (id == "shot_1") shot1 else shot2
                Result.success(target.copy(keyframeLocalPath = "/mock/$id.png"))
            },
            extractPrevTailFrame = { id ->
                tailCalls.add(id)
                Result.success(shot2.copy(keyframeLocalPath = "/mock/tail.png"))
            },
            generateVideo = { id, _ ->
                if (id == "shot_1") {
                    Result.failure(RuntimeException("shot 1 failed"))
                } else {
                    Result.success(shot2.copy(localVideoPath = "/mock/shot_2.mp4"))
                }
            },
            assembleEpisode = { Result.success("/mock/partial_ep.mp4") },
            isVideoValid = { it == "/mock/shot_2.mp4" }
        )

        assertTrue(tailCalls.isEmpty())
        assertEquals(listOf("shot_1", "shot_2"), keyframeCalls)
        assertEquals(1, summary.videosSucceeded)
        assertEquals(1, summary.videosFailed)
        assertEquals("/mock/partial_ep.mp4", summary.exportedVideoPath)
    }

    @Test
    fun produceEpisodeEndToEnd_alignsShotDurationFromAudioDurationMs() = runTest {
        val director = AutoEpisodeDirector()
        val shot1 = createShot(id = "shot_1", shotIndex = 1, durationSeconds = 5)
        val shot2 = createShot(id = "shot_2", shotIndex = 2, durationSeconds = 5)
        val shot3 = createShot(id = "shot_3", shotIndex = 3, durationSeconds = 6)

        val durationUpdates = mutableListOf<Pair<String, Int>>()
        val stateMap = mutableMapOf(
            shot1.id to shot1,
            shot2.id to shot2,
            shot3.id to shot3
        )

        director.produceEpisodeEndToEnd(
            shots = listOf(shot1, shot2, shot3),
            generateAudio = { id ->
                val durationMs = when (id) {
                    "shot_1" -> 7200L   // ceil -> 8s (> 5s, should update to 8)
                    "shot_2" -> 14500L  // ceil -> 15s -> clamped to 10s (> 5s, should update to 10)
                    else -> 4200L       // ceil -> 5s (<= 6s, should not shrink)
                }
                val updated = stateMap.getValue(id).copy(
                    localAudioPath = "/mock/$id.wav",
                    audioDurationMs = durationMs
                )
                stateMap[id] = updated
                Result.success(updated)
            },
            generateKeyframe = { id ->
                val updated = stateMap.getValue(id).copy(keyframeLocalPath = "/mock/$id.png")
                stateMap[id] = updated
                Result.success(updated)
            },
            extractPrevTailFrame = { id ->
                val updated = stateMap.getValue(id).copy(keyframeLocalPath = "/mock/${id}_tail.png")
                stateMap[id] = updated
                Result.success(updated)
            },
            generateVideo = { id, _ ->
                val updated = stateMap.getValue(id).copy(localVideoPath = "/mock/$id.mp4")
                stateMap[id] = updated
                Result.success(updated)
            },
            assembleEpisode = { Result.success("/mock/ep_aligned.mp4") },
            isVideoValid = { it.endsWith(".mp4") },
            updateShotDuration = { id, newSec -> durationUpdates.add(id to newSec) }
        )

        assertEquals(
            listOf("shot_1" to 8, "shot_2" to 10),
            durationUpdates
        )
    }

    @Test
    fun produceEpisodeEndToEnd_episodeOverload_appliesAutoLipSyncOnlyForEligibleShotsAndDegradesGracefully() = runTest {
        val tempDir = Files.createTempDirectory("huangguo_director_lipsync_test").toFile()
        try {
            fun makeValidFile(name: String, bytes: Int = 32): File =
                File(tempDir, name).apply { writeBytes(ByteArray(bytes) { (it + 1).toByte() }) }

            val existingLipSyncedVideo = makeValidFile("shot5_already_synced.mp4")
            val shot1 = createShot(id = "shot_1", shotIndex = 1, dialogue = "近景特写台词", scale = ShotScale.CU)
            val shot2 = createShot(id = "shot_2", shotIndex = 2, dialogue = "全景大场面台词", scale = ShotScale.WS)
            val shot3 = createShot(id = "shot_3", shotIndex = 3, dialogue = "大特写对口型失败降级", scale = ShotScale.ECU)
            val shot4 = createShot(id = "shot_4", shotIndex = 4, dialogue = "", scale = ShotScale.MS)
            val shot5 = createShot(id = "shot_5", shotIndex = 5, dialogue = "已对口型跳过", scale = ShotScale.MS).copy(
                lipSyncedVideoPath = existingLipSyncedVideo.absolutePath,
                localVideoPath = existingLipSyncedVideo.absolutePath
            )

            val stateMap = mutableMapOf(
                shot1.id to shot1,
                shot2.id to shot2,
                shot3.id to shot3,
                shot4.id to shot4,
                shot5.id to shot5
            )
            val lipSyncCalls = mutableListOf<String>()
            var capturedAssembleArgs: Triple<String, Boolean, File?>? = null
            val bgmFile = makeValidFile("bgm.mp3")

            val report: AutoDirectorReport = AutoEpisodeDirector().produceEpisodeEndToEnd(
                episodeId = "ep_contract_1",
                burnSubtitles = false,
                bgmFile = bgmFile,
                enableAutoLipSync = true,
                loadShots = { listOf(shot1, shot2, shot3, shot4, shot5) },
                generateAudio = { id ->
                    val audioFile = makeValidFile("$id.wav")
                    val updated = stateMap.getValue(id).copy(
                        localAudioPath = audioFile.absolutePath,
                        audioDurationMs = 6100L
                    )
                    stateMap[id] = updated
                    Result.success(updated)
                },
                generateKeyframe = { id ->
                    val kfFile = makeValidFile("$id.png")
                    val updated = stateMap.getValue(id).copy(keyframeLocalPath = kfFile.absolutePath)
                    stateMap[id] = updated
                    Result.success(updated)
                },
                extractPrevTailFrame = { id ->
                    val tailFile = makeValidFile("${id}_tail.png")
                    val updated = stateMap.getValue(id).copy(keyframeLocalPath = tailFile.absolutePath)
                    stateMap[id] = updated
                    Result.success(updated)
                },
                generateVideo = { id ->
                    val videoFile = makeValidFile("$id.mp4")
                    val updated = stateMap.getValue(id).copy(
                        localVideoPath = videoFile.absolutePath,
                        status = ShotStatus.COMPLETED
                    )
                    stateMap[id] = updated
                    Result.success(updated)
                },
                applyLipSync = { id ->
                    lipSyncCalls.add(id)
                    if (id == "shot_1") {
                        val syncedFile = makeValidFile("${id}_lipsynced.mp4")
                        val updated = stateMap.getValue(id).copy(
                            lipSyncedVideoPath = syncedFile.absolutePath,
                            localVideoPath = syncedFile.absolutePath
                        )
                        stateMap[id] = updated
                        Result.success(updated)
                    } else {
                        Result.failure(RuntimeException("lip sync provider timeout"))
                    }
                },
                updateShotDuration = { id, sec ->
                    stateMap[id] = stateMap.getValue(id).copy(durationSeconds = sec)
                },
                assembleEpisode = { epId, burn, bgm, _ ->
                    capturedAssembleArgs = Triple(epId, burn, bgm)
                    Result.success(makeValidFile("final_ep.mp4").absolutePath)
                }
            )

            // Only CU/ECU with dialogue, valid audio, and not yet lip-synced should invoke applyLipSync
            assertEquals(listOf("shot_1", "shot_3"), lipSyncCalls)
            assertEquals(1, report.lipSyncedShots)
            assertEquals(5, report.videosSucceeded)
            assertEquals(0, report.videosFailed)
            assertTrue(report.exportedVideoPath?.endsWith("final_ep.mp4") == true)
            assertEquals(Triple("ep_contract_1", false, bgmFile), capturedAssembleArgs)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun produceEpisodeEndToEnd_defaultQualityGateRetriesTinyFileAndAcceptsMinValidBytes() = runTest {
        val tempDir = Files.createTempDirectory("huangguo_director_qc_test").toFile()
        try {
            val tinyCorruptFile = File(tempDir, "tiny.mp4").apply { writeBytes(ByteArray(4) { 1 }) }
            val validMinFile = File(tempDir, "valid_16b.mp4").apply {
                writeBytes(ByteArray(AutoEpisodeDirector.MIN_VALID_VIDEO_BYTES.toInt()) { 7 })
            }
            val shot1 = createShot(id = "shot_1", shotIndex = 1, dialogue = "")
            var attempts = 0

            val summary = AutoEpisodeDirector().produceEpisodeEndToEnd(
                shots = listOf(shot1),
                generateAudio = { Result.success(shot1) },
                generateKeyframe = { Result.success(shot1.copy(firstFrameUrl = "https://example.com/kf.png")) },
                extractPrevTailFrame = { Result.failure(UnsupportedOperationException()) },
                generateVideo = { _, forceNew ->
                    attempts++
                    val outFile = if (!forceNew) tinyCorruptFile else validMinFile
                    Result.success(shot1.copy(localVideoPath = outFile.absolutePath))
                },
                assembleEpisode = { Result.success("/mock/ep_qc_ok.mp4") }
            )

            assertEquals(2, attempts)
            assertEquals(1, summary.videosSucceeded)
            assertEquals(0, summary.videosFailed)
            assertEquals("/mock/ep_qc_ok.mp4", summary.exportedVideoPath)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun estimateEpisodeCost_localDemoZeroCost_vs_cloudWithLipSync() {
        val shots = listOf(
            createShot(id = "shot_1", shotIndex = 1, durationSeconds = 5),
            createShot(id = "shot_2", shotIndex = 2, durationSeconds = 6),
            createShot(id = "shot_3", shotIndex = 3, durationSeconds = 5),
            createShot(id = "shot_4", shotIndex = 4, durationSeconds = 4)
        )

        val localEstimate = AutoEpisodeDirector.estimateEpisodeCost(
            shots = shots,
            videoProvider = VideoProviderType.LOCAL_DEMO
        )
        assertEquals(4, localEstimate.shotCount)
        assertEquals(20, localEstimate.totalDurationSeconds)
        assertEquals(0.0, localEstimate.estimatedCostCny, 0.001)
        assertTrue(localEstimate.estimatedMinutes >= 1)
        assertTrue(localEstimate.breakdown.contains("¥0.00"))

        val cloudEstimate = AutoEpisodeDirector.estimateEpisodeCost(
            shots = shots,
            videoProvider = VideoProviderType.KLING,
            hasRemoteImage = true,
            hasRemoteTts = true,
            enableLipSync = true
        )
        assertEquals(4, cloudEstimate.shotCount)
        assertEquals(20, cloudEstimate.totalDurationSeconds)
        // 4 * (2.40 + 0.15 + 0.03 + 0.80) = 13.52
        assertEquals(13.52, cloudEstimate.estimatedCostCny, 0.001)
        assertTrue(cloudEstimate.estimatedMinutes > localEstimate.estimatedMinutes)
        assertTrue(cloudEstimate.breakdown.contains("可灵AI"))
        assertTrue(cloudEstimate.breakdown.contains("云端生图"))
        assertTrue(cloudEstimate.breakdown.contains("云端配音"))
        assertTrue(cloudEstimate.breakdown.contains("对口型"))

        val emptyEstimate = AutoEpisodeDirector.estimateEpisodeCost(
            shots = emptyList(),
            videoProvider = VideoProviderType.SEEDANCE,
            hasRemoteImage = true,
            hasRemoteTts = true,
            enableLipSync = true
        )
        assertEquals(0, emptyEstimate.shotCount)
        assertEquals(0, emptyEstimate.totalDurationSeconds)
        assertEquals(0.0, emptyEstimate.estimatedCostCny, 0.001)
        assertEquals(0, emptyEstimate.estimatedMinutes)
    }

    @Test
    fun produceEpisodeEndToEnd_videoQualityChecker_interceptsBlackFrameAndTriggersAutoRetry() = runTest {
        val tempDir = Files.createTempDirectory("huangguo_director_frame_qc_test").toFile()
        try {
            val blackFrameFile = File(tempDir, "shot_1_black_frame.mp4").apply {
                writeBytes(ByteArray(64) { 0 })
            }
            val cleanVideoFile = File(tempDir, "shot_1_clean.mp4").apply {
                writeBytes(ByteArray(64) { (it + 1).toByte() })
            }
            val shot1 = createShot(id = "shot_1", shotIndex = 1, dialogue = "")
            val videoCalls = mutableListOf<Pair<String, Boolean>>()
            val checkedFiles = mutableListOf<String>()
            val progressEvents = mutableListOf<AutoProductionProgress>()

            val summary = AutoEpisodeDirector().produceEpisodeEndToEnd(
                shots = listOf(shot1),
                generateAudio = { Result.success(shot1) },
                generateKeyframe = { Result.success(shot1.copy(firstFrameUrl = "https://example.com/kf.png")) },
                extractPrevTailFrame = { Result.failure(UnsupportedOperationException()) },
                generateVideo = { shotId, forceNew ->
                    videoCalls.add(shotId to forceNew)
                    val outFile = if (!forceNew) blackFrameFile else cleanVideoFile
                    Result.success(shot1.copy(localVideoPath = outFile.absolutePath))
                },
                assembleEpisode = { Result.success("/mock/ep_qc_retry_ok.mp4") },
                videoQualityChecker = { file ->
                    checkedFiles.add(file.name)
                    if (file.name.contains("black_frame")) {
                        false to "检测到黑屏/死帧"
                    } else {
                        true to "帧级质检通过"
                    }
                },
                onProgress = { progressEvents.add(it) }
            )

            assertEquals(listOf("shot_1" to false, "shot_1" to true), videoCalls)
            assertEquals(listOf("shot_1_black_frame.mp4", "shot_1_clean.mp4"), checkedFiles)
            assertTrue(
                progressEvents.any {
                    it.stage.contains("检测到黑屏/死帧") && it.stage.contains("自动重试")
                }
            )
            assertEquals(1, summary.videosSucceeded)
            assertEquals(0, summary.videosFailed)
            assertEquals("/mock/ep_qc_retry_ok.mp4", summary.exportedVideoPath)
        } finally {
            tempDir.deleteRecursively()
        }
    }
}
