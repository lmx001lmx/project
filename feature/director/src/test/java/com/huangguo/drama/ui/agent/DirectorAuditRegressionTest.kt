package com.huangguo.drama.ui.agent

import android.app.Application
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.huangguo.drama.agent.AgentApprovalPolicy
import com.huangguo.drama.agent.AgentApprovalRequest
import com.huangguo.drama.agent.AgentModelRegistryState
import com.huangguo.drama.agent.AgentToolInvocation
import com.huangguo.drama.agent.ApprovalKind
import com.huangguo.drama.agent.ToolCallStatus
import com.huangguo.drama.domain.model.DramaGenre
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.ui.theme.HuangguoTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, qualifiers = "w412dp-h915dp")
class DirectorAuditRegressionTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun budgetLimitApprovalSupportsContinueCancelAndSubmitLock() {
        val events = mutableListOf<Triple<String, Boolean, String>>()
        val approval = AgentApprovalRequest(
            id = "apr-budget-1",
            kind = ApprovalKind.BUDGET_LIMIT,
            title = "旧费用确认",
            description = "测试旧会话费用确认"
        )

        composeRule.setContent {
            HuangguoTheme {
                AgentApprovalCard(
                    approval = approval,
                    isSubmittingApproval = false,
                    onRespondApproval = { id, approved, feedback ->
                        events += Triple(id, approved, feedback)
                    }
                )
            }
        }

        composeRule.onNodeWithText("继续执行").performClick()
        composeRule.onNodeWithText("取消本次任务").performClick()

