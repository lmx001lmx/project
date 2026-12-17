package com.huangguo.drama.data.remote
import com.huangguo.drama.domain.model.ComicAspectRatio

import com.huangguo.drama.data.local.ResolvedCharacterVariant
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.DramaGenre
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.SceneAsset
import com.huangguo.drama.domain.model.ShotScale
import com.huangguo.drama.domain.model.StoryboardShot

data class CompiledShotPrompt(
    val prompt: String,
    val negativePrompt: String
)

object PromptCompiler {

    private const val MAX_MEMORY_EPISODES = 5
    private val NEGATIVE_PROMPT_SPLIT_REGEX = Regex("[,，;；\n]+")
    private const val MAX_NARRATION_CONTEXT_CHARS = 120
    private const val MAX_STORY_BIBLE_CHARS = 600
    private const val MAX_CONTINUITY_DIRECTIVES_CHARS = 800
    private val STORY_BIBLE_WHITESPACE_REGEX = Regex("\\s+")
    private val NON_LIVE_ACTION_STYLE_KEYWORDS = listOf(
        "漫画", "漫剧", "二次元", "动漫", "国漫", "条漫", "页漫", "线稿", "插画", "anime", "comic", "manga", "webtoon"
    )
    private val LIVE_ACTION_STYLE_KEYWORDS = listOf("真人", "实拍", "写实", "live-action", "photoreal")
    private val SHOT_REVERSE_SHOT_SCALES = setOf(ShotScale.OTS, ShotScale.CU, ShotScale.ECU)
    private val COSTUME_DIRECTIVE_LINE_REGEX = Regex(
        """(?:^|[-•]\s*)(?:Costume|COSTUME|服装)\b|Costume\s*\(\s*服装\s*\)""",
        RegexOption.IGNORE_CASE
    )
    private val CONTINUITY_UNIVERSAL_SUBJECTS = setOf(
        "全局", "全员", "通用", "全部", "当前场景", "all", "global", "scene", "general"
    )

    fun isLiveActionProject(project: DramaProject): Boolean {
        val styleLower = project.visualStyle.lowercase()
        if (NON_LIVE_ACTION_STYLE_KEYWORDS.any { it in styleLower }) return false
        if (project.genre == DramaGenre.AI_COMIC && "真人" !in styleLower && "实拍" !in styleLower) return false
        return LIVE_ACTION_STYLE_KEYWORDS.any { it in styleLower }
    }

    fun compileNegativePrompt(
        project: DramaProject,
        customNegativePrompt: String = ""
    ): String {
        val base = if (isLiveActionProject(project)) {
            "3D渲染, CG感, 二次元, 动漫, 塑料磨皮脸, 蜡像质感, 畸变手指, 多余肢体, 串脸, 水印, 字幕, 文字, Logo"
        } else {
            "畸变手指, 多余肢体, 串脸, 画面模糊, 水印, 字幕, 文字, Logo"
        }
        return mergeNegativePrompts(base, customNegativePrompt)
    }

