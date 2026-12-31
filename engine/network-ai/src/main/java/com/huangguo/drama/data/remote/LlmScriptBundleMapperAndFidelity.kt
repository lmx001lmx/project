package com.huangguo.drama.data.remote
import com.huangguo.drama.domain.model.ComicAspectRatio

import com.huangguo.drama.domain.DialogueCheck
import com.huangguo.drama.domain.DialogueStatus
import com.huangguo.drama.domain.NovelFidelityChecker
import com.huangguo.drama.domain.NovelCharacterNameExtractor

import com.huangguo.drama.data.ScriptRequestBudget
import com.huangguo.drama.data.WebtoonBubbleStyle
import com.huangguo.drama.data.WebtoonExtraBubble
import com.huangguo.drama.data.ShotCameraAngle
import com.huangguo.drama.data.ShotDirectionAutoTagger
import com.huangguo.drama.data.ShotImageSettings
import com.huangguo.drama.data.TwoShotHeightContrast
import com.huangguo.drama.data.TwoShotSpatialAnchor
import com.huangguo.drama.data.TwoShotStaging
import com.huangguo.drama.data.DetailInsertFocus
import com.huangguo.drama.data.ShotPovMode
import com.huangguo.drama.data.TriadSceneLayering
import com.huangguo.drama.data.WebtoonLightingPreset
import com.huangguo.drama.data.WebtoonMicroExpression
import com.huangguo.drama.data.WebtoonTensionArcPreset
import com.huangguo.drama.data.WardrobeDishevelment
import com.huangguo.drama.data.WebtoonPanelRhythm
import com.huangguo.drama.data.estimateModelRequestCny
import com.huangguo.drama.domain.model.ToptoonScriptRules
import com.huangguo.drama.domain.model.WebtoonCloudSafetyTier
import com.huangguo.drama.domain.model.WebtoonActionBeat
import com.huangguo.drama.domain.model.WebtoonCompositeLayout
import com.huangguo.drama.domain.model.WebtoonEyeLine
import com.huangguo.drama.domain.model.WebtoonGutterTransition
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.CharacterNameMatcher
import com.huangguo.drama.domain.model.withScriptDetails
import com.huangguo.drama.domain.model.CharacterRoleTier
import com.huangguo.drama.domain.model.DramaGenre
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.LlmModelConfig
import com.huangguo.drama.agent.AgentExecutionConfig
import com.huangguo.drama.agent.ScriptChatProtocol
import com.huangguo.drama.agent.anthropicMessagesEndpoint
import com.huangguo.drama.agent.extractScriptFinishReason
import com.huangguo.drama.agent.extractScriptResponseText
import com.huangguo.drama.agent.geminiGenerateContentEndpoint
import com.huangguo.drama.agent.inferLlmProviderKind
import com.huangguo.drama.agent.putOpenAiGenerationOptions
import com.huangguo.drama.agent.scriptChatProtocol
import com.huangguo.drama.agent.scriptProviderAuthHeaders
import com.huangguo.drama.agent.toScriptProtocolBody
import kotlinx.serialization.json.JsonObjectBuilder
import com.huangguo.drama.domain.model.SceneAsset
import com.huangguo.drama.domain.model.ShotScale
import com.huangguo.drama.domain.model.ShotStatus
import com.huangguo.drama.domain.model.StoryboardShot
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonNames
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import okio.ByteString.Companion.encodeUtf8
import java.util.UUID
import java.util.logging.Logger
import kotlin.math.round
import kotlin.random.Random

import com.huangguo.drama.data.remote.LlmScriptGenerator.StoryBibleCharacterEntry
import com.huangguo.drama.data.remote.LlmScriptGenerator.StoryBibleSceneEntry
import com.huangguo.drama.data.remote.LlmScriptGenerator.StoryBibleJsonPayload
import com.huangguo.drama.data.remote.LlmScriptGenerator.StoryBibleExtraction
import com.huangguo.drama.data.remote.LlmScriptGenerator.Companion.PANEL_RULES
import com.huangguo.drama.data.remote.LlmScriptGenerator.Companion.logger
import com.huangguo.drama.data.remote.LlmScriptGenerator.Companion.MAX_REMOTE_NOVEL_CHARS
import com.huangguo.drama.data.remote.LlmScriptGenerator.Companion.MAX_STORY_BIBLE_SAMPLE_CHARS
import com.huangguo.drama.data.remote.LlmScriptGenerator.Companion.MAX_CHUNK_HANDOFF_TAIL_CHARS
import com.huangguo.drama.data.remote.LlmScriptGenerator.Companion.MAX_EPISODES_PER_REQUEST
import com.huangguo.drama.data.remote.LlmScriptGenerator.Companion.CHARACTER_NAME_DELIMITER_REGEX
import com.huangguo.drama.data.remote.LlmScriptGenerator.Companion.STORY_BIBLE_QUOTE_STRIP_REGEX
import com.huangguo.drama.data.remote.LlmScriptGenerator.Companion.STORY_BIBLE_INVALID_NAMES
import com.huangguo.drama.data.remote.LlmScriptGenerator.Companion.MAX_TAIL_CONTINUATION_ROUNDS
import com.huangguo.drama.data.remote.LlmScriptGenerator.Companion.DEFAULT_CHARACTER_COLORS
import com.huangguo.drama.data.remote.LlmScriptGenerator.Companion.parseShotDirectionHint
import com.huangguo.drama.data.remote.LlmScriptGenerator.Companion.MAX_SHOTS_PER_CHAPTER
import com.huangguo.drama.data.remote.LlmScriptGenerator.Companion.LONG_CHAPTER_CHUNK_THRESHOLD
import com.huangguo.drama.data.remote.LlmScriptGenerator.Companion.DEFAULT_LONG_CHAPTER_CHUNK_CHARS

