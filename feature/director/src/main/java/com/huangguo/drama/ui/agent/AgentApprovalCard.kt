package com.huangguo.drama.ui.agent

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.huangguo.drama.agent.AgentApprovalPolicy
import com.huangguo.drama.agent.AgentApprovalRequest
import com.huangguo.drama.agent.AgentSessionState
import com.huangguo.drama.agent.ApprovalKind
import com.huangguo.drama.ui.theme.HuangguoColors
import java.util.Locale

@Composable
internal fun AgentApprovalCard(
    approval: AgentApprovalRequest,
    sessionState: AgentSessionState,
    isSubmittingApproval: Boolean,
    onRespondApproval: (requestId: String, approved: Boolean, feedback: String) -> Unit,
    onUpdatePolicyAndRespondApproval: (
        newPolicy: AgentApprovalPolicy,
        approvalId: String,
        approved: Boolean,
        feedback: String
    ) -> Unit
) {
    var feedbackText by rememberSaveable(approval.id) { mutableStateOf("") }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(HuangguoColors.SurfaceCard)
            .border(1.dp, HuangguoColors.FlameOrange.copy(alpha = 0.45f), RoundedCornerShape(16.dp))
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(HuangguoColors.WarningSoftBg)
                .padding(horizontal = 14.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(
                text = approval.title.ifBlank { "导演节点确认" },
                color = HuangguoColors.WarningInk,
                fontSize = 13.5.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f)
            )
            Text(
                text = if (isSubmittingApproval) "提交中…" else "待确认",
                color = HuangguoColors.WarningInk,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold
            )
        }

        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            if (approval.description.isNotBlank()) {
                Text(
                    text = approval.description,
                    color = HuangguoColors.TextSecondary,
                    fontSize = 12.5.sp,
                    lineHeight = 18.sp
                )
            }

            // Portrait preview strip for CHARACTER_PORTRAITS
            if (approval.kind == ApprovalKind.CHARACTER_PORTRAITS) {
                if (approval.previewPaths.isNotEmpty()) {
                    LazyRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        itemsIndexed(
                            items = approval.previewPaths,
                            key = { idx, path -> "${idx}_$path" }
                        ) { _, path ->
                            val imageModel = remember(path) { resolveAgentImageModel(path) }
                            var loadFailed by remember(path) { mutableStateOf(false) }
                            Box(
                                modifier = Modifier
                                    .width(102.dp)
                                    .height(134.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(HuangguoColors.InsetSurface)
                                    .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(10.dp)),
                                contentAlignment = Alignment.Center
                            ) {
                                if (imageModel != null && !loadFailed) {
                                    AsyncImage(
                                        model = imageModel,
                                        contentDescription = "角色定妆预览",
                                        contentScale = ContentScale.Crop,
                                        onError = { loadFailed = true },
                                        onSuccess = { loadFailed = false },
                                        modifier = Modifier.fillMaxSize()
                                    )
                                } else {
                                    Column(
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                        verticalArrangement = Arrangement.spacedBy(4.dp),
                                        modifier = Modifier.padding(8.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.Person,
                                            contentDescription = null,
                                            tint = HuangguoColors.TextMuted,
                                            modifier = Modifier.size(24.dp)
                                        )
                                        Text(
                                            text = if (loadFailed) "预览加载失败" else "暂无预览",
                                            color = HuangguoColors.TextMuted,
                                            fontSize = 10.5.sp,
                                            textAlign = TextAlign.Center
                                        )
                                    }
                                }
                            }
                        }
                    }
                } else {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(HuangguoColors.InsetSurface)
                            .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(10.dp))
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Person,
                            contentDescription = null,
                            tint = HuangguoColors.TextMuted,
                            modifier = Modifier.size(18.dp)
                        )
                        Text(
                            text = "暂未返回角色定妆预览图，可前往顶部「设定集」查看角色资产或点击下方「重绘」。",
                            color = HuangguoColors.TextMuted,
                            fontSize = 12.sp,
                            lineHeight = 17.sp
                        )
                    }
                }
            }

            // Budget bar for BUDGET_LIMIT
            if (approval.kind == ApprovalKind.BUDGET_LIMIT) {
                // Show the trigger snapshot rather than substituting a later policy or session total.
                val request = approval.sanitized()
                val cap = request.budgetCapCny
                val spent = request.currentSpentCny

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(HuangguoColors.InsetSurface)
                        .padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "审批计入 ¥${String.format(Locale.US, "%.2f", spent)}",
                            color = HuangguoColors.TextPrimary,
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = if (cap > 0.0) String.format(Locale.US, "项目审批阈值 ¥%.2f", cap) else "每次付费前审批",
                            color = HuangguoColors.WarningInk,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium
                        )
                    }
                    if (cap > 0.0) {
                        LinearProgressIndicator(
                            progress = { (spent / cap).toFloat().coerceIn(0f, 1f) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(7.dp)
                                .clip(RoundedCornerShape(999.dp)),
                            color = HuangguoColors.FlameOrange,
                            trackColor = HuangguoColors.BorderSubtle
                        )
                    }
                    if (approval.estimatedCostCny > 0.0) {
                        Text(
                            text = "本步预计新增费用：¥${String.format(Locale.US, "%.2f", approval.estimatedCostCny)}",
                            color = HuangguoColors.TextMuted,
                            fontSize = 11.5.sp
                        )
                    }
                }
            }

            when (approval.kind) {
                ApprovalKind.CHARACTER_PORTRAITS -> {
                    Button(
                        onClick = {
                            if (!isSubmittingApproval) {
                                onRespondApproval(approval.id, true, "")
                            }
                        },
                        enabled = !isSubmittingApproval,
                        shape = RoundedCornerShape(10.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = HuangguoColors.MangoGold,
                            contentColor = Color.White
                        ),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = if (isSubmittingApproval) "正在提交…" else "确认定妆，继续全自动出片",
                            fontSize = 13.5.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedTextField(
                            value = feedbackText,
                            onValueChange = { feedbackText = it },
                            enabled = !isSubmittingApproval,
                            placeholder = { Text("输入修改意见重绘…", fontSize = 12.5.sp) },
                            singleLine = true,
                            shape = RoundedCornerShape(10.dp),
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedBorderColor = HuangguoColors.MangoGold,
                                unfocusedBorderColor = HuangguoColors.BorderSubtle,
                                focusedContainerColor = HuangguoColors.SurfaceCard,
                                unfocusedContainerColor = HuangguoColors.InsetSurface
                            ),
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedButton(
                            onClick = {
                                if (!isSubmittingApproval) {
                                    onRespondApproval(
                                        approval.id,
                                        false,
                                        feedbackText.trim().ifBlank { "请根据原著细节重新绘制角色定妆照" }
                                    )
                                }
                            },
                            enabled = !isSubmittingApproval,
                            shape = RoundedCornerShape(10.dp),
                            border = BorderStroke(1.dp, HuangguoColors.BorderSubtle),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 14.dp)
                        ) {
                            Text(
                                text = "重绘",
                                color = HuangguoColors.TextPrimary,
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                }

                ApprovalKind.BUDGET_LIMIT -> {
                    val baseCap = maxOf(
                        approval.budgetCapCny,
                        sessionState.approvalPolicy.budgetCapCny,
                        sessionState.spentCny
                    )
                    val nextCap = maxOf(baseCap, approval.currentSpentCny + approval.estimatedCostCny) + 200.0
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = {
                                if (!isSubmittingApproval) {
                                    onRespondApproval(approval.id, false, "用户选择暂停任务")
                                }
                            },
                            enabled = !isSubmittingApproval,
                            shape = RoundedCornerShape(10.dp),
                            border = BorderStroke(1.dp, HuangguoColors.BorderSubtle),
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("暂停", color = HuangguoColors.TextSecondary)
                        }
                        Button(
                            onClick = {
                                if (!isSubmittingApproval) {
                                    val newPolicy = sessionState.approvalPolicy.copy(budgetCapCny = nextCap)
                                    onUpdatePolicyAndRespondApproval(newPolicy, approval.id, true, "")
                                }
                            },
                            enabled = !isSubmittingApproval,
                            shape = RoundedCornerShape(10.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = HuangguoColors.MangoGold,
                                contentColor = Color.White
                            ),
                            modifier = Modifier.weight(1.5f)
                        ) {
                            Text(
                                text = if (isSubmittingApproval) "正在提交…" else "提高至 ¥${String.format(java.util.Locale.ROOT, "%.2f", nextCap)} 并继续",
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                }

                ApprovalKind.COMIC_MUTATION -> {
                    Button(onClick = { onRespondApproval(approval.id, true, "") }, enabled = !isSubmittingApproval) {
                        Text("确认${approval.title}")
                    }
                    TextButton(onClick = { onRespondApproval(approval.id, false, "") }, enabled = !isSubmittingApproval) {
                        Text("取消，保留原稿")
                    }
                }
                ApprovalKind.STORYBOARD_REVIEW -> {
                    val review = approval.storyboard
                    var expanded by remember(approval.id) { mutableStateOf(false) }
                    if (review != null) {
                        TextButton(onClick = { expanded = true }) { Text("逐镜审阅 · 对照章节原文") }
                        if (expanded) AlertDialog(
                            onDismissRequest = { expanded = false },
                            title = { Text("${review.title} · ${review.ratio}") },
                            text = {
                                Column {
                                    Text("原文")
                                    Text(review.source, Modifier.heightIn(max = 156.dp).verticalScroll(rememberScrollState()))
                                    LazyColumn(Modifier.heightIn(max = 300.dp)) {
                                        itemsIndexed(review.shots) { _, shot ->
                                            Text("\n#${shot.shotIndex} · ${shot.id} · ${shot.durationSeconds} 秒 · ${shot.scale} / ${shot.cameraMovement}\n" +
                                                "${shot.visualPrompt}\n角色：${shot.characterIds.joinToString()} · 场景：${shot.sceneId}\n" +
                                                "对白：${shot.dialogue}\n旁白：${shot.narration}\n情绪：${shot.emotionMood} · 音效：${shot.sfxCue}")
                                        }
                                    }
                                }
                            },
                            confirmButton = { TextButton(onClick = { expanded = false }) { Text("返回审批") } }
                        )
                    } else Text("旧审批未绑定分镜版本，请重新核验。")
                    Button(
                        onClick = {
                            if (!isSubmittingApproval) {
                                onRespondApproval(approval.id, true, "")
                            }
                        },
                        enabled = review != null && !isSubmittingApproval,
                        shape = RoundedCornerShape(10.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = HuangguoColors.MangoGold,
                            contentColor = Color.White
                        ),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = if (isSubmittingApproval) "正在提交…" else "确认分镜，继续渲染成片",
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedTextField(
                            value = feedbackText,
                            onValueChange = { feedbackText = it },
                            enabled = !isSubmittingApproval,
                            placeholder = { Text("输入分镜修改意见…", fontSize = 12.5.sp) },
                            singleLine = true,
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedButton(
                            onClick = {
                                if (!isSubmittingApproval) {
                                    onRespondApproval(
                                        approval.id,
                                        false,
                                        feedbackText.trim().ifBlank { "请调整本章分镜节奏" }
                                    )
                                }
                            },
                            enabled = !isSubmittingApproval,
                            shape = RoundedCornerShape(10.dp),
                            border = BorderStroke(1.dp, HuangguoColors.BorderSubtle)
                        ) {
                            Text("修改", color = HuangguoColors.TextPrimary)
                        }
                    }
                }
            }
        }
    }
}
