package com.huangguo.drama.ui

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import com.huangguo.drama.agent.AgentModelRegistryState
import com.huangguo.drama.ui.agent.ModelCenterScreen
import com.huangguo.drama.ui.queue.BackgroundTaskStrip
import com.huangguo.drama.ui.queue.QueueTaskItem
import com.huangguo.drama.ui.theme.HuangguoTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w360dp-h740dp")
class PhaseTwoNavigationTest {
    @get:Rule val compose = createComposeRule()

    @Test fun changingProviderClearsTheDraftKeyAndSharesSupportedScriptBinding() {
        val requests = mutableListOf<Triple<String, String, Boolean>>()
        compose.setContent {
            HuangguoTheme {
                ModelCenterScreen(AgentModelRegistryState(), emptySet(), onSetup = { preset, key, share ->
                    requests.add(Triple(preset.id, key, share))
                }, onDirector = {}, onRoles = {}, onWorkbench = {})
            }
        }
        compose.onNodeWithText("DeepSeek").performClick()
        compose.onNodeWithText("DeepSeek API Key").performTextInput("draft-a")
        compose.onNodeWithText("Gemini").performScrollTo().performClick()
        compose.onNodeWithText("3  保存并启用总导演").assertIsNotEnabled()
        compose.onNodeWithText("Gemini API Key").performTextInput("draft-b")
        compose.onNodeWithText("编剧也使用此模型").assertIsOn()
        compose.onNodeWithText("3  保存并启用总导演").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(listOf(Triple("preset_gemini", "draft-b", true)), requests) }
    }

    @Test fun progressSheetPausesTheChosenWorkAndCanOpenTheFullQueue() {
        val tasks = listOf(
            QueueTaskItem("1", "序章", "执行中", 45, true, workName = "first"),
            QueueTaskItem("2", "第二章", "排队等待中", 0, true, workName = "second")
        )
        var paused = ""
        var opened = false
        compose.setContent {
            HuangguoTheme { BackgroundTaskStrip(tasks, onPause = { paused = it }, onQueue = { opened = true }) }
        }
        compose.onNodeWithText("45%").performClick()
        compose.onAllNodes(androidx.compose.ui.test.hasText("暂停并保存断点"))[1]
            .assertIsDisplayed().performSemanticsAction(SemanticsActions.OnClick)
        compose.runOnIdle { assertEquals("second", paused) }
        compose.onNodeWithText("45%").performClick()
        compose.onNodeWithText("全部队列").assertIsDisplayed().performSemanticsAction(SemanticsActions.OnClick)
        compose.runOnIdle { assertEquals(true, opened) }
    }

    @Test fun progressSheetShowsAllTasksWithCancelAndOpenProjectActions() {
        val tasks = listOf(
            QueueTaskItem("1", "序章", "执行中", 45, true, workName = "first", projectId = "proj_1"),
            QueueTaskItem("2", "第二章", "执行中", 20, true, workName = "second", projectId = "proj_2")
        )
        var cancelled = ""
        var openedProject = ""
        compose.setContent {
            HuangguoTheme {
                BackgroundTaskStrip(
                    tasks = tasks,
                    onPause = {},
                    onQueue = {},
                    onCancelTask = { cancelled = it },
                    onOpenProject = { openedProject = it }
                )
            }
        }

        compose.onNodeWithText("共 2 项 ›").assertIsDisplayed().performClick()
        compose.onNodeWithText("后台任务 · 2").assertIsDisplayed()
        compose.onNodeWithText("第二章").assertIsDisplayed()

        compose.onNodeWithTag("background_task_cancel_2").assertIsDisplayed()
            .performSemanticsAction(SemanticsActions.OnClick)
        compose.runOnIdle { assertEquals("second", cancelled) }

        compose.onNodeWithText("45%").performClick()
        compose.onNodeWithTag("background_task_open_project_1").assertIsDisplayed()
            .performSemanticsAction(SemanticsActions.OnClick)
        compose.runOnIdle { assertEquals("proj_1", openedProject) }
    }
}
