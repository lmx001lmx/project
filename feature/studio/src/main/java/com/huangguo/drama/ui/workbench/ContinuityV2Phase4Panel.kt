package com.huangguo.drama.ui.workbench

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.huangguo.drama.data.DialogueLintSeverity
import com.huangguo.drama.data.ProofreadDialogueLine
import com.huangguo.drama.domain.model.ForeshadowingEntry
import com.huangguo.drama.domain.model.ForeshadowingStatus
import com.huangguo.drama.ui.components.HuangguoIcons
import com.huangguo.drama.ui.theme.HuangguoColors
import java.util.UUID

/** 伏笔与改编偏移账本卡片（防前文删改在后文引爆逻辑冲突）。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ForeshadowingLedgerCard(
    projectId: String,
    currentEpisodeNumber: Int,
    entries: List<ForeshadowingEntry>,
    onSaveEntry: (ForeshadowingEntry) -> Unit,
    onOpenDialogueProofread: (() -> Unit)? = null,
    initiallyExpanded: Boolean = false
) {
    var expanded by remember(initiallyExpanded) { mutableStateOf(initiallyExpanded) }
    var cueInput by remember { mutableStateOf("") }
    var noteInput by remember { mutableStateOf("") }
    val openCount = entries.count { it.status == ForeshadowingStatus.OPEN }

    Wave3CollapsiblePanelCard(
        title = "伏笔与改编偏移账本",
        subtitle = "跟踪未回收视觉伏笔与原著删改说明",
        icon = HuangguoIcons.History,
        countBadgeText = "$openCount 条待回收",
        expanded = expanded,
        onToggleExpanded = { expanded = !expanded },
        cardTestTag = "foreshadowing_ledger_card",
        headerTestTag = "foreshadowing_ledger_header",
        contentTestTag = "foreshadowing_ledger_content"
    ) {
        if (onOpenDialogueProofread != null) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End
            ) {
                OutlinedButton(
                    onClick = onOpenDialogueProofread,
                    shape = RoundedCornerShape(8.dp),
                    border = BorderStroke(1.dp, HuangguoColors.MangoGold.copy(alpha = 0.5f)),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                ) {
                    Text("纯台词批量校对（语气卡/称呼）", fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold)
                }
            }
            Spacer(modifier = Modifier.height(8.dp))
        }

        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            OutlinedTextField(
                value = cueInput,
                onValueChange = { cueInput = it },
                label = { Text("视觉伏笔线索（如：银戒内侧蛇纹）", fontSize = 12.sp) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedTextField(
                value = noteInput,
                onValueChange = { noteInput = it },
                label = { Text("改编备注/删改说明（可选）", fontSize = 12.sp) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedButton(
                onClick = {
                    val cue = cueInput.trim()
                    if (cue.isNotEmpty()) {
                        onSaveEntry(
                            ForeshadowingEntry(
                                id = "fs_${currentEpisodeNumber}_${UUID.randomUUID().toString().take(8)}",
                                projectId = projectId,
                                plantedEpisode = currentEpisodeNumber.coerceAtLeast(1),
                                visualCue = cue,
                                adaptationNote = noteInput.trim(),
                                status = ForeshadowingStatus.OPEN
                            )
                        )
                        cueInput = ""
                        noteInput = ""
                    }
                },
                enabled = cueInput.isNotBlank(),
                shape = RoundedCornerShape(8.dp),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 5.dp)
            ) {
                Text("新增第 ${currentEpisodeNumber.coerceAtLeast(1)} 话伏笔", fontSize = 12.sp)
            }
        }

        if (entries.isNotEmpty()) {
            Spacer(modifier = Modifier.height(10.dp))
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                entries.forEach { entry ->
                    val statusLabel = when (entry.status) {
                        ForeshadowingStatus.OPEN -> "待回收"
                        ForeshadowingStatus.RESOLVED -> "已回收"
                        ForeshadowingStatus.CUT_IN_ADAPTATION -> "改编删减"
                    }
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(HuangguoColors.InsetSurface)
                            .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(8.dp))
                            .padding(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "第${entry.plantedEpisode}话 · ${entry.visualCue}",
                                color = HuangguoColors.TextPrimary,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.weight(1f)
                            )
                            Text(
                                text = statusLabel,
                                color = when (entry.status) {
                                    ForeshadowingStatus.OPEN -> HuangguoColors.MangoGold
                                    ForeshadowingStatus.RESOLVED -> HuangguoColors.TextSecondary
                                    ForeshadowingStatus.CUT_IN_ADAPTATION -> HuangguoColors.ErrorInk
                                },
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Medium
                            )
                        }
                        if (entry.adaptationNote.isNotBlank()) {
                            Text(
                                text = entry.adaptationNote,
                                color = HuangguoColors.TextSecondary,
                                fontSize = 11.sp
                            )
                        }
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            if (entry.status != ForeshadowingStatus.RESOLVED) {
                                OutlinedButton(
                                    onClick = {
                                        onSaveEntry(
                                            entry.copy(
                                                status = ForeshadowingStatus.RESOLVED,
                                                resolvedEpisode = currentEpisodeNumber.coerceAtLeast(entry.plantedEpisode)
                                            )
                                        )
                                    },
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                    shape = RoundedCornerShape(6.dp)
                                ) { Text("标记回收", fontSize = 11.sp) }
                            }
                            if (entry.status != ForeshadowingStatus.CUT_IN_ADAPTATION) {
                                OutlinedButton(
                                    onClick = { onSaveEntry(entry.copy(status = ForeshadowingStatus.CUT_IN_ADAPTATION)) },
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                    shape = RoundedCornerShape(6.dp),
                                    colors = ButtonDefaults.outlinedButtonColors(contentColor = HuangguoColors.ErrorInk)
                                ) { Text("删改标记", fontSize = 11.sp) }
                            }
                            if (entry.status != ForeshadowingStatus.OPEN) {
                                OutlinedButton(
                                    onClick = { onSaveEntry(entry.copy(status = ForeshadowingStatus.OPEN, resolvedEpisode = null)) },
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                    shape = RoundedCornerShape(6.dp)
                                ) { Text("重新打开", fontSize = 11.sp) }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** 纯台词批量校对视图（剥离画面描述，高亮语气卡禁说词与称呼矩阵冲突）。 */
