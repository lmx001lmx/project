package com.huangguo.drama.ui.workbench

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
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
