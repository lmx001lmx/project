package com.huangguo.drama.ui.workbench

import com.huangguo.drama.domain.model.ShotStatus
import com.huangguo.drama.domain.model.StoryboardShot
import kotlinx.coroutines.Job
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class Wave12StudioUiWiringAndStateTest {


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
