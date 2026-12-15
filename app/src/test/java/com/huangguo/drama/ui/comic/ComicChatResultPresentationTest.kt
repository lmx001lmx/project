package com.huangguo.drama.ui.comic

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ComicChatResultPresentationTest {

    @Test
    fun incompleteChapterGoesToStoryboardAndRenderingInsteadOfClaimingReady() {
        val result = buildComicChatResultPresentation(
            chapterModel().copy(panelCount = 8, readyPanelCount = 3, pendingReviewCount = 2)
        )

        assertEquals(ComicChatResultStage.InProgress, result.stage)
        assertEquals("已出图 3/8 格", result.progressLabel)
        assertEquals("去阅读器继续完成 5 格", result.primaryActionLabel)
        assertTrue(result.nextStepLabel.contains("还差 5 格"))
        assertTrue(result.primaryEnabled)
    }

    @Test
    fun pendingInspectionAndFailedPanelsKeepCompleteChapterInReview() {
        val pending = buildComicChatResultPresentation(
            chapterModel().copy(pendingReviewCount = 2, qualityPassed = true)
        )
        assertEquals(ComicChatResultStage.NeedsReview, pending.stage)
        assertEquals("待补检", pending.statusLabel)
        assertEquals("去阅读器补检 2 格", pending.primaryActionLabel)

        val failed = buildComicChatResultPresentation(
            chapterModel().copy(failedPanelCount = 1, qualityScore = 62, qualityPassed = true)
        )
        assertEquals(ComicChatResultStage.NeedsReview, failed.stage)
        assertEquals("待修复", failed.statusLabel)
        assertTrue(failed.qualityNote.contains("质检未通过（62 分）"))
    }

    @Test
    fun allPanelsAndQualityChecksReadyOfferReading() {
        val result = buildComicChatResultPresentation(
            chapterModel().copy(qualityScore = 91, qualityPassed = true)
        )

        assertEquals(ComicChatResultStage.Ready, result.stage)
        assertEquals("全部就绪", result.statusLabel)
        assertEquals("阅读漫画", result.primaryActionLabel)
        assertEquals("质检通过 · 91 分", result.qualityNote)
        assertTrue(result.primaryEnabled)
    }

    @Test
    fun missingChapterIdentifierDisablesNavigationAndInvalidCountsCannotOverflow() {
        val missingId = buildComicChatResultPresentation(chapterModel().copy(chapterId = ""))
        assertFalse(missingId.primaryEnabled)
        assertTrue(missingId.nextStepLabel.contains("缺少章节标识"))

        val invalidCounts = buildComicChatResultPresentation(
            chapterModel().copy(panelCount = 4, readyPanelCount = 20, qualityPassed = true)
        )
        assertEquals("已出图 4/4 格", invalidCounts.progressLabel)
        assertEquals(ComicChatResultStage.Ready, invalidCounts.stage)
    }

    @Test
    fun omnibusOnlyClaimsReadyWhenItHasDeliverableFiles() {
        val pending = buildComicChatResultPresentation(
            chapterModel().copy(chapterId = "", panelCount = 0, readyPanelCount = 0,
                omnibusChapterIds = listOf("one", "two"))
        )
        assertEquals(ComicChatResultStage.InProgress, pending.stage)
        assertEquals("暂无可分享的合集文件", pending.nextStepLabel)
        assertFalse(pending.showPrimaryAction)

        val deliveredModel = chapterModel().copy(chapterId = "", panelCount = 0, readyPanelCount = 0,
            omnibusChapterIds = listOf("one", "two"), exportedPdfPath = "/volume.pdf")
        val delivered = buildComicChatResultPresentation(deliveredModel)
        assertEquals(ComicChatResultStage.Ready, delivered.stage)
        assertEquals("PDF 已生成", buildComicChatResultExportSummary(deliveredModel))
    }

    private fun chapterModel() = ComicChatCardModel(
        chapterId = "chapter-1",
        chapterNumber = 1,
        title = "第一话",
        formatLabel = "竖屏条漫",
        artStyleLabel = "电影写实漫",
        panelCount = 4,
        readyPanelCount = 4
    )

}
