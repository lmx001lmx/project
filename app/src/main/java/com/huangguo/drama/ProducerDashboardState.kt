package com.huangguo.drama

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.huangguo.drama.data.DramaRepository
import com.huangguo.drama.data.buildProjectProducerDashboard
import com.huangguo.drama.domain.ProjectProducerDashboardReport
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.ui.workbench.ProjectProducerDashboardSheet
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal class ProducerDashboardState {
    var visible by mutableStateOf(false)
    var report by mutableStateOf<ProjectProducerDashboardReport?>(null)
    var loading by mutableStateOf(false)
    var error by mutableStateOf<String?>(null)
    var refreshTick by mutableIntStateOf(0)
    var jumpTarget by mutableStateOf<Triple<Int, String?, String?>?>(null)
}

@Composable
internal fun rememberProducerDashboardState(
    projectId: String,
    repository: DramaRepository,
    eps: List<Episode>,
    shots: List<StoryboardShot>,
    chars: List<CharacterAsset>,
    ledgerVersion: Long
): ProducerDashboardState {
    val dashboard = remember(projectId) { ProducerDashboardState() }
    LaunchedEffect(projectId, dashboard.visible, dashboard.refreshTick, eps, shots, chars, ledgerVersion) {
        if (dashboard.visible && projectId.isNotBlank()) {
            dashboard.loading = true
            dashboard.error = null
            try {
                dashboard.report = withContext(Dispatchers.IO) {
                    repository.buildProjectProducerDashboard(projectId)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                dashboard.error = e.message ?: "加载制片人总览失败"
            } finally {
                dashboard.loading = false
            }
        }
    }
    return dashboard
}

@Composable
internal fun ProducerDashboardDialog(dashboard: ProducerDashboardState) {
    if (dashboard.visible) {
        ProjectProducerDashboardSheet(
            report = dashboard.report,
            isLoading = dashboard.loading,
            errorMessage = dashboard.error,
            onRefresh = { dashboard.refreshTick++ },
            onDismiss = { dashboard.visible = false },
            onJumpToTarget = { targetTab, episodeId, shotId ->
                dashboard.visible = false
                // 跳转由界面的 jumpToStudioTarget 统一处理并回写选择，这里不再直接改写。
                dashboard.jumpTarget = Triple(targetTab, episodeId, shotId)
            }
        )
    }
}
