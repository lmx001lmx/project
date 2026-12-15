package com.huangguo.drama.ui.comic

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.huangguo.drama.comic.ComicArtStyle
import com.huangguo.drama.comic.ComicEpisodeSplitPart
import com.huangguo.drama.comic.ComicFormat
import com.huangguo.drama.comic.ComicPanelAspect
import com.huangguo.drama.ui.theme.HuangguoColors
import java.util.Locale

@Composable
internal fun ComicCreationFormatSection(
    selectedFormat: ComicFormat,
    onSelectedFormatChange: (ComicFormat) -> Unit,
    rightToLeft: Boolean,
    onRightToLeftChange: (Boolean) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SectionHeading(
            step = "2",
            title = "漫画形态",
            hint = "生成后仍可在阅读器内切换"
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            listOf(ComicFormat.WEBTOON_STRIP, ComicFormat.MANGA_PAGE).forEach { format ->
                val selected = format == selectedFormat
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(16.dp))
                        .background(if (selected) HuangguoColors.AccentSoftBg else HuangguoColors.SurfaceCard)
                        .border(
                            width = if (selected) 1.5.dp else 1.dp,
                            color = if (selected) HuangguoColors.MangoGold else HuangguoColors.BorderSubtle,
                            shape = RoundedCornerShape(16.dp)
                        )
                        .clickable { onSelectedFormatChange(format) }
                        .padding(horizontal = 12.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = format.label,
                            color = if (selected) HuangguoColors.MangoGold else HuangguoColors.TextPrimary,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (selected) {
                            Icon(
                                imageVector = Icons.Rounded.CheckCircle,
                                contentDescription = "已选中",
                                tint = HuangguoColors.MangoGold,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                    Text(
                        text = format.subtitle,
                        color = HuangguoColors.TextMuted,
                        fontSize = 11.5.sp,
                        lineHeight = 16.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }

        // 日漫阅读方向（仅在选择传统页漫 MANGA_PAGE 时展示）
        if (selectedFormat == ComicFormat.MANGA_PAGE) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(HuangguoColors.InsetSurface)
                    .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(14.dp))
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "日漫阅读方向",
                        color = HuangguoColors.TextPrimary,
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = if (rightToLeft) "日式传统翻页" else "国漫通用顺序",
                        color = HuangguoColors.TextMuted,
                        fontSize = 11.sp
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    DirectionOptionPill(
                        label = "从左到右 (LTR)",
                        selected = !rightToLeft,
                        onClick = { onRightToLeftChange(false) },
                        modifier = Modifier.weight(1f)
                    )
                    DirectionOptionPill(
                        label = "日漫从右到左 (RTL)",
                        selected = rightToLeft,
                        onClick = { onRightToLeftChange(true) },
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }
    }
}

@Composable
internal fun ComicCreationArtStyleSection(
    selectedStyle: ComicArtStyle,
    onSelectedStyleChange: (ComicArtStyle) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SectionHeading(
            step = "3",
            title = "漫画画风",
            hint = "${ComicArtStyle.entries.size} 种内置风格"
        )
        val styleRows = remember { ComicArtStyle.entries.chunked(2) }
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            styleRows.forEach { rowStyles ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    rowStyles.forEach { style ->
                        ArtStyleGridCard(
                            style = style,
                            selected = style == selectedStyle,
                            onClick = { onSelectedStyleChange(style) },
                            modifier = Modifier.weight(1f)
                        )
                    }
                    if (rowStyles.size == 1) {
                        Spacer(modifier = Modifier.weight(1f))
                    }
                }
            }
        }
    }
}

private val TargetPanelCountOptions: List<Pair<Int?, String>> = listOf(
    null to "自动",
    6 to "6格",
    8 to "8格",
    12 to "12格",
    16 to "16格"
)

@Composable
internal fun ComicCreationPanelCountSection(
    targetPanelCount: Int?,
    onTargetPanelCountChange: (Int?) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SectionHeading(
            step = "4",
            title = "目标分格数",
            hint = targetPanelCount?.let { "每章约 $it 格" } ?: "按剧情密度自动拆分"
        )
        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            items(TargetPanelCountOptions, key = { it.second }) { (count, label) ->
                val selected = targetPanelCount == count
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(if (selected) HuangguoColors.MangoGold else HuangguoColors.SurfaceCard)
                        .border(
                            width = 1.dp,
                            color = if (selected) HuangguoColors.MangoGold else HuangguoColors.BorderSubtle,
                            shape = RoundedCornerShape(999.dp)
                        )
                        .clickable { onTargetPanelCountChange(count) }
                        .padding(horizontal = 14.dp, vertical = 8.dp)
                ) {
                    Text(
                        text = label,
                        color = if (selected) Color.White else HuangguoColors.TextPrimary,
                        fontSize = 12.5.sp,
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium
                    )
                }
            }
        }
    }
}

