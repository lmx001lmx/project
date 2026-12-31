package com.huangguo.drama.data

import com.huangguo.drama.domain.model.ActualCostLedgerEntry
import kotlinx.serialization.json.Json
import java.util.Locale

/**
 * 账本维度聚合（按项目 / 章节 / 引擎）。
 */
fun legacyLedgerId(obj: kotlinx.serialization.json.JsonObject): String =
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
 * 金额按有效正值累计。未成功的记录包括拒绝提交和手动确认未扣费的请求。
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
    val byStage: Map<String, Double> = emptyMap(),
    val byModel: Map<String, Double> = emptyMap()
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
            byStage = emptyMap(),
            byModel = emptyMap()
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

const val BUDGET_CARRY = "budget_carry"

val ActualCostLedgerEntry.isVisibleCostDetail: Boolean
    get() = action != BUDGET_CARRY && !historicalCopy

data class ProjectLedgerTotals(val amountCny: Double = 0.0, val rejectedCount: Int = 0)

/**
 * 实际花费账本的纯函数分析器：解析 JSONL、聚合、导出 CSV。
 *
 * 保持无副作用，便于单元测试与 UI 复用。
 */
object ActualCostLedgerAnalyzer {

    const val UNKNOWN_PROJECT_KEY = "__unknown_project__"
    const val UNKNOWN_EPISODE_KEY = "__unknown_episode__"
    const val UNKNOWN_MODEL_KEY = "unknown"
    const val DEFAULT_STAGE = "image"

    /** 归一化模型键名，用于区分同一 provider（如 OPENAI_COMPAT）下的不同模型。 */
    fun resolveModelKey(entry: ActualCostLedgerEntry): String =
        entry.modelName.trim().ifBlank { UNKNOWN_MODEL_KEY }

