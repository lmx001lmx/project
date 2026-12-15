package com.huangguo.drama.ui.workbench

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.huangguo.drama.media.ExportDeliveryHelper
import com.huangguo.drama.media.PublishPlatformPreset
import com.huangguo.drama.ui.components.HuangguoIcons
import com.huangguo.drama.ui.theme.HuangguoColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 面板 3：专业后期导出与多平台发行面板。
 * 提供 FCPXML 1.10、ASS 样式字幕与多平台发行包入口与状态回显。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ProExportAndPublishPanel(
    status: ProExportStatusUi = ProExportStatusUi(),
    canExport: Boolean = true,
    initiallyExpanded: Boolean = true,
    onExportFcpxml: () -> Unit,
    onExportAssSubtitle: () -> Unit,
    onGeneratePublishPack: () -> Unit,
    modifier: Modifier = Modifier,
    selectedPlatform: PublishPlatformPreset = PublishPlatformPreset.BILIBILI_1080P,
    onSelectPlatform: ((PublishPlatformPreset) -> Unit)? = null,
    onExportProjectFcpxml: (() -> Unit)? = null
) {
    var expanded by remember(initiallyExpanded) { mutableStateOf(initiallyExpanded) }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var deliveryFeedback by remember(status.lastOutputPath) { mutableStateOf<String?>(null) }
    var existingOutputFile by remember(status.lastOutputPath) { mutableStateOf<File?>(null) }
    LaunchedEffect(status.lastOutputPath) {
        existingOutputFile = resolveExistingOutputFileOnIo(status.lastOutputPath)
    }
    val actionsEnabled = canExport && !status.isBusy
    val statusBadge = when {
        status.isBusy -> "导出中..."
        status.isError -> "导出异常"
        status.lastMessage.isNotBlank() -> "已生成"
        else -> if (onExportProjectFcpxml != null) "5 项交付" else "4 项交付"
    }

    Wave3CollapsiblePanelCard(
        title = "专业后期导出与多平台发行",
        subtitle = "面向 DaVinci Resolve / Final Cut Pro 精剪与全平台宣发交付",
        icon = HuangguoIcons.Publish,
        countBadgeText = statusBadge,
        expanded = expanded,
        onToggleExpanded = { expanded = !expanded },
        cardTestTag = Wave3TestTags.EXPORT_PANEL,
        headerTestTag = Wave3TestTags.EXPORT_HEADER,
        contentTestTag = Wave3TestTags.EXPORT_CONTENT,
        modifier = modifier
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            ProExportActionRow(
                title = ProExportActionUi.FCPXML_1_10.label,
                description = "输出含多轨时间码、分镜片段与音频对齐信息的 FCPXML 1.10 工程文件",
                icon = HuangguoIcons.MovieCreation,
                isPrimary = true,
                enabled = actionsEnabled,
                isActive = status.isBusy && status.activeAction == ProExportActionUi.FCPXML_1_10,
                onClick = onExportFcpxml,
                testTag = Wave3TestTags.EXPORT_FCPXML_BTN
            )

            if (onExportProjectFcpxml != null) {
                ProExportActionRow(
                    title = ProExportActionUi.FCPXML_MULTI_CHAPTER.label,
                    description = "将全项目已成片多章节按时间码顺序打包为单一 FCPXML 1.10 精剪工程",
                    icon = HuangguoIcons.MovieCreation,
                    isPrimary = false,
                    enabled = actionsEnabled,
                    isActive = status.isBusy && status.activeAction == ProExportActionUi.FCPXML_MULTI_CHAPTER,
                    onClick = onExportProjectFcpxml,
                    testTag = Wave3TestTags.EXPORT_PROJECT_FCPXML_BTN
                )
            }

            ProExportActionRow(
                title = ProExportActionUi.ASS_SUBTITLE.label,
                description = "按角色色标、描边阴影与电影安全区生成高级 ASS 样式字幕",
                icon = HuangguoIcons.Subtitles,
                isPrimary = false,
                enabled = actionsEnabled,
                isActive = status.isBusy && status.activeAction == ProExportActionUi.ASS_SUBTITLE,
                onClick = onExportAssSubtitle,
                testTag = Wave3TestTags.EXPORT_ASS_BTN
            )

            // Wave-5：多平台发行规格预设切换（紧贴发行包按钮上方）
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(HuangguoColors.InsetSurface)
                    .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(10.dp))
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = "目标发行平台：${selectedPlatform.displayName}（${selectedPlatform.aspectRatio}）",
                    color = HuangguoColors.TextSecondary,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    PublishPlatformPreset.entries.forEach { preset ->
                        val chipLabel = when (preset) {
                            PublishPlatformPreset.BILIBILI_1080P -> "B站 16:9"
                            PublishPlatformPreset.YOUTUBE_4K_READY -> "YouTube"
                            PublishPlatformPreset.DOUYIN_VERTICAL -> "抖音 9:16"
                            PublishPlatformPreset.XIAOHONGSHU_PORTRAIT -> "小红书 3:4"
                            PublishPlatformPreset.UNIVERSAL_ARCHIVE -> "通用归档"
                        }
                        Wave3SelectableChip(
                            text = chipLabel,
                            selected = selectedPlatform == preset,
                            onClick = { onSelectPlatform?.invoke(preset) },
                            modifier = Modifier.testTag("${Wave3TestTags.EXPORT_PLATFORM_PREFIX}${preset.name}")
                        )
                    }
                }
            }

            ProExportActionRow(
                title = ProExportActionUi.MULTI_PLATFORM_PUBLISH_PACK.label,
                description = "一键生成各平台标题、简介、标签话题、章节时间码与封面文案包",
                icon = HuangguoIcons.Publish,
                isPrimary = false,
                enabled = actionsEnabled,
                isActive = status.isBusy && status.activeAction == ProExportActionUi.MULTI_PLATFORM_PUBLISH_PACK,
                onClick = onGeneratePublishPack,
                testTag = Wave3TestTags.EXPORT_PUBLISH_PACK_BTN
            )
        }

        if (status.isBusy || status.lastMessage.isNotBlank() || status.lastOutputPath.isNotBlank()) {
            Spacer(modifier = Modifier.height(10.dp))
            val (bannerBg, bannerFg) = when {
                status.isBusy -> HuangguoColors.InfoSoftBg to HuangguoColors.SkyProcessing
                status.isError -> HuangguoColors.ErrorSoftBg to HuangguoColors.ErrorInk
                else -> HuangguoColors.SuccessSoftBg to HuangguoColors.EmeraldDone
            }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(bannerBg)
                    .border(1.dp, bannerFg.copy(alpha = 0.22f), RoundedCornerShape(10.dp))
                    .padding(horizontal = 12.dp, vertical = 9.dp)
                    .testTag(Wave3TestTags.EXPORT_STATUS_BANNER),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                val headline = when {
                    status.isBusy -> "正在执行：${status.activeAction?.label ?: "专业导出任务"}..."
                    status.lastMessage.isNotBlank() -> status.lastMessage
                    else -> "导出已完成"
                }
                Text(
                    text = headline,
                    color = bannerFg,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    lineHeight = 17.sp
                )
                if (status.lastOutputPath.isNotBlank()) {
                    Text(
                        text = "输出位置：${status.lastOutputPath}",
                        color = HuangguoColors.TextSecondary,
                        fontSize = 11.5.sp,
                        lineHeight = 16.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                val readyOutputFile = existingOutputFile
                if (!status.isBusy && readyOutputFile != null) {
                    Spacer(modifier = Modifier.height(4.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        OutlinedButton(
                            onClick = {
                                ExportDeliveryHelper.shareFile(
                                    context = context,
                                    file = readyOutputFile,
                                    chooserTitle = "分享 ${readyOutputFile.name}"
                                ).onFailure { err ->
                                    deliveryFeedback = "系统分享失败：${err.message ?: "未知错误"}"
                                }
                            },
                            shape = RoundedCornerShape(8.dp),
                            border = BorderStroke(1.dp, HuangguoColors.MangoGold.copy(alpha = 0.5f)),
                            colors = ButtonDefaults.outlinedButtonColors(
                                containerColor = HuangguoColors.SurfaceCard,
                                contentColor = HuangguoColors.MangoGold
                            ),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                        ) {
                            Text(text = "系统分享", fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold)
                        }
                        OutlinedButton(
                            onClick = {
                                scope.launch {
                                    val savedResult = withContext(Dispatchers.IO) {
                                        ExportDeliveryHelper.saveFileToPublicDownloads(context, readyOutputFile)
                                    }
                                    deliveryFeedback = savedResult.fold(
                                        onSuccess = { if (it.startsWith("content://")) "已保存到下载目录：${readyOutputFile.name}" else "已保存到应用目录：$it" },
                                        onFailure = { err -> "保存到下载失败：${err.message ?: "未知错误"}" }
                                    )
                                }
                            },
                            shape = RoundedCornerShape(8.dp),
                            border = BorderStroke(1.dp, HuangguoColors.BorderSubtle),
                            colors = ButtonDefaults.outlinedButtonColors(
                                containerColor = HuangguoColors.SurfaceCard,
                                contentColor = HuangguoColors.TextPrimary
                            ),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                        ) {
                            Text(text = "保存到下载", fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                    if (!deliveryFeedback.isNullOrBlank()) {
                        Text(
                            text = deliveryFeedback.orEmpty(),
                            color = HuangguoColors.TextSecondary,
                            fontSize = 11.sp,
                            lineHeight = 15.sp
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ProExportActionRow(
    title: String,
    description: String,
    icon: ImageVector,
    isPrimary: Boolean,
    enabled: Boolean,
    isActive: Boolean,
    onClick: () -> Unit,
    testTag: String
) {
    val bgColor = when {
        !enabled -> HuangguoColors.SurfaceElevated
        isPrimary -> HuangguoColors.MangoGold
        else -> HuangguoColors.InsetSurface
    }
    val borderColor = when {
        isPrimary && enabled -> HuangguoColors.MangoGold
        else -> HuangguoColors.BorderSubtle
    }
    val titleColor = when {
        !enabled -> HuangguoColors.TextMuted
        isPrimary -> Color.White
        else -> HuangguoColors.TextPrimary
    }
    val descColor = when {
        !enabled -> HuangguoColors.TextMuted
        isPrimary -> Color.White.copy(alpha = 0.88f)
        else -> HuangguoColors.TextSecondary
    }
    val iconTint = when {
        !enabled -> HuangguoColors.TextMuted
        isPrimary -> Color.White
        else -> HuangguoColors.MangoGold
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(bgColor)
            .border(1.dp, borderColor, RoundedCornerShape(12.dp))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp)
            .testTag(testTag),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Box(
            modifier = Modifier
                .size(32.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(
                    if (isPrimary && enabled) Color.White.copy(alpha = 0.16f)
                    else HuangguoColors.AccentSoftBg
                ),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = iconTint,
                modifier = Modifier.size(17.dp)
            )
        }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = if (isActive) "$title（处理中...）" else title,
                color = titleColor,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = description,
                color = descColor,
                fontSize = 11.5.sp,
                lineHeight = 15.5.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

suspend fun resolveExistingOutputFileOnIo(outputPath: String): File? {
    val trimmed = outputPath.trim()
    if (trimmed.isEmpty()) return null
    return withContext(Dispatchers.IO) {
        File(trimmed).takeIf { it.exists() && it.isFile }
    }
}
