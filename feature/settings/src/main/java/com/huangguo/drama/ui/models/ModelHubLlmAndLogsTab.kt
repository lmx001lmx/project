package com.huangguo.drama.ui.models

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.huangguo.drama.data.ActualCostLedgerSummary
import com.huangguo.drama.data.DramaRepository
import com.huangguo.drama.data.ModelCallStats
import com.huangguo.drama.data.StorageUsageReport
import com.huangguo.drama.data.local.WatchHistoryEntity
import com.huangguo.drama.domain.model.LipSyncModelConfig
import com.huangguo.drama.domain.model.LlmModelConfig
import com.huangguo.drama.domain.model.TaskLogEntry
import com.huangguo.drama.domain.model.TheaterDramaItem
import com.huangguo.drama.domain.model.TtsModelConfig
import com.huangguo.drama.work.BackgroundWorkPolicy
import java.io.File
import java.text.SimpleDateFormat
import java.util.Locale

@Composable
internal fun LlmAndLogsTab(
    llmConfig: LlmModelConfig,
    ttsConfig: TtsModelConfig,
    lipSyncConfig: LipSyncModelConfig,
    taskLogs: List<TaskLogEntry>,
    followedDramas: List<TheaterDramaItem>,
    allDramas: List<TheaterDramaItem>,
    watchHistory: List<WatchHistoryEntity>,
    onPlayDrama: ((TheaterDramaItem) -> Unit)? = null,
    onResumeDrama: ((TheaterDramaItem, Int) -> Unit)? = null,
    onSaveLlm: (LlmModelConfig) -> Unit,
    onSaveTts: (TtsModelConfig) -> Unit,
    onSaveLipSync: (LipSyncModelConfig) -> Unit,
    onNotice: (String) -> Unit,
    onClearLogs: () -> Unit,
    onProbeLlmConnectivity: (suspend (LlmModelConfig) -> Result<String>)? = null,
    onClearModelLogs: (suspend () -> Int)? = null,
    onProbeTtsConnectivity: (suspend (TtsModelConfig) -> Result<String>)? = null,
    onInspectStorageUsage: (suspend () -> StorageUsageReport)? = null,
    onCleanupOrphanedTempFiles: (suspend () -> Result<Long>)? = null,
    lastCrashLog: String = "",
    onClearCrashLog: (() -> Unit)? = null,
    onProbeLipSyncConnectivity: (suspend (LipSyncModelConfig) -> Result<String>)? = null,
    modelCallStats: ModelCallStats? = null,
    backgroundWorkPolicy: BackgroundWorkPolicy = BackgroundWorkPolicy.SAFE_DEFAULT,
    onSaveBackgroundWorkPolicy: (suspend (BackgroundWorkPolicy) -> Unit)? = null,
    ledgerSummary: ActualCostLedgerSummary? = null,
    ledgerRepository: DramaRepository? = null,
    onRefreshLedger: (suspend () -> ActualCostLedgerSummary)? = null,
    onExportLedgerCsv: (suspend () -> Result<File>)? = null,
    onClearLedger: (suspend () -> Int)? = null
) {
    val dramaMap = remember(allDramas) { allDramas.associateBy { it.id } }
    val validHistory = remember(watchHistory, dramaMap) { watchHistory.filter { it.dramaId in dramaMap } }
    val hasLegacyHistory = followedDramas.isNotEmpty() || validHistory.isNotEmpty()
    val fmt = remember { SimpleDateFormat("HH:mm:ss", Locale.getDefault()) }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item(key = "llm_provider_card") {
            LlmProviderConfigCard(
                llmConfig = llmConfig,
                onSaveLlm = onSaveLlm,
                onNotice = onNotice,
                onProbeLlmConnectivity = onProbeLlmConnectivity
            )
        }

        item(key = "tts_provider_card") {
            TtsProviderConfigCard(
                ttsConfig = ttsConfig,
                onSaveTts = onSaveTts,
                onNotice = onNotice,
                onProbeTtsConnectivity = onProbeTtsConnectivity
            )
        }

        item(key = "lipsync_provider_card") {
            LipSyncProviderConfigCard(
                lipSyncConfig = lipSyncConfig,
                onSaveLipSync = onSaveLipSync,
                onNotice = onNotice,
                onProbeLipSyncConnectivity = onProbeLipSyncConnectivity
            )
        }

        if (modelCallStats != null) {
            item(key = "api_call_stats_dashboard") {
                ApiCallStatsDashboardCard(modelCallStats = modelCallStats)
            }
        }

        item(key = "actual_cost_ledger_card") {
            ActualCostLedgerCard(
                repository = ledgerRepository,
                summary = ledgerSummary,
                onRefresh = onRefreshLedger,
                onExportCsv = onExportLedgerCsv,
                onClear = onClearLedger,
                onNotice = onNotice
            )
        }

        item(key = "background_policy_card") {
            BackgroundWorkPolicyCard(
                policy = backgroundWorkPolicy,
                onSave = onSaveBackgroundWorkPolicy,
                onNotice = onNotice
            )
        }

        item(key = "task_logs_header") {
            TaskLogsHeaderRow(
                logCount = taskLogs.size,
                onClearLogs = onClearLogs,
                onClearModelLogs = onClearModelLogs,
                onNotice = onNotice
            )
        }

        items(taskLogs, key = { it.id }) { log ->
            TaskLogItemCard(log = log, timeFormat = fmt)
        }

        if (hasLegacyHistory) {
            item(key = "collapsed_legacy_history") {
                LegacyWatchHistoryArchiveCard(
                    followedDramas = followedDramas,
                    validHistory = validHistory,
                    dramaMap = dramaMap,
                    onPlayDrama = onPlayDrama,
                    onResumeDrama = onResumeDrama
                )
            }
        }

        item(key = "local_storage_management_card") {
            LocalStorageManagementCard(
                onInspectStorageUsage = onInspectStorageUsage,
                onCleanupOrphanedTempFiles = onCleanupOrphanedTempFiles,
                onNotice = onNotice
            )
        }

        item(key = "crash_log_diagnostics_card") {
            CrashLogDiagnosticsCard(
                lastCrashLog = lastCrashLog,
                onClearCrashLog = onClearCrashLog,
                onNotice = onNotice
            )
        }
    }
}
