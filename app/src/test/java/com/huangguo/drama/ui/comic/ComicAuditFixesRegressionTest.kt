package com.huangguo.drama.ui.comic

import android.graphics.Bitmap
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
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
    fun centralPublicationRetainsFormatsCoverAndCustomOrder() {
        val first = readyChapter(ComicFormat.WEBTOON_STRIP)
        val second = first.copy(id = "ch-2", chapterNumber = 2, title = "第二话")
        var exported: ComicBookPublishConfig? = null
        val exportTag = "comic_publish_export_${ComicPublishBundleAction.STANDARD_PDF_CBZ.name}"
        composeRule.setContent {
            HuangguoTheme {
                ComicPublishCenterDialog("选集", listOf(first, second), onDismiss = {},
                    onExportBundle = { _, config -> exported = config })
            }
        }
        composeRule.waitUntil(5_000) {
            composeRule.onAllNodesWithText("发布预检与多平台导出中心").fetchSemanticsNodes().isNotEmpty()
        }
        fun clickTag(tag: String) {
            composeRule.onNode(hasScrollAction()).performScrollToNode(hasTestTag(tag))
            composeRule.onNodeWithTag(tag).performSemanticsAction(SemanticsActions.OnClick)
        }
        clickTag("comic_publish_pdf")
        clickTag("comic_publish_cbz")
        composeRule.onNode(hasScrollAction()).performScrollToNode(hasTestTag(exportTag))
        composeRule.onNodeWithTag(exportTag).assertIsNotEnabled()
        clickTag("comic_publish_cbz")
        clickTag("comic_publish_cover_toc")
        clickTag("comic_publish_up_ch-2")
        clickTag(exportTag)
        composeRule.runOnIdle {
            assertEquals(false, exported?.exportPdf)
            assertEquals(true, exported?.exportCbz)
            assertEquals(false, exported?.includeCoverAndToc)
            assertEquals(listOf("ch-2", "ch-1"), exported?.orderedChapterIds)
        }
    }

    @Test
    fun publishCenterShowsProgressCancelAndAllowsClosingWhileExporting() {
        val chapter = readyChapter(ComicFormat.WEBTOON_STRIP)
        val export = mutableStateOf(ComicPublicationExportState())
        var cancelCount = 0
        var dismissCount = 0
        val exportTag = "comic_publish_export_${ComicPublishBundleAction.STANDARD_PDF_CBZ.name}"
        composeRule.setContent {
            HuangguoTheme {
                ComicPublishCenterDialog(
                    projectTitle = "测试漫画",
                    chapters = listOf(chapter),
                    onDismiss = { dismissCount++ },
                    exportState = export.value,
                    onCancelExport = { cancelCount++ },
                    onExportBundle = { _, _ ->
                        export.value = ComicPublicationExportState(running = true, message = "正在合成第 1 话…")
                    }
                )
            }
        }
        composeRule.waitUntil(5_000) {
            composeRule.onAllNodesWithText("发布预检与多平台导出中心").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNode(hasScrollAction()).performScrollToNode(hasTestTag(exportTag))
        composeRule.onNodeWithTag(exportTag).assertIsDisplayed().assertIsEnabled()
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.runOnIdle {
            assertTrue(export.value.running)
            assertEquals("正在合成第 1 话…", export.value.message)
        }
        composeRule.onNode(hasScrollAction()).performScrollToNode(hasTestTag("comic_publication_status"))
        composeRule.onNodeWithText("发布预检与多平台导出中心").assertIsDisplayed()
        composeRule.onNodeWithText("正在合成第 1 话…").assertIsDisplayed()
        composeRule.onNodeWithTag("comic_publication_cancel").assertIsDisplayed().assertIsEnabled()
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.onNodeWithContentDescription("关闭").assertIsDisplayed().assertIsEnabled()
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.runOnIdle {
            assertEquals(1, cancelCount)
            assertEquals(1, dismissCount)
        }
    }

    @Test
    fun publishCenterShowsFailureSupportsRetryAndOpensOrSharesResult() {
        val chapter = readyChapter(ComicFormat.WEBTOON_STRIP)
        val export = mutableStateOf(ComicPublicationExportState(error = "导出失败：空间不足"))
        val output = "/exports_center/comic.pdf"
        var opened: String? = null
        var shared: String? = null
        var attempts = 0
        val exportTag = "comic_publish_export_${ComicPublishBundleAction.STANDARD_PDF_CBZ.name}"
        composeRule.setContent {
            HuangguoTheme {
                ComicPublishCenterDialog(
                    projectTitle = "测试漫画",
                    chapters = listOf(chapter),
                    onDismiss = {},
                    exportState = export.value,
                    onOpenExport = { opened = it },
                    onShareExport = { shared = it },
                    onExportBundle = { _, _ ->
                        attempts++
                        export.value = ComicPublicationExportState(message = "导出完成", files = listOf(output))
                    }
                )
            }
        }
        composeRule.waitUntil(5_000) {
            composeRule.onAllNodesWithText("导出失败：空间不足").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("导出失败：空间不足").assertIsDisplayed()
        composeRule.onNode(hasScrollAction()).performScrollToNode(hasTestTag(exportTag))
        composeRule.onNodeWithTag(exportTag).assertIsDisplayed().assertIsEnabled()
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.runOnIdle {
            assertEquals(1, attempts)
            assertEquals(listOf(output), export.value.files)
            assertTrue(export.value.error == null)
        }
        composeRule.onNode(hasScrollAction()).performScrollToNode(hasTestTag("comic_publication_status"))
        composeRule.onNodeWithText("导出完成").assertIsDisplayed()
        composeRule.onNodeWithText("comic.pdf").assertIsDisplayed()
        composeRule.onNodeWithText("打开产物").assertIsDisplayed().assertIsEnabled()
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.onNodeWithText("分享产物").assertIsDisplayed().assertIsEnabled()
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.runOnIdle {
            assertEquals(1, attempts)
            assertEquals(output, opened)
            assertEquals(output, shared)
            assertTrue(export.value.error == null)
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
