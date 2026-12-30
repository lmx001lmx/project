package com.huangguo.drama.data.remote

import com.huangguo.drama.domain.NovelQuotes
import kotlin.math.abs

internal enum class ChunkPacingTier {
    TRANSITION,
    STANDARD,
    HIGH_TENSION
}

/** Keep offsets in the original string. Nested speech belongs to the outer speaker. */
internal object NovelSegments {
    private const val stops = "。！？；.!?;…"

    private val TENSION_CUES_REGEX = Regex(
        "吻|唇|贴近|喘|呼吸|心跳|锁骨|纤腰|搂住|指尖|拥抱|怀里|壁咚|低语|耳畔|耳边|" +
            "潮红|绯红|颤抖|微湿|失神|压在|俯身|跨坐|床单|衣领|解扣|拉扯|对峙|泪|" +
            "崩溃|窒息|暧昧|滚烫|炽热|轻咬|抱紧|脸红|发烫|低喘|喉结|抵在|退无可退|四目相对"
    )

    private val TRANSITION_CUES_REGEX = Regex(
        "次日|第二天|翌日|几天后|一周后|回到家|上班|通勤|吃过饭|收拾|整理|" +
            "路上|坐车|地铁|办公室|会议|日常|平静|照常|一如往常|转眼|时间过得|清晨|午后"
    )

    private val SCENE_TRANSITION_START_REGEX = Regex(
        "^\\s*(?:次日|第二天|翌日|当晚|夜幕|傍晚|清晨|午后|几天后|一周后|半小时后|片刻后|" +
            "回到|来到|推开门|走出|离开|转身|另一边|与此同时|不知过了多久|窗外)"
    )

    private val SCENE_DIVIDER_REGEX = Regex("^[\\s\\-*=·•~—]{3,}$")

    private val CLIFFHANGER_END_REGEX = Regex(
        "(?:……|…|[！？!?]|突然|就在这时|门开了|停住了|僵住|愣住|一滞|呼吸一顿|没说完|话音未落)[”」』\"\\s]*$"
    )

    private val EMOTION_PUNCT_REGEX = Regex("[！？!?…]+")

    fun quotes(text: String): List<IntRange> = NovelQuotes.scan(text).ranges

    private val NEGATED_TENSION_REGEX = Regex(
        """(?:并不|毫不|毫无|没有|未曾|并非|不是|算不上|谈不上|不再|毫无半点)\s*.{0,3}(?:吻|唇|贴近|喘|呼吸|心跳|拥抱|暧昧|脸红|潮红|绯红|发烫|低喘|紧张|拉扯|对峙|泪|崩溃|窒息)"""
    )

    /**
     * 评估段落的条漫节奏权重（含否定语境过滤）：
     * - 过滤“并不暧昧 / 毫无喘息 / 没有亲密”等否定句避免误判高张力；
     * - 暧昧/亲密/情绪高潮段加权（最高 2.0x），分配更多慢镜头微动作分镜；
     * - 纯过渡/日常铺垫段降权（最低 0.60x），压缩成少数快切格。
     */
    fun pacingWeight(chunk: String): Double {
        if (chunk.isBlank()) return 1.0
        val sanitized = NEGATED_TENSION_REGEX.replace(chunk, "")
        val tensionHits = TENSION_CUES_REGEX.findAll(sanitized).count()
        val transitionHits = TRANSITION_CUES_REGEX.findAll(sanitized).count()
        val quoteCount = quotes(chunk).size
        val emotionPunctHits = EMOTION_PUNCT_REGEX.findAll(chunk).count()

        if (tensionHits >= 2 || (tensionHits >= 1 && (quoteCount >= 2 || emotionPunctHits >= 2))) {
            val tensionBoost = (tensionHits * 0.18).coerceAtMost(0.65)
            val dialogueBoost = if (quoteCount >= 3) 0.18 else if (quoteCount >= 1) 0.08 else 0.0
            val punctBoost = if (emotionPunctHits >= 3) 0.15 else if (emotionPunctHits >= 1) 0.05 else 0.0
            return (1.12 + tensionBoost + dialogueBoost + punctBoost).coerceIn(1.18, 2.0)
        }
        if (tensionHits == 0 && quoteCount <= 1 && transitionHits >= 1) {
            val compression = (transitionHits * 0.13).coerceAtMost(0.38)
            return (0.94 - compression).coerceIn(0.60, 0.85)
        }
        return 1.0
    }

    fun classifyPacing(chunk: String): ChunkPacingTier {
        val weight = pacingWeight(chunk)
        return when {
            weight >= 1.25 -> ChunkPacingTier.HIGH_TENSION
            weight <= 0.85 -> ChunkPacingTier.TRANSITION
            else -> ChunkPacingTier.STANDARD
        }
    }

    private fun isHighTensionParagraph(paragraph: String): Boolean {
        if (paragraph.isBlank()) return false
        val sanitized = NEGATED_TENSION_REGEX.replace(paragraph, "")
        return TENSION_CUES_REGEX.containsMatchIn(sanitized) ||
            EMOTION_PUNCT_REGEX.findAll(sanitized).count() >= 2
    }

