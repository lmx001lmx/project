package com.huangguo.drama.comic

import com.huangguo.drama.domain.model.CharacterNameMatcher
import kotlinx.serialization.Serializable

private val PREVIOUS_REF_BREAKER_REGEX = Regex(
    """换装|换衣|脱衣|脱下|褪去|浴袍|睡衣|礼服|次日|第二天|几天后|数日后|闪回|回忆|梦境|转场|切至|来到|回到"""
)

private val WARDROBE_PROGRESSION_RANK: Map<String, Int> = mapOf(
    "NEAT" to 0,
    "SLIGHTLY_LOOSE" to 1,
    "DISHEVELED_FLUSHED" to 2,
    "HEAVY_TENSION" to 3,
    "OUTERWEAR_REMOVED" to 4,
    "INNERWEAR_HALF_OFF" to 5,
    "FULLY_UNDRESSED_DRAPED" to 6
)

private fun panelBreaksPreviousByWardrobe(previous: ComicPanel, current: ComicPanel): Boolean {
    val curState = current.director?.wardrobeState?.trim()?.uppercase().orEmpty()
    val prevState = previous.director?.wardrobeState?.trim()?.uppercase().orEmpty()
    val curRank = WARDROBE_PROGRESSION_RANK[curState]
    val prevRank = WARDROBE_PROGRESSION_RANK[prevState] ?: 0
    // 仅在褪衣阶数发生跃迁（curRank > prevRank）时断开上一格参考；同阶段连续格保留上一格以锁住床单、光影与湿发连续性。
    if (curRank != null && curRank > prevRank && (curRank >= 2 || prevRank == 0 && curRank >= 4)) {
        return true
    }
    if (curRank != null && prevRank < 4 && curRank >= 4) {
        return true
    }
    val curMap = current.director?.characterWardrobeStates.orEmpty()
    val prevMap = previous.director?.characterWardrobeStates.orEmpty()
    return curMap.any { (name, st) ->
        val cr = WARDROBE_PROGRESSION_RANK[st.trim().uppercase()] ?: return@any false
        val pr = WARDROBE_PROGRESSION_RANK[prevMap[name]?.trim()?.uppercase().orEmpty()] ?: prevRank
        (cr >= 2 && cr > pr) || (cr >= 4 && pr < 4)
    }
}

private val DETAIL_INSERT_CAMERA_REGEX = Regex(
    """局部特写|大特写|极近特写|手部特写|指尖特写|眼神特写|唇部特写|锁骨特写|道具特写|空镜特写|detail\s*insert|extreme\s*close|macro\s*crop""",
    RegexOption.IGNORE_CASE
)
private val WIDE_SHOT_CAMERA_REGEX = Regex(
    """全景|大远景|远景|建立镜头|广角俯拍|wide\s*shot|establishing|long\s*shot""",
    RegexOption.IGNORE_CASE
)
private val REVERSE_ANGLE_CAMERA_REGEX = Regex(
    """反打|另一侧|机位反转|180度|背影|背后视角|reverse\s*shot|reverse\s*angle""",
    RegexOption.IGNORE_CASE
)

/**
 * 智能判断相邻两格是否适合携带「上一格成图」作为视觉参考：
 * 仅在同场景、连续动作/情绪递进时携带；换场、大景别跳跃（全景↔局部特写）、机位反打、
 * 褪衣状态推进或明暗调性剧烈切换时自动断开，防止云端模型过度复刻上一格构图或拖慢整话并发。
 */