    fun compileShotPrompt(
        project: DramaProject,
        shot: StoryboardShot,
        characters: List<CharacterAsset>,
        scene: SceneAsset? = null,
        customNegativePrompt: String = "",
        turnaroundCharacterIds: Set<String> = emptySet(),
        continuityDirectives: String = "",
        resolvedCharacterVariants: Map<String, ResolvedCharacterVariant> = emptyMap()
    ): CompiledShotPrompt {
        val prompt = compileChineseDirectorPrompt(
            project = project,
            shot = shot,
            characters = resolveActiveCharacters(shot, characters),
            scene = scene,
            turnaroundCharacterIds = turnaroundCharacterIds,
            continuityDirectives = continuityDirectives,
            resolvedCharacterVariants = resolvedCharacterVariants
        )
        val negativePrompt = compileNegativePrompt(
            project = project,
            customNegativePrompt = customNegativePrompt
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
        resolvedCharacterVariants: Map<String, ResolvedCharacterVariant> = emptyMap()
    ): String {
        if (characters.isEmpty() || turnaroundCharacterIds.isEmpty()) return ""
        val normalizedIds = turnaroundCharacterIds.map { it.trim() }.filter { it.isNotEmpty() }.toSet()
        if (normalizedIds.isEmpty()) return ""

        val matched = characters.filter { it.id.trim() in normalizedIds }.distinctBy { it.id.trim() }
        if (matched.isEmpty()) return ""

        val cnTargets = matched.joinToString("、") { char ->
            val displayName = char.name.trim().ifBlank { char.id.trim().ifBlank { "未命名角色" } }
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
        return "多角度三视图一致性锚定（$cnTargets）：严格锁定正面、3/4侧、侧面及背影的面部特征、发型轮廓与服装细节，避免跨机位换脸或服装突变 " +
            "(Multi-angle turnaround consistency lock for $enTargets: strictly preserve facial features, hairstyle, and wardrobe details across front, three-quarter, side profile, and back camera angles; no face swapping or outfit drift)"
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
        val charName = char.name.trim()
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
            if (charName.isNotEmpty() &&
                (subject.equals(charName, ignoreCase = true) ||
                    subject.contains(charName, ignoreCase = true) ||
                    charName.contains(subject, ignoreCase = true))
            ) {
                return true
            }
        }
        return false
    }

    internal fun shouldSuppressWardrobe(
        char: CharacterAsset,
        continuityDirectives: String,
        resolvedVariant: ResolvedCharacterVariant? = null
    ): Boolean {
        if (resolvedVariant != null && resolvedVariant.wardrobeOverride.isNotBlank()) {
            return true
        }
        return shouldSuppressOutfitState(char, continuityDirectives)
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
        customNegativePrompt: String = ""
    ): String {
        val activeCharacters = resolveActiveCharacters(shot, characters)
        val isLiveAction = isLiveActionProject(project)
        val aspect = resolveAspectRatio(project)
        val isSquare = aspect == ComicAspectRatio.SQUARE_1_1
        val ratio = aspect.ratio
        val isLandscape = !isSquare && aspect.isLandscape
        val parts = mutableListOf<String>()

        parts += when {
            !isLiveAction -> "漫画单格，${aspect.displayName}，${shot.scale.label}构图，主体清晰，画面层次分明"
            isSquare -> "静态电影剧照，${ratio}方画幅电影感首帧构图，${shot.scale.label}电影构图，画面定格清晰"
            isLandscape -> "静态电影剧照，${ratio}宽银幕电影感首帧构图（${ratio}电影宽屏首帧构图，${aspect.displayName}），${shot.scale.label}电影构图，画面定格清晰"
            else -> "静态电影剧照，${ratio}竖屏影视首帧构图，${shot.scale.label}人物构图，画面定格清晰"
        }

        val subject = buildString {
            append("主体画面：")
            append(
                shot.visualPrompt.trim().ifBlank {
                    when {
                        !isLiveAction -> "表现剧情关键瞬间的漫画单格"
                        isSquare -> "方画幅电影级真人写实叙事定格画面"
                        isLandscape -> "电影级真人写实叙事定格画面"
                        else -> "竖屏影视核心冲突定格画面"
                    }
                }
            )
            if (shot.emotionMood.isNotBlank()) {
                append("，情绪氛围：")
                append(shot.emotionMood.trim())
            }
            val narrationContext = shot.narration.trim()
            if (narrationContext.isNotBlank()) {
                append("，叙事旁白氛围：")
                append(narrationContext.take(MAX_NARRATION_CONTEXT_CHARS))
            }
        }
        parts += subject

        if (activeCharacters.isNotEmpty()) {
            val charDesc = activeCharacters.joinToString("；") { char ->
                val variant = lookupVariant(char, resolvedCharacterVariants)
                buildCharacterChineseAnchor(
                    char = char,
                    suppressWardrobe = shouldSuppressWardrobe(char, continuityDirectives, variant),
                    resolvedVariant = variant
                )
            }
            parts += "角色外貌与服饰：$charDesc"
        }

        if (activeCharacters.size >= 2) {
            parts += buildMultiCharacterIdentityLockChinese(
                characters = activeCharacters,
                continuityDirectives = continuityDirectives,
                resolvedCharacterVariants = resolvedCharacterVariants
            )
        }

        if (isShotReverseShot(shot, activeCharacters)) {
            parts += buildShotReverseShotChineseHint()
        }

        val turnaroundHint = buildTurnaroundConsistencyHint(
            characters = activeCharacters,
            turnaroundCharacterIds = turnaroundCharacterIds,
            continuityDirectives = continuityDirectives,
            resolvedCharacterVariants = resolvedCharacterVariants
        )
        if (turnaroundHint.isNotEmpty()) {
            parts += turnaroundHint
        }

        val continuityHint = buildContinuityConstraintHint(continuityDirectives)
        if (continuityHint.isNotEmpty()) {
            parts += continuityHint
        }

        if (scene != null) {
            val sceneParts = buildList {
                if (scene.name.isNotBlank()) add(scene.name.trim())
                if (scene.environmentPrompt.isNotBlank()) add(scene.environmentPrompt.trim())
                if (scene.lightingStyle.isNotBlank()) add("布光风格：${scene.lightingStyle.trim()}")
            }
            if (sceneParts.isNotEmpty()) {
                parts += "场景与光线：${sceneParts.joinToString("，")}"
            }
        }

        if (project.visualStyle.isNotBlank()) {
            parts += "视觉画风：${project.visualStyle.trim()}"
        }

        val storyBibleAnchor = sanitizeStoryBibleNotes(project.storyBibleNotes)
        if (storyBibleAnchor.isNotEmpty()) {
            parts += "全书美术与时代设定锚点（Story Bible）：$storyBibleAnchor"
        }

        if (isLiveAction) {
            parts += if (isLandscape) {
                "实拍摄影约束：真人实拍电影质感，${ratio} widescreen cinema framing, 35mm live-action film photography, natural skin texture, realistic cinematic lighting, faithful novel atmosphere，ARRI Alexa 35mm/85mm定焦浅景深，真实皮肤纹理毛孔与自然微表情"
            } else {
                "实拍摄影约束：真人实拍电影质感，ARRI Alexa 35mm/85mm定焦浅景深，真实皮肤纹理毛孔与自然微表情"
            }
        }

        val cleanedNegative = mergeNegativePrompts("", customNegativePrompt)
        val negativeClause = if (cleanedNegative.isNotEmpty()) "，避免元素：$cleanedNegative" else ""
        val quality = if (isLiveAction) "8K电影级细节，真实肌肤质感与景深层次" else "细节清晰，造型与画风统一"
        parts += "画质与约束：$quality，无文字，无字幕，无水印，无Logo，无多余肢体畸变$negativeClause"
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
        resolvedCharacterVariants: Map<String, ResolvedCharacterVariant> = emptyMap()
    ): String {
        val sections = mutableListOf<String>()
        val aspect = resolveAspectRatio(project)
        val isSquare = aspect == ComicAspectRatio.SQUARE_1_1
        val ratio = aspect.ratio
        val isLandscape = !isSquare && aspect.isLandscape
        val isLiveAction = isLiveActionProject(project)

        val subjectContent = buildString {
            append(
                shot.visualPrompt.trim().ifBlank {
                    if (!isLiveAction) {
                        "表现剧情关键瞬间的漫画单格"
                    } else {
                        if (isLandscape || isSquare) "电影级真人写实叙事画面" else "竖屏真人写实叙事画面"
                    }
                }
            )
            if (shot.emotionMood.isNotBlank()) {
                append("，情绪氛围：")
                append(shot.emotionMood.trim())
            }
            val narrationContext = shot.narration.trim()
            if (narrationContext.isNotBlank()) {
                append("，叙事旁白氛围：")
                append(narrationContext.take(MAX_NARRATION_CONTEXT_CHARS))
            }
        }
        sections += "【主体画面】$subjectContent"

        val characterContent = if (characters.isNotEmpty()) {
            characters.joinToString("；") { char ->
                val variant = lookupVariant(char, resolvedCharacterVariants)
                buildCharacterChineseAnchor(
                    char = char,
                    suppressWardrobe = shouldSuppressWardrobe(char, continuityDirectives, variant),
                    resolvedVariant = variant
                )
            }
        } else {
            "保持画面主体形象与前后镜头连贯一致"
        }
        sections += "【角色一致性锁定】$characterContent"

        if (characters.size >= 2) {
            sections += buildMultiCharacterIdentityLockChinese(
                characters = characters,
                continuityDirectives = continuityDirectives,
                resolvedCharacterVariants = resolvedCharacterVariants
            )
        }

        if (isShotReverseShot(shot, characters)) {
            sections += "【正反打机位轴线】${buildShotReverseShotChineseHint()}"
        }

        val turnaroundHint = buildTurnaroundConsistencyHint(
            characters = characters,
            turnaroundCharacterIds = turnaroundCharacterIds,
            continuityDirectives = continuityDirectives,
            resolvedCharacterVariants = resolvedCharacterVariants
        )
        if (turnaroundHint.isNotEmpty()) {
            sections += "【角色三视图多角度锚定】$turnaroundHint"
        }

        val continuityHint = buildContinuityConstraintHint(continuityDirectives)
        if (continuityHint.isNotEmpty()) {
            sections += "【跨集连续性约束】$continuityHint"
        }

        val sceneContent = if (scene != null) {
            val sceneParts = buildList {
                if (scene.name.isNotBlank()) add(scene.name.trim())
                if (scene.environmentPrompt.isNotBlank()) add(scene.environmentPrompt.trim())
                if (scene.lightingStyle.isNotBlank()) add("布光：${scene.lightingStyle.trim()}")
            }
            sceneParts.joinToString("，").ifBlank { "符合剧情氛围的场景细节与光影" }
        } else {
            "符合剧情氛围的场景细节与光影"
        }
        sections += "【场景与布光】$sceneContent"

        sections += "【景别与画幅】${shot.scale.label}，画幅${ratio}"

        val styleContent = project.visualStyle.trim().ifBlank {
            when {
                !isLiveAction -> "漫画单格，造型统一，层次清晰"
                isSquare -> "电影级真人写实方画幅质感"
                isLandscape -> "电影级真人写实宽屏长片质感"
                else -> "电影级写实竖屏影视质感"
            }
        }
        sections += "【风格】$styleContent"

        val storyBibleAnchor = sanitizeStoryBibleNotes(project.storyBibleNotes)
        if (storyBibleAnchor.isNotEmpty()) {
            sections += "【全书美术与时代设定锚点（Story Bible）】$storyBibleAnchor"
        }

        if (isLiveAction) {
            sections += if (isLandscape) {
                "【真人实拍摄影约束】真人实拍电影质感，${ratio} widescreen cinema framing, 35mm live-action film photography, natural skin texture, realistic cinematic lighting, faithful novel atmosphere，ARRI Alexa 35mm/85mm定焦浅景深，真实皮肤纹理毛孔与自然微表情"
            } else {
                "【真人实拍摄影约束】真人实拍电影质感，ARRI Alexa 35mm/85mm定焦浅景深，真实皮肤纹理毛孔与自然微表情"
            }
        }

        return sections.joinToString("\n")
    }

    private fun isShotReverseShot(
        shot: StoryboardShot,
        activeCharacters: List<CharacterAsset>
    ): Boolean = activeCharacters.size >= 2 && shot.scale in SHOT_REVERSE_SHOT_SCALES

    private fun buildShotReverseShotChineseHint(): String =
        "180°轴线正反打构图：保持视线方向连贯不越轴，前景虚化肩背与后景正脸情绪对比"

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
        resolvedVariant: ResolvedCharacterVariant? = null
    ): String = buildString {
        append(char.name.trim().ifBlank { "未命名角色" })
        if (char.roleTag.isNotBlank()) {
            append("（")
            append(char.roleTag.trim())
            append("）")
        }
        if (char.appearancePrompt.isNotBlank()) {
            append("，外貌：")
            append(char.appearancePrompt.trim())
        }
        if (resolvedVariant != null && resolvedVariant.appearanceDelta.isNotBlank()) {
            append("，外观变化/阶段：")
            append(resolvedVariant.appearanceDelta.trim())
        }
        if (resolvedVariant != null && resolvedVariant.wardrobeOverride.isNotBlank()) {
            append("，当前覆盖服饰：")
            append(resolvedVariant.wardrobeOverride.trim())
        } else if (!suppressWardrobe) {
            if (char.wardrobePrompt.isNotBlank()) {
                append("，服饰：")
                append(char.wardrobePrompt.trim())
            }
            if (char.outfitState.isNotBlank()) {
                append("，当前着装/连续性状态：")
                append(char.outfitState.trim())
            }
        }
    }

