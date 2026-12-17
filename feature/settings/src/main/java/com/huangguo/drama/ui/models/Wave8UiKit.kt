package com.huangguo.drama.ui.models

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.huangguo.drama.ui.theme.HuangguoColors

// ==================== Wave-8 Light Studio Tokens ====================

internal val Wave8CardBg = HuangguoColors.SurfaceCard
internal val Wave8CardBorder = HuangguoColors.BorderSubtle
internal val Wave8AccentBlue = HuangguoColors.MangoGold
internal val Wave8CardShape = RoundedCornerShape(16.dp)
internal val Wave8ControlShape = RoundedCornerShape(10.dp)

// ==================== Shared Internal Light Studio Components ====================

// ==================== Shared Private Light Studio Components ====================

@Composable
internal fun Wave8StudioCard(
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(Wave8CardShape)
            .background(Wave8CardBg)
            .border(1.dp, Wave8CardBorder, Wave8CardShape)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        content()
    }
}

@Composable
internal fun Wave8Badge(
    text: String,
    background: Color,
    contentColor: Color
) {
    Text(
        text = text,
        color = contentColor,
        fontSize = 10.5.sp,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier
            .clip(RoundedCornerShape(99.dp))
            .background(background)
            .padding(horizontal = 8.dp, vertical = 3.dp)
    )
}

@Composable
internal fun Wave8ModePill(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .clip(Wave8ControlShape)
            .background(if (selected) HuangguoColors.AccentSoftBg else HuangguoColors.InsetSurface)
            .border(
                width = 1.dp,
                color = if (selected) Wave8AccentBlue else Wave8CardBorder,
                shape = Wave8ControlShape
            )
            .clickable(onClick = onClick)
            .padding(vertical = 8.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            color = if (selected) Wave8AccentBlue else HuangguoColors.TextSecondary,
            fontSize = 12.5.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium
        )
    }
}

@Composable
internal fun Wave8StatusBanner(
    message: String,
    isError: Boolean
) {
    val bg = if (isError) HuangguoColors.ErrorSoftBg else HuangguoColors.AccentSoftBg
    val fg = if (isError) HuangguoColors.ErrorInk else Wave8AccentBlue
    Text(
        text = message,
        color = fg,
        fontSize = 11.5.sp,
        modifier = Modifier
            .fillMaxWidth()
            .clip(Wave8ControlShape)
            .background(bg)
            .padding(horizontal = 10.dp, vertical = 8.dp)
    )
}

@Composable
internal fun wave8FieldColors() = OutlinedTextFieldDefaults.colors(
    focusedBorderColor = Wave8AccentBlue,
    unfocusedBorderColor = Wave8CardBorder,
    focusedLabelColor = Wave8AccentBlue,
    unfocusedLabelColor = HuangguoColors.TextMuted,
    focusedTextColor = HuangguoColors.TextPrimary,
    unfocusedTextColor = HuangguoColors.TextPrimary,
    cursorColor = Wave8AccentBlue,
    focusedContainerColor = Wave8CardBg,
    unfocusedContainerColor = Wave8CardBg
)
