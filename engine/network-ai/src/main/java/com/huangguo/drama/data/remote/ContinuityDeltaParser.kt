package com.huangguo.drama.data.remote

import com.huangguo.drama.data.ContinuityCategory
import com.huangguo.drama.data.ContinuityEntry
import com.huangguo.drama.domain.model.ActiveContinuityState
import com.huangguo.drama.domain.model.ChapterContinuityEvents
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.CharacterContinuityProfile
import com.huangguo.drama.domain.model.CharacterNameMatcher
import com.huangguo.drama.domain.model.ContinuityDeltaEvent
import com.huangguo.drama.domain.model.ContinuityDeltaOp
import com.huangguo.drama.domain.model.ContinuityV2Category
import com.huangguo.drama.domain.model.ForeshadowingEntry
import com.huangguo.drama.domain.model.ForeshadowingStatus
import com.huangguo.drama.domain.model.LightDirection
import com.huangguo.drama.domain.model.PersistenceScope
import com.huangguo.drama.domain.model.ReviewStatus
import com.huangguo.drama.domain.model.SalienceLevel
import com.huangguo.drama.domain.model.SceneAsset
import com.huangguo.drama.domain.model.SceneBlock
import com.huangguo.drama.domain.model.SceneTransitionType
import com.huangguo.drama.domain.model.ShotPriorityTier
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import java.util.UUID

data class ForeshadowingUpdate(
    val action: String, // PLANT / RESOLVE / CUT
    val relatedEntityIds: List<String> = emptyList(),
    val visualCue: String = "",
    val adaptationNote: String = ""
)

data class ParsedContinuityDelta(
    val chapterEvents: ChapterContinuityEvents,
    val foreshadowingUpdates: List<ForeshadowingUpdate> = emptyList()
)

/**
 * Phase A 并行抽取结果容错解析器与防剧透上下文构造器。
 *
 * 严格遵守设计规范第 6.3 节：
 * 1. `visualTag` 硬裁剪至 ≤32 汉字（或 ≤48 ASCII 字符）并去除多余标点；
 * 2. `subjectId` 按角色名/别名/场景名容错对齐，仍无法匹配时降级为 `PENDING_REVIEW`；
 * 3. `confidence < 0.70f` 自动标记 `PENDING_REVIEW`；
 * 4. 所有未知枚举值安全回退默认值，绝不抛出异常阻断整章拆镜；
 * 5. 缺失或非法 JSON 返回 null，并可通过 `buildFallbackChapterEvents` 降级调用旧规则抽取。
 */
object ContinuityDeltaParser {

    const val CONFIDENCE_AUTO_ACCEPT_THRESHOLD = 0.70f
    private const val MAX_VISUAL_TAG_CJK_CHARS = 32
    private const val MAX_VISUAL_TAG_ASCII_CHARS = 48
    private const val GLOBAL_SUBJECT = "GLOBAL"

    private val TRAILING_EDGE_PUNCT_REGEX = Regex("""^[\s，。！？；：、,.!?;:“”"'‘’「」『』()（）\-—]+|[\s，。！？；：、,.!?;:“”"'‘’「」『』()（）\-—]+$""")
    private val INNER_WHITESPACE_REGEX = Regex("""\s+""")

