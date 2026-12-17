package com.huangguo.drama.ui.comic

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.huangguo.drama.comic.ComicChapter
import com.huangguo.drama.comic.ComicFormat
import com.huangguo.drama.comic.ComicPanel
import com.huangguo.drama.ui.theme.HuangguoTheme
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w412dp-h915dp")
class ComicReaderEditingRegressionTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun mangaRestoreUsesTheSameFallbackPaginationAsTheReader() {
        val chapter = ComicChapter(
            id = "chapter",
            projectId = "project",
            chapterNumber = 1,
            title = "旧版页漫",
            format = ComicFormat.MANGA_PAGE,
            panels = (4 downTo 0).map { index -> panel("panel-$index", index) },
            pages = emptyList(),
            lastReadPageIndex = 1
        )

        showReader(chapter)

        composeRule.onNodeWithText("第 2 / 2 页").assertIsDisplayed()
        composeRule.onNodeWithText("#5").assertIsDisplayed()
    }

    @Test
    fun webtoonRestoreUsesReadingOrderWithinTheSavedPage() {
        val chapter = ComicChapter(
            id = "chapter",
            projectId = "project",
            chapterNumber = 1,
            title = "乱序条漫",
            format = ComicFormat.WEBTOON_STRIP,
            panels = listOf(
                panel("second", panelIndex = 1),
                panel("first", panelIndex = 0),
                panel("third", panelIndex = 2)
            ),
            lastReadPageIndex = 0
        )

        showReader(chapter)

        composeRule.onNodeWithText("#1").assertIsDisplayed()
        composeRule.onNodeWithText("#2").assertIsDisplayed()
    }

    @Test
    fun savingBlocksRegenerationAndImageReplacementUntilTheResultArrives() {
        val saveResult = CompletableDeferred<Result<Unit>>()
        var replacements = 0
        var regenerations = 0
        composeRule.setContent {
            HuangguoTheme {
                ComicPanelEditorDialog(
                    panel = panel("panel", 0),
                    chapterVersion = 1,
                    onDismiss = {},
                    onSave = { _, _ -> saveResult.await() },
                    onRegenerate = { regenerations++ },
                    onReplacePanelImage = { replacements++ },
                    onSplit = {},
                    onMergeNext = {},
                    onInsertAfter = {}
                )
            }
        }

        composeRule.onNodeWithText("微调画面提示词并重绘此格").performScrollTo().performClick()
        composeRule.onNodeWithText("保存修改（0 费用即时生效）").performClick()
        composeRule.waitForIdle()

        listOf("拆分此格", "合并下一格", "后插一格", "从相册换图").forEach {
            composeRule.onNodeWithText(it).assertIsNotEnabled()
        }
        composeRule.onNodeWithText("按提示词重绘此格").performScrollTo().assertIsNotEnabled()
        assertEquals(0, replacements)
        assertEquals(0, regenerations)

        composeRule.runOnIdle { saveResult.complete(Result.success(Unit)) }
        composeRule.waitForIdle()
    }

    @Test
    fun splitAndMergeRequireConfirmationAndDispatchOnlyTheChosenAction() {
        val actions = mutableListOf<String>()
        val current = panel("panel", 0)
        composeRule.setContent {
            HuangguoTheme {
                ComicPanelEditorDialog(
                    panel = current,
                    chapterVersion = 1,
                    onDismiss = {},
                    onSave = { _, _ -> Result.success(Unit) },
                    onRegenerate = {},
                    onSplit = { actions += "split" },
                    onMergeNext = { actions += "merge" },
                    onInsertAfter = { actions += "insert" }
                )
            }
        }
        composeRule.onNodeWithText("拆分此格").assertIsEnabled().performScrollTo().performClick()
        composeRule.onNodeWithText("保留原样").performClick()
        composeRule.onNodeWithText("合并下一格").performScrollTo().performClick()
        composeRule.runOnIdle { assertEquals(emptyList<String>(), actions) }
        composeRule.onNodeWithText("确认合并下一格").performClick()
        composeRule.onNodeWithText("拆分此格").assertIsEnabled().performScrollTo().performClick()
        composeRule.onNodeWithText("确认拆分此格").performClick()
        composeRule.onNodeWithText("后插一格").performScrollTo().performClick()
        composeRule.runOnIdle { assertEquals(listOf("merge", "split", "insert"), actions) }
    }

    private fun showReader(chapter: ComicChapter) {
        composeRule.setContent {
            HuangguoTheme {
                ComicReaderScreen(
                    chapter = chapter,
                    onBack = {},
                    onSavePanel = { _, _ -> Result.success(Unit) }
                )
            }
        }
        composeRule.waitForIdle()
    }

    private fun panel(id: String, panelIndex: Int) = ComicPanel(
        id = id,
        panelIndex = panelIndex,
        visualPrompt = "测试分格 $id"
    )
}
