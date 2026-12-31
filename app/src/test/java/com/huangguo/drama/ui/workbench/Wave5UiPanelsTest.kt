package com.huangguo.drama.ui.workbench

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.dp
import com.huangguo.drama.ui.theme.HuangguoTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w412dp-h915dp")
class Wave5UiPanelsTest {

    @get:Rule
    val composeRule = createComposeRule()


    @Test
    fun storyboardUndoRedoBarRespectsEnabledStatesAndTriggersCallbacks() {
        var canUndo by mutableStateOf(true)
        var canRedo by mutableStateOf(false)
        var undoCount by mutableIntStateOf(3)
        var redoCount by mutableIntStateOf(0)
        var nextUndoLabel by mutableStateOf("调整第 2 镜景别")
        var undoClicks = 0
        var redoClicks = 0

        composeRule.setContent {
            HuangguoTheme {
                StoryboardUndoRedoBar(
                    canUndo = canUndo,
                    canRedo = canRedo,
                    undoCount = undoCount,
                    redoCount = redoCount,
                    nextUndoLabel = nextUndoLabel,
                    onUndo = {
                        undoClicks++
                        undoCount = (undoCount - 1).coerceAtLeast(0)
                        redoCount += 1
                        canUndo = undoCount > 0
                        canRedo = true
                    },
                    onRedo = {
                        redoClicks++
                        redoCount = (redoCount - 1).coerceAtLeast(0)
                        undoCount += 1
                        canRedo = redoCount > 0
                        canUndo = true
                    }
                )
            }
        }

        // 初始状态：Undo 启用、Redo 禁用，展示可撤销标签
        composeRule.onNodeWithTag(Wave5TestTags.UNDO_REDO_BAR).assertIsDisplayed()
        composeRule.onNodeWithTag(Wave5TestTags.UNDO_BTN).assertIsEnabled()
        composeRule.onNodeWithTag(Wave5TestTags.REDO_BTN).assertIsNotEnabled()
        composeRule.onNodeWithText("可撤销：调整第 2 镜景别").assertIsDisplayed()
        composeRule.onNodeWithText("撤销 (3)").assertIsDisplayed()

        // 点击撤销后，重做变为可用
        composeRule.onNodeWithTag(Wave5TestTags.UNDO_BTN).performClick()
        composeRule.waitForIdle()
        assertEquals(1, undoClicks)
        composeRule.onNodeWithTag(Wave5TestTags.REDO_BTN).assertIsEnabled()
        composeRule.onNodeWithText("撤销 (2)").assertIsDisplayed()
        composeRule.onNodeWithText("重做 (1)").assertIsDisplayed()

        // 点击重做后恢复状态并禁用 Redo
        composeRule.onNodeWithTag(Wave5TestTags.REDO_BTN).performClick()
        composeRule.waitForIdle()
        assertEquals(1, redoClicks)
        composeRule.onNodeWithTag(Wave5TestTags.REDO_BTN).assertIsNotEnabled()
        composeRule.onNodeWithText("撤销 (3)").assertIsDisplayed()
    }

    @Test
    fun promptSafetyAndPacingPanelExpandsCollapsesAndTriggersAllCallbacks() {
        var lintClicks = 0
        var sanitizeClicks = 0
        var analyzeClicks = 0
        var optimizeClicks = 0

        composeRule.setContent {
            HuangguoTheme {
                PromptSafetyAndPacingPanel(
                    riskyShotCount = 3,
                    lintSummary = "发现 3 个超长提示词，可按需手动缩短。",
                    pacingScore = 72,
                    pacingSummary = "中段连续 4 镜均为中景，建议穿插特写与 2 秒快切提升张力。",
                    initiallyExpanded = false,
                    onRunPromptLint = { lintClicks++ },
                    onAutoSanitizePrompts = { sanitizeClicks++ },
                    onAnalyzePacing = { analyzeClicks++ },
                    onAutoOptimizePacing = { optimizeClicks++ }
                )
            }
        }

        // 默认折叠：内容不可见，但头部长度提醒与节奏评分徽标可见
        composeRule.onNodeWithTag(Wave5TestTags.SAFETY_PACING_PANEL).assertIsDisplayed()
        composeRule.onNodeWithTag(Wave5TestTags.SAFETY_PACING_CONTENT).assertDoesNotExist()
        composeRule.onNodeWithTag(Wave5TestTags.SAFETY_RISK_BADGE, useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithTag(Wave5TestTags.PACING_SCORE_BADGE, useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithText("需检查 3", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithText("节奏 72分", useUnmergedTree = true).assertIsDisplayed()

        // 点击头部展开
        composeRule.onNodeWithTag(Wave5TestTags.SAFETY_PACING_HEADER).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(Wave5TestTags.SAFETY_PACING_CONTENT).assertIsDisplayed()
        composeRule.onNodeWithText("发现 3 个超长提示词，可按需手动缩短。").assertIsDisplayed()
        composeRule.onNodeWithText("检查提示词").assertIsDisplayed()
        composeRule.onNodeWithText("调整内容并缩短提示词").assertIsDisplayed()
        composeRule.onNodeWithText("中段连续 4 镜均为中景，建议穿插特写与 2 秒快切提升张力。").assertIsDisplayed()

        // 依次触发四个动作按钮回调
        composeRule.onNodeWithTag(Wave5TestTags.RUN_PROMPT_LINT_BTN).performClick()
        composeRule.onNodeWithTag(Wave5TestTags.AUTO_SANITIZE_PROMPTS_BTN).performClick()
        composeRule.onNodeWithTag(Wave5TestTags.ANALYZE_PACING_BTN).performClick()
        composeRule.onNodeWithTag(Wave5TestTags.AUTO_OPTIMIZE_PACING_BTN).performClick()
        composeRule.waitForIdle()

        assertEquals(1, lintClicks)
        assertEquals(1, sanitizeClicks)
        assertEquals(1, analyzeClicks)
        assertEquals(1, optimizeClicks)

        // 再次点击头部收起
        composeRule.onNodeWithTag(Wave5TestTags.SAFETY_PACING_HEADER).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(Wave5TestTags.SAFETY_PACING_CONTENT).assertDoesNotExist()
    }

}