    private val parserJson = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    /** 合并长章多段或截断续补产生的多个 `continuityDelta` JSON 字符串，自动按分镜偏移量对齐编号。 */
    fun mergeRawDeltas(parts: List<Pair<String, Int>>): String? {
        val valid = parts.mapNotNull { (raw, offset) ->
            val obj = runCatching { parserJson.parseToJsonElement(raw) as? JsonObject }.getOrNull()
                ?: return@mapNotNull null
            obj to offset.coerceAtLeast(0)
        }
        if (valid.isEmpty()) return null
        if (valid.size == 1 && valid[0].second == 0) return valid[0].first.toString()

        val openingTransition = valid.first().first.stringField("openingTransition")
        val hookEndingSummary = valid.last().first.stringField("hookEndingSummary")
        val mergedBlocks = buildJsonArray {
            for ((obj, offset) in valid) {
                for (block in obj.arrayField("sceneBlocks").filterIsInstance<JsonObject>()) {
                    val start = (block.intField("startShotIndex") ?: 1) + offset
                    val end = (block.intField("endShotIndex") ?: start - offset) + offset
                    add(buildJsonObject {
                        for ((k, v) in block) {
                            when (k) {
                                "startShotIndex" -> put(k, start)
                                "endShotIndex" -> put(k, maxOf(start, end))
                                else -> put(k, v)
                            }
                        }
                    })
                }
            }
        }
        val mergedPriorities = buildJsonObject {
            for ((obj, offset) in valid) {
                val mapObj = obj["shotPriorities"] as? JsonObject ?: continue
                for ((k, v) in mapObj) {
                    val idx = k.trim().toIntOrNull() ?: continue
                    put((idx + offset).toString(), v)
                }
            }
        }
        val mergedEvents = buildJsonArray {
            for ((obj, offset) in valid) {
                for (ev in obj.arrayField("events").filterIsInstance<JsonObject>()) {
                    val shotIdx = (ev.intField("shotIndex") ?: 1) + offset
                    add(buildJsonObject {
                        for ((k, v) in ev) {
                            if (k == "shotIndex") put(k, shotIdx) else put(k, v)
                        }
                    })
                }
            }
        }
        val mergedForeshadowings = buildJsonArray {
            for ((obj, _) in valid) {
                for (item in obj.arrayField("foreshadowingUpdates")) {
                    add(item)
                }
            }
        }
        return buildJsonObject {
            if (openingTransition.isNotBlank()) put("openingTransition", openingTransition)
            if (hookEndingSummary.isNotBlank()) put("hookEndingSummary", hookEndingSummary)
            put("sceneBlocks", mergedBlocks)
            put("shotPriorities", mergedPriorities)
            put("events", mergedEvents)
            put("foreshadowingUpdates", mergedForeshadowings)
        }.toString()
    }

