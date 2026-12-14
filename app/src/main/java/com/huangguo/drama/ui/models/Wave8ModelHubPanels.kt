package com.huangguo.drama.ui.models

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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.huangguo.drama.data.DiagnosticBundleResult
import com.huangguo.drama.data.OrphanedStorageCleanupResult
import com.huangguo.drama.data.OrphanedStorageReport
import com.huangguo.drama.data.local.AudioHostConfig
import com.huangguo.drama.data.local.CostGovernanceConfig
import com.huangguo.drama.data.remote.CircuitState
import com.huangguo.drama.data.remote.ProviderHealthStatus
import com.huangguo.drama.ui.theme.HuangguoColors
import java.util.Locale

// ==================== Wave-8 Light Studio Tokens ====================

private val Wave8CardBg = Color(0xFFFFFFFF)
private val Wave8CardBorder = Color(0xFFE2E8F0)
private val Wave8AccentBlue = Color(0xFF2563EB)
private val Wave8CardShape = RoundedCornerShape(16.dp)
private val Wave8ControlShape = RoundedCornerShape(10.dp)

const val MIN_BACKUP_PASSPHRASE_LENGTH = 6

// ==================== Pure Formatting & Validation Helpers ====================

data class PassphraseValidationResult(
    val isValid: Boolean,
    val errorMessage: String? = null
)

/**
 * 校验导出 `.hgcfg` 加密配置时的双口令输入。
 */
fun validatePassphrasePair(
    passphrase: String,
    confirmPassphrase: String,
    minLength: Int = MIN_BACKUP_PASSPHRASE_LENGTH
): PassphraseValidationResult {
    val requiredLength = minLength.coerceAtLeast(1)
    if (passphrase.isBlank()) {
        return PassphraseValidationResult(isValid = false, errorMessage = "请输入加密口令")
    }
    if (passphrase.length < requiredLength) {
        return PassphraseValidationResult(
            isValid = false,
            errorMessage = "口令长度至少需要 $requiredLength 位"
        )
    }
    if (confirmPassphrase.isBlank()) {
        return PassphraseValidationResult(isValid = false, errorMessage = "请再次输入确认口令")
    }
    if (passphrase != confirmPassphrase) {
        return PassphraseValidationResult(isValid = false, errorMessage = "两次输入的口令不一致")
    }
    return PassphraseValidationResult(isValid = true, errorMessage = null)
}

/**
 * 将字节数格式化为人类可读容量文本（B / KB / MB / GB）。
 */
fun formatByteSize(bytes: Long): String {
    if (bytes <= 0L) return "0 B"
    val kb = 1024L
    val mb = kb * 1024L
    val gb = mb * 1024L
    return when {
        bytes < kb -> "$bytes B"
        bytes < mb -> String.format(Locale.US, "%.1f KB", bytes / kb.toDouble())
        bytes < gb -> String.format(Locale.US, "%.2f MB", bytes / mb.toDouble())
        else -> String.format(Locale.US, "%.2f GB", bytes / gb.toDouble())
    }
}

/**
 * 解析预算金额文本输入（CNY）：
 * - 空字符串视为 `0.0`（表示不设上限）
 * - 支持常见货币符号与千分位逗号（如 `¥1,200.50`）
 * - 非法数字、负数、NaN 或无穷大返回 `null`
 */
fun parseBudgetInput(raw: String): Double? {
    if (raw.isBlank()) return 0.0
    if (raw.length > 512) return null
    val number = budgetPattern.matchEntire(raw.trim())?.groupValues?.get(1)?.replace(",", "") ?: return null
    val parsed = number.toDoubleOrNull()?.takeIf { it.isFinite() } ?: return null
    // Reject rounding, including a positive amount underflowing to the unlimited sentinel.
    return parsed.takeIf { java.math.BigDecimal.valueOf(it).compareTo(number.toBigDecimal()) == 0 }
}

private val budgetPattern = Regex("""(?:[¥￥]|CNY)?\s*((?:[0-9]+|[1-9][0-9]{0,2}(?:,[0-9]{3})+)(?:\.[0-9]+)?)""", RegexOption.IGNORE_CASE)

/**
 * 将剩余熔断冷却毫秒数格式化为中文倒计时文本。
 */
