package com.huangguo.drama.ui.agent

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.huangguo.drama.ui.theme.HuangguoColors

/**
 * 纯 UI 层技能展示数据模型，解耦底层持久化存储。
 */
data class AgentSkillUiItem(
    val name: String,
    val title: String,
    val description: String,
    val body: String,
    val enabled: Boolean,
    val builtIn: Boolean
)

internal val SKILL_NAME_REGEX = Regex("^[a-zA-Z0-9][a-zA-Z0-9._-]{0,63}$")

/**
 * 方案 C「暖纸书卷」Agent 技能管理页（对齐 Lg-android-shelz 的 SkillsActivity）。
 *
 * - 分层展示「内置核心技能」与「用户自定义技能」；
 * - 内置技能支持启停、微调与恢复默认，防止误删；
 * - 自定义技能支持自由新建、编辑与删除。
 */
@Composable
fun AgentSkillsScreen(
    skills: List<AgentSkillUiItem>,
    onBack: () -> Unit,
    onSaveSkill: suspend (AgentSkillUiItem) -> Result<Unit>,
    onToggleEnabled: (name: String, enabled: Boolean) -> Unit,
    onDeleteSkill: (name: String) -> Unit,
    onResetBuiltIn: (name: String) -> Unit,
    onResetAllBuiltIns: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val builtInSkills = remember(skills) { skills.filter { it.builtIn } }
    val customSkills = remember(skills) { skills.filter { !it.builtIn } }

    var showCreateDialog by rememberSaveable { mutableStateOf(false) }
    var editingSkill by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingDeleteSkill by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingResetSkill by rememberSaveable { mutableStateOf<String?>(null) }
    var showResetAllConfirm by rememberSaveable { mutableStateOf(false) }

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
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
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

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .background(HuangguoColors.MangoGold)
                            .clickable { showCreateDialog = true }
                            .padding(horizontal = 14.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Add,
                            contentDescription = "新建技能",
                            tint = Color.White,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = "新建",
                            color = Color.White,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }

                Spacer(modifier = Modifier.height(14.dp))
                Text(
                    text = "Agent 技能（Skills）",
                    color = HuangguoColors.TextPrimary,
                    fontSize = 23.sp,
                    fontWeight = FontWeight.Bold
                )
            }
        }
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .navigationBarsPadding(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            item(key = "skills_intro_note") {
                Text(
                    text = "启用后的技能会自动进入导演技能索引；当任务匹配时，导演会按需加载完整 Markdown 步骤执行。",
                    color = HuangguoColors.TextMuted,
                    fontSize = 13.sp,
                    lineHeight = 19.sp,
                    modifier = Modifier.padding(horizontal = 2.dp, vertical = 2.dp)
                )
            }

            item(key = "header_builtin") {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 6.dp, bottom = 2.dp, start = 2.dp, end = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "内置核心技能（${builtInSkills.size}）",
                        color = HuangguoColors.TextPrimary,
                        fontSize = 14.5.sp,
                        fontWeight = FontWeight.Bold
                    )
                    if (onResetAllBuiltIns != null && builtInSkills.isNotEmpty()) {
                        Text(
                            text = "恢复内置默认",
                            color = HuangguoColors.MangoGold,
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .clickable { showResetAllConfirm = true }
                                .padding(horizontal = 6.dp, vertical = 3.dp)
                        )
                    }
                }
            }

            if (builtInSkills.isEmpty()) {
                item(key = "empty_builtin") {
                    SkillEmptyHintCard(text = "当前暂无内置技能。")
                }
            } else {
                items(items = builtInSkills, key = { "builtin_${it.name}" }) { skill ->
                    AgentSkillCard(
                        skill = skill,
                        onToggleEnabled = { checked -> onToggleEnabled(skill.name, checked) },
                        onEdit = { editingSkill = skill.name },
                        onResetBuiltIn = { pendingResetSkill = skill.name },
                        onDelete = null
                    )
                }
            }

            item(key = "header_custom") {
                Text(
                    text = "用户自定义技能（${customSkills.size}）",
                    color = HuangguoColors.TextPrimary,
                    fontSize = 14.5.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(top = 10.dp, bottom = 2.dp, start = 2.dp)
                )
            }

            if (customSkills.isEmpty()) {
                item(key = "empty_custom") {
                    SkillEmptyHintCard(text = "暂无自定义技能，点右上角「+ 新建」创建专属导演工作流。")
                }
            } else {
                items(items = customSkills, key = { "custom_${it.name}" }) { skill ->
                    AgentSkillCard(
                        skill = skill,
                        onToggleEnabled = { checked -> onToggleEnabled(skill.name, checked) },
                        onEdit = { editingSkill = skill.name },
                        onResetBuiltIn = null,
                        onDelete = { pendingDeleteSkill = skill.name }
                    )
                }
            }

            item(key = "bottom_spacer") {
                Spacer(modifier = Modifier.height(16.dp))
            }
        }
    }

    if (showCreateDialog) {
        AgentSkillEditorDialog(
            initialSkill = null,
            existingNames = skills.map { it.name }.toSet(),
            onDismiss = { showCreateDialog = false },
            onSave = { created ->
                onSaveSkill(created).getOrThrow()
                showCreateDialog = false
            },
            onRequestDelete = null,
            onRequestResetBuiltIn = null
        )
    }

    val activeEdit = skills.firstOrNull { it.name == editingSkill }
    if (activeEdit != null) {
        AgentSkillEditorDialog(
            initialSkill = activeEdit,
            existingNames = skills.map { it.name }.toSet(),
            onDismiss = { editingSkill = null },
            onSave = { updated ->
                onSaveSkill(updated).getOrThrow()
                editingSkill = null
            },
            onRequestDelete = if (!activeEdit.builtIn) {
                {
                    editingSkill = null
                    pendingDeleteSkill = activeEdit.name
                }
            } else {
                null
            },
            onRequestResetBuiltIn = if (activeEdit.builtIn) {
                {
                    editingSkill = null
                    pendingResetSkill = activeEdit.name
                }
            } else {
                null
            }
        )
    }

    val toDelete = skills.firstOrNull { it.name == pendingDeleteSkill }
    if (toDelete != null) {
        val displayTitle = toDelete.title.ifBlank { toDelete.name }
        AlertDialog(
            onDismissRequest = { pendingDeleteSkill = null },
            containerColor = HuangguoColors.SurfaceCard,
            title = {
                Text(
                    text = "删除自定义技能？",
                    color = HuangguoColors.TextPrimary,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Text(
                    text = "将永久删除自定义技能「$displayTitle」（${toDelete.name}），删除后无法恢复。",
                    color = HuangguoColors.TextSecondary,
                    fontSize = 13.5.sp,
                    lineHeight = 20.sp
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onDeleteSkill(toDelete.name)
                        pendingDeleteSkill = null
                    }
                ) {
                    Text("删除", color = HuangguoColors.CrimsonHot, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDeleteSkill = null }) {
                    Text("取消", color = HuangguoColors.TextSecondary)
                }
            }
        )
    }

    val toReset = skills.firstOrNull { it.name == pendingResetSkill }
    if (toReset != null) {
        val displayTitle = toReset.title.ifBlank { toReset.name }
        AlertDialog(
            onDismissRequest = { pendingResetSkill = null },
            containerColor = HuangguoColors.SurfaceCard,
            title = {
                Text(
                    text = "恢复内置技能默认？",
                    color = HuangguoColors.TextPrimary,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Text(
                    text = "将把内置技能「$displayTitle」（${toReset.name}）的标题、简介与正文恢复为默认版本。",
                    color = HuangguoColors.TextSecondary,
                    fontSize = 13.5.sp,
                    lineHeight = 20.sp
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onResetBuiltIn(toReset.name)
                        pendingResetSkill = null
                    }
                ) {
                    Text("恢复默认", color = HuangguoColors.MangoGold, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingResetSkill = null }) {
                    Text("取消", color = HuangguoColors.TextSecondary)
                }
            }
        )
    }

    if (showResetAllConfirm && onResetAllBuiltIns != null) {
        AlertDialog(
            onDismissRequest = { showResetAllConfirm = false },
            containerColor = HuangguoColors.SurfaceCard,
            title = {
                Text(
                    text = "恢复全部内置技能默认？",
                    color = HuangguoColors.TextPrimary,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Text(
                    text = "将把全部内置核心技能恢复为默认内容与开关状态，你的自定义技能会完整保留。",
                    color = HuangguoColors.TextSecondary,
                    fontSize = 13.5.sp,
                    lineHeight = 20.sp
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onResetAllBuiltIns()
                        showResetAllConfirm = false
                    }
                ) {
                    Text("恢复默认", color = HuangguoColors.MangoGold, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showResetAllConfirm = false }) {
                    Text("取消", color = HuangguoColors.TextSecondary)
                }
            }
        )
    }
}

@Composable
private fun SkillEmptyHintCard(text: String) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(HuangguoColors.InsetSurface)
            .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(16.dp))
            .padding(horizontal = 16.dp, vertical = 14.dp)
    ) {
        Text(
            text = text,
            color = HuangguoColors.TextMuted,
            fontSize = 13.sp,
            lineHeight = 19.sp
        )
    }
}
