package com.huangguo.drama.ui.workbench

import com.huangguo.drama.data.ChapterCutRequired
import com.huangguo.drama.domain.model.Episode

internal fun buildNarratorPreviewSample(episode: Episode?, fallbackLogline: String): String =
    episode?.sourceNovelText
        ?.trim()
        ?.split('。', '！', '？', '\n')
        ?.firstOrNull { it.isNotBlank() }
        ?.trim()
        ?.take(60)
        .orEmpty()
        .ifBlank {
            episode?.synopsis?.trim().orEmpty()
                .ifBlank { fallbackLogline.trim() }
                .ifBlank { "夜幕低垂，属于这段故事的序章就此拉开。" }
        }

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
