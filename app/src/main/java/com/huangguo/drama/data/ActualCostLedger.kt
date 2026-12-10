package com.huangguo.drama.data

import com.huangguo.drama.domain.model.ActualCostLedgerEntry
import kotlinx.serialization.json.Json
import java.util.Locale

/**
 * 账本维度聚合（按项目 / 章节 / 引擎）。
 */
data class LedgerGroupSummary(
    val key: String,
    val label: String,
    val entryCount: Int,
    val succeededCount: Int,
    val rejectedCount: Int,
    val amountCny: Double,
    val durationSeconds: Int
)

/**
 * 实际花费账本汇总。
 *
 * 金额口径与 [com.huangguo.drama.data.remote.VideoGenerationCoordinator] 写入时一致：
 * 仅「已被云端受理并成功」的提交计入金额，被拒绝的提交金额为 0 但保留记录用于排障。
 */
data class ActualCostLedgerSummary(
    val entryCount: Int,
    val succeededCount: Int,
    val rejectedCount: Int,
    val totalAmountCny: Double,
    val totalDurationSeconds: Int,
    val firstTimestamp: Long,
    val lastTimestamp: Long,
    val byProject: List<LedgerGroupSummary>,
    val byEpisode: List<LedgerGroupSummary>,
    val byProvider: List<LedgerGroupSummary>,
    val recentEntries: List<ActualCostLedgerEntry>
) {
    companion object {
        val EMPTY = ActualCostLedgerSummary(
            entryCount = 0,
            succeededCount = 0,
            rejectedCount = 0,
            totalAmountCny = 0.0,
            totalDurationSeconds = 0,
            firstTimestamp = 0L,
            lastTimestamp = 0L,
            byProject = emptyList(),
            byEpisode = emptyList(),
            byProvider = emptyList(),
            recentEntries = emptyList()
        )
    }
}

/**
 * 分镜到章节 / 项目的归属信息，用于把账本条目还原到业务维度。
 */
data class LedgerShotContext(
    val episodeId: String = "",
    val episodeLabel: String = "",
    val projectId: String = "",
    val projectLabel: String = ""
)

/**
 * 实际花费账本的纯函数分析器：解析 JSONL、聚合、导出 CSV。
 *
 * 保持无副作用，便于单元测试与 UI 复用。
 */
object ActualCostLedgerAnalyzer {

    const val UNKNOWN_PROJECT_KEY = "__unknown_project__"
    const val UNKNOWN_EPISODE_KEY = "__unknown_episode__"

    private val lenientJson = Json {
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
    }