    fun parse(
        rawJson: String?,
        projectId: String,
        episodeId: String,
        sourceChapterId: String,
        episodeNumber: Int,
        characters: List<CharacterAsset>,
        scenes: List<SceneAsset>,
        generatedByLlm: Boolean = true,
        charIdRemap: Map<String, String> = emptyMap(),
        sceneIdRemap: Map<String, String> = emptyMap()
    ): ParsedContinuityDelta? {
        val trimmed = rawJson?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        val root = runCatching {
            parserJson.parseToJsonElement(trimmed) as? JsonObject
        }.getOrNull() ?: return null

        val charById = characters.associateBy { it.id }
        val sceneById = scenes.associateBy { it.id }

        val openingTransition = parseTransition(root.stringField("openingTransition"))
        val hookEndingSummary = root.stringField("hookEndingSummary").trim()

        val sceneBlocks = root.arrayField("sceneBlocks")
            .filterIsInstance<JsonObject>()
            .mapIndexedNotNull { idx, obj ->
                val startShot = (obj.intField("startShotIndex") ?: return@mapIndexedNotNull null).coerceAtLeast(1)
                val endShot = (obj.intField("endShotIndex") ?: startShot).coerceAtLeast(startShot)
                val rawSceneId = obj.stringField("sceneId").trim()
                val rawSceneName = obj.stringField("sceneName").trim()
                val alignedSceneId = alignSceneId(rawSceneId, rawSceneName, sceneById, scenes, sceneIdRemap)
                val leftIds = obj.stringListField("stageLeftCharacterIds")
                    .mapNotNull { id -> alignEntityIdOnly(id, charById, characters, charIdRemap) }
                    .distinct()
                val rightIds = obj.stringListField("stageRightCharacterIds")
                    .mapNotNull { id -> alignEntityIdOnly(id, charById, characters, charIdRemap) }
                    .distinct()
                SceneBlock(
                    blockId = obj.stringField("blockId").trim().ifEmpty { "ch${episodeNumber}_sb${idx + 1}" },
                    sourceChapterId = sourceChapterId,
                    startShotIndex = startShot,
                    endShotIndex = endShot,
                    sceneId = alignedSceneId,
                    sceneName = rawSceneName.ifEmpty { sceneById[alignedSceneId]?.name.orEmpty() },
                    cameraPresetId = obj.stringField("cameraPresetId").trim(),
                    bankEstablishingPath = obj.stringField("bankEstablishingPath").trim(),
                    transitionFromPrev = parseTransition(obj.stringField("transitionFromPrev")),
                    lightDirection = parseLightDirection(obj.stringField("lightDirection")),
                    colorScriptId = obj.stringField("colorScriptId").trim(),
                    stageLeftCharacterIds = leftIds,
                    stageRightCharacterIds = rightIds,
                    isFlashback = obj.booleanField("isFlashback") ?: false
                )
            }

        val shotPriorities = LinkedHashMap<Int, ShotPriorityTier>()
        val prioritiesObj = root["shotPriorities"] as? JsonObject
        if (prioritiesObj != null) {
            for ((key, value) in prioritiesObj) {
                val shotIdx = key.trim().toIntOrNull() ?: continue
                if (shotIdx <= 0) continue
                val tierRaw = (value as? JsonPrimitive)?.contentOrNull
                shotPriorities[shotIdx] = parsePriorityTier(tierRaw)
            }
        }

        val events = root.arrayField("events")
            .filterIsInstance<JsonObject>()
            .mapIndexedNotNull { idx, obj ->
                val category = parseCategory(obj.stringField("category")) ?: return@mapIndexedNotNull null
                val op = parseDeltaOp(obj.stringField("op")) ?: return@mapIndexedNotNull null
                val shotIndex = (obj.intField("shotIndex") ?: 1).coerceAtLeast(1)
                val rawSubjectId = obj.stringField("subjectId").trim()
                val rawSubjectName = obj.stringField("subjectName").trim()
                val (alignedId, alignedName, matched) = alignSubject(
                    category = category,
                    rawSubjectId = rawSubjectId,
                    rawSubjectName = rawSubjectName,
                    charById = charById,
                    characters = characters,
                    sceneById = sceneById,
                    scenes = scenes,
                    charIdRemap = charIdRemap,
                    sceneIdRemap = sceneIdRemap
                )
                if (alignedId.isEmpty() && alignedName.isEmpty()) return@mapIndexedNotNull null

                val confidence = (obj.floatField("confidence") ?: 0.50f).coerceIn(0f, 1f)
                val rawReview = parseReviewStatus(obj.stringField("reviewStatus"))
                val finalReview = when {
                    rawReview == ReviewStatus.DISMISSED -> ReviewStatus.DISMISSED
                    confidence < CONFIDENCE_AUTO_ACCEPT_THRESHOLD -> ReviewStatus.PENDING_REVIEW
                    !matched -> ReviewStatus.PENDING_REVIEW
                    else -> rawReview
                }
                val rawVisualTag = obj.stringField("visualTag")
                val visualTag = if (op == ContinuityDeltaOp.CLEAR) "" else truncateVisualTag(rawVisualTag)
                if (op != ContinuityDeltaOp.CLEAR && visualTag.isEmpty() && obj.intField("numericTier") == null) {
                    return@mapIndexedNotNull null
                }

                val slotSuffixRaw = obj.stringField("slotSuffix").trim()
                val alignedSuffix = if (category == ContinuityV2Category.RELATIONSHIP_ADDRESS && slotSuffixRaw.isNotEmpty()) {
                    alignEntityIdOnly(slotSuffixRaw, charById, characters, charIdRemap) ?: slotSuffixRaw
                } else {
                    slotSuffixRaw
                }

                ContinuityDeltaEvent(
                    id = obj.stringField("id").trim().ifEmpty {
                        "ev_${sourceChapterId}_${shotIndex}_${idx + 1}_${UUID.randomUUID().toString().take(6)}"
                    },
                    sourceChapterId = sourceChapterId,
                    episodeNumber = episodeNumber,
                    shotIndex = shotIndex,
                    op = op,
                    category = category,
                    subjectId = alignedId,
                    subjectName = alignedName,
                    slotSuffix = alignedSuffix,
                    visualTag = visualTag,
                    numericTier = obj.intField("numericTier"),
                    variantId = obj.stringField("variantId").trim().takeIf { it.isNotEmpty() },
                    scope = parsePersistenceScope(obj.stringField("scope")),
                    salience = parseSalience(obj.stringField("salience")),
                    evidenceQuote = obj.stringField("evidenceQuote").trim().take(120),
                    confidence = confidence,
                    reviewStatus = finalReview
                )
            }

        val foreshadowingUpdates = root.arrayField("foreshadowingUpdates")
            .filterIsInstance<JsonObject>()
            .mapNotNull { obj ->
                val cue = obj.stringField("visualCue").trim()
                if (cue.isEmpty()) return@mapNotNull null
                val action = obj.stringField("action").trim().uppercase().let { raw ->
                    when (raw) {
                        "PLANT", "RESOLVE", "CUT" -> raw
                        else -> "PLANT"
                    }
                }
                val related = obj.stringListField("relatedEntityIds")
                    .mapNotNull { rawId ->
                        alignEntityIdOnly(rawId, charById, characters, charIdRemap)
                            ?: alignSceneId(rawId, "", sceneById, scenes, sceneIdRemap).takeIf { it.isNotEmpty() }
                    }
                    .distinct()
                ForeshadowingUpdate(
                    action = action,
                    relatedEntityIds = related,
                    visualCue = cue.take(80),
                    adaptationNote = obj.stringField("adaptationNote").trim().take(160)
                )
            }

        return ParsedContinuityDelta(
            chapterEvents = ChapterContinuityEvents(
                projectId = projectId,
                episodeId = episodeId,
                sourceChapterId = sourceChapterId,
                episodeNumber = episodeNumber,
                openingTransition = openingTransition,
                sceneBlocks = sceneBlocks,
                events = events,
                shotPriorities = shotPriorities,
                hookEndingSummary = hookEndingSummary,
                generatedByLlm = generatedByLlm,
                updatedAtMs = System.currentTimeMillis()
            ),
            foreshadowingUpdates = foreshadowingUpdates
        )
    }

