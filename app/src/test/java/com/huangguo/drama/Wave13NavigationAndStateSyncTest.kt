package com.huangguo.drama

import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.ui.queue.shouldShowRetryAllFailedButton
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Wave13NavigationAndStateSyncTest {

    private fun sampleEpisodes(vararg ids: String): List<Episode> =
        ids.mapIndexed { index, id ->
            Episode(
                id = id,
                projectId = "proj_wave13",
                episodeNumber = index + 1,
                title = "第${index + 1}集",
                synopsis = "剧情梗概 ${index + 1}"
            )
        }

    @Test
    fun resolveActiveEpisodeIdForUndo_keepsValidMemberAndTrimsWhitespace() {
        val episodes = sampleEpisodes("ep_1", "ep_2", "ep_3")
        assertEquals("ep_2", resolveActiveEpisodeIdForUndo("ep_2", episodes))
        assertEquals("ep_3", resolveActiveEpisodeIdForUndo("  ep_3  ", episodes))
    }

    @Test
    fun resolveActiveEpisodeIdForUndo_fallsBackToFirstWhenDeletedOrMerged() {
        val afterDeletion = sampleEpisodes("ep_1", "ep_3")
        assertEquals("ep_1", resolveActiveEpisodeIdForUndo("ep_2", afterDeletion))

        val afterMerge = sampleEpisodes("ep_1")
        assertEquals("ep_1", resolveActiveEpisodeIdForUndo("ep_2", afterMerge))
    }

    @Test
    fun resolveActiveEpisodeIdForUndo_returnsEmptyWhenAllEpisodesRemoved() {
        assertEquals("", resolveActiveEpisodeIdForUndo("ep_2", emptyList()))
        assertEquals("", resolveActiveEpisodeIdForUndo("   ", emptyList()))
    }

    @Test
    fun resolveActiveEpisodeIdForUndo_fallsBackToFirstWhenActiveIdBlank() {
        val episodes = sampleEpisodes("ep_10", "ep_20")
        assertEquals("ep_10", resolveActiveEpisodeIdForUndo("", episodes))
        assertEquals("ep_10", resolveActiveEpisodeIdForUndo("   ", episodes))
    }

    @Test
    fun shouldShowRetryAllFailedButton_requiresFailuresAndCallback() {
        // No failures: hidden even when callback is wired (prevents dead/useless retry button)
        assertFalse(
            shouldShowRetryAllFailedButton(
                failedTaskCount = 0,
                failedLogCount = 0,
                hasRetryAllCallback = true
            )
        )
        assertFalse(
            shouldShowRetryAllFailedButton(
                failedTaskCount = 0,
                failedLogCount = 0,
                hasRetryAllCallback = false
            )
        )

        // Failures present without callback: hidden
        assertFalse(
            shouldShowRetryAllFailedButton(
                failedTaskCount = 2,
                failedLogCount = 0,
                hasRetryAllCallback = false
            )
        )
        assertFalse(
            shouldShowRetryAllFailedButton(
                failedTaskCount = 0,
                failedLogCount = 3,
                hasRetryAllCallback = false
            )
        )

        // Failures present with callback: shown
        assertTrue(
            shouldShowRetryAllFailedButton(
                failedTaskCount = 1,
                failedLogCount = 0,
                hasRetryAllCallback = true
            )
        )
        // Historical failure logs without any FAILED task are not replayable: no retry-all button
        assertFalse(
            shouldShowRetryAllFailedButton(
                failedTaskCount = 0,
                failedLogCount = 1,
                hasRetryAllCallback = true
            )
        )
        assertTrue(
            shouldShowRetryAllFailedButton(
                failedTaskCount = 2,
                failedLogCount = 4,
                hasRetryAllCallback = true
            )
        )
    }
}
