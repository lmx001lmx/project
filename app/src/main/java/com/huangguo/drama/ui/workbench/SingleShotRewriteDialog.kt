package com.huangguo.drama.ui.workbench

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.huangguo.drama.data.remote.ShotRewriteContext
import com.huangguo.drama.data.remote.ShotRewritePreset
import com.huangguo.drama.data.remote.ShotRewriteProposal
import com.huangguo.drama.data.remote.SingleShotAiRewriter
import com.huangguo.drama.domain.model.CameraMovement
import com.huangguo.drama.domain.model.LlmModelConfig
import com.huangguo.drama.ui.theme.HuangguoColors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/**
 * 便捷重载：直接传入 [LlmModelConfig] 与 [SingleShotAiRewriter]。
 */
@Composable
fun SingleShotRewriteDialog(
    context: ShotRewriteContext,
    llmConfig: LlmModelConfig,
    onApplyProposal: (ShotRewriteProposal) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    rewriter: SingleShotAiRewriter = remember { SingleShotAiRewriter() },
    budgetGate: (suspend (Double, String) -> Unit)? = null
) {
    SingleShotRewriteDialog(
        context = context,
        onGenerateProposal = { preset, customInstruction ->
            rewriter.rewriteShot(
                config = llmConfig,
                context = context,
                preset = preset,
                customInstruction = customInstruction,
                budgetGate = budgetGate
            )
        },
        onApplyProposal = onApplyProposal,
        onDismiss = onDismiss,
        modifier = modifier
    )
}

