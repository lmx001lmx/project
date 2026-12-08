package com.huangguo.drama.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.huangguo.drama.domain.model.DramaGenre
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.LlmModelConfig
import com.huangguo.drama.domain.model.TheaterDramaItem
import com.huangguo.drama.domain.model.VideoModelConfig
import com.huangguo.drama.domain.model.VideoProviderType
import com.huangguo.drama.ui.models.ModelHubAndProfileScreen
import com.huangguo.drama.ui.theater.TheaterScreen
import com.huangguo.drama.ui.theme.HuangguoTheme
import com.huangguo.drama.ui.workbench.WorkbenchProjectsScreen
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w412dp-h915dp")
class HuangguoUiSmokeTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun theaterScreenRendersDramasAndFiltersByGenre() {
        val sampleDramas = listOf(
            TheaterDramaItem(
                id = "d1",
                title = "赛博赘婿：零点逆袭",
                subtitle = "雨夜算力觉醒",
                genre = DramaGenre.GOD_OF_WAR,
                totalEpisodes = 60,
                updatedEpisodes = 3,
                rating = 9.8f,
                hotScoreLabel = "3290万热度",
                modelBadge = "Seedance 2.0",
                rankNumber = 1,
                coverPaletteStart = 0xFFFFB800,
                coverPaletteEnd = 0xFFEA580C
            ),
            TheaterDramaItem(
                id = "d2",
                title = "灵气复苏：手搓神兽",
                subtitle = "国风AI漫剧",
                genre = DramaGenre.AI_COMIC,
                totalEpisodes = 48,
                updatedEpisodes = 2,
                rating = 9.7f,
                hotScoreLabel = "2180万热度",
                modelBadge = "海螺 Hailuo",
                rankNumber = 2,
                coverPaletteStart = 0xFF06B6D4,
                coverPaletteEnd = 0xFF1D4ED8
            )
        )

        composeRule.setContent {
            HuangguoTheme {
                TheaterScreen(
                    dramas = sampleDramas,
                    onPlayDrama = {},
                    onToggleFollow = {},
                    onRemixToWorkbench = {},
                    onGoToWorkbench = {}
                )
            }
        }

        composeRule.onNodeWithText("黄果短剧").assertIsDisplayed()
        composeRule.onNodeWithText("热播飙升榜").assertIsDisplayed()
        composeRule.onAllNodesWithText("AI漫剧").onFirst().performClick()
        composeRule.onNodeWithText("灵气复苏：手搓神兽").assertIsDisplayed()
    }

    @Test
    fun workbenchScreenOpensCreateDramaDialog() {
        val projects = listOf(
            DramaProject(
                id = "p1",
                title = "测试项目A",
                genre = DramaGenre.AI_COMIC,
                logline = "简介"
            )
        )
        composeRule.setContent {
            HuangguoTheme {
                WorkbenchProjectsScreen(
                    projects = projects,
                    videoConfigs = listOf(VideoModelConfig(VideoProviderType.LOCAL_DEMO)),
                    activeDefaultProviderId = VideoProviderType.LOCAL_DEMO.id,
                    onOpenProject = {},
                    onCreateProject = { _, _, _, _, _ -> },
                    onDeleteProject = {},
                    onGoToModelHub = {}
                )
            }
        }

        composeRule.onNodeWithText("短剧创作工作台").assertIsDisplayed()
        composeRule.onNodeWithText("新建短剧").performClick()
        composeRule.onNodeWithText("立项新短剧").assertIsDisplayed()
    }

    @Test
    fun modelHubDisplaysThirdPartyProviders() {
        val configs = VideoProviderType.entries.map { VideoModelConfig(providerType = it) }
        composeRule.setContent {
            HuangguoTheme {
                ModelHubAndProfileScreen(
                    videoConfigs = configs,
                    activeDefaultProviderId = VideoProviderType.LOCAL_DEMO.id,
                    llmConfig = LlmModelConfig(),
                    taskLogs = emptyList(),
                    followedDramas = emptyList(),
                    allDramas = emptyList(),
                    watchHistory = emptyList(),
                    onSaveVideoConfig = {},
                    onSetDefaultProvider = {},
                    onTestProvider = { throw IllegalStateException() },
                    onSaveLlmConfig = {},
                    onClearLogs = {},
                    onPlayDrama = {}
                )
            }
        }

        composeRule.onNodeWithText("即梦 / 火山方舟 Seedance").assertIsDisplayed()
        composeRule.onNodeWithText("可灵 AI (Kling)").performScrollTo().assertIsDisplayed()
    }
}
