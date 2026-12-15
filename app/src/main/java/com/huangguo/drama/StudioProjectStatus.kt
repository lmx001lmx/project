package com.huangguo.drama

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.huangguo.drama.data.DramaRepository
import com.huangguo.drama.data.ProjectGlossaryConfig
import com.huangguo.drama.data.ProjectModelRoutingConfig
import com.huangguo.drama.data.UnusedProjectAssets
import com.huangguo.drama.data.remote.PreflightCheckItem
import com.huangguo.drama.domain.ProductionCostEstimate
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.ImageModelConfig
import com.huangguo.drama.domain.model.LipSyncModelConfig
import com.huangguo.drama.domain.model.LlmModelConfig
import com.huangguo.drama.domain.model.SceneAsset
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.domain.model.TtsModelConfig
import com.huangguo.drama.domain.model.VideoModelConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal class StudioProjectStatus {
    var bookRemainingCost by mutableStateOf<ProductionCostEstimate?>(null)
    var projectActualCostCny by mutableStateOf<Double?>(null)
    var longFormReadinessItems by mutableStateOf<List<PreflightCheckItem>>(emptyList())
    var lockedShotIds by mutableStateOf<Set<String>>(emptySet())
    var availableDiskSpaceBytes by mutableLongStateOf(-1L)
    var characterAppearanceIndex by mutableStateOf<Map<String, Pair<List<Int>, Int>>>(emptyMap())
    var unusedProjectAssets by mutableStateOf<UnusedProjectAssets?>(null)
    var projectGlossary by mutableStateOf<ProjectGlossaryConfig?>(null)
}

@Composable
internal fun rememberStudioProjectStatus(
    projectId: String,
    repository: DramaRepository,
    project: DramaProject?,
    eps: List<Episode>,
    shots: List<StoryboardShot>,
    chars: List<CharacterAsset>,
    scenes: List<SceneAsset>,
    wave8ProjectRouting: ProjectModelRoutingConfig,
    videoConfigs: List<VideoModelConfig>,
    studioImageConfig: ImageModelConfig,
    studioLlmConfig: LlmModelConfig,
    autoLipSync: Boolean,
    ledgerVersion: Long
): StudioProjectStatus {
    val status = remember(projectId) { StudioProjectStatus() }
    val studioTtsConfig by repository.ttsConfigFlow.collectAsState(initial = TtsModelConfig())
    val studioLipSyncConfig by repository.lipSyncConfigFlow.collectAsState(initial = LipSyncModelConfig())
    LaunchedEffect(projectId, ledgerVersion) {
        if (projectId.isNotBlank()) {
            status.projectActualCostCny = runCatchingCancellable {
                withContext(Dispatchers.IO) { repository.getProjectActualCostCny(projectId) }
            }.getOrNull()
        }
    }
    LaunchedEffect(projectId, shots) {
        if (projectId.isNotBlank()) {
            status.lockedShotIds = runCatchingCancellable {
                withContext(Dispatchers.IO) { repository.getLockedShotIds() }
            }.getOrDefault(status.lockedShotIds)
        }
    }
    LaunchedEffect(projectId, project, eps, shots, chars, scenes, wave8ProjectRouting, videoConfigs,
        studioImageConfig, studioTtsConfig, studioLipSyncConfig, studioLlmConfig, autoLipSync, status.lockedShotIds) {
        if (projectId.isNotBlank()) {
            kotlinx.coroutines.delay(150) // Coalesce the progress updates of a running batch.
            status.bookRemainingCost = runCatchingCancellable {
                withContext(Dispatchers.IO) { repository.estimateBookRemainingCost(projectId, enableAutoLipSync = autoLipSync) }
            }.getOrNull()
            status.longFormReadinessItems = runCatchingCancellable {
                withContext(Dispatchers.IO) { repository.checkProjectLongFormReadiness(projectId) }
            }.getOrElse { emptyList() }
            status.availableDiskSpaceBytes = runCatchingCancellable {
                withContext(Dispatchers.IO) { repository.checkAvailableDiskSpaceBytes() }
            }.getOrDefault(-1L)
            status.characterAppearanceIndex = runCatchingCancellable {
                withContext(Dispatchers.IO) { repository.buildCharacterAppearanceIndex(projectId) }
            }.getOrElse { emptyMap() }
            status.unusedProjectAssets = runCatchingCancellable {
                withContext(Dispatchers.IO) { repository.findUnusedProjectAssets(projectId) }
            }.getOrNull()
            status.projectGlossary = runCatchingCancellable {
                withContext(Dispatchers.IO) { repository.getProjectGlossary(projectId) }
            }.getOrNull()
        }
    }
    return status
}
