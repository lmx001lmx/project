package com.huangguo.drama.ui.workbench

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.huangguo.drama.data.ProjectGlossaryConfig
import com.huangguo.drama.data.ProjectStyleControls
import com.huangguo.drama.ui.components.MangoGradientButton
import com.huangguo.drama.ui.theme.HuangguoColors
import java.io.File

private val ScriptDisclosureCardBg = Color(0xFFFFFFFF)
private val ScriptDisclosureBorder = Color(0xFFE2E8F0)
private val ScriptDisclosureAccent = Color(0xFF2563EB)
private val ScriptDisclosureAccentSoft = Color(0xFFEFF6FF)

@Composable
internal fun AdvancedScriptToolsDisclosureHeader(
    expanded: Boolean,
    glossaryRuleCount: Int,
    templateCount: Int,
    onToggle: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(ScriptDisclosureCardBg)
            .border(
                width = 1.dp,
                color = if (expanded) ScriptDisclosureAccent.copy(alpha = 0.35f) else ScriptDisclosureBorder,
                shape = RoundedCornerShape(16.dp)
            )
            .clickable { onToggle() }
            .padding(horizontal = 14.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 10.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(ScriptDisclosureAccent)
                )
                Text(
                    text = "高级剧本与卷轴工具",
                    color = HuangguoColors.TextPrimary,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold
                )
            }
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = "词典 $glossaryRuleCount 条 · 模板 $templateCount 套 · 有声书切镜 · 情绪板锚定",
                color = HuangguoColors.TextMuted,
                fontSize = 11.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(99.dp))
                .background(if (expanded) ScriptDisclosureAccentSoft else ScriptDisclosureCardBg)
                .border(1.dp, ScriptDisclosureAccent.copy(alpha = 0.4f), RoundedCornerShape(99.dp))
                .padding(horizontal = 10.dp, vertical = 5.dp)
        ) {
            Text(
                text = if (expanded) "收起工具" else "展开工具",
                color = ScriptDisclosureAccent,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold
            )
        }
    }
}