    /** 将 `continuityDelta` 缺失或解析失败的章节无缝降级为旧规则抽取结果（统一标注 `generatedByLlm = false` 与 `PENDING_REVIEW`）。 */
    fun buildFallbackChapterEvents(
        projectId: String,
        episodeId: String,
        sourceChapterId: String,
        episodeNumber: Int,
        candidates: List<ContinuityEntry>,
        characters: List<CharacterAsset>
    ): ChapterContinuityEvents {
        val charById = characters.associateBy { it.id }
        val events = candidates.mapIndexed { idx, entry ->
            val v2Category = when (entry.category) {
                ContinuityCategory.COSTUME -> ContinuityV2Category.COSTUME
                ContinuityCategory.INJURY_MAKEUP -> ContinuityV2Category.INJURY_MAKEUP
                ContinuityCategory.PROP -> ContinuityV2Category.PROP
                ContinuityCategory.WEATHER_TIME -> ContinuityV2Category.WEATHER_TIME
                ContinuityCategory.LOCATION_STATE -> ContinuityV2Category.LOCATION_STATE
                ContinuityCategory.AGE_STAGE -> ContinuityV2Category.AGE_STAGE
            }
            val (subjectId, subjectName, _) = alignSubject(
                category = v2Category,
                rawSubjectId = "",
                rawSubjectName = entry.subjectName,
                charById = charById,
                characters = characters,
                sceneById = emptyMap(),
                scenes = emptyList(),
                charIdRemap = emptyMap(),
                sceneIdRemap = emptyMap()
            )
            val scope = when (v2Category) {
                ContinuityV2Category.WEATHER_TIME,
                ContinuityV2Category.LOCATION_STATE,
                ContinuityV2Category.PROP -> PersistenceScope.SCENE
                ContinuityV2Category.AGE_STAGE -> PersistenceScope.PERMANENT
                else -> PersistenceScope.ARC
            }
            ContinuityDeltaEvent(
                id = "fb_${sourceChapterId}_${idx + 1}_${entry.id.take(8)}",
                sourceChapterId = sourceChapterId,
                episodeNumber = episodeNumber,
                shotIndex = 1,
                op = ContinuityDeltaOp.SET,
                category = v2Category,
                subjectId = subjectId.ifEmpty { GLOBAL_SUBJECT },
                subjectName = subjectName.ifEmpty { GLOBAL_SUBJECT },
                slotSuffix = if (v2Category == ContinuityV2Category.PROP) truncateVisualTag(entry.description) else "",
                visualTag = truncateVisualTag(entry.description),
                scope = scope,
                salience = SalienceLevel.MEDIUM,
                evidenceQuote = entry.description.trim().take(120),
                confidence = 0.50f,
                reviewStatus = ReviewStatus.PENDING_REVIEW
            )
        }
        return ChapterContinuityEvents(
            projectId = projectId,
            episodeId = episodeId,
            sourceChapterId = sourceChapterId,
            episodeNumber = episodeNumber,
            openingTransition = SceneTransitionType.SEAMLESS,
            events = events,
            generatedByLlm = false,
            updatedAtMs = System.currentTimeMillis()
        )
    }

