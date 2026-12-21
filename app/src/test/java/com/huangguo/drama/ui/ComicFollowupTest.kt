package com.huangguo.drama.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.huangguo.drama.comic.*
import com.huangguo.drama.data.*
import com.huangguo.drama.domain.model.*
import com.huangguo.drama.ui.agent.AgentNovelBibleSheet
import com.huangguo.drama.ui.agent.CharacterTimelineView
import com.huangguo.drama.ui.agent.characterTimeline
import com.huangguo.drama.ui.comic.ComicReaderScreen
import com.huangguo.drama.ui.comic.ComicStudioCallbacks
import com.huangguo.drama.ui.components.StudioColumns
import com.huangguo.drama.ui.queue.*
import com.huangguo.drama.ui.theme.HuangguoTheme
import com.huangguo.drama.work.BatchGenerationWorker
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w412dp-h915dp")
class ComicFollowupTest {
    @get:Rule val ui = createComposeRule()
    private val panel = ComicPanel("panel", 0, visualPrompt = "树林", characterNames = listOf("甲"))
    private val chapter = ComicChapter("chapter", "project", 1, "第一话", panels = listOf(panel))
    private val shot = StoryboardShot("shot", "ep", "project", 1, visualPrompt = "树林", dialogue = "新台词", characterIds = listOf("a"))
    private val failed = QueueTaskItem("a", "任务甲", "失败", 0, false, workName = "batch", isFailed = true,
        errorCategory = BatchGenerationWorker.ERROR_CATEGORY_NETWORK)

    @Test fun comicLinkAcceptsOnlyExactChapterAndPanelPaths() {
        for (target in listOf(ComicLink("项目", "ch"), ComicLink("project", "ch", "panel"))) {
            assertEquals(target, ComicLink.parse(target.uri()))
        }
        for (path in listOf("comic/p", "other/p/ch", "comic/p/ch/", "comic/p//ch", "comic/p/%2E%2E",
            "comic/%252f/ch", "comic/p/ch#x", "comic/p/ch?a=1", "comic/p/ch/%2F", "comic/p/ch/%5C",
            "comic/p/ch/%20p", "comic/p/ch/p/q", "comic/p/ch/%00", "comic@evil/p/ch")) {
            assertNull(path, ComicLink.parse(Uri.parse("huangguo://$path")))
        }
    }

