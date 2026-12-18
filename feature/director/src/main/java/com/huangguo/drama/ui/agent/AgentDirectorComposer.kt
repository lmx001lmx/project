package com.huangguo.drama.ui.agent

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.huangguo.drama.ui.theme.HuangguoColors

@Composable
internal fun AgentComposerBar(
    text: String,
    onTextChange: (String) -> Unit,
    isRunning: Boolean,
    isImportingNovel: Boolean,
    hasProject: Boolean,
    hasCompletedEpisodes: Boolean,
    onOpenPlusMenu: () -> Unit,
    onImportNovelFile: () -> Unit,
    onQuickPrompt: (String) -> Unit,
    onSend: () -> Unit,
    onPauseRun: () -> Unit,
    inputEnabled: Boolean = true
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(HuangguoColors.ObsidianBg)
            .windowInsetsPadding(WindowInsets.ime)
            .padding(horizontal = 14.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        // 暖沙快捷指令胶囊行（对齐 NativeChatActivity quickScroll）
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            WarmPaperSandChip(label = "导入小说") {
                if (!isImportingNovel && !isRunning && inputEnabled) onImportNovelFile()
            }
            if (hasProject) {
                WarmPaperSandChip(label = "角色定妆") {
                    onQuickPrompt("请检查当前小说主要角色并生成漫画角色定妆图供我确认")
                }
                WarmPaperSandChip(label = "绘制第1章") {
                    onQuickPrompt("请按项目实际画幅忠实改编并绘制第 1 章漫画，完成质检并导出 PDF")
                }
                WarmPaperSandChip(label = "继续绘制") {
                    onQuickPrompt("请继续推进当前小说尚未完成的下一章漫画制作并汇报进度")
                }
                if (hasCompletedEpisodes) {
                    WarmPaperSandChip(label = "导出合订本") {
                        onQuickPrompt("请把当前小说所有已完成漫画章节按顺序导出为合订本 PDF 与 CBZ")
                    }
                }
            } else {
                WarmPaperSandChip(label = "试画样章") {
                    onQuickPrompt("帮我创作一章赛博修仙雨夜对决短篇漫画，先建角色设定图给我确认")
                }
                WarmPaperSandChip(label = "古风悬疑") {
                    onQuickPrompt("帮我创作一章唐代长安雨夜探案漫画，先建角色设定图给我确认")
                }
            }
        }

        // 28dp 全圆角纸白悬浮胶囊输入框（对齐 NativeChatActivity composer）
        val hasDraft = text.isNotBlank()
        val showStop = isRunning && (!hasDraft || !inputEnabled)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(28.dp))
                .background(HuangguoColors.SurfaceCard)
                .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(28.dp))
                .padding(horizontal = 6.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            // 左侧 40dp 圆形暖沙 "+" 按钮
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .background(HuangguoColors.SandContainer)
                    .clickable(enabled = inputEnabled && !isRunning, onClick = onOpenPlusMenu),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "+",
                    color = HuangguoColors.TextPrimary,
                    fontSize = 22.sp,
                    fontWeight = FontWeight.Normal
                )
            }

            // 中间透明多行输入框
            Box(
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 4.dp, vertical = 4.dp)
            ) {
                if (text.isEmpty()) {
                    Text(
                        text = "输入需求，或点 + 导入 TXT / EPUB 小说…",
                        color = HuangguoColors.TextMuted,
                        fontSize = 14.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                BasicTextField(
                    value = text,
                    onValueChange = onTextChange,
                    enabled = inputEnabled,
                    maxLines = 4,
                    textStyle = TextStyle(
                        color = HuangguoColors.TextPrimary,
                        fontSize = 14.5.sp,
                        lineHeight = 20.sp
                    ),
                    cursorBrush = SolidColor(HuangguoColors.MangoGold),
                    modifier = Modifier.fillMaxWidth()
                )
            }

            // 右侧 40dp 圆形发送 (↑) / 停止 (■) 按钮
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .background(
                        when {
                            showStop -> HuangguoColors.CrimsonHot
                            hasDraft -> HuangguoColors.MangoGold
                            else -> HuangguoColors.SandContainer
                        }
                    )
                    .clickable(enabled = showStop || (hasDraft && inputEnabled)) {
                        if (showStop) onPauseRun() else onSend()
                    },
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = if (showStop) "■" else "↑",
                    color = if (showStop || hasDraft) Color.White else HuangguoColors.TextMuted,
                    fontSize = if (showStop) 14.sp else 18.sp,
                    fontWeight = FontWeight.Bold
                )
            }
        }
    }
}