    /** 将 `foreshadowingUpdates` 归并到既有伏笔列表上，返回需要 upsert 的条目。 */
    fun resolveForeshadowingUpserts(
        projectId: String,
        episodeNumber: Int,
        existing: List<ForeshadowingEntry>,
        updates: List<ForeshadowingUpdate>
    ): List<ForeshadowingEntry> {
        if (updates.isEmpty()) return emptyList()
        val results = mutableListOf<ForeshadowingEntry>()
        for (update in updates) {
            val match = existing.firstOrNull { entry ->
                entry.visualCue.equals(update.visualCue, ignoreCase = true) ||
                    (update.visualCue.length >= 4 && entry.visualCue.contains(update.visualCue)) ||
                    (entry.visualCue.length >= 4 && update.visualCue.contains(entry.visualCue))
            }
            when (update.action) {
                "RESOLVE" -> {
                    val target = match ?: continue
                    results += target.copy(
                        resolvedEpisode = episodeNumber,
                        status = ForeshadowingStatus.RESOLVED,
                        adaptationNote = update.adaptationNote.ifBlank { target.adaptationNote }
                    )
                }
                "CUT" -> {
                    val target = match ?: ForeshadowingEntry(
                        id = "fs_${episodeNumber}_${UUID.randomUUID().toString().take(8)}",
                        projectId = projectId,
                        plantedEpisode = episodeNumber,
                        relatedEntityIds = update.relatedEntityIds,
                        visualCue = update.visualCue,
                        adaptationNote = update.adaptationNote,
                        status = ForeshadowingStatus.CUT_IN_ADAPTATION
                    )
                    results += target.copy(
                        status = ForeshadowingStatus.CUT_IN_ADAPTATION,
                        adaptationNote = update.adaptationNote.ifBlank { target.adaptationNote }
                    )
                }
                else -> {
                    if (match != null) continue
                    results += ForeshadowingEntry(
                        id = "fs_${episodeNumber}_${UUID.randomUUID().toString().take(8)}",
                        projectId = projectId,
                        plantedEpisode = episodeNumber,
                        relatedEntityIds = update.relatedEntityIds,
                        visualCue = update.visualCue,
                        adaptationNote = update.adaptationNote,
                        status = ForeshadowingStatus.OPEN
                    )
                }
            }
        }
        return results
    }