    @Test fun browsableLinkResolvesToActivityAndOpensOnlyRequestedEditor() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse("huangguo://comic/project/chapter/target"))
            .addCategory(Intent.CATEGORY_BROWSABLE).setPackage(context.packageName)
        assertEquals("com.huangguo.drama.MainActivity", intent.resolveActivity(context.packageManager)?.className)
        val link = requireNotNull(ComicLink.parse(intent.data))
        var consumed = 0
        val target = chapter.copy(panels = listOf(panel, panel.copy(id = "target", panelIndex = 1)))
        ui.setContent { HuangguoTheme {
            ComicReaderScreen(target, onBack = {}, onSavePanel = { _, _ -> Result.success(Unit) },
                onRegeneratePanel = { _, _ -> error("navigation cannot regenerate") },
                openPanelId = link.panel, onReaderTargetOpened = { consumed++ })
        } }
        ui.onNodeWithText("第 2 格 · 气泡与分格编辑").assertExists()
        ui.runOnIdle { assertEquals(1, consumed) }
    }

    @Test fun localHistoryKeepsRetriesWithTheSameWorkNameAndProtectsPauses() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val history = QueueHistory(context)
        val ids = setOf("a", "b")
        history.remove(failed, ids)
        assertEquals(setOf("a"), QueueHistory(context).removed())
        assertTrue(failed.copy(id = "b").canRemoveHistory())
        assertFalse(failed.copy(isRunning = true).canRemoveHistory())
        assertThrows(IllegalArgumentException::class.java) { history.remove(failed.copy(isPaused = true), ids) }
        assertEquals("网络", failed.failureGroup())
        assertEquals("鉴权", failed.copy(errorCategory = "", errorMessage = "HTTP 401 unauthorized").failureGroup())
        assertEquals(setOf("b"), history.remove(failed.copy(id = "b"), setOf("b")))
    }

    @Test fun queueConfirmationRetriesOnlyOneReasonAndRemoveIsIndependent() {
        var retried = emptySet<String>()
        var removed = ""
        val tasks = listOf(failed, failed.copy(id = "b", errorCategory = "timeout", title = "任务乙"))
        ui.setContent { HuangguoTheme {
            GenerationQueueScreen(tasks, emptyList(), emptyList(), {}, {}, {}, {},
                onRemoveHistory = { removed = it }, onRetryGroup = { retried = it })
        } }
        val list = ui.onAllNodes(hasScrollToIndexAction()).onFirst()
        list.performScrollToNode(hasText("重试 · 网络 (1)"))
        ui.onNodeWithText("重试 · 网络 (1)").performClick()
        ui.runOnIdle { assertTrue(retried.isEmpty()) }
        ui.onNodeWithText("确认重试").performClick()
        list.performScrollToNode(hasTestTag("queue_remove_b"))
        ui.onNodeWithTag("queue_remove_b").performClick()
        ui.runOnIdle { assertEquals(setOf("a"), retried); assertEquals("b", removed) }
    }

    @Test @Config(qualifiers = "w1100dp-h820dp-land")
    fun wideBibleShowsCardsAndAnalyticsTogether() {
        val cast = listOf(CharacterAsset("a", "project", "甲", "", "", ""))
        ui.setContent { HuangguoTheme {
            AgentNovelBibleSheet(activeProject = null, characters = cast, scenes = emptyList(), episodes = emptyList(),
                onOpenComicFile = {}, studio = ComicStudioCallbacks(), onEditOutfits = {}, onDismiss = {})
        } }
        ui.waitUntil(5000) { ui.onAllNodesWithText("人物关系 · 同框次数").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText("角色定妆 (1)").assertIsDisplayed()
        ui.onNodeWithText("人物关系 · 同框次数").assertIsDisplayed()
    }

    @Test @Config(qualifiers = "w1100dp-h820dp-land")
    fun railTracksActualWidthAt760dp() {
        val width = mutableStateOf(759.dp)
        ui.setContent { StudioColumns(Modifier.width(width.value), rail = { Text("侧栏") }) { Text("正文") } }
        ui.onNodeWithText("侧栏").assertDoesNotExist()
        ui.runOnIdle { width.value = 760.dp }
        ui.onNodeWithText("侧栏").assertIsDisplayed()
        ui.onNodeWithText("正文").assertIsDisplayed()
        ui.runOnIdle { width.value = 600.dp }
        ui.onNodeWithText("侧栏").assertDoesNotExist()
    }

    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    @Test fun mixedSourcesAndSplitEditionsShowMatchedOutfitsAndSelectablePartners() {
        val cast = listOf(CharacterAsset("a", "project", "甲", "", "", ""), CharacterAsset("b", "project", "乙", "", "", ""))
        val first = chapter.copy(parentChapterNumber = 1, subEpisodeIndex = 1, panels = listOf(panel.copy(bubbles = listOf(
            ComicSpeechBubble("talk", "乙", "走"), ComicSpeechBubble("sound", "丙", "轰", ComicBubbleType.SFX),
            ComicSpeechBubble("caption", "丁", "晨", ComicBubbleType.NARRATION)))))
        val wardrobe = ComicCharacterBibleEntry("甲", outfits = listOf(ComicCharacterOutfit("default", "常服"),
            ComicCharacterOutfit("night", "夜行衣", scope = "1:1")))
        val data = characterTimeline(cast, (1..3).map { Episode("e$it", "project", it, "", "") },
            listOf(shot.copy(episodeId = "e1"), shot.copy(episodeId = "e2")),
            listOf(first, first.copy(id = "draft", isPrimaryEdition = false), chapter.copy(id = "split", chapterNumber = 101,
                parentChapterNumber = 1, subEpisodeIndex = 2)), ComicBibleState("project", characters = listOf(wardrobe)))
        assertEquals(2, data.cast.size)
        assertEquals(mapOf("1" to 2, "2" to 1), data.cast.first().shotsByEpisode)
        assertEquals(1, data.cast.first().partners.single().sharedShotCount)
        assertEquals(2, data.outfits("甲", 1).size)
        assertNull(data.source[3])
        assertTrue(data.outfits("甲", 1).first().startsWith("分话 1"))
        assertTrue(data.outfits("甲", 1).last().startsWith("分话 2"))
        ui.setContent { HuangguoTheme { CharacterTimelineView(data) {} } }
        ui.onNodeWithText("乙 · 1 次").assertIsDisplayed()
        ui.onNodeWithContentDescription("甲 第1章 2 次").performClick()
        ui.onNodeWithText("夜行衣（1:1）", substring = true).performScrollTo().assertIsDisplayed()
        ui.onNodeWithContentDescription("乙 第2章 0 次").performClick()
        ui.onNodeWithText("第2章 · 乙 · 剧本 0 次").performScrollTo().assertIsDisplayed()
    }

    @Test fun readerObservesDriftAndWritesOnlyAfterConfirmation() {
        val reports = MutableStateFlow(ComicShotReport("ep", listOf(shot.copy(dialogue = "")), mapOf("a" to "甲")))
        var action: SyncRequest? = null
        val callbacks = ComicStudioCallbacks(observeShots = { reports }, syncShot = { _, _, request -> action = request })
        ui.setContent { HuangguoTheme {
            ComicReaderScreen(chapter.copy(shotLinks = mapOf("panel" to "shot")), onBack = {},
                onSavePanel = { _, _ -> Result.success(Unit) }, studioCallbacks = callbacks)
        } }
        ui.onNodeWithText("分镜差异 0").assertExists()
        ui.runOnIdle { reports.value = reports.value.copy(shots = listOf(shot)) }
        ui.onNodeWithText("分镜差异 1").performClick()
        ui.onNodeWithText("写入漫画").performClick()
        ui.runOnIdle { assertNull(action) }
        ui.onNodeWithText("确认覆盖此字段").performClick()
        ui.runOnIdle { assertEquals(SyncRequest("panel", "shot", SyncDirection.TO_COMIC, SyncField.DIALOGUE), action) }
    }
}
