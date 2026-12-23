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
import androidx.compose.ui.unit.sp
import com.huangguo.drama.data.ActualCostLedgerSummary
import com.huangguo.drama.data.DramaRepository
import com.huangguo.drama.data.ModelCallStats
import com.huangguo.drama.domain.model.LlmModelConfig
import com.huangguo.drama.domain.model.TaskLogEntry
import com.huangguo.drama.ui.theme.HuangguoColors
import java.io.File
import java.text.SimpleDateFormat
import java.util.Locale

@Composable
internal fun LlmAndLogsTab(
    draftMemory: ModelHubDraftMemory,
    llmConfig: LlmModelConfig,
    taskLogs: List<TaskLogEntry>,
    onSaveLlm: (LlmModelConfig) -> Unit,
    onNotice: (String) -> Unit,
    onClearLogs: () -> Unit,
    onProbeLlmConnectivity: (suspend (LlmModelConfig) -> Result<String>)? = null,
    onClearModelLogs: (suspend () -> Int)? = null,
    lastCrashLog: String = "",
    onClearCrashLog: (() -> Unit)? = null,
    modelCallStats: ModelCallStats? = null,
    ledgerSummary: ActualCostLedgerSummary? = null,
    ledgerRepository: DramaRepository? = null,
    onRefreshLedger: (suspend () -> ActualCostLedgerSummary)? = null,
    onExportLedgerCsv: (suspend () -> Result<File>)? = null,
    onClearLedger: (suspend () -> Int)? = null,
    modelSettingsManagedElsewhere: Boolean = false,
    onOpenModelRoles: (() -> Unit)? = null
) {
    val fmt = remember { SimpleDateFormat("HH:mm:ss", Locale.getDefault()) }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        if (modelSettingsManagedElsewhere && onOpenModelRoles != null) {
            item(key = "shared_director_model_card") {
                Wave8StudioCard {
                    androidx.compose.material3.Text(
                        text = "AI 对话与工作台文本生成共用总导演模型。请在统一的导演与模型分工中更换模型或密钥；项目资源按同一项目实时同步。",
                        color = HuangguoColors.TextSecondary,
                        fontSize = 12.sp
                    )
                    androidx.compose.material3.TextButton(onClick = onOpenModelRoles) {
                        androidx.compose.material3.Text("打开导演与模型分工")
                    }
                }
            }
        } else {
            item(key = "llm_provider_card") {
                LlmProviderConfigCard(
                    draftMemory = draftMemory,
                    llmConfig = llmConfig,
                    onSaveLlm = onSaveLlm,
                    onNotice = onNotice,
                    onProbeLlmConnectivity = onProbeLlmConnectivity
                )
            }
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

        item(key = "crash_log_diagnostics_card") {
            CrashLogDiagnosticsCard(
                lastCrashLog = lastCrashLog,
                onClearCrashLog = onClearCrashLog,
                onNotice = onNotice
            )
        }
    }
}
