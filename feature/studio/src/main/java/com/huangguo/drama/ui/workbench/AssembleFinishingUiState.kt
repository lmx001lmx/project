package com.huangguo.drama.ui.workbench

import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.media.BgmMoodPreset
import com.huangguo.drama.media.CoverAspectPreset
import com.huangguo.drama.media.ExportQualityPreset
import com.huangguo.drama.media.FilmColorGrade
import com.huangguo.drama.media.ReframeMode
import com.huangguo.drama.media.SubtitleBurnInConfig
import com.huangguo.drama.media.TransitionDurationPreset
import com.huangguo.drama.media.WatermarkCorner

data class AssembleFinishingUiState(
    val burnSubtitles: Boolean = true,
    val enableSuspenseEndCard: Boolean = false,
    val enableChapterTitleCard: Boolean = true,
    val selectedColorGrade: FilmColorGrade = FilmColorGrade.NATURAL,
    val selectedQualityPreset: ExportQualityPreset = ExportQualityPreset.CINEMA_1080P,
    val selectedReframeMode: ReframeMode = ReframeMode.CENTER_CROP,
    val watermarkText: String = "",
    val reuseCachedIfUnchanged: Boolean = true,
    val showImportSrtPanel: Boolean = false,
    val importSrtDraft: String = "",
    val showCustomCoverPanel: Boolean = false,
    val showBatchArchiveDialog: Boolean = false,
    val customCoverTitle: String = "",
    val customCoverSubtitle: String = "",
    val customCoverBadge: String = "影视级合集",
    val selectedBgmPreset: BgmMoodPreset? = null,
    val bgmVolume: Float = 0.30f,
    val showFinishingControls: Boolean = false,
    val subtitleBurnInConfig: SubtitleBurnInConfig = SubtitleBurnInConfig(),
    val selectedTransitionPreset: TransitionDurationPreset = TransitionDurationPreset.STANDARD,
    val episodeDefaultTransition: String = "cut",
    val watermarkCorner: WatermarkCorner = WatermarkCorner.BOTTOM_RIGHT,
    val selectedCoverAspect: CoverAspectPreset = CoverAspectPreset.LANDSCAPE_16_9,
    val watermarkOpacity: Float = 0.65f
) {
    fun toPersistableList(): List<Any?> = listOf(
        burnSubtitles,
        enableSuspenseEndCard,
        enableChapterTitleCard,
        selectedColorGrade.name,
        selectedQualityPreset.name,
        selectedReframeMode.name,
        watermarkText,
        reuseCachedIfUnchanged,
        showImportSrtPanel,
        importSrtDraft,
        showCustomCoverPanel,
        showBatchArchiveDialog,
        customCoverTitle,
        customCoverSubtitle,
        customCoverBadge,
        selectedBgmPreset?.name.orEmpty(),
        bgmVolume,
        showFinishingControls,
        subtitleBurnInConfig.fontScale,
        subtitleBurnInConfig.strokeWidthScale,
        subtitleBurnInConfig.respectVerticalSafeArea,
        subtitleBurnInConfig.showSpeakerBadge,
        subtitleBurnInConfig.verticalOffsetNdc,
        selectedTransitionPreset.name,
        episodeDefaultTransition,
        watermarkCorner.name,
        selectedCoverAspect.name,
        watermarkOpacity
    )

    companion object {
        fun defaultFor(
            projectTitle: String,
            projectAspectRatio: String,
            episodeCount: Int,
            episodeBurnSubtitles: Boolean = true
        ): AssembleFinishingUiState = AssembleFinishingUiState(
            burnSubtitles = episodeBurnSubtitles,
            customCoverTitle = projectTitle,
            customCoverSubtitle = "共 ${episodeCount} 章完整合集",
            selectedCoverAspect = CoverAspectPreset.fromRatio(projectAspectRatio)
        )

        fun fromPersistableList(saved: List<Any?>): AssembleFinishingUiState {
            if (saved.size < 27) return AssembleFinishingUiState()
            val colorGradeName = saved[3] as? String
            val qualityName = saved[4] as? String
            val reframeName = saved[5] as? String
            val bgmPresetName = (saved[15] as? String).orEmpty()
            val transitionPresetName = saved[23] as? String
            val watermarkCornerName = saved[25] as? String
            val coverAspectName = saved[26] as? String
            return AssembleFinishingUiState(
                burnSubtitles = saved[0] as? Boolean ?: true,
                enableSuspenseEndCard = saved[1] as? Boolean ?: false,
                enableChapterTitleCard = saved[2] as? Boolean ?: true,
                selectedColorGrade = FilmColorGrade.entries.firstOrNull { it.name == colorGradeName } ?: FilmColorGrade.NATURAL,
                selectedQualityPreset = ExportQualityPreset.entries.firstOrNull { it.name == qualityName } ?: ExportQualityPreset.CINEMA_1080P,
                selectedReframeMode = ReframeMode.entries.firstOrNull { it.name == reframeName } ?: ReframeMode.CENTER_CROP,
                watermarkText = saved[6] as? String ?: "",
                reuseCachedIfUnchanged = saved[7] as? Boolean ?: true,
                showImportSrtPanel = saved[8] as? Boolean ?: false,
                importSrtDraft = saved[9] as? String ?: "",
                showCustomCoverPanel = saved[10] as? Boolean ?: false,
                showBatchArchiveDialog = saved[11] as? Boolean ?: false,
                customCoverTitle = saved[12] as? String ?: "",
                customCoverSubtitle = saved[13] as? String ?: "",
                customCoverBadge = saved[14] as? String ?: "影视级合集",
                selectedBgmPreset = BgmMoodPreset.entries.firstOrNull { it.name == bgmPresetName },
                bgmVolume = (saved[16] as? Float ?: 0.30f).coerceIn(0f, 1f),
                showFinishingControls = saved[17] as? Boolean ?: false,
                subtitleBurnInConfig = SubtitleBurnInConfig(
                    fontScale = saved[18] as? Float ?: 1.0f,
                    strokeWidthScale = saved[19] as? Float ?: 1.0f,
                    respectVerticalSafeArea = saved[20] as? Boolean ?: true,
                    showSpeakerBadge = saved[21] as? Boolean ?: true,
                    verticalOffsetNdc = saved[22] as? Float ?: 0f
                ).normalized(),
                selectedTransitionPreset = TransitionDurationPreset.entries.firstOrNull { it.name == transitionPresetName } ?: TransitionDurationPreset.STANDARD,
                episodeDefaultTransition = saved[24] as? String ?: "cut",
                watermarkCorner = WatermarkCorner.entries.firstOrNull { it.name == watermarkCornerName } ?: WatermarkCorner.BOTTOM_RIGHT,
                watermarkOpacity = (saved.getOrNull(27) as? Float)?.takeIf { it.isFinite() }?.coerceIn(0.1f, 1f) ?: 0.65f,
                selectedCoverAspect = CoverAspectPreset.entries.firstOrNull { it.name == coverAspectName } ?: CoverAspectPreset.LANDSCAPE_16_9
            )
        }
    }
}

