package com.huangguo.drama.ui.workbench

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.SceneAsset
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.media.SfxCueType
import com.huangguo.drama.media.ShotTransitionType
import com.huangguo.drama.ui.components.HuangguoIcons
import com.huangguo.drama.ui.theme.HuangguoColors
import java.util.Locale

@Composable
internal fun ShotSpeechStrip(
    badge: String,
    badgeColor: Color,
    badgeBg: Color,
    containerBg: Color,
    text: String,
    textColor: Color,
    contentDescription: String,
    iconTint: Color,
    onSpeak: () -> Unit
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(containerBg)
            .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(8.dp))
            .padding(horizontal = 10.dp, vertical = 6.dp)
    ) {
        Text(
            text = badge,
            color = badgeColor,
            fontSize = 10.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier
                .clip(RoundedCornerShape(5.dp))
                .background(badgeBg)
                .padding(horizontal = 5.dp, vertical = 2.dp)
        )
        Text(
            text = text,
            color = textColor,
            fontSize = 12.sp,
            lineHeight = 17.sp,
            modifier = Modifier.weight(1f)
        )
        IconButton(onClick = onSpeak) {
            Icon(
                imageVector = HuangguoIcons.RecordVoiceOver,
                contentDescription = contentDescription,
                tint = iconTint,
                modifier = Modifier.size(18.dp)
            )
        }
    }
}