@Composable
internal fun ComicCreationCharactersSection(
    characterOptions: List<String>,
    selectedCharacterSet: Set<String>,
    onSelectedCharacterSetChange: (Set<String>) -> Unit
) {
    if (characterOptions.isNotEmpty()) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SectionHeading(
                step = "5",
                title = "出场参考角色锁脸",
                hint = "已锁 ${selectedCharacterSet.size}/${characterOptions.size} 位角色"
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = "勾选需要注入形象参考的角色",
                    color = HuangguoColors.TextMuted,
                    fontSize = 11.5.sp
                )
                val allCharsSelected = selectedCharacterSet.size == characterOptions.size
                Text(
                    text = if (allCharsSelected) "全部取消" else "全选角色",
                    color = HuangguoColors.MangoGold,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .clickable {
                            onSelectedCharacterSetChange(if (allCharsSelected) {
                                emptySet()
                            } else {
                                characterOptions.toSet()
                            })
                        }
                        .padding(horizontal = 6.dp, vertical = 2.dp)
                )
            }
            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(characterOptions, key = { it }) { name ->
                    val selected = name in selectedCharacterSet
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .background(if (selected) HuangguoColors.AccentSoftBg else HuangguoColors.SurfaceCard)
                            .border(
                                width = if (selected) 1.5.dp else 1.dp,
                                color = if (selected) HuangguoColors.MangoGold else HuangguoColors.BorderSubtle,
                                shape = RoundedCornerShape(999.dp)
                            )
                            .clickable {
                                onSelectedCharacterSetChange(if (selected) {
                                    selectedCharacterSet - name
                                } else {
                                    selectedCharacterSet + name
                                })
                            }
                            .padding(horizontal = 12.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        if (selected) {
                            Icon(
                                imageVector = Icons.Rounded.Check,
                                contentDescription = null,
                                tint = HuangguoColors.MangoGold,
                                modifier = Modifier.size(14.dp)
                            )
                        }
                        Text(
                            text = name,
                            color = if (selected) HuangguoColors.MangoGold else HuangguoColors.TextPrimary,
                            fontSize = 12.5.sp,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun ComicCreationQualityAndAdvancedSection(
    qualityGateStep: String,
    enableQualityGate: Boolean,
    onEnableQualityGateChange: (Boolean) -> Unit,
    onConfirmRequestPresent: Boolean,
    splitPreviewParts: List<ComicEpisodeSplitPart>,
    aspectOverride: ComicPanelAspect?,
    onAspectOverrideChange: (ComicPanelAspect?) -> Unit,
    seedInput: String,
    onSeedInputChange: (String) -> Unit,
    onOpenComicBible: (() -> Unit)?,
    maxBudgetCny: Double,
    onMaxBudgetCnyChange: (Double) -> Unit,
    missingText: Boolean,
    draftOnly: Boolean,
    onDraftOnlyChange: (Boolean) -> Unit,
    estimatedCreationCostCny: Double,
    estimatedImageCostPerPanelCny: Double,
    runInBackground: Boolean,
    onRunInBackgroundChange: (Boolean) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SectionHeading(
            step = qualityGateStep,
            title = "画质质检",
            hint = if (enableQualityGate) "已开启自动门禁" else "快速直出模式"
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(16.dp))
                .background(if (enableQualityGate) HuangguoColors.AccentSoftBg else HuangguoColors.SurfaceCard)
                .border(
                    width = if (enableQualityGate) 1.5.dp else 1.dp,
                    color = if (enableQualityGate) HuangguoColors.MangoGold else HuangguoColors.BorderSubtle,
                    shape = RoundedCornerShape(16.dp)
                )
                .clickable { onEnableQualityGateChange(!enableQualityGate) }
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = "AI 画质门禁自动质检",
                    color = HuangguoColors.TextPrimary,
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "配置视觉模型后检查人物、构图和乱码，按建议返修一次。未配置时仅检查本地图片。",
                    color = HuangguoColors.TextMuted,
                    fontSize = 11.5.sp,
                    lineHeight = 15.5.sp
                )
            }
            Switch(
                checked = enableQualityGate,
                onCheckedChange = { onEnableQualityGateChange(it) },
                colors = SwitchDefaults.colors(
                    checkedThumbColor = Color.White,
                    checkedTrackColor = HuangguoColors.MangoGold,
                    uncheckedThumbColor = HuangguoColors.TextMuted,
                    uncheckedTrackColor = HuangguoColors.SandContainer,
                    uncheckedBorderColor = HuangguoColors.BorderSubtle
                )
            )
        }

        if (onConfirmRequestPresent) {
            // 超长章无损拆分提示与先审分镜开关、默认画幅、固定 Seed 与预算上限
            if (splitPreviewParts.isNotEmpty()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(HuangguoColors.WarningSoftBg)
                        .border(1.dp, HuangguoColors.DecisionStroke, RoundedCornerShape(14.dp))
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = "检测到超长章节，将自动无损拆分为 ${splitPreviewParts.size} 话连载（零截断）",
                        color = HuangguoColors.MangoGold,
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = splitPreviewParts.take(4).joinToString("；") { "${it.displayLabel}(${it.estimatedPanels}格)" },
                        color = HuangguoColors.TextSecondary,
                        fontSize = 11.5.sp
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("默认画幅：", color = HuangguoColors.TextSecondary, fontSize = 12.sp)
                listOf(
                    ComicPanelAspect.WIDE_16_9 to "16:9默认",
                    ComicPanelAspect.ULTRAWIDE_21_9 to "21:9宽幕",
                    ComicPanelAspect.TALL_9_16 to "9:16竖屏",
                    null to "智能混合"
                ).forEach { (aspect, label) ->
                    val active = aspectOverride == aspect
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .background(if (active) HuangguoColors.MangoGold else HuangguoColors.SandContainer)
                            .clickable { onAspectOverrideChange(aspect) }
                            .padding(horizontal = 9.dp, vertical = 4.dp)
                    ) {
                        Text(
                            text = label,
                            color = if (active) Color.White else HuangguoColors.TextPrimary,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedTextField(
                    value = seedInput,
                    onValueChange = { onSeedInputChange(it.filter { ch -> ch.isDigit() }) },
                    label = { Text("固定 Seed（可选）") },
                    placeholder = { Text("如 420888") },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = HuangguoColors.MangoGold,
                        unfocusedBorderColor = HuangguoColors.BorderSubtle
                    )
                )
                if (onOpenComicBible != null) {
                    TextButton(onClick = onOpenComicBible) {
                        Text("视觉圣经设置", color = HuangguoColors.MangoGold, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                    }
                }
            }

            // 预算熔断上限（仅后台或批量时常用）
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("预算熔断：", color = HuangguoColors.TextSecondary, fontSize = 12.sp)
                listOf(0.0 to "不限", 2.0 to "¥2", 5.0 to "¥5", 10.0 to "¥10").forEach { (cap, label) ->
                    val active = maxBudgetCny == cap
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .background(if (active) HuangguoColors.MangoGold else HuangguoColors.SandContainer)
                            .clickable { onMaxBudgetCnyChange(cap) }
                            .padding(horizontal = 9.dp, vertical = 4.dp)
                    ) {
                        Text(
                            text = label,
                            color = if (active) Color.White else HuangguoColors.TextPrimary,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
                Spacer(modifier = Modifier.weight(1f))
                Text(
                    text = when {
                        missingText -> "正文不全，暂不估价"
                        draftOnly -> "仅改编，编剧费用另计"
                        estimatedImageCostPerPanelCny <= 0 -> "请配置绘图模型"
                        else -> "绘图约¥${String.format(Locale.US, "%.2f", estimatedCreationCostCny)}"
                    },
                    color = HuangguoColors.MangoGold,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.Bold
                )
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(if (draftOnly) HuangguoColors.AccentSoftBg else HuangguoColors.SurfaceCard)
                    .border(
                        width = if (draftOnly) 1.5.dp else 1.dp,
                        color = if (draftOnly) HuangguoColors.MangoGold else HuangguoColors.BorderSubtle,
                        shape = RoundedCornerShape(16.dp)
                    )
                    .clickable { onDraftOnlyChange(!draftOnly) }
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = "先审分镜再出图（草稿模式 · 0 生图费）",
                        color = HuangguoColors.TextPrimary,
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "先编排文字分镜与对白，确认无误后再勾选需要绘制的分格。",
                        color = HuangguoColors.TextMuted,
                        fontSize = 11.5.sp,
                        lineHeight = 15.5.sp
                    )
                }
                Switch(
                    checked = draftOnly,
                    onCheckedChange = { onDraftOnlyChange(it) },
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = Color.White,
                        checkedTrackColor = HuangguoColors.MangoGold
                    )
                )
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(if (runInBackground) HuangguoColors.AccentSoftBg else HuangguoColors.SurfaceCard)
                    .border(
                        width = if (runInBackground) 1.5.dp else 1.dp,
                        color = if (runInBackground) HuangguoColors.MangoGold else HuangguoColors.BorderSubtle,
                        shape = RoundedCornerShape(16.dp)
                    )
                    .clickable { onRunInBackgroundChange(!runInBackground) }
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Text(
                        text = "后台持续生成（支持切出/断点续跑）",
                        color = HuangguoColors.TextPrimary,
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "使用 WorkManager 在后台逐章生图与排版，支持断点恢复与任务队列管理。",
                        color = HuangguoColors.TextMuted,
                        fontSize = 11.5.sp,
                        lineHeight = 15.5.sp
                    )
                }
                Switch(
                    checked = runInBackground,
                    onCheckedChange = { onRunInBackgroundChange(it) },
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = Color.White,
                        checkedTrackColor = HuangguoColors.MangoGold,
                        uncheckedThumbColor = HuangguoColors.TextMuted,
                        uncheckedTrackColor = HuangguoColors.SandContainer,
                        uncheckedBorderColor = HuangguoColors.BorderSubtle
                    )
                )
            }
        }
    }
}
