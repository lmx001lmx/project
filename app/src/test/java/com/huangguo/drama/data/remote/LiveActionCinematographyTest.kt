package com.huangguo.drama.data.remote

import com.huangguo.drama.domain.model.CameraMovement
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.DramaGenre
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.LlmModelConfig
import com.huangguo.drama.domain.model.SceneAsset
import com.huangguo.drama.domain.model.ShotScale
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.domain.model.VideoProviderType
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveActionCinematographyTest {

    private val liveActionProject = DramaProject(
        id = "proj_live_1",
        title = "暴雨继承者",
        genre = DramaGenre.DOMINEERING_CEO,
        logline = "暴雨夜归来的继承人在顶层总裁办当众反杀",
        visualStyle = "电影级写实质感，高对比暖金冷青布光，竖屏9:16微短剧构图",
        aspectRatio = "9:16"
    )

    private val aiComicProject = DramaProject(
        id = "proj_comic_1",
        title = "星辉觉醒",
        genre = DramaGenre.AI_COMIC,
        logline = "少年在浮空秘境觉醒星辰法阵",
        visualStyle = "国漫高燃厚涂二次元风格",
        aspectRatio = "9:16"
    )

    private val twoCharacters = listOf(
        CharacterAsset(
            id = "char_1",
            projectId = "proj_live_1",
            name = "沈砚舟",
            roleTag = "男主",
            appearancePrompt = "28岁冷峻总裁，剑眉星目，轮廓立体",
            wardrobePrompt = "定制黑色高定西装配暗金领带夹"
        ),
        CharacterAsset(
            id = "char_2",
            projectId = "proj_live_1",
            name = "顾明轩",
            roleTag = "反派",
            appearancePrompt = "29岁豪门公子，眉眼轻蔑",
            wardrobePrompt = "酒红丝绒礼服西装"
        )
    )

    private val sampleScene = SceneAsset(
        id = "scene_1",
        projectId = "proj_live_1",
        name = "顶层落地窗总裁办",
        environmentPrompt = "摩天大楼顶层落地玻璃俯瞰城市夜景",
        lightingStyle = "冷青城市霓虹逆光与室内暖金台灯强对比"
    )

    private val otsTwoCharShot = StoryboardShot(
        id = "shot_ots_1",
        episodeId = "ep_1",
        projectId = "proj_live_1",
        shotIndex = 1,
        scale = ShotScale.OTS,
        cameraMovement = CameraMovement.PUSH_IN,
        characterIds = listOf("char_1", "char_2"),
        visualPrompt = "沈砚舟推门走近，过肩镜头下与顾明轩正面对峙，指节发白攥紧文件",
        dialogue = "「现在，轮到我出牌了。」",
        emotionMood = "高压对峙",
        durationSeconds = 5
    )

    @Test
    fun `isLiveActionProject distinguishes live-action genres from AI_COMIC and anime styles`() {
        assertTrue(PromptCompiler.isLiveActionProject(liveActionProject))
        assertTrue(
            PromptCompiler.isLiveActionProject(
                liveActionProject.copy(genre = DramaGenre.GOD_OF_WAR)
            )
        )
        assertTrue(
            PromptCompiler.isLiveActionProject(
                liveActionProject.copy(genre = DramaGenre.ANCIENT_MYSTERY)
            )
        )

        assertFalse(PromptCompiler.isLiveActionProject(aiComicProject))
        assertFalse(
            PromptCompiler.isLiveActionProject(
                liveActionProject.copy(visualStyle = "赛博国漫漫剧风格")
            )
        )
        assertFalse(
            PromptCompiler.isLiveActionProject(
                liveActionProject.copy(visualStyle = "日系二次元动画质感")
            )
        )
        assertFalse(
            PromptCompiler.isLiveActionProject(
                liveActionProject.copy(visualStyle = "3D动漫热血渲染")
            )
        )
        assertFalse(
            PromptCompiler.isLiveActionProject(
                liveActionProject.copy(visualStyle = "Cinematic Anime Cel Shading")
            )
        )
        assertFalse(
            PromptCompiler.isLiveActionProject(
                liveActionProject.copy(visualStyle = "Graphic Comic Book Style")
            )
        )
    }

    @Test
    fun `compileNegativePrompt injects anti-plastic tokens for live-action and basic tokens for AI_COMIC`() {
        val liveNegative = PromptCompiler.compileNegativePrompt(liveActionProject)
        assertTrue(liveNegative.contains("3D渲染"))
        assertTrue(liveNegative.contains("CG感"))
        assertTrue(liveNegative.contains("塑料磨皮脸"))
        assertTrue(liveNegative.contains("蜡像质感"))
        assertTrue(liveNegative.contains("畸变手指"))
        assertTrue(liveNegative.contains("串脸"))
        assertTrue(liveNegative.contains("水印"))
        assertTrue(liveNegative.contains("字幕"))

        val comicNegative = PromptCompiler.compileNegativePrompt(aiComicProject)
        assertFalse(comicNegative.contains("塑料磨皮脸"))
        assertFalse(comicNegative.contains("蜡像质感"))
        assertTrue(comicNegative.contains("畸变手指"))
        assertTrue(comicNegative.contains("水印"))
    }

    @Test
    fun `compileVideoPrompt and compileKeyframePrompt inject live-action anchors and 180-degree OTS continuity`() {
        val chineseVideoPrompt = PromptCompiler.compileVideoPrompt(
            providerType = VideoProviderType.SEEDANCE,
            project = liveActionProject,
            shot = otsTwoCharShot,
            characters = twoCharacters,
            scene = sampleScene
        )
        assertTrue(chineseVideoPrompt.contains("真人实拍电影质感"))
        assertTrue(chineseVideoPrompt.contains("ARRI Alexa 35mm/85mm定焦浅景深"))
        assertTrue(chineseVideoPrompt.contains("真实皮肤纹理毛孔与自然微表情"))
        assertTrue(chineseVideoPrompt.contains("180°轴线正反打构图"))

        val runwayPrompt = PromptCompiler.compileVideoPrompt(
            providerType = VideoProviderType.RUNWAY,
            project = liveActionProject,
            shot = otsTwoCharShot,
            characters = twoCharacters,
            scene = sampleScene
        )
        assertTrue(runwayPrompt.contains("photorealistic live-action cinematography"))
        assertTrue(runwayPrompt.contains("ARRI Alexa 35mm/85mm prime lens"))
        assertTrue(runwayPrompt.contains("natural skin pores and subtle micro-expressions"))
        assertTrue(runwayPrompt.contains("180-degree shot-reverse-shot eyeline continuity"))

        val keyframePrompt = PromptCompiler.compileKeyframePrompt(
            project = liveActionProject,
            shot = otsTwoCharShot,
            characters = twoCharacters,
            scene = sampleScene
        )
        assertTrue(keyframePrompt.contains("真人实拍电影质感"))
        assertTrue(keyframePrompt.contains("ARRI Alexa 35mm/85mm定焦浅景深"))
        assertTrue(keyframePrompt.contains("180°轴线正反打构图"))

        // CU & ECU with 2 characters should also trigger 180-degree hint; WS or single-char should not
        val cuTwoCharPrompt = PromptCompiler.compileVideoPrompt(
            providerType = VideoProviderType.KLING,
            project = liveActionProject,
            shot = otsTwoCharShot.copy(scale = ShotScale.CU),
            characters = twoCharacters,
            scene = sampleScene
        )
        assertTrue(cuTwoCharPrompt.contains("180°轴线正反打构图"))

        val wsTwoCharPrompt = PromptCompiler.compileVideoPrompt(
            providerType = VideoProviderType.KLING,
            project = liveActionProject,
            shot = otsTwoCharShot.copy(scale = ShotScale.WS),
            characters = twoCharacters,
            scene = sampleScene
        )
        assertFalse(wsTwoCharPrompt.contains("180°轴线正反打构图"))

        // AI_COMIC should not inject live-action ARRI Alexa constraints
        val comicPrompt = PromptCompiler.compileVideoPrompt(
            providerType = VideoProviderType.SEEDANCE,
            project = aiComicProject,
            shot = otsTwoCharShot.copy(scale = ShotScale.MS),
            characters = twoCharacters,
            scene = sampleScene
        )
        assertFalse(comicPrompt.contains("真人实拍电影质感"))
        assertFalse(comicPrompt.contains("ARRI Alexa"))
    }

    @Test
    fun `LlmScriptGenerator offline CEO and GodOfWar scripts include shot-reverse-shot scales and physical details`() = runTest {
        val generator = LlmScriptGenerator(HttpAdapterSupport(OkHttpClient()))

        val ceoOutput = generator.generateEpisodesAndShots(
            projectId = "p_ceo",
            title = "顶楼契约",
            genre = DramaGenre.DOMINEERING_CEO,
            premise = "替嫁新娘当场撕毁婚书反杀全场",
            characters = emptyList(),
            episodeCount = 1,
            shotsPerEpisode = 4,
            defaultProviderId = "local_demo",
            llmConfig = LlmModelConfig(apiKey = "")
        )
        val ceoScales = ceoOutput.shots.map { it.scale }.toSet()
        assertTrue(ShotScale.OTS in ceoScales)
        assertTrue(ShotScale.CU in ceoScales)
        assertTrue(ShotScale.ECU in ceoScales)
        val ceoPrompts = ceoOutput.shots.joinToString("\n") { it.visualPrompt }
        assertTrue(ceoPrompts.contains("推门"))
        assertTrue(ceoPrompts.contains("眼神闪躲"))
        assertTrue(ceoPrompts.contains("指节发白"))
        assertTrue(ceoPrompts.contains("甩手"))

        val warOutput = generator.generateEpisodesAndShots(
            projectId = "p_war",
            title = "战神归来",
            genre = DramaGenre.GOD_OF_WAR,
            premise = "隐世战神亮出黑金令反制豪门",
            characters = emptyList(),
            episodeCount = 1,
            shotsPerEpisode = 4,
            defaultProviderId = "local_demo",
            llmConfig = LlmModelConfig(apiKey = "")
        )
        val warScales = warOutput.shots.map { it.scale }.toSet()
        assertTrue(ShotScale.OTS in warScales)
        assertTrue(ShotScale.CU in warScales)
        assertTrue(ShotScale.ECU in warScales)
    }
}