    private fun isShortDialogueParagraph(paragraph: String): Boolean {
        val trimmed = paragraph.trim()
        if (trimmed.isEmpty() || trimmed.length > 90) return false
        return quotes(trimmed).isNotEmpty()
    }

    // Delimiters and inter-paragraph whitespace stay with their source slice.
    fun units(text: String, paragraphsOnly: Boolean = false): List<String> = buildList {
        val ranges = quotes(text).associateBy { it.first }
        var start = 0
        var i = 0
        while (i < text.length) {
            val quote = ranges[i]
            val c = text[i]
            i = (quote?.last ?: i) + 1
            val sentenceEnd = c in stops || (quote != null && text[quote.last - 1] in stops)
            if (c != '\n' && c != '\r' && (paragraphsOnly || !sentenceEnd)) continue
            while (i < text.length && (text[i].isWhitespace() || text[i] in stops)) i++
            if (text.substring(start, i).any { !it.isWhitespace() && it !in stops }) {
                add(text.substring(start, i))
                start = i
            }
        }
        if (start < text.length) add(text.substring(start))
    }

    /** Fall back to finer boundaries only when the requested chapter count needs them. */
    fun slices(text: String, count: Int): List<String> {
        if (count <= 1) return listOf(text)
        val paragraphs = units(text, paragraphsOnly = true)
        if (paragraphs.size >= count) return paragraphs
        val sentences = units(text)
        if (sentences.size >= count) return sentences
        val parts = sentences.toMutableList()
        while (parts.size < count) {
            val candidate = parts.indices.sortedByDescending { parts[it].length }.firstOrNull { index ->
                val part = parts[index]
                part.length > 1 && quotes(part).isEmpty() && part.count { it.isLetterOrDigit() } >= 2
            } ?: break
            val part = parts[candidate]
            val left = part.indexOfFirst { it.isLetterOrDigit() } + 1
            val right = part.indexOfLast { it.isLetterOrDigit() }
            val cut = (part.length / 2).coerceIn(left, right)
            val end = if (part[cut].isLowSurrogate()) cut + 1 else cut
            parts[candidate] = part.substring(0, end)
            parts.add(candidate + 1, part.substring(end))
        }
        return parts
    }

    fun chunks(text: String, limit: Int, keepWhitespace: Boolean = false): List<String> = buildList {
        val current = StringBuilder()
        fun flush() {
            if (current.isNotBlank()) add(if (keepWhitespace) current.toString() else current.toString().trim())
            else if (keepWhitespace && current.isNotEmpty()) return
            current.clear()
        }
        val softSceneFlushThreshold = (limit * 7) / 10
        for (paragraph in units(if (keepWhitespace) text else text.trim(), paragraphsOnly = true)) {
            val trimmedPara = paragraph.trim()
            if (current.length >= softSceneFlushThreshold &&
                (SCENE_DIVIDER_REGEX.matches(trimmedPara) || SCENE_TRANSITION_START_REGEX.containsMatchIn(trimmedPara))
            ) {
                flush()
            }
            val parts = if (paragraph.trimEnd().length <= limit) listOf(paragraph) else units(paragraph)
            for (part in parts) {
                if (current.length + part.trimEnd().length > limit) flush()
                var offset = 0
                // Never cut a quoted utterance in two to satisfy the soft chunk size.
                if (part.length > limit && quotes(part).isEmpty()) {
                    val lastContent = part.indexOfLast { !it.isWhitespace() && it !in stops }
                    while (part.length - offset > limit) {
                        var end = offset + limit
                        if (part[end].isLowSurrogate()) end--
                        if (end > lastContent) break
                        current.append(part, offset, end)
                        flush()
                        offset = end
                    }
                }
                current.append(part, offset, part.length)
            }
        }
        flush()
    }

    fun shotTargets(
        chunks: List<String>,
        total: Int,
        weightByTension: Boolean = true
    ): List<Int> {
        require(total >= chunks.size) { "正文需分 ${chunks.size} 段，请将分镜目标提高到至少 ${chunks.size} 镜，或先拆成多章" }
        val weights = chunks.map { chunk ->
            // Use sublinear sqrt(length) so short high-tension intimacy beats aren't drowned out by verbose exposition paragraphs.
            val baseLen = kotlin.math.sqrt(chunk.length.coerceAtLeast(1).toDouble())
            if (weightByTension) baseLen * pacingWeight(chunk) else chunk.length.coerceAtLeast(1).toDouble()
        }
        val totalWeight = weights.sum().coerceAtLeast(1.0)
        val extraPool = total - chunks.size
        var consumed = 0.0
        var assigned = 0
        return weights.mapIndexed { idx, w ->
            consumed += w
            val cumulative = if (idx == weights.lastIndex) {
                extraPool
            } else {
                ((extraPool * consumed) / totalWeight).toInt().coerceIn(assigned, extraPool)
            }
            val target = 1 + cumulative - assigned
            assigned = cumulative
            target
        }
    }

