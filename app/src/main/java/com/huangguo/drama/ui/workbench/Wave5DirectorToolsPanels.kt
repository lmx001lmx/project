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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.huangguo.drama.ui.components.HuangguoIcons
import com.huangguo.drama.ui.theme.HuangguoColors

/**
 * Wave-5 导演工具面板统一测试标签（Undo/Redo 历史条 + 提示词安全自检与节奏优化面板）。
 */
object Wave5TestTags {
    // 方案 Q：分镜 Undo / Redo 历史操作条
    const val UNDO_REDO_BAR = "wave5_undo_redo_bar"
    const val UNDO_BTN = "wave5_undo_btn"
    const val REDO_BTN = "wave5_redo_btn"
    const val UNDO_LABEL = "wave5_undo_label"

    // 方案 O / P：提示词安全自检与节奏优化可折叠面板
    const val SAFETY_PACING_PANEL = "wave5_safety_pacing_panel"
    const val SAFETY_PACING_HEADER = "wave5_safety_pacing_header"
    const val SAFETY_PACING_CONTENT = "wave5_safety_pacing_content"
    const val SAFETY_RISK_BADGE = "wave5_safety_risk_badge"
    const val PACING_SCORE_BADGE = "wave5_pacing_score_badge"
    const val LINT_SUMMARY_TEXT = "wave5_lint_summary_text"
    const val PACING_SUMMARY_TEXT = "wave5_pacing_summary_text"
    const val RUN_PROMPT_LINT_BTN = "wave5_run_prompt_lint_btn"
    const val AUTO_SANITIZE_PROMPTS_BTN = "wave5_auto_sanitize_prompts_btn"
    const val ANALYZE_PACING_BTN = "wave5_analyze_pacing_btn"
    const val AUTO_OPTIMIZE_PACING_BTN = "wave5_auto_optimize_pacing_btn"
}

