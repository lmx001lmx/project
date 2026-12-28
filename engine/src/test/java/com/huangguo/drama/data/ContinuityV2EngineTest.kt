package com.huangguo.drama.data

import com.huangguo.drama.domain.model.ActiveContinuityState
import com.huangguo.drama.domain.model.ArcBaselineCheckpoint
import com.huangguo.drama.domain.model.ChapterContinuityEvents
import com.huangguo.drama.domain.model.CharacterContinuityProfile
import com.huangguo.drama.domain.model.ColorScriptPreset
import com.huangguo.drama.domain.model.ContinuityDeltaEvent
import com.huangguo.drama.domain.model.ContinuityDeltaOp
import com.huangguo.drama.domain.model.ContinuityV2Category
import com.huangguo.drama.domain.model.ContinuityV2ProjectSnapshot
import com.huangguo.drama.domain.model.DramaGenre
import com.huangguo.drama.domain.model.ForeshadowingEntry
import com.huangguo.drama.domain.model.ForeshadowingStatus
import com.huangguo.drama.domain.model.LightDirection
import com.huangguo.drama.domain.model.PersistenceScope
import com.huangguo.drama.domain.model.ProjectVisualStandards
import com.huangguo.drama.domain.model.ReviewStatus
import com.huangguo.drama.domain.model.SalienceLevel
import com.huangguo.drama.domain.model.SceneBlock
import com.huangguo.drama.domain.model.SceneCameraPreset
import com.huangguo.drama.domain.model.SceneTransitionType
import com.huangguo.drama.domain.model.ShotContinuityOverride
import com.huangguo.drama.domain.model.ShotOverrideAction
import com.huangguo.drama.domain.model.ShotPriorityTier
import com.huangguo.drama.domain.model.StateProvenance
import com.huangguo.drama.domain.model.StateProvenanceKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class ContinuityV2EngineTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun event(
        id: String,
        ep: Int = 1,
        shot: Int = 1,
        op: ContinuityDeltaOp = ContinuityDeltaOp.SET,
        category: ContinuityV2Category,
        subjectId: String,
        subjectName: String = subjectId,
        slotSuffix: String = "",
        visualTag: String = "",
        numericTier: Int? = null,
        variantId: String? = null,
        scope: PersistenceScope = PersistenceScope.SCENE,
        salience: SalienceLevel = SalienceLevel.HIGH,
        reviewStatus: ReviewStatus = ReviewStatus.AUTO_ACCEPTED
    ) = ContinuityDeltaEvent(
        id = id,
        sourceChapterId = "ch$ep",
        episodeNumber = ep,
        shotIndex = shot,
        op = op,
        category = category,
        subjectId = subjectId,
        subjectName = subjectName,
        slotSuffix = slotSuffix,
        visualTag = visualTag,
        numericTier = numericTier,
        variantId = variantId,
        scope = scope,
        salience = salience,
        reviewStatus = reviewStatus
    )

    private fun chapter(
        ep: Int,
        opening: SceneTransitionType = SceneTransitionType.SEAMLESS,
        blocks: List<SceneBlock> = emptyList(),
        events: List<ContinuityDeltaEvent> = emptyList(),
        priorities: Map<Int, ShotPriorityTier> = emptyMap(),
        tailAnchor: String = ""
    ) = ChapterContinuityEvents(
        projectId = "proj_1",
        episodeId = "ep_$ep",
        sourceChapterId = "ch$ep",
        episodeNumber = ep,
        openingTransition = opening,
        sceneBlocks = blocks,
        events = events,
        shotPriorities = priorities,
        tailAnchorImagePath = tailAnchor
    )

    private fun shots(ep: Int, count: Int, chars: List<String> = emptyList(), sceneId: String = ""): List<FoldShotMeta> =
        (1..count).map { idx ->
            FoldShotMeta(
                episodeId = "ep_$ep",
                episodeNumber = ep,
                shotIndex = idx,
                characterIds = chars,
                sceneId = sceneId
            )
        }

    private fun stateMapOf(result: ContinuityFoldResult, ep: Int, shot: Int): Map<String, ActiveContinuityState> =
        result.get(ep, shot)?.activeStates.orEmpty().associateBy { it.slotKey }

    @Test
    fun slotKey_singleSlotIgnoresSuffix_multiSlotNormalizesSuffix() {
        assertEquals(
            "COSTUME|char_lin|",
            ContinuitySlotKey.build(ContinuityV2Category.COSTUME, " char_lin ", "old_robe")
        )
        assertEquals(
            "AGE_STAGE|char_lin|",
            ContinuitySlotKey.build(ContinuityV2Category.AGE_STAGE, "char_lin", "child")
        )
        assertEquals(
            "DAMAGE_TIER|char_lin|",
            ContinuitySlotKey.build(ContinuityV2Category.DAMAGE_TIER, "char_lin", "chest")
        )
        assertEquals(
            "ARENA_DESTRUCTION|scene_1|",
            ContinuitySlotKey.build(ContinuityV2Category.ARENA_DESTRUCTION, "scene_1", "pillar")
        )
        assertEquals(
            "WEATHER_TIME|GLOBAL|",
            ContinuitySlotKey.build(ContinuityV2Category.WEATHER_TIME, "  ", "rain")
        )
        assertEquals(
            "LOCATION_STATE|scene_1|",
            ContinuitySlotKey.build(ContinuityV2Category.LOCATION_STATE, "scene_1", "fire")
        )

        assertEquals(
            "PROP|char_lin|silver_ring",
            ContinuitySlotKey.build(ContinuityV2Category.PROP, "char_lin", "  Silver   Ring ")
        )
        assertEquals(
            "INJURY_MAKEUP|char_lin|left_arm",
            ContinuitySlotKey.build(ContinuityV2Category.INJURY_MAKEUP, "char_lin", "Left\t Arm")
        )
        assertEquals(
            "RELATIONSHIP_ADDRESS|char_a|char_b",
            ContinuitySlotKey.build(ContinuityV2Category.RELATIONSHIP_ADDRESS, "char_a", "char_B")
        )
    }

    @Test
    fun fold_noIntraChapterBackPropagation_andShotDeltaForI2I() {
        val ch1 = chapter(
            ep = 1,
            events = listOf(
                event("e1", ep = 1, shot = 2, category = ContinuityV2Category.COSTUME, subjectId = "c1", visualTag = "玄色劲装", variantId = "v1", scope = PersistenceScope.ARC),
                event("e2", ep = 1, shot = 5, category = ContinuityV2Category.INJURY_MAKEUP, subjectId = "c1", slotSuffix = "left_arm", visualTag = "左臂绷带", scope = PersistenceScope.ARC)
            )
        )
        val result = ContinuityFoldEngine.foldProject(
            ContinuityFoldInput(
                projectId = "proj_1",
                chapters = listOf(ch1),
                shotsByEpisode = mapOf(1 to shots(1, 6, chars = listOf("c1")))
            )
        )
        val costumeKey = ContinuitySlotKey.build(ContinuityV2Category.COSTUME, "c1")
        val injuryKey = ContinuitySlotKey.build(ContinuityV2Category.INJURY_MAKEUP, "c1", "left_arm")

        assertTrue(stateMapOf(result, 1, 1).isEmpty())
        assertEquals("玄色劲装", stateMapOf(result, 1, 2)[costumeKey]?.visualTag)
        assertEquals("第2镜触发", stateMapOf(result, 1, 2)[costumeKey]?.provenance?.badgeLabel)
        assertEquals("v1", result.get(1, 2)?.activeCostumeVariantByChar?.get("c1"))
        assertNull(stateMapOf(result, 1, 4)[injuryKey])
        assertEquals("左臂绷带", stateMapOf(result, 1, 5)[injuryKey]?.visualTag)
        // Shot 3 unchanged -> empty I2I delta; shot 5 only carries new injury
        assertTrue(result.get(1, 3)?.deltaOnlyForI2I.isNullOrEmpty())
        assertEquals(listOf(injuryKey), result.get(1, 5)?.deltaOnlyForI2I?.map { it.slotKey })
    }

    @Test
    fun fold_transitionMatrixAcrossThreeGenreProfiles() {
        val costumeKey = ContinuitySlotKey.build(ContinuityV2Category.COSTUME, "c1")
        val injuryArcKey = ContinuitySlotKey.build(ContinuityV2Category.INJURY_MAKEUP, "c1", "chest")
        val injuryDayKey = ContinuitySlotKey.build(ContinuityV2Category.INJURY_MAKEUP, "c1", "cheek")
        val propArcKey = ContinuitySlotKey.build(ContinuityV2Category.PROP, "c1", "ring")
        val propSceneKey = ContinuitySlotKey.build(ContinuityV2Category.PROP, "c1", "cup")
        val weatherKey = ContinuitySlotKey.build(ContinuityV2Category.WEATHER_TIME, "GLOBAL")
        val locKey = ContinuitySlotKey.build(ContinuityV2Category.LOCATION_STATE, "s1")
        val ageKey = ContinuitySlotKey.build(ContinuityV2Category.AGE_STAGE, "c1")

        val ep1 = chapter(
            ep = 1,
            events = listOf(
                event("c", ep = 1, shot = 1, category = ContinuityV2Category.COSTUME, subjectId = "c1", visualTag = "礼服", variantId = "var_suit", scope = PersistenceScope.ARC),
                event("ia", ep = 1, shot = 1, category = ContinuityV2Category.INJURY_MAKEUP, subjectId = "c1", slotSuffix = "chest", visualTag = "胸口重伤", scope = PersistenceScope.ARC),
                event("id", ep = 1, shot = 1, category = ContinuityV2Category.INJURY_MAKEUP, subjectId = "c1", slotSuffix = "cheek", visualTag = "脸颊擦伤", scope = PersistenceScope.DAY),
                event("pa", ep = 1, shot = 1, category = ContinuityV2Category.PROP, subjectId = "c1", slotSuffix = "ring", visualTag = "银戒", scope = PersistenceScope.ARC),
                event("ps", ep = 1, shot = 1, category = ContinuityV2Category.PROP, subjectId = "c1", slotSuffix = "cup", visualTag = "茶杯", scope = PersistenceScope.SCENE),
                event("w", ep = 1, shot = 1, category = ContinuityV2Category.WEATHER_TIME, subjectId = "GLOBAL", visualTag = "暴雨", scope = PersistenceScope.SCENE),
                event("l", ep = 1, shot = 1, category = ContinuityV2Category.LOCATION_STATE, subjectId = "s1", visualTag = "玻璃碎裂", scope = PersistenceScope.SCENE),
                event("a", ep = 1, shot = 1, category = ContinuityV2Category.AGE_STAGE, subjectId = "c1", visualTag = "少年", scope = PersistenceScope.PERMANENT)
            )
        )
        val ep2SameDay = chapter(ep = 2, opening = SceneTransitionType.SAME_DAY_LATER)
        val ep3NextDay = chapter(ep = 3, opening = SceneTransitionType.NEXT_DAY)
        val ep4Skip = chapter(ep = 4, opening = SceneTransitionType.TIME_SKIP)

        // 1) FREQUENT_CHANGE (DOMINEERING_CEO)
        val ceo = ContinuityFoldEngine.foldProject(
            ContinuityFoldInput(
                projectId = "p",
                genre = DramaGenre.DOMINEERING_CEO,
                chapters = listOf(ep1, ep2SameDay, ep3NextDay, ep4Skip),
                shotsByEpisode = mapOf(
                    1 to shots(1, 1, listOf("c1"), "s1"),
                    2 to shots(2, 1, listOf("c1"), "s1"),
                    3 to shots(3, 1, listOf("c1"), "s1"),
                    4 to shots(4, 1, listOf("c1"), "s1")
                )
            )
        )
        val ceoEp2 = stateMapOf(ceo, 2, 1)
        assertEquals(ReviewStatus.PENDING_REVIEW, ceoEp2[costumeKey]?.reviewStatus)
        // Downgraded PENDING_REVIEW costume must not auto-force variant override
        assertNull(ceo.get(2, 1)?.activeCostumeVariantByChar?.get("c1"))
        assertEquals(StateProvenanceKind.INHERITED_PREV_EPISODE, ceoEp2[injuryArcKey]?.provenance?.kind)
        assertEquals("承接第1话", ceoEp2[injuryArcKey]?.provenance?.badgeLabel)
        assertNotNull(ceoEp2[injuryDayKey])
        assertNotNull(ceoEp2[propArcKey])
        assertNull(ceoEp2[propSceneKey])
        assertNull(ceoEp2[weatherKey])
        assertNull(ceoEp2[locKey])

        val ceoEp3 = stateMapOf(ceo, 3, 1)
        assertNull(ceoEp3[costumeKey])
        assertNotNull(ceoEp3[injuryArcKey])
        assertNull(ceoEp3[injuryDayKey])
        assertNotNull(ceoEp3[propArcKey])
        assertNotNull(ceoEp3[ageKey])

        val ceoEp4 = stateMapOf(ceo, 4, 1)
        assertNull(ceoEp4[costumeKey])
        assertEquals(ReviewStatus.PENDING_REVIEW, ceoEp4[injuryArcKey]?.reviewStatus)
        assertNotNull(ceoEp4[ageKey])

        // 2) ARC_PERSISTENT (XIANXIA_FANTASY)
        val xianxia = ContinuityFoldEngine.foldProject(
            ContinuityFoldInput(
                projectId = "p",
                genre = DramaGenre.XIANXIA_FANTASY,
                chapters = listOf(ep1, ep2SameDay, ep3NextDay, ep4Skip),
                shotsByEpisode = mapOf(
                    1 to shots(1, 1, listOf("c1"), "s1"),
                    2 to shots(2, 1, listOf("c1"), "s1"),
                    3 to shots(3, 1, listOf("c1"), "s1"),
                    4 to shots(4, 1, listOf("c1"), "s1")
                )
            )
        )
        assertEquals(ReviewStatus.AUTO_ACCEPTED, stateMapOf(xianxia, 2, 1)[costumeKey]?.reviewStatus)
        assertEquals("var_suit", xianxia.get(2, 1)?.activeCostumeVariantByChar?.get("c1"))
        assertEquals(ReviewStatus.AUTO_ACCEPTED, stateMapOf(xianxia, 3, 1)[costumeKey]?.reviewStatus)
        assertEquals(ReviewStatus.PENDING_REVIEW, stateMapOf(xianxia, 4, 1)[costumeKey]?.reviewStatus)

        // 3) STANDARD (NOVEL_GENERAL) follows event scope
        val standardEp1 = chapter(
            ep = 1,
            events = listOf(
                event("cs", ep = 1, shot = 1, category = ContinuityV2Category.COSTUME, subjectId = "c1", visualTag = "外套", scope = PersistenceScope.SCENE),
                event("cd", ep = 1, shot = 1, category = ContinuityV2Category.COSTUME, subjectId = "c2", visualTag = "毛衣", scope = PersistenceScope.DAY),
                event("ca", ep = 1, shot = 1, category = ContinuityV2Category.COSTUME, subjectId = "c3", visualTag = "制服", scope = PersistenceScope.ARC)
            )
        )
        val standard = ContinuityFoldEngine.foldProject(
            ContinuityFoldInput(
                projectId = "p",
                genre = DramaGenre.NOVEL_GENERAL,
                chapters = listOf(standardEp1, ep2SameDay, ep3NextDay, ep4Skip),
                shotsByEpisode = mapOf(
                    1 to shots(1, 1, listOf("c1", "c2", "c3")),
                    2 to shots(2, 1, listOf("c1", "c2", "c3")),
                    3 to shots(3, 1, listOf("c1", "c2", "c3")),
                    4 to shots(4, 1, listOf("c1", "c2", "c3"))
                )
            )
        )
        val s2 = stateMapOf(standard, 2, 1)
        assertNull(s2[ContinuitySlotKey.build(ContinuityV2Category.COSTUME, "c1")])
        assertNotNull(s2[ContinuitySlotKey.build(ContinuityV2Category.COSTUME, "c2")])
        assertNotNull(s2[ContinuitySlotKey.build(ContinuityV2Category.COSTUME, "c3")])

        val s3 = stateMapOf(standard, 3, 1)
        assertNull(s3[ContinuitySlotKey.build(ContinuityV2Category.COSTUME, "c2")])
        assertEquals(ReviewStatus.AUTO_ACCEPTED, s3[ContinuitySlotKey.build(ContinuityV2Category.COSTUME, "c3")]?.reviewStatus)

        val s4 = stateMapOf(standard, 4, 1)
        assertEquals(ReviewStatus.PENDING_REVIEW, s4[ContinuitySlotKey.build(ContinuityV2Category.COSTUME, "c3")]?.reviewStatus)
    }

    @Test
    fun fold_damageAndArenaDestructionAreMonotonic_untilClearOrRest() {
        val dmgKey = ContinuitySlotKey.build(ContinuityV2Category.DAMAGE_TIER, "hero")
        val arenaKey = ContinuitySlotKey.build(ContinuityV2Category.ARENA_DESTRUCTION, "boss_room")
        val ch1 = chapter(
            ep = 1,
            events = listOf(
                event("d1", ep = 1, shot = 1, category = ContinuityV2Category.DAMAGE_TIER, subjectId = "hero", visualTag = "轻损", numericTier = 1),
                event("d2", ep = 1, shot = 2, category = ContinuityV2Category.DAMAGE_TIER, subjectId = "hero", visualTag = "破甲血迹", numericTier = 2),
                event("d3", ep = 1, shot = 3, op = ContinuityDeltaOp.UPDATE, category = ContinuityV2Category.DAMAGE_TIER, subjectId = "hero", visualTag = "轻微灰尘", numericTier = 1),
                event("a1", ep = 1, shot = 1, category = ContinuityV2Category.ARENA_DESTRUCTION, subjectId = "boss_room", visualTag = "地面龟裂", numericTier = 1),
                event("a2", ep = 1, shot = 2, category = ContinuityV2Category.ARENA_DESTRUCTION, subjectId = "boss_room", visualTag = "坍塌废墟", numericTier = 2),
                event("a3", ep = 1, shot = 3, category = ContinuityV2Category.ARENA_DESTRUCTION, subjectId = "boss_room", visualTag = "完好", numericTier = 0),
                event("d4", ep = 1, shot = 4, op = ContinuityDeltaOp.CLEAR, category = ContinuityV2Category.DAMAGE_TIER, subjectId = "hero")
            )
        )
        val ch2Rest = chapter(ep = 2, opening = SceneTransitionType.SAME_DAY_LATER)
        val result = ContinuityFoldEngine.foldProject(
            ContinuityFoldInput(
                projectId = "p",
                chapters = listOf(ch1, ch2Rest),
                shotsByEpisode = mapOf(
                    1 to shots(1, 4, listOf("hero"), "boss_room"),
                    2 to shots(2, 1, listOf("hero"), "boss_room")
                )
            )
        )
        // Downgrade ignored on shot 3
        assertEquals(2, stateMapOf(result, 1, 3)[dmgKey]?.numericTier)
        assertEquals("破甲血迹", stateMapOf(result, 1, 3)[dmgKey]?.visualTag)
        assertEquals(2, stateMapOf(result, 1, 3)[arenaKey]?.numericTier)
        // Explicit CLEAR resets damage on shot 4
        assertNull(stateMapOf(result, 1, 4)[dmgKey])
        // Arena destruction persists inside seamless fight, then clears on SAME_DAY_LATER rest
        assertEquals(2, stateMapOf(result, 1, 4)[arenaKey]?.numericTier)
        assertNull(stateMapOf(result, 2, 1)[arenaKey])
    }

    @Test
    fun fold_povFreezeKeepsOffscreenCharacter_whileGlobalTimeSkipDecays() {
        val costumeA = ContinuitySlotKey.build(ContinuityV2Category.COSTUME, "char_a")
        val weatherKey = ContinuitySlotKey.build(ContinuityV2Category.WEATHER_TIME, "GLOBAL")
        val ch1 = chapter(
            ep = 1,
            events = listOf(
                event("e1", ep = 1, shot = 1, category = ContinuityV2Category.COSTUME, subjectId = "char_a", visualTag = "雨衣", scope = PersistenceScope.DAY),
                event("e2", ep = 1, shot = 1, category = ContinuityV2Category.WEATHER_TIME, subjectId = "GLOBAL", visualTag = "暴雨", scope = PersistenceScope.SCENE)
            )
        )
        val ch2Pov = chapter(ep = 2, opening = SceneTransitionType.POV_SWITCH)
        val ch3NextDayOther = chapter(ep = 3, opening = SceneTransitionType.NEXT_DAY)
        val ch4Skip = chapter(ep = 4, opening = SceneTransitionType.TIME_SKIP)

        val result = ContinuityFoldEngine.foldProject(
            ContinuityFoldInput(
                projectId = "p",
                genre = DramaGenre.DOMINEERING_CEO,
                chapters = listOf(ch1, ch2Pov, ch3NextDayOther, ch4Skip),
                shotsByEpisode = mapOf(
                    1 to shots(1, 1, listOf("char_a")),
                    2 to shots(2, 1, listOf("char_b")),
                    3 to shots(3, 1, listOf("char_b")),
                    4 to shots(4, 1, listOf("char_b"))
                )
            )
        )
        assertEquals("雨衣", stateMapOf(result, 2, 1)[costumeA]?.visualTag)
        assertNull(stateMapOf(result, 2, 1)[weatherKey])
        // Still absent on ch3 NEXT_DAY -> frozen
        assertEquals("雨衣", stateMapOf(result, 3, 1)[costumeA]?.visualTag)
        // Global TIME_SKIP decays even absent character
        assertNull(stateMapOf(result, 4, 1)[costumeA])
    }

    @Test
    fun fold_flashbackSandboxIsolatesMidChapterAndChapterEndMutations() {
        val costumeKey = ContinuitySlotKey.build(ContinuityV2Category.COSTUME, "c1")
        val propKey = ContinuitySlotKey.build(ContinuityV2Category.PROP, "c1", "wood_sword")
        val weatherKey = ContinuitySlotKey.build(ContinuityV2Category.WEATHER_TIME, "GLOBAL")
        val ch1 = chapter(
            ep = 1,
            blocks = listOf(
                SceneBlock("sb1", "ch1", 1, 2, sceneId = "present", transitionFromPrev = SceneTransitionType.SEAMLESS, isFlashback = false),
                SceneBlock("sb2", "ch1", 3, 4, sceneId = "past", transitionFromPrev = SceneTransitionType.FLASHBACK, isFlashback = true),
                SceneBlock("sb3", "ch1", 5, 5, sceneId = "present", transitionFromPrev = SceneTransitionType.SEAMLESS, isFlashback = false),
                SceneBlock("sb4", "ch1", 6, 6, sceneId = "dream", transitionFromPrev = SceneTransitionType.FLASHBACK, isFlashback = true)
            ),
            events = listOf(
                event("p1", ep = 1, shot = 1, category = ContinuityV2Category.COSTUME, subjectId = "c1", visualTag = "现代西装", scope = PersistenceScope.ARC),
                event("pw", ep = 1, shot = 1, category = ContinuityV2Category.WEATHER_TIME, subjectId = "GLOBAL", visualTag = "晴天", scope = PersistenceScope.SCENE),
                event("fb1", ep = 1, shot = 3, category = ContinuityV2Category.COSTUME, subjectId = "c1", visualTag = "童年布衣", scope = PersistenceScope.ARC),
                event("fb2", ep = 1, shot = 3, category = ContinuityV2Category.PROP, subjectId = "c1", slotSuffix = "wood_sword", visualTag = "木剑", scope = PersistenceScope.ARC),
                event("end_fb", ep = 1, shot = 6, category = ContinuityV2Category.COSTUME, subjectId = "c1", visualTag = "梦境白袍", scope = PersistenceScope.ARC)
            )
        )
        val ch2 = chapter(ep = 2, opening = SceneTransitionType.SEAMLESS)
        val result = ContinuityFoldEngine.foldProject(
            ContinuityFoldInput(
                projectId = "p",
                chapters = listOf(ch1, ch2),
                shotsByEpisode = mapOf(
                    1 to shots(1, 6, listOf("c1")),
                    2 to shots(2, 1, listOf("c1"), "present")
                )
            )
        )
        assertTrue(result.get(1, 3)?.isFlashback == true)
        assertEquals("童年布衣", stateMapOf(result, 1, 3)[costumeKey]?.visualTag)
        assertEquals("木剑", stateMapOf(result, 1, 3)[propKey]?.visualTag)

        assertFalse(result.get(1, 5)?.isFlashback == true)
        assertEquals("现代西装", stateMapOf(result, 1, 5)[costumeKey]?.visualTag)
        assertNull(stateMapOf(result, 1, 5)[propKey])
        // Main scene weather must survive exiting flashback
        assertEquals("晴天", stateMapOf(result, 1, 5)[weatherKey]?.visualTag)

        assertTrue(result.get(1, 6)?.isFlashback == true)
        assertEquals("梦境白袍", stateMapOf(result, 1, 6)[costumeKey]?.visualTag)

        // Chapter-end flashback must NOT leak into episodeEndStates or chapter 2
        assertEquals("现代西装", result.episodeEndStates[1]?.firstOrNull { it.slotKey == costumeKey }?.visualTag)
        assertEquals("现代西装", stateMapOf(result, 2, 1)[costumeKey]?.visualTag)
    }

    @Test
    fun fold_relationshipAddressMatrixPersistsAcrossTimeSkip() {
        val ch1 = chapter(
            ep = 1,
            events = listOf(
                event("r1", ep = 1, shot = 1, category = ContinuityV2Category.RELATIONSHIP_ADDRESS, subjectId = "char_lin", slotSuffix = "char_Su", visualTag = "苏师姐", scope = PersistenceScope.ARC),
                event("r2", ep = 1, shot = 2, category = ContinuityV2Category.RELATIONSHIP_ADDRESS, subjectId = "char_lin", slotSuffix = "char_boss", visualTag = "前辈", scope = PersistenceScope.ARC)
            )
        )
        val ch2 = chapter(
            ep = 2,
            opening = SceneTransitionType.TIME_SKIP,
            events = listOf(
                event("r3", ep = 2, shot = 1, op = ContinuityDeltaOp.UPDATE, category = ContinuityV2Category.RELATIONSHIP_ADDRESS, subjectId = "char_lin", slotSuffix = "char_su", visualTag = "阿青", scope = PersistenceScope.ARC)
            )
        )
        val result = ContinuityFoldEngine.foldProject(
            ContinuityFoldInput(
                projectId = "p",
                chapters = listOf(ch1, ch2),
                shotsByEpisode = mapOf(1 to shots(1, 2, listOf("char_lin")), 2 to shots(2, 1, listOf("char_lin")))
            )
        )
        assertEquals(mapOf("char_lin->char_Su" to "苏师姐", "char_lin->char_boss" to "前辈"), result.get(1, 2)?.activeAddresses)
        assertEquals(mapOf("char_lin->char_su" to "阿青", "char_lin->char_boss" to "前辈"), result.get(2, 1)?.activeAddresses)
    }

    @Test
    fun fold_shotOverridesAndLegacyManualPriorityStack() {
        val costumeKey = ContinuitySlotKey.build(ContinuityV2Category.COSTUME, "c_lin")
        val injuryKey = ContinuitySlotKey.build(ContinuityV2Category.INJURY_MAKEUP, "c_lin", "arm")

        val legacyManual = ContinuityEntry(
            id = "m1",
            projectId = "p",
            category = ContinuityCategory.COSTUME,
            subjectName = "林渊",
            description = "人工锁白衣",
            startEpisodeIndex = 1,
            endEpisodeIndex = 3,
            isActive = true,
            origin = ContinuityOrigin.MANUAL
        )
        val legacyAutoIgnored = ContinuityEntry(
            id = "a1",
            projectId = "p",
            category = ContinuityCategory.INJURY_MAKEUP,
            subjectName = "林渊",
            description = "应忽略AUTO",
            startEpisodeIndex = 1,
            endEpisodeIndex = 5,
            isActive = true,
            origin = ContinuityOrigin.AUTO
        )

        val ch1 = chapter(
            ep = 1,
            events = listOf(
                event("e1", ep = 1, shot = 1, category = ContinuityV2Category.COSTUME, subjectId = "c_lin", visualTag = "LLM黑衣", scope = PersistenceScope.ARC),
                event("e2", ep = 1, shot = 1, category = ContinuityV2Category.INJURY_MAKEUP, subjectId = "c_lin", slotSuffix = "arm", visualTag = "划伤", scope = PersistenceScope.ARC),
                event("e3", ep = 1, shot = 4, category = ContinuityV2Category.COSTUME, subjectId = "c_lin", visualTag = "LLM红衣", scope = PersistenceScope.ARC)
            )
        )
        val ch2 = chapter(ep = 2, opening = SceneTransitionType.NEXT_DAY)

        val overrides = listOf(
            // Suppress injury only on shot 2
            ShotContinuityOverride("ov_sup", "p", "ep_1", 1, 2, injuryKey, ShotOverrideAction.SUPPRESS_THIS_SHOT),
            // Clear injury permanently from shot 4
            ShotContinuityOverride("ov_clr", "p", "ep_1", 1, 4, injuryKey, ShotOverrideAction.CLEAR_FROM_THIS_SHOT),
            // Pin costume from shot 3 (beats legacy manual and subsequent LLM event on shot 4 + next day decay)
            ShotContinuityOverride(
                id = "ov_pin",
                projectId = "p",
                episodeId = "ep_1",
                episodeNumber = 1,
                shotIndex = 3,
                slotKey = costumeKey,
                action = ShotOverrideAction.PIN_FROM_THIS_SHOT,
                pinnedCategory = ContinuityV2Category.COSTUME,
                pinnedSubjectId = "c_lin",
                pinnedSubjectName = "林渊",
                pinnedVisualTag = "单镜锁金甲",
                pinnedVariantId = "var_gold",
                pinnedScope = PersistenceScope.ARC
            ),
            // Clear costume starting ep 2 shot 1 (beats legacy manual starting ep 1!)
            ShotContinuityOverride("ov_clr_costume", "p", "ep_2", 2, 1, costumeKey, ShotOverrideAction.CLEAR_FROM_THIS_SHOT)
        )

        val result = ContinuityFoldEngine.foldProject(
            ContinuityFoldInput(
                projectId = "p",
                genre = DramaGenre.DOMINEERING_CEO,
                chapters = listOf(ch1, ch2),
                shotsByEpisode = mapOf(1 to shots(1, 5, listOf("c_lin")), 2 to shots(2, 1, listOf("c_lin"))),
                shotOverrides = overrides,
                legacyManualEntries = listOf(legacyManual, legacyAutoIgnored),
                characterNameToId = mapOf("林渊" to "c_lin")
            )
        )

        // Shot 1: legacy MANUAL beats LLM
        assertEquals("人工锁白衣", stateMapOf(result, 1, 1)[costumeKey]?.visualTag)
        assertEquals(StateProvenanceKind.LEGACY_MANUAL_ENTRY, stateMapOf(result, 1, 1)[costumeKey]?.provenance?.kind)
        assertEquals("划伤", stateMapOf(result, 1, 1)[injuryKey]?.visualTag)
        // Shot 2: SUPPRESS_THIS_SHOT hides injury for this shot only
        assertNull(stateMapOf(result, 1, 2)[injuryKey])
        // Shot 3: injury returns; PIN beats legacy MANUAL
        assertEquals("划伤", stateMapOf(result, 1, 3)[injuryKey]?.visualTag)
        assertEquals("单镜锁金甲", stateMapOf(result, 1, 3)[costumeKey]?.visualTag)
        assertEquals("手动锁", stateMapOf(result, 1, 3)[costumeKey]?.provenance?.badgeLabel)
        assertEquals("var_gold", result.get(1, 3)?.activeCostumeVariantByChar?.get("c_lin"))
        // Shot 4: PIN beats LLM red robe; CLEAR removes injury
        assertEquals("单镜锁金甲", stateMapOf(result, 1, 4)[costumeKey]?.visualTag)
        assertNull(stateMapOf(result, 1, 4)[injuryKey])
        // Ep 2 Shot 1: CLEAR_FROM_THIS_SHOT removes costume & suppresses legacy manual covering ep 1..3
        assertNull(stateMapOf(result, 2, 1)[costumeKey])
    }

    @Test
    fun fold_seasonRebaseTruncatesHistory_andStaysFastFor50Chapters() {
        val costumeKey = ContinuitySlotKey.build(ContinuityV2Category.COSTUME, "c1")
        val oldKey = ContinuitySlotKey.build(ContinuityV2Category.PROP, "c1", "old_token")
        val chapters = (1..50).map { ep ->
            chapter(
                ep = ep,
                opening = if (ep == 20) SceneTransitionType.NEXT_DAY else SceneTransitionType.SEAMLESS,
                events = when (ep) {
                    1 -> listOf(event("old", ep = 1, shot = 1, category = ContinuityV2Category.PROP, subjectId = "c1", slotSuffix = "old_token", visualTag = "旧令牌", scope = PersistenceScope.ARC))
                    25 -> listOf(event("e25", ep = 25, shot = 2, category = ContinuityV2Category.COSTUME, subjectId = "c1", visualTag = "宗主袍", scope = PersistenceScope.ARC))
                    else -> emptyList()
                }
            )
        }
        val baseline = ArcBaselineCheckpoint(
            id = "b20",
            projectId = "p",
            effectiveFromEpisode = 20,
            label = "第一季完结基线",
            baselineStates = listOf(
                ActiveContinuityState(
                    slotKey = costumeKey,
                    category = ContinuityV2Category.COSTUME,
                    subjectId = "c1",
                    subjectName = "林渊",
                    visualTag = "成年青衫",
                    scope = PersistenceScope.DAY,
                    salience = SalienceLevel.HIGH,
                    provenance = StateProvenance(StateProvenanceKind.INHERITED_PREV_EPISODE, 19)
                )
            )
        )
        val shotsMap = (1..50).associateWith { ep -> shots(ep, 4, listOf("c1")) }
        val input = ContinuityFoldInput(
            projectId = "p",
            genre = DramaGenre.DOMINEERING_CEO,
            chapters = chapters,
            shotsByEpisode = shotsMap,
            baselines = listOf(baseline)
        )

        // Warm-up run for JIT stability
        ContinuityFoldEngine.foldProject(input)
        val startNs = System.nanoTime()
        val result = ContinuityFoldEngine.foldProject(input)
        val elapsedMs = (System.nanoTime() - startNs) / 1_000_000.0

        // Episodes prior to baseline skipped
        assertNull(result.get(19, 1))
        // Baseline states are NOT decayed on effectiveFromEpisode opening transition
        assertEquals("成年青衫", stateMapOf(result, 20, 1)[costumeKey]?.visualTag)
        assertEquals(StateProvenanceKind.ARC_BASELINE, stateMapOf(result, 20, 1)[costumeKey]?.provenance?.kind)
        assertEquals("第一季完结基线", stateMapOf(result, 20, 1)[costumeKey]?.provenance?.badgeLabel)
        assertNull(stateMapOf(result, 20, 1)[oldKey])
        assertEquals("宗主袍", stateMapOf(result, 25, 2)[costumeKey]?.visualTag)
        assertTrue("Expected 50-chapter fold < 50ms (target < 20ms), got ${elapsedMs}ms", elapsedMs < 50.0)
    }

    @Test
    fun fold_anchorRecommendationPriorityOrder() {
        val presets = listOf(
            SceneCameraPreset("preset_exact", "s_inn", "正反打左", "DAY", isBankCut = false, referenceImagePath = "/preset_exact.png"),
            SceneCameraPreset("preset_bank", "s_inn", "定场全景", "DAY", isBankCut = true, referenceImagePath = "/preset_bank.png"),
            SceneCameraPreset("preset_plain", "s_room", "内景", "NIGHT", isBankCut = false, referenceImagePath = "/preset_plain.png")
        )
        val ch1 = chapter(ep = 1, tailAnchor = "/ep1_tail.png")
        val ch2 = chapter(
            ep = 2,
            opening = SceneTransitionType.SEAMLESS,
            blocks = listOf(
                SceneBlock("b1", "ch2", 1, 1, sceneId = "s_inn", bankEstablishingPath = "/block_bank.png", cameraPresetId = "preset_exact"),
                SceneBlock("b2", "ch2", 2, 2, sceneId = "s_inn", cameraPresetId = "preset_exact"),
                SceneBlock("b3", "ch2", 3, 3, sceneId = "s_inn"),
                SceneBlock("b4", "ch2", 4, 4, sceneId = "s_room")
            ),
            priorities = mapOf(1 to ShotPriorityTier.KEY_SHOT)
        )
        val ch3 = chapter(ep = 3, opening = SceneTransitionType.SEAMLESS)
        val res = ContinuityFoldEngine.foldProject(
            ContinuityFoldInput(
                projectId = "p",
                chapters = listOf(ch1, ch2, ch3),
                shotsByEpisode = mapOf(1 to shots(1, 1), 2 to shots(2, 4), 3 to shots(3, 1)),
                sceneCameraPresets = presets
            )
        )
        assertEquals("/block_bank.png", res.get(2, 1)?.recommendedAnchorImagePath)
        assertEquals(ShotPriorityTier.KEY_SHOT, res.get(2, 1)?.shotPriorityTier)
        assertEquals("/preset_exact.png", res.get(2, 2)?.recommendedAnchorImagePath)
        assertEquals(ShotPriorityTier.TRANSITION_SHOT, res.get(2, 2)?.shotPriorityTier)
        assertEquals("/preset_bank.png", res.get(2, 3)?.recommendedAnchorImagePath)
        assertEquals("/preset_plain.png", res.get(2, 4)?.recommendedAnchorImagePath)
        assertEquals("/ep1_tail.png", res.get(3, 1)?.recommendedAnchorImagePath)
    }

    @Test
    fun store_atomicRoundTrip_upsertRemove_andCorruptFileQuarantine() {
        val baseDir = tempFolder.newFolder("continuity_v2_test")
        val store = ContinuityV2Store(baseDir)
        val projectId = "proj/special:01"

        assertFalse(store.hasSnapshot(projectId))
        val empty = store.loadSnapshot(projectId)
        assertEquals(projectId, empty.projectId)

        val full = ContinuityV2ProjectSnapshot(
            projectId = projectId,
            visualStandards = ProjectVisualStandards(
                projectId = projectId,
                worldStyleLock = "古风仙侠青瓦白墙",
                worldForbiddenTokens = "现代拉链,霓虹招牌"
            ),
            colorScripts = listOf(ColorScriptPreset("day", "日常清透", "soft daylight", 0xFFFFFFFF)),
            sceneCameraPresets = listOf(SceneCameraPreset("pr1", "s1", "定场全景", "DAY", true, "/bank.png"))
        )
        store.saveSnapshot(full)
        assertTrue(store.hasSnapshot(projectId))

        store.upsertChapterEvents(projectId, chapter(1, tailAnchor = "/t1.png"))
        store.upsertChapterEvents(projectId, chapter(1, tailAnchor = "/t1_new.png"))
        store.upsertShotOverride(
            projectId,
            ShotContinuityOverride("o1", projectId, "ep_1", 1, 2, "COSTUME|c1|", ShotOverrideAction.SUPPRESS_THIS_SHOT)
        )
        store.saveArcBaseline(projectId, ArcBaselineCheckpoint("b1", projectId, 1, label = "开局基线"))
        store.upsertCharacterProfile(
            projectId,
            CharacterContinuityProfile("c1", immutableIdentityAnchor = "墨发金瞳", dominantHand = "LEFT")
        )
        store.upsertForeshadowing(
            projectId,
            ForeshadowingEntry("f1", projectId, plantedEpisode = 1, visualCue = "银戒蛇纹", status = ForeshadowingStatus.OPEN)
        )

        // Fresh store instance reads directly from disk
        val reloaded = ContinuityV2Store(baseDir).loadSnapshot(projectId)
        assertEquals(1, reloaded.chapters.size)
        assertEquals("/t1_new.png", reloaded.chapters.single().tailAnchorImagePath)
        assertEquals(1, reloaded.shotOverrides.size)
        assertEquals(1, reloaded.baselines.size)
        assertEquals("LEFT", reloaded.characterProfiles.single().dominantHand)
        assertEquals("银戒蛇纹", reloaded.foreshadowings.single().visualCue)
        assertEquals("古风仙侠青瓦白墙", reloaded.visualStandards.worldStyleLock)
        // No leftover .tmp files
        assertTrue(baseDir.listFiles().orEmpty().none { it.name.endsWith(".tmp") })

        store.removeShotOverride(projectId, "o1")
        assertTrue(store.loadSnapshot(projectId).shotOverrides.isEmpty())

        // Corrupt file triggers quarantine + clean fallback
        val targetFile = File(baseDir, "continuity_v2_${ContinuityStateStore.toSafeProjectId(projectId)}.json")
        assertTrue(targetFile.exists())
        targetFile.writeText("{corrupted-json", Charsets.UTF_8)

        val fallback = store.loadSnapshot(projectId)
        assertEquals(projectId, fallback.projectId)
        assertTrue(fallback.chapters.isEmpty())
        assertFalse(store.hasSnapshot(projectId))
        assertTrue(baseDir.listFiles().orEmpty().any { it.name.contains(".corrupt.") })

        // deleteSnapshot purges main snapshot + corrupt quarantine files + cache
        store.upsertChapterEvents(projectId, ChapterContinuityEvents(projectId, "ep1", "ch1", 1))
        assertTrue(store.hasSnapshot(projectId))
        store.deleteSnapshot(projectId)
        assertFalse(store.hasSnapshot(projectId))
        assertTrue(baseDir.listFiles().orEmpty().none { it.name.contains(".corrupt.") })
    }

    @Test
    fun seasonRebase_doesNotResurrectPreBaselineLegacyManualEntries() {
        val costumeSlot = ContinuitySlotKey.build(ContinuityV2Category.COSTUME, "c1")
        val legacy = ContinuityEntry(
            id = "legacy_m1",
            projectId = "p1",
            category = ContinuityCategory.COSTUME,
            subjectName = "林渊",
            description = "旧白袍",
            startEpisodeIndex = 1,
            endEpisodeIndex = null,
            origin = ContinuityOrigin.MANUAL
        )
        val baseline = ArcBaselineCheckpoint(
            id = "cp10",
            projectId = "p1",
            effectiveFromEpisode = 10,
            label = "第二卷基线",
            baselineStates = listOf(
                ActiveContinuityState(
                    slotKey = costumeSlot,
                    category = ContinuityV2Category.COSTUME,
                    subjectId = "c1",
                    subjectName = "林渊",
                    visualTag = "黑金战甲",
                    scope = PersistenceScope.ARC,
                    salience = SalienceLevel.HIGH,
                    provenance = StateProvenance(StateProvenanceKind.ARC_BASELINE, 10, badgeLabel = "第二卷基线")
                )
            )
        )
        val ep10 = ChapterContinuityEvents("p1", "e10", "ch10", 10)
        val result = ContinuityFoldEngine.foldProject(
            ContinuityFoldInput(
                projectId = "p1",
                chapters = listOf(ep10),
                shotsByEpisode = mapOf(10 to listOf(FoldShotMeta("e10", 10, 1, listOf("c1")))),
                baselines = listOf(baseline),
                legacyManualEntries = listOf(legacy),
                characterNameToId = mapOf("林渊" to "c1")
            )
        )
        val resolved = requireNotNull(result.get(10, 1))
        val activeCostume = resolved.activeStates.single { it.slotKey == costumeSlot }
        assertEquals("黑金战甲", activeCostume.visualTag)
    }

    @Test
    fun wholeChapterFlashback_restoresPreviousSceneIdForNextSeamlessChapter() {
        val weatherSlot = ContinuitySlotKey.build(ContinuityV2Category.WEATHER_TIME, "GLOBAL")
        val ep1 = ChapterContinuityEvents(
            projectId = "p1", episodeId = "e1", sourceChapterId = "ch1", episodeNumber = 1,
            events = listOf(
                ContinuityDeltaEvent(
                    id = "ev1", sourceChapterId = "ch1", episodeNumber = 1, shotIndex = 1,
                    op = ContinuityDeltaOp.SET, category = ContinuityV2Category.WEATHER_TIME,
                    subjectId = "GLOBAL", subjectName = "全局", visualTag = "暴雨夜",
                    scope = PersistenceScope.SCENE, salience = SalienceLevel.HIGH
                )
            )
        )
        val ep2Flashback = ChapterContinuityEvents(
            projectId = "p1", episodeId = "e2", sourceChapterId = "ch2", episodeNumber = 2,
            openingTransition = SceneTransitionType.FLASHBACK
        )
        val ep3Seamless = ChapterContinuityEvents(
            projectId = "p1", episodeId = "e3", sourceChapterId = "ch3", episodeNumber = 3,
            openingTransition = SceneTransitionType.SEAMLESS
        )
        val result = ContinuityFoldEngine.foldProject(
            ContinuityFoldInput(
                projectId = "p1",
                chapters = listOf(ep1, ep2Flashback, ep3Seamless),
                shotsByEpisode = mapOf(
                    1 to listOf(FoldShotMeta("e1", 1, 1, sceneId = "scene_street")),
                    2 to listOf(FoldShotMeta("e2", 2, 1, sceneId = "scene_childhood_room")),
                    3 to listOf(FoldShotMeta("e3", 3, 1, sceneId = "scene_street"))
                )
            )
        )
        val ep3Shot1 = requireNotNull(result.get(3, 1))
        assertTrue(ep3Shot1.activeStates.any { it.slotKey == weatherSlot && it.visualTag == "暴雨夜" })
    }

    @Test
    fun store_mutateSnapshot_andReorderEpisodesWithRollback() {
        val baseDir = tempFolder.newFolder("v2_reorder")
        val store = ContinuityV2Store(baseDir)
        val pid = "proj_reorder"
        store.mutateSnapshot(pid) { snap ->
            snap.copy(
                chapters = listOf(
                    ChapterContinuityEvents(pid, "e1", "ch1", 1),
                    ChapterContinuityEvents(pid, "e2", "ch2", 2)
                ),
                foreshadowings = listOf(
                    ForeshadowingEntry("f1", pid, plantedEpisode = 2, visualCue = "古玉裂纹")
                )
            )
        }
        val rollback = store.reorderEpisodes(pid, listOf(2, 1))
        val reordered = store.loadSnapshot(pid)
        assertEquals(listOf("e2", "e1"), reordered.chapters.map { it.episodeId })
        assertEquals(listOf(1, 2), reordered.chapters.map { it.episodeNumber })
        assertEquals(1, reordered.foreshadowings.single().plantedEpisode)

        rollback()
        val restored = store.loadSnapshot(pid)
        assertEquals(listOf("e1", "e2"), restored.chapters.map { it.episodeId })
        assertEquals(2, restored.foreshadowings.single().plantedEpisode)
    }
}
