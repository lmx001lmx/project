package com.huangguo.drama.ui.models

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.huangguo.drama.data.ActualCostLedgerSummary
import com.huangguo.drama.data.DramaRepository
import com.huangguo.drama.data.ModelCallStats
import com.huangguo.drama.data.StorageUsageReport
import com.huangguo.drama.data.local.AudioHostConfig
import com.huangguo.drama.data.local.CostGovernanceConfig
import com.huangguo.drama.data.local.ProductionProfilePreset
import com.huangguo.drama.data.local.WatchHistoryEntity
import com.huangguo.drama.data.remote.ConnectionTestResult
import com.huangguo.drama.data.remote.PreflightReport
import com.huangguo.drama.data.remote.ProductionPreflightChecker
import com.huangguo.drama.data.remote.ProviderHealthStatus
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.ImageHostConfig
import com.huangguo.drama.domain.model.ImageModelConfig
import com.huangguo.drama.domain.model.LipSyncModelConfig
import com.huangguo.drama.domain.model.LlmModelConfig
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.domain.model.TaskLogEntry
import com.huangguo.drama.domain.model.TheaterDramaItem
import com.huangguo.drama.domain.model.TtsModelConfig
import com.huangguo.drama.domain.model.VideoModelConfig
import com.huangguo.drama.media.DeviceCodecDiagnostics
import com.huangguo.drama.media.DeviceCodecReport
import com.huangguo.drama.ui.theme.HuangguoColors
import com.huangguo.drama.work.BackgroundWorkPolicy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

