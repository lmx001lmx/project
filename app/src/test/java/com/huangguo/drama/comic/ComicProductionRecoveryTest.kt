package com.huangguo.drama.comic

import com.huangguo.drama.agent.AgentLlmBackend
import com.huangguo.drama.agent.AgentLlmMessage
import com.huangguo.drama.agent.AgentLlmTurnResult
import com.huangguo.drama.agent.AgentModelProfile
import com.huangguo.drama.agent.AgentProviderKind
import com.huangguo.drama.agent.AgentToolSpec
import com.huangguo.drama.agent.VisionInspectionResult
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class ComicProductionRecoveryTest {
    @get:Rule val tmp = TemporaryFolder()
    private val store by lazy { ComicBookStore(tmp.root) }
    private val profile = AgentModelProfile("v", "视觉", AgentProviderKind.OPENAI_COMPATIBLE, "https://vision.invalid", "test", "alias")
    private val panel = ComicPanel("p", 0, visualPrompt = "推门", sceneName = "门厅", characterNames = listOf("甲"))
    private val chapter = ComicChapter("c", "project", 1, "开场", panels = listOf(panel), mixedAspectRequested = true)
    private val meta = ComicBatchJobMetadata(projectId = "project")
    private val input = ComicBatchChapterInput(1, "开场", "甲推门。", "c")
    private fun png(name: String) = writeComicTestPng(File(tmp.root, name)).absolutePath
    private fun drawing() = panel.copy(imagePath = png("old.png"), status = ComicPanelStatus.READY, usedRemote = true)

    private abstract class Vision : AgentLlmBackend {
        override suspend fun completeWithTools(profile: AgentModelProfile, apiKey: String,
            messages: List<AgentLlmMessage>, tools: List<AgentToolSpec>): AgentLlmTurnResult = error("unexpected script")
        override suspend fun inspectImageWithVision(profile: AgentModelProfile, apiKey: String,
            imageFile: File, expectedDescription: String): VisionInspectionResult = error("unexpected single-image review")
    }

    @Test fun batchReviewUsesProjectReferencesBeforeCompositionWithoutRedrawing() = runTest {
        ComicBibleStore(tmp.root).saveBible(ComicBibleState("project", compareVisionReferences = true))
        val source = drawing().copy(qualityStatus = ComicQualityStatus.VISION_ERROR)
        store.saveChapter(chapter.copy(panels = listOf(source), enableQualityGate = true))
        val context = ComicCreationContextMaps(characterPortraitMap = mapOf("甲" to "https://test.invalid/actor"),
            sceneReferenceMap = mapOf("门厅" to "https://test.invalid/scene"))
        val comparisons = mutableListOf<List<String>>()
        val gate = ComicQualityGate(object : Vision() {
            override suspend fun compareComicImages(profile: AgentModelProfile, apiKey: String, imagePath: String,
                expectedDescription: String, referencePaths: List<String>): VisionInspectionResult {
                comparisons += referencePaths
                return VisionInspectionResult(true, 96, "一致")
            }
        })
        val pipeline = ComicGenerationPipeline(store, panelImageGenerator = { _, _, _, _ -> error("unexpected draw") })
        // Stop before Android page rendering. Only the existing image should be inspected.
        val stop = IllegalStateException("checked")
        val result = runCatching {
            pipeline.executeBatchChapterLifecycle("project", input, meta.copy(enableQualityGate = true),
                emptyList(), emptyList(), context, null, profile to "test", gate, 0.15, "mock", "", {},
                onChapterUpdated = { if (it.panels.single().qualityStatus == ComicQualityStatus.VISION_PASSED) throw stop }
            ) { tool, _, _, _, block ->
                assertEquals("inspect_comic_quality", tool)
                block()
            }
        }
        assertEquals(stop, result.exceptionOrNull())
        assertEquals(listOf(listOf("https://test.invalid/actor", "https://test.invalid/scene")), comparisons)
        assertEquals(source.imagePath, store.loadChapter("project", "c")!!.panels.single().imagePath)
    }

    @Test fun failedRepairKeepsThePublishedRevisionSeedPromptAndFirstDrawing() = runTest {
        store.saveChapter(chapter)
        val gate = ComicQualityGate(object : Vision() {
            override suspend fun inspectImageWithVision(profile: AgentModelProfile, apiKey: String,
                imageFile: File, expectedDescription: String) = VisionInspectionResult(false, 30, "多余手臂")
        })
        val pipeline = ComicGenerationPipeline(store, panelImageGenerator = { p, _, _, out ->
            Result.success(writeComicTestPng(out, p.revision))
        })
        pipeline.renderChapterPanels("project", "c", seed = 123L, qualityGate = gate, qualityLlmProfile = profile,
            qualityApiKey = "test", autoHealFailedPanels = true)
        val saved = store.loadChapter("project", "c")!!.panels.single()
        assertEquals(ComicPanelStatus.FAILED, saved.status)
        assertEquals(2, saved.revision)
        assertEquals(123L, saved.seed)
        assertEquals(panel.visualPrompt, saved.recheckResult?.originalVisualPrompt)
        assertEquals(saved.repairPrompt, saved.visualPrompt)
        assertTrue(saved.visualPrompt.contains("肩、肘、腕"))
        fun marker(path: String) = (readComicTestImage(File(path)).getRGB(0, 0) shr 16) and 255
        assertEquals(2, marker(saved.imagePath))
        assertEquals(1, marker(saved.historyImagePaths.single()))
    }

    @Test fun candidateSelectionAndUndoFollowTheCurrentTailWithoutReplacingManualAnchors() {
        val chosen = png("chosen.png")
        val initial = drawing().copy(candidates = listOf(ComicPanelCandidate("pick", chosen)))
        val first = chapter.copy(panels = listOf(initial))
        store.saveChapter(first.copy(endSnapshot = ComicContinuity.buildChapterEndSnapshot(first)))
        val updated = store.selectPanelCandidate("project", "c", "p", "pick")!!
        assertEquals(chosen, updated.endSnapshot?.anchorImagePath)
        assertEquals(chosen, ComicContinuity.resolveAnchorImagePath(updated))
        val restored = store.undoChapter("project", "c")!!
        assertEquals(initial.imagePath, ComicContinuity.resolveAnchorImagePath(restored))
        val manual = restored.endSnapshot!!.copy(manuallyEdited = true, sceneName = "自定")
        store.updateEndSnapshot(restored, manual)
        val changed = store.selectPanelCandidate("project", "c", "p", "pick")!!
        assertEquals(manual, changed.endSnapshot)
        assertEquals(initial.imagePath, ComicContinuity.resolveAnchorImagePath(changed))
    }

    @Test fun partialDrawingDoesNotPairTheOpeningImageWithAnUnfinishedEnding() = runTest {
        val end = panel.copy(id = "end", panelIndex = 1, sceneName = "渡口")
        store.saveChapter(chapter.copy(panels = listOf(panel, end)))
        val pipeline = ComicGenerationPipeline(store, panelImageGenerator = { _, _, _, out -> Result.success(writeComicTestPng(out)) })
        val partial = pipeline.renderChapterPanels("project", "c", panelIds = setOf("p"))
        assertNull(partial.endSnapshot)
        val stale = partial.copy(endSnapshot = ComicChapterEndSnapshot(sceneName = "渡口", anchorPanelId = "p",
            anchorImagePath = partial.panels.first().imagePath))
        val next = chapter.copy(id = "next", chapterNumber = 2, panels = listOf(panel.copy(sceneName = "渡口")))
        val refs = ComicBibleState("project", useCrossChapterReference = true).referencesFor(next, next.panels.single(), stale)
        assertTrue(refs.bindings.none { it.kind == ComicReferenceKind.CROSS_CHAPTER })
        assertTrue(refs.instructions.none { it.contains("渡口") })
    }

    @Test fun resumeRequiresBodyCoverAndUniqueFilesAndOnlyRecomposesInvalidCache() = runTest {
        val body = png("body.png")
        val good = chapter.copy(panels = listOf(drawing()), includeCoverPage = true, exportedCoverPath = png("cover.png"),
            exportedStripPaths = listOf(body), exportedVersion = chapter.contentVersion)
        fun done(c: ComicChapter) = ComicGenerationPipeline.isBatchChapterComplete(c, meta, null, null)
        assertTrue(done(good))
        assertFalse(done(good.copy(exportedCoverPath = "")))
        assertFalse(done(good.copy(exportedStripPaths = listOf(body, body))))
        val coverOnly = good.copy(exportedStripPaths = emptyList())
        assertFalse(done(coverOnly))
        store.saveChapter(coverOnly)
        val pipeline = ComicGenerationPipeline(store, panelImageGenerator = { _, _, _, _ -> error("unexpected draw") })
        val stop = IllegalStateException("composition reached")
        val result = runCatching {
            pipeline.executeBatchChapterLifecycle("project", input, meta, emptyList(), emptyList(), ComicCreationContextMaps(),
                null, null, null, 0.15, "mock", "", { if (it.contains("合成")) throw stop }
            ) { _, _, _, _, _ -> error("unexpected paid call") }
        }
        assertEquals(stop, result.exceptionOrNull())
    }
}
