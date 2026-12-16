package com.huangguo.drama.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import com.huangguo.drama.data.ModelCallStats
import com.huangguo.drama.data.local.ProductionProfilePreset
import com.huangguo.drama.domain.model.DramaGenre
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.LlmModelConfig
import com.huangguo.drama.domain.model.VideoAspectRatio
import com.huangguo.drama.ui.models.ModelHubAndProfileScreen
import com.huangguo.drama.ui.queue.GenerationQueueScreen
import com.huangguo.drama.ui.queue.QueueTaskItem
import com.huangguo.drama.ui.theme.HuangguoTheme
import com.huangguo.drama.ui.workbench.WorkbenchProjectsScreen
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w412dp-h915dp")
class WorkbenchQueueModelHubMegaTest {

    @get:Rule
    val composeRule = createComposeRule()


    @Test
    fun generationQueuePruneCompletedAndCancelAllButtonsTriggerCallbacks() {
        var pruneCount = 0
        var cancelAllCount = 0

        val tasks = listOf(
            QueueTaskItem(
                id = "work-1",
                title = "单章全自动出片 · 第1章",
                stateLabel = "执行中",
                progressPercent = 40,
                isRunning = true
            )
        )

        composeRule.setContent {
            HuangguoTheme {
                GenerationQueueScreen(
                    activeTasks = tasks,
                    taskLogs = emptyList(),
                    projects = emptyList(),
                    onCancelTask = {},
                    onOpenProject = {},
                    onGoToModelHub = {},
                    onGoToWorkbench = {},
                    onPruneCompletedWork = { pruneCount++ },
                    onCancelAllWork = { cancelAllCount++ }
                )
            }
        }

        composeRule.onNodeWithText("清理已完成").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertEquals(1, pruneCount)
        composeRule.onNodeWithText("已清理已完成任务记录").assertDoesNotExist()

        composeRule.onNodeWithText("全部取消").assertIsDisplayed().performClick()
        composeRule.onNodeWithText("确认取消全部后台生成任务？").assertIsDisplayed()
        composeRule.onNodeWithText("保留任务").performClick()
        composeRule.waitForIdle()
        assertEquals(0, cancelAllCount)
        composeRule.onNodeWithText("全部取消").performClick()
        composeRule.onNodeWithText("确认全部取消").performClick()
        composeRule.waitForIdle()
        assertEquals(1, cancelAllCount)
        composeRule.onNodeWithText("已取消全部后台生成任务").assertDoesNotExist()
    }

}
