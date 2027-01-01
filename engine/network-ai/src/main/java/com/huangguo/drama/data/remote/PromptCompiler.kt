package com.huangguo.drama.data.remote
import com.huangguo.drama.domain.model.ComicAspectRatio

import com.huangguo.drama.data.ShotCameraAngle
import com.huangguo.drama.data.TwoShotStaging
import com.huangguo.drama.data.ShotPovMode
import com.huangguo.drama.data.DetailInsertFocus
import com.huangguo.drama.data.ToptoonNegativePreset
import com.huangguo.drama.data.TriadSceneLayering
import com.huangguo.drama.data.TwoShotHeightContrast
import com.huangguo.drama.data.WebtoonMicroExpression
import com.huangguo.drama.data.TwoShotSpatialAnchor
import com.huangguo.drama.data.WardrobeDishevelment
import com.huangguo.drama.data.WebtoonLightingPreset
import com.huangguo.drama.data.WebtoonPanelRhythm
import com.huangguo.drama.data.local.ResolvedCharacterVariant
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.CharacterContinuityProfile
import com.huangguo.drama.domain.model.CharacterNameMatcher
import com.huangguo.drama.domain.model.CharacterRoleTier
import com.huangguo.drama.domain.model.CharacterSceneState
import com.huangguo.drama.domain.model.ColorScriptPreset
import com.huangguo.drama.domain.model.ContinuityV2Category
import com.huangguo.drama.domain.model.DramaGenre
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.LightDirection
import com.huangguo.drama.domain.model.ProjectVisualStandards
import com.huangguo.drama.domain.model.ResolvedShotContinuity
import com.huangguo.drama.domain.model.ReviewStatus
import com.huangguo.drama.domain.model.SceneAsset
import com.huangguo.drama.domain.model.SceneSpatialAnchor
import com.huangguo.drama.domain.model.ShotScale
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.domain.model.WebtoonActionBeat
import com.huangguo.drama.domain.model.WebtoonCompositeLayout
import com.huangguo.drama.domain.model.WebtoonEyeLine
import com.huangguo.drama.domain.model.WebtoonGutterTransition

data class CompiledShotPrompt(
    val prompt: String,
    val negativePrompt: String
)

// 仅明确换装时替代基础服饰。淋湿、受伤、配饰等状态仍与基础服饰共存。
private val replacementOutfit = Regex("换上|换成|改穿|换穿|换装为|身穿|改着|changed into|switched to", RegexOption.IGNORE_CASE)
fun CharacterAsset.hasReplacementOutfit() = replacementOutfit.containsMatchIn(outfitState)
object PromptCompiler {
    private val EXPLICIT_EXPRESSION_CUE_REGEX = Regex(
        "眉骨|紧蹙|皱眉|瞳孔|嘴唇|唇线|微抿|咬唇|落泪|流泪|哭|颤抖|微颤|冷笑|微笑|厌恶|惊悸|惊恐|冷漠|绝望|眼神",
        RegexOption.IGNORE_CASE
    )

    fun hasExplicitExpressionCue(text: String): Boolean =
        text.isNotBlank() && EXPLICIT_EXPRESSION_CUE_REGEX.containsMatchIn(text)

    private const val MAX_MEMORY_EPISODES = 5
    private val NEGATIVE_PROMPT_SPLIT_REGEX = Regex("[,，;；\n]+")
    private const val MAX_NARRATION_CONTEXT_CHARS = 120
    private const val MAX_STORY_BIBLE_CHARS = 600
    private const val MAX_CONTINUITY_DIRECTIVES_CHARS = 800
    private val STORY_BIBLE_WHITESPACE_REGEX = Regex("\\s+")
    private val COSTUME_DIRECTIVE_LINE_REGEX = Regex(
        """(?:^|[-•]\s*)(?:Costume|COSTUME|服装)\b|Costume\s*\(\s*服装\s*\)""",
        RegexOption.IGNORE_CASE
    )
    private val CONTINUITY_UNIVERSAL_SUBJECTS = setOf(
        "全局", "全员", "通用", "全部", "当前场景", "all", "global", "scene", "general"
    )

    fun compileNegativePrompt(
        project: DramaProject,
        customNegativePrompt: String = "",
        characterNegativeAnchors: List<String> = emptyList(),
        worldForbiddenTokens: String = "",
        lightingPreset: WebtoonLightingPreset = WebtoonLightingPreset.AUTO,
        negativePreset: ToptoonNegativePreset = ToptoonNegativePreset.NONE,
        detailInsertFocus: DetailInsertFocus = DetailInsertFocus.NONE,
        antiReclothingNegative: String = ""
    ): String {
        val base = "畸变手指, 多余肢体, 串脸, 画面模糊, 水印, 字幕, 文字, Logo"
        val extras = buildList {
            if (negativePreset.negativeTerms.isNotBlank()) add(negativePreset.negativeTerms)
            if (detailInsertFocus.negativeDirective.isNotBlank()) add(detailInsertFocus.negativeDirective)
            if (lightingPreset.antiDriftNegativeTokens.isNotBlank()) add(lightingPreset.antiDriftNegativeTokens)
            if (antiReclothingNegative.isNotBlank()) add(antiReclothingNegative)
            if (customNegativePrompt.isNotBlank()) add(customNegativePrompt)
            if (worldForbiddenTokens.isNotBlank()) add(worldForbiddenTokens)
            characterNegativeAnchors.filter { it.isNotBlank() }.forEach { add(it) }
        }.joinToString(", ")
        return mergeNegativePrompts(base, extras)
    }

    internal fun lookupCharacterWardrobeState(
        char: CharacterAsset,
        characterWardrobeStates: Map<String, WardrobeDishevelment>
    ): WardrobeDishevelment? {
        if (characterWardrobeStates.isEmpty()) return null
        val trimmedId = char.id.trim()
        characterWardrobeStates[char.id]?.let { return it }
        characterWardrobeStates[trimmedId]?.let { return it }
        val normalizedMap = characterWardrobeStates.entries.associate { (k, v) ->
            k.trim().lowercase() to v
        }
        if (trimmedId.isNotEmpty()) {
            normalizedMap[trimmedId.lowercase()]?.let { return it }
        }
        for (candidate in com.huangguo.drama.domain.model.CharacterNameMatcher.allNames(char)) {
            normalizedMap[candidate.lowercase()]?.let { return it }
        }
        return null
    }

    internal fun resolveEffectiveWardrobeState(
        charId: String,
        defaultWardrobe: WardrobeDishevelment,
        characterWardrobeStates: Map<String, WardrobeDishevelment>
    ): WardrobeDishevelment =
        characterWardrobeStates[charId] ?: characterWardrobeStates[charId.trim()] ?: defaultWardrobe

    internal fun resolveEffectiveWardrobeState(
        char: CharacterAsset,
        defaultWardrobe: WardrobeDishevelment,
        characterWardrobeStates: Map<String, WardrobeDishevelment>
    ): WardrobeDishevelment =
        lookupCharacterWardrobeState(char, characterWardrobeStates) ?: defaultWardrobe

    internal fun resolveDominantCharacter(
        characters: List<CharacterAsset>,
        dominantCharacterKey: String
    ): CharacterAsset? {
        val key = dominantCharacterKey.trim()
        if (key.isEmpty() || characters.isEmpty()) return null
        characters.firstOrNull { it.id == key || it.id.trim() == key }?.let { return it }
        characters.firstOrNull { it.name.trim().equals(key, ignoreCase = true) }?.let { return it }
        return characters.firstOrNull { char ->
            char.aliases.any { alias -> alias.trim().equals(key, ignoreCase = true) }
        }
    }

    /**
     * 计算整镜可安全放入全局负向词的防穿回约束：
     * 仅当镜头内所有主要角色都处于褪衣阶（suppressesBaseWardrobe）时才输出负向词，
     * 且取最低阶负向词集合，避免在不对称双人镜中误擦除另一方仍穿着的衣物。
     */
    fun resolveSharedAntiReclothingNegative(
        primaryCharacters: List<CharacterAsset>,
        defaultWardrobe: WardrobeDishevelment,
        characterWardrobeStates: Map<String, WardrobeDishevelment>
    ): String {
        if (primaryCharacters.isEmpty()) return defaultWardrobe.antiReclothingNegativeTokens
        val states = primaryCharacters.map { resolveEffectiveWardrobeState(it, defaultWardrobe, characterWardrobeStates) }
        if (states.any { !it.suppressesBaseWardrobe }) return ""
        return states.minByOrNull { it.ordinal }?.antiReclothingNegativeTokens.orEmpty()
    }

    private fun stripCostumeLines(directives: String): String =
        directives.lineSequence()
            .filterNot { COSTUME_DIRECTIVE_LINE_REGEX.containsMatchIn(it) }
            .joinToString("\n")

