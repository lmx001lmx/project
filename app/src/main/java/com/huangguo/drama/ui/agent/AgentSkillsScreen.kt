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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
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

private val SKILL_NAME_REGEX = Regex("^[a-zA-Z0-9][a-zA-Z0-9._-]{0,63}$")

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
    onSaveSkill: (AgentSkillUiItem) -> Unit,
    onToggleEnabled: (name: String, enabled: Boolean) -> Unit,
    onDeleteSkill: (name: String) -> Unit,
    onResetBuiltIn: (name: String) -> Unit,
    onResetAllBuiltIns: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val builtInSkills = remember(skills) { skills.filter { it.builtIn } }
    val customSkills = remember(skills) { skills.filter { !it.builtIn } }

    var showCreateDialog by remember { mutableStateOf(false) }
    var editingSkill by remember { mutableStateOf<AgentSkillUiItem?>(null) }
    var pendingDeleteSkill by remember { mutableStateOf<AgentSkillUiItem?>(null) }
    var pendingResetSkill by remember { mutableStateOf<AgentSkillUiItem?>(null) }
    var showResetAllConfirm by remember { mutableStateOf(false) }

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
                        onEdit = { editingSkill = skill },
                        onResetBuiltIn = { pendingResetSkill = skill },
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
                        onEdit = { editingSkill = skill },
                        onResetBuiltIn = null,
                        onDelete = { pendingDeleteSkill = skill }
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
                onSaveSkill(created)
                showCreateDialog = false
            },
            onRequestDelete = null,
            onRequestResetBuiltIn = null
        )
    }

    val activeEdit = editingSkill
    if (activeEdit != null) {
        AgentSkillEditorDialog(
            initialSkill = activeEdit,
            existingNames = skills.map { it.name }.toSet(),
            onDismiss = { editingSkill = null },
            onSave = { updated ->
                onSaveSkill(updated)
                editingSkill = null
            },
            onRequestDelete = if (!activeEdit.builtIn) {
                {
                    editingSkill = null
                    pendingDeleteSkill = activeEdit
                }
            } else {
                null
            },
            onRequestResetBuiltIn = if (activeEdit.builtIn) {
                {
                    editingSkill = null
                    pendingResetSkill = activeEdit
                }
            } else {
                null
            }
        )
    }

    val toDelete = pendingDeleteSkill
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

    val toReset = pendingResetSkill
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

@Composable
private fun AgentSkillCard(
    skill: AgentSkillUiItem,
    onToggleEnabled: (Boolean) -> Unit,
    onEdit: () -> Unit,
    onResetBuiltIn: (() -> Unit)?,
    onDelete: (() -> Unit)?
) {
    val displayTitle = skill.title.ifBlank { skill.name }
    val bodyPreview = remember(skill.body) {
        val trimmed = skill.body.trim().replace("\r\n", "\n")
        if (trimmed.length > 140) "${trimmed.take(140)}…" else trimmed
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(HuangguoColors.SurfaceCard)
            .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(16.dp))
            .clickable(onClick = onEdit)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                Text(
                    text = displayTitle,
                    color = HuangguoColors.TextPrimary,
                    fontSize = 15.5.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = skill.name,
                        color = HuangguoColors.TextSecondary,
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .background(HuangguoColors.SandContainer)
                            .padding(horizontal = 8.dp, vertical = 2.dp)
                    )
                    if (skill.builtIn) {
                        Text(
                            text = "内置",
                            color = HuangguoColors.MangoGold,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier
                                .clip(RoundedCornerShape(999.dp))
                                .background(HuangguoColors.AccentSoftBg)
                                .padding(horizontal = 8.dp, vertical = 2.dp)
                        )
                    } else {
                        Text(
                            text = "自定义",
                            color = HuangguoColors.TextMuted,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier
                                .clip(RoundedCornerShape(999.dp))
                                .background(HuangguoColors.InsetSurface)
                                .padding(horizontal = 8.dp, vertical = 2.dp)
                        )
                    }
                }
            }

            Switch(
                checked = skill.enabled,
                onCheckedChange = onToggleEnabled,
                colors = SwitchDefaults.colors(
                    checkedThumbColor = Color.White,
                    checkedTrackColor = HuangguoColors.MangoGold,
                    checkedBorderColor = HuangguoColors.MangoGold,
                    uncheckedThumbColor = HuangguoColors.SurfaceCard,
                    uncheckedTrackColor = HuangguoColors.SandHigh,
                    uncheckedBorderColor = HuangguoColors.BorderSubtle
                )
            )
        }

        if (skill.description.isNotBlank()) {
            Text(
                text = skill.description.trim(),
                color = HuangguoColors.TextSecondary,
                fontSize = 13.sp,
                lineHeight = 18.5.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }

        if (bodyPreview.isNotBlank()) {
            Text(
                text = bodyPreview,
                color = HuangguoColors.TextMuted,
                fontSize = 12.sp,
                lineHeight = 17.sp,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(HuangguoColors.InsetSurface)
                    .padding(horizontal = 10.dp, vertical = 7.dp)
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = if (skill.builtIn) "查看 / 微调" else "编辑",
                color = HuangguoColors.MangoGold,
                fontSize = 12.5.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .clickable(onClick = onEdit)
                    .padding(horizontal = 8.dp, vertical = 4.dp)
            )
            if (onResetBuiltIn != null) {
                Text(
                    text = "恢复默认",
                    color = HuangguoColors.TextMuted,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable(onClick = onResetBuiltIn)
                        .padding(horizontal = 8.dp, vertical = 4.dp)
                )
            }
            if (onDelete != null) {
                Text(
                    text = "删除",
                    color = HuangguoColors.CrimsonHot,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable(onClick = onDelete)
                        .padding(horizontal = 8.dp, vertical = 4.dp)
                )
            }
        }
    }
}

