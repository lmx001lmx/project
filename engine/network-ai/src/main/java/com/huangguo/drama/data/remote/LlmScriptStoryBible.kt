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

internal suspend fun LlmScriptGenerator.extractStoryBibleImpl(
    config: LlmModelConfig,
    title: String,
    genre: DramaGenre,
    sampledNovelText: String,
    budgetGate: (suspend (estimatedCostCny: Double, label: String) -> Unit)? = null
): Result<String> = extractStoryBibleWithNames(
    config, title, genre, sampledNovelText, sampledNovelText, budgetGate
).map { it.text }


internal suspend fun LlmScriptGenerator.extractStoryBibleWithNamesImpl(
    config: LlmModelConfig?,
    title: String,
    genre: DramaGenre,
    sampledNovelText: String,
    sourceText: String,
    budgetGate: (suspend (estimatedCostCny: Double, label: String) -> Unit)? = null,
    existingCharacters: List<CharacterAsset> = emptyList()
): Result<StoryBibleExtraction> {
    val trimmedSample = sampledNovelText.trim()
    fun localResult(): Result<StoryBibleExtraction> {
        val localNames = NovelCharacterNameExtractor.rankedNames(sourceText)
        return Result.success(
            StoryBibleExtraction(
                text = buildLocalStoryBible(title, genre, sourceText, localNames),
                names = localNames,
                local = true
            )
        )
    }
    if (config == null || config.apiKey.isBlank() || config.baseUrl.isBlank() || trimmedSample.isEmpty()) {
        return localResult()
    }

    return try {
        val endpoint = scriptEndpoint(config)

        val boundedSample = if (trimmedSample.length > MAX_STORY_BIBLE_SAMPLE_CHARS) {
            val headLen = (MAX_STORY_BIBLE_SAMPLE_CHARS * 45) / 100
            val midLen = (MAX_STORY_BIBLE_SAMPLE_CHARS * 25) / 100
            val tailLen = MAX_STORY_BIBLE_SAMPLE_CHARS - headLen - midLen
            val midStart = ((trimmedSample.length - midLen) / 2).coerceAtLeast(headLen)
            val head = trimmedSample.take(headLen)
            val mid = trimmedSample.substring(midStart, (midStart + midLen).coerceAtMost(trimmedSample.length))
            val tail = trimmedSample.takeLast(tailLen)
            "$head\n……（前中段略）……\n$mid\n……（中后段略）……\n$tail"
        } else {
            trimmedSample
        }

        val existingCharsBlock = if (existingCharacters.isEmpty()) {
            "无（当前为首次建档）"
        } else {
            existingCharacters.joinToString("\n") { ch ->
                val aliasText = ch.aliases.takeIf { it.isNotEmpty() }?.joinToString("、")?.let { "；别名：$it" }.orEmpty()
                val role = ch.roleTag.trim().ifBlank { "待确认" }
                "- ${ch.name.trim()}（层级：${ch.roleTier.name}；身份：$role$aliasText）"
            }
        }

        val systemPrompt = """
            你是长篇小说漫画改编的世界观总策划。请严格依据小说采样文本提取《故事圣经（Story Bible）》，只输出一个合法 JSON 对象，不要输出 Markdown 代码围栏或思考过程。
            JSON 结构如下：
            {
              "worldSummary": "时代背景、地理空间规则与自然视觉基调（简洁中文）",
              "mainPlot": "原著核心主线推进与伏笔线索（简洁中文）",
              "keyObjects": ["关键道具或信物名称"],
              "newCharacters": [
                {
                  "name": "原文出现的完整正式姓名",
                  "aliases": ["原文中明确指代同一人物的昵称/字号/头衔简称"],
                  "roleTag": "简短身份定位",
                  "tier": "MAIN|SUPPORTING|MINOR",
                  "isNamedIndividual": true,
                  "staticAppearance": "原文描写的稳定外貌特征（年龄、五官、发型、体态；未提及留空）",
                  "dynamicWardrobe": "原文描写的典型服饰造型（未提及留空）",
                  "personalityOrRelation": "性格与主要人物关系（简洁中文）",
                  "evidenceQuote": "直接摘自原文的一句证据短句"
                }
              ],
              "updatedCharacters": [
                {
                  "name": "已有角色列表中的正式姓名",
                  "aliases": ["本段新增的称谓或别名"],
                  "roleTag": "如本段明确了更准确的身份定位可填写，否则留空",
                  "tier": "MAIN|SUPPORTING|MINOR",
                  "isNamedIndividual": true,
                  "staticAppearance": "本段补充的稳定外貌细节，无则留空",
                  "dynamicWardrobe": "本段补充的服饰细节，无则留空",
                  "personalityOrRelation": "本段新增的关系或性格线索，无则留空",
                  "evidenceQuote": "直接摘自原文的一句证据短句"
                }
              ],
              "scenes": [
                {
                  "name": "原文出现的具体地点/场景名",
                  "environmentPrompt": "空间布局与陈设特征",
                  "lightingStyle": "时间与自然光影基调"
                }
              ]
            }
            提取铁律：
            1. 严格区分 newCharacters 与 updatedCharacters：已在“已有角色列表”中的人物（包括通过别名或简称出现）必须放入 updatedCharacters，不得重复放入 newCharacters；
            2. 只收录具有明确姓名的独立人物（isNamedIndividual = true）；路人、黑衣人、侍卫、人群、叙述词或无名配角请过滤掉或标为 tier="MINOR"、isNamedIndividual=false；
            3. 严禁杜撰原著不存在的人物或设定，每个角色必须给出原文可核对的 evidenceQuote；
            4. 无明确姓名或无新增内容时对应数组输出空数组 []。
        """.trimIndent()

        val userPrompt = """
            作品：《${title.trim().ifBlank { "未命名作品" }}》
            题材：${genre.label}
            已有角色列表：
            $existingCharsBlock
            小说采样内容：
            $boundedSample
        """.trimIndent()

        val body = scriptRequestBody(config, config.temperature.toDouble().coerceIn(0.1, 0.5), 3072) {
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

        val resp = postScriptRequest(budgetGate, config, endpoint, body, "故事圣经提炼")
        if (!resp.isSuccessful) {
            throw AdapterException(resp.code, support.extractErrorMessage(resp), resp.body)
        }

        val respJson = resp.parsedJson as? JsonObject
            ?: throw AdapterException(resp.code, "世界观提炼返回非 JSON 对象响应", resp.body)
        val rawContent = extractScriptResponseText(respJson, scriptProtocolFor(config))
        val cleaned = stripReasoningThinkBlocks(rawContent).trim()
        if (cleaned.isBlank()) {
            localResult()
        } else {
            val structured = parseStoryBibleJson(cleaned, sourceText, existingCharacters)
            if (structured != null) {
                Result.success(structured)
            } else {
                // Legacy plain-text LLM reply fallback: do NOT mix regex localNames into remote success.
                val listed = NovelCharacterNameExtractor.namesFromSummary(cleaned, sourceText)
                Result.success(StoryBibleExtraction(cleaned, listed, local = false))
            }
        }
    } catch (ce: CancellationException) {
        throw ce
    } catch (be: BudgetExceededException) {
        Result.failure(be)
    } catch (err: Exception) {
        if (err.isFatalProviderAuthFailure()) Result.failure(err) else localResult()
    }
}

private fun LlmScriptGenerator.parseStoryBibleJson(
    cleaned: String,
    sourceText: String,
    existingCharacters: List<CharacterAsset>
): StoryBibleExtraction? {
    if (!cleaned.contains('{')) return null
    val extracted = extractJsonPayloadWithStatus(cleaned)
    val payload = runCatching {
        lenientJson.decodeFromString<StoryBibleJsonPayload>(extracted.json)
    }.getOrNull() ?: return null
    val hasStructuredSignal = payload.worldSummary.isNotBlank() ||
        payload.mainPlot.isNotBlank() ||
        payload.keyObjects.isNotEmpty() ||
        payload.newCharacters.isNotEmpty() ||
        payload.updatedCharacters.isNotEmpty() ||
        payload.characters.isNotEmpty() ||
        payload.scenes.isNotEmpty()
    if (!hasStructuredSignal) return null

    val normalizedSource = sourceText.replace(STORY_BIBLE_QUOTE_STRIP_REGEX, "").lowercase()
    val existingIndex = CharacterNameMatcher.buildUniqueNameIndex(existingCharacters)
    val existingById = existingCharacters.associateBy { it.id }

    fun isValidCharacterName(name: String): Boolean {
        val trimmed = name.trim()
        if (trimmed.isEmpty() || trimmed.length > 20) return false
        if (trimmed in STORY_BIBLE_INVALID_NAMES) return false
        if (NovelCharacterNameExtractor.isNarrativeFragment(trimmed)) return false
        return true
    }

    fun isEvidenceGrounded(entry: StoryBibleCharacterEntry, name: String, aliases: List<String>, requireInSource: Boolean): Boolean {
        val nameGrounded = CharacterNameMatcher.containsBoundarySafe(sourceText, name, ignoreCase = true) ||
            aliases.any { CharacterNameMatcher.containsBoundarySafe(sourceText, it, ignoreCase = true) }
        val quoteClean = entry.evidenceQuote.replace(STORY_BIBLE_QUOTE_STRIP_REGEX, "").lowercase()
        val quoteGrounded = quoteClean.length >= 4 && normalizedSource.contains(quoteClean)
        if (requireInSource) {
            return nameGrounded || quoteGrounded
        }
        // For updates matching an existing character, accept if either quote/name matches source or quote was omitted.
        return nameGrounded || quoteGrounded || entry.evidenceQuote.isBlank()
    }

    val updatedByKey = LinkedHashMap<String, StoryBibleCharacterEntry>()
    fun recordUpdated(
        canonical: String,
        raw: StoryBibleCharacterEntry,
        rawName: String,
        aliases: List<String>,
        tierOverride: String = raw.tier
    ) {
        val canonKey = normalizeAssetKeyForMatch(canonical)
        if (canonKey.isEmpty()) return
        val extraAliases = CharacterNameMatcher.normalizeAliases(
            canonical,
            aliases + if (normalizeAssetKeyForMatch(rawName) != canonKey) listOf(rawName) else emptyList()
        ).filterNot { NovelCharacterNameExtractor.isNarrativeFragment(it) }
        val normalizedIncoming = raw.copy(name = canonical, tier = tierOverride, aliases = extraAliases)
        val existing = updatedByKey[canonKey]
        if (existing == null) {
            updatedByKey[canonKey] = normalizedIncoming
        } else {
            val prevTier = CharacterRoleTier.fromRaw(existing.tier, fallback = CharacterRoleTier.SUPPORTING)
            val nextTier = CharacterRoleTier.fromRaw(normalizedIncoming.tier, fallback = prevTier)
            val mergedTier = when {
                existing.tier.isBlank() -> normalizedIncoming.tier
                normalizedIncoming.tier.isBlank() -> existing.tier
                nextTier.priority > prevTier.priority -> nextTier.name
                else -> prevTier.name
            }
            updatedByKey[canonKey] = existing.copy(
                aliases = CharacterNameMatcher.normalizeAliases(canonical, existing.aliases + extraAliases)
                    .filterNot { NovelCharacterNameExtractor.isNarrativeFragment(it) },
                roleTag = existing.roleTag.ifBlank { normalizedIncoming.roleTag },
                tier = mergedTier,
                staticAppearance = existing.staticAppearance.ifBlank { normalizedIncoming.staticAppearance },
                dynamicWardrobe = existing.dynamicWardrobe.ifBlank { normalizedIncoming.dynamicWardrobe },
                personalityOrRelation = existing.personalityOrRelation.ifBlank { normalizedIncoming.personalityOrRelation },
                evidenceQuote = existing.evidenceQuote.ifBlank { normalizedIncoming.evidenceQuote }
            )
        }
    }

    payload.updatedCharacters.forEach { raw ->
        val name = raw.name.trim()
        if (!raw.isNamedIndividual || !isValidCharacterName(name)) return@forEach
        val aliases = CharacterNameMatcher.normalizeAliases(name, raw.aliases)
            .filterNot { NovelCharacterNameExtractor.isNarrativeFragment(it) }
        val matchedExistingId = existingIndex[normalizeAssetKeyForMatch(name)]
            ?: aliases.firstNotNullOfOrNull { existingIndex[normalizeAssetKeyForMatch(it)] }
        if (matchedExistingId != null) {
            if (!isEvidenceGrounded(raw, name, aliases, requireInSource = false)) return@forEach
            val canonical = existingById[matchedExistingId]?.name ?: name
            recordUpdated(canonical, raw, name, aliases)
        }
    }

    val cleanedNew = mutableListOf<StoryBibleCharacterEntry>()
    val newSeenKeys = mutableSetOf<String>()
    (payload.newCharacters + payload.characters).forEach { raw ->
        val name = raw.name.trim()
        if (!raw.isNamedIndividual || !isValidCharacterName(name)) return@forEach
        val tier = CharacterRoleTier.fromRaw(raw.tier, fallback = CharacterRoleTier.SUPPORTING)
        if (tier == CharacterRoleTier.MINOR) return@forEach
        val aliases = CharacterNameMatcher.normalizeAliases(name, raw.aliases)
            .filterNot { NovelCharacterNameExtractor.isNarrativeFragment(it) }
        if (!isEvidenceGrounded(raw, name, aliases, requireInSource = true)) return@forEach

        val key = normalizeAssetKeyForMatch(name)
        val existingId = existingIndex[key]
            ?: aliases.firstNotNullOfOrNull { existingIndex[normalizeAssetKeyForMatch(it)] }
        if (existingId != null) {
            // Reroute existing character accidentally emitted in newCharacters to updatedCharacters.
            val canonical = existingById[existingId]?.name ?: name
            recordUpdated(canonical, raw, name, aliases, tierOverride = tier.name)
            return@forEach
        }
        if (key.isEmpty() || !newSeenKeys.add(key)) return@forEach
        cleanedNew.add(raw.copy(name = name, tier = tier.name, aliases = aliases))
    }
    val cleanedUpdated = updatedByKey.values.toList()

    val cleanedScenes = mutableListOf<StoryBibleSceneEntry>()
    val seenSceneKeys = mutableSetOf<String>()
    payload.scenes.forEach { raw ->
        val name = raw.name.trim()
        if (name.length < 2 || name.length > 24) return@forEach
        val key = normalizeAssetKeyForMatch(name)
        if (key.isEmpty() || !seenSceneKeys.add(key)) return@forEach
        cleanedScenes.add(
            raw.copy(
                name = name,
                environmentPrompt = raw.environmentPrompt.trim(),
                lightingStyle = raw.lightingStyle.trim()
            )
        )
    }

    val summaryText = buildString {
        val listedCharacters = (cleanedNew + cleanedUpdated)
        if (listedCharacters.isNotEmpty()) {
            append("【核心人物】")
            append(listedCharacters.joinToString("、") { entry ->
                val tier = CharacterRoleTier.fromRaw(entry.tier, CharacterRoleTier.SUPPORTING)
                val details = buildList {
                    add(tier.label)
                    entry.aliases.takeIf { it.isNotEmpty() }?.let { add("别名：${it.joinToString("/")}") }
                    entry.roleTag.trim().takeIf { it.isNotEmpty() }?.let { add(it) }
                    entry.personalityOrRelation.trim().takeIf { it.isNotEmpty() }?.let { add(it) }
                }.joinToString("；")
                "${entry.name}（$details）"
            })
        } else {
            append("【核心人物】未提及")
        }
        if (payload.worldSummary.isNotBlank()) {
            append("\n【时代与世界观】").append(payload.worldSummary.trim())
        }
        val plotParts = buildList {
            payload.mainPlot.trim().takeIf { it.isNotEmpty() }?.let { add(it) }
            payload.keyObjects.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
                .takeIf { it.isNotEmpty() }?.let { add("关键物件：${it.joinToString("、")}") }
        }
        if (plotParts.isNotEmpty()) {
            append("\n【主线脉络与关键物件】").append(plotParts.joinToString("；"))
        }
    }.trim()

    return StoryBibleExtraction(
        text = summaryText,
        names = cleanedNew.map { it.name }.distinct(),
        local = false,
        newCharacters = cleanedNew,
        updatedCharacters = cleanedUpdated,
        scenes = cleanedScenes
    )
}

private fun LlmScriptGenerator.buildLocalStoryBible(
    title: String,
    genre: DramaGenre,
    sampledNovelText: String,
    detectedNames: List<String>
): String {
    val safeTitle = title.trim().ifBlank { "未命名作品" }
    val eraSetting = when (genre) {
        DramaGenre.ANCIENT_MYSTERY -> "古代历史与悬疑探案背景，青砖古街、府衙公堂与自然烛火夜雨质感"
        DramaGenre.CYBER_SCI_FI -> "近未来科幻世界观，冷峻都市空间与精密科技质感"
        DramaGenre.AI_COMIC -> "幻想与异能世界观，宏大场景层次与鲜明视觉风格"
        DramaGenre.DOMINEERING_CEO -> "现代都市与商业职场背景，写实建筑空间与克制光影"
        DramaGenre.GOD_OF_WAR -> "现代都市与人物成长背景，写实空间调度与沉稳叙事氛围"
        else -> "原著世界观，自然光影与连贯叙事节奏"
    }

    val characterLine = if (detectedNames.isNotEmpty()) {
        detectedNames.take(5).joinToString("、")
    } else {
        "本批未识别到明确姓名，可继续提取后续章节或手动添加角色"
    }

    val excerpt = localStoryExcerpt(sampledNovelText).ifBlank { "原文暂无可摘录内容" }
    return buildString {
        appendLine("【本地规则提取】仅识别部分人物、场景和摘录，请核对原著。")
        appendLine("【作品】《$safeTitle》")
        appendLine("【题材风格参考，非原著设定】${genre.label}：$eraSetting")
        appendLine("【核心人物】$characterLine")
        append("【核心设定与主线】$excerpt")
    }
}

internal fun LlmScriptGenerator.localStoryExcerptImpl(text: String): String = text.lineSequence().map { it.trim() }
    .filterNot { it.isEmpty() || (it.startsWith("第") && it.length <= 24) }
    .take(3).joinToString(" ").let { if (it.length > 180) "${it.take(180)}…" else it }

internal fun LlmScriptGenerator.stripReasoningThinkBlocksImpl(raw: String): String = LlmJsonPayloads.stripReasoningThinkBlocks(raw)
internal fun LlmScriptGenerator.extractJsonPayloadWithStatusImpl(raw: String): ExtractedJsonPayload = LlmJsonPayloads.extractJsonPayloadWithStatus(raw)
internal fun LlmScriptGenerator.extractJsonPayloadImpl(raw: String): String = LlmJsonPayloads.extractJsonPayload(raw)

