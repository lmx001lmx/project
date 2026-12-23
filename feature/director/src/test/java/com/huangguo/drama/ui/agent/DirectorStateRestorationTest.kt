package com.huangguo.drama.ui.agent

import android.app.Application
import android.net.Uri
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextReplacement
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import com.huangguo.drama.ExternalDocument
import com.huangguo.drama.agent.AgentModelProfile
import com.huangguo.drama.ui.theme.HuangguoTheme
import kotlinx.coroutines.CompletableDeferred
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, qualifiers = "w412dp-h915dp")
class DirectorStateRestorationTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val viewModelOwner = object : ViewModelStoreOwner {
        override val viewModelStore = ViewModelStore()
    }

    @After
    fun clearViewModels() {
        composeRule.runOnIdle { viewModelOwner.viewModelStore.clear() }
    }

    @Test
    fun failedSkillSaveKeepsDraftAndAllowsRetry() {
        var attempts = 0
        composeRule.setContent {
            HuangguoTheme {
                AgentSkillEditorDialog(
                    initialSkill = AgentSkillUiItem("draft", "草稿", "说明", "保留我的正文", true, false),
                    existingNames = setOf("draft"), onDismiss = {},
                    onSave = { attempts++; error("storage failed") },
                    onRequestDelete = null, onRequestResetBuiltIn = null
                )
            }
        }
        composeRule.onNodeWithText("保存").performClick()
        composeRule.onNodeWithText("保存失败，正文已保留，请重试。").assertIsDisplayed()
        composeRule.onNodeWithText("Markdown 执行正文 / 约束指令").performScrollTo()
        composeRule.onNodeWithText("保留我的正文").assertIsDisplayed()
        composeRule.onNodeWithText("保存").performClick()
        composeRule.runOnIdle { assertEquals(2, attempts) }
    }

    @Test
    fun newSkillDialogRestoresDraftBeforeSaving() {
        val restoration = StateRestorationTester(composeRule)
        var saved: AgentSkillUiItem? = null
        restoration.setContent {
            HuangguoTheme {
                AgentSkillsScreen(
                    skills = emptyList(),
                    onBack = {},
                    onSaveSkill = { saved = it; Result.success(Unit) },
                    onToggleEnabled = { _, _ -> },
                    onDeleteSkill = {},
                    onResetBuiltIn = {}
                )
            }
        }

        composeRule.onNodeWithContentDescription("新建技能").performClick()
        composeRule.onNodeWithText("技能标识 name（唯一）").performScrollTo()
            .performTextReplacement("panel_review")
        composeRule.onNodeWithText("技能标题").performScrollTo().performTextReplacement("分格检查")
        composeRule.onNodeWithText("一句话简介（供导演判断是否调用）").performScrollTo()
            .performTextReplacement("检查分格产物")
        composeRule.onNodeWithText("Markdown 执行正文 / 约束指令").performScrollTo()
            .performTextReplacement("# 检查\n保留所有产物路径")

        restoration.emulateSavedInstanceStateRestore()

        composeRule.onNodeWithText("新建自定义技能").assertIsDisplayed()
        composeRule.onNodeWithText("保存").performClick()
        composeRule.runOnIdle {
            assertEquals(
                AgentSkillUiItem("panel_review", "分格检查", "检查分格产物", "# 检查\n保留所有产物路径", true, false),
                saved
            )
        }
    }

    @Test
    fun skillDeletionConfirmationRestoresItsTarget() {
        val restoration = StateRestorationTester(composeRule)
        val skill = AgentSkillUiItem("panel_review", "分格检查", "检查分格", "保留产物路径", true, false)
        var deleted: String? = null
        restoration.setContent {
            HuangguoTheme {
                AgentSkillsScreen(
                    skills = listOf(skill),
                    onBack = {},
                    onSaveSkill = { Result.success(Unit) },
                    onToggleEnabled = { _, _ -> },
                    onDeleteSkill = { deleted = it },
                    onResetBuiltIn = {}
                )
            }
        }
        composeRule.onNode(hasScrollAction()).performScrollToNode(hasText("编辑"))
        composeRule.onNodeWithText("编辑").performClick()
        composeRule.onNode(hasText("删除") and hasAnyAncestor(isDialog())).performClick()

        restoration.emulateSavedInstanceStateRestore()

        composeRule.onNodeWithText("删除自定义技能？").assertIsDisplayed()
        composeRule.onNode(hasText("删除") and hasAnyAncestor(isDialog())).performClick()
        composeRule.runOnIdle { assertEquals(skill.name, deleted) }
    }

    @Test
    fun modelDraftRestoresFieldsAndRetainsKeyInMemory() {
        val restoration = StateRestorationTester(composeRule)
        var saved: AgentModelProfile? = null
        var savedKey: String? = null
        restoration.setContent {
            CompositionLocalProvider(LocalViewModelStoreOwner provides viewModelOwner) {
                HuangguoTheme {
                    AgentModelProfileEditorDialog(
                        initialProfile = null,
                        templateProfile = null,
                        boundSlots = emptySet(),
                        seedHasKey = false,
                        siblings = emptyList(),
                        saving = false,
                        onDismiss = {},
                        onConfirm = { profile, key -> saved = profile; savedKey = key },
                        onProbeProvider = null
                    )
                }
            }
        }
        composeRule.onNodeWithText("配置名称（如：Claude Sonnet 总控）").performScrollTo()
            .performTextReplacement("测试模型")
        composeRule.onNodeWithText("API Key").performScrollTo().performTextReplacement("test-draft-key")
        composeRule.onNodeWithText("模型 ID（如 gpt-5 / claude-sonnet-4-5 / gemini-2.5-pro）")
            .performScrollTo().performTextReplacement("test-model")
        composeRule.onNodeWithText("高级参数（并发 2 路 / RPM / 超时 / 温度 / Max Tokens）")
            .performScrollTo().performClick()
        composeRule.onNodeWithTag("agentMaxTokensInput").performScrollTo().performTextReplacement("24576")
        composeRule.onNodeWithTag("agentManualCompactionMaxCharsInput").performScrollTo()
            .performTextReplacement("96000")

        restoration.emulateSavedInstanceStateRestore()

        composeRule.onNodeWithText("保存配置").performClick()
        composeRule.runOnIdle {
            assertEquals("测试模型", saved?.name)
            assertEquals("test-model", saved?.modelName)
            assertEquals(24576, saved?.maxTokens)
            assertEquals(96000, saved?.manualCompactionMaxChars)
            assertEquals("test-draft-key", savedKey)
        }
    }

    @Test
    fun importPreviewSurvivesRestorationWithoutReadingAgainAndCanRetrySending() {
        val restoration = StateRestorationTester(composeRule)
        val uri = Uri.parse("content://test.documents/novel.txt")
        val parsed = CompletableDeferred<ReviewedNovel>()
        val reviewed = ReviewedNovel("审核稿", "第一章\n已审核正文，不重新读取来源文件")
        var describeCalls = 0
        var previewCalls = 0
        val sent = mutableListOf<ReviewedNovel>()
        val showReview = mutableStateOf(true)
        restoration.setContent {
            CompositionLocalProvider(LocalViewModelStoreOwner provides viewModelOwner) {
                HuangguoTheme {
                    if (showReview.value) {
                        ExternalImportReview(
                            uri = uri,
                            agentEnabled = true,
                            onDismiss = { showReview.value = false },
                            onImportProject = {},
                            onSend = { novel, complete ->
                                sent += novel
                                complete(if (sent.size == 1) "发送失败，请重试" else null)
                                if (sent.size > 1) showReview.value = false
                            },
                            describe = { describeCalls++; ExternalDocument(it, "审核稿", "txt") },
                            preview = { previewCalls++; parsed.await() }
                        )
                    }
                }
            }
        }
        composeRule.waitUntil(5_000) {
            composeRule.onAllNodesWithText("本地预览").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("本地预览").performClick()
        composeRule.onNodeWithText("处理中…").assertIsDisplayed()

        restoration.emulateSavedInstanceStateRestore()
        composeRule.runOnIdle { parsed.complete(reviewed) }
        composeRule.waitUntil(5_000) {
            composeRule.onAllNodesWithText("发送前预览").fetchSemanticsNodes().isNotEmpty()
        }
        restoration.emulateSavedInstanceStateRestore()
        composeRule.onNodeWithText("发送给导演").performClick()
        composeRule.onNodeWithText("发送失败，请重试").assertIsDisplayed()
        restoration.emulateSavedInstanceStateRestore()
        composeRule.onNodeWithText("发送失败，请重试").assertIsDisplayed()
        composeRule.onNodeWithText("发送给导演").performClick()
        composeRule.runOnIdle {
            assertEquals(1, describeCalls)
            assertEquals(1, previewCalls)
            assertEquals(2, sent.size)
            sent.forEach { assertSame(reviewed, it) }
        }
    }
}
