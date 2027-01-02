package com.huangguo.drama.data.remote

import com.huangguo.drama.domain.model.StoryboardShot
import kotlinx.serialization.json.JsonPrimitive

/** Batch jobs, imports and agents default to LOCKED. Single-chapter runs can pick TOPTOON_VISUAL, FAITHFUL, CREATIVE or LOCAL. */
enum class ChapterScriptMode(val label: String) {
    LOCKED("原著锁定"),
    FAITHFUL("忠实改编"),
    CREATIVE("创意改编"),
    LOCAL("本地无损草稿"),
    TOPTOON_VISUAL("顶通节奏改编")
}

/** UTF-16 offsets in the saved chapter. Quotes and whitespace are part of the source. */
data class NovelSourcePassage(val start: Int, val endExclusive: Int, val text: String) {
    private val quotes = NovelSegments.quotes(text)
    val dialogue = quotes.joinToString("\n") { text.substring(it) }
    val narration = buildString {
        var offset = 0
        for (range in quotes) {
            append(text, offset, range.first)
            offset = range.last + 1
        }
        append(text, offset, text.length)
    }

    companion object {
        private val ZERO_WIDTH_FORMAT_CODES = setOf(0x200B, 0x200C, 0x200D, 0xFEFF)

        /**
         * 只有空白或零宽格式字符（如 U+200B 空行）的片段不单独分配编号，并入相邻可见片段，
         * 避免模型看不到不可见编号而跳段（例如应为 S092 实际收到 S093）。
         * 合并后各片段仍严格首尾相接拼回完整原文，不影响逐字核对。
         */
        fun segments(text: String): List<NovelSourcePassage> {
            val merged = mutableListOf<String>()
            val leadingFiller = StringBuilder()
            for (part in NovelSegments.units(text)) {
                val invisibleOnly = part.all { it.isWhitespace() || it.code in ZERO_WIDTH_FORMAT_CODES }
                if (invisibleOnly) {
                    if (merged.isEmpty()) leadingFiller.append(part) else merged[merged.lastIndex] += part
                } else {
                    merged.add(leadingFiller.toString() + part)
                    leadingFiller.setLength(0)
                }
            }
            if (leadingFiller.isNotEmpty()) {
                if (merged.isEmpty()) merged.add(leadingFiller.toString()) else merged[merged.lastIndex] += leadingFiller
            }
            var cursor = 0
            return merged.map { part ->
                val start = cursor
                cursor += part.length
                NovelSourcePassage(start, cursor, part)
            }
        }

        /** Suggestions only. Consume each occurrence once, so a repeated sentence can still be missing. */
        fun unmatchedNarration(parts: List<NovelSourcePassage>, shots: List<StoryboardShot>): Set<Int> {
            val narration = shots.joinToString("") { it.narration }
            var cursor = 0
            return buildSet {
                for ((index, part) in parts.withIndex()) {
                    val expected = part.narration.trim()
                    if (expected.isEmpty()) continue
                    val found = narration.indexOf(expected, cursor)
                    if (found < 0) add(index) else cursor = found + expected.length
                }
            }
        }

        /** Zero-based indices of adjacent repeated descriptions. Deliberate holds remain editable. */
        fun repeatedVisuals(shots: List<StoryboardShot>): Set<Int> {
            val whitespace = Regex("""\s+""")
            val descriptions = shots.map { it.visualPrompt.replace(whitespace, "").lowercase() }
            return (1 until shots.size).filterTo(mutableSetOf()) {
                descriptions[it].isNotEmpty() && descriptions[it] == descriptions[it - 1]
            }
        }

        /** Recompute from stored fields on reopen, undo or edit. Never search for the first matching quote. */
        fun verifiedRanges(source: String, shots: List<StoryboardShot>): List<NovelSourcePassage>? {
            var cursor = 0
            val quotes = NovelSegments.quotes(source)
            var quoteIndex = 0
            val ranges = shots.map { shot ->
                val separators = (NovelSegments.quotes(shot.dialogue).size - 1).coerceAtLeast(0)
                val end = cursor + shot.dialogue.length - separators + shot.narration.length
                if (end <= cursor || end > source.length) return null
                if (end < source.length && source[end].isLowSurrogate()) return null
                val first = quoteIndex
                while (quoteIndex < quotes.size && quotes[quoteIndex].first < end) {
                    if (quotes[quoteIndex].last >= end) return null
                    quoteIndex++
                }
                val passage = NovelSourcePassage(cursor, end, source.substring(cursor, end))
                if (passage.quotes.size != quoteIndex - first) return null
                if (passage.dialogue != shot.dialogue || passage.narration != shot.narration) return null
                cursor = end
                passage
            }
            return ranges.takeIf { cursor == source.length }
        }
    }
}