@Composable
internal fun DialogueProofreadDialog(
    episodeNumber: Int,
    lines: List<ProofreadDialogueLine>,
    onDismiss: () -> Unit
) {
    val totalIssues = lines.sumOf { it.issues.size }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = "第 $episodeNumber 话 · 纯台词校对（${lines.size} 句，风险 $totalIssues 项）",
                fontSize = 15.sp,
                fontWeight = FontWeight.Bold
            )
        },
        text = {
            if (lines.isEmpty()) {
                Text("本章暂无可校对的台词。", fontSize = 13.sp, color = HuangguoColors.TextSecondary)
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 380.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(lines) { line ->
                        val hasError = line.issues.any { it.severity == DialogueLintSeverity.ERROR }
                        val hasWarning = line.issues.isNotEmpty()
                        val bg = when {
                            hasError -> HuangguoColors.ErrorSoftBg
                            hasWarning -> HuangguoColors.WarningSoftBg
                            else -> HuangguoColors.InsetSurface
                        }
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .background(bg)
                                .padding(8.dp),
                            verticalArrangement = Arrangement.spacedBy(3.dp)
                        ) {
                            Text(
                                text = "镜#${line.shotIndex} ${line.speakerName}：${line.text}",
                                color = HuangguoColors.TextPrimary,
                                fontSize = 12.5.sp,
                                fontWeight = if (hasWarning) FontWeight.SemiBold else FontWeight.Normal
                            )
                            line.issues.forEach { issue ->
                                Text(
                                    text = "⚠ ${issue.message}",
                                    color = if (issue.severity == DialogueLintSeverity.ERROR) {
                                        HuangguoColors.ErrorInk
                                    } else {
                                        HuangguoColors.WarningInk
                                    },
                                    fontSize = 11.sp
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("关闭") }
        }
    )
}
