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
