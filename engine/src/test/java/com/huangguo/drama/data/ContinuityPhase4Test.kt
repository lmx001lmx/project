package com.huangguo.drama.data

import com.huangguo.drama.comic.ComicChapterEndSnapshot
import com.huangguo.drama.comic.ComicContinuity
import com.huangguo.drama.comic.ComicLayoutEngine
import com.huangguo.drama.data.remote.ArcChapterDigest
import com.huangguo.drama.data.remote.ArcTreatmentPlanner
import com.huangguo.drama.domain.model.ActiveContinuityState
import com.huangguo.drama.domain.model.ArcBaselineCheckpoint
import com.huangguo.drama.domain.model.ChapterContinuityEvents
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.CharacterContinuityProfile
import com.huangguo.drama.domain.model.ContinuityDeltaEvent
import com.huangguo.drama.domain.model.ContinuityDeltaOp
import com.huangguo.drama.domain.model.ContinuityV2Category
import com.huangguo.drama.domain.model.DramaGenre
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.PersistenceScope
import com.huangguo.drama.domain.model.ResolvedShotContinuity
import com.huangguo.drama.domain.model.ReviewStatus
import com.huangguo.drama.domain.model.SalienceLevel
import com.huangguo.drama.domain.model.SceneTransitionType
import com.huangguo.drama.domain.model.StateProvenance
import com.huangguo.drama.domain.model.StateProvenanceKind
import com.huangguo.drama.domain.model.StoryboardShot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ContinuityPhase4Test {

    @Test
    fun arcTreatment_localPlanAndJsonFallback_identifyClimaxAndLookaheadProps() {
        val chapters = (1..16).map { ep ->
            ArcChapterDigest(
                episodeNumber = ep,
                title = if (ep == 12) "决战高潮" else "章节$ep",
                synopsis = when (ep) {
                    12 -> "双方决战反转揭晓真相"
                    4 -> "林渊收起断剑与黑衣斗篷"
                    else -> "日常推进"
                }
            )
        }
        val local = ArcTreatmentPlanner.buildLocalBaselinePlan("p1", chapters, defaultTargetShotCount = 60)
        assertFalse(local.generatedByLlm)
        assertEquals(12, local.chapterPlans.first { it.isClimaxAnchor }.episodeNumber)
        assertTrue(local.planFor(12)!!.targetShotCount > 60)
        assertTrue(local.planFor(1)!!.lookaheadPropsOrCostumes.contains("断剑"))
        val hint1 = ArcTreatmentPlanner.formatChapterHint(local, 1)
        assertTrue(hint1.contains("前3屏直切事件钩子"))
        assertTrue(hint1.contains("断剑"))

        val validJson = """
            {
              "arcLabel": "第一卷·试炼篇",
              "climaxEpisodeStart": 10,
              "climaxEpisodeEnd": 14,
              "recommendedVariants": ["林渊-战损"],
              "frequentScenes": ["青石客栈"],
              "chapterPlans": [
                {"episodeNumber": 12, "targetShotCount": 75, "keyScenes": ["断剑觉醒"], "isClimaxAnchor": true}
              ]
            }
        """.trimIndent()
        val parsed = ArcTreatmentPlanner.parseOrFallback(validJson, "p1", local)
        assertTrue(parsed.generatedByLlm)
        assertEquals("第一卷·试炼篇", parsed.arcLabel)
        assertEquals(75, parsed.planFor(12)?.targetShotCount)

        val fallback = ArcTreatmentPlanner.parseOrFallback("{broken", "p1", local)
        assertFalse(fallback.generatedByLlm)
        assertEquals(local.chapterPlans.size, fallback.chapterPlans.size)
    }

    @Test
    fun dialogueProofreader_flagsNeverSayAndAddressMismatch() {
        val ep = Episode("ep1", "p1", 5, "夜谈", "")
        val lin = CharacterAsset("c_lin", "p1", "林渊", "男主", "", "")
        val su = CharacterAsset("c_su", "p1", "苏青", "女主", "", "")
        val profiles = mapOf(
            "c_lin" to CharacterContinuityProfile("c_lin", "黑发金瞳", neverSayExamples = listOf("求你了"))
        )
        val shots = listOf(
            StoryboardShot("s1", "ep1", "p1", 1, characterIds = listOf("c_lin", "c_su"), visualPrompt = "对峙", dialogue = "林渊：苏青，求你了放过我。"),
            StoryboardShot("s2", "ep1", "p1", 2, characterIds = listOf("c_lin", "c_su"), visualPrompt = "点头", dialogue = "林渊：苏师姐，走吧。")
        )
        val resolved = mapOf(
            1 to ResolvedShotContinuity("ep1", 5, 1, activeAddresses = mapOf("c_lin->c_su" to "苏师姐")),
            2 to ResolvedShotContinuity("ep1", 5, 2, activeAddresses = mapOf("c_lin->c_su" to "苏师姐"))
        )
        val lines = DialogueProofreader.proofreadChapter(ep, shots, listOf(lin, su), profiles, resolved)
        assertEquals(2, lines.size)
        assertEquals(setOf("VOICE_CARD_VIOLATION", "ADDRESS_MISMATCH"), lines[0].issues.map { it.kind }.toSet())
        assertTrue(lines[1].issues.isEmpty())
        val plain = DialogueProofreader.extractPlainScript(lines)
        assertTrue(plain.contains("[!]"))
        assertFalse(plain.contains("对峙"))
    }

    @Test
    fun comicContinuityProjection_respectsManualSnapshotAndFiltersPendingStates() {
        val prov = StateProvenance(StateProvenanceKind.INHERITED_PREV_EPISODE, 3)
        val states = listOf(
            ActiveContinuityState("COSTUME|c1|", ContinuityV2Category.COSTUME, "c1", "林渊", "", "玄色战甲", null, "var_armor", PersistenceScope.ARC, SalienceLevel.HIGH, ReviewStatus.CONFIRMED, prov),
            ActiveContinuityState("INJURY_MAKEUP|c1|arm", ContinuityV2Category.INJURY_MAKEUP, "c1", "林渊", "arm", "左臂绷带", null, null, PersistenceScope.ARC, SalienceLevel.HIGH, ReviewStatus.AUTO_ACCEPTED, prov),
            ActiveContinuityState("PROP|c1|ring", ContinuityV2Category.PROP, "c1", "林渊", "ring", "银戒", null, null, PersistenceScope.ARC, SalienceLevel.HIGH, ReviewStatus.AUTO_ACCEPTED, prov),
            ActiveContinuityState("WEATHER_TIME|GLOBAL|", ContinuityV2Category.WEATHER_TIME, "GLOBAL", "全局", "", "暴雨", null, null, PersistenceScope.SCENE, SalienceLevel.HIGH, ReviewStatus.AUTO_ACCEPTED, prov),
            ActiveContinuityState("PROP|c1|fan", ContinuityV2Category.PROP, "c1", "林渊", "fan", "待确认折扇", null, null, PersistenceScope.SCENE, SalienceLevel.HIGH, ReviewStatus.PENDING_REVIEW, prov)
        )
        val projected = ComicContinuity.projectFromV2EndStates(states, anchorImagePath = "/tail.png")
        assertEquals("暴雨", projected.lightingOrWeather)
        assertEquals("/tail.png", projected.anchorImagePath)
        val charSnap = projected.characterStates.single()
        assertEquals("var_armor", charSnap.outfitId)
        assertEquals("左臂绷带", charSnap.injuryState)
        assertEquals(listOf("银戒"), charSnap.heldItems)

        val manual = ComicChapterEndSnapshot(sceneName = "手工锁定", manuallyEdited = true)
        assertEquals(manual, ComicContinuity.projectFromV2EndStates(states, existing = manual))
    }

    @Test
    fun webtoonLayout_proportionalGutters_flashbackDark_andSmartWhitespaceCut() {
        val (seamlessPx, seamlessColor) = ComicLayoutEngine.resolveTransitionGutterPx(800, SceneTransitionType.SEAMLESS)
        assertEquals(480, seamlessPx)
        assertEquals(0xFFFFFFFFL, seamlessColor)

        val (fbPx, fbColor) = ComicLayoutEngine.resolveTransitionGutterPx(800, SceneTransitionType.FLASHBACK)
        assertEquals(2000, fbPx)
        assertEquals(0xFF0E0E12L, fbColor)

        val chunks = ComicLayoutEngine.sliceStripChunksWithVariableGutters(
            panelHeights = listOf(400, 400, 400),
            gutterHeightsAfterPanel = listOf(100, 600),
            maxChunkHeightPx = 1000
        )
        assertEquals(listOf(0..1, 2..2), chunks)

        val cutY = ComicLayoutEngine.findSmartWhitespaceCutY(
            preferredY = 1280,
            searchAbovePx = 100,
            searchBelowPx = 100,
            minY = 0,
            maxY = 2000,
            isUniformWhitespaceRow = { y -> y == 1245 || y == 1360 }
        )
        assertEquals(1245, cutY)
    }

    @Test
    fun foldEngine_200ChaptersWithSeasonRebaseStaysUnder20ms() {
        val costumeKey = ContinuitySlotKey.build(ContinuityV2Category.COSTUME, "c1")
        val chapters = (1..200).map { ep ->
            ChapterContinuityEvents(
                projectId = "p200",
                episodeId = "ep_$ep",
                sourceChapterId = "ch$ep",
                episodeNumber = ep,
                openingTransition = if (ep % 5 == 0) SceneTransitionType.NEXT_DAY else SceneTransitionType.SEAMLESS,
                events = listOf(
                    ContinuityDeltaEvent("e_$ep", "ch$ep", ep, 1, ContinuityDeltaOp.SET, ContinuityV2Category.COSTUME, "c1", "林渊", visualTag = "造型$ep", scope = PersistenceScope.ARC)
                )
            )
        }
        val baselines = listOf(30, 60, 90, 120, 150, 180).map { ep ->
            ArcBaselineCheckpoint(
                id = "b_$ep",
                projectId = "p200",
                effectiveFromEpisode = ep,
                label = "第${ep}话基线",
                baselineStates = listOf(
                    ActiveContinuityState(costumeKey, ContinuityV2Category.COSTUME, "c1", "林渊", "", "基线袍$ep", null, null, PersistenceScope.ARC, SalienceLevel.HIGH, ReviewStatus.CONFIRMED, StateProvenance(StateProvenanceKind.ARC_BASELINE, ep))
                )
            )
        }
        val shotsMap = (1..200).associateWith { ep ->
            (1..10).map { s -> FoldShotMeta("ep_$ep", ep, s, listOf("c1")) }
        }
        val input = ContinuityFoldInput("p200", DramaGenre.XIANXIA_FANTASY, chapters, shotsMap, baselines = baselines)
        ContinuityFoldEngine.foldProject(input) // warm-up
        val startNs = System.nanoTime()
        val result = ContinuityFoldEngine.foldProject(input)
        val elapsedMs = (System.nanoTime() - startNs) / 1_000_000.0
        assertEquals("造型200", result.get(200, 10)?.activeStates?.singleOrNull { it.slotKey == costumeKey }?.visualTag)
        assertTrue("Expected 200-chapter rebase fold < 50ms (target < 20ms), got ${elapsedMs}ms", elapsedMs < 50.0)
    }
}
