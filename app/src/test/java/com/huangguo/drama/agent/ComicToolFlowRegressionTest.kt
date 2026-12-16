package com.huangguo.drama.agent

import com.huangguo.drama.comic.ComicBookStore
import com.huangguo.drama.comic.ComicChapter
import com.huangguo.drama.comic.ComicGenerationPipeline
import com.huangguo.drama.comic.ComicPanel
import com.huangguo.drama.comic.ComicPanelQualityReport
import com.huangguo.drama.comic.ComicQualityStatus
import com.huangguo.drama.comic.writeComicTestPng
import com.huangguo.drama.ui.comic.ComicChatResultStage
import com.huangguo.drama.ui.comic.buildComicChatResultPresentation
import com.huangguo.drama.ui.comic.parseComicCardSummaryFromToolPayload
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ComicToolFlowRegressionTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val json = Json { ignoreUnknownKeys = true }

    private fun saveChapter(store: ComicBookStore): ComicChapter = store.saveChapter(
        ComicChapter(
            id = "chapter",
            projectId = "project",
            chapterNumber = 1,
            title = "雨夜",
            panels = listOf(
                ComicPanel("first", 0, visualPrompt = "路灯"),
                ComicPanel("second", 1, visualPrompt = "车站"),
                ComicPanel("third", 2, visualPrompt = "行人")
            )
        )
    )

    private fun context() = ToolExecutionContext(
        sessionId = "regression",
        projectId = "project",
        approvalPolicy = AgentApprovalPolicy(),
        spentCny = 0.0
    )

    private fun executor(store: ComicBookStore) = NovelAgentComicToolExecutor(
        repository = null,
        modelSlotStore = null,
        comicBookStore = store,
        comicGenerationPipeline = ComicGenerationPipeline(
            comicStore = store,
            panelImageGenerator = { _, _, _, output -> Result.success(writeComicTestPng(output)) }
        )
    )

    private fun card(toolName: String, result: AgentToolExecutionResult) = requireNotNull(
        parseComicCardSummaryFromToolPayload(toolName, result.payloadJson, result.artifactPaths)
    )

    private fun field(payload: String, key: String): Int? = json.parseToJsonElement(payload)
        .let { (it as? JsonObject)?.get(key) }?.jsonPrimitive?.intOrNull

    @Test
    fun selectedRenderReportsWholeChapterAndInspectionRecoveryDoesNotRequestRedraw() = runTest {
        val store = ComicBookStore(tempFolder.root)
        saveChapter(store)
        val executor = executor(store)

        val firstRender = executor.execute(
            NovelAgentComicTools.TOOL_RENDER_COMIC_PANELS,
            """{"chapter_id":"chapter","panel_index":1}""",
            context()
        )
        assertTrue(firstRender.summary, firstRender.ok)
        val firstCard = card(NovelAgentComicTools.TOOL_RENDER_COMIC_PANELS, firstRender)
        assertEquals(3, firstCard.panelCount)
        assertEquals(1, firstCard.readyPanelCount)
        assertEquals(1, field(firstRender.payloadJson, "ready_panel_count"))
        assertEquals(ComicChatResultStage.InProgress, buildComicChatResultPresentation(firstCard).stage)

        val inspected = executor.execute(
            NovelAgentComicTools.TOOL_INSPECT_COMIC_QUALITY,
            """{"chapter_id":"chapter","panel_index":1}""",
            context()
        )
        assertTrue(inspected.summary, inspected.ok)
        val inspectionCard = card(NovelAgentComicTools.TOOL_INSPECT_COMIC_QUALITY, inspected)
        assertEquals(3, inspectionCard.panelCount)
        assertEquals(1, inspectionCard.readyPanelCount)

        val finalRender = executor.execute(
            NovelAgentComicTools.TOOL_RENDER_COMIC_PANELS,
            """{"chapter_id":"chapter","panel_indices":[2,3]}""",
            context()
        )
        assertTrue(finalRender.summary, finalRender.ok)
        assertEquals(3, card(NovelAgentComicTools.TOOL_RENDER_COMIC_PANELS, finalRender).readyPanelCount)
        assertEquals(2, field(finalRender.payloadJson, "ready_panel_count"))
        assertEquals(ComicChatResultStage.Ready,
            buildComicChatResultPresentation(card(NovelAgentComicTools.TOOL_RENDER_COMIC_PANELS, finalRender)).stage)

        val detail = executor.execute(NovelAgentComicTools.TOOL_GET_COMIC_CHAPTER,
            """{"chapter_id":"chapter"}""", context())
        assertEquals(3, card(NovelAgentComicTools.TOOL_GET_COMIC_CHAPTER, detail).readyPanelCount)

        val chapter = checkNotNull(store.loadChapter("project", "chapter"))
        store.saveQualityReports(chapter, mapOf("first" to ComicPanelQualityReport(
            "first", 0, false, 0, "底图已保留", status = ComicQualityStatus.VISION_ERROR
        )))
        val recheckSecond = executor.execute(NovelAgentComicTools.TOOL_INSPECT_COMIC_QUALITY,
            """{"chapter_id":"chapter","panel_index":2}""", context())
        assertTrue(recheckSecond.summary, recheckSecond.ok)
        val pending = card(NovelAgentComicTools.TOOL_INSPECT_COMIC_QUALITY, recheckSecond)
        assertEquals(2, pending.readyPanelCount)
        assertEquals(1, pending.pendingReviewCount)
        val payload = json.parseToJsonElement(recheckSecond.payloadJson) as JsonObject
        assertTrue(payload.getValue("pending_review_panel_ids").jsonArray.isEmpty())
        val recovery = buildComicChatResultPresentation(pending)
        assertEquals(ComicChatResultStage.NeedsReview, recovery.stage)
        assertTrue(recovery.primaryActionLabel.contains("补检"))
        assertFalse(recovery.nextStepLabel.contains("继续出图"))
        assertTrue(recovery.nextStepLabel.contains("无需重绘"))
    }

    @Test
    fun candidateCardsRequireSelectionAndExportedCardsExposeTheirCompletion() = runTest {
        val store = ComicBookStore(tempFolder.root)
        saveChapter(store)
        val executor = executor(store)
        val result = executor.execute(
            NovelAgentComicTools.TOOL_RENDER_COMIC_PANELS,
            """{"chapter_id":"chapter","panel_index":1,"candidate_count":2}""",
            context()
        )
        assertTrue(result.summary, result.ok)
        val model = card(NovelAgentComicTools.TOOL_RENDER_COMIC_PANELS, result)
        assertEquals(3, model.panelCount)
        assertEquals(1, model.pendingCandidateCount)
        assertEquals(2, model.previewImagePaths.size)
        assertTrue(model.thumbnails.all { it.panelId == "first" })
        assertTrue(model.thumbnails.all { it.resolvePanelIndex(checkNotNull(store.loadChapter("project", "chapter"))) == 0 })
        val presentation = buildComicChatResultPresentation(model)
        assertEquals(ComicChatResultStage.NeedsReview, presentation.stage)
        assertTrue(presentation.primaryActionLabel.contains("选定候选图"))
        assertFalse(presentation.nextStepLabel.contains("继续出图"))

        val renderSecond = executor.execute(NovelAgentComicTools.TOOL_RENDER_COMIC_PANELS,
            """{"chapter_id":"chapter","panel_index":2}""", context())
        assertTrue(renderSecond.summary, renderSecond.ok)
        val partial = card(NovelAgentComicTools.TOOL_RENDER_COMIC_PANELS, renderSecond)
        assertEquals(1, partial.readyPanelCount)
        assertEquals(1, partial.pendingCandidateCount)

        val candidateId = json.parseToJsonElement(result.payloadJson).let { it as JsonObject }
            .getValue("candidates").jsonArray.first().let { it as JsonObject }
            .getValue("candidate_id").jsonPrimitive.content
        val selected = executor.execute(
            NovelAgentComicTools.TOOL_EDIT_COMIC_STRUCTURE,
            """{"chapter_id":"chapter","action":"select_candidate","panel_id":"first","candidate_id":"$candidateId"}""",
            context()
        )
        assertTrue(selected.summary, selected.ok)
        val selectedCard = card(NovelAgentComicTools.TOOL_EDIT_COMIC_STRUCTURE, selected)
        assertEquals(2, selectedCard.readyPanelCount)
        assertEquals(0, selectedCard.pendingCandidateCount)
        assertEquals(ComicChatResultStage.InProgress, buildComicChatResultPresentation(selectedCard).stage)

        val exported = card(
            NovelAgentComicTools.TOOL_EXPORT_COMIC_CHAPTER,
            AgentToolExecutionResult(
                ok = true,
                summary = "导出完成",
                payloadJson = """{"chapter_id":"chapter","panel_count":3,"ready_panel_count":3}""",
                artifactPaths = listOf("/exports/chapter.pdf")
            )
        )
        assertEquals(ComicChatResultStage.Ready, buildComicChatResultPresentation(exported).stage)
        assertTrue(exported.shareablePaths.contains("/exports/chapter.pdf"))
    }
}
