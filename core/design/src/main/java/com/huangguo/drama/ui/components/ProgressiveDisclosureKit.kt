package com.huangguo.drama.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.huangguo.drama.ui.theme.HuangguoColors

/**
 * 工作室分层区块标题，用于清晰区分主创作流与进阶/可选配置区。
 */
@Composable
fun StudioTierHeader(
    title: String,
    subtitle: String? = null,
    badge: String? = null,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) { heading() },
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Box(
                modifier = Modifier
                    .width(3.dp)
                    .height(15.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(HuangguoColors.MangoGold)
            )
            Text(
                text = title,
                color = HuangguoColors.TextPrimary,
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = (-0.1).sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false)
            )
            if (!badge.isNullOrBlank()) {
                DisclosurePillBadge(text = badge)
            }
        }
        if (!subtitle.isNullOrBlank()) {
            Text(
                text = subtitle,
                color = HuangguoColors.TextMuted,
                fontSize = 12.sp,
                lineHeight = 17.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(start = 11.dp)
            )
        }
    }
}

/**
 * 渐进式披露导演折叠卡片，支持非受控（[initiallyExpanded]）与受控（[expanded] + [onExpandedChange]）两种模式。
 * 折叠时仅展示单行标题、精简摘要、可选徽标与展开箭头；展开时以干净的条件渲染呈现高级内容。
 */
@Composable
fun DirectorDisclosureCard(
    title: String,
    summary: String,
    badgeText: String? = null,
    initiallyExpanded: Boolean = false,
    expanded: Boolean? = null,
    onExpandedChange: ((Boolean) -> Unit)? = null,
    headerTestTag: String? = null,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit
) {
    var internalExpanded by rememberSaveable(initiallyExpanded) {
        mutableStateOf(initiallyExpanded)
    }
    val isExpanded = expanded ?: internalExpanded
    val toggleAction: () -> Unit = {
        val nextExpanded = !isExpanded
        if (expanded == null) {
            internalExpanded = nextExpanded
        }
        onExpandedChange?.invoke(nextExpanded)
    }

    val cardShape = RoundedCornerShape(16.dp)
    val borderColor = if (isExpanded) {
        HuangguoColors.MangoGold.copy(alpha = 0.30f)
    } else {
        HuangguoColors.BorderSubtle
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(cardShape)
            .background(HuangguoColors.SurfaceCard)
            .border(width = 1.dp, color = borderColor, shape = cardShape)
    ) {
        val headerBaseModifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .let { base ->
                if (!headerTestTag.isNullOrBlank()) base.testTag(headerTestTag) else base
            }
            .semantics {
                stateDescription = if (isExpanded) "已展开" else "已折叠"
            }
            .clickable(
                role = Role.Button,
                onClickLabel = if (isExpanded) "收起" else "展开",
                onClick = toggleAction
            )
            .padding(horizontal = 14.dp, vertical = 12.dp)

        Row(
            modifier = headerBaseModifier,
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = title,
                        color = HuangguoColors.TextPrimary,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    if (!badgeText.isNullOrBlank()) {
                        DisclosurePillBadge(text = badgeText)
                    }
                }
                if (summary.isNotBlank()) {
                    Text(
                        text = summary,
                        color = HuangguoColors.TextMuted,
                        fontSize = 12.sp,
                        lineHeight = 16.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            Box(
                modifier = Modifier
                    .size(28.dp)
                    .clip(CircleShape)
                    .background(
                        if (isExpanded) HuangguoColors.AccentSoftBg else HuangguoColors.InsetSurface
                    )
                    .border(
                        width = 1.dp,
                        color = if (isExpanded) {
                            HuangguoColors.MangoGold.copy(alpha = 0.25f)
                        } else {
                            HuangguoColors.BorderSubtle
                        },
                        shape = CircleShape
                    ),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = if (isExpanded) {
                        Icons.Rounded.KeyboardArrowUp
                    } else {
                        Icons.Rounded.KeyboardArrowDown
                    },
                    contentDescription = null,
                    tint = if (isExpanded) HuangguoColors.MangoGold else HuangguoColors.TextMuted,
                    modifier = Modifier.size(18.dp)
                )
            }
        }

        if (isExpanded) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(1.dp)
                    .background(HuangguoColors.BorderSubtle)
            )
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(HuangguoColors.SurfaceCard)
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                content = content
            )
        }
    }
}

/**
 * 紧凑型内联高级选项开关行，适用于高密度卡片内部快速展开/收起次要参数。
 */
@Composable
fun CompactAdvancedToggleRow(
    label: String,
    expanded: Boolean,
    onToggle: () -> Unit,
    badgeText: String? = null,
    modifier: Modifier = Modifier
) {
    val rowShape = RoundedCornerShape(10.dp)
    val bgColor = if (expanded) HuangguoColors.AccentSoftBg else HuangguoColors.InsetSurface
    val borderColor = if (expanded) {
        HuangguoColors.MangoGold.copy(alpha = 0.28f)
    } else {
        HuangguoColors.BorderSubtle
    }
    val contentTint = if (expanded) HuangguoColors.MangoGold else HuangguoColors.TextSecondary

    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clip(rowShape)
            .background(bgColor)
            .border(width = 1.dp, color = borderColor, shape = rowShape)
            .semantics {
                stateDescription = if (expanded) "已展开" else "已折叠"
            }
            .clickable(
                role = Role.Button,
                onClickLabel = if (expanded) "收起" else "展开",
                onClick = onToggle
            )
            .padding(horizontal = 10.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Icon(
            imageVector = HuangguoIcons.Tune,
            contentDescription = null,
            tint = contentTint,
            modifier = Modifier.size(14.dp)
        )
        Text(
            text = label,
            color = contentTint,
            fontSize = 12.5.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        if (!badgeText.isNullOrBlank()) {
            DisclosurePillBadge(text = badgeText)
            Spacer(modifier = Modifier.width(2.dp))
        }
        Icon(
            imageVector = if (expanded) {
                Icons.Rounded.KeyboardArrowUp
            } else {
                Icons.Rounded.KeyboardArrowDown
            },
            contentDescription = null,
            tint = contentTint,
            modifier = Modifier.size(16.dp)
        )
    }
}

@Composable
private fun DisclosurePillBadge(
    text: String,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(999.dp))
            .background(HuangguoColors.AccentSoftBg)
            .border(
                width = 1.dp,
                color = HuangguoColors.MangoGold.copy(alpha = 0.20f),
                shape = RoundedCornerShape(999.dp)
            )
            .padding(horizontal = 7.dp, vertical = 2.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = text,
            color = HuangguoColors.MangoGold,
            fontSize = 10.5.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}
