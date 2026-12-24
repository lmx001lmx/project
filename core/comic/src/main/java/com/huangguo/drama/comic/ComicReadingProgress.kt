package com.huangguo.drama.comic

fun comicReadingPages(pages: List<ComicPage>, panels: List<ComicPanel>): List<ComicPage> {
    if (pages.isNotEmpty()) return pages.sortedBy { it.pageIndex }
    val ordered = panels.sortedBy { it.panelIndex }
    val grouped = ordered.groupBy { it.pageIndex.coerceAtLeast(0) }
    // Keep legacy grouping and bookmark indices, but avoid empty slots on a two-panel page.
    fun fallbackPage(index: Int, pagePanels: List<ComicPanel>) = ComicPage(
        pageIndex = index,
        layoutTemplate = if (pagePanels.size == 2) ComicPageLayoutTemplate.SPLIT_2 else ComicPageLayoutTemplate.GRID_2X2,
        panelIds = pagePanels.map { it.id }
    )
    return if (grouped.size > 1) {
        grouped.entries.sortedBy { it.key }.map { (index, pagePanels) -> fallbackPage(index, pagePanels) }
    } else ordered.chunked(4).mapIndexed(::fallbackPage)
}

fun ComicChapter.readingPanelIdsByPosition(): Map<Int, List<String>> = when (format) {
    ComicFormat.WEBTOON_STRIP -> panels.sortedBy { it.panelIndex }
        .associate { it.panelIndex to listOf(it.id) }
    ComicFormat.MANGA_PAGE, ComicFormat.ILLUSTRATION_PAGE -> readingPages()
        .associate { it.pageIndex to it.panelIds }
}

fun ComicChapter.withReadingProgressFrom(previous: ComicChapter): ComicChapter {
    val before = previous.readingPanelIdsByPosition()
    val after = readingPanelIdsByPosition()
    // Undo and edits must not restore an old reading position or resurrect resolved notes.
    val panelIds = panels.mapTo(hashSetOf()) { it.id }
    val oldIds = previous.panels.mapTo(hashSetOf()) { it.id }
    fun retained(live: Map<String, String>, snapshot: Map<String, String>) =
        live.filterKeys { it in panelIds } + snapshot.filterKeys { it in panelIds && it !in oldIds }
    val notes = retained(previous.repairNotes, repairNotes)
    val links = previous.shotLinks.filterKeys { it in panelIds }
    val restoredLinks = retained(links, shotLinks.filterValues { it !in links.values })
    if (previous.format == format && before == after) return copy(
        lastReadPageIndex = previous.lastReadPageIndex,
        lastReadPanelOffsetPx = previous.lastReadPanelOffsetPx,
        bookmarkedPageIndices = previous.bookmarkedPageIndices,
        shotLinks = restoredLinks,
        repairNotes = notes
    )
    val positionByPanel = after.flatMap { (position, ids) -> ids.map { it to position } }.toMap()
    fun remap(position: Int) = before[position]?.firstNotNullOfOrNull(positionByPanel::get)
    val lastRead = remap(previous.lastReadPageIndex)
        ?: after.keys.filter { it <= previous.lastReadPageIndex }.maxOrNull()
        ?: after.keys.minOrNull() ?: 0
    return copy(
        lastReadPageIndex = lastRead,
        lastReadPanelOffsetPx = if (previous.format == ComicFormat.WEBTOON_STRIP && format == previous.format &&
            remap(previous.lastReadPageIndex) != null) previous.lastReadPanelOffsetPx else 0,
        shotLinks = restoredLinks,
        repairNotes = notes,
        bookmarkedPageIndices = previous.bookmarkedPageIndices.mapNotNull(::remap).distinct().sorted()
    )
}