fun formatCooldownDuration(remainingMs: Long): String {
    if (remainingMs <= 0L) return "0秒"
    val totalSeconds = (remainingMs + 999L) / 1000L
    val minutes = totalSeconds / 60L
    val seconds = totalSeconds % 60L
    return when {
        minutes <= 0L -> "${seconds}秒"
        seconds == 0L -> "${minutes}分"
        else -> "${minutes}分${seconds}秒"
    }
}

internal fun formatBudgetInputValue(amountCny: Double): String {
    if (!amountCny.isFinite() || amountCny <= 0.0) return ""
    return java.math.BigDecimal.valueOf(amountCny).stripTrailingZeros().toPlainString()
}

// ==================== UI State Models ====================

data class Wave8EncryptedBackupUiState(
    val isExporting: Boolean = false,
    val isImporting: Boolean = false,
    val statusMessage: String? = null,
    val isError: Boolean = false,
    val lastExportFileName: String? = null
)

data class Wave8StorageAndDiagnosticsUiState(
    val isScanningStorage: Boolean = false,
    val isCleaningStorage: Boolean = false,
    val storageReport: OrphanedStorageReport? = null,
    val lastCleanupResult: OrphanedStorageCleanupResult? = null,
    val isExportingDiagnostics: Boolean = false,
    val lastDiagnosticResult: DiagnosticBundleResult? = null,
    val statusMessage: String? = null,
    val isError: Boolean = false
)

// ==================== Panel 1: Encrypted .hgcfg Backup ====================

@Composable
fun Wave8EncryptedBackupCard(
    onExportEncryptedConfig: (CharArray) -> Unit,
    onImportEncryptedConfig: (CharArray) -> Unit,
    modifier: Modifier = Modifier,
    state: Wave8EncryptedBackupUiState = Wave8EncryptedBackupUiState()
) {
    var modeTab by remember { mutableIntStateOf(0) } // 0 = 导出, 1 = 导入
    var exportPassphrase by remember { mutableStateOf("") }
    var confirmPassphrase by remember { mutableStateOf("") }
    var importPassphrase by remember { mutableStateOf("") }
    var revealPassphrase by remember { mutableStateOf(false) }
    var localError by remember { mutableStateOf<String?>(null) }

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
                    text = "口令加密备份工作台模型、密钥、默认路由、预算及后台策略，以及 Agent 模型库、六槽绑定、独立密钥与审批策略。恢复将替换对应配置；旧备份不含 Agent 配置。不含项目数据及项目专属路由。",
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
                    modeTab = 0
                    localError = null
                },
                modifier = Modifier.weight(1f)
            )
            Wave8ModePill(
                label = "导入恢复",
                selected = modeTab == 1,
                onClick = {
                    modeTab = 1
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
                        onExportEncryptedConfig(exportPassphrase.toCharArray())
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
                        onImportEncryptedConfig(importPassphrase.toCharArray())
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
    }
}

// ==================== Panel 2: Audio Host Config ====================