internal fun LlmScriptGenerator.mapBundleToDomain(
    projectId: String,
    existingCharacters: List<CharacterAsset>,
    existingScenes: List<SceneAsset> = emptyList(),
    defaultProviderId: String,
    bundle: GeneratedStoryboardBundle,
    usedRemote: Boolean,
    note: String
): ScriptGenerationOutput {
    val existingNameIndex = CharacterNameMatcher.buildUniqueNameIndex(existingCharacters)
    val existingById = existingCharacters.associateBy { it.id }

    val resolvedBundleCharacters = mutableListOf<CharacterAsset>()
    val seenCharKeys = mutableSetOf<String>()
    bundle.characters.forEachIndexed { idx, item ->
        val trimmedName = item.name.trim()
        if (trimmedName.isBlank()) return@forEachIndexed
        val key = normalizeAssetKeyForMatch(trimmedName)
        if (key.isEmpty() || !seenCharKeys.add(key)) return@forEachIndexed
        val normalizedAliases = CharacterNameMatcher.normalizeAliases(trimmedName, item.aliases)

        val reusedId = existingNameIndex[key]
            ?: normalizedAliases.mapNotNull { existingNameIndex[normalizeAssetKeyForMatch(it)] }.distinct().singleOrNull()
            ?: CharacterNameMatcher.resolveUniqueCharacterId(trimmedName, resolvedBundleCharacters)
        val existingIdx = resolvedBundleCharacters.indexOfFirst { it.id == reusedId }
        val reused = resolvedBundleCharacters.getOrNull(existingIdx) ?: reusedId?.let { existingById[it] }
        if (reused != null) {
            val enriched = reused.withScriptDetails(reused.copy(
                name = trimmedName, aliases = normalizedAliases, appearancePrompt = item.appearancePrompt,
                wardrobePrompt = item.wardrobePrompt, roleTag = item.roleTag
            ))
            if (existingIdx < 0) resolvedBundleCharacters.add(enriched) else resolvedBundleCharacters[existingIdx] = enriched
        } else {
            val roleTag = item.roleTag.trim().ifBlank { if (idx == 0) "主角" else "配角" }
            val roleTier = CharacterRoleTier.fromRaw(
                item.roleTier.ifBlank { roleTag },
                fallback = if (idx == 0) CharacterRoleTier.MAIN else CharacterRoleTier.SUPPORTING
            )
            val appearance = item.appearancePrompt.trim()
                .ifBlank { "${trimmedName}，贴合人物设定的五官与神态" }
            val wardrobe = item.wardrobePrompt.trim()
                .ifBlank { "${trimmedName}契合时代背景的服饰" }
            resolvedBundleCharacters.add(
                CharacterAsset(
                    id = "char_${UUID.randomUUID().toString().take(8)}",
                    projectId = projectId,
                    name = trimmedName,
                    roleTag = roleTag,
                    appearancePrompt = appearance,
                    wardrobePrompt = wardrobe,
                    accentColor = DEFAULT_CHARACTER_COLORS[idx % DEFAULT_CHARACTER_COLORS.size],
                    aliases = normalizedAliases,
                    roleTier = roleTier
                )
            )
        }
    }

    val allCharactersForMatching = LinkedHashMap<String, CharacterAsset>().apply {
        existingCharacters.forEach { put(it.id, it) }
        resolvedBundleCharacters.forEach { put(it.id, it) }
    }.values.toList()

    val existingScenesByName = LinkedHashMap<String, SceneAsset>()
    existingScenes.forEach { sc ->
        val key = normalizeAssetKeyForMatch(sc.name)
        if (key.isNotEmpty()) {
            existingScenesByName.putIfAbsent(key, sc)
        }
    }

    val parsedScenes = mutableListOf<SceneAsset>()
    val seenSceneKeys = mutableSetOf<String>()
    bundle.scenes.forEach { item ->
        val trimmedName = item.name.trim()
        if (trimmedName.isBlank()) return@forEach
        val key = normalizeAssetKeyForMatch(trimmedName)
        if (key.isEmpty() || !seenSceneKeys.add(key)) return@forEach
        val reusedScene = existingScenesByName[key]
        if (reusedScene != null) {
            parsedScenes.add(reusedScene)
        } else {
            parsedScenes.add(
                SceneAsset(
                    id = "scene_${UUID.randomUUID().toString().take(8)}",
                    projectId = projectId,
                    name = trimmedName,
                    environmentPrompt = item.environmentPrompt.trim()
                        .ifBlank { "${trimmedName}，空间布局与陈设" },
                    lightingStyle = item.lightingStyle.trim().ifBlank { "场景光影" }
                )
            )
        }
    }

    val allScenesForMatching = LinkedHashMap<String, SceneAsset>().apply {
        existingScenes.forEach { put(it.id, it) }
        parsedScenes.forEach { put(it.id, it) }
    }.values.toList()

    val episodes = mutableListOf<Episode>()
    val shots = mutableListOf<StoryboardShot>()
    val extraBubblesByShotId = mutableMapOf<String, List<WebtoonExtraBubble>>()
    val directionHintsByShotId = mutableMapOf<String, ShotImageSettings>()
    bundle.episodes.forEachIndexed { idx, epItem ->
        val epId = "ep_${UUID.randomUUID().toString().take(8)}"
        val epNum = if (epItem.episodeNumber > 0) epItem.episodeNumber else idx + 1
        episodes.add(
            Episode(
                id = epId,
                projectId = projectId,
                episodeNumber = epNum,
                title = epItem.title.trim().ifBlank { "第${epNum}章" },
                synopsis = epItem.synopsis.trim(),
                hookEnding = epItem.hookEnding.trim(),
                storyMemorySummary = epItem.storyMemorySummary.ifBlank {
                    if (bundle.episodes.size == 1) bundle.storyMemorySummary else ""
                }
            )
        )
        epItem.shots.forEachIndexed { sIdx, sItem ->
            val parsedExtraBubbles = sItem.extraBubbles.mapNotNull { item ->
                val cleanText = item.text.trim()
                if (cleanText.isEmpty()) return@mapNotNull null
                val style = runCatching {
                    WebtoonBubbleStyle.valueOf(item.style.trim().uppercase())
                }.getOrDefault(WebtoonBubbleStyle.STANDARD)
                WebtoonExtraBubble(
                    speaker = item.speaker.trim(),
                    text = cleanText,
                    style = style
                )
            }
            val combinedCharacterNames = buildList {
                if (sItem.characterName.isNotBlank()) add(sItem.characterName.trim())
                parsedExtraBubbles.forEach { if (it.speaker.isNotBlank()) add(it.speaker) }
            }.distinct().joinToString("、")
            val combinedDialogueForMatch = buildList {
                if (sItem.dialogue.isNotBlank()) add(sItem.dialogue)
                parsedExtraBubbles.forEach { add("${it.speaker}：${it.text}") }
            }.joinToString(" ")

            val matchedCharIds = resolveShotCharacterIds(
                characterName = combinedCharacterNames,
                visualPrompt = sItem.visualPrompt,
                characters = allCharactersForMatching,
                dialogue = combinedDialogueForMatch,
                narration = sItem.narration
            )

            val matchedSceneId = resolveSceneId(
                sceneName = sItem.sceneName,
                visualPrompt = sItem.visualPrompt,
                scenes = allScenesForMatching
            )

            val shotId = "shot_${UUID.randomUUID().toString().take(8)}"
            if (parsedExtraBubbles.isNotEmpty()) {
                extraBubblesByShotId[shotId] = parsedExtraBubbles
            }
            val parsedDirectionHint = parseShotDirectionHint(sItem, allCharactersForMatching)
            if (parsedDirectionHint != null) {
                directionHintsByShotId[shotId] = parsedDirectionHint
            }
            shots.add(
                StoryboardShot(
                    id = shotId,
                    episodeId = epId,
                    projectId = projectId,
                    shotIndex = sIdx + 1,
                    scale = runCatching { ShotScale.valueOf(sItem.scale.trim().uppercase()) }
                        .getOrDefault(ShotScale.MS),
                    characterIds = matchedCharIds,
                    visualPrompt = sItem.visualPrompt,
                    dialogue = sItem.dialogue,
                    emotionMood = sItem.emotionMood,
                    providerId = defaultProviderId,
                    status = ShotStatus.DRAFT,
                    sceneId = matchedSceneId,
                    narration = sItem.narration.trim()
                )
            )
        }
    }
    return ScriptGenerationOutput(
        episodes = episodes,
        shots = shots,
        usedRemoteLlm = usedRemote,
        note = note,
        characters = resolvedBundleCharacters,
        scenes = parsedScenes,
        shotExtraBubblesByShotId = extraBubblesByShotId,
        shotDirectionHintsByShotId = directionHintsByShotId
    )
}