    private val lenientJson = Json {
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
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
        val explicitStage = entry.stage.trim().lowercase(Locale.ROOT)
        if (explicitStage.isNotEmpty() && explicitStage != DEFAULT_STAGE) {
            return explicitStage
        }
        when (entry.action.trim().uppercase(Locale.ROOT)) {
            "COMIC_CANDIDATE" -> return "candidate"
            "COMIC_INPAINT" -> return "inpaint"
            "COMIC_REDRAW" -> return "redraw"
            "COMIC_SCRIPT" -> return "script"
            "COMIC_VISION" -> return "vision"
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

    fun projectTotals(
        entries: List<ActualCostLedgerEntry>,
        projectId: String,
        ownsLegacyShot: (String) -> Boolean = { false }
    ): ProjectLedgerTotals {
        val id = projectId.trim()
        if (id.isEmpty()) return ProjectLedgerTotals()
        var amount = 0.0
        var rejected = 0
        for (entry in entries) {
            val owner = entry.projectId.trim()
            if (owner.isEmpty()) {
                if (entry.shotId.isBlank() || !ownsLegacyShot(entry.shotId)) continue
            } else if (owner != id) continue
            if (entry.amountCny.isFinite() && entry.amountCny > 0.0) amount += entry.amountCny
            if (entry.isVisibleCostDetail && !entry.outcome.equals("SUCCEEDED", ignoreCase = true)) rejected++
        }
        return ProjectLedgerTotals(amount, rejected)
    }

    fun summarize(
        entries: List<ActualCostLedgerEntry>,
        shotContext: Map<String, LedgerShotContext> = emptyMap(),
        recentLimit: Int = 20,
        chapters: List<LedgerShotContext> = emptyList()
    ): ActualCostLedgerSummary {
        val payments = entries.filterNot { it.historicalCopy }
        if (payments.isEmpty()) return ActualCostLedgerSummary.EMPTY

        val labels = LedgerLabels(shotContext, chapters)

        val projectAgg = linkedMapOf<String, MutableAgg>()
        val episodeAgg = linkedMapOf<Pair<String, String>, MutableAgg>()
        val providerAgg = linkedMapOf<String, MutableAgg>()
        val stageAmounts = linkedMapOf<String, Double>()
        val modelAmounts = linkedMapOf<String, Double>()

        var succeeded = 0
        var rejected = 0
        var totalAmount = 0.0
        var totalDuration = 0
        var firstTs = Long.MAX_VALUE
        var lastTs = Long.MIN_VALUE

        for (entry in payments) {
            val isSucceeded = entry.outcome.equals("SUCCEEDED", ignoreCase = true)
            if (entry.isVisibleCostDetail) {
                if (isSucceeded) succeeded++ else rejected++
            }
            val amount = if (entry.amountCny.isFinite() && entry.amountCny > 0.0) entry.amountCny else 0.0
            val duration = entry.durationSeconds.coerceAtLeast(0)
            totalAmount += amount
            totalDuration += duration
            if (entry.timestamp > 0L) {
                if (entry.timestamp < firstTs) firstTs = entry.timestamp
                if (entry.timestamp > lastTs) lastTs = entry.timestamp
            }

            val ctx = labels.resolve(entry)
            val projectKey = ctx.projectId.ifBlank { UNKNOWN_PROJECT_KEY }
            val episodeKey = ctx.episodeId.ifBlank { UNKNOWN_EPISODE_KEY }
            val projectLabel = ctx.projectLabel.ifBlank { "已删除/未知项目" }
            val episodeLabel = ctx.episodeLabel.ifBlank { "已删除/未知章节" }

            val providerKey = entry.providerId.ifBlank { entry.providerName.ifBlank { "unknown" } }
            val providerLabel = entry.providerName.ifBlank { entry.providerId.ifBlank { "未知引擎" } }
            val stageKey = resolveStage(entry)
            val modelKey = resolveModelKey(entry)

            val visible = entry.isVisibleCostDetail
            projectAgg.getOrPut(projectKey) { MutableAgg(projectLabel) }
                .add(isSucceeded, amount, duration, countEntry = visible)
            episodeAgg.getOrPut(projectKey to episodeKey) { MutableAgg(episodeLabel) }
                .add(isSucceeded, amount, duration, countEntry = visible)
            providerAgg.getOrPut(providerKey) { MutableAgg(providerLabel) }
                .add(isSucceeded, amount, duration, countEntry = visible)
            stageAmounts[stageKey] = (stageAmounts[stageKey] ?: 0.0) + amount
            modelAmounts[modelKey] = (modelAmounts[modelKey] ?: 0.0) + amount
        }

        val sortedByStage = stageAmounts.entries
            .sortedWith(compareByDescending<Map.Entry<String, Double>> { it.value }.thenBy { it.key })
            .associate { it.key to it.value }
        val sortedByModel = modelAmounts.entries
            .sortedWith(compareByDescending<Map.Entry<String, Double>> { it.value }.thenBy { it.key })
            .associate { it.key to it.value }

        return ActualCostLedgerSummary(
            entryCount = succeeded + rejected,
            succeededCount = succeeded,
            rejectedCount = rejected,
            totalAmountCny = totalAmount,
            totalDurationSeconds = totalDuration,
            firstTimestamp = if (firstTs == Long.MAX_VALUE) 0L else firstTs,
            lastTimestamp = if (lastTs == Long.MIN_VALUE) 0L else lastTs,
            byProject = projectAgg.toSummaries(),
            byEpisode = episodeAgg.map { (key, agg) -> agg.toSummary(key.second) }.sortedByDescending { it.amountCny },
            byProvider = providerAgg.toSummaries(),
            recentEntries = payments.sortedByDescending { it.timestamp }.take(recentLimit.coerceAtLeast(0)),
            byStage = sortedByStage,
            byModel = sortedByModel
        )
    }

    /** 按模型名称聚合实际花费（排除 historicalCopy），可区分共享同一 provider 的不同模型。 */
    fun summarizeByModel(entries: List<ActualCostLedgerEntry>): List<LedgerGroupSummary> {
        val payments = entries.filterNot { it.historicalCopy }
        if (payments.isEmpty()) return emptyList()
        val modelAgg = linkedMapOf<String, MutableAgg>()
        for (entry in payments) {
            val isSucceeded = entry.outcome.equals("SUCCEEDED", ignoreCase = true)
            val amount = if (entry.amountCny.isFinite() && entry.amountCny > 0.0) entry.amountCny else 0.0
            val duration = entry.durationSeconds.coerceAtLeast(0)
            val modelKey = resolveModelKey(entry)
            val modelLabel = entry.modelName.trim().ifBlank { "未知模型" }
            modelAgg.getOrPut(modelKey) { MutableAgg(modelLabel) }
                .add(isSucceeded, amount, duration, countEntry = entry.isVisibleCostDetail)
        }
        return modelAgg.toSummaries()
    }

    /** 按（章节 -> 模型）聚合实际花费（排除 historicalCopy）；可选按 projectId 过滤以避免跨项目重名 episodeId 合并。 */
    fun summarizeByEpisodeAndModel(
        entries: List<ActualCostLedgerEntry>,
        shotContext: Map<String, LedgerShotContext> = emptyMap(),
        chapters: List<LedgerShotContext> = emptyList(),
        projectId: String? = null
    ): Map<String, List<LedgerGroupSummary>> {
        val payments = entries.filterNot { it.historicalCopy }
        if (payments.isEmpty()) return emptyMap()
        val labels = LedgerLabels(shotContext, chapters)
        val projectFilter = projectId?.trim()?.takeIf { it.isNotEmpty() }
        val grouped = linkedMapOf<String, LinkedHashMap<String, MutableAgg>>()
        for (entry in payments) {
            val ctx = labels.resolve(entry)
            if (projectFilter != null && ctx.projectId != projectFilter) continue
            val isSucceeded = entry.outcome.equals("SUCCEEDED", ignoreCase = true)
            val amount = if (entry.amountCny.isFinite() && entry.amountCny > 0.0) entry.amountCny else 0.0
            val duration = entry.durationSeconds.coerceAtLeast(0)
            val episodeKey = ctx.episodeId.ifBlank { UNKNOWN_EPISODE_KEY }
            val modelKey = resolveModelKey(entry)
            val modelLabel = entry.modelName.trim().ifBlank { "未知模型" }
            val bucket = grouped.getOrPut(episodeKey) { linkedMapOf() }
            bucket.getOrPut(modelKey) { MutableAgg(modelLabel) }
                .add(isSucceeded, amount, duration, countEntry = entry.isVisibleCostDetail)
        }
        return grouped.mapValues { (_, modelAgg) -> modelAgg.toSummaries() }
    }

    /** 导出 CSV（含 UTF-8 BOM 友好的纯文本，字段按 RFC4180 转义）。 */
    fun toCsv(
        entries: List<ActualCostLedgerEntry>,
        shotContext: Map<String, LedgerShotContext> = emptyMap(),
        chapters: List<LedgerShotContext> = emptyList()
    ): String = buildString { writeCsv(this, entries, shotContext, chapters) }

    fun writeCsv(
        sb: Appendable,
        entries: List<ActualCostLedgerEntry>,
        shotContext: Map<String, LedgerShotContext> = emptyMap(),
        chapters: List<LedgerShotContext> = emptyList()
    ) {
        val labels = LedgerLabels(shotContext, chapters)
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
                "stage",
                "image_size",
                "input_image_count",
                "submitted_seed",
                "image_endpoint",
                "native_mask"
            ).joinToString(",")
        )
        sb.append('\n')

        val iso = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
        for (entry in entries.sortedBy { it.timestamp }) {
            val ctx = labels.resolve(entry)
            val row = listOf(
                entry.timestamp.toString(),
                if (entry.timestamp > 0L) iso.format(java.util.Date(entry.timestamp)) else "",
                ctx.projectLabel,
                ctx.episodeLabel,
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
                resolveStage(entry),
                entry.imageRequest?.size.orEmpty(),
                entry.imageRequest?.referenceCount?.toString().orEmpty(),
                entry.imageRequest?.submittedSeed?.toString().orEmpty(),
                entry.imageRequest?.endpoint.orEmpty(),
                entry.imageRequest?.nativeMask?.toString().orEmpty()
            )
            sb.append(row.joinToString(",") { escapeCsv(it) })
            sb.append('\n')
        }
    }

