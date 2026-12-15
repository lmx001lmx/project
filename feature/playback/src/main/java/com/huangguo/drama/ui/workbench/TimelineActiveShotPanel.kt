package com.huangguo.drama.ui.workbench

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.ui.theme.HuangguoColors
import java.util.Locale

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun VisualTimelineActiveShotPanel(
    activeShot: StoryboardShot,
    activeIndex: Int,
    shotsLastIndex: Int,
    lockedShotIds: Set<String>,
    onUpdateTrimAndOffset: (shotId: String, trimStartMs: Long, trimEndMs: Long, audioOffsetMs: Long) -> Unit,
    onMoveShot: (fromIndex: Int, toIndex: Int) -> Unit
) {
    // 选中分镜快捷微调条（无弹窗）
    val (safeTrimStart, safeTrimEnd) = resolveSafeTrimRangeMs(activeShot)
    val rawMs = rawShotDurationMs(activeShot)
    val isActiveShotLocked = activeShot.id in lockedShotIds
    val isLipSyncLocked = isLipSyncAudioOffsetLocked(activeShot)
    val canTrimStartMinus = safeTrimStart > 0L
    val canTrimStartPlus = safeTrimStart + MIN_EFFECTIVE_SHOT_MS < safeTrimEnd
    val canTrimEndMinus = safeTrimEnd - MIN_EFFECTIVE_SHOT_MS > safeTrimStart
    val canTrimEndPlus = safeTrimEnd < rawMs
    val canMovePrev = activeIndex > 0 && !isActiveShotLocked
    val canMoveNext = activeIndex < shotsLastIndex && !isActiveShotLocked

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(HuangguoColors.SurfaceElevated)
            .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(12.dp))
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "精剪镜 #${activeShot.shotIndex} · 裁剪 ${
                    String.format(Locale.US, "%.1fs~%.1fs", safeTrimStart / 1000f, safeTrimEnd / 1000f)
                }",
                color = HuangguoColors.TextPrimary,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (isLipSyncLocked) {
                Text(
                    text = LIPSYNC_LOCK_HINT_TEXT,
                    color = HuangguoColors.EmeraldDone,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .clip(RoundedCornerShape(5.dp))
                        .background(HuangguoColors.SuccessSoftBg)
                        .border(1.dp, HuangguoColors.EmeraldDone.copy(alpha = 0.4f), RoundedCornerShape(5.dp))
                        .padding(horizontal = 6.dp, vertical = 2.dp)
                        .testTag(TIMELINE_LIPSYNC_LOCK_BADGE_TAG)
                )
            } else {
                Text(
                    text = "音画 ${formatOffsetLabel(activeShot.audioOffsetMs)}",
                    color = HuangguoColors.MangoGold,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold
                )
            }
        }

        val activeNarration = activeShot.narration.trim()
        val activeDialogue = activeShot.dialogue.trim()
        val voiceStatusLabel = formatVoiceTrackStatusBadge(activeShot)
        val (voiceBadgeBg, voiceBadgeColor) = when {
            activeNarration.isNotEmpty() && activeDialogue.isNotEmpty() ->
                HuangguoColors.AccentSoftBg to HuangguoColors.MangoGold
            activeNarration.isNotEmpty() ->
                HuangguoColors.InfoSoftBg to HuangguoColors.SkyProcessing
            activeDialogue.isNotEmpty() ->
                HuangguoColors.WarningSoftBg to HuangguoColors.WarningInk
            else ->
                HuangguoColors.SurfaceDark to HuangguoColors.TextMuted
        }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(8.dp))
                .background(HuangguoColors.SurfaceDark)
                .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(8.dp))
                .padding(horizontal = 8.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = voiceStatusLabel,
                    color = voiceBadgeColor,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .clip(RoundedCornerShape(5.dp))
                        .background(voiceBadgeBg)
                        .padding(horizontal = 6.dp, vertical = 2.dp)
                )
                if (activeNarration.isEmpty() && activeDialogue.isEmpty()) {
                    Text(
                        text = "当前分镜为纯画面镜，无旁白或对白字幕",
                        color = HuangguoColors.TextMuted,
                        fontSize = 10.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            if (activeNarration.isNotEmpty()) {
                Text(
                    text = "旁白：$activeNarration",
                    color = HuangguoColors.SkyProcessing,
                    fontSize = 11.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (activeDialogue.isNotEmpty()) {
                Text(
                    text = "对白：$activeDialogue",
                    color = HuangguoColors.WarningInk,
                    fontSize = 11.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        if (isActiveShotLocked) {
            Text(
                text = "🔒 当前分镜已锁定，前移/后移已禁用",
                color = HuangguoColors.MangoAmber,
                fontSize = 10.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(6.dp))
                    .background(HuangguoColors.WarningSoftBg)
                    .border(1.dp, HuangguoColors.MangoAmber.copy(alpha = 0.35f), RoundedCornerShape(6.dp))
                    .padding(horizontal = 8.dp, vertical = 4.dp)
            )
        }

        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            TimelineActionChip(
                label = "入点-0.5s",
                enabled = canTrimStartMinus,
                accent = HuangguoColors.MangoGold,
                onClick = {
                    val maxStart = (safeTrimEnd - MIN_EFFECTIVE_SHOT_MS).coerceAtLeast(0L)
                    val nextStart = (safeTrimStart - TRIM_STEP_MS)
                        .coerceAtLeast(0L)
                        .coerceAtMost(maxStart)
                    val nextEnd = if (activeShot.trimEndMs > 0L) safeTrimEnd else 0L
                    onUpdateTrimAndOffset(activeShot.id, nextStart, nextEnd, activeShot.audioOffsetMs)
                }
            )
            TimelineActionChip(
                label = "入点+0.5s",
                enabled = canTrimStartPlus,
                accent = HuangguoColors.MangoGold,
                onClick = {
                    val maxStart = (safeTrimEnd - MIN_EFFECTIVE_SHOT_MS).coerceAtLeast(0L)
                    val nextStart = (safeTrimStart + TRIM_STEP_MS).coerceIn(0L, maxStart)
                    val nextEnd = if (activeShot.trimEndMs > 0L) safeTrimEnd else 0L
                    onUpdateTrimAndOffset(activeShot.id, nextStart, nextEnd, activeShot.audioOffsetMs)
                }
            )
            TimelineActionChip(
                label = "重置裁剪",
                enabled = activeShot.trimStartMs > 0L || activeShot.trimEndMs > 0L,
                accent = HuangguoColors.TextSecondary,
                onClick = {
                    onUpdateTrimAndOffset(activeShot.id, 0L, 0L, activeShot.audioOffsetMs)
                }
            )
            TimelineActionChip(
                label = "出点-0.5s",
                enabled = canTrimEndMinus,
                accent = HuangguoColors.MangoGold,
                onClick = {
                    val minEnd = (safeTrimStart + MIN_EFFECTIVE_SHOT_MS).coerceAtMost(rawMs)
                    val nextEnd = (safeTrimEnd - TRIM_STEP_MS)
                        .coerceAtLeast(0L)
                        .coerceIn(minEnd, rawMs)
                    onUpdateTrimAndOffset(activeShot.id, safeTrimStart, nextEnd, activeShot.audioOffsetMs)
                }
            )
            TimelineActionChip(
                label = "出点+0.5s",
                enabled = canTrimEndPlus,
                accent = HuangguoColors.MangoGold,
                onClick = {
                    val minEnd = (safeTrimStart + MIN_EFFECTIVE_SHOT_MS).coerceAtMost(rawMs)
                    val candidateEnd = (safeTrimEnd + TRIM_STEP_MS)
                        .coerceAtLeast(0L)
                        .coerceIn(minEnd, rawMs)
                    val nextEnd = if (candidateEnd >= rawMs) 0L else candidateEnd
                    onUpdateTrimAndOffset(activeShot.id, safeTrimStart, nextEnd, activeShot.audioOffsetMs)
                }
            )
            TimelineActionChip(
                label = "音画-0.2s",
                enabled = !isLipSyncLocked && activeShot.audioOffsetMs > MIN_AUDIO_OFFSET_MS,
                accent = HuangguoColors.SkyProcessing,
                onClick = {
                    if (!isLipSyncLocked) {
                        val nextOffset = (activeShot.audioOffsetMs - AUDIO_OFFSET_STEP_MS)
                            .coerceIn(MIN_AUDIO_OFFSET_MS, MAX_AUDIO_OFFSET_MS)
                        onUpdateTrimAndOffset(activeShot.id, activeShot.trimStartMs, activeShot.trimEndMs, nextOffset)
                    }
                }
            )
            TimelineActionChip(
                label = "音画+0.2s",
                enabled = !isLipSyncLocked && activeShot.audioOffsetMs < MAX_AUDIO_OFFSET_MS,
                accent = HuangguoColors.SkyProcessing,
                onClick = {
                    if (!isLipSyncLocked) {
                        val nextOffset = (activeShot.audioOffsetMs + AUDIO_OFFSET_STEP_MS)
                            .coerceIn(MIN_AUDIO_OFFSET_MS, MAX_AUDIO_OFFSET_MS)
                        onUpdateTrimAndOffset(activeShot.id, activeShot.trimStartMs, activeShot.trimEndMs, nextOffset)
                    }
                }
            )
            TimelineActionChip(
                label = "前移",
                enabled = canMovePrev,
                accent = HuangguoColors.EmeraldDone,
                onClick = {
                    if (!isActiveShotLocked && activeIndex > 0) {
                        onMoveShot(activeIndex, activeIndex - 1)
                    }
                }
            )
            TimelineActionChip(
                label = "后移",
                enabled = canMoveNext,
                accent = HuangguoColors.EmeraldDone,
                onClick = {
                    if (!isActiveShotLocked && activeIndex < shotsLastIndex) {
                        onMoveShot(activeIndex, activeIndex + 1)
                    }
                }
            )
        }
    }
}

@Composable
private fun TimelineActionChip(
    label: String,
    enabled: Boolean,
    accent: Color,
    onClick: () -> Unit
) {
    val bgColor = if (enabled) HuangguoColors.SurfaceDark else HuangguoColors.SurfaceDark.copy(alpha = 0.45f)
    val borderColor = if (enabled) accent.copy(alpha = 0.55f) else HuangguoColors.BorderSubtle.copy(alpha = 0.4f)
    val textColor = if (enabled) HuangguoColors.TextPrimary else HuangguoColors.TextMuted.copy(alpha = 0.55f)

    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(bgColor)
            .border(1.dp, borderColor, RoundedCornerShape(8.dp))
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 9.dp, vertical = 5.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            color = textColor,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1
        )
    }
}