internal fun LlmScriptGenerator.resolveShotCharacterIdsImpl(
    characterName: String,
    visualPrompt: String,
    characters: List<CharacterAsset>,
    dialogue: String = "",
    narration: String = ""
): List<String> {
    if (characters.isEmpty()) return emptyList()
    val matched = LinkedHashSet<String>()
    val nameIndex = CharacterNameMatcher.buildUniqueNameIndex(characters)
    val rawCharField = characterName.trim()
    if (rawCharField.isNotEmpty()) {
        val tokens = CHARACTER_NAME_DELIMITER_REGEX
            .split(rawCharField)
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        val normalizedRaw = normalizeAssetKeyForMatch(rawCharField)
        val exactIds = LinkedHashSet<String>()
        nameIndex[normalizedRaw]?.let { exactIds.add(it) }
        tokens.forEach { token ->
            val normToken = normalizeAssetKeyForMatch(token)
            nameIndex[normToken]?.let { exactIds.add(it) }
        }
        if (exactIds.isEmpty()) {
            characters.forEach { ch ->
                val normName = normalizeAssetKeyForMatch(ch.name)
                if (ch.name.isNotBlank() && (
                    rawCharField.equals(ch.name.trim(), ignoreCase = true) ||
                        (normName.isNotEmpty() && normName == normalizedRaw) ||
                        tokens.any { token ->
                            token.equals(ch.name.trim(), ignoreCase = true) ||
                                (normName.isNotEmpty() && normalizeAssetKeyForMatch(token) == normName)
                        }
                    )
                ) {
                    exactIds.add(ch.id)
                }
            }
        }
        if (exactIds.isNotEmpty()) {
            matched.addAll(exactIds)
        } else {
            matched.addAll(
                CharacterNameMatcher.matchCharacterIdsInText(
                    text = rawCharField,
                    characters = characters,
                    minLength = 2,
                    ignoreCase = true
                )
            )
        }
    }
    val combinedText = CharacterNameMatcher.visibleContext(visualPrompt, dialogue)
    if (combinedText.isNotBlank()) {
        matched.addAll(
            CharacterNameMatcher.matchCharacterIdsInText(
                text = combinedText,
                characters = characters,
                minLength = 2,
                ignoreCase = true
            )
        )
    }
    // Only bind narration characters performing visible action; strip memory/mention clauses (e.g. "想起林青芷").
    val visibleNarration = extractVisibleNarrationClauses(narration)
    if (visibleNarration.isNotBlank()) {
        matched.addAll(
            CharacterNameMatcher.matchCharacterIdsInText(
                text = visibleNarration,
                characters = characters,
                minLength = 2,
                ignoreCase = true
            )
        )
    }
    return matched.toList()
}

private fun extractVisibleNarrationClauses(narration: String): String {
    if (narration.isBlank()) return ""
    return narration.split(Regex("""[，。！？；,\n]"""))
        .map { it.trim() }
        .filter { it.isNotEmpty() && !NARRATION_MEMORY_MENTION_REGEX.containsMatchIn(it) }
        .joinToString("，")
}

private val NARRATION_MEMORY_MENTION_REGEX = Regex("""(?:想起|想到|提及|提到|说起|听说|记得|怀念|念着|梦见|以为|猜测|回忆)""")

private fun LlmScriptGenerator.resolveSceneId(
    sceneName: String,
    visualPrompt: String,
    scenes: List<SceneAsset>
): String {
    if (scenes.isEmpty()) return ""
    val target = sceneName.trim()
    val normTarget = normalizeAssetKeyForMatch(target)
    if (target.isNotBlank()) {
        scenes.firstOrNull {
            it.name.equals(target, ignoreCase = true) ||
                (normTarget.isNotEmpty() && normalizeAssetKeyForMatch(it.name) == normTarget)
        }?.let { return it.id }
        scenes.firstOrNull {
            val normScene = normalizeAssetKeyForMatch(it.name)
            it.name.contains(target, ignoreCase = true) ||
                target.contains(it.name, ignoreCase = true) ||
                (normTarget.length >= 2 && normScene.length >= 2 && (normScene.contains(normTarget) || normTarget.contains(normScene)))
        }?.let { return it.id }
    }
    return scenes.firstOrNull { it.name.isNotBlank() && visualPrompt.contains(it.name) }?.id.orEmpty()
}

internal fun LlmScriptGenerator.normalizeAssetKeyForMatch(raw: String): String =
    CharacterNameMatcher.normalizeDedupKey(raw)