@Composable
fun Wave8AudioHostConfigCard(
    config: AudioHostConfig,
    onSaveAudioHostConfig: (AudioHostConfig) -> Unit,
    modifier: Modifier = Modifier,
    statusMessage: String? = null
) {
    var enabled by remember(config) { mutableStateOf(config.enabled) }
    var uploadUrl by remember(config) { mutableStateOf(config.uploadUrl) }
    val credential = remember(config) { ConnectionCredential(config.uploadUrl, config.apiKey) }
    var authHeaderName by remember(config) { mutableStateOf(config.authHeaderName) }
    var authValuePrefix by remember(config) { mutableStateOf(config.authValuePrefix) }
    var formFieldName by remember(config) { mutableStateOf(config.formFieldName) }
    var responseUrlJsonPath by remember(config) { mutableStateOf(config.responseUrlJsonPath) }
    var publicUrlOverride by remember(config) { mutableStateOf(config.publicUrlOverride) }
    var showAdvanced by remember { mutableStateOf(false) }
    var revealKey by remember { mutableStateOf(false) }
    var validationError by remember { mutableStateOf<String?>(null) }

    val isReady = enabled && uploadUrl.isNotBlank()

    Wave8StudioCard(modifier = modifier) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = "公网音频托管 (LipSync)",
                        color = HuangguoColors.TextPrimary,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Wave8Badge(
                        text = if (isReady) "已就绪" else if (enabled) "待配置" else "未启用",
                        background = if (isReady) HuangguoColors.SuccessSoftBg else HuangguoColors.SurfaceElevated,
                        contentColor = if (isReady) HuangguoColors.EmeraldDone else HuangguoColors.TextMuted
                    )
                }
                Text(
                    text = "上传本地配音 WAV/MP3 获取公网直链，供云端对口型引擎拉取",
                    color = HuangguoColors.TextMuted,
                    fontSize = 11.5.sp
                )
            }
            Switch(
                checked = enabled,
                onCheckedChange = {
                    enabled = it
                    validationError = null
                },
                colors = SwitchDefaults.colors(
                    checkedThumbColor = Color.White,
                    checkedTrackColor = Wave8AccentBlue
                )
            )
        }

        OutlinedTextField(
            value = uploadUrl,
            onValueChange = {
                credential.moveTo(it)
                uploadUrl = it
                validationError = null
            },
            label = { Text("上传接口 URL") },
            placeholder = { Text("https://upload.example.com/v1/audio") },
            singleLine = true,
            colors = wave8FieldColors(),
            modifier = Modifier.fillMaxWidth()
        )

        OutlinedTextField(
            value = credential.forConnection(uploadUrl),
            onValueChange = { credential.edit(uploadUrl, it) },
            label = { Text("API Key / Token (可选)") },
            singleLine = true,
            visualTransformation = if (revealKey) VisualTransformation.None else PasswordVisualTransformation(),
            trailingIcon = {
                TextButton(onClick = { revealKey = !revealKey }) {
                    Text(
                        text = if (revealKey) "隐藏" else "显示",
                        color = Wave8AccentBlue,
                        fontSize = 11.sp
                    )
                }
            },
            colors = wave8FieldColors(),
            modifier = Modifier.fillMaxWidth()
        )

        OutlinedTextField(
            value = responseUrlJsonPath,
            onValueChange = { responseUrlJsonPath = it },
            label = { Text("响应直链 JSON 路径") },
            placeholder = { Text("data.url") },
            singleLine = true,
            colors = wave8FieldColors(),
            modifier = Modifier.fillMaxWidth()
        )

        Text(
            text = if (showAdvanced) "收起高级鉴权与表单字段 ▲" else "展开高级鉴权与表单字段 ▼",
            color = Wave8AccentBlue,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            modifier = Modifier
                .clip(RoundedCornerShape(6.dp))
                .clickable { showAdvanced = !showAdvanced }
                .padding(vertical = 2.dp)
        )

        if (showAdvanced) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = authHeaderName,
                    onValueChange = { authHeaderName = it },
                    label = { Text("鉴权 Header") },
                    singleLine = true,
                    colors = wave8FieldColors(),
                    modifier = Modifier.weight(1f)
                )
                OutlinedTextField(
                    value = authValuePrefix,
                    onValueChange = { authValuePrefix = it },
                    label = { Text("值前缀") },
                    singleLine = true,
                    colors = wave8FieldColors(),
                    modifier = Modifier.weight(1f)
                )
            }
            OutlinedTextField(
                value = formFieldName,
                onValueChange = { formFieldName = it },
                label = { Text("表单文件字段名") },
                placeholder = { Text("file") },
                singleLine = true,
                colors = wave8FieldColors(),
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedTextField(
                value = publicUrlOverride,
                onValueChange = { publicUrlOverride = it },
                label = { Text("公网域名/直链覆盖 (可选)") },
                placeholder = { Text("https://cdn.example.com/") },
                singleLine = true,
                colors = wave8FieldColors(),
                modifier = Modifier.fillMaxWidth()
            )
        }

        if (!validationError.isNullOrBlank()) {
            Text(
                text = validationError.orEmpty(),
                color = HuangguoColors.ErrorInk,
                fontSize = 11.5.sp
            )
        }

        Button(
            onClick = {
                val trimmedUrl = uploadUrl.trim()
                if (enabled && trimmedUrl.isEmpty()) {
                    validationError = "启用音频托管时请填写上传接口 URL"
                } else {
                    validationError = null
                    onSaveAudioHostConfig(
                        AudioHostConfig(
                            enabled = enabled,
                            uploadUrl = trimmedUrl,
                            apiKey = credential.forConnection(trimmedUrl).trim(),
                            authHeaderName = authHeaderName.trim().ifEmpty { "Authorization" },
                            authValuePrefix = authValuePrefix,
                            formFieldName = formFieldName.trim().ifEmpty { "file" },
                            responseUrlJsonPath = responseUrlJsonPath.trim().ifEmpty { "data.url" },
                            publicUrlOverride = publicUrlOverride.trim()
                        )
                    )
                }
            },
            shape = Wave8ControlShape,
            colors = ButtonDefaults.buttonColors(
                containerColor = Wave8AccentBlue,
                contentColor = Color.White
            ),
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(
                text = "保存音频托管配置",
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold
            )
        }

        if (!statusMessage.isNullOrBlank()) {
            Wave8StatusBanner(message = statusMessage, isError = false)
        }
    }
}