/** IDs are local to one request. The entire sequence must equal a prefix, including on cache hits. */
class NovelSourcePlan(
    private val source: String,
    private val mode: ChapterScriptMode,
    private val chapterNumber: Int,
    private val baseOffset: Int,
    private val needsCreativeText: Boolean,
    private val initialConsecutiveSilentBeats: Int = 0
) {
    val startPosition get() = position(0)
    val creative = mode == ChapterScriptMode.CREATIVE || mode == ChapterScriptMode.TOPTOON_VISUAL
    val allowsSilentBeats = mode == ChapterScriptMode.TOPTOON_VISUAL
    var trailingSilentBeats: Int = initialConsecutiveSilentBeats
        private set
    private fun position(index: Int) = "第${chapterNumber}章第${baseOffset + (passages.getOrNull(index)?.start ?: source.length) + 1}字符"
    private val passages = NovelSourcePassage.segments(source)
    private fun id(index: Int) = "S" + (index + 1).toString().padStart(3, '0')

    /**
     * 模型偶发把上一镜已经消费过的尾部编号重复写到下一镜开头（如下一期待 S043 却给了 ["S042","S043"]）。
     * 只剥离开头一段严格属于已消费前缀 [0, next) 的旧编号，其余部分仍逐字校验顺序；
     * 顶通模式下若整镜都只是旧编号重复，则按静音呼吸格处理并受连续 3 格上限约束。
     */
    private fun canonicalSourceIds(ids: List<String>, shotIndex: Int, next: Int): List<String> {
        var drop = 0
        while (drop < ids.size) {
            val value = ids[drop]
            val idx = value.removePrefix("S").toIntOrNull()?.minus(1) ?: -1
            if (value != (idx.takeIf { it in 0 until next }?.let(::id))) break
            drop++
        }
        val rest = ids.drop(drop)
        require(!(drop > 0 && drop == ids.size && mode != ChapterScriptMode.TOPTOON_VISUAL)) {
            "第${shotIndex + 1}镜原文编号重复、跳段、乱序或越界，应为 ${id(next)}（${position(next)}），收到 ${ids.first().take(16)}"
        }
        return rest
    }
    val prompt = passages.mapIndexed { i, part -> "[${id(i)}] ${JsonPrimitive(part.text)}" }.joinToString("\n")
    val instructions = when (mode) {
        ChapterScriptMode.TOPTOON_VISUAL -> "顶通商业节奏改编：按顺序覆盖全部关键剧情节点（sourceIds 不漏段），相邻镜头之间严禁重复引用同一个编号（上一镜用过的编号不得再出现在下一镜 sourceIds 中）。允许去文学化压缩书面过渡与冗余心理描写，将情绪视觉化进 visualPrompt；鼓励在升温前与反应处留出连续 2～3 格零台词静音呼吸格。每镜 JSON 必须显式包含字符串键 dialogue 和 narration（无文字时填 \"\"，禁止省略键或写 null），对白精炼口语化、旁白仅写必要客观叙述；角色心声写入 innerMonologue 字符串（无则省略 innerMonologue 键，不要混入 narration）。强化话末钩子。只输出纯 JSON 本体，不要输出思考过程或英文规划前言。"
        ChapterScriptMode.CREATIVE -> "允许创意改编。每镜 JSON 必须显式包含字符串键 dialogue 和 narration（无文字时填 \"\"，禁止省略键或写 null）；角色心声写入 innerMonologue（非空才输出该键）。只输出纯 JSON 本体，不要输出思考过程或前言。"
        ChapterScriptMode.FAITHFUL -> "严禁魔改。必须保留对白，可用 omitNarration:true 省去已画出的旁白。程序逐字提取对白与旁白：忽略上文任何关于 bubbles、NARRATION 或 THOUGHT 气泡的措辞，JSON 中不要输出 bubbles、dialogue 或 narration 字段。"
        else -> "严禁魔改。程序逐字提取对白和旁白：忽略上文任何关于 bubbles、NARRATION 或 THOUGHT 气泡的措辞，JSON 中不要输出 bubbles、dialogue 或 narration 字段（dialogue/narration 无需填空字符串，直接不写这两个键）；只写画面与 innerMonologue（可选）等导演字段。"
    }

    fun bind(response: ChapterResponse): ChapterResponse {
        val episode = response.bundle.episodes.single()
        require(episode.episodeNumber == 0 || episode.episodeNumber == chapterNumber) {
            "请求第${chapterNumber}章，模型返回第${episode.episodeNumber}章，已停止写入"
        }
        var next = 0
        var consecutiveSilentBeats = initialConsecutiveSilentBeats
        val shots = episode.shots.mapIndexed { index, shot ->
            val ids = canonicalSourceIds(shot.sourceIds, index, next)
            if (mode == ChapterScriptMode.TOPTOON_VISUAL && ids.isEmpty()) {
                consecutiveSilentBeats++
                require(consecutiveSilentBeats <= 3) {
                    "第${index + 1}镜起连续无原文编号的静音呼吸格超过 3 格上限，请绑定原文 ${id(next.coerceAtMost(passages.lastIndex))}"
                }
                return@mapIndexed shot.copy(sourceIds = emptyList())
            }
            consecutiveSilentBeats = 0
            val first = next
            require(ids.isNotEmpty()) { "第${index + 1}镜缺少原文编号，应从 ${id(next)}（${position(next)}）开始" }
            for (actual in ids) {
                require(next < passages.size && actual == id(next)) {
                    "第${index + 1}镜原文编号重复、跳段、乱序或越界，应为 ${id(next)}（${position(next)}），收到 ${actual.take(16)}"
                }
                next++
            }
            val start = passages[first].start
            val end = passages[next - 1].endExclusive
            val part = NovelSourcePassage(start, end, source.substring(start, end))
            if (creative) shot.copy(sourceIds = ids) else shot.copy(
                sourceIds = ids,
                dialogue = part.dialogue,
                narration = if (mode == ChapterScriptMode.FAITHFUL && shot.omitNarration) "" else part.narration
            )
        }
        trailingSilentBeats = consecutiveSilentBeats
        if (response.truncated) {
            require(next < passages.size) { "模型截断但已引用全部原文，无法确认末镜完整，已停止续补" }
        } else {
            // Silent shots and even silent chunks are valid, but an empty chapter must
            // fail before the last response is persisted as a successful checkpoint.
            require(!needsCreativeText || shots.any { it.dialogue.isNotBlank() || it.narration.isNotBlank() }) {
                "创意改编整章对白和旁白均为空，已停止写入，请核对模型输出"
            }
            // Catch misplaced quoted dialogue even in intermediate chunks when all dialogue fields are empty.
            if (creative && NovelSegments.quotes(source).isNotEmpty() && shots.all { it.dialogue.isBlank() }) {
                val hasQuoteInVisual = shots.any { VISUAL_QUOTED_DIALOGUE_REGEX.containsMatchIn(it.visualPrompt) }
                require(!hasQuoteInVisual) {
                    "原文包含对白但所有分镜 dialogue 均为空，且对白疑似被写入 visualPrompt，已停止写入"
                }
            }
            require(next == passages.size) { "遗漏原文 ${id(next)} 起的片段（${position(next)}起），已停止写入" }
        }
        return response.copy(bundle = response.bundle.copy(episodes = listOf(episode.copy(shots = shots))))
    }

    private companion object {
        val VISUAL_QUOTED_DIALOGUE_REGEX = Regex("""(?:“[^”]{2,}”|「[^」]{2,}」|"[^"]{2,}")""")
    }

    fun remainingTail(shots: List<GeneratedShotItem>): String {
        val consumedCount = shots.sumOf { it.sourceIds.size }
        if (consumedCount >= passages.size) return ""
        return source.substring(passages[consumedCount].start)
    }
}