fun shouldCarryPreviousPanelReference(previous: ComicPanel, current: ComicPanel): Boolean {
    val sameScene = previous.sceneName.isBlank() || current.sceneName.isBlank() ||
        previous.sceneName.trim().equals(current.sceneName.trim(), ignoreCase = true)
    if (!sameScene) return false
    val prevChars = previous.characterNames.map { it.trim().lowercase() }.filter { it.isNotEmpty() }.toSet()
    val curChars = current.characterNames.map { it.trim().lowercase() }.filter { it.isNotEmpty() }.toSet()
    if (prevChars.isNotEmpty() && curChars.isNotEmpty() && prevChars.intersect(curChars).isEmpty()) {
        return false
    }
    val outfitOrTimeBreak = PREVIOUS_REF_BREAKER_REGEX.containsMatchIn(
        "${current.visualPrompt} ${current.cameraAngle}"
    ) || panelBreaksPreviousByWardrobe(previous, current)
    if (outfitOrTimeBreak) return false
    if (current.director?.shotAngle?.trim()?.uppercase() == "DETAIL_INSERT") return false
    val prevCam = previous.cameraAngle
    val curCam = current.cameraAngle
    if (DETAIL_INSERT_CAMERA_REGEX.containsMatchIn(curCam) ||
        (DETAIL_INSERT_CAMERA_REGEX.containsMatchIn(prevCam) && WIDE_SHOT_CAMERA_REGEX.containsMatchIn(curCam)) ||
        (WIDE_SHOT_CAMERA_REGEX.containsMatchIn(prevCam) && DETAIL_INSERT_CAMERA_REGEX.containsMatchIn(curCam))
    ) return false
    if (REVERSE_ANGLE_CAMERA_REGEX.containsMatchIn("$curCam ${current.visualPrompt}")) return false
    val prevLight = previous.lightingKey
    val curLight = current.lightingKey
    if ((prevLight == ComicLightingKey.HIGH_KEY && curLight == ComicLightingKey.LOW_KEY_SILHOUETTE) ||
        (prevLight == ComicLightingKey.LOW_KEY_SILHOUETTE && curLight == ComicLightingKey.HIGH_KEY)
    ) return false
    if (current.compositeLayout != null &&
        current.compositeLayout != com.huangguo.drama.domain.model.WebtoonCompositeLayout.NONE &&
        current.compositeLayout != previous.compositeLayout
    ) return false
    return true
}

/**
 * 判断本话是否存在真正需要串行依赖上一格成图的相邻格；全部断开时可安全并行出图。
 */
fun hasAnySmartPreviousPanelDependency(chapter: ComicChapter): Boolean {
    val ordered = chapter.panels.sortedBy { it.panelIndex }
    return ordered.zipWithNext().any { (prev, cur) -> shouldCarryPreviousPanelReference(prev, cur) }
}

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
    val enabled: Boolean = true,
    val negativePrompt: String = "",
    val styleWeight: Float = 0.7f,
    val accentPaletteHex: List<String> = emptyList(),
    val loraName: String = "",
    val loraWeight: Float = 0.75f,
    val tonePostProcess: ComicTonePostProcess? = null
) {
    init { require(images.size <= 3) { "每个画风包最多绑定 3 张参考图" } }

    fun toSnapshot(): ComicStyleSnapshot = ComicStyleSnapshot(
        name = name.trim(),
        prompt = prompt.trim(),
        negativePrompt = negativePrompt.trim(),
        styleWeight = if (styleWeight.isFinite()) styleWeight.coerceIn(0f, 2f) else 0.7f,
        accentPaletteHex = normalizeAccentHexes(accentPaletteHex),
        loraName = loraName.trim(),
        loraWeight = if (loraWeight.isFinite()) loraWeight.coerceIn(-2f, 2f) else 0.75f,
        tonePostProcess = tonePostProcess?.takeIf { it.hasEffect() }
    )
}

private val ACCENT_HEX_REGEX = Regex("^#?[0-9A-Fa-f]{6}$")

fun normalizeAccentHexes(raw: List<String>): List<String> = raw
    .map(String::trim)
    .filter { ACCENT_HEX_REGEX.matches(it) }
    .map { if (it.startsWith("#")) it.uppercase() else "#${it.uppercase()}" }
    .distinct()
    .take(6)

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

internal fun matchesVisualScope(scope: String, chapterNo: Int, panelNo: Int): Boolean =
    scope.isNotBlank() && runCatching { scope.visualRank(chapterNo, panelNo) > 0 }.getOrDefault(false)

fun ComicBibleState.validateVisualSettings() {
    require(maxReferenceImages in 0..ComicBibleState.MAX_REFERENCE_IMAGES_LIMIT) {
        "参考图预算上限需在 0–${ComicBibleState.MAX_REFERENCE_IMAGES_LIMIT} 张之间"
    }
    characters.forEach { entry -> entry.outfits.forEach { it.scope.visualRanges() } }
    props.forEach { it.scope.visualRanges() }
    stylePacks.forEach {
        it.scope.visualRanges()
        require(!it.enabled || it.images.any(String::isNotBlank) || it.prompt.isNotBlank()) {
            "请为「${it.name}」添加画风提示词或参考图，或关闭该画风包"
        }
        require(it.styleWeight.isFinite() && it.styleWeight in 0f..2f) {
            "画风包「${it.name}」的风格权重需在 0–2 之间"
        }
        require(it.loraWeight.isFinite() && it.loraWeight in -2f..2f) {
            "画风包「${it.name}」的 LoRA 权重需在 -2–2 之间"
        }
        require(it.accentPaletteHex.all { hex -> hex.isBlank() || ACCENT_HEX_REGEX.matches(hex.trim()) }) {
            "画风包「${it.name}」的点缀色需为 #RRGGBB 十六进制格式"
        }
    }
}

