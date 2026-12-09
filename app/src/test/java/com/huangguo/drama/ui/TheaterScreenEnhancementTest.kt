package com.huangguo.drama.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.huangguo.drama.domain.model.DramaGenre
import com.huangguo.drama.domain.model.TheaterDramaItem
import com.huangguo.drama.domain.model.TheaterEpisodeItem
import com.huangguo.drama.ui.theater.TheaterScreen
import com.huangguo.drama.ui.theater.VerticalPlayerScreen
import com.huangguo.drama.ui.theater.buildPlayableMediaUri
import com.huangguo.drama.ui.theater.resolveLocalVideoFile
import com.huangguo.drama.ui.theme.HuangguoTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w412dp-h915dp")
class TheaterScreenEnhancementTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun theaterScreenShowsUserCreatedBadgeAndReadyTag() {
        val dramas = listOf(
            TheaterDramaItem(
                id = "official_1",
                title = "热播官推短剧",
                subtitle = "官推高燃剧情",
                genre = DramaGenre.GOD_OF_WAR,
                totalEpisodes = 50,
                updatedEpisodes = 10,
                rating = 9.6f,
                hotScoreLabel = "1800万热度",
                modelBadge = "可灵 Kling",
                coverPaletteStart = 0xFF1D4ED8,
                coverPaletteEnd = 0xFF0F172A,
                isUserCreated = false
            ),
            TheaterDramaItem(
                id = "user_1",
                title = "AI自制霸总逆袭",
                subtitle = "工作台导出的竖屏短剧",
                genre = DramaGenre.DOMINEERING_CEO,
                totalEpisodes = 12,
                updatedEpisodes = 2,
                rating = 9.9f,
                hotScoreLabel = "刚刚发布",
                modelBadge = "Seedance 2.0",
                coverPaletteStart = 0xFFFFB800,
                coverPaletteEnd = 0xFFEA580C,
                isUserCreated = true
            )
        )

        composeRule.setContent {
            HuangguoTheme {
                TheaterScreen(
                    dramas = dramas,
                    onPlayDrama = {},
                    onToggleFollow = {},
                    onRemixToWorkbench = {},
                    onGoToWorkbench = {}
                )
            }
        }

        composeRule.onAllNodesWithText("自制AI成片").onFirst().assertIsDisplayed()
        composeRule.onAllNodesWithText("已出片").onFirst().assertIsDisplayed()
        composeRule.onAllNodesWithText("AI自制霸总逆袭").onFirst().assertIsDisplayed()
    }

    @Test
    fun theaterScreenMyWorksFilterShowsSyncHintAndFiltersUserCreatedDramas() {
        val dramas = listOf(
            TheaterDramaItem(
                id = "official_2",
                title = "非自制古装剧",
                subtitle = "普通片库作品",
                genre = DramaGenre.ANCIENT_MYSTERY,
                totalEpisodes = 40,
                updatedEpisodes = 8,
                rating = 9.4f,
                hotScoreLabel = "1200万热度",
                modelBadge = "海螺 Hailuo",
                coverPaletteStart = 0xFF06B6D4,
                coverPaletteEnd = 0xFF1E3A8A,
                isUserCreated = false
            ),
            TheaterDramaItem(
                id = "user_2",
                title = "我的工作台首发短剧",
                subtitle = "自制分镜成片",
                genre = DramaGenre.CYBER_SCI_FI,
                totalEpisodes = 6,
                updatedEpisodes = 1,
                rating = 9.8f,
                hotScoreLabel = "刚刚发布",
                modelBadge = "Seedance 2.0",
                coverPaletteStart = 0xFFFFB800,
                coverPaletteEnd = 0xFFEA580C,
                isUserCreated = true
            )
        )

        composeRule.setContent {
            HuangguoTheme {
                TheaterScreen(
                    dramas = dramas,
                    onPlayDrama = {},
                    onToggleFollow = {},
                    onRemixToWorkbench = {},
                    onGoToWorkbench = {}
                )
            }
        }

        composeRule.onNodeWithText("我的作品").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText("工作台发布的作品将自动同步至此").assertIsDisplayed()
        composeRule.onNodeWithText("我的工作台首发短剧").assertIsDisplayed()
        composeRule.onNodeWithText("非自制古装剧").assertDoesNotExist()
    }

    @Test
    fun verticalPlayerDisplaysModelLabelEpisodeTitleAndMissingLocalFallback() {
        val drama = TheaterDramaItem(
            id = "d_local",
            title = "我的竖屏短剧",
            subtitle = "本地成片容错测试",
            genre = DramaGenre.GOD_OF_WAR,
            totalEpisodes = 10,
            updatedEpisodes = 1,
            rating = 9.8f,
            hotScoreLabel = "刚刚发布",
            modelBadge = "Seedance 2.0",
            coverPaletteStart = 0xFFFFB800,
            coverPaletteEnd = 0xFFEA580C,
            isUserCreated = true
        )
        val episode = TheaterEpisodeItem(
            id = "ep_local_1",
            dramaId = drama.id,
            episodeNumber = 1,
            title = "雨夜觉醒",
            synopsis = "三秒高能反转",
            videoUri = "/nonexistent/path/missing_demo.mp4",
            modelLabel = "Seedance · 9:16"
        )
        var backClicked = false

        composeRule.setContent {
            HuangguoTheme {
                VerticalPlayerScreen(
                    dramas = listOf(drama),
                    allEpisodes = listOf(episode),
                    readyVideoUris = emptySet(),
                    initialDramaId = drama.id,
                    initialEpisodeNumber = 1,
                    showBackButton = true,
                    onBack = { backClicked = true },
                    onToggleFollow = {},
                    onToggleLikeEpisode = {},
                    onSendDanmaku = { _, _ -> },
                    onRecordWatch = { _, _ -> },
                    onRemixToWorkbench = {}
                )
            }
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithText("Seedance · 9:16").assertIsDisplayed()
        composeRule.onNodeWithText("第1集 · 雨夜觉醒", substring = true).assertIsDisplayed()
        composeRule.onNodeWithText("视频暂无法播放").assertIsDisplayed()
        composeRule.onNodeWithText("本地成片文件不存在或已损坏").assertIsDisplayed()
        composeRule.onNodeWithText("重试").assertIsDisplayed()
        composeRule.onNodeWithText("返回").performClick()
        assertTrue(backClicked)
    }

    @Test
    fun buildPlayableMediaUriHandlesLocalPathsAndInvalidUris() {
        val localPath = "/data/user/0/com.huangguo.drama/files/ep1.mp4"
        val resolvedFile = resolveLocalVideoFile(localPath)
        assertNotNull(resolvedFile)
        assertEquals(localPath, resolvedFile?.path)

        val fileUri = buildPlayableMediaUri(localPath)
        assertNotNull(fileUri)
        assertEquals("file", fileUri?.scheme)

        val schemeFileUri = buildPlayableMediaUri("file:///tmp/ep2.mp4")
        assertNotNull(schemeFileUri)
        assertEquals("file", schemeFileUri?.scheme)

        val httpUri = buildPlayableMediaUri("https://cdn.example.com/ep3.mp4")
        assertNotNull(httpUri)
        assertEquals("https", httpUri?.scheme)

        assertNull(buildPlayableMediaUri(""))
        assertNull(buildPlayableMediaUri("   "))
        assertNull(buildPlayableMediaUri("invalid-uri"))
    }
}
