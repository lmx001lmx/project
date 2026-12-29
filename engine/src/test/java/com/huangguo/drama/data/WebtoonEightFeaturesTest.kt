package com.huangguo.drama.data

import com.huangguo.drama.comic.ComicLayoutEngine
import com.huangguo.drama.comic.ComicPanel
import com.huangguo.drama.data.remote.PromptCompiler
import com.huangguo.drama.domain.model.ChapterContinuityEvents
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.CharacterContinuityProfile
import com.huangguo.drama.domain.model.ContinuityDeltaEvent
import com.huangguo.drama.domain.model.ContinuityDeltaOp
import com.huangguo.drama.domain.model.ContinuityV2Category
import com.huangguo.drama.domain.model.ContinuityV2ProjectSnapshot
import com.huangguo.drama.domain.model.DramaGenre
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.SceneAsset
import com.huangguo.drama.domain.model.SceneSpatialAnchor
import com.huangguo.drama.domain.model.ShotScale
import com.huangguo.drama.domain.model.SpeechFingerprintPreset
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.domain.model.WebtoonCompositeLayout
import com.huangguo.drama.domain.model.WebtoonGutterTransition
import com.huangguo.drama.domain.model.WebtoonRepairSemanticPreset
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WebtoonEightFeaturesTest {

    private val defaultJson = Json { ignoreUnknownKeys = false }

    @Test
    fun gutterTransition_resolvesHeightsAndGradientColors() {
        val (defaultPx, dTop, dBot) = ComicLayoutEngine.resolveWebtoonGutterBand(
            baseGutterPx = 40,
            transition = WebtoonGutterTransition.DEFAULT,
            heightMultiplier = 1.5f
        )
        assertEquals(60, defaultPx)
        assertEquals(0xFFFFFFFFL, dTop)
        assertEquals(0xFFFFFFFFL, dBot)

        val (fadePx, fTop, fBot) = ComicLayoutEngine.resolveWebtoonGutterBand(
            baseGutterPx = 40,
            transition = WebtoonGutterTransition.FADE_TO_DARK,
            heightMultiplier = 1.0f
        )
        assertEquals(96, fadePx)
        assertEquals(0xFFFFFFFFL, fTop)
        assertEquals(0xFF0E0E12L, fBot)
        assertTrue(WebtoonGutterTransition.FADE_TO_DARK.hasGradient)
        assertTrue(WebtoonGutterTransition.SOFT_MIST_FLASHBACK.isDarkOrMist)
    }

    @Test
    fun compositeLayoutAndSceneSpatialAnchor_compileIntoBothKeyframeAndDirectorPrompts() {
        val project = DramaProject("p1", "夜雨倾城", DramaGenre.DOMINEERING_CEO, "现代都市情感", aspectRatio = "3:4")
        val scene = SceneAsset("sc1", "p1", "顶层卧室", "现代极简卧室")
        val c1 = CharacterAsset("c1", "p1", "沈砚", "男主", "黑发冷峻", "白衬衫")
        val shot = StoryboardShot("s1", "ep1", "p1", 1, characterIds = listOf("c1"), sceneId = "sc1", visualPrompt = "低头靠近", dialogue = "")
        val anchor = SceneSpatialAnchor(
            sceneId = "sc1",
            sceneName = "顶层卧室",
            leftAnchorProps = "床头暖灯",
            rightAnchorProps = "雨夜落地窗",
            centerOrTableProps = "红酒杯与松开领带",
            fixedLightSource = "左侧暖橘台灯侧逆光"
        )

        val keyframe = PromptCompiler.compileKeyframePrompt(
            project = project,
            shot = shot,
            characters = listOf(c1),
            scene = scene,
            compositeLayout = WebtoonCompositeLayout.INSET_BOTTOM_RIGHT,
            insetFocusPrompt = "微颤手指与咬唇特写",
            sceneSpatialAnchor = anchor,
            sceneAnchorOverride = "酒杯已倒"
        )
        assertTrue(keyframe.contains("复合画中画构图"))
        assertTrue(keyframe.contains("微颤手指与咬唇特写"))
        assertTrue(keyframe.contains("左侧固定陈设：床头暖灯"))
        assertTrue(keyframe.contains("雨夜落地窗"))
        assertTrue(keyframe.contains("本镜空间锚点覆盖：酒杯已倒"))

        val director = PromptCompiler.compileShotPrompt(
            project = project,
            shot = shot,
            characters = listOf(c1),
            scene = scene,
            compositeLayout = WebtoonCompositeLayout.DIAGONAL_SPLIT_LR,
            sceneSpatialAnchor = anchor
        ).prompt
        assertTrue(director.contains("斜切对峙"))
        assertTrue(director.contains("锁定主光源：左侧暖橘台灯侧逆光"))
    }

    @Test
    fun repairSemanticPresets_haveValidNormalizedBoxesAndLowDenoise() {
        for (preset in WebtoonRepairSemanticPreset.entries) {
            assertTrue("${preset.name} denoise out of range", preset.recommendedDenoise in 0.20f..0.45f)
            val bounds = preset.defaultBox.toPixelBounds(1000, 1600)
            assertTrue(bounds[0] in 0 until bounds[2])
            assertTrue(bounds[1] in 0 until bounds[3])
            assertTrue(bounds[2] <= 1000 && bounds[3] <= 1600)
            assertTrue(preset.instruction.isNotBlank())
        }
    }

    @Test
    fun relationshipProposalEngine_detectsAddressShiftAndBoundaryCrossing() {
        val existingCard = WebtoonRelationshipCard(
            id = "rel1",
            projectId = "p1",
            characterAId = "c_su",
            characterAName = "苏念",
            characterBId = "c_shen",
            characterBName = "沈砚",
            intimacyStage = RelationshipIntimacyStage.AMBIGUOUS_HEAT,
            addressAToB = "沈总",
            addressBToA = "苏小姐"
        )
        val events = ChapterContinuityEvents(
            projectId = "p1",
            episodeId = "ep8",
            sourceChapterId = "ep8",
            episodeNumber = 8,
            events = listOf(
                ContinuityDeltaEvent(
                    id = "ev1",
                    sourceChapterId = "ep8",
                    episodeNumber = 8,
                    shotIndex = 12,
                    op = ContinuityDeltaOp.UPDATE,
                    category = ContinuityV2Category.RELATIONSHIP_ADDRESS,
                    subjectId = "c_su",
                    subjectName = "苏念",
                    slotSuffix = "c_shen",
                    visualTag = "阿砚",
                    evidenceQuote = "阿砚，别走。"
                )
            )
        )
        val shots = listOf(
            StoryboardShot("s12", "ep8", "p1", 12, characterIds = listOf("c_su", "c_shen"), visualPrompt = "走廊暗光", dialogue = "苏念：阿砚，别走。")
        )
        val proposals = WebtoonRelationshipProposalEngine.extractProposals(
            projectId = "p1",
            episodeNumber = 8,
            existingCards = listOf(existingCard),
            chapterEvents = events,
            shots = shots,
            characterNameById = mapOf("c_su" to "苏念", "c_shen" to "沈砚")
        )
        assertEquals(1, proposals.size)
        assertEquals(RelationshipIntimacyStage.BOUNDARY_CROSSED, proposals[0].suggestedStage)
        assertEquals("阿砚", proposals[0].suggestedAddressAToB)
        assertTrue(proposals[0].reason.contains("沈总"))
        assertTrue(proposals[0].reason.contains("阿砚"))

        val cueOnly = WebtoonRelationshipProposalEngine.extractProposals(
            projectId = "p1",
            episodeNumber = 9,
            existingCards = listOf(existingCard),
            chapterEvents = null,
            shots = listOf(
                StoryboardShot("s3", "ep9", "p1", 3, characterIds = listOf("c_su", "c_shen"), visualPrompt = "雨夜拥吻", dialogue = "")
            ),
            characterNameById = mapOf("c_su" to "苏念", "c_shen" to "沈砚")
        )
        assertEquals(1, cueOnly.size)
        assertEquals(RelationshipIntimacyStage.BOUNDARY_CROSSED, cueOnly[0].suggestedStage)
    }

    @Test
    fun dialogueProofreader_formatsVoiceFingerprintAndFlagsPronounDrift() {
        val ep = Episode("ep1", "p1", 1, "古殿", "")
        val master = CharacterAsset("c1", "p1", "玄夜", "主角", "黑发", "玄袍")
        val preset = SpeechFingerprintPreset.ALOOF_ANCIENT_RESTRAINED
        val profile = CharacterContinuityProfile(
            characterId = "c1",
            immutableIdentityAnchor = "墨发金瞳",
            speechFingerprint = preset.voiceCard,
            selfPronoun = preset.selfPronoun,
            catchphrases = preset.catchphrases,
            sentenceStyle = preset.sentenceStyle,
            neverSayExamples = preset.neverSayExamples,
            voicePresetId = preset.name
        )
        val formatted = DialogueProofreader.formatCharacterVoiceFingerprintsForPrompt(
            listOf(master),
            mapOf("c1" to profile)
        )
        assertTrue(formatted.contains("自称「本座」"))
        assertTrue(formatted.contains("口癖：退下/无妨/休得放肆"))

        val shots = listOf(
            StoryboardShot("s1", "ep1", "p1", 1, characterIds = listOf("c1"), visualPrompt = "冷视", dialogue = "玄夜：我不会饶过你。"),
            StoryboardShot("s2", "ep1", "p1", 2, characterIds = listOf("c1"), visualPrompt = "挥袖", dialogue = "玄夜：本座自会处置。")
        )
        val lines = DialogueProofreader.proofreadChapter(ep, shots, listOf(master), mapOf("c1" to profile), emptyMap())
        assertEquals(listOf("VOICE_PRONOUN_DRIFT"), lines[0].issues.map { it.kind })
        assertTrue(lines[1].issues.isEmpty())
    }

    @Test
    fun rhythmAuditor_detectsSilentDeficitAndPackedStreakWithoutTouchingCoreDialogue() {
        val shots = (1..8).map { idx ->
            StoryboardShot(
                id = "s$idx",
                episodeId = "ep1",
                projectId = "p1",
                shotIndex = idx,
                scale = if (idx == 3) ShotScale.CU else ShotScale.MS,
                visualPrompt = "画面$idx",
                dialogue = when (idx) {
                    2 -> ""
                    3 -> "嗯……"
                    else -> "这是一句比较长的核心剧情对白，不能被自动清空第${idx}句"
                },
                narration = if (idx == 2) "窗外雨声渐密" else ""
            )
        }
        val report = WebtoonRhythmAuditor.audit(shots, emptyMap())
        assertEquals(0, report.silentShotCount)
        assertTrue(report.issues.any { it.kind == WebtoonRhythmIssueKind.MISSING_SILENT_BREATHING })
        assertTrue(report.issues.any { it.kind == WebtoonRhythmIssueKind.DIALOGUE_PACKED_STREAK })

        val suggestions = WebtoonRhythmAuditor.buildSilentBreathingSuggestions(shots, emptyMap())
        assertEquals(setOf("s2", "s3"), suggestions.map { it.shotId }.toSet())
        assertTrue(suggestions.first { it.shotId == "s2" }.clearNarration)
        assertFalse(suggestions.first { it.shotId == "s2" }.clearDialogue)
        assertTrue(suggestions.first { it.shotId == "s3" }.clearDialogue)
        assertTrue(suggestions.none { it.shotId == "s4" })
    }

    @Test
    fun legacyJsonDeserialization_remainsBackwardCompatible() {
        val oldSnapshot = defaultJson.decodeFromString<ContinuityV2ProjectSnapshot>(
            """{"schemaVersion":1,"projectId":"p1","characterProfiles":[{"characterId":"c1","immutableIdentityAnchor":"黑发"}]}"""
        )
        assertTrue(oldSnapshot.sceneSpatialAnchors.isEmpty())
        assertEquals("", oldSnapshot.characterProfiles.single().speechFingerprint)
        assertEquals("", oldSnapshot.characterProfiles.single().selfPronoun)

        val oldPanel = defaultJson.decodeFromString<ComicPanel>(
            """{"id":"pan1","panelIndex":1,"visualPrompt":"雨夜街道"}"""
        )
        assertNull(oldPanel.gutterTransition)
        assertEquals(1.0f, oldPanel.gutterHeightMultiplier, 0.001f)
        assertNull(oldPanel.compositeLayout)
        assertEquals("", oldPanel.secondaryImagePath)

        val oldSettings = defaultJson.decodeFromString<ShotImageSettings>("""{}""")
        assertEquals(WebtoonGutterTransition.DEFAULT, oldSettings.gutterTransition)
        assertEquals(WebtoonCompositeLayout.NONE, oldSettings.compositeLayout)
        assertEquals(1.0f, oldSettings.gutterHeightMultiplier, 0.001f)

        val roundTrip = Json.encodeToString(
            ProjectWebtoonScriptState(projectId = "p1")
        )
        assertNotNull(defaultJson.decodeFromString<ProjectWebtoonScriptState>(roundTrip).pendingProposals)
    }
}