internal fun LlmScriptGenerator.buildDefaultOfflineCharacters(
    projectId: String,
    genre: DramaGenre
): List<CharacterAsset> {
    return when (genre) {
        DramaGenre.DOMINEERING_CEO -> listOf(
            CharacterAsset(
                id = "char_${UUID.randomUUID().toString().take(8)}",
                projectId = projectId,
                name = "沈砚舟",
                roleTag = "男主",
                appearancePrompt = "28岁沉稳都市男性，眉目深邃，轮廓立体",
                wardrobePrompt = "黑色修身西装配深色领带",
                accentColor = 0xFFFFB800
            ),
            CharacterAsset(
                id = "char_${UUID.randomUUID().toString().take(8)}",
                projectId = projectId,
                name = "苏晚晴",
                roleTag = "女主",
                appearancePrompt = "24岁清冷倔强女性，明眸沉静，气质脱俗",
                wardrobePrompt = "香槟丝绸礼服外披素色披肩",
                accentColor = 0xFFEC4899
            )
        )
        DramaGenre.ANCIENT_MYSTERY -> listOf(
            CharacterAsset(
                id = "char_${UUID.randomUUID().toString().take(8)}",
                projectId = projectId,
                name = "谢无咎",
                roleTag = "男主",
                appearancePrompt = "26岁玄衣大理寺少卿，眉宇凌厉，眼神深沉",
                wardrobePrompt = "暗纹墨黑飞鱼服配青铜令牌",
                accentColor = 0xFFFFB800
            ),
            CharacterAsset(
                id = "char_${UUID.randomUUID().toString().take(8)}",
                projectId = projectId,
                name = "云璃",
                roleTag = "女主",
                appearancePrompt = "22岁机敏古装奇女子，束发英气，神色沉静",
                wardrobePrompt = "朱红刺绣劲装配玉佩短刃",
                accentColor = 0xFFEA580C
            )
        )
        DramaGenre.CYBER_SCI_FI -> listOf(
            CharacterAsset(
                id = "char_${UUID.randomUUID().toString().take(8)}",
                projectId = projectId,
                name = "林渊",
                roleTag = "男主",
                appearancePrompt = "25岁赛博觉醒黑客，冷峻锐利，眼眸微泛蓝光",
                wardrobePrompt = "机能黑金战术风衣与发光神经接口",
                accentColor = 0xFF06B6D4
            ),
            CharacterAsset(
                id = "char_${UUID.randomUUID().toString().take(8)}",
                projectId = projectId,
                name = "白霜",
                roleTag = "对手",
                appearancePrompt = "26岁财阀安全局冷艳长官，银灰短发，气场凌厉",
                wardrobePrompt = "纯白高领战术制服与全息单片镜",
                accentColor = 0xFF8B5CF6
            )
        )
        DramaGenre.AI_COMIC -> listOf(
            CharacterAsset(
                id = "char_${UUID.randomUUID().toString().take(8)}",
                projectId = projectId,
                name = "陆燃",
                roleTag = "男主",
                appearancePrompt = "19岁国漫高燃少年，碎发飞扬，金瞳炽烈",
                wardrobePrompt = "黑红流光战甲风衣与星纹护腕",
                accentColor = 0xFFFFB800
            ),
            CharacterAsset(
                id = "char_${UUID.randomUUID().toString().take(8)}",
                projectId = projectId,
                name = "洛星河",
                roleTag = "女主",
                appearancePrompt = "19岁银发高冷圣女，长发飘逸，星光环绕",
                wardrobePrompt = "星蓝渐变轻纱礼裙配银色法杖",
                accentColor = 0xFF38BDF8
            )
        )
        else -> listOf(
            CharacterAsset(
                id = "char_${UUID.randomUUID().toString().take(8)}",
                projectId = projectId,
                name = "叶尘",
                roleTag = "男主",
                appearancePrompt = "27岁沉稳青年，目光深邃，气质克制",
                wardrobePrompt = "深色修身风衣与简约配饰",
                accentColor = 0xFFFFB800
            ),
            CharacterAsset(
                id = "char_${UUID.randomUUID().toString().take(8)}",
                projectId = projectId,
                name = "顾明轩",
                roleTag = "配角",
                appearancePrompt = "29岁都市世家子弟，神色倨傲，衣着考究",
                wardrobePrompt = "深酒红西装与腕表",
                accentColor = 0xFFEF4444
            )
        )
    }
}

internal fun LlmScriptGenerator.buildDefaultOfflineScenes(
    projectId: String,
    genre: DramaGenre
): List<SceneAsset> {
    return when (genre) {
        DramaGenre.DOMINEERING_CEO -> listOf(
            SceneAsset(
                id = "scene_${UUID.randomUUID().toString().take(8)}",
                projectId = projectId,
                name = "顶层落地窗办公室",
                environmentPrompt = "高层建筑顶层办公室，整面落地玻璃俯瞰城市夜景，简洁深色办公桌与现代陈设",
                lightingStyle = "冷青城市夜景逆光与室内暖光自然平衡"
            ),
            SceneAsset(
                id = "scene_${UUID.randomUUID().toString().take(8)}",
                projectId = projectId,
                name = "水晶宴会大厅",
                environmentPrompt = "挑高水晶吊灯宴会厅，大理石长廊与宽阔主厅，前后景层次分明",
                lightingStyle = "暖金主光配合柔和环境轮廓光"
            )
        )
        DramaGenre.ANCIENT_MYSTERY -> listOf(
            SceneAsset(
                id = "scene_${UUID.randomUUID().toString().take(8)}",
                projectId = projectId,
                name = "雨夜朱雀古街",
                environmentPrompt = "青石板湿润反光的古代长安长街，檐下红灯笼随风摇曳，薄雾弥漫的雕花楼阁",
                lightingStyle = "冷蓝夜雨月光与猩红灯笼暖光交织"
            ),
            SceneAsset(
                id = "scene_${UUID.randomUUID().toString().take(8)}",
                projectId = projectId,
                name = "大理寺密卷公堂",
                environmentPrompt = "庄严肃穆的古风木质公堂，高悬明镜匾额，案几上陈列密卷烛台与青铜法器",
                lightingStyle = "摇曳烛火暖橙顶光与深邃暗影对比"
            )
        )
        DramaGenre.CYBER_SCI_FI -> listOf(
            SceneAsset(
                id = "scene_${UUID.randomUUID().toString().take(8)}",
                projectId = projectId,
                name = "霓虹雨夜核心算力塔",
                environmentPrompt = "未来赛博都市高空连廊，巨型全息投影与悬浮数据矩阵，雨水打在金属护栏上泛起冷光",
                lightingStyle = "赛博青紫霓虹与冷白全息扫描光束"
            ),
            SceneAsset(
                id = "scene_${UUID.randomUUID().toString().take(8)}",
                projectId = projectId,
                name = "地下反抗军全息指挥室",
                environmentPrompt = "硬核工业风地下掩体，环绕式量子终端屏幕与漂浮星图模型，金属管线交错",
                lightingStyle = "深蓝冷色调底光配琥珀警报高亮"
            )
        )
        DramaGenre.AI_COMIC -> listOf(
            SceneAsset(
                id = "scene_${UUID.randomUUID().toString().take(8)}",
                projectId = projectId,
                name = "浮空秘境广场",
                environmentPrompt = "云海之上的宏伟玄幻浮空石台，古老符文阵法闪烁微光，远景可见断裂神殿与流云",
                lightingStyle = "史诗丁达尔自然光与暮紫天际线"
            ),
            SceneAsset(
                id = "scene_${UUID.randomUUID().toString().take(8)}",
                projectId = projectId,
                name = "星辉次元神殿",
                environmentPrompt = "星河穹顶下的琉璃立柱神殿，悬浮水晶法阵与流动星尘，空间纵深感强",
                lightingStyle = "星蓝流光与金色微粒自然过渡"
            )
        )
        else -> listOf(
            SceneAsset(
                id = "scene_${UUID.randomUUID().toString().take(8)}",
                projectId = projectId,
                name = "雨夜大厦正门",
                environmentPrompt = "现代都市建筑正门广场，细雨映出湿润地面倒影，广场远近层次分明",
                lightingStyle = "冷青夜色与暖色门廊灯光自然对比"
            ),
            SceneAsset(
                id = "scene_${UUID.randomUUID().toString().take(8)}",
                projectId = projectId,
                name = "高层议事大厅",
                environmentPrompt = "宽敞沉稳的现代议事大厅，长桌与巨幅落地窗，层次分明的空间布局",
                lightingStyle = "自然顶光与柔和阴影"
            )
        )
    }
}

