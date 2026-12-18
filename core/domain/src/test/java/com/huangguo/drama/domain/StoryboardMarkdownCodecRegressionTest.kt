package com.huangguo.drama.domain

import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.DramaGenre
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.SceneAsset
import com.huangguo.drama.domain.model.ShotScale
import com.huangguo.drama.domain.model.StoryboardShot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 回归：生产导出曾经手写 5 列无锚点表格，而 decode 只接受 6/8/9 列，
 * 导致"导出再导入"直接报"列数不正确"。这里固定导出格式与兼容边界。
 */
class StoryboardMarkdownCodecRegressionTest {

    private fun project(): DramaProject = DramaProject(
        id = "proj_codec",
        title = "暗夜证词",
        genre = DramaGenre.ANCIENT_MYSTERY,
        logline = "暴雨天台之上，旧案真相一触即发。",
        storyBibleNotes = "顾沉左手有旧伤。"
    )

    private fun episode(): Episode = Episode(
        id = "ep_codec_1",
        projectId = "proj_codec",
        episodeNumber = 1,
        title = "暴雨对峙",
        synopsis = "林深与苏晚在天台面对顾沉。",
        hookEnding = "远处警笛骤响。"
    )

    private fun characters(): List<CharacterAsset> = listOf(
        CharacterAsset(
            id = "char_linshen",
            projectId = "proj_codec",
            name = "林深",
            roleTag = "男主",
            appearancePrompt = "黑发青年",
            wardrobePrompt = "黑色风衣"
        )
    )

    private fun scenes(): List<SceneAsset> = listOf(
        SceneAsset(
            id = "scene_rooftop",
            projectId = "proj_codec",
            name = "暴雨天台",
            environmentPrompt = "高楼天台积水反光",
            lightingStyle = "冷青暴雨霓虹"
        )
    )

    private fun shot(): StoryboardShot = StoryboardShot(
        id = "shot_codec_1",
        episodeId = "ep_codec_1",
        projectId = "proj_codec",
        shotIndex = 1,
        scale = ShotScale.MS,
        characterIds = listOf("char_linshen"),
        sceneId = "scene_rooftop",
        visualPrompt = "林深回头",
        narration = "雨停了",
        dialogue = "谁？",
        emotionMood = "紧张"
    )

    /** 生产导出历史格式：5 列、无 ep/shot 锚点。 */
    private fun legacyFiveColumnExport(): String = """
        # 暗夜证词 — 分镜脚本文档

        ## 项目元信息
        - **项目 ID**：`proj_codec`

        ## 第1章：暴雨对峙
        | 镜号 | 景别 | 画面描述 | 旁白 | 对白 |
        | --- | --- | --- | --- | --- |
        | #1 | 中景 | 林深回头 | 雨停了 | 谁？ |
        | #2 | 特写 | 苏晚咬牙 | - | 你休想 |
    """.trimIndent()

    @Test
    fun productionFiveColumnExportDecodesInsteadOfFailing() {
        val block = StoryboardMarkdownCodec.decode(legacyFiveColumnExport()).single()
        assertNull(block.malformedLine)
        val rows = block.requireCompleteRows()
        assertEquals(2, rows.size)
        assertEquals(1, block.episodeNumber)
        assertEquals(5, rows.first().columnCount)
        assertTrue(rows.all { it.isLegacySixColumn })
        assertEquals(ShotScale.MS.label, rows.first().scaleRaw)
        assertEquals("林深回头", rows.first().visualPrompt)
        assertEquals("雨停了", rows.first().narration)
        assertEquals("谁？", rows.first().dialogue)
        assertEquals("", rows[1].narration)
    }

