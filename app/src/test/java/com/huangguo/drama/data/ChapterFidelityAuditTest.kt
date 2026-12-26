package com.huangguo.drama.data

import com.huangguo.drama.data.local.EpisodeSummaryRow
import com.huangguo.drama.data.remote.BudgetExceededException
import com.huangguo.drama.data.remote.FidelityDialoguePatch
import com.huangguo.drama.data.remote.HttpAdapterSupport
import com.huangguo.drama.data.remote.LlmScriptGenerator
import com.huangguo.drama.domain.DialogueStatus
import com.huangguo.drama.domain.NovelFidelityChecker
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.StoryboardShot
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChapterFidelityAuditTest {
    private val episode = Episode("e", "p", 1, "雨", "", sourceNovelText = "  “等我回来。”“等我回来。”")
    private val shot = StoryboardShot("s", "e", "p", 1, visualPrompt = "雨", dialogue = "")

    @Test
    fun shortNarrationRequiresEvidenceAndEmptySourceGetsNoPass() {
        fun report(source: String, narration: String) = NovelFidelityChecker.analyze(
            episode.copy(sourceNovelText = source), listOf(shot.copy(narration = narration)), emptyList())
        val source = "门开了。灯灭了。他死了。"
        val unrelated = report(source, "今天的花开得真漂亮。")
        assertEquals(0, unrelated.overallFidelityPercent)
        assertEquals(3, unrelated.missingNarrationSentences.size)
        assertEquals(100, report(source, source).overallFidelityPercent)
        val empty = report("……", "无关旁白")
        assertEquals(0, empty.overallFidelityPercent)
        assertFalse(empty.suggestions.any { "可直接进入" in it })
    }

    @Test
    fun replacementRejectsNewShotsAndEditsSinceConfirmation() {
        val input = ChapterAdaptationInput(episode, listOf(shot))
        input.requireUnchanged(episode, listOf(shot))
        assertTrue(runCatching { input.requireUnchanged(episode, listOf(shot.copy(narration = "手工修改"))) }.isFailure)
        assertTrue(runCatching { input.requireUnchanged(episode.copy(sourceNovelText = "刚修改"), listOf(shot)) }.isFailure)
        assertTrue(runCatching { ChapterAdaptationInput(episode, emptyList()).requireUnchanged(episode, listOf(shot)) }.isFailure)
    }

    @Test
    fun serialBatchWaitsForEarlierChaptersEvenWithReversedSelection() = runTest {
        val rows = listOf(2, 1).map { EpisodeSummaryRow("e$it", "p", it, "标题", "") }
        val sequence = mutableListOf<String>()
        runFaithfulBatch(rows, emptyList(), { _, _, _ -> }) { id ->
            if (id == "e2") assertEquals(listOf("e1"), sequence)
            kotlinx.coroutines.delay(5)
            sequence += id
            Result.success(listOf(shot))
        }
        assertEquals(listOf("e1", "e2"), sequence)
    }

    @Test
    fun repeatedSpeechConsumesDistinctPositionsAndNeverCountsNarration() {
        val result = NovelFidelityChecker.analyze(episode, listOf(shot.copy(narration = "等我回来。")), emptyList())
        assertEquals(0, result.dialogueCoveragePercent)
        assertEquals(0, result.overallFidelityPercent)
        assertEquals(listOf("等我回来。", "等我回来。"), result.missingDialogues)
        assertEquals(listOf(DialogueStatus.NARRATED, DialogueStatus.MISSING), result.dialogueChecks.map { it.status })
        result.dialogueChecks.forEach { assertEquals(it.text, episode.sourceNovelText.substring(it.start, it.endExclusive)) }
        val split = listOf(shot.copy(dialogue = "等我"), shot.copy(id = "s2", shotIndex = 2, dialogue = "回来。"))
        assertEquals(50, NovelFidelityChecker.analyze(episode, split, emptyList()).dialogueCoveragePercent)
    }

    @Test
    fun outOfOrderAndIncorrectSpeakerAreSeparateDifferences() {
        val source = "林深说：“快走！”苏晚：“等我。”"
        val actor = CharacterAsset("lin", "p", "林深", "主角", "短发", "黑衣")
        val checks = NovelFidelityChecker.checkDialogues(source,
            listOf(shot.copy(dialogue = "等我。\n苏晚：快走！")), listOf(actor))
        assertEquals(listOf(DialogueStatus.WRONG_SPEAKER, DialogueStatus.OUT_OF_ORDER), checks.map { it.status })
    }

    @Test
    fun speechModifiersDoNotBecomePartOfTheSpeakerName() {
        val actor = CharacterAsset("shen", "p", "沈砚", "主角", "短发", "黑衣")
        for (verb in listOf("沉声说道", "冷笑道", "低声问道")) {
            val source = "沈砚$verb：“等我。”"
            val correct = shot.copy(dialogue = "沈砚：等我。", characterIds = listOf(actor.id))
            assertEquals(DialogueStatus.MATCHED, NovelFidelityChecker.checkDialogues(source, listOf(correct), listOf(actor)).single().status)
            assertEquals(DialogueStatus.WRONG_SPEAKER, NovelFidelityChecker.checkDialogues(source, listOf(correct.copy(dialogue = "苏晚：等我。")), listOf(actor)).single().status)
        }
    }

    @Test
    fun latinCharacterNamesRequireWholeWordsAndEmptyWorkHasZeroEta() {
        val actor = CharacterAsset("ann", "p", "Ann", "主角", "short hair", "coat")
        val report = NovelFidelityChecker.analyze(episode.copy(sourceNovelText = "Anna arrived."), listOf(shot), listOf(actor))
        assertTrue(report.missingCharacterIds.isEmpty())
        val estimate = com.huangguo.drama.domain.ProductionCostEstimator.estimateEpisode(emptyList())
        assertEquals(0, estimate.estimatedSeconds)
        assertTrue(estimate.summary.endsWith("约 0 分钟"))
    }

    @Test
    fun bothPatchActionsRequireSourceIdentityAndAnActualAnchor() {
        val generator = LlmScriptGenerator(HttpAdapterSupport(OkHttpClient()))
        val missing = NovelFidelityChecker.checkDialogues("“我不走。”", listOf(shot), emptyList())
        fun validate(patch: FidelityDialoguePatch) = generator.sanitizeFidelityPatches(
            listOf(patch), listOf(shot), emptyList(), emptySet(), missing, "e")
        for (action in listOf("UPDATE_SHOT", "INSERT_AFTER")) {
            val patch = FidelityDialoguePatch(action, shot.id, sourceStart = 1, episodeId = "e")
            assertEquals("「我不走。」", validate(patch).single().dialogue)
            assertTrue(validate(patch.copy(dialogue = "我走。")).isEmpty())
            assertTrue(validate(patch.copy(dialogue = "我不走。别等我。")).isEmpty())
            assertTrue(validate(patch.copy(episodeId = "foreign")).isEmpty())
            assertTrue(validate(patch.copy(sourceStart = 2)).isEmpty())
            assertTrue(validate(patch.copy(targetShotId = "deleted")).isEmpty())
        }
    }

    @Test
    fun crossingShotNeedsConfirmationAndRulesTrackRenumbering() {
        assertNull(inferChapterCut("上章", "下章", listOf(shot.copy(narration = "上章下章"))))
        val rule = ContinuityEntry("rule", "p", ContinuityCategory.PROP, "伞", "红伞", 2, 2)
        assertEquals(3, remapContinuity(rule, split = 2).endEpisodeIndex)
        assertFalse(remapContinuity(rule, deleted = setOf(2)).isActive)
        val merged = remapContinuity(rule, deleted = setOf(2), mergeInto = 1)
        assertTrue(merged.isActive)
        assertEquals(1, merged.startEpisodeIndex)
        assertEquals(1, merged.endEpisodeIndex)
    }

    @Test
    fun progressUsesCurrentChapterNumberWithoutDuplicatingImportedHeadings() = runTest {
        val titles = listOf(" 第一章：雨夜 ", "第12集 归途", "第3章", "终章", " ")
        val rows = titles.mapIndexed { i, title -> EpisodeSummaryRow("e$i", "p", i + 1, title, "") }
        val labels = mutableListOf<String>()
        runFaithfulBatch(rows, emptyList(), { _, _, text -> labels += text.substringAfter("：") }) {
            Result.success(listOf(shot))
        }
        assertEquals(listOf("第1章 雨夜", "第2章 归途", "第3章", "第4章 终章", "第5章"), labels)
    }

    @Test
    fun partialFailureAndRequestInterruptionReportEveryOutcomeAndStopRequests() = runTest {
        val rows = (1..4).map { EpisodeSummaryRow("e$it", "p", it, "章节$it", "") }
        val requested = mutableListOf<String>()
        val err = runCatching {
            runFaithfulBatch(rows, listOf("已拆章"), { _, _, _ -> }) { id ->
                requested += id
                when (id) {
                    "e1" -> Result.success(listOf(shot))
                    "e2" -> Result.failure(IllegalStateException("缺正文"))
                    else -> Result.failure(BudgetExceededException("改编断点无法读取"))
                }
            }
        }.exceptionOrNull()
        assertTrue(err is BudgetExceededException)
        assertEquals(listOf("e1", "e2", "e3"), requested)
        for (text in listOf("成功 1", "已拆章", "缺正文", "改编断点无法读取", "章节4")) assertTrue(text in err?.message.orEmpty())
    }
}