    fun mergeNegativeTokens(base: String, extra: String): String =
        mergeNegativePrompts(base, extra)

    private val INLINE_NEGATIVE_CLAUSE_REGEX = Regex("""[，,]\s*避免元素[：:]\s*([^。]*)""")
    private val INLINE_NO_DEFECT_TOKENS = listOf(
        "无任何水印", "无水印", "无字幕", "无文字", "无Logo", "无logo",
        "无多余肢体畸变", "无多余路人", "无人物占位", "无人影"
    )

    /**
     * 将自然语言云端提示词中的 `，避免元素：...` 与常见否定短语从正向提示词中剥离，
     * 并合并进 `negativePrompt`，避免 ComfyUI SDXL/Illustrious/Pony CLIP 注意力反向污染。
     */
    fun splitInlineNegativeForComfy(
        positivePrompt: String,
        negativePrompt: String
    ): Pair<String, String> {
        val extracted = mutableListOf<String>()
        var cleanedPos = INLINE_NEGATIVE_CLAUSE_REGEX.replace(positivePrompt) { m ->
            val raw = m.groupValues[1].trim()
            if (raw.isNotEmpty()) extracted += raw
            ""
        }
        for (token in INLINE_NO_DEFECT_TOKENS) {
            cleanedPos = cleanedPos
                .replace("，$token", "")
                .replace("、$token", "")
                .replace(", $token", "")
                .replace(token, "")
        }
        cleanedPos = cleanedPos
            .replace(Regex("""[，,、；;]\s*([。；;])"""), "$1")
            .replace(Regex("""画质与约束[：:]\s*细节清晰[，,]\s*造型与画风统一\s*[。]?"""), "细节清晰，造型与画风统一。")
            .replace(Regex("""[，,]{2,}"""), "，")
            .replace(Regex("""\s{2,}"""), " ")
            .trim()
            .trimEnd('，', ',', '、')
        val mergedNeg = extracted.fold(negativePrompt.trim()) { acc, part ->
            if (acc.isEmpty()) part else mergeNegativePrompts(acc, part)
        }
        return cleanedPos to mergedNeg
    }

    fun compileShotPrompt(
        project: DramaProject,
        shot: StoryboardShot,
        characters: List<CharacterAsset>,
        scene: SceneAsset? = null,
        customNegativePrompt: String = "",
        turnaroundCharacterIds: Set<String> = emptySet(),
        continuityDirectives: String = "",
        resolvedCharacterVariants: Map<String, ResolvedCharacterVariant> = emptyMap(),
        resolvedContinuity: ResolvedShotContinuity? = null,
        characterProfiles: Map<String, CharacterContinuityProfile> = emptyMap(),
        visualStandards: ProjectVisualStandards? = null,
        colorScript: ColorScriptPreset? = null,
        isImageToImage: Boolean = false,
        cameraAngle: ShotCameraAngle = ShotCameraAngle.EYE_LEVEL,
        panelRhythm: WebtoonPanelRhythm = WebtoonPanelRhythm.STANDARD,
        lightingPreset: WebtoonLightingPreset = WebtoonLightingPreset.AUTO,
        twoShotStaging: TwoShotStaging = TwoShotStaging.NONE,
        wardrobeState: WardrobeDishevelment = WardrobeDishevelment.NEAT,
        characterWardrobeStates: Map<String, WardrobeDishevelment> = emptyMap(),
        dominantCharacterId: String = "",
        spatialAnchor: TwoShotSpatialAnchor = TwoShotSpatialAnchor.AUTO,
        negativePreset: ToptoonNegativePreset = ToptoonNegativePreset.NONE,
        povMode: ShotPovMode = ShotPovMode.NONE,
        innerMonologue: String = "",
        microExpression: WebtoonMicroExpression = WebtoonMicroExpression.NONE,
        heightContrast: TwoShotHeightContrast = TwoShotHeightContrast.AUTO,
        detailInsertFocus: DetailInsertFocus = DetailInsertFocus.NONE,
        triadLayering: TriadSceneLayering = TriadSceneLayering.NONE,
        compositeLayout: WebtoonCompositeLayout = WebtoonCompositeLayout.NONE,
        insetFocusPrompt: String = "",
        sceneSpatialAnchor: SceneSpatialAnchor? = null,
        sceneAnchorOverride: String = "",
        suppressCompositePromptDirective: Boolean = false,
        compactForCloudNl: Boolean = false,
        actionBeat: WebtoonActionBeat = WebtoonActionBeat.NONE,
        eyeLine: WebtoonEyeLine = WebtoonEyeLine.NONE,
        gutterTransition: WebtoonGutterTransition? = null
    ): CompiledShotPrompt {
        val activeCharacters = resolveActiveCharacters(shot, characters)
        val prompt = compileChineseDirectorPrompt(
            project = project,
            shot = shot,
            characters = activeCharacters,
            scene = scene,
            turnaroundCharacterIds = turnaroundCharacterIds,
            continuityDirectives = continuityDirectives,
            resolvedCharacterVariants = resolvedCharacterVariants,
            resolvedContinuity = resolvedContinuity,
            characterProfiles = characterProfiles,
            visualStandards = visualStandards,
            colorScript = colorScript,
            isImageToImage = isImageToImage,
            cameraAngle = cameraAngle,
            panelRhythm = panelRhythm,
            lightingPreset = lightingPreset,
            twoShotStaging = twoShotStaging,
            wardrobeState = wardrobeState,
            characterWardrobeStates = characterWardrobeStates,
            dominantCharacterId = dominantCharacterId,
            spatialAnchor = spatialAnchor,
            povMode = povMode,
            innerMonologue = innerMonologue,
            microExpression = microExpression,
            heightContrast = heightContrast,
            detailInsertFocus = detailInsertFocus,
            triadLayering = triadLayering,
            compositeLayout = compositeLayout,
            insetFocusPrompt = insetFocusPrompt,
            sceneSpatialAnchor = sceneSpatialAnchor,
            sceneAnchorOverride = sceneAnchorOverride,
            suppressCompositePromptDirective = suppressCompositePromptDirective,
            compactForCloudNl = compactForCloudNl,
            actionBeat = actionBeat,
            eyeLine = eyeLine,
            gutterTransition = gutterTransition
        )
        val charNegatives = collectCharacterNegativeAnchors(activeCharacters, characterProfiles)
        val primaryForNeg = activeCharacters.filter { it.roleTier != CharacterRoleTier.MINOR }
        val antiReclothingNeg = resolveSharedAntiReclothingNegative(
            primaryCharacters = primaryForNeg,
            defaultWardrobe = wardrobeState,
            characterWardrobeStates = characterWardrobeStates
        )
        val negativePrompt = compileNegativePrompt(
            project = project,
            customNegativePrompt = customNegativePrompt,
            characterNegativeAnchors = charNegatives,
            worldForbiddenTokens = visualStandards?.worldForbiddenTokens.orEmpty(),
            lightingPreset = lightingPreset,
            negativePreset = negativePreset,
            detailInsertFocus = detailInsertFocus,
            antiReclothingNegative = antiReclothingNeg
        )
        return CompiledShotPrompt(
            prompt = prompt,
            negativePrompt = negativePrompt
        )
    }

    private fun mergeNegativePrompts(base: String, customNegativePrompt: String): String {
        if (customNegativePrompt.isBlank()) return base
        val merged = mutableListOf<String>()
        val seenLower = HashSet<String>()
        fun appendTokens(raw: String) {
            raw.split(NEGATIVE_PROMPT_SPLIT_REGEX)
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .forEach { token ->
                    if (seenLower.add(token.lowercase())) {
                        merged.add(token)
                    }
                }
        }
        appendTokens(base)
        appendTokens(customNegativePrompt)
        return merged.joinToString(", ")
    }

