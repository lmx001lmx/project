package com.huangguo.drama.data

import com.huangguo.drama.comic.ComicGenerationPipeline
import com.huangguo.drama.comic.ComicPanel
import com.huangguo.drama.data.remote.PromptCompiler
import com.huangguo.drama.data.remote.compactPromptForNaturalLanguageCloud
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.CharacterRoleTier
import com.huangguo.drama.domain.model.DramaGenre
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.ImageModelFamily
import com.huangguo.drama.domain.model.ShotScale
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.domain.model.WebtoonCloudSafetyTier
import com.huangguo.drama.domain.model.ComicDirectorSnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OptionBSceneRoutingAndPromptTest {

    @Test
    fun compactPrompt_sunburstCleansLvBadgeNarrationAndDarkLightingConflictUnderBudget() {
        val raw = "视觉画风：modern Korean webtoon, soft warm indoor lighting with gentle bloom and rim light, vibrant yet harmonious colors。" +
            "主体画面：极近景特写李延宇紧蹙的眉骨与颤抖的瞳孔，情绪氛围：惊悸厌恶，叙事旁白氛围：还是说，真的有别的什么东西？，角色内心独白情绪：还是说，真的有别的什么东西？。" +
            "跨集连续性状态锁定：兄妹公寓·卧室：Lv.2 床褥凌乱微光凝望。" +
            "场景与光线：未开灯的狭小卧室，暗室冷暖逆光。"
        val result = compactPromptForNaturalLanguageCloud(
            prompt = raw,
            modelName = "gpt-image-2.6-sunburst",
            modelFamily = ImageModelFamily.GPT_IMAGE_26_SUNBURST
        )
        assertFalse(result.contains("Lv.2"))
        assertFalse(result.contains("叙事旁白氛围"))
        assertFalse(result.contains("角色内心独白情绪"))
        assertFalse(result.contains("还是说，真的有别的什么东西"))
        assertFalse(result.contains("soft warm indoor lighting"))
        assertFalse(result.contains("vibrant yet harmonious colors"))
        assertTrue(result.contains("惊悸厌恶"))
        assertTrue(result.contains("暗室冷暖逆光"))
    }

    @Test
    fun compactPrompt_agnesBypassesSafetyTierSoftening() {
        val raw = "主体画面：人物已褪去衣物，两人相拥在床褥间亲密缠绵，表情动情。"
        val agnesOut = compactPromptForNaturalLanguageCloud(
            prompt = raw,
            modelName = "agnes-image-2.5-flash",
            safetyTier = WebtoonCloudSafetyTier.SILHOUETTE_MIST,
            modelFamily = ImageModelFamily.AGNES_IMAGE_25_FLASH
        )
        val sunburstOut = compactPromptForNaturalLanguageCloud(
            prompt = raw,
            modelName = "gpt-image-2.6-sunburst",
            safetyTier = WebtoonCloudSafetyTier.SILHOUETTE_MIST,
            modelFamily = ImageModelFamily.GPT_IMAGE_26_SUNBURST
        )
        assertTrue(agnesOut.contains("人物已褪去衣物"))
        assertFalse(sunburstOut.contains("人物已褪去衣物"))
    }

    @Test
    fun promptCompiler_cloudNlOmitsNarrationAndEcuSkipsTurnaroundLock() {
        val project = DramaProject(
            id = "p1",
            title = "测试",
            genre = DramaGenre.NOVEL_GENERAL,
            logline = "",
            visualStyle = "韩漫厚涂",
            aspectRatio = "9:16"
        )
        val character = CharacterAsset(
            id = "c1",
            projectId = "p1",
            name = "李延宇",
            roleTag = "主角",
            appearancePrompt = "黑发深瞳",
            wardrobePrompt = "衬衫",
            roleTier = CharacterRoleTier.MAIN
        )
        val shot = StoryboardShot(
            id = "s1",
            episodeId = "e1",
            projectId = "p1",
            shotIndex = 0,
            scale = ShotScale.ECU,
            characterIds = listOf("c1"),
            visualPrompt = "极近景特写眉骨与颤抖瞳孔",
            dialogue = "",
            narration = "不应该出现在生图里的旁白原句",
            emotionMood = "惊悸厌恶"
        )
        val prompt = PromptCompiler.compileKeyframePrompt(
            project = project,
            shot = shot,
            characters = listOf(character),
            turnaroundCharacterIds = setOf("c1"),
            innerMonologue = "不应该出现在生图里的旁白原句",
            compactForCloudNl = true
        )
        assertFalse(prompt.contains("不应该出现在生图里的旁白原句"))
        assertFalse(prompt.contains("多角度三视图面部与发型锚定"))
        assertTrue(prompt.contains("惊悸厌恶"))
    }

    @Test
    fun resolveAdultSceneNames_tagsEntireIntimateSceneAndLeavesSfwScenesOut() {
        val panels = listOf(
            ComicPanel(id = "p0", panelIndex = 0, sceneName = "卧室", visualPrompt = "推门走进暗室"),
            ComicPanel(
                id = "p1",
                panelIndex = 1,
                sceneName = "卧室",
                visualPrompt = "两人靠在床头",
                director = ComicDirectorSnapshot(wardrobeState = "FULLY_UNDRESSED_DRAPED")
            ),
            ComicPanel(id = "p2", panelIndex = 2, sceneName = "咖啡馆", visualPrompt = "午后窗边喝咖啡")
        )
        assertEquals(setOf("卧室"), ComicGenerationPipeline.resolveAdultSceneNames(panels))
    }
}