internal fun LlmScriptGenerator.buildStructuredOfflineScriptImpl(
    projectId: String,
    title: String,
    genre: DramaGenre,
    premise: String,
    characters: List<CharacterAsset>,
    episodeCount: Int,
    shotsPerEpisode: Int,
    defaultProviderId: String,
    note: String,
    aspectRatio: String = ComicAspectRatio.PORTRAIT_3_4.ratio,
    visualStyle: String = ""
): ScriptGenerationOutput {
    val aspect = ComicAspectRatio.fromRatio(aspectRatio)
    val generatedCharacters = if (characters.isEmpty()) {
        buildDefaultOfflineCharacters(projectId, genre)
    } else {
        emptyList()
    }
    val activeCharacters = if (characters.isNotEmpty()) characters else generatedCharacters
    val generatedScenes = buildDefaultOfflineScenes(projectId, genre)

    val leadName = activeCharacters.firstOrNull()?.name ?: "主角"
    val foilName = activeCharacters.getOrNull(1)?.name ?: "同行人物"
    val leadId = activeCharacters.firstOrNull()?.id
    val foilId = activeCharacters.getOrNull(1)?.id
    val safeTitle = title.trim().ifBlank { "本作品" }
    val rawPremise = premise.trim().ifBlank { safeTitle }

    val safeEpCount = episodeCount.coerceIn(1, MAX_EPISODES_PER_REQUEST)
    val totalShotsInEp = shotsPerEpisode.coerceIn(1, MAX_SHOTS_PER_CHAPTER)
    val episodeSegments = segmentNovelText(rawPremise, safeEpCount)

    val episodes = mutableListOf<Episode>()
    val shots = mutableListOf<StoryboardShot>()

    for (epIdx in 1..safeEpCount) {
        val epId = "ep_${UUID.randomUUID().toString().take(8)}"
        val epSegment = episodeSegments.getOrElse(epIdx - 1) { rawPremise }
        val epTitle = extractFaithfulSegmentTitle(epSegment, epIdx)
        val epSynopsis = buildObjectiveChapterSynopsis(epSegment)
        episodes.add(
            Episode(
                id = epId,
                projectId = projectId,
                episodeNumber = epIdx,
                title = epTitle,
                synopsis = epSynopsis,
                hookEnding = "",
                sourceNovelText = epSegment
            )
        )

        val rawPieces = splitChapterIntoFaithfulSegments(epSegment, totalShotsInEp)
        for (sIdx in 0 until totalShotsInEp) {
            val piece = rawPieces.getOrNull(sIdx).orEmpty()
            val (extractedDialogue, preservedNarration) = if (piece.isNotBlank()) {
                extractFaithfulDialogueAndNarration(piece)
            } else {
                "" to epSynopsis
            }
            val hasDialogue = extractedDialogue.isNotBlank()
            val scale = when {
                sIdx == 0 && !hasDialogue -> ShotScale.WS
                hasDialogue -> if (sIdx % 2 == 0) ShotScale.OTS else ShotScale.CU
                sIdx == totalShotsInEp - 1 -> ShotScale.WS
                sIdx % 2 == 1 -> ShotScale.MS
                else -> ShotScale.CU
            }
            val mentionedChars = activeCharacters.filter { ch ->
                ch.name.isNotBlank() && piece.contains(ch.name.trim())
            }
            val charIds = if (mentionedChars.isNotEmpty()) {
                mentionedChars.map { it.id }.distinct()
            } else if (scale == ShotScale.OTS) {
                listOfNotNull(leadId, foilId).distinct()
            } else {
                when (sIdx % 3) {
                    0 -> listOfNotNull(leadId)
                    1 -> listOfNotNull(foilId ?: leadId)
                    else -> listOfNotNull(leadId, foilId).distinct()
                }
            }
            val boundScene = generatedScenes[sIdx % generatedScenes.size]
            val visualBasis = preservedNarration.ifBlank { piece }.ifBlank { epSynopsis }
                .replace(Regex("\\s+"), " ")
                .trim()
                .let { if (it.length > 96) "${it.take(96)}…" else it }
            val actorLabel = if (mentionedChars.isNotEmpty()) {
                mentionedChars.joinToString("、") { it.name }
            } else if (sIdx % 3 == 1) {
                foilName
            } else {
                leadName
            }
            val mood = when {
                sIdx == 0 -> "开篇氛围"
                sIdx == totalShotsInEp - 1 -> "章末余韵"
                hasDialogue -> "人物对白"
                else -> "叙事铺陈"
            }

            shots.add(
                StoryboardShot(
                    id = "shot_${UUID.randomUUID().toString().take(8)}",
                    episodeId = epId,
                    projectId = projectId,
                    shotIndex = sIdx + 1,
                    scale = scale,
                    characterIds = charIds,
                    visualPrompt = "$visualBasis，出镜人物：$actorLabel，场景：${boundScene.name}（${boundScene.lightingStyle}），${panelFraming(aspect, visualStyle)}",
                    dialogue = extractedDialogue,
                    emotionMood = mood,
                            providerId = defaultProviderId,
                    status = ShotStatus.DRAFT,
                    sceneId = boundScene.id,
                    narration = preservedNarration
                )
            )
        }
    }
    return ScriptGenerationOutput(
        episodes = episodes,
        shots = shots,
        usedRemoteLlm = false,
        note = note,
        characters = generatedCharacters,
        scenes = generatedScenes
    )
}