    fun buildTurnaroundConsistencyHint(
        characters: List<CharacterAsset>,
        turnaroundCharacterIds: Set<String>,
        continuityDirectives: String = "",
        resolvedCharacterVariants: Map<String, ResolvedCharacterVariant> = emptyMap(),
        includeOutfit: Boolean = true,
        ignoreWardrobeDetails: Boolean = false
    ): String {
        if (characters.isEmpty() || turnaroundCharacterIds.isEmpty()) return ""
        val normalizedIds = turnaroundCharacterIds.map { it.trim() }.filter { it.isNotEmpty() }.toSet()
        if (normalizedIds.isEmpty()) return ""

        val matched = characters.filter { it.id.trim() in normalizedIds }.distinctBy { it.id.trim() }
        if (matched.isEmpty()) return ""

        val cnTargets = matched.joinToString("、") { char ->
            val displayName = char.name.trim().ifBlank { char.id.trim().ifBlank { "未命名角色" } }
            if (!includeOutfit || ignoreWardrobeDetails) return@joinToString displayName
            val variant = lookupVariant(char, resolvedCharacterVariants)
            val suppressWardrobe = shouldSuppressWardrobe(char, continuityDirectives, variant)
            val outfit = when {
                variant != null && variant.wardrobeOverride.isNotBlank() -> variant.wardrobeOverride.trim()
                suppressWardrobe -> ""
                else -> char.outfitState.trim()
            }
            if (outfit.isNotEmpty()) "$displayName（着装：$outfit）" else displayName
        }
        val enTargets = matched.joinToString(", ") { char ->
            char.name.trim().ifBlank { char.id.trim().ifBlank { "Character" } }
        }
        return if (ignoreWardrobeDetails) {
            "多角度三视图面部与发型锚定（$cnTargets）：仅锁定正面、3/4侧、侧面及背影的面部特征与发型轮廓，不画回已褪去的基础服装，身体按当前镜头可见状态自然呈现 " +
                "(Multi-angle turnaround face/hair lock for $enTargets: preserve facial features and hairstyle only; match visible body state)"
        } else {
            "多角度三视图一致性锚定（$cnTargets）：严格锁定正面、3/4侧、侧面及背影的面部特征、发型轮廓与服装细节，避免跨机位换脸或服装突变 " +
                "(Multi-angle turnaround consistency lock for $enTargets: strictly preserve facial features, hairstyle, and wardrobe details across front, three-quarter, side profile, and back camera angles; no face swapping or outfit drift)"
        }
    }

    /**
     * 将激活的跨集服化道/状态连续性指令格式化为干净的 Prompt 约束片段。
     * 空字符串或仅含空白时返回空字符串，对现有编译结果零侵入。
     */
    fun buildContinuityConstraintHint(directives: String): String {
        val cleaned = directives
            .lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .joinToString("；")
            .take(MAX_CONTINUITY_DIRECTIVES_CHARS)
            .trim()
        if (cleaned.isEmpty()) return ""
        return "跨集服化道与状态连续性约束：$cleaned"
    }

    internal fun shouldSuppressOutfitState(
        char: CharacterAsset,
        continuityDirectives: String
    ): Boolean {
        if (continuityDirectives.isBlank()) return false
        val lines = continuityDirectives
            .split('\n', '；')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        for (line in lines) {
            if (!COSTUME_DIRECTIVE_LINE_REGEX.containsMatchIn(line)) continue
            val pipeIdx = line.indexOf('|')
            if (pipeIdx < 0) {
                return true
            }
            val afterPipe = line.substring(pipeIdx + 1)
            val colonIdx = afterPipe.indexOfFirst { it == ':' || it == '：' }
            val subject = (if (colonIdx >= 0) afterPipe.substring(0, colonIdx) else afterPipe).trim()
            if (subject.isEmpty() || subject.lowercase() in CONTINUITY_UNIVERSAL_SUBJECTS) {
                return true
            }
            val charNames = CharacterNameMatcher.allNames(char)
            val subjectMatched = charNames.any { candidate ->
                val normCand = CharacterNameMatcher.normalizeDedupKey(candidate)
                val normSubject = CharacterNameMatcher.normalizeDedupKey(subject)
                (normCand.isNotEmpty() && normCand == normSubject) ||
                    (candidate.length >= 2 && CharacterNameMatcher.containsBoundarySafe(subject, candidate))
            }
            if (subjectMatched) {
                return true
            }
        }
        return false
    }

    internal fun shouldSuppressWardrobe(
        char: CharacterAsset,
        continuityDirectives: String,
        resolvedVariant: ResolvedCharacterVariant? = null,
        resolvedContinuity: ResolvedShotContinuity? = null
    ): Boolean {
        if (resolvedVariant != null && resolvedVariant.wardrobeOverride.isNotBlank()) {
            return true
        }
        if (resolvedContinuity != null) {
            if (resolvedContinuity.activeCostumeVariantByChar.containsKey(char.id) ||
                resolvedContinuity.activeCostumeVariantByChar.containsKey(char.id.trim())
            ) {
                return true
            }
            val hasConfirmedCostume = resolvedContinuity.activeStates.any { state ->
                state.category == ContinuityV2Category.COSTUME &&
                    state.subjectId == char.id &&
                    state.reviewStatus != ReviewStatus.PENDING_REVIEW &&
                    state.reviewStatus != ReviewStatus.DISMISSED
            }
            if (hasConfirmedCostume) return true
        }
        return shouldSuppressOutfitState(char, continuityDirectives)
    }

    private fun lookupProfile(
        char: CharacterAsset,
        characterProfiles: Map<String, CharacterContinuityProfile>
    ): CharacterContinuityProfile? {
        if (characterProfiles.isEmpty()) return null
        return characterProfiles[char.id] ?: characterProfiles[char.id.trim()]
    }

    private fun collectCharacterNegativeAnchors(
        characters: List<CharacterAsset>,
        characterProfiles: Map<String, CharacterContinuityProfile>
    ): List<String> {
        if (characterProfiles.isEmpty()) return emptyList()
        return characters
            .filter { it.roleTier != CharacterRoleTier.MINOR }
            .mapNotNull { char -> lookupProfile(char, characterProfiles)?.negativeAnchor?.trim()?.takeIf { it.isNotEmpty() } }
    }

    private fun buildMinorSilhouetteAnchor(char: CharacterAsset): String {
        val label = char.name.trim().ifBlank { "背景路人" }
        return "$label（背景虚化剪影，弱化五官细节）"
    }

    private fun buildStructuredContinuityHint(
        resolvedContinuity: ResolvedShotContinuity?,
        activeCharacters: List<CharacterAsset>,
        scene: SceneAsset?,
        isImageToImage: Boolean,
        suppressedCostumeCharIds: Set<String> = emptySet(),
        suppressAllGlobalCostumes: Boolean = false,
        includeTierBadge: Boolean = true
    ): String {
        if (resolvedContinuity == null) return ""
        val sourceStates = if (isImageToImage) {
            resolvedContinuity.deltaOnlyForI2I
        } else {
            resolvedContinuity.activeStates
        }
        if (sourceStates.isEmpty()) return ""
        val activeCharIds = activeCharacters.map { it.id }.toSet()
        val sceneId = scene?.id.orEmpty()
        val filtered = sourceStates.filter { st ->
            if (st.reviewStatus == ReviewStatus.PENDING_REVIEW || st.reviewStatus == ReviewStatus.DISMISSED) {
                return@filter false
            }
            if (st.category == ContinuityV2Category.RELATIONSHIP_ADDRESS) {
                return@filter false
            }
            if (st.category == ContinuityV2Category.COSTUME && (
                    st.subjectId in suppressedCostumeCharIds ||
                        (suppressAllGlobalCostumes && st.subjectId == "GLOBAL")
                )
            ) {
                return@filter false
            }
            when (st.category) {
                ContinuityV2Category.WEATHER_TIME -> true
                ContinuityV2Category.LOCATION_STATE,
                ContinuityV2Category.ARENA_DESTRUCTION ->
                    st.subjectId == "GLOBAL" || (sceneId.isNotBlank() && st.subjectId == sceneId)
                else ->
                    st.subjectId == "GLOBAL" || st.subjectId in activeCharIds
            }
        }
        if (filtered.isEmpty()) return ""
        val prefix = if (isImageToImage) "图生图增量状态变化" else "跨集连续性状态锁定"
        val items = filtered.joinToString("；") { st ->
            val tier = if (includeTierBadge) st.numericTier?.let { "Lv.$it " }.orEmpty() else ""
            val subject = if (st.subjectId == "GLOBAL") "" else "${st.subjectName}："
            "$subject$tier${st.visualTag}".trim()
        }.take(MAX_CONTINUITY_DIRECTIVES_CHARS)
        return if (items.isBlank()) "" else "$prefix：$items"
    }

    /** 将分格级 CharacterSceneState 计划状态编译为简洁正向视觉锚点并注入生图提示词。 */
    fun injectPlannedStates(
        prompt: String,
        plannedStates: List<CharacterSceneState>,
        includeWardrobe: Boolean = true
    ): String {
        if (plannedStates.isEmpty()) return prompt
        val phrases = plannedStates
            .map { it.toCompactPromptPhrase(includeWardrobe = includeWardrobe).trim() }
            .filter { it.isNotEmpty() }
        if (phrases.isEmpty()) return prompt
        val clause = "【状态延续】${phrases.joinToString("；")}"
        if (prompt.contains("【状态延续】")) return prompt
        return if (prompt.isBlank()) clause else "$prompt\n$clause"
    }

