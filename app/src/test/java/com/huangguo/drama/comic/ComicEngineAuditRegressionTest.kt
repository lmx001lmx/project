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
    fun observationsReachTheNextAppearanceWithoutImageReferencesAndStopAtSceneChanges() = runTest {
        val store = ComicBookStore(tempFolder.root)
        val first = ComicPanel("first", 0, visualPrompt = "候车", sceneName = "车站", characterNames = listOf("林"))
        val next = first.copy(id = "next", panelIndex = 2)
        val separate = first.copy(id = "separate", panelIndex = 3, sceneName = "学校")
        saveChapter(store, listOf(first, first.copy(id = "cutaway", panelIndex = 1, characterNames = listOf("陈")),
            next, separate, first.copy(id = "return", panelIndex = 4)))
        ComicBibleStore(tempFolder.root).saveBible(ComicBibleState("p", usePreviousPanel = false, maxReferenceImages = 0))
        val observation = com.huangguo.drama.domain.model.CharacterSceneState("林", pose = "坐下", dishevelment = "")
        val gate = ComicQualityGate(backend { VisionInspectionResult(true, 95, "通过", observedStates = listOf(observation)) })
        val started = kotlinx.coroutines.CompletableDeferred<Unit>()
        val pipeline = ComicGenerationPipeline(store, panelImageGenerator = { panel, _, _, out ->
            if (panel.id == "first") {
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default.limitedParallelism(1)) {
                    kotlinx.coroutines.withTimeout(5000) { started.await() }
                }
            }
            if (panel.id == "return") started.complete(Unit)
            Result.success(writeComicTestPng(out, panel.panelIndex + 1))
        })
        val result = pipeline.renderChapterPanels(
            "p", "ch", maxConcurrency = 2, qualityGate = gate, qualityLlmProfile = visionProfile(),
            qualityApiKey = "test-key", panelIds = setOf("first", "next", "return")
        ).panels.associateBy { it.id }
        assertTrue(started.isCompleted)
        assertEquals("坐下", result.getValue("next").plannedStates.single().pose)
        assertEquals("", result.getValue("return").plannedStates.single().pose)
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

        val partial = generate()
        assertEquals(2, draws)
        assertEquals(1, reviews)
        val resumeDir = store.candidateResumeDir("p", "ch", "panel")
        assertEquals(1, resumeDir.listFiles()?.count { it.extension == "png" })
        assertEquals(1, partial.panels.single().candidates.size)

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
    fun deferredChapterIsNotCompletedAndOnlyItRunsAgain() = runTest {
        val file = File(tempFolder.root, "partial.json")
        val inputs = listOf(ComicBatchChapterInput(1, "雨夜", "车站"), ComicBatchChapterInput(2, "清晨", "街道"))
        val finished = mutableSetOf<String>()
        fun coordinator() = ComicBatchCoordinator(manifestFile = file)
        val first = coordinator().runBatchChapters(inputs) { input, _ ->
            if (input.chapterNumber == 1) null else input.chapterId.also { finished.add(it) }
        }
        assertEquals(1, first.completedChapters)
        assertEquals(1, first.skippedChapters)
        assertEquals(finished.toList(), first.completedChapterIds)
        val attempts = mutableListOf<Int>()
        val resumed = coordinator().runBatchChapters(inputs) { input, _ ->
            attempts += input.chapterNumber
            input.chapterId.also { finished.add(it) }
        }
        assertEquals(listOf(1), attempts)
        assertEquals(2, resumed.completedChapters)
    }

    @Test
    fun failedRedrawAndHistoryRestoreKeepReviewBoundToTheSelectedArtwork() {
        val store = ComicBookStore(tempFolder.root)
        val first = writeComicTestPng(File(tempFolder.root, "first.png"), 1)
        val second = writeComicTestPng(File(tempFolder.root, "second.png"), 2)
        val report = ComicPanelQualityReport("panel", 0, true, 93, "通过", status = ComicQualityStatus.VISION_PASSED,
            observedStates = listOf(com.huangguo.drama.domain.model.CharacterSceneState("林", pose = "站立")))
        val chosen = ComicPanelCandidate("first", first.absolutePath, seed = 17L, qualityScore = report.score,
            qualityStatus = report.status, actualModelName = "backup", routeReason = "MODERATION_FALLBACK", review = report)
        val other = ComicPanelCandidate("second", second.absolutePath, seed = 21L)
        saveChapter(store, listOf(ComicPanel("panel", 0, visualPrompt = "车站", candidates = listOf(chosen, other))))
        store.selectPanelCandidate("p", "ch", "panel", chosen.id)
        val task = store.beginTask("p", "ch")
        try {
            val original = checkNotNull(task.initial).panels.single()
            val failed = original.copy(status = ComicPanelStatus.FAILED, imagePath = "", failureReason = "画幅不符",
                recheckResult = report.copy(passed = false, score = 20, status = ComicQualityStatus.VISION_FAILED))
            val kept = store.commitPanel(task, original, failed)
            assertEquals(report, kept.recheckResult)
            assertEquals("画幅不符", kept.failureReason)
        } finally {
            store.finishTask(task)
        }
        val switched = checkNotNull(store.selectPanelCandidate("p", "ch", "panel", other.id))
        val restored = checkNotNull(store.revertPanelRevision("p", "ch", "panel", chosen.imagePath, switched)).panels.single()
        assertEquals(chosen.actualModelName, restored.actualModelName)
        assertEquals(chosen.routeReason, restored.routeReason)
        assertEquals(chosen.seed, restored.seed)
        assertEquals(report, restored.recheckResult)
        assertEquals(report.observedStates, restored.observedStates)
        assertEquals(report.score, restored.qualityScore)
        assertEquals(other.imagePath, checkNotNull(store.undoChapter("p", "ch")).panels.single().imagePath)
    }

    @Test
    fun failedFirstDrawingRetainsTheAttemptedRouteWithoutAnImage() {
        val store = ComicBookStore(tempFolder.root)
        saveChapter(store, listOf(ComicPanel("panel", 0, visualPrompt = "车站")))
        val task = store.beginTask("p", "ch")
        try {
            val original = checkNotNull(task.initial).panels.single()
            store.commitPanel(task, original, original.copy(status = ComicPanelStatus.FAILED,
                failureReason = "content_policy_violation", actualModelName = "backup", routeReason = "MODERATION_FALLBACK"))
        } finally {
            store.finishTask(task)
        }
        val saved = checkNotNull(store.loadChapter("p", "ch")).panels.single()
        assertEquals("backup", saved.actualModelName)
        assertEquals("MODERATION_FALLBACK", saved.routeReason)
        assertTrue(saved.imagePath.isBlank())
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

        val observations = listOf(com.huangguo.drama.domain.model.CharacterSceneState("林", pose = "站立"))
        val report = ComicPanelQualityReport("panel", 0, false, 25, "人物不符", status = ComicQualityStatus.VISION_FAILED,
            observedStates = observations)
        val saved = store.saveQualityReports(restored, mapOf("panel" to report))
        assertEquals(observations, saved.panels.single().observedStates)
        assertEquals(report, saved.panels.single().candidates.single { it.id == pending.id }.review)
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
