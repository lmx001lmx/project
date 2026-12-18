package com.huangguo.drama.ui.workbench

import com.huangguo.drama.data.ChapterCutRequired

internal fun parsePronunciationDraft(raw: String): LinkedHashMap<String, String> {
    val parsedMap = linkedMapOf<String, String>()
    raw.lineSequence().forEach { rawLine ->
        val line = rawLine.trim()
        val sepIdx = line.indexOf('=').takeIf { it >= 0 } ?: line.indexOf('＝')
        if (sepIdx > 0 && sepIdx < line.lastIndex) {
            val key = line.substring(0, sepIdx).trim()
            val value = line.substring(sepIdx + 1).trim()
            if (key.isNotEmpty() && value.isNotEmpty()) {
                parsedMap[key] = value
            }
        }
    }
    return parsedMap
}

internal fun previewCutBoundaryShot(request: ChapterCutRequired, index: Int): String =
    request.shots.getOrNull(index)?.let {
        "#${it.shotIndex} " + it.dialogue.ifBlank { it.narration }.ifBlank { it.visualPrompt }.take(60)
    } ?: "无"