    private fun buildGutterTransitionMoodHint(gutterTransition: WebtoonGutterTransition?): String = when (gutterTransition) {
        WebtoonGutterTransition.FADE_TO_DARK -> "过场气氛：画面边缘收暗过渡，情绪沉落蓄势"
        WebtoonGutterTransition.DARK_SOLID -> "过场气氛：暗场低照度氛围，高对比情绪聚焦"
        WebtoonGutterTransition.FADE_FROM_DARK -> "过场气氛：由暗转明苏醒感，柔和光线透入"
        WebtoonGutterTransition.SOFT_MIST_FLASHBACK -> "过场气氛：雾边柔光回忆色调，低饱和度梦幻柔焦"
        WebtoonGutterTransition.SILENT_PAUSE_WHITE -> "过场气氛：静默停顿呼吸感，留白与克制光影"
        else -> ""
    }

    private enum class LightingSource { PRESET, CONTINUITY, COLOR_SCRIPT, SCENE, NONE }

    private fun arbitrateLightingSource(
        lightingPreset: WebtoonLightingPreset,
        resolvedContinuity: ResolvedShotContinuity?,
        colorScript: ColorScriptPreset?,
        scene: SceneAsset?
    ): LightingSource = when {
        lightingPreset != WebtoonLightingPreset.AUTO && lightingPreset.positiveDirective.isNotBlank() ->
            LightingSource.PRESET
        resolvedContinuity != null && resolvedContinuity.lightDirection != LightDirection.AUTO ->
            LightingSource.CONTINUITY
        colorScript != null && colorScript.lightingTokens.isNotBlank() ->
            LightingSource.COLOR_SCRIPT
        scene != null && scene.lightingStyle.isNotBlank() ->
            LightingSource.SCENE
        else -> LightingSource.NONE
    }

    private fun buildSpatialAndLightingHint(
        resolvedContinuity: ResolvedShotContinuity?,
        primaryCharacters: List<CharacterAsset>,
        colorScript: ColorScriptPreset?,
        winningLightingSource: LightingSource = LightingSource.NONE,
        includeAxisStaging: Boolean = true,
        compactForCloudNl: Boolean = false
    ): String {
        if (resolvedContinuity == null && colorScript == null) return ""
        val hints = mutableListOf<String>()
        if (winningLightingSource == LightingSource.CONTINUITY &&
            resolvedContinuity != null && resolvedContinuity.lightDirection != LightDirection.AUTO
        ) {
            val label = when (resolvedContinuity.lightDirection) {
                LightDirection.FRONT_SOFT -> "正面柔光"
                LightDirection.LEFT_TOP -> "左上主光"
                LightDirection.RIGHT_TOP -> "右上主光"
                LightDirection.BACK_RIM -> "逆光轮廓光"
                LightDirection.OVERHEAD -> "顶光"
                LightDirection.LOW_DRAMATIC -> "低角度戏剧光"
                LightDirection.AUTO -> ""
            }
            if (label.isNotEmpty()) hints += "主光方向：$label"
        }
        if (colorScript != null && colorScript.lightingTokens.isNotBlank()) {
            val label = colorScript.label.trim().ifBlank { colorScript.id }
            hints += "色彩脚本（$label）：${colorScript.lightingTokens.trim()}"
        }
        if (resolvedContinuity != null && primaryCharacters.size >= 2 && includeAxisStaging) {
            val byId = primaryCharacters.associateBy { it.id }
            val leftNames = resolvedContinuity.stageLeftCharacterIds.mapNotNull { byId[it]?.name?.trim()?.takeIf(String::isNotEmpty) }
            val rightNames = resolvedContinuity.stageRightCharacterIds.mapNotNull { byId[it]?.name?.trim()?.takeIf(String::isNotEmpty) }
            if (leftNames.isNotEmpty() || rightNames.isNotEmpty()) {
                val staging = buildList {
                    if (leftNames.isNotEmpty()) add("画面左侧朝右=${leftNames.joinToString("、")}")
                    if (rightNames.isNotEmpty()) add("画面右侧朝左=${rightNames.joinToString("、")}")
                }.joinToString("，")
                val prefix = if (compactForCloudNl) "左右站位" else "180°轴线站位"
                hints += "$prefix：$staging"
            }
        }
        if (resolvedContinuity?.isFlashback == true) {
            hints += "回忆/梦境沙箱：低饱和度柔焦与暗边氛围"
        }
        return hints.joinToString("；")
    }

    private fun lookupVariant(
        char: CharacterAsset,
        resolvedCharacterVariants: Map<String, ResolvedCharacterVariant>
    ): ResolvedCharacterVariant? {
        if (resolvedCharacterVariants.isEmpty()) return null
        return resolvedCharacterVariants[char.id] ?: resolvedCharacterVariants[char.id.trim()]
    }

