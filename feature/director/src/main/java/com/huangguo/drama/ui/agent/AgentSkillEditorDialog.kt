package com.huangguo.drama.ui.agent

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import kotlinx.coroutines.launch
import kotlinx.coroutines.CancellationException
import androidx.compose.runtime.rememberCoroutineScope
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
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.huangguo.drama.ui.theme.HuangguoColors

@Composable
internal fun AgentSkillEditorDialog(
    initialSkill: AgentSkillUiItem?,
    existingNames: Set<String>,
    onDismiss: () -> Unit,
    onSave: suspend (AgentSkillUiItem) -> Unit,
    onRequestDelete: (() -> Unit)?,
    onRequestResetBuiltIn: (() -> Unit)?
) {
    val scope = rememberCoroutineScope()
    var isSaving by remember { mutableStateOf(false) }
    var saveError by remember { mutableStateOf<String?>(null) }
    val isEditing = initialSkill != null
    val isBuiltIn = initialSkill?.builtIn == true

    var nameInput by rememberSaveable(initialSkill?.name) { mutableStateOf(initialSkill?.name.orEmpty()) }
    var titleInput by rememberSaveable(initialSkill?.name) { mutableStateOf(initialSkill?.title.orEmpty()) }
    var descriptionInput by rememberSaveable(initialSkill?.name) { mutableStateOf(initialSkill?.description.orEmpty()) }
    var bodyInput by rememberSaveable(initialSkill?.name) { mutableStateOf(initialSkill?.body.orEmpty()) }
    var enabledInput by rememberSaveable(initialSkill?.name) { mutableStateOf(initialSkill?.enabled ?: true) }
    var attemptedSave by rememberSaveable(initialSkill?.name) { mutableStateOf(false) }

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
        onDismissRequest = { if (!isSaving) onDismiss() },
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
                        onClick = { if (!isSaving) onDismiss() },
                            enabled = !isSaving,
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
                        enabled = !isEditing && !isSaving,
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
                        enabled = !isSaving,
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
                        enabled = !isSaving,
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
                        enabled = !isSaving,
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
                            enabled = !isSaving,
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

                saveError?.let { Text(it, color = HuangguoColors.ErrorInk) }
                Spacer(modifier = Modifier.height(14.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (onRequestDelete != null) {
                            TextButton(enabled = !isSaving, onClick = onRequestDelete) {
                                Text("删除", color = HuangguoColors.CrimsonHot, fontWeight = FontWeight.SemiBold)
                            }
                        }
                        if (onRequestResetBuiltIn != null) {
                            TextButton(enabled = !isSaving, onClick = onRequestResetBuiltIn) {
                                Text("恢复默认", color = HuangguoColors.TextSecondary, fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = { if (!isSaving) onDismiss() },
                            enabled = !isSaving,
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
                                isSaving = true
                                saveError = null
                                scope.launch {
                                    try {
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
                                    } catch (cancelled: CancellationException) {
                                        throw cancelled
                                    } catch (_: Exception) {
                                        saveError = "保存失败，正文已保留，请重试。"
                                    } finally {
                                        isSaving = false
                                    }
                                }
                            },
                            enabled = !isSaving,
                            shape = RoundedCornerShape(999.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = HuangguoColors.MangoGold,
                                contentColor = Color.White,
                                disabledContainerColor = HuangguoColors.SandHigh,
                                disabledContentColor = HuangguoColors.TextMuted
                            )
                        ) {
                            Text(if (isSaving) "保存中…" else "保存", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }
        }
    }
}