    /** 解析 JSONL 文本；空行与损坏行安全跳过。 */
    fun parseLines(lines: Iterable<String>): List<ActualCostLedgerEntry> {
        val entries = mutableListOf<ActualCostLedgerEntry>()
        for (raw in lines) {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) continue
            val parsed = try {
                lenientJson.decodeFromString(ActualCostLedgerEntry.serializer(), trimmed)
            } catch (_: Exception) {
                null
            }
            if (parsed != null) entries += parsed
        }
        return entries
    }

    fun summarize(
        entries: List<ActualCostLedgerEntry>,
        shotContext: Map<String, LedgerShotContext> = emptyMap(),
        recentLimit: Int = 20
    ): ActualCostLedgerSummary {
        if (entries.isEmpty()) return ActualCostLedgerSummary.EMPTY

        val projectAgg = linkedMapOf<String, MutableAgg>()
        val episodeAgg = linkedMapOf<String, MutableAgg>()
        val providerAgg = linkedMapOf<String, MutableAgg>()

        var succeeded = 0
        var rejected = 0
        var totalAmount = 0.0
        var totalDuration = 0
        var firstTs = Long.MAX_VALUE
        var lastTs = Long.MIN_VALUE

        for (entry in entries) {
            val isSucceeded = entry.outcome.equals("SUCCEEDED", ignoreCase = true)
            if (isSucceeded) succeeded++ else rejected++
            val amount = if (entry.amountCny.isFinite() && entry.amountCny > 0.0) entry.amountCny else 0.0
            val duration = entry.durationSeconds.coerceAtLeast(0)
            totalAmount += amount
            totalDuration += duration
            if (entry.timestamp > 0L) {
                if (entry.timestamp < firstTs) firstTs = entry.timestamp
                if (entry.timestamp > lastTs) lastTs = entry.timestamp
            }

            val ctx = shotContext[entry.shotId]
            val projectKey = ctx?.projectId?.takeIf { it.isNotBlank() } ?: UNKNOWN_PROJECT_KEY
            val projectLabel = ctx?.projectLabel?.takeIf { it.isNotBlank() } ?: "已删除/未知项目"
            val episodeKey = ctx?.episodeId?.takeIf { it.isNotBlank() } ?: UNKNOWN_EPISODE_KEY
            val episodeLabel = ctx?.episodeLabel?.takeIf { it.isNotBlank() } ?: "已删除/未知章节"
            val providerKey = entry.providerId.ifBlank { entry.providerName.ifBlank { "unknown" } }
            val providerLabel = entry.providerName.ifBlank { entry.providerId.ifBlank { "未知引擎" } }

            projectAgg.getOrPut(projectKey) { MutableAgg(projectLabel) }
                .add(isSucceeded, amount, duration)
            episodeAgg.getOrPut(episodeKey) { MutableAgg(episodeLabel) }
                .add(isSucceeded, amount, duration)
            providerAgg.getOrPut(providerKey) { MutableAgg(providerLabel) }
                .add(isSucceeded, amount, duration)
        }

        return ActualCostLedgerSummary(
            entryCount = entries.size,
            succeededCount = succeeded,
            rejectedCount = rejected,
            totalAmountCny = totalAmount,
            totalDurationSeconds = totalDuration,
            firstTimestamp = if (firstTs == Long.MAX_VALUE) 0L else firstTs,
            lastTimestamp = if (lastTs == Long.MIN_VALUE) 0L else lastTs,
            byProject = projectAgg.toSummaries(),
            byEpisode = episodeAgg.toSummaries(),
            byProvider = providerAgg.toSummaries(),
            recentEntries = entries.sortedByDescending { it.timestamp }.take(recentLimit.coerceAtLeast(0))
        )
    }

    /** 导出 CSV（含 UTF-8 BOM 友好的纯文本，字段按 RFC4180 转义）。 */
    fun toCsv(
        entries: List<ActualCostLedgerEntry>,
        shotContext: Map<String, LedgerShotContext> = emptyMap()
    ): String {
        val sb = StringBuilder()
        sb.append(
            listOf(
                "timestamp",
                "time_iso",
                "project",
                "episode",
                "shot_id",
                "provider",
                "model",
                "action",
                "outcome",
                "attempt",
                "http_code",
                "duration_seconds",
                "amount_cny",
                "cost_basis",
                "task_id",
                "error_message"
            ).joinToString(",")
        )
        sb.append('\n')

        val iso = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
        for (entry in entries.sortedBy { it.timestamp }) {
            val ctx = shotContext[entry.shotId]
            val row = listOf(
                entry.timestamp.toString(),
                if (entry.timestamp > 0L) iso.format(java.util.Date(entry.timestamp)) else "",
                ctx?.projectLabel.orEmpty(),
                ctx?.episodeLabel.orEmpty(),
                entry.shotId,
                entry.providerName.ifBlank { entry.providerId },
                entry.modelName,
                entry.action,
                entry.outcome,
                entry.attempt.toString(),
                entry.httpCode.toString(),
                entry.durationSeconds.toString(),
                String.format(Locale.US, "%.4f", if (entry.amountCny.isFinite()) entry.amountCny else 0.0),
                entry.costBasis,
                entry.taskId,
                entry.errorMessage
            )
            sb.append(row.joinToString(",") { escapeCsv(it) })
            sb.append('\n')
        }
        return sb.toString()
    }

    private fun escapeCsv(raw: String): String {
        val needsQuote = raw.any { it == ',' || it == '"' || it == '\n' || it == '\r' }
        val sanitized = raw.replace("\"", "\"\"")
        return if (needsQuote) "\"$sanitized\"" else sanitized
    }

    private class MutableAgg(val label: String) {
        var entryCount = 0
        var succeededCount = 0
        var rejectedCount = 0
        var amountCny = 0.0
        var durationSeconds = 0

        fun add(succeeded: Boolean, amount: Double, duration: Int) {
            entryCount++
            if (succeeded) succeededCount++ else rejectedCount++
            amountCny += amount
            durationSeconds += duration
        }

        fun toSummary(key: String) = LedgerGroupSummary(
            key = key,
            label = label,
            entryCount = entryCount,
            succeededCount = succeededCount,
            rejectedCount = rejectedCount,
            amountCny = amountCny,
            durationSeconds = durationSeconds
        )
    }

    private fun Map<String, MutableAgg>.toSummaries(): List<LedgerGroupSummary> =
        entries
            .map { (key, agg) -> agg.toSummary(key) }
            .sortedWith(compareByDescending<LedgerGroupSummary> { it.amountCny }.thenByDescending { it.entryCount })
}
