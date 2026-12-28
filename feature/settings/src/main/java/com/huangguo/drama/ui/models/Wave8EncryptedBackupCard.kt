package com.huangguo.drama.ui.models

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.huangguo.drama.ui.theme.HuangguoColors

// ==================== Panel 1: Encrypted .hgcfg Backup ====================

@Composable
fun Wave8EncryptedBackupCard(
    onExportEncryptedConfig: (CharArray) -> Unit,
    onImportEncryptedConfig: (CharArray) -> Unit,
    modifier: Modifier = Modifier,
    state: Wave8EncryptedBackupUiState = Wave8EncryptedBackupUiState(),
    onExportSanitizedConfig: (suspend () -> String)? = null,
    onImportConfigJson: (suspend (String) -> Result<Int>)? = null,
    onNotice: (String) -> Unit = {}
) {
    var modeTab by remember { mutableIntStateOf(0) } // 0 = 导出, 1 = 导入
    var exportPassphrase by remember { mutableStateOf("") }
    var confirmPassphrase by remember { mutableStateOf("") }
    var importPassphrase by remember { mutableStateOf("") }
    var revealPassphrase by remember { mutableStateOf(false) }
    var localError by remember { mutableStateOf<String?>(null) }
    var showEncryptedImportConfirm by remember { mutableStateOf(false) }

    if (showEncryptedImportConfirm) {
        ConfigOverwriteDialog(
            encrypted = true,
            onDismiss = { showEncryptedImportConfirm = false },
            onConfirm = {
                showEncryptedImportConfirm = false
                if (importPassphrase.isBlank()) {
                    localError = "请输入解密口令"
                } else {
                    localError = null
                    val passphrase = importPassphrase.toCharArray()
                    importPassphrase = ""
                    revealPassphrase = false
                    onImportEncryptedConfig(passphrase)
                }
            }
        )
    }

    val isBusy = state.isExporting || state.isImporting
    val visualTransformation = if (revealPassphrase) {
        VisualTransformation.None
    } else {
        PasswordVisualTransformation()
    }

    Wave8StudioCard(modifier = modifier) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "加密配置备份 (.hgcfg)",
                    color = HuangguoColors.TextPrimary,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "使用口令加密备份工作台模型、图床、密钥和默认路由，以及 Agent 模型库、四槽绑定、独立密钥和角色定妆确认设置。恢复会替换备份中包含的配置。旧版备份保留本机 Agent 设置。备份不含项目数据。",
                    color = HuangguoColors.TextMuted,
                    fontSize = 11.5.sp
                )
            }
            Spacer(modifier = Modifier.width(8.dp))
            Wave8Badge(
                text = "PBKDF2 + AES",
                background = HuangguoColors.AccentSoftBg,
                contentColor = Wave8AccentBlue
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Wave8ModePill(
                label = "导出备份",
                selected = modeTab == 0,
                onClick = {
                    if (modeTab != 0) {
                        modeTab = 0
                        importPassphrase = ""
                        revealPassphrase = false
                    }
                    localError = null
                },
                modifier = Modifier.weight(1f)
            )
            Wave8ModePill(
                label = "导入恢复",
                selected = modeTab == 1,
                onClick = {
                    if (modeTab != 1) {
                        modeTab = 1
                        exportPassphrase = ""
                        confirmPassphrase = ""
                        revealPassphrase = false
                    }
                    localError = null
                },
                modifier = Modifier.weight(1f)
            )
        }

        if (modeTab == 0) {
            val validation = validatePassphrasePair(exportPassphrase, confirmPassphrase)
            OutlinedTextField(
                value = exportPassphrase,
                onValueChange = {
                    exportPassphrase = it
                    localError = null
                },
                label = { Text("设置加密口令（至少 $MIN_BACKUP_PASSPHRASE_LENGTH 位）") },
                singleLine = true,
                visualTransformation = visualTransformation,
                trailingIcon = {
                    TextButton(onClick = { revealPassphrase = !revealPassphrase }) {
                        Text(
                            text = if (revealPassphrase) "隐藏" else "显示",
                            color = Wave8AccentBlue,
                            fontSize = 11.sp
                        )
                    }
                },
                colors = wave8FieldColors(),
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedTextField(
                value = confirmPassphrase,
                onValueChange = {
                    confirmPassphrase = it
                    localError = null
                },
                label = { Text("确认加密口令") },
                singleLine = true,
                visualTransformation = visualTransformation,
                colors = wave8FieldColors(),
                modifier = Modifier.fillMaxWidth()
            )

            val inlineHint = localError
                ?: if (exportPassphrase.isNotEmpty() || confirmPassphrase.isNotEmpty()) {
                    validation.errorMessage
                } else {
                    null
                }
            if (!inlineHint.isNullOrBlank()) {
                Text(
                    text = inlineHint,
                    color = HuangguoColors.ErrorInk,
                    fontSize = 11.5.sp
                )
            }

            Button(
                onClick = {
                    val result = validatePassphrasePair(exportPassphrase, confirmPassphrase)
                    if (!result.isValid) {
                        localError = result.errorMessage
                    } else {
                        localError = null
                        val passphrase = exportPassphrase.toCharArray()
                        exportPassphrase = ""
                        confirmPassphrase = ""
                        revealPassphrase = false
                        onExportEncryptedConfig(passphrase)
                    }
                },
                enabled = !isBusy,
                shape = Wave8ControlShape,
                colors = ButtonDefaults.buttonColors(
                    containerColor = Wave8AccentBlue,
                    contentColor = Color.White
                ),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = if (state.isExporting) "正在加密导出..." else "导出加密配置 (.hgcfg)",
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }
        } else {
            OutlinedTextField(
                value = importPassphrase,
                onValueChange = {
                    importPassphrase = it
                    localError = null
                },
                label = { Text("输入 .hgcfg 解密口令") },
                singleLine = true,
                visualTransformation = visualTransformation,
                trailingIcon = {
                    TextButton(onClick = { revealPassphrase = !revealPassphrase }) {
                        Text(
                            text = if (revealPassphrase) "隐藏" else "显示",
                            color = Wave8AccentBlue,
                            fontSize = 11.sp
                        )
                    }
                },
                colors = wave8FieldColors(),
                modifier = Modifier.fillMaxWidth()
            )

            if (!localError.isNullOrBlank()) {
                Text(
                    text = localError.orEmpty(),
                    color = HuangguoColors.ErrorInk,
                    fontSize = 11.5.sp
                )
            }

            Button(
                onClick = {
                    if (importPassphrase.isBlank()) {
                        localError = "请输入解密口令"
                    } else {
                        localError = null
                        showEncryptedImportConfirm = true
                    }
                },
                enabled = !isBusy,
                shape = Wave8ControlShape,
                colors = ButtonDefaults.buttonColors(
                    containerColor = Wave8AccentBlue,
                    contentColor = Color.White
                ),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = if (state.isImporting) "正在解密恢复..." else "选择并导入 .hgcfg",
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }

        if (!state.lastExportFileName.isNullOrBlank()) {
            Text(
                text = "最近导出：${state.lastExportFileName}",
                color = HuangguoColors.TextSecondary,
                fontSize = 11.5.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        if (!state.statusMessage.isNullOrBlank()) {
            Wave8StatusBanner(
                message = state.statusMessage,
                isError = state.isError
            )
        }

        if (onExportSanitizedConfig != null || onImportConfigJson != null) {
            ConfigTransferSection(
                onExportSanitizedConfig = onExportSanitizedConfig,
                onImportConfigJson = onImportConfigJson,
                onNotice = onNotice
            )
        }
    }
}
