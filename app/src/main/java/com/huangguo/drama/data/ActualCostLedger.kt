package com.huangguo.drama.data

import com.huangguo.drama.domain.model.ActualCostLedgerEntry
import kotlinx.serialization.json.Json
import java.lang.reflect.Method
import java.util.Locale

/**
 * 账本维度聚合（按项目 / 章节 / 引擎）。
 */
internal fun legacyLedgerId(obj: kotlinx.serialization.json.JsonObject): String =
    "legacy_${java.util.UUID.nameUUIDFromBytes(obj.toString().toByteArray(Charsets.UTF_8))}"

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
    val recentEntries: List<ActualCostLedgerEntry>,
    val byStage: Map<String, Double> = emptyMap()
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
            recentEntries = emptyList(),
            byStage = emptyMap()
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
    const val DEFAULT_STAGE = "video"

    private val lenientJson = Json {
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
    }

    private val entryProjectIdGetter: Method? by lazy {
        runCatching { ActualCostLedgerEntry::class.java.getMethod("getProjectId") }.getOrNull()
    }

    private val entryEpisodeIdGetter: Method? by lazy {
        runCatching { ActualCostLedgerEntry::class.java.getMethod("getEpisodeId") }.getOrNull()
    }

    private val entryStageGetter: Method? by lazy {
        runCatching { ActualCostLedgerEntry::class.java.getMethod("getStage") }.getOrNull()
    }

    /** 解析 JSONL 文本；空行与损坏行安全跳过。 */
    fun parseLines(lines: Iterable<String>, strict: Boolean = false): List<ActualCostLedgerEntry> {
        val entries = mutableListOf<ActualCostLedgerEntry>()
        for (raw in lines) {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) continue
            val parsed = try {
                lenientJson.decodeFromString(ActualCostLedgerEntry.serializer(), trimmed)
            } catch (error: Exception) {
                if (strict) throw error
                null
            }
            if (parsed != null) {
                if (strict) require(parsed.amountCny.isFinite() && parsed.amountCny >= 0.0) { "账本金额无效" }
                entries += parsed
            }
        }
        return entries
    }

    /**
     * 解析条目所属阶段（优先读取条目的 `stage` 字段，缺省则按 `action` / `costBasis` 推断）。
     */
    fun resolveStage(entry: ActualCostLedgerEntry): String {
        val explicitStage = readOptionalString(entry, entryStageGetter).lowercase(Locale.ROOT)
        if (explicitStage.isNotEmpty() && explicitStage != DEFAULT_STAGE) {
            return explicitStage
        }
        val signal = "${entry.action} ${entry.costBasis}".uppercase(Locale.ROOT)
        return when {
            signal.contains("LIP_SYNC") || signal.contains("LIPSYNC") -> "lip_sync"
            signal.contains("TTS") || signal.contains("AUDIO") || signal.contains("VOICE") || signal.contains("DUB") -> "tts"
            signal.contains("IMAGE") || signal.contains("KEYFRAME") || signal.contains("PORTRAIT") ||
                signal.contains("SCENE") || signal.contains("TURNAROUND") || signal.contains("COVER") -> "image"
            signal.contains("LLM") || signal.contains("SCRIPT") || signal.contains("STORY") ||
                signal.contains("ADAPT") || signal.contains("BIBLE") || signal.contains("CHAT") -> "llm"
            signal.contains("BGM") || signal.contains("MUSIC") -> "bgm"
            else -> DEFAULT_STAGE
        }
    }

    fun summarize(
        entries: List<ActualCostLedgerEntry>,
        shotContext: Map<String, LedgerShotContext> = emptyMap(),
        recentLimit: Int = 20
    ): ActualCostLedgerSummary {
        if (entries.isEmpty()) return ActualCostLedgerSummary.EMPTY

        val projectLabelById = HashMap<String, String>()
        val episodeLabelById = HashMap<String, String>()
        for (ctx in shotContext.values) {
            if (ctx.projectId.isNotBlank() && ctx.projectLabel.isNotBlank()) {
                projectLabelById.putIfAbsent(ctx.projectId.trim(), ctx.projectLabel.trim())
            }
            if (ctx.episodeId.isNotBlank() && ctx.episodeLabel.isNotBlank()) {
                episodeLabelById.putIfAbsent(ctx.episodeId.trim(), ctx.episodeLabel.trim())
            }
        }

        val projectAgg = linkedMapOf<String, MutableAgg>()
        val episodeAgg = linkedMapOf<String, MutableAgg>()
        val providerAgg = linkedMapOf<String, MutableAgg>()
        val stageAmounts = linkedMapOf<String, Double>()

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
            val entryProjectId = readOptionalString(entry, entryProjectIdGetter)
            val entryEpisodeId = readOptionalString(entry, entryEpisodeIdGetter)

            val projectKey = entryProjectId
                .ifBlank { ctx?.projectId?.trim().orEmpty() }
                .ifBlank { UNKNOWN_PROJECT_KEY }
            val projectLabel = when {
                projectKey == UNKNOWN_PROJECT_KEY -> "已删除/未知项目"
                entryProjectId.isNotEmpty() -> {
                    when {
                        ctx != null && ctx.projectId.trim() == entryProjectId && ctx.projectLabel.isNotBlank() ->
                            ctx.projectLabel.trim()
                        else -> projectLabelById[entryProjectId] ?: entryProjectId
                    }
                }
                ctx != null && ctx.projectLabel.isNotBlank() -> ctx.projectLabel.trim()
                else -> projectKey
            }

            val episodeKey = entryEpisodeId
                .ifBlank { ctx?.episodeId?.trim().orEmpty() }
                .ifBlank { UNKNOWN_EPISODE_KEY }
            val episodeLabel = when {
                episodeKey == UNKNOWN_EPISODE_KEY -> "已删除/未知章节"
                entryEpisodeId.isNotEmpty() -> {
                    when {
                        ctx != null && ctx.episodeId.trim() == entryEpisodeId && ctx.episodeLabel.isNotBlank() ->
                            ctx.episodeLabel.trim()
                        else -> episodeLabelById[entryEpisodeId] ?: entryEpisodeId
                    }
                }
                ctx != null && ctx.episodeLabel.isNotBlank() -> ctx.episodeLabel.trim()
                else -> episodeKey
            }

            val providerKey = entry.providerId.ifBlank { entry.providerName.ifBlank { "unknown" } }
            val providerLabel = entry.providerName.ifBlank { entry.providerId.ifBlank { "未知引擎" } }
            val stageKey = resolveStage(entry)

            projectAgg.getOrPut(projectKey) { MutableAgg(projectLabel) }
                .add(isSucceeded, amount, duration)
            episodeAgg.getOrPut(episodeKey) { MutableAgg(episodeLabel) }
                .add(isSucceeded, amount, duration)
            providerAgg.getOrPut(providerKey) { MutableAgg(providerLabel) }
                .add(isSucceeded, amount, duration)
            stageAmounts[stageKey] = (stageAmounts[stageKey] ?: 0.0) + amount
        }

        val sortedByStage = stageAmounts.entries
            .sortedWith(compareByDescending<Map.Entry<String, Double>> { it.value }.thenBy { it.key })
            .associate { it.key to it.value }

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
            recentEntries = entries.sortedByDescending { it.timestamp }.take(recentLimit.coerceAtLeast(0)),
            byStage = sortedByStage
        )
    }

    /** 导出 CSV（含 UTF-8 BOM 友好的纯文本，字段按 RFC4180 转义）。 */
    fun toCsv(
        entries: List<ActualCostLedgerEntry>,
        shotContext: Map<String, LedgerShotContext> = emptyMap()
    ): String = buildString { writeCsv(this, entries, shotContext) }

    internal fun writeCsv(
        sb: Appendable,
        entries: List<ActualCostLedgerEntry>,
        shotContext: Map<String, LedgerShotContext> = emptyMap()
    ) {
        val projectLabelById = HashMap<String, String>()
        val episodeLabelById = HashMap<String, String>()
        for (ctx in shotContext.values) {
            if (ctx.projectId.isNotBlank() && ctx.projectLabel.isNotBlank()) {
                projectLabelById.putIfAbsent(ctx.projectId.trim(), ctx.projectLabel.trim())
            }
            if (ctx.episodeId.isNotBlank() && ctx.episodeLabel.isNotBlank()) {
                episodeLabelById.putIfAbsent(ctx.episodeId.trim(), ctx.episodeLabel.trim())
            }
        }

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
                "error_message",
                "stage"
            ).joinToString(",")
        )
        sb.append('\n')

        val iso = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
        for (entry in entries.sortedBy { it.timestamp }) {
            val ctx = shotContext[entry.shotId]
            val entryProjectId = readOptionalString(entry, entryProjectIdGetter)
            val entryEpisodeId = readOptionalString(entry, entryEpisodeIdGetter)

            val projectCell = when {
                entryProjectId.isNotEmpty() -> {
                    when {
                        ctx != null && ctx.projectId.trim() == entryProjectId && ctx.projectLabel.isNotBlank() ->
                            ctx.projectLabel.trim()
                        else -> projectLabelById[entryProjectId] ?: entryProjectId
                    }
                }
                else -> ctx?.projectLabel.orEmpty()
            }
            val episodeCell = when {
                entryEpisodeId.isNotEmpty() -> {
                    when {
                        ctx != null && ctx.episodeId.trim() == entryEpisodeId && ctx.episodeLabel.isNotBlank() ->
                            ctx.episodeLabel.trim()
                        else -> episodeLabelById[entryEpisodeId] ?: entryEpisodeId
                    }
                }
                else -> ctx?.episodeLabel.orEmpty()
            }

            val row = listOf(
                entry.timestamp.toString(),
                if (entry.timestamp > 0L) iso.format(java.util.Date(entry.timestamp)) else "",
                projectCell,
                episodeCell,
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
                entry.errorMessage,
                resolveStage(entry)
            )
            sb.append(row.joinToString(",") { escapeCsv(it) })
            sb.append('\n')
        }
    }

    private fun readOptionalString(entry: ActualCostLedgerEntry, getter: Method?): String {
        if (getter == null) return ""
        return runCatching { (getter.invoke(entry) as? String)?.trim().orEmpty() }.getOrDefault("")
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
