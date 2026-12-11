package com.huangguo.drama.ui.models

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.imePadding
import androidx.compose.material3.Surface
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PlayArrow
import com.huangguo.drama.ui.components.HuangguoIcons
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.huangguo.drama.data.ActualCostLedgerSummary
import com.huangguo.drama.data.LedgerGroupSummary
import com.huangguo.drama.data.ModelCallStats
import com.huangguo.drama.data.StorageUsageReport
import com.huangguo.drama.data.local.EpisodeEntity
import com.huangguo.drama.data.local.AudioHostConfig
import com.huangguo.drama.data.local.CostGovernanceConfig
import com.huangguo.drama.data.local.ProductionProfilePreset
import com.huangguo.drama.data.local.WatchHistoryEntity
import com.huangguo.drama.data.remote.CircuitState
import com.huangguo.drama.data.remote.ConnectionTestResult
import com.huangguo.drama.data.remote.ProviderHealthStatus
import com.huangguo.drama.data.remote.PreflightCheckItem
import com.huangguo.drama.data.remote.PreflightReport
import com.huangguo.drama.data.remote.PreflightStatus
import com.huangguo.drama.data.remote.ProductionPreflightChecker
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
import com.huangguo.drama.domain.model.TtsModelConfig
import com.huangguo.drama.domain.model.TtsProviderType
import com.huangguo.drama.domain.model.TaskLogEntry
import com.huangguo.drama.domain.model.TheaterDramaItem
import com.huangguo.drama.domain.model.VideoModelConfig
import com.huangguo.drama.domain.model.VideoProviderType
import com.huangguo.drama.media.DeviceCodecDiagnostics
import com.huangguo.drama.media.DeviceCodecReport
import com.huangguo.drama.ui.components.MangoGradientButton
import com.huangguo.drama.ui.theme.HuangguoColors
import com.huangguo.drama.work.BackgroundNetworkPolicy
import com.huangguo.drama.work.BackgroundWorkPolicy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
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
    onSaveVideoConfig: (VideoModelConfig) -> Unit,
    onSetDefaultProvider: (String) -> Unit,
    onTestProvider: suspend (VideoModelConfig) -> ConnectionTestResult,
    onSaveLlmConfig: (LlmModelConfig) -> Unit,
    onClearLogs: () -> Unit,
    onPlayDrama: (TheaterDramaItem) -> Unit,
    onResumeDrama: ((TheaterDramaItem, Int) -> Unit)? = null,
    imageConfig: ImageModelConfig = ImageModelConfig(),
    ttsConfig: TtsModelConfig = TtsModelConfig(),
    lipSyncConfig: LipSyncModelConfig = LipSyncModelConfig(),
    imageHostConfig: ImageHostConfig = ImageHostConfig(),
    onSaveImageConfig: (ImageModelConfig) -> Unit = {},
    onSaveTtsConfig: (TtsModelConfig) -> Unit = {},
    onSaveLipSyncConfig: (LipSyncModelConfig) -> Unit = {},
    onSaveImageHostConfig: (ImageHostConfig) -> Unit = {},
    onProbeLlmConnectivity: (suspend () -> Result<String>)? = null,
    onProbeImageConnectivity: (suspend () -> Result<String>)? = null,
    onClearModelLogs: (suspend () -> Int)? = null,
    onProbeTtsConnectivity: (suspend () -> Result<String>)? = null,
    onProbeImageHostConnectivity: (suspend () -> Result<String>)? = null,
    onInspectStorageUsage: (suspend () -> StorageUsageReport)? = null,
    onCleanupOrphanedTempFiles: (suspend () -> Result<Long>)? = null,
    lastCrashLog: String = "",
    onClearCrashLog: (() -> Unit)? = null,
    onProbeVideoConnectivity: (suspend () -> Result<String>)? = null,
    onProbeLipSyncConnectivity: (suspend () -> Result<String>)? = null,
    modelCallStats: ModelCallStats? = null,
    maxVideoConcurrency: Int = 2,
    onSaveMaxVideoConcurrency: (suspend (Int) -> Unit)? = null,
    onApplyProfilePreset: (suspend (ProductionProfilePreset) -> Result<String>)? = null,
    onExportSanitizedConfig: (suspend () -> String)? = null,
    onImportConfigJson: (suspend (String) -> Result<Int>)? = null,
    backgroundWorkPolicy: BackgroundWorkPolicy = BackgroundWorkPolicy.SAFE_DEFAULT,
    onSaveBackgroundWorkPolicy: (suspend (BackgroundWorkPolicy) -> Unit)? = null,
    ledgerSummary: ActualCostLedgerSummary? = null,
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
    onSaveAudioHostConfig: (AudioHostConfig) -> Unit = {},
    costGovernanceConfig: CostGovernanceConfig = CostGovernanceConfig(),
    onSaveCostGovernanceConfig: (CostGovernanceConfig) -> Unit = {},
    encryptedBackupState: Wave8EncryptedBackupUiState = Wave8EncryptedBackupUiState(),
    onExportEncryptedConfig: (CharArray) -> Unit = {},
    onImportEncryptedConfig: (CharArray) -> Unit = {},
    storageAndDiagnosticsState: Wave8StorageAndDiagnosticsUiState = Wave8StorageAndDiagnosticsUiState(),
    onScanOrphanedStorage: () -> Unit = {},
    onCleanupOrphanedStorage: () -> Unit = {},
    onExportDiagnosticBundle: () -> Unit = {}
) {
    val scope = rememberCoroutineScope()
    var selectedTab by remember { mutableIntStateOf(0) }
    val tabs = listOf("视频 & 体检", "生图 & 图床", "编剧/语音 & 日志")

    var editingProvider by remember { mutableStateOf<VideoModelConfig?>(null) }
    var testNotice by remember { mutableStateOf<String?>(null) }
    var testingProviders by remember { mutableStateOf(emptySet<String>()) }
    val preflightChecker = remember { ProductionPreflightChecker() }
    var preflightReport by remember { mutableStateOf<PreflightReport?>(null) }
    var deviceCodecReport by remember { mutableStateOf<DeviceCodecReport?>(null) }
    var isRunningPreflight by remember { mutableStateOf(false) }
    var isPreflightExpanded by remember { mutableStateOf(false) }
    var isProbingVideoEngine by remember { mutableStateOf(false) }
    var selectedConcurrency by remember(maxVideoConcurrency) { mutableIntStateOf(maxVideoConcurrency.coerceIn(1, 3)) }
    var isApplyingPreset by remember { mutableStateOf(false) }
    var isConfigTransferExpanded by remember { mutableStateOf(false) }
    var configTransferJson by remember { mutableStateOf("") }
    var isConfigTransferBusy by remember { mutableStateOf(false) }
    val hubClipboard = LocalClipboardManager.current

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
            Text(
                text = "AI 模型引擎中心",
                color = HuangguoColors.TextPrimary,
                fontSize = 21.sp,
                fontWeight = FontWeight.ExtraBold
            )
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
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(16.dp))
                            .background(HuangguoColors.SurfaceCard)
                            .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(16.dp))
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "一键生产档位",
                                color = HuangguoColors.TextPrimary,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = if (isApplyingPreset) "切换中..." else "按场景快速配置",
                                color = HuangguoColors.TextMuted,
                                fontSize = 11.sp
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            ProductionProfilePreset.entries.forEach { preset ->
                                val isCinema = preset == ProductionProfilePreset.CINEMA_PRODUCTION
                                Column(
                                    modifier = Modifier
                                        .weight(1f)
                                        .clip(RoundedCornerShape(12.dp))
                                        .background(if (isCinema) HuangguoColors.AccentSoftBg else HuangguoColors.InsetSurface)
                                        .border(
                                            1.dp,
                                            if (isCinema) HuangguoColors.MangoGold.copy(alpha = 0.45f) else HuangguoColors.BorderSubtle,
                                            RoundedCornerShape(12.dp)
                                        )
                                        .clickable(enabled = !isApplyingPreset) {
                                            val applier = onApplyProfilePreset
                                            if (applier == null) {
                                                testNotice = "当前环境暂未接入生产档位切换服务"
                                            } else {
                                                scope.launch {
                                                    isApplyingPreset = true
                                                    try {
                                                        applier(preset).onSuccess { msg ->
                                                            selectedConcurrency = if (preset == ProductionProfilePreset.DRAFT_LOW_COST) 1 else 3
                                                            testNotice = msg
                                                        }.onFailure { err ->
                                                            testNotice = "切换档位失败：${err.message ?: "未知错误"}"
                                                        }
                                                    } catch (e: CancellationException) {
                                                        throw e
                                                    } catch (e: Exception) {
                                                        testNotice = "切换档位异常：${e.message ?: "未知错误"}"
                                                    } finally {
                                                        isApplyingPreset = false
                                                    }
                                                }
                                            }
                                        }
                                        .padding(horizontal = 10.dp, vertical = 9.dp),
                                    verticalArrangement = Arrangement.spacedBy(3.dp)
                                ) {
                                    Text(
                                        text = preset.label,
                                        color = if (isCinema) HuangguoColors.MangoGold else HuangguoColors.TextPrimary,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Bold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = preset.description,
                                        color = HuangguoColors.TextSecondary,
                                        fontSize = 10.sp,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }

                        // Inline Expandable Config Export / Import
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(HuangguoColors.InsetSurface)
                                .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(10.dp))
                                .clickable { isConfigTransferExpanded = !isConfigTransferExpanded }
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "配置脱敏导出 / 导入",
                                color = HuangguoColors.TextPrimary,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = if (isConfigTransferExpanded) "收起" else "展开",
                                color = HuangguoColors.MangoGold,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }

                        if (isConfigTransferExpanded) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(HuangguoColors.InsetSurface)
                                    .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(12.dp))
                                    .padding(10.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .weight(1f)
                                            .clip(RoundedCornerShape(10.dp))
                                            .background(HuangguoColors.InfoSoftBg)
                                            .border(1.dp, HuangguoColors.SkyProcessing.copy(alpha = 0.4f), RoundedCornerShape(10.dp))
                                            .clickable(enabled = !isConfigTransferBusy) {
                                                val exporter = onExportSanitizedConfig
                                                if (exporter == null) {
                                                    testNotice = "当前环境暂未接入配置导出服务"
                                                } else {
                                                    scope.launch {
                                                        isConfigTransferBusy = true
                                                        try {
                                                            val json = exporter()
                                                            configTransferJson = json
                                                            hubClipboard.setText(AnnotatedString(json))
                                                            testNotice = "已导出脱敏配置并复制到剪贴板"
                                                        } catch (e: CancellationException) {
                                                            throw e
                                                        } catch (e: Exception) {
                                                            testNotice = "导出配置失败：${e.message ?: "未知错误"}"
                                                        } finally {
                                                            isConfigTransferBusy = false
                                                        }
                                                    }
                                                }
                                            }
                                            .padding(vertical = 8.dp),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text(
                                            text = "导出脱敏配置",
                                            color = HuangguoColors.SkyProcessing,
                                            fontSize = 11.5.sp,
                                            fontWeight = FontWeight.Bold
                                        )
                                    }
                                    Box(
                                        modifier = Modifier
                                            .weight(1f)
                                            .clip(RoundedCornerShape(10.dp))
                                            .background(HuangguoColors.AccentSoftBg)
                                            .border(1.dp, HuangguoColors.MangoGold.copy(alpha = 0.4f), RoundedCornerShape(10.dp))
                                            .clickable(enabled = !isConfigTransferBusy) {
                                                val importer = onImportConfigJson
                                                val raw = configTransferJson.trim()
                                                if (importer == null) {
                                                    testNotice = "当前环境暂未接入配置导入服务"
                                                } else if (raw.isBlank()) {
                                                    testNotice = "请先粘贴要导入的配置 JSON"
                                                } else {
                                                    scope.launch {
                                                        isConfigTransferBusy = true
                                                        try {
                                                            importer(raw).onSuccess { count ->
                                                                testNotice = "已成功导入 $count 项引擎配置"
                                                            }.onFailure { err ->
                                                                testNotice = "导入配置失败：${err.message ?: "JSON 无效"}"
                                                            }
                                                        } catch (e: CancellationException) {
                                                            throw e
                                                        } catch (e: Exception) {
                                                            testNotice = "导入配置异常：${e.message ?: "未知错误"}"
                                                        } finally {
                                                            isConfigTransferBusy = false
                                                        }
                                                    }
                                                }
                                            }
                                            .padding(vertical = 8.dp),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text(
                                            text = "导入配置 JSON",
                                            color = HuangguoColors.MangoGold,
                                            fontSize = 11.5.sp,
                                            fontWeight = FontWeight.Bold
                                        )
                                    }
                                }
                                OutlinedTextField(
                                    value = configTransferJson,
                                    onValueChange = { configTransferJson = it },
                                    label = { Text("引擎配置 JSON（脱敏）") },
                                    minLines = 2,
                                    maxLines = 5,
                                    colors = hubFieldColors(),
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                        }
                    }
                }

                item(key = "video_engine_probe_and_concurrency_card") {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(16.dp))
                            .background(HuangguoColors.SurfaceCard)
                            .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(16.dp))
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "视频引擎连通性与并发限流",
                                    color = HuangguoColors.TextPrimary,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Bold
                                )
                                Text(
                                    text = "控制多镜并行生成数，防止云端接口触发 429 限流",
                                    color = HuangguoColors.TextMuted,
                                    fontSize = 11.sp
                                )
                            }
                            Spacer(modifier = Modifier.width(8.dp))
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp)
                            ) {
                                Text(
                                    text = "并发限流：",
                                    color = HuangguoColors.TextSecondary,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                                listOf(1, 2, 3).forEach { level ->
                                    val selected = selectedConcurrency == level
                                    Text(
                                        text = "$level",
                                        color = if (selected) Color.White else HuangguoColors.TextSecondary,
                                        fontSize = 11.5.sp,
                                        fontWeight = FontWeight.Bold,
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(8.dp))
                                            .background(if (selected) HuangguoColors.MangoGold else HuangguoColors.SurfaceElevated)
                                            .border(
                                                1.dp,
                                                if (selected) HuangguoColors.MangoGold else HuangguoColors.BorderSubtle,
                                                RoundedCornerShape(8.dp)
                                            )
                                            .clickable {
                                                selectedConcurrency = level
                                                val saver = onSaveMaxVideoConcurrency
                                                if (saver != null) {
                                                    scope.launch {
                                                        try {
                                                            saver(level)
                                                            testNotice = "已保存视频并发限流：$level 路"
                                                        } catch (e: CancellationException) {
                                                            throw e
                                                        } catch (e: Exception) {
                                                            testNotice = "保存并发限流失败：${e.message ?: "未知错误"}"
                                                        }
                                                    }
                                                } else {
                                                    testNotice = "视频并发限流已切换为 $level 路"
                                                }
                                            }
                                            .padding(horizontal = 10.dp, vertical = 5.dp)
                                    )
                                }
                            }
                        }

                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(if (isProbingVideoEngine) HuangguoColors.SurfaceElevated else HuangguoColors.InfoSoftBg)
                                .border(
                                    1.dp,
                                    if (isProbingVideoEngine) HuangguoColors.BorderSubtle else HuangguoColors.SkyProcessing.copy(alpha = 0.4f),
                                    RoundedCornerShape(12.dp)
                                )
                                .clickable(enabled = !isProbingVideoEngine) {
                                    val probe = onProbeVideoConnectivity
                                    if (probe == null) {
                                        testNotice = "当前环境暂未接入视频引擎连通性探测服务"
                                    } else {
                                        scope.launch {
                                            isProbingVideoEngine = true
                                            testNotice = "正在测试当前默认视频引擎连通性..."
                                            try {
                                                probe().onSuccess { msg ->
                                                    testNotice = "视频引擎连通性正常：$msg"
                                                }.onFailure { err ->
                                                    testNotice = "视频引擎连通性失败：${err.message ?: "请检查 API Key 与端点地址"}"
                                                }
                                            } catch (e: CancellationException) {
                                                throw e
                                            } catch (e: Exception) {
                                                testNotice = "视频引擎连通性异常：${e.message ?: "连接失败"}"
                                            } finally {
                                                isProbingVideoEngine = false
                                            }
                                        }
                                    }
                                }
                                .padding(vertical = 10.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = if (isProbingVideoEngine) "视频引擎连通性测试中..." else "测试视频引擎连通性",
                                color = if (isProbingVideoEngine) HuangguoColors.TextMuted else HuangguoColors.SkyProcessing,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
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
                                        val primaryVideo = videoConfigs.firstOrNull {
                                            it.providerType.id == activeDefaultProviderId
                                        } ?: videoConfigs.firstOrNull()
                                            ?: VideoModelConfig(VideoProviderType.LOCAL_DEMO)
                                        val backups = videoConfigs.filter {
                                            it.providerType.id != primaryVideo.providerType.id
                                        }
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
                                            imageConfig = imageConfig,
                                            ttsConfig = ttsConfig,
                                            lipSyncConfig = lipSyncConfig,
                                            imageHostConfig = imageHostConfig,
                                            llmConfig = llmConfig,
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
                    val hasUnhealthy = providerHealthStatuses.any { it.state != CircuitState.CLOSED }
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(16.dp))
                            .background(HuangguoColors.SurfaceCard)
                            .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(16.dp))
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "视频引擎健康与熔断状态",
                                    color = HuangguoColors.TextPrimary,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Bold
                                )
                                Text(
                                    text = "连续失败自动熔断冷却，避免无效重试消耗配额",
                                    color = HuangguoColors.TextMuted,
                                    fontSize = 11.sp
                                )
                            }
                            if (hasUnhealthy) {
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = "全部重置",
                                    color = HuangguoColors.MangoGold,
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(HuangguoColors.AccentSoftBg)
                                        .border(1.dp, HuangguoColors.MangoGold.copy(alpha = 0.4f), RoundedCornerShape(8.dp))
                                        .clickable {
                                            onResetProviderCircuit(null)
                                            testNotice = "已重置全部视频引擎熔断状态"
                                        }
                                        .padding(horizontal = 10.dp, vertical = 5.dp)
                                )
                            }
                        }

                        if (providerHealthStatuses.isEmpty()) {
                            Text(
                                text = "全部视频引擎运行健康，暂无熔断记录",
                                color = HuangguoColors.TextMuted,
                                fontSize = 11.5.sp
                            )
                        } else {
                            providerHealthStatuses.forEach { status ->
                                val providerLabel = VideoProviderType.entries
                                    .firstOrNull { it.id == status.providerId }?.displayName
                                    ?: status.providerId
                                val (badgeBg, badgeColor) = when (status.state) {
                                    CircuitState.CLOSED -> HuangguoColors.SuccessSoftBg to HuangguoColors.EmeraldDone
                                    CircuitState.HALF_OPEN -> HuangguoColors.WarningSoftBg to HuangguoColors.WarningInk
                                    CircuitState.OPEN -> HuangguoColors.ErrorSoftBg to HuangguoColors.ErrorInk
                                }
                                val cooldownSec = ((status.remainingCooldownMs.coerceAtLeast(0L) + 999L) / 1000L)
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(HuangguoColors.InsetSurface)
                                        .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(10.dp))
                                        .padding(horizontal = 10.dp, vertical = 8.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(
                                        modifier = Modifier.weight(1f).padding(end = 8.dp),
                                        verticalArrangement = Arrangement.spacedBy(3.dp)
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            Text(
                                                text = providerLabel,
                                                color = HuangguoColors.TextPrimary,
                                                fontSize = 12.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier.weight(1f, fill = false)
                                            )
                                            Text(
                                                text = status.state.label,
                                                color = badgeColor,
                                                fontSize = 10.sp,
                                                fontWeight = FontWeight.Bold,
                                                modifier = Modifier
                                                    .clip(RoundedCornerShape(6.dp))
                                                    .background(badgeBg)
                                                    .padding(horizontal = 6.dp, vertical = 2.dp)
                                            )
                                        }
                                        if (status.consecutiveFailures > 0 || cooldownSec > 0L) {
                                            val cooldownPart = if (cooldownSec > 0L) " · 剩余冷却 ${cooldownSec}s" else ""
                                            Text(
                                                text = "连续失败 ${status.consecutiveFailures} 次$cooldownPart",
                                                color = HuangguoColors.TextSecondary,
                                                fontSize = 10.5.sp
                                            )
                                        }
                                        if (status.lastError.isNotBlank() && status.state != CircuitState.CLOSED) {
                                            Text(
                                                text = status.lastError,
                                                color = HuangguoColors.ErrorInk,
                                                fontSize = 10.sp,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                    }
                                    if (status.state != CircuitState.CLOSED) {
                                        Text(
                                            text = "重置",
                                            color = HuangguoColors.MangoGold,
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.Bold,
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(8.dp))
                                                .background(HuangguoColors.AccentSoftBg)
                                                .border(1.dp, HuangguoColors.MangoGold.copy(alpha = 0.35f), RoundedCornerShape(8.dp))
                                                .clickable {
                                                    onResetProviderCircuit(status.providerId)
                                                    testNotice = "已重置「$providerLabel」熔断状态"
                                                }
                                                .padding(horizontal = 9.dp, vertical = 5.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
                items(videoConfigs, key = { it.providerType.id }) { cfg ->
                    val isDefault = cfg.providerType.id == activeDefaultProviderId
                    val isReady = cfg.isReadyForRemote()
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(16.dp))
                            .background(HuangguoColors.SurfaceCard)
                            .border(
                                1.dp,
                                if (isDefault) HuangguoColors.MangoGold else HuangguoColors.BorderSubtle,
                                RoundedCornerShape(16.dp)
                            )
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                                Box(
                                    modifier = Modifier
                                        .size(10.dp)
                                        .clip(CircleShape)
                                        .background(if (isReady) HuangguoColors.EmeraldDone else HuangguoColors.MangoAmber)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = cfg.providerType.displayName,
                                    color = HuangguoColors.TextPrimary,
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                            if (isDefault) {
                                Text(
                                    text = "当前默认",
                                    color = Color.White,
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.ExtraBold,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(HuangguoColors.MangoGold)
                                        .padding(horizontal = 8.dp, vertical = 3.dp)
                                )
                            }
                        }

                        Text(cfg.providerType.description, color = HuangguoColors.TextSecondary, fontSize = 12.sp)

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(HuangguoColors.SurfaceDark)
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("模型：${cfg.modelName}", color = HuangguoColors.TextPrimary, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text("端点：${cfg.baseUrl}", color = HuangguoColors.TextMuted, fontSize = 10.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            if (cfg.providerType.requiresApiKey) {
                                Text(
                                    text = "Key: ${cfg.maskedKey()}",
                                    color = if (isReady) HuangguoColors.EmeraldDone else HuangguoColors.MangoGold,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            if (!isDefault) {
                                Text(
                                    text = "设为默认",
                                    color = HuangguoColors.TextPrimary,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(HuangguoColors.SurfaceElevated)
                                        .clickable { onSetDefaultProvider(cfg.providerType.id) }
                                        .padding(horizontal = 12.dp, vertical = 8.dp)
                                )
                            }
                            Row(
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(HuangguoColors.AccentSoftBg)
                                    .border(1.dp, HuangguoColors.MangoGold.copy(alpha = 0.4f), RoundedCornerShape(10.dp))
                                    .clickable { editingProvider = cfg }
                                    .padding(horizontal = 12.dp, vertical = 8.dp),
                                horizontalArrangement = Arrangement.Center,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(HuangguoIcons.Key, contentDescription = null, tint = HuangguoColors.MangoGold, modifier = Modifier.size(14.dp))
                                Spacer(modifier = Modifier.width(5.dp))
                                Text("配置 Key / 模型", color = HuangguoColors.MangoGold, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                            }
                            val isTesting = cfg.providerType.id in testingProviders
                            Text(
                                text = if (isTesting) "测试中..." else "测试连通",
                                color = if (isTesting) HuangguoColors.TextMuted else HuangguoColors.SkyProcessing,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(if (isTesting) HuangguoColors.SurfaceElevated else HuangguoColors.InfoSoftBg)
                                    .clickable(enabled = !isTesting) {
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
                                    .padding(horizontal = 12.dp, vertical = 8.dp)
                            )
                        }
                    }
                }
                item(key = "device_codec_diagnostics_card") {
                    DeviceCodecDiagnosticsCard(
                        report = deviceCodecReport,
                        onRunProbe = {
                            val probed = DeviceCodecDiagnostics.probeDeviceCodecs()
                            deviceCodecReport = probed
                            testNotice = "本机编解码体检完成：${probed.summaryText}"
                        }
                    )
                }
                item(key = "wave8_audio_host_card") {
                    Wave8AudioHostConfigCard(
                        config = audioHostConfig,
                        onSaveAudioHostConfig = {
                            onSaveAudioHostConfig(it)
                            testNotice = "公网音频托管配置已保存"
                        }
                    )
                }
                item(key = "wave8_cost_governance_card") {
                    Wave8CostGovernanceAndBreakerCard(
                        costConfig = costGovernanceConfig,
                        providerStatuses = providerHealthStatuses,
                        onSaveCostGovernanceConfig = {
                            onSaveCostGovernanceConfig(it)
                            testNotice = "预算治理配置已保存"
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
                onSaveImage = {
                    onSaveImageConfig(it)
                    testNotice = "文生图关键帧配置已保存"
                },
                onSaveImageHost = onSaveImageHostConfig,
                onNotice = { testNotice = it },
                onProbeImageConnectivity = onProbeImageConnectivity,
                onProbeImageHostConnectivity = onProbeImageHostConnectivity
            )

            else -> LlmAndLogsTab(
                llmConfig = llmConfig,
                imageConfig = imageConfig,
                ttsConfig = ttsConfig,
                lipSyncConfig = lipSyncConfig,
                imageHostConfig = imageHostConfig,
                taskLogs = taskLogs,
                followedDramas = followedDramas,
                allDramas = allDramas,
                watchHistory = watchHistory,
                onPlayDrama = onPlayDrama,
                onResumeDrama = { drama, epNum ->
                    onResumeDrama?.invoke(drama, epNum) ?: onPlayDrama(drama)
                },
                onSaveLlm = {
                    onSaveLlmConfig(it)
                    testNotice = "AI 编剧模型配置已加密保存"
                },
                onSaveImage = {
                    onSaveImageConfig(it)
                    testNotice = "文生图关键帧配置已保存"
                },
                onSaveTts = {
                    onSaveTtsConfig(it)
                    testNotice = "分角色配音 TTS 配置已保存"
                },
                onSaveLipSync = onSaveLipSyncConfig,
                onSaveImageHost = onSaveImageHostConfig,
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
private fun ProductionPreflightCard(
    report: PreflightReport?,
    isRunning: Boolean,
    isExpanded: Boolean,
    onToggleExpand: () -> Unit,
    onRunCheck: () -> Unit
) {
    val borderColor = when {
        report == null -> HuangguoColors.BorderSubtle
        report.items.any { it.status == PreflightStatus.ERROR } -> HuangguoColors.CrimsonHot.copy(alpha = 0.65f)
        report.readyForCloudProduction -> HuangguoColors.EmeraldDone.copy(alpha = 0.65f)
        else -> HuangguoColors.MangoGold.copy(alpha = 0.55f)
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(HuangguoColors.SurfaceCard)
            .border(1.dp, borderColor, RoundedCornerShape(16.dp))
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = HuangguoIcons.Speed,
                        contentDescription = null,
                        tint = HuangguoColors.MangoGold,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "全链路联调体检",
                        color = HuangguoColors.TextPrimary,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
                Text(
                    text = if (report == null) {
                        "一键诊断编剧/生图/视频容灾/TTS/图床/对口型/提示词过审与跨集连续性"
                    } else {
                        "综合评分 ${report.overallScore}/100 · ${if (report.readyForCloudProduction) "云端出片就绪" else "本地演练/待修复"}"
                    },
                    color = HuangguoColors.TextSecondary,
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = if (isRunning) "体检中..." else "一键全链路体检",
                color = if (isRunning) HuangguoColors.TextMuted else Color.White,
                fontSize = 11.sp,
                fontWeight = FontWeight.ExtraBold,
                modifier = Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .background(if (isRunning) HuangguoColors.SurfaceElevated else HuangguoColors.MangoGold)
                    .clickable(enabled = !isRunning) { onRunCheck() }
                    .padding(horizontal = 10.dp, vertical = 7.dp)
            )
        }

        if (report != null) {
            val scoreColor = when {
                report.overallScore >= 85 && report.readyForCloudProduction -> HuangguoColors.EmeraldDone
                report.items.any { it.status == PreflightStatus.ERROR } -> HuangguoColors.CrimsonHot
                else -> HuangguoColors.MangoGold
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(HuangguoColors.SurfaceDark)
                    .clickable { onToggleExpand() }
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f)
                ) {
                    Text(
                        text = "${report.overallScore}分",
                        color = scoreColor,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.ExtraBold
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = report.summary,
                        color = HuangguoColors.TextPrimary,
                        fontSize = 11.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = if (isExpanded) "收起详情" else "展开详情",
                    color = HuangguoColors.SkyProcessing,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }

            if (isExpanded) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    report.items.forEach { item ->
                        PreflightCheckItemRow(item = item)
                    }
                }
            }
        }
    }
}

@Composable
private fun PreflightCheckItemRow(item: PreflightCheckItem) {
    val (badgeText, badgeColor, badgeBg) = when (item.status) {
        PreflightStatus.READY -> Triple("就绪", HuangguoColors.EmeraldDone, HuangguoColors.SuccessSoftBg)
        PreflightStatus.LOCAL_FALLBACK -> Triple("本地兜底", HuangguoColors.SkyProcessing, HuangguoColors.InfoSoftBg)
        PreflightStatus.WARN -> Triple("需注意", HuangguoColors.MangoGold, HuangguoColors.WarningSoftBg)
        PreflightStatus.ERROR -> Triple("错误", HuangguoColors.CrimsonHot, HuangguoColors.ErrorSoftBg)
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(HuangguoColors.SurfaceDark)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "${item.stage} · ${item.providerName}",
                color = HuangguoColors.TextPrimary,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            Spacer(modifier = Modifier.width(6.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                if (item.latencyMs > 0L) {
                    Text(
                        text = "${item.latencyMs}ms",
                        color = HuangguoColors.TextMuted,
                        fontSize = 10.sp
                    )
                }
                Text(
                    text = badgeText,
                    color = badgeColor,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(badgeBg)
                        .padding(horizontal = 6.dp, vertical = 2.dp)
                )
            }
        }
        Text(
            text = item.detail,
            color = HuangguoColors.TextSecondary,
            fontSize = 11.sp
        )
        if (item.actionHint.isNotBlank()) {
            Text(
                text = "建议：${item.actionHint}",
                color = if (item.status == PreflightStatus.ERROR) HuangguoColors.CrimsonHot else HuangguoColors.MangoGold,
                fontSize = 10.sp
            )
        }
    }
}


@Composable
private fun ImageAndHostTab(
    imageConfig: ImageModelConfig,
    imageHostConfig: ImageHostConfig,
    onSaveImage: (ImageModelConfig) -> Unit,
    onSaveImageHost: (ImageHostConfig) -> Unit,
    onNotice: (String) -> Unit,
    onProbeImageConnectivity: (suspend () -> Result<String>)? = null,
    onProbeImageHostConnectivity: (suspend () -> Result<String>)? = null
) {
    val scope = rememberCoroutineScope()
    var isProbingImage by remember { mutableStateOf(false) }
    var isProbingImageHost by remember { mutableStateOf(false) }
    var imgProvider by remember(imageConfig) { mutableStateOf(imageConfig.providerType) }
    var imgBaseUrl by remember(imageConfig) { mutableStateOf(imageConfig.baseUrl) }
    var imgModel by remember(imageConfig) { mutableStateOf(imageConfig.modelName) }
    var imgKey by remember(imageConfig) { mutableStateOf(imageConfig.apiKey) }
    var imgSize by remember(imageConfig) { mutableStateOf(imageConfig.size.ifBlank { "720x1280" }) }

    var hostMode by remember(imageHostConfig) { mutableStateOf(imageHostConfig.mode) }
    var hostUploadUrl by remember(imageHostConfig) { mutableStateOf(imageHostConfig.uploadUrl) }
    var hostKey by remember(imageHostConfig) { mutableStateOf(imageHostConfig.apiKey) }
    var hostPublicUrlOverride by remember(imageHostConfig) { mutableStateOf(imageHostConfig.publicUrlOverride) }

    val imageReadyBadge = when {
        imageConfig.providerType == ImageProviderType.LOCAL_KEYFRAME -> "本地关键帧兜底"
        imageConfig.apiKey.isNotBlank() -> "云端生图已配置"
        else -> "待填 API Key"
    }
    val imageReadyColor = when {
        imageConfig.providerType == ImageProviderType.LOCAL_KEYFRAME -> HuangguoColors.MangoGold
        imageConfig.apiKey.isNotBlank() -> HuangguoColors.EmeraldDone
        else -> HuangguoColors.FlameOrange
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item(key = "image_model_card") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(HuangguoColors.SurfaceCard)
                    .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(16.dp))
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "分镜文生图关键帧模型 (T2I → I2V)",
                        color = HuangguoColors.TextPrimary,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.weight(1f)
                    )
                    Text(
                        text = imageReadyBadge,
                        color = imageReadyColor,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(imageReadyColor.copy(alpha = 0.14f))
                            .padding(horizontal = 8.dp, vertical = 3.dp)
                    )
                }
                Text(
                    text = "用于角色定妆照、场景概念图与分镜首帧生成；未填写 Key 时自动降级本地演练关键帧。",
                    color = HuangguoColors.TextMuted,
                    fontSize = 11.sp
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    ImageProviderType.entries.forEach { p ->
                        val active = p == imgProvider
                        Text(
                            text = when (p) {
                                ImageProviderType.OPENAI_COMPAT -> "Seedream/Flux (OpenAI兼容)"
                                ImageProviderType.DASHSCOPE_WANX_IMG -> "通义万相生图"
                                ImageProviderType.LOCAL_KEYFRAME -> "本地关键帧"
                            },
                            color = if (active) Color.White else HuangguoColors.TextSecondary,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .background(if (active) HuangguoColors.MangoGold else HuangguoColors.SurfaceElevated)
                                .clickable {
                                    imgProvider = p
                                    imgBaseUrl = p.defaultBaseUrl
                                    imgModel = p.defaultModel
                                }
                                .padding(horizontal = 10.dp, vertical = 6.dp)
                        )
                    }
                }
                if (imgProvider != ImageProviderType.LOCAL_KEYFRAME) {
                    OutlinedTextField(
                        value = imgBaseUrl,
                        onValueChange = { imgBaseUrl = it },
                        label = { Text("文生图 Base URL") },
                        singleLine = true,
                        colors = hubFieldColors(),
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = imgModel,
                        onValueChange = { imgModel = it },
                        label = { Text("文生图 Model ID") },
                        singleLine = true,
                        colors = hubFieldColors(),
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = imgKey,
                        onValueChange = { imgKey = it },
                        label = { Text("文生图 API Key") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        colors = hubFieldColors(),
                        modifier = Modifier.fillMaxWidth()
                    )
                    Text("出图分辨率 (9:16 竖屏推荐 720x1280 / 1024x1792)", color = HuangguoColors.TextSecondary, fontSize = 11.sp)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        listOf("720x1280", "1024x1792", "1080x1920", "1024x1024").forEach { presetSize ->
                            val selected = imgSize.equals(presetSize, ignoreCase = true)
                            Text(
                                text = presetSize,
                                color = if (selected) Color.White else HuangguoColors.TextSecondary,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(if (selected) HuangguoColors.MangoGold else HuangguoColors.SurfaceElevated)
                                    .clickable { imgSize = presetSize }
                                    .padding(horizontal = 10.dp, vertical = 5.dp)
                            )
                        }
                    }
                    OutlinedTextField(
                        value = imgSize,
                        onValueChange = { imgSize = it },
                        label = { Text("自定义分辨率 (如 720x1280)") },
                        singleLine = true,
                        colors = hubFieldColors(),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                MangoGradientButton(
                    text = "保存文生图配置",
                    onClick = {
                        val trimmedUrl = imgBaseUrl.trim()
                        val trimmedModel = imgModel.trim()
                        val trimmedSize = imgSize.trim().ifBlank { "720x1280" }
                        if (imgProvider != ImageProviderType.LOCAL_KEYFRAME && !isValidHttpUrl(trimmedUrl)) {
                            onNotice("文生图 Base URL 必须以 http:// 或 https:// 开头")
                        } else if (imgProvider != ImageProviderType.LOCAL_KEYFRAME && trimmedModel.isBlank()) {
                            onNotice("文生图 Model ID 不能为空")
                        } else {
                            onSaveImage(
                                imageConfig.copy(
                                    providerType = imgProvider,
                                    baseUrl = trimmedUrl,
                                    modelName = trimmedModel,
                                    apiKey = imgKey.trim(),
                                    size = trimmedSize
                                )
                            )
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                )
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(if (isProbingImage) HuangguoColors.SurfaceElevated else HuangguoColors.InfoSoftBg)
                        .border(
                            1.dp,
                            if (isProbingImage) HuangguoColors.BorderSubtle else HuangguoColors.SkyProcessing.copy(alpha = 0.4f),
                            RoundedCornerShape(12.dp)
                        )
                        .clickable(enabled = !isProbingImage) {
                            val probe = onProbeImageConnectivity
                            if (probe == null) {
                                onNotice("当前环境暂未接入生图连通性探测服务")
                            } else {
                                scope.launch {
                                    isProbingImage = true
                                    onNotice("正在测试文生图模型连通性...")
                                    try {
                                        probe().onSuccess { msg ->
                                            onNotice("生图连通性正常：$msg")
                                        }.onFailure { err ->
                                            onNotice("生图连通性失败：${err.message ?: "请检查 API Key 与端点地址"}")
                                        }
                                    } catch (e: CancellationException) {
                                        throw e
                                    } catch (e: Exception) {
                                        onNotice("生图连通性异常：${e.message ?: "连接失败"}")
                                    } finally {
                                        isProbingImage = false
                                    }
                                }
                            }
                        }
                        .padding(vertical = 10.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = if (isProbingImage) "生图连通性测试中..." else "测试生图连通性",
                        color = if (isProbingImage) HuangguoColors.TextMuted else HuangguoColors.SkyProcessing,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }

        item(key = "image_host_card") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(HuangguoColors.SurfaceCard)
                    .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(16.dp))
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text("图床上传网关 (本地首尾帧 / 干声公网直传)", color = HuangguoColors.TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    listOf(
                        ImageHostMode.LITTERBOX_FREE to "免配置免费图床(24h)",
                        ImageHostMode.PRESIGNED_PUT to "OSS·COS预签名PUT",
                        ImageHostMode.CUSTOM_MULTIPART to "自定义Multipart"
                    ).forEach { (mode, label) ->
                        val active = mode == hostMode
                        Text(
                            text = label,
                            color = if (active) Color.White else HuangguoColors.TextSecondary,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .background(if (active) HuangguoColors.MangoGold else HuangguoColors.SurfaceElevated)
                                .clickable { hostMode = mode }
                                .padding(horizontal = 10.dp, vertical = 5.dp)
                        )
                    }
                }
                when (hostMode) {
                    ImageHostMode.LITTERBOX_FREE -> {
                        Text(
                            text = "免 Key 开箱即用：自动上传本地首尾帧/参考图与干声至免费临时图床（24小时有效），无需填写 URL 或 API Key，直接点击下方保存即可启用。",
                            color = HuangguoColors.WarningInk,
                            fontSize = 11.sp
                        )
                    }
                    ImageHostMode.PRESIGNED_PUT -> {
                        OutlinedTextField(
                            value = hostUploadUrl,
                            onValueChange = { hostUploadUrl = it },
                            label = { Text("预签名 PUT URL") },
                            singleLine = true,
                            colors = hubFieldColors(),
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            value = hostPublicUrlOverride,
                            onValueChange = { hostPublicUrlOverride = it },
                            label = { Text("公网访问 URL（留空自动去参）") },
                            singleLine = true,
                            colors = hubFieldColors(),
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    ImageHostMode.CUSTOM_MULTIPART -> {
                        OutlinedTextField(
                            value = hostUploadUrl,
                            onValueChange = { hostUploadUrl = it },
                            label = { Text("图床上传 URL (用于本地首尾帧转公网URL)") },
                            singleLine = true,
                            colors = hubFieldColors(),
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            value = hostKey,
                            onValueChange = { hostKey = it },
                            label = { Text("图床 API Key (选填)") },
                            singleLine = true,
                            visualTransformation = PasswordVisualTransformation(),
                            colors = hubFieldColors(),
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
                MangoGradientButton(
                    text = "保存图床配置",
                    onClick = {
                        val trimmedHostUrl = hostUploadUrl.trim()
                        val trimmedPublicUrl = hostPublicUrlOverride.trim()
                        when (hostMode) {
                            ImageHostMode.LITTERBOX_FREE -> {
                                onSaveImageHost(
                                    imageHostConfig.copy(
                                        mode = ImageHostMode.LITTERBOX_FREE,
                                        uploadUrl = trimmedHostUrl,
                                        apiKey = hostKey.trim(),
                                        publicUrlOverride = trimmedPublicUrl
                                    )
                                )
                                onNotice("已启用免配置免费图床(24h)")
                            }
                            ImageHostMode.PRESIGNED_PUT -> {
                                if (!isValidHttpUrl(trimmedHostUrl)) {
                                    onNotice("预签名 PUT URL 必须以 http:// 或 https:// 开头")
                                } else if (trimmedPublicUrl.isNotBlank() && !isValidHttpUrl(trimmedPublicUrl)) {
                                    onNotice("公网访问 URL 必须以 http:// 或 https:// 开头")
                                } else {
                                    onSaveImageHost(
                                        imageHostConfig.copy(
                                            mode = ImageHostMode.PRESIGNED_PUT,
                                            uploadUrl = trimmedHostUrl,
                                            apiKey = hostKey.trim(),
                                            publicUrlOverride = trimmedPublicUrl
                                        )
                                    )
                                    onNotice("OSS/COS 预签名 PUT 图床配置已保存")
                                }
                            }
                            ImageHostMode.CUSTOM_MULTIPART -> {
                                if (trimmedHostUrl.isNotBlank() && !isValidHttpUrl(trimmedHostUrl)) {
                                    onNotice("图床上传 URL 必须以 http:// 或 https:// 开头")
                                } else {
                                    onSaveImageHost(
                                        imageHostConfig.copy(
                                            mode = ImageHostMode.CUSTOM_MULTIPART,
                                            uploadUrl = trimmedHostUrl,
                                            apiKey = hostKey.trim(),
                                            publicUrlOverride = trimmedPublicUrl
                                        )
                                    )
                                    onNotice("自定义 Multipart 图床配置已保存")
                                }
                            }
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                )
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(if (isProbingImageHost) HuangguoColors.SurfaceElevated else HuangguoColors.InfoSoftBg)
                        .border(
                            1.dp,
                            if (isProbingImageHost) HuangguoColors.BorderSubtle else HuangguoColors.SkyProcessing.copy(alpha = 0.4f),
                            RoundedCornerShape(12.dp)
                        )
                        .clickable(enabled = !isProbingImageHost) {
                            val probe = onProbeImageHostConnectivity
                            if (probe == null) {
                                onNotice("当前环境暂未接入图床连通性探测服务")
                            } else {
                                scope.launch {
                                    isProbingImageHost = true
                                    onNotice("正在测试图床连通性...")
                                    try {
                                        probe().onSuccess { msg ->
                                            onNotice("图床连通性正常：$msg")
                                        }.onFailure { err ->
                                            onNotice("图床连通性失败：${err.message ?: "请检查图床地址或网络连接"}")
                                        }
                                    } catch (e: CancellationException) {
                                        throw e
                                    } catch (e: Exception) {
                                        onNotice("图床连通性异常：${e.message ?: "连接失败"}")
                                    } finally {
                                        isProbingImageHost = false
                                    }
                                }
                            }
                        }
                        .padding(vertical = 10.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = if (isProbingImageHost) "图床连通性测试中..." else "测试图床连通性",
                        color = if (isProbingImageHost) HuangguoColors.TextMuted else HuangguoColors.SkyProcessing,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }
    }
}

@Composable
private fun LlmAndLogsTab(
    llmConfig: LlmModelConfig,
    imageConfig: ImageModelConfig,
    ttsConfig: TtsModelConfig,
    lipSyncConfig: LipSyncModelConfig,
    imageHostConfig: ImageHostConfig,
    taskLogs: List<TaskLogEntry>,
    followedDramas: List<TheaterDramaItem>,
    allDramas: List<TheaterDramaItem>,
    watchHistory: List<WatchHistoryEntity>,
    onPlayDrama: (TheaterDramaItem) -> Unit,
    onResumeDrama: (TheaterDramaItem, Int) -> Unit,
    onSaveLlm: (LlmModelConfig) -> Unit,
    onSaveImage: (ImageModelConfig) -> Unit,
    onSaveTts: (TtsModelConfig) -> Unit,
    onSaveLipSync: (LipSyncModelConfig) -> Unit,
    onSaveImageHost: (ImageHostConfig) -> Unit,
    onNotice: (String) -> Unit,
    onClearLogs: () -> Unit,
    onProbeLlmConnectivity: (suspend () -> Result<String>)? = null,
    onClearModelLogs: (suspend () -> Int)? = null,
    onProbeTtsConnectivity: (suspend () -> Result<String>)? = null,
    onInspectStorageUsage: (suspend () -> StorageUsageReport)? = null,
    onCleanupOrphanedTempFiles: (suspend () -> Result<Long>)? = null,
    lastCrashLog: String = "",
    onClearCrashLog: (() -> Unit)? = null,
    onProbeLipSyncConnectivity: (suspend () -> Result<String>)? = null,
    modelCallStats: ModelCallStats? = null,
    backgroundWorkPolicy: BackgroundWorkPolicy = BackgroundWorkPolicy.SAFE_DEFAULT,
    onSaveBackgroundWorkPolicy: (suspend (BackgroundWorkPolicy) -> Unit)? = null,
    ledgerSummary: ActualCostLedgerSummary? = null,
    onRefreshLedger: (suspend () -> ActualCostLedgerSummary)? = null,
    onExportLedgerCsv: (suspend () -> Result<File>)? = null,
    onClearLedger: (suspend () -> Int)? = null
) {
    val scope = rememberCoroutineScope()
    val clipboardManager = LocalClipboardManager.current
    var isProbingLlm by remember { mutableStateOf(false) }
    var isProbingTts by remember { mutableStateOf(false) }
    var isProbingLipSync by remember { mutableStateOf(false) }
    var isClearingLogs by remember { mutableStateOf(false) }
    var isScanningStorage by remember { mutableStateOf(false) }
    var isCleaningStorage by remember { mutableStateOf(false) }
    var storageReport by remember { mutableStateOf<StorageUsageReport?>(null) }
    var localClearedCrashLog by remember(lastCrashLog) { mutableStateOf(false) }
    var baseUrl by remember(llmConfig) { mutableStateOf(llmConfig.baseUrl) }
    var modelName by remember(llmConfig) { mutableStateOf(llmConfig.modelName) }
    var apiKey by remember(llmConfig) { mutableStateOf(llmConfig.apiKey) }

    var imgProvider by remember(imageConfig) { mutableStateOf(imageConfig.providerType) }
    var imgBaseUrl by remember(imageConfig) { mutableStateOf(imageConfig.baseUrl) }
    var imgModel by remember(imageConfig) { mutableStateOf(imageConfig.modelName) }
    var imgKey by remember(imageConfig) { mutableStateOf(imageConfig.apiKey) }

    var ttsProvider by remember(ttsConfig) { mutableStateOf(ttsConfig.providerType) }
    var ttsBaseUrl by remember(ttsConfig) { mutableStateOf(ttsConfig.baseUrl) }
    var ttsModel by remember(ttsConfig) { mutableStateOf(ttsConfig.modelName) }
    var ttsKey by remember(ttsConfig) { mutableStateOf(ttsConfig.apiKey) }
    var ttsVoice by remember(ttsConfig) { mutableStateOf(ttsConfig.defaultVoiceId) }

    var hostMode by remember(imageHostConfig) { mutableStateOf(imageHostConfig.mode) }
    var hostUploadUrl by remember(imageHostConfig) { mutableStateOf(imageHostConfig.uploadUrl) }
    var hostKey by remember(imageHostConfig) { mutableStateOf(imageHostConfig.apiKey) }
    var hostPublicUrlOverride by remember(imageHostConfig) { mutableStateOf(imageHostConfig.publicUrlOverride) }

    var lipProvider by remember(lipSyncConfig) { mutableStateOf(lipSyncConfig.providerType) }
    var lipBaseUrl by remember(lipSyncConfig) { mutableStateOf(lipSyncConfig.baseUrl) }
    var lipKey by remember(lipSyncConfig) { mutableStateOf(lipSyncConfig.apiKey) }

    var isLegacyHistoryExpanded by remember { mutableStateOf(false) }
    val dramaMap = remember(allDramas) { allDramas.associateBy { it.id } }
    val validHistory = remember(watchHistory, dramaMap) { watchHistory.filter { it.dramaId in dramaMap } }
    val hasLegacyHistory = followedDramas.isNotEmpty() || validHistory.isNotEmpty()

    val fmt = remember { SimpleDateFormat("HH:mm:ss", Locale.getDefault()) }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(HuangguoColors.SurfaceCard)
                    .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(16.dp))
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(HuangguoIcons.CloudQueue, contentDescription = null, tint = HuangguoColors.MangoGold, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("剧本与分镜编剧模型 (OpenAI 兼容接口)", color = HuangguoColors.TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                }
                OutlinedTextField(value = baseUrl, onValueChange = { baseUrl = it }, label = { Text("Base URL") }, singleLine = true, colors = hubFieldColors(), modifier = Modifier.fillMaxWidth())
                OutlinedTextField(value = modelName, onValueChange = { modelName = it }, label = { Text("Model ID (如 deepseek-chat / qwen-plus)") }, singleLine = true, colors = hubFieldColors(), modifier = Modifier.fillMaxWidth())
                OutlinedTextField(value = apiKey, onValueChange = { apiKey = it }, label = { Text("API Key (未填则自动用本地爽剧节拍引擎)") }, singleLine = true, visualTransformation = PasswordVisualTransformation(), colors = hubFieldColors(), modifier = Modifier.fillMaxWidth())
                MangoGradientButton(
                    text = "保存编剧大模型配置",
                    onClick = {
                        val trimmedUrl = baseUrl.trim()
                        val trimmedModel = modelName.trim()
                        if (trimmedUrl.isNotBlank() && !isValidHttpUrl(trimmedUrl)) {
                            onNotice("编剧模型 Base URL 必须以 http:// 或 https:// 开头")
                        } else if (apiKey.trim().isNotBlank() && (trimmedUrl.isBlank() || trimmedModel.isBlank())) {
                            onNotice("填写 API Key 时必须同时填写 Base URL 和 Model ID")
                        } else {
                            onSaveLlm(llmConfig.copy(baseUrl = trimmedUrl, modelName = trimmedModel, apiKey = apiKey.trim()))
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                )
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(if (isProbingLlm) HuangguoColors.SurfaceElevated else HuangguoColors.InfoSoftBg)
                        .border(
                            1.dp,
                            if (isProbingLlm) HuangguoColors.BorderSubtle else HuangguoColors.SkyProcessing.copy(alpha = 0.4f),
                            RoundedCornerShape(12.dp)
                        )
                        .clickable(enabled = !isProbingLlm) {
                            val probe = onProbeLlmConnectivity
                            if (probe == null) {
                                onNotice("当前环境暂未接入编剧模型连通性探测服务")
                            } else {
                                scope.launch {
                                    isProbingLlm = true
                                    onNotice("正在测试编剧模型连通性...")
                                    try {
                                        probe().onSuccess { msg ->
                                            onNotice("编剧连通性正常：$msg")
                                        }.onFailure { err ->
                                            onNotice("编剧连通性失败：${err.message ?: "请检查 API Key 与端点地址"}")
                                        }
                                    } catch (e: CancellationException) {
                                        throw e
                                    } catch (e: Exception) {
                                        onNotice("编剧连通性异常：${e.message ?: "连接失败"}")
                                    } finally {
                                        isProbingLlm = false
                                    }
                                }
                            }
                        }
                        .padding(vertical = 10.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = if (isProbingLlm) "编剧连通性测试中..." else "测试编剧连通性",
                        color = if (isProbingLlm) HuangguoColors.TextMuted else HuangguoColors.SkyProcessing,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }


        item {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(HuangguoColors.SurfaceCard)
                    .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(16.dp))
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text("分角色情感配音 TTS (MiniMax / 百炼 CosyVoice / Fish Speech / OpenAI)", color = HuangguoColors.TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    TtsProviderType.entries.forEach { p ->
                        val active = p == ttsProvider
                        Text(
                            text = when (p) {
                                TtsProviderType.MINIMAX_TTS -> "MiniMax Speech-02"
                                TtsProviderType.DASHSCOPE_COSYVOICE -> "百炼 CosyVoice"
                                TtsProviderType.OPENAI_COMPAT_TTS -> "OpenAI兼容"
                                TtsProviderType.FISH_SPEECH -> "Fish Speech"
                                TtsProviderType.LOCAL_SYNTH_TTS -> "本地WAV兜底"
                            },
                            color = if (active) Color.White else HuangguoColors.TextSecondary,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .background(if (active) HuangguoColors.MangoGold else HuangguoColors.SurfaceElevated)
                                .clickable {
                                    ttsProvider = p
                                    ttsBaseUrl = p.defaultBaseUrl
                                    ttsModel = p.defaultModel
                                }
                                .padding(horizontal = 10.dp, vertical = 5.dp)
                        )
                    }
                }
                if (ttsProvider != TtsProviderType.LOCAL_SYNTH_TTS) {
                    OutlinedTextField(value = ttsBaseUrl, onValueChange = { ttsBaseUrl = it }, label = { Text("TTS Base URL") }, singleLine = true, colors = hubFieldColors(), modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(value = ttsModel, onValueChange = { ttsModel = it }, label = { Text("TTS Model") }, singleLine = true, colors = hubFieldColors(), modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(value = ttsKey, onValueChange = { ttsKey = it }, label = { Text("TTS API Key") }, singleLine = true, visualTransformation = PasswordVisualTransformation(), colors = hubFieldColors(), modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(value = ttsVoice, onValueChange = { ttsVoice = it }, label = { Text("默认音色 ID") }, singleLine = true, colors = hubFieldColors(), modifier = Modifier.fillMaxWidth())
                }
                MangoGradientButton(
                    text = "保存配音 TTS 配置",
                    onClick = {
                        val trimmedUrl = ttsBaseUrl.trim()
                        val trimmedModel = ttsModel.trim()
                        if (ttsProvider != TtsProviderType.LOCAL_SYNTH_TTS && !isValidHttpUrl(trimmedUrl)) {
                            onNotice("TTS Base URL 必须以 http:// 或 https:// 开头")
                        } else if (ttsProvider != TtsProviderType.LOCAL_SYNTH_TTS && trimmedModel.isBlank()) {
                            onNotice("TTS Model 不能为空")
                        } else {
                            onSaveTts(ttsConfig.copy(providerType = ttsProvider, baseUrl = trimmedUrl, modelName = trimmedModel, apiKey = ttsKey.trim(), defaultVoiceId = ttsVoice.trim()))
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                )
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(if (isProbingTts) HuangguoColors.SurfaceElevated else HuangguoColors.InfoSoftBg)
                        .border(
                            1.dp,
                            if (isProbingTts) HuangguoColors.BorderSubtle else HuangguoColors.SkyProcessing.copy(alpha = 0.4f),
                            RoundedCornerShape(12.dp)
                        )
                        .clickable(enabled = !isProbingTts) {
                            val probe = onProbeTtsConnectivity
                            if (probe == null) {
                                onNotice("当前环境暂未接入配音连通性探测服务")
                            } else {
                                scope.launch {
                                    isProbingTts = true
                                    onNotice("正在测试配音模型连通性...")
                                    try {
                                        probe().onSuccess { msg ->
                                            onNotice("配音连通性正常：$msg")
                                        }.onFailure { err ->
                                            onNotice("配音连通性失败：${err.message ?: "请检查 API Key 与端点地址"}")
                                        }
                                    } catch (e: CancellationException) {
                                        throw e
                                    } catch (e: Exception) {
                                        onNotice("配音连通性异常：${e.message ?: "连接失败"}")
                                    } finally {
                                        isProbingTts = false
                                    }
                                }
                            }
                        }
                        .padding(vertical = 10.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = if (isProbingTts) "配音连通性测试中..." else "测试配音连通性",
                        color = if (isProbingTts) HuangguoColors.TextMuted else HuangguoColors.SkyProcessing,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }

        item {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(HuangguoColors.SurfaceCard)
                    .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(16.dp))
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text("对口型 (Lip-Sync)", color = HuangguoColors.TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    LipSyncProviderType.entries.forEach { p ->
                        val active = p == lipProvider
                        Text(
                            text = when (p) {
                                LipSyncProviderType.KLING_LIPSYNC -> "可灵口型"
                                LipSyncProviderType.MUSETALK_COMPAT -> "MuseTalk 1.5"
                                LipSyncProviderType.FAL_LATENTSYNC -> "LatentSync"
                                LipSyncProviderType.DISABLED -> "关闭"
                            },
                            color = if (active) Color.White else HuangguoColors.TextSecondary,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .background(if (active) HuangguoColors.MangoGold else HuangguoColors.SurfaceElevated)
                                .clickable {
                                    lipProvider = p
                                    lipBaseUrl = p.defaultBaseUrl
                                }
                                .padding(horizontal = 10.dp, vertical = 5.dp)
                        )
                    }
                }
                if (lipProvider != LipSyncProviderType.DISABLED) {
                    OutlinedTextField(value = lipBaseUrl, onValueChange = { lipBaseUrl = it }, label = { Text("对口型 Base URL") }, singleLine = true, colors = hubFieldColors(), modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(
                        value = lipKey,
                        onValueChange = { lipKey = it },
                        label = {
                            Text(
                                if (lipProvider == LipSyncProviderType.FAL_LATENTSYNC) {
                                    "fal.ai API Key（支持 key_id:key_secret 或 Bearer Key）"
                                } else {
                                    "对口型 API Key（支持可灵 / MuseTalk / fal.ai Key）"
                                }
                            )
                        },
                        placeholder = {
                            Text(
                                if (lipProvider == LipSyncProviderType.FAL_LATENTSYNC) {
                                    "输入 fal.ai API Key"
                                } else {
                                    "输入对应服务 API Key"
                                }
                            )
                        },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        colors = hubFieldColors(),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                MangoGradientButton(
                    text = "保存对口型配置",
                    onClick = {
                        val trimmedLipUrl = lipBaseUrl.trim()
                        if (lipProvider != LipSyncProviderType.DISABLED && !isValidHttpUrl(trimmedLipUrl)) {
                            onNotice("对口型 Base URL 必须以 http:// 或 https:// 开头")
                        } else {
                            onSaveLipSync(lipSyncConfig.copy(providerType = lipProvider, baseUrl = trimmedLipUrl, apiKey = lipKey.trim()))
                            onNotice("对口型配置已保存")
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                )
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(if (isProbingLipSync) HuangguoColors.SurfaceElevated else HuangguoColors.InfoSoftBg)
                        .border(
                            1.dp,
                            if (isProbingLipSync) HuangguoColors.BorderSubtle else HuangguoColors.SkyProcessing.copy(alpha = 0.4f),
                            RoundedCornerShape(12.dp)
                        )
                        .clickable(enabled = !isProbingLipSync) {
                            val probe = onProbeLipSyncConnectivity
                            if (probe == null) {
                                onNotice("当前环境暂未接入口型连通性探测服务")
                            } else {
                                scope.launch {
                                    isProbingLipSync = true
                                    onNotice("正在测试对口型引擎连通性...")
                                    try {
                                        probe().onSuccess { msg ->
                                            onNotice("口型连通性正常：$msg")
                                        }.onFailure { err ->
                                            onNotice("口型连通性失败：${err.message ?: "请检查 API Key 与端点地址"}")
                                        }
                                    } catch (e: CancellationException) {
                                        throw e
                                    } catch (e: Exception) {
                                        onNotice("口型连通性异常：${e.message ?: "连接失败"}")
                                    } finally {
                                        isProbingLipSync = false
                                    }
                                }
                            }
                        }
                        .padding(vertical = 10.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = if (isProbingLipSync) "口型连通性测试中..." else "测试口型连通性",
                        color = if (isProbingLipSync) HuangguoColors.TextMuted else HuangguoColors.SkyProcessing,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }


        if (modelCallStats != null) {
            item(key = "api_call_stats_dashboard") {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(HuangguoColors.SurfaceCard)
                        .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(16.dp))
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "API 调用统计看板",
                            color = HuangguoColors.TextPrimary,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "成功 ${modelCallStats.successCount} · 失败 ${modelCallStats.failureCount}",
                            color = HuangguoColors.TextMuted,
                            fontSize = 11.sp
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(10.dp))
                                .background(HuangguoColors.InsetSurface)
                                .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(10.dp))
                                .padding(vertical = 8.dp, horizontal = 6.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Text(
                                text = "${modelCallStats.totalCalls}",
                                color = HuangguoColors.MangoGold,
                                fontSize = 17.sp,
                                fontWeight = FontWeight.ExtraBold
                            )
                            Text("总调用数", color = HuangguoColors.TextSecondary, fontSize = 10.5.sp)
                        }
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(10.dp))
                                .background(HuangguoColors.InsetSurface)
                                .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(10.dp))
                                .padding(vertical = 8.dp, horizontal = 6.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Text(
                                text = "${modelCallStats.successRatePercent}%",
                                color = HuangguoColors.EmeraldDone,
                                fontSize = 17.sp,
                                fontWeight = FontWeight.ExtraBold
                            )
                            Text("成功率", color = HuangguoColors.TextSecondary, fontSize = 10.5.sp)
                        }
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(10.dp))
                                .background(HuangguoColors.InsetSurface)
                                .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(10.dp))
                                .padding(vertical = 8.dp, horizontal = 6.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Text(
                                text = "${modelCallStats.avgDurationMs} ms",
                                color = HuangguoColors.SkyProcessing,
                                fontSize = 17.sp,
                                fontWeight = FontWeight.ExtraBold
                            )
                            Text("平均耗时", color = HuangguoColors.TextSecondary, fontSize = 10.5.sp)
                        }
                    }
                }
            }
        }

        item(key = "actual_cost_ledger_card") {
            ActualCostLedgerCard(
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

        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                    Icon(HuangguoIcons.Terminal, contentDescription = null, tint = HuangguoColors.SkyProcessing, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "模型调用日志监控 (${taskLogs.size})",
                        color = HuangguoColors.TextPrimary,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = if (isClearingLogs) "清空中..." else "清空日志",
                    color = if (isClearingLogs) HuangguoColors.TextMuted else HuangguoColors.TextSecondary,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(HuangguoColors.SurfaceCard)
                        .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(8.dp))
                        .clickable(enabled = !isClearingLogs) {
                            val clearSuspended = onClearModelLogs
                            if (clearSuspended != null) {
                                scope.launch {
                                    isClearingLogs = true
                                    try {
                                        val count = clearSuspended()
                                        onNotice(if (count > 0) "已清空 $count 条模型调用日志" else "模型调用日志已清空")
                                    } catch (e: CancellationException) {
                                        throw e
                                    } catch (e: Exception) {
                                        onNotice("清空日志失败：${e.message ?: "未知错误"}")
                                    } finally {
                                        isClearingLogs = false
                                    }
                                }
                            } else {
                                onClearLogs()
                                onNotice("模型调用日志已清空")
                            }
                        }
                        .padding(horizontal = 10.dp, vertical = 5.dp)
                )
            }
        }

        items(taskLogs, key = { it.id }) { log ->
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(HuangguoColors.SurfaceCard)
                    .padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(
                        text = "[${log.action}] ${log.providerName}",
                        color = if (log.success) HuangguoColors.EmeraldDone else HuangguoColors.CrimsonHot,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "${fmt.format(Date(log.timestamp))} · HTTP ${log.httpCode}",
                        color = HuangguoColors.TextMuted,
                        fontSize = 10.sp
                    )
                }
                Text(log.message, color = HuangguoColors.TextPrimary, fontSize = 12.sp)
                if (log.rawSnippet.isNotBlank()) {
                    Text(log.rawSnippet, color = HuangguoColors.TextMuted, fontSize = 10.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
        }

        if (hasLegacyHistory) {
            item(key = "collapsed_legacy_history") {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(HuangguoColors.SurfaceCard)
                        .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(14.dp))
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { isLegacyHistoryExpanded = !isLegacyHistoryExpanded },
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = HuangguoIcons.History,
                                contentDescription = null,
                                tint = HuangguoColors.TextMuted,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = "历史播放归档 (${followedDramas.size + validHistory.size})",
                                color = HuangguoColors.TextSecondary,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                        Text(
                            text = if (isLegacyHistoryExpanded) "收起" else "展开",
                            color = HuangguoColors.SkyProcessing,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }

                    if (isLegacyHistoryExpanded) {
                        followedDramas.forEach { drama ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(HuangguoColors.SurfaceDark)
                                    .clickable { onPlayDrama(drama) }
                                    .padding(10.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(drama.title, color = HuangguoColors.TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                                    Text("${drama.modelBadge} · 共${drama.updatedEpisodes}集", color = HuangguoColors.TextMuted, fontSize = 11.sp)
                                }
                                Icon(Icons.Rounded.PlayArrow, contentDescription = "预览", tint = HuangguoColors.MangoGold)
                            }
                        }
                        validHistory.forEach { hist ->
                            val drama = dramaMap[hist.dramaId]
                            if (drama != null) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(HuangguoColors.SurfaceDark)
                                        .clickable { onResumeDrama(drama, hist.lastEpisodeNumber) }
                                        .padding(10.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(drama.title, color = HuangguoColors.TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                                        Text("上次预览至第 ${hist.lastEpisodeNumber} 集", color = HuangguoColors.MangoGold, fontSize = 11.sp)
                                    }
                                    Text("续播 >", color = HuangguoColors.TextSecondary, fontSize = 11.sp)
                                }
                            }
                        }
                    }
                }
            }
        }

        item(key = "local_storage_management_card") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(HuangguoColors.SurfaceCard)
                    .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(16.dp))
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "本地存储管理",
                        color = HuangguoColors.TextPrimary,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold
                    )
                    val report = storageReport
                    Text(
                        text = if (report != null) {
                            "共 ${formatStorageMb(report.totalBytes)} · ${report.fileCount} 文件"
                        } else {
                            "点击扫描统计占用"
                        },
                        color = if (report != null) HuangguoColors.MangoGold else HuangguoColors.TextMuted,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }

                storageReport?.let { report ->
                    val safeTotal = report.totalBytes.coerceAtLeast(1L)
                    val breakdown = listOf(
                        Triple("成片导出", report.exportedVideosBytes, HuangguoColors.MangoGold),
                        Triple("分镜片段", report.shotClipsBytes, HuangguoColors.SkyProcessing),
                        Triple("视觉素材", report.visualAssetsBytes, HuangguoColors.EmeraldDone),
                        Triple("配音音频", report.audioBytes, HuangguoColors.MangoAmber),
                        Triple("临时缓存", report.tempFilesBytes, HuangguoColors.FlameOrange)
                    )
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(HuangguoColors.SurfaceDark)
                            .padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        breakdown.forEach { (label, bytes, accentColor) ->
                            val pct = ((bytes.coerceAtLeast(0L) * 100.0) / safeTotal).toInt().coerceIn(0, 100)
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(7.dp)
                                            .clip(CircleShape)
                                            .background(accentColor)
                                    )
                                    Text(
                                        text = label,
                                        color = HuangguoColors.TextSecondary,
                                        fontSize = 11.sp
                                    )
                                }
                                Text(
                                    text = "${formatStorageMb(bytes)} ($pct%)",
                                    color = HuangguoColors.TextPrimary,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(10.dp))
                            .background(if (isScanningStorage) HuangguoColors.SurfaceElevated else HuangguoColors.InfoSoftBg)
                            .border(
                                1.dp,
                                if (isScanningStorage) HuangguoColors.BorderSubtle else HuangguoColors.SkyProcessing.copy(alpha = 0.4f),
                                RoundedCornerShape(10.dp)
                            )
                            .clickable(enabled = !isScanningStorage) {
                                val inspector = onInspectStorageUsage
                                if (inspector == null) {
                                    onNotice("当前环境暂未接入本地存储扫描服务")
                                } else {
                                    scope.launch {
                                        isScanningStorage = true
                                        try {
                                            val report = inspector()
                                            storageReport = report
                                            onNotice("存储扫描完成：总计 ${formatStorageMb(report.totalBytes)}（${report.fileCount} 个文件）")
                                        } catch (e: CancellationException) {
                                            throw e
                                        } catch (e: Exception) {
                                            onNotice("扫描存储占用失败：${e.message ?: "未知错误"}")
                                        } finally {
                                            isScanningStorage = false
                                        }
                                    }
                                }
                            }
                            .padding(vertical = 9.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = if (isScanningStorage) "扫描中..." else "扫描占用",
                            color = if (isScanningStorage) HuangguoColors.TextMuted else HuangguoColors.SkyProcessing,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }

                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(10.dp))
                            .background(if (isCleaningStorage) HuangguoColors.SurfaceElevated else HuangguoColors.AccentSoftBg)
                            .border(
                                1.dp,
                                if (isCleaningStorage) HuangguoColors.BorderSubtle else HuangguoColors.MangoGold.copy(alpha = 0.4f),
                                RoundedCornerShape(10.dp)
                            )
                            .clickable(enabled = !isCleaningStorage) {
                                val cleaner = onCleanupOrphanedTempFiles
                                if (cleaner == null) {
                                    onNotice("当前环境暂未接入缓存清理服务")
                                } else {
                                    scope.launch {
                                        isCleaningStorage = true
                                        try {
                                            cleaner().onSuccess { freedBytes ->
                                                onNotice("已清理孤立临时缓存：释放 ${formatStorageMb(freedBytes)}")
                                                onInspectStorageUsage?.let { inspector ->
                                                    runCatching { inspector() }.onSuccess { updated ->
                                                        storageReport = updated
                                                    }
                                                }
                                            }.onFailure { err ->
                                                onNotice("清理孤立临时缓存失败：${err.message ?: "未知错误"}")
                                            }
                                        } catch (e: CancellationException) {
                                            throw e
                                        } catch (e: Exception) {
                                            onNotice("清理孤立临时缓存异常：${e.message ?: "未知错误"}")
                                        } finally {
                                            isCleaningStorage = false
                                        }
                                    }
                                }
                            }
                            .padding(vertical = 9.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = if (isCleaningStorage) "清理中..." else "清理孤立临时缓存",
                            color = if (isCleaningStorage) HuangguoColors.TextMuted else HuangguoColors.MangoGold,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }

        item(key = "crash_log_diagnostics_card") {
            val effectiveCrashLog = if (localClearedCrashLog) "" else lastCrashLog.trim()
            val hasCrash = effectiveCrashLog.isNotEmpty()
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(HuangguoColors.SurfaceCard)
                    .border(
                        1.dp,
                        if (hasCrash) HuangguoColors.CrimsonHot.copy(alpha = 0.45f) else HuangguoColors.BorderSubtle,
                        RoundedCornerShape(16.dp)
                    )
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "真机崩溃日志诊断",
                        color = HuangguoColors.TextPrimary,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = if (hasCrash) "捕获异常记录" else "状态健康",
                        color = if (hasCrash) HuangguoColors.CrimsonHot else HuangguoColors.EmeraldDone,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(if (hasCrash) HuangguoColors.ErrorSoftBg else HuangguoColors.SuccessSoftBg)
                            .padding(horizontal = 7.dp, vertical = 2.dp)
                    )
                }

                if (!hasCrash) {
                    Text(
                        text = "运行正常，无崩溃记录",
                        color = HuangguoColors.EmeraldDone,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium
                    )
                } else {
                    Text(
                        text = effectiveCrashLog,
                        color = HuangguoColors.TextSecondary,
                        fontSize = 10.5.sp,
                        maxLines = 8,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(HuangguoColors.SurfaceDark)
                            .padding(10.dp)
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(10.dp))
                                .background(HuangguoColors.InfoSoftBg)
                                .border(1.dp, HuangguoColors.SkyProcessing.copy(alpha = 0.4f), RoundedCornerShape(10.dp))
                                .clickable {
                                    clipboardManager.setText(AnnotatedString(effectiveCrashLog))
                                    onNotice("崩溃日志已复制到剪贴板")
                                }
                                .padding(vertical = 8.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "复制崩溃日志",
                                color = HuangguoColors.SkyProcessing,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(10.dp))
                                .background(HuangguoColors.ErrorSoftBg)
                                .border(1.dp, HuangguoColors.CrimsonHot.copy(alpha = 0.4f), RoundedCornerShape(10.dp))
                                .clickable {
                                    onClearCrashLog?.invoke()
                                    localClearedCrashLog = true
                                    onNotice("已清除真机崩溃日志")
                                }
                                .padding(vertical = 8.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "清除日志",
                                color = HuangguoColors.CrimsonHot,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }
            }
        }
    }
}

private fun formatStorageMb(bytes: Long): String {
    val safeBytes = bytes.coerceAtLeast(0L)
    return String.format(Locale.US, "%.2f MB", safeBytes / (1024.0 * 1024.0))
}

@Composable
private fun ProviderEditDialog(
    config: VideoModelConfig,
    onDismiss: () -> Unit,
    onSave: (VideoModelConfig) -> Unit
) {
    val providerKey = config.providerType.id
    var baseUrl by remember(providerKey) { mutableStateOf(config.baseUrl) }
    var modelName by remember(providerKey) { mutableStateOf(config.modelName) }
    var apiKey by remember(providerKey) { mutableStateOf(config.apiKey) }
    var secondaryKey by remember(providerKey) { mutableStateOf(config.secondaryKey) }
    var resolution by remember(providerKey) { mutableStateOf(config.defaultResolution) }
    var showSecret by remember(providerKey) { mutableStateOf(false) }
    var validationError by remember(providerKey) { mutableStateOf<String?>(null) }

    var submitPath by remember(providerKey) { mutableStateOf(config.customTemplate.submitPath) }
    var pollPath by remember(providerKey) { mutableStateOf(config.customTemplate.pollPathTemplate) }
    var bodyTemplate by remember(providerKey) { mutableStateOf(config.customTemplate.requestBodyTemplate) }
    var taskIdPath by remember(providerKey) { mutableStateOf(config.customTemplate.taskIdPath) }
    var statusPath by remember(providerKey) { mutableStateOf(config.customTemplate.statusPath) }
    var videoUrlPath by remember(providerKey) { mutableStateOf(config.customTemplate.videoUrlPath) }

    BackHandler { onDismiss() }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xB8000000))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null
            ) { onDismiss() }
            .padding(horizontal = 18.dp, vertical = 24.dp)
            .imePadding(),
        contentAlignment = Alignment.Center
    ) {
        Surface(
            color = HuangguoColors.SurfaceDark,
            shape = RoundedCornerShape(20.dp),
            modifier = Modifier
                .fillMaxWidth()
                .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(20.dp))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null
                ) {}
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(config.providerType.displayName, color = HuangguoColors.TextPrimary, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                OutlinedTextField(value = baseUrl, onValueChange = { baseUrl = it }, label = { Text("API Base URL") }, singleLine = true, colors = hubFieldColors())
                OutlinedTextField(value = modelName, onValueChange = { modelName = it }, label = { Text("模型名称 / 接入点 ID") }, singleLine = true, colors = hubFieldColors())
                if (config.providerType.requiresApiKey) {
                    OutlinedTextField(
                        value = apiKey,
                        onValueChange = { apiKey = it },
                        label = {
                            Text(
                                if (config.providerType == VideoProviderType.KLING) "API Token 或 AccessKey" else "API Key (Bearer)"
                            )
                        },
                        singleLine = true,
                        visualTransformation = if (showSecret) VisualTransformation.None else PasswordVisualTransformation(),
                        trailingIcon = {
                            IconButton(onClick = { showSecret = !showSecret }) {
                                Icon(
                                    imageVector = if (showSecret) HuangguoIcons.VisibilityOff else HuangguoIcons.Visibility,
                                    contentDescription = if (showSecret) "隐藏 API Key" else "显示 API Key",
                                    tint = HuangguoColors.TextMuted
                                )
                            }
                        },
                        colors = hubFieldColors()
                    )
                }
                if (config.providerType == VideoProviderType.KLING) {
                    OutlinedTextField(
                        value = secondaryKey,
                        onValueChange = { secondaryKey = it },
                        label = { Text("SecretKey (可选，填写后自动JWT签名)") },
                        singleLine = true,
                        visualTransformation = if (showSecret) VisualTransformation.None else PasswordVisualTransformation(),
                        colors = hubFieldColors()
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("720p", "1080p").forEach { res ->
                        val active = resolution == res
                        Text(
                            text = res,
                            color = if (active) Color.White else HuangguoColors.TextSecondary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .background(if (active) HuangguoColors.MangoGold else HuangguoColors.SurfaceCard)
                                .clickable { resolution = res }
                                .padding(horizontal = 12.dp, vertical = 6.dp)
                        )
                    }
                }

                if (config.providerType == VideoProviderType.CUSTOM_REST) {
                    Text("自定义 REST 模板映射", color = HuangguoColors.MangoGold, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    OutlinedTextField(value = submitPath, onValueChange = { submitPath = it }, label = { Text("提交路径 (如 /v1/videos)") }, singleLine = true, colors = hubFieldColors())
                    OutlinedTextField(value = pollPath, onValueChange = { pollPath = it }, label = { Text("轮询路径 ({{task_id}})") }, singleLine = true, colors = hubFieldColors())
                    OutlinedTextField(value = bodyTemplate, onValueChange = { bodyTemplate = it }, label = { Text("请求 JSON 模板") }, minLines = 3, colors = hubFieldColors())
                    OutlinedTextField(value = taskIdPath, onValueChange = { taskIdPath = it }, label = { Text("TaskId JSON路径") }, singleLine = true, colors = hubFieldColors())
                    OutlinedTextField(value = statusPath, onValueChange = { statusPath = it }, label = { Text("Status JSON路径") }, singleLine = true, colors = hubFieldColors())
                    OutlinedTextField(value = videoUrlPath, onValueChange = { videoUrlPath = it }, label = { Text("VideoUrl JSON路径") }, singleLine = true, colors = hubFieldColors())
                }
                if (!validationError.isNullOrBlank()) {
                    Text(
                        text = validationError.orEmpty(),
                        color = HuangguoColors.CrimsonHot,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End
            ) {
                TextButton(onClick = onDismiss) { Text("取消", color = HuangguoColors.TextSecondary) }
                TextButton(onClick = {
                val trimmedUrl = baseUrl.trim()
                val trimmedModel = modelName.trim()
                val isRemote = config.providerType != VideoProviderType.LOCAL_DEMO
                when {
                    isRemote && !isValidHttpUrl(trimmedUrl) -> {
                        validationError = "API Base URL 必须以 http:// 或 https:// 开头"
                    }
                    isRemote && trimmedModel.isBlank() -> {
                        validationError = "模型名称 / 接入点 ID 不能为空"
                    }
                    config.providerType == VideoProviderType.CUSTOM_REST &&
                        (submitPath.isBlank() || pollPath.isBlank() || bodyTemplate.isBlank()) -> {
                        validationError = "自定义网关的提交路径、轮询路径和请求模板不能为空"
                    }
                    else -> {
                        validationError = null
                        onSave(
                            config.copy(
                                baseUrl = trimmedUrl,
                                modelName = trimmedModel,
                                apiKey = apiKey.trim(),
                                secondaryKey = secondaryKey.trim(),
                                defaultResolution = resolution,
                                customTemplate = config.customTemplate.copy(
                                    submitPath = submitPath.trim(),
                                    pollPathTemplate = pollPath.trim(),
                                    requestBodyTemplate = bodyTemplate,
                                    taskIdPath = taskIdPath.trim(),
                                    statusPath = statusPath.trim(),
                                    videoUrlPath = videoUrlPath.trim()
                                )
                            )
                        )
                    }
                }
                }) {
                    Text("保存配置", color = HuangguoColors.MangoGold, fontWeight = FontWeight.Bold)
                }
            }
        }
        }
    }
}

@Composable
private fun hubFieldColors() = OutlinedTextFieldDefaults.colors(
    focusedBorderColor = HuangguoColors.MangoGold,
    unfocusedBorderColor = HuangguoColors.BorderSubtle,
    focusedContainerColor = Color.White,
    unfocusedContainerColor = HuangguoColors.InsetSurface,
    focusedLabelColor = HuangguoColors.MangoGold,
    unfocusedLabelColor = HuangguoColors.TextSecondary,
    focusedTextColor = HuangguoColors.TextPrimary,
    unfocusedTextColor = HuangguoColors.TextPrimary,
    cursorColor = HuangguoColors.MangoGold
)

internal fun isValidHttpUrl(url: String): Boolean {
    val trimmed = url.trim()
    if (!trimmed.startsWith("http://", ignoreCase = true) && !trimmed.startsWith("https://", ignoreCase = true)) {
        return false
    }
    val afterScheme = trimmed.substringAfter("://")
    return afterScheme.isNotBlank() && !afterScheme.startsWith("/") && !afterScheme.contains(" ")
}


@Composable
private fun ActualCostLedgerCard(
    summary: ActualCostLedgerSummary?,
    onRefresh: (suspend () -> ActualCostLedgerSummary)?,
    onExportCsv: (suspend () -> Result<File>)?,
    onClear: (suspend () -> Int)?,
    onNotice: (String) -> Unit
) {
    val scope = rememberCoroutineScope()
    var localSummary by remember(summary) { mutableStateOf(summary) }
    var isBusy by remember { mutableStateOf(false) }
    var isClearing by remember { mutableStateOf(false) }
    val data = localSummary

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(HuangguoColors.SurfaceCard)
            .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(16.dp))
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "实际花费账本",
                color = HuangguoColors.TextPrimary,
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = if (isBusy) "处理中..." else "刷新",
                color = if (isBusy) HuangguoColors.TextMuted else HuangguoColors.SkyProcessing,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(HuangguoColors.SurfaceElevated)
                    .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(8.dp))
                    .clickable(enabled = !isBusy && onRefresh != null) {
                        val refresher = onRefresh ?: return@clickable
                        scope.launch {
                            isBusy = true
                            try {
                                localSummary = refresher()
                                onNotice("账本已刷新")
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                onNotice("账本刷新失败：${e.message ?: "未知错误"}")
                            } finally {
                                isBusy = false
                            }
                        }
                    }
                    .padding(horizontal = 10.dp, vertical = 5.dp)
            )
        }

        if (data == null || data.entryCount == 0) {
            Text(
                text = "暂无实际花费记录。每次云端视频任务受理后都会自动写入账本。",
                color = HuangguoColors.TextMuted,
                fontSize = 11.5.sp
            )
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                LedgerKpiCell(
                    value = String.format(Locale.US, "¥%.2f", data.totalAmountCny),
                    label = "累计花费",
                    accent = HuangguoColors.MangoGold,
                    modifier = Modifier.weight(1f)
                )
                LedgerKpiCell(
                    value = "${data.succeededCount}",
                    label = "已受理",
                    accent = HuangguoColors.EmeraldDone,
                    modifier = Modifier.weight(1f)
                )
                LedgerKpiCell(
                    value = "${data.rejectedCount}",
                    label = "被拒绝",
                    accent = HuangguoColors.CrimsonHot,
                    modifier = Modifier.weight(1f)
                )
                LedgerKpiCell(
                    value = "${data.totalDurationSeconds}s",
                    label = "计费时长",
                    accent = HuangguoColors.SkyProcessing,
                    modifier = Modifier.weight(1f)
                )
            }

            LedgerGroupSection(title = "按项目", groups = data.byProject.take(5))
            LedgerGroupSection(title = "按章节", groups = data.byEpisode.take(5))
            LedgerGroupSection(title = "按引擎", groups = data.byProvider.take(5))

            if (data.recentEntries.isNotEmpty()) {
                Text(
                    text = "最近提交",
                    color = HuangguoColors.TextSecondary,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.Bold
                )
                val fmt = remember { SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()) }
                data.recentEntries.take(5).forEach { entry ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "${fmt.format(Date(entry.timestamp))} · ${entry.providerName.ifBlank { entry.providerId }} · ${entry.outcome}",
                            color = HuangguoColors.TextMuted,
                            fontSize = 10.5.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        Text(
                            text = String.format(Locale.US, "¥%.2f", entry.amountCny),
                            color = if (entry.amountCny > 0.0) HuangguoColors.MangoGold else HuangguoColors.TextMuted,
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = "导出 CSV",
                color = if (isBusy || data == null || data.entryCount == 0) HuangguoColors.TextMuted else HuangguoColors.MangoGold,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(HuangguoColors.AccentSoftBg)
                    .border(1.dp, HuangguoColors.MangoGold.copy(alpha = 0.4f), RoundedCornerShape(8.dp))
                    .clickable(enabled = !isBusy && data != null && data.entryCount > 0 && onExportCsv != null) {
                        val exporter = onExportCsv ?: return@clickable
                        scope.launch {
                            isBusy = true
                            try {
                                val result = exporter()
                                result.fold(
                                    onSuccess = { file -> onNotice("账本已导出：${file.name}") },
                                    onFailure = { err -> onNotice("账本导出失败：${err.message ?: "未知错误"}") }
                                )
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                onNotice("账本导出失败：${e.message ?: "未知错误"}")
                            } finally {
                                isBusy = false
                            }
                        }
                    }
                    .padding(horizontal = 12.dp, vertical = 6.dp)
            )
            Text(
                text = if (isClearing) "清空中..." else "清空账本",
                color = if (isClearing || data == null || data.entryCount == 0) HuangguoColors.TextMuted else HuangguoColors.CrimsonHot,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(HuangguoColors.ErrorSoftBg)
                    .border(1.dp, HuangguoColors.CrimsonHot.copy(alpha = 0.4f), RoundedCornerShape(8.dp))
                    .clickable(enabled = !isClearing && data != null && data.entryCount > 0 && onClear != null) {
                        val clearer = onClear ?: return@clickable
                        scope.launch {
                            isClearing = true
                            try {
                                val removed = clearer()
                                localSummary = ActualCostLedgerSummary.EMPTY
                                onNotice("已清空账本，共移除 $removed 条记录")
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                onNotice("清空账本失败：${e.message ?: "未知错误"}")
                            } finally {
                                isClearing = false
                            }
                        }
                    }
                    .padding(horizontal = 12.dp, vertical = 6.dp)
            )
        }
    }
}

@Composable
private fun LedgerKpiCell(
    value: String,
    label: String,
    accent: Color,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(HuangguoColors.InsetSurface)
            .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(10.dp))
            .padding(vertical = 8.dp, horizontal = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            text = value,
            color = accent,
            fontSize = 15.sp,
            fontWeight = FontWeight.ExtraBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Text(label, color = HuangguoColors.TextSecondary, fontSize = 10.sp)
    }
}

