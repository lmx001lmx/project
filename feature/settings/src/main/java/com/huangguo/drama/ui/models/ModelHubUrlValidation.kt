package com.huangguo.drama.ui.models

fun isValidHttpUrl(url: String): Boolean {
    val trimmed = url.trim()
    if (!trimmed.startsWith("http://", ignoreCase = true) && !trimmed.startsWith("https://", ignoreCase = true)) {
        return false
    }
    val afterScheme = trimmed.substringAfter("://")
    return afterScheme.isNotBlank() && !afterScheme.startsWith("/") && !afterScheme.contains(" ")
}
