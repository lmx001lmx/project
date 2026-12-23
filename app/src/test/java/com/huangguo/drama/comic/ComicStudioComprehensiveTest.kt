package com.huangguo.drama.comic

import com.huangguo.drama.agent.AgentLlmBackend
import com.huangguo.drama.agent.AgentLlmTurnResult
import com.huangguo.drama.data.remote.comicImageSize
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.SceneAsset
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/**
 * 覆盖所有 P0/P1 修复及阶段 1-3 新特性的综合单元测试。
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ComicStudioComprehensiveTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun validPngFile(file: File, seedByte: Int = 1): File = writeComicTestPng(file, seedByte)

    @Test
    fun p0_01_batchCoordinatorSupportsSuspendCallbacks() = runBlocking {
        val observedStages = mutableListOf<Pair<Int, String>>()
        val coordinator = ComicBatchCoordinator()
        val inputs = listOf(ComicBatchChapterInput(1, "序章", "对白：「出发吧。」"))
        val result = coordinator.runBatchChapters(
            chapters = inputs,
            onStageUpdate = { ch, msg ->
                delay(5)
                observedStages += ch to msg
            }
        ) { input, reportStage ->
            delay(5)
            reportStage("适配中")
            "ch_${input.chapterNumber}"
        }
        assertEquals(1, result.completedChapters)
        assertTrue(observedStages.any { it.second == "适配中" })
    }

    @Test
    fun p0_02_and_p1_05_batchChapterCompletenessAndActiveManifestGuard() = runBlocking {
        val store = ComicBookStore(tempFolder.root)
        val img = validPngFile(File(tempFolder.root, "panel.png"))
        val strip = validPngFile(File(tempFolder.root, "strip.png"))
        val meta = ComicBatchJobMetadata(
            projectId = "p1",
            format = ComicFormat.WEBTOON_STRIP,
            artStyle = ComicArtStyle.MANHWA_PAINTED,
            aspectOverride = ComicPanelAspect.WIDE_16_9,
            enableQualityGate = true,
            maxBudgetCny = 5.0
        )

        val chapterWithNeedsRedraw = ComicChapter(
            id = "ch1",
            projectId = "p1",
            chapterNumber = 1,
            title = "一",
            enableQualityGate = true,
            panels = listOf(
                ComicPanel(
                    id = "p1",
                    panelIndex = 0,
                    visualPrompt = "prompt",
                    imagePath = img.absolutePath,
                    status = ComicPanelStatus.READY,
                    qualityStatus = ComicQualityStatus.VISION_PASSED,
                    qualityScore = ComicQualityGate.DEFAULT_PASS_THRESHOLD,
                    needsRedraw = true
                )
            ),
            exportedStripPaths = listOf(strip.absolutePath),
            contentVersion = 1,
            exportedVersion = 1
        )
        assertFalse(ComicGenerationPipeline.isBatchChapterComplete(chapterWithNeedsRedraw, meta, null, null))

        val cleanChapter = chapterWithNeedsRedraw.copy(
            panels = listOf(chapterWithNeedsRedraw.panels.single().copy(needsRedraw = false))
        )
        assertTrue(ComicGenerationPipeline.isBatchChapterComplete(cleanChapter, meta, null, null))
        val lowScore = cleanChapter.copy(panels = cleanChapter.panels.map { it.copy(qualityScore = 71) })
        assertFalse(ComicGenerationPipeline.isBatchChapterComplete(lowScore, meta, null, null))
        assertTrue(ComicBookPlanner.buildProjectQualityReport("p1", listOf(lowScore)).problemItems.isNotEmpty())
        val lowPanel = lowScore.panels.single()
        assertTrue(lowPanel.hasReadableImage())
        assertFalse(lowPanel.isUsable())
        assertEquals(ComicRetryCategory.PENDING_REVIEW, lowPanel.retryCategory())
        assertTrue(comicCandidateQualityLabel(lowPanel.qualityStatus, lowPanel.qualityScore).contains("待复核"))
        val findings = ComicPublishPreflightChecker.checkChapters(listOf(lowScore.copy(enableQualityGate = false)))
        assertTrue(findings.any { it.code == "UNCHECKED_QUALITY" })
        assertFalse(findings.any { it.code == "MISSING_PANEL_IMAGE" })

        val draftMeta = meta.copy(draftOnly = true)
        val optKeyNormal = ComicBatchCoordinator.optionsKey(meta)
        val optKeyDraft = ComicBatchCoordinator.optionsKey(draftMeta)
        assertTrue(optKeyNormal != optKeyDraft)

        // Active manifest guard blocks listing/discard
        val manifest = ComicBatchCoordinator.prepareBatchManifestFile(
            filesDir = tempFolder.root,
            legacyFile = File(tempFolder.root, "comic_batches/p1_legacy.json"),
            metadata = meta.copy(chapters = listOf(ComicBatchChapterInput(1, "一", "内容")))
        )
        val activeSet = setOf(manifest.canonicalPath)
        assertTrue(ComicBatchCoordinator.listIncompleteBatches(tempFolder.root, "p1", activeSet).isEmpty())
        assertFalse(ComicBatchCoordinator.discardBatchManifest(tempFolder.root, manifest, activeSet))
        assertTrue(ComicBatchCoordinator.discardBatchManifest(tempFolder.root, manifest, emptySet()))

        // Incomplete chapter in executeBatchChapterLifecycle must throw instead of silently completing
        val failingPipeline = ComicGenerationPipeline(
            comicStore = store,
            panelImageGenerator = { _, _, _, out -> Result.success(validPngFile(out)) }
        )
        val throwingPipeline = ComicGenerationPipeline(
            comicStore = store,
            panelImageGenerator = { _, _, _, _ -> Result.failure(IllegalStateException("img fail")) }
        )
        var failed = false
        try {
            throwingPipeline.executeBatchChapterLifecycle(
                projectId = "p1",
                input = ComicBatchChapterInput(2, "二", "「你好。」"),
                meta = meta.copy(enableQualityGate = false, draftOnly = false),
                characters = emptyList(),
                scenes = emptyList(),
                creationCtx = ComicCreationContextMaps(),
                scriptSlot = null,
                visionSlot = null,
                gate = null,
                imageCostCny = 0.15,
                modelDisplayLabel = "mock",
                previousContinuity = "",
                reportStage = {}
            ) { _, _, _, _, block -> block() }
        } catch (_: IllegalStateException) {
            failed = true
        }
        assertTrue("Expected failed panels to abort chapter completion", failed)
        assertNotNull(failingPipeline)
    }

    @Test
    fun p1_04_selectedCharactersNullVsEmptyList() = runBlocking {
        val chars = listOf(
            CharacterAsset(id = "c1", projectId = "p", name = "主角", roleTag = "主角", appearancePrompt = "黑发", wardrobePrompt = "风衣", referenceImageUrl = "/a.png"),
            CharacterAsset(id = "c2", projectId = "p", name = "配角", roleTag = "配角", appearancePrompt = "白发", wardrobePrompt = "校服", referenceImageUrl = "/b.png")
        )
        val allCtx = ComicGenerationPipeline.buildCreationContextMaps(chars, emptyList(), null)
        assertEquals(2, allCtx.characterPortraitMap.size)

        val zeroCtx = ComicGenerationPipeline.buildCreationContextMaps(chars, emptyList(), emptyList())
        assertTrue("Deselected all should yield 0 portraits", zeroCtx.characterPortraitMap.isEmpty())
        assertTrue("Deselected all should yield 0 anchors", zeroCtx.characterAppearanceAnchors.isEmpty())

        val filtered = ComicGenerationPipeline.filterCharactersForComic(chars, emptyList())
        assertTrue(filtered.isEmpty())
    }

    @Test
    fun p1_06_mergeEditorDraftUpdatesPromptAndMarksNeedsRedraw() {
        val expected = ComicPanel(
            id = "p1",
            panelIndex = 0,
            visualPrompt = "旧画面",
            imagePath = "/tmp/old.png",
            status = ComicPanelStatus.READY
        )
        val draft = expected.copy(visualPrompt = "新画面描述")
        val merged = expected.mergeEditorDraft(expected, draft)
        assertEquals("新画面描述", merged.visualPrompt)
        assertTrue("Modifying prompt on ready panel must set needsRedraw", merged.needsRedraw)
    }

    @Test
    fun stage1_splitMergeSelectiveRenderAndFidelityRepairAndUltraLongSplit() = runBlocking {
        val store = ComicBookStore(tempFolder.root)
        val pipeline = ComicGenerationPipeline(
            comicStore = store,
            panelImageGenerator = { _, _, _, out -> Result.success(validPngFile(out)) }
        )

        // 03: Ultra-long chapter > 18k chars splits cleanly without breaking quotes
        val quote = "「这一句绝对不能从中间被强行截断！」主角高声喊道。"
        val unit = "${"雨夜漫长，霓虹微光倒映在石板路上。".repeat(25)}$quote\n"
        val ultraLong = unit.repeat(90)
        val parts = ComicScriptAdapter.splitUltraLongChapterIntoEpisodes(12, "长章", ultraLong, maxEpisodeChars = 18_000)
        assertTrue("Should split into multiple sub-episodes", parts.size >= 2)
        assertEquals(ultraLong.count { !it.isWhitespace() }, parts.sumOf { p -> p.text.count { !it.isWhitespace() } })
        assertTrue(parts.first().displayLabel.startsWith("第 12-1 话"))

        // 01: Adapt -> Draft only (no render) -> Split & Merge -> Selective Render 1 panel
        val novel = "沈砚冷笑道：「你终于来了。」\n林晚回道：「我一直在等你。」"
        val ch = pipeline.adaptChapter("p_stage1", "ch_s1", "试炼", novel)
        val p1 = ch.panels.first()
        val split = store.splitPanel("p_stage1", "ch_s1", p1.id, ch)!!
        assertEquals(ch.panels.size + 1, split.panels.size)
        val merged = store.mergeAdjacentPanels("p_stage1", "ch_s1", split.panels[0].id, split.panels[1].id, split)!!
        assertEquals(ch.panels.size, merged.panels.size)

        val selectiveRendered = pipeline.renderChapterPanels(
            projectId = "p_stage1",
            chapterId = "ch_s1",
            panelIds = setOf(merged.panels.first().id)
        )
        assertEquals(ComicPanelStatus.READY, selectiveRendered.panels.first().status)
        if (selectiveRendered.panels.size > 1) {
            assertEquals(ComicPanelStatus.PENDING, selectiveRendered.panels[1].status)
        }

        // 02: Fidelity detects wrong speaker and missing dialogue, then auto-repairs
        val badChapter = ComicChapter(
            id = "ch_fid",
            projectId = "p_stage1",
            chapterNumber = 1,
            title = "错位测试",
            sourceNovelText = novel,
            panels = listOf(
                ComicPanel(
                    id = "fp1",
                    panelIndex = 0,
                    visualPrompt = "两人站立",
                    bubbles = listOf(
                        ComicSpeechBubble("b1", speaker = "林晚", text = "你终于来了。")
                    )
                )
            )
        )
        store.saveChapter(badChapter)
        val report = ComicScriptAdapter.evaluateDialogueCoverage(novel, badChapter)
        assertTrue(report.issues.any { it.kind == ComicFidelityIssueKind.WRONG_SPEAKER })
        assertTrue(report.issues.any { it.kind == ComicFidelityIssueKind.MISSING_DIALOGUE })

        val speakerIssue = report.issues.first { it.kind == ComicFidelityIssueKind.WRONG_SPEAKER }
        val fixedSpeaker = store.repairFidelityIssue("p_stage1", "ch_fid", speakerIssue)!!
        val missingIssue = fixedSpeaker.fidelityReport!!.issues.first { it.kind == ComicFidelityIssueKind.MISSING_DIALOGUE }
        val fullyFixed = store.repairFidelityIssue("p_stage1", "ch_fid", missingIssue)!!
        assertEquals(1.0f, fullyFixed.fidelityReport!!.coverageRatio, 0.001f)
    }

    @Test
    fun stage1_04_and_stage2_bibleCandidatesInpaintUndoRedoAspect() = runBlocking {
        // 04: ComicBibleStore
        val bibleStore = ComicBibleStore(tempFolder.root)
        val charImg = validPngFile(File(tempFolder.root, "char_front.png"))
        val bible = ComicBibleState(
            projectId = "p_s2",
            seriesSeed = 777L,
            characters = listOf(
                ComicCharacterBibleEntry(
                    characterName = "沈砚",
                    hairSpec = "黑色碎发",
                    eyeSpec = "冷灰瞳孔",
                    activeOutfitId = "o1",
                    outfits = listOf(ComicCharacterOutfit("o1", "战损风衣", "破损玄色风衣")),
                    frontPortraitPath = charImg.absolutePath,
                    pinnedSeed = 888L
                )
            )
        )
        bibleStore.saveBible(bible)
        assertTrue(charImg.canonicalPath in bibleStore.allProtectedCanonicalPaths("p_s2"))

        val mergedCtx = ComicBibleStore.mergeCreationContext(ComicCreationContextMaps(), bible)
        assertEquals(charImg.absolutePath, mergedCtx.characterPortraitMap["沈砚"])
        assertEquals(888L, mergedCtx.characterSeedMap["沈砚"])
        assertTrue(mergedCtx.characterAppearanceAnchors["沈砚"].orEmpty().contains("破损玄色风衣"))

        // 06 & 07 & 08: Default aspect 16:9 + 21:9 imageSize + Multi-candidates + Undo/Redo
        assertEquals(ComicPanelAspect.WIDE_16_9, ComicPanel(id = "x", panelIndex = 0, visualPrompt = "v").aspect)
        assertEquals("1344x576", comicImageSize(ComicPanelAspect.ULTRAWIDE_21_9.ratioLabel))

        val store = ComicBookStore(tempFolder.root)
        val seenSeeds = mutableListOf<Long?>()
        val pipeline = ComicGenerationPipeline(
            comicStore = store,
            seededGenerator = PanelImageGenerator { _, _, _, out, seed ->
                seenSeeds += seed
                Result.success(validPngFile(out, seedByte = (seed?.toInt() ?: 1)))
            }
        )

        val baseImg = validPngFile(File(tempFolder.root, "base_p1.png"))
        val ch = ComicChapter(
            id = "ch_s2",
            projectId = "p_s2",
            chapterNumber = 1,
            title = "精修",
            panels = listOf(
                ComicPanel(
                    id = "p1",
                    panelIndex = 0,
                    visualPrompt = "沈砚持剑站立",
                    characterNames = listOf("沈砚"),
                    imagePath = baseImg.absolutePath,
                    status = ComicPanelStatus.READY,
                    bubbles = listOf(
                        ComicSpeechBubble("b1", speaker = "A", text = "这是一段用来检测跨页溢出的长对话文本".repeat(4), fontScale = 1.4f)
                    )
                )
            )
        )
        store.saveChapter(ch)

        // Generate 3 candidates & promote one
        val withCandidates = pipeline.generatePanelCandidates("p_s2", "ch_s2", "p1", candidateCount = 3)
        assertEquals(3, withCandidates.panels.first().candidates.size)
        assertEquals(listOf(888L + 97L, 888L + 194L, 888L + 291L), seenSeeds.mapNotNull { it }.sorted())

        val chosenCandId = withCandidates.panels.first().candidates.first().id
        val promoted = store.selectPanelCandidate("p_s2", "ch_s2", "p1", chosenCandId)!!
        assertEquals(2, promoted.panels.first().revision)
        assertTrue(store.canUndo("p_s2", "ch_s2"))

        // Region inpaint preserves history & bumps revision
        val maskFile = validPngFile(File(tempFolder.root, "mask.png"))
        val inpainted = pipeline.generatePanelRegionEdit("p_s2", "ch_s2", "p1", "修正左手五指", maskFile)
        assertEquals(3, inpainted.panels.first().revision)
        assertTrue(inpainted.panels.first().historyImagePaths.isNotEmpty())

        // Aspect switch + Apply Bubble Style + Undo/Redo restore
        val switchedAspect = store.updateChapterAspect("p_s2", "ch_s2", ComicPanelAspect.ULTRAWIDE_21_9)!!
        assertEquals(ComicPanelAspect.ULTRAWIDE_21_9, switchedAspect.defaultAspect)
        val undone = store.undoChapter("p_s2", "ch_s2")!!
        assertEquals(ComicPanelAspect.WIDE_16_9, undone.defaultAspect)
        assertTrue(store.canRedo("p_s2", "ch_s2"))
        val redone = store.redoChapter("p_s2", "ch_s2")!!
        assertEquals(ComicPanelAspect.ULTRAWIDE_21_9, redone.defaultAspect)

        // Typography linter flags overflow
        val warnings = ComicLayoutEngine.inspectBubbleTypographyAndCollisions(inpainted)
        assertTrue(warnings.any { it.issueType == "TEXT_OVERFLOW" })
    }

    @Test
    fun stage3_bookPlanPreflightAndEditableBundleImportWithZipSlipGuard() {
        val store = ComicBookStore(tempFolder.root)
        val pImg = validPngFile(File(tempFolder.root, "p1.png"), seedByte = 2)
        val pImgSame = validPngFile(File(tempFolder.root, "p2.png"), seedByte = 2)
        val ch = ComicChapter(
            id = "ch1",
            projectId = "proj_stage3",
            chapterNumber = 1,
            title = "第一话",
            panels = listOf(
                ComicPanel(id = "p1", panelIndex = 0, visualPrompt = "a", imagePath = pImg.absolutePath, status = ComicPanelStatus.READY),
                ComicPanel(id = "p2", panelIndex = 1, visualPrompt = "b", imagePath = pImgSame.absolutePath, status = ComicPanelStatus.READY, needsRedraw = true)
            )
        )
        store.saveChapter(ch)

        val eps = listOf(
            Episode(id = "e1", projectId = "proj_stage3", episodeNumber = 1, title = "第一章", synopsis = "开篇", sourceNovelText = "内容"),
            Episode(id = "e2", projectId = "proj_stage3", episodeNumber = 2, title = "第二章", synopsis = "推进", sourceNovelText = "很多内容".repeat(400))
        )
        val plan = ComicBookPlanner.buildBookProductionPlan("proj_stage3", eps, listOf(ch))
        assertEquals(2, plan.totalBookEpisodes)
        assertEquals(2, plan.pendingEpisodes) // ch1 has needsRedraw=true so pending

        val qReport = ComicBookPlanner.buildProjectQualityReport("proj_stage3", listOf(ch))
        assertEquals(1, qReport.readyPanels)
        assertEquals(1, qReport.problemItems.size)

        val findings = ComicPublishPreflightChecker.checkChapters(listOf(ch))
        assertTrue(findings.any { it.code == "PENDING_REDRAW_PROMPT" })
        assertTrue(findings.any { it.code == "CONSECUTIVE_DUPLICATE_IMAGE" })

        val bundleFile = File(tempFolder.root, "export.hgcomic.zip")
        ComicPublishExporter.exportEditableProjectBundle("proj_stage3", store, bundleFile)
        assertTrue(bundleFile.isFile)
        ZipFile(bundleFile).use { zf ->
            assertNotNull(zf.getEntry("chapters.json"))
        }

        val importedCount = ComicPublishExporter.importEditableProjectBundle(bundleFile, "proj_imported", store)
        assertEquals(1, importedCount)
        assertEquals(1, store.listChapters("proj_imported").size)

        // Verify ZIP-Slip path traversal in bundle is blocked
        val evilZip = File(tempFolder.root, "evil.hgcomic.zip")
        ZipOutputStream(FileOutputStream(evilZip)).use { zip ->
            zip.putNextEntry(ZipEntry("../../outside.txt"))
            zip.write("evil".toByteArray())
            zip.closeEntry()
        }
        var blocked = false
        try {
            ComicPublishExporter.importEditableProjectBundle(evilZip, "proj_evil", store)
        } catch (_: IllegalArgumentException) {
            blocked = true
        }
        assertTrue("ZIP-Slip entry must be rejected", blocked)
    }
}
