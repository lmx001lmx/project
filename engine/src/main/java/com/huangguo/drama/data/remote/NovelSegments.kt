package com.huangguo.drama.data.remote

/** Keep offsets in the original string. Nested speech belongs to the outer speaker. */
internal object NovelSegments {
    private val pairs = mapOf('“' to '”', '「' to '」', '『' to '』', '‘' to '’', '"' to '"')
    private const val stops = "。！？；.!?;…"

    fun quotes(text: String): List<IntRange> = buildList {
        val stack = ArrayDeque<Char>()
        var start = 0
        text.forEachIndexed { i, c ->
            if (stack.lastOrNull() == c) {
                stack.removeLast()
                if (stack.isEmpty()) add(start..i)
            } else pairs[c]?.let { close ->
                if (stack.isEmpty()) start = i
                stack.addLast(close)
            }
        }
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
        for (paragraph in units(if (keepWhitespace) text else text.trim(), paragraphsOnly = true)) {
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

    fun shotTargets(chunks: List<String>, total: Int): List<Int> {
        require(total >= chunks.size) { "正文需分 ${chunks.size} 段，请将分镜目标提高到至少 ${chunks.size} 镜，或先拆成多章" }
        val length = chunks.sumOf { it.length.toLong() }
        var consumed = 0L
        var assigned = 0
        return chunks.map { chunk ->
            consumed += chunk.length
            val cumulative = ((total - chunks.size) * consumed / length).toInt()
            val target = 1 + cumulative - assigned
            assigned = cumulative
            target
        }
    }
}
