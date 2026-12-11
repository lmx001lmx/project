package com.huangguo.drama.domain

import com.huangguo.drama.data.ReviewIssueTag
import com.huangguo.drama.data.ShotReviewNote
import com.huangguo.drama.domain.model.CameraMovement
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.ShotScale
import com.huangguo.drama.domain.model.ShotStatus
import com.huangguo.drama.domain.model.StoryboardShot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProjectGlobalSearchEngineTest {

    private fun episode(
        id: String,
        number: Int,
        title: String,
        synopsis: String = ""
    ): Episode = Episode(
        id = id,
        projectId = "proj_1",
        episodeNumber = number,
        title = title,
        synopsis = synopsis
    )

    private fun shot(
        id: String,
        episodeId: String,
        shotIndex: Int,
        dialogue: String = "",
        narration: String = "",
        visualPrompt: String = "",
        scale: ShotScale = ShotScale.MS,
        camera: CameraMovement = CameraMovement.PUSH_IN,
        characterIds: List<String> = emptyList(),
        sceneId: String = "",
        status: ShotStatus = ShotStatus.DRAFT,
        emotionMood: String = "紧张悬念",
        sfxCue: String = "",
        errorMessage: String = ""
    ): StoryboardShot = StoryboardShot(
        id = id,
        episodeId = episodeId,
        projectId = "proj_1",
        shotIndex = shotIndex,
        scale = scale,
        cameraMovement = camera,
        characterIds = characterIds,
        visualPrompt = visualPrompt,
        dialogue = dialogue,
        emotionMood = emotionMood,
        status = status,
        sceneId = sceneId,
        sfxCue = sfxCue,
        errorMessage = errorMessage,
        narration = narration
    )

    @Test
    fun `searchProjectShots matches Chinese dialogue across multiple chapters in episode and shot order`() {
        val episodes = listOf(
            episode("ep_3", 3, "天台对峙"),
            episode("ep_1", 1, "暴雨初遇")
        )
        val shotsByEpisode = mapOf(
            "ep_3" to listOf(
                shot(
                    id = "s_3_5",
                    episodeId = "ep_3",
                    shotIndex = 5,
                    dialogue = "林婉，把那份契约交出来！",
                    visualPrompt = "霓虹天台夜景，冷青雨幕",
                    status = ShotStatus.COMPLETED
                ),
                shot(
                    id = "s_3_2",
                    episodeId = "ep_3",
                    shotIndex = 2,
                    dialogue = "这份契约早已销毁。",
                    visualPrompt = "风吹起黑色大衣衣角",
                    status = ShotStatus.DRAFT
                )
            ),
            "ep_1" to listOf(
                shot(
                    id = "s_1_1",
                    episodeId = "ep_1",
                    shotIndex = 1,
                    dialogue = "三年前签下的契约，今天该兑现了。",
                    visualPrompt = "暴雨街口霓虹倒影",
                    status = ShotStatus.COMPLETED
                )
            )
        )

        val hits = ProjectGlobalSearchEngine.searchProjectShots(
            episodes = episodes,
            shotsByEpisodeId = shotsByEpisode,
            query = "契约"
        )

        assertEquals(3, hits.size)
        assertEquals(listOf("s_1_1", "s_3_2", "s_3_5"), hits.map { it.shotId })
        assertEquals(1, hits[0].episodeNumber)
        assertEquals("暴雨初遇", hits[0].episodeTitle)
        assertEquals("台词", hits[0].matchedFieldLabel)
        assertEquals(ShotStatus.COMPLETED.label, hits[0].statusLabel)
        assertEquals("EP03 · 镜05", ProjectGlobalSearchEngine.formatEpisodeShotBadge(hits[2].episodeNumber, hits[2].shotNumber))
    }

    @Test
    fun `searchProjectShots supports case-insensitive English and multi-token cross-field queries`() {
        val ep = episode("ep_1", 1, "Cyber Alley")
        val targetShot = shot(
            id = "s_en",
            episodeId = "ep_1",
            shotIndex = 4,
            dialogue = "Hold the line!",
            visualPrompt = "Neon RAIN reflections on wet asphalt, cinematic 35mm lens",
            camera = CameraMovement.ORBIT,
            characterIds = listOf("char_neo"),
            sceneId = "scene_alley"
        )
        val unrelatedShot = shot(
            id = "s_other",
            episodeId = "ep_1",
            shotIndex = 5,
            dialogue = "Good morning",
            visualPrompt = "Sunny garden with flowers",
            camera = CameraMovement.FIXED
        )

        // Case-insensitive English substring in visual prompt + camera promptHint
        val singleFieldHits = ProjectGlobalSearchEngine.searchProjectShots(
            episodes = listOf(ep),
            shotsByEpisodeId = mapOf("ep_1" to listOf(targetShot, unrelatedShot)),
            query = "neon RAIN 35MM"
        )
        assertEquals(1, singleFieldHits.size)
        assertEquals("s_en", singleFieldHits.first().shotId)
        assertEquals("画面提示词", singleFieldHits.first().matchedFieldLabel)

        // Multi-token query spanning character name and visual prompt
        val crossFieldHits = ProjectGlobalSearchEngine.searchProjectShots(
            episodes = listOf(ep),
            shotsByEpisodeId = mapOf("ep_1" to listOf(targetShot, unrelatedShot)),
            query = "neo orbital",
            characterNamesById = mapOf("char_neo" to "Neo Vance")
        )
        assertEquals(1, crossFieldHits.size)
        assertEquals("s_en", crossFieldHits.first().shotId)
        assertTrue(crossFieldHits.first().matchedFieldLabel.contains("角色/场景"))
    }

    @Test
    fun `scope filters restrict matching to DIALOGUE, VISUAL_PROMPT, and CHARACTER_OR_SCENE`() {
        val ep = episode("ep_2", 2, "暗流涌动")
        val shots = listOf(
            shot(
                id = "s_dialogue",
                episodeId = "ep_2",
                shotIndex = 1,
                dialogue = "红伞就在走廊尽头。",
                visualPrompt = "昏暗长廊静景"
            ),
            shot(
                id = "s_visual",
                episodeId = "ep_2",
                shotIndex = 2,
                dialogue = "快走！",
                visualPrompt = "少女撑着红伞缓步穿过石桥"
            ),
            shot(
                id = "s_char_scene",
                episodeId = "ep_2",
                shotIndex = 3,
                dialogue = "别回头。",
                visualPrompt = "夜间古巷特写",
                characterIds = listOf("c_1"),
                sceneId = "sc_red_umbrella"
            )
        )
        val map = mapOf("ep_2" to shots)
        val sceneNames = mapOf("sc_red_umbrella" to "红伞旧巷")

        val dialogueHits = ProjectGlobalSearchEngine.searchProjectShots(
            episodes = listOf(ep),
            shotsByEpisodeId = map,
            query = "红伞",
            filter = SearchScopeFilter.DIALOGUE,
            sceneNamesById = sceneNames
        )
        assertEquals(listOf("s_dialogue"), dialogueHits.map { it.shotId })

        val visualHits = ProjectGlobalSearchEngine.searchProjectShots(
            episodes = listOf(ep),
            shotsByEpisodeId = map,
            query = "红伞",
            filter = SearchScopeFilter.VISUAL_PROMPT,
            sceneNamesById = sceneNames
        )
        assertEquals(listOf("s_visual"), visualHits.map { it.shotId })

        val charSceneHits = ProjectGlobalSearchEngine.searchProjectShots(
            episodes = listOf(ep),
            shotsByEpisodeId = map,
            query = "红伞",
            filter = SearchScopeFilter.CHARACTER_OR_SCENE,
            sceneNamesById = sceneNames
        )
        assertEquals(listOf("s_char_scene"), charSceneHits.map { it.shotId })
        assertEquals("角色/场景", charSceneHits.first().matchedFieldLabel)
    }

    @Test
    fun `status and review note filters work with both empty and non-empty queries`() {
        val ep = episode("ep_4", 4, "决战前夜")
        val sDraft = shot(
            id = "s_draft",
            episodeId = "ep_4",
            shotIndex = 1,
            dialogue = "准备行动",
            status = ShotStatus.DRAFT
        )
        val sPolling = shot(
            id = "s_polling",
            episodeId = "ep_4",
            shotIndex = 2,
            dialogue = "正在潜入",
            status = ShotStatus.POLLING
        )
        val sFailed = shot(
            id = "s_failed",
            episodeId = "ep_4",
            shotIndex = 3,
            dialogue = "突破防线",
            status = ShotStatus.FAILED,
            errorMessage = "HTTP 429 rate limit exceeded"
        )
        val sCompletedWithNote = shot(
            id = "s_done",
            episodeId = "ep_4",
            shotIndex = 4,
            dialogue = "任务完成",
            status = ShotStatus.COMPLETED
        )

        val shotsMap = mapOf("ep_4" to listOf(sDraft, sPolling, sFailed, sCompletedWithNote))
        val notesMap = ProjectGlobalSearchEngine.buildReviewNotesMap(
            listOf(
                ShotReviewNote(
                    id = "n_1",
                    shotId = "s_done",
                    episodeId = "ep_4",
                    projectId = "proj_1",
                    tagId = ReviewIssueTag.LIP_SYNC.id,
                    comment = "最后两秒口型略微延迟，需要重跑对口型"
                )
            )
        )

        // PENDING with empty query returns DRAFT & POLLING (excludes COMPLETED & FAILED)
        val pendingHits = ProjectGlobalSearchEngine.searchProjectShots(
            episodes = listOf(ep),
            shotsByEpisodeId = shotsMap,
            reviewNotesByShotId = notesMap,
            query = "",
            filter = SearchScopeFilter.PENDING
        )
        assertEquals(listOf("s_draft", "s_polling"), pendingHits.map { it.shotId })

        // FAILED with empty query and with errorMessage query
        val failedAll = ProjectGlobalSearchEngine.searchProjectShots(
            episodes = listOf(ep),
            shotsByEpisodeId = shotsMap,
            reviewNotesByShotId = notesMap,
            query = "",
            filter = SearchScopeFilter.FAILED
        )
        assertEquals(listOf("s_failed"), failedAll.map { it.shotId })
        assertTrue(failedAll.first().snippet.contains("429"))

        val failedSearch = ProjectGlobalSearchEngine.searchProjectShots(
            episodes = listOf(ep),
            shotsByEpisodeId = shotsMap,
            reviewNotesByShotId = notesMap,
            query = "rate limit",
            filter = SearchScopeFilter.FAILED
        )
        assertEquals(listOf("s_failed"), failedSearch.map { it.shotId })
        assertEquals("失败原因", failedSearch.first().matchedFieldLabel)

        // HAS_REVIEW_NOTE with empty query and keyword query
        val reviewBrowse = ProjectGlobalSearchEngine.searchProjectShots(
            episodes = listOf(ep),
            shotsByEpisodeId = shotsMap,
            reviewNotesByShotId = notesMap,
            query = "   ",
            filter = SearchScopeFilter.HAS_REVIEW_NOTE
        )
        assertEquals(listOf("s_done"), reviewBrowse.map { it.shotId })
        assertTrue(reviewBrowse.first().hasReviewNote)
        assertEquals("审片批注", reviewBrowse.first().matchedFieldLabel)

        val reviewQuery = ProjectGlobalSearchEngine.searchProjectShots(
            episodes = listOf(ep),
            shotsByEpisodeId = shotsMap,
            reviewNotesByShotId = notesMap,
            query = "口型 延迟",
            filter = SearchScopeFilter.HAS_REVIEW_NOTE
        )
        assertEquals(listOf("s_done"), reviewQuery.map { it.shotId })
        assertTrue(reviewQuery.first().snippet.contains("口型"))
    }

    @Test
    fun `empty query returns empty list for ALL and text scopes`() {
        val ep = episode("ep_1", 1, "第一章")
        val shotsMap = mapOf(
            "ep_1" to listOf(
                shot("s_1", "ep_1", 1, dialogue = "台词", visualPrompt = "画面")
            )
        )

        assertTrue(
            ProjectGlobalSearchEngine.searchProjectShots(
                episodes = listOf(ep),
                shotsByEpisodeId = shotsMap,
                query = "",
                filter = SearchScopeFilter.ALL
            ).isEmpty()
        )
        assertTrue(
            ProjectGlobalSearchEngine.searchProjectShots(
                episodes = listOf(ep),
                shotsByEpisodeId = shotsMap,
                query = "   \t\n ",
                filter = SearchScopeFilter.DIALOGUE
            ).isEmpty()
        )
        assertTrue(
            ProjectGlobalSearchEngine.searchProjectShots(
                episodes = listOf(ep),
                shotsByEpisodeId = shotsMap,
                query = "",
                filter = SearchScopeFilter.VISUAL_PROMPT
            ).isEmpty()
        )
    }

    @Test
    fun `searchProjectShots respects maxResults cap and produces bounded snippets`() {
        val ep = episode("ep_1", 1, "长文本测试")
        val longPromptPrefix = "远景冷色调雨夜摩天大楼玻璃幕墙反光，".repeat(6)
        val longPromptSuffix = "镜头缓慢推进特写并伴随低频雷声渐强。".repeat(6)
        val shots = (1..25).map { idx ->
            shot(
                id = "s_$idx",
                episodeId = "ep_1",
                shotIndex = idx,
                visualPrompt = "${longPromptPrefix}关键线索玉佩特写${longPromptSuffix}"
            )
        }

        val cappedHits = ProjectGlobalSearchEngine.searchProjectShots(
            episodes = listOf(ep),
            shotsByEpisodeId = mapOf("ep_1" to shots),
            query = "玉佩",
            maxResults = 7
        )

        assertEquals(7, cappedHits.size)
        assertEquals((1..7).toList(), cappedHits.map { it.shotNumber })

        val snippet = cappedHits.first().snippet
        assertTrue("Snippet should contain matched token", snippet.contains("玉佩"))
        assertTrue("Snippet should be bounded in length", snippet.length <= 100)
        assertTrue("Snippet should include ellipsis for truncated long text", snippet.startsWith("…") && snippet.endsWith("…"))

        // Zero or negative maxResults returns empty list cleanly
        assertFalse(
            ProjectGlobalSearchEngine.searchProjectShots(
                episodes = listOf(ep),
                shotsByEpisodeId = mapOf("ep_1" to shots),
                query = "玉佩",
                maxResults = 0
            ).isNotEmpty()
        )
    }
}
