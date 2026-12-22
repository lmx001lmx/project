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

/** Project assets are shared across chapters. */
fun ComicBibleState?.sharedAssetStyle(): ComicStylePack? =
    this?.stylePacks?.firstOrNull { it.enabled && it.scope.isBlank() }

/** Keep the purpose with its source until final upload and deduplication. */
enum class ComicReferenceKind { STYLE, CHARACTER, PREVIOUS, SCENE, OTHER }

data class ComicImageBinding(
    val path: String, val purpose: String,
    val kind: ComicReferenceKind = ComicReferenceKind.OTHER,
    val subject: String = ""
) {
    companion object {
        fun style(path: String) = ComicImageBinding(path, "画风参考，仅借鉴线条、明暗、配色和质感，不复制人物与构图", ComicReferenceKind.STYLE)
        fun character(path: String, name: String) = ComicImageBinding(path, "角色「${name.trim()}」的身份参考，保持五官、发型、体型和服装，不与他人混用", ComicReferenceKind.CHARACTER, name.trim())
        fun scene(path: String, name: String) = ComicImageBinding(path, "场景「${name.trim()}」的空间布局与环境参考", ComicReferenceKind.SCENE)
    }
}

/** The target is always first. Prefer one angle per actor and one image per other category. */
fun List<ComicImageBinding>.reviewReferences(target: String): List<ComicImageBinding> = asSequence()
    .filter { it.kind != ComicReferenceKind.OTHER && it.path.isNotBlank() && it.path != target }
    .sortedBy { it.kind.ordinal }
    .distinctBy { it.kind to it.subject }
    .distinctBy { it.path }
    .take(4).toList()

fun List<ComicImageBinding>.numberedInstructions(resolved: List<String>): List<String> {
    require(size == resolved.size) { "参考图与用途数量不匹配" }
    val groups = linkedMapOf<String, MutableSet<String>>()
    forEachIndexed { index, binding ->
        val url = resolved[index].trim()
        require(url.isNotBlank()) { "参考图地址为空" }
        groups.getOrPut(url) { linkedSetOf() }.add(binding.purpose)
    }
    return groups.values.mapIndexed { index, purposes ->
        "第${index + 1}张图用于${purposes.joinToString("，同时用于")}"
    }
}

/** Only the resolved copy is passed to drawing. Never write it back to the project library. */
data class ComicPanelReferences(
    val bible: ComicBibleState?,
    val bindings: List<ComicImageBinding> = emptyList(),
    val instructions: List<String> = emptyList(),
    val customStyleApplied: Boolean = false,
    val styleSnapshot: ComicStyleSnapshot? = null
) {
    val paths: List<String> get() = bindings.map { it.path }.distinct()

    fun annotate(panel: ComicPanel): ComicPanel = panel.copy(
        drawnStyle = styleSnapshot,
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

fun ComicBibleState?.referencesFor(chapter: ComicChapter, panel: ComicPanel): ComicPanelReferences {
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
    val bindings = mutableListOf<ComicImageBinding>()
    val instructions = mutableListOf<String>()
    val style = stylePacks.filter { it.enabled && rank(it.scope) >= 0 }.maxByOrNull { rank(it.scope) }
    style?.let {
        it.images.map(String::trim).filter(String::isNotEmpty).forEach { path ->
            bindings += ComicImageBinding.style(path)
        }
        instructions += "画风锁定：${it.prompt.trim().ifBlank { "遵循所选画风的线条和明暗" }}"
    }
    props.forEach { prop ->
        val name = prop.name.trim()
        if (name.isEmpty()) return@forEach
        val use = if (prop.scope.isNotBlank()) rank(prop.scope) > 0 else
            panel.visualPrompt.contains(name, true) || scene?.propsList?.any { it.trim().equals(name, true) } == true
        if (use) {
            val path = prop.referenceImagePath.trim()
            if (path.isNotEmpty()) bindings += ComicImageBinding(path, "道具「$name」的造型与材质参考")
            instructions += "道具锁定[$name] ${prop.prompt.trim()}"
        }
    }
    if (usePreviousPanel) {
        val previous = chapter.panels.singleOrNull { it.panelIndex == panel.panelIndex - 1 }
        if (previous != null && !previous.needsRedraw && previous.hasReadableImage()) {
            bindings += ComicImageBinding(previous.imagePath.trim(), "上一格衔接，延续光影、色温和背景布局，按当前分镜改变动作和镜头", ComicReferenceKind.PREVIOUS)
        }
    }
    return ComicPanelReferences(copy(characters = resolved), bindings, instructions, style != null,
        style?.let { ComicStyleSnapshot(it.name.trim(), it.prompt.trim()) })
}
