package com.huangguo.drama.ui.comic

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.click
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.huangguo.drama.comic.ComicChapter
import com.huangguo.drama.comic.ComicPanelEffects
import com.huangguo.drama.comic.ComicBubbleType
import com.huangguo.drama.comic.ComicSpeechBubble
import com.huangguo.drama.comic.ComicSfxFont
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
        composeRule.onNodeWithText("合成页漫").assertIsNotEnabled()
    }

    @Test
    fun composingReadyPagesDoesNotDispatchDrawing() {
        val image = java.io.File.createTempFile("comic-ready", ".png")
        try {
            com.huangguo.drama.comic.writeComicTestPng(image)
            val ready = panel("p", 0).copy(imagePath = image.absolutePath,
                status = com.huangguo.drama.comic.ComicPanelStatus.READY, usedRemote = true)
            val chapter = ComicChapter("ch", "project", 1, "已就绪", format = ComicFormat.MANGA_PAGE,
                panels = listOf(ready), enableQualityGate = false)
            var composed = 0
            composeRule.setContent {
                HuangguoTheme {
                    ComicReaderScreen(chapter, onBack = {}, onSavePanel = { _, _ -> Result.success(Unit) },
                        onComposePages = { composed++ }, onRenderMissingPanels = { error("合成不能触发生图") })
                }
            }
            val button = composeRule.onNodeWithText("合成页漫")
            composeRule.waitUntil(5000) { runCatching { button.assertIsEnabled() }.isSuccess }
            button.performClick()
            composeRule.runOnIdle { assertEquals(1, composed) }
        } finally {
            image.delete()
        }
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

    @Test
    fun effectAndSfxControlsSaveTogetherWithoutRegenerating() {
        val current = panel("panel", 0).copy(bubbles = listOf(
            ComicSpeechBubble("sound", type = ComicBubbleType.SFX, text = "轰")
        ))
        var saved: ComicPanel? = null
        composeRule.setContent {
            HuangguoTheme {
                ComicPanelEditorDialog(
                    panel = current,
                    chapterVersion = 1,
                    onDismiss = {},
                    onSave = { _, draft -> saved = draft; Result.success(Unit) },
                    onRegenerate = { error("Local effects should never request generation") }
                )
            }
        }
        composeRule.onNodeWithText("集中线").performScrollTo().performClick()
        composeRule.onNodeWithText("粗黑").performScrollTo().performClick()
        composeRule.onNodeWithText("保存修改（0 费用即时生效）").performClick()
        composeRule.runOnIdle {
            assertEquals(ComicPanelEffects(focusLines = true), saved?.effects)
            assertEquals(ComicSfxFont.HEAVY, saved?.bubbles?.single()?.sfxStyle?.font)
        }
    }

    @Test
    fun stripRestoresPixelOffsetDespiteBannerAndHonorsAnExplicitTarget() {
        val chapter = ComicChapter(
            id = "strip", projectId = "book", chapterNumber = 1, title = "续读",
            panels = (7 downTo 0).map { panel("p$it", it) },
            lastReadPageIndex = 2, lastReadPanelOffsetPx = 41
        )
        val target = mutableStateOf<Int?>(null)
        val positions = mutableListOf<Pair<Int, Int>>()
        composeRule.setContent {
            HuangguoTheme {
                ComicReaderScreen(chapter = chapter, onBack = {}, onSavePanel = { _, _ -> Result.success(Unit) },
                    initialPanelIndex = target.value,
                    onReadingProgress = { _, index, px -> positions += index to px })
            }
        }
        composeRule.onNodeWithText("分镜列表 · 8 格").assertDoesNotExist()
        composeRule.onNodeWithText("继续出图 8 格").assertExists()
        composeRule.onNode(hasScrollToIndexAction()).performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, 13f) }
        composeRule.runOnIdle {
            assertEquals(2 to 54, positions.last())
            target.value = 4
        }
        composeRule.runOnIdle { assertEquals(4 to 0, positions.last()) }
    }

    @Test
    fun markingAndResolvingRoutesToCorrectPanelAndRequiresRedrawConfirmation() {
        val chapter = mutableStateOf(ComicChapter(
            id = "strip", projectId = "book", chapterNumber = 1, title = "精修",
            panels = listOf(panel("p", 0).copy(imagePath = "art.png"))
        ))
        val requests = mutableListOf<Pair<String, String?>>()
        composeRule.setContent {
            HuangguoTheme {
                ComicReaderScreen(chapter = chapter.value, onBack = {}, onSavePanel = { _, _ -> Result.success(Unit) },
                    onRegeneratePanel = { id, prompt -> requests += id to prompt },
                    studioCallbacks = ComicStudioCallbacks(onSaveRepairNote = { expected, id, note ->
                        assertEquals(chapter.value, expected)
                        val notes = if (note == null) expected.repairNotes - id else expected.repairNotes + (id to note)
                        chapter.value = expected.copy(repairNotes = notes)
                    }))
            }
        }
        composeRule.onNodeWithText("标记待修").performClick()
        composeRule.runOnIdle { assertEquals(mapOf("p" to ""), chapter.value.repairNotes) }
        composeRule.onNode(hasSetTextAction()).performTextInput("修正左手")
        composeRule.onNodeWithText("局部重绘").performClick()
        composeRule.onNodeWithText("局部涂抹重绘（保留满意区域）").assertExists()
        composeRule.onNodeWithText("修正左手").assertExists()
        composeRule.onNodeWithContentDescription("关闭").performSemanticsAction(SemanticsActions.OnClick)
        composeRule.onNodeWithText("局部修改指令").assertDoesNotExist()
        composeRule.onNodeWithText("待修 1").performClick()
        composeRule.onNodeWithText("本话待修清单 · 1").assertExists()
        composeRule.onNodeWithText("修正左手").performClick()
        composeRule.onNodeWithText("单格重绘").performClick()
        composeRule.runOnIdle { assertEquals(0, requests.size) }
        composeRule.onNodeWithText("确认重绘（付费）").performClick()
        composeRule.runOnIdle { assertEquals(listOf("p" to "测试分格 p\n修正：修正左手"), requests) }
        composeRule.onNodeWithText("待修").performClick()
        composeRule.onNodeWithText("已解决").performClick()
        composeRule.onNodeWithText("待修 0").assertExists()
        composeRule.onNodeWithText("标记待修").assertExists()
    }

    @Test
    @Config(qualifiers = "w1100dp-h820dp-land")
    fun wideEditorWaitsForSuccessfulSaveBeforeSwitchingStoryboardPanels() {
        val panels = listOf(
            panel("first", 0).copy(bubbles = listOf(ComicSpeechBubble("b", text = "往左看"))),
            panel("second", 1)
        )
        val selected = mutableStateOf(panels.first())
        val result = CompletableDeferred<Result<Unit>>()
        var saved: ComicPanel? = null
        composeRule.setContent {
            HuangguoTheme {
                ComicPanelEditorDialog(panel = selected.value, chapterVersion = 1, onDismiss = {},
                    onSave = { _, draft -> saved = draft; result.await() }, onRegenerate = { error("不应重绘") },
                    workspacePanels = panels, onSelectPanel = { id -> selected.value = panels.single { it.id == id } })
            }
        }
        composeRule.onNodeWithText("分镜列表 · 2 格").assertIsDisplayed()
        composeRule.onNodeWithText("指尾针").performScrollTo().performClick()
        composeRule.waitUntil(5_000) {
            composeRule.onAllNodesWithContentDescription("真实渲染样张").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithContentDescription("真实渲染样张").performScrollTo().performTouchInput { click(center) }
        composeRule.onNodeWithText("集中线").performScrollTo().performClick()
        composeRule.onNodeWithText("测试分格 second").performClick()
        composeRule.onNodeWithText("继续编辑").performClick()
        composeRule.onNodeWithText("测试分格 second").performClick()
        composeRule.onNodeWithText("保存并切换").performClick()
        composeRule.runOnIdle {
            assertEquals(ComicPanelEffects(focusLines = true), saved?.effects)
            assertEquals(0.5f, checkNotNull(saved?.bubbles?.single()?.tailTowardX), 0.02f)
            assertEquals("first", selected.value.id)
            result.complete(Result.success(Unit))
        }
        composeRule.runOnIdle { assertEquals("second", selected.value.id) }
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
