package com.huangguo.drama.ui.queue

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import com.huangguo.drama.domain.model.TaskLogEntry
import com.huangguo.drama.ui.theme.HuangguoTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w412dp-h915dp")
class GenerationQueueWave4Test {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun queueFilterChipsSwitchBetweenAllRunningAndFailedTasks() {
        val tasks = listOf(
            QueueTaskItem(
                id = "task_run_1",
                title = "第1集 · 暴雨夜觉醒",
                stateLabel = "执行中 · 生成视频",
                progressPercent = 45,
                isRunning = true
            ),
            QueueTaskItem(
                id = "task_done_2",
                title = "第2集 · 豪门反转",
                stateLabel = "已完成",
                progressPercent = 100,
                isRunning = false
            ),
            QueueTaskItem(
                id = "task_fail_3",
                title = "第3集 · 古寺对决",
                stateLabel = "生成失败 · 429限流",
                progressPercent = 20,
                isRunning = false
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
                    onGoToWorkbench = {}
                )
            }
        }

        // 默认「全部」可见 3 项
        composeRule.onNodeWithTag("queue_filter_all").assertIsDisplayed()
        composeRule.onNodeWithTag("queue_filter_running").assertIsDisplayed()
        composeRule.onNodeWithTag("queue_filter_failed").assertIsDisplayed()
        composeRule.onNodeWithText("第1集 · 暴雨夜觉醒").assertIsDisplayed()
        composeRule.onNodeWithText("第2集 · 豪门反转").assertIsDisplayed()
        composeRule.onAllNodes(hasScrollToIndexAction())
            .onFirst()
            .performScrollToNode(androidx.compose.ui.test.hasText("第3集 · 古寺对决"))
        composeRule.onNodeWithText("第3集 · 古寺对决").assertIsDisplayed()

        // 切换到「进行中」
        composeRule.onAllNodes(hasScrollToIndexAction())
            .onFirst()
            .performScrollToNode(hasTestTag("queue_filter_running"))
        composeRule.onNodeWithTag("queue_filter_running").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText("第1集 · 暴雨夜觉醒").assertIsDisplayed()
        composeRule.onNodeWithText("第2集 · 豪门反转").assertDoesNotExist()
        composeRule.onNodeWithText("第3集 · 古寺对决").assertDoesNotExist()

        // 切换到「失败」
        composeRule.onNodeWithTag("queue_filter_failed").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText("第3集 · 古寺对决").assertIsDisplayed()
        composeRule.onNodeWithText("第1集 · 暴雨夜觉醒").assertDoesNotExist()
        composeRule.onNodeWithText("第2集 · 豪门反转").assertDoesNotExist()

        // 切回「全部」
        composeRule.onNodeWithTag("queue_filter_all").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("第1集 · 暴雨夜觉醒").assertIsDisplayed()
        composeRule.onNodeWithText("第2集 · 豪门反转").assertIsDisplayed()
    }

    @Test
    fun retryAllFailedAndExportCostCsvTriggerCallbacksAndShowNotice() {
        var retryCount = 0
        var exportCount = 0
        val expectedCsvPath = "/storage/emulated/0/Download/cost_ledger_20261211.csv"

        val tasks = listOf(
            QueueTaskItem(
                id = "task_fail_a",
                title = "第4集 · 绝境反击",
                stateLabel = "失败 · 超时",
                progressPercent = 10,
                isRunning = false
            )
        )
        val logs = listOf(
            TaskLogEntry(
                id = "log_f1",
                timestamp = 1_700_000_005_000L,
                providerName = "可灵AI",
                shotId = "shot_9",
                action = "SUBMIT",
                httpCode = 500,
                success = false,
                message = "服务端错误"
            )
        )

        composeRule.setContent {
            HuangguoTheme {
                GenerationQueueScreen(
                    activeTasks = tasks,
                    taskLogs = logs,
                    projects = emptyList(),
                    onCancelTask = {},
                    onOpenProject = {},
                    onGoToModelHub = {},
                    onGoToWorkbench = {},
                    onRetryAllFailed = { retryCount++ },
                    onExportCostLedgerCsv = {
                        exportCount++
                        "已导出：$expectedCsvPath"
                    }
                )
            }
        }

        // 点击「重跑全部失败项」
        composeRule.onNodeWithTag("queue_retry_all_failed_btn").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertEquals(1, retryCount)
        composeRule.onNodeWithText("已重新入队全部失败任务").assertDoesNotExist()

        // 点击「导出真实花费 CSV」
        composeRule.onNodeWithTag("queue_export_cost_csv_btn").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertEquals(1, exportCount)
        composeRule.onNodeWithTag("queue_export_cost_csv_notice").assertIsDisplayed()
        composeRule.onNodeWithText("已导出：$expectedCsvPath").assertIsDisplayed()
    }

    @Test
    fun retryAllFailedButtonHiddenWhenNoFailuresAndNoCallback() {
        val tasks = listOf(
            QueueTaskItem(
                id = "task_ok_1",
                title = "第1集 · 正常执行",
                stateLabel = "执行中",
                progressPercent = 50,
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
                    onGoToWorkbench = {}
                )
            }
        }

        composeRule.onNodeWithTag("queue_retry_all_failed_btn").assertDoesNotExist()
        composeRule.onNodeWithTag("queue_export_cost_csv_btn").assertIsDisplayed()
    }
}
