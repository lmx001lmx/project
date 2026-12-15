package com.huangguo.drama.comic

import kotlinx.serialization.Serializable

/** UTF-16 offsets into this episode's stored source, never into a different edition. */
@Serializable
data class ComicSourceRange(val start: Int, val endExclusive: Int, val matchedText: Boolean) {
    fun excerpt(source: String): String = if (start >= 0 && endExclusive in (start + 1)..source.length)
        source.substring(start, endExclusive) else ""
}

internal object ComicSourceMap {
    /** Segmentation joins paragraphs with spaces. Keep offsets into the unmodified original. */
    fun locateParts(source: String, parts: List<String>): List<ComicSourceRange?> {
        var cursor = 0
        return parts.map { part ->
            var p = cursor
            var start = -1
            for (ch in part) {
                if (ch.isWhitespace()) continue
                while (p < source.length && source[p].isWhitespace()) p++
                if (source.getOrNull(p) != ch) return@map null
                if (start < 0) start = p
                p++
            }
            if (start < 0) null else ComicSourceRange(start, p, true).also { cursor = p }
        }
    }

    fun mergeRanges(first: ComicSourceRange?, second: ComicSourceRange?): ComicSourceRange? {
        if (first == null || second == null) return null
        if (first == second) return first
        return ComicSourceRange(minOf(first.start, second.start), maxOf(first.endExclusive, second.endExclusive),
            first.matchedText && second.matchedText && first.endExclusive == second.start)
    }

    // Keep the original dialogue occurrence when there are repeated lines. Never claim that a
    // proportionally assigned part of a chapter is an exact match supplied by the author.
    fun assign(source: String, panels: List<ComicPanel>): List<ComicPanel> {
        if (source.isBlank() || panels.isEmpty()) return panels
        var cursor = 0
        val boundaries = mutableListOf(0)
        var inQuote: Char? = null
        source.forEachIndexed { i, ch ->
            if (ch == inQuote) inQuote = null else if (inQuote == null) {
                inQuote = when (ch) { '“' -> '”'; '「' -> '」'; '『' -> '』'; '"' -> '"'; else -> null }
                if (ch in "。！？!?\n") boundaries.add(i + 1)
            }
        }
        if (boundaries.last() != source.length) boundaries.add(source.length)
        val count = boundaries.lastIndex
        return panels.mapIndexed { index, panel ->
            panel.sourceRange?.takeIf { it.excerpt(source).isNotBlank() }?.let {
                cursor = maxOf(cursor, it.endExclusive)
                return@mapIndexed panel
            }
            val hit = panel.bubbles.asSequence().map { it.text.trim() }.filter { it.length >= 2 }
                .map { source.indexOf(it, cursor) to it.length }.firstOrNull { it.first >= 0 }
            val start: Int
            val end: Int
            if (hit != null) {
                start = boundaries.last { it <= hit.first }
                cursor = hit.first + hit.second
                end = boundaries.first { it >= cursor }
            } else {
                val first = index * count / panels.size
                start = boundaries[first]
                end = boundaries[maxOf(first + 1, (index + 1) * count / panels.size)]
            }
            panel.copy(sourceRange = ComicSourceRange(start, end, hit != null))
        }
    }

    /** Locate edits between unchanged neighbouring passages, allowing insertions before a panel. */
    fun revisedExcerpt(old: String, revised: String, range: ComicSourceRange): String? {
        if (revised.isBlank() || old == revised || range.excerpt(old).isBlank()) return null
        fun unique(anchor: String): Int? {
            val start = revised.indexOf(anchor)
            return start.takeIf { it >= 0 && revised.lastIndexOf(anchor) == it }
        }
        val left = old.substring(maxOf(0, range.start - 48), range.start)
        val right = old.substring(range.endExclusive, minOf(old.length, range.endExclusive + 48))
        val from = if (left.isEmpty()) 0 else (unique(left) ?: return null) + left.length
        val until = if (right.isEmpty()) revised.length else unique(right) ?: return null
        if (until <= from) return null
        return revised.substring(from, until).takeIf { it != range.excerpt(old) && it.isNotBlank() }
    }

    /** One explicit local revision. Keep layout, drawing, history, identities and all other panels. */
    fun revise(chapter: ComicChapter, panelId: String, replacement: String): ComicChapter {
        val panel = chapter.panels.single { it.id == panelId }
        val source = chapter.sourceNovelText
        val range = requireNotNull(panel.sourceRange) { "本格缺少原文定位" }
        val original = range.excerpt(source)
        require(original.isNotBlank() && replacement.isNotBlank() && replacement != original) { "原文没有有效修改" }
        val updatedText = source.replaceRange(range.start, range.endExclusive, replacement)
        val delta = replacement.length - original.length
        val draft = ComicScriptAdapter.buildFallbackComicChapter(chapter.projectId, chapter.id, chapter.title,
            replacement, chapter.format, chapter.artStyle, chapterNumber = chapter.chapterNumber,
            minPanels = 1, maxPanels = 1, readingDirection = chapter.readingDirection).panels.single()
        fun shift(other: ComicSourceRange): ComicSourceRange? = when {
            other.endExclusive <= range.start -> other
            other.start >= range.endExclusive -> other.copy(start = other.start + delta, endExclusive = other.endExclusive + delta)
            else -> null // shared passage changed, so the neighbouring panel needs manual review
        }
        val revised = chapter.copy(sourceNovelText = updatedText,
            processedChars = if (chapter.truncated) (chapter.processedChars + delta).coerceIn(0, updatedText.length) else updatedText.length,
            panels = chapter.panels.map { current ->
                if (current.id != panel.id) current.copy(sourceRange = current.sourceRange?.let(::shift))
                else current.copy(visualPrompt = draft.visualPrompt,
                    bubbles = draft.bubbles.mapIndexed { i, bubble -> bubble.copy(id = "${panel.id}_revision_${i + 1}") },
                    sourceRange = ComicSourceRange(range.start, range.start + replacement.length, true)
                ).invalidateDrawing()
            })
        return revised.copy(fidelityReport = ComicScriptAdapter.evaluateDialogueCoverage(updatedText, revised))
    }
}
