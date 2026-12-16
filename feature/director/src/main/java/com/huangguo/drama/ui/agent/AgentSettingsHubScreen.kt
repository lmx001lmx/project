package com.huangguo.drama.ui.agent

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.huangguo.drama.agent.AgentApprovalPolicy
import com.huangguo.drama.agent.AgentModelRegistryState
import com.huangguo.drama.agent.AgentModelSlot
import com.huangguo.drama.ui.theme.HuangguoColors
import java.util.Locale

/**
 * 统一设置总控页（对齐 Lg-android-shelz 的 TaskSettingsActivity + SettingRow 架构）。
 * 以「暖纸书卷」卡片列表聚合模型槽位、审批与预算策略、生成队列、专业工作台及高级诊断入口。
 */
@Composable
fun AgentSettingsHubScreen(
    registryState: AgentModelRegistryState,
    configuredKeyAliases: Set<String>,
    approvalPolicy: AgentApprovalPolicy,
    spentCny: Double,
    projectCount: Int,
    onBack: () -> Unit,
    onOpenModelSettings: () -> Unit,
    onUpdateApprovalPolicy: (AgentApprovalPolicy) -> Unit,
    onOpenSkills: (() -> Unit)? = null,
    enabledSkillCount: Int = 0,
    totalSkillCount: Int = 0,
    onOpenQueue: (() -> Unit)? = null,
    onOpenLegacyStudio: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    var showApprovalDialog by remember { mutableStateOf(false) }

    val modelSummary = remember(registryState, configuredKeyAliases) {
        fun slotLabel(slot: AgentModelSlot): String {
            val profile = registryState.profileFor(slot) ?: return "未配置"
            val ready = profile.credentialsReady(configuredKeyAliases)
            val name = profile.name.ifBlank { profile.modelName }.ifBlank { "未命名" }
            val thinkingTag = if (slot == AgentModelSlot.DIRECTOR && profile.thinkingEnabled && profile.supportsThinkingConfig) {
                " · 思考 ${profile.thinkingEffort.shortLabel}"
            } else {
                ""
            }
            return if (ready) "$name$thinkingTag" else "$name（缺密钥）"
        }
        buildString {
            append("总导演：${slotLabel(AgentModelSlot.DIRECTOR)}\n")
            append("编剧：${slotLabel(AgentModelSlot.SCRIPT)} · 绘图：${slotLabel(AgentModelSlot.IMAGE)}\n")
            append("质检：${slotLabel(AgentModelSlot.VISION)}")
        }
    }

    val approvalSummary = remember(approvalPolicy, spentCny) {
        val modeLabel = when {
            !approvalPolicy.pauseAfterCharacterPortraits &&
                !approvalPolicy.pauseOnBudgetLimit &&
                !approvalPolicy.pauseAfterChapterStoryboard -> "自动执行（硬限额仍生效）"
            !approvalPolicy.pauseAfterCharacterPortraits &&
                !approvalPolicy.pauseAfterChapterStoryboard -> "仅预算审批"
            else -> "关键节点手动审批"
        }
        val capLabel = approvalPolicy.budgetApprovalLabel()
        val spentLabel = if (spentCny.isFinite() && spentCny > 0.0) " · 本会话已用 ¥${String.format(Locale.US, "%.2f", spentCny)}" else ""
        "$modeLabel · $capLabel$spentLabel"
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = HuangguoColors.ObsidianBg,
        topBar = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(HuangguoColors.ObsidianBg)
                    .statusBarsPadding()
                    .padding(horizontal = 16.dp, vertical = 10.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(HuangguoColors.SandContainer)
                        .clickable(onClick = onBack)
                        .padding(horizontal = 12.dp, vertical = 7.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                        contentDescription = "返回",
                        tint = HuangguoColors.TextPrimary,
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        text = "返回",
                        color = HuangguoColors.TextPrimary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
                Spacer(modifier = Modifier.height(14.dp))
                Text(
                    text = "设置",
                    color = HuangguoColors.TextPrimary,
                    fontSize = 24.sp,
                    fontWeight = FontWeight.Bold
                )
            }
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            WarmPaperSettingRow(
                title = "模型与密钥",
                subtitle = "总导演负责拆解与调度，绘图负责定妆与分镜图，视频负责出片，配音负责旁白对白；可分槽位独立配置。",
                value = modelSummary,
                onClick = onOpenModelSettings
            )

            if (onOpenSkills != null) {
                WarmPaperSettingRow(
                    title = "Agent 技能（Skills）",
                    subtitle = "自定义可复用导演与质检工作流指令，总脑 Agent 按需加载并调度生图/生视频/检查工具。",
                    value = if (totalSkillCount > 0) "已启用 $enabledSkillCount / $totalSkillCount 个技能 · 管理技能" else "管理技能",
                    onClick = onOpenSkills
                )
            }

            WarmPaperSettingRow(
                title = "审批与预算策略",
                subtitle = "控制定妆照、分集开拍与项目累计预算阈值（注：「费用管控」中的项目/月度硬熔断始终独立生效）。",
                value = approvalSummary,
                onClick = { showApprovalDialog = true }
            )

            if (onOpenQueue != null) {
                WarmPaperSettingRow(
                    title = "生成队列与并发监控",
                    subtitle = "查看后台批量生成进度、并发任务状态、断点续跑与失败重试。",
                    value = "查看队列",
                    onClick = onOpenQueue
                )
            }

            if (onOpenLegacyStudio != null) {
                WarmPaperSettingRow(
                    title = "专业精细工作台",
                    subtitle = "进入多轨时间轴、逐镜重绘、角色圣经、音画合成与 FCPXML / 剪映专业导出。",
                    value = if (projectCount > 0) "共 $projectCount 部作品 · 进入工作台" else "进入工作台",
                    onClick = onOpenLegacyStudio
                )
            }

            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = "导入小说、说清要求，需要决定时在对话卡片上作答。",
                color = HuangguoColors.TextMuted,
                fontSize = 13.sp,
                lineHeight = 19.sp,
                modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp)
            )
            Spacer(modifier = Modifier.height(16.dp))
        }
    }

    if (showApprovalDialog) {
        ApprovalQuickSelectDialog(
            currentPolicy = approvalPolicy,
            onDismiss = { showApprovalDialog = false },
            onSelect = { updated ->
                onUpdateApprovalPolicy(updated)
                showApprovalDialog = false
            }
        )
    }
}
