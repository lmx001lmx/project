package com.huangguo.drama.data.remote

import com.huangguo.drama.domain.model.StoryboardShot
import kotlinx.serialization.json.JsonPrimitive

/** Batch jobs, imports and agents always use LOCKED. Other modes require a single-chapter choice. */
enum class ChapterScriptMode(val label: String) {
    LOCKED("原著锁定"), FAITHFUL("忠实改编"), CREATIVE("创意改编"), LOCAL("本地无损草稿")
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
        fun segments(text: String): List<NovelSourcePassage> {
            var cursor = 0
            return NovelSegments.units(text).map { part ->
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
internal class NovelSourcePlan(
    private val source: String,
    private val mode: ChapterScriptMode,
    private val chapterNumber: Int,
    private val baseOffset: Int,
    private val needsCreativeText: Boolean
) {
    val startPosition get() = position(0)
    val creative = mode == ChapterScriptMode.CREATIVE
    private fun position(index: Int) = "第${chapterNumber}章第${baseOffset + (passages.getOrNull(index)?.start ?: source.length) + 1}字符"
    private val passages = NovelSourcePassage.segments(source)
    private fun id(index: Int) = "S" + (index + 1).toString().padStart(3, '0')
    val prompt = passages.mapIndexed { i, part -> "[${id(i)}] ${JsonPrimitive(part.text)}" }.joinToString("\n")
    val instructions = when (mode) {
        ChapterScriptMode.CREATIVE -> "允许创意改编。每镜另给出 dialogue 和 narration 字符串，无则留空。"
        ChapterScriptMode.FAITHFUL -> "严禁魔改。必须保留对白，可用 omitNarration:true 省去已画出的旁白。不要输出对白、旁白。"
        else -> "严禁魔改。程序逐字提取对白和旁白，不要输出 dialogue 或 narration。"
    }

    fun bind(response: ChapterResponse): ChapterResponse {
        val episode = response.bundle.episodes.single()
        require(episode.episodeNumber == 0 || episode.episodeNumber == chapterNumber) {
            "请求第${chapterNumber}章，模型返回第${episode.episodeNumber}章，已停止写入"
        }
        var next = 0
        val shots = episode.shots.mapIndexed { index, shot ->
            val first = next
            require(shot.sourceIds.isNotEmpty()) { "第${index + 1}镜缺少原文编号，应从 ${id(next)}（${position(next)}）开始" }
            for (actual in shot.sourceIds) {
                require(next < passages.size && actual == id(next)) {
                    "第${index + 1}镜原文编号重复、跳段、乱序或越界，应为 ${id(next)}（${position(next)}），收到 ${actual.take(16)}"
                }
                next++
            }
            val start = passages[first].start
            val end = passages[next - 1].endExclusive
            val part = NovelSourcePassage(start, end, source.substring(start, end))
            if (mode == ChapterScriptMode.CREATIVE) shot else shot.copy(
                dialogue = part.dialogue,
                narration = if (mode == ChapterScriptMode.FAITHFUL && shot.omitNarration) "" else part.narration
            )
        }
        if (response.truncated) {
            require(next < passages.size) { "模型截断但已引用全部原文，无法确认末镜完整，已停止续补" }
        } else {
            // Silent shots and even silent chunks are valid, but an empty chapter must
            // fail before the last response is persisted as a successful checkpoint.
            require(!needsCreativeText || shots.any { it.dialogue.isNotBlank() || it.narration.isNotBlank() }) {
                "创意改编整章对白和旁白均为空，已停止写入，请核对模型输出"
            }
            require(next == passages.size) { "遗漏原文 ${id(next)} 起的片段（${position(next)}起），已停止写入" }
        }
        return response.copy(bundle = response.bundle.copy(episodes = listOf(episode.copy(shots = shots))))
    }

    fun remainingTail(shots: List<GeneratedShotItem>): String =
        source.substring(passages[shots.sumOf { it.sourceIds.size }].start)
}
