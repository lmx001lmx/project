package com.huangguo.drama.ui.workbench

import com.huangguo.drama.domain.model.CharacterAsset
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

suspend fun resolveTurnaroundImageModel(
    filesDir: File,
    character: CharacterAsset,
    explicitPath: String?
): Any? = withContext(Dispatchers.IO) {
    val explicit = explicitPath?.trim().orEmpty()
    if (explicit.isNotEmpty()) {
        val file = File(explicit)
        if (file.exists() && file.isFile) return@withContext file
    }
    val safeCharId = character.id
        .trim()
        .replace(Regex("[^a-zA-Z0-9_-]"), "_")
        .ifBlank { "character" }
    val localSheet = File(File(filesDir, "character_turnarounds"), "$safeCharId.png")
    if (localSheet.exists() && localSheet.isFile) return@withContext localSheet
    resolveImageModel(character.referenceImageUrl)
}

internal fun resolveImageModel(raw: String): Any? {
    val trimmed = raw.trim()
    if (trimmed.isBlank()) return null
    return if (
        trimmed.startsWith("http://", ignoreCase = true) ||
        trimmed.startsWith("https://", ignoreCase = true) ||
        trimmed.startsWith("content://", ignoreCase = true) ||
        trimmed.startsWith("file://", ignoreCase = true)
    ) {
        trimmed
    } else {
        File(trimmed)
    }
}
