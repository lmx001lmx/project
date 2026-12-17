package com.huangguo.drama.ui.comic

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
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
import com.huangguo.drama.ui.components.DirectorDisclosureCard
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
        var expanded by remember { mutableStateOf(false) }
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(HuangguoColors.InsetSurface)
                    .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(12.dp))
                    .clickable { expanded = !expanded }
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(20.dp)
                        .clip(RoundedCornerShape(999.dp))
                        .background(HuangguoColors.SandContainer),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "5",
                        color = HuangguoColors.MangoGold,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(1.dp)
                ) {
                    Text(
                        text = "出场参考角色锁脸",
                        color = HuangguoColors.TextPrimary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "已锁 ${selectedCharacterSet.size}/${characterOptions.size} 位 · 默认收起，按需展开",
                        color = HuangguoColors.TextMuted,
                        fontSize = 11.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Icon(
                    imageVector = if (expanded) Icons.Rounded.KeyboardArrowUp else Icons.Rounded.KeyboardArrowDown,
                    contentDescription = if (expanded) "收起角色锁脸" else "展开角色锁脸",
                    tint = HuangguoColors.MangoGold,
                    modifier = Modifier.size(18.dp)
                )
            }
            if (expanded) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(HuangguoColors.InsetSurface)
                        .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(14.dp))
                        .padding(horizontal = 12.dp, vertical = 10.dp)
                ) {
                    CharacterLockControls(
                        characterOptions = characterOptions,
                        selectedCharacterSet = selectedCharacterSet,
                        onSelectedCharacterSetChange = onSelectedCharacterSetChange
                    )
                }
            }
        }
    }
}

