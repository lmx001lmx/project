package com.huangguo.drama.ui.workbench

import com.huangguo.drama.domain.model.ShotStatus
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.media.BgmMoodPreset
import com.huangguo.drama.media.CoverAspectPreset
import com.huangguo.drama.media.ExportQualityPreset
import com.huangguo.drama.media.FilmColorGrade
import com.huangguo.drama.media.ReframeMode
import com.huangguo.drama.media.SubtitleBurnInConfig
import com.huangguo.drama.media.TransitionDurationPreset
import com.huangguo.drama.media.WatermarkCorner
import kotlinx.coroutines.Job
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class Wave12StudioUiWiringAndStateTest {

    @Test
    fun assembleFinishingUiStateRoundTripPreservesAllFields() {
        val original = AssembleFinishingUiState(
            burnSubtitles = false,
            enableSuspenseEndCard = false,
            enableChapterTitleCard = false,
            selectedColorGrade = FilmColorGrade.COLD_NOIR,
            selectedQualityPreset = ExportQualityPreset.DRAFT_720P,
            selectedReframeMode = ReframeMode.BLUR_PILLARBOX,
            watermarkText = "@MangoStudio",
            reuseCachedIfUnchanged = false,
            showImportSrtPanel = true,
            importSrtDraft = "1\n00:00:00,000 --> 00:00:02,000\nHello",
            showCustomCoverPanel = true,
            showBatchArchiveDialog = true,
            customCoverTitle = "霸总归来",
            customCoverSubtitle = "全 12 集典藏版",
            customCoverBadge = "4K 精修",
            selectedBgmPreset = BgmMoodPreset.TENSE_SUSPENSE,
            bgmVolume = 0.62f,
            showFinishingControls = true,
            subtitleBurnInConfig = SubtitleBurnInConfig(
                fontScale = 1.25f,
                strokeWidthScale = 1.4f,
                respectVerticalSafeArea = false,
                showSpeakerBadge = false,
                verticalOffsetNdc = 0.12f
            ),
            selectedTransitionPreset = TransitionDurationPreset.CINEMATIC,
            episodeDefaultTransition = "fade_black",
            watermarkCorner = WatermarkCorner.TOP_LEFT,
            watermarkOpacity = 0.30f,
            selectedCoverAspect = CoverAspectPreset.PORTRAIT_3_4
        )

        val serialized = original.toPersistableList()
        val restored = AssembleFinishingUiState.fromPersistableList(serialized)

        assertEquals(original, restored)
        assertEquals(original.copy(watermarkOpacity = 0.65f), AssembleFinishingUiState.fromPersistableList(serialized.take(27)))
    }

    @Test
    fun assembleFinishingUiStateHandlesInvalidOrTruncatedSavedDataGracefully() {
        val fromEmpty = AssembleFinishingUiState.fromPersistableList(emptyList())
        assertEquals(AssembleFinishingUiState(), fromEmpty)

        val mutated = AssembleFinishingUiState().toPersistableList().toMutableList()
        mutated[3] = "UNKNOWN_GRADE"
        mutated[15] = "UNKNOWN_BGM"
        mutated[16] = 2.5f
        mutated[18] = 99.0f
        val restored = AssembleFinishingUiState.fromPersistableList(mutated)

        assertEquals(FilmColorGrade.NATURAL, restored.selectedColorGrade)
        assertNull(restored.selectedBgmPreset)
        assertEquals(1.0f, restored.bgmVolume, 0.0001f)
        assertEquals(1.35f, restored.subtitleBurnInConfig.fontScale, 0.0001f)
    }

    @Test
    fun assembleFinishingUiStateDefaultForPopulatesProjectAndEpisodeDefaults() {
        val defaults = AssembleFinishingUiState.defaultFor(
            projectTitle = "夜色迷城",
            projectAspectRatio = "9:16",
            episodeCount = 8,
            episodeBurnSubtitles = false
        )

        assertFalse(defaults.burnSubtitles)
        assertEquals("夜色迷城", defaults.customCoverTitle)
        assertEquals("共 8 章完整合集", defaults.customCoverSubtitle)
        assertEquals(CoverAspectPreset.PORTRAIT_9_16, defaults.selectedCoverAspect)
    }

    @Test
    fun studioExportJobTrackerLifecycleTracksClearsAndCancelsSafely() {
        val tracker = StudioExportJobTracker()
        assertFalse(tracker.hasActiveJob)
        assertFalse(tracker.cancelActive())

        val firstJob = Job()
        tracker.track(firstJob)
        assertTrue(tracker.hasActiveJob)
        assertEquals(firstJob, tracker.activeJob)

        val secondJob = Job()
        tracker.track(secondJob)
        // Clearing stale firstJob must not clear the active secondJob
        tracker.clearIfSame(firstJob)
        assertTrue(tracker.hasActiveJob)
        assertEquals(secondJob, tracker.activeJob)

        // Cancel cancels active job and resets tracker
        assertTrue(tracker.cancelActive())
        assertTrue(secondJob.isCancelled)
        assertFalse(tracker.hasActiveJob)
        assertNull(tracker.activeJob)

        firstJob.cancel()
    }

    @Test
    fun computeAssembleMediaReadinessFiltersCompletedVideosAndExistingAudio() {
        val shots = listOf(
            sampleShot(
                id = "s1",
                status = ShotStatus.COMPLETED,
                localVideoPath = "/tmp/s1.mp4",
                localAudioPath = "/tmp/s1.wav"
            ),
            sampleShot(
                id = "s2",
                status = ShotStatus.DRAFT,
                localVideoPath = "/tmp/s2.mp4",
                localAudioPath = "/tmp/s2.wav"
            ),
            sampleShot(
                id = "s3",
                status = ShotStatus.COMPLETED,
                localVideoPath = "/tmp/missing.mp4",
                localAudioPath = "/tmp/missing.wav"
            )
        )
        val existingPaths = setOf("/tmp/s1.mp4", "/tmp/s1.wav", "/tmp/s2.mp4", "/tmp/s2.wav")

        val snapshot = computeAssembleMediaReadiness(shots) { it in existingPaths }

        assertEquals(setOf("s1"), snapshot.readyClipShotIds)
        assertEquals(2, snapshot.audioReadyCount)
    }

    @Test
    fun computeAssembleExportArtifactsSnapshotDetectsNonEmptyFiles() {
        val nonEmpty = File.createTempFile("wave12_nonempty_", ".mp4").apply {
            writeBytes(byteArrayOf(1, 2, 3, 4))
            deleteOnExit()
        }
        val empty = File.createTempFile("wave12_empty_", ".srt").apply {
            writeBytes(ByteArray(0))
            deleteOnExit()
        }
        val missing = File(nonEmpty.parentFile, "wave12_missing_cover_${System.nanoTime()}.png")

        val snapshot = computeAssembleExportArtifactsSnapshot(
            exportedVideoPath = nonEmpty.absolutePath,
            lastExportedSrtFile = empty,
            lastCoverPosterFile = missing,
            lastJianyingZipFile = nonEmpty
        )

        assertTrue(snapshot.hasExportedMp4)
        assertFalse(snapshot.hasExportedSrt)
        assertFalse(snapshot.hasCoverPoster)
        assertTrue(snapshot.hasJianyingZip)
    }

    @Test
    fun computeShotMediaExistenceChecksAllThreePathsViaInjectedPredicate() {
        val existing = setOf("/kf.png", "/vid.mp4")

        val snapshot = computeShotMediaExistence(
            keyframeLocalPath = "/kf.png",
            localAudioPath = "/audio_missing.wav",
            localVideoPath = "/vid.mp4",
            fileExists = { it in existing }
        )

        assertTrue(snapshot.hasKeyframe)
        assertFalse(snapshot.hasAudio)
        assertTrue(snapshot.hasVideo)

        val blankSnapshot = computeShotMediaExistence(
            keyframeLocalPath = "   ",
            localAudioPath = "",
            localVideoPath = "",
            fileExists = { true }
        )
        assertFalse(blankSnapshot.hasKeyframe)
        assertFalse(blankSnapshot.hasAudio)
        assertFalse(blankSnapshot.hasVideo)
    }

    private fun sampleShot(
        id: String,
        status: ShotStatus = ShotStatus.DRAFT,
        localVideoPath: String = "",
        localAudioPath: String = ""
    ): StoryboardShot = StoryboardShot(
        id = id,
        episodeId = "ep_1",
        projectId = "proj_1",
        shotIndex = 1,
        visualPrompt = "cinematic test shot",
        dialogue = "hello",
        status = status,
        localVideoPath = localVideoPath,
        localAudioPath = localAudioPath
    )
}
