package com.huangguo.drama.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import com.huangguo.drama.buildPlayerRoute
import com.huangguo.drama.buildStudioRoute
import com.huangguo.drama.domain.model.DramaGenre
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.LlmModelConfig
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.domain.model.TheaterDramaItem
import com.huangguo.drama.domain.model.VideoModelConfig
import com.huangguo.drama.domain.model.VideoProviderType
import com.huangguo.drama.ui.models.ModelHubAndProfileScreen
import com.huangguo.drama.ui.models.isValidHttpUrl
import com.huangguo.drama.ui.theater.TheaterScreen
import com.huangguo.drama.ui.theater.VerticalPlayerScreen
import com.huangguo.drama.ui.theater.isValidPlayableUri
import com.huangguo.drama.ui.theme.HuangguoTheme
import com.huangguo.drama.ui.workbench.ProjectStudioScreen
import com.huangguo.drama.ui.workbench.WorkbenchProjectsScreen
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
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
    fun workbenchEmptyStateRendersCleanly() {
        composeRule.setContent {
            HuangguoTheme {
                WorkbenchProjectsScreen(
                    projects = emptyList(),
                    videoConfigs = listOf(VideoModelConfig(VideoProviderType.LOCAL_DEMO)),
                    activeDefaultProviderId = VideoProviderType.LOCAL_DEMO.id,
                    onOpenProject = {},
                    onCreateProject = { _, _, _, _, _ -> },
                    onDeleteProject = {},
                    onGoToModelHub = {}
                )
            }
        }

        composeRule.onNodeWithText("还没有短剧项目").assertIsDisplayed()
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
                    onTestProvider = { throw IllegalStateException("模拟连接超时") },
                    onSaveLlmConfig = {},
                    onClearLogs = {},
                    onPlayDrama = {}
                )
            }
        }

        composeRule.onNodeWithText("即梦 / 火山方舟 Seedance").assertIsDisplayed()
        composeRule.onNodeWithText("可灵 AI (Kling)").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun modelHubHandlesProviderTestExceptionAndValidatesEditDialog() {
        val configs = listOf(VideoModelConfig(providerType = VideoProviderType.SEEDANCE))
        var savedCount = 0

        composeRule.setContent {
            HuangguoTheme {
                ModelHubAndProfileScreen(
                    videoConfigs = configs,
                    activeDefaultProviderId = VideoProviderType.SEEDANCE.id,
                    llmConfig = LlmModelConfig(),
                    taskLogs = emptyList(),
                    followedDramas = emptyList(),
                    allDramas = emptyList(),
                    watchHistory = emptyList(),
                    onSaveVideoConfig = { savedCount++ },
                    onSetDefaultProvider = {},
                    onTestProvider = { throw IllegalStateException("模拟超时") },
                    onSaveLlmConfig = {},
                    onClearLogs = {},
                    onPlayDrama = {}
                )
            }
        }

        composeRule.onNodeWithText("测试连通").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Seedance 测试异常：模拟超时").assertIsDisplayed()

        composeRule.onNodeWithText("配置 Key / 模型").performClick()
        composeRule.onNodeWithText(VideoProviderType.SEEDANCE.defaultBaseUrl).performTextClearance()
        composeRule.onNodeWithText("API Base URL").performTextInput("invalid-url")
        composeRule.onNodeWithText("保存配置").performClick()
        composeRule.onNodeWithText("API Base URL 必须以 http:// 或 https:// 开头").assertIsDisplayed()
        assertEquals(0, savedCount)
    }

    @Test
    fun verticalPlayerEmptyStateShowsFallbackAndBackButton() {
        var backClicked = false
        composeRule.setContent {
            HuangguoTheme {
                VerticalPlayerScreen(
                    dramas = emptyList(),
                    allEpisodes = emptyList(),
                    readyVideoUris = emptySet(),
                    initialDramaId = "missing_drama",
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

        composeRule.onNodeWithText("暂无可播放剧集，请前往工作台生成短剧！").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("返回").performClick()
        assertTrue(backClicked)
    }

    @Test
    fun projectStudioHandlesEmptyDataAndTabSwitching() {
        val project = DramaProject(
            id = "p_empty",
            title = "空项目测试",
            genre = DramaGenre.CYBER_SCI_FI,
            logline = "测试空分集与空角色兜底"
        )
        composeRule.setContent {
            HuangguoTheme {
                ProjectStudioScreen(
                    project = project,
                    characters = emptyList(),
                    episodes = emptyList(),
                    allShots = emptyList(),
                    videoConfigs = listOf(VideoModelConfig(VideoProviderType.LOCAL_DEMO)),
                    onBack = {},
                    onGenerateScript = { _, _, _ -> throw UnsupportedOperationException() },
                    onSaveCharacter = {},
                    onDeleteCharacter = {},
                    onSaveShot = {},
                    onDeleteShot = {},
                    onGenerateShotVideo = { Result.failure(UnsupportedOperationException()) },
                    onBatchGenerateEpisode = { 0 to 0 },
                    onAssembleEpisode = { _, _, _, _ -> Result.failure(UnsupportedOperationException()) },
                    onPublishToTheater = { Result.failure(UnsupportedOperationException()) },
                    onSpeakDialogue = {},
                    onGoToModelHub = {},
                    onOpenTheater = {}
                )
            }
        }

        composeRule.onNodeWithText("暂无剧集，请先前往「剧本拆解」生成分集与分镜").assertIsDisplayed()
        composeRule.onNodeWithText("角色场景").performClick()
        composeRule.onNodeWithText("暂无角色资产，点击「添加角色」锁定主角外貌与音色").assertIsDisplayed()
        composeRule.onNodeWithText("合成发布").performClick()
        composeRule.onNodeWithText("暂无可合成剧集，请先在「剧本拆解」生成分集并出片").assertIsDisplayed()
    }

    @Test
    fun projectStudioBatchFailureResetsLoadingAndEditDialogSwitchesShotsCleanly() {
        val project = DramaProject(
            id = "p_shots",
            title = "分镜测试项目",
            genre = DramaGenre.GOD_OF_WAR,
            logline = "高能反转"
        )
        val ep = Episode(
            id = "ep_1",
            projectId = project.id,
            episodeNumber = 1,
            title = "第1集 觉醒",
            synopsis = "暴雨夜觉醒"
        )
        val shots = listOf(
            StoryboardShot(
                id = "s1",
                episodeId = ep.id,
                projectId = project.id,
                shotIndex = 1,
                visualPrompt = "分镜一画面描述",
                dialogue = "台词一"
            ),
            StoryboardShot(
                id = "s2",
                episodeId = ep.id,
                projectId = project.id,
                shotIndex = 2,
                visualPrompt = "分镜二画面描述",
                dialogue = "台词二"
            )
        )

        composeRule.setContent {
            HuangguoTheme {
                ProjectStudioScreen(
                    project = project,
                    characters = emptyList(),
                    episodes = listOf(ep),
                    allShots = shots,
                    videoConfigs = listOf(VideoModelConfig(VideoProviderType.LOCAL_DEMO)),
                    onBack = {},
                    onGenerateScript = { _, _, _ -> throw UnsupportedOperationException() },
                    onSaveCharacter = {},
                    onDeleteCharacter = {},
                    onSaveShot = {},
                    onDeleteShot = {},
                    onGenerateShotVideo = { Result.failure(IllegalStateException("单镜模拟失败")) },
                    onBatchGenerateEpisode = { throw IllegalStateException("模拟网络中断") },
                    onAssembleEpisode = { _, _, _, _ -> Result.failure(UnsupportedOperationException()) },
                    onPublishToTheater = { Result.failure(UnsupportedOperationException()) },
                    onSpeakDialogue = {},
                    onGoToModelHub = {},
                    onOpenTheater = {}
                )
            }
        }

        // Batch failure must reset loading state and show error banner
        composeRule.onNodeWithText("一键生成本集 (2镜)").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("批量生成失败：模拟网络中断").assertIsDisplayed()
        composeRule.onNodeWithText("一键生成本集 (2镜)").assertIsDisplayed()

        // Edit dialog opens shot 1 cleanly without stale data
        composeRule.onAllNodesWithText("编辑").onFirst().performClick()
        composeRule.onNodeWithText("编辑镜 #1").assertIsDisplayed()
        composeRule.onNodeWithText("取消").performClick()
    }

    @Test
    fun routeBuildersAndValidatorsHandleEdgeCases() {
        assertEquals("player/drama%2F1%3Fhot%231", buildPlayerRoute("drama/1?hot#1"))
        assertEquals("player/drama%20a?episode=3", buildPlayerRoute("drama a", 3))
        assertEquals("studio/proj%2Fabc%201", buildStudioRoute("proj/abc 1"))

        assertFalse(isValidPlayableUri(""))
        assertFalse(isValidPlayableUri("   "))
        assertFalse(isValidPlayableUri("ftp://example.com/a.mp4"))
        assertTrue(isValidPlayableUri("/data/user/0/demo.mp4"))
        assertTrue(isValidPlayableUri("https://cdn.example.com/ep1.mp4"))
        assertTrue(isValidPlayableUri("content://media/external/video/1"))

        assertFalse(isValidHttpUrl(""))
        assertFalse(isValidHttpUrl("not-a-url"))
        assertFalse(isValidHttpUrl("https://"))
        assertFalse(isValidHttpUrl("https://bad host.com"))
        assertTrue(isValidHttpUrl("https://api.klingai.com"))
        assertTrue(isValidHttpUrl("http://127.0.0.1:8000"))
    }
}
