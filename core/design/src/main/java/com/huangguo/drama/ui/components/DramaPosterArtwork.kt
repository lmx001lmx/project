package com.huangguo.drama.ui.components

import android.net.Uri
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

fun resolveValidCoverModel(coverUri: String?): Any? {
    val trimmed = coverUri?.trim().orEmpty()
    if (trimmed.isEmpty()) return null
    return when {
        trimmed.startsWith("/") -> {
            val file = File(trimmed)
            if (file.isFile && file.exists() && file.length() > 0L) file else null
        }

        trimmed.startsWith("file://", ignoreCase = true) -> {
            val path = runCatching { Uri.parse(trimmed).path }.getOrNull()?.takeIf { it.isNotBlank() }
                ?: return null
            val file = File(path)
            if (file.isFile && file.exists() && file.length() > 0L) file else null
        }

        trimmed.startsWith("http://", ignoreCase = true) ||
            trimmed.startsWith("https://", ignoreCase = true) ||
            trimmed.startsWith("content://", ignoreCase = true) ||
            trimmed.startsWith("android.resource://", ignoreCase = true) -> {
            val remainder = trimmed.substringAfter("://", "")
            if (remainder.isNotBlank()) trimmed else null
        }

        else -> null
    }
}

suspend fun resolveValidCoverModelOnIo(coverUri: String?): Any? {
    val trimmed = coverUri?.trim().orEmpty()
    if (trimmed.isEmpty()) return null
    return if (trimmed.startsWith("/") || trimmed.startsWith("file://", ignoreCase = true)) {
        withContext(Dispatchers.IO) { resolveValidCoverModel(trimmed) }
    } else {
        resolveValidCoverModel(trimmed)
    }
}