    /**
     * 构造防剧透的 Phase A 上下文块：
     * 严格只投喂截至 `episodeNumber` 之前已公开的事实（`OPEN` 伏笔 + 上章状态/称呼 + 角色语气卡），
     * 严禁混入后续章节或已提前知晓的未公开剧情。
     */
    fun buildSpoilerSafeContext(
        episodeNumber: Int,
        previousEndStates: List<ActiveContinuityState>,
        openForeshadowings: List<ForeshadowingEntry>,
        characterProfiles: List<CharacterContinuityProfile>,
        charactersById: Map<String, CharacterAsset>,
        includePendingReview: Boolean = false
    ): String {
        val sections = mutableListOf<String>()

        val visibleStates = previousEndStates.filter {
            it.reviewStatus != ReviewStatus.DISMISSED && it.reviewStatus != ReviewStatus.PENDING_REVIEW
        }
        if (visibleStates.isNotEmpty()) {
            val stateLines = visibleStates.take(16).joinToString("\n") { st ->
                val tier = st.numericTier?.let { "（Lv.$it）" }.orEmpty()
                "- ${st.category.name}|${st.subjectName}$tier：${st.visualTag}"
            }
            sections += "【已公开连续性状态（截至第${(episodeNumber - 1).coerceAtLeast(1)}话）】\n$stateLines"
        }

        if (includePendingReview) {
            val pending = previousEndStates.filter { it.reviewStatus == ReviewStatus.PENDING_REVIEW }
            if (pending.isNotEmpty()) {
                val hints = pending.take(8).joinToString("\n") { "- ${it.category.name}|${it.subjectName}：${it.visualTag}" }
                sections += "【待核实线索，仅供对照，原文未证实时不得作为既定事实】\n$hints"
            }
        }
        val revealedForeshadowings = openForeshadowings.filter {
            it.status == ForeshadowingStatus.OPEN && it.plantedEpisode < episodeNumber
        }
        if (revealedForeshadowings.isNotEmpty()) {
            val fsLines = revealedForeshadowings.take(8).joinToString("\n") { fs ->
                "- 第${fs.plantedEpisode}话伏笔：${fs.visualCue}"
            }
            sections += "【已公开待回收伏笔】\n$fsLines"
        }

        val voiceLines = characterProfiles.mapNotNull { profile ->
            val card = profile.voiceCard.trim()
            if (card.isEmpty()) return@mapNotNull null
            val name = charactersById[profile.characterId]?.name ?: profile.characterId
            val neverSay = profile.neverSayExamples.filter { it.isNotBlank() }
                .takeIf { it.isNotEmpty() }
                ?.joinToString(" / ")
                ?.let { "（禁说：$it）" }.orEmpty()
            "- $name：${card.replace("\n", "；").take(140)}$neverSay"
        }
        if (voiceLines.isNotEmpty()) {
            sections += "【角色语气卡（对白风格约束）】\n${voiceLines.take(8).joinToString("\n")}"
        }

        return sections.joinToString("\n")
    }

    /** 去除首尾多余标点，并按字符类型裁剪至 ≤32 汉字（或 ≤48 ASCII 字符），尽量在标点边界截断。 */
    fun truncateVisualTag(raw: String): String {
        val cleaned = raw
            .replace(INNER_WHITESPACE_REGEX, " ")
            .replace(TRAILING_EDGE_PUNCT_REGEX, "")
            .trim()
        if (cleaned.isEmpty()) return ""
        val cjkCount = cleaned.count { it.code >= 0x2E80 }
        val limit = if (cjkCount == 0) MAX_VISUAL_TAG_ASCII_CHARS else MAX_VISUAL_TAG_CJK_CHARS
        if (cleaned.length <= limit) return cleaned
        val slice = cleaned.take(limit)
        val boundary = slice.lastIndexOfAny(charArrayOf('，', '；', '、', ',', ' '))
        val trimmed = if (boundary >= limit / 2) slice.substring(0, boundary) else slice
        return trimmed.replace(TRAILING_EDGE_PUNCT_REGEX, "").trimEnd()
    }

