package com.huangguo.drama.ui.workbench

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.media.SfxCueType
import com.huangguo.drama.ui.theme.HuangguoColors

@Composable
internal fun TimelineSubtitleTrack(
    shots: List<StoryboardShot>,
    blockWidths: List<Dp>,
    onSelectShot: (String) -> Unit
) {
    // T1 字幕/旁白轨
    Row(
        horizontalArrangement = Arrangement.spacedBy(BLOCK_GAP),
        verticalAlignment = Alignment.CenterVertically
    ) {
        shots.forEachIndexed { index, shot ->
            val narrationText = shot.narration.trim()
            val dialogueText = shot.dialogue.trim()
            val hasNarration = narrationText.isNotEmpty()
            val hasDialogue = dialogueText.isNotEmpty()
            val hasSubtitle = hasNarration || hasDialogue
            val isPureNarration = hasNarration && !hasDialogue
            val trackText = formatSubtitleTrackText(shot)
            Box(
                modifier = Modifier
                    .width(blockWidths[index])
                    .height(32.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .background(
                        when {
                            isPureNarration -> HuangguoColors.InfoSoftBg
                            hasSubtitle -> HuangguoColors.WarningSoftBg
                            else -> HuangguoColors.ObsidianBg.copy(alpha = 0.45f)
                        }
                    )
                    .border(
                        width = 1.dp,
                        color = when {
                            isPureNarration -> HuangguoColors.SkyProcessing.copy(alpha = 0.45f)
                            hasSubtitle -> HuangguoColors.MangoGold.copy(alpha = 0.35f)
                            else -> HuangguoColors.BorderSubtle.copy(alpha = 0.4f)
                        },
                        shape = RoundedCornerShape(6.dp)
                    )
                    .clickable { onSelectShot(shot.id) }
                    .padding(horizontal = 6.dp),
                contentAlignment = Alignment.CenterStart
            ) {
                Text(
                    text = trackText,
                    color = when {
                        isPureNarration -> HuangguoColors.SkyProcessing
                        hasSubtitle -> HuangguoColors.WarningInk
                        else -> HuangguoColors.TextMuted.copy(alpha = 0.65f)
                    },
                    fontSize = 10.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
internal fun TimelineSfxTrack(
    shots: List<StoryboardShot>,
    blockWidths: List<Dp>,
    onSelectShot: (String) -> Unit
) {
    // A2 音效轨（独立 SFX 触发标记 + 音效标签）
    Row(
        horizontalArrangement = Arrangement.spacedBy(BLOCK_GAP),
        verticalAlignment = Alignment.CenterVertically
    ) {
        shots.forEachIndexed { index, shot ->
            val sfxLabel = formatSfxLabel(shot.sfxCue)
            val hasSfx = sfxLabel.isNotEmpty()
            Box(
                modifier = Modifier
                    .width(blockWidths[index])
                    .height(30.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .background(
                        if (hasSfx) Color(0xFFF3E8FF) else HuangguoColors.ObsidianBg.copy(alpha = 0.45f)
                    )
                    .border(
                        width = 1.dp,
                        color = if (hasSfx) {
                            Color(0xFF8B5CF6).copy(alpha = 0.55f)
                        } else {
                            HuangguoColors.BorderSubtle.copy(alpha = 0.4f)
                        },
                        shape = RoundedCornerShape(6.dp)
                    )
                    .clickable { onSelectShot(shot.id) }
                    .padding(horizontal = 5.dp),
                contentAlignment = Alignment.CenterStart
            ) {
                if (hasSfx) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        // SFX 触发脉冲标记
                        Box(
                            modifier = Modifier
                                .size(6.dp)
                                .clip(RoundedCornerShape(2.dp))
                                .background(Color(0xFF7C3AED))
                        )
                        Text(
                            text = sfxLabel,
                            color = Color(0xFF6B21A8),
                            fontSize = 9.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                } else {
                    Text(
                        text = "—",
                        color = HuangguoColors.TextMuted.copy(alpha = 0.6f),
                        fontSize = 9.sp,
                        maxLines = 1
                    )
                }
            }
        }
    }
}

private fun formatSfxLabel(sfxCue: String): String {
    val trimmed = sfxCue.trim()
    if (trimmed.isEmpty() || trimmed.equals(SfxCueType.NONE.id, ignoreCase = true)) return ""
    val matched = SfxCueType.fromId(trimmed)
    return if (matched != SfxCueType.NONE) matched.label else trimmed
}
