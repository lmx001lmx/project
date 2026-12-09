package com.huangguo.drama.data.remote

import com.huangguo.drama.domain.model.ShotStatus
import com.huangguo.drama.domain.model.StoryboardShot
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class AutoEpisodeDirectorTest {

    private fun createShot(
        id: String,
        shotIndex: Int,
        dialogue: String = "台词 $shotIndex"
    ): StoryboardShot {
        return StoryboardShot(
            id = id,
            episodeId = "ep_1",
            projectId = "proj_1",
            shotIndex = shotIndex,
            visualPrompt = "视觉提示词 $shotIndex",
            dialogue = dialogue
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
}