internal suspend fun LlmScriptGenerator.repairMissingFidelityDialoguesImpl(
    config: LlmModelConfig,
    project: DramaProject,
    episode: Episode,
    existingShots: List<StoryboardShot>,
    missingDialogues: List<String>,
    characters: List<CharacterAsset>,
    scenes: List<SceneAsset>,
    lockedShotIds: Set<String> = emptySet(),
    budgetGate: (suspend (estimatedCostCny: Double, label: String) -> Unit)? = null
): List<FidelityDialoguePatch> {
    require(project.id == episode.projectId && existingShots.all {
        it.episodeId == episode.id && it.projectId == project.id
    }) { "原著对白修复章节归属不一致" }
    val orderedShots = existingShots.sortedBy { it.shotIndex }
    val requested = missingDialogues.map { it.trim() }.toSet()
    val checks = NovelFidelityChecker.checkDialogues(
        episode.sourceNovelText.ifBlank { episode.synopsis }, orderedShots, characters
    )
    val candidates = checks.filter {
        it.text in requested &&
            (it.status == DialogueStatus.MISSING || it.status == DialogueStatus.NARRATED)
    }
    val cleanMissing = candidates.map { it.text }
    if (cleanMissing.isEmpty() || orderedShots.isEmpty()) return emptyList()
    fun validated(patches: List<FidelityDialoguePatch>) = sanitizeFidelityPatches(
        patches, orderedShots, characters, lockedShotIds, candidates, episode.id
    )
    if (config.apiKey.isBlank() || config.baseUrl.isBlank()) {
        return validated(buildDeterministicFidelityPatches(
            episode = episode,
            orderedShots = orderedShots,
            missingDialogues = cleanMissing,
            characters = characters,
            scenes = scenes,
            lockedShotIds = lockedShotIds
        ))
    }

    return try {
        val endpoint = scriptEndpoint(config)

        val charNameById = characters.associate { it.id to it.name.trim() }
        val sceneNameById = scenes.associate { it.id to it.name.trim() }
        val compactShotTable = if (orderedShots.isEmpty()) {
            "（当前章节暂无分镜，请使用 INSERT_AFTER 且 targetShotId 置空）"
        } else {
            orderedShots.joinToString("\n") { shot ->
                val lockTag = if (shot.id in lockedShotIds) "LOCKED" else "UNLOCKED"
                val charNames = shot.characterIds.mapNotNull { charNameById[it] }.joinToString("、").ifBlank { "-" }
                val sceneName = sceneNameById[shot.sceneId].orEmpty().ifBlank { "-" }
                val dlgSnippet = shot.dialogue.replace("\n", " ").trim().take(40).ifBlank { "(空)" }
                val visSnippet = shot.visualPrompt.replace("\n", " ").trim().take(48)
                "${shot.id} | #${shot.shotIndex} | [$lockTag] | ${shot.scale.name} | 角色:$charNames | 场景:$sceneName | 对白:$dlgSnippet | 画面:$visSnippet"
            }
        }
        val charCatalog = characters.joinToString("；") { "${it.id}:${it.name}(${it.roleTag})" }
            .ifBlank { "（无预置角色）" }
        val missingBlock = candidates.map { "sourceStart=${it.start}：[${it.start},${it.endExclusive}) ${it.text}" }.joinToString("\n")
        val sourceNovelBlock = buildLocalDialogueContextWindows(
            sourceText = episode.sourceNovelText.trim(),
            missingDialogues = cleanMissing,
            radius = 400
        )

        val systemPrompt = """
            你是长篇小说漫画分镜忠实度修复编剧。
            任务：对照本章原著小说正文，将漏掉的原著关键对白（missingDialogues）按原著叙事先后顺序、以最小改动补齐到现有分镜表中。
            规则：
            1. 只能输出两种 action：`UPDATE_SHOT`（修改未锁定分镜的对白）或 `INSERT_AFTER`（在对应原著时间位置的前置分镜后插入新分镜）。
            2. 严禁对标记为 [LOCKED] 的分镜使用 `UPDATE_SHOT`（可在其后使用 `INSERT_AFTER`）。
            3. 仅选择原著缺句位置和目标分镜。不得生成对白、旁白或其他创作字段。
            4. 仅返回严格 JSON，格式如下：
            {
              "patches": [
                {
                  "action": "UPDATE_SHOT|INSERT_AFTER",
                  "targetShotId": "shot_xxx",
                  "episodeId": "${episode.id}",
                  "sourceStart": 123
                }
              ]
            }
        """.trimIndent()

        val userPrompt = """
            项目：《${project.title}》（${project.genre.label}）
            章节：第${episode.episodeNumber}章 ${episode.title}
            角色表：$charCatalog
            本章原著小说正文：
            $sourceNovelBlock

            现有分镜索引表：
            $compactShotTable

            缺失的原著对白列表（请按原著顺序全部补齐）：
            $missingBlock
        """.trimIndent()

        val body = scriptRequestBody(config, config.temperature.toDouble().coerceIn(0.1, 0.5)) {
            put("messages", buildJsonArray {
                add(buildJsonObject {
                    put("role", "system")
                    put("content", systemPrompt)
                })
                add(buildJsonObject {
                    put("role", "user")
                    put("content", userPrompt)
                })
            })
        }.toString()

        val resp = postScriptRequest(budgetGate, config, endpoint, body, "原著对白忠实度修复")
        if (!resp.isSuccessful) {
            throw AdapterException(resp.code, support.extractErrorMessage(resp), resp.body)
        }

        val respJson = resp.parsedJson as? JsonObject
            ?: throw AdapterException(resp.code, "忠实度对白修复返回非 JSON 响应", resp.body)
        val rawContent = extractScriptResponseText(respJson, scriptProtocolFor(config))
        val extracted = extractJsonPayloadWithStatus(rawContent)
        if (extracted.wasTruncatedRepaired) {
            logger.warning("repairMissingFidelityDialogues: LLM JSON output was truncated and repaired")
        }
        val payload = extracted.json
        if (payload.isBlank()) {
            return validated(buildDeterministicFidelityPatchesImpl(
                episode = episode,
                orderedShots = orderedShots,
                missingDialogues = cleanMissing,
                characters = characters,
                scenes = scenes,
                lockedShotIds = lockedShotIds
            ))
        }

        val parsedPatches = runCatching {
            if (payload.trimStart().startsWith("[")) {
                lenientJson.decodeFromString<List<FidelityDialoguePatch>>(payload)
            } else {
                lenientJson.decodeFromString<FidelityDialoguePatchEnvelope>(payload).patches
            }
        }.getOrNull().orEmpty()

        val validPatches = validated(parsedPatches.filter {
            it.episodeId.isNullOrBlank() || it.episodeId == episode.id
        }.map {
            it.copy(
                episodeId = it.episodeId?.trim()?.takeIf { ep -> ep.isNotEmpty() } ?: episode.id,
                visualPrompt = "",
                narration = "",
                characterIds = emptyList()
            )
        })
        if (validPatches.isNotEmpty() || !extracted.wasTruncatedRepaired) {
            validPatches
        } else {
            validated(buildDeterministicFidelityPatchesImpl(
                episode = episode,
                orderedShots = orderedShots,
                missingDialogues = cleanMissing,
                characters = characters,
                scenes = scenes,
                lockedShotIds = lockedShotIds
            ))
        }
    } catch (ce: CancellationException) {
        throw ce
    } catch (be: BudgetExceededException) {
        throw be
    } catch (err: Exception) {
        if (err.isFatalProviderAuthFailure()) throw err
        emptyList()
    }
}

