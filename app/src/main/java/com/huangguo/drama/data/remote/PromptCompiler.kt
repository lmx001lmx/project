package com.huangguo.drama.data.remote

import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.DramaGenre
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.SceneAsset
import com.huangguo.drama.domain.model.ShotScale
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.domain.model.VideoProviderType

object PromptCompiler {

    private const val MAX_MEMORY_EPISODES = 5
    private val NON_LIVE_ACTION_STYLE_KEYWORDS = listOf("漫剧", "二次元", "动漫", "anime", "comic")
    private val SHOT_REVERSE_SHOT_SCALES = setOf(ShotScale.OTS, ShotScale.CU, ShotScale.ECU)

    fun isLiveActionProject(project: DramaProject): Boolean {
        if (project.genre == DramaGenre.AI_COMIC) return false
        val styleLower = project.visualStyle.lowercase()
        return NON_LIVE_ACTION_STYLE_KEYWORDS.none { styleLower.contains(it) }
    }

    fun compileNegativePrompt(project: DramaProject): String {
        return if (isLiveActionProject(project)) {
            "3D渲染, CG感, 二次元, 动漫, 塑料磨皮脸, 蜡像质感, 畸变手指, 多余肢体, 串脸, 水印, 字幕, 文字, Logo"
        } else {
            "畸变手指, 多余肢体, 串脸, 画面模糊, 水印, 字幕, 文字, Logo"
        }
    }

    fun compileVideoPrompt(
        providerType: VideoProviderType,
        project: DramaProject,
        shot: StoryboardShot,
        characters: List<CharacterAsset>,
        scene: SceneAsset? = null
    ): String {
        val activeCharacters = resolveActiveCharacters(shot, characters)
        return when (providerType) {
            VideoProviderType.RUNWAY -> compileRunwayPrompt(project, shot, activeCharacters, scene)
            else -> compileChineseDirectorPrompt(providerType, project, shot, activeCharacters, scene)
        }
    }

