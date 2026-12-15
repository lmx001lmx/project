package com.huangguo.drama.comic

import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.ui.comic.buildComicCreationParts
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.UUID

/**
 * P1-01 / P1-02 / P1-03 回归测试：
 * 超长章三个入口的统一精确范围、子话阅读顺序、整书计划逐子话核对与草稿 ID 复用。
 * 纯 JVM 单元测试，不调用付费模型或真实生图。
 */
class ComicLongChapterAndPlanTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun longChapterSource(): String {
        val paragraph = "夜雨落在青石长街上，沈砚握紧断裂的剑柄，低声道：「今夜必须找到青铜门的钥匙。」\n\n"
        val marker = "【终局事件】青铜门在雷声中缓缓开启，守门人摘下面具。"
        return buildString {
            repeat(60_000 / paragraph.length + 4) { append(paragraph) }
            append(marker)
        }
    }

    @Test
    fun approvedDraftCannotBeReplacedOrRedrawnAfterAQueuedEdit() = runTest {
        val store = ComicBookStore(tempFolder.root)
        val part = ComicScriptAdapter.splitChapterIntoEpisodes(1, "序幕", "风停了。").single()
        val chapter = store.saveChapter(ComicChapter("draft", "book", 1, part.title, sourceNovelText = part.text,
            panels = listOf(ComicPanel("p", 0, visualPrompt = "北风"))))
        val settings = ComicProductionSettings(artStyle = chapter.artStyle)
        val input = ComicBookPlanner.batchInput(part, chapter, settings)
        val meta = ComicBatchJobMetadata(projectId = "book", chapters = listOf(input))
        val manifest = ComicBatchCoordinator.prepareManifestAt(tempFolder.root.resolve("queue.json"), meta)
        val edited = store.updateContinuity(chapter, "主角披红衣")
        val saved = checkNotNull(ComicBatchCoordinator.readJobPayload(manifest))
        val rejection = runCatching {
            ComicBatchCoordinator.admitBudget(manifest, saved, 5.0, 0.0, 0.0,
                loadChapter = { store.loadChapter("book", it) }) { error("stale draft must precede admission") }
        }.exceptionOrNull()
        assertTrue(rejection is ComicResumeConflict)
        assertEquals(saved, ComicBatchCoordinator.readJobPayload(manifest))
        var started = false
        val coordinator = ComicBatchCoordinator(manifest, loadChapter = { store.loadChapter("book", it) })
        val failure = runCatching {
            coordinator.runBatchChapters(meta.chapters, metadata = meta) { request, _ ->
                started = true
                request.chapterId
            }
        }.exceptionOrNull()
        assertTrue(failure is ComicResumeConflict)
        assertFalse(started)
        assertTrue(runCatching { store.undoChapter("book", "draft", chapter) }.isFailure)
        assertEquals(edited, store.loadChapter("book", "draft"))
        val restored = store.undoChapter("book", "draft", edited)!!
        assertEquals("", restored.continuityNotes)
        assertTrue(store.deleteChapter("book", "draft", expectedChapter = restored))
        val deleted = runCatching {
            coordinator.runBatchChapters(meta.chapters, metadata = meta) { request, _ ->
                started = true
                request.chapterId
            }
        }.exceptionOrNull()
        assertTrue(deleted is ComicResumeConflict)
        assertFalse(started)
    }

    @Test
    fun legacyAdmissionPinsLiveDraftAndRefusesAnUnversionedReplacement() = runTest {
        val store = ComicBookStore(tempFolder.root)
        val input = ComicBatchChapterInput(1, "旧稿", "夜雨。", chapterId = "draft")
        val meta = ComicBatchJobMetadata(projectId = "book", chapters = listOf(input))
        val original = store.saveChapter(ComicChapter(input.chapterId, "book", 1, input.title,
            sourceNovelText = input.text, panels = listOf(ComicPanel("p", 0, visualPrompt = "雨"))))
        val file = ComicBatchCoordinator.prepareManifestAt(tempFolder.root.resolve("legacy.json"), meta)
        val saved = checkNotNull(ComicBatchCoordinator.readJobPayload(file))
        fun load(id: String) = store.loadChapter("book", id)
        fun admit(payload: ComicBatchJobMetadata) = ComicBatchCoordinator.admitBudget(file, payload,
            3.0, 0.0, 0.5, loadChapter = ::load) {}
        assertTrue(runCatching { admit(saved) }.exceptionOrNull() is ComicResumeConflict)
        // A pre-ledger manifest can adopt its existing chapter exactly once, at admission.
        file.writeText(file.readText().replace(saved.batchId, ""))
        val migrated = checkNotNull(ComicBatchCoordinator.ensureBatchIdentity(file))
        val (approved, _) = admit(migrated)
        store.updateContinuity(original, "主角带伞")
        val conflict = runCatching {
            ComicBatchCoordinator(file, loadChapter = ::load).runBatchChapters(meta.chapters, approved) { _, _ ->
                error("不应重画修改后的旧稿")
            }
        }.exceptionOrNull()
        assertTrue(conflict is ComicResumeConflict)
        assertTrue(runCatching { admit(approved) }.exceptionOrNull() is ComicResumeConflict)
    }

    @Test
    fun restoringDeletedDraftDoesNotReactivateItsQueuedApproval() {
        val store = ComicBookStore(tempFolder.root)
        val original = store.saveChapter(ComicChapter("draft", "book", 1, "夜雨",
            panels = listOf(ComicPanel("p", 0, visualPrompt = "雨"))))
        val draft = store.updateContinuity(original, "主角带伞")
        val input = ComicBatchChapterInput(1, draft.title, "夜雨。", chapterId = draft.id,
            expectedCreatedAtMs = draft.createdAtMs, expectedContentVersion = draft.contentVersion)
        val file = ComicBatchCoordinator.prepareManifestAt(tempFolder.root.resolve("restore.json"),
            ComicBatchJobMetadata(projectId = "book", chapters = listOf(input)))
        val saved = checkNotNull(ComicBatchCoordinator.readJobPayload(file))
        val deleted = store.deleteChaptersRecoverably("book", listOf(draft.id))
        assertEquals(1, store.restoreDeletedChapters("book", deleted.trashBatchId).restoredCount)
        val restored = checkNotNull(store.loadChapter("book", draft.id))
        assertEquals(draft.contentVersion, restored.contentVersion)
        assertTrue(restored.createdAtMs > draft.createdAtMs)
        val staleEdit = runCatching {
            store.updatePanel("book", draft.id, "p", expectedCreatedAtMs = draft.createdAtMs) { it.copy(visualPrompt = "旧编辑器") }
        }
        assertTrue(staleEdit.isFailure)
        assertEquals(restored, store.loadChapter("book", draft.id))
        val conflict = runCatching {
            ComicBatchCoordinator.admitBudget(file, saved, 4.0, 0.0, 0.0, loadChapter = { store.loadChapter("book", it) }) {}
        }.exceptionOrNull()
        assertTrue(conflict is ComicResumeConflict)
        assertEquals(saved, ComicBatchCoordinator.readJobPayload(file))
        assertEquals(restored.createdAtMs, store.undoChapter("book", draft.id)!!.createdAtMs)
    }

    @Test
    fun resumedDraftUsesTheLastCommittedRevisionInsteadOfTheInitialApproval() = runTest {
        val store = ComicBookStore(tempFolder.root)
        val part = ComicScriptAdapter.splitChapterIntoEpisodes(2, "重逢", "深夜，一辆车从桥上驶过。").single()
        val original = store.saveChapter(ComicChapter("draft", "book", 2, part.title, sourceNovelText = part.text,
            panels = listOf(ComicPanel("p", 0, visualPrompt = "桥上有车"))))
        val input = ComicBookPlanner.batchInput(part, original, ComicProductionSettings(artStyle = original.artStyle))
        val meta = ComicBatchJobMetadata(projectId = "book", chapters = listOf(input))
        val file = ComicBatchCoordinator.prepareManifestAt(tempFolder.root.resolve("resume.json"), meta)
        val pipeline = ComicGenerationPipeline(store, panelImageGenerator = { _, _, _, out ->
            Result.success(writeComicTestPng(out))
        })
        fun coordinator() = ComicBatchCoordinator(file, loadChapter = { store.loadChapter("book", it) })
        val beforeRender = file.readBytes()
        val partial = coordinator().runBatchChapters(meta.chapters, meta) { request, _ ->
            pipeline.renderChapterPanels("book", request.chapterId)
            error("模拟绘制完成后排版中断")
        }
        assertEquals(listOf(2), partial.failedChapterNumbers)
        val rendered = store.loadChapter("book", "draft")!!
        assertTrue(rendered.contentVersion > original.contentVersion)
        assertTrue(rendered.panels.single().isUsable())
        // Simulate death after the chapter rename, before the coordinator's finally block.
        file.writeBytes(beforeRender)
        assertEquals(ComicBatchCoordinator.readJobPayload(file)!!.batchId, rendered.lastProductionBatchId)
        val resumed = coordinator().runBatchChapters(meta.chapters, meta) { request, _ -> request.chapterId }
        assertEquals(listOf("draft"), resumed.completedChapterIds)
        file.writeBytes(beforeRender)
        val edited = store.updateContinuity(rendered, "车已驶离")
        assertTrue(edited.lastProductionBatchId.isEmpty())
        val conflict = runCatching {
            coordinator().runBatchChapters(meta.chapters, meta) { _, _ -> error("must not run") }
        }.exceptionOrNull()
        assertTrue(conflict is ComicResumeConflict)
    }

    @Test
    fun resumeQuoteUsesAssignedIdsAndCannotRestartFromDeletedOrReplacedManifest() = runTest {
        val inputs = listOf(ComicBatchChapterInput(1, "第一话", "长街夜雨。"))
        val base = ComicBatchJobMetadata(projectId = "book", chapters = inputs, maxBudgetCny = 1.0)
        val file = ComicBatchCoordinator.prepareManifestAt(tempFolder.root.resolve("job.json"), base)
        val saved = checkNotNull(ComicBatchCoordinator.readJobPayload(file))
        val raised = saved.copy(maxBudgetCny = 3.0)
        val quote = ComicBatchCoordinator.inputsForResumeQuote(file, raised)
        assertTrue(quote.single().chapterId.isNotBlank())
        assertTrue(ComicBatchCoordinator.ensureBatchIdentity(file, raised) == null)
        assertEquals(saved, ComicBatchCoordinator.readJobPayload(file))
        val (accepted, _) = ComicBatchCoordinator.admitBudget(file, saved, raised.maxBudgetCny, 0.0, 0.0) {}
        assertEquals(saved.batchId, accepted.batchId)
        assertEquals(accepted, ComicBatchCoordinator.readJobPayload(file))
        assertEquals(quote, ComicBatchCoordinator.inputsForResumeQuote(file, accepted))
        var calls = 0
        suspend fun restart() = runCatching {
            ComicBatchCoordinator(file).runBatchChapters(inputs, accepted) { item, _ -> calls++; item.chapterId }
        }.exceptionOrNull()
        assertTrue(file.delete())
        assertTrue(ComicBatchCoordinator.ensureBatchIdentity(file, accepted) == null)
        assertTrue(restart() is ComicResumeConflict)
        ComicBatchCoordinator.prepareManifestAt(file, base)
        assertTrue(restart() is ComicResumeConflict)
        assertEquals(0, calls)
    }

    @Test
    fun enablingVisionReopensOnlyLocallyCheckedEpisodesInPlanAndQueue() {
        val source = "月色下的桥。"
        val episode = Episode(id = "e1", projectId = "book", episodeNumber = 1, title = "桥", synopsis = "", sourceNovelText = source)
        val local = ComicPanel("p", 0, visualPrompt = source, status = ComicPanelStatus.READY,
            imagePath = writeComicTestPng(tempFolder.newFile("bridge.png")).path,
            qualityScore = 90, qualityStatus = ComicQualityStatus.LOCAL_ONLY)
        val chapter = ComicChapter("draft", "book", 1, episode.title, sourceNovelText = source,
            enableQualityGate = true, panels = listOf(local))
        val settings = ComicProductionSettings(artStyle = chapter.artStyle, enableQualityGate = true)
        fun plan(vision: Boolean) = ComicBookPlanner.buildBookProductionPlan("book", listOf(episode), listOf(chapter),
            productionSettings = settings, requireVision = vision)
        assertEquals(0, plan(false).pendingEpisodes)
        assertEquals(1, plan(true).pendingEpisodes)
        assertEquals(0.0, plan(true).totalEstimatedCostCny, 0.0)
        assertEquals(0, plan(true).items.single().readyPanels)
        val store = ComicBookStore(tempFolder.root)
        store.saveChapter(chapter)
        for (requireVision in listOf(false, true, false)) {
            val ready = if (requireVision) 0 else 1
            val report = ComicBookPlanner.buildProjectQualityReport("book", listOf(chapter), requireVision)
            assertEquals(ready, report.readyPanels)
            assertEquals(ready, store.listChapterSummaries("book", requireVision).single().readyPanelCount)
            val retry = buildComicBookRetryPlan(listOf(chapter), requireVision)
            assertEquals(1 - ready, retry.count(ComicRetryCategory.PENDING_REVIEW))
            assertTrue(retry.failedItems.isEmpty())
        }
        fun queue(panel: ComicPanel) = ComicBookPlanner.buildPendingBatchInputs("book", listOf(episode),
            listOf(chapter.copy(panels = listOf(panel))), listOf(1), settings, requireVision = true)
        assertEquals(chapter.id, queue(local).single().chapterId)
        assertTrue(queue(local.copy(qualityStatus = ComicQualityStatus.VISION_PASSED)).isEmpty())
    }

    @Test
    fun incompleteUnsplitInputIsRejectedBeforeAnyPaidStep() = runTest {
        val long = longChapterSource()
        val part = ComicScriptAdapter.splitChapterIntoEpisodes(1, "长夜", long, splitUltraLongChapters = false).single()
        assertTrue(runCatching { ComicBookPlanner.batchInput(part, null, ComicProductionSettings()) }.isFailure)
        val pipeline = ComicGenerationPipeline(ComicBookStore(tempFolder.root), panelImageGenerator = { _, _, _, _ ->
            error("不应调用生图")
        })
        var approvals = 0
        val result = runCatching {
            pipeline.executeBatchChapterLifecycle("book", ComicBatchChapterInput(1, part.title, long),
                ComicBatchJobMetadata(projectId = "book"), emptyList(), emptyList(), ComicCreationContextMaps(),
                scriptSlot = null, visionSlot = null, gate = null, imageCostCny = 0.2,
                modelDisplayLabel = "mock", previousContinuity = "", reportStage = {}) { _, _, _, _, block ->
                approvals++
                block()
            }
        }
        assertTrue(result.exceptionOrNull() is IllegalArgumentException)
        assertEquals(0, approvals)
    }

    @Test
    fun numericAspectPreservesUltrawideAndVerticalFrames() {
        assertEquals(ComicPanelAspect.ULTRAWIDE_21_9, ComicScriptAdapter.parsePanelAspect("21:9", ComicFormat.MANGA_PAGE))
        assertEquals(ComicPanelAspect.TALL_9_16, ComicScriptAdapter.parsePanelAspect("9:16", ComicFormat.WEBTOON_STRIP))
    }

    @Test
    fun splitMergeAndRevisionPreserveSourceOccurrencesAndReadingOrder() {
        val store = ComicBookStore(tempFolder.root)
        val lines = listOf("甲说：“回来。”", "乙说：“回来。”", "桥上落雪。", "尾声🌙。")
        val source = lines.joinToString("\r\n\r\n")
        val panels = ComicScriptAdapter.buildFallbackComicChapter("book", "first", "回声", source,
            minPanels = 4, maxPanels = 4).panels
        assertEquals(lines, panels.map { it.sourceRange?.excerpt(source) })
        val page = ComicPage(0, ComicPageLayoutTemplate.GRID_2X2, panels.map { it.id })
        val original = store.saveChapter(ComicChapter("first", "book", 1, "回声", format = ComicFormat.MANGA_PAGE,
            sourceNovelText = source, panels = panels, pages = listOf(page)))
        val split = store.splitPanel("book", "first", panels[0].id, original)!!
        assertEquals(split.panels.map { it.id }, split.pages.flatMap { it.panelIds })
        assertEquals(split.panels[0].sourceRange, split.panels[1].sourceRange)
        assertFalse(split.panels[1].sourceRange!!.matchedText)
        val sharedEdit = ComicSourceMap.revise(split, panels[0].id, "甲说：“别走。”")
        assertEquals(null, sharedEdit.panels[1].sourceRange)
        assertEquals(split.panels[1].visualPrompt, sharedEdit.panels[1].visualPrompt)
        assertEquals(lines[1], sharedEdit.panels[2].sourceRange?.excerpt(sharedEdit.sourceNovelText))
        assertEquals(split.pages, sharedEdit.pages)
        val merged = store.mergeAdjacentPanels("book", "first", panels[0].id, split.panels[1].id, split)!!
        val revised = store.revisePanelSource(merged, panels[1].id, "乙说：“再见了。”")
        assertEquals(lines[0], revised.panels[0].sourceRange?.excerpt(revised.sourceNovelText))
        assertEquals(lines.last(), revised.panels.last().sourceRange?.excerpt(revised.sourceNovelText))
        assertEquals(revised.sourceNovelText.length, revised.processedChars)
        // A reader that was open before the source edit must never put its old copy back.
        val reopened = ComicBookStore(tempFolder.root)
        val stale = runCatching { reopened.recheckChapterFidelity("book", "first", source, merged) }
        assertTrue(stale.exceptionOrNull() is IllegalStateException)
        assertEquals(revised, reopened.loadChapter("book", "first"))
        val checked = checkNotNull(reopened.recheckChapterFidelity("book", "first", source, revised))
        assertEquals(source.replace(lines[1], "乙说：“再见了。”"), checked.sourceNovelText)
        assertEquals(revised.panels, checked.panels)
        assertEquals(ComicScriptAdapter.evaluateDialogueCoverage(revised.sourceNovelText, revised), checked.fidelityReport)
        assertEquals(source, store.undoChapter("book", "first")!!.sourceNovelText)
    }

    @Test
    fun p1_01_sixtyThousandChapterUsesIdenticalLosslessRangesAcrossEntries() {
        val source = longChapterSource()
        val normalized = source.trim()
        assertTrue(normalized.length > 60_000)

        val creationRouteParts = ComicScriptAdapter.splitChapterIntoEpisodes(
            chapterNumber = 7,
            chapterTitle = "长夜",
            chapterText = source
        )
        val agentParts = ComicScriptAdapter.splitUltraLongChapterIntoEpisodes(
            chapterNumber = 7,
            chapterTitle = "长夜",
            chapterText = source
        )
        val planProject = "plan_range_${UUID.randomUUID()}"
        val plan = ComicBookPlanner.buildBookProductionPlan(
            projectId = planProject,
            episodes = listOf(
                Episode(
                    id = "e7",
                    projectId = planProject,
                    episodeNumber = 7,
                    title = "长夜",
                    synopsis = "",
                    sourceNovelText = source
                )
            ),
            existingChapters = emptyList()
        )
        val plannedSubEpisodes = plan.items.single().subEpisodes
        assertTrue(creationRouteParts.size >= 2)
        assertEquals("三个入口必须生成相同子话数", creationRouteParts.size, agentParts.size)
        assertEquals("计划子话数必须与拆分入口一致", creationRouteParts.size, plannedSubEpisodes.size)

        var expectedStart = 0
        creationRouteParts.forEachIndexed { index, part ->
            val otherAgent = agentParts[index]
            val planned = plannedSubEpisodes[index]
            assertEquals(expectedStart, part.startCharIndex)
            assertEquals(part.endCharIndex, part.startCharIndex + part.text.length)
            assertTrue("单片不得超过上限", part.text.length <= ComicScriptAdapter.ULTRA_LONG_EPISODE_CHARS)
            assertEquals("切片必须精确对应规范化原文", normalized.substring(part.startCharIndex, part.endCharIndex), part.text)
            assertEquals("第 ${part.startCharIndex + 1}~${part.endCharIndex} 字（共 ${part.text.length} 字）", part.charRangeLabel)
            assertEquals(7, part.chapterNumber)
            assertEquals(7, part.parentChapterNumber)
            assertEquals(index + 1, part.subEpisodeIndex)
            assertEquals(creationRouteParts.size, part.subEpisodeTotal)
            assertEquals("第 7-${index + 1} 话", part.displayLabel)

            assertEquals(part.startCharIndex, otherAgent.startCharIndex)
            assertEquals(part.endCharIndex, otherAgent.endCharIndex)
            assertEquals(part.text, otherAgent.text)
            assertEquals(part.charRangeLabel, otherAgent.charRangeLabel)
            assertEquals(part.subEpisodeIndex, otherAgent.subEpisodeIndex)
            assertEquals(part.subEpisodeTotal, otherAgent.subEpisodeTotal)

            assertEquals(part.startCharIndex, planned.startCharIndex)
            assertEquals(part.endCharIndex, planned.endCharIndex)
            assertEquals(part.text.length, planned.charCount)
            assertEquals(part.charRangeLabel, planned.charRangeLabel)
            assertEquals(part.title, planned.title)
            assertEquals(part.subEpisodeIndex, planned.subEpisodeIndex)
            assertEquals(part.subEpisodeTotal, planned.subEpisodeTotal)
            expectedStart = part.endCharIndex
        }
        assertEquals(normalized.length, expectedStart)
        assertEquals(normalized, creationRouteParts.joinToString("") { it.text })
        assertTrue("末段必须保留终局事件", creationRouteParts.last().text.contains("【终局事件】青铜门在雷声中缓缓开启"))

        val disabled = ComicScriptAdapter.splitChapterIntoEpisodes(
            chapterNumber = 7,
            chapterTitle = "长夜",
            chapterText = source,
            splitUltraLongChapters = false
        )
        assertEquals(1, disabled.size)
        assertEquals(normalized, disabled.single().text)
        assertEquals(0, disabled.single().startCharIndex)
        assertEquals(normalized.length, disabled.single().endCharIndex)
        assertEquals(1, disabled.single().subEpisodeTotal)

        val crlf = "  第一段。\r\n第二段。  "
        val crlfParts = ComicScriptAdapter.splitChapterIntoEpisodes(
            chapterNumber = 1,
            chapterTitle = "换行",
            chapterText = crlf,
            maxEpisodeChars = 5
        )
        assertEquals(listOf("第一段。\n", "第二段。"), crlfParts.map { it.text })
        assertEquals(crlfParts, ComicScriptAdapter.splitUltraLongChapterIntoEpisodes(1, "换行", crlf, maxEpisodeChars = 5))
    }

    @Test
    fun p1_02_subEpisodesKeepParentNumberAndSortByReadingOrder() {
        val baseTime = 1_000L
        val ch1Sub1 = ComicChapter(
            id = "ch_1_1", projectId = "p_order", chapterNumber = 1, title = "一之一",
            parentChapterNumber = 1, subEpisodeIndex = 1, subEpisodeTotal = 2,
            isPrimaryEdition = true, createdAtMs = baseTime, updatedAtMs = baseTime
        )
        val ch1Sub2 = ch1Sub1.copy(
            id = "ch_1_2", title = "一之二", subEpisodeIndex = 2, subEpisodeTotal = 2
        )
        val ch2 = ComicChapter(
            id = "ch_2", projectId = "p_order", chapterNumber = 2, title = "二",
            createdAtMs = baseTime, updatedAtMs = baseTime
        )
        val ch101 = ComicChapter(
            id = "ch_101", projectId = "p_order", chapterNumber = 101, title = "一百零一",
            createdAtMs = baseTime, updatedAtMs = baseTime
        )
        val ch1Sub1Alt = ch1Sub1.copy(
            id = "ch_1_1_alt", isPrimaryEdition = false, createdAtMs = baseTime + 50
        )
        val ordered = listOf(ch1Sub2, ch101, ch1Sub1Alt, ch2, ch1Sub1).sortedWith(comicReadingOrder)
        assertEquals(
            listOf("ch_1_1", "ch_1_1_alt", "ch_1_2", "ch_2", "ch_101"),
            ordered.map { it.id }
        )
        assertEquals(listOf(1, 1, 1, 2, 101), ordered.map { it.chapterNumber })
    }

    @Test
    fun p1_03_planTracksEverySubEpisodeAndReusesExistingDraftAndSettings() {
        val projectId = "p_plan_${UUID.randomUUID()}"
        val source = longChapterSource()
        val episode = Episode(
            id = "e1",
            projectId = projectId,
            episodeNumber = 1,
            title = "长夜",
            synopsis = "",
            sourceNovelText = source
        )
        val parts = ComicScriptAdapter.splitChapterIntoEpisodes(
            chapterNumber = 1,
            chapterTitle = "长夜",
            chapterText = source,
            targetPanelsPerEpisode = 12,
            splitUltraLongChapters = true
        )
        assertTrue(parts.size >= 3)

        val png = writeComicTestPng(tempFolder.newFile("plan_ready.png"))
        fun readyPanel(id: String) = ComicPanel(
            id = id,
            panelIndex = 0,
            visualPrompt = "雨夜长街",
            imagePath = png.absolutePath,
            status = ComicPanelStatus.READY
        )

        val settings = ComicProductionSettings(
            format = ComicFormat.MANGA_PAGE,
            artStyle = ComicArtStyle.GUOFENG_INK,
            readingDirection = ComicReadingDirection.RTL,
            targetPanelCount = 12,
            enableQualityGate = false,
            selectedCharacterNames = listOf("沈砚"),
            seed = 2026L,
            aspectOverride = ComicPanelAspect.ULTRAWIDE_21_9,
            draftOnly = false,
            maxBudgetCny = 12.5,
            splitUltraLongChapters = true
        )
        val completeSub1 = ComicChapter(
            id = "ch_1_1",
            projectId = projectId,
            chapterNumber = 1,
            title = parts[0].title,
            format = settings.format,
            artStyle = settings.artStyle,
            readingDirection = settings.readingDirection,
            enableQualityGate = settings.enableQualityGate,
            selectedCharacterNames = settings.selectedCharacterNames,
            seed = settings.seed,
            defaultAspect = requireNotNull(settings.aspectOverride),
            parentChapterNumber = 1,
            subEpisodeIndex = 1,
            subEpisodeTotal = parts.size,
            sourceNovelText = parts[0].text,
            sourceCharRangeLabel = parts[0].charRangeLabel,
            panels = listOf(readyPanel("p_complete")),
            createdAtMs = 100L,
            updatedAtMs = 100L
        )
        val draftSub2 = completeSub1.copy(
            id = "draft_1_2",
            title = parts[1].title,
            subEpisodeIndex = 2,
            sourceNovelText = parts[1].text,
            sourceCharRangeLabel = parts[1].charRangeLabel,
            panels = listOf(readyPanel("p_draft").copy(needsRedraw = true)),
            createdAtMs = 200L,
            updatedAtMs = 200L
        )
        val realChapter101 = completeSub1.copy(chapterNumber = 101, parentChapterNumber = null,
            subEpisodeIndex = null, subEpisodeTotal = null)
        assertEquals(null, ComicBookPlanner.findExistingChapterForPart(parts.first(), listOf(realChapter101)))
        assertEquals(null, ComicBookPlanner.findExistingChapterForPart(parts.first(),
            listOf(completeSub1.copy(sourceNovelText = "变更后的另一版正文"))))

        val plan = ComicBookPlanner.buildBookProductionPlan(
            projectId = projectId,
            episodes = listOf(episode),
            existingChapters = listOf(completeSub1, draftSub2),
            costPerPanelCny = 0.15,
            productionSettings = settings,
            maxBudgetCny = 0.0
        )
        assertEquals(parts.size, plan.totalBookEpisodes)
        assertEquals(1, plan.coveredEpisodes)
        assertEquals(parts.size - 1, plan.pendingEpisodes)
        assertEquals(12.5, plan.maxBudgetCny, 1e-9)
        assertEquals(settings, plan.productionSettings)
        ComicBookStore(tempFolder.root).saveProductionSettings(projectId, settings)
        assertEquals(settings, ComicBookStore(tempFolder.root).loadProductionSettings(projectId))

        val item = plan.items.single()
        assertEquals(parts.size, item.subEpisodesCount)
        assertFalse("只完成第一话时源章不能标记整章完成", item.alreadyComicized)
        assertEquals(parts.size - 1, item.pendingSubEpisodes)
        assertTrue(item.subEpisodes[0].alreadyComicized)
        assertEquals("ch_1_1", item.subEpisodes[0].existingChapterId)
        assertFalse(item.subEpisodes[1].alreadyComicized)
        assertEquals("draft_1_2", item.subEpisodes[1].existingChapterId)
        assertEquals(1, item.subEpisodes[1].pendingPanels)
        for (index in 2 until parts.size) {
            val planned = item.subEpisodes[index]
            assertFalse(planned.alreadyComicized)
            assertEquals("", planned.existingChapterId)
            assertEquals(parts[index].estimatedPanels, planned.pendingPanels)
            assertEquals(parts[index].startCharIndex, planned.startCharIndex)
            assertEquals(parts[index].endCharIndex, planned.endCharIndex)
            assertEquals(parts[index].charRangeLabel, planned.charRangeLabel)
        }

        val pendingInputs = ComicBookPlanner.buildPendingBatchInputs(
            projectId = projectId,
            episodes = listOf(episode),
            existingChapters = listOf(completeSub1, draftSub2),
            chapterNumbers = listOf(1),
            productionSettings = plan.productionSettings,
            maxBudgetCny = plan.maxBudgetCny
        )
        assertEquals(parts.size - 1, pendingInputs.size)
        val firstPending = pendingInputs.first()
        assertEquals("draft_1_2", firstPending.chapterId)
        assertEquals(parts[1].text, firstPending.text)
        assertEquals(1, firstPending.chapterNumber)
        assertEquals(1, firstPending.parentChapterNumber)
        assertEquals(2, firstPending.subEpisodeIndex)
        assertEquals(parts.size, firstPending.subEpisodeTotal)
        assertEquals(parts[1].charRangeLabel, firstPending.sourceCharRangeLabel)
        assertFalse("已完成的第一话不应重复进入待产批次", pendingInputs.any { it.subEpisodeIndex == 1 })

        val truncatedExisting = completeSub1.copy(id = "old_truncated", truncated = true)
        val truncatedProject = "p_trunc_${UUID.randomUUID()}"
        val truncatedEpisode = episode.copy(id = "e_trunc", projectId = truncatedProject)
        val truncatedPlan = ComicBookPlanner.buildBookProductionPlan(
            projectId = truncatedProject,
            episodes = listOf(truncatedEpisode),
            existingChapters = listOf(truncatedExisting.copy(projectId = truncatedProject)),
            productionSettings = settings,
            maxBudgetCny = 0.0
        )
        assertEquals(0, truncatedPlan.coveredEpisodes)
        assertEquals(parts.size, truncatedPlan.pendingEpisodes)
        assertEquals(
            "不可复用的旧截断稿不应在计划中暴露可沿用 ID",
            "",
            truncatedPlan.items.single().subEpisodes.first().existingChapterId
        )
        val truncatedInputs = ComicBookPlanner.buildPendingBatchInputs(
            projectId = truncatedProject,
            episodes = listOf(truncatedEpisode),
            existingChapters = listOf(truncatedExisting.copy(projectId = truncatedProject)),
            chapterNumbers = listOf(1),
            productionSettings = truncatedPlan.productionSettings,
            maxBudgetCny = truncatedPlan.maxBudgetCny
        )
        assertEquals(parts.size, truncatedInputs.size)
        assertEquals("旧截断稿不得复用原 ID 冒充完整改编", "", truncatedInputs.first().chapterId)
    }

    @Test
    fun p1_03_rememberedProductionSettingsDrivePlanAndBudget() {
        val projectId = "p_memory_${UUID.randomUUID()}"
        ComicBookPlanner.rememberProductionSettings(
            projectId = projectId,
            format = ComicFormat.MANGA_PAGE,
            artStyle = ComicArtStyle.CINEMATIC_REALISM,
            readingDirection = ComicReadingDirection.RTL,
            targetPanelCount = 16,
            enableQualityGate = true,
            selectedCharacterNames = listOf("林晚"),
            seed = 88L,
            aspectOverride = ComicPanelAspect.TALL_9_16,
            draftOnly = true,
            maxBudgetCny = 8.5,
            splitUltraLongChapters = true
        )
        val episode = Episode(
            id = "e1",
            projectId = projectId,
            episodeNumber = 1,
            title = "一",
            synopsis = "短正文",
            sourceNovelText = "短正文。"
        )
        val plan = ComicBookPlanner.buildBookProductionPlan(
            projectId = projectId,
            episodes = listOf(episode),
            existingChapters = emptyList()
        )
        assertEquals(8.5, plan.maxBudgetCny, 1e-9)
        assertEquals(8.5, plan.productionSettings.maxBudgetCny, 1e-9)
        assertEquals(ComicFormat.MANGA_PAGE, plan.productionSettings.format)
        assertEquals(ComicArtStyle.CINEMATIC_REALISM, plan.productionSettings.artStyle)
        assertEquals(ComicReadingDirection.RTL, plan.productionSettings.readingDirection)
        assertEquals(16, plan.productionSettings.targetPanelCount)
        assertTrue(plan.productionSettings.enableQualityGate)
        assertEquals(listOf("林晚"), plan.productionSettings.selectedCharacterNames)
        assertEquals(88L, plan.productionSettings.seed)
        assertEquals(ComicPanelAspect.TALL_9_16, plan.productionSettings.aspectOverride)
        assertTrue(plan.productionSettings.draftOnly)
        assertTrue(plan.productionSettings.splitUltraLongChapters)
        assertEquals(16, plan.items.single().subEpisodes.single().estimatedPanels)
        assertEquals(16, plan.items.single().subEpisodes.single().pendingPanels)
        assertEquals(16, plan.totalEstimatedPanels)
        assertEquals(0.0, plan.totalEstimatedCostCny, 1e-9)
        assertEquals(plan.productionSettings, ComicBookPlanner.rememberedProductionSettings(projectId))
        val pendingInputs = ComicBookPlanner.buildPendingBatchInputs(
            projectId = projectId,
            episodes = listOf(episode),
            existingChapters = emptyList(),
            chapterNumbers = listOf(1),
            productionSettings = plan.productionSettings,
            maxBudgetCny = plan.maxBudgetCny
        )
        assertEquals(1, pendingInputs.size)
        assertEquals("短正文。", pendingInputs.single().text)
        assertEquals("", pendingInputs.single().chapterId)
    }

    @Test
    fun creationQuoteHasNoPlaceholderPanelsForUnavailableText() {
        fun preview(texts: List<Pair<Int, String>>) = buildComicCreationParts(
            customMode = false, customTitle = "", customText = "", chapterTexts = texts,
            targetPanelCount = 8, splitUltraLongChapters = true
        )
        val empty = listOf(1 to "", 2 to " \n\t")
        assertTrue(preview(empty).isEmpty())
        val mixed = preview(empty + (3 to "仅有摘要。"))
        assertEquals(listOf(3), mixed.map { it.parentChapterNumber })
        assertEquals(8, mixed.sumOf { it.estimatedPanels })
    }

    @Test
    fun p1_01_creationPreviewPartsAndEstimateIncludeSplit() {
        val source = longChapterSource()
        val direct = ComicScriptAdapter.splitChapterIntoEpisodes(
            chapterNumber = 7,
            chapterTitle = "第 7 话",
            chapterText = source,
            targetPanelsPerEpisode = null,
            splitUltraLongChapters = true
        )
        val previewParts = buildComicCreationParts(
            customMode = false,
            customTitle = "",
            customText = "",
            chapterTexts = listOf(7 to source),
            targetPanelCount = null,
            splitUltraLongChapters = true
        )
        assertEquals(direct.size, previewParts.size)
        assertEquals(
            direct.map { Triple(it.startCharIndex, it.endCharIndex, it.text) },
            previewParts.map { Triple(it.startCharIndex, it.endCharIndex, it.text) }
        )
        val unsplitParts = buildComicCreationParts(
            customMode = false,
            customTitle = "",
            customText = "",
            chapterTexts = listOf(7 to source),
            targetPanelCount = null,
            splitUltraLongChapters = false
        )
        assertEquals(1, unsplitParts.size)
        assertEquals(source.trim(), unsplitParts.single().text)
        assertTrue(
            "创建页估价必须按拆分后的子话累计格数",
            previewParts.sumOf { it.estimatedPanels } > unsplitParts.single().estimatedPanels
        )

        val customParts = buildComicCreationParts(
            customMode = true,
            customTitle = "自定义长章",
            customText = source,
            chapterTexts = emptyList(),
            targetPanelCount = 12,
            splitUltraLongChapters = true
        )
        assertEquals(direct.size, customParts.size)
        assertEquals(
            direct.map { it.startCharIndex to it.endCharIndex },
            customParts.map { it.startCharIndex to it.endCharIndex }
        )
        assertTrue(customParts.all { it.estimatedPanels == 12 })
    }

    @Test
    fun p1_02_previousContinuityRespectsSubEpisodeReadingOrder() {
        val store = ComicBookStore(tempFolder.newFolder("continuity_store"))
        val projectId = "p_continuity_${UUID.randomUUID()}"
        fun chapter(
            id: String,
            number: Int,
            parent: Int?,
            sub: Int?,
            title: String,
            prompt: String
        ) = ComicChapter(
            id = id,
            projectId = projectId,
            chapterNumber = number,
            title = title,
            parentChapterNumber = parent,
            subEpisodeIndex = sub,
            panels = listOf(ComicPanel(id = "${id}_p1", panelIndex = 0, visualPrompt = prompt))
        )
        store.saveChapter(chapter("c1_1", 1, 1, 1, "一之一", "场景甲"))
        store.saveChapter(chapter("c1_1_alt", 1, 1, 1, "一之一分支", "场景甲分支").copy(isPrimaryEdition = false))
        store.saveChapter(chapter("c1_3", 1, 1, 3, "一之三", "场景丙"))
        store.saveChapter(chapter("c1_3_alt", 1, 1, 3, "一之三旧分支", "场景丙分支").copy(isPrimaryEdition = false))
        store.saveChapter(chapter("c2", 2, null, null, "第二话", "场景乙"))

        val fromSub1 = ComicGenerationPipeline.resolvePreviousChapterContinuity(store, projectId, 1, 2)
        assertTrue(fromSub1.contains("一之一"))
        assertFalse("不得取到后续子话", fromSub1.contains("一之三"))
        assertFalse("同槽位应优先主版本稿件", fromSub1.contains("一之一分支"))

        val fromNextChapter = ComicGenerationPipeline.resolvePreviousChapterContinuity(store, projectId, 2)
        assertTrue(fromNextChapter.contains("一之三"))
        assertFalse("不得取到本章其它子话", fromNextChapter.contains("第二话"))
        assertFalse("同槽位应优先主版本稿件", fromNextChapter.contains("一之三旧分支"))
    }
}
