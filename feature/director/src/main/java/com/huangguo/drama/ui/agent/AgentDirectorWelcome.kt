package com.huangguo.drama.ui.agent

import android.widget.Toast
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.huangguo.drama.agent.AgentModelSlot
import com.huangguo.drama.ui.components.HuangguoIcons
import com.huangguo.drama.ui.theme.HuangguoColors

@Composable
internal fun AgentEmptyWelcomeHero(
    readySlotCount: Int,
    isDirectorReady: Boolean,
    onImportNovelFile: () -> Unit,
    onQuickPrompt: (String) -> Unit,
    onOpenModelSettings: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val totalSlots = AgentModelSlot.entries.size

    fun runOrGuideToModelSettings(action: () -> Unit) {
        if (isDirectorReady) {
            action()
        } else {
            Toast.makeText(context, "请先配置总导演 API Key，再开始制作", Toast.LENGTH_SHORT).show()
            onOpenModelSettings()
        }
    }

    Column(
        modifier = modifier
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Spacer(modifier = Modifier.height(8.dp))

        Box(
            modifier = Modifier
                .size(56.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(HuangguoColors.MangoGradient),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = HuangguoIcons.MovieCreation,
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier.size(28.dp)
            )
        }

        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = "长篇小说 AI 漫画主编",
                color = HuangguoColors.TextPrimary,
                fontSize = 21.sp,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center
            )
            Text(
                text = "严格忠实原著情节与对白 · 4 槽位漫画模型协同编排 · 定妆照与预算上限双闸门审批，其余工序全自动连续出片",
                color = HuangguoColors.TextSecondary,
                fontSize = 13.sp,
                lineHeight = 19.sp,
                textAlign = TextAlign.Center,
                modifier = Modifier.widthIn(max = 360.dp)
            )
        }

        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            WelcomeBadge("原著忠实校验")
            WelcomeBadge("4 槽位漫画协同")
            WelcomeBadge("定妆 & 预算双闸门")
        }

        if (!isDirectorReady) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(HuangguoColors.WarningSoftBg)
                    .border(
                        1.dp,
                        HuangguoColors.FlameOrange.copy(alpha = 0.45f),
                        RoundedCornerShape(14.dp)
                    )
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Warning,
                        contentDescription = null,
                        tint = HuangguoColors.FlameOrange,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = "尚未配置总导演模型密钥",
                        color = HuangguoColors.WarningInk,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
                Text(
                    text = "首次使用请先填写总控导演模型的 API Key（支持 Gemini / OpenAI 兼容 / Claude），配置完成后即可一键导入小说自动出片。",
                    color = HuangguoColors.WarningInk,
                    fontSize = 12.sp,
                    lineHeight = 17.sp
                )
                Button(
                    onClick = onOpenModelSettings,
                    shape = RoundedCornerShape(10.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = HuangguoColors.FlameOrange,
                        contentColor = Color.White
                    ),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(
                        imageVector = HuangguoIcons.Tune,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "先配置总导演 API Key",
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(4.dp))

        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            QuickStartPromptCard(
                icon = Icons.Rounded.Add,
                title = "导入小说 TXT / EPUB",
                subtitle = if (isDirectorReady) {
                    "自动切分章节并建立全书角色、场景与剧情设定集"
                } else {
                    "需先配置总导演 API Key · 点击前往配置"
                },
                accent = isDirectorReady,
                onClick = { runOrGuideToModelSettings(onImportNovelFile) }
            )
            QuickStartPromptCard(
                icon = HuangguoIcons.AutoAwesome,
                title = "严格按原著制作第 1–3 章",
                subtitle = if (isDirectorReady) {
                    "自动完成剧本改编、角色定妆确认、漫画分格绘制与 PDF/CBZ 导出"
                } else {
                    "需先配置总导演 API Key · 点击前往配置"
                },
                accent = false,
                onClick = { runOrGuideToModelSettings { onQuickPrompt("严格按原著制作第 1–3 章") } }
            )
            QuickStartPromptCard(
                icon = Icons.Rounded.Person,
                title = "先提取全书角色并出定妆照",
                subtitle = if (isDirectorReady) {
                    "先锁定主要角色外貌、服饰与画风设定，再批量启动章节制作"
                } else {
                    "需先配置总导演 API Key · 点击前往配置"
                },
                accent = false,
                onClick = { runOrGuideToModelSettings { onQuickPrompt("先提取全书角色并出定妆照") } }
            )
        }

        Spacer(modifier = Modifier.height(4.dp))

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(if (isDirectorReady) HuangguoColors.SurfaceCard else HuangguoColors.WarningSoftBg)
                .border(
                    1.dp,
                    if (isDirectorReady) HuangguoColors.BorderSubtle else HuangguoColors.FlameOrange.copy(alpha = 0.4f),
                    RoundedCornerShape(12.dp)
                )
                .clickable(onClick = onOpenModelSettings)
                .padding(horizontal = 14.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Icon(
                imageVector = HuangguoIcons.Tune,
                contentDescription = null,
                tint = if (isDirectorReady) HuangguoColors.MangoGold else HuangguoColors.FlameOrange,
                modifier = Modifier.size(18.dp)
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "已就绪 $readySlotCount / $totalSlots 个专家模型槽位",
                    color = if (isDirectorReady) HuangguoColors.TextPrimary else HuangguoColors.WarningInk,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = "点击管理模型库、密钥状态、并发限速与审批策略",
                    color = if (isDirectorReady) HuangguoColors.TextMuted else HuangguoColors.WarningInk.copy(alpha = 0.85f),
                    fontSize = 11.5.sp
                )
            }
            Text(
                text = "配置",
                color = if (isDirectorReady) HuangguoColors.MangoGold else HuangguoColors.FlameOrange,
                fontSize = 12.5.sp,
                fontWeight = FontWeight.SemiBold
            )
        }
    }
}

@Composable
private fun WelcomeBadge(text: String) {
    Text(
        text = text,
        color = HuangguoColors.MangoGold,
        fontSize = 11.sp,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(HuangguoColors.AccentSoftBg)
            .border(1.dp, HuangguoColors.MangoGold.copy(alpha = 0.22f), RoundedCornerShape(999.dp))
            .padding(horizontal = 10.dp, vertical = 4.dp)
    )
}

@Composable
private fun QuickStartPromptCard(
    icon: ImageVector,
    title: String,
    subtitle: String,
    accent: Boolean,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(if (accent) HuangguoColors.AccentSoftBg else HuangguoColors.SurfaceCard)
            .border(
                1.dp,
                if (accent) HuangguoColors.MangoGold.copy(alpha = 0.35f) else HuangguoColors.BorderSubtle,
                RoundedCornerShape(14.dp)
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Box(
            modifier = Modifier
                .size(36.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(if (accent) HuangguoColors.MangoGold else HuangguoColors.InsetSurface),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (accent) Color.White else HuangguoColors.MangoGold,
                modifier = Modifier.size(18.dp)
            )
        }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = title,
                color = HuangguoColors.TextPrimary,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold
            )
            Text(
                text = subtitle,
                color = HuangguoColors.TextSecondary,
                fontSize = 12.sp,
                lineHeight = 16.sp
            )
        }
    }
}