@Composable
private fun LedgerGroupSection(title: String, groups: List<LedgerGroupSummary>) {
    if (groups.isEmpty()) return
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            text = title,
            color = HuangguoColors.TextSecondary,
            fontSize = 11.5.sp,
            fontWeight = FontWeight.Bold
        )
        groups.forEach { group ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = group.label,
                    color = HuangguoColors.TextPrimary,
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    text = "${group.succeededCount}笔 · ${String.format(Locale.US, "¥%.2f", group.amountCny)}",
                    color = HuangguoColors.MangoGold,
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }
    }
}

@Composable
private fun BackgroundWorkPolicyCard(
    policy: BackgroundWorkPolicy,
    onSave: (suspend (BackgroundWorkPolicy) -> Unit)?,
    onNotice: (String) -> Unit
) {
    val scope = rememberCoroutineScope()
    var network by remember(policy) { mutableStateOf(policy.network) }
    var requireCharging by remember(policy) { mutableStateOf(policy.requireCharging) }
    var requireBatteryNotLow by remember(policy) { mutableStateOf(policy.requireBatteryNotLow) }
    var minBatteryPercent by remember(policy) { mutableIntStateOf(policy.minBatteryPercent) }
    var isSaving by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(HuangguoColors.SurfaceCard)
            .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(16.dp))
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text(
            text = "后台运行约束",
            color = HuangguoColors.TextPrimary,
            fontSize = 14.sp,
            fontWeight = FontWeight.Bold
        )
        Text(
            text = "控制后台批量出片何时可以启动。队列中的「忽略充电限制立即运行」只会放开充电与电量限制，网络策略始终生效。",
            color = HuangguoColors.TextMuted,
            fontSize = 11.sp
        )

        Text("网络策略", color = HuangguoColors.TextSecondary, fontSize = 11.5.sp, fontWeight = FontWeight.Bold)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            BackgroundNetworkPolicy.entries.forEach { option ->
                val selected = network == option
                Text(
                    text = option.label,
                    color = if (selected) Color.White else HuangguoColors.TextSecondary,
                    fontSize = 11.sp,
                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(if (selected) HuangguoColors.MangoGold else HuangguoColors.SurfaceElevated)
                        .border(
                            1.dp,
                            if (selected) HuangguoColors.MangoGold else HuangguoColors.BorderSubtle,
                            RoundedCornerShape(8.dp)
                        )
                        .clickable { network = option }
                        .padding(horizontal = 10.dp, vertical = 5.dp)
                )
            }
        }

        Text("电量策略", color = HuangguoColors.TextSecondary, fontSize = 11.5.sp, fontWeight = FontWeight.Bold)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            PolicyToggleChip(
                label = "仅充电时运行",
                selected = requireCharging,
                onClick = { requireCharging = !requireCharging },
                modifier = Modifier.weight(1f)
            )
            PolicyToggleChip(
                label = "电量不低才运行",
                selected = requireBatteryNotLow,
                onClick = { requireBatteryNotLow = !requireBatteryNotLow },
                modifier = Modifier.weight(1f)
            )
        }

        Text(
            text = "运行期最低电量：$minBatteryPercent%",
            color = HuangguoColors.TextSecondary,
            fontSize = 11.5.sp,
            fontWeight = FontWeight.Bold
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            listOf(10, 20, 30, 50).forEach { percent ->
                val selected = minBatteryPercent == percent
                Text(
                    text = "$percent%",
                    color = if (selected) Color.White else HuangguoColors.TextSecondary,
                    fontSize = 11.sp,
                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(if (selected) HuangguoColors.SkyProcessing else HuangguoColors.SurfaceElevated)
                        .border(
                            1.dp,
                            if (selected) HuangguoColors.SkyProcessing else HuangguoColors.BorderSubtle,
                            RoundedCornerShape(8.dp)
                        )
                        .clickable { minBatteryPercent = percent }
                        .padding(horizontal = 10.dp, vertical = 5.dp)
                )
            }
        }

        Text(
            text = if (isSaving) "保存中..." else "保存后台约束",
            color = if (isSaving || onSave == null) HuangguoColors.TextMuted else HuangguoColors.MangoGold,
            fontSize = 12.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier
                .clip(RoundedCornerShape(10.dp))
                .background(HuangguoColors.AccentSoftBg)
                .border(1.dp, HuangguoColors.MangoGold.copy(alpha = 0.45f), RoundedCornerShape(10.dp))
                .clickable(enabled = !isSaving && onSave != null) {
                    val saver = onSave ?: return@clickable
                    scope.launch {
                        isSaving = true
                        try {
                            saver(
                                BackgroundWorkPolicy(
                                    network = network,
                                    requireCharging = requireCharging,
                                    requireBatteryNotLow = requireBatteryNotLow,
                                    minBatteryPercent = minBatteryPercent
                                ).sanitized()
                            )
                            onNotice("后台运行约束已保存，新入队任务立即生效")
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            onNotice("后台约束保存失败：${e.message ?: "未知错误"}")
                        } finally {
                            isSaving = false
                        }
                    }
                }
                .padding(horizontal = 14.dp, vertical = 8.dp)
        )
    }
}