@Composable
private fun CharacterLockControls(
    characterOptions: List<String>,
    selectedCharacterSet: Set<String>,
    onSelectedCharacterSetChange: (Set<String>) -> Unit,
    showTitle: Boolean = false
) {
    val allSelected = characterOptions.isNotEmpty() && characterOptions.all { it in selectedCharacterSet }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = if (showTitle) {
                    "出场参考角色锁脸 · 已锁 ${selectedCharacterSet.size}/${characterOptions.size}"
                } else {
                    "勾选需要注入形象参考的角色"
                },
                color = if (showTitle) HuangguoColors.TextSecondary else HuangguoColors.TextMuted,
                fontSize = 11.5.sp,
                fontWeight = if (showTitle) FontWeight.SemiBold else FontWeight.Normal,
                modifier = Modifier.weight(1f)
            )
            QuickActionText(
                label = "全选",
                enabled = !allSelected,
                onClick = { onSelectedCharacterSetChange(characterOptions.toSet()) }
            )
            QuickActionText(
                label = "清空",
                enabled = selectedCharacterSet.isNotEmpty(),
                onClick = { onSelectedCharacterSetChange(emptySet()) }
            )
        }
        val distinctCharacters = remember(characterOptions) { characterOptions.distinct() }
        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            items(distinctCharacters, key = { it }) { name ->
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
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    if (selected) {
                        Icon(
                            imageVector = Icons.Rounded.Check,
                            contentDescription = null,
                            tint = HuangguoColors.MangoGold,
                            modifier = Modifier.size(13.dp)
                        )
                    }
                    Text(
                        text = name,
                        color = if (selected) HuangguoColors.MangoGold else HuangguoColors.TextPrimary,
                        fontSize = 12.sp,
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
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
    onRunInBackgroundChange: (Boolean) -> Unit,
    characterOptions: List<String> = emptyList(),
    selectedCharacterSet: Set<String> = emptySet(),
    onSelectedCharacterSetChange: (Set<String>) -> Unit = {},
    splitUltraLongChapters: Boolean = true,
    onSplitUltraLongChaptersChange: ((Boolean) -> Unit)? = null,
    showGenerationControls: Boolean = true
) {
    if (!onConfirmRequestPresent) return

    val estimatedCostText = when {
        missingText -> "正文不全，暂不估价"
        draftOnly -> "0 生图费（仅文字分镜）"
        estimatedImageCostPerPanelCny <= 0.0 -> "绘图单价待核价"
        else -> "约 ¥${String.format(Locale.US, "%.2f", estimatedCreationCostCny)}"
    }
    val adjustedCount = listOf(
        enableQualityGate,
        runInBackground,
        maxBudgetCny > 0.0,
        seedInput.isNotBlank(),
        aspectOverride != ComicPanelAspect.WIDE_16_9,
        !splitUltraLongChapters,
        characterOptions.isNotEmpty() && selectedCharacterSet.size != characterOptions.size
    ).count { it }
    val splitToggle = onSplitUltraLongChaptersChange

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (showGenerationControls) {
        SectionHeading(
            step = qualityGateStep,
            title = "生成方式",
            hint = if (draftOnly) "先审分镜 · 暂不出图" else "直接生成漫画"
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            GenerationModeOption(
                title = "先审分镜",
                badge = "0 生图费",
                description = "只编排文字分镜与对白，不调用绘图模型",
                selected = draftOnly,
                onClick = { onDraftOnlyChange(true) },
                modifier = Modifier.weight(1f)
            )
            GenerationModeOption(
                title = "直接出图",
                badge = "立即生图",
                description = "按分镜直接调用绘图模型生成画面",
                selected = !draftOnly,
                onClick = { onDraftOnlyChange(false) },
                modifier = Modifier.weight(1f)
            )
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(HuangguoColors.InsetSurface)
                .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(12.dp))
                .padding(horizontal = 12.dp, vertical = 9.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = "预计绘图成本",
                    color = HuangguoColors.TextSecondary,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = estimatedCostText,
                    color = if (missingText) HuangguoColors.WarningInk else HuangguoColors.MangoGold,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold
                )
            }
            Text(
                text = if (draftOnly) {
                    "先审分镜不调用绘图模型，0 生图费；AI 改编/编剧模型费用另计。下一步：审阅分镜后按需选格出图。"
                } else {
                    "确认后直接生图，以上仅为绘图预估；AI 改编/编剧模型费用另计。下一步：完成后阅读与导出。"
                },
                color = HuangguoColors.TextMuted,
                fontSize = 11.sp,
                lineHeight = 15.sp
            )
        }
        }

        DirectorDisclosureCard(
            title = "高级设置",
            summary = "角色锁脸 · 质检 · 拆分 · 画幅 · Seed · 预算 · 执行位置",
            badgeText = if (adjustedCount > 0) "已调整 $adjustedCount 项" else null,
            initiallyExpanded = false
        ) {
            if (characterOptions.isNotEmpty()) {
                CharacterLockControls(
                    characterOptions = characterOptions,
                    selectedCharacterSet = selectedCharacterSet,
                    onSelectedCharacterSetChange = onSelectedCharacterSetChange,
                    showTitle = true
                )
                AdvancedDivider()
            }

            AdvancedSwitchRow(
                title = "AI 画质门禁自动质检",
                description = "开启后检查人物、构图与乱码，并按建议返修一次；未配置视觉模型时仅检查本地图片。关闭则快速直出。",
                checked = enableQualityGate,
                onCheckedChange = onEnableQualityGateChange
            )

            AdvancedDivider()

            if (splitToggle != null) {
                AdvancedSwitchRow(
                    title = "超长章节自动无损拆分",
                    description = "开启后超长章节自动拆为多话连载，保持剧情零截断；关闭后不再拆分。",
                    checked = splitUltraLongChapters,
                    onCheckedChange = splitToggle
                )
            } else {
                AdvancedSubsection(title = "超长章节拆分") {
                    Text(
                        text = if (splitPreviewParts.isEmpty()) "当前无需拆分" else "将自动无损拆分，零截断",
                        color = HuangguoColors.TextMuted,
                        fontSize = 11.5.sp
                    )
                }
            }
            if (splitPreviewParts.isNotEmpty()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(HuangguoColors.WarningSoftBg)
                        .border(1.dp, HuangguoColors.DecisionStroke, RoundedCornerShape(10.dp))
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    Text(
                        text = "检测到超长章节，将自动无损拆分为 ${splitPreviewParts.size} 话连载（零截断）",
                        color = HuangguoColors.MangoGold,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = splitPreviewParts.take(4).joinToString("；") { "${it.displayLabel}(${it.estimatedPanels}格)" },
                        color = HuangguoColors.TextSecondary,
                        fontSize = 11.sp,
                        lineHeight = 15.sp
                    )
                }
            }

            AdvancedDivider()

            AdvancedSubsection(title = "默认画幅") {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    listOf(
                        ComicPanelAspect.WIDE_16_9 to "16:9默认",
                        ComicPanelAspect.ULTRAWIDE_21_9 to "21:9宽幕",
                        ComicPanelAspect.TALL_9_16 to "9:16竖屏",
                        null to "智能混合"
                    ).forEach { (aspect, label) ->
                        SmallChoiceChip(
                            label = label,
                            selected = aspectOverride == aspect,
                            onClick = { onAspectOverrideChange(aspect) }
                        )
                    }
                }
            }

            AdvancedDivider()

            AdvancedSubsection(
                title = "固定 Seed（可选）",
                helperText = "用于复现相同画面；留空则随机。"
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedTextField(
                        value = seedInput,
                        onValueChange = { onSeedInputChange(it.filter { ch -> ch.isDigit() }) },
                        label = { Text("Seed 数值", fontSize = 12.sp) },
                        placeholder = { Text("如 420888", fontSize = 12.5.sp) },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = HuangguoColors.MangoGold,
                            unfocusedBorderColor = HuangguoColors.BorderSubtle,
                            focusedLabelColor = HuangguoColors.MangoGold,
                            unfocusedLabelColor = HuangguoColors.TextMuted
                        )
                    )
                    if (onOpenComicBible != null) {
                        TextButton(
                            onClick = onOpenComicBible,
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                        ) {
                            Text(
                                text = "视觉圣经设置",
                                color = HuangguoColors.MangoGold,
                                fontWeight = FontWeight.Bold,
                                fontSize = 12.sp
                            )
                        }
                    }
                }
            }

            AdvancedDivider()

            AdvancedSubsection(
                title = "预算熔断上限",
                helperText = "达到上限会自动暂停并保留已完成章节，审批后可继续或续跑。"
            ) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    listOf(0.0 to "不限", 2.0 to "¥2", 5.0 to "¥5", 10.0 to "¥10").forEach { (cap, label) ->
                        SmallChoiceChip(
                            label = label,
                            selected = maxBudgetCny == cap,
                            onClick = { onMaxBudgetCnyChange(cap) }
                        )
                    }
                }
            }

            AdvancedDivider()

            AdvancedSubsection(
                title = "执行位置",
                helperText = "后台只是队列执行位置，支持切出与断点续跑；可与先审分镜或直接出图任意搭配，互不排斥。"
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    DirectionOptionPill(
                        label = "前台执行",
                        selected = !runInBackground,
                        onClick = { onRunInBackgroundChange(false) },
                        modifier = Modifier.weight(1f)
                    )
                    DirectionOptionPill(
                        label = "后台队列",
                        selected = runInBackground,
                        onClick = { onRunInBackgroundChange(true) },
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }
    }
}

