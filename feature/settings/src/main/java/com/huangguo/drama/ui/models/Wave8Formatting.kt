package com.huangguo.drama.ui.models

import java.util.Locale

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

fun formatBudgetInputValue(amountCny: Double): String {
    if (!amountCny.isFinite() || amountCny <= 0.0) return ""
    return java.math.BigDecimal.valueOf(amountCny).stripTrailingZeros().toPlainString()
}