    private fun buildMultiCharacterIdentityLockChinese(
        characters: List<CharacterAsset>,
        continuityDirectives: String = "",
        resolvedCharacterVariants: Map<String, ResolvedCharacterVariant> = emptyMap()
    ): String {
        val numbered = characters.mapIndexed { index, char ->
            val variant = lookupVariant(char, resolvedCharacterVariants)
            val suppressWardrobe = shouldSuppressWardrobe(char, continuityDirectives, variant)
            buildString {
                append("${index + 1}. ${char.name.trim().ifBlank { "角色${index + 1}" }}")
                if (char.roleTag.isNotBlank()) {
                    append("（${char.roleTag.trim()}）")
                }
                if (char.appearancePrompt.isNotBlank()) {
                    append("：外貌锚点=${char.appearancePrompt.trim()}")
                }
                val outfitParts = buildList {
                    if (variant != null && variant.appearanceDelta.isNotBlank()) {
                        add("外貌变化=${variant.appearanceDelta.trim()}")
                    }
                    if (variant != null && variant.wardrobeOverride.isNotBlank()) {
                        add("当前覆盖服饰=${variant.wardrobeOverride.trim()}")
                    } else if (!suppressWardrobe) {
                        if (char.outfitState.isNotBlank()) {
                            add("当前服装/造型状态=${char.outfitState.trim()}")
                        }
                        if (char.wardrobePrompt.isNotBlank()) {
                            add("基础着装=${char.wardrobePrompt.trim()}")
                        }
                    }
                }
                if (outfitParts.isNotEmpty()) {
                    append("；")
                    append(outfitParts.joinToString("，"))
                }
            }
        }.joinToString("；")
        return "【多角色同框身份锁定】本镜头共${characters.size}名角色同框，务必严格区分各自面部特征与着装，禁止串脸或特征融合：$numbered"
    }
}