    private fun alignSubject(
        category: ContinuityV2Category,
        rawSubjectId: String,
        rawSubjectName: String,
        charById: Map<String, CharacterAsset>,
        characters: List<CharacterAsset>,
        sceneById: Map<String, SceneAsset>,
        scenes: List<SceneAsset>,
        charIdRemap: Map<String, String>,
        sceneIdRemap: Map<String, String>
    ): Triple<String, String, Boolean> {
        if (rawSubjectId.equals(GLOBAL_SUBJECT, ignoreCase = true) ||
            rawSubjectName.equals("全局", ignoreCase = true) ||
            rawSubjectName.equals(GLOBAL_SUBJECT, ignoreCase = true)
        ) {
            return Triple(GLOBAL_SUBJECT, "全局", true)
        }
        if (category == ContinuityV2Category.WEATHER_TIME && rawSubjectId.isEmpty() && rawSubjectName.isEmpty()) {
            return Triple(GLOBAL_SUBJECT, "全局", true)
        }

        val isSceneCategory = category == ContinuityV2Category.LOCATION_STATE ||
            category == ContinuityV2Category.ARENA_DESTRUCTION
        if (isSceneCategory) {
            val matchedSceneId = alignSceneId(rawSubjectId, rawSubjectName, sceneById, scenes, sceneIdRemap)
            if (matchedSceneId.isNotEmpty() && sceneById.containsKey(matchedSceneId)) {
                return Triple(matchedSceneId, sceneById[matchedSceneId]!!.name, true)
            }
            if (category == ContinuityV2Category.LOCATION_STATE && rawSubjectId.isEmpty() && rawSubjectName.isEmpty()) {
                return Triple(GLOBAL_SUBJECT, "全局", true)
            }
            val fallbackId = matchedSceneId.ifEmpty { rawSubjectName.ifEmpty { GLOBAL_SUBJECT } }
            val fallbackName = rawSubjectName.ifEmpty { fallbackId }
            return Triple(fallbackId, fallbackName, fallbackId == GLOBAL_SUBJECT)
        }

        val remappedId = charIdRemap[rawSubjectId] ?: rawSubjectId
        if (remappedId.isNotEmpty() && charById.containsKey(remappedId)) {
            val ch = charById[remappedId]!!
            return Triple(ch.id, ch.name, true)
        }
        val matchByName = findCharacterByNameOrAlias(rawSubjectName, characters)
            ?: findCharacterByNameOrAlias(rawSubjectId, characters)
        if (matchByName != null) {
            return Triple(matchByName.id, matchByName.name, true)
        }
        val fallbackId = remappedId.ifEmpty { rawSubjectName }
        val fallbackName = rawSubjectName.ifEmpty { fallbackId }
        return Triple(fallbackId, fallbackName, false)
    }

    private fun alignEntityIdOnly(
        rawIdOrName: String,
        charById: Map<String, CharacterAsset>,
        characters: List<CharacterAsset>,
        charIdRemap: Map<String, String>
    ): String? {
        val trimmed = rawIdOrName.trim()
        if (trimmed.isEmpty()) return null
        val remapped = charIdRemap[trimmed] ?: trimmed
        if (charById.containsKey(remapped)) return remapped
        return findCharacterByNameOrAlias(trimmed, characters)?.id
    }

