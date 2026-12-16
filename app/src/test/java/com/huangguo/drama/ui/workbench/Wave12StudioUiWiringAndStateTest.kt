package com.huangguo.drama.ui.workbench

import com.huangguo.drama.domain.model.ShotStatus
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.media.ExportQualityPreset
import com.huangguo.drama.media.ReframeMode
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
    fun assembleFinishingUiStateHandlesInvalidOrTruncatedSavedDataGracefully() {
        val fromEmpty = AssembleFinishingUiState.fromPersistableList(emptyList())
        assertEquals(AssembleFinishingUiState(), fromEmpty)

        val mutated = AssembleFinishingUiState().toPersistableList().toMutableList()
        mutated[3] = "UNKNOWN_GRADE"
        mutated[15] = "UNKNOWN_BGM"
        mutated[16] = 2.5f
        mutated[18] = 99.0f
        val restored = AssembleFinishingUiState.fromPersistableList(mutated)

        assertNull(restored.selectedBgmPreset)
        assertEquals(1.0f, restored.bgmVolume, 0.0001f)
        assertEquals(1.35f, restored.subtitleBurnInConfig.fontScale, 0.0001f)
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

}