@Composable
internal fun ShotPipelineAndTimelineSection(
    shot: StoryboardShot,
    characters: List<CharacterAsset>,
    scenes: List<SceneAsset>,
    busyShotActions: Set<String>,
    hasKeyframe: Boolean = false,
    hasAudio: Boolean = false,
    editingLastFrameShotId: String?,
    lastFrameUrlDraft: String,
    onEditingLastFrameShotIdChange: (String?) -> Unit,
    onLastFrameUrlDraftChange: (String) -> Unit,
    onGenerateKeyframe: (String) -> Unit,
    onExtractPrevTailFrame: (String) -> Unit,
    onGenerateShotAudio: (String) -> Unit,
    onApplyLipSync: (String) -> Unit,
    onUpdateShotLastFrame: (shotId: String, lastFrameUrl: String) -> Unit,
    onUpdateShotSfxTransition: (shotId: String, sfxCue: String, transitionType: String) -> Unit,
    onUpdateShotTimeline: (shotId: String, trimStartMs: Long, trimEndMs: Long, audioOffsetMs: Long) -> Unit,
    onUpdateShotAssetBindings: (shotId: String, characterIds: List<String>, sceneId: String) -> Unit
) {
    val kfBusy = "keyframe:${shot.id}" in busyShotActions
    val tailBusy = "tail:${shot.id}" in busyShotActions
    val audioBusy = "audio:${shot.id}" in busyShotActions
    val lipBusy = "lipsync:${shot.id}" in busyShotActions

    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        item(key = "keyframe_${shot.id}") {
            ChipButton(
                label = when {
                    kfBusy -> "生图中..."
                    hasKeyframe -> "首帧图✓(重绘)"
                    else -> "1.出首帧图"
                },
                selected = hasKeyframe,
                enabled = !kfBusy
            ) { onGenerateKeyframe(shot.id) }
        }
        if (shot.shotIndex > 1) {
            item(key = "prev_tail_${shot.id}") {
                ChipButton(
                    label = if (tailBusy) "提取中..." else "衔接上一镜尾帧",
                    selected = false,
                    enabled = !tailBusy
                ) {
                    onExtractPrevTailFrame(shot.id)
                }
            }
        }
        item(key = "last_frame_${shot.id}") {
            val lastFrameLocked = shot.lastFrameUrl.isNotBlank()
            val lastFrameBusy = "lastframe:${shot.id}" in busyShotActions
            ChipButton(
                label = when {
                    lastFrameBusy -> "保存尾帧中..."
                    lastFrameLocked -> "已锁尾帧"
                    else -> "锁定尾帧"
                },
                selected = lastFrameLocked || editingLastFrameShotId == shot.id,
                enabled = !lastFrameBusy
            ) {
                if (editingLastFrameShotId == shot.id) {
                    onEditingLastFrameShotIdChange(null)
                } else {
                    onEditingLastFrameShotIdChange(shot.id)
                    onLastFrameUrlDraftChange(shot.lastFrameUrl)
                }
            }
        }
        if (shot.dialogue.isNotBlank() || shot.narration.isNotBlank()) {
            item(key = "audio_${shot.id}") {
                ChipButton(
                    label = when {
                        audioBusy -> "配音中..."
                        hasAudio -> "配音✓(${shot.audioDurationMs / 1000}s)"
                        else -> "2.生成配音"
                    },
                    selected = hasAudio,
                    enabled = !audioBusy
                ) { onGenerateShotAudio(shot.id) }
            }
        }
        if (hasAudio && shot.remoteVideoUrl.isNotBlank()) {
            item(key = "lipsync_${shot.id}") {
                ChipButton(
                    label = when {
                        lipBusy -> "对口型中..."
                        shot.lipSyncedVideoPath.isNotBlank() -> "口型✓"
                        else -> "3.对口型"
                    },
                    selected = shot.lipSyncedVideoPath.isNotBlank(),
                    enabled = !lipBusy
                ) { onApplyLipSync(shot.id) }
            }
        }
    }

    if (editingLastFrameShotId == shot.id) {
        val lastFrameBusy = "lastframe:${shot.id}" in busyShotActions
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .background(HuangguoColors.SurfaceDark)
                .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(10.dp))
                .padding(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            OutlinedTextField(
                value = lastFrameUrlDraft,
                onValueChange = onLastFrameUrlDraftChange,
                label = { Text("尾帧参考图 URL") },
                singleLine = true,
                colors = studioFieldColors(),
                modifier = Modifier.fillMaxWidth()
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically
            ) {
                TextButton(onClick = { onEditingLastFrameShotIdChange(null) }) {
                    Text("取消", color = HuangguoColors.TextSecondary, fontSize = 12.sp)
                }
                TextButton(
                    enabled = !lastFrameBusy,
                    onClick = {
                        val url = lastFrameUrlDraft.trim()
                        onEditingLastFrameShotIdChange(null)
                        onUpdateShotLastFrame(shot.id, url)
                    }
                ) {
                    Text("保存尾帧", color = HuangguoColors.MangoGold, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
    }

    // SFX, Transition, Trim Start & Audio Offset quick toggle row
    val currentSfxLabel = if (shot.sfxCue.isBlank()) "自动" else SfxCueType.fromId(shot.sfxCue).label
    val currentTransitionLabel = ShotTransitionType.fromId(shot.transitionType).label
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        ChipButton(
            label = "音效：$currentSfxLabel",
            selected = shot.sfxCue.isNotBlank() && shot.sfxCue != "none"
        ) {
            val curIdx = SFX_CUE_CYCLE.indexOf(shot.sfxCue.lowercase(Locale.US))
            val nextSfx = SFX_CUE_CYCLE[(curIdx + 1) % SFX_CUE_CYCLE.size]
            onUpdateShotSfxTransition(shot.id, nextSfx, shot.transitionType)
        }
        ChipButton(
            label = "转场：$currentTransitionLabel",
            selected = shot.transitionType.lowercase(Locale.US) != "cut"
        ) {
            val curIdx = TRANSITION_TYPE_CYCLE.indexOf(shot.transitionType.lowercase(Locale.US))
            val nextTrans = TRANSITION_TYPE_CYCLE[(curIdx + 1) % TRANSITION_TYPE_CYCLE.size]
            onUpdateShotSfxTransition(shot.id, shot.sfxCue, nextTrans)
        }
        val trimLabel = if (shot.trimStartMs > 0L) "入点：+${shot.trimStartMs}ms" else "入点：0ms"
        ChipButton(
            label = trimLabel,
            selected = shot.trimStartMs > 0L
        ) {
            val trimCycle = listOf(0L, 300L, 600L, 1000L)
            val idx = trimCycle.indexOf(shot.trimStartMs)
            val nextTrim = trimCycle[(idx + 1) % trimCycle.size]
            onUpdateShotTimeline(shot.id, nextTrim, shot.trimEndMs, shot.audioOffsetMs)
        }
        val offsetLabel = when {
            shot.audioOffsetMs > 0L -> "口型：+${shot.audioOffsetMs}ms"
            shot.audioOffsetMs < 0L -> "口型：${shot.audioOffsetMs}ms"
            else -> "口型：0ms"
        }
        ChipButton(
            label = offsetLabel,
            selected = shot.audioOffsetMs != 0L
        ) {
            val offsetCycle = listOf(0L, 150L, 300L, -150L, -300L)
            val idx = offsetCycle.indexOf(shot.audioOffsetMs)
            val nextOffset = offsetCycle[(idx + 1) % offsetCycle.size]
            onUpdateShotTimeline(shot.id, shot.trimStartMs, shot.trimEndMs, nextOffset)
        }
        if (shot.characterIds.size >= 2) {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(HuangguoColors.MangoGold.copy(alpha = 0.16f))
                    .padding(horizontal = 8.dp, vertical = 4.dp)
            ) {
                Text(
                    text = "多角色锁定(${shot.characterIds.size}人)",
                    color = HuangguoColors.MangoGold,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }
    }

    if (characters.isNotEmpty() || scenes.isNotEmpty()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "资产绑定",
                color = HuangguoColors.TextMuted,
                fontSize = 10.sp,
                fontWeight = FontWeight.SemiBold
            )
            characters.forEach { ch ->
                val isBound = ch.id in shot.characterIds
                ChipButton(
                    label = if (isBound) "✓ ${ch.name}" else ch.name,
                    selected = isBound
                ) {
                    val nextCharIds = if (isBound) {
                        shot.characterIds.filterNot { it == ch.id }
                    } else {
                        shot.characterIds + ch.id
                    }
                    onUpdateShotAssetBindings(shot.id, nextCharIds, shot.sceneId)
                }
            }
            if (scenes.isNotEmpty()) {
                val boundScene = scenes.firstOrNull { it.id == shot.sceneId }
                ChipButton(
                    label = if (boundScene != null) "场景：${boundScene.name}" else "场景：未绑定",
                    selected = boundScene != null
                ) {
                    val sceneCycle = listOf("") + scenes.map { it.id }
                    val curIdx = sceneCycle.indexOf(shot.sceneId)
                    val nextSceneId = sceneCycle[(curIdx + 1) % sceneCycle.size]
                    onUpdateShotAssetBindings(shot.id, shot.characterIds, nextSceneId)
                }
            }
        }
    }
}