    fun compileKeyframePrompt(
        project: DramaProject,
        shot: StoryboardShot,
        characters: List<CharacterAsset>,
        scene: SceneAsset? = null
    ): String {
        val activeCharacters = resolveActiveCharacters(shot, characters)
        val isLiveAction = isLiveActionProject(project)
        val parts = mutableListOf<String>()
        val ratio = project.aspectRatio.trim().ifBlank { "9:16" }

        parts += "静态电影剧照，${ratio}竖屏微短剧首帧构图，${shot.scale.label}人物构图，画面定格清晰"

        val subject = buildString {
            append("主体画面：")
            append(shot.visualPrompt.trim().ifBlank { "竖屏微短剧核心冲突定格画面" })
            if (shot.emotionMood.isNotBlank()) {
                append("，情绪氛围：")
                append(shot.emotionMood.trim())
            }
        }
        parts += subject

        if (activeCharacters.isNotEmpty()) {
            val charDesc = activeCharacters.joinToString("；") { char ->
                buildCharacterChineseAnchor(char)
            }
            parts += "角色外貌与服饰：$charDesc"
        }

        if (activeCharacters.size >= 2) {
            parts += buildMultiCharacterIdentityLockChinese(activeCharacters)
        }

        if (isShotReverseShot(shot, activeCharacters)) {
            parts += buildShotReverseShotChineseHint()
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

        if (isLiveAction) {
            parts += "实拍摄影约束：真人实拍电影质感，ARRI Alexa 35mm/85mm定焦浅景深，真实皮肤纹理毛孔与自然微表情"
        }

        parts += "画质与约束：8K电影级细节，真实肌肤质感与景深层次，无文字，无字幕，无水印，无Logo，无多余肢体畸变"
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

    private fun compileRunwayPrompt(
        project: DramaProject,
        shot: StoryboardShot,
        characters: List<CharacterAsset>,
        scene: SceneAsset?
    ): String {
        val segments = mutableListOf<String>()
        val ratio = project.aspectRatio.trim().ifBlank { "9:16" }
        val isLiveAction = isLiveActionProject(project)

        segments += "Cinematic ${shotScaleToEnglish(shot.scale)}, ${shot.cameraMovement.promptHint}, aspect ratio $ratio"

        val subject = buildString {
            append("Subject & Action: ")
            append(shot.visualPrompt.trim().ifBlank { "Vertical micro-drama key conflict scene" })
            if (shot.emotionMood.isNotBlank()) {
                append(" (mood: ")
                append(shot.emotionMood.trim())
                append(")")
            }
        }
        segments += subject

        if (characters.isNotEmpty()) {
            val charDesc = characters.joinToString("; ") { char ->
                buildString {
                    append(char.name.trim().ifBlank { "Unnamed character" })
                    if (char.roleTag.isNotBlank()) {
                        append(" [")
                        append(char.roleTag.trim())
                        append("]")
                    }
                    if (char.appearancePrompt.isNotBlank()) {
                        append(", appearance: ")
                        append(char.appearancePrompt.trim())
                    }
                    if (char.wardrobePrompt.isNotBlank()) {
                        append(", wardrobe: ")
                        append(char.wardrobePrompt.trim())
                    }
                    if (char.outfitState.isNotBlank()) {
                        append(", 当前着装/连续性状态：")
                        append(char.outfitState.trim())
                    }
                }
            }
            segments += "Characters: $charDesc"
        }

        if (characters.size >= 2) {
            segments += buildMultiCharacterIdentityLockEnglish(characters)
        }

        if (isShotReverseShot(shot, characters)) {
            segments += buildShotReverseShotEnglishHint()
        }

        val lightingSegment = if (scene != null) {
            val sceneParts = buildList {
                if (scene.name.isNotBlank()) add(scene.name.trim())
                if (scene.environmentPrompt.isNotBlank()) add(scene.environmentPrompt.trim())
                if (scene.lightingStyle.isNotBlank()) add("lighting: ${scene.lightingStyle.trim()}")
            }
            if (sceneParts.isNotEmpty()) {
                "Environment & Lighting: ${sceneParts.joinToString(", ")}"
            } else {
                "Lighting: high-contrast cinematic dramatic lighting"
            }
        } else {
            "Lighting: high-contrast cinematic dramatic lighting"
        }
        segments += lightingSegment

        if (project.visualStyle.isNotBlank()) {
            segments += "Visual Style: ${project.visualStyle.trim()}"
        }

        if (isLiveAction) {
            segments += "Cinematography: photorealistic live-action cinematography, shot on ARRI Alexa 35mm/85mm prime lens, natural skin pores and subtle micro-expressions, authentic cinematic lighting"
        }

        if (shot.firstFrameUrl.isNotBlank()) {
            segments += "Continuity: strictly preserve character facial features and wardrobe from the first reference frame"
        }

        return segments.joinToString(". ")
    }

    private fun compileChineseDirectorPrompt(
        providerType: VideoProviderType,
        project: DramaProject,
        shot: StoryboardShot,
        characters: List<CharacterAsset>,
        scene: SceneAsset?
    ): String {
        val sections = mutableListOf<String>()
        val ratio = project.aspectRatio.trim().ifBlank { "9:16" }
        val isLiveAction = isLiveActionProject(project)

        val subjectContent = buildString {
            append(shot.visualPrompt.trim().ifBlank { "竖屏微短剧核心冲突画面" })
            if (shot.emotionMood.isNotBlank()) {
                append("，情绪氛围：")
                append(shot.emotionMood.trim())
            }
        }
        sections += "【主体画面】$subjectContent"

        val characterContent = if (characters.isNotEmpty()) {
            characters.joinToString("；") { buildCharacterChineseAnchor(it) }
        } else {
            "保持画面主体形象与前后镜头连贯一致"
        }
        sections += "【角色一致性锁定】$characterContent"

        if (characters.size >= 2) {
            sections += buildMultiCharacterIdentityLockChinese(characters)
        }

        if (isShotReverseShot(shot, characters)) {
            sections += "【正反打机位轴线】${buildShotReverseShotChineseHint()}"
        }

        val sceneContent = if (scene != null) {
            val sceneParts = buildList {
                if (scene.name.isNotBlank()) add(scene.name.trim())
                if (scene.environmentPrompt.isNotBlank()) add(scene.environmentPrompt.trim())
                if (scene.lightingStyle.isNotBlank()) add("布光：${scene.lightingStyle.trim()}")
            }
            sceneParts.joinToString("，").ifBlank { "契合剧情张力的电影级实景与戏剧布光" }
        } else {
            "契合剧情张力的电影级实景与戏剧布光"
        }
        sections += "【场景与布光】$sceneContent"

        sections += "【运镜与景别】${shot.scale.label}，${shot.cameraMovement.label}（${shot.cameraMovement.promptHint}），画幅${ratio}，时长${shot.durationSeconds.coerceAtLeast(1)}秒"

        val styleContent = project.visualStyle.trim().ifBlank { "电影级写实竖屏微短剧质感" }
        sections += "【风格】$styleContent"

        if (isLiveAction) {
            sections += "【真人实拍摄影约束】真人实拍电影质感，ARRI Alexa 35mm/85mm定焦浅景深，真实皮肤纹理毛孔与自然微表情"
        }

        val supportsStrictFirstFrame =
            providerType == VideoProviderType.SEEDANCE || providerType == VideoProviderType.KLING
        if (shot.firstFrameUrl.isNotBlank() && supportsStrictFirstFrame) {
            sections += "严格保持首帧人物五官与服装连贯"
        }

        return sections.joinToString("\n")
    }

    private fun isShotReverseShot(
        shot: StoryboardShot,
        activeCharacters: List<CharacterAsset>
    ): Boolean = activeCharacters.size >= 2 && shot.scale in SHOT_REVERSE_SHOT_SCALES

    private fun buildShotReverseShotChineseHint(): String =
        "180°轴线正反打构图：保持视线方向连贯不越轴，前景虚化肩背与后景正脸情绪对比"

    private fun buildShotReverseShotEnglishHint(): String =
        "180-degree shot-reverse-shot eyeline continuity: maintain consistent eyeline direction without crossing the axis, contrasting blurred foreground shoulder/back with crisp facial emotion"

    private fun resolveActiveCharacters(
        shot: StoryboardShot,
        characters: List<CharacterAsset>
    ): List<CharacterAsset> {
        if (characters.isEmpty()) return emptyList()
        val requestedIds = shot.characterIds.map { it.trim() }.filter { it.isNotBlank() }.distinct()
        if (requestedIds.isEmpty()) return characters
        val byId = characters.associateBy { it.id }
        val matched = requestedIds.mapNotNull { byId[it] }
        return matched.ifEmpty { characters }
    }

    private fun buildCharacterChineseAnchor(char: CharacterAsset): String = buildString {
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
        if (char.wardrobePrompt.isNotBlank()) {
            append("，服饰：")
            append(char.wardrobePrompt.trim())
        }
        if (char.outfitState.isNotBlank()) {
            append("，当前着装/连续性状态：")
            append(char.outfitState.trim())
        }
    }

    private fun buildMultiCharacterIdentityLockChinese(characters: List<CharacterAsset>): String {
        val numbered = characters.mapIndexed { index, char ->
            buildString {
                append("${index + 1}. ${char.name.trim().ifBlank { "角色${index + 1}" }}")
                if (char.roleTag.isNotBlank()) {
                    append("（${char.roleTag.trim()}）")
                }
                if (char.appearancePrompt.isNotBlank()) {
                    append("：外貌锚点=${char.appearancePrompt.trim()}")
                }
                val outfitParts = buildList {
                    if (char.outfitState.isNotBlank()) add("当前服装/造型状态=${char.outfitState.trim()}")
                    if (char.wardrobePrompt.isNotBlank()) add("基础着装=${char.wardrobePrompt.trim()}")
                }
                if (outfitParts.isNotEmpty()) {
                    append("；")
                    append(outfitParts.joinToString("，"))
                }
            }
        }.joinToString("；")
        return "【多角色同框身份锁定】本镜头共${characters.size}名角色同框，务必严格区分各自面部特征与着装，禁止串脸或特征融合：$numbered"
    }

    private fun buildMultiCharacterIdentityLockEnglish(characters: List<CharacterAsset>): String {
        val numbered = characters.mapIndexed { index, char ->
            buildString {
                append("${index + 1}. ${char.name.trim().ifBlank { "Character ${index + 1}" }}")
                if (char.roleTag.isNotBlank()) {
                    append(" [${char.roleTag.trim()}]")
                }
                if (char.appearancePrompt.isNotBlank()) {
                    append(": appearance=${char.appearancePrompt.trim()}")
                }
                val outfitParts = buildList {
                    if (char.outfitState.isNotBlank()) add("outfit_state=${char.outfitState.trim()}")
                    if (char.wardrobePrompt.isNotBlank()) add("wardrobe=${char.wardrobePrompt.trim()}")
                }
                if (outfitParts.isNotEmpty()) {
                    append(", ")
                    append(outfitParts.joinToString(", "))
                }
            }
        }.joinToString("; ")
        return "Multi-Character Identity Lock (${characters.size} characters in frame): strictly preserve distinct facial features and wardrobe for each character, no face swapping or feature blending: $numbered"
    }

    private fun shotScaleToEnglish(scale: ShotScale): String = when (scale) {
        ShotScale.ECU -> "extreme close-up shot"
        ShotScale.CU -> "close-up shot"
        ShotScale.MS -> "medium shot"
        ShotScale.WS -> "wide shot"
        ShotScale.OTS -> "over-the-shoulder shot"
    }
}