    /**
     * 寻找更符合条漫节奏的拆章切点：
     * 优先落在空行/场景分割线、时空跳转处或卡点留白句之后；
     * 尽量避免在亲密互动戏或连续双人对白正中间腰斩。
     */
    fun findSmartEpisodeSplitCut(rawText: String): Int {
        val mid = rawText.length / 2
        val first = rawText.indexOfFirst { !it.isWhitespace() }
        val last = rawText.indexOfLast { !it.isWhitespace() }
        if (first < 0 || first >= last) return rawText.length

        val breakMatches = Regex("""[\r\n]+""").findAll(rawText)
            .map { it.range.first to (it.range.last + 1) }
            .filter { (_, end) -> end > first && end <= last }
            .toList()

        if (breakMatches.isNotEmpty()) {
            val windowMin = (rawText.length * 0.28).toInt().coerceAtLeast(first + 1)
            val windowMax = (rawText.length * 0.72).toInt().coerceAtMost(last)
            val windowCandidates = breakMatches.filter { (_, end) -> end in windowMin..windowMax }
            val candidates = windowCandidates.ifEmpty { breakMatches }

            val best = candidates.maxByOrNull { (sepStart, cut) ->
                val separator = rawText.substring(sepStart, cut)
                val prevStart = rawText.lastIndexOf('\n', (sepStart - 1).coerceAtLeast(0))
                    .let { if (it < 0) 0 else it + 1 }
                val prevPara = rawText.substring(prevStart, sepStart).trim()
                val nextEnd = rawText.indexOf('\n', cut).let { if (it < 0) rawText.length else it }
                val nextPara = rawText.substring(cut, nextEnd).trim()

                var score = 0.0
                if (separator.count { it == '\n' } >= 2 || SCENE_DIVIDER_REGEX.matches(prevPara) || SCENE_DIVIDER_REGEX.matches(nextPara)) {
                    score += 5.0
                }
                if (SCENE_TRANSITION_START_REGEX.containsMatchIn(nextPara)) {
                    score += 4.0
                }
                if (CLIFFHANGER_END_REGEX.containsMatchIn(prevPara)) {
                    score += 2.8
                }
                val prevTense = isHighTensionParagraph(prevPara)
                val nextTense = isHighTensionParagraph(nextPara)
                if (prevTense && nextTense) {
                    // 避免在亲密/高潮戏正中腰斩
                    score -= 6.0
                }
                if (isShortDialogueParagraph(prevPara) && isShortDialogueParagraph(nextPara)) {
                    // 避免在双人连续短对白交锋中腰斩
                    score -= 4.5
                }
                // 保持上下话篇幅大致均衡
                score -= (abs(cut - mid).toDouble() / rawText.length.coerceAtLeast(1)) * 4.0
                score
            }
            if (best != null) {
                var cut = best.second
                if (cut > 0 && cut < rawText.length && rawText[cut - 1].isHighSurrogate()) cut++
                return cut
            }
        }

        val sentenceCut = Regex("""[。！？!?；;][”」』"]?""").findAll(rawText)
            .map { it.range.last + 1 }
            .filter { it > first && it <= last }
            .minByOrNull { abs(it - mid) }
        var cut = sentenceCut ?: mid.coerceIn(first + 1, last)
        if (cut > 0 && cut < rawText.length && rawText[cut - 1].isHighSurrogate()) cut++
        return cut
    }

    /**
     * 从半章结尾提取完整句子的章末卡点余韵，避免 takeLast(60) 截断半句话。
     */
    fun extractCliffhangerHook(text: String, maxChars: Int = 60): String {
        val lastParagraph = text.trim()
            .split(Regex("""[\r\n]+"""))
            .map { it.trim() }
            .lastOrNull { it.isNotEmpty() && !SCENE_DIVIDER_REGEX.matches(it) }
            .orEmpty()
        if (lastParagraph.isEmpty()) return ""
        if (lastParagraph.length <= maxChars) return lastParagraph

        val sentences = units(lastParagraph).map { it.trim() }.filter { it.isNotEmpty() }
        if (sentences.isNotEmpty()) {
            val tail = StringBuilder()
            for (sentence in sentences.asReversed()) {
                if (tail.isEmpty()) {
                    tail.append(sentence)
                } else if (sentence.length + tail.length <= maxChars) {
                    tail.insert(0, sentence)
                } else {
                    break
                }
            }
            val result = tail.toString().trim()
            if (result.length <= maxChars) return result
            val clauseStart = result.length - maxChars
            val commaIdx = result.indexOfAny(charArrayOf('，', ',', '、', '；', ';', '—'), clauseStart)
            return if (commaIdx in clauseStart until result.length - 4) {
                result.substring(commaIdx + 1).trim()
            } else {
                result.takeLast(maxChars).trim()
            }
        }
        return lastParagraph.takeLast(maxChars).trim()
    }
}