internal val AssembleFinishingUiStateSaver: Saver<AssembleFinishingUiState, Any> = listSaver(
    save = { it.toPersistableList() },
    restore = { AssembleFinishingUiState.fromPersistableList(it) }
)

// Only refresh defaults while the user has not overridden them for this episode.
@Composable
internal fun rememberAssembleFinishingState(
    project: DramaProject,
    selectedEpisodeId: String,
    episodes: List<Episode>
): MutableState<AssembleFinishingUiState> {
    val currentSelectedEpisode = episodes.firstOrNull { it.id == selectedEpisodeId }
    val finishingState = rememberSaveable(
        project.id,
        selectedEpisodeId,
        stateSaver = AssembleFinishingUiStateSaver
    ) {
        mutableStateOf(
            AssembleFinishingUiState.defaultFor(
                projectTitle = project.title,
                projectAspectRatio = project.aspectRatio,
                episodeCount = episodes.size,
                episodeBurnSubtitles = currentSelectedEpisode?.burnSubtitles ?: true
            )
        )
    }
    var syncedDefaultCoverSubtitle by remember(project.id, selectedEpisodeId) {
        mutableStateOf("共 ${episodes.size} 章完整合集")
    }
    var syncedEpisodeBurnSubtitles by remember(project.id, selectedEpisodeId) {
        mutableStateOf(currentSelectedEpisode?.burnSubtitles)
    }
    LaunchedEffect(project.id, selectedEpisodeId, episodes.size, currentSelectedEpisode?.burnSubtitles) {
        val targetSubtitle = "共 ${episodes.size} 章完整合集"
        val currentState = finishingState.value
        var updated = currentState
        if (episodes.isNotEmpty() &&
            (currentState.customCoverSubtitle == syncedDefaultCoverSubtitle ||
                currentState.customCoverSubtitle == "共 0 章完整合集" ||
                currentState.customCoverSubtitle.isBlank()) &&
            currentState.customCoverSubtitle != targetSubtitle
        ) {
            updated = updated.copy(customCoverSubtitle = targetSubtitle)
        }
        if (episodes.isNotEmpty()) {
            syncedDefaultCoverSubtitle = targetSubtitle
        }
        val epBurn = currentSelectedEpisode?.burnSubtitles
        if (epBurn != null) {
            val prevSynced = syncedEpisodeBurnSubtitles
            val isUneditedBurn = (prevSynced == null && currentState.burnSubtitles) ||
                (prevSynced != null && currentState.burnSubtitles == prevSynced)
            if (isUneditedBurn && currentState.burnSubtitles != epBurn) {
                updated = updated.copy(burnSubtitles = epBurn)
            }
            syncedEpisodeBurnSubtitles = epBurn
        }
        if (updated != currentState) {
            finishingState.value = updated
        }
    }
    return finishingState
}
