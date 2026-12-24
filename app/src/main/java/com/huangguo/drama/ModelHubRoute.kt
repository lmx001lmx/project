package com.huangguo.drama

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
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
import com.huangguo.drama.data.exportActualCostLedgerCsv
import com.huangguo.drama.data.inspectOrphanedStorage
import com.huangguo.drama.data.local.toEntity
import com.huangguo.drama.data.remote.ProviderHealthStatus
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.ImageHostConfig
import com.huangguo.drama.domain.model.ImageModelConfig
import com.huangguo.drama.domain.model.LlmModelConfig
import com.huangguo.drama.domain.model.TaskLogEntry
import com.huangguo.drama.comic.ComicShareHelper
import com.huangguo.drama.media.writeFileAtomically
import com.huangguo.drama.ui.models.ConfigOverwriteDialog
import com.huangguo.drama.ui.models.ModelHubAndProfileScreen
import com.huangguo.drama.ui.models.Wave8EncryptedBackupUiState
import com.huangguo.drama.ui.models.Wave8StorageAndDiagnosticsUiState
import java.io.ByteArrayOutputStream
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val MAX_ENCRYPTED_CONFIG_BYTES = 8L * 1024 * 1024

internal data class ModelHubInputs(
    val llmConfig: LlmModelConfig,
    val imageConfig: ImageModelConfig,
    val imageHostConfig: ImageHostConfig
)

@Composable
internal fun collectModelHubInputs(repository: DramaRepository): ModelHubInputs {
    val llmConfig by repository.llmConfigFlow.collectAsState(initial = LlmModelConfig())
    val imageConfig by repository.imageConfigFlow.collectAsState(initial = ImageModelConfig())
    val imageHostConfig by repository.imageHostConfigFlow.collectAsState(initial = ImageHostConfig())
    return ModelHubInputs(
        llmConfig = llmConfig,
        imageConfig = imageConfig,
        imageHostConfig = imageHostConfig
    )
}

