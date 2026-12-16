package com.huangguo.drama.comic

import com.huangguo.drama.agent.AgentApprovalPolicy
import com.huangguo.drama.agent.AgentLlmBackend
import com.huangguo.drama.agent.AgentLlmMessage
import com.huangguo.drama.agent.AgentLlmTurnResult
import com.huangguo.drama.agent.AgentModelProfile
import com.huangguo.drama.agent.AgentProviderKind
import com.huangguo.drama.agent.AgentToolSpec
import com.huangguo.drama.agent.NovelAgentComicToolExecutor
import com.huangguo.drama.agent.NovelAgentComicTools
import com.huangguo.drama.agent.ToolExecutionContext
import com.huangguo.drama.agent.VisionInspectionResult
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** Focused reproductions for generation, resumable paid candidates and Agent result semantics. */
class ComicEngineAuditRegressionTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val json = Json

    private fun saveChapter(
        store: ComicBookStore,
        panels: List<ComicPanel>,
        chapterId: String = "ch"
    ): ComicChapter = store.saveChapter(
        ComicChapter(
            id = chapterId,
            projectId = "p",
            chapterNumber = 1,
            title = "雨夜",
            panels = panels
        )
    )

    private fun visionProfile() = AgentModelProfile(
        id = "vision",
        name = "Vision",
        providerKind = AgentProviderKind.OPENAI_COMPATIBLE,
        baseUrl = "https://vision.example.invalid/v1",
        modelName = "vision-model",
        apiKeyAlias = "vision"
    )

    private fun backend(onReview: () -> VisionInspectionResult) = object : AgentLlmBackend {
        override suspend fun completeWithTools(
            profile: AgentModelProfile,
            apiKey: String,
            messages: List<AgentLlmMessage>,
            tools: List<AgentToolSpec>
        ): AgentLlmTurnResult = error("Unexpected script request")

        override suspend fun inspectImageWithVision(
            profile: AgentModelProfile,
            apiKey: String,
            imageFile: File,
            expectedDescription: String
        ): VisionInspectionResult = onReview()

        override suspend fun inspectImage(
            profile: AgentModelProfile,
            apiKey: String,
            imagePath: String,
            expectedDescription: String
        ): VisionInspectionResult = onReview()
    }

    @Test
    fun candidatesRetryOnlyUnfinishedVisionReviewWithoutRepurchasingImages() = runTest {
        val store = ComicBookStore(tempFolder.root)
        saveChapter(store, listOf(ComicPanel("panel", 0, visualPrompt = "雨中的车站")))
        var draws = 0
        var reviews = 0
        val gate = ComicQualityGate(backend {
            reviews++
            when (reviews) {
                1 -> throw java.io.IOException("temporary review outage")
                else -> VisionInspectionResult(true, 91, "通过")
            }
        })
        var failedSecondDraw = false
        suspend fun generate() = ComicGenerationPipeline(
            ComicBookStore(tempFolder.root),
            panelImageGenerator = { _, _, _, out ->
                draws++
                if (draws == 2 && !failedSecondDraw) {
                    failedSecondDraw = true
                    Result.failure(java.io.IOException("interrupted before the second paid image"))
                } else {
                    Result.success(writeComicTestPng(out, draws))
                }
            }
        ).generatePanelCandidates(
            "p", "ch", "panel", candidateCount = 2, baseSeed = 41L,
            qualityGate = gate, qualityLlmProfile = visionProfile(), qualityApiKey = "test-key"
        )

        val interrupted = runCatching { generate() }.exceptionOrNull()
        assertTrue(interrupted is java.io.IOException)
        assertEquals(2, draws)
        assertEquals(1, reviews)
        val resumeDir = store.candidateResumeDir("p", "ch", "panel")
        assertEquals(1, resumeDir.listFiles()?.count { it.extension == "png" })

        val candidates = generate().panels.single().candidates
        assertEquals("含第二张的首次失败尝试共 3 次绘制，已保存首张不得重绘", 3, draws)
        assertEquals(listOf(138L, 235L), candidates.map { it.seed })
        assertEquals("异常候选必须补检，另一张完成首次质检", 3, reviews)
        assertTrue(candidates.all {
            it.qualityStatus == ComicQualityStatus.VISION_PASSED && it.qualityScore == 91
        })
        assertFalse(store.candidateResumeDir("p", "ch", "panel").exists())
    }

    @Test
    fun completedBatchKeepsCandidatesAvailableForSelectionAndReviewWithoutRedrawing() = runTest {
        val store = ComicBookStore(tempFolder.root)
        saveChapter(store, listOf(ComicPanel("panel", 0, visualPrompt = "雨中的车站")))
        var draws = 0
        var reviews = 0
        val gate = ComicQualityGate(backend {
            if (++reviews == 1) throw java.io.IOException("temporary review outage")
            VisionInspectionResult(true, 91, "通过")
        })
        val pipeline = ComicGenerationPipeline(store, panelImageGenerator = { _, _, _, out ->
            Result.success(writeComicTestPng(out, ++draws))
        })
        val generated = pipeline.generatePanelCandidates(
            "p", "ch", "panel", candidateCount = 2, baseSeed = 41L,
            qualityGate = gate, qualityLlmProfile = visionProfile(), qualityApiKey = "test-key"
        )
        val candidates = generated.panels.single().candidates
        assertEquals(2, candidates.size)
        val pending = candidates.single { it.qualityStatus == ComicQualityStatus.VISION_ERROR }
        val selected = checkNotNull(store.selectPanelCandidate("p", "ch", "panel", pending.id, generated))
        val checked = pipeline.renderChapterPanels(
            "p", "ch", qualityGate = gate, qualityLlmProfile = visionProfile(), qualityApiKey = "test-key",
            inspectExistingOnly = true, panelIds = setOf("panel"), expectedChapter = selected
        )
        val reviewed = checked.panels.single()
        assertEquals(pending.imagePath, reviewed.imagePath)
        assertEquals(ComicQualityStatus.VISION_PASSED, reviewed.qualityStatus)
        val other = candidates.single { it.id != pending.id }
        assertEquals(other, reviewed.candidates.single { it.id == other.id })
        val switched = checkNotNull(store.selectPanelCandidate("p", "ch", "panel", other.id, checked))
        val restored = checkNotNull(store.selectPanelCandidate("p", "ch", "panel", pending.id, switched))
        assertEquals(ComicQualityStatus.VISION_PASSED, restored.panels.single().qualityStatus)
        assertEquals(91, restored.panels.single().qualityScore)
        assertEquals(2, draws)
        assertEquals(3, reviews)

        val report = ComicPanelQualityReport("panel", 0, false, 25, "人物不符", status = ComicQualityStatus.VISION_FAILED)
        val saved = store.saveQualityReports(restored, mapOf("panel" to report))
        val rescored = saved.panels.single().candidates.single { it.id == pending.id }
        assertEquals(ComicQualityStatus.VISION_FAILED, rescored.qualityStatus)
        assertEquals(25, rescored.qualityScore)
        assertEquals("人物不符", rescored.summary)
    }

    @Test
    fun agentBatchRenderDoesNotReportSuccessWhenAnySelectedPanelFailed() = runTest {
        val store = ComicBookStore(tempFolder.root)
        saveChapter(
            store,
            listOf(
                ComicPanel("ok", 0, visualPrompt = "路灯"),
                ComicPanel("bad", 1, visualPrompt = "雨夜"),
                ComicPanel("also_ok", 2, visualPrompt = "车站")
            )
        )
        val pipeline = ComicGenerationPipeline(
            store,
            panelImageGenerator = { panel, _, _, out ->
                if (panel.id == "bad") Result.failure(java.io.IOException("provider rejected image"))
                else Result.success(writeComicTestPng(out))
            }
        )
        val executor = NovelAgentComicToolExecutor(null, null, store, pipeline)
        val context = ToolExecutionContext(
            sessionId = "audit",
            projectId = "p",
            approvalPolicy = AgentApprovalPolicy(),
            spentCny = 0.0
        )

        val result = executor.execute(
            NovelAgentComicTools.TOOL_RENDER_COMIC_PANELS,
            """{"chapter_id":"ch","max_concurrency":1}""",
            context
        )
        val payload = json.parseToJsonElement(result.payloadJson).jsonObject
        assertEquals(2, payload.getValue("ready_panel_count").jsonPrimitive.intOrNull)
        assertEquals(1, payload.getValue("failed_panel_count").jsonPrimitive.intOrNull)
        assertFalse("有失败格时必须让上层保留并处理部分失败，不能宣告整体成功", result.ok)
        assertTrue(result.summary.contains("失败 1 格"))
        assertEquals(2, result.artifactPaths.size)
    }
}