/** Project assets are shared across chapters. */
fun ComicBibleState?.sharedAssetStyle(): ComicStylePack? =
    this?.stylePacks?.firstOrNull { it.enabled && it.scope.isBlank() }

/** Keep the purpose with its source until final upload and deduplication. */
enum class ComicReferenceKind {
    STYLE, CHARACTER, PREVIOUS, SCENE, OTHER, PROP, CROSS_CHAPTER;

    fun reviewOrder(): Int = when (this) {
        STYLE -> 0
        CHARACTER -> 1
        PREVIOUS -> 2
        CROSS_CHAPTER -> 3
        SCENE -> 4
        PROP -> 5
        OTHER -> 99
    }
}

data class ComicImageBinding(
    val path: String, val purpose: String,
    val kind: ComicReferenceKind = ComicReferenceKind.OTHER,
    val subject: String = "",
    val isPrimary: Boolean = true,
    val mandatory: Boolean = false
) {
    companion object {
        fun style(path: String, isPrimary: Boolean = true) =
            ComicImageBinding(path, "画风参考，仅借鉴线条、明暗、配色和质感，不复制人物与构图", ComicReferenceKind.STYLE, isPrimary = isPrimary)
        fun character(
            path: String,
            name: String,
            isPrimary: Boolean = true,
            preserveWardrobe: Boolean = true
        ): ComicImageBinding {
            val clean = name.trim()
            val purpose = if (preserveWardrobe) {
                "角色「${clean}」的身份参考，保持五官、发型、体型和服装，不与他人混用"
            } else {
                "角色「${clean}」的纯身份参考，仅保持五官、发型与体型，忽略参考图原有服装，严格遵循当前分镜着装与褪衣状态，不与他人混用"
            }
            return ComicImageBinding(path, purpose, ComicReferenceKind.CHARACTER, clean, isPrimary = isPrimary)
        }
        fun scene(path: String, name: String, isPrimary: Boolean = true) =
            ComicImageBinding(path, "场景「${name.trim()}」的空间布局与环境参考", ComicReferenceKind.SCENE, name.trim(), isPrimary = isPrimary)
        fun prop(path: String, name: String) =
            ComicImageBinding(path, "道具「${name.trim()}」的造型与材质参考", ComicReferenceKind.PROP, name.trim(), isPrimary = true)
        fun crossChapter(path: String, chapterNumber: Int) =
            ComicImageBinding(path, "上一话（第${chapterNumber}话）尾格衔接参考，延续角色造型、伤势、光影与氛围，按当前分镜绘制新动作", ComicReferenceKind.CROSS_CHAPTER, isPrimary = true)
        fun mandatory(path: String, purpose: String) =
            ComicImageBinding(path, purpose, ComicReferenceKind.OTHER, isPrimary = true, mandatory = true)
    }
}

data class ComicReferenceBudgetResult(
    val bindings: List<ComicImageBinding>,
    val droppedBindings: List<ComicImageBinding>,
    val limit: Int
)

/**
 * Deduplicate identical paths and trim non-mandatory references to [maxImages] by priority:
 * mandatory edit inputs > primary style > primary character > previous panel >
 * cross-chapter anchor > primary scene > prop > extra style > extra character angles >
 * extra scene angles > other. Preserves the relative order of kept slots so prompt
 * numbering stays aligned with the final uploaded images.
 */
