package com.huangguo.drama.ui.comic

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import com.huangguo.drama.comic.ComicChapter
import com.huangguo.drama.comic.ComicPanel
import com.huangguo.drama.comic.ComicPanelStatus
import com.huangguo.drama.ui.theme.HuangguoTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w412dp-h915dp")
class ComicCreationFlowRegressionTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun creatingComicKeepsSelectionOnRefreshAndBlocksRemovedChapters() {
        val chapters = mutableStateOf(listOf(1, 2))
        var submitted: ComicCreationRequest? = null
        composeRule.setContent {
            HuangguoTheme {
                ComicCreationDialog(
                    projectTitle = "选章刷新",
                    availableChapterNumbers = chapters.value,
                    onDismiss = {},
                    onConfirmRequest = { submitted = it },
                    chapterTextPreviewProvider = { "第${it}章正文" }
                )
            }
        }
        composeRule.onNodeWithText("第 2 章").performSemanticsAction(SemanticsActions.OnClick)
        composeRule.runOnIdle { chapters.value = listOf(1, 2, 3) }
        composeRule.onNodeWithText("已选 2/3 章").assertExists()
        composeRule.onNodeWithText("下一步：漫画样式").performSemanticsAction(SemanticsActions.OnClick)
        composeRule.onNodeWithText("下一步：生成方式与确认").performSemanticsAction(SemanticsActions.OnClick)
        composeRule.runOnIdle { chapters.value = listOf(2, 3) }
        composeRule.onNodeWithText("下一步：漫画样式").assertIsNotEnabled()
        composeRule.onNodeWithText("确认保留其余 1 章").performSemanticsAction(SemanticsActions.OnClick)
        composeRule.onNodeWithText("下一步：漫画样式").performSemanticsAction(SemanticsActions.OnClick)
        composeRule.onNodeWithText("下一步：生成方式与确认").performSemanticsAction(SemanticsActions.OnClick)
        composeRule.onNode(
            SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button) and
                hasText("先生成分镜（不生图）", substring = true)
        ).performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitUntil { submitted != null }
        assertEquals(listOf(2), submitted?.chapterNumbers)
    }

    @Test
    fun storyboardSelectionSurvivesUnrelatedPanelStatusRefresh() {
        val ready = ComicPanel(
            id = "ready",
            panelIndex = 0,
            visualPrompt = "已完成画面",
            status = ComicPanelStatus.READY
        )
        val pending = ComicPanel(
            id = "pending",
            panelIndex = 1,
            visualPrompt = "待绘制画面",
            status = ComicPanelStatus.PENDING
        )
        val chapterState = mutableStateOf(storyboardChapter(listOf(ready, pending)))
        var renderedIds: Set<String>? = null
        composeRule.setContent {
            HuangguoTheme {
                ComicStoryboardDraftSheet(
                    chapter = chapterState.value,
                    estimatedCostPerPanelCny = 0.15,
                    onDismiss = {},
                    onSavePanelDraft = { _, _ -> Result.success(Unit) },
                    onRenderSelectedPanels = { renderedIds = it },
                    onTestRenderSinglePanel = {},
                    onSplitPanel = {},
                    onMergeWithNextPanel = { _, _ -> },
                    onMovePanelUp = {},
                    onMovePanelDown = {}
                )
            }
        }

        composeRule.onNodeWithText("仅选待画/已改").performSemanticsAction(SemanticsActions.OnClick)
        composeRule.runOnIdle {
            chapterState.value = chapterState.value.copy(
                contentVersion = chapterState.value.contentVersion + 1,
                panels = listOf(ready.copy(status = ComicPanelStatus.FAILED), pending)
            )
        }

        composeRule.onNodeWithText("已选 1 格").assertIsDisplayed()
        composeRule.onNodeWithText("为选中的 1 格出图").performSemanticsAction(SemanticsActions.OnClick)
        assertEquals(setOf("pending"), renderedIds)
    }

    @Test
    fun overflowingSeedIsRejectedInsteadOfSubmittedAsRandom() {
        var submitted: ComicCreationRequest? = null
        composeRule.setContent {
            HuangguoTheme {
                ComicCreationDialog(
                    projectTitle = "固定 Seed 测试",
                    availableChapterNumbers = listOf(1),
                    onDismiss = {},
                    onConfirmRequest = { submitted = it },
                    chapterTextPreviewProvider = { "第一章正文" }
                )
            }
        }

        composeRule.onNodeWithText("下一步：漫画样式").performSemanticsAction(SemanticsActions.OnClick)
        composeRule.onNodeWithText("下一步：生成方式与确认").performSemanticsAction(SemanticsActions.OnClick)
        composeRule.onNode(hasText("高级设置") and hasClickAction())
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.onNodeWithText("Seed 数值")
            .performScrollTo()
            .performTextReplacement("9223372036854775808")

        composeRule.onNodeWithText("Seed 超出有效范围，请在高级设置中修改或清空").assertIsDisplayed()
        composeRule.onNode(
            SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button) and hasText("请修正 Seed")
        ).assertIsNotEnabled()
        assertNull(submitted)

        composeRule.onNodeWithText("上一步").performSemanticsAction(SemanticsActions.OnClick)
        composeRule.onNodeWithText("下一步：生成方式与确认").performSemanticsAction(SemanticsActions.OnClick)
        composeRule.onNode(hasText("高级设置") and hasClickAction())
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.onNodeWithText("Seed 数值")
            .performScrollTo()
            .performTextReplacement(Long.MAX_VALUE.toString())
        composeRule.onNode(
            SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button) and
                hasText("先生成分镜（不生图）", substring = true)
        ).performSemanticsAction(SemanticsActions.OnClick)

        composeRule.waitUntil { submitted != null }
        assertEquals(Long.MAX_VALUE, submitted?.seed)
    }

    private fun storyboardChapter(panels: List<ComicPanel>) = ComicChapter(
        id = "chapter",
        projectId = "project",
        chapterNumber = 1,
        title = "分镜校对",
        createdAtMs = 7L,
        contentVersion = 1L,
        panels = panels
    )
}