@Composable
private fun PolicyToggleChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Text(
        text = if (selected) "$label ✓" else label,
        color = if (selected) HuangguoColors.MangoGold else HuangguoColors.TextSecondary,
        fontSize = 11.sp,
        fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
        modifier = modifier
            .clip(RoundedCornerShape(8.dp))
            .background(if (selected) HuangguoColors.AccentSoftBg else HuangguoColors.SurfaceElevated)
            .border(
                1.dp,
                if (selected) HuangguoColors.MangoGold.copy(alpha = 0.45f) else HuangguoColors.BorderSubtle,
                RoundedCornerShape(8.dp)
            )
            .clickable { onClick() }
            .padding(horizontal = 10.dp, vertical = 6.dp)
    )
}

@Composable
fun DeviceCodecDiagnosticsCard(
    report: DeviceCodecReport?,
    onRunProbe: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(HuangguoColors.SurfaceCard)
            .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(16.dp))
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(end = 8.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = "设备硬件编解码体检",
                    color = HuangguoColors.TextPrimary,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "探测 H.264 / HEVC / AAC 硬编支持与安全合片上限",
                    color = HuangguoColors.TextMuted,
                    fontSize = 11.sp
                )
            }
            Text(
                text = if (report == null) "检测本机编解码能力" else "重新检测",
                color = HuangguoColors.MangoGold,
                fontSize = 11.5.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(HuangguoColors.AccentSoftBg)
                    .border(1.dp, HuangguoColors.MangoGold.copy(alpha = 0.4f), RoundedCornerShape(8.dp))
                    .clickable { onRunProbe() }
                    .padding(horizontal = 10.dp, vertical = 6.dp)
            )
        }

        if (report == null) {
            Text(
                text = "尚未检测本机编解码器，点击右侧按钮一键体检，自动给出 1080p/720p/540p 合片降级保护建议。",
                color = HuangguoColors.TextMuted,
                fontSize = 11.5.sp
            )
        } else {
            val hasAnyHardwareVideo = report.hasHardwareH264 || report.hasHardwareHevc
            val statusBg = if (hasAnyHardwareVideo) HuangguoColors.SuccessSoftBg else HuangguoColors.WarningSoftBg
            val statusInk = if (hasAnyHardwareVideo) HuangguoColors.EmeraldDone else HuangguoColors.WarningInk
            val statusLabel = if (hasAnyHardwareVideo) "硬编加速可用" else "软编降级兜底"

            val recommendation = remember(report) {
                DeviceCodecDiagnostics.recommendSafeExportSpec(
                    report = report,
                    requestedWidth = 1920,
                    requestedHeight = 1080,
                    requestedFps = 60
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = statusLabel,
                    color = statusInk,
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(statusBg)
                        .padding(horizontal = 8.dp, vertical = 3.dp)
                )
                Text(
                    text = "最高安全上限 ${report.maxSafeWidth}x${report.maxSafeHeight}@${report.maxSafeFps}fps",
                    color = HuangguoColors.TextPrimary,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                val h264Status = when {
                    report.hasHardwareH264 -> Triple("硬编支持 (${report.h264Encoders.size})", HuangguoColors.SuccessSoftBg, HuangguoColors.EmeraldDone)
                    report.h264Encoders.isNotEmpty() -> Triple("仅软编 (${report.h264Encoders.size})", HuangguoColors.WarningSoftBg, HuangguoColors.WarningInk)
                    else -> Triple("不可用", HuangguoColors.ErrorSoftBg, HuangguoColors.ErrorInk)
                }
                val hevcStatus = when {
                    report.hasHardwareHevc -> Triple("硬编支持 (${report.hevcEncoders.size})", HuangguoColors.SuccessSoftBg, HuangguoColors.EmeraldDone)
                    report.hevcEncoders.isNotEmpty() -> Triple("仅软编 (${report.hevcEncoders.size})", HuangguoColors.WarningSoftBg, HuangguoColors.WarningInk)
                    else -> Triple("不支持", HuangguoColors.SurfaceElevated, HuangguoColors.TextSecondary)
                }
                val hasHardwareAac = report.aacEncoders.any { it.isHardwareAccelerated }
                val aacStatus = when {
                    hasHardwareAac -> Triple("硬编支持 (${report.aacEncoders.size})", HuangguoColors.SuccessSoftBg, HuangguoColors.EmeraldDone)
                    report.aacEncoders.isNotEmpty() -> Triple("软编可用 (${report.aacEncoders.size})", HuangguoColors.InfoSoftBg, HuangguoColors.SkyProcessing)
                    else -> Triple("未检测到", HuangguoColors.WarningSoftBg, HuangguoColors.WarningInk)
                }

                CodecCapabilityBadgeCell(
                    label = "H.264",
                    status = h264Status.first,
                    badgeBg = h264Status.second,
                    badgeInk = h264Status.third,
                    modifier = Modifier.weight(1f)
                )
                CodecCapabilityBadgeCell(
                    label = "HEVC",
                    status = hevcStatus.first,
                    badgeBg = hevcStatus.second,
                    badgeInk = hevcStatus.third,
                    modifier = Modifier.weight(1f)
                )
                CodecCapabilityBadgeCell(
                    label = "AAC",
                    status = aacStatus.first,
                    badgeBg = aacStatus.second,
                    badgeInk = aacStatus.third,
                    modifier = Modifier.weight(1f)
                )
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(if (recommendation.downgraded || !hasAnyHardwareVideo) HuangguoColors.WarningSoftBg else HuangguoColors.InsetSurface)
                    .border(
                        1.dp,
                        if (recommendation.downgraded || !hasAnyHardwareVideo) HuangguoColors.FlameOrange.copy(alpha = 0.35f) else HuangguoColors.BorderSubtle,
                        RoundedCornerShape(10.dp)
                    )
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                val adviceTitle = when {
                    !hasAnyHardwareVideo -> "合片降级建议：仅检测到软件编码器，建议降级至 ${recommendation.recommendedWidth}x${recommendation.recommendedHeight}@${recommendation.recommendedFps}fps 导出"
                    recommendation.downgraded -> "合片降级建议：建议降级至 ${recommendation.recommendedWidth}x${recommendation.recommendedHeight}@${recommendation.recommendedFps}fps"
                    else -> "合片建议：支持 1920x1080@60fps 硬编直出，无需降级"
                }
                Text(
                    text = adviceTitle,
                    color = if (recommendation.downgraded || !hasAnyHardwareVideo) HuangguoColors.WarningInk else HuangguoColors.EmeraldDone,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = recommendation.reason,
                    color = HuangguoColors.TextSecondary,
                    fontSize = 10.5.sp
                )
                Text(
                    text = report.summaryText,
                    color = HuangguoColors.TextMuted,
                    fontSize = 10.sp
                )
            }
        }
    }
}

@Composable
private fun CodecCapabilityBadgeCell(
    label: String,
    status: String,
    badgeBg: Color,
    badgeInk: Color,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(HuangguoColors.InsetSurface)
            .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(10.dp))
            .padding(horizontal = 8.dp, vertical = 7.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Text(
            text = label,
            color = HuangguoColors.TextPrimary,
            fontSize = 11.5.sp,
            fontWeight = FontWeight.Bold
        )
        Text(
            text = status,
            color = badgeInk,
            fontSize = 10.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .clip(RoundedCornerShape(6.dp))
                .background(badgeBg)
                .padding(horizontal = 6.dp, vertical = 2.dp)
        )
    }
}