fun List<ComicImageBinding>.applyReferenceBudget(maxImages: Int): ComicReferenceBudgetResult {
    val clean = filter { it.path.isNotBlank() }.map { it.copy(path = it.path.trim()) }
    if (clean.isEmpty()) return ComicReferenceBudgetResult(emptyList(), emptyList(), maxImages.coerceAtLeast(0))

    val safeLimit = maxImages.coerceAtLeast(0)
    fun bindingRank(b: ComicImageBinding): Int = when {
        b.mandatory -> 0
        b.kind == ComicReferenceKind.STYLE && b.isPrimary -> 1
        b.kind == ComicReferenceKind.CHARACTER && b.isPrimary -> 2
        b.kind == ComicReferenceKind.PREVIOUS -> 3
        b.kind == ComicReferenceKind.CROSS_CHAPTER -> 4
        b.kind == ComicReferenceKind.SCENE && b.isPrimary -> 5
        b.kind == ComicReferenceKind.PROP -> 6
        b.kind == ComicReferenceKind.STYLE -> 7
        b.kind == ComicReferenceKind.CHARACTER -> 8
        b.kind == ComicReferenceKind.SCENE -> 9
        else -> 10
    }

    data class SlotInfo(val path: String, val firstIndex: Int, val bestRank: Int, val mandatory: Boolean)

    val byPath = linkedMapOf<String, SlotInfo>()
    clean.forEachIndexed { index, binding ->
        val existing = byPath[binding.path]
        val rank = bindingRank(binding)
        if (existing == null) {
            byPath[binding.path] = SlotInfo(binding.path, index, rank, binding.mandatory)
        } else {
            byPath[binding.path] = existing.copy(
                bestRank = minOf(existing.bestRank, rank),
                mandatory = existing.mandatory || binding.mandatory
            )
        }
    }

    val slots = byPath.values.toList()
    val mandatoryPaths = slots.filter { it.mandatory }.map { it.path }.toSet()
    val optionalBudget = (safeLimit - mandatoryPaths.size).coerceAtLeast(0)
    val keptOptionalPaths = slots
        .filterNot { it.mandatory }
        .sortedWith(compareBy<SlotInfo> { it.bestRank }.thenBy { it.firstIndex })
        .take(optionalBudget)
        .map { it.path }
        .toSet()
    val keptPaths = mandatoryPaths + keptOptionalPaths

    val kept = clean.filter { it.path in keptPaths }
    val dropped = clean.filter { it.path !in keptPaths }
    return ComicReferenceBudgetResult(kept, dropped, safeLimit)
}

/**
 * 按模型能力收敛参考图预算：`agnes-image` / `flash` 系列使用保守上限 4 张，
 * 并复用 [applyReferenceBudget] 的优先级（mandatory > 主画风 > 主角色 > 上一格 > 跨话锚点 > 主场景 > 道具 > 次要角色/角度）裁剪。
 */
fun applyModelAwareReferenceLimit(
    bindings: List<ComicImageBinding>,
    modelName: String,
    configuredLimit: Int,
    modelFamily: com.huangguo.drama.domain.model.ImageModelFamily = com.huangguo.drama.domain.model.ImageModelFamily.AUTO
): List<ComicImageBinding> {
    return bindings.applyReferenceBudget(modelAwareReferenceLimit(configuredLimit, modelName, modelFamily)).bindings
}

/** `agnes-image` / `flash` 对多参考图的身份分离能力较弱，收敛至最多 4 张以防串脸。 */
fun modelAwareReferenceLimit(
    configuredLimit: Int,
    modelName: String,
    modelFamily: com.huangguo.drama.domain.model.ImageModelFamily = com.huangguo.drama.domain.model.ImageModelFamily.AUTO
): Int {
    val safeConfigured = configuredLimit.coerceAtLeast(0)
    val isAgnesCap = when (modelFamily) {
        com.huangguo.drama.domain.model.ImageModelFamily.AGNES_IMAGE_25_FLASH -> true
        com.huangguo.drama.domain.model.ImageModelFamily.GPT_IMAGE_26_SUNBURST -> false
        com.huangguo.drama.domain.model.ImageModelFamily.AUTO -> {
            val lower = modelName.trim().lowercase()
            lower.contains("agnes-image") || lower.contains("flash")
        }
    }
    return if (isAgnesCap) {
        minOf(safeConfigured, 4)
    } else {
        safeConfigured
    }
}

/** The target is always first. Prefer one angle per actor and one image per other category. */
fun List<ComicImageBinding>.reviewReferences(target: String): List<ComicImageBinding> = asSequence()
    .filter { it.kind != ComicReferenceKind.OTHER && it.path.isNotBlank() && it.path != target }
    .sortedWith(compareBy<ComicImageBinding> { it.kind.reviewOrder() }.thenByDescending { it.isPrimary })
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
private fun String.visualRank(chapterNo: Int, panelNo: Int): Int {
    val ranges = runCatching { visualRanges() }.getOrElse { return -1 }
    return ranges.maxOfOrNull {
        when {
            chapterNo !in it.chapters -> -1
            it.panels == null -> 1
            panelNo in it.panels -> 2
            else -> -1
        }
    } ?: 0
}
fun ComicCharacterBibleEntry.outfitAt(chapterNo: Int, panelNo: Int): ComicCharacterOutfit? {
    if (!locked) return null
    return outfits.filter { it.scope.visualRank(chapterNo, panelNo) > 0 }
        .maxByOrNull { it.scope.visualRank(chapterNo, panelNo) } ?: defaultOutfit()
}

