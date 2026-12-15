package com.huangguo.drama.comic

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * P1-04 / P1-05 / P1-09 与多版本主稿管理的纯 JVM 回归测试。
 * 不经过 Gradle 运行，不调用真实模型或付费服务。
 */
class ComicP1RegressionTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    // -------------------------------------------------------------------------
    // P1-05 倒序/重复/跨气泡对白修复
    // -------------------------------------------------------------------------

    @Test
    fun p1_05_reverseOrderRepairMovesExactDialogueAndIsIdempotentWithUndo() {
        val store = ComicBookStore(tempFolder.root)
        val projectId = "p_fid_reverse"
        val novel = "沈砚说道：「甲句。」\n林晚说道：「乙句。」"
        val manualPages = listOf(
            ComicPage(
                pageIndex = 0,
                layoutTemplate = ComicPageLayoutTemplate.CLASSIC_4_UNEVEN,
                panelIds = listOf("p1"),
                gutterScale = 1.2f
            ),
            ComicPage(
                pageIndex = 1,
                layoutTemplate = ComicPageLayoutTemplate.HERO_BOTTOM_3,
                panelIds = listOf("p2"),
                marginScale = 0.9f
            )
        )
        val saved = store.saveChapter(
            ComicChapter(
                id = "ch_fid",
                projectId = projectId,
                chapterNumber = 1,
                title = "倒序对白",
                format = ComicFormat.MANGA_PAGE,
                sourceNovelText = novel,
                panels = listOf(
                    ComicPanel(
                        id = "p1",
                        panelIndex = 0,
                        visualPrompt = "林晚先开口",
                        bubbles = listOf(
                            ComicSpeechBubble(id = "b1", speaker = "林晚", text = "乙句。")
                        )
                    ),
                    ComicPanel(
                        id = "p2",
                        panelIndex = 1,
                        visualPrompt = "沈砚后开口",
                        bubbles = listOf(
                            ComicSpeechBubble(id = "b2", speaker = "沈砚", text = "甲句。")
                        )
                    )
                ),
                pages = manualPages
            )
        )
        val report = ComicScriptAdapter.evaluateDialogueCoverage(novel, saved)
        val issue = report.issues.singleOrNull { it.kind == ComicFidelityIssueKind.OUT_OF_ORDER }
        assertNotNull("原文甲乙、成稿乙甲应被识别为顺序倒置", issue)
        val repairIssue = issue!!
        assertFalse(store.canUndo(projectId, saved.id))

        val repaired = store.repairFidelityIssue(
            projectId = projectId,
            chapterId = saved.id,
            issue = repairIssue,
            novelSourceText = novel,
            expectedChapter = saved
        )!!
        val orderedTexts = repaired.panels.sortedBy { it.panelIndex }.flatMap { it.bubbles }.map { it.text }
        assertEquals(listOf("甲句。", "乙句。"), orderedTexts)
        assertEquals(1.0f, repaired.fidelityReport!!.coverageRatio, 0.001f)
        assertTrue(repaired.fidelityReport!!.issues.isEmpty())
        assertEquals("修复对白不得破坏手排分页", saved.pages, repaired.pages)
        assertTrue(store.canUndo(projectId, saved.id))
        assertEquals("修复原著对白问题", store.listSnapshots(projectId, saved.id).single().label)
        val snapshotCount = store.listSnapshots(projectId, saved.id).size

        // 重复执行同一修复必须幂等：不得再追加重复台词、快照或提升版本。
        val again = store.repairFidelityIssue(
            projectId = projectId,
            chapterId = saved.id,
            issue = repairIssue,
            novelSourceText = novel
        )!!
        assertEquals(repaired.panels, again.panels)
        assertEquals(repaired.contentVersion, again.contentVersion)
        assertEquals(snapshotCount, store.listSnapshots(projectId, saved.id).size)
        val liveReport = ComicScriptAdapter.evaluateDialogueCoverage(novel, again)
        assertTrue(liveReport.issues.isEmpty())
        assertEquals(1.0f, liveReport.coverageRatio, 0.001f)

        // 一步撤销恢复原始气泡与手排版式。
        val undone = store.undoChapter(projectId, saved.id)!!
        assertEquals(saved.panels, undone.panels)
        assertEquals(saved.pages, undone.pages)
    }

    @Test
    fun p1_05_repeatedShortLinesChooseConcreteOccurrencePosition() {
        val store = ComicBookStore(tempFolder.root)
        val projectId = "p_fid_repeat"
        val novel = "沈砚说道：「好。」\n林晚说道：「好。」"
        val saved = store.saveChapter(
            ComicChapter(
                id = "ch_repeat",
                projectId = projectId,
                chapterNumber = 1,
                title = "重复短句",
                sourceNovelText = novel,
                panels = listOf(
                    ComicPanel(
                        id = "p1",
                        panelIndex = 0,
                        visualPrompt = "林晚",
                        bubbles = listOf(ComicSpeechBubble(id = "b1", speaker = "林晚", text = "好。"))
                    ),
                    ComicPanel(
                        id = "p2",
                        panelIndex = 1,
                        visualPrompt = "沈砚",
                        bubbles = listOf(ComicSpeechBubble(id = "b2", speaker = "沈砚", text = "好。"))
                    )
                )
            )
        )
        val issue = ComicScriptAdapter.evaluateDialogueCoverage(novel, saved)
            .issues.single { it.kind == ComicFidelityIssueKind.OUT_OF_ORDER }
        val repaired = store.repairFidelityIssue(
            projectId = projectId,
            chapterId = saved.id,
            issue = issue,
            novelSourceText = novel,
            expectedChapter = saved
        )!!
        val bubbles = repaired.panels.sortedBy { it.panelIndex }.flatMap { it.bubbles }
        assertEquals(2, bubbles.size)
        assertEquals(
            listOf("沈砚" to "好。", "林晚" to "好。"),
            bubbles.map { it.speaker to it.text }
        )
        assertEquals(1.0f, repaired.fidelityReport!!.coverageRatio, 0.001f)

        val again = store.repairFidelityIssue(
            projectId = projectId,
            chapterId = saved.id,
            issue = issue,
            novelSourceText = novel
        )!!
        assertEquals(repaired.panels, again.panels)
        assertEquals(2, again.panels.flatMap { it.bubbles }.size)
    }

    @Test
    fun p1_05_crossBubbleDialogueMovesWholeOccurrenceWithoutDuplication() {
        val store = ComicBookStore(tempFolder.root)
        val projectId = "p_fid_cross"
        val novel = "沈砚说道：「甲乙。」\n林晚说道：「丙丁。」"
        val saved = store.saveChapter(
            ComicChapter(
                id = "ch_cross",
                projectId = projectId,
                chapterNumber = 1,
                title = "跨气泡对白",
                sourceNovelText = novel,
                panels = listOf(
                    ComicPanel(
                        id = "p1",
                        panelIndex = 0,
                        visualPrompt = "丙",
                        bubbles = listOf(ComicSpeechBubble(id = "b丙", speaker = "林晚", text = "丙"))
                    ),
                    ComicPanel(
                        id = "p2",
                        panelIndex = 1,
                        visualPrompt = "丁",
                        bubbles = listOf(ComicSpeechBubble(id = "b丁", speaker = "林晚", text = "丁"))
                    ),
                    ComicPanel(
                        id = "p3",
                        panelIndex = 2,
                        visualPrompt = "甲",
                        bubbles = listOf(ComicSpeechBubble(id = "b甲", speaker = "沈砚", text = "甲"))
                    ),
                    ComicPanel(
                        id = "p4",
                        panelIndex = 3,
                        visualPrompt = "乙",
                        bubbles = listOf(ComicSpeechBubble(id = "b乙", speaker = "沈砚", text = "乙"))
                    )
                )
            )
        )
        val issue = ComicScriptAdapter.evaluateDialogueCoverage(novel, saved)
            .issues.single { it.kind == ComicFidelityIssueKind.OUT_OF_ORDER }
        val repaired = store.repairFidelityIssue(
            projectId = projectId,
            chapterId = saved.id,
            issue = issue,
            novelSourceText = novel,
            expectedChapter = saved
        )!!
        val orderedBubbles = repaired.panels.sortedBy { it.panelIndex }.flatMap { it.bubbles }
        assertEquals(listOf("甲", "乙", "丙丁"), orderedBubbles.map { it.text })
        assertEquals(3, orderedBubbles.size)
        assertEquals(1.0f, repaired.fidelityReport!!.coverageRatio, 0.001f)
        assertTrue(repaired.fidelityReport!!.issues.isEmpty())

        val again = store.repairFidelityIssue(
            projectId = projectId,
            chapterId = saved.id,
            issue = issue,
            novelSourceText = novel
        )!!
        assertEquals(repaired.panels, again.panels)
        assertEquals(3, again.panels.flatMap { it.bubbles }.size)
    }

    // -------------------------------------------------------------------------
    // P1-09 拆格/合并/修复撤销与手排版式保护
    // -------------------------------------------------------------------------

    @Test
    fun p1_09_splitAndMergePushUndoAndPreserveManualPageLayout() {
        val store = ComicBookStore(tempFolder.root)
        val projectId = "p_undo_layout"
        val p1 = ComicPanel(
            id = "p1",
            panelIndex = 0,
            pageIndex = 0,
            visualPrompt = "雨夜长街",
            bubbles = listOf(
                ComicSpeechBubble(id = "b1", speaker = "沈砚", text = "第一句"),
                ComicSpeechBubble(id = "b2", speaker = "林晚", text = "第二句"),
                ComicSpeechBubble(id = "b3", speaker = "沈砚", text = "第三句")
            ),
            status = ComicPanelStatus.READY,
            qualityStatus = ComicQualityStatus.VISION_PASSED,
            qualityScore = 90
        )
        val p2 = ComicPanel(
            id = "p2",
            panelIndex = 1,
            pageIndex = 1,
            visualPrompt = "屋檐下",
            bubbles = listOf(ComicSpeechBubble(id = "b4", speaker = "林晚", text = "第四句"))
        )
        val manualPages = listOf(
            ComicPage(
                pageIndex = 0,
                layoutTemplate = ComicPageLayoutTemplate.HERO_TOP_3,
                panelIds = listOf("p1"),
                isDoubleSpread = false,
                borderless = true,
                gutterScale = 1.35f,
                marginScale = 0.85f,
                customPanelWeights = listOf(0.4f, 0.6f)
            ),
            ComicPage(
                pageIndex = 1,
                layoutTemplate = ComicPageLayoutTemplate.CLASSIC_4_UNEVEN,
                panelIds = listOf("p2"),
                isDoubleSpread = true,
                bleedOut = true
            )
        )
        val saved = store.saveChapter(
            ComicChapter(
                id = "ch_undo",
                projectId = projectId,
                chapterNumber = 1,
                title = "手排版式",
                format = ComicFormat.MANGA_PAGE,
                artStyle = ComicArtStyle.GUOFENG_INK,
                panels = listOf(p1, p2),
                pages = manualPages
            )
        )

        // 拆格：压入快照，原页模板/参数和另一页的手排设置全部保留。
        val split = store.splitPanel(projectId, saved.id, p1.id, saved)!!
        assertEquals(3, split.panels.size)
        assertEquals(2, split.pages.size)
        val splitPage0 = split.pages.single { it.pageIndex == 0 }
        assertEquals(ComicPageLayoutTemplate.HERO_TOP_3, splitPage0.layoutTemplate)
        assertEquals(1.35f, splitPage0.gutterScale, 0.001f)
        assertEquals(0.85f, splitPage0.marginScale, 0.001f)
        assertTrue(splitPage0.borderless)
        assertEquals(listOf(0.4f, 0.6f), splitPage0.customPanelWeights)
        assertEquals(listOf("p1", split.panels[1].id), splitPage0.panelIds)
        val splitPage1 = split.pages.single { it.pageIndex == 1 }
        assertEquals(ComicPageLayoutTemplate.CLASSIC_4_UNEVEN, splitPage1.layoutTemplate)
        assertEquals(listOf("p2"), splitPage1.panelIds)
        assertTrue(splitPage1.isDoubleSpread)
        assertTrue(splitPage1.bleedOut)
        assertEquals(2, split.panels[0].bubbles.size)
        assertEquals("第三句", split.panels[1].bubbles.single().text)
        assertTrue(store.canUndo(projectId, saved.id))
        assertEquals("拆分第 1 格", store.listSnapshots(projectId, saved.id).single().label)

        // 合并：同样压入快照，不调用 autoAssignPages 重建分页。
        val merged = store.mergeAdjacentPanels(
            projectId, saved.id, split.panels[0].id, split.panels[1].id, split
        )!!
        assertEquals(2, merged.panels.size)
        val mergedPage0 = merged.pages.single { it.pageIndex == 0 }
        assertEquals(ComicPageLayoutTemplate.HERO_TOP_3, mergedPage0.layoutTemplate)
        assertEquals(1.35f, mergedPage0.gutterScale, 0.001f)
        assertEquals(listOf("p1"), mergedPage0.panelIds)
        val mergedPage1 = merged.pages.single { it.pageIndex == 1 }
        assertEquals(ComicPageLayoutTemplate.CLASSIC_4_UNEVEN, mergedPage1.layoutTemplate)
        assertTrue(mergedPage1.isDoubleSpread)
        val mergedBubbles = merged.panels.first().bubbles
        assertEquals(3, mergedBubbles.size)
        assertEquals(listOf("第一句", "第二句", "第三句"), mergedBubbles.map { it.text })
        assertEquals(2, store.listSnapshots(projectId, saved.id).size)
        assertEquals("合并相邻分格", store.listSnapshots(projectId, saved.id).first().label)

        // 先撤销合并回到拆分态，再撤销拆分回到初始手排章节。
        val undoMerge = store.undoChapter(projectId, saved.id)!!
        assertEquals(3, undoMerge.panels.size)
        assertEquals(
            listOf("p1", split.panels[1].id),
            undoMerge.pages.single { it.pageIndex == 0 }.panelIds
        )
        assertEquals(manualPages[0].layoutTemplate, undoMerge.pages.single { it.pageIndex == 0 }.layoutTemplate)
        val undoAll = store.undoChapter(projectId, saved.id)!!
        assertEquals(saved.panels, undoAll.panels)
        assertEquals(saved.pages, undoAll.pages)
    }

    // -------------------------------------------------------------------------
    // P1-09 可恢复批量删除、版本核对与逐项结果
    // -------------------------------------------------------------------------

    @Test
    fun recyclingOwnerPreservesSharedArtUndoAndTheNewPrimary() {
        val store = ComicBookStore(tempFolder.root)
        val art = writeComicTestPng(store.panelImageFile("shared", "first", "p"))
        val initial = store.saveChapter(ComicChapter("first", "shared", 1, "初稿", panels = listOf(
            ComicPanel(id = "p", panelIndex = 0, visualPrompt = "晨光", status = ComicPanelStatus.READY,
                imagePath = art.absolutePath, historyImagePaths = listOf(art.absolutePath),
                candidates = listOf(ComicPanelCandidate("candidate", art.absolutePath)))
        )))
        val branch = store.branchEdition(initial)
        val branchPanel = branch.panels.single()
        assertTrue(branchPanel.imagePath != art.absolutePath && File(branchPanel.imagePath).isFile)
        assertEquals(branchPanel.imagePath, branchPanel.historyImagePaths.single())
        assertEquals(branchPanel.imagePath, branchPanel.candidates.single().imagePath)
        val backup = store.saveChapter(initial.copy(id = "backup", isPrimaryEdition = false))
        val edited = store.updateContinuity(initial, "天亮了")
        val result = store.deleteChaptersRecoverably("shared", listOf(edited.id), setOf(art.canonicalPath), mapOf(edited.id to edited))
        assertEquals(1, result.successCount)
        assertTrue(art.isFile)
        assertTrue(store.loadChapter("shared", backup.id)!!.panels.single().isUsable())
        assertFalse(store.canUndo("shared", edited.id))
        store.setPrimaryEdition("shared", branch.id, branch)
        assertEquals(1, store.restoreDeletedChapters("shared", result.trashBatchId).restoredCount)
        val undone = store.undoChapter("shared", edited.id)!!
        assertEquals("", undone.continuityNotes)
        assertFalse(undone.isPrimaryEdition)
        assertEquals(branch.id, store.listChapters("shared").single { it.isPrimaryEdition }.id)
        assertTrue(undone.panels.single().isUsable())
    }

    @Test
    fun p1_09_recoverableBatchDeleteVerifiesVersionsReportsFailuresAndRestores() {
        val store = ComicBookStore(tempFolder.root)
        val projectId = "p_trash"
        val image = writeComicTestPng(File(tempFolder.root, "trash_media.png"), 7)
        val ch1 = store.saveChapter(
            ComicChapter(
                id = "ch1",
                projectId = projectId,
                chapterNumber = 1,
                title = "一",
                panels = listOf(
                    ComicPanel(
                        id = "tp1",
                        panelIndex = 0,
                        visualPrompt = "雨夜",
                        imagePath = image.absolutePath,
                        status = ComicPanelStatus.READY
                    )
                )
            )
        )
        val ch2 = store.saveChapter(
            ComicChapter(id = "ch2", projectId = projectId, chapterNumber = 2, title = "二")
        )
        val ch3 = store.saveChapter(
            ComicChapter(id = "ch3", projectId = projectId, chapterNumber = 3, title = "三")
        )
        assertTrue(image.canonicalPath in store.allMediaPaths())

        val staleCh2 = ch2.copy(contentVersion = ch2.contentVersion + 99)
        val result = store.deleteChaptersRecoverably(
            projectId = projectId,
            chapterIds = listOf("ch1", "ch2", "ch3", "missing", "../escape"),
            protectedPaths = setOf(image.canonicalPath),
            expectedChapters = mapOf("ch1" to ch1, "ch2" to staleCh2)
        )
        assertEquals(5, result.requested)
        assertEquals(listOf("ch1"), result.succeededIds)
        assertEquals(1, result.successCount)
        assertEquals(4, result.failureCount)
        assertFalse(result.allSucceeded)
        assertTrue(result.failures.any { it.chapterId == "ch2" && it.reason.contains("版本") })
        assertTrue(result.failures.any { it.chapterId == "ch3" && it.reason.contains("版本") })
        assertTrue(result.failures.any { it.chapterId == "missing" })
        assertTrue(result.failures.any { it.chapterId == "../escape" })
        assertTrue(result.trashBatchId.isNotBlank())

        assertNull(store.loadChapter(projectId, "ch1"))
        assertNotNull(store.loadChapter(projectId, "ch2"))
        assertNotNull(store.loadChapter(projectId, "ch3"))
        assertFalse("回收站内章节媒体不应被其他章节清理逻辑误扫", image.canonicalPath in store.allMediaPaths())

        val batch = store.listRecoverableBatches(projectId).single { it.batchId == result.trashBatchId }
        assertEquals(listOf("ch1"), batch.chapterIds)

        // 恢复遇到同 ID 章节不得覆盖，逐项失败上抛且保留原回收批次。
        store.saveChapter(
            ComicChapter(id = "ch1", projectId = projectId, chapterNumber = 1, title = "新一")
        )
        val conflictRestore = store.restoreDeletedChapters(projectId, result.trashBatchId)
        assertTrue(conflictRestore.restoredIds.isEmpty())
        assertTrue(conflictRestore.failures.any { it.chapterId == "ch1" && it.reason.contains("已存在") })
        assertEquals("新一", store.loadChapter(projectId, "ch1")!!.title)

        // 另一批次正常恢复，并可再次列出时自动消失。
        val deleteCh3 = store.deleteChaptersRecoverably(
            projectId = projectId,
            chapterIds = listOf("ch3"),
            expectedChapters = mapOf("ch3" to ch3)
        )
        assertEquals(listOf("ch3"), deleteCh3.succeededIds)
        assertTrue(deleteCh3.trashBatchId.isNotBlank())
        val restored = store.restoreDeletedChapters(projectId, deleteCh3.trashBatchId)
        assertEquals(listOf("ch3"), restored.restoredIds)
        assertTrue(restored.failures.isEmpty())
        assertEquals("三", store.loadChapter(projectId, "ch3")!!.title)
        assertFalse(store.listRecoverableBatches(projectId).any { it.batchId == deleteCh3.trashBatchId })
        val restoreAgain = store.restoreDeletedChapters(projectId, deleteCh3.trashBatchId)
        assertTrue(restoreAgain.restoredIds.isEmpty())
        assertTrue(restoreAgain.failures.isNotEmpty())
    }

    // -------------------------------------------------------------------------
    // P1-04 全书重试分类与报告
    // -------------------------------------------------------------------------

    @Test
    fun p1_04_retryPlanSeparatesFailedFromPendingUnselectedAndRedraw() {
        val png = writeComicTestPng(File(tempFolder.root, "retry_panel.png"), 3)
        val missingPath = File(tempFolder.root, "missing_panel.png").absolutePath
        val ch1 = ComicChapter(
            id = "ch1",
            projectId = "p_retry",
            chapterNumber = 1,
            title = "第一章",
            panels = listOf(
                ComicPanel(
                    id = "failed",
                    panelIndex = 0,
                    visualPrompt = "失败格",
                    status = ComicPanelStatus.FAILED,
                    failureReason = "接口超时"
                ),
                ComicPanel(
                    id = "vision_failed",
                    panelIndex = 1,
                    visualPrompt = "质检失败格",
                    imagePath = png.absolutePath,
                    status = ComicPanelStatus.READY,
                    qualityStatus = ComicQualityStatus.VISION_FAILED,
                    qualityScore = 20
                ),
                ComicPanel(
                    id = "missing_file",
                    panelIndex = 2,
                    visualPrompt = "成图缺失格",
                    imagePath = missingPath,
                    status = ComicPanelStatus.READY
                ),
                ComicPanel(
                    id = "draft",
                    panelIndex = 3,
                    visualPrompt = "纯草稿格",
                    status = ComicPanelStatus.PENDING
                ),
                ComicPanel(
                    id = "unselected",
                    panelIndex = 4,
                    visualPrompt = "候选待选格",
                    status = ComicPanelStatus.PENDING,
                    candidates = listOf(
                        ComicPanelCandidate(id = "cand1", imagePath = png.absolutePath)
                    )
                ),
                ComicPanel(
                    id = "redraw",
                    panelIndex = 5,
                    visualPrompt = "待重绘格",
                    imagePath = png.absolutePath,
                    status = ComicPanelStatus.READY,
                    qualityStatus = ComicQualityStatus.VISION_PASSED,
                    qualityScore = 92,
                    needsRedraw = true
                ),
                ComicPanel(
                    id = "low_score",
                    panelIndex = 6,
                    visualPrompt = "低分待复核格",
                    imagePath = png.absolutePath,
                    status = ComicPanelStatus.READY,
                    qualityStatus = ComicQualityStatus.LOCAL_ONLY,
                    qualityScore = 55
                ),
                ComicPanel(
                    id = "healthy",
                    panelIndex = 7,
                    visualPrompt = "健康格",
                    imagePath = png.absolutePath,
                    status = ComicPanelStatus.READY,
                    qualityStatus = ComicQualityStatus.VISION_PASSED,
                    qualityScore = 92
                )
            )
        )
        val ch2 = ComicChapter(
            id = "ch2",
            projectId = "p_retry",
            chapterNumber = 2,
            title = "第二章",
            panels = listOf(
                ComicPanel(
                    id = "ch2_failed",
                    panelIndex = 0,
                    visualPrompt = "第二章失败格",
                    status = ComicPanelStatus.FAILED,
                    errorMessage = "网络错误"
                )
            )
        )
        // 输入顺序故意打乱：计划应按阅读顺序输出，且只把 FAILED 作为默认可付费目标。
        val plan = buildComicBookRetryPlan(listOf(ch2, ch1))
        assertEquals("ch1", plan.items.first().chapterId)
        assertEquals(8, plan.items.size)
        assertEquals(4, plan.count(ComicRetryCategory.FAILED))
        assertEquals(2, plan.count(ComicRetryCategory.PENDING_REVIEW))
        assertEquals(1, plan.count(ComicRetryCategory.UNSELECTED))
        assertEquals(1, plan.count(ComicRetryCategory.NEEDS_REDRAW))
        assertTrue(plan.hasDefaultTargets())
        assertEquals(4, plan.failedItems.size)
        val targets = plan.defaultTargetPanelIdsByChapter()
        assertEquals(setOf("failed", "vision_failed", "missing_file"), targets["ch1"])
        assertEquals(setOf("ch2_failed"), targets["ch2"])
        assertEquals(setOf("ch1", "ch2"), targets.keys)
        assertFalse("draft" in targets["ch1"].orEmpty())
        assertFalse("unselected" in targets["ch1"].orEmpty())
        assertFalse("redraw" in targets["ch1"].orEmpty())
        assertFalse("low_score" in targets["ch1"].orEmpty())
        assertFalse("healthy" in targets["ch1"].orEmpty())
        assertEquals("接口超时", plan.items.single { it.panelId == "failed" }.reason)
        assertEquals(
            ComicRetryCategory.PENDING_REVIEW,
            plan.items.single { it.panelId == "draft" }.category
        )
        assertEquals(
            ComicRetryCategory.UNSELECTED,
            plan.items.single { it.panelId == "unselected" }.category
        )
        assertEquals(
            ComicRetryCategory.NEEDS_REDRAW,
            plan.items.single { it.panelId == "redraw" }.category
        )
        assertEquals(
            ComicRetryCategory.PENDING_REVIEW,
            plan.items.single { it.panelId == "low_score" }.category
        )
        assertTrue(plan.items.all { it.reason.isNotBlank() })

        val report = ComicBookRetryReport(
            attemptedPanels = 4,
            succeededPanels = 3,
            failedPanels = 1,
            skippedPanels = 4,
            skippedByCategory = mapOf(
                ComicRetryCategory.PENDING_REVIEW to 2,
                ComicRetryCategory.UNSELECTED to 1,
                ComicRetryCategory.NEEDS_REDRAW to 1
            ),
            failureMessages = listOf("第 2 话第 1 格：网络错误"),
            succeededPanelIds = listOf("failed", "vision_failed", "missing_file"),
            failedPanelIds = listOf("ch2_failed"),
            remainingFailedPanels = 2
        )
        val summary = report.summaryText()
        assertTrue(summary.contains("成功 3 格"))
        assertTrue(summary.contains("失败 1 格"))
        assertTrue(summary.contains("跳过 4 格"))
        assertTrue(summary.contains("仍剩 2 格"))
    }

    // -------------------------------------------------------------------------
    // 多版本主稿：同组唯一、改名/版本核对、规范化
    // -------------------------------------------------------------------------

    @Test
    fun multiVersion_primaryEditionIsUniquePerGroupAndNormalizesDuplicates() {
        val store = ComicBookStore(tempFolder.root)
        val projectId = "p_editions"
        val base = ComicChapter(
            id = "ch1",
            projectId = projectId,
            chapterNumber = 1,
            title = "第一章",
            editionLabel = "原版",
            isPrimaryEdition = true,
            createdAtMs = 100L,
            updatedAtMs = 100L
        )
        val ch1 = store.saveChapter(base)
        val alt = store.saveChapter(
            base.copy(
                id = "ch1_alt",
                title = "第一章重制",
                editionLabel = "重制版",
                isPrimaryEdition = false,
                createdAtMs = 200L,
                updatedAtMs = 200L
            )
        )
        val duplicate = store.saveChapter(
            base.copy(
                id = "ch1_dup",
                title = "第一章备份",
                editionLabel = "备份版",
                isPrimaryEdition = true,
                createdAtMs = 300L,
                updatedAtMs = 300L
            )
        )
        store.saveChapter(
            base.copy(
                id = "ch2",
                chapterNumber = 2,
                title = "第二章",
                editionLabel = "",
                isPrimaryEdition = true,
                createdAtMs = 400L,
                updatedAtMs = 400L
            )
        )
        val sub1 = store.saveChapter(
            base.copy(
                id = "ch1_sub1",
                chapterNumber = 1,
                parentChapterNumber = 1,
                subEpisodeIndex = 1,
                subEpisodeTotal = 2,
                title = "第一章子话一",
                isPrimaryEdition = true,
                createdAtMs = 500L,
                updatedAtMs = 500L
            )
        )
        assertEquals(ch1.editionGroupKey(), alt.editionGroupKey())
        assertEquals(ch1.editionGroupKey(), duplicate.editionGroupKey())
        assertTrue(ch1.editionGroupKey() != sub1.editionGroupKey())

        val updatedAlt = store.setPrimaryEdition(projectId, alt.id, expectedChapter = alt)!!
        assertTrue(updatedAlt.isPrimaryEdition)
        val afterSet = store.listChapters(projectId)
        val group = afterSet.filter { it.editionGroupKey() == ch1.editionGroupKey() }
        assertEquals(listOf("ch1_alt"), group.filter { it.isPrimaryEdition }.map { it.id })
        assertFalse(afterSet.single { it.id == "ch1" }.isPrimaryEdition)
        assertFalse(afterSet.single { it.id == "ch1_dup" }.isPrimaryEdition)
        assertTrue(afterSet.single { it.id == "ch2" }.isPrimaryEdition)
        assertTrue(afterSet.single { it.id == "ch1_sub1" }.isPrimaryEdition)
        // Primary selection belongs to the entire group. Single-chapter undo cannot roll it back.
        assertFalse(store.canUndo(projectId, alt.id))
        assertFalse(store.canUndo(projectId, ch1.id))

        val staleAlt = updatedAlt.copy(contentVersion = updatedAlt.contentVersion + 5)
        val staleError = runCatching {
            store.setPrimaryEdition(projectId, alt.id, expectedChapter = staleAlt)
        }.exceptionOrNull()
        assertTrue(staleError is IllegalStateException)

        val rawLabel = "  " + "导演剪辑版".repeat(10) + "  "
        val relabeled = store.updateEditionLabel(
            projectId = projectId,
            chapterId = alt.id,
            editionLabel = rawLabel,
            expectedChapter = updatedAlt
        )!!
        assertEquals(rawLabel.trim().take(40), relabeled.editionLabel)
        val snapshotCountAfterRelabel = store.listSnapshots(projectId, alt.id).size
        val unchanged = store.updateEditionLabel(
            projectId = projectId,
            chapterId = alt.id,
            editionLabel = relabeled.editionLabel,
            expectedChapter = relabeled
        )!!
        assertEquals(relabeled, unchanged)
        assertEquals(snapshotCountAfterRelabel, store.listSnapshots(projectId, alt.id).size)
        val staleLabelError = runCatching {
            store.updateEditionLabel(projectId, alt.id, "旧版本写入", expectedChapter = updatedAlt)
        }.exceptionOrNull()
        assertTrue(staleLabelError is IllegalStateException)

        // 另一项目专门验证重复主稿与零主稿组的规范化。
        val p2 = "p_editions_norm"
        store.saveChapter(
            base.copy(id = "n1", projectId = p2, isPrimaryEdition = true, createdAtMs = 10L, updatedAtMs = 10L)
        )
        store.saveChapter(
            base.copy(id = "n1b", projectId = p2, isPrimaryEdition = true, createdAtMs = 20L, updatedAtMs = 20L)
        )
        store.saveChapter(
            base.copy(
                id = "n2",
                projectId = p2,
                chapterNumber = 2,
                isPrimaryEdition = false,
                createdAtMs = 30L,
                updatedAtMs = 30L
            )
        )
        store.saveChapter(
            base.copy(
                id = "n2b",
                projectId = p2,
                chapterNumber = 2,
                isPrimaryEdition = false,
                createdAtMs = 40L,
                updatedAtMs = 40L
            )
        )
        val changed = store.normalizePrimaryEditions(p2)
        assertEquals(2, changed)
        val normalized = store.listChapters(p2).associateBy { it.id }
        assertTrue(normalized.getValue("n1").isPrimaryEdition)
        assertFalse(normalized.getValue("n1b").isPrimaryEdition)
        assertTrue(normalized.getValue("n2").isPrimaryEdition)
        assertFalse(normalized.getValue("n2b").isPrimaryEdition)
        assertEquals(0, store.normalizePrimaryEditions(p2))

        val changedPreferred = store.normalizePrimaryEditions(p2, preferredChapterId = "n1b")
        assertEquals(2, changedPreferred)
        val afterPreferred = store.listChapters(p2).associateBy { it.id }
        assertTrue(afterPreferred.getValue("n1b").isPrimaryEdition)
        assertFalse(afterPreferred.getValue("n1").isPrimaryEdition)
        assertTrue(afterPreferred.getValue("n2").isPrimaryEdition)
    }
}