/**
 * 方案 Q：分镜操作撤销 / 重做紧凑历史条。
 * 采用纯 Column + FlowRow 排版，无内部纵向滚动容器，可安全嵌入任意 LazyColumn。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun StoryboardUndoRedoBar(
    canUndo: Boolean,
    canRedo: Boolean,
    undoCount: Int,
    redoCount: Int,
    nextUndoLabel: String = "",
    onUndo: () -> Unit,
    onRedo: () -> Unit,
    modifier: Modifier = Modifier,
    nextRedoLabel: String? = null
) {
    val safeUndoCount = undoCount.coerceAtLeast(0)
    val safeRedoCount = redoCount.coerceAtLeast(0)
    val cleanUndoLabel = nextUndoLabel.trim()
    val cleanRedoLabel = nextRedoLabel?.trim().orEmpty()

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(HuangguoColors.SurfaceCard)
            .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(14.dp))
            .padding(horizontal = 12.dp, vertical = 10.dp)
            .testTag(Wave5TestTags.UNDO_REDO_BAR),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(28.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(HuangguoColors.AccentSoftBg),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = HuangguoIcons.History,
                    contentDescription = null,
                    tint = HuangguoColors.MangoGold,
                    modifier = Modifier.size(16.dp)
                )
            }

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(1.dp)
            ) {
                Text(
                    text = "分镜操作历史",
                    color = HuangguoColors.TextPrimary,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = when {
                        canUndo && cleanUndoLabel.isNotEmpty() -> "可撤销：$cleanUndoLabel"
                        canRedo && cleanRedoLabel.isNotEmpty() -> "可重做：$cleanRedoLabel"
                        else -> "历史栈 · 可撤销 $safeUndoCount 步 · 可重做 $safeRedoCount 步"
                    },
                    color = HuangguoColors.TextMuted,
                    fontSize = 11.5.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.testTag(Wave5TestTags.UNDO_LABEL)
                )
                if (canUndo && cleanUndoLabel.isNotEmpty() && canRedo && cleanRedoLabel.isNotEmpty()) {
                    Text(
                        text = "可重做：$cleanRedoLabel",
                        color = HuangguoColors.TextMuted,
                        fontSize = 11.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }

        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            OutlinedButton(
                onClick = onUndo,
                enabled = canUndo,
                shape = RoundedCornerShape(9.dp),
                border = BorderStroke(
                    width = 1.dp,
                    color = if (canUndo) {
                        HuangguoColors.MangoGold.copy(alpha = 0.5f)
                    } else {
                        HuangguoColors.BorderSubtle
                    }
                ),
                colors = ButtonDefaults.outlinedButtonColors(
                    containerColor = if (canUndo) HuangguoColors.AccentSoftBg else HuangguoColors.SurfaceElevated,
                    contentColor = HuangguoColors.MangoGold,
                    disabledContainerColor = HuangguoColors.SurfaceElevated,
                    disabledContentColor = HuangguoColors.TextMuted
                ),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                modifier = Modifier.testTag(Wave5TestTags.UNDO_BTN)
            ) {
                Text(
                    text = if (safeUndoCount > 0) "撤销 ($safeUndoCount)" else "撤销",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1
                )
            }

            OutlinedButton(
                onClick = onRedo,
                enabled = canRedo,
                shape = RoundedCornerShape(9.dp),
                border = BorderStroke(
                    width = 1.dp,
                    color = if (canRedo) HuangguoColors.BorderSubtle else HuangguoColors.BorderSubtle
                ),
                colors = ButtonDefaults.outlinedButtonColors(
                    containerColor = HuangguoColors.SurfaceCard,
                    contentColor = HuangguoColors.TextPrimary,
                    disabledContainerColor = HuangguoColors.SurfaceElevated,
                    disabledContentColor = HuangguoColors.TextMuted
                ),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                modifier = Modifier.testTag(Wave5TestTags.REDO_BTN)
            ) {
                Text(
                    text = when {
                        canRedo && cleanRedoLabel.isNotEmpty() && safeRedoCount > 0 ->
                            "重做 ($safeRedoCount)：$cleanRedoLabel"
                        canRedo && cleanRedoLabel.isNotEmpty() ->
                            "重做：$cleanRedoLabel"
                        safeRedoCount > 0 -> "重做 ($safeRedoCount)"
                        else -> "重做"
                    },
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

/**
 * 方案 O / P：提示词安全自检与分镜节奏优化可折叠面板。
 * 采用 Clean Light / Cool-Gray 极简风格，纯 Column + FlowRow，无内部纵向滚动容器。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PromptSafetyAndPacingPanel(
    riskyShotCount: Int,
    highRiskCount: Int,
    lintSummary: String,
    pacingScore: Int?,
    pacingSummary: String,
    initiallyExpanded: Boolean = false,
    onRunPromptLint: () -> Unit,
    onAutoSanitizePrompts: () -> Unit,
    onAnalyzePacing: () -> Unit,
    onAutoOptimizePacing: () -> Unit,
    modifier: Modifier = Modifier
) {
    var expanded by remember(initiallyExpanded) { mutableStateOf(initiallyExpanded) }
    val safeRiskyCount = riskyShotCount.coerceAtLeast(0)
    val safeHighRiskCount = highRiskCount.coerceAtLeast(0)
    val clampedPacingScore = pacingScore?.coerceIn(0, 100)

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(HuangguoColors.SurfaceCard)
            .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(16.dp))
            .padding(14.dp)
            .testTag(Wave5TestTags.SAFETY_PACING_PANEL)
    ) {
        // 可点击折叠标题栏
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .clickable { expanded = !expanded }
                .padding(vertical = 2.dp)
                .testTag(Wave5TestTags.SAFETY_PACING_HEADER),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.weight(1f)
            ) {
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(HuangguoColors.AccentSoftBg),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = HuangguoIcons.Speed,
                        contentDescription = null,
                        tint = HuangguoColors.MangoGold,
                        modifier = Modifier.size(18.dp)
                    )
                }

                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Text(
                        text = "提示词安全自检与节奏优化",
                        color = HuangguoColors.TextPrimary,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "生成前合规预检净化 · 景别与时长节奏诊断调优",
                        color = HuangguoColors.TextMuted,
                        fontSize = 11.5.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                if (safeHighRiskCount > 0 || safeRiskyCount > 0) {
                    val isHighRisk = safeHighRiskCount > 0
                    val badgeBg = if (isHighRisk) HuangguoColors.ErrorSoftBg else HuangguoColors.WarningSoftBg
                    val badgeFg = if (isHighRisk) HuangguoColors.ErrorInk else HuangguoColors.WarningInk
                    val badgeBorder = if (isHighRisk) {
                        HuangguoColors.CrimsonHot.copy(alpha = 0.3f)
                    } else {
                        HuangguoColors.FlameOrange.copy(alpha = 0.35f)
                    }
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(badgeBg)
                            .border(1.dp, badgeBorder, RoundedCornerShape(8.dp))
                            .padding(horizontal = 7.dp, vertical = 3.dp)
                            .testTag(Wave5TestTags.SAFETY_RISK_BADGE),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Warning,
                            contentDescription = "安全风险提示",
                            tint = badgeFg,
                            modifier = Modifier.size(12.dp)
                        )
                        Text(
                            text = if (isHighRisk) "高危 $safeHighRiskCount" else "风险 $safeRiskyCount",
                            color = badgeFg,
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }

                if (clampedPacingScore != null) {
                    val (scoreBg, scoreFg) = when {
                        clampedPacingScore >= 80 -> HuangguoColors.SuccessSoftBg to HuangguoColors.EmeraldDone
                        clampedPacingScore >= 60 -> HuangguoColors.InfoSoftBg to HuangguoColors.SkyProcessing
                        else -> HuangguoColors.WarningSoftBg to HuangguoColors.WarningInk
                    }
                    Text(
                        text = "节奏 ${clampedPacingScore}分",
                        color = scoreFg,
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(scoreBg)
                            .padding(horizontal = 7.dp, vertical = 3.dp)
                            .testTag(Wave5TestTags.PACING_SCORE_BADGE)
                    )
                }

                Icon(
                    imageVector = if (expanded) {
                        Icons.Rounded.KeyboardArrowUp
                    } else {
                        Icons.Rounded.KeyboardArrowDown
                    },
                    contentDescription = if (expanded) "收起面板" else "展开面板",
                    tint = HuangguoColors.TextSecondary,
                    modifier = Modifier.size(20.dp)
                )
            }
        }

        if (expanded) {
            Spacer(modifier = Modifier.height(12.dp))
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag(Wave5TestTags.SAFETY_PACING_CONTENT),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                // 分区 1：提示词安全预检与一键净化（方案 O）
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(HuangguoColors.InsetSurface)
                        .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(12.dp))
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "提示词安全预检",
                            color = HuangguoColors.TextPrimary,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold
                        )
                        val (pillBg, pillFg, pillText) = when {
                            safeHighRiskCount > 0 -> Triple(
                                HuangguoColors.ErrorSoftBg,
                                HuangguoColors.ErrorInk,
                                "风险镜 $safeRiskyCount · 高危 $safeHighRiskCount"
                            )
                            safeRiskyCount > 0 -> Triple(
                                HuangguoColors.WarningSoftBg,
                                HuangguoColors.WarningInk,
                                "风险镜 $safeRiskyCount"
                            )
                            else -> Triple(
                                HuangguoColors.SuccessSoftBg,
                                HuangguoColors.EmeraldDone,
                                "合规通过"
                            )
                        }
                        Text(
                            text = pillText,
                            color = pillFg,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .background(pillBg)
                                .padding(horizontal = 7.dp, vertical = 2.dp)
                        )
                    }

                    Text(
                        text = lintSummary.ifBlank {
                            "尚未执行安全自检，建议在批量出图/出片前扫描违禁词与潜在风控风险。"
                        },
                        color = HuangguoColors.TextSecondary,
                        fontSize = 12.sp,
                        lineHeight = 17.5.sp,
                        modifier = Modifier.testTag(Wave5TestTags.LINT_SUMMARY_TEXT)
                    )

                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Button(
                            onClick = onRunPromptLint,
                            shape = RoundedCornerShape(9.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = HuangguoColors.MangoGold,
                                contentColor = Color.White
                            ),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 7.dp),
                            modifier = Modifier.testTag(Wave5TestTags.RUN_PROMPT_LINT_BTN)
                        ) {
                            Icon(
                                imageVector = HuangguoIcons.Tune,
                                contentDescription = null,
                                modifier = Modifier.size(14.dp)
                            )
                            Spacer(modifier = Modifier.width(5.dp))
                            Text(
                                text = "执行安全自检",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }

                        OutlinedButton(
                            onClick = onAutoSanitizePrompts,
                            shape = RoundedCornerShape(9.dp),
                            border = BorderStroke(1.dp, HuangguoColors.BorderSubtle),
                            colors = ButtonDefaults.outlinedButtonColors(
                                containerColor = HuangguoColors.SurfaceCard,
                                contentColor = HuangguoColors.TextPrimary
                            ),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 7.dp),
                            modifier = Modifier.testTag(Wave5TestTags.AUTO_SANITIZE_PROMPTS_BTN)
                        ) {
                            Icon(
                                imageVector = HuangguoIcons.AutoAwesome,
                                contentDescription = null,
                                tint = HuangguoColors.MangoGold,
                                modifier = Modifier.size(14.dp)
                            )
                            Spacer(modifier = Modifier.width(5.dp))
                            Text(
                                text = "一键安全净化",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                }

                // 分区 2：分镜节奏诊断与自动优化（方案 P）
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(HuangguoColors.InsetSurface)
                        .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(12.dp))
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "分镜节奏诊断与优化",
                            color = HuangguoColors.TextPrimary,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold
                        )
                        val scorePillText = clampedPacingScore?.let { "$it / 100 分" } ?: "待评分"
                        val (scoreBg, scoreFg) = when {
                            clampedPacingScore == null -> HuangguoColors.SurfaceElevated to HuangguoColors.TextMuted
                            clampedPacingScore >= 80 -> HuangguoColors.SuccessSoftBg to HuangguoColors.EmeraldDone
                            clampedPacingScore >= 60 -> HuangguoColors.InfoSoftBg to HuangguoColors.SkyProcessing
                            else -> HuangguoColors.WarningSoftBg to HuangguoColors.WarningInk
                        }
                        Text(
                            text = scorePillText,
                            color = scoreFg,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .background(scoreBg)
                                .padding(horizontal = 7.dp, vertical = 2.dp)
                        )
                    }

                    Text(
                        text = pacingSummary.ifBlank {
                            "尚未分析本集节奏，可一键诊断景别连撞、时长单调与情绪高潮分布。"
                        },
                        color = HuangguoColors.TextSecondary,
                        fontSize = 12.sp,
                        lineHeight = 17.5.sp,
                        modifier = Modifier.testTag(Wave5TestTags.PACING_SUMMARY_TEXT)
                    )

                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Button(
                            onClick = onAnalyzePacing,
                            shape = RoundedCornerShape(9.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = HuangguoColors.MangoGold,
                                contentColor = Color.White
                            ),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 7.dp),
                            modifier = Modifier.testTag(Wave5TestTags.ANALYZE_PACING_BTN)
                        ) {
                            Icon(
                                imageVector = HuangguoIcons.Speed,
                                contentDescription = null,
                                modifier = Modifier.size(14.dp)
                            )
                            Spacer(modifier = Modifier.width(5.dp))
                            Text(
                                text = "分析本集节奏",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }

                        OutlinedButton(
                            onClick = onAutoOptimizePacing,
                            shape = RoundedCornerShape(9.dp),
                            border = BorderStroke(1.dp, HuangguoColors.BorderSubtle),
                            colors = ButtonDefaults.outlinedButtonColors(
                                containerColor = HuangguoColors.SurfaceCard,
                                contentColor = HuangguoColors.TextPrimary
                            ),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 7.dp),
                            modifier = Modifier.testTag(Wave5TestTags.AUTO_OPTIMIZE_PACING_BTN)
                        ) {
                            Icon(
                                imageVector = HuangguoIcons.AutoAwesome,
                                contentDescription = null,
                                tint = HuangguoColors.MangoGold,
                                modifier = Modifier.size(14.dp)
                            )
                            Spacer(modifier = Modifier.width(5.dp))
                            Text(
                                text = "一键节奏优化",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                }
            }
        }
    }
}