@Composable
private fun AgentSkillEditorDialog(
    initialSkill: AgentSkillUiItem?,
    existingNames: Set<String>,
    onDismiss: () -> Unit,
    onSave: (AgentSkillUiItem) -> Unit,
    onRequestDelete: (() -> Unit)?,
    onRequestResetBuiltIn: (() -> Unit)?
) {
    val isEditing = initialSkill != null
    val isBuiltIn = initialSkill?.builtIn == true

    var nameInput by remember(initialSkill) { mutableStateOf(initialSkill?.name.orEmpty()) }
    var titleInput by remember(initialSkill) { mutableStateOf(initialSkill?.title.orEmpty()) }
    var descriptionInput by remember(initialSkill) { mutableStateOf(initialSkill?.description.orEmpty()) }
    var bodyInput by remember(initialSkill) { mutableStateOf(initialSkill?.body.orEmpty()) }
    var enabledInput by remember(initialSkill) { mutableStateOf(initialSkill?.enabled ?: true) }
    var attemptedSave by remember { mutableStateOf(false) }

    val trimmedName = nameInput.trim()
    val nameValidationError = remember(trimmedName, isEditing, existingNames) {
        when {
            trimmedName.isEmpty() -> "技能标识不能为空"
            !SKILL_NAME_REGEX.matches(trimmedName) -> "仅支持字母/数字开头，包含字母、数字、点、下划线或短横线（1-64位）"
            !isEditing && existingNames.any { it.equals(trimmedName, ignoreCase = true) } -> "已存在同名技能：$trimmedName"
            else -> null
        }
    }
    val bodyValidationError = remember(bodyInput) {
        if (bodyInput.trim().isEmpty()) "Markdown 执行正文不能为空" else null
    }
    val canSave = nameValidationError == null && bodyValidationError == null

    val fieldColors = OutlinedTextFieldDefaults.colors(
        focusedBorderColor = HuangguoColors.MangoGold,
        unfocusedBorderColor = HuangguoColors.BorderSubtle,
        disabledBorderColor = HuangguoColors.BorderSubtle,
        focusedLabelColor = HuangguoColors.MangoGold,
        unfocusedLabelColor = HuangguoColors.TextMuted,
        focusedTextColor = HuangguoColors.TextPrimary,
        unfocusedTextColor = HuangguoColors.TextPrimary,
        disabledTextColor = HuangguoColors.TextMuted,
        focusedContainerColor = HuangguoColors.InsetSurface,
        unfocusedContainerColor = HuangguoColors.InsetSurface,
        disabledContainerColor = HuangguoColors.SandContainer,
        cursorColor = HuangguoColors.MangoGold,
        errorBorderColor = HuangguoColors.ErrorInk,
        errorLabelColor = HuangguoColors.ErrorInk
    )

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .imePadding()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 20.dp),
            contentAlignment = Alignment.Center
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 560.dp)
                    .heightIn(max = 680.dp)
                    .clip(RoundedCornerShape(20.dp))
                    .background(HuangguoColors.SurfaceCard)
                    .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(20.dp))
                    .padding(horizontal = 18.dp, vertical = 16.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = when {
                            initialSkill == null -> "新建自定义技能"
                            isBuiltIn -> "微调内置技能"
                            else -> "编辑自定义技能"
                        },
                        color = HuangguoColors.TextPrimary,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold
                    )
                    IconButton(
                        onClick = onDismiss,
                        modifier = Modifier.size(32.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = "关闭",
                            tint = HuangguoColors.TextMuted,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                Column(
                    modifier = Modifier
                        .weight(1f, fill = false)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    OutlinedTextField(
                        value = nameInput,
                        onValueChange = { if (!isEditing) nameInput = it },
                        enabled = !isEditing,
                        singleLine = true,
                        isError = (attemptedSave || nameInput.isNotEmpty()) && nameValidationError != null,
                        label = {
                            Text(if (isEditing) "技能标识（固定）" else "技能标识 name（唯一）")
                        },
                        placeholder = {
                            Text("例如：storyboard_pacing_check", color = HuangguoColors.TextMuted, fontSize = 13.sp)
                        },
                        supportingText = if ((attemptedSave || nameInput.isNotEmpty()) && nameValidationError != null) {
                            { Text(nameValidationError, color = HuangguoColors.ErrorInk, fontSize = 11.5.sp) }
                        } else {
                            null
                        },
                        textStyle = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 13.5.sp),
                        shape = RoundedCornerShape(12.dp),
                        colors = fieldColors,
                        modifier = Modifier.fillMaxWidth()
                    )

                    OutlinedTextField(
                        value = titleInput,
                        onValueChange = { titleInput = it },
                        singleLine = true,
                        label = { Text("技能标题") },
                        placeholder = {
                            Text("例如：分镜节奏质检", color = HuangguoColors.TextMuted, fontSize = 13.sp)
                        },
                        textStyle = TextStyle(fontSize = 14.sp),
                        shape = RoundedCornerShape(12.dp),
                        colors = fieldColors,
                        modifier = Modifier.fillMaxWidth()
                    )

                    OutlinedTextField(
                        value = descriptionInput,
                        onValueChange = { descriptionInput = it },
                        minLines = 2,
                        maxLines = 3,
                        label = { Text("一句话简介（供导演判断是否调用）") },
                        placeholder = {
                            Text("说明何时应触发本技能以及预期产出", color = HuangguoColors.TextMuted, fontSize = 13.sp)
                        },
                        textStyle = TextStyle(fontSize = 13.5.sp, lineHeight = 19.sp),
                        shape = RoundedCornerShape(12.dp),
                        colors = fieldColors,
                        modifier = Modifier.fillMaxWidth()
                    )

                    OutlinedTextField(
                        value = bodyInput,
                        onValueChange = { bodyInput = it },
                        minLines = 6,
                        maxLines = 14,
                        isError = attemptedSave && bodyValidationError != null,
                        label = { Text("Markdown 执行正文 / 约束指令") },
                        placeholder = {
                            Text("# 执行步骤\n1. 检查镜头切换节奏…", color = HuangguoColors.TextMuted, fontSize = 13.sp)
                        },
                        supportingText = if (attemptedSave && bodyValidationError != null) {
                            { Text(bodyValidationError, color = HuangguoColors.ErrorInk, fontSize = 11.5.sp) }
                        } else {
                            null
                        },
                        textStyle = TextStyle(
                            fontFamily = FontFamily.Monospace,
                            fontSize = 12.5.sp,
                            lineHeight = 18.sp
                        ),
                        shape = RoundedCornerShape(12.dp),
                        colors = fieldColors,
                        modifier = Modifier.fillMaxWidth()
                    )

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(HuangguoColors.InsetSurface)
                            .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(12.dp))
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "启用该技能",
                                color = HuangguoColors.TextPrimary,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = "关闭后不会进入导演技能索引",
                                color = HuangguoColors.TextMuted,
                                fontSize = 12.sp
                            )
                        }
                        Switch(
                            checked = enabledInput,
                            onCheckedChange = { enabledInput = it },
                            colors = SwitchDefaults.colors(
                                checkedThumbColor = Color.White,
                                checkedTrackColor = HuangguoColors.MangoGold,
                                checkedBorderColor = HuangguoColors.MangoGold,
                                uncheckedThumbColor = HuangguoColors.SurfaceCard,
                                uncheckedTrackColor = HuangguoColors.SandHigh,
                                uncheckedBorderColor = HuangguoColors.BorderSubtle
                            )
                        )
                    }
                }

                Spacer(modifier = Modifier.height(14.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (onRequestDelete != null) {
                            TextButton(onClick = onRequestDelete) {
                                Text("删除", color = HuangguoColors.CrimsonHot, fontWeight = FontWeight.SemiBold)
                            }
                        }
                        if (onRequestResetBuiltIn != null) {
                            TextButton(onClick = onRequestResetBuiltIn) {
                                Text("恢复默认", color = HuangguoColors.TextSecondary, fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = onDismiss,
                            shape = RoundedCornerShape(999.dp),
                            border = androidx.compose.foundation.BorderStroke(1.dp, HuangguoColors.BorderSubtle),
                            colors = ButtonDefaults.outlinedButtonColors(
                                contentColor = HuangguoColors.TextSecondary
                            )
                        ) {
                            Text("取消", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                        }

                        Button(
                            onClick = {
                                attemptedSave = true
                                if (!canSave) return@Button
                                val finalTitle = titleInput.trim().ifBlank { trimmedName }
                                onSave(
                                    AgentSkillUiItem(
                                        name = trimmedName,
                                        title = finalTitle,
                                        description = descriptionInput.trim(),
                                        body = bodyInput.trim(),
                                        enabled = enabledInput,
                                        builtIn = isBuiltIn
                                    )
                                )
                            },
                            enabled = canSave,
                            shape = RoundedCornerShape(999.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = HuangguoColors.MangoGold,
                                contentColor = Color.White,
                                disabledContainerColor = HuangguoColors.SandHigh,
                                disabledContentColor = HuangguoColors.TextMuted
                            )
                        ) {
                            Text("保存", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }
        }
    }
}
