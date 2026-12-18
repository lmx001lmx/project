package com.huangguo.drama.ui.queue

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import com.huangguo.drama.domain.model.TaskLogEntry
import com.huangguo.drama.ui.theme.HuangguoTheme
import com.huangguo.drama.work.BatchGenerationWorker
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
                isFailed = true,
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
        composeRule.onNodeWithTag("queue_filter_running").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("queue_filter_paused").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("queue_filter_succeeded").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("queue_filter_failed").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("queue_filter_cancelled").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("queue_filter_all").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("第1集 · 暴雨夜觉醒").assertIsDisplayed()
        composeRule.onNodeWithText("第2集 · 豪门反转").assertIsDisplayed()
        composeRule.onAllNodes(hasScrollToIndexAction())
            .onFirst()
            .performScrollToNode(androidx.compose.ui.test.hasText("第3集 · 古寺对决"))
        composeRule.onNodeWithText("第3集 · 古寺对决").assertIsDisplayed()

        // 切换到「进行中」
        composeRule.onNodeWithTag("queue_filter_running").performScrollTo().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText("第1集 · 暴雨夜觉醒").assertIsDisplayed()
        composeRule.onNodeWithText("第2集 · 豪门反转").assertDoesNotExist()
        composeRule.onNodeWithText("第3集 · 古寺对决").assertDoesNotExist()

        // 切换到「失败」
        composeRule.onNodeWithTag("queue_filter_failed").performScrollTo().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText("第3集 · 古寺对决").assertIsDisplayed()
        composeRule.onNodeWithText("第1集 · 暴雨夜觉醒").assertDoesNotExist()
        composeRule.onNodeWithText("第2集 · 豪门反转").assertDoesNotExist()

        // 切回「全部」
        composeRule.onNodeWithTag("queue_filter_all").performScrollTo().performClick()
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
                isFailed = true,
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
        composeRule.onNodeWithTag("queue_view_failed_logs_btn").assertDoesNotExist()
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

    @Test
    fun historicalFailureLogsOfferLogInspectionInsteadOfFakeRetryAll() {
        var retryCount = 0
        val tasks = listOf(
            QueueTaskItem(
                id = "task_ok_1",
                title = "第1集 · 正常执行",
                stateLabel = "执行中",
                progressPercent = 50,
                isRunning = true
            )
        )
        val logs = listOf(
            TaskLogEntry(
                id = "log_hist_fail",
                timestamp = 1_700_000_010_000L,
                providerName = "可灵AI",
                shotId = "shot_1",
                action = "SUBMIT",
                httpCode = 500,
                success = false,
                message = "历史失败原因A"
            ),
            TaskLogEntry(
                id = "log_hist_ok",
                timestamp = 1_700_000_011_000L,
                providerName = "可灵AI",
                shotId = "shot_2",
                action = "SUBMIT",
                httpCode = 200,
                success = true,
                message = "历史成功记录B"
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
                    onRetryAllFailed = { retryCount++ }
                )
            }
        }

        // 只有历史失败日志、没有 FAILED 任务：不能显示可重跑的假按钮
        composeRule.onNodeWithTag("queue_retry_all_failed_btn").assertDoesNotExist()
        composeRule.onNodeWithTag("queue_view_failed_logs_btn").assertIsDisplayed()
        composeRule.onNodeWithText(
            "当前没有失败的后台任务可重跑：1 条失败记录是历史调用日志，无法直接重放。" +
                "请打开对应项目重新提交，或在下方「失败」日志中查看原因。"
        ).assertIsDisplayed()

        // 点击「查看失败日志」：只筛选日志，不触发任何重跑
        composeRule.onNodeWithTag("queue_view_failed_logs_btn").performClick()
        composeRule.waitForIdle()
        assertEquals(0, retryCount)
        composeRule.onNodeWithText("已筛选失败调用日志（1 条），向下查看原因").assertIsDisplayed()
        composeRule.onAllNodes(hasScrollToIndexAction())
            .onFirst()
            .performScrollToNode(androidx.compose.ui.test.hasText("历史失败原因A"))
        composeRule.onNodeWithText("历史失败原因A").assertIsDisplayed()
        composeRule.onNodeWithText("历史成功记录B").assertDoesNotExist()
    }

    @Test
    fun pausedAndSucceededFiltersMapPausedCheckpointsAndExposeResumeActions() {
        val retried = mutableListOf<String>()
        val resumed = mutableListOf<String>()
        val pausedCheckpoint = BatchCheckpointUiItem(
            workName = "work_paused_2",
            mode = BatchGenerationWorker.MODE_BATCH_COMIC,
            title = "断点任务B",
            projectId = "proj_paused",
            completedCount = 1,
            totalCount = 3,
            progressPercent = 33,
            lastStage = "生成第2章",
            paused = true,
            updatedAtMs = 123L
        )
        val tasks = listOf(
            QueueTaskItem(
                id = "task_paused_1",
                title = "暂停任务A",
                stateLabel = "已完成 · 已暂停",
                progressPercent = 40,
                isRunning = false,
                workName = "work_paused_1",
                isPaused = true
            ),
            QueueTaskItem(
                id = "task_cancel_paused_2",
                title = "取消但可续传任务B",
                stateLabel = "已取消",
                progressPercent = 30,
                isRunning = false,
                workName = "work_paused_2",
                isCancelled = true
            ),
            QueueTaskItem(
                id = "task_done_3",
                title = "已完成任务C",
                stateLabel = "已完成",
                progressPercent = 100,
                isRunning = false
            ),
            QueueTaskItem(
                id = "task_fail_4",
                title = "失败任务D",
                stateLabel = "生成失败 · 超时",
                isFailed = true,
                progressPercent = 10,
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
                    onGoToWorkbench = {},
                    pausedCheckpoints = listOf(pausedCheckpoint),
                    onResumeCheckpoint = { resumed += it.workName },
                    onRetryTask = { retried += it }
                )
            }
        }

        // 「已暂停」筛选包含 checkpoint 映射的暂停任务，而不仅是 WorkInfo CANCELLED
        composeRule.onNodeWithTag("queue_filter_paused").performScrollTo().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("queue_filter_paused").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("已暂停 (2)").assertExists()
        composeRule.onNodeWithText("已完成 (1)").assertExists()
        composeRule.onAllNodes(hasScrollToIndexAction())
            .onFirst()
            .performScrollToNode(hasText("取消但可续传任务B"))
        composeRule.onNodeWithText("取消但可续传任务B").assertIsDisplayed()
        composeRule.onNodeWithText("已完成任务C").assertDoesNotExist()
        composeRule.onNodeWithText("失败任务D").assertDoesNotExist()

        // 可恢复断点可操作：任务卡片「继续执行」与断点卡片「继续执行」分别回调
        composeRule.onAllNodes(hasScrollToIndexAction())
            .onFirst()
            .performScrollToNode(hasTestTag("queue_retry_task_task_paused_1"))
        composeRule.onNodeWithTag("queue_retry_task_task_paused_1").performClick()
        composeRule.waitForIdle()
        assertEquals(listOf("task_paused_1"), retried)

        composeRule.onAllNodes(hasScrollToIndexAction())
            .onFirst()
            .performScrollToNode(hasTestTag("queue_resume_checkpoint_work_paused_2"))
        composeRule.onNodeWithTag("queue_resume_checkpoint_work_paused_2").performClick()
        composeRule.waitForIdle()
        assertEquals(listOf("work_paused_2"), resumed)

        // 「已完成」筛选独立可用
        composeRule.onAllNodes(hasScrollToIndexAction())
            .onFirst()
            .performScrollToNode(hasTestTag("queue_filter_succeeded"))
        composeRule.onNodeWithTag("queue_filter_succeeded").performScrollTo().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("queue_filter_succeeded").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("已完成 (1)").assertExists()
        composeRule.onAllNodes(hasScrollToIndexAction())
            .onFirst()
            .performScrollToNode(hasText("已完成任务C"))
        composeRule.onNodeWithText("已完成任务C").assertIsDisplayed()
        composeRule.onNodeWithText("暂停任务A").assertDoesNotExist()
        composeRule.onNodeWithText("取消但可续传任务B").assertDoesNotExist()
        composeRule.onNodeWithText("失败任务D").assertDoesNotExist()
    }
}
