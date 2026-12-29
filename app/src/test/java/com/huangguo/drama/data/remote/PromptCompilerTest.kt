package com.huangguo.drama.data.remote

import com.huangguo.drama.data.ShotCameraAngle
import com.huangguo.drama.data.WebtoonLightingPreset
import com.huangguo.drama.data.TwoShotStaging
import com.huangguo.drama.data.WardrobeDishevelment
import com.huangguo.drama.data.WebtoonPanelRhythm
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.ComicAspectRatio
import com.huangguo.drama.domain.model.DramaGenre
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.SceneAsset
import com.huangguo.drama.domain.model.ShotScale
import com.huangguo.drama.domain.model.StoryboardShot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PromptCompilerTest {

    private val sampleProject = DramaProject(
        id = "proj_1",
        title = "暴雨继承者",
        genre = DramaGenre.DOMINEERING_CEO,
        logline = "雨夜归来的豪门继承人反杀夺权",
        visualStyle = "电影级写实质感，高对比暖金冷青布光",
        aspectRatio = "9:16"
    )

    private val sampleCharacters = listOf(
        CharacterAsset(
            id = "char_1",
            projectId = "proj_1",
            name = "陆沉舟",
            roleTag = "男主",
            appearancePrompt = "剑眉星目，冷峻轮廓，短黑微湿碎发",
            wardrobePrompt = "黑色高定双排扣风衣配银色袖扣"
        ),
        CharacterAsset(
            id = "char_2",
            projectId = "proj_1",
            name = "苏晚晴",
            roleTag = "女主",
            appearancePrompt = "清冷鹅蛋脸，眼神凌厉",
            wardrobePrompt = "酒红色丝绒礼服"
        )
    )

    private val sampleScene = SceneAsset(
        id = "scene_1",
        projectId = "proj_1",
        name = "暴雨天穹大厦门口",
        environmentPrompt = "倾盆大雨拍打大理石台阶，玻璃幕墙倒映霓虹",
        lightingStyle = "霓虹冷青与暖金强对比"
    )

    private val sampleShot = StoryboardShot(
        id = "shot_1",
        episodeId = "ep_1",
        projectId = "proj_1",
        shotIndex = 1,
        scale = ShotScale.CU,
        characterIds = listOf("char_1"),
        visualPrompt = "男主撑黑伞缓步走上台阶，目光锁定大门",
        dialogue = "属于我的一切，今晚全部拿回来。",
        emotionMood = "冷冽压迫"
    )


    @Test
    fun bothCompilersKeepOneIdentityPerActorAndReserveShouldersForOTS() {
        val cast = listOf(sampleCharacters[0].copy(outfitState = "左臂缠绷带"),
            sampleCharacters[1].copy(outfitState = "换上白色大衣"))
        val ids = cast.map { it.id }
        for (scale in listOf(ShotScale.CU, ShotScale.ECU, ShotScale.OTS)) {
            val shot = sampleShot.copy(characterIds = ids, scale = scale)
            val prompts = listOf(
                PromptCompiler.compileKeyframePrompt(sampleProject, shot, cast, turnaroundCharacterIds = ids.toSet()),
                PromptCompiler.compileShotPrompt(sampleProject, shot, cast, turnaroundCharacterIds = ids.toSet()).prompt
            )
            for (prompt in prompts) {
                for (detail in listOf("剑眉星目", "左臂缠绷带", "黑色高定双排扣风衣", "清冷鹅蛋脸", "白色大衣")) {
                    assertEquals(prompt, 1, prompt.split(detail).size - 1)
                }
                assertFalse(prompt.contains("酒红色丝绒礼服"))
                assertEquals(scale == ShotScale.OTS, prompt.contains("前景虚化肩背"))
            }
        }
    }
    @Test
    fun compileKeyframePrompt_containsCharacterSceneAndNoWatermarkHints() {
        val prompt = PromptCompiler.compileKeyframePrompt(
            project = sampleProject,
            shot = sampleShot,
            characters = sampleCharacters,
            scene = sampleScene
        )

        assertTrue(prompt.contains("漫画单格"))
        assertFalse(prompt.contains("实拍摄影约束"))
        assertTrue(prompt.contains("9:16"))
        assertTrue(prompt.contains("无文字"))
        assertTrue(prompt.contains("无水印"))
        assertTrue(prompt.contains("陆沉舟"))
        assertTrue(prompt.contains("暴雨天穹大厦门口"))
        assertTrue(prompt.contains("霓虹冷青与暖金强对比"))
    }

    @Test
    fun comicFramesHonorTheSelectedStyleAndAspect() {
        val shot = sampleShot.copy(visualPrompt = "")
        val styles = listOf("漫画", "国漫", "页漫", "条漫", "写实线稿", "水彩插画", "")
        for (aspect in ComicAspectRatio.entries) {
            for (style in styles) {
                val project = sampleProject.copy(visualStyle = style, aspectRatio = aspect.name)
                val frame = PromptCompiler.compileKeyframePrompt(project, shot, sampleCharacters)
                val compiled = PromptCompiler.compileShotPrompt(project, shot, sampleCharacters)
                assertTrue(frame.contains(aspect.displayName))
                assertTrue(compiled.prompt.contains("画幅${aspect.ratio}"))
                for (prompt in listOf(frame, compiled.prompt)) {
                    assertTrue(prompt.contains("漫画单格"))
                    assertFalse(prompt.contains("实拍"))
                    assertFalse(prompt.contains("真实肌肤"))
                    assertFalse(prompt.contains("厚涂"))
                }
                assertFalse(compiled.negativePrompt.contains("动漫"))
                assertTrue(compiled.negativePrompt.contains("水印"))
            }
        }
    }

    @Test
    fun explicitLiveActionStyleAllowsSquareEnumWithoutWidescreenHints() {
        val project = sampleProject.copy(
            genre = DramaGenre.AI_COMIC,
            visualStyle = "真人影视级写实",
            aspectRatio = ComicAspectRatio.SQUARE_1_1.name
        )
        val frame = PromptCompiler.compileKeyframePrompt(project, sampleShot, sampleCharacters)
        assertTrue(frame.contains("1:1 正方形"))
        assertFalse(frame.contains("widescreen"))
    }

    @Test
    fun buildStoryMemorySummary_emptyList_returnsEmptyString() {
        assertEquals("", PromptCompiler.buildStoryMemorySummary(emptyList()))
    }

    @Test
    fun buildStoryMemorySummary_limitsToLatestFiveEpisodesAndIncludesHooks() {
        val episodes = (1..7).map { num ->
            Episode(
                id = "ep_$num",
                projectId = "proj_1",
                episodeNumber = num,
                title = "风波第${num}幕",
                synopsis = "第${num}集核心冲突推进",
                hookEnding = "第${num}集结尾黑衣人现身"
            )
        }

        val summary = PromptCompiler.buildStoryMemorySummary(episodes.reversed())

        assertFalse(summary.contains("第1集《"))
        assertFalse(summary.contains("第2集《"))
        for (num in 3..7) {
            assertTrue(summary.contains("第${num}集《风波第${num}幕》"))
            assertTrue(summary.contains("第${num}集核心冲突推进"))
            assertTrue(summary.contains("第${num}集结尾黑衣人现身"))
        }
    }

    @Test
    fun compileKeyframePrompt_landscapeAndSquare_usesMatchingFramingAndAppliesCustomNegativePrompt() {
        val landscapeProject = sampleProject.copy(aspectRatio = "16:9")
        val landscapePrompt = PromptCompiler.compileKeyframePrompt(
            project = landscapeProject,
            shot = sampleShot,
            characters = sampleCharacters,
            scene = sampleScene,
            customNegativePrompt = "现代汽车，霓虹广告牌"
        )
        assertTrue(landscapePrompt.contains("16:9 横版跨页"))
        assertFalse(landscapePrompt.contains("竖屏微短剧"))
        assertTrue(landscapePrompt.contains("现代汽车"))
        assertTrue(landscapePrompt.contains("霓虹广告牌"))

        val squareProject = sampleProject.copy(aspectRatio = "1:1")
        val squarePrompt = PromptCompiler.compileKeyframePrompt(
            project = squareProject,
            shot = sampleShot,
            characters = sampleCharacters,
            scene = sampleScene
        )
        assertTrue(squarePrompt.contains("1:1 正方形"))
        assertFalse(squarePrompt.contains("竖屏微短剧"))
    }

    @Test
    fun compilePrompts_injectsCameraAnglePanelRhythmAndToptoonLightingAntiDrift() {
        val frame = PromptCompiler.compileKeyframePrompt(
            project = sampleProject,
            shot = sampleShot,
            characters = sampleCharacters,
            scene = sampleScene,
            cameraAngle = ShotCameraAngle.POV,
            panelRhythm = WebtoonPanelRhythm.LONG_EMOTION,
            lightingPreset = WebtoonLightingPreset.DARK_ROOM_RIM
        )
        assertTrue(frame.contains("主观POV"))
        assertTrue(frame.contains("第一人称主观POV视角"))
        assertTrue(frame.contains("情绪长格"))
        assertTrue(frame.contains("顶通系韩漫光影预设（暗室冷暖逆光）"))
        assertTrue(frame.contains("廉价日漫平涂赛璐璐"))

        val compiled = PromptCompiler.compileShotPrompt(
            project = sampleProject,
            shot = sampleShot,
            characters = sampleCharacters,
            scene = sampleScene,
            cameraAngle = ShotCameraAngle.DETAIL_INSERT,
            panelRhythm = WebtoonPanelRhythm.FULL_BLEED_HERO,
            lightingPreset = WebtoonLightingPreset.TOPTOON_SOFT_GLOW
        )
        assertTrue(compiled.prompt.contains("机位：局部特写"))
        assertTrue(compiled.prompt.contains("条漫格高：跨屏出血大格"))
        assertTrue(compiled.prompt.contains("【机位角度与条漫节奏】"))
        assertTrue(compiled.prompt.contains("【顶通系韩漫光影预设（顶通柔光氛围）】"))
        assertTrue(compiled.negativePrompt.contains("廉价日漫平涂赛璐璐"))
        assertTrue(compiled.negativePrompt.contains("塑料感3D建模"))

        val intimateFrame = PromptCompiler.compileKeyframePrompt(
            project = sampleProject,
            shot = sampleShot,
            characters = sampleCharacters,
            scene = sampleScene,
            twoShotStaging = TwoShotStaging.OVER_DOMINANT,
            wardrobeState = WardrobeDishevelment.HEAVY_TENSION
        )
        assertTrue(intimateFrame.contains("双人上下位俯身压迫构图"))
        assertTrue(intimateFrame.contains("避免肢体穿模"))
        assertTrue(intimateFrame.contains("发丝凌乱微湿贴于颈侧"))
    }

}