    private fun alignSceneId(
        rawSceneId: String,
        rawSceneName: String,
        sceneById: Map<String, SceneAsset>,
        scenes: List<SceneAsset>,
        sceneIdRemap: Map<String, String>
    ): String {
        val remapped = sceneIdRemap[rawSceneId] ?: rawSceneId
        if (remapped.isNotEmpty() && sceneById.containsKey(remapped)) return remapped
        val target = rawSceneName.ifEmpty { rawSceneId }.trim()
        if (target.isEmpty()) return ""
        val normTarget = CharacterNameMatcher.normalizeDedupKey(target)
        return scenes.firstOrNull { scene ->
            scene.name.equals(target, ignoreCase = true) ||
                (normTarget.isNotEmpty() && CharacterNameMatcher.normalizeDedupKey(scene.name) == normTarget)
        }?.id ?: remapped
    }

    private fun findCharacterByNameOrAlias(
        rawName: String,
        characters: List<CharacterAsset>
    ): CharacterAsset? {
        val trimmed = rawName.trim()
        if (trimmed.isEmpty()) return null
        val norm = CharacterNameMatcher.normalizeDedupKey(trimmed)
        if (norm.isEmpty()) return null
        return characters.firstOrNull { ch ->
            CharacterNameMatcher.allNames(ch).any { candidate ->
                candidate.equals(trimmed, ignoreCase = true) ||
                    CharacterNameMatcher.normalizeDedupKey(candidate) == norm
            }
        }
    }

    private fun parseTransition(raw: String?): SceneTransitionType =
        SceneTransitionType.entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) }
            ?: SceneTransitionType.SEAMLESS

    private fun parseLightDirection(raw: String?): LightDirection =
        LightDirection.entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) }
            ?: LightDirection.AUTO

    private fun parsePriorityTier(raw: String?): ShotPriorityTier =
        ShotPriorityTier.entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) }
            ?: ShotPriorityTier.TRANSITION_SHOT

    private fun parseDeltaOp(raw: String?): ContinuityDeltaOp? {
        val normalized = raw?.trim()?.uppercase().orEmpty()
        if (normalized.isEmpty()) return ContinuityDeltaOp.SET
        return when (normalized) {
            "SET", "ADD", "CREATE", "START", "APPLY" -> ContinuityDeltaOp.SET
            "UPDATE", "MODIFY", "CHANGE", "PATCH", "EXTEND" -> ContinuityDeltaOp.UPDATE
            "CLEAR", "REMOVE", "RESET", "DELETE", "UNSET", "RESTORE", "REDRESS", "DROP" -> ContinuityDeltaOp.CLEAR
            else -> null
        }
    }

    private fun parseCategory(raw: String?): ContinuityV2Category? =
        ContinuityV2Category.entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) }

    private fun parsePersistenceScope(raw: String?): PersistenceScope =
        PersistenceScope.entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) }
            ?: PersistenceScope.SCENE

    private fun parseSalience(raw: String?): SalienceLevel =
        SalienceLevel.entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) }
            ?: SalienceLevel.HIGH

    private fun parseReviewStatus(raw: String?): ReviewStatus =
        ReviewStatus.entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) }
            ?: ReviewStatus.AUTO_ACCEPTED

    private fun JsonObject.stringField(name: String): String =
        (get(name) as? JsonPrimitive)?.contentOrNull.orEmpty()

    private fun JsonObject.intField(name: String): Int? =
        (get(name) as? JsonPrimitive)?.intOrNull

    private fun JsonObject.floatField(name: String): Float? =
        (get(name) as? JsonPrimitive)?.floatOrNull

    private fun JsonObject.booleanField(name: String): Boolean? =
        (get(name) as? JsonPrimitive)?.booleanOrNull

    private fun JsonObject.arrayField(name: String): JsonArray =
        get(name) as? JsonArray ?: JsonArray(emptyList())

    private fun JsonObject.stringListField(name: String): List<String> =
        arrayField(name).mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf(String::isNotEmpty) }
}
