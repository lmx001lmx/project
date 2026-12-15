package com.huangguo.drama.ui.models

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.TabRowDefaults
import androidx.compose.material3.TabRowDefaults.tabIndicatorOffset
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.huangguo.drama.data.ActualCostLedgerSummary
import com.huangguo.drama.data.DramaRepository
import com.huangguo.drama.data.ModelCallStats
import com.huangguo.drama.data.StorageUsageReport
import com.huangguo.drama.data.local.AudioHostConfig
import com.huangguo.drama.data.local.CostGovernanceConfig
import com.huangguo.drama.data.local.EpisodeEntity
import com.huangguo.drama.data.local.ProductionProfilePreset
import com.huangguo.drama.data.local.WatchHistoryEntity
import com.huangguo.drama.data.remote.ConnectionTestResult
import com.huangguo.drama.data.remote.PreflightReport
import com.huangguo.drama.data.remote.ProductionPreflightChecker
import com.huangguo.drama.data.remote.ProviderHealthStatus
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.ImageHostConfig
import com.huangguo.drama.domain.model.ImageHostMode
import com.huangguo.drama.domain.model.ImageModelConfig
import com.huangguo.drama.domain.model.ImageProviderType
import com.huangguo.drama.domain.model.LipSyncModelConfig
import com.huangguo.drama.domain.model.LipSyncProviderType
import com.huangguo.drama.domain.model.LlmModelConfig
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.domain.model.TaskLogEntry
import com.huangguo.drama.domain.model.TheaterDramaItem
import com.huangguo.drama.domain.model.TtsModelConfig
import com.huangguo.drama.domain.model.TtsProviderType
import com.huangguo.drama.domain.model.VideoModelConfig
import com.huangguo.drama.domain.model.VideoProviderType
import com.huangguo.drama.media.DeviceCodecDiagnostics
import com.huangguo.drama.media.DeviceCodecReport
import com.huangguo.drama.ui.theme.HuangguoColors
import com.huangguo.drama.work.BackgroundWorkPolicy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Locale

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
    val tabs = listOf("视频 & 体检", "生图 & 图床", "编剧/语音 & 日志")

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
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .padding(horizontal = 16.dp, vertical = 10.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (onBack != null) androidx.compose.material3.TextButton(onClick = onBack) { Text("返回") }
                    Text(
                        text = if (onBack == null) "AI 模型引擎中心" else "工作台引擎与诊断",
                        color = HuangguoColors.TextPrimary,
                        fontSize = 21.sp,
                        fontWeight = FontWeight.ExtraBold
                    )
                }
                Text(
                    text = "全链路体检 · 视频/生图/图床/TTS/口型/编剧 · AES-256-GCM 加密",
                    color = HuangguoColors.TextMuted,
                    fontSize = 11.5.sp
                )
                Spacer(modifier = Modifier.height(10.dp))
                val activeVideoCfg = videoConfigs.firstOrNull { it.providerType.id == activeDefaultProviderId }
                    ?: videoConfigs.firstOrNull()
                val readinessItems = listOf(
                    Triple("视频", activeVideoCfg != null && (activeVideoCfg.providerType == VideoProviderType.LOCAL_DEMO || activeVideoCfg.apiKey.isNotBlank()), 0),
                    Triple("生图", imageConfig.providerType == ImageProviderType.LOCAL_KEYFRAME || imageConfig.apiKey.isNotBlank(), 1),
                    Triple("图床", imageHostConfig.mode == ImageHostMode.LITTERBOX_FREE || imageHostConfig.uploadUrl.isNotBlank(), 1),
                    Triple("编剧", llmConfig.apiKey.isNotBlank(), 2),
                    Triple("配音", ttsConfig.providerType == TtsProviderType.LOCAL_SYNTH_TTS || ttsConfig.apiKey.isNotBlank(), 2),
                    Triple("口型", lipSyncConfig.providerType != LipSyncProviderType.DISABLED && lipSyncConfig.apiKey.isNotBlank(), 2)
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    readinessItems.forEach { (label, ready, targetTab) ->
                        val dotColor = if (ready) HuangguoColors.EmeraldDone else HuangguoColors.FlameOrange
                        val pillBg = if (selectedTab == targetTab) HuangguoColors.AccentSoftBg else HuangguoColors.SurfaceCard
                        val pillBorder = if (selectedTab == targetTab) HuangguoColors.MangoGold.copy(alpha = 0.45f) else HuangguoColors.BorderSubtle
                        Row(
                            modifier = Modifier
                                .clip(RoundedCornerShape(99.dp))
                                .background(pillBg)
                                .border(1.dp, pillBorder, RoundedCornerShape(99.dp))
                                .clickable { selectedTab = targetTab }
                                .padding(horizontal = 10.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(6.dp)
                                    .clip(RoundedCornerShape(99.dp))
                                    .background(dotColor)
                            )
                            Text(
                                text = label,
                                color = HuangguoColors.TextPrimary,
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.Medium
                            )
                        }
                    }
                }
            }

            if (!testNotice.isNullOrBlank()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(HuangguoColors.AccentSoftBg)
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(testNotice.orEmpty(), color = HuangguoColors.MangoGold, fontSize = 12.sp, modifier = Modifier.weight(1f))
                    TextButton(
                        onClick = { testNotice = null },
                        modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    ) {
                        Text("关闭", color = HuangguoColors.TextMuted, fontSize = 12.sp)
                    }
                }
            }

            TabRow(
                selectedTabIndex = selectedTab,
                containerColor = HuangguoColors.SurfaceDark,
                contentColor = HuangguoColors.MangoGold,
                indicator = { positions ->
                    if (selectedTab < positions.size) {
                        TabRowDefaults.SecondaryIndicator(
                            modifier = Modifier.tabIndicatorOffset(positions[selectedTab]),
                            color = HuangguoColors.MangoGold
                        )
                    }
                }
            ) {
                tabs.forEachIndexed { idx, label ->
                    Tab(
                        selected = selectedTab == idx,
                        onClick = { selectedTab = idx },
                        text = {
                            Text(
                                text = label,
                                fontSize = 12.sp,
                                fontWeight = if (selectedTab == idx) FontWeight.Bold else FontWeight.Normal,
                                color = if (selectedTab == idx) HuangguoColors.MangoGold else HuangguoColors.TextSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    )
                }
            }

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
                        ProductionPreflightCard(
                            report = preflightReport,
                            isRunning = isRunningPreflight,
                            isExpanded = isPreflightExpanded,
                            onToggleExpand = { isPreflightExpanded = !isPreflightExpanded },
                            onRunCheck = {
                                if (!isRunningPreflight) {
                                    scope.launch {
                                        isRunningPreflight = true
                                        try {
                                            val routing = withContext(Dispatchers.IO) {
                                                activeProject?.let { ledgerRepository?.projectModelRoutingStore?.getRouting(it.id) }
                                            }
                                            val provider = routing?.videoProviderId.orEmpty().trim()
                                                .ifBlank { activeShots.firstOrNull()?.providerId.orEmpty() }
                                                .ifBlank { activeProject?.defaultProviderId.orEmpty() }
                                                .ifBlank { activeDefaultProviderId }
                                            val base = videoConfigs.firstOrNull { it.providerType.id == provider }
                                                ?: error("未找到项目视频服务配置：$provider")
                                            val primaryVideo = base.copy(
                                                modelName = routing?.videoModelName.orEmpty().trim().ifBlank { base.modelName },
                                                defaultResolution = routing?.videoResolution.orEmpty().trim().ifBlank { base.defaultResolution })
                                            val backups = videoConfigs.filter {
                                                it.providerType.id != primaryVideo.providerType.id
                                            }
                                            val effectiveImage = routing?.imageModelName?.trim()?.takeIf { it.isNotEmpty() }
                                                ?.let { imageConfig.copy(modelName = it) } ?: imageConfig
                                            val effectiveLlm = routing?.llmModelName?.trim()?.takeIf { it.isNotEmpty() }
                                                ?.let { llmConfig.copy(modelName = it) } ?: llmConfig
                                            val effectiveTts = routing?.ttsProviderType?.trim()?.takeIf { it.isNotEmpty() }?.let { raw ->
                                                val resolvedType = TtsProviderType.entries.firstOrNull {
                                                    it.id.equals(raw, ignoreCase = true) || it.name.equals(raw, ignoreCase = true)
                                                } ?: error("项目配音路由已失效：$raw")
                                                if (resolvedType == ttsConfig.providerType) ttsConfig else TtsModelConfig(resolvedType)
                                            } ?: ttsConfig
                                            val effectiveLipSync = routing?.lipSyncProviderType?.trim()?.takeIf { it.isNotEmpty() }?.let { raw ->
                                                val resolvedType = LipSyncProviderType.entries.firstOrNull {
                                                    it.id.equals(raw, ignoreCase = true) || it.name.equals(raw, ignoreCase = true)
                                                } ?: error("项目对口型路由已失效：$raw")
                                                if (resolvedType == lipSyncConfig.providerType) lipSyncConfig else LipSyncModelConfig(resolvedType)
                                            } ?: lipSyncConfig
                                            val episodeEntities = activeEpisodes.map { ep ->
                                                EpisodeEntity(
                                                    id = ep.id,
                                                    projectId = ep.projectId,
                                                    episodeNumber = ep.episodeNumber,
                                                    title = ep.title,
                                                    synopsis = ep.synopsis,
                                                    hookEnding = ep.hookEnding,
                                                    exportedVideoPath = ep.exportedVideoPath,
                                                    exportedAt = ep.exportedAt,
                                                    bgmStyle = ep.bgmStyle,
                                                    burnSubtitles = ep.burnSubtitles,
                                                    storyMemorySummary = ep.storyMemorySummary,
                                                    subtitleStyleId = ep.subtitleStyleId,
                                                    sourceNovelText = ep.sourceNovelText
                                                )
                                            }
                                            val continuityWarningPairs = activeContinuityWarnings.mapNotNull { raw ->
                                                val trimmed = raw.trim()
                                                if (trimmed.isEmpty()) null else "" to trimmed
                                            }
                                            val report = preflightChecker.runPreflightCheck(
                                                videoConfig = primaryVideo,
                                                backupVideoConfigs = backups,
                                                imageConfig = effectiveImage,
                                                ttsConfig = effectiveTts,
                                                lipSyncConfig = effectiveLipSync,
                                                imageHostConfig = imageHostConfig,
                                                llmConfig = effectiveLlm,
                                                probeRemote = true,
                                                project = activeProject,
                                                episodes = episodeEntities,
                                                continuityWarnings = continuityWarningPairs,
                                                shots = activeShots,
                                                circuitBreakerHealths = providerHealthStatuses,
                                                audioHostConfig = audioHostConfig
                                            )
                                            preflightReport = report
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

@Composable
private fun LlmAndLogsTab(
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

internal fun isValidHttpUrl(url: String): Boolean {
    val trimmed = url.trim()
    if (!trimmed.startsWith("http://", ignoreCase = true) && !trimmed.startsWith("https://", ignoreCase = true)) {
        return false
    }
    val afterScheme = trimmed.substringAfter("://")
    return afterScheme.isNotBlank() && !afterScheme.startsWith("/") && !afterScheme.contains(" ")
}