fun ComicBibleState?.referencesFor(
    chapter: ComicChapter,
    panel: ComicPanel,
    previousChapter: ComicChapter? = null
): ComicPanelReferences {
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
        it.images.map(String::trim).filter(String::isNotEmpty).forEachIndexed { idx, path ->
            bindings += ComicImageBinding.style(path, isPrimary = idx == 0)
        }
        val palette = normalizeAccentHexes(it.accentPaletteHex)
        val paletteSuffix = if (palette.isNotEmpty()) "；局部点缀色板：${palette.joinToString("/")}" else ""
        instructions += "画风锁定：${it.prompt.trim().ifBlank { "遵循所选画风的线条和明暗" }}$paletteSuffix"
    }
    props.forEach { prop ->
        val name = prop.name.trim()
        if (name.isEmpty()) return@forEach
        val use = if (prop.scope.isNotBlank()) rank(prop.scope) > 0 else
            CharacterNameMatcher.containsBoundarySafe(panel.visualPrompt, name, ignoreCase = true) ||
                scene?.propsList?.any { it.trim().equals(name, true) } == true
        if (use) {
            val path = prop.referenceImagePath.trim()
            if (path.isNotEmpty()) bindings += ComicImageBinding.prop(path, name)
            instructions += "道具锁定[$name] ${prop.prompt.trim()}"
        }
    }
    var addedPreviousPanel = false
    if (usePreviousPanel) {
        val curChars = panel.characterNames.map { it.trim().lowercase() }.filter { it.isNotEmpty() }.toSet()
        for (step in 1..3) {
            val targetIndex = panel.panelIndex - step
            if (targetIndex < 0) break
            val matches = chapter.panels.filter { it.panelIndex == targetIndex }
            if (matches.size > 1) break
            val candidate = matches.singleOrNull() ?: continue
            val sameScene = candidate.sceneName.isBlank() || panel.sceneName.isBlank() ||
                candidate.sceneName.trim().equals(panel.sceneName.trim(), ignoreCase = true)
            if (!sameScene) break
            val candChars = candidate.characterNames.map { it.trim().lowercase() }.filter { it.isNotEmpty() }.toSet()
            if (candChars.isNotEmpty() && curChars.isNotEmpty() && candChars.intersect(curChars).isEmpty()) break
            if (panelBreaksPreviousByWardrobe(candidate, panel)) break
            if (candidate.needsRedraw || !candidate.hasReadableImage()) {
                // 中间不可用格若含转场/换装/时间跳跃关键词，停止继续回溯，防止跨节点错绑旧锚点。
                if (PREVIOUS_REF_BREAKER_REGEX.containsMatchIn("${candidate.visualPrompt} ${candidate.cameraAngle}")) break
                continue
            }
            if (shouldCarryPreviousPanelReference(candidate, panel)) {
                val purpose = if (step == 1) {
                    "上一格衔接，延续光影、色温和背景布局，按当前分镜改变动作和镜头"
                } else {
                    "上一格衔接（回退至第${candidate.panelIndex + 1}格稳定锚点），延续光影、色温和背景布局，按当前分镜改变动作和镜头"
                }
                bindings += ComicImageBinding(candidate.imagePath.trim(), purpose, ComicReferenceKind.PREVIOUS)
                addedPreviousPanel = true
            }
            break
        }
    }
    if (useCrossChapterReference && previousChapter != null) {
        if (!addedPreviousPanel && panel.panelIndex == 0) {
            val anchorPath = ComicContinuity.resolveAnchorImagePath(previousChapter)
            if (anchorPath.isNotEmpty()) {
                bindings += ComicImageBinding.crossChapter(anchorPath, previousChapter.chapterNumber)
            }
        }
        instructions += ComicContinuity.snapshotInstructionsForPanel(
            panel = panel,
            previousSnapshot = ComicContinuity.currentSnapshot(previousChapter),
            isOpeningPanel = panel.panelIndex == 0,
            previousContinuityNotes = previousChapter.continuityNotes
        )
    }
    return ComicPanelReferences(copy(characters = resolved), bindings, instructions, style != null,
        style?.toSnapshot())
}
