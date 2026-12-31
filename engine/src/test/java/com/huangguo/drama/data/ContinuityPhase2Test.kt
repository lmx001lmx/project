package com.huangguo.drama.data

import com.huangguo.drama.data.local.EpisodeSummaryRow
import com.huangguo.drama.data.remote.ChapterResponse
import com.huangguo.drama.data.remote.ContinuityDeltaParser
import com.huangguo.drama.data.remote.GeneratedEpisodeItem
import com.huangguo.drama.data.remote.GeneratedShotItem
import com.huangguo.drama.data.remote.GeneratedStoryboardBundle
import com.huangguo.drama.data.remote.PromptCompiler
import com.huangguo.drama.domain.NovelFidelityChecker
import com.huangguo.drama.domain.model.ActiveContinuityState
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.withScriptDetails
import com.huangguo.drama.domain.model.CharacterContinuityProfile
import com.huangguo.drama.domain.model.CharacterRoleTier
import com.huangguo.drama.domain.model.ColorScriptPreset
import com.huangguo.drama.domain.model.ContinuityV2Category
import com.huangguo.drama.domain.model.DramaGenre
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.ForeshadowingEntry
import com.huangguo.drama.domain.model.ForeshadowingStatus
import com.huangguo.drama.domain.model.LightDirection
import com.huangguo.drama.domain.model.PersistenceScope
import com.huangguo.drama.domain.model.ProjectVisualStandards
import com.huangguo.drama.domain.model.ResolvedShotContinuity
import com.huangguo.drama.domain.model.ReviewStatus
import com.huangguo.drama.domain.model.SalienceLevel
import com.huangguo.drama.domain.model.SceneAsset
import com.huangguo.drama.domain.model.SceneTransitionType
import com.huangguo.drama.domain.model.ShotPriorityTier
import com.huangguo.drama.domain.model.ShotScale
import com.huangguo.drama.domain.model.StateProvenance
import com.huangguo.drama.domain.model.StateProvenanceKind
import com.huangguo.drama.domain.model.StoryboardShot
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class ContinuityPhase2Test {

    private val project = DramaProject(
        id = "p1",
        title = "剑冢",
        genre = DramaGenre.XIANXIA_FANTASY,
        logline = "仙侠试炼",
        visualStyle = "精致韩漫厚涂",
        aspectRatio = "9:16"
    )

    private val lin = CharacterAsset(
        id = "char_lin",
        projectId = "p1",
        name = "林渊",
        roleTag = "男主",
        appearancePrompt = "剑眉星目，短黑碎发",
        wardrobePrompt = "默认白衣弟子服",
        outfitState = "换上旧灰袍",
        aliases = listOf("渊儿", "林师兄"),
        roleTier = CharacterRoleTier.MAIN
    )
    private val su = CharacterAsset(
        id = "char_su",
        projectId = "p1",
        name = "苏青",
        roleTag = "女主",
        appearancePrompt = "清冷长发，琥珀瞳",
        wardrobePrompt = "青碧宗门长裙",
        roleTier = CharacterRoleTier.SUPPORTING
    )
    private val extra = CharacterAsset(
        id = "char_extra",
        projectId = "p1",
        name = "甲乙路人",
        roleTag = "路人",
        appearancePrompt = "方脸浓眉络腮胡",
        wardrobePrompt = "灰布短打",
        roleTier = CharacterRoleTier.MINOR
    )
    private val inn = SceneAsset(
        id = "scene_inn",
        projectId = "p1",
        name = "青石客栈",
        environmentPrompt = "二楼木质廊柱",
        lightingStyle = "暖黄灯笼"
    )

    @Test
    fun scriptDetailsRespectConcurrentRenameAndExplicitDeletions() {
        val live = lin.copy(name = "林远", aliases = listOf("小远"), wardrobePrompt = "", appearancePrompt = "手动修改")
        val generated = lin.copy(aliases = lin.aliases + "林少侠", appearancePrompt = "旧版设定")
        val merged = live.withScriptDetails(generated, baseline = lin)
        assertEquals(live.copy(aliases = listOf("小远", "林少侠")), merged)
    }

    @Test
    fun scriptDetailsPreserveExistingEditsAndAccumulateAliases() {
        val original = lin.copy(wardrobePrompt = "")
        val first = original.withScriptDetails(lin.copy(aliases = listOf("小林"), appearancePrompt = "覆盖外貌"))
        val second = first.withScriptDetails(lin.copy(aliases = listOf("小林", "林少侠"), wardrobePrompt = "覆盖服饰"))
        assertEquals(original.aliases + listOf("小林", "林少侠"), second.aliases)
        assertEquals(lin.appearancePrompt, second.appearancePrompt)
        assertEquals(lin.wardrobePrompt, second.wardrobePrompt)
        assertEquals(lin.id, second.id)
    }

    @Test
    fun parser_handlesValidPayload_alignment_truncation_confidence_andUnknownEnums() {
        val raw = """
            {
              "openingTransition": "UNKNOWN_TRANSITION",
              "hookEndingSummary": "密室石门开启",
              "sceneBlocks": [
                {
                  "blockId": "sb1",
                  "startShotIndex": 1,
                  "endShotIndex": 5,
                  "sceneId": "wrong_scene_id",
                  "sceneName": "青石客栈",
                  "transitionFromPrev": "NEXT_DAY",
                  "lightDirection": "BOGUS_LIGHT",
                  "stageLeftCharacterIds": ["林师兄"],
                  "stageRightCharacterIds": ["char_su"]
                }
              ],
              "shotPriorities": { "1": "KEY_SHOT", "2": "UNKNOWN_TIER", "bad": "KEY_SHOT" },
              "events": [
                {
                  "shotIndex": 2,
                  "op": "SET",
                  "category": "COSTUME",
                  "subjectId": "wrong_id",
                  "subjectName": "林师兄",
                  "visualTag": "，玄色暗纹劲装披旧斗篷腰悬青铜玉佩长靴沾满泥泞雨点，",
                  "variantId": "var_cloak",
                  "scope": "ARC",
                  "salience": "HIGH",
                  "confidence": 0.92
                },
                {
                  "shotIndex": 3,
                  "op": "SET",
                  "category": "INJURY_MAKEUP",
                  "subjectId": "char_su",
                  "subjectName": "苏青",
                  "slotSuffix": "left_arm",
                  "visualTag": "long ascii wound description exceeding forty eight characters easily right here",
                  "scope": "BOGUS_SCOPE",
                  "confidence": 0.55
                },
                {
                  "shotIndex": 4,
                  "op": "SET",
                  "category": "INVALID_CATEGORY",
                  "subjectId": "char_lin",
                  "visualTag": "ignored"
                }
              ],
              "foreshadowingUpdates": [
                {
                  "action": "PLANT",
                  "relatedEntityIds": ["渊儿"],
                  "visualCue": "银戒内侧蛇纹",
                  "adaptationNote": "第6镜特写"
                }
              ]
            }
        """.trimIndent()

        val parsed = ContinuityDeltaParser.parse(
            rawJson = raw,
            projectId = "p1",
            episodeId = "ep_12",
            sourceChapterId = "ch12",
            episodeNumber = 12,
            characters = listOf(lin, su),
            scenes = listOf(inn)
        )
        assertNotNull(parsed)
        val ch = parsed!!.chapterEvents
        assertEquals(SceneTransitionType.SEAMLESS, ch.openingTransition)
        assertEquals("密室石门开启", ch.hookEndingSummary)
        assertEquals(1, ch.sceneBlocks.size)
        assertEquals("scene_inn", ch.sceneBlocks.single().sceneId)
        assertEquals(LightDirection.AUTO, ch.sceneBlocks.single().lightDirection)
        assertEquals(listOf("char_lin"), ch.sceneBlocks.single().stageLeftCharacterIds)
        assertEquals(listOf("char_su"), ch.sceneBlocks.single().stageRightCharacterIds)
        assertEquals(ShotPriorityTier.KEY_SHOT, ch.shotPriorities[1])
        assertEquals(ShotPriorityTier.TRANSITION_SHOT, ch.shotPriorities[2])
        assertNull(ch.shotPriorities[0])

        assertEquals(2, ch.events.size)
        val ev1 = ch.events[0]
        assertEquals("char_lin", ev1.subjectId)
        assertEquals("林渊", ev1.subjectName)
        assertEquals("玄色暗纹劲装披旧斗篷腰悬青铜玉佩长靴沾满泥泞雨点", ev1.visualTag)
        assertFalse(ev1.visualTag.startsWith("，"))
        assertEquals("var_cloak", ev1.variantId)
        assertEquals(ReviewStatus.AUTO_ACCEPTED, ev1.reviewStatus)

        val ev2 = ch.events[1]
        assertEquals("char_su", ev2.subjectId)
        assertTrue(ev2.visualTag.length <= 48)
        assertEquals(PersistenceScope.SCENE, ev2.scope)
        assertEquals(ReviewStatus.PENDING_REVIEW, ev2.reviewStatus)

        val fsUpserts = ContinuityDeltaParser.resolveForeshadowingUpserts(
            projectId = "p1",
            episodeNumber = 12,
            existing = emptyList(),
            updates = parsed.foreshadowingUpdates
        )
        assertEquals(1, fsUpserts.size)
        assertEquals(listOf("char_lin"), fsUpserts.single().relatedEntityIds)
        assertEquals(ForeshadowingStatus.OPEN, fsUpserts.single().status)
    }

    @Test
    fun parser_malformedJsonReturnsNull_andFallbackMarksPendingReview() {
        assertNull(ContinuityDeltaParser.parse("{bad json", "p1", "e1", "c1", 1, listOf(lin), listOf(inn)))
        assertNull(ContinuityDeltaParser.parse(null, "p1", "e1", "c1", 1, listOf(lin), listOf(inn)))

        val legacyCandidate = ContinuityEntry(
            id = "leg1",
            projectId = "p1",
            category = ContinuityCategory.COSTUME,
            subjectName = "林渊",
            description = "换上了一件非常长非常长非常长超过十五个字的湿透黑色风衣外套",
            startEpisodeIndex = 1,
            origin = ContinuityOrigin.AUTO
        )
        val fallback = ContinuityDeltaParser.buildFallbackChapterEvents(
            projectId = "p1",
            episodeId = "e1",
            sourceChapterId = "c1",
            episodeNumber = 1,
            candidates = listOf(legacyCandidate),
            characters = listOf(lin)
        )
        assertFalse(fallback.generatedByLlm)
        assertEquals(1, fallback.events.size)
        assertEquals(ReviewStatus.PENDING_REVIEW, fallback.events.single().reviewStatus)
        assertTrue(fallback.events.single().visualTag.length <= 32)
        assertEquals("char_lin", fallback.events.single().subjectId)
    }

    @Test
    fun parser_mergesMultiChunkOffsets_andSpoilerSafeContextExcludesFutureSecrets() {
        val part1 = """{"openingTransition":"NEXT_DAY","sceneBlocks":[{"blockId":"b1","startShotIndex":1,"endShotIndex":3}],"shotPriorities":{"2":"KEY_SHOT"},"events":[{"shotIndex":2,"op":"SET","category":"COSTUME","subjectId":"char_lin","visualTag":"白袍"}]}"""
        val part2 = """{"hookEndingSummary":"终局悬念","sceneBlocks":[{"blockId":"b2","startShotIndex":1,"endShotIndex":2}],"shotPriorities":{"1":"KEY_SHOT"},"events":[{"shotIndex":1,"op":"SET","category":"PROP","subjectId":"char_lin","slotSuffix":"sword","visualTag":"断剑"}]}"""
        val merged = ContinuityDeltaParser.mergeRawDeltas(listOf(part1 to 0, part2 to 3))
        val parsed = ContinuityDeltaParser.parse(merged, "p1", "e1", "c1", 1, listOf(lin), listOf(inn))!!
        assertEquals(SceneTransitionType.NEXT_DAY, parsed.chapterEvents.openingTransition)
        assertEquals("终局悬念", parsed.chapterEvents.hookEndingSummary)
        assertEquals(4, parsed.chapterEvents.sceneBlocks[1].startShotIndex)
        assertEquals(5, parsed.chapterEvents.sceneBlocks[1].endShotIndex)
        assertEquals(ShotPriorityTier.KEY_SHOT, parsed.chapterEvents.shotPriorities[4])
        assertEquals(4, parsed.chapterEvents.events[1].shotIndex)

        val ctx = ContinuityDeltaParser.buildSpoilerSafeContext(
            episodeNumber = 5,
            previousEndStates = listOf(
                ActiveContinuityState("COSTUME|char_lin|", ContinuityV2Category.COSTUME, "char_lin", "林渊", "", "玄色劲装", null, null, PersistenceScope.ARC, SalienceLevel.HIGH, ReviewStatus.AUTO_ACCEPTED, StateProvenance(StateProvenanceKind.INHERITED_PREV_EPISODE, 4)),
                ActiveContinuityState("INJURY_MAKEUP|char_lin|x", ContinuityV2Category.INJURY_MAKEUP, "char_lin", "林渊", "x", "待确认旧伤", null, null, PersistenceScope.ARC, SalienceLevel.HIGH, ReviewStatus.PENDING_REVIEW, StateProvenance(StateProvenanceKind.INHERITED_PREV_EPISODE, 4))
            ),
            openForeshadowings = listOf(
                ForeshadowingEntry("f_past", "p1", plantedEpisode = 2, visualCue = "银戒蛇纹", status = ForeshadowingStatus.OPEN),
                ForeshadowingEntry("f_future", "p1", plantedEpisode = 9, visualCue = "后期秘密剧透", status = ForeshadowingStatus.OPEN),
                ForeshadowingEntry("f_done", "p1", plantedEpisode = 1, resolvedEpisode = 3, visualCue = "已回收线索", status = ForeshadowingStatus.RESOLVED)
            ),
            characterProfiles = listOf(
                CharacterContinuityProfile("char_lin", "黑发金瞳", voiceCard = "冷峻克制，短句", neverSayExamples = listOf("求你了"))
            ),
            charactersById = mapOf("char_lin" to lin)
        )
        assertTrue(ctx.contains("玄色劲装"))
        assertFalse(ctx.contains("待确认旧伤"))
        assertTrue(ctx.contains("银戒蛇纹"))
        assertFalse(ctx.contains("后期秘密剧透"))
        assertFalse(ctx.contains("已回收线索"))
        assertTrue(ctx.contains("冷峻克制"))
    }

    @Test
    fun promptCompiler_v2StructuredContinuity_zeroParaphrase_minorTier_andT2iVsI2i() {
        val shot = StoryboardShot(
            id = "s1",
            episodeId = "ep_1",
            projectId = "p1",
            shotIndex = 2,
            scale = ShotScale.OTS,
            characterIds = listOf("char_lin", "char_su", "char_extra"),
            visualPrompt = "两人对峙拔剑",
            dialogue = ""
        )
        val profiles = mapOf(
            "char_lin" to CharacterContinuityProfile(
                characterId = "char_lin",
                immutableIdentityAnchor = "眉尾浅疤左瞳微金",
                negativeAnchor = "禁止掀开刘海, 禁止现代手表",
                dominantHand = "LEFT",
                signatureVfxColor = "冰蓝剑气"
            )
        )
        val standards = ProjectVisualStandards(
            projectId = "p1",
            worldStyleLock = "古风仙侠青瓦木阁",
            worldForbiddenTokens = "拉链, 霓虹招牌"
        )
        val colorScript = ColorScriptPreset("night_rain", "冷青雨夜", "cold cyan moonlight with rim light")
        val costumeState = ActiveContinuityState(
            slotKey = "COSTUME|char_lin|",
            category = ContinuityV2Category.COSTUME,
            subjectId = "char_lin",
            subjectName = "林渊",
            visualTag = "玄色战甲",
            variantId = "var_armor",
            scope = PersistenceScope.ARC,
            salience = SalienceLevel.HIGH,
            reviewStatus = ReviewStatus.CONFIRMED,
            provenance = StateProvenance(StateProvenanceKind.INHERITED_PREV_EPISODE, 1)
        )
        val newInjuryState = ActiveContinuityState(
            slotKey = "INJURY_MAKEUP|char_lin|cheek",
            category = ContinuityV2Category.INJURY_MAKEUP,
            subjectId = "char_lin",
            subjectName = "林渊",
            slotSuffix = "cheek",
            visualTag = "右颊血痕",
            scope = PersistenceScope.SCENE,
            salience = SalienceLevel.HIGH,
            reviewStatus = ReviewStatus.AUTO_ACCEPTED,
            provenance = StateProvenance(StateProvenanceKind.CURRENT_EPISODE_EVENT, 1, 2)
        )
        val pendingState = ActiveContinuityState(
            slotKey = "PROP|char_su|fan",
            category = ContinuityV2Category.PROP,
            subjectId = "char_su",
            subjectName = "苏青",
            slotSuffix = "fan",
            visualTag = "未确认折扇",
            scope = PersistenceScope.SCENE,
            salience = SalienceLevel.HIGH,
            reviewStatus = ReviewStatus.PENDING_REVIEW,
            provenance = StateProvenance(StateProvenanceKind.INHERITED_PREV_EPISODE, 1)
        )
        val resolved = ResolvedShotContinuity(
            episodeId = "ep_1",
            episodeNumber = 1,
            shotIndex = 2,
            activeStates = listOf(costumeState, newInjuryState, pendingState),
            activeCostumeVariantByChar = mapOf("char_lin" to "var_armor"),
            deltaOnlyForI2I = listOf(newInjuryState),
            lightDirection = LightDirection.LEFT_TOP,
            colorScriptId = "night_rain",
            stageLeftCharacterIds = listOf("char_lin"),
            stageRightCharacterIds = listOf("char_su"),
            isFlashback = true
        )

        val t2i = PromptCompiler.compileShotPrompt(
            project = project,
            shot = shot,
            characters = listOf(lin, su, extra),
            scene = inn,
            resolvedContinuity = resolved,
            characterProfiles = profiles,
            visualStandards = standards,
            colorScript = colorScript,
            isImageToImage = false
        )
        // Verbatim immutable identity anchor + profile details
        assertTrue(t2i.prompt.contains("眉尾浅疤左瞳微金"))
        assertTrue(t2i.prompt.contains("惯用手：左手"))
        assertTrue(t2i.prompt.contains("冰蓝剑气"))
        // Variant override suppresses base wardrobe & outfitState directly
        assertFalse(t2i.prompt.contains("默认白衣弟子服"))
        assertFalse(t2i.prompt.contains("换上旧灰袍"))
        // T2I contains both active states, excludes PENDING_REVIEW
        assertTrue(t2i.prompt.contains("玄色战甲"))
        assertTrue(t2i.prompt.contains("右颊血痕"))
        assertFalse(t2i.prompt.contains("未确认折扇"))
        // MINOR downgraded to blurred silhouette and excluded from main lock count (2, not 3)
        assertTrue(t2i.prompt.contains("甲乙路人（背景虚化剪影"))
        assertFalse(t2i.prompt.contains("方脸浓眉络腮胡"))
        assertTrue(t2i.prompt.contains("本镜头共2名角色同框"))
        // Spatial, lighting, color script, world lock & negatives
        assertTrue(t2i.prompt.contains("主光方向：左上主光"))
        assertTrue(t2i.prompt.contains("cold cyan moonlight with rim light"))
        assertTrue(t2i.prompt.contains("画面左侧朝右=林渊"))
        assertTrue(t2i.prompt.contains("画面右侧朝左=苏青"))
        assertTrue(t2i.prompt.contains("古风仙侠青瓦木阁"))
        assertTrue(t2i.prompt.contains("回忆/梦境沙箱"))
        assertTrue(t2i.negativePrompt.contains("禁止掀开刘海"))
        assertTrue(t2i.negativePrompt.contains("拉链"))

        // I2I uses deltaOnlyForI2I only (no repeated costume tag)
        val i2iPrompt = PromptCompiler.compileKeyframePrompt(
            project = project,
            shot = shot,
            characters = listOf(lin, su, extra),
            scene = inn,
            resolvedContinuity = resolved,
            characterProfiles = profiles,
            visualStandards = standards,
            colorScript = colorScript,
            isImageToImage = true
        )
        assertTrue(i2iPrompt.contains("图生图增量状态变化"))
        assertTrue(i2iPrompt.contains("右颊血痕"))
        assertFalse(i2iPrompt.contains("玄色战甲"))

        // Backward compatibility: legacy continuityDirectives still works when resolvedContinuity == null
        val legacyPrompt = PromptCompiler.compileKeyframePrompt(
            project = project,
            shot = shot.copy(characterIds = listOf("char_lin")),
            characters = listOf(lin),
            continuityDirectives = "- Costume | 林渊: 玄色长袍"
        )
        assertTrue(legacyPrompt.contains("玄色长袍"))
        assertFalse(legacyPrompt.contains("默认白衣弟子服"))
    }

    @Test
    fun fidelityChecker_dualTrackScoresPsychologicalVisualization() {
        val ep = Episode(
            id = "ep_1",
            projectId = "p1",
            episodeNumber = 1,
            title = "暗流",
            synopsis = "",
            sourceNovelText = "他心中十分害怕，指节微微发冷。“你别过来。”"
        )
        val visualizedShot = StoryboardShot(
            id = "s1",
            episodeId = "ep_1",
            projectId = "p1",
            shotIndex = 1,
            visualPrompt = "特写瞳孔缩紧，攥紧杯壁的手指颤抖，背景压暗",
            dialogue = "你别过来。",
            narration = ""
        )
        val good = NovelFidelityChecker.analyze(ep, listOf(visualizedShot), emptyList())
        assertEquals(100, good.dialogueCoveragePercent)
        assertEquals(100, good.visualTranslationPercent)
        assertTrue(good.untranslatedPsychologicalSentences.isEmpty())
        assertEquals(100, good.dualTrackFidelityPercent)

        val plainShot = visualizedShot.copy(visualPrompt = "客厅全景")
        val weak = NovelFidelityChecker.analyze(ep, listOf(plainShot), emptyList())
        assertEquals(0, weak.visualTranslationPercent)
        assertEquals(1, weak.untranslatedPsychologicalSentences.size)
        assertTrue(weak.dualTrackFidelityPercent < good.dualTrackFidelityPercent)
    }

    @Test
    fun batchAdapt_preserves16WayConcurrency_andOldCheckpointJsonDecodes() = runTest {
        assertEquals(16, MAX_BATCH_ADAPT_CONCURRENCY)

        val rows = (1..16).map { EpisodeSummaryRow("e$it", "p1", it, "章$it", "") }
        val inFlight = AtomicInteger(0)
        val peak = AtomicInteger(0)
        runFaithfulBatch(rows, emptyList(), { _, _, _ -> }, maxConcurrency = MAX_BATCH_ADAPT_CONCURRENCY) { id ->
            val current = inFlight.incrementAndGet()
            peak.updateAndGet { maxOf(it, current) }
            delay(30)
            inFlight.decrementAndGet()
            Result.success(listOf(StoryboardShot("s_$id", id, "p1", 1, visualPrompt = "ok", dialogue = "")))
        }
        assertTrue("Expected concurrent execution > 4, got peak=${peak.get()}", peak.get() > 4)

        // Old serialized ChapterResponse JSON without continuityDeltaJson field must still decode cleanly
        val legacyJson = """{"bundle":{"episodes":[{"episodeNumber":1,"shots":[{"visualPrompt":"雨夜","sourceIds":["S001"]}]}]},"truncated":false}"""
        val decoded = Json.decodeFromString<ChapterResponse>(legacyJson)
        assertNull(decoded.continuityDeltaJson)
        assertEquals(1, decoded.bundle.episodes.size)

        val withDelta = ChapterResponse(
            GeneratedStoryboardBundle(episodes = listOf(GeneratedEpisodeItem(1, shots = listOf(GeneratedShotItem(visualPrompt = "雨夜"))))),
            truncated = false,
            continuityDeltaJson = """{"openingTransition":"NEXT_DAY"}"""
        )
        val roundTripped = Json.decodeFromString<ChapterResponse>(Json.encodeToString(withDelta))
        assertEquals("""{"openingTransition":"NEXT_DAY"}""", roundTripped.continuityDeltaJson)
    }

    @Test
    fun parser_missingOrMalformedConfidence_routesToPendingReview_andPreservesAccentedAsciiLimit() {
        val raw = """
            {
              "events": [
                {
                  "shotIndex": 1,
                  "op": "SET",
                  "category": "PROP",
                  "subjectId": "char_lin",
                  "subjectName": "林渊",
                  "slotSuffix": "sword",
                  "visualTag": "holding a glowing—silver blade",
                  "confidence": "high"
                }
              ]
            }
        """.trimIndent()
        val parsed = requireNotNull(
            ContinuityDeltaParser.parse(raw, "p1", "e1", "e1", 1, listOf(lin, su, extra), listOf(inn))
        )
        val ev = parsed.chapterEvents.events.single()
        assertEquals(ReviewStatus.PENDING_REVIEW, ev.reviewStatus)
        assertTrue("Expected full non-CJK tag preserved, got: ${ev.visualTag}", ev.visualTag.length > 15)
    }
}
