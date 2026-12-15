package com.huangguo.drama.ui.agent

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Menu
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.huangguo.drama.ui.theme.HuangguoColors

@Composable
internal fun WarmPaperOptionItem(
    title: String,
    subtitle: String,
    onClick: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(HuangguoColors.InsetSurface)
            .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        Text(
            text = title,
            color = HuangguoColors.TextPrimary,
            fontSize = 13.5.sp,
            fontWeight = FontWeight.SemiBold
        )
        Text(
            text = subtitle,
            color = HuangguoColors.TextMuted,
            fontSize = 12.sp
        )
    }
}

@Composable
internal fun WarmPaperSandChip(
    label: String,
    accentText: Boolean = false,
    onClick: () -> Unit
) {
    Text(
        text = label,
        color = if (accentText) HuangguoColors.MangoGold else HuangguoColors.TextPrimary,
        fontSize = 12.5.sp,
        fontWeight = if (accentText) FontWeight.Bold else FontWeight.Medium,
        maxLines = 1,
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(HuangguoColors.SandContainer)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 6.dp)
    )
}

@Composable
internal fun WarmPaperLiveRunCard(
    title: String,
    badge: String,
    canStop: Boolean,
    onStop: () -> Unit,
    onClick: () -> Unit = {}
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(HuangguoColors.SurfaceCard)
            .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(16.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(7.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = title,
                color = HuangguoColors.TextPrimary,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            Text(
                text = badge,
                color = HuangguoColors.TextMuted,
                fontSize = 11.5.sp,
                modifier = Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .background(HuangguoColors.SandContainer)
                    .padding(horizontal = 9.dp, vertical = 3.dp)
            )
            if (canStop) {
                Text(
                    text = "停止",
                    color = HuangguoColors.CrimsonHot,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(HuangguoColors.ErrorSoftBg)
                        .clickable(onClick = onStop)
                        .padding(horizontal = 9.dp, vertical = 3.dp)
                )
            }
        }
        LinearProgressIndicator(
            modifier = Modifier
                .fillMaxWidth()
                .height(4.dp)
                .clip(RoundedCornerShape(999.dp)),
            color = HuangguoColors.MangoGold,
            trackColor = HuangguoColors.SandContainer
        )
    }
}

@Composable
internal fun AgentDirectorTopBar(
    title: String,
    onOpenDrawer: () -> Unit,
    onOpenBible: () -> Unit,
    onOpenSettings: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        // 圆形暖沙抽屉按钮 ☰
        Box(
            modifier = Modifier
                .size(36.dp)
                .clip(CircleShape)
                .background(HuangguoColors.SandContainer)
                .clickable(onClick = onOpenDrawer),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Rounded.Menu,
                contentDescription = "打开会话历史",
                tint = HuangguoColors.TextPrimary,
                modifier = Modifier.size(19.dp)
            )
        }

        // 可点击书卷标题（点击打开抽屉）
        Text(
            text = "$title ▾",
            color = HuangguoColors.TextPrimary,
            fontSize = 18.5.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .weight(1f)
                .clip(RoundedCornerShape(8.dp))
                .clickable(onClick = onOpenDrawer)
                .padding(horizontal = 4.dp, vertical = 4.dp)
        )

        TopBarActionPill(label = "设定集", onClick = onOpenBible)
        TopBarActionPill(label = "设置", onClick = onOpenSettings)
    }
}

@Composable
private fun TopBarActionPill(
    label: String,
    onClick: () -> Unit
) {
    Text(
        text = label,
        color = HuangguoColors.TextPrimary,
        fontSize = 13.sp,
        fontWeight = FontWeight.Bold,
        maxLines = 1,
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(HuangguoColors.SandContainer)
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 6.dp)
    )
}