    private class LedgerLabels(
        private val shots: Map<String, LedgerShotContext>,
        chapters: List<LedgerShotContext>
    ) {
        private val projects = mutableMapOf<String, String>()
        private val episodes = mutableMapOf<Pair<String, String>, String>()

        init {
            for (ctx in chapters.asSequence() + shots.values.asSequence()) {
                val project = ctx.projectId.trim()
                val episode = ctx.episodeId.trim()
                if (project.isNotEmpty() && ctx.projectLabel.isNotBlank()) {
                    projects.putIfAbsent(project, ctx.projectLabel.trim())
                }
                if (episode.isNotEmpty() && ctx.episodeLabel.isNotBlank()) {
                    episodes.putIfAbsent(project to episode, ctx.episodeLabel.trim())
                }
            }
        }

        fun resolve(entry: ActualCostLedgerEntry): LedgerShotContext {
            val explicit = entry.projectId.trim()
            val shot = shots[entry.shotId]?.takeIf { explicit.isEmpty() || it.projectId.trim() == explicit }
            val project = explicit.ifBlank { shot?.projectId?.trim().orEmpty() }
            val episode = entry.episodeId.trim().ifBlank { shot?.episodeId?.trim().orEmpty() }
            return LedgerShotContext(episode, episodes[project to episode] ?: episode, project, projects[project] ?: project)
        }
    }

    private fun escapeCsv(raw: String): String {
        val neutralized = if (raw.isNotEmpty() && raw[0] in charArrayOf('=', '+', '-', '@', '\t', '\r')) {
            "'$raw"
        } else {
            raw
        }
        val needsQuote = neutralized.any { it == ',' || it == '"' || it == '\n' || it == '\r' }
        val sanitized = neutralized.replace("\"", "\"\"")
        return if (needsQuote) "\"$sanitized\"" else sanitized
    }

    private class MutableAgg(val label: String) {
        var entryCount = 0
        var succeededCount = 0
        var rejectedCount = 0
        var amountCny = 0.0
        var durationSeconds = 0

        fun add(succeeded: Boolean, amount: Double, duration: Int, countEntry: Boolean = true) {
            if (countEntry) {
                entryCount++
                if (succeeded) succeededCount++ else rejectedCount++
            }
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