    @Test
    fun fiveColumnImportKeepsExistingBindingsAndMatchesByIndex() {
        val existing = shot()
        val preview = StoryboardMarkdownCodec.mergeIntoExistingShots(
            projectId = project().id,
            episodeId = episode().id,
            existingShots = listOf(existing),
            markdown = legacyFiveColumnExport().replace("谁？", "站住"),
            characters = characters(),
            scenes = scenes()
        )
        val first = preview.updatedShots.first()
        assertEquals(existing.id, first.id)
        assertEquals(existing.characterIds, first.characterIds)
        assertEquals(existing.sceneId, first.sceneId)
        assertEquals(existing.emotionMood, first.emotionMood)
        assertEquals("站住", first.dialogue)
        assertEquals(1, preview.updatedCount)
        assertEquals(1, preview.addedCount)
        assertEquals(listOf("你休想"), preview.updatedShots[1].dialogue)
    }

    @Test
    fun encodeEmitsAnchorsAndEightColumnsThatRoundTrip() {
        val markdown = StoryboardMarkdownCodec.encodeEpisode(
            project = project(),
            episode = episode(),
            shots = listOf(shot()),
            characters = characters(),
            scenes = scenes()
        )
        assertTrue(markdown.contains("<!-- ep:ep_codec_1 -->"))
        assertTrue(markdown.contains("<!-- shot:shot_codec_1 -->"))
        assertTrue(markdown.contains("| 镜号 | 景别 | 角色 | 场景 | 情绪 | 画面描述 | 旁白 | 对白 |"))
        assertTrue(markdown.contains("## Story Bible 摘要"))
        assertTrue(markdown.contains("顾沉左手有旧伤。"))

        val row = StoryboardMarkdownCodec.decode(markdown).single().requireCompleteRows().single()
        assertEquals("shot_codec_1", row.shotId)
        assertEquals(1, row.shotIndex)
        assertEquals(8, row.columnCount)
        assertEquals(listOf("林深"), row.characterNames)
        assertEquals("暴雨天台", row.sceneName)
        assertEquals("紧张", row.emotionMood)
        assertEquals("林深回头", row.visualPrompt)
        assertEquals("雨停了", row.narration)
        assertEquals("谁？", row.dialogue)
    }

    @Test
    fun encodeRoundTripMergesBackOntoTheSameShotByAnchor() {
        val markdown = StoryboardMarkdownCodec.encodeEpisode(
            project = project(),
            episode = episode(),
            shots = listOf(shot()),
            characters = characters(),
            scenes = scenes()
        )
        val edited = markdown.replace("谁？", "站住")
        val preview = StoryboardMarkdownCodec.mergeIntoExistingShots(
            projectId = project().id,
            episodeId = episode().id,
            existingShots = listOf(shot()),
            markdown = edited,
            characters = characters(),
            scenes = scenes()
        )
        assertEquals(0, preview.addedCount)
        assertEquals(1, preview.updatedCount)
        assertEquals("站住", preview.updatedShots.single().dialogue)
    }

    @Test
    fun truncatedRichTableIsNeverReadAsLegacyCompactTable() {
        val truncatedHeader = """
            ## 第1章：残缺表头
            | 镜号 | 景别 | 角色 | 场景 | 情绪 |
            | --- | --- | --- | --- | --- |
            | #1 | 中景 | 林深 | 暴雨天台 | 紧张 |
        """.trimIndent()
        assertEquals(2, StoryboardMarkdownCodec.decode(truncatedHeader).single().malformedLine)

        val truncatedRow = """
            ## 第1章：残缺行
            | 镜号 | 景别 | 角色 | 场景 | 情绪 | 画面描述 | 旁白 | 对白 |
            | --- | --- | --- | --- | --- | --- | --- | --- |
            | #1 | 中景 | 林深 | 暴雨天台 | 紧张 |
        """.trimIndent()
        val block = StoryboardMarkdownCodec.decode(truncatedRow).single()
        assertEquals(4, block.malformedLine)
        assertTrue(block.rows.isEmpty())
    }

    @Test
    fun headerlessFiveColumnRowStaysMalformedToProtectExistingShots() {
        val headerless = """
            ## 第1章：无表头
            | #1 | 中景 | 林深 | 暴雨天台 | 紧张 |
        """.trimIndent()
        val block = StoryboardMarkdownCodec.decode(headerless).single()
        assertEquals(2, block.malformedLine)
        assertTrue(block.rows.isEmpty())
    }
}
