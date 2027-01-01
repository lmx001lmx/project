package com.huangguo.drama.data.remote

import com.huangguo.drama.comic.ComicBubblePlacement
import com.huangguo.drama.comic.ComicLayoutEngine
import com.huangguo.drama.comic.ComicPanel
import com.huangguo.drama.comic.ComicSpeechBubble
import com.huangguo.drama.data.ComicShotReport
import com.huangguo.drama.data.ShotImageSettings
import com.huangguo.drama.data.SyncField
import com.huangguo.drama.data.WardrobeDishevelment
import com.huangguo.drama.data.extractComfyStructuredTags
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.DramaGenre
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.ImageModelConfig
import com.huangguo.drama.domain.model.ImageProviderType
import com.huangguo.drama.domain.model.SceneAsset
import com.huangguo.drama.domain.model.StoryboardShot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ComfyPromptAndDefectFixesTest {

    @Test
    fun splitInlineNegativeForComfy_removesDefectTokensFromPositiveAndMovesThemToNegative() {
        val project = DramaProject("p1", "夜色", DramaGenre.DOMINEERING_CEO, "都市", aspectRatio = "3:4")
        val c1 = CharacterAsset("c1", "p1", "林渊", "男主", "黑发", "黑衬衫")
        val sc = SceneAsset("sc1", "p1", "暗室", "卧室")
        val shot = StoryboardShot("s1", "ep1", "p1", 1, characterIds = listOf("c1"), sceneId = "sc1", visualPrompt = "靠在窗边", dialogue = "")

        val rawPrompt = PromptCompiler.compileKeyframePrompt(
            project = project,
            shot = shot,
            characters = listOf(c1),
            scene = sc,
            customNegativePrompt = "塑料感3D, 斗鸡眼"
        )
        assertTrue(rawPrompt.contains("避免元素"))
        val (cleanPos, cleanNeg) = PromptCompiler.splitInlineNegativeForComfy(rawPrompt, "模糊")
        assertFalse(cleanPos.contains("避免元素"))
        assertFalse(cleanPos.contains("塑料感3D"))
        assertFalse(cleanPos.contains("斗鸡眼"))
        assertFalse(cleanPos.contains("无水印"))
        assertFalse(cleanPos.contains("无多余肢体畸变"))
        assertTrue(cleanNeg.contains("塑料感3D"))
        assertTrue(cleanNeg.contains("斗鸡眼"))
        assertTrue(cleanNeg.contains("模糊"))

        val comfyDirect = PromptCompiler.compileKeyframePrompt(
            project = project,
            shot = shot,
            characters = listOf(c1),
            scene = sc,
            customNegativePrompt = "斗鸡眼",
            includeInlineNegativeClause = false
        )
        assertFalse(comfyDirect.contains("避免元素"))
        assertFalse(comfyDirect.contains("斗鸡眼"))
    }

    @Test
    fun danbooruTagCompiler_detectsFamiliesAndTranslatesChineseDirectives() {
        assertEquals(ComfyDanbooruTagCompiler.ModelFamily.PONY, ComfyDanbooruTagCompiler.detectModelFamily("autismmixSDXL_pony.safetensors"))
        assertEquals(ComfyDanbooruTagCompiler.ModelFamily.ILLUSTRIOUS_NOOBAI, ComfyDanbooruTagCompiler.detectModelFamily("waiNSFWIllustrious_v140.safetensors"))
        assertEquals(ComfyDanbooruTagCompiler.ModelFamily.SDXL_ANIME, ComfyDanbooruTagCompiler.detectModelFamily("animagineXL_v31.safetensors"))
        assertEquals(ComfyDanbooruTagCompiler.ModelFamily.GENERAL, ComfyDanbooruTagCompiler.detectModelFamily("flux-dev.safetensors"))

        val (pos, neg) = ComfyDanbooruTagCompiler.enhanceForModelFamily(
            modelName = "waiNSFWIllustrious_v140.safetensors",
            cleanPositive = "第一人称主观POV视角，人物已褪去衣物，被褥遮挡，复合画中画构图",
            cleanNegative = "穿回衣服, 廉价日漫平涂赛璐璐, 斗鸡眼"
        )
        assertTrue(pos.startsWith("masterpiece, best quality"))
        assertTrue(pos.contains("(pov:1.2)"))
        assertTrue(pos.contains("(undressed:1.25)"))
        assertTrue(pos.contains("(covered by blanket:1.25)"))
        assertTrue(pos.contains("inset panel"))
        assertTrue(neg.contains("worst quality"))
        assertTrue(neg.contains("(clothed:1.3)"))
        assertTrue(neg.contains("flat cel shading"))
        assertTrue(neg.contains("cross-eyed"))

        val (unchangedPos, unchangedNeg) = ComfyDanbooruTagCompiler.enhanceForModelFamily("flux-dev", "中文描述", "坏手")
        assertEquals("中文描述", unchangedPos)
        assertEquals("坏手", unchangedNeg)
    }

    @Test
    fun danbooruTagCompiler_stripsRawChinese_gatesLightCensor_resolvesConflicts_andInfersDualAnchors() {
        val (posUncensored, negUncensored) = ComfyDanbooruTagCompiler.enhanceForModelFamily(
            modelName = "waiNSFWIllustrious_v140.safetensors",
            cleanPositive = "suit jacket, 两人壁咚抓床单，锁骨高光与指印，迷离半睁眼，内衣/半褪状态，水汽热气，过肩窥视视角",
            cleanNegative = "穿回外衣, 完整西装",
            includeLightCensoring = false
        )
        // 1) 不再把纯中文长句塞进 CLIP 77-Token 窗口
        assertFalse(posUncensored.contains("两人壁咚"))
        assertFalse(posUncensored.contains("锁骨高光"))
        assertFalse(negUncensored.contains("穿回外衣"))
        // 2) 默认不硬注入 soft light censoring；正向残留冲突服饰词 suit jacket 被清洗
        assertFalse(posUncensored.contains("soft light censoring"))
        assertFalse(posUncensored.contains("suit jacket"))
        assertTrue(negUncensored.contains("suit jacket"))
        assertTrue(negUncensored.contains("fully clothed"))
        // 3) 精确 1boy, 1girl 替代泛化 2people
        assertTrue(posUncensored.contains("1boy"))
        assertTrue(posUncensored.contains("1girl"))
        assertFalse(posUncensored.contains("2people"))
        // 4) 扩充后的顶通高频细节词生效
        assertTrue(posUncensored.contains("gripping bedsheets"))
        assertTrue(posUncensored.contains("collarbone"))
        assertTrue(posUncensored.contains("handprint on skin"))
        assertTrue(posUncensored.contains("half-closed eyes"))
        assertTrue(posUncensored.contains("steam"))
        assertTrue(posUncensored.contains("over-the-shoulder"))

        // 开启 15+ 圣光开关后才注入 soft light censoring
        val (posCensored, _) = ComfyDanbooruTagCompiler.enhanceForModelFamily(
            modelName = "waiNSFWIllustrious_v140.safetensors",
            cleanPositive = "半褪内搭",
            cleanNegative = "",
            includeLightCensoring = true
        )
        assertTrue(posCensored.contains("soft light censoring"))

        // 双女场景推导 2girls 而非 1boy, 1girl
        val (posYuri, _) = ComfyDanbooruTagCompiler.enhanceForModelFamily(
            modelName = "autismmixSDXL_pony.safetensors",
            cleanPositive = "双女壁咚，她说她紧张",
            cleanNegative = ""
        )
        assertTrue(posYuri.contains("2girls"))
        assertFalse(posYuri.contains("1boy"))
    }

    @Test
    fun comfyUiSizing_mapsToOptimalSdxlBucketsWithoutTouchingOtherProviders() {
        val comfyCfg = ImageModelConfig(providerType = ImageProviderType.COMFYUI, modelName = "waiIllustrious")
        assertEquals("768x1344", modelCompatibleImageSize(comfyCfg, "720x1280"))
        assertEquals("896x1152", modelCompatibleImageSize(comfyCfg, "768x1024"))
        assertEquals("640x1280", modelCompatibleImageSize(comfyCfg, "600x1300"))
        assertEquals("1344x768", modelCompatibleImageSize(comfyCfg, "1280x720"))
        assertEquals("1024x1024", modelCompatibleImageSize(comfyCfg, "512x512"))
        assertEquals("1536x640", modelCompatibleImageSize(comfyCfg, "1344x576"))

        val wanxCfg = ImageModelConfig(providerType = ImageProviderType.DASHSCOPE_WANX_IMG)
        assertEquals("768x1024", modelCompatibleImageSize(wanxCfg, "768x1024"))
    }

    @Test
    fun bubblePlacement_penalizesSmoothWarmSkinToneMap() {
        val grid = 24 * 24
        val detail = FloatArray(grid) { 0f }
        val skin = FloatArray(grid) { idx ->
            val row = idx / 24
            if (row < 12) 0.95f else 0f // upper half is smooth peach face/chest
        }
        val bubbles = listOf(ComicSpeechBubble(id = "b1", text = "别看我", speaker = "苏念"))
        val placed = ComicBubblePlacement.place(bubbles, 1000f, 1600f, emptyList(), detail, skin)
        assertTrue("气泡应避开上方高肤色权重区域", placed.single().normalizedY > 0.5f)
    }

    @Test
    fun comicStoryboardSync_clearsStaleSecondaryImageWhenExplicitlyBlank() {
        val panel = ComicPanel(
            id = "pan1",
            panelIndex = 1,
            visualPrompt = "主图",
            secondaryImagePath = "/tmp/old_inset.png"
        )
        val shot = StoryboardShot("s1", "ep1", "p1", 1, visualPrompt = "主图", dialogue = "你好")
        val report = ComicShotReport("ep1", listOf(shot), emptyMap())
        val updated = report.applyToComic(
            panel = panel,
            shot = shot,
            field = SyncField.DIALOGUE,
            secondaryImagePath = "",
            clearSecondaryIfBlank = true
        )
        assertEquals("", updated.secondaryImagePath)

        val preserved = report.applyToComic(
            panel = panel,
            shot = shot,
            field = SyncField.DIALOGUE,
            secondaryImagePath = "",
            clearSecondaryIfBlank = false
        )
        assertEquals("/tmp/old_inset.png", preserved.secondaryImagePath)
    }

    @Test
    fun fullUndressWardrobe_compilesExplicitAnatomyTagsAndAntiSmoothingNegatives() {
        val settings = ShotImageSettings(wardrobeState = WardrobeDishevelment.FULLY_UNDRESSED)
        val (posTags, negTags) = settings.extractComfyStructuredTags(shotCharacterCount = 1)
        val (femalePos, femaleNeg) = ComfyDanbooruTagCompiler.enhanceForModelFamily(
            modelName = "waiNSFWIllustrious_v140.safetensors",
            cleanPositive = settings.wardrobeState.promptDirective + " 角色：反派千金，少女",
            cleanNegative = settings.wardrobeState.antiReclothingNegativeTokens,
            structuredPositiveTags = posTags,
            structuredNegativeTags = negTags
        )
        assertTrue(femalePos.contains("(nude:1.3)"))
        assertTrue(femalePos.contains("nipples"))
        assertTrue(femalePos.contains("areola"))
        assertTrue(femalePos.contains("pussy"))
        assertTrue(femalePos.contains("uncensored"))
        assertFalse(femalePos.contains("penis"))
        assertFalse(femalePos.contains("light censoring"))
        assertTrue(femaleNeg.contains("barbie anatomy"))
        assertFalse(femaleNeg.contains("soft light censoring"))
        assertFalse(femaleNeg.contains("light rays censoring"))
        assertFalse(femaleNeg.contains("pussy"))
        assertTrue(femaleNeg.contains("convenient censoring"))
        assertTrue(femaleNeg.contains("fully clothed"))
        assertFalse(femalePos.contains("fully clothed"))

        // 纯男性全褪：下身改为白光圣光标签，负向压制 penis/testicles，女性标签不混入
        val (malePos, maleNeg) = ComfyDanbooruTagCompiler.enhanceForModelFamily(
            modelName = "waiNSFWIllustrious_v140.safetensors",
            cleanPositive = settings.wardrobeState.promptDirective + " 角色：男主，俊美男性，宽肩",
            cleanNegative = "",
            structuredPositiveTags = posTags,
            structuredNegativeTags = negTags
        )
        assertTrue(malePos.contains("light censoring"))
        assertTrue(malePos.contains("soft light censoring"))
        assertFalse(malePos.contains("penis"))
        assertFalse(malePos.contains("testicles"))
        assertFalse(malePos.contains("pussy"))
        assertTrue(maleNeg.contains("penis"))
        assertTrue(maleNeg.contains("testicles"))
        assertFalse(maleNeg.contains("light censoring"))
        assertFalse(maleNeg.contains("soft light censoring"))

        val maleAnatomy = ComfyDanbooruTagCompiler.fullUndressAnatomyTags("男主，俊美男性，宽肩")
        assertTrue(maleAnatomy.any { it.contains("light censoring") })
        assertFalse(maleAnatomy.contains("penis"))
        assertFalse(maleAnatomy.contains("testicles"))
        assertFalse(maleAnatomy.contains("pussy"))
        assertTrue(ComfyDanbooruTagCompiler.fullUndressAnatomyNegatives("男主，俊美男性，宽肩").contains("penis"))
        val femaleAnatomy = ComfyDanbooruTagCompiler.fullUndressAnatomyTags("反派千金，少女")
        assertTrue(femaleAnatomy.contains("pussy"))
        assertFalse(femaleAnatomy.any { it.contains("light censoring") })
        assertFalse(femaleAnatomy.contains("penis"))
        assertTrue(ComfyDanbooruTagCompiler.fullUndressAnatomyNegatives("反派千金，少女").isEmpty())

        // 男女同框：女性保留 pussy/乳头标签，全局负向压 penis 但正向仍带男性局部圣光
        val (mixPos, mixNeg) = ComfyDanbooruTagCompiler.enhanceForModelFamily(
            modelName = "waiNSFWIllustrious_v140.safetensors",
            cleanPositive = settings.wardrobeState.promptDirective,
            cleanNegative = "",
            structuredPositiveTags = posTags + listOf("1boy", "1girl"),
            structuredNegativeTags = negTags
        )
        assertTrue(mixPos.contains("pussy"))
        assertTrue(mixPos.contains("light censoring"))
        assertFalse(mixPos.contains("penis"))
        assertTrue(mixNeg.contains("penis"))
        assertTrue(mixNeg.contains("testicles"))
        assertFalse(mixNeg.contains("pussy"))
    }
}
