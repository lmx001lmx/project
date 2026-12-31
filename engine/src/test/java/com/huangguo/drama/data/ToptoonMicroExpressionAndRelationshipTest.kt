package com.huangguo.drama.data

import com.huangguo.drama.data.remote.GeneratedShotItem
import com.huangguo.drama.data.remote.LlmScriptGenerator
import com.huangguo.drama.data.remote.PromptCompiler
import com.huangguo.drama.data.remote.ShotRewriteContext
import com.huangguo.drama.data.remote.ShotRewritePreset
import com.huangguo.drama.data.remote.SingleShotAiRewriter
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.DramaGenre
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.ShotScale
import com.huangguo.drama.domain.model.StoryboardShot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class ToptoonMicroExpressionAndRelationshipTest {

    private val project = DramaProject(
        id = "p_toptoon_2",
        title = "顶通进阶测试",
        genre = DramaGenre.DOMINEERING_CEO,
        logline = "双人拉扯与三人修罗场",
        visualStyle = "韩国顶通成人写实厚涂条漫",
        aspectRatio = "3:4"
    )

    private val leadA = CharacterAsset(
        id = "c_a",
        projectId = "p_toptoon_2",
        name = "沈砚",
        roleTag = "男主",
        appearancePrompt = "黑短发冷峻高大男人",
        wardrobePrompt = "黑色高定西装"
    )

    private val leadB = CharacterAsset(
        id = "c_b",
        projectId = "p_toptoon_2",
        name = "林知夏",
        roleTag = "女主",
        appearancePrompt = "长卷发清冷美人",
        wardrobePrompt = "米白色丝绸衬衫"
    )

    private fun sampleShot(
        id: String,
        index: Int,
        sceneId: String = "scene_office",
        charIds: List<String> = listOf("c_a", "c_b")
    ) = StoryboardShot(
        id = id,
        episodeId = "ep_1",
        projectId = "p_toptoon_2",
        shotIndex = index,
        scale = ShotScale.CU,
        characterIds = charIds,
        sceneId = sceneId,
        visualPrompt = "两人贴近对视，气息微促",
        dialogue = "别靠太近……",
        narration = "",
        emotionMood = "暧昧压迫"
    )

    @Test
    fun `microExpression heightContrast detailInsertFocus and triadLayering compile into prompts`() {
        val shot = sampleShot("s1", 1)
        val compiled = PromptCompiler.compileShotPrompt(
            project = project,
            shot = shot,
            characters = listOf(leadA, leadB),
            microExpression = WebtoonMicroExpression.SWEAT_FLUSHED_BREATH,
            heightContrast = TwoShotHeightContrast.TALL_DOMINANT_PETITE_RECEPTIVE,
            detailInsertFocus = DetailInsertFocus.HANDS_WRIST_GRIP,
            triadLayering = TriadSceneLayering.UNDER_TABLE_COVERT
        )
        assertTrue(compiled.prompt.contains("delicate sheen of sweat"))
        assertTrue(compiled.prompt.contains("pronounced height and physique contrast"))
        assertTrue(compiled.prompt.contains("faceless extreme close-up cropped tightly on hands"))
        assertTrue(compiled.prompt.contains("covert hand or leg contact hidden beneath the table"))
        assertTrue(compiled.negativePrompt.contains("half face"))
        assertTrue(compiled.negativePrompt.contains("cut-off face"))
    }

    @Test
    fun `microExpression advances one step on direction inheritance`() {
        val prev = ShotImageSettings(
            wardrobeState = WardrobeDishevelment.SLIGHTLY_LOOSE,
            microExpression = WebtoonMicroExpression.RESTRAINED_BLUSH,
            heightContrast = TwoShotHeightContrast.TALL_DOMINANT_PETITE_RECEPTIVE,
            detailInsertFocus = DetailInsertFocus.NECK_COLLARBONE,
            triadLayering = TriadSceneLayering.DOORWAY_EAVESDROP
        )
        val next = ShotImageSettings().inheritDirectionAndLoraFrom(prev, advanceWardrobe = true)
        assertEquals(WardrobeDishevelment.DISHEVELED_FLUSHED, next.wardrobeState)
        assertEquals(WebtoonMicroExpression.WATERY_UNFOCUSED, next.microExpression)
        assertEquals(TwoShotHeightContrast.TALL_DOMINANT_PETITE_RECEPTIVE, next.heightContrast)
        assertEquals(DetailInsertFocus.NECK_COLLARBONE, next.detailInsertFocus)
        assertEquals(TriadSceneLayering.DOORWAY_EAVESDROP, next.triadLayering)
    }

    @Test
    fun `rhythm auditor detects axis flip and within-scene wardrobe regression and auto-fixes axis`() {
        val s1 = sampleShot("s1", 1, sceneId = "sc1")
        val s2 = sampleShot("s2", 2, sceneId = "sc1")
        val settings = mapOf(
            "s1" to ShotImageSettings(
                spatialAnchor = TwoShotSpatialAnchor.DOMINANT_LEFT_RECEPTIVE_RIGHT,
                characterWardrobeStates = mapOf("c_b" to WardrobeDishevelment.DISHEVELED_FLUSHED)
            ),
            "s2" to ShotImageSettings(
                spatialAnchor = TwoShotSpatialAnchor.DOMINANT_RIGHT_RECEPTIVE_LEFT,
                characterWardrobeStates = mapOf("c_b" to WardrobeDishevelment.NEAT)
            )
        )
        val report = WebtoonRhythmAuditor.audit(listOf(s1, s2), settings)
        assertTrue(report.issues.any { it.kind == WebtoonRhythmIssueKind.AXIS_FLIP })
        assertTrue(report.issues.any { it.kind == WebtoonRhythmIssueKind.WARDROBE_REGRESSION })

        val fixes = WebtoonRhythmAuditor.buildAutoOptimizePatches(listOf(s1, s2), settings)
        assertEquals(TwoShotSpatialAnchor.DOMINANT_LEFT_RECEPTIVE_RIGHT, fixes["s2"]?.spatialAnchor)

        val nameKeyed = settings.mapValues { (_, v) ->
            v.copy(characterWardrobeStates = mapOf("林栀" to v.characterWardrobeStates["c_b"]!!))
        }
        assertTrue(WebtoonRhythmAuditor.audit(listOf(s1, s2), nameKeyed).issues.none { it.kind == WebtoonRhythmIssueKind.WARDROBE_REGRESSION })
        val nameMatched = WebtoonRhythmAuditor.audit(
            listOf(s1, s2), nameKeyed, characterNamesById = mapOf("c_b" to listOf("林栀", "小栀"))
        )
        assertTrue(nameMatched.issues.any { it.kind == WebtoonRhythmIssueKind.WARDROBE_REGRESSION })
    }

    @Test
    fun `script direction hint parses microExpression detailInsertFocus and triadLayering`() {
        val hint = LlmScriptGenerator.parseShotDirectionHint(
            item = GeneratedShotItem(
                scale = "ECU",
                microExpression = "BITING_LIP_TENSE",
                detailInsertFocus = "NECK_COLLARBONE",
                triadLayering = "FOREGROUND_INTIMATE_BG_OBLIVIOUS"
            ),
            characters = listOf(leadA, leadB)
        )
        assertNotNull(hint)
        assertEquals(WebtoonMicroExpression.BITING_LIP_TENSE, hint!!.microExpression)
        assertEquals(DetailInsertFocus.NECK_COLLARBONE, hint.detailInsertFocus)
        assertEquals(TriadSceneLayering.FOREGROUND_INTIMATE_BG_OBLIVIOUS, hint.triadLayering)
    }

    @Test
    fun `relationship state card round-trips to JSON and formats cleanly for prompts`() {
        val tmpDir = Files.createTempDirectory("rel_store_test").toFile()
        try {
            val file = File(tmpDir, "p_toptoon_2.json")
            val state = ProjectWebtoonScriptState(
                projectId = "p_toptoon_2",
                tensionArcPreset = WebtoonTensionArcPreset.SLOW_BURN_PULL,
                relationships = listOf(
                    WebtoonRelationshipCard(
                        id = "rel_1",
                        projectId = "p_toptoon_2",
                        characterAId = "c_a",
                        characterAName = "沈砚",
                        characterBId = "c_b",
                        characterBName = "林知夏",
                        intimacyStage = RelationshipIntimacyStage.BOUNDARY_CROSSED,
                        powerDynamic = RelationshipPowerDynamic.A_DOMINANT,
                        addressAToB = "知夏",
                        addressBToA = "沈总（私下喊阿砚）",
                        crossedBoundariesNote = "第3话雨夜已吻过，双方心照不宣"
                    )
                )
            )
            writeProjectWebtoonScriptState(file, state)
            val loaded = readProjectWebtoonScriptState(file, "p_toptoon_2")
            assertEquals(WebtoonTensionArcPreset.SLOW_BURN_PULL, loaded.tensionArcPreset)
            assertEquals(1, loaded.relationships.size)
            val formatted = formatRelationshipCardsForPrompt(loaded.relationships)
            assertTrue(formatted.contains("沈砚 × 林知夏"))
            assertTrue(formatted.contains("越界亲密"))
            assertTrue(formatted.contains("第3话雨夜已吻过"))

            val rewritePrompt = SingleShotAiRewriter.buildRewritePrompt(
                context = ShotRewriteContext(
                    projectTitle = project.title,
                    episodeTitle = "第4话",
                    previousShot = null,
                    currentShot = sampleShot("s1", 1),
                    nextShot = null,
                    relationshipContext = formatted
                ),
                preset = ShotRewritePreset.TSUNDERE_SUBTEXT_SPLIT
            )
            assertTrue(rewritePrompt.contains("口是心非反差"))
            assertTrue(rewritePrompt.contains("越界亲密"))
        } finally {
            tmpDir.deleteRecursively()
        }
    }
}