@Composable
private fun GenerationModeOption(
    title: String,
    badge: String,
    description: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            .background(if (selected) HuangguoColors.AccentSoftBg else HuangguoColors.SurfaceCard)
            .border(
                width = if (selected) 1.5.dp else 1.dp,
                color = if (selected) HuangguoColors.MangoGold else HuangguoColors.BorderSubtle,
                shape = RoundedCornerShape(14.dp)
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 9.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = title,
                color = if (selected) HuangguoColors.MangoGold else HuangguoColors.TextPrimary,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            if (selected) {
                Icon(
                    imageVector = Icons.Rounded.CheckCircle,
                    contentDescription = "已选中",
                    tint = HuangguoColors.MangoGold,
                    modifier = Modifier.size(15.dp)
                )
            }
        }
        Text(
            text = badge,
            color = if (selected) HuangguoColors.MangoGold else HuangguoColors.MangoAmber,
            fontSize = 10.5.sp,
            fontWeight = FontWeight.SemiBold
        )
        Text(
            text = description,
            color = HuangguoColors.TextMuted,
            fontSize = 11.sp,
            lineHeight = 14.5.sp,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun AdvancedSwitchRow(
    title: String,
    description: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .clickable { onCheckedChange(!checked) }
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = title,
                color = HuangguoColors.TextPrimary,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold
            )
            Text(
                text = description,
                color = HuangguoColors.TextMuted,
                fontSize = 11.sp,
                lineHeight = 15.sp
            )
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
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

@Composable
private fun AdvancedSubsection(
    title: String,
    helperText: String? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            text = title,
            color = HuangguoColors.TextSecondary,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold
        )
        content()
        if (!helperText.isNullOrBlank()) {
            Text(
                text = helperText,
                color = HuangguoColors.TextMuted,
                fontSize = 11.sp,
                lineHeight = 15.sp
            )
        }
    }
}

@Composable
private fun SmallChoiceChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(if (selected) HuangguoColors.MangoGold else HuangguoColors.SurfaceCard)
            .border(
                width = 1.dp,
                color = if (selected) HuangguoColors.MangoGold else HuangguoColors.BorderSubtle,
                shape = RoundedCornerShape(999.dp)
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 6.dp)
    ) {
        Text(
            text = label,
            color = if (selected) Color.White else HuangguoColors.TextPrimary,
            fontSize = 11.5.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium
        )
    }
}

@Composable
private fun AdvancedDivider() {
    HorizontalDivider(color = HuangguoColors.BorderSubtle, thickness = 1.dp)
}

@Composable
private fun QuickActionText(
    label: String,
    enabled: Boolean,
    onClick: () -> Unit
) {
    Text(
        text = label,
        color = if (enabled) HuangguoColors.MangoGold else HuangguoColors.TextMuted.copy(alpha = 0.55f),
        fontSize = 11.5.sp,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 6.dp, vertical = 2.dp)
    )
}
