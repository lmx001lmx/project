package com.huangguo.drama.ui.comic

import android.graphics.Bitmap
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import com.huangguo.drama.comic.ComicBookPublishConfig
import com.huangguo.drama.comic.ComicChapter
import com.huangguo.drama.comic.ComicFormat
import com.huangguo.drama.comic.ComicPage
import com.huangguo.drama.comic.ComicPanel
import com.huangguo.drama.comic.ComicPanelStatus
import com.huangguo.drama.ui.theme.HuangguoTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w412dp-h915dp")
class ComicAuditFixesRegressionTest {

    @get:Rule
    val composeRule = createComposeRule()

    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun publishCenterPassesSelectedCompressionQuality() {
        var exportedAction: ComicPublishBundleAction? = null
        var exportedConfig: ComicBookPublishConfig? = null
        val chapter = readyChapter(ComicFormat.WEBTOON_STRIP)
        val action = ComicPublishBundleAction.STANDARD_PDF_CBZ

        composeRule.setContent {
            HuangguoTheme {
                ComicPublishCenterDialog(
                    projectTitle = "测试漫画",
                    chapters = listOf(chapter),
                    onDismiss = {},
                    onExportBundle = { selectedAction, config ->
                        exportedAction = selectedAction
                        exportedConfig = config
                    }
                )
            }
        }

        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithText("发布预检与多平台导出中心")
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNode(hasScrollAction()).performScrollToNode(hasText("80%"))
        composeRule.onNodeWithText("80%").assertIsDisplayed().assertIsEnabled()
            .performSemanticsAction(SemanticsActions.OnClick)
        val exportTag = "comic_publish_export_${action.name}"
        composeRule.onNode(hasScrollAction()).performScrollToNode(hasTestTag(exportTag))
        composeRule.onNodeWithTag(exportTag).assertIsDisplayed().assertIsEnabled()
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.runOnIdle {
            assertEquals(action, exportedAction)
            assertEquals(80, exportedConfig?.compressionQuality)
        }
    }

    @Test
    fun mangaReaderHasOneBookmarkButtonAndTogglesCurrentPage() {
        val chapter = readyChapter(ComicFormat.MANGA_PAGE)
        var bookmarkedPage: Int? = null

        composeRule.setContent {
            HuangguoTheme {
                ComicReaderScreen(
                    chapter = chapter,
                    onBack = {},
                    onSavePanel = { _, _ -> Result.success(Unit) },
                    bookmarkedPages = setOf(0),
                    onToggleBookmark = { bookmarkedPage = it }
                )
            }
        }

        composeRule.onAllNodesWithContentDescription("取消书签").assertCountEquals(1)
        composeRule.onAllNodesWithContentDescription("添加书签").assertCountEquals(0)
        composeRule.onNodeWithContentDescription("取消书签").assertIsDisplayed().performClick()
        composeRule.runOnIdle { assertEquals(0, bookmarkedPage) }
    }

    private fun readyChapter(format: ComicFormat): ComicChapter {
        val image = temporaryFolder.newFile("panel.png")
        val bitmap = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888)
        try {
            image.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        } finally {
            bitmap.recycle()
        }
        return ComicChapter(
            id = "ch-1",
            projectId = "p-1",
            chapterNumber = 1,
            title = "第一话",
            format = format,
            panels = listOf(
                ComicPanel(
                    id = "panel-1",
                    panelIndex = 0,
                    visualPrompt = "雨夜街角",
                    imagePath = image.absolutePath,
                    status = ComicPanelStatus.READY,
                    usedRemote = true
                )
            ),
            pages = listOf(ComicPage(pageIndex = 0, panelIds = listOf("panel-1")))
        )
    }
}