        assertEquals(2, events.size)
        assertEquals(Triple("apr-budget-1", true, ""), events[0])
        assertEquals(Triple("apr-budget-1", false, "取消旧费用确认"), events[1])
    }

    @Test
    fun budgetLimitApprovalDisablesActionsWhileSubmitting() {
        val approval = AgentApprovalRequest(
            id = "apr-budget-lock",
            kind = ApprovalKind.BUDGET_LIMIT,
            title = "旧费用确认",
            description = "提交锁测试"
        )

        composeRule.setContent {
            HuangguoTheme {
                AgentApprovalCard(
                    approval = approval,
                    isSubmittingApproval = true,
                    onRespondApproval = { _, _, _ -> }
                )
            }
        }

        composeRule.onNodeWithText("正在提交…").assertIsNotEnabled()
        composeRule.onNodeWithText("取消本次任务").assertIsNotEnabled()
    }

    @Test
    fun comicMutationApprovalShowsDetailsAndDefaultCancelFeedback() {
        val events = mutableListOf<Triple<String, Boolean, String>>()
        val approval = AgentApprovalRequest(
            id = "apr-comic-1",
            kind = ApprovalKind.COMIC_MUTATION,
            title = "覆盖第 1 话",
            description = "即将覆盖已有分格",
            estimatedCostCny = 1.5,
            toolInvocationId = "tool-99",
            metadataJson = """{"chapter":"第 1 话","ignore":"*"}"""
        )

        composeRule.setContent {
            HuangguoTheme {
                AgentApprovalCard(
                    approval = approval,
                    isSubmittingApproval = false,
                    onRespondApproval = { id, approved, feedback ->
                        events += Triple(id, approved, feedback)
                    }
                )
            }
        }

        composeRule.onNodeWithText("chapter").assertIsDisplayed()
        composeRule.onNodeWithText("第 1 话").assertIsDisplayed()
        composeRule.onNodeWithText("¥1.50").assertIsDisplayed()
        composeRule.onNodeWithText("tool-99").assertIsDisplayed()
        composeRule.onNodeWithText("取消，保留原稿").performClick()

        assertEquals(listOf(Triple("apr-comic-1", false, "取消，保留原稿")), events)
    }

    @Test
    fun buildPipelineStagesReportsPartialExportAndRecognizesPreflightTools() {
        val episodes = listOf(
            Episode(id = "ep1", projectId = "p1", episodeNumber = 1, title = "第一章", synopsis = "第一章梗概", exportedComicPath = "/tmp/1.cbz"),
            Episode(id = "ep2", projectId = "p1", episodeNumber = 2, title = "第二章", synopsis = "第二章梗概", exportedComicPath = "")
        )
        val invocations = listOf(
            AgentToolInvocation(
                id = "inv-1",
                toolName = "preflight_check_production",
                displayTitle = "发布前预检",
                status = ToolCallStatus.SUCCEEDED
            )
        )

        val stages = buildPipelineStages(
            invocations = invocations,
            episodes = episodes,
            characters = emptyList(),
            scenes = emptyList(),
            isSessionRunning = false
        )

        val exportStage = stages.last()
        assertEquals(PipelineStageStatus.DONE, stages.first { it.stepIndex == 3 }.status)
        assertEquals("1/2 章已导出", exportStage.detail)
        assertTrue(exportStage.status != PipelineStageStatus.DONE)
    }

    @Test
    fun approvalQuickSelectDialogPreservesStoryboardPauseSetting() {
        var selected: AgentApprovalPolicy? = null
        val current = AgentApprovalPolicy(
            pauseAfterCharacterPortraits = false,
            pauseAfterChapterStoryboard = true
        )

        composeRule.setContent {
            HuangguoTheme {
                ApprovalQuickSelectDialog(
                    currentPolicy = current,
                    onDismiss = {},
                    onSelect = { selected = it }
                )
            }
        }

        composeRule.onNodeWithText("定妆照手动确认").performClick()
        assertEquals(true, selected?.pauseAfterCharacterPortraits)
        assertEquals(true, selected?.pauseAfterChapterStoryboard)
    }

    @Test
    fun settingsHubDisplaysFourStateApprovalSummaryAndStoryboardToggle() {
        var updatedPolicy: AgentApprovalPolicy? = null
        val policy = AgentApprovalPolicy(
            pauseAfterCharacterPortraits = true,
            pauseAfterChapterStoryboard = true
        )

        composeRule.setContent {
            HuangguoTheme {
                AgentSettingsHubScreen(
                    registryState = AgentModelRegistryState(),
                    configuredKeyAliases = emptySet(),
                    approvalPolicy = policy,
                    spentCny = 2.5,
                    projectCount = 1,
                    onBack = {},
                    onOpenModelSettings = {},
                    onUpdateApprovalPolicy = { updatedPolicy = it }
                )
            }
        }

        composeRule.onNodeWithText("分镜完成后暂停").performScrollTo().assertIsDisplayed().performClick()
        assertEquals(false, updatedPolicy?.pauseAfterChapterStoryboard)
    }

    @Test
    fun bookshelfDrawerTriggersImportAndRestoresDeleteConfirmation() {
        val restoration = StateRestorationTester(composeRule)
        var importClicked = false
        var deletedProjectId: String? = null
        val project = DramaProject(
            id = "proj-1", title = "测试作品", genre = DramaGenre.NOVEL_GENERAL, logline = "测试作品梗概"
        )

        restoration.setContent {
            HuangguoTheme {
                AgentBookshelfDrawerContent(
                    projects = listOf(project),
                    activeProjectId = "proj-1",
                    episodes = emptyList(),
                    onSelectProject = {},
                    onCreateNewNovelChat = {},
                    onOpenComicFile = {},
                    onOpenOmnibus = null,
                    panelProgress = null,
                    onCloseDrawer = {},
                    validExports = emptyList(),
                    visible = true,
                    activeSessionId = "s1",
                    historyRevision = 1L,
                    searchSessions = { emptyList() },
                    onLoadSession = {},
                    onDeleteSessions = {},
                    onNewProjectSession = {},
                    onImportNovelFile = { importClicked = true },
                    onDeleteProject = { deletedProjectId = it }
                )
            }
        }

        composeRule.onNodeWithText("小说书架").performClick()
        composeRule.onNodeWithText("导入小说").assertIsDisplayed().performClick()
        assertTrue(importClicked)

        composeRule.onNodeWithContentDescription("删除作品").performClick()
        restoration.emulateSavedInstanceStateRestore()
        composeRule.onNodeWithText("确认删除").assertIsDisplayed().performClick()
        assertEquals("proj-1", deletedProjectId)
    }
}
