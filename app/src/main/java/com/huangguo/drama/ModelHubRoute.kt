package com.huangguo.drama

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import com.huangguo.drama.data.ActualCostLedgerSummary
import com.huangguo.drama.data.DiagnosticBundleExporter
import com.huangguo.drama.data.DramaRepository
import com.huangguo.drama.data.ModelCallStats
import com.huangguo.drama.data.cleanupOrphanedStorage
import com.huangguo.drama.data.continuityStore
import com.huangguo.drama.data.exportActualCostLedgerCsv
import com.huangguo.drama.data.inspectOrphanedStorage
import com.huangguo.drama.data.local.AudioHostConfig
import com.huangguo.drama.data.local.CostGovernanceConfig
import com.huangguo.drama.data.local.WatchHistoryEntity
import com.huangguo.drama.data.local.toEntity
import com.huangguo.drama.data.remote.ProviderHealthStatus
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.ImageHostConfig
import com.huangguo.drama.domain.model.ImageModelConfig
import com.huangguo.drama.domain.model.LipSyncModelConfig
import com.huangguo.drama.domain.model.LlmModelConfig
import com.huangguo.drama.domain.model.TaskLogEntry
import com.huangguo.drama.domain.model.TheaterDramaItem
import com.huangguo.drama.domain.model.TtsModelConfig
import com.huangguo.drama.domain.model.VideoModelConfig
import com.huangguo.drama.media.ExportDeliveryHelper
import com.huangguo.drama.ui.models.ModelHubAndProfileScreen
import com.huangguo.drama.ui.models.Wave8EncryptedBackupUiState
import com.huangguo.drama.ui.models.Wave8StorageAndDiagnosticsUiState
import com.huangguo.drama.work.BackgroundWorkPolicy
import java.io.ByteArrayOutputStream
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val MAX_ENCRYPTED_CONFIG_BYTES = 8L * 1024 * 1024

internal data class ModelHubInputs(
    val dramas: List<TheaterDramaItem>,
    val followedDramas: List<TheaterDramaItem>,
    val watchHistory: List<WatchHistoryEntity>,
    val llmConfig: LlmModelConfig,
    val imageConfig: ImageModelConfig,
    val ttsConfig: TtsModelConfig,
    val lipSyncConfig: LipSyncModelConfig,
    val imageHostConfig: ImageHostConfig
)

@Composable
internal fun collectModelHubInputs(repository: DramaRepository): ModelHubInputs {
    val dramas by repository.theaterDramasFlow.collectAsState(initial = emptyList())
    val followedDramas by repository.followedDramasFlow.collectAsState(initial = emptyList())
    val watchHistory by repository.watchHistoryFlow.collectAsState(initial = emptyList())
    val llmConfig by repository.llmConfigFlow.collectAsState(initial = LlmModelConfig())
    val imageConfig by repository.imageConfigFlow.collectAsState(initial = ImageModelConfig())
    val ttsConfig by repository.ttsConfigFlow.collectAsState(initial = TtsModelConfig())
    val lipSyncConfig by repository.lipSyncConfigFlow.collectAsState(initial = LipSyncModelConfig())
    val imageHostConfig by repository.imageHostConfigFlow.collectAsState(initial = ImageHostConfig())
    return ModelHubInputs(dramas, followedDramas, watchHistory, llmConfig, imageConfig, ttsConfig, lipSyncConfig, imageHostConfig)
}

