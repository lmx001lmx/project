package com.huangguo.drama.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.filterToOne
import com.huangguo.drama.TopTab
import com.huangguo.drama.buildPlayerRoute
import com.huangguo.drama.buildStudioRoute
import com.huangguo.drama.domain.model.DramaGenre
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.ImageModelConfig
import com.huangguo.drama.domain.model.ImageProviderType
import com.huangguo.drama.domain.model.LlmModelConfig
import com.huangguo.drama.domain.model.TaskLogEntry
import com.huangguo.drama.domain.model.VideoModelConfig
import com.huangguo.drama.domain.model.VideoProviderType
import com.huangguo.drama.ui.models.ModelHubAndProfileScreen
import com.huangguo.drama.ui.queue.GenerationQueueScreen
import com.huangguo.drama.ui.queue.QueueTaskItem
import com.huangguo.drama.ui.theme.HuangguoTheme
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
class WorkbenchPureModeAndQueueTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun generationQueueScreenShowsKpisFiltersFailedLogsAndTriggersCallbacks() {
        val activeTasks = listOf(
            QueueTaskItem(
                id = "work-run-1",
                title = "全自动出片 · 第1集 暴雨夜觉醒",
                stateLabel = "执行中 · 生成视频",
                progressPercent = 64,
                isRunning = true
            ),
            QueueTaskItem(
                id = "work-done-2",
                title = "批量分镜生成 · 第2集 豪门反转",
                stateLabel = "已完成",
                progressPercent = 100,
                isRunning = false
            )
        )
        val logs = listOf(
            TaskLogEntry(
                id = "log_ok_1",
                timestamp = 1_700_000_001_000L,
                providerName = "Seedance",
                shotId = "shot_1",
                action = "SUBMIT",
                httpCode = 200,
                success = true,
                message = "分镜1云端任务提交成功"
            ),
            TaskLogEntry(
                id = "log_ok_2",
                timestamp = 1_700_000_002_000L,
                providerName = "可灵AI",
                shotId = "shot_2",
                action = "DOWNLOAD",
                httpCode = 200,
                success = true,
                message = "分镜2成片下载完成"
            ),
            TaskLogEntry(
                id = "log_fail_1",
                timestamp = 1_700_000_003_000L,
                providerName = "海螺AI",
                shotId = "shot_3",
                action = "POLL",
                httpCode = 429,
                success = false,
                message = "触发限流，请稍后重试",
                rawSnippet = "rate_limit_exceeded"
            )
        )
        val projects = listOf(
            DramaProject(
                id = "proj_q1",
                title = "逆袭天尊",
                genre = DramaGenre.GOD_OF_WAR,
                logline = "暴雨夜觉醒"
            )
        )

        var cancelledTaskId: String? = null
        var openedProjectId: String? = null
        var modelHubClicked = false
        var workbenchClicked = false

        composeRule.setContent {
            HuangguoTheme {
                GenerationQueueScreen(
                    activeTasks = activeTasks,
                    taskLogs = logs,
                    projects = projects,
                    onCancelTask = { cancelledTaskId = it },
                    onOpenProject = { openedProjectId = it },
                    onGoToModelHub = { modelHubClicked = true },
                    onGoToWorkbench = { workbenchClicked = true }
                )
            }
        }

        // Verify KPI cards (进行中=1, 成功调用=2, 失败调用=1)
        composeRule.onNodeWithText("全局生成队列").assertIsDisplayed()
        composeRule.onNodeWithText("进行中").assertIsDisplayed()
        composeRule.onNodeWithText("成功调用").assertIsDisplayed()
        composeRule.onNodeWithText("失败调用").assertIsDisplayed()
        composeRule.onNodeWithText("2").assertIsDisplayed()

        // Verify cancel callback on running task
        composeRule.onNodeWithText("全自动出片 · 第1集 暴雨夜觉醒").assertIsDisplayed()
        composeRule.onNodeWithText("取消").performClick()
        assertEquals("work-run-1", cancelledTaskId)

        // Verify quick navigation buttons
        composeRule.onNodeWithText("前往模型体检").performClick()
        assertTrue(modelHubClicked)
        composeRule.onNodeWithText("返回工作台").performClick()
        assertTrue(workbenchClicked)

        // Verify quick project shortcut
        composeRule.onAllNodes(hasScrollToIndexAction())
            .onFirst()
            .performScrollToNode(hasText("逆袭天尊"))
        composeRule.onNodeWithText("逆袭天尊").performScrollTo().performClick()
        assertEquals("proj_q1", openedProjectId)

        // Filter logs to 失败 only
        composeRule.onAllNodes(hasScrollToIndexAction())
            .onFirst()
            .performScrollToNode(hasText("失败"))
        composeRule.onNodeWithText("失败").performScrollTo().performClick()
        composeRule.waitForIdle()

