package com.huangguo.drama.ui.comic

import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import com.huangguo.drama.comic.ComicChapter
import com.huangguo.drama.comic.ComicFormat
import com.huangguo.drama.comic.ComicPage
import com.huangguo.drama.comic.ComicPanel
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
class ComicUiAuditRegressionTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun publicationPreflightBlocksDraftsAndKeepsCapturedEditions() {
        val chapter = ComicChapter("ready", "p", 1, "春",
            panels = listOf(ComicPanel(id = "panel", panelIndex = 0, visualPrompt = "雨夜街道")))
        val selection = com.huangguo.drama.comic.ComicPublicationSelection(listOf(chapter))
        val findings = com.huangguo.drama.comic.ComicPublishPreflightChecker.checkChapters(listOf(chapter))
        assertTrue(findings.any { it.code == "MISSING_PANEL_IMAGE" })
        assertEquals(listOf(chapter), selection.resolve(listOf(chapter)))
        assertTrue(runCatching { selection.resolve(listOf(chapter.copy(contentVersion = 2L))) }.isFailure)
    }

    @Test
    fun singleChapterCreationUsesCompleteRequestAndDraftMode() {
        var submitted: ComicCreationRequest? = null
        composeRule.setContent {
            HuangguoTheme {
                ComicCreationDialog(
                    projectTitle = "审计小说",
                    availableChapterNumbers = listOf(1),
                    onDismiss = {},
                    onConfirmRequest = { submitted = it },
                    chapterTextPreviewProvider = { "第一章正文" }
                )
            }
        }
        composeRule.onNodeWithText("下一步：漫画样式").performSemanticsAction(SemanticsActions.OnClick)
        composeRule.onNodeWithText("下一步：生成方式与确认").performSemanticsAction(SemanticsActions.OnClick)
        composeRule.onNode(
            SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button) and hasText("先生成分镜（不生图）", substring = true)
        ).performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitUntil { submitted != null }
        assertEquals(listOf(1), submitted?.chapterNumbers)
        assertEquals(true, submitted?.draftOnly)
    }

    @Test
    fun batchCreationKeepsEverySelectedChapter() {
        var submitted: ComicCreationRequest? = null
        composeRule.setContent {
            HuangguoTheme {
                ComicCreationDialog(
                    projectTitle = "审计小说",
                    availableChapterNumbers = listOf(1, 2),
                    onDismiss = {},
                    onConfirmRequest = { submitted = it },
                    chapterTextPreviewProvider = { number -> "第 $number 章正文" }
                )
            }
        }

        composeRule.onNode(hasText("第 2 章") and hasClickAction()).performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        composeRule.onNodeWithText("下一步：漫画样式").performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        composeRule.onNodeWithText("下一步：生成方式与确认").assertIsDisplayed()
        composeRule.onNodeWithText("下一步：生成方式与确认").performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        composeRule.onNode(
            SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button) and hasText("先生成分镜（不生图）", substring = true)
        ).performSemanticsAction(SemanticsActions.OnClick)

        composeRule.waitUntil { submitted != null }
        assertEquals(listOf(1, 2), submitted?.chapterNumbers)
        assertEquals(true, submitted?.draftOnly)
    }

    @Test
    fun webtoonUsesPanelReadingOrderWhenRestoringAndDisplaying() {
        val chapter = ComicChapter(
            id = "chapter",
            projectId = "project",
            chapterNumber = 1,
            title = "乱序分格",
            format = ComicFormat.WEBTOON_STRIP,
            panels = listOf(
                panel(id = "second", panelIndex = 1, pageIndex = 0),
                panel(id = "first", panelIndex = 0, pageIndex = 0)
            ),
            lastReadPageIndex = 0
        )
        showReader(chapter)

        val firstTop = composeRule.onNodeWithText("#1").getUnclippedBoundsInRoot().top
        val secondTop = composeRule.onNodeWithText("#2").getUnclippedBoundsInRoot().top
        assertTrue("第 1 格应显示在第 2 格之前", firstTop < secondTop)
    }

    @Test
    fun advancedLayoutTargetsPageIdentityRatherThanRawListPosition() {
        val appliedPages = mutableListOf<Int>()
        val chapter = ComicChapter(
            id = "chapter",
            projectId = "project",
            chapterNumber = 1,
            title = "乱序分页",
            format = ComicFormat.MANGA_PAGE,
            panels = listOf(
                panel(id = "first", panelIndex = 0, pageIndex = 0),
                panel(id = "second", panelIndex = 1, pageIndex = 1)
            ),
            pages = listOf(
                ComicPage(pageIndex = 1, panelIds = listOf("second")),
                ComicPage(pageIndex = 0, panelIds = listOf("first"))
            ),
            lastReadPageIndex = 1
        )
        showReader(
            chapter = chapter,
            studioCallbacks = ComicStudioCallbacks(
                onUpdatePageAdvancedLayout = { pageIndex, _, _, _, _, _, _, _ ->
                    appliedPages += pageIndex
                }
            )
        )

        composeRule.onNodeWithContentDescription("更多管理与设置").performSemanticsAction(SemanticsActions.OnClick)
        composeRule.onNode(hasText("高级设置与历史") and hasClickAction())
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        composeRule.onNode(hasText("当前页高级版式（跨页/无边框/留白）") and hasClickAction())
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.onNodeWithText("第 2 页高级版式设计").assertIsDisplayed()
        composeRule.onNodeWithText("应用排版").performSemanticsAction(SemanticsActions.OnClick)
        assertEquals(listOf(1), appliedPages)
    }

    private fun showReader(
        chapter: ComicChapter,
        studioCallbacks: ComicStudioCallbacks = ComicStudioCallbacks()
    ) {
        composeRule.setContent {
            HuangguoTheme {
                ComicReaderScreen(
                    chapter = chapter,
                    onBack = {},
                    onSavePanel = { _, _ -> Result.success(Unit) },
                    studioCallbacks = studioCallbacks
                )
            }
        }
        composeRule.waitForIdle()
    }

    private fun panel(id: String, panelIndex: Int, pageIndex: Int) = ComicPanel(
        id = id,
        panelIndex = panelIndex,
        pageIndex = pageIndex,
        visualPrompt = "测试分格 $id"
    )
}