@Composable
internal fun ModelHubRoute(
    repository: DramaRepository,
    scope: CoroutineScope,
    inputs: ModelHubInputs,
    videoConfigs: List<VideoModelConfig>,
    activeProviderId: String,
    taskLogs: List<TaskLogEntry>,
    backgroundPolicy: BackgroundWorkPolicy,
    preflightProject: DramaProject?,
    onBack: (() -> Unit)?
) {
    val context = LocalContext.current
    var lastCrashLog by remember(context) { mutableStateOf("") }
    LaunchedEffect(context) {
        lastCrashLog = withContext(Dispatchers.IO) {
            runCatchingCancellable { HuangguoApp.readLastCrashLog(context) }.getOrDefault("")
        }
    }
    var modelCallStats by remember { mutableStateOf<ModelCallStats?>(null) }
    var ledgerSummary by remember { mutableStateOf<ActualCostLedgerSummary?>(null) }
    var maxVideoConcurrency by remember { mutableIntStateOf(2) }
    val wave8ConfigStore = repository.configStore
    val audioHostConfig by repository.audioHostConfigFlow.collectAsState(initial = AudioHostConfig())
    val costGovernanceConfig by repository.costGovernanceConfigFlow.collectAsState(initial = CostGovernanceConfig())
    var encryptedBackupState by remember { mutableStateOf(Wave8EncryptedBackupUiState()) }
    var storageDiagnosticsState by remember { mutableStateOf(Wave8StorageAndDiagnosticsUiState()) }
    var pendingImportPassphrase by remember { mutableStateOf<CharArray?>(null) }
    DisposableEffect(Unit) {
        onDispose {
            pendingImportPassphrase?.fill('\u0000')
            pendingImportPassphrase = null
        }
    }
    val encryptedConfigImportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        val heldPassphrase = pendingImportPassphrase
        pendingImportPassphrase = null
        if (uri == null || heldPassphrase == null) {
            heldPassphrase?.fill('\u0000')
            return@rememberLauncherForActivityResult
        }
        scope.launch {
            encryptedBackupState = encryptedBackupState.copy(isImporting = true, isError = false, statusMessage = null)
            val result = try {
                withContext(Dispatchers.IO) {
                    runCatchingCancellable {
                        val bytes = context.contentResolver.openInputStream(uri)?.use { input ->
                            val output = ByteArrayOutputStream()
                            copyBounded(input, output, MAX_ENCRYPTED_CONFIG_BYTES)
                            output.toByteArray()
                        } ?: error("无法读取所选的 .hgcfg 备份文件")
                        wave8ConfigStore.importEncryptedConfigWithReport(bytes, String(heldPassphrase)).getOrThrow()
                    }
                }
            } finally {
                heldPassphrase.fill('\u0000')
            }
            encryptedBackupState = result.fold(
                onSuccess = { report ->
                    encryptedBackupState.copy(
                        isImporting = false,
                        isError = false,
                        statusMessage = if (report.restoredAgent) {
                            "已恢复工作台和 Agent 模型库、六槽绑定、独立密钥及审批策略（${report.count} 项）"
                        } else {
                            "已恢复工作台 ${report.count} 项。旧备份不含 Agent 配置，保留本机模型、密钥及审批策略，请核对六槽绑定。"
                        }
                    )
                },
                onFailure = { err ->
                    encryptedBackupState.copy(
                        isImporting = false,
                        isError = true,
                        statusMessage = "导入失败：${err.message ?: "口令错误或文件损坏"}"
                    )
                }
            )
        }
    }
    var providerHealthStatuses by remember {
        mutableStateOf<List<ProviderHealthStatus>>(
            runCatchingCancellable { repository.getVideoProviderHealthStatuses() }.getOrElse { emptyList() }
        )
    }
    LaunchedEffect(taskLogs.size) {
        modelCallStats = runCatchingCancellable { repository.summarizeModelCallLogs() }.getOrNull()
        ledgerSummary = runCatchingCancellable { repository.summarizeActualCostLedger() }.getOrNull()
        providerHealthStatuses = runCatchingCancellable { repository.getVideoProviderHealthStatuses() }.getOrElse { emptyList() }
    }
    LaunchedEffect(Unit) {
        maxVideoConcurrency = runCatchingCancellable { repository.getMaxVideoConcurrency() }.getOrDefault(2)
    }
    var preflightEpisodes by remember(preflightProject?.id) { mutableStateOf<List<com.huangguo.drama.domain.model.Episode>>(emptyList()) }
    var preflightShots by remember(preflightProject?.id) { mutableStateOf<List<com.huangguo.drama.domain.model.StoryboardShot>>(emptyList()) }
    var preflightContinuityWarnings by remember(preflightProject?.id) { mutableStateOf<List<String>>(emptyList()) }
    LaunchedEffect(preflightProject?.id) {
        val pid = preflightProject?.id ?: return@LaunchedEffect
        repository.observeProjectShots(pid).collect { preflightShots = it }
    }
    LaunchedEffect(preflightProject?.id) {
        val pid = preflightProject?.id ?: return@LaunchedEffect
        repository.observeEpisodes(pid).collect { episodes ->
            preflightEpisodes = episodes
            preflightContinuityWarnings = withContext(Dispatchers.IO) {
                runCatchingCancellable { repository.continuityStore(context.filesDir)
                    .detectContinuityWarnings(pid, episodes.map { it.toEntity() })
                    .map { "${it.title}：${it.detail}" } }.getOrElse { listOf("连续性记录读取失败") }
            }
        }
    }
    ModelHubAndProfileScreen(
        modifier = Modifier.navigationBarsPadding(),
        onBack = onBack,
        ledgerRepository = repository,
        videoConfigs = videoConfigs,
        activeDefaultProviderId = activeProviderId,
        llmConfig = inputs.llmConfig,
        taskLogs = taskLogs,
        followedDramas = inputs.followedDramas,
        allDramas = inputs.dramas,
        watchHistory = inputs.watchHistory,
        onSaveVideoConfig = { cfg -> withContext(Dispatchers.IO) { repository.saveVideoModelConfig(cfg) } },
        onSetDefaultProvider = { id -> withContext(Dispatchers.IO) { repository.setActiveDefaultProvider(id) } },
        onTestProvider = { cfg -> repository.testProviderConnection(cfg) },
        onSaveLlmConfig = { cfg -> withContext(Dispatchers.IO) { repository.saveLlmConfig(cfg) } },
        onClearLogs = { scope.launch { repository.clearTaskLogs() } },
        onPlayDrama = null,
        onResumeDrama = null,
        imageConfig = inputs.imageConfig,
        ttsConfig = inputs.ttsConfig,
        lipSyncConfig = inputs.lipSyncConfig,
        imageHostConfig = inputs.imageHostConfig,
        onSaveImageConfig = { cfg -> withContext(Dispatchers.IO) { repository.saveImageConfig(cfg) } },
        onSaveTtsConfig = { cfg -> withContext(Dispatchers.IO) { repository.saveTtsConfig(cfg) } },
        onSaveLipSyncConfig = { cfg -> withContext(Dispatchers.IO) { repository.saveLipSyncConfig(cfg) } },
        onSaveImageHostConfig = { cfg -> withContext(Dispatchers.IO) { repository.saveImageHostConfig(cfg) } },
        onProbeLlmConnectivity = { repository.probeLlmConnectivity(it) },
        onProbeImageConnectivity = { repository.probeImageConnectivity(it) },
        onClearModelLogs = { repository.clearModelCallLogs() },
        onProbeTtsConnectivity = { repository.probeTtsConnectivity(it) },
        onProbeImageHostConnectivity = { repository.probeImageHostConnectivity(it) },
        onInspectStorageUsage = { repository.inspectStorageUsage() },
        onCleanupOrphanedTempFiles = { repository.cleanupOrphanedTempFiles() },
        lastCrashLog = lastCrashLog,
        onClearCrashLog = {
            lastCrashLog = ""
            scope.launch(Dispatchers.IO) {
                runCatchingCancellable { HuangguoApp.clearLastCrashLog(context) }
            }
        },
        onProbeVideoConnectivity = { repository.probeVideoConnectivity() },
        onProbeLipSyncConnectivity = { repository.probeLipSyncConnectivity(it) },
        modelCallStats = modelCallStats,
        maxVideoConcurrency = maxVideoConcurrency,
        onSaveMaxVideoConcurrency = { limit ->
            repository.setMaxVideoConcurrency(limit)
            maxVideoConcurrency = runCatchingCancellable { repository.getMaxVideoConcurrency() }.getOrDefault(limit)
        },
        onApplyProfilePreset = { preset ->
            repository.applyProductionProfilePreset(preset).also {
                maxVideoConcurrency = runCatchingCancellable { repository.getMaxVideoConcurrency() }.getOrDefault(maxVideoConcurrency)
            }
        },
        onExportSanitizedConfig = {
            repository.exportSanitizedEngineConfigJson(includeSecrets = false)
        },
        onImportConfigJson = { jsonText ->
            repository.importEngineConfigJson(jsonText)
        },
        backgroundWorkPolicy = backgroundPolicy,
        onSaveBackgroundWorkPolicy = { policy ->
            repository.saveBackgroundWorkPolicy(policy)
        },
        ledgerSummary = ledgerSummary,
        onRefreshLedger = { repository.summarizeActualCostLedger() },
        onExportLedgerCsv = { repository.exportActualCostLedgerCsv() },
        onClearLedger = { repository.clearActualCostLedger() },
        providerHealthStatuses = providerHealthStatuses,
        onResetProviderCircuit = { providerId ->
            runCatchingCancellable { repository.resetVideoProviderCircuit(providerId) }
            providerHealthStatuses = runCatchingCancellable { repository.getVideoProviderHealthStatuses() }.getOrElse { emptyList() }
        },
        activeProject = preflightProject,
        activeEpisodes = preflightEpisodes,
        activeShots = preflightShots,
        activeContinuityWarnings = preflightContinuityWarnings,
        audioHostConfig = audioHostConfig,
        onSaveAudioHostConfig = { cfg ->
            withContext(Dispatchers.IO) { repository.saveAudioHostConfig(cfg) }
        },
        costGovernanceConfig = costGovernanceConfig,
        onSaveCostGovernanceConfig = { cfg ->
            withContext(Dispatchers.IO) { repository.saveCostGovernanceConfig(cfg) }
        },
        encryptedBackupState = encryptedBackupState,
        onExportEncryptedConfig = { passphrase ->
            scope.launch {
                encryptedBackupState = encryptedBackupState.copy(isExporting = true, isError = false, statusMessage = null)
                val result = try {
                    withContext(Dispatchers.IO) {
                        runCatchingCancellable {
                            val bytes = wave8ConfigStore.exportEncryptedConfigBytes(String(passphrase)).getOrThrow()
                            val outDir = File(context.filesDir, "exports").apply { mkdirs() }
                            val outFile = File(outDir, "config_backup_${System.currentTimeMillis()}.hgcfg")
                            outFile.writeBytes(bytes)
                            outFile
                        }
                    }
                } finally {
                    passphrase.fill('\u0000')
                }
                encryptedBackupState = result.fold(
                    onSuccess = { f ->
                        ExportDeliveryHelper.shareFile(context, f, "分享加密配置备份")
                        encryptedBackupState.copy(
                            isExporting = false,
                            isError = false,
                            lastExportFileName = f.name,
                            statusMessage = "已导出加密配置：${f.name}"
                        )
                    },
                    onFailure = { err ->
                        encryptedBackupState.copy(
                            isExporting = false,
                            isError = true,
                            statusMessage = "导出失败：${err.message ?: "未知错误"}"
                        )
                    }
                )
            }
        },
        onImportEncryptedConfig = { passphrase ->
            pendingImportPassphrase?.fill('\u0000')
            pendingImportPassphrase = passphrase.copyOf()
            passphrase.fill('\u0000')
            encryptedConfigImportLauncher.launch(arrayOf("*/*"))
        },
        storageAndDiagnosticsState = storageDiagnosticsState,
        onScanOrphanedStorage = {
            scope.launch {
                storageDiagnosticsState = storageDiagnosticsState.copy(isScanningStorage = true, isError = false)
                val report = withContext(Dispatchers.IO) {
                    runCatchingCancellable { repository.inspectOrphanedStorage(includeCacheDir = true) }
                }
                storageDiagnosticsState = report.fold(
                    onSuccess = { r ->
                        storageDiagnosticsState.copy(
                            isScanningStorage = false,
                            storageReport = r,
                            statusMessage = "扫描完成：发现 ${r.orphanedFileCount} 个孤儿文件"
                        )
                    },
                    onFailure = { err ->
                        storageDiagnosticsState.copy(
                            isScanningStorage = false,
                            isError = true,
                            statusMessage = "扫描失败：${err.message ?: "未知错误"}"
                        )
                    }
                )
            }
        },
        onCleanupOrphanedStorage = {
            scope.launch {
                storageDiagnosticsState = storageDiagnosticsState.copy(isCleaningStorage = true, isError = false)
                val cleaned = withContext(Dispatchers.IO) {
                    repository.cleanupOrphanedStorage(includeCacheDir = true)
                }
                storageDiagnosticsState = cleaned.fold(
                    onSuccess = { res ->
                        val refreshed = withContext(Dispatchers.IO) {
                            runCatchingCancellable { repository.inspectOrphanedStorage(includeCacheDir = true) }.getOrNull()
                        }
                        storageDiagnosticsState.copy(
                            isCleaningStorage = false,
                            storageReport = refreshed,
                            lastCleanupResult = res,
                            statusMessage = "已清理 ${res.deletedFileCount} 个孤儿文件"
                        )
                    },
                    onFailure = { err ->
                        storageDiagnosticsState.copy(
                            isCleaningStorage = false,
                            isError = true,
                            statusMessage = "清理失败：${err.message ?: "未知错误"}"
                        )
                    }
                )
            }
        },
        onExportDiagnosticBundle = {
            scope.launch {
                storageDiagnosticsState = storageDiagnosticsState.copy(isExportingDiagnostics = true, isError = false)
                val res = withContext(Dispatchers.IO) {
                    runCatchingCancellable {
                        DiagnosticBundleExporter.exportDiagnosticBundle(
                            context = context,
                            configStore = wave8ConfigStore,
                            taskLogs = taskLogs
                        ).getOrThrow()
                    }
                }
                storageDiagnosticsState = res.fold(
                    onSuccess = { bundle ->
                        ExportDeliveryHelper.shareFile(context, bundle.zipFile, "分享脱敏诊断包")
                        storageDiagnosticsState.copy(
                            isExportingDiagnostics = false,
                            lastDiagnosticResult = bundle,
                            statusMessage = "已导出脱敏诊断包：${bundle.zipFile.name}"
                        )
                    },
                    onFailure = { err ->
                        storageDiagnosticsState.copy(
                            isExportingDiagnostics = false,
                            isError = true,
                            statusMessage = "导出诊断包失败：${err.message ?: "未知错误"}"
                        )
                    }
                )
            }
        }
    )
}
