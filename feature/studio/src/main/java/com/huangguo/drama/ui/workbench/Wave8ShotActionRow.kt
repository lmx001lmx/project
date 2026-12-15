package com.huangguo.drama.ui.workbench

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.huangguo.drama.ui.components.HuangguoIcons
import com.huangguo.drama.ui.theme.HuangguoColors

/**
 * Wave-8 单镜紧凑操作条（拆分、与下镜合并、上下移排序、AI 精修、导入音频/音效、口型回滚）。
 */
@Composable
fun Wave8ShotCardActionRow(
    shotId: String,
    canMergeNext: Boolean,
    canMoveUp: Boolean,
    canMoveDown: Boolean,
    hasPreLipSyncBackup: Boolean,
    onSplitShot: (String) -> Unit,
    onMergeWithNext: (String) -> Unit,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
    onOpenAiRewrite: (String) -> Unit,
    onImportCustomAudio: (String) -> Unit,
    onRollbackLipSync: (String) -> Unit,
    modifier: Modifier = Modifier,
    canSplit: Boolean = true,
    isBusy: Boolean = false
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .testTag(WAVE8_SHOT_ACTION_ROW_TAG)
            .clip(RoundedCornerShape(10.dp))
            .background(HuangguoColors.ObsidianBg)
            .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(10.dp))
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 8.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Wave8CompactPillButton(
            label = "拆分分镜",
            selected = false,
            enabled = canSplit && !isBusy,
            modifier = Modifier.testTag(WAVE8_ACTION_SPLIT_TAG),
            onClick = { onSplitShot(shotId) }
        )

        Wave8CompactPillButton(
            label = "合并下镜",
            selected = false,
            enabled = canMergeNext && !isBusy,
            modifier = Modifier.testTag(WAVE8_ACTION_MERGE_NEXT_TAG),
            onClick = { onMergeWithNext(shotId) }
        )

        Wave8CompactPillButton(
            label = "上移",
            icon = Icons.Rounded.KeyboardArrowUp,
            selected = false,
            enabled = canMoveUp && !isBusy,
            modifier = Modifier.testTag(WAVE8_ACTION_MOVE_UP_TAG),
            onClick = onMoveUp
        )

        Wave8CompactPillButton(
            label = "下移",
            icon = Icons.Rounded.KeyboardArrowDown,
            selected = false,
            enabled = canMoveDown && !isBusy,
            modifier = Modifier.testTag(WAVE8_ACTION_MOVE_DOWN_TAG),
            onClick = onMoveDown
        )

        Wave8CompactPillButton(
            label = "AI精修",
            icon = HuangguoIcons.AutoAwesome,
            selected = false,
            accentStyle = true,
            enabled = !isBusy,
            modifier = Modifier.testTag(WAVE8_ACTION_AI_REWRITE_TAG),
            onClick = { onOpenAiRewrite(shotId) }
        )

        Wave8CompactPillButton(
            label = "导入音频",
            icon = HuangguoIcons.RecordVoiceOver,
            selected = false,
            enabled = !isBusy,
            modifier = Modifier.testTag(WAVE8_ACTION_IMPORT_AUDIO_TAG),
            onClick = { onImportCustomAudio(shotId) }
        )

        if (hasPreLipSyncBackup) {
            Wave8CompactPillButton(
                label = "口型回滚",
                icon = HuangguoIcons.History,
                selected = false,
                warningStyle = true,
                enabled = !isBusy,
                modifier = Modifier.testTag(WAVE8_ACTION_ROLLBACK_LIPSYNC_TAG),
                onClick = { onRollbackLipSync(shotId) }
            )
        }
    }
}

@Composable
internal fun Wave8CompactPillButton(
    label: String,
    selected: Boolean,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    trailingIcon: ImageVector? = null,
    enabled: Boolean = true,
    accentStyle: Boolean = false,
    warningStyle: Boolean = false,
    isDestructive: Boolean = false,
    onClick: () -> Unit
) {
    val bgColor = when {
        selected -> HuangguoColors.MangoGold
        isDestructive -> HuangguoColors.ErrorSoftBg
        warningStyle -> HuangguoColors.WarningSoftBg
        accentStyle -> HuangguoColors.AccentSoftBg
        else -> HuangguoColors.SurfaceCard
    }
    val borderColor = when {
        selected -> HuangguoColors.MangoGold
        isDestructive -> HuangguoColors.CrimsonHot.copy(alpha = 0.35f)
        warningStyle -> HuangguoColors.FlameOrange.copy(alpha = 0.35f)
        accentStyle -> HuangguoColors.MangoGold.copy(alpha = 0.35f)
        else -> HuangguoColors.BorderSubtle
    }
    val contentColor = when {
        selected -> Color.White
        isDestructive -> HuangguoColors.ErrorInk
        warningStyle -> HuangguoColors.WarningInk
        accentStyle -> HuangguoColors.MangoGold
        else -> HuangguoColors.TextPrimary
    }

    Row(
        modifier = modifier
            .alpha(if (enabled) 1f else 0.45f)
            .clip(RoundedCornerShape(8.dp))
            .background(bgColor)
            .border(1.dp, borderColor, RoundedCornerShape(8.dp))
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center
    ) {
        if (icon != null) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = contentColor,
                modifier = Modifier.size(13.dp)
            )
            Spacer(modifier = Modifier.width(3.dp))
        }
        Text(
            text = label,
            color = contentColor,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            softWrap = false
        )
        if (trailingIcon != null) {
            Spacer(modifier = Modifier.width(1.dp))
            Icon(
                imageVector = trailingIcon,
                contentDescription = null,
                tint = contentColor,
                modifier = Modifier.size(14.dp)
            )
        }
    }
}
