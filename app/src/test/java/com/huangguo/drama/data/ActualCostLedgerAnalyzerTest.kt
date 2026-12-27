package com.huangguo.drama.data

import com.huangguo.drama.domain.model.ActualCostLedgerEntry
import com.huangguo.drama.domain.model.ImageRequestInfo
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ActualCostLedgerAnalyzerTest {

    private val json = Json { encodeDefaults = true }

    private fun entry(
        id: String,
        shotId: String,
        timestamp: Long,
        amountCny: Double,
        outcome: String = "SUCCEEDED",
        providerId: String = "seedance",
        providerName: String = "即梦 Seedance"
    ) = ActualCostLedgerEntry(
        id = id,
        timestamp = timestamp,
        shotId = shotId,
        providerId = providerId,
        providerName = providerName,
        modelName = "seedance-v1",
        action = "SUBMIT",
        amountCny = amountCny,
        outcome = outcome,
        costBasis = if (outcome == "SUCCEEDED") "provider_rate_estimate" else "rejected_before_task_acceptance"
    )

    @Test
    fun `parse skips blank and corrupt lines and keeps valid entries`() {
        val valid = json.encodeToString(entry("e1", "shot_1", 1_000L, 1.8))
        val lines = listOf(
            "",
            "   ",
            valid,
            "{not json",
            "{\"id\":\"broken\"}",
            json.encodeToString(entry("e2", "shot_2", 2_000L, 0.0, outcome = "REJECTED"))
        )

        val parsed = ActualCostLedgerAnalyzer.parseLines(lines)
        assertEquals(2, parsed.size)
        assertEquals(listOf("e1", "e2"), parsed.map { it.id })
    }

    @Test
    fun clearedCostsAndImportedHistoryStayInProjectTotalsOnly() {
        val carry = entry("old", "", 1000L, 1.8).copy(projectId = "book", action = BUDGET_CARRY)
        val copy = carry.copy(id = "copy", projectId = "restored", historicalCopy = true)
        val cleared = listOf(carry, copy)
        assertEquals(1.8, ActualCostLedgerAnalyzer.projectTotals(cleared, "book").amountCny, 0.0001)
        assertEquals(1.8, ActualCostLedgerAnalyzer.projectTotals(cleared, "restored").amountCny, 0.0001)
        assertTrue(cleared.none { it.isVisibleCostDetail })

        val rows = cleared + listOf(
            entry("new", "shot", 2000L, 0.5),
            entry("unrelated", "shot", 3000L, 8.0).copy(projectId = "other"),
            entry("rejected", "shot", 4000L, 0.0, "REJECTED"),
            entry("rejected_copy", "shot", 5000L, 0.0, "REJECTED").copy(historicalCopy = true)
        )
        val totals = ActualCostLedgerAnalyzer.projectTotals(rows, "book") { it == "shot" }
        assertEquals(2.3, totals.amountCny, 0.0001)
        assertEquals(1, totals.rejectedCount)
        assertEquals(listOf("new", "unrelated", "rejected"), rows.filter { it.isVisibleCostDetail }.map { it.id })
    }

    @Test
    fun historicalCopiesDoNotInflateGlobalCosts() {
        val payment = entry("payment", "shot", 1000L, 2.0)
        val copy = payment.copy(id = "imported", projectId = "restored", historicalCopy = true)
        val summary = ActualCostLedgerAnalyzer.summarize(listOf(payment, copy))
        assertEquals(2.0, summary.totalAmountCny, 0.0001)
        assertEquals(1, summary.entryCount)
        assertEquals(listOf("payment"), summary.recentEntries.map { it.id })
    }
    @Test
    fun `summarize aggregates totals and project episode provider dimensions`() {
        val entries = listOf(
            entry("e1", "shot_1", 1_000L, 1.8),
            entry("e2", "shot_2", 2_000L, 2.4),
            entry("e3", "shot_1", 3_000L, 0.0, outcome = "REJECTED"),
            entry("e4", "shot_orphan", 4_000L, 0.9, providerId = "kling", providerName = "可灵 Kling")
        )
        val context = mapOf(
            "shot_1" to LedgerShotContext("ep_1", "第1集 开篇", "proj_1", "测试项目"),
            "shot_2" to LedgerShotContext("ep_2", "第2集 反击", "proj_1", "测试项目")
        )

        val summary = ActualCostLedgerAnalyzer.summarize(entries, context, recentLimit = 2)

        assertEquals(4, summary.entryCount)
        assertEquals(3, summary.succeededCount)
        assertEquals(1, summary.rejectedCount)
        assertEquals(5.1, summary.totalAmountCny, 0.0001)
        assertEquals(0, summary.totalDurationSeconds)
        assertEquals(1_000L, summary.firstTimestamp)
        assertEquals(4_000L, summary.lastTimestamp)
        assertEquals(2, summary.recentEntries.size)
        assertEquals("e4", summary.recentEntries.first().id)

        val project = summary.byProject.first { it.key == "proj_1" }
        assertEquals(3, project.entryCount)
        assertEquals(2, project.succeededCount)
        assertEquals(1, project.rejectedCount)
        assertEquals(4.2, project.amountCny, 0.0001)

        val unknownProject = summary.byProject.first { it.key == ActualCostLedgerAnalyzer.UNKNOWN_PROJECT_KEY }
        assertEquals(1, unknownProject.entryCount)

        assertEquals(2, summary.byEpisode.count { it.key == "ep_1" || it.key == "ep_2" })
        assertEquals(3, summary.byProvider.first { it.key == "seedance" }.entryCount)
        assertEquals(1, summary.byProvider.first { it.key == "kling" }.entryCount)
    }

    @Test
    fun comicStagesAndChapterLabelsAreScopedToTheOwningProject() {
        val chapters = listOf(
            LedgerShotContext("ch", "初遇", "a", "原作"),
            LedgerShotContext("ch", "重逢", "b", "新版")
        )
        val base = entry("first", "panel", 1_000, 0.5).copy(projectId = " a ", episodeId = "ch", action = "COMIC_CANDIDATE")
        val rows = listOf(
            base, base.copy(id = "second", action = "COMIC_INPAINT"),
            base.copy(id = "third", action = "COMIC_REDRAW"),
            base.copy(id = "fourth", projectId = "b", shotId = "", stage = " VISION ", action = "COMIC_VISION"),
            base.copy(id = "fifth", projectId = "b", shotId = "", stage = "SCRIPT", action = "COMIC_SCRIPT")
        )
        val summary = ActualCostLedgerAnalyzer.summarize(rows, chapters = chapters)
        assertEquals(mapOf("初遇" to 1.5, "重逢" to 1.0), summary.byEpisode.associate { it.label to it.amountCny })
        assertEquals(setOf("candidate", "inpaint", "redraw", "vision", "script"), summary.byStage.keys)
        val csv = ActualCostLedgerAnalyzer.toCsv(rows, chapters = chapters)
        assertTrue(csv.contains(",原作,初遇,panel,"))
        assertTrue(csv.contains(",新版,重逢,,"))
        val stageIndex = csv.lineSequence().first().split(',').indexOf("stage")
        assertEquals(16, stageIndex)
        assertEquals("candidate", csv.lineSequence().drop(1).first().split(',')[stageIndex])
    }

    @Test
    fun `summarize returns empty summary for no entries`() {
        val summary = ActualCostLedgerAnalyzer.summarize(emptyList())
        assertEquals(0, summary.entryCount)
        assertEquals(0.0, summary.totalAmountCny, 0.0)
        assertTrue(summary.byProject.isEmpty())
        assertTrue(summary.recentEntries.isEmpty())
    }

    @Test
    fun imageDetailsSurviveLedgerRoundTripAlongsideOlderEntries() {
        val old = entry("old", "shot_1", 1_000L, 0.1)
        val details = ImageRequestInfo("1536x1024", 2, null, "edits", true)
        val current = old.copy(id = "new", imageRequest = details)
        val parsed = ActualCostLedgerAnalyzer.parseLines(listOf(Json.encodeToString(old), json.encodeToString(current)))
        assertEquals(listOf(old, current), parsed)
        val csv = ActualCostLedgerAnalyzer.toCsv(parsed)
        assertTrue(csv.contains("image_size,input_image_count,submitted_seed,image_endpoint,native_mask"))
        assertTrue(csv.contains(",1536x1024,2,,edits,true"))
    }

    @Test
    fun `csv export escapes separators quotes and newlines`() {
        val entries = listOf(
            entry("e1", "shot_1", 1_000L, 1.8),
            entry("e2", "shot_2", 2_000L, 0.0, outcome = "REJECTED").copy(
                errorMessage = "http 429, \"rate limit\"\nretry later"
            )
        )
        val context = mapOf("shot_1" to LedgerShotContext("ep_1", "第1集 开篇", "proj_1", "测试项目"))

        val csv = ActualCostLedgerAnalyzer.toCsv(entries, context)
        val lines = csv.split("\n")
        assertTrue(lines[0].startsWith("timestamp,time_iso,project,episode,shot_id"))
        assertTrue(lines[1].contains("测试项目"))
        assertTrue(lines[1].contains("1.8000"))
        // 含逗号 / 引号 / 换行的错误信息必须被整体引用并转义
        assertTrue(csv.contains("\"http 429, \"\"rate limit\"\""))
        assertTrue(csv.contains("retry later"))
    }
}
