package com.huangguo.drama.data.remote

import com.huangguo.drama.domain.model.StoryboardShot

/** Only narrative memory belongs in the next chapter, never the previous prompt's control blocks. */
object NovelHandoff {
    private const val LIMIT = 1600
    private val important = Regex(
        "伏笔|未解|悬念|约定|身世|秘密|线索|关系|设定|尚未|待查|下落不明|" +
            "着装|衣物|褪|脱|裸|穿回|吻|床|亲密|称呼|敬语|伤|疤|血|断|碎|契约|承诺"
    )
    private val boundary = Regex("(?<=[。！？；!?;])|[\\r\\n]+")

    fun memory(vararg summaries: String, limit: Int = LIMIT): String {
        val maxChars = limit.coerceAtLeast(256)
        val entries = linkedSetOf<String>()
        summaries.forEach { summary ->
            summary.splitToSequence(boundary).map(String::trim).filter(String::isNotBlank).forEach { text ->
                entries.remove(text)
                entries.add(text)
            }
        }
        if (entries.isEmpty()) return ""
        if (entries.sumOf { it.length + 1 } <= maxChars + 1) return entries.joinToString("\n")
        // Only abbreviate a long individual fact under actual pressure on the memory window.
        val halfLimit = maxChars / 2
        val trimLen = ((halfLimit - 20) / 2).coerceAtLeast(64)
        val facts = entries.map { text ->
            if (text.length <= halfLimit) text else {
                val head = text.take(trimLen).dropLastWhile(Char::isHighSurrogate)
                val tail = text.takeLast(trimLen).dropWhile(Char::isLowSurrogate)
                "$head…$tail"
            }
        }.distinct()
        val keep = mutableSetOf<Int>()
        var available = maxChars + 1
        fun reserve(index: Int) {
            val cost = facts[index].length + 1
            if (cost <= available && keep.add(index)) available -= cost
        }
        reserve(facts.lastIndex)
        // Keep the opening premise, a share of unresolved/stateful facts, and the most recent events.
        reserve(0)
        val recentFloor = (maxChars / 3).coerceAtLeast(128)
        for (i in facts.indices) {
            if (available < recentFloor) break
            if (important.containsMatchIn(facts[i])) reserve(i)
        }
        for (i in facts.indices.reversed()) reserve(i)
        return keep.sorted().joinToString("\n") { facts[it] }
    }

    private fun String.core() = filter(Char::isLetterOrDigit)
    private fun StoryboardShot.evidence(): List<String> = buildList {
        add(narration.core())
        for (line in dialogue.lineSequence()) {
            val colon = line.indexOfAny(charArrayOf('：', ':'))
            val body = if (colon in 1..12 && line.take(colon).all { it.isLetterOrDigit() || it.isWhitespace() })
                line.drop(colon + 1) else line
            add(body.core())
        }
    }.filter(String::isNotEmpty).distinct()

    fun remainingTail(text: String, shots: List<StoryboardShot>): String {
        val offsets = text.indices.filter { text[it].isLetterOrDigit() }
        val source = text.core()
        var cursor = 0
        var lastMatched = -1
        for ((index, shot) in shots.withIndex()) {
            // Narration can occur before or after the speaker. Match both in source order,
            // preferring full evidence over a short suffix shared by unrelated sentences.
            val evidence = shot.evidence()
            val matches = evidence.mapNotNull { token ->
                val start = source.indexOf(token, cursor)
                if (start < 0 || token.length < 2) null else start until (start + token.length)
            }.sortedBy { it.first }
            if (matches.isEmpty()) continue
            val first = matches.first()
            if (first.first - cursor > 180) continue
            var end = first.last + 1
            for (match in matches.drop(1)) {
                if (match.first - end <= 80) end = maxOf(end, match.last + 1)
            }
            if (index == shots.lastIndex) {
                require(evidence.filter { it.length >= 3 }.all { source.indexOf(it, cursor) in cursor until end }) {
                    "末镜对白或旁白无法与原文核对，已停止截断续补"
                }
            }
            cursor = end
            lastMatched = index
        }
        require(lastMatched == shots.lastIndex && cursor in 1 until offsets.size) {
            "输出被截断，无法可靠定位未完成正文，请缩短章节后重试"
        }
        val cut = offsets[cursor - 1] + 1
        require(NovelSegments.quotes(text).none { cut in it && text.substring(cut, it.last).any(Char::isLetterOrDigit) }) {
            "截断处位于未完成的对白中，请缩短章节后重试"
        }
        return text.substring(cut).trimStart { it.isWhitespace() || it in "。，、！？；,.!?;”」』" }
    }

    fun tailTarget(target: Int, produced: Int, remaining: Int, full: Int): Int {
        val proportional = (target.toLong() * remaining + full - 1) / full
        return maxOf(1, target - produced, proportional.toInt(), (remaining + 179) / 180).coerceAtMost(120)
    }

    fun checkContinuation(before: List<StoryboardShot>, after: List<StoryboardShot>, tail: String) {
        val remaining = tail.core()
        val prior = before.flatMap { it.evidence() }.toSet()
        val priorVisuals = before.map { it.visualPrompt.core() }.toSet()
        var advanced = false
        for (shot in after) {
            val evidence = shot.evidence()
            val repeated = evidence.any { it.length >= 2 && it in prior && it !in remaining }
            if (evidence.any { it.length >= minOf(2, remaining.length) && it in remaining }) advanced = true
            if (evidence.isEmpty()) {
                val visual = shot.visualPrompt.core()
                val span = minOf(4, remaining.length)
                if (span > 0 && remaining.windowedSequence(span).any { it in visual }) advanced = true
            }
            val repeatedVisual = evidence.isEmpty() && shot.visualPrompt.core() in priorVisuals
            require(!repeated && !repeatedVisual) { "截断续补重复了前文，已停止合并，请缩短章节后重试" }
        }
        require(advanced) { "截断续补无法与剩余原文核对，已停止合并，请缩短章节后重试" }
        val identical = after.map { it.evidence() } == before.map { it.evidence() }
        require(!identical || remaining in after.flatMap { it.evidence() }.joinToString("")) {
            "截断续补未确认剩余正文已覆盖，请缩短章节后重试"
        }
    }
}