/**
 * P1-2 单镜上下文感知 AI 改写弹窗。
 * 支持预设芯片、自定义指令输入、AI 改写加载态、改写前后三栏对比与一键应用到分镜。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SingleShotRewriteDialog(
    context: ShotRewriteContext,
    onGenerateProposal: suspend (preset: ShotRewritePreset, customInstruction: String) -> Result<ShotRewriteProposal>,
    onApplyProposal: (ShotRewriteProposal) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    val scope = rememberCoroutineScope()
    var selectedPreset by remember { mutableStateOf(ShotRewritePreset.CINEMATIC_CAMERA) }
    var customInstruction by remember { mutableStateOf("") }
    var isLoading by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var proposal by remember { mutableStateOf<ShotRewriteProposal?>(null) }

    Dialog(
        onDismissRequest = { if (!isLoading) onDismiss() },
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = modifier
                .fillMaxWidth(0.94f)
                .heightIn(max = 760.dp)
                .testTag("single_shot_rewrite_dialog"),
            shape = RoundedCornerShape(18.dp),
            color = HuangguoColors.ObsidianBg,
            border = BorderStroke(1.dp, HuangguoColors.BorderSubtle),
            shadowElevation = 6.dp
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                // Header
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(HuangguoColors.SurfaceCard)
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "单镜 AI 改写",
                            style = MaterialTheme.typography.titleMedium,
                            color = HuangguoColors.TextPrimary,
                            fontWeight = FontWeight.Bold
                        )
                        Spacer(modifier = Modifier.height(2.dp))
                        val subtitle = buildString {
                            append("第 ${context.currentShot.shotIndex} 镜")
                            if (context.episodeTitle.isNotBlank()) {
                                append(" · ${context.episodeTitle}")
                            } else if (context.projectTitle.isNotBlank()) {
                                append(" · ${context.projectTitle}")
                            }
                        }
                        Text(
                            text = subtitle,
                            style = MaterialTheme.typography.labelMedium,
                            color = HuangguoColors.TextMuted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    IconButton(
                        onClick = onDismiss,
                        enabled = !isLoading,
                        modifier = Modifier.testTag("rewrite_dialog_close")
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = "关闭",
                            tint = HuangguoColors.TextSecondary
                        )
                    }
                }

                HorizontalDivider(color = HuangguoColors.BorderSubtle)

                // Scrollable Body
                Column(
                    modifier = Modifier
                        .weight(1f, fill = false)
                        .verticalScroll(rememberScrollState())
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    // Continuity badges
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        ContinuityPill(
                            text = context.previousShot?.let { "已关联上一镜 #${it.shotIndex}" } ?: "开场首镜",
                            highlighted = context.previousShot != null
                        )
                        ContinuityPill(
                            text = context.nextShot?.let { "已关联下一镜 #${it.shotIndex}" } ?: "收尾末镜",
                            highlighted = context.nextShot != null
                        )
                    }

                    // Preset chips
                    Text(
                        text = "改写方向预设",
                        style = MaterialTheme.typography.labelMedium,
                        color = HuangguoColors.TextPrimary,
                        fontWeight = FontWeight.SemiBold
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        ShotRewritePreset.entries.forEach { preset ->
                            val isSelected = selectedPreset == preset
                            FilterChip(
                                selected = isSelected,
                                onClick = {
                                    if (!isLoading) {
                                        if (selectedPreset != preset) proposal = null
                                        selectedPreset = preset
                                        errorMessage = null
                                    }
                                },
                                label = {
                                    Text(
                                        text = preset.label,
                                        fontSize = 12.sp
                                    )
                                },
                                leadingIcon = if (isSelected) {
                                    {
                                        Icon(
                                            imageVector = Icons.Rounded.Check,
                                            contentDescription = null,
                                            modifier = Modifier.size(15.dp)
                                        )
                                    }
                                } else {
                                    null
                                },
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = HuangguoColors.AccentSoftBg,
                                    selectedLabelColor = HuangguoColors.MangoGold,
                                    selectedLeadingIconColor = HuangguoColors.MangoGold
                                ),
                                modifier = Modifier.testTag("rewrite_preset_${preset.name}")
                            )
                        }
                    }

                    // Custom instruction input
                    OutlinedTextField(
                        value = customInstruction,
                        onValueChange = {
                            if (customInstruction != it) proposal = null
                            customInstruction = it
                            errorMessage = null
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("rewrite_custom_instruction_input"),
                        enabled = !isLoading,
                        label = {
                            Text(
                                if (selectedPreset == ShotRewritePreset.CUSTOM) {
                                    "自定义改写指令"
                                } else {
                                    "补充说明（可选）"
                                }
                            )
                        },
                        placeholder = {
                            Text(
                                text = if (selectedPreset == ShotRewritePreset.CUSTOM) {
                                    "例如：改为雨夜逆光特写，台词压低声线更具威胁感"
                                } else {
                                    selectedPreset.instruction
                                },
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        },
                        minLines = 2,
                        maxLines = 4,
                        shape = RoundedCornerShape(12.dp)
                    )

                    // Generate button
                    Button(
                        onClick = {
                            if (selectedPreset == ShotRewritePreset.CUSTOM && customInstruction.isBlank()) {
                                errorMessage = "请先输入自定义改写指令"
                                return@Button
                            }
                            isLoading = true
                            proposal = null
                            errorMessage = null
                            scope.launch {
                                executeShotRewriteProposal(
                                    preset = selectedPreset,
                                    customInstruction = customInstruction,
                                    onGenerateProposal = onGenerateProposal,
                                    onLoadingChange = { isLoading = it },
                                    onProposal = { proposal = it },
                                    onError = { errorMessage = it }
                                )
                            }
                        },
                        enabled = !isLoading,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(44.dp)
                            .testTag("rewrite_generate_button"),
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = HuangguoColors.MangoGold,
                            contentColor = Color.White
                        )
                    ) {
                        if (isLoading) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                color = Color.White,
                                strokeWidth = 2.dp
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("正在结合前后镜生成改写方案…")
                        } else {
                            Text(
                                text = if (proposal == null) "生成改写方案" else "重新生成改写方案",
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }

                    // Error banner
                    errorMessage?.let { err ->
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("rewrite_error_banner"),
                            shape = RoundedCornerShape(12.dp),
                            color = HuangguoColors.ErrorSoftBg,
                            border = BorderStroke(1.dp, HuangguoColors.CrimsonHot.copy(alpha = 0.25f))
                        ) {
                            Text(
                                text = err,
                                style = MaterialTheme.typography.bodyMedium,
                                color = HuangguoColors.ErrorInk,
                                modifier = Modifier.padding(12.dp)
                            )
                        }
                    }

                    // Before / After Comparison Card
                    proposal?.let { currentProposal ->
                        RewriteComparisonCard(
                            context = context,
                            proposal = currentProposal
                        )
                    }
                }

                HorizontalDivider(color = HuangguoColors.BorderSubtle)

                // Footer actions
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(HuangguoColors.SurfaceCard)
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedButton(
                        onClick = onDismiss,
                        enabled = !isLoading,
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(10.dp)
                    ) {
                        Text("取消")
                    }
                    Button(
                        onClick = {
                            proposal?.let(onApplyProposal)
                        },
                        enabled = proposal != null && !isLoading,
                        modifier = Modifier
                            .weight(1.4f)
                            .testTag("rewrite_apply_button"),
                        shape = RoundedCornerShape(10.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = HuangguoColors.EmeraldDone,
                            contentColor = Color.White
                        )
                    ) {
                        Text(
                            text = "应用到分镜",
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ContinuityPill(
    text: String,
    highlighted: Boolean
) {
    Surface(
        shape = RoundedCornerShape(999.dp),
        color = if (highlighted) HuangguoColors.AccentSoftBg else HuangguoColors.SurfaceElevated,
        border = BorderStroke(
            1.dp,
            if (highlighted) HuangguoColors.MangoGold.copy(alpha = 0.25f) else HuangguoColors.BorderSubtle
        )
    ) {
        Text(
            text = text,
            fontSize = 11.sp,
            color = if (highlighted) HuangguoColors.MangoGold else HuangguoColors.TextMuted,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
        )
    }
}

@Composable
private fun RewriteComparisonCard(
    context: ShotRewriteContext,
    proposal: ShotRewriteProposal
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("rewrite_comparison_card"),
        shape = RoundedCornerShape(14.dp),
        color = HuangguoColors.SurfaceCard,
        border = BorderStroke(1.dp, HuangguoColors.BorderSubtle)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = "改写前后对比",
                style = MaterialTheme.typography.titleMedium,
                color = HuangguoColors.TextPrimary,
                fontWeight = FontWeight.Bold
            )

            // AI Rationale
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(10.dp),
                color = HuangguoColors.AccentSoftBg,
                border = BorderStroke(1.dp, HuangguoColors.MangoGold.copy(alpha = 0.2f))
            ) {
                Column(modifier = Modifier.padding(10.dp)) {
                    Text(
                        text = "AI 改写思路",
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = HuangguoColors.MangoGold
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = proposal.rationale,
                        style = MaterialTheme.typography.bodyMedium,
                        color = HuangguoColors.TextPrimary
                    )
                }
            }

            BeforeAfterFieldBlock(
                fieldTitle = "画面描述 (Visual Prompt)",
                beforeText = context.currentShot.visualPrompt.ifBlank { "（空）" },
                afterText = proposal.visualPrompt.ifBlank { "（空）" }
            )

            HorizontalDivider(color = HuangguoColors.BorderSubtle)

            BeforeAfterFieldBlock(
                fieldTitle = "运镜方式 (Camera)",
                beforeText = formatCameraDisplay(context.currentShot.cameraMovement.name),
                afterText = formatCameraDisplay(proposal.cameraMovement)
            )

            HorizontalDivider(color = HuangguoColors.BorderSubtle)

            BeforeAfterFieldBlock(
                fieldTitle = "分镜台词 (Dialogue)",
                beforeText = context.currentShot.dialogue.ifBlank { "（无台词）" },
                afterText = proposal.dialogue.ifBlank { "（无台词）" }
            )
        }
    }
}

@Composable
private fun BeforeAfterFieldBlock(
    fieldTitle: String,
    beforeText: String,
    afterText: String
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            text = fieldTitle,
            style = MaterialTheme.typography.labelMedium,
            color = HuangguoColors.TextPrimary,
            fontWeight = FontWeight.SemiBold
        )
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(10.dp),
            color = HuangguoColors.InsetSurface,
            border = BorderStroke(1.dp, HuangguoColors.BorderSubtle)
        ) {
            Column(modifier = Modifier.padding(10.dp)) {
                Text(
                    text = "改写前",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
                    color = HuangguoColors.TextMuted
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = beforeText,
                    style = MaterialTheme.typography.bodyMedium,
                    color = HuangguoColors.TextSecondary
                )
            }
        }
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(10.dp),
            color = HuangguoColors.SuccessSoftBg.copy(alpha = 0.45f),
            border = BorderStroke(1.dp, HuangguoColors.EmeraldDone.copy(alpha = 0.3f))
        ) {
            Column(modifier = Modifier.padding(10.dp)) {
                Text(
                    text = "改写后",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = HuangguoColors.EmeraldDone
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = afterText,
                    style = MaterialTheme.typography.bodyMedium,
                    color = HuangguoColors.TextPrimary
                )
            }
        }
    }
}

private fun formatCameraDisplay(rawCamera: String): String {
    val trimmed = rawCamera.trim()
    val matched = CameraMovement.entries.firstOrNull {
        it.name.equals(trimmed, ignoreCase = true) || it.label == trimmed
    }
    return if (matched != null) {
        "${matched.label} (${matched.name})"
    } else {
        trimmed.ifBlank { "未指定" }
    }
}

internal const val DEFAULT_REWRITE_ERROR_MESSAGE = "生成改写方案失败，请稍后重试"

internal suspend fun executeShotRewriteProposal(
    preset: ShotRewritePreset,
    customInstruction: String,
    onGenerateProposal: suspend (ShotRewritePreset, String) -> Result<ShotRewriteProposal>,
    onLoadingChange: (Boolean) -> Unit,
    onProposal: (ShotRewriteProposal) -> Unit,
    onError: (String?) -> Unit
) {
    onLoadingChange(true)
    onError(null)
    try {
        val result = onGenerateProposal(preset, customInstruction.trim())
        result.onSuccess { generated ->
            onProposal(generated)
        }.onFailure { err ->
            onError(err.message ?: DEFAULT_REWRITE_ERROR_MESSAGE)
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        onError(e.message ?: DEFAULT_REWRITE_ERROR_MESSAGE)
    } finally {
        onLoadingChange(false)
    }
}
