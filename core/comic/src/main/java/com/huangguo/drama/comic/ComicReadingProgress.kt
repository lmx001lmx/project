package com.huangguo.drama.comic

fun comicReadingPages(pages: List<ComicPage>, panels: List<ComicPanel>): List<ComicPage> {
    if (pages.isNotEmpty()) return pages.sortedBy { it.pageIndex }
    val ordered = panels.sortedBy { it.panelIndex }
    val grouped = ordered.groupBy { it.pageIndex.coerceAtLeast(0) }
    return if (grouped.size > 1) {
        grouped.entries.sortedBy { it.key }.map { (index, pagePanels) ->
            ComicPage(pageIndex = index, panelIds = pagePanels.map { it.id })
        }
    } else {
        ordered.chunked(4).mapIndexed { index, pagePanels ->
            ComicPage(pageIndex = index, panelIds = pagePanels.map { it.id })
        }
    }
}

fun ComicChapter.readingPanelIdsByPosition(): Map<Int, List<String>> = when (format) {
    ComicFormat.WEBTOON_STRIP -> panels.sortedBy { it.panelIndex }
        .associate { it.panelIndex to listOf(it.id) }
    ComicFormat.MANGA_PAGE -> comicReadingPages(pages, panels)
        .associate { it.pageIndex to it.panelIds }
}

fun ComicChapter.withReadingProgressFrom(previous: ComicChapter): ComicChapter {
    val before = previous.readingPanelIdsByPosition()
    val after = readingPanelIdsByPosition()
    if (previous.format == format && before == after) return this
    val positionByPanel = after.flatMap { (position, ids) -> ids.map { it to position } }.toMap()
    fun remap(position: Int) = before[position]?.firstNotNullOfOrNull(positionByPanel::get)
    val lastRead = remap(previous.lastReadPageIndex)
        ?: after.keys.filter { it <= previous.lastReadPageIndex }.maxOrNull()
        ?: after.keys.minOrNull() ?: 0
    return copy(
        lastReadPageIndex = lastRead,
        bookmarkedPageIndices = previous.bookmarkedPageIndices.mapNotNull(::remap).distinct().sorted()
    )
}