@Composable
fun ModelHubAndProfileScreen(
    videoConfigs: List<VideoModelConfig>,
    activeDefaultProviderId: String,
    llmConfig: LlmModelConfig,
    taskLogs: List<TaskLogEntry>,
    followedDramas: List<TheaterDramaItem>,
    allDramas: List<TheaterDramaItem>,
    watchHistory: List<WatchHistoryEntity>,
    onSaveVideoConfig: suspend (VideoModelConfig) -> Unit,
    onSetDefaultProvider: suspend (String) -> Unit,
    onTestProvider: suspend (VideoModelConfig) -> ConnectionTestResult,
    onSaveLlmConfig: suspend (LlmModelConfig) -> Unit,
    onClearLogs: () -> Unit,
    onPlayDrama: ((TheaterDramaItem) -> Unit)? = null,
    onResumeDrama: ((TheaterDramaItem, Int) -> Unit)? = null,
    imageConfig: ImageModelConfig = ImageModelConfig(),
    ttsConfig: TtsModelConfig = TtsModelConfig(),
    lipSyncConfig: LipSyncModelConfig = LipSyncModelConfig(),
    imageHostConfig: ImageHostConfig = ImageHostConfig(),
    onSaveImageConfig: suspend (ImageModelConfig) -> Unit = {},
    onSaveTtsConfig: suspend (TtsModelConfig) -> Unit = {},
    onSaveLipSyncConfig: suspend (LipSyncModelConfig) -> Unit = {},
    onSaveImageHostConfig: suspend (ImageHostConfig) -> Unit = {},
    onProbeLlmConnectivity: (suspend (LlmModelConfig) -> Result<String>)? = null,
    onProbeImageConnectivity: (suspend (ImageModelConfig) -> Result<String>)? = null,
    onClearModelLogs: (suspend () -> Int)? = null,
    onProbeTtsConnectivity: (suspend (TtsModelConfig) -> Result<String>)? = null,
    onProbeImageHostConnectivity: (suspend (ImageHostConfig) -> Result<String>)? = null,
    onInspectStorageUsage: (suspend () -> StorageUsageReport)? = null,
    onCleanupOrphanedTempFiles: (suspend () -> Result<Long>)? = null,
    lastCrashLog: String = "",
    onClearCrashLog: (() -> Unit)? = null,
    onProbeVideoConnectivity: (suspend () -> Result<String>)? = null,
    onProbeLipSyncConnectivity: (suspend (LipSyncModelConfig) -> Result<String>)? = null,
    modelCallStats: ModelCallStats? = null,
    maxVideoConcurrency: Int = 2,
    onSaveMaxVideoConcurrency: (suspend (Int) -> Unit)? = null,
    onApplyProfilePreset: (suspend (ProductionProfilePreset) -> Result<String>)? = null,
    onExportSanitizedConfig: (suspend () -> String)? = null,
    onImportConfigJson: (suspend (String) -> Result<Int>)? = null,
    backgroundWorkPolicy: BackgroundWorkPolicy = BackgroundWorkPolicy.SAFE_DEFAULT,
    onSaveBackgroundWorkPolicy: (suspend (BackgroundWorkPolicy) -> Unit)? = null,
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
    audioHostConfig: AudioHostConfig = AudioHostConfig(),
    onSaveAudioHostConfig: suspend (AudioHostConfig) -> Unit = {},
    costGovernanceConfig: CostGovernanceConfig = CostGovernanceConfig(),
    onSaveCostGovernanceConfig: suspend (CostGovernanceConfig) -> Unit = {},
    encryptedBackupState: Wave8EncryptedBackupUiState = Wave8EncryptedBackupUiState(),
    onExportEncryptedConfig: (CharArray) -> Unit = {},
    onImportEncryptedConfig: (CharArray) -> Unit = {},
    storageAndDiagnosticsState: Wave8StorageAndDiagnosticsUiState = Wave8StorageAndDiagnosticsUiState(),
    onScanOrphanedStorage: () -> Unit = {},
    onCleanupOrphanedStorage: () -> Unit = {},
    onExportDiagnosticBundle: () -> Unit = {},
    onBack: (() -> Unit)? = null
) {
    val scope = rememberCoroutineScope()
    var selectedTab by remember { mutableIntStateOf(0) }

    var editingProvider by remember { mutableStateOf<VideoModelConfig?>(null) }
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
    var testingProviders by remember { mutableStateOf(emptySet<String>()) }
    val preflightChecker = remember { ProductionPreflightChecker() }
    var preflightReport by remember(activeProject, activeEpisodes, activeShots, activeContinuityWarnings,
        videoConfigs, activeDefaultProviderId, imageConfig, llmConfig, ttsConfig, lipSyncConfig, imageHostConfig, audioHostConfig) {
        mutableStateOf<PreflightReport?>(null)
    }
    var deviceCodecReport by remember { mutableStateOf<DeviceCodecReport?>(null) }
    var isRunningPreflight by remember { mutableStateOf(false) }
    var isPreflightExpanded by remember { mutableStateOf(false) }
    var selectedConcurrency by remember(maxVideoConcurrency) { mutableIntStateOf(maxVideoConcurrency.coerceIn(1, 3)) }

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
                videoConfigs = videoConfigs,
                activeDefaultProviderId = activeDefaultProviderId,
                imageConfig = imageConfig,
                imageHostConfig = imageHostConfig,
                llmConfig = llmConfig,
                ttsConfig = ttsConfig,
                lipSyncConfig = lipSyncConfig
            )

            if (!testNotice.isNullOrBlank()) {
                ModelHubNoticeBar(
                    message = testNotice.orEmpty(),
                    onDismiss = { testNotice = null }
                )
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
                    item(key = "production_profile_preset_card") {
                        ProductionProfilePresetCard(
                            onApplyProfilePreset = onApplyProfilePreset,
                            onExportSanitizedConfig = onExportSanitizedConfig,
                            onImportConfigJson = onImportConfigJson,
                            onConcurrencyUpdated = { selectedConcurrency = it },
                            onNotice = { testNotice = it }
                        )
                    }

                    item(key = "video_engine_probe_and_concurrency_card") {
                        VideoEngineProbeAndConcurrencyCard(
                            selectedConcurrency = selectedConcurrency,
                            onSelectConcurrency = { selectedConcurrency = it },
                            onSaveMaxVideoConcurrency = onSaveMaxVideoConcurrency,
                            onProbeVideoConnectivity = onProbeVideoConnectivity,
                            onNotice = { testNotice = it }
                        )
                    }

                    item(key = "production_preflight_card") {
                        val target = activeProject?.let { "工作台项目「${it.title}」的模型路由和全局默认配置" } ?: "工作台全局默认配置"
                        Text("体检范围为$target。总导演的模型分工请在导演设置中检查。",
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
                                                videoConfigs = videoConfigs,
                                                activeDefaultProviderId = activeDefaultProviderId,
                                                imageConfig = imageConfig,
                                                llmConfig = llmConfig,
                                                ttsConfig = ttsConfig,
                                                lipSyncConfig = lipSyncConfig,
                                                imageHostConfig = imageHostConfig,
                                                audioHostConfig = audioHostConfig,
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

                    item(key = "provider_circuit_breaker_health_card") {
                        ProviderCircuitBreakerHealthCard(
                            providerHealthStatuses = providerHealthStatuses,
                            onResetProviderCircuit = onResetProviderCircuit,
                            onNotice = { testNotice = it }
                        )
                    }

                    items(videoConfigs, key = { it.providerType.id }) { cfg ->
                        val isDefault = cfg.providerType.id == activeDefaultProviderId
                        val isTesting = cfg.providerType.id in testingProviders
                        VideoProviderCard(
                            cfg = cfg,
                            isDefault = isDefault,
                            isTesting = isTesting,
                            onSetDefault = { save("默认视频引擎") { onSetDefaultProvider(cfg.providerType.id) } },
                            onEdit = { editingProvider = cfg },
                            onTest = {
                                if (cfg.providerType.id !in testingProviders) {
                                    scope.launch {
                                        testingProviders = testingProviders + cfg.providerType.id
                                        testNotice = "正在测试 ${cfg.providerType.shortBadge}..."
                                        try {
                                            val res = onTestProvider(cfg)
                                            testNotice = "${cfg.providerType.shortBadge}：${res.message}"
                                        } catch (e: CancellationException) {
                                            throw e
                                        } catch (e: Exception) {
                                            testNotice = "${cfg.providerType.shortBadge} 测试异常：${e.message ?: "连接失败"}"
                                        } finally {
                                            testingProviders = testingProviders - cfg.providerType.id
                                        }
                                    }
                                }
                            }
                        )
                    }

                    item(key = "device_codec_diagnostics_card") {
                        DeviceCodecDiagnosticsCard(
                            report = deviceCodecReport,
                            onRunProbe = {
                                scope.launch {
                                    val probed = withContext(Dispatchers.Default) {
                                        DeviceCodecDiagnostics.probeDeviceCodecs()
                                    }
                                    deviceCodecReport = probed
                                    testNotice = "本机编解码体检完成：${probed.summaryText}"
                                }
                            }
                        )
                    }

                    item(key = "wave8_audio_host_card") {
                        Wave8AudioHostConfigCard(
                            config = audioHostConfig,
                            onSaveAudioHostConfig = {
                                save("公网音频托管配置") { onSaveAudioHostConfig(it) }
                            }
                        )
                    }

                    item(key = "wave8_cost_governance_card") {
                        Wave8CostGovernanceAndBreakerCard(
                            costConfig = costGovernanceConfig,
                            providerStatuses = providerHealthStatuses,
                            onSaveCostGovernanceConfig = {
                                save("预算治理配置") { onSaveCostGovernanceConfig(it) }
                            },
                            onResetCircuitBreaker = { providerId ->
                                onResetProviderCircuit(providerId)
                                testNotice = "已重置厂商熔断状态：$providerId"
                            },
                            onResetAllCircuitBreakers = {
                                onResetProviderCircuit(null)
                                testNotice = "已重置全部厂商熔断状态"
                            }
                        )
                    }

                    item(key = "wave8_encrypted_backup_card") {
                        Wave8EncryptedBackupCard(
                            onExportEncryptedConfig = onExportEncryptedConfig,
                            onImportEncryptedConfig = onImportEncryptedConfig,
                            state = encryptedBackupState
                        )
                    }

                    item(key = "wave8_storage_diagnostics_card") {
                        Wave8StorageAndDiagnosticsCard(
                            state = storageAndDiagnosticsState,
                            onScanOrphanedStorage = onScanOrphanedStorage,
                            onCleanupOrphanedStorage = onCleanupOrphanedStorage,
                            onExportDiagnosticBundle = onExportDiagnosticBundle
                        )
                    }
                }

                1 -> ImageAndHostTab(
                    imageConfig = imageConfig,
                    imageHostConfig = imageHostConfig,
                    onSaveImage = { save("文生图关键帧配置") { onSaveImageConfig(it) } },
                    onSaveImageHost = { save("图床配置") { onSaveImageHostConfig(it) } },
                    onNotice = { testNotice = it },
                    onProbeImageConnectivity = onProbeImageConnectivity,
                    onProbeImageHostConnectivity = onProbeImageHostConnectivity
                )

                else -> LlmAndLogsTab(
                    llmConfig = llmConfig,
                    ttsConfig = ttsConfig,
                    lipSyncConfig = lipSyncConfig,
                    taskLogs = taskLogs,
                    followedDramas = followedDramas,
                    allDramas = allDramas,
                    watchHistory = watchHistory,
                    onPlayDrama = onPlayDrama,
                    onResumeDrama = onResumeDrama ?: onPlayDrama?.let { play ->
                        { drama, _ -> play(drama) }
                    },
                    onSaveLlm = { save("AI 编剧模型配置") { onSaveLlmConfig(it) } },
                    onSaveTts = { save("分角色配音 TTS 配置") { onSaveTtsConfig(it) } },
                    onSaveLipSync = { save("对口型配置") { onSaveLipSyncConfig(it) } },
                    onNotice = { testNotice = it },
                    onClearLogs = onClearLogs,
                    onProbeLlmConnectivity = onProbeLlmConnectivity,
                    onClearModelLogs = onClearModelLogs,
                    onProbeTtsConnectivity = onProbeTtsConnectivity,
                    onInspectStorageUsage = onInspectStorageUsage,
                    onCleanupOrphanedTempFiles = onCleanupOrphanedTempFiles,
                    lastCrashLog = lastCrashLog,
                    onClearCrashLog = onClearCrashLog,
                    onProbeLipSyncConnectivity = onProbeLipSyncConnectivity,
                    modelCallStats = modelCallStats,
                    backgroundWorkPolicy = backgroundWorkPolicy,
                    onSaveBackgroundWorkPolicy = onSaveBackgroundWorkPolicy,
                    ledgerSummary = ledgerSummary,
                    ledgerRepository = ledgerRepository,
                    onRefreshLedger = onRefreshLedger,
                    onExportLedgerCsv = onExportLedgerCsv,
                    onClearLedger = onClearLedger
                )
            }
        }

        editingProvider?.let { target ->
            ProviderEditDialog(
                config = target,
                onDismiss = { editingProvider = null },
                onSave = { updated ->
                    onSaveVideoConfig(updated)
                    editingProvider = null
                    testNotice = "${updated.providerType.displayName} 配置已保存"
                }
            )
        }
    }
}
