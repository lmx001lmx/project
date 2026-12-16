package com.huangguo.drama.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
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
import com.huangguo.drama.mainTabs
import com.huangguo.drama.buildPlayerRoute
import com.huangguo.drama.buildStudioRoute
import com.huangguo.drama.data.remote.PreflightCheckItem
import com.huangguo.drama.data.remote.PreflightStatus
import com.huangguo.drama.domain.ProductionCostEstimate
import com.huangguo.drama.media.FilmColorGrade
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.DramaGenre
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.SceneAsset
import com.huangguo.drama.domain.model.ShotStatus
import com.huangguo.drama.domain.model.ImageModelConfig
import com.huangguo.drama.domain.model.ImageProviderType
import com.huangguo.drama.domain.model.LlmModelConfig
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.domain.model.TaskLogEntry
import com.huangguo.drama.domain.model.VideoAspectRatio
import com.huangguo.drama.ui.models.ModelHubAndProfileScreen
import com.huangguo.drama.ui.queue.GenerationQueueScreen
import com.huangguo.drama.ui.queue.QueueTaskItem
import com.huangguo.drama.ui.theme.HuangguoTheme
import com.huangguo.drama.ui.workbench.ProjectStudioScreen
import com.huangguo.drama.ui.workbench.VisualTimelineCard
import com.huangguo.drama.ui.workbench.WorkbenchProjectsScreen
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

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
        composeRule.onAllNodes(hasScrollToIndexAction() and SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange))
            .onFirst()
            .performScrollToNode(hasText("逆袭天尊"))
        composeRule.onNodeWithText("逆袭天尊").performScrollTo().performClick()
        assertEquals("proj_q1", openedProjectId)

        // Filter logs to 失败 only
        composeRule.onAllNodes(hasScrollToIndexAction() and SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange))
            .onFirst()
            .performScrollToNode(hasText("失败"))
        composeRule.onNodeWithText("失败").performScrollTo().performClick()
        composeRule.waitForIdle()

        composeRule.onAllNodes(hasScrollToIndexAction() and SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange))
            .onFirst()
            .performScrollToNode(hasText("触发限流，请稍后重试"))
        composeRule.onNodeWithText("触发限流，请稍后重试").assertIsDisplayed()
        composeRule.onNodeWithText("分镜1云端任务提交成功").assertDoesNotExist()
        composeRule.onNodeWithText("分镜2成片下载完成").assertDoesNotExist()
    }


    @Test
    fun mainNavigationIncludesDirectorOnlyWhenAvailable() {
        val tabs = mainTabs(agentEnabled = true)
        assertEquals(listOf("agent_director", "workbench", "queue", "models"), tabs.map { it.route })
        assertEquals(listOf("总导演", "工作台", "队列", "模型"), tabs.map { it.label })
        assertEquals(listOf(TopTab.WORKBENCH, TopTab.QUEUE, TopTab.MODELS), mainTabs(agentEnabled = false))

        assertFalse(tabs.any { it.label.contains("剧场") || it.label.contains("刷剧") })
        assertFalse(tabs.any { it.route == "theater" || it.route == "feed" })

        // Verify route helper functions remain intact for backward compatibility
        assertEquals("studio/p_1", buildStudioRoute("p_1"))
        assertEquals("player/d_1?episode=2", buildPlayerRoute("d_1", 2))
    }






    @Test
    fun visualTimelineRendersPureNarrationAndMixedDialogueInT1TrackAndDetail() {
        val shots = listOf(
            StoryboardShot(
                id = "shot_narr_only",
                episodeId = "ep_tl_1",
                projectId = "proj_tl_1",
                shotIndex = 1,
                visualPrompt = "雪夜雷达峰远景",
                dialogue = "",
                narration = "风雪漫过雷达峰，深空传来微弱脉冲。",
                durationSeconds = 5,
                status = ShotStatus.COMPLETED
            ),
            StoryboardShot(
                id = "shot_narr_and_dlg",
                episodeId = "ep_tl_1",
                projectId = "proj_tl_1",
                shotIndex = 2,
                visualPrompt = "控制室特写",
                dialogue = "不要回答！",
                narration = "他缓缓按下发送键。",
                durationSeconds = 4,
                status = ShotStatus.COMPLETED
            )
        )
        var selectedId by mutableStateOf<String?>("shot_narr_only")

        composeRule.setContent {
            HuangguoTheme {
                VisualTimelineCard(
                    shots = shots,
                    selectedShotId = selectedId,
                    hasBgm = false,
                    onSelectShot = { selectedId = it },
                    onUpdateTrimAndOffset = { _, _, _, _ -> },
                    onMoveShot = { _, _ -> }
                )
            }
        }

        // Pure narration shot renders with [旁白] prefix on T1 track and detail status badge
        composeRule.onNodeWithText("[旁白] 风雪漫过雷达峰，深空传来微弱脉冲。").assertIsDisplayed()
        composeRule.onNodeWithText("纯旁白").assertIsDisplayed()
        composeRule.onNodeWithText("旁白：风雪漫过雷达峰，深空传来微弱脉冲。").assertIsDisplayed()

        // Switch to shot #2 with both narration and dialogue
        composeRule.onNodeWithContentDescription("视频轨分镜#2").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("旁白+对白").assertIsDisplayed()
        composeRule.onNodeWithText("旁白：他缓缓按下发送键。").assertIsDisplayed()
        composeRule.onNodeWithText("对白：不要回答！").assertIsDisplayed()
    }


}
