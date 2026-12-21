package com.huangguo.drama.comic

import kotlinx.serialization.Serializable

@Serializable
data class ComicProp(
    val name: String,
    val prompt: String = "",
    val referenceImagePath: String = "",
    val scope: String = ""
)

@Serializable
data class ComicStylePack(
    val name: String,
    val prompt: String = "",
    val images: List<String> = emptyList(),
    val scope: String = "",
    val enabled: Boolean = true
) {
    init { require(images.size <= 3) { "每个画风包最多绑定 3 张参考图" } }
}

/** 1-based source chapters, optionally followed by a 1-based panel range, e.g. 1-3,5:2-4. */
private data class VisualRange(val chapters: IntRange, val panels: IntRange?)

private fun String.visualRanges(): List<VisualRange> {
    if (isBlank()) return emptyList()
    fun range(raw: String): IntRange {
        val parts = raw.trim().split('-', limit = 2)
        val first = parts.first().trim().toIntOrNull() ?: 0
        val last = parts.last().trim().toIntOrNull() ?: 0
        require(first > 0 && first <= last) { "范围请用正整数，起点不能大于终点" }
        return first..last
    }
    return split(',', '，').map { item ->
        val parts = item.split(':', '：', limit = 2)
        VisualRange(range(parts.first()), parts.getOrNull(1)?.let(::range))
    }
}

fun validVisualScope(scope: String): Boolean = try {
    scope.visualRanges()
    true
} catch (_: IllegalArgumentException) { false }

fun ComicBibleState.validateVisualSettings() {
    characters.forEach { entry -> entry.outfits.forEach { it.scope.visualRanges() } }
    props.forEach { it.scope.visualRanges() }
    stylePacks.forEach {
        it.scope.visualRanges()
        require(!it.enabled || it.images.any(String::isNotBlank) || it.prompt.isNotBlank()) {
            "请为「${it.name}」添加画风提示词或参考图，或关闭该画风包"
        }
    }
}

/** Only the resolved copy is passed to drawing. Never write it back to the project library. */
data class ComicPanelReferences(
    val bible: ComicBibleState?,
    val paths: List<String> = emptyList(),
    val instructions: List<String> = emptyList(),
    val customStyleApplied: Boolean = false
) {
    fun annotate(panel: ComicPanel): ComicPanel = if (instructions.isEmpty()) panel else panel.copy(
        customStyleApplied = customStyleApplied,
        visualPrompt = (instructions + panel.visualPrompt).joinToString(". ")
    )
}

// Panel rules outrank chapter rules. For equal specificity the first listed preset wins.
private fun String.visualRank(chapterNo: Int, panelNo: Int): Int = visualRanges().maxOfOrNull {
        when {
            chapterNo !in it.chapters -> -1
            it.panels == null -> 1
            panelNo in it.panels -> 2
            else -> -1
        }
    } ?: 0
fun ComicCharacterBibleEntry.outfitAt(chapterNo: Int, panelNo: Int): ComicCharacterOutfit? {
    if (!locked) return null
    return outfits.filter { it.scope.visualRank(chapterNo, panelNo) > 0 }
        .maxByOrNull { it.scope.visualRank(chapterNo, panelNo) } ?: defaultOutfit()
}

fun ComicBibleState?.referencesFor(chapter: ComicChapter, panel: ComicPanel, precedingImages: Int = 0): ComicPanelReferences {
    if (this == null) return ComicPanelReferences(null)
    val chapterNo = chapter.parentChapterNumber ?: chapter.chapterNumber
    val panelNo = panel.panelIndex + 1
    fun rank(scope: String) = scope.visualRank(chapterNo, panelNo)
    val resolved = characters.map { entry ->
        if (!entry.locked || entry.outfits.none { it.scope.isNotBlank() }) return@map entry
        val chosen = entry.outfitAt(chapterNo, panelNo)
        // A seeded portrait often doubles as the default outfit. Don't supply it as a second look.
        val otherLooks = entry.outfits.filter { it != chosen }.map { it.referenceImagePath.trim() }
        fun portrait(path: String) = if (!chosen?.referenceImagePath.isNullOrBlank() && path.trim() in otherLooks) "" else path
        entry.copy(activeOutfitId = chosen?.id.orEmpty(), outfits = listOfNotNull(chosen),
            frontPortraitPath = portrait(entry.frontPortraitPath), sidePortraitPath = portrait(entry.sidePortraitPath),
            backPortraitPath = portrait(entry.backPortraitPath))
    }
    val scene = scenes.firstOrNull { it.locked && it.sceneName.trim().equals(panel.sceneName.trim(), true) }
    val paths = linkedSetOf<String>()
    val instructions = mutableListOf<String>()
    val style = stylePacks.filter { it.enabled && rank(it.scope) >= 0 }.maxByOrNull { rank(it.scope) }
    style?.let {
        paths += it.images.map(String::trim).filter(String::isNotEmpty)
        val indices = paths.indices.joinToString("、") { index -> (index + precedingImages + 1).toString() }
        val imageHint = if (paths.isEmpty()) "" else "第 $indices 张图仅参考笔触、配色和质感，不复制构图与人物。"
        instructions += "画风锁定：$imageHint${it.prompt.trim()}"
    }
    props.forEach { prop ->
        val name = prop.name.trim()
        if (name.isEmpty()) return@forEach
        val use = if (prop.scope.isNotBlank()) rank(prop.scope) > 0 else
            panel.visualPrompt.contains(name, true) || scene?.propsList?.any { it.trim().equals(name, true) } == true
        if (use) {
            val path = prop.referenceImagePath.trim()
            val hint = if (path.isEmpty()) "" else {
                paths += path
                "参考第 ${precedingImages + paths.indexOf(path) + 1} 张图，"
            }
            instructions += "道具锁定[$name] $hint${prop.prompt.trim()}"
        }
    }
    if (usePreviousPanel) {
        val previous = chapter.panels.singleOrNull { it.panelIndex == panel.panelIndex - 1 }
        if (previous != null && !previous.needsRedraw && previous.hasReadableImage() && paths.add(previous.imagePath)) {
            instructions += "第 ${precedingImages + paths.size} 张参考图为上一格，延续光影、色温和背景布局，按当前分镜改变动作和镜头"
        }
    }
    return ComicPanelReferences(copy(characters = resolved), paths.toList(), instructions, style != null)
}