    fun compileKeyframePrompt(
        project: DramaProject,
        shot: StoryboardShot,
        characters: List<CharacterAsset>,
        scene: SceneAsset? = null,
        turnaroundCharacterIds: Set<String> = emptySet(),
        continuityDirectives: String = "",
        resolvedCharacterVariants: Map<String, ResolvedCharacterVariant> = emptyMap(),
        customNegativePrompt: String = "",
        resolvedContinuity: ResolvedShotContinuity? = null,
        characterProfiles: Map<String, CharacterContinuityProfile> = emptyMap(),
        visualStandards: ProjectVisualStandards? = null,
        colorScript: ColorScriptPreset? = null,
        isImageToImage: Boolean = false,
        cameraAngle: ShotCameraAngle = ShotCameraAngle.EYE_LEVEL,
        panelRhythm: WebtoonPanelRhythm = WebtoonPanelRhythm.STANDARD,
        lightingPreset: WebtoonLightingPreset = WebtoonLightingPreset.AUTO,
        twoShotStaging: TwoShotStaging = TwoShotStaging.NONE,
        wardrobeState: WardrobeDishevelment = WardrobeDishevelment.NEAT,
        characterWardrobeStates: Map<String, WardrobeDishevelment> = emptyMap(),
        dominantCharacterId: String = "",
        spatialAnchor: TwoShotSpatialAnchor = TwoShotSpatialAnchor.AUTO,
        negativePreset: ToptoonNegativePreset = ToptoonNegativePreset.NONE,
        povMode: ShotPovMode = ShotPovMode.NONE,
        innerMonologue: String = "",
        microExpression: WebtoonMicroExpression = WebtoonMicroExpression.NONE,
        heightContrast: TwoShotHeightContrast = TwoShotHeightContrast.AUTO,
        detailInsertFocus: DetailInsertFocus = DetailInsertFocus.NONE,
        triadLayering: TriadSceneLayering = TriadSceneLayering.NONE,
        compositeLayout: WebtoonCompositeLayout = WebtoonCompositeLayout.NONE,
        insetFocusPrompt: String = "",
        sceneSpatialAnchor: SceneSpatialAnchor? = null,
        sceneAnchorOverride: String = "",
        includeInlineNegativeClause: Boolean = true,
        suppressCompositePromptDirective: Boolean = false,
        actionBeat: WebtoonActionBeat = WebtoonActionBeat.NONE,
        eyeLine: WebtoonEyeLine = WebtoonEyeLine.NONE,
        gutterTransition: WebtoonGutterTransition? = null,
        preserveNoTextConstraint: Boolean = false,
        compactForCloudNl: Boolean = false
    ): String {
        val activeCharacters = resolveActiveCharacters(shot, characters)
        val primaryCharacters = activeCharacters.filter { it.roleTier != CharacterRoleTier.MINOR }
        val minorCharacters = activeCharacters.filter { it.roleTier == CharacterRoleTier.MINOR }
        val aspect = resolveAspectRatio(project)
        val parts = mutableListOf<String>()

        val angleTag = if (cameraAngle != ShotCameraAngle.EYE_LEVEL) "，${cameraAngle.label}" else ""
        val rhythmTag = if (panelRhythm != WebtoonPanelRhythm.STANDARD) "，${panelRhythm.label}" else ""
        parts += "漫画单格，${aspect.displayName}，${shot.scale.label}构图$angleTag$rhythmTag，主体清晰，画面层次分明"
        if (compactForCloudNl && project.visualStyle.isNotBlank()) {
            parts += "视觉画风：${project.visualStyle.trim()}"
        }
        val isFacelessDetailInsert = detailInsertFocus != DetailInsertFocus.NONE || cameraAngle == ShotCameraAngle.DETAIL_INSERT
        val isTightDetailOrEcu = isFacelessDetailInsert || shot.scale == ShotScale.ECU
        val hasPerCharWardrobe = primaryCharacters.any { lookupCharacterWardrobeState(it, characterWardrobeStates) != null }
        val directionNotes = buildList {
            if (cameraAngle.promptDirective.isNotBlank()) add(cameraAngle.promptDirective)
            if (povMode.promptDirective.isNotBlank()) add(povMode.promptDirective)
            val skipCompactBeatTopWhitespace = isTightDetailOrEcu && panelRhythm == WebtoonPanelRhythm.COMPACT_BEAT
            if (!skipCompactBeatTopWhitespace && panelRhythm.promptDirective.isNotBlank()) add(panelRhythm.promptDirective)
            if (!suppressCompositePromptDirective && compositeLayout.promptDirective.isNotBlank()) {
                val insetExtra = insetFocusPrompt.trim().takeIf { it.isNotEmpty() }?.let { "（小插格/副格聚焦：$it）" }.orEmpty()
                add("${compositeLayout.promptDirective}$insetExtra")
            }
            if (twoShotStaging.promptDirective.isNotBlank()) add(twoShotStaging.promptDirective)
            if (heightContrast.promptDirective.isNotBlank() && primaryCharacters.size >= 2) add(heightContrast.promptDirective)
            if (microExpression.promptDirective.isNotBlank() && !hasExplicitExpressionCue(shot.visualPrompt)) {
                add(microExpression.promptDirective)
            }
            if (detailInsertFocus.promptDirective.isNotBlank()) add(detailInsertFocus.promptDirective)
            if (triadLayering.promptDirective.isNotBlank()) add(triadLayering.promptDirective)
            if (actionBeat.promptDirective.isNotBlank()) add(actionBeat.promptDirective)
            if (eyeLine.promptDirective.isNotBlank()) add(eyeLine.promptDirective)
            val gutterHint = buildGutterTransitionMoodHint(gutterTransition)
            if (gutterHint.isNotEmpty()) add(gutterHint)
            if (!hasPerCharWardrobe && !isTightDetailOrEcu && wardrobeState.promptDirective.isNotBlank()) {
                add(fullUndressWardrobeDirective(wardrobeState, primaryCharacters))
            }
        }
        if (directionNotes.isNotEmpty()) {
            parts += "机位与条漫导演约束：${directionNotes.joinToString("；")}"
        }
        val subject = buildString {
            append("主体画面：")
            append(
                shot.visualPrompt.trim().ifBlank {
                    "表现剧情关键瞬间的漫画单格"
                }
            )
            if (shot.emotionMood.isNotBlank()) {
                append("，情绪氛围：")
                append(shot.emotionMood.trim())
            }
            if (!compactForCloudNl) {
                val narrationContext = shot.narration.trim()
                if (narrationContext.isNotBlank()) {
                    append("，叙事旁白氛围：")
                    append(narrationContext.take(MAX_NARRATION_CONTEXT_CHARS))
                }
                val monologueContext = innerMonologue.trim()
                if (monologueContext.isNotBlank() && monologueContext != narrationContext) {
                    append("，角色内心独白情绪：")
                    append(monologueContext.take(MAX_NARRATION_CONTEXT_CHARS))
                }
            }
        }
        parts += subject

        val suppressedCostumeCharIds = primaryCharacters
            .filter { resolveEffectiveWardrobeState(it, wardrobeState, characterWardrobeStates).suppressesBaseWardrobe }
            .mapTo(mutableSetOf()) { it.id }
        val allPrimarySuppressed = primaryCharacters.isNotEmpty() && suppressedCostumeCharIds.size == primaryCharacters.size
        val effectiveContinuityDirectives = if (allPrimarySuppressed) stripCostumeLines(continuityDirectives) else continuityDirectives

        val slotLabelsByCharId = resolveTwoShotSlotLabels(primaryCharacters, dominantCharacterId, spatialAnchor, twoShotStaging)
        if (activeCharacters.isNotEmpty()) {
            val charEntries = mutableListOf<String>()
            for (char in primaryCharacters) {
                val variant = lookupVariant(char, resolvedCharacterVariants)
                val profile = lookupProfile(char, characterProfiles)
                val perCharWardrobe = lookupCharacterWardrobeState(char, characterWardrobeStates)
                val effectiveCharWardrobe = perCharWardrobe ?: wardrobeState
                val suppressWardrobe = effectiveCharWardrobe.suppressesBaseWardrobe ||
                    shouldSuppressWardrobe(char, effectiveContinuityDirectives, variant, resolvedContinuity)
                charEntries += buildCharacterChineseAnchor(
                    char = char,
                    suppressWardrobe = suppressWardrobe,
                    resolvedVariant = variant,
                    profile = profile,
                    slotLabel = slotLabelsByCharId[char.id].orEmpty(),
                    perCharacterWardrobe = perCharWardrobe,
                    effectiveWardrobe = effectiveCharWardrobe,
                    forceClearVariantWardrobe = effectiveCharWardrobe.suppressesBaseWardrobe,
                    includeFacialIdentity = !isFacelessDetailInsert
                )
            }
            for (minor in minorCharacters) {
                charEntries += buildMinorSilhouetteAnchor(minor)
            }
            parts += "角色外貌与服饰：${charEntries.joinToString("；")}"
        }

        if (!isFacelessDetailInsert && primaryCharacters.size >= 2) {
            parts += buildMultiCharacterIdentityLockChinese(
                characters = primaryCharacters,
                dominantCharacterId = dominantCharacterId,
                spatialAnchor = spatialAnchor,
                twoShotStaging = twoShotStaging
            )
        }

        if (!isFacelessDetailInsert) {
            if (isShotReverseShot(shot, primaryCharacters)) {
                parts += buildShotReverseShotChineseHint()
            } else if (isTwoCharacterCloseEyelineLock(shot, primaryCharacters)) {
                parts += buildTwoCharacterCloseAxisHint()
            }

            val turnaroundHint = if (shot.scale == ShotScale.ECU) "" else buildTurnaroundConsistencyHint(
                characters = primaryCharacters,
                turnaroundCharacterIds = turnaroundCharacterIds,
                continuityDirectives = effectiveContinuityDirectives,
                resolvedCharacterVariants = resolvedCharacterVariants,
                includeOutfit = false,
                ignoreWardrobeDetails = allPrimarySuppressed
            )
            if (turnaroundHint.isNotEmpty()) {
                parts += turnaroundHint
            }
        }

        val structuredContinuityHint = buildStructuredContinuityHint(
            resolvedContinuity = resolvedContinuity,
            activeCharacters = primaryCharacters,
            scene = scene,
            isImageToImage = isImageToImage,
            suppressedCostumeCharIds = suppressedCostumeCharIds,
            suppressAllGlobalCostumes = allPrimarySuppressed,
            includeTierBadge = !compactForCloudNl
        )
        if (structuredContinuityHint.isNotEmpty()) {
            parts += structuredContinuityHint
        } else if (resolvedContinuity == null) {
            val continuityHint = buildContinuityConstraintHint(effectiveContinuityDirectives)
            if (continuityHint.isNotEmpty()) {
                parts += continuityHint
            }
        }

        val winningLight = arbitrateLightingSource(lightingPreset, resolvedContinuity, colorScript, scene)
        val spatialLightingHint = buildSpatialAndLightingHint(
            resolvedContinuity = resolvedContinuity,
            primaryCharacters = primaryCharacters,
            colorScript = colorScript,
            winningLightingSource = winningLight,
            includeAxisStaging = !isTightDetailOrEcu && shot.scale != ShotScale.CU,
            compactForCloudNl = compactForCloudNl
        )
        if (spatialLightingHint.isNotEmpty()) {
            parts += spatialLightingHint
        }

        if (scene != null) {
            val sceneParts = buildList {
                if (!isTightDetailOrEcu && scene.name.isNotBlank()) add(scene.name.trim())
                if (!isTightDetailOrEcu && scene.environmentPrompt.isNotBlank()) add(scene.environmentPrompt.trim())
                if (winningLight == LightingSource.SCENE && scene.lightingStyle.isNotBlank()) {
                    add("布光风格：${scene.lightingStyle.trim()}")
                }
            }
            if (sceneParts.isNotEmpty()) {
                parts += "场景与光线：${sceneParts.joinToString("，")}"
            }
        }
        if (!isTightDetailOrEcu) {
            val anchorHintKeyframe = listOfNotNull(
                sceneSpatialAnchor?.formatPromptHint()?.takeIf { it.isNotBlank() },
                sceneAnchorOverride.trim().takeIf { it.isNotEmpty() }?.let { "本镜空间锚点覆盖：$it" }
            ).joinToString("；")
            if (anchorHintKeyframe.isNotEmpty()) {
                parts += anchorHintKeyframe
            }
        }

        if (winningLight == LightingSource.PRESET && lightingPreset.positiveDirective.isNotBlank()) {
            parts += "顶通系韩漫光影预设（${lightingPreset.label}）：${lightingPreset.positiveDirective}"
        }

        if (!compactForCloudNl && project.visualStyle.isNotBlank()) {
            parts += "视觉画风：${project.visualStyle.trim()}"
        }

        val worldLock = visualStandards?.worldStyleLock?.trim().orEmpty()
        if (worldLock.isNotEmpty()) {
            parts += "世界观考据锁：$worldLock"
        }

        if (!compactForCloudNl) {
            val storyBibleAnchor = sanitizeStoryBibleNotes(project.storyBibleNotes)
            if (storyBibleAnchor.isNotEmpty()) {
                parts += "全书美术与时代设定锚点（Story Bible）：$storyBibleAnchor"
            }
        }

        val charNegatives = collectCharacterNegativeAnchors(primaryCharacters, characterProfiles)
        val antiReclothingNeg = resolveSharedAntiReclothingNegative(
            primaryCharacters = primaryCharacters,
            defaultWardrobe = wardrobeState,
            characterWardrobeStates = characterWardrobeStates
        )
        val combinedNegativeExtras = buildList {
            if (negativePreset.negativeTerms.isNotBlank()) add(negativePreset.negativeTerms)
            if (detailInsertFocus.negativeDirective.isNotBlank()) add(detailInsertFocus.negativeDirective)
            if (lightingPreset.antiDriftNegativeTokens.isNotBlank()) add(lightingPreset.antiDriftNegativeTokens)
            if (antiReclothingNeg.isNotBlank()) add(antiReclothingNeg)
            if (customNegativePrompt.isNotBlank()) add(customNegativePrompt)
            visualStandards?.worldForbiddenTokens?.takeIf { it.isNotBlank() }?.let { add(it) }
            charNegatives.forEach { add(it) }
        }.joinToString(", ")
        val cleanedNegative = mergeNegativePrompts("", combinedNegativeExtras)
        val quality = "细节清晰，造型与画风统一"
        if (includeInlineNegativeClause) {
            val negativeClause = if (cleanedNegative.isNotEmpty()) "，避免元素：$cleanedNegative" else ""
            parts += "画质与约束：$quality，无文字，无字幕，无水印，无Logo，无多余肢体畸变$negativeClause"
        } else if (preserveNoTextConstraint) {
            parts += "画质与约束：$quality，纯画面无文字、无水印、无气泡"
        } else {
            parts += "画质与约束：$quality"
        }
        return parts.joinToString("。")
    }