@Composable
internal fun ModelHubRoute(
    repository: DramaRepository,
    scope: CoroutineScope,
    inputs: ModelHubInputs,
    taskLogs: List<TaskLogEntry>,
    preflightProject: DramaProject?,
    onBack: (() -> Unit)?,
    onOpenModelRoles: (() -> Unit)? = null
) {
    val context = LocalContext.current
    val backgroundOverlayEnabled by KeepAliveOverlayService.running.collectAsState()
    fun startOverlay() {
        runCatching { KeepAliveOverlayService.start(context) }.onFailure {
            android.widget.Toast.makeText(context, "后台悬浮窗启动失败：${it.message ?: "请稍后重试"}", android.widget.Toast.LENGTH_LONG).show()
        }
    }
    val overlayPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        if (Settings.canDrawOverlays(context)) startOverlay()
    }
    var lastCrashLog by remember(context) { mutableStateOf("") }
    LaunchedEffect(context) {
        lastCrashLog = withContext(Dispatchers.IO) {
            runCatchingCancellable { HuangguoApp.readLastCrashLog(context) }.getOrDefault("")
        }
    }
    var modelCallStats by remember { mutableStateOf<ModelCallStats?>(null) }
    var ledgerSummary by remember { mutableStateOf<ActualCostLedgerSummary?>(null) }
    val wave8ConfigStore = repository.configStore
    val configHealth by wave8ConfigStore.configHealthStateFlow.collectAsState(
        initial = com.huangguo.drama.data.local.ConfigHealthState()
    )
    val agentSlots = (context.applicationContext as? HuangguoApp)?.agentModelSlotStore
    val secretsCorrupted by (agentSlots?.secretsCorruptedState
        ?: kotlinx.coroutines.flow.MutableStateFlow(false)).collectAsState()
    var encryptedBackupState by remember { mutableStateOf(Wave8EncryptedBackupUiState()) }
    var storageDiagnosticsState by remember { mutableStateOf(Wave8StorageAndDiagnosticsUiState()) }
    var pendingImportPassphrase by remember { mutableStateOf<CharArray?>(null) }
    var pendingImportUri by remember { mutableStateOf<Uri?>(null) }
    fun clearPendingImport() {
        pendingImportPassphrase?.fill('\u0000')
        pendingImportPassphrase = null
        pendingImportUri = null
    }
    DisposableEffect(Unit) {
        onDispose { clearPendingImport() }
    }
    val encryptedConfigImportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null || pendingImportPassphrase == null) {
            clearPendingImport()
        } else {
            pendingImportUri = uri
        }
    }
    fun restoreConfig() {
        val uri = pendingImportUri ?: return
        val heldPassphrase = pendingImportPassphrase ?: return
        pendingImportUri = null
        pendingImportPassphrase = null
        encryptedBackupState = encryptedBackupState.copy(isImporting = true, isError = false, statusMessage = null)
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatchingCancellable {
                    val bytes = context.contentResolver.openInputStream(uri)?.use { input ->
                        val output = ByteArrayOutputStream()
                        copyBounded(input, output, MAX_ENCRYPTED_CONFIG_BYTES)
                        output.toByteArray()
                    } ?: error("无法读取所选的 .hgcfg 备份文件")
                    wave8ConfigStore.importEncryptedConfigWithReport(bytes, String(heldPassphrase)).getOrThrow()
                }
            }
            encryptedBackupState = result.fold(
                onSuccess = { report ->
                    encryptedBackupState.copy(
                        isImporting = false,
                        isError = false,
                        statusMessage = if (report.restoredAgent) {
                            "已恢复工作台配置、Agent 模型库、四槽绑定、独立密钥和角色定妆确认设置（${report.count} 项）"
                        } else {
                            "已恢复工作台 ${report.count} 项。旧备份不含 Agent 配置，已保留本机 Agent 设置，请核对四槽绑定。"
                        }
                    )
                },
                onFailure = {
                    encryptedBackupState.copy(
                        isImporting = false,
                        isError = true,
                        statusMessage = "恢复失败，请检查口令、文件完整性、读取权限和设备存储"
                    )
                }
            )
        }.invokeOnCompletion { heldPassphrase.fill('\u0000') }
    }
    if (pendingImportUri != null) {
        ConfigOverwriteDialog(
            encrypted = true,
            onConfirm = { restoreConfig() },
            onDismiss = { clearPendingImport() }
        )
    }
    var providerHealthStatuses by remember {
        mutableStateOf<List<ProviderHealthStatus>>(
            runCatchingCancellable { repository.getProviderHealthStatuses() }.getOrElse { emptyList() }
        )
    }
    LaunchedEffect(taskLogs) {
        modelCallStats = runCatchingCancellable { repository.summarizeModelCallLogs() }.getOrNull()
        ledgerSummary = runCatchingCancellable { repository.summarizeActualCostLedger() }.getOrNull()
        providerHealthStatuses = runCatchingCancellable { repository.getProviderHealthStatuses() }.getOrElse { emptyList() }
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
            val episodesByNumber = episodes.associateBy { it.episodeNumber }
            preflightContinuityWarnings = withContext(Dispatchers.IO) {
                runCatchingCancellable {
                    repository.continuityStateStore.detectContinuityWarnings(pid, episodes.map { it.toEntity() })
                        .map { warning ->
                            val target = episodesByNumber[warning.episodeIndex]?.id
                                ?.trim()
                                ?.takeIf { it.isNotEmpty() }
                                ?: warning.episodeIndex.takeIf { it > 0 }?.let { "第${it}集" }
                                ?: "跨集状态连续性"
                            "$target|${warning.title}：${warning.detail}"
                        }
                }.getOrElse { listOf("跨集状态连续性|连续性记录读取失败") }
            }
        }
    }
    // The configured image provider is the source of truth. The legacy provider ID
    // is synchronized when the image config is saved, but may be stale on older installs.
    val activeDefaultProviderId = inputs.imageConfig.providerType.id
    ModelHubAndProfileScreen(
        modifier = Modifier.navigationBarsPadding(),
        onBack = onBack,
        onOpenModelRoles = onOpenModelRoles,
        configRecoveryMessage = when {
            secretsCorrupted -> "Agent 密钥文件无法读取，已阻止覆盖。请恢复备份或显式重置。"
            !configHealth.isHealthy -> configHealth.message
            else -> null
        },
        onResetCorruptedConfigs = {
            withContext(Dispatchers.IO) {
                if (secretsCorrupted) agentSlots?.resetCorruptedSecrets()
                if (!configHealth.isHealthy) wave8ConfigStore.resetCorruptedEncryptedConfigs()
            }
        },
        ledgerRepository = repository,
        activeDefaultProviderId = activeDefaultProviderId,
        llmConfig = inputs.llmConfig,
        taskLogs = taskLogs,
        onSetDefaultProvider = { id -> withContext(Dispatchers.IO) { repository.setActiveDefaultProvider(id) } },
        onSaveLlmConfig = { cfg -> withContext(Dispatchers.IO) { repository.saveLlmConfig(cfg) } },
        onClearLogs = { scope.launch { repository.clearTaskLogs() } },
        imageConfig = inputs.imageConfig,
        imageHostConfig = inputs.imageHostConfig,
        onSaveImageConfig = { cfg -> withContext(Dispatchers.IO) { repository.saveImageConfig(cfg) } },
        onSaveImageHostConfig = { cfg -> withContext(Dispatchers.IO) { repository.saveImageHostConfig(cfg) } },
        onProbeLlmConnectivity = { repository.probeLlmConnectivity(it) },
        onProbeImageConnectivity = { repository.probeImageConnectivity(it) },
        onClearModelLogs = { repository.clearModelCallLogs() },
        onProbeImageHostConnectivity = { repository.probeImageHostConnectivity(it) },
        onInspectStorageUsage = { repository.inspectStorageUsage() },
        lastCrashLog = lastCrashLog,
        onClearCrashLog = {
            lastCrashLog = ""
            scope.launch(Dispatchers.IO) {
                runCatchingCancellable { HuangguoApp.clearLastCrashLog(context) }
            }
        },
        modelCallStats = modelCallStats,
        onExportSanitizedConfig = {
            repository.exportSanitizedEngineConfigJson(includeSecrets = false)
        },
        onImportConfigJson = { jsonText ->
            repository.importEngineConfigJson(jsonText)
        },
        ledgerSummary = ledgerSummary,
        onRefreshLedger = { repository.summarizeActualCostLedger() },
        onExportLedgerCsv = { repository.exportActualCostLedgerCsv() },
        onClearLedger = { repository.clearActualCostLedger() },
        providerHealthStatuses = providerHealthStatuses,
        onResetProviderCircuit = { providerId ->
            runCatchingCancellable { repository.resetProviderCircuit(providerId) }
            providerHealthStatuses = runCatchingCancellable { repository.getProviderHealthStatuses() }.getOrElse { emptyList() }
        },
        activeProject = preflightProject,
        activeEpisodes = preflightEpisodes,
        activeShots = preflightShots,
        activeContinuityWarnings = preflightContinuityWarnings,
        encryptedBackupState = encryptedBackupState,
        onExportEncryptedConfig = export@{ passphrase ->
            if (pendingImportPassphrase != null || encryptedBackupState.isExporting || encryptedBackupState.isImporting) {
                passphrase.fill('\u0000')
                return@export
            }
            encryptedBackupState = encryptedBackupState.copy(isExporting = true, isError = false, statusMessage = null)
            scope.launch {
                val result = try {
                    withContext(Dispatchers.IO) {
                        runCatchingCancellable {
                            val bytes = wave8ConfigStore.exportEncryptedConfigBytes(String(passphrase)).getOrThrow()
                            val outDir = File(context.filesDir, "exports")
                            val outFile = File(outDir, "config_backup_${System.currentTimeMillis()}.hgcfg")
                            writeFileAtomically(outFile) { it.write(bytes) }
                            outFile
                        }
                    }
                } finally {
                    passphrase.fill('\u0000')
                }
                encryptedBackupState = result.fold(
                    onSuccess = { f ->
                        val shareError = withContext(Dispatchers.IO) {
                            ComicShareHelper.buildShareIntent(context = context, files = listOf(f), chooserTitle = "分享加密配置备份")
                        }.mapCatching { context.startActivity(it) }.exceptionOrNull()
                        encryptedBackupState.copy(
                            isExporting = false,
                            isError = shareError != null,
                            lastExportFileName = f.name,
                            statusMessage = if (shareError == null) "已导出加密配置：${f.name}" else "已导出，分享失败：${shareError.message}"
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
            }.invokeOnCompletion { passphrase.fill('\u0000') }
        },
        onImportEncryptedConfig = { passphrase ->
            if (pendingImportPassphrase != null || encryptedBackupState.isExporting || encryptedBackupState.isImporting) {
                passphrase.fill('\u0000')
            } else {
                pendingImportPassphrase = passphrase.copyOf()
                passphrase.fill('\u0000')
                runCatchingCancellable { encryptedConfigImportLauncher.launch(arrayOf("*/*")) }.onFailure {
                    clearPendingImport()
                    encryptedBackupState = encryptedBackupState.copy(isError = true, statusMessage = "无法打开文件选择器")
                }
            }
        },
        storageAndDiagnosticsState = storageDiagnosticsState,
        onScanOrphanedStorage = {
            scope.launch {
                if (storageDiagnosticsState.isScanningStorage || storageDiagnosticsState.isCleaningStorage) return@launch
                storageDiagnosticsState = storageDiagnosticsState.copy(
                    isScanningStorage = true, storageReport = null, isError = false, statusMessage = null
                )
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
        onCleanupOrphanedStorage = { confirmed ->
            scope.launch {
                if (storageDiagnosticsState.isScanningStorage || storageDiagnosticsState.isCleaningStorage ||
                    storageDiagnosticsState.storageReport !== confirmed
                ) return@launch
                storageDiagnosticsState = storageDiagnosticsState.copy(
                    isCleaningStorage = true, storageReport = null, isError = false, statusMessage = null
                )
                val cleaned = withContext(Dispatchers.IO) {
                    repository.cleanupOrphanedStorage(confirmed, includeCacheDir = true)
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
                            isError = refreshed == null || res.failedPaths.isNotEmpty(),
                            statusMessage = buildString {
                                append("已清理 ${res.deletedFileCount} 个文件")
                                if (res.failedPaths.isNotEmpty()) append("，${res.failedPaths.size} 个删除失败")
                                if (refreshed == null) append("，刷新失败，请重新扫描")
                            }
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
                        val shareError = withContext(Dispatchers.IO) {
                            ComicShareHelper.buildShareIntent(context = context, files = listOf(bundle.zipFile), chooserTitle = "分享脱敏诊断包")
                        }.mapCatching { context.startActivity(it) }.exceptionOrNull()
                        storageDiagnosticsState.copy(
                            isExportingDiagnostics = false,
                            lastDiagnosticResult = bundle,
                            isError = shareError != null,
                            statusMessage = if (shareError == null) "已导出脱敏诊断包：${bundle.zipFile.name}" else "已导出，分享失败：${shareError.message}"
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
        },
        backgroundOverlayEnabled = backgroundOverlayEnabled,
        onBackgroundOverlayChanged = { enabled ->
            if (!enabled) {
                KeepAliveOverlayService.stop(context)
            } else if (Settings.canDrawOverlays(context)) {
                startOverlay()
            } else {
                runCatchingCancellable {
                    overlayPermissionLauncher.launch(
                        Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}"))
                    )
                }.onFailure {
                    android.widget.Toast.makeText(context, "当前设备不支持直接打开悬浮窗设置页面", android.widget.Toast.LENGTH_SHORT).show()
                }
            }
        }
    )
}
