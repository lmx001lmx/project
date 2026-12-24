package com.huangguo.drama.ui.models

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.huangguo.drama.data.ActualCostLedgerSummary
import com.huangguo.drama.data.DramaRepository
import com.huangguo.drama.data.ModelCallStats
import com.huangguo.drama.data.OrphanedStorageReport
import com.huangguo.drama.data.StorageUsageReport
import com.huangguo.drama.data.remote.PreflightReport
import com.huangguo.drama.data.remote.ProductionPreflightChecker
import com.huangguo.drama.data.remote.ProviderHealthStatus
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.ImageHostConfig
import com.huangguo.drama.domain.model.ImageModelConfig
import com.huangguo.drama.domain.model.ImageProviderType
import com.huangguo.drama.domain.model.LlmModelConfig
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.domain.model.TaskLogEntry
import com.huangguo.drama.ui.theme.HuangguoColors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.io.File

@Composable
fun ModelHubAndProfileScreen(
    activeDefaultProviderId: String,
    llmConfig: LlmModelConfig,
    taskLogs: List<TaskLogEntry>,
    onSetDefaultProvider: suspend (String) -> Unit,
    onSaveLlmConfig: suspend (LlmModelConfig) -> Unit,
    onClearLogs: () -> Unit,
    onOpenModelRoles: (() -> Unit)? = null,
    imageConfig: ImageModelConfig = ImageModelConfig(),
    imageHostConfig: ImageHostConfig = ImageHostConfig(),
    onSaveImageConfig: suspend (ImageModelConfig) -> Unit = {},
    onSaveImageHostConfig: suspend (ImageHostConfig) -> Unit = {},
    onProbeLlmConnectivity: (suspend (LlmModelConfig) -> Result<String>)? = null,
    onProbeImageConnectivity: (suspend (ImageModelConfig) -> Result<String>)? = null,
    onClearModelLogs: (suspend () -> Int)? = null,
    onProbeImageHostConnectivity: (suspend (ImageHostConfig) -> Result<String>)? = null,
    onInspectStorageUsage: (suspend () -> StorageUsageReport)? = null,
    lastCrashLog: String = "",
    onClearCrashLog: (() -> Unit)? = null,
    modelCallStats: ModelCallStats? = null,
    onExportSanitizedConfig: (suspend () -> String)? = null,
    onImportConfigJson: (suspend (String) -> Result<Int>)? = null,
    ledgerSummary: ActualCostLedgerSummary? = null,
    ledgerRepository: DramaRepository? = null,
    onRefreshLedger: (suspend () -> ActualCostLedgerSummary)? = null,
    onExportLedgerCsv: (suspend () -> Result<File>)? = null,
    onClearLedger: (suspend () -> Int)? = null,
    providerHealthStatuses: List<ProviderHealthStatus> = emptyList(),
    onResetProviderCircuit: (providerId: String?) -> Unit = {},
    modifier: Modifier = Modifier,
    activeProject: DramaProject? = null,
    activeEpisodes: List<Episode> = emptyList(),
    activeShots: List<StoryboardShot> = emptyList(),
    activeContinuityWarnings: List<String> = emptyList(),
    encryptedBackupState: Wave8EncryptedBackupUiState = Wave8EncryptedBackupUiState(),
    onExportEncryptedConfig: (CharArray) -> Unit = {},
    onImportEncryptedConfig: (CharArray) -> Unit = {},
    storageAndDiagnosticsState: Wave8StorageAndDiagnosticsUiState = Wave8StorageAndDiagnosticsUiState(),
    onScanOrphanedStorage: () -> Unit = {},
    onCleanupOrphanedStorage: (OrphanedStorageReport) -> Unit = {},
    onExportDiagnosticBundle: () -> Unit = {},
    onBack: (() -> Unit)? = null,
    configRecoveryMessage: String? = null,
    onResetCorruptedConfigs: (suspend () -> Unit)? = null,
    backgroundOverlayEnabled: Boolean = false,
    onBackgroundOverlayChanged: ((Boolean) -> Unit)? = null
) {
    val scope = rememberCoroutineScope()
    val draftMemory = remember { ModelHubDraftMemory() }
    var selectedTab by remember { mutableIntStateOf(0) }

    var testNotice by remember { mutableStateOf<String?>(null) }
    val pendingSaves = remember { mutableSetOf<String>() }
    fun save(label: String, write: suspend () -> Unit) {
        if (!pendingSaves.add(label)) return
        testNotice = "正在保存${label}…"
        scope.launch {
            try {
                write()
                testNotice = "${label}已保存"
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Exception) {
                testNotice = "${label}保存失败，仍使用原配置。请检查存储后重试"
            } finally {
                pendingSaves.remove(label)
            }
        }
    }
    val preflightChecker = remember { ProductionPreflightChecker() }
    var preflightReport by remember(activeProject, activeEpisodes, activeShots, activeContinuityWarnings) {
        mutableStateOf<PreflightReport?>(null)
    }
    var isRunningPreflight by remember { mutableStateOf(false) }
    var isPreflightExpanded by remember { mutableStateOf(false) }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(HuangguoColors.ObsidianBg)
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .imePadding()
        ) {
            ModelHubHeader(
                onBack = onBack,
                selectedTab = selectedTab,
                onSelectTab = { selectedTab = it },
                activeDefaultProviderId = activeDefaultProviderId,
                imageConfig = imageConfig,
                imageHostConfig = imageHostConfig,
                llmConfig = llmConfig,
            )

            if (!testNotice.isNullOrBlank()) {
                ModelHubNoticeBar(
                    message = testNotice.orEmpty(),
                    onDismiss = { testNotice = null }
                )
            }

            if (configRecoveryMessage != null && onResetCorruptedConfigs != null) {
                ConfigRecoveryNotice(configRecoveryMessage, onResetCorruptedConfigs)
            }
            ModelHubTabRow(
                selectedTab = selectedTab,
                onSelectTab = { selectedTab = it }
            )

            when (selectedTab) {
                0 -> LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    if (onOpenModelRoles != null) item(key = "model_roles_link") {
                        androidx.compose.material3.TextButton(onClick = onOpenModelRoles) { Text("编辑导演 / 编剧 / 绘图 / 视觉四槽位") }
                    }
                    if (onBackgroundOverlayChanged != null) item(key = "background_overlay_keep_alive") {
                        androidx.compose.material3.Card(modifier = Modifier.fillMaxWidth()) {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(16.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text("后台悬浮窗保活", fontWeight = FontWeight.SemiBold)
                                    Text(
                                        "显示可见悬浮胶囊和常驻通知；点击悬浮窗可返回工作台，通知中的“关闭”可停止。系统仍可能按电池策略结束应用。",
                                        color = HuangguoColors.TextSecondary,
                                        fontSize = 12.sp,
                                        modifier = Modifier.padding(top = 4.dp)
                                    )
                                }
                                androidx.compose.material3.Switch(
                                    checked = backgroundOverlayEnabled,
                                    onCheckedChange = onBackgroundOverlayChanged
                                )
                            }
                        }
                    }
                    item(key = "production_preflight_card") {
                        val target = activeProject?.let { "工作台项目「${it.title}」的项目路由与共享总导演模型" } ?: "工作台共享总导演模型与生图默认配置"
                        Text("体检范围为$target。总导演 / 编剧 / 绘图 / 视觉四槽位在“导演与模型分工”中统一配置。",
                            color = HuangguoColors.TextSecondary, fontSize = 12.sp, modifier = Modifier.padding(bottom = 6.dp))
                        ProductionPreflightCard(
                            report = preflightReport,
                            isRunning = isRunningPreflight,
                            isExpanded = isPreflightExpanded,
                            onToggleExpand = { isPreflightExpanded = !isPreflightExpanded },
                            onRunCheck = {
                                if (!isRunningPreflight) {
                                    scope.launch {
                                        isRunningPreflight = true
                                        preflightReport = null
                                        testNotice = null
                                        try {
                                            preflightReport = runModelHubPreflight(
                                                activeProject = activeProject,
                                                activeEpisodes = activeEpisodes,
                                                activeShots = activeShots,
                                                activeContinuityWarnings = activeContinuityWarnings,
                                                activeDefaultProviderId = activeDefaultProviderId,
                                                imageConfig = imageConfig,
                                                llmConfig = llmConfig,
                                                imageHostConfig = imageHostConfig,
                                                providerHealthStatuses = providerHealthStatuses,
                                                ledgerRepository = ledgerRepository,
                                                preflightChecker = preflightChecker
                                            )
                                            isPreflightExpanded = true
                                        } catch (ce: CancellationException) {
                                            throw ce
                                        } catch (e: Exception) {
                                            testNotice = "全链路体检异常：${e.message ?: "未知错误"}"
                                        } finally {
                                            isRunningPreflight = false
                                        }
                                    }
                                }
                            }
                        )
                    }

                    item(key = "default_image_provider_card") {
                        val matchedProvider = ImageProviderType.entries.firstOrNull { it.id == activeDefaultProviderId }
                        Wave8StudioCard {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "默认生图引擎",
                                    color = HuangguoColors.TextPrimary,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.weight(1f)
                                )
                                Wave8Badge(
                                    text = matchedProvider?.displayName?.substringBefore(" (")
                                        ?: activeDefaultProviderId.ifBlank { "未指定" },
                                    background = HuangguoColors.AccentSoftBg,
                                    contentColor = Wave8AccentBlue
                                )
                            }
                            if (matchedProvider == null && activeDefaultProviderId.isNotBlank()) {
                                Text(
                                    text = "当前已保存自定义引擎 ID：$activeDefaultProviderId，点击下方选项可切换为内置默认引擎。",
                                    color = HuangguoColors.TextSecondary,
                                    fontSize = 11.5.sp
                                )
                            }
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                ImageProviderType.entries.forEach { provider ->
                                    val selected = provider.id == activeDefaultProviderId
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(Wave8ControlShape)
                                            .background(if (selected) HuangguoColors.AccentSoftBg else HuangguoColors.SurfaceDark)
                                            .border(
                                                width = 1.dp,
                                                color = if (selected) Wave8AccentBlue else Wave8CardBorder,
                                                shape = Wave8ControlShape
                                            )
                                            .clickable {
                                                if (!selected) {
                                                    save("默认生图引擎") { onSetDefaultProvider(provider.id) }
                                                }
                                            }
                                            .padding(horizontal = 12.dp, vertical = 10.dp),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = provider.displayName,
                                                color = HuangguoColors.TextPrimary,
                                                fontSize = 12.5.sp,
                                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal
                                            )
                                            Text(
                                                text = provider.id,
                                                color = HuangguoColors.TextMuted,
                                                fontSize = 11.sp
                                            )
                                        }
                                        Text(
                                            text = if (selected) "当前默认" else "设为默认",
                                            color = if (selected) Wave8AccentBlue else HuangguoColors.TextSecondary,
                                            fontSize = 11.5.sp,
                                            fontWeight = FontWeight.Medium,
                                            modifier = Modifier.padding(start = 8.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }

                    item(key = "wave8_circuit_breaker_card") {
                        Wave8CircuitBreakerCard(
                            providerStatuses = providerHealthStatuses,
                            onResetCircuitBreaker = { providerId ->
                                onResetProviderCircuit(providerId)
                                testNotice = "已清除服务请求记录：$providerId"
                            },
                            onResetAllCircuitBreakers = {
                                onResetProviderCircuit(null)
                                testNotice = "已清空全部服务请求记录"
                            }
                        )
                    }

                    item(key = "wave8_encrypted_backup_card") {
                        Wave8EncryptedBackupCard(
                            onExportEncryptedConfig = onExportEncryptedConfig,
                            onImportEncryptedConfig = onImportEncryptedConfig,
                            state = encryptedBackupState,
                            onExportSanitizedConfig = onExportSanitizedConfig,
                            onImportConfigJson = onImportConfigJson,
                            onNotice = { testNotice = it }
                        )
                    }

                    item(key = "wave8_storage_diagnostics_card") {
                        Wave8StorageAndDiagnosticsCard(
                            state = storageAndDiagnosticsState,
                            onScanOrphanedStorage = onScanOrphanedStorage,
                            onCleanupOrphanedStorage = onCleanupOrphanedStorage,
                            onExportDiagnosticBundle = onExportDiagnosticBundle,
                            onInspectStorageUsage = onInspectStorageUsage,
                            onNotice = { testNotice = it }
                        )
                    }
                }

                1 -> ImageAndHostTab(
                    draftMemory = draftMemory,
                    imageConfig = imageConfig,
                    imageHostConfig = imageHostConfig,
                    onSaveImage = { save("文生图关键帧配置") { onSaveImageConfig(it) } },
                    onSaveImageHost = { save("图床配置") { onSaveImageHostConfig(it) } },
                    onNotice = { testNotice = it },
                    onProbeImageConnectivity = onProbeImageConnectivity,
                    onProbeImageHostConnectivity = onProbeImageHostConnectivity
                )

                else -> LlmAndLogsTab(
                    draftMemory = draftMemory,
                    llmConfig = llmConfig,
                    taskLogs = taskLogs,
                    onSaveLlm = { save("AI 编剧模型配置") { onSaveLlmConfig(it) } },
                    onNotice = { testNotice = it },
                    onClearLogs = onClearLogs,
                    onProbeLlmConnectivity = onProbeLlmConnectivity,
                    onClearModelLogs = onClearModelLogs,
                    lastCrashLog = lastCrashLog,
                    onClearCrashLog = onClearCrashLog,
                    modelCallStats = modelCallStats,
                    ledgerSummary = ledgerSummary,
                    ledgerRepository = ledgerRepository,
                    onRefreshLedger = onRefreshLedger,
                    onExportLedgerCsv = onExportLedgerCsv,
                    onClearLedger = onClearLedger,
                    modelSettingsManagedElsewhere = onOpenModelRoles != null,
                    onOpenModelRoles = onOpenModelRoles
                )
            }
        }

    }
}