@Composable
internal fun ProjectGlossaryConfigCard(
    projectGlossary: ProjectGlossaryConfig?,
    showGlossaryCard: Boolean,
    onToggleGlossaryCard: () -> Unit,
    pronunciationDraft: String,
    onPronunciationDraftChange: (String) -> Unit,
    negativePromptDraft: String,
    onNegativePromptDraftChange: (String) -> Unit,
    introVideoPathDraft: String,
    onIntroVideoPathDraftChange: (String) -> Unit,
    outroVideoPathDraft: String,
    onOutroVideoPathDraftChange: (String) -> Unit,
    isSavingGlossary: Boolean,
    onSaveProjectGlossary: (ProjectGlossaryConfig) -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(ScriptDisclosureCardBg)
            .border(
                1.dp,
                if (showGlossaryCard) ScriptDisclosureAccent.copy(alpha = 0.45f) else ScriptDisclosureBorder,
                RoundedCornerShape(16.dp)
            )
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { onToggleGlossaryCard() },
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                Text(
                    text = "读音词典 & 全局负向词",
                    color = HuangguoColors.TextPrimary,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold
                )
                val ruleCount = projectGlossary?.pronunciationMap?.size ?: 0
                Text(
                    text = "多音字纠偏（已配 $ruleCount 条）· 全局负向词 · 统一片头片尾",
                    color = HuangguoColors.TextMuted,
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            ChipButton(
                label = if (showGlossaryCard) "收起配置" else "展开配置",
                selected = showGlossaryCard
            ) {
                onToggleGlossaryCard()
            }
        }
        if (showGlossaryCard) {
            OutlinedTextField(
                value = pronunciationDraft,
                onValueChange = onPronunciationDraftChange,
                label = { Text("读音词典（每行 词=读音，如 重楼=崇楼）") },
                minLines = 2,
                maxLines = 5,
                colors = studioFieldColors(),
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedTextField(
                value = negativePromptDraft,
                onValueChange = onNegativePromptDraftChange,
                label = { Text("全局负向词 (Negative Prompt)") },
                minLines = 2,
                maxLines = 4,
                colors = studioFieldColors(),
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedTextField(
                value = introVideoPathDraft,
                onValueChange = onIntroVideoPathDraftChange,
                label = { Text("统一片头视频路径 (选填)") },
                singleLine = true,
                colors = studioFieldColors(),
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedTextField(
                value = outroVideoPathDraft,
                onValueChange = onOutroVideoPathDraftChange,
                label = { Text("统一片尾视频路径 (选填)") },
                singleLine = true,
                colors = studioFieldColors(),
                modifier = Modifier.fillMaxWidth()
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End
            ) {
                ChipButton(
                    label = if (isSavingGlossary) "保存中..." else "保存词典与负向词",
                    selected = true,
                    enabled = !isSavingGlossary
                ) {
                    onSaveProjectGlossary(
                        ProjectGlossaryConfig(
                            pronunciationMap = parsePronunciationDraft(pronunciationDraft),
                            customNegativePrompt = negativePromptDraft.trim(),
                            introVideoPath = introVideoPathDraft.trim(),
                            outroVideoPath = outroVideoPathDraft.trim()
                        )
                    )
                }
            }
        }
    }
}

@Composable
internal fun AudioFirstChapterSplitCard(
    showAudioFirstPanel: Boolean,
    onToggleAudioFirstPanel: () -> Unit,
    audioFirstTitle: String,
    onAudioFirstTitleChange: (String) -> Unit,
    audioFirstFile: File?,
    audioFirstFileName: String,
    onPickAudioFirstFile: () -> Unit,
    onClearAudioFirstFile: () -> Unit,
    audioFirstSubtitleText: String,
    onAudioFirstSubtitleTextChange: (String) -> Unit,
    isCopyingAudioFirst: Boolean,
    isImportingAudioFirst: Boolean,
    onSubmitAudioFirst: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(ScriptDisclosureCardBg)
            .border(
                1.dp,
                if (showAudioFirstPanel) ScriptDisclosureAccent.copy(alpha = 0.45f) else ScriptDisclosureBorder,
                RoundedCornerShape(16.dp)
            )
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { onToggleAudioFirstPanel() },
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                Text(
                    text = "有声书自动切镜 (Audio-First)",
                    color = HuangguoColors.TextPrimary,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "选取音频或粘贴 SRT/LRC 字幕，自动按停顿与节奏切镜建章",
                    color = HuangguoColors.TextMuted,
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Text(
                text = if (showAudioFirstPanel) "收起" else "展开",
                color = ScriptDisclosureAccent,
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold
            )
        }
        if (showAudioFirstPanel) {
            OutlinedTextField(
                value = audioFirstTitle,
                onValueChange = onAudioFirstTitleChange,
                label = { Text("章节标题（可选）") },
                singleLine = true,
                colors = studioFieldColors(),
                modifier = Modifier.fillMaxWidth()
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                ChipButton(
                    label = if (isCopyingAudioFirst) "读取音频中..." else "选取本地音频",
                    selected = audioFirstFile != null,
                    enabled = !isCopyingAudioFirst && !isImportingAudioFirst
                ) {
                    onPickAudioFirstFile()
                }
                Text(
                    text = if (audioFirstFileName.isNotBlank()) "已选：$audioFirstFileName" else "未选择音频（可仅粘贴字幕）",
                    color = if (audioFirstFileName.isNotBlank()) HuangguoColors.EmeraldDone else HuangguoColors.TextMuted,
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                if (audioFirstFile != null) {
                    Text(
                        text = "清除",
                        color = HuangguoColors.TextMuted,
                        fontSize = 11.sp,
                        modifier = Modifier.clickable(enabled = !isImportingAudioFirst && !isCopyingAudioFirst) { onClearAudioFirstFile() }
                    )
                }
            }
            OutlinedTextField(
                value = audioFirstSubtitleText,
                onValueChange = onAudioFirstSubtitleTextChange,
                label = { Text("SRT/LRC 字幕粘贴（可选，留空按 WAV 静音能量自动切镜）") },
                minLines = 3,
                maxLines = 6,
                colors = studioFieldColors(),
                modifier = Modifier.fillMaxWidth()
            )
            MangoGradientButton(
                text = if (isImportingAudioFirst) "切镜建章中..." else "开始切镜建章",
                enabled = !isImportingAudioFirst && !isCopyingAudioFirst && (audioFirstFile != null || audioFirstSubtitleText.isNotBlank()),
                onClick = onSubmitAudioFirst,
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}

@Composable
internal fun ProjectStyleControlsCard(
    styleControls: ProjectStyleControls,
    showStyleControlsCard: Boolean,
    onToggleStyleControlsCard: () -> Unit,
    moodboardUrlDraft: String,
    onMoodboardUrlDraftChange: (String) -> Unit,
    moodboardLocalPathDraft: String,
    onMoodboardLocalPathDraftChange: (String) -> Unit,
    globalSeedDraft: String,
    onGlobalSeedDraftChange: (String) -> Unit,
    isSavingStyleControls: Boolean,
    onClearDrafts: () -> Unit,
    onSaveStyleControls: (moodboardLocalPath: String, moodboardUrl: String, globalSeed: Long?) -> Unit,
    onStatusMessage: (String) -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(ScriptDisclosureCardBg)
            .border(
                1.dp,
                if (showStyleControlsCard) ScriptDisclosureAccent.copy(alpha = 0.45f) else ScriptDisclosureBorder,
                RoundedCornerShape(16.dp)
            )
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { onToggleStyleControlsCard() },
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                Text(
                    text = "风格情绪板 & 全局种子",
                    color = HuangguoColors.TextPrimary,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold
                )
                val seedLabel = styleControls.globalSeed?.toString() ?: "随机"
                val moodLabel = if (styleControls.moodboardUrl.isNotBlank() || styleControls.moodboardLocalPath.isNotBlank()) "已配置情绪板" else "未配置情绪板"
                Text(
                    text = "$moodLabel · 全局 Seed：$seedLabel",
                    color = HuangguoColors.TextMuted,
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            ChipButton(
                label = if (showStyleControlsCard) "收起" else "展开",
                selected = showStyleControlsCard
            ) {
                onToggleStyleControlsCard()
            }
        }
        if (showStyleControlsCard) {
            OutlinedTextField(
                value = moodboardUrlDraft,
                onValueChange = onMoodboardUrlDraftChange,
                label = { Text("风格情绪板图片 URL (选填)") },
                singleLine = true,
                colors = studioFieldColors(),
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedTextField(
                value = moodboardLocalPathDraft,
                onValueChange = onMoodboardLocalPathDraftChange,
                label = { Text("风格情绪板本地路径 (选填)") },
                singleLine = true,
                colors = studioFieldColors(),
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedTextField(
                value = globalSeedDraft,
                onValueChange = onGlobalSeedDraftChange,
                label = { Text("全局数字 Seed（留空表示随机）") },
                singleLine = true,
                colors = studioFieldColors(),
                modifier = Modifier.fillMaxWidth()
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically
            ) {
                TextButton(
                    enabled = !isSavingStyleControls,
                    onClick = onClearDrafts
                ) {
                    Text("清空", color = HuangguoColors.TextSecondary, fontSize = 12.sp)
                }
                Spacer(modifier = Modifier.width(6.dp))
                ChipButton(
                    label = if (isSavingStyleControls) "保存中..." else "保存风格锚定",
                    selected = true,
                    enabled = !isSavingStyleControls
                ) {
                    val trimmedSeed = globalSeedDraft.trim()
                    val parsedSeed = if (trimmedSeed.isEmpty()) {
                        null
                    } else {
                        trimmedSeed.toLongOrNull()
                    }
                    if (trimmedSeed.isNotEmpty() && parsedSeed == null) {
                        onStatusMessage("全局 Seed 必须为纯数字，或留空表示随机")
                    } else {
                        onSaveStyleControls(
                            moodboardLocalPathDraft.trim(),
                            moodboardUrlDraft.trim(),
                            parsedSeed
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun ProjectStyleTemplateEntryCard(
    availableTemplates: List<Pair<String, String>>,
    isApplyingStyleTemplate: Boolean,
    isExportingStyleTemplate: Boolean,
    onOpenTemplateDialog: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(ScriptDisclosureCardBg)
            .border(1.dp, ScriptDisclosureBorder, RoundedCornerShape(14.dp))
            .padding(horizontal = 12.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
            Text(
                text = "项目风格模板库",
                color = HuangguoColors.TextPrimary,
                fontSize = 13.5.sp,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = if (availableTemplates.isNotEmpty()) {
                    "共 ${availableTemplates.size} 套内置/自定义模板，可一键套用或导出当前项目配置"
                } else {
                    "一键套用风格模板或将当前项目配置导出为复用模板"
                },
                color = HuangguoColors.TextMuted,
                fontSize = 11.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        ChipButton(
            label = when {
                isApplyingStyleTemplate -> "套用中..."
                isExportingStyleTemplate -> "导出中..."
                else -> "项目风格模板库"
            },
            selected = true,
            enabled = !isApplyingStyleTemplate && !isExportingStyleTemplate
        ) {
            onOpenTemplateDialog()
        }
    }
}