internal fun LlmScriptGenerator.sanitizeFidelityPatchesImpl(
    rawPatches: List<FidelityDialoguePatch>,
    orderedShots: List<StoryboardShot>,
    characters: List<CharacterAsset>,
    lockedShotIds: Set<String>,
    candidates: List<DialogueCheck>,
    episodeId: String
): List<FidelityDialoguePatch> {
    val validShotIds = orderedShots.filter { it.episodeId == episodeId }.mapTo(hashSetOf()) { it.id }
    val validCharIds = characters.mapTo(hashSetOf()) { it.id }
    val used = hashSetOf<Int>()
    return rawPatches.mapNotNull { patch ->
        val action = patch.action.trim().uppercase()
        if (action != "UPDATE_SHOT" && action != "INSERT_AFTER") return@mapNotNull null
        val resolvedEpisodeId = patch.episodeId?.trim()?.takeIf { it.isNotEmpty() } ?: episodeId
        val hasInvalidTarget = patch.targetShotId !in validShotIds || resolvedEpisodeId != episodeId
        val isLockedUpdate = action == "UPDATE_SHOT" && patch.targetShotId in lockedShotIds
        if (hasInvalidTarget || isLockedUpdate) return@mapNotNull null
        val sanitizedCharIds = patch.characterIds.filter { it in validCharIds }
        val line = patch.dialogue.trim()
        val candidate = if (patch.sourceStart != null) {
            candidates.singleOrNull { item ->
                item.start == patch.sourceStart &&
                    (line.isEmpty() || line == item.text ||
                        line == "「${item.text}」" || line == "“${item.text}”" || line == "\"${item.text}\"")
            }
        } else {
            candidates.firstOrNull { item ->
                item.start !in used &&
                    (line == item.text ||
                        line == "「${item.text}」" || line == "“${item.text}”" || line == "\"${item.text}\"")
            }
        } ?: return@mapNotNull null
        if (!used.add(candidate.start)) return@mapNotNull null
        patch.copy(action = action, dialogue = "「${candidate.text}」", narration = "", sourceStart = candidate.start,
            episodeId = episodeId, characterIds = listOfNotNull(candidate.speakerId?.takeIf { it in validCharIds }).ifEmpty { sanitizedCharIds })
    }.sortedBy { it.sourceStart }
}

internal fun LlmScriptGenerator.buildDeterministicFidelityPatchesImpl(
    episode: Episode,
    orderedShots: List<StoryboardShot>,
    missingDialogues: List<String>,
    characters: List<CharacterAsset>,
    scenes: List<SceneAsset>,
    lockedShotIds: Set<String>
): List<FidelityDialoguePatch> {
    val unlockedShots = orderedShots.filter { it.id !in lockedShotIds }
    val emptyDialogueUnlocked = unlockedShots
        .filter { it.dialogue.isBlank() }
        .toMutableList()
    val defaultAnchorShot = unlockedShots.lastOrNull() ?: orderedShots.lastOrNull()
    val sourceText = episode.sourceNovelText.ifBlank { episode.synopsis }

    // Map each existing shot to its chronological offset in sourceText (when discoverable)
    val shotOffsets = orderedShots.map { shot ->
        shot to locateShotOffsetInSource(shot, sourceText)
    }
    val shotOffsetById = shotOffsets.associate { it.first.id to it.second }

    // Order missing dialogues chronologically according to their appearance in sourceText
    val chronologicallyOrderedMissing = missingDialogues
        .mapIndexed { originalIdx, line ->
            val clean = line.trim()
            val offset = locateDialogueOffsetInSource(clean, sourceText)
            Triple(clean, offset, originalIdx)
        }
        .filter { it.first.isNotEmpty() }
        .sortedWith(
            compareBy<Triple<String, Int, Int>> { if (it.second >= 0) 0 else 1 }
                .thenBy { it.second }
                .thenBy { it.third }
        )

    val patches = mutableListOf<FidelityDialoguePatch>()
    for ((cleanLine, lineOffset, _) in chronologicallyOrderedMissing) {
        val formattedDialogue = if (
            cleanLine.startsWith("「") || cleanLine.startsWith("“") || cleanLine.startsWith("\"")
        ) {
            cleanLine
        } else {
            "「$cleanLine」"
        }

        val inferredCharIds = inferCharactersForDialogue(
            dialogue = cleanLine,
            sourceNovelText = sourceText,
            characters = characters
        )

        val chronologicalAnchor = if (lineOffset >= 0) {
            shotOffsets
                .filter { it.second in 0..lineOffset }
                .maxByOrNull { it.second }
                ?.first
        } else {
            null
        } ?: defaultAnchorShot

        val reusableShot = pickChronologicallyAlignedEmptyShot(
            emptyDialogueUnlocked = emptyDialogueUnlocked,
            lineOffset = lineOffset,
            inferredCharIds = inferredCharIds,
            chronologicalAnchor = chronologicalAnchor,
            shotOffsets = shotOffsets,
            shotOffsetById = shotOffsetById
        )
        if (reusableShot != null) {
            val mergedChars = (reusableShot.characterIds + inferredCharIds).distinct()
            patches.add(
                FidelityDialoguePatch(
                    action = "UPDATE_SHOT",
                    targetShotId = reusableShot.id,
                    dialogue = formattedDialogue,
                    visualPrompt = "",
                    narration = "",
                    characterIds = mergedChars
                )
            )
        } else {

            val anchorId = chronologicalAnchor?.id.orEmpty()
            val anchorSceneName = chronologicalAnchor?.sceneId
                ?.takeIf { it.isNotBlank() }
                ?.let { sid -> scenes.firstOrNull { it.id == sid }?.name }
                ?: scenes.firstOrNull()?.name.orEmpty()
            val speakerNames = inferredCharIds
                .mapNotNull { cid -> characters.firstOrNull { it.id == cid }?.name?.trim() }
                .joinToString("、")
            val visualParts = buildList {
                add(if (speakerNames.isNotEmpty()) "${speakerNames}情绪特写镜头，神情凝重说出关键台词" else "人物情绪特写镜头，目光锐利说出关键台词")
                if (anchorSceneName.isNotEmpty()) {
                    add("场景：$anchorSceneName")
                }
                add("延续相邻分格的光影与视线方向")
            }
            val resolvedChars = inferredCharIds.ifEmpty {
                chronologicalAnchor?.characterIds.orEmpty()
            }
            patches.add(
                FidelityDialoguePatch(
                    action = "INSERT_AFTER",
                    targetShotId = anchorId,
                    dialogue = formattedDialogue,
                    visualPrompt = visualParts.joinToString("，"),
                    narration = "",
                    characterIds = resolvedChars
                )
            )
        }
    }
    return patches
}

