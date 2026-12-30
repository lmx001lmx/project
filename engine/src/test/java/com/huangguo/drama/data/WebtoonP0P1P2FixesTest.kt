package com.huangguo.drama.data

import com.huangguo.drama.comic.ComicBubbleType
import com.huangguo.drama.comic.ComicChapter
import com.huangguo.drama.comic.ComicCharacterBibleEntry
import com.huangguo.drama.comic.ComicCharacterOutfit
import com.huangguo.drama.comic.ComicDefectCategory
import com.huangguo.drama.comic.ComicOcclusionRegion
import com.huangguo.drama.comic.ComicOcclusionStyle
import com.huangguo.drama.comic.ComicPanel
import com.huangguo.drama.comic.ComicPanelQualityReport
import com.huangguo.drama.comic.ComicQualityStatus
import com.huangguo.drama.comic.ComicRepair
import com.huangguo.drama.comic.ComicRepairAction
import com.huangguo.drama.comic.ComicSpeechBubble
import com.huangguo.drama.comic.ComicToneHarmonizer
import com.huangguo.drama.data.remote.NovelSegments
import com.huangguo.drama.data.remote.compactPromptForNaturalLanguageCloud
import com.huangguo.drama.domain.NovelFidelityChecker
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.ComicDirectorSnapshot
import com.huangguo.drama.domain.model.ContinuityDeltaEvent
import com.huangguo.drama.domain.model.ContinuityDeltaOp
import com.huangguo.drama.domain.model.ContinuityV2Category
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.PersistenceScope
import com.huangguo.drama.domain.model.SceneTransitionType
import com.huangguo.drama.domain.model.ShotScale
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.domain.model.WebtoonCloudSafetyTier
import com.huangguo.drama.domain.model.ChapterContinuityEvents
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WebtoonP0P1P2FixesTest {

    @Test
    fun comicRepair_undressedPanelSkipsWardrobeRuleAndFocusesLocalizedInstruction() {
        val panel = ComicPanel(
            id = "p1",
            panelIndex = 0,
            visualPrompt = "卧室暗室床边，主角长段背景描写与环境设定",
            characterNames = listOf("林晚"),
            director = ComicDirectorSnapshot(wardrobeState = "INNERWEAR_HALF_OFF")
        )
        val reclothedReport = ComicPanelQualityReport(
            panelId = "p1",
            panelIndex = 0,
            passed = false,
            score = 45,
            summary = "林晚五官轻微漂移且穿回完整西装",
            issues = listOf("五官漂移", "穿回衣服"),
            status = ComicQualityStatus.VISION_FAILED,
            defectCategories = listOf(ComicDefectCategory.RECLOTHED_REGRESSION),
            recommendedRepairAction = ComicRepairAction.REDRAW_HEAD_ONLY_REF
        )
        val prompt = ComicRepair.prompt(panel, reclothedReport)
        assertFalse("褪衣态返修禁止强注服饰款式一致: $prompt", prompt.contains("服饰款式和主色"))
        assertTrue("应注入反穿回规则: $prompt", prompt.contains("严禁画回外套/西装/完整衬衫"))

        val handsReport = ComicPanelQualityReport(
            panelId = "p1",
            panelIndex = 0,
            passed = false,
            score = 60,
            summary = "林晚多指粘连",
            issues = listOf("手指粘连"),
            status = ComicQualityStatus.VISION_FAILED,
            defectCategories = listOf(ComicDefectCategory.LIMB_CLIPPING_OR_EXTRA_DIGITS),
            recommendedRepairAction = ComicRepairAction.INPAINT_HANDS_OR_BODY
        )
        val localEdit = ComicRepair.localizedRegionEditInstruction(panel, handsReport)
        assertFalse("局部重绘不应整段塞入原始 visualPrompt: $localEdit", localEdit.contains("长段背景描写"))
        assertTrue(localEdit.contains("五指清晰"))
    }

    @Test
    fun characterBible_prefersHeadshotAndLoungewearSlots() {
        val entry = ComicCharacterBibleEntry(
            characterName = "林晚",
            frontPortraitPath = "/ref/suit_full.png",
            headshotImagePath = "/ref/headshot.png",
            loungewearPortraitPath = "/ref/pajama.png",
            outfits = listOf(ComicCharacterOutfit(id = "suit", name = "西装", referenceImagePath = "/ref/suit_full.png"))
        )
        assertEquals(listOf("/ref/headshot.png"), entry.preferredReferencePaths(wardrobeState = "INNERWEAR_HALF_OFF"))
        assertEquals(listOf("/ref/pajama.png", "/ref/headshot.png"), entry.preferredReferencePaths(wardrobeState = "OUTERWEAR_REMOVED"))
        assertTrue(entry.allStoredReferencePaths().contains("/ref/headshot.png"))
        assertTrue(entry.allStoredReferencePaths().contains("/ref/pajama.png"))
    }

    @Test
    fun cloudSafetyTier_sanitizesChineseAndEnglishExplicitTerms_andCompactorPreservesCritical() {
        val raw = "两人explicit sex且completely naked，随后性交画面。${"环境描述".repeat(120)}。wardrobe state: OUTERWEAR_REMOVED。no text, no watermark"
        val cleaned = WebtoonCloudSafetyTier.SILHOUETTE_MIST.sanitizeCloudVisualPrompt(raw)
        assertFalse(cleaned.contains("explicit sex", ignoreCase = true))
        assertFalse(cleaned.contains("completely naked", ignoreCase = true))
        assertFalse(cleaned.contains("性交"))

        val compacted = compactPromptForNaturalLanguageCloud(
            prompt = raw,
            modelName = "gpt-image-2.6-sunburst",
            maxChars = 360,
            safetyTier = WebtoonCloudSafetyTier.SILHOUETTE_MIST
        )
        assertTrue("压缩后必须保留着装锁: $compacted", compacted.contains("wardrobe state"))
        assertTrue("压缩后必须保留无文字约束: $compacted", compacted.contains("no text"))
    }

    @Test
    fun novelSegments_filtersNegatedTensionAndUsesSublinearWeighting() {
        val negated = "他看着窗外，心里并不暧昧，也毫无喘息或紧张，只是平静地走回办公室。"
        assertTrue("否定语境不应误判高张力: ${NovelSegments.pacingWeight(negated)}", NovelSegments.pacingWeight(negated) <= 1.0)

        val shortIntense = "他俯身贴近她耳畔低喘，指尖抵在微烫锁骨。"
        val longExpo = "第二天清晨他像往常一样去公司开会处理日常文件。".repeat(12)
        val targets = NovelSegments.shotTargets(listOf(shortIntense, longExpo), total = 10, weightByTension = true)
        assertTrue("次线性权重下短高张力段应获得至少 3 镜而非被长铺垫淹没: $targets", targets[0] >= 3)
    }

    @Test
    fun toneHarmonizer_blocksMismatchedLightingPresets() {
        val bright = ComicPanel(id = "p0", panelIndex = 0, visualPrompt = "a", sceneName = "卧室", director = ComicDirectorSnapshot(lightingPreset = "TOPTOON_SOFT_GLOW"))
        val darkRim = ComicPanel(id = "p1", panelIndex = 1, visualPrompt = "b", sceneName = "卧室", director = ComicDirectorSnapshot(lightingPreset = "DARK_ROOM_RIM"))
        assertFalse("暗室逆光预设格不得强行与柔光格色调拉平", ComicToneHarmonizer.canHarmonizePair(bright, darkRim))
    }

    @Test
    fun noveltyFidelityAndContinuityIntimateResidueAndComicProofreader_workTogether() {
        val ep = Episode(id = "e1", projectId = "p1", episodeNumber = 1, title = "t", synopsis = "s", sourceNovelText = "她耳尖微红，锁骨带着微汗，被他逼到墙角低喘。")
        val shot = StoryboardShot(id = "s1", episodeId = "e1", projectId = "p1", shotIndex = 1, scale = ShotScale.CU, visualPrompt = "暗室逆光壁咚特写，耳尖绯红微汗唇瓣微张", dialogue = "")
        val fidelity = NovelFidelityChecker.analyze(ep, listOf(shot), emptyList())
        assertEquals(100, fidelity.visualTranslationPercent)

        val foldResult = ContinuityFoldEngine.foldProject(
            ContinuityFoldInput(
                projectId = "p1",
                chapters = listOf(
                    ChapterContinuityEvents(
                        projectId = "p1", episodeId = "e1", sourceChapterId = "e1", episodeNumber = 1,
                        openingTransition = SceneTransitionType.SEAMLESS,
                        events = listOf(
                            ContinuityDeltaEvent(
                                id = "ir1", sourceChapterId = "e1", episodeNumber = 1, shotIndex = 1,
                                op = ContinuityDeltaOp.SET, category = ContinuityV2Category.INTIMATE_RESIDUE,
                                subjectId = "c1", subjectName = "林晚", slotSuffix = "neck", visualTag = "颈侧微汗与红痕",
                                scope = PersistenceScope.DAY
                            )
                        )
                    ),
                    ChapterContinuityEvents(
                        projectId = "p1", episodeId = "e2", sourceChapterId = "e2", episodeNumber = 2,
                        openingTransition = SceneTransitionType.SAME_DAY_LATER
                    )
                ),
                shotsByEpisode = mapOf(
                    1 to listOf(FoldShotMeta("e1", 1, 1, listOf("c1"), "s1")),
                    2 to listOf(FoldShotMeta("e2", 2, 1, listOf("c1"), "s1"))
                )
            )
        )
        assertTrue(foldResult.get(2, 1)!!.activeStates.any { it.category == ContinuityV2Category.INTIMATE_RESIDUE })

        val ch = ComicChapter(
            id = "ch1", projectId = "p1", chapterNumber = 1, title = "第1话",
            panels = listOf(
                ComicPanel(
                    id = "p0", panelIndex = 0, visualPrompt = "对话",
                    characterNames = listOf("林晚", "沈砚"),
                    bubbles = listOf(ComicSpeechBubble("b1", speaker = "林晚", text = "阿砚，别这样…", type = ComicBubbleType.WHISPER)),
                    occlusionRegions = listOf(ComicOcclusionRegion(0.2f, 0.3f, 0.6f, 0.7f, ComicOcclusionStyle.STEAM_MIST))
                ),
                ComicPanel(
                    id = "p1", panelIndex = 1, visualPrompt = "对话",
                    characterNames = listOf("林晚", "沈砚"),
                    bubbles = listOf(ComicSpeechBubble("b2", speaker = "林晚", text = "沈总，您请回吧。", type = ComicBubbleType.SPEECH))
                )
            )
        )
        val proof = DialogueProofreader.proofreadComicChapter(
            chapter = ch,
            characters = listOf(
                CharacterAsset("c1", "p1", "林晚", "女主", "", ""),
                CharacterAsset("c2", "p1", "沈砚", "男主", "", "")
            )
        )
        assertEquals(2, proof.size)
        assertTrue("直出漫画也应检出亲密称呼回退或敬语异常: ${proof.map { it.issues }}", proof.any { it.issues.isNotEmpty() })
    }
}
