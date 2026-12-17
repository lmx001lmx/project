package com.huangguo.drama.domain

import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.StoryboardShot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CharacterRelationAnalyzerTest {

    private fun character(id: String, name: String): CharacterAsset =
        CharacterAsset(
            id = id,
            projectId = "proj_1",
            name = name,
            roleTag = "角色",
            appearancePrompt = "外貌描述",
            wardrobePrompt = "服装描述"
        )

    @Test
    fun comicCastCountsEachNameOncePerPanelAndKeepsUnknownNamesSeparateFromAssetIds() {
        val report = CharacterRelationAnalyzer.analyzeComic(
            listOf(character("id-1", "林渊"), character("id-2", "顾言")),
            listOf(
                ComicPanelCast("a", listOf(" 林渊 ", "林渊", "id-1", "旁白", "")),
                ComicPanelCast("a", listOf("林渊", "id-1")),
                ComicPanelCast("b", listOf("林渊")),
                ComicPanelCast("b", emptyList())
            )
        )
        val lead = report.rankedCharacters.first()
        assertEquals("id-1", lead.characterId)
        assertEquals(3, lead.shotCount)
        assertEquals(2, lead.episodeCount)
        assertEquals("id-1", lead.topPartners.single().partnerName)
        assertEquals(2, lead.topPartners.single().sharedShotCount)
        assertEquals(listOf("顾言"), report.unusedCharacterNames)
        assertTrue(report.summaryText.contains("4 格"))
    }

    private fun episode(id: String, number: Int): Episode =
        Episode(
            id = id,
            projectId = "proj_1",
            episodeNumber = number,
            title = "第${number}集",
            synopsis = "剧情梗概"
        )

    private fun shot(
        id: String,
        episodeId: String,
        shotIndex: Int,
        characterIds: List<String>
    ): StoryboardShot =
        StoryboardShot(
            id = id,
            episodeId = episodeId,
            projectId = "proj_1",
            shotIndex = shotIndex,
            characterIds = characterIds,
            visualPrompt = "画面描述",
            dialogue = "台词"
        )

    @Test
    fun `analyze aggregates multi-episode shots and limits topPartners to top 3 descending`() {
        val characters = listOf(
            character("c1", "林渊"),
            character("c2", "苏晚"),
            character("c3", "顾言"),
            character("c4", "沈墨"),
            character("c5", "陆离")
        )
        val episodes = listOf(
            episode("ep_1", 1),
            episode("ep_2", 2),
            episode("ep_3", 3)
        )
        val shots = listOf(
            // ep_1: c1 & c2 x3 (with duplicate c1 in shot_1 to verify distinct per shot)
            shot("s1", "ep_1", 1, listOf("c1", "c1", "c2")),
            shot("s2", "ep_1", 2, listOf("c1", "c2")),
            shot("s3", "ep_1", 3, listOf("c1", "c2", "c3")),
            // ep_2: c1 & c3 x1, c1 & c4 x2
            shot("s4", "ep_2", 1, listOf("c1", "c3")),
            shot("s5", "ep_2", 2, listOf("c1", "c4")),
            shot("s6", "ep_2", 3, listOf("c1", "c4")),
            // ep_3: c1 & c5 x1, c1 solo x1, c2 & c4 x1
            shot("s7", "ep_3", 1, listOf("c1", "c5")),
            shot("s8", "ep_3", 2, listOf("c1")),
            shot("s9", "ep_3", 3, listOf("c2", "c4"))
        )

        val result = CharacterRelationAnalyzer.analyze(characters, episodes, shots)

        assertEquals(9, result.totalShots)
        assertTrue(result.unusedCharacterIds.isEmpty())
        assertTrue(result.unusedCharacterNames.isEmpty())

        val linYuan = result.rankedCharacters.first { it.characterId == "c1" }
        assertEquals("林渊", linYuan.characterName)
        assertEquals(8, linYuan.shotCount)
        assertEquals(3, linYuan.episodeCount)
        assertEquals(3, linYuan.topPartners.size)
        assertEquals(
            listOf(
                CharacterCoOccurrence("c2", "苏晚", 3),
                CharacterCoOccurrence("c3", "顾言", 2),
                CharacterCoOccurrence("c4", "沈墨", 2)
            ),
            linYuan.topPartners
        )

        val suWan = result.rankedCharacters.first { it.characterId == "c2" }
        assertEquals(4, suWan.shotCount)
        assertEquals(2, suWan.episodeCount)
        assertEquals(3, suWan.topPartners.size)
        assertEquals("c1", suWan.topPartners.first().partnerId)
        assertEquals(3, suWan.topPartners.first().sharedShotCount)
    }

    @Test
    fun `analyze ranks characters descending by shotCount then episodeCount`() {
        val characters = listOf(
            character("c_low", "路人甲"),
            character("c_tie_1ep", "角色A"),
            character("c_tie_2ep", "角色B"),
            character("c_high", "主角")
        )
        val episodes = listOf(episode("ep_1", 1), episode("ep_2", 2))
        val shots = listOf(
            shot("s1", "ep_1", 1, listOf("c_high")),
            shot("s2", "ep_1", 2, listOf("c_high")),
            shot("s3", "ep_2", 3, listOf("c_high")),
            shot("s4", "ep_1", 4, listOf("c_tie_1ep")),
            shot("s5", "ep_1", 5, listOf("c_tie_1ep")),
            shot("s6", "ep_1", 6, listOf("c_tie_2ep")),
            shot("s7", "ep_2", 7, listOf("c_tie_2ep")),
            shot("s8", "ep_1", 8, listOf("c_low"))
        )

        val result = CharacterRelationAnalyzer.analyze(characters, episodes, shots)

        assertEquals(
            listOf("c_high", "c_tie_2ep", "c_tie_1ep", "c_low"),
            result.rankedCharacters.map { it.characterId }
        )
        assertEquals(listOf(3, 2, 2, 1), result.rankedCharacters.map { it.shotCount })
    }

    @Test
    fun `analyze detects unused characters and builds summary alert`() {
        val characters = listOf(
            character("c1", "林渊"),
            character("c2", "苏晚"),
            character("c3", "神秘反派")
        )
        val episodes = listOf(episode("ep_1", 1))
        val shots = listOf(
            shot("s1", "ep_1", 1, listOf("c1", "c2")),
            shot("s2", "ep_1", 2, listOf("c1"))
        )

        val result = CharacterRelationAnalyzer.analyze(characters, episodes, shots)

        assertEquals(listOf("c3"), result.unusedCharacterIds)
        assertEquals(listOf("神秘反派"), result.unusedCharacterNames)
        assertTrue(result.summaryText.contains("共分析 2 镜"))
        assertTrue(result.summaryText.contains("主力角色：林渊(2镜)、苏晚(1镜)"))
        assertTrue(result.summaryText.contains("1 个角色暂未出场"))
    }

    @Test
    fun `analyze handles empty shots boundary gracefully`() {
        val characters = listOf(
            character("c1", "林渊"),
            character("c2", "苏晚")
        )
        val episodes = listOf(episode("ep_1", 1))

        val result = CharacterRelationAnalyzer.analyze(characters, episodes, emptyList())

        assertEquals(0, result.totalShots)
        assertEquals(2, result.rankedCharacters.size)
        assertTrue(result.rankedCharacters.all { it.shotCount == 0 && it.episodeCount == 0 && it.topPartners.isEmpty() })
        assertEquals(listOf("c1", "c2"), result.unusedCharacterIds)
        assertEquals(listOf("林渊", "苏晚"), result.unusedCharacterNames)
        assertEquals("共分析 0 镜 · 2 个角色暂未出场", result.summaryText)

        val emptyAll = CharacterRelationAnalyzer.analyze(emptyList(), emptyList(), emptyList())
        assertEquals(0, emptyAll.totalShots)
        assertTrue(emptyAll.rankedCharacters.isEmpty())
        assertTrue(emptyAll.unusedCharacterIds.isEmpty())
        assertEquals("共分析 0 镜", emptyAll.summaryText)
    }
}
