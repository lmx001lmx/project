package com.huangguo.drama.ui.workbench

import androidx.lifecycle.SavedStateHandle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Wave10StudioSessionAndUiTest {

    @Test
    fun defaultStateMatchesStudioDefaults() {
        val vm = StudioSessionViewModel(SavedStateHandle())

        assertEquals(StudioSessionViewModel.DEFAULT_TAB, vm.selectedTab.value)
        assertNull(vm.selectedEpisodeId.value)
        assertEquals(StudioSessionViewModel.DEFAULT_SHOT_STATUS_FILTER, vm.shotStatusFilter.value)
        assertFalse(vm.wave8MultiSelectMode.value)
        assertTrue(vm.selectedShotIds.value.isEmpty())
        assertNull(vm.pendingHighlightShotId.value)
        assertEquals(StudioSessionViewModel.DEFAULT_PUBLISH_PLATFORM, vm.selectedPublishPlatform.value)
    }

    @Test
    fun allSessionFieldsSurviveViewModelRecreationWithSameSavedStateHandle() {
        val handle = SavedStateHandle()
        val first = StudioSessionViewModel(handle)

        first.selectTab(2)
        first.selectEpisode("ep_03")
        first.setShotStatusFilter("FAILED")
        first.enterMultiSelect("shot_1")
        first.toggleShotSelection("shot_2")
        first.setPendingHighlightShot("shot_9")
        first.setPublishPlatform("DOUYIN_1080P")

        // Verify SavedStateHandle stores selectedShotIds as ArrayList<String>
        val persistedList = handle.get<ArrayList<String>>(StudioSessionViewModel.KEY_SELECTED_SHOT_IDS)
        assertEquals(arrayListOf("shot_1", "shot_2"), persistedList)

        // Recreate ViewModel with the same SavedStateHandle (simulating process death / config change)
        val restored = StudioSessionViewModel(handle)

        assertEquals(2, restored.selectedTab.value)
        assertEquals("ep_03", restored.selectedEpisodeId.value)
        assertEquals("FAILED", restored.shotStatusFilter.value)
        assertTrue(restored.wave8MultiSelectMode.value)
        assertEquals(setOf("shot_1", "shot_2"), restored.selectedShotIds.value)
        assertEquals("shot_9", restored.pendingHighlightShotId.value)
        assertEquals("DOUYIN_1080P", restored.selectedPublishPlatform.value)
    }

    @Test
    fun multiSelectEnterToggleSelectAllAndExitLifecycle() {
        val handle = SavedStateHandle()
        val vm = StudioSessionViewModel(handle)

        // Enter without initial shot
        vm.enterMultiSelect()
        assertTrue(vm.wave8MultiSelectMode.value)
        assertTrue(vm.selectedShotIds.value.isEmpty())

        // Toggle add & remove, ignoring blank IDs
        vm.toggleShotSelection("  ")
        assertTrue(vm.selectedShotIds.value.isEmpty())

        vm.toggleShotSelection("shot_a")
        vm.toggleShotSelection("shot_b")
        assertEquals(setOf("shot_a", "shot_b"), vm.selectedShotIds.value)

        vm.toggleShotSelection("shot_a")
        assertEquals(setOf("shot_b"), vm.selectedShotIds.value)

        // Select all deduplicates and strips blanks
        vm.selectAllShots(listOf("shot_1", "shot_2", "shot_2", "", "  shot_3  "))
        assertTrue(vm.wave8MultiSelectMode.value)
        assertEquals(setOf("shot_1", "shot_2", "shot_3"), vm.selectedShotIds.value)

        // Exit clears mode and selection in both StateFlow and SavedStateHandle
        vm.exitMultiSelect()
        assertFalse(vm.wave8MultiSelectMode.value)
        assertTrue(vm.selectedShotIds.value.isEmpty())
        assertEquals(
            arrayListOf<String>(),
            handle.get<ArrayList<String>>(StudioSessionViewModel.KEY_SELECTED_SHOT_IDS)
        )
    }

    @Test
    fun toggleAndSelectAllAutoEnterMultiSelectMode() {
        val vm = StudioSessionViewModel(SavedStateHandle())

        vm.toggleShotSelection("shot_x")
        assertTrue(vm.wave8MultiSelectMode.value)
        assertEquals(setOf("shot_x"), vm.selectedShotIds.value)

        vm.exitMultiSelect()
        assertFalse(vm.wave8MultiSelectMode.value)

        vm.selectAllShots(listOf("shot_y", "shot_z"))
        assertTrue(vm.wave8MultiSelectMode.value)
        assertEquals(setOf("shot_y", "shot_z"), vm.selectedShotIds.value)
    }

    @Test
    fun switchingEpisodeClearsMultiSelectWhileSameEpisodePreservesIt() {
        val vm = StudioSessionViewModel(SavedStateHandle())

        vm.selectEpisode("ep_1")
        vm.enterMultiSelect("shot_1")
        assertTrue(vm.wave8MultiSelectMode.value)
        assertEquals(setOf("shot_1"), vm.selectedShotIds.value)

        // Selecting the same episode keeps selection intact
        vm.selectEpisode("ep_1")
        assertTrue(vm.wave8MultiSelectMode.value)
        assertEquals(setOf("shot_1"), vm.selectedShotIds.value)

        // Switching to a different episode clears selection
        vm.selectEpisode("ep_2")
        assertEquals("ep_2", vm.selectedEpisodeId.value)
        assertFalse(vm.wave8MultiSelectMode.value)
        assertTrue(vm.selectedShotIds.value.isEmpty())
    }

    @Test
    fun pendingHighlightShotIsConsumedOnceAndCleared() {
        val handle = SavedStateHandle()
        val vm = StudioSessionViewModel(handle)

        assertNull(vm.consumePendingHighlightShot())

        vm.setPendingHighlightShot("  shot_42  ")
        assertEquals("shot_42", vm.pendingHighlightShotId.value)

        val consumed = vm.consumePendingHighlightShot()
        assertEquals("shot_42", consumed)
        assertNull(vm.pendingHighlightShotId.value)
        assertNull(vm.consumePendingHighlightShot())

        // Blank values normalize to null
        vm.setPendingHighlightShot("   ")
        assertNull(vm.pendingHighlightShotId.value)

        // Recreated VM also sees cleared highlight
        val restored = StudioSessionViewModel(handle)
        assertNull(restored.pendingHighlightShotId.value)
    }

    @Test
    fun normalizationGuardsNegativeTabAndBlankFilterOrPlatform() {
        val vm = StudioSessionViewModel(SavedStateHandle())

        vm.selectTab(-3)
        assertEquals(0, vm.selectedTab.value)

        vm.setShotStatusFilter("   ")
        assertEquals(StudioSessionViewModel.DEFAULT_SHOT_STATUS_FILTER, vm.shotStatusFilter.value)

        vm.setPublishPlatform("   ")
        assertEquals(StudioSessionViewModel.DEFAULT_PUBLISH_PLATFORM, vm.selectedPublishPlatform.value)
    }
}