    fun buildStoryMemorySummary(previousEpisodes: List<Episode>): String {
        if (previousEpisodes.isEmpty()) return ""

        val recentEpisodes = previousEpisodes
            .sortedBy { it.episodeNumber }
            .takeLast(MAX_MEMORY_EPISODES)

        val lines = mutableListOf<String>()
        lines += "【前情提要与跨集剧情记忆（最近${recentEpisodes.size}集）】"
        recentEpisodes.forEach { ep ->
            val safeTitle = ep.title.trim().ifBlank { "第${ep.episodeNumber}集" }
            val safeSynopsis = ep.synopsis.trim().ifBlank { "剧情推进" }
            val line = buildString {
                append("第${ep.episodeNumber}集《$safeTitle》：")
                append(safeSynopsis)
                if (ep.hookEnding.isNotBlank()) {
                    append(" | 伏笔与悬念：")
                    append(ep.hookEnding.trim())
                }
            }
            lines += line
        }
        return lines.joinToString("\n")
    }

    private fun resolveAspectRatio(project: DramaProject): ComicAspectRatio =
        ComicAspectRatio.fromRatio(project.aspectRatio)

    private fun sanitizeStoryBibleNotes(raw: String): String =
        raw.replace(STORY_BIBLE_WHITESPACE_REGEX, " ").trim().take(MAX_STORY_BIBLE_CHARS)

