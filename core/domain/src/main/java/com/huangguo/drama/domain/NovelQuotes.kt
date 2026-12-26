package com.huangguo.drama.domain

/** Outer, closed speech spans in the unmodified UTF-16 source, including both delimiters. */
object NovelQuotes {
    private val pairs = mapOf('“' to '”', '「' to '」', '『' to '』', '‘' to '’', '"' to '"')

    data class Scan(val ranges: List<IntRange>, val unclosedStart: Int?)

    fun scan(text: String): Scan {
        val ranges = mutableListOf<IntRange>()
        val stack = ArrayDeque<Char>()
        var start = 0
        var paragraphStart = true
        text.forEachIndexed { i, c ->
            // A speaker may reopen the same quote at each paragraph and close only the last.
            val continuation = paragraphStart && stack.size == 1 && text[start] == c &&
                (c != '"' || text.getOrNull(i + 1)?.isLetterOrDigit() == true)
            if (!continuation) {
                if (stack.lastOrNull() == c) {
                    stack.removeLast()
                    if (stack.isEmpty()) ranges.add(start..i)
                } else pairs[c]?.let { close ->
                    if (stack.isEmpty()) start = i
                    stack.addLast(close)
                }
            }
            if (c == '\n' || c == '\r') paragraphStart = true
            else if (!c.isWhitespace()) paragraphStart = false
        }
        return Scan(ranges, start.takeIf { stack.isNotEmpty() })
    }

    fun withoutDialogue(text: String, separator: String): String = buildString {
        var cursor = 0
        for (quote in scan(text).ranges) {
            append(text, cursor, quote.first)
            append(separator)
            cursor = quote.last + 1
        }
        append(text, cursor, text.length)
    }
}