        composeRule.onAllNodes(hasScrollToIndexAction())
            .onFirst()
            .performScrollToNode(hasText("触发限流，请稍后重试"))
        composeRule.onNodeWithText("触发限流，请稍后重试").assertIsDisplayed()
        composeRule.onNodeWithText("分镜1云端任务提交成功").assertDoesNotExist()
        composeRule.onNodeWithText("分镜2成片下载完成").assertDoesNotExist()
    }

    @Test
    fun workbenchProjectsScreenDisplaysPureWorkbenchTitleAndImportBackupButton() {
        val projects = listOf(
            DramaProject(
                id = "p_wb_1",
                title = "黑莲花重生",
                genre = DramaGenre.DOMINEERING_CEO,
                logline = "豪门千金绝地反击"
            ),
            DramaProject(
                id = "p_wb_2",
                title = "仙尊归来",
                genre = DramaGenre.AI_COMIC,
                logline = "一剑开天门"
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
                    onGoToModelHub = {},
                    onImportProjectBackup = { Result.success(projects.first()) }
                )
            }
        }

        composeRule.onNodeWithText("AI 短剧创作工作台").assertIsDisplayed()
        composeRule.onNodeWithText("短剧创作工作台").assertIsDisplayed()
        composeRule.onNodeWithText("项目总数 2").assertIsDisplayed()
        composeRule.onNodeWithText("导入备份").assertIsDisplayed()
    }

    @Test
    fun topTabArchitectureIsPureWorkbenchThreeTabsWithoutTheaterOrFeed() {
        val tabs = TopTab.entries
        assertEquals(3, tabs.size)
        assertEquals(listOf("workbench", "queue", "models"), tabs.map { it.route })
        assertEquals(listOf("工作台", "生成队列", "模型引擎"), tabs.map { it.label })

        assertFalse(tabs.any { it.label.contains("剧场") || it.label.contains("刷剧") })
        assertFalse(tabs.any { it.route == "theater" || it.route == "feed" })

        // Verify route helper functions remain intact for backward compatibility
        assertEquals("studio/p_1", buildStudioRoute("p_1"))
        assertEquals("player/d_1?episode=2", buildPlayerRoute("d_1", 2))
    }

    @Test
    fun modelHubDisplaysAiModelEngineTitleAndOmitsLegacyTheaterTabWhenEmpty() {
        composeRule.setContent {
            HuangguoTheme {
                ModelHubAndProfileScreen(
                    videoConfigs = listOf(VideoModelConfig(VideoProviderType.LOCAL_DEMO)),
                    activeDefaultProviderId = VideoProviderType.LOCAL_DEMO.id,
                    llmConfig = LlmModelConfig(),
                    taskLogs = emptyList(),
                    followedDramas = emptyList(),
                    allDramas = emptyList(),
                    watchHistory = emptyList(),
                    onSaveVideoConfig = {},
                    onSetDefaultProvider = {},
                    onTestProvider = { throw UnsupportedOperationException() },
                    onSaveLlmConfig = {},
                    onClearLogs = {},
                    onPlayDrama = {}
                )
            }
        }

        composeRule.onNodeWithText("AI 模型引擎中心").assertIsDisplayed()
        composeRule.onNodeWithText("追剧与历史").assertDoesNotExist()
        composeRule.onNodeWithText("历史播放归档", substring = true).assertDoesNotExist()
    }

    @Test
    fun modelHubHasDedicatedImageAndHostTabAndSavesImageSize() {
        var savedImageConfig: ImageModelConfig? = null

        composeRule.setContent {
            HuangguoTheme {
                ModelHubAndProfileScreen(
                    videoConfigs = listOf(VideoModelConfig(VideoProviderType.LOCAL_DEMO)),
                    activeDefaultProviderId = VideoProviderType.LOCAL_DEMO.id,
                    llmConfig = LlmModelConfig(),
                    taskLogs = emptyList(),
                    followedDramas = emptyList(),
                    allDramas = emptyList(),
                    watchHistory = emptyList(),
                    onSaveVideoConfig = {},
                    onSetDefaultProvider = {},
                    onTestProvider = { throw UnsupportedOperationException() },
                    onSaveLlmConfig = {},
                    onClearLogs = {},
                    onPlayDrama = {},
                    imageConfig = ImageModelConfig(providerType = ImageProviderType.LOCAL_KEYFRAME),
                    onSaveImageConfig = { savedImageConfig = it }
                )
            }
        }

        // Top 6-engine readiness overview pill jumps straight to image generation tab
        composeRule.onNodeWithText("生图").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("生图 & 图床").assertIsDisplayed()
        composeRule.waitForIdle()

        composeRule.onNodeWithText("分镜文生图关键帧模型 (T2I → I2V)").assertIsDisplayed()
        composeRule.onNodeWithText("Seedream/Flux (OpenAI兼容)").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText("1024x1792").performScrollTo().performClick()
        composeRule.onNodeWithText("保存文生图配置").performScrollTo().performClick()
        composeRule.waitForIdle()

        assertEquals(ImageProviderType.OPENAI_COMPAT, savedImageConfig?.providerType)
        assertEquals("1024x1792", savedImageConfig?.size)
        composeRule.onNodeWithText("文生图关键帧配置已保存").assertIsDisplayed()
    }
}
