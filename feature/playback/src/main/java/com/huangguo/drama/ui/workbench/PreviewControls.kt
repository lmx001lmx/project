package com.huangguo.drama.ui.workbench

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.huangguo.drama.data.ReviewIssueTag
import com.huangguo.drama.data.ShotReviewNote
import com.huangguo.drama.ui.theme.HuangguoColors

internal val PORTRAIT_PREVIEW_MAX_HEIGHT = 260.dp
internal val PLAYBACK_SPEED_OPTIONS = listOf(
    0.75f to "0.75x",
    1.0f to "1.0x",
    1.5f to "1.5x",
    2.0f to "2.0x"
)

@Composable
internal fun MinimalControlChip(
    label: String,
    icon: ImageVector?,
    isActive: Boolean,
    onClick: () -> Unit
) {
    val bgColor = if (isActive) HuangguoColors.AccentSoftBg else HuangguoColors.SurfaceCard
    val borderColor = if (isActive) HuangguoColors.MangoGold else HuangguoColors.BorderSubtle
    val contentColor = if (isActive) HuangguoColors.MangoGold else HuangguoColors.TextPrimary

    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(bgColor)
            .border(1.dp, borderColor, RoundedCornerShape(8.dp))
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 9.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (icon != null) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = contentColor,
                modifier = Modifier.size(14.dp)
            )
            Spacer(modifier = Modifier.width(4.dp))
        }
        Text(
            text = label,
            color = contentColor,
            fontSize = 11.5.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1
        )
    }
}

@Composable
internal fun InlineQuickReviewNoteBar(
    shotLabel: String,
    onSave: (ReviewIssueTag, String) -> Unit,
    onCancel: () -> Unit
) {
    var selectedTag by remember { mutableStateOf(ReviewIssueTag.entries.first()) }
    var commentDraft by remember { mutableStateOf("") }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(HuangguoColors.SurfaceCard)
            .border(1.dp, HuangguoColors.MangoGold.copy(alpha = 0.4f), RoundedCornerShape(10.dp))
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "快捷审片批注 · $shotLabel",
                color = HuangguoColors.TextPrimary,
                fontSize = 11.5.sp,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = "取消",
                color = HuangguoColors.TextMuted,
                fontSize = 11.sp,
                modifier = Modifier.clickable(onClick = onCancel)
            )
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            ReviewIssueTag.entries.forEach { tag ->
                MinimalControlChip(
                    label = tag.label,
                    icon = null,
                    isActive = selectedTag == tag,
                    onClick = { selectedTag = tag }
                )
            }
        }
        OutlinedTextField(
            value = commentDraft,
            onValueChange = { commentDraft = it },
            placeholder = { Text("简短记录返修意见（如：第2秒口型偏慢）", fontSize = 11.5.sp) },
            singleLine = true,
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = HuangguoColors.MangoGold,
                unfocusedBorderColor = HuangguoColors.BorderSubtle,
                focusedTextColor = HuangguoColors.TextPrimary,
                unfocusedTextColor = HuangguoColors.TextPrimary,
                focusedContainerColor = HuangguoColors.InsetSurface,
                unfocusedContainerColor = HuangguoColors.InsetSurface
            ),
            modifier = Modifier.fillMaxWidth()
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End
        ) {
            MinimalControlChip(
                label = "保存批注",
                icon = null,
                isActive = true,
                onClick = {
                    val trimmed = commentDraft.trim().ifBlank { selectedTag.label }
                    onSave(selectedTag, trimmed)
                    commentDraft = ""
                }
            )
        }
    }
}

@Composable
internal fun ReviewNoteTimelineRow(
    reviewNotes: List<ShotReviewNote>,
    onJumpToTimestamp: (Long) -> Unit
) {
    val timestampedNotes = remember(reviewNotes) {
        reviewNotes.filter { it.timestampMs >= 0L }.sortedBy { it.timestampMs }
    }
    if (timestampedNotes.isEmpty()) return
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 6.dp)
            .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = "批注定位",
            color = HuangguoColors.TextMuted,
            fontSize = 10.5.sp,
            fontWeight = FontWeight.Medium
        )
        timestampedNotes.forEach { note ->
            MinimalControlChip(
                label = "${formatPlayerTimeMmSs(note.timestampMs)} · ${note.tag.label}",
                icon = null,
                isActive = !note.resolved,
                onClick = { onJumpToTimestamp(note.timestampMs) }
            )
        }
    }
}
