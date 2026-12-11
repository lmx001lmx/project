package com.huangguo.drama.data.remote

import com.huangguo.drama.domain.model.CameraMovement
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.DramaGenre
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.SceneAsset
import com.huangguo.drama.domain.model.ShotScale
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.domain.model.VideoProviderType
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
        cameraMovement = CameraMovement.PUSH_IN,
        characterIds = listOf("char_1"),
        visualPrompt = "男主撑黑伞缓步走上台阶，目光锁定大门",
        dialogue = "属于我的一切，今晚全部拿回来。",
        emotionMood = "冷冽压迫",
        durationSeconds = 5,
        firstFrameUrl = "https://cdn.example.com/first_frame_1.jpg"
    )

    @Test
    fun compileVideoPrompt_runway_outputsEnglishCinematicInstructions() {
        val prompt = PromptCompiler.compileVideoPrompt(
            providerType = VideoProviderType.RUNWAY,
            project = sampleProject,
            shot = sampleShot,
            characters = sampleCharacters,
            scene = sampleScene
        )

        assertTrue(prompt.contains(CameraMovement.PUSH_IN.promptHint))
        assertTrue(prompt.contains("9:16"))
        assertTrue(prompt.contains("lighting", ignoreCase = true))
        assertTrue(prompt.contains("暴雨天穹大厦门口"))
        assertTrue(prompt.contains("陆沉舟"))
        assertTrue(prompt.contains("男主撑黑伞缓步走上台阶"))
        assertFalse(prompt.contains("苏晚晴"))
    }

    @Test
    fun compileVideoPrompt_seedance_outputsChineseDirectorStructureAndFirstFrameContinuity() {
        val prompt = PromptCompiler.compileVideoPrompt(
            providerType = VideoProviderType.SEEDANCE,
            project = sampleProject,
            shot = sampleShot,
            characters = sampleCharacters,
            scene = sampleScene
        )

        assertTrue(prompt.contains("【主体画面】"))
        assertTrue(prompt.contains("【角色一致性锁定】"))
        assertTrue(prompt.contains("【场景与布光】"))
        assertTrue(prompt.contains("【运镜与景别】"))
        assertTrue(prompt.contains("【风格】"))
        assertTrue(prompt.contains("陆沉舟"))
        assertTrue(prompt.contains("剑眉星目，冷峻轮廓，短黑微湿碎发"))
        assertTrue(prompt.contains("黑色高定双排扣风衣配银色袖扣"))
        assertTrue(prompt.contains("暴雨天穹大厦门口"))
        assertTrue(prompt.contains("霓虹冷青与暖金强对比"))
        assertTrue(prompt.contains("严格保持首帧人物五官与服装连贯"))
    }

    @Test
    fun compileVideoPrompt_klingWithoutFirstFrame_omitsFirstFrameContinuityHint() {
        val shotWithoutFirstFrame = sampleShot.copy(firstFrameUrl = "")
        val prompt = PromptCompiler.compileVideoPrompt(
            providerType = VideoProviderType.KLING,
            project = sampleProject,
            shot = shotWithoutFirstFrame,
            characters = sampleCharacters,
            scene = sampleScene
        )

        assertTrue(prompt.contains("【主体画面】"))
        assertFalse(prompt.contains("严格保持首帧人物五官与服装连贯"))
    }

    @Test
    fun compileKeyframePrompt_containsCharacterSceneAndNoWatermarkHints() {
        val prompt = PromptCompiler.compileKeyframePrompt(
            project = sampleProject,
            shot = sampleShot,
            characters = sampleCharacters,
            scene = sampleScene
        )

        assertTrue(prompt.contains("静态电影剧照"))
        assertTrue(prompt.contains("9:16"))
        assertTrue(prompt.contains("无文字"))
        assertTrue(prompt.contains("无水印"))
        assertTrue(prompt.contains("陆沉舟"))
        assertTrue(prompt.contains("暴雨天穹大厦门口"))
        assertTrue(prompt.contains("霓虹冷青与暖金强对比"))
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
        assertTrue(landscapePrompt.contains("16:9宽银幕电影感首帧构图"))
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
        assertTrue(squarePrompt.contains("1:1方画幅电影感首帧构图"))
        assertFalse(squarePrompt.contains("竖屏微短剧"))
    }

    @Test
    fun compileVideoPrompt_preservesExpandedStoryBibleAndContinuityCaps() {
        val longStoryBible = "世界观设定" + "甲".repeat(500) + "尾标BIBLE"
        val longContinuity = "连贯性约束" + "乙".repeat(650) + "尾标CONT"
        val prompt = PromptCompiler.compileVideoPrompt(
            providerType = VideoProviderType.SEEDANCE,
            project = sampleProject.copy(aspectRatio = "16:9"),
            shot = sampleShot,
            characters = sampleCharacters,
            scene = sampleScene,
            storyBibleNotes = longStoryBible,
            continuityDirectives = longContinuity
        )
        assertTrue(prompt.contains("尾标BIBLE"))
        assertTrue(prompt.contains("尾标CONT"))
    }
}