private fun LlmScriptGenerator.buildLocalDialogueContextWindows(
    sourceText: String,
    missingDialogues: List<String>,
    radius: Int = 400
): String {
    if (sourceText.isBlank()) return "（未提供本章原文）"
    if (sourceText.length <= 2_400) return sourceText

    val ranges = mutableListOf<IntRange>()
    for (line in missingDialogues) {
        val offset = locateDialogueOffsetInSource(line, sourceText)
        if (offset >= 0) {
            val start = (offset - radius).coerceAtLeast(0)
            val end = (offset + line.length + radius).coerceAtMost(sourceText.length)
            ranges.add(start..end)
        }
    }
    if (ranges.isEmpty()) {
        val head = sourceText.take(1_200)
        val tail = sourceText.takeLast(1_200)
        return "$head\n……（中间略）……\n$tail"
    }

    val sortedRanges = ranges.sortedBy { it.first }
    val merged = mutableListOf<IntRange>()
    for (r in sortedRanges) {
        val last = merged.lastOrNull()
        if (last != null && r.first <= last.last + 80) {
            merged[merged.lastIndex] = last.first..maxOf(last.last, r.last)
        } else {
            merged.add(r)
        }
    }

    val result = StringBuilder()
    for ((idx, range) in merged.withIndex()) {
        if (result.length >= MAX_REMOTE_NOVEL_CHARS) break
        if (idx > 0) result.append("\n……\n")
        val prefix = if (range.first > 0) "……" else ""
        val suffix = if (range.last < sourceText.length) "……" else ""
        result.append("【原文片段${idx + 1}（字位 ${range.first}-${range.last}）】\n")
        result.append(prefix)
        result.append(sourceText.substring(range.first, range.last))
        result.append(suffix)
    }
    return result.toString().take(MAX_REMOTE_NOVEL_CHARS)
}

private fun LlmScriptGenerator.pickChronologicallyAlignedEmptyShot(
    emptyDialogueUnlocked: MutableList<StoryboardShot>,
    lineOffset: Int,
    inferredCharIds: List<String>,
    chronologicalAnchor: StoryboardShot?,
    shotOffsets: List<Pair<StoryboardShot, Int>>,
    shotOffsetById: Map<String, Int>
): StoryboardShot? {
    if (emptyDialogueUnlocked.isEmpty()) return null
    if (lineOffset < 0) return emptyDialogueUnlocked.removeFirstOrNull()

    var bestAnchoredIdx = -1
    var bestAnchoredDist = Int.MAX_VALUE
    for (i in emptyDialogueUnlocked.indices) {
        val candidate = emptyDialogueUnlocked[i]
        val candidateOffset = shotOffsetById[candidate.id] ?: -1
        if (candidateOffset < 0) continue
        val dist = kotlin.math.abs(candidateOffset - lineOffset)
        if (dist > 350) continue
        val lo = minOf(candidateOffset, lineOffset)
        val hi = maxOf(candidateOffset, lineOffset)
        val separatedByAnotherShot = shotOffsets.any { (other, otherOffset) ->
            other.id != candidate.id && otherOffset in (lo + 1) until hi
        }
        if (!separatedByAnotherShot && dist < bestAnchoredDist) {
            bestAnchoredDist = dist
            bestAnchoredIdx = i
        }
    }
    if (bestAnchoredIdx >= 0) {
        return emptyDialogueUnlocked.removeAt(bestAnchoredIdx)
    }

    val unanchoredIdx = emptyDialogueUnlocked.indexOfFirst { candidate ->
        val candidateOffset = shotOffsetById[candidate.id] ?: -1
        if (candidateOffset >= 0) {
            false
        } else {
            val sharesSpeaker = inferredCharIds.isNotEmpty() &&
                candidate.characterIds.any { it in inferredCharIds }
            val indexAligned = chronologicalAnchor == null ||
                candidate.shotIndex >= chronologicalAnchor.shotIndex
            sharesSpeaker || indexAligned
        }
    }
    return if (unanchoredIdx >= 0) emptyDialogueUnlocked.removeAt(unanchoredIdx) else null
}

private fun LlmScriptGenerator.locateDialogueOffsetInSource(dialogue: String, sourceText: String): Int {
    if (dialogue.isBlank() || sourceText.isBlank()) return -1
    val stripped = dialogue.trim().trim('「', '」', '“', '”', '『', '』', '"')
    if (stripped.isEmpty()) return -1
    val exact = sourceText.indexOf(stripped)
    if (exact >= 0) return exact
    if (stripped.length >= 6) {
        return sourceText.indexOf(stripped.take(8))
    }
    return -1
}

private fun LlmScriptGenerator.locateShotOffsetInSource(shot: StoryboardShot, sourceText: String): Int {
    if (sourceText.isBlank()) return -1
    val candidates = listOf(shot.dialogue, shot.narration)
        .map { it.trim().trim('「', '」', '“', '”', '『', '』', '"') }
        .filter { it.length >= 4 }
    for (c in candidates) {
        val idx = sourceText.indexOf(c)
        if (idx >= 0) return idx
        val prefix = c.take(minOf(c.length, 10))
        val pIdx = sourceText.indexOf(prefix)
        if (pIdx >= 0) return pIdx
    }
    return -1
}

private fun LlmScriptGenerator.inferCharactersForDialogue(
    dialogue: String,
    sourceNovelText: String,
    characters: List<CharacterAsset>
): List<String> {
    if (characters.isEmpty()) return emptyList()
    val matched = linkedSetOf<String>()
    val speakerContext = CharacterNameMatcher.stripQuotedSpokenBodies(dialogue)
    if (speakerContext.isNotBlank()) {
        matched.addAll(
            CharacterNameMatcher.matchCharacterIdsInText(
                text = speakerContext,
                characters = characters,
                minLength = 1,
                ignoreCase = false
            )
        )
    }
    if (sourceNovelText.isNotBlank() && dialogue.isNotBlank()) {
        val idx = sourceNovelText.indexOf(dialogue)
        if (idx >= 0) {
            val start = (idx - 24).coerceAtLeast(0)
            val end = (idx + dialogue.length + 24).coerceAtMost(sourceNovelText.length)
            val before = sourceNovelText.substring(start, idx)
            val after = sourceNovelText.substring(idx + dialogue.length, end)
            val surrounding = "$before\n$after"
            val beforeMatch = CharacterNameMatcher.findLastMatchedCharacter(before, characters, ignoreCase = false)
            if (beforeMatch != null) {
                matched.add(beforeMatch.id)
            } else {
                matched.addAll(
                    CharacterNameMatcher.matchCharacterIdsInText(
                        text = surrounding,
                        characters = characters,
                        minLength = 1,
                        ignoreCase = false
                    )
                )
            }
        }
    }
    return matched.toList()
}

