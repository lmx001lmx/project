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

    @Test
    fun mentioningBudgetInAnOrdinaryFailureDoesNotStopLaterShots() = runTest {
        val seen = mutableListOf<String>()
        val summary = AutoEpisodeDirector().produceEpisodeEndToEnd(
            shots = listOf(createShot("first", 1), createShot("second", 2)).map {
                it.copy(dialogue = "", firstFrameUrl = "https://example.test/image.png")
            },
            generateAudio = { error("unexpected audio") }, generateKeyframe = { error("unexpected image") },
            extractPrevTailFrame = { Result.failure(IllegalStateException("no previous video")) },
            generateVideo = { id, _ -> seen.add(id); Result.failure(IllegalArgumentException("预算报表字段无效")) },
            assembleEpisode = { error("unexpected delivery") }
        )
        assertEquals(setOf("first", "second"), seen.toSet())
        assertNull(summary.budgetPauseReason)
    }

    @Test
    fun newlyAdaptedShotsAreRepricedBeforeAnyMediaGeneration() = runTest {
        var shots = emptyList<StoryboardShot>()
        val events = mutableListOf<String>()
        val result = runCatching {
            AutoEpisodeDirector().produceEpisodeEndToEnd(
                episodeId = "ep_1", loadShots = { shots },
                adaptChapterFaithfully = {
                    events += "adapt"
                    shots = listOf(createShot("first", 1), createShot("second", 2))
                    Result.success(shots)
                },
                checkEpisodePlan = {
                    events += "price:${shots.size}"
                    throw BudgetExceededException("超出批次预算")
                },
                generateAudio = { error("unexpected audio") }, generateKeyframe = { error("unexpected image") },
                extractPrevTailFrame = { error("unexpected frame") }, generateVideo = { _, _ -> error("unexpected video") },
                assembleEpisode = { _, _, _, _ -> error("unexpected delivery") }
            )
        }
        assertTrue(result.exceptionOrNull() is BudgetExceededException)
        assertEquals(listOf("adapt", "price:2"), events)
    }

    @Test
    fun coordinatorQualityRetryIsNotRepeatedAndOnlyAnUnchangedReusedClipCanBeReplaced() = runTest {
        val original = createShot("quality", 1, dialogue = "").copy(status = ShotStatus.COMPLETED,
            firstFrameUrl = "https://media.example.test/key.png", localVideoPath = "/old.mp4")
        val replacements = mutableListOf<StoryboardShot>()
        val director = AutoEpisodeDirector { rejected ->
            replacements += rejected
            Result.success(rejected.copy(localVideoPath = "/replacement.mp4"))
        }
        suspend fun inspect(returned: StoryboardShot) = director.produceEpisodeEndToEnd(
            shots = listOf(original), generateAudio = { error("unexpected voice") },
            generateKeyframe = { error("unexpected image") }, extractPrevTailFrame = { error("unexpected tail") },
            generateVideo = { _, force -> check(!force); Result.success(returned) },
            isVideoValid = { it == "/replacement.mp4" }, assembleEpisode = { Result.success("/episode.mp4") }
        )
        assertEquals(1, inspect(original.copy(localVideoPath = "/new.mp4")).videosFailed)
        assertEquals(1, inspect(original.copy(dialogue = "edited")).videosFailed)
        assertTrue(replacements.isEmpty())
        assertEquals(1, inspect(original).videosSucceeded)
        assertEquals(listOf(original), replacements)
    }

    @Test
    fun pendingVideoIsResumedWithoutInvalidatingItForLongerAudio() = runTest {
        val shot = createShot("accepted", 1).copy(providerId = VideoProviderType.KLING.id,
            status = ShotStatus.POLLING, remoteTaskId = "job", audioDurationMs = 8300,
            localAudioPath = createReadableAudioFile("accepted"))
        val events = mutableListOf<String>()
        val report = AutoEpisodeDirector().produceEpisodeEndToEnd(
            shots = listOf(shot), generateAudio = { error("unexpected audio") },
            updateShotDuration = { _, _ -> events += "resize" },
            generateKeyframe = { events += "image"; Result.success(shot) },
            extractPrevTailFrame = { error("unexpected tail frame") },
            generateVideo = { _, force ->
                events += if (force) "submit" else "resume"
                Result.success(shot.copy(status = ShotStatus.COMPLETED, localVideoPath = "/mock.mp4"))
            },
            isVideoValid = { it == "/mock.mp4" }, assembleEpisode = { Result.success("/episode.mp4") }
        )
        assertEquals(listOf("resume"), events)
        assertEquals(1, report.videosSucceeded)
    }

    @Test
    fun acceptedVideoIsFinishedBeforeMissingVoiceAndIsNeverResubmitted() = runTest {
        val pending = createShot("accepted_speech", 1).copy(providerId = VideoProviderType.KLING.id,
            status = ShotStatus.POLLING, remoteTaskId = "job")
        val completed = pending.copy(status = ShotStatus.COMPLETED, localVideoPath = "/accepted.mp4")
        val events = mutableListOf<String>()
        val report = AutoEpisodeDirector().produceEpisodeEndToEnd(
            shots = listOf(pending),
            generateVideo = { _, force ->
                events += if (force) "submit" else "resume"
                Result.success(completed)
            },
            generateAudio = {
                events += "voice"
                Result.success(completed.copy(localAudioPath = createReadableAudioFile("after_resume"), audioDurationMs = 8300))
            },
            updateShotDuration = { _, _ -> events += "resize" },
            generateKeyframe = { error("unexpected image") }, extractPrevTailFrame = { error("unexpected tail") },
            isVideoValid = { it == "/accepted.mp4" },
            assembleEpisode = { events += "assemble"; Result.success("/episode.mp4") }
        )
        assertEquals(listOf("resume", "voice", "assemble"), events)
        assertEquals(1, report.audioGenerated)
        assertEquals(1, report.videosSucceeded)
        assertEquals(0, report.videosFailed)
    }

    @Test
    fun requiredVoiceoverFailurePreventsVideoAndEpisodeDelivery() = runTest {
        val shot = createShot("voice_required", 1, dialogue = "不可丢失的对白")
        var videoCalls = 0
        var assemblyCalls = 0
        val report = AutoEpisodeDirector().produceEpisodeEndToEnd(
            shots = listOf(shot),
            generateAudio = { Result.failure(IllegalStateException("TTS unavailable")) },
            generateKeyframe = { Result.success(itShot(shot, keyframe = "/unused.png")) },
            extractPrevTailFrame = { Result.failure(IllegalStateException("unused")) },
            generateVideo = { _, _ -> videoCalls++; Result.success(shot) },
            assembleEpisode = { assemblyCalls++; Result.success("/unused.mp4") }
        )

        assertEquals(0, videoCalls)
        assertEquals(0, assemblyCalls)
        assertEquals(1, report.videosFailed)
        assertNull(report.exportedVideoPath)
        assertTrue(report.notes.any { it.contains("必需配音失败") && it.contains("TTS unavailable") })
    }

    private fun itShot(shot: StoryboardShot, keyframe: String): StoryboardShot =
        shot.copy(keyframeLocalPath = keyframe)

    private fun createReadableAudioFile(id: String): String =
        Files.createTempFile("director_${id}_", ".wav").toFile().apply {
            writeBytes(byteArrayOf(1))
            deleteOnExit()
        }.absolutePath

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
                val updated = stateMap.getValue(shotId).copy(localAudioPath = createReadableAudioFile(shotId))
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

        // Only a returned file that fails the director's own quality gate warrants a new render.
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
                val updated = stateMap.getValue(shotId).copy(localAudioPath = createReadableAudioFile(shotId))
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
            generateAudio = { Result.success(shot1.copy(localAudioPath = createReadableAudioFile("a"))) },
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

        assertEquals(listOf("shot_1" to false), videoCalls)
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
            assembleEpisode = { throw AssertionError("部分镜头失败时不能合成完整成片") },
            isVideoValid = { it == "/mock/shot_2.mp4" }
        )

        assertTrue(tailCalls.isEmpty())
        assertEquals(listOf("shot_1", "shot_2"), keyframeCalls)
        assertEquals(1, summary.videosSucceeded)
        assertEquals(1, summary.videosFailed)
        assertNull(summary.exportedVideoPath)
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
                    "shot_2" -> 14500L  // ceil -> 15s (within 5..15s clamp, should update to 15)
                    else -> 4200L       // ceil -> 5s (<= 6s, should not shrink)
                }
                val updated = stateMap.getValue(id).copy(
                    localAudioPath = createReadableAudioFile(id),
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
            listOf("shot_1" to 8, "shot_2" to 15),
            durationUpdates
        )
    }

    @Test
    fun lipSyncBudgetDenialStopsBeforeDeliveryAndResumeReusesOriginalVideo() = runTest {
        val shot = createShot("ready", 7).copy(status = ShotStatus.COMPLETED,
            localAudioPath = createReadableAudioFile("ready"), localVideoPath = "/ready.mp4")
        val calls = mutableListOf<String>()
        suspend fun produce(blocked: Boolean) = AutoEpisodeDirector().produceEpisodeEndToEnd(
            shots = listOf(shot), enableAutoLipSync = true,
            generateAudio = { error("unexpected audio") }, generateKeyframe = { error("unexpected image") },
            extractPrevTailFrame = { error("unexpected frame") }, generateVideo = { _, _ -> error("unexpected video") },
            isVideoValid = { it.endsWith(".mp4") },
            applyLipSync = {
                calls += it
                if (blocked) Result.failure(IllegalStateException("本月可用额度不足",
                    IllegalStateException("服务暂停", BudgetExceededException("本月可用额度不足"))))
                else Result.success(shot.copy(lipSyncedVideoPath = "/synced.mp4"))
            },
            assembleEpisode = { calls += "assemble"; Result.success("/episode.mp4") }
        )
        val paused = produce(true)
        assertEquals("本月可用额度不足", paused.budgetPauseReason)
        assertTrue(paused.lipSyncFailures.isEmpty())
        assertNull(paused.exportedVideoPath)
        assertEquals(listOf("ready"), calls)
        assertEquals(listOf(7), produce(false).lipSyncCompleted)
        assertEquals(listOf("ready", "ready", "assemble"), calls)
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
            val shot4 = createShot(id = "shot_4", shotIndex = 4, dialogue = "混合对白", scale = ShotScale.MS)
                .copy(narration = "画外旁白")
            val shot5 = createShot(id = "shot_5", shotIndex = 5, dialogue = "已对口型跳过", scale = ShotScale.MS).copy(
                localAudioPath = makeValidFile("shot5.wav").absolutePath,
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
                loadShots = { stateMap.values.toList() },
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
                generateVideo = { id, _ ->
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
            assertEquals(mapOf(3 to "lip sync provider timeout"), report.lipSyncFailures)
            assertEquals(listOf(1), report.lipSyncCompleted)
            assertTrue(report.lipSyncSummary().contains("失败 1 镜"))
            assertEquals(setOf(2, 4, 5), report.lipSyncSkipped.keys)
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
