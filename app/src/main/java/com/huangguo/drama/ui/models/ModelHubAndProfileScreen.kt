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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.huangguo.drama.data.local.WatchHistoryEntity
import com.huangguo.drama.data.remote.ConnectionTestResult
import com.huangguo.drama.data.remote.PreflightCheckItem
import com.huangguo.drama.data.remote.PreflightReport
import com.huangguo.drama.data.remote.PreflightStatus
import com.huangguo.drama.data.remote.ProductionPreflightChecker
import com.huangguo.drama.domain.model.ImageHostConfig
import com.huangguo.drama.domain.model.ImageHostMode
import com.huangguo.drama.domain.model.ImageModelConfig
import com.huangguo.drama.domain.model.ImageProviderType
import com.huangguo.drama.domain.model.LipSyncModelConfig
import com.huangguo.drama.domain.model.LipSyncProviderType
import com.huangguo.drama.domain.model.LlmModelConfig
import com.huangguo.drama.domain.model.TtsModelConfig
import com.huangguo.drama.domain.model.TtsProviderType
import com.huangguo.drama.domain.model.TaskLogEntry
import com.huangguo.drama.domain.model.TheaterDramaItem
import com.huangguo.drama.domain.model.VideoModelConfig
import com.huangguo.drama.domain.model.VideoProviderType
import com.huangguo.drama.ui.components.MangoGradientButton
import com.huangguo.drama.ui.theme.HuangguoColors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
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
    modifier: Modifier = Modifier
) {
    val scope = rememberCoroutineScope()
    var selectedTab by remember { mutableIntStateOf(0) }
    val tabs = listOf("视频 & 体检", "生图 & 图床", "编剧/语音 & 日志")

    var editingProvider by remember { mutableStateOf<VideoModelConfig?>(null) }
    var testNotice by remember { mutableStateOf<String?>(null) }
    var testingProviders by remember { mutableStateOf(emptySet<String>()) }
    val preflightChecker = remember { ProductionPreflightChecker() }
    var preflightReport by remember { mutableStateOf<PreflightReport?>(null) }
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
                Triple("配音", ttsConfig.providerType == TtsProviderType.ANDROID_LOCAL || ttsConfig.apiKey.isNotBlank(), 2),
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
                Text("关闭", color = HuangguoColors.TextMuted, fontSize = 11.sp, modifier = Modifier.clickable { testNotice = null })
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
                                        val report = preflightChecker.runPreflightCheck(
                                            videoConfig = primaryVideo,
                                            backupVideoConfigs = backups,
                                            imageConfig = imageConfig,
                                            ttsConfig = ttsConfig,
                                            lipSyncConfig = lipSyncConfig,
                                            imageHostConfig = imageHostConfig,
                                            llmConfig = llmConfig,
                                            probeRemote = true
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
            }

            1 -> ImageAndHostTab(
                imageConfig = imageConfig,
                imageHostConfig = imageHostConfig,
                onSaveImage = {
                    onSaveImageConfig(it)
                    testNotice = "文生图关键帧配置已保存"
                },
                onSaveImageHost = onSaveImageHostConfig,
                onNotice = { testNotice = it }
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
                onClearLogs = onClearLogs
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
                        "一键诊断编剧/生图/视频容灾/TTS/图床/对口型"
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
    onNotice: (String) -> Unit
) {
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
    onClearLogs: () -> Unit
) {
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
            }
        }


        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(HuangguoIcons.Terminal, contentDescription = null, tint = HuangguoColors.SkyProcessing, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("第三方视频接口调用监控 (${taskLogs.size})", color = HuangguoColors.TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                }
                if (taskLogs.isNotEmpty()) {
                    Text("清空", color = HuangguoColors.TextMuted, fontSize = 12.sp, modifier = Modifier.clickable { onClearLogs() })
                }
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
    }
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
                                    contentDescription = null,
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
