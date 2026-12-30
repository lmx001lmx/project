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
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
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
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.CharacterContinuityProfile
import com.huangguo.drama.domain.model.ForeshadowingEntry
import com.huangguo.drama.domain.model.ForeshadowingStatus
import com.huangguo.drama.domain.model.SceneAsset
import com.huangguo.drama.domain.model.SceneSpatialAnchor
import com.huangguo.drama.domain.model.SpeechFingerprintPreset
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

/** 场景核心陈设锚点编辑弹窗：锁定左右陈设、桌角道具与主光源，防止中景/特写来回切时背景漂移。 */
@Composable
internal fun SceneSpatialAnchorDialog(
    scenes: List<SceneAsset>,
    anchors: List<SceneSpatialAnchor>,
    onSave: (SceneSpatialAnchor) -> Unit,
    onDismiss: () -> Unit
) {
    if (scenes.isEmpty()) {
        AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text("场景陈设锚点", fontSize = 15.sp, fontWeight = FontWeight.Bold) },
            text = { Text("当前项目暂无场景资产，请先创建或拆解生成场景。", fontSize = 12.sp) },
            confirmButton = { TextButton(onClick = onDismiss) { Text("关闭") } }
        )
        return
    }
    var selectedSceneId by remember(scenes.map { it.id }) { mutableStateOf(scenes.first().id) }
    val selectedScene = scenes.firstOrNull { it.id == selectedSceneId } ?: scenes.first()
    val existing = anchors.firstOrNull { it.sceneId == selectedScene.id }
    var leftProps by remember(selectedScene.id, existing) { mutableStateOf(existing?.leftAnchorProps.orEmpty()) }
    var rightProps by remember(selectedScene.id, existing) { mutableStateOf(existing?.rightAnchorProps.orEmpty()) }
    var centerProps by remember(selectedScene.id, existing) { mutableStateOf(existing?.centerOrTableProps.orEmpty()) }
    var lightSource by remember(selectedScene.id, existing) { mutableStateOf(existing?.fixedLightSource.orEmpty()) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("场景核心陈设锚点（防背景漂移）", fontSize = 15.sp, fontWeight = FontWeight.Bold) },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 420.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    "同场景连续 15~30 格时自动注入生图提示词，锁死家具位置与主光方位。",
                    fontSize = 11.sp,
                    color = HuangguoColors.TextMuted
                )
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    scenes.forEach { sc ->
                        val hasAnchor = anchors.any { it.sceneId == sc.id && it.hasContent() }
                        val label = if (hasAnchor) "${sc.name}✓" else sc.name
                        ChipButton(label, selectedScene.id == sc.id, true) { selectedSceneId = sc.id }
                    }
                }
                OutlinedTextField(
                    value = leftProps,
                    onValueChange = { leftProps = it },
                    label = { Text("左侧固定陈设（如：床头暖灯、深灰窗帘）", fontSize = 11.sp) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = rightProps,
                    onValueChange = { rightProps = it },
                    label = { Text("右侧固定陈设（如：雨夜落地窗、书架）", fontSize = 11.sp) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = centerProps,
                    onValueChange = { centerProps = it },
                    label = { Text("中景/桌角道具（如：红酒杯、松开领带）", fontSize = 11.sp) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = lightSource,
                    onValueChange = { lightSource = it },
                    label = { Text("锁定主光源（如：左侧暖橘台灯侧逆光）", fontSize = 11.sp) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
        confirmButton = {
            TextButton(onClick = {
                onSave(
                    SceneSpatialAnchor(
                        sceneId = selectedScene.id,
                        sceneName = selectedScene.name,
                        leftAnchorProps = leftProps.trim(),
                        rightAnchorProps = rightProps.trim(),
                        centerOrTableProps = centerProps.trim(),
                        fixedLightSource = lightSource.trim(),
                        updatedAtMs = System.currentTimeMillis()
                    )
                )
            }) { Text("保存锚点") }
        }
    )
}

/** 角色说话指纹 / 口癖与自称约束编辑弹窗：防连载多话台词趋同产生 AI 腔。 */
@Composable
internal fun CharacterVoiceFingerprintDialog(
    characters: List<CharacterAsset>,
    profiles: List<CharacterContinuityProfile>,
    onSave: (CharacterContinuityProfile) -> Unit,
    onDismiss: () -> Unit
) {
    if (characters.isEmpty()) return
    var selectedCharId by remember(characters.map { it.id }) { mutableStateOf(characters.first().id) }
    val selectedChar = characters.firstOrNull { it.id == selectedCharId } ?: characters.first()
    val existing = profiles.firstOrNull { it.characterId == selectedChar.id }
    var presetId by remember(selectedChar.id, existing) { mutableStateOf(existing?.voicePresetId.orEmpty()) }
    var selfPronoun by remember(selectedChar.id, existing) { mutableStateOf(existing?.selfPronoun.orEmpty()) }
    var sentenceStyle by remember(selectedChar.id, existing) { mutableStateOf(existing?.sentenceStyle.orEmpty()) }
    var speechFingerprint by remember(selectedChar.id, existing) { mutableStateOf(existing?.speechFingerprint.orEmpty()) }
    var catchphrasesText by remember(selectedChar.id, existing) { mutableStateOf(existing?.catchphrases?.joinToString("、").orEmpty()) }
    var neverSayText by remember(selectedChar.id, existing) { mutableStateOf(existing?.neverSayExamples?.joinToString("、").orEmpty()) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("角色说话指纹 & 口癖约束", fontSize = 15.sp, fontWeight = FontWeight.Bold) },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 460.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    "拆新章、单镜改写与纯台词校对自动生效，锁定角色专属语感并检测自称串味。",
                    fontSize = 11.sp,
                    color = HuangguoColors.TextMuted
                )
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    characters.forEach { ch ->
                        val configured = profiles.any {
                            it.characterId == ch.id && (it.speechFingerprint.isNotBlank() || it.selfPronoun.isNotBlank() || it.catchphrases.isNotEmpty())
                        }
                        ChipButton(if (configured) "${ch.name}✓" else ch.name, selectedChar.id == ch.id, true) {
                            selectedCharId = ch.id
                        }
                    }
                }
                Text("一键填入预设模板", fontSize = 11.sp, color = HuangguoColors.TextSecondary)
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    SpeechFingerprintPreset.entries.forEach { preset ->
                        ChipButton(preset.label, presetId == preset.name, true) {
                            presetId = preset.name
                            selfPronoun = preset.selfPronoun
                            sentenceStyle = preset.sentenceStyle
                            speechFingerprint = preset.voiceCard
                            catchphrasesText = preset.catchphrases.joinToString("、")
                            neverSayText = preset.neverSayExamples.joinToString("、")
                        }
                    }
                }
                OutlinedTextField(
                    value = selfPronoun,
                    onValueChange = { selfPronoun = it },
                    label = { Text("固定自称（如：我 / 本座 / 在下）", fontSize = 11.sp) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = sentenceStyle,
                    onValueChange = { sentenceStyle = it },
                    label = { Text("句式节奏（如：冷淡祈使短句、敬语反差）", fontSize = 11.sp) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = speechFingerprint,
                    onValueChange = { speechFingerprint = it },
                    label = { Text("语言风格锚点（语气卡核心描述）", fontSize = 11.sp) },
                    minLines = 2,
                    maxLines = 3,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = catchphrasesText,
                    onValueChange = { catchphrasesText = it },
                    label = { Text("高频口癖（顿号/逗号分隔）", fontSize = 11.sp) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = neverSayText,
                    onValueChange = { neverSayText = it },
                    label = { Text("禁说词/OOC 词（顿号/逗号分隔）", fontSize = 11.sp) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
        confirmButton = {
            val splitter = Regex("[,，、;；/]+")
            TextButton(onClick = {
                val base = existing ?: CharacterContinuityProfile(
                    characterId = selectedChar.id,
                    immutableIdentityAnchor = selectedChar.appearancePrompt.trim()
                )
                onSave(
                    base.copy(
                        voicePresetId = presetId,
                        selfPronoun = selfPronoun.trim(),
                        sentenceStyle = sentenceStyle.trim(),
                        speechFingerprint = speechFingerprint.trim(),
                        catchphrases = catchphrasesText.split(splitter).map { it.trim() }.filter { it.isNotEmpty() }.distinct(),
                        neverSayExamples = neverSayText.split(splitter).map { it.trim() }.filter { it.isNotEmpty() }.distinct()
                    )
                )
            }) { Text("保存说话指纹") }
        }
    )
}
