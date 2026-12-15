package com.huangguo.drama.comic

/** Legacy split chapters used synthetic numbers such as 101. Use the actual source position. */
val comicReadingOrder: Comparator<ComicChapter> = compareBy<ComicChapter>(
    { it.parentChapterNumber ?: it.chapterNumber },
    { it.subEpisodeIndex ?: 0 },
    { !it.isPrimaryEdition },
    { it.createdAtMs },
    { it.id }
)