// ==================== Panel 3: Cost Governance & Circuit Breakers ====================

@Composable
fun Wave8CostGovernanceAndBreakerCard(
    costConfig: CostGovernanceConfig,
    providerStatuses: List<ProviderHealthStatus>,
    onSaveCostGovernanceConfig: (CostGovernanceConfig) -> Unit,
    onResetCircuitBreaker: (String) -> Unit,
    modifier: Modifier = Modifier,
    onResetAllCircuitBreakers: (() -> Unit)? = null,
    statusMessage: String? = null
) {
    val safeInitial = remember(costConfig) { costConfig.sanitized() }
    var monthlyInput by remember(safeInitial) {
        mutableStateOf(formatBudgetInputValue(safeInitial.monthlyBudgetCapCny))
    }
    var projectInput by remember(safeInitial) {
        mutableStateOf(formatBudgetInputValue(safeInitial.projectBudgetCapCny))
    }
    var warningPercentInput by remember(safeInitial) {
        mutableStateOf(safeInitial.warningThresholdPercent.toString())
    }
    var hardStopEnabled by remember(safeInitial) {
        mutableStateOf(safeInitial.hardStopEnabled)
    }
    var validationError by remember { mutableStateOf<String?>(null) }

    val parsedMonthly = parseBudgetInput(monthlyInput)
    val hasCap = (parsedMonthly ?: 0.0) > 0 || (parseBudgetInput(projectInput) ?: 0.0) > 0
    val openCount = providerStatuses.count { it.state == CircuitState.OPEN }
    val halfOpenCount = providerStatuses.count { it.state == CircuitState.HALF_OPEN }
    val closedCount = providerStatuses.count { it.state == CircuitState.CLOSED }
    val hasTrippedBreaker = openCount > 0 || halfOpenCount > 0 ||
        providerStatuses.any { it.consecutiveFailures > 0 }

    Wave8StudioCard(modifier = modifier) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "成本治理与熔断保护",
                    color = HuangguoColors.TextPrimary,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "配置月度/项目预算上限、超限硬拦截及供应商熔断状态",
                    color = HuangguoColors.TextMuted,
                    fontSize = 11.5.sp
                )
            }
            Wave8Badge(
                text = if (!hasCap) "未设上限" else if (hardStopEnabled) "硬拦截开启" else "仅预警",
                background = if (hardStopEnabled) HuangguoColors.WarningSoftBg else HuangguoColors.SurfaceElevated,
                contentColor = if (hardStopEnabled) HuangguoColors.WarningInk else HuangguoColors.TextSecondary
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedTextField(
                value = monthlyInput,
                onValueChange = {
                    monthlyInput = it
                    validationError = null
                },
                label = { Text("月度上限 (¥)") },
                placeholder = { Text("0 为不限") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                colors = wave8FieldColors(),
                modifier = Modifier.weight(1f)
            )
            OutlinedTextField(
                value = projectInput,
                onValueChange = {
                    projectInput = it
                    validationError = null
                },
                label = { Text("项目上限 (¥)") },
                placeholder = { Text("0 为不限") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                colors = wave8FieldColors(),
                modifier = Modifier.weight(1f)
            )
        }

        Text("小数用点，逗号仅作三位分组。留空或 0 表示不限额。", color = HuangguoColors.TextMuted, fontSize = 11.sp)
        if (parsedMonthly != null && parsedMonthly > 0.0) {
            val dailyReference = parsedMonthly / 30.0
            Text(
                text = String.format(Locale.US, "按月度上限折算日均参考：约 ¥%.2f / 天", dailyReference),
                color = HuangguoColors.TextSecondary,
                fontSize = 11.sp
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            OutlinedTextField(
                value = warningPercentInput,
                onValueChange = {
                    warningPercentInput = it.filter { ch -> ch.isDigit() }.take(3)
                    validationError = null
                },
                label = { Text("预警阈值 (%)") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                colors = wave8FieldColors(),
                modifier = Modifier.weight(1f)
            )
            listOf(70, 80, 90).forEach { preset ->
                val selected = warningPercentInput.toIntOrNull() == preset
                Text(
                    text = "$preset%",
                    color = if (selected) Color.White else HuangguoColors.TextSecondary,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(if (selected) Wave8AccentBlue else HuangguoColors.SurfaceElevated)
                        .clickable {
                            warningPercentInput = preset.toString()
                            validationError = null
                        }
                        .padding(horizontal = 10.dp, vertical = 8.dp)
                )
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(Wave8ControlShape)
                .background(HuangguoColors.InsetSurface)
                .border(1.dp, Wave8CardBorder, Wave8ControlShape)
                .padding(horizontal = 12.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "超限硬熔断拦截",
                    color = HuangguoColors.TextPrimary,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = "触发月度或项目预算上限时阻止继续发起云端计费任务",
                    color = HuangguoColors.TextMuted,
                    fontSize = 11.sp
                )
            }
            Switch(
                checked = hardStopEnabled,
                onCheckedChange = { hardStopEnabled = it },
                colors = SwitchDefaults.colors(
                    checkedThumbColor = Color.White,
                    checkedTrackColor = Wave8AccentBlue
                )
            )
        }

        if (!validationError.isNullOrBlank()) {
            Text(
                text = validationError.orEmpty(),
                color = HuangguoColors.ErrorInk,
                fontSize = 11.5.sp
            )
        }

        Button(
            onClick = {
                val monthly = parseBudgetInput(monthlyInput)
                val project = parseBudgetInput(projectInput)
                val warningPct = warningPercentInput.trim().toIntOrNull()
                when {
                    monthly == null -> validationError = "月度预算上限格式无效，请输入非负数字"
                    project == null -> validationError = "项目预算上限格式无效，请输入非负数字"
                    hardStopEnabled && !hasCap -> validationError = "开启硬拦截需设置至少一项大于 0 的上限"
                    warningPct == null ||
                        warningPct !in CostGovernanceConfig.MIN_WARNING_THRESHOLD_PERCENT..CostGovernanceConfig.MAX_WARNING_THRESHOLD_PERCENT ->
                        validationError = "预警阈值需在 ${CostGovernanceConfig.MIN_WARNING_THRESHOLD_PERCENT}% ~ ${CostGovernanceConfig.MAX_WARNING_THRESHOLD_PERCENT}% 之间"
                    else -> {
                        validationError = null
                        onSaveCostGovernanceConfig(
                            CostGovernanceConfig(
                                monthlyBudgetCapCny = monthly,
                                projectBudgetCapCny = project,
                                warningThresholdPercent = warningPct,
                                hardStopEnabled = hardStopEnabled
                            ).sanitized()
                        )
                    }
                }
            },
            shape = Wave8ControlShape,
            colors = ButtonDefaults.buttonColors(
                containerColor = Wave8AccentBlue,
                contentColor = Color.White
            ),
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(
                text = "保存成本治理配置",
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold
            )
        }

        HorizontalDivider(color = Wave8CardBorder)

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "供应商熔断器状态",
                    color = HuangguoColors.TextPrimary,
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "健康 $closedCount · 半开 $halfOpenCount · 熔断 $openCount",
                    color = HuangguoColors.TextMuted,
                    fontSize = 11.sp
                )
            }
            if (onResetAllCircuitBreakers != null && hasTrippedBreaker) {
                TextButton(onClick = onResetAllCircuitBreakers) {
                    Text(
                        text = "全部重置",
                        color = Wave8AccentBlue,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        }

        if (providerStatuses.isEmpty()) {
            Text(
                text = "暂无供应商熔断记录，所有引擎当前处于健康可用状态。",
                color = HuangguoColors.TextMuted,
                fontSize = 12.sp
            )
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                providerStatuses.forEach { status ->
                    Wave8CircuitBreakerRow(
                        status = status,
                        onReset = { onResetCircuitBreaker(status.providerId) }
                    )
                }
            }
        }

        if (!statusMessage.isNullOrBlank()) {
            Wave8StatusBanner(message = statusMessage, isError = false)
        }
    }
}

@Composable
private fun Wave8CircuitBreakerRow(
    status: ProviderHealthStatus,
    onReset: () -> Unit
) {
    val (badgeBg, badgeFg) = when (status.state) {
        CircuitState.CLOSED -> HuangguoColors.SuccessSoftBg to HuangguoColors.EmeraldDone
        CircuitState.HALF_OPEN -> HuangguoColors.WarningSoftBg to HuangguoColors.WarningInk
        CircuitState.OPEN -> HuangguoColors.ErrorSoftBg to HuangguoColors.ErrorInk
    }
    val canReset = status.state != CircuitState.CLOSED || status.consecutiveFailures > 0

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(Wave8ControlShape)
            .background(HuangguoColors.InsetSurface)
            .border(1.dp, Wave8CardBorder, Wave8ControlShape)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.weight(1f)
            ) {
                Text(
                    text = status.providerId,
                    color = HuangguoColors.TextPrimary,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Wave8Badge(
                    text = status.state.label,
                    background = badgeBg,
                    contentColor = badgeFg
                )
            }
            if (canReset) {
                Text(
                    text = "重置熔断",
                    color = Wave8AccentBlue,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(HuangguoColors.AccentSoftBg)
                        .border(1.dp, Wave8AccentBlue.copy(alpha = 0.35f), RoundedCornerShape(8.dp))
                        .clickable(onClick = onReset)
                        .padding(horizontal = 10.dp, vertical = 5.dp)
                )
            }
        }

        val detailParts = buildList {
            add("连续失败 ${status.consecutiveFailures} 次")
            if (status.remainingCooldownMs > 0L) {
                add("剩余冷却 ${formatCooldownDuration(status.remainingCooldownMs)}")
            }
        }
        Text(
            text = detailParts.joinToString(" · "),
            color = HuangguoColors.TextSecondary,
            fontSize = 11.sp
        )

        if (status.lastError.isNotBlank()) {
            Text(
                text = "最近异常：${status.lastError}",
                color = HuangguoColors.TextMuted,
                fontSize = 11.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

// ==================== Panel 4: Storage Cleanup & Diagnostics Export ====================

@Composable
fun Wave8StorageAndDiagnosticsCard(
    state: Wave8StorageAndDiagnosticsUiState,
    onScanOrphanedStorage: () -> Unit,
    onCleanupOrphanedStorage: () -> Unit,
    onExportDiagnosticBundle: () -> Unit,
    modifier: Modifier = Modifier
) {
    val storageBusy = state.isScanningStorage || state.isCleaningStorage
    val canCleanup = !storageBusy && (state.storageReport?.reclaimableBytes ?: 0L) > 0L

    Wave8StudioCard(modifier = modifier) {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = "存储巡检与故障诊断",
                color = HuangguoColors.TextPrimary,
                fontSize = 15.sp,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = "清理未引用的孤立媒体/临时缓存，并支持一键导出脱敏诊断 ZIP 包",
                color = HuangguoColors.TextMuted,
                fontSize = 11.5.sp
            )
        }

        // Storage metrics box
        val report = state.storageReport
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(Wave8ControlShape)
                .background(HuangguoColors.InsetSurface)
                .border(1.dp, Wave8CardBorder, Wave8ControlShape)
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            if (report == null) {
                Text(
                    text = "尚未执行孤立存储巡检，点击下方按钮扫描可回收空间。",
                    color = HuangguoColors.TextSecondary,
                    fontSize = 12.sp
                )
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column {
                        Text("可回收空间", color = HuangguoColors.TextMuted, fontSize = 11.sp)
                        Text(
                            text = formatByteSize(report.reclaimableBytes),
                            color = Wave8AccentBlue,
                            fontSize = 17.sp,
                            fontWeight = FontWeight.ExtraBold
                        )
                    }
                    Column(horizontalAlignment = Alignment.End) {
                        Text("待清理文件数", color = HuangguoColors.TextMuted, fontSize = 11.sp)
                        Text(
                            text = "${report.orphanedFileCount} 个",
                            color = HuangguoColors.TextPrimary,
                            fontSize = 17.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
                Text(
                    text = "孤立媒体 ${formatByteSize(report.orphanedTotalBytes)} · 临时文件 ${report.tempFileCount} 个 (${formatByteSize(report.tempTotalBytes)}) · 缓存 ${report.cacheFileCount} 个 (${formatByteSize(report.cacheTotalBytes)})",
                    color = HuangguoColors.TextSecondary,
                    fontSize = 11.sp
                )
            }

            state.lastCleanupResult?.let { cleanup ->
                val failedSuffix = if (cleanup.failedPaths.isNotEmpty()) {
                    "（${cleanup.failedPaths.size} 个跳过）"
                } else {
                    ""
                }
                Text(
                    text = "上次清理：已删除 ${cleanup.deletedFileCount} 个文件，释放 ${formatByteSize(cleanup.freedBytes)}$failedSuffix",
                    color = HuangguoColors.EmeraldDone,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.Medium
                )
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedButton(
                onClick = onScanOrphanedStorage,
                enabled = !storageBusy,
                shape = Wave8ControlShape,
                modifier = Modifier.weight(1f)
            ) {
                Text(
                    text = if (state.isScanningStorage) "扫描中..." else "扫描孤立文件",
                    color = Wave8AccentBlue,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }
            Button(
                onClick = onCleanupOrphanedStorage,
                enabled = canCleanup,
                shape = Wave8ControlShape,
                colors = ButtonDefaults.buttonColors(
                    containerColor = Wave8AccentBlue,
                    contentColor = Color.White
                ),
                modifier = Modifier.weight(1f)
            ) {
                Text(
                    text = if (state.isCleaningStorage) "清理中..." else "一键清理",
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }

        HorizontalDivider(color = Wave8CardBorder)

        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = "一键脱敏诊断包 (.zip)",
                color = HuangguoColors.TextPrimary,
                fontSize = 13.5.sp,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = "包含编解码体检、脱敏配置摘要、滚动崩溃日志与失败任务日志（自动剔除 API Key/Token）",
                color = HuangguoColors.TextMuted,
                fontSize = 11.sp
            )

            Button(
                onClick = onExportDiagnosticBundle,
                enabled = !state.isExportingDiagnostics,
                shape = Wave8ControlShape,
                colors = ButtonDefaults.buttonColors(
                    containerColor = Wave8AccentBlue,
                    contentColor = Color.White
                ),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = if (state.isExportingDiagnostics) "正在打包诊断日志..." else "导出诊断包 (.zip)",
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }

            state.lastDiagnosticResult?.let { diag ->
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(Wave8ControlShape)
                        .background(HuangguoColors.InsetSurface)
                        .border(1.dp, Wave8CardBorder, Wave8ControlShape)
                        .padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    Text(
                        text = "已导出：${diag.zipFile.name} (${formatByteSize(diag.totalBytes)})",
                        color = HuangguoColors.TextPrimary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = "包含 ${diag.includedEntries.size} 个条目 · ${diag.crashLogCount} 份崩溃日志 · ${diag.failedTaskCount} 条失败任务",
                        color = HuangguoColors.TextSecondary,
                        fontSize = 11.sp
                    )
                    Text(
                        text = diag.zipFile.absolutePath,
                        color = HuangguoColors.TextMuted,
                        fontSize = 10.5.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }

        if (!state.statusMessage.isNullOrBlank()) {
            Wave8StatusBanner(
                message = state.statusMessage,
                isError = state.isError
            )
        }
    }
}

// ==================== Shared Private Light Studio Components ====================

@Composable
private fun Wave8StudioCard(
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
private fun Wave8Badge(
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
private fun Wave8ModePill(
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
private fun Wave8StatusBanner(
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
private fun wave8FieldColors() = OutlinedTextFieldDefaults.colors(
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