    private fun compileChineseDirectorPrompt(
        project: DramaProject,
        shot: StoryboardShot,
        characters: List<CharacterAsset>,
        scene: SceneAsset?,
        turnaroundCharacterIds: Set<String> = emptySet(),
        continuityDirectives: String = "",
        resolvedCharacterVariants: Map<String, ResolvedCharacterVariant> = emptyMap(),
        resolvedContinuity: ResolvedShotContinuity? = null,
        characterProfiles: Map<String, CharacterContinuityProfile> = emptyMap(),
        visualStandards: ProjectVisualStandards? = null,
        colorScript: ColorScriptPreset? = null,
        isImageToImage: Boolean = false,
        cameraAngle: ShotCameraAngle = ShotCameraAngle.EYE_LEVEL,
        panelRhythm: WebtoonPanelRhythm = WebtoonPanelRhythm.STANDARD,
        lightingPreset: WebtoonLightingPreset = WebtoonLightingPreset.AUTO,
        twoShotStaging: TwoShotStaging = TwoShotStaging.NONE,
        wardrobeState: WardrobeDishevelment = WardrobeDishevelment.NEAT,
        characterWardrobeStates: Map<String, WardrobeDishevelment> = emptyMap(),
        dominantCharacterId: String = "",
        spatialAnchor: TwoShotSpatialAnchor = TwoShotSpatialAnchor.AUTO,
        povMode: ShotPovMode = ShotPovMode.NONE,
        innerMonologue: String = "",
        microExpression: WebtoonMicroExpression = WebtoonMicroExpression.NONE,
        heightContrast: TwoShotHeightContrast = TwoShotHeightContrast.AUTO,
        detailInsertFocus: DetailInsertFocus = DetailInsertFocus.NONE,
        triadLayering: TriadSceneLayering = TriadSceneLayering.NONE,
        compositeLayout: WebtoonCompositeLayout = WebtoonCompositeLayout.NONE,
        insetFocusPrompt: String = "",
        sceneSpatialAnchor: SceneSpatialAnchor? = null,
        sceneAnchorOverride: String = "",
        suppressCompositePromptDirective: Boolean = false,
        compactForCloudNl: Boolean = false,
        actionBeat: WebtoonActionBeat = WebtoonActionBeat.NONE,
        eyeLine: WebtoonEyeLine = WebtoonEyeLine.NONE,
        gutterTransition: WebtoonGutterTransition? = null
    ): String {
        val sections = mutableListOf<String>()
        val aspect = resolveAspectRatio(project)
        val ratio = aspect.ratio
        val primaryCharacters = characters.filter { it.roleTier != CharacterRoleTier.MINOR }
        val minorCharacters = characters.filter { it.roleTier == CharacterRoleTier.MINOR }

        val subjectContent = buildString {
            append(
                shot.visualPrompt.trim().ifBlank {
                    "表现剧情关键瞬间的漫画单格"
                }
            )
            if (shot.emotionMood.isNotBlank()) {
                append("，情绪氛围：")
                append(shot.emotionMood.trim())
            }
            if (!compactForCloudNl) {
                val narrationContext = shot.narration.trim()
                if (narrationContext.isNotBlank()) {
                    append("，叙事旁白氛围：")
                    append(narrationContext.take(MAX_NARRATION_CONTEXT_CHARS))
                }
                val monologueContext = innerMonologue.trim()
                if (monologueContext.isNotBlank() && monologueContext != narrationContext) {
                    append("，角色内心独白情绪：")
                    append(monologueContext.take(MAX_NARRATION_CONTEXT_CHARS))
                }
            }
        }
        sections += "【主体画面】$subjectContent"

        val suppressedCostumeCharIdsDir = primaryCharacters
            .filter { resolveEffectiveWardrobeState(it, wardrobeState, characterWardrobeStates).suppressesBaseWardrobe }
            .mapTo(mutableSetOf()) { it.id }
        val allPrimarySuppressedDir = primaryCharacters.isNotEmpty() && suppressedCostumeCharIdsDir.size == primaryCharacters.size
        val effectiveContinuityDir = if (allPrimarySuppressedDir) stripCostumeLines(continuityDirectives) else continuityDirectives

        val slotLabelsByCharId = resolveTwoShotSlotLabels(primaryCharacters, dominantCharacterId, spatialAnchor, twoShotStaging)
        val characterContent = if (characters.isNotEmpty()) {
            val entries = mutableListOf<String>()
            for (char in primaryCharacters) {
                val variant = lookupVariant(char, resolvedCharacterVariants)
                val profile = lookupProfile(char, characterProfiles)
                val perCharWardrobe = lookupCharacterWardrobeState(char, characterWardrobeStates)
                val effectiveCharWardrobe = perCharWardrobe ?: wardrobeState
                val suppressWardrobe = effectiveCharWardrobe.suppressesBaseWardrobe ||
                    shouldSuppressWardrobe(char, effectiveContinuityDir, variant, resolvedContinuity)
                entries += buildCharacterChineseAnchor(
                    char = char,
                    suppressWardrobe = suppressWardrobe,
                    resolvedVariant = variant,
                    profile = profile,
                    slotLabel = slotLabelsByCharId[char.id].orEmpty(),
                    perCharacterWardrobe = perCharWardrobe,
                    effectiveWardrobe = effectiveCharWardrobe,
                    forceClearVariantWardrobe = effectiveCharWardrobe.suppressesBaseWardrobe
                )
            }
            for (minor in minorCharacters) {
                entries += buildMinorSilhouetteAnchor(minor)
            }
            entries.joinToString("；")
        } else {
            "保持画面主体形象与前后镜头连贯一致"
        }
        sections += "【角色一致性锁定】$characterContent"

        val isFacelessDetailInsert = cameraAngle == ShotCameraAngle.DETAIL_INSERT ||
            detailInsertFocus != DetailInsertFocus.NONE
        val isTightDetailOrEcu = isFacelessDetailInsert || shot.scale == ShotScale.ECU
        if (!isFacelessDetailInsert && primaryCharacters.size >= 2) {
            sections += buildMultiCharacterIdentityLockChinese(
                characters = primaryCharacters,
                dominantCharacterId = dominantCharacterId,
                spatialAnchor = spatialAnchor,
                twoShotStaging = twoShotStaging
            )
        }

        if (!isFacelessDetailInsert) {
            if (isShotReverseShot(shot, primaryCharacters)) {
                sections += "【正反打机位轴线】${buildShotReverseShotChineseHint()}"
            } else if (isTwoCharacterCloseEyelineLock(shot, primaryCharacters)) {
                sections += "【正反打机位轴线】${buildTwoCharacterCloseAxisHint()}"
            }
        }

        val turnaroundHint = if (isFacelessDetailInsert) "" else buildTurnaroundConsistencyHint(
            characters = primaryCharacters,
            turnaroundCharacterIds = turnaroundCharacterIds,
            continuityDirectives = effectiveContinuityDir,
            resolvedCharacterVariants = resolvedCharacterVariants,
            includeOutfit = false,
            ignoreWardrobeDetails = allPrimarySuppressedDir
        )
        if (turnaroundHint.isNotEmpty()) {
            sections += "【角色三视图多角度锚定】$turnaroundHint"
        }

        val structuredContinuityHint = buildStructuredContinuityHint(
            resolvedContinuity = resolvedContinuity,
            activeCharacters = primaryCharacters,
            scene = scene,
            isImageToImage = isImageToImage,
            suppressedCostumeCharIds = suppressedCostumeCharIdsDir,
            suppressAllGlobalCostumes = allPrimarySuppressedDir,
            includeTierBadge = !compactForCloudNl
        )
        if (structuredContinuityHint.isNotEmpty()) {
            sections += "【跨集连续性约束】$structuredContinuityHint"
        } else if (resolvedContinuity == null) {
            val continuityHint = buildContinuityConstraintHint(effectiveContinuityDir)
            if (continuityHint.isNotEmpty()) {
                sections += "【跨集连续性约束】$continuityHint"
            }
        }

        val winningDirectorLight = arbitrateLightingSource(lightingPreset, resolvedContinuity, colorScript, scene)
        val spatialLightingHint = buildSpatialAndLightingHint(
            resolvedContinuity = resolvedContinuity,
            primaryCharacters = primaryCharacters,
            colorScript = colorScript,
            winningLightingSource = winningDirectorLight,
            includeAxisStaging = !isTightDetailOrEcu && shot.scale != ShotScale.CU,
            compactForCloudNl = compactForCloudNl
        )
        if (spatialLightingHint.isNotEmpty()) {
            sections += "【光源与轴线约束】$spatialLightingHint"
        }

        val sceneContent = if (scene != null) {
            val sceneParts = buildList {
                if (!isTightDetailOrEcu && scene.name.isNotBlank()) add(scene.name.trim())
                if (!isTightDetailOrEcu && scene.environmentPrompt.isNotBlank()) add(scene.environmentPrompt.trim())
                if (winningDirectorLight == LightingSource.SCENE && scene.lightingStyle.isNotBlank()) {
                    add("布光：${scene.lightingStyle.trim()}")
                }
            }
            sceneParts.joinToString("，").ifBlank {
                if (isTightDetailOrEcu) "柔焦氛围光影背景" else "符合剧情氛围的场景细节与光影"
            }
        } else {
            if (isTightDetailOrEcu) "柔焦氛围光影背景" else "符合剧情氛围的场景细节与光影"
        }
        sections += "【场景与布光】$sceneContent"
        if (!isTightDetailOrEcu) {
            val anchorHintDirector = listOfNotNull(
                sceneSpatialAnchor?.formatPromptHint()?.takeIf { it.isNotBlank() },
                sceneAnchorOverride.trim().takeIf { it.isNotEmpty() }?.let { "本镜空间锚点覆盖：$it" }
            ).joinToString("；")
            if (anchorHintDirector.isNotEmpty()) {
                sections += "【场景空间锚点】$anchorHintDirector"
            }
        }

        val angleSuffix = if (cameraAngle != ShotCameraAngle.EYE_LEVEL) "，机位：${cameraAngle.label}" else ""
        val rhythmSuffix = if (panelRhythm != WebtoonPanelRhythm.STANDARD) "，条漫格高：${panelRhythm.label}" else ""
        sections += "【景别与画幅】${shot.scale.label}$angleSuffix$rhythmSuffix，画幅${ratio}"

        val hasPerCharWardrobe = primaryCharacters.any { lookupCharacterWardrobeState(it, characterWardrobeStates) != null }
        val directionDirectives = buildList {
            if (cameraAngle.promptDirective.isNotBlank()) add(cameraAngle.promptDirective)
            if (povMode.promptDirective.isNotBlank()) add(povMode.promptDirective)
            val skipCompactBeatTopWhitespace = isTightDetailOrEcu && panelRhythm == WebtoonPanelRhythm.COMPACT_BEAT
            if (!skipCompactBeatTopWhitespace && panelRhythm.promptDirective.isNotBlank()) add(panelRhythm.promptDirective)
            if (!suppressCompositePromptDirective && compositeLayout.promptDirective.isNotBlank()) {
                val insetExtra = insetFocusPrompt.trim().takeIf { it.isNotEmpty() }?.let { "（小插格/副格聚焦：$it）" }.orEmpty()
                add("${compositeLayout.promptDirective}$insetExtra")
            }
            if (twoShotStaging.promptDirective.isNotBlank()) add(twoShotStaging.promptDirective)
            if (heightContrast.promptDirective.isNotBlank() && primaryCharacters.size >= 2) add(heightContrast.promptDirective)
            if (microExpression.promptDirective.isNotBlank() && !hasExplicitExpressionCue(shot.visualPrompt)) {
                add(microExpression.promptDirective)
            }
            if (detailInsertFocus.promptDirective.isNotBlank()) add(detailInsertFocus.promptDirective)
            if (triadLayering.promptDirective.isNotBlank()) add(triadLayering.promptDirective)
            if (actionBeat.promptDirective.isNotBlank()) add(actionBeat.promptDirective)
            if (eyeLine.promptDirective.isNotBlank()) add(eyeLine.promptDirective)
            val gutterHint = buildGutterTransitionMoodHint(gutterTransition)
            if (gutterHint.isNotEmpty()) add(gutterHint)
            if (!hasPerCharWardrobe && !isTightDetailOrEcu && wardrobeState.promptDirective.isNotBlank()) {
                add(fullUndressWardrobeDirective(wardrobeState, primaryCharacters))
            }
        }
        if (directionDirectives.isNotEmpty()) {
            sections += "【机位角度与条漫节奏】${directionDirectives.joinToString("；")}"
        }

        if (winningDirectorLight == LightingSource.PRESET && lightingPreset.positiveDirective.isNotBlank()) {
            sections += "【顶通系韩漫光影预设（${lightingPreset.label}）】${lightingPreset.positiveDirective}"
        }

        val styleContent = project.visualStyle.trim().ifBlank { "漫画单格，造型统一，层次清晰" }
        sections += "【风格】$styleContent"

        val worldLock = visualStandards?.worldStyleLock?.trim().orEmpty()
        if (worldLock.isNotEmpty()) {
            sections += "【世界观考据锁】$worldLock"
        }

        val storyBibleAnchor = sanitizeStoryBibleNotes(project.storyBibleNotes).let {
            if (compactForCloudNl) it.take(180) else it
        }
        if (storyBibleAnchor.isNotEmpty()) {
            sections += "【全书美术与时代设定锚点（Story Bible）】$storyBibleAnchor"
        }

        return sections.joinToString("\n")
    }

    private fun isShotReverseShot(
        shot: StoryboardShot,
        activeCharacters: List<CharacterAsset>
    ): Boolean = activeCharacters.size >= 2 && shot.scale == ShotScale.OTS

    private fun isTwoCharacterCloseEyelineLock(
        shot: StoryboardShot,
        activeCharacters: List<CharacterAsset>
    ): Boolean = activeCharacters.size >= 2 && (shot.scale == ShotScale.CU || shot.scale == ShotScale.ECU)

    private fun buildShotReverseShotChineseHint(): String =
        "180°轴线正反打构图：保持视线方向连贯不越轴，前景虚化肩背与后景正脸情绪对比"

    private fun buildTwoCharacterCloseAxisHint(): String =
        "180°轴线双人近景正反打：保持双方视线互为镜像不越轴，确保对视方向连贯"

    private fun resolveActiveCharacters(
        shot: StoryboardShot,
        characters: List<CharacterAsset>
    ): List<CharacterAsset> {
        if (characters.isEmpty()) return emptyList()
        val requestedIds = shot.characterIds.map { it.trim() }.filter { it.isNotBlank() }.distinct()
        if (requestedIds.isEmpty()) return emptyList()
        val byId = characters.associateBy { it.id }
        return requestedIds.mapNotNull { byId[it] }
    }

    private fun buildCharacterChineseAnchor(
        char: CharacterAsset,
        suppressWardrobe: Boolean = false,
        resolvedVariant: ResolvedCharacterVariant? = null,
        profile: CharacterContinuityProfile? = null,
        slotLabel: String = "",
        perCharacterWardrobe: WardrobeDishevelment? = null,
        effectiveWardrobe: WardrobeDishevelment = perCharacterWardrobe ?: WardrobeDishevelment.NEAT,
        forceClearVariantWardrobe: Boolean = effectiveWardrobe.suppressesBaseWardrobe,
        includeFacialIdentity: Boolean = true
    ): String = buildString {
        if (slotLabel.isNotBlank()) {
            append("[$slotLabel] ")
        }
        append(char.name.trim().ifBlank { "未命名角色" })
        if (char.roleTag.isNotBlank()) {
            append("（")
            append(char.roleTag.trim())
            append("）")
        }
        if (includeFacialIdentity) {
            val immutableAnchor = profile?.immutableIdentityAnchor?.trim().orEmpty()
            if (immutableAnchor.isNotEmpty()) {
                // Zero paraphrasing: inject immutable identity anchor verbatim.
                append("，身份不变量：")
                append(immutableAnchor)
            }
            val trimmedAppearance = char.appearancePrompt.trim()
            if (trimmedAppearance.isNotEmpty() &&
                trimmedAppearance != immutableAnchor &&
                (immutableAnchor.isEmpty() || !immutableAnchor.contains(trimmedAppearance))
            ) {
                append("，外貌：")
                append(trimmedAppearance)
            }
            if (resolvedVariant != null && resolvedVariant.appearanceDelta.isNotBlank() &&
                resolvedVariant.appearanceDelta.trim() !in char.appearancePrompt) {
                append("，外观变化/阶段：")
                append(resolvedVariant.appearanceDelta.trim())
            }
        }
        if (forceClearVariantWardrobe) {
            append("，服饰状态锁：${effectiveWardrobe.shortBadge}（已清空基础服饰锚点，仅按当前可见着装/皮肤状态绘制，严禁画回原衣物）")
            if (effectiveWardrobe == WardrobeDishevelment.FULLY_UNDRESSED) {
                append("，${fullUndressWardrobePhrase(char)}")
            }
        } else if (resolvedVariant != null && resolvedVariant.wardrobeOverride.isNotBlank()) {
            append("，当前覆盖服饰：")
            append(resolvedVariant.wardrobeOverride.trim())
        } else if (!suppressWardrobe) {
            if (char.wardrobePrompt.isNotBlank() && !char.hasReplacementOutfit() &&
                char.wardrobePrompt.trim() !in char.outfitState) {
                append("，服饰：")
                append(char.wardrobePrompt.trim())
            }
            if (char.outfitState.isNotBlank()) {
                append("，当前着装/连续性状态：")
                append(char.outfitState.trim())
            }
        }
        if (profile != null) {
            if (profile.dominantHand.equals("LEFT", ignoreCase = true)) {
                append("，惯用手：左手")
            }
            val vfxColor = profile.signatureVfxColor.trim()
            if (vfxColor.isNotEmpty()) {
                append("，招牌特效色：")
                append(vfxColor)
            }
        }
        if (perCharacterWardrobe != null) {
            if (perCharacterWardrobe == WardrobeDishevelment.NEAT) {
                append("，个人仪态：衣着穿戴整洁完好无散乱")
            } else if (perCharacterWardrobe.promptDirective.isNotBlank()) {
                append("，个人仪态：")
                append(
                    if (perCharacterWardrobe == WardrobeDishevelment.FULLY_UNDRESSED) {
                        fullUndressWardrobePhrase(char)
                    } else {
                        perCharacterWardrobe.promptDirective
                    }
                )
            }
        }
    }

    private fun resolveEffectiveSpatialAnchor(
        spatialAnchor: TwoShotSpatialAnchor,
        twoShotStaging: TwoShotStaging
    ): TwoShotSpatialAnchor {
        if (spatialAnchor != TwoShotSpatialAnchor.AUTO) return spatialAnchor
        return when (twoShotStaging) {
            TwoShotStaging.OVER_DOMINANT -> TwoShotSpatialAnchor.DOMINANT_TOP_RECEPTIVE_BOTTOM
            TwoShotStaging.BACK_HUG -> TwoShotSpatialAnchor.DOMINANT_BACK_RECEPTIVE_FRONT
            TwoShotStaging.WALL_PIN,
            TwoShotStaging.FACE_TO_FACE_CLOSE -> TwoShotSpatialAnchor.DOMINANT_LEFT_RECEPTIVE_RIGHT
            TwoShotStaging.NONE -> TwoShotSpatialAnchor.AUTO
        }
    }

    private fun resolveTwoShotSlotLabels(
        primaryCharacters: List<CharacterAsset>,
        dominantCharacterId: String,
        spatialAnchor: TwoShotSpatialAnchor,
        twoShotStaging: TwoShotStaging
    ): Map<String, String> {
        if (primaryCharacters.size < 2) return emptyMap()
        val effectiveAnchor = resolveEffectiveSpatialAnchor(spatialAnchor, twoShotStaging)
        val cleanDominantId = dominantCharacterId.trim()
        val dominant = resolveDominantCharacter(primaryCharacters, cleanDominantId) ?: primaryCharacters[0]
        val receptive = primaryCharacters.firstOrNull { it.id != dominant.id } ?: primaryCharacters[1]
        val dominantLabel = if (effectiveAnchor != TwoShotSpatialAnchor.AUTO) {
            "主体A·${effectiveAnchor.dominantSlotDirective}"
        } else {
            "主体A·左侧/主位"
        }
        val receptiveLabel = if (effectiveAnchor != TwoShotSpatialAnchor.AUTO) {
            "主体B·${effectiveAnchor.receptiveSlotDirective}"
        } else {
            "主体B·右侧/客位"
        }
        return mapOf(dominant.id to dominantLabel, receptive.id to receptiveLabel)
    }

    private fun buildMultiCharacterIdentityLockChinese(
        characters: List<CharacterAsset>,
        dominantCharacterId: String = "",
        spatialAnchor: TwoShotSpatialAnchor = TwoShotSpatialAnchor.AUTO,
        twoShotStaging: TwoShotStaging = TwoShotStaging.NONE
    ): String {
        val effectiveAnchor = resolveEffectiveSpatialAnchor(spatialAnchor, twoShotStaging)
        val cleanDominantId = dominantCharacterId.trim()
        val dominant = resolveDominantCharacter(characters, cleanDominantId) ?: characters.first()
        val receptive = characters.firstOrNull { it.id != dominant.id } ?: characters.last()
        val domName = dominant.name.trim().ifBlank { "主体A" }
        val recName = receptive.name.trim().ifBlank { "主体B" }
        val spatialClause = if (effectiveAnchor != TwoShotSpatialAnchor.AUTO) {
            "主客位空间槽位锁定：主体A「$domName」与主体B「$recName」严格按上方各自槽位站位与体型比例独立绘制；"
        } else {
            "主客位属性隔离：主体A「$domName」与主体B「$recName」分属独立画面区域；"
        }
        return "【多角色同框身份锁定】本镜头共${characters.size}名角色同框，${spatialClause}严格隔离各自发色、发型、瞳色、服饰与体型比例，禁止串脸、发色互换、服饰串色或肢体融合。"
    }

    private fun fullUndressWardrobePhrase(char: CharacterAsset): String =
        ComfyDanbooruTagCompiler.fullUndressCharacterPhrase("${char.roleTag} ${char.name} ${char.appearancePrompt}")

    private fun fullUndressWardrobeDirective(wardrobe: WardrobeDishevelment, chars: List<CharacterAsset>): String {
        if (wardrobe != WardrobeDishevelment.FULLY_UNDRESSED || chars.isEmpty()) return wardrobe.promptDirective
        val base = "人物全身衣物已完全褪去，完全赤裸不着寸缕，肩颈与锁骨自然裸露，肌肤质感细腻真实，柔和光影勾勒身形曲线"
        return chars.joinToString("；") { "${it.name}：${fullUndressWardrobePhrase(it)}" }
            .let { "$base。$it" }
    }
}
