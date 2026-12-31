package com.huangguo.drama.ui.workbench

import com.huangguo.drama.data.local.EpisodeShotProgressRow
import com.huangguo.drama.domain.model.Episode

internal data class ChapterAdaptationTargets(
    val single: Episode?,
    val pendingIds: List<String>,
    val stale: Boolean = false,
    val batchEpisodeIds: Set<String> = emptySet()
)

/** 单章允许确认后重拆。前后台批量只处理点击时范围内有原文、无分镜的章节。 */
internal fun chapterAdaptationTargets(
    episodes: List<Episode>,
    currentId: String,
    checkedIds: Set<String>,
    progress: Map<String, EpisodeShotProgressRow>
): ChapterAdaptationTargets {
    val scoped = if (checkedIds.isEmpty()) episodes else episodes.filter { it.id in checkedIds }
    if (checkedIds.isNotEmpty() && scoped.size != checkedIds.size) {
        return ChapterAdaptationTargets(null, emptyList(), stale = true)
    }
    val single = if (checkedIds.isEmpty()) episodes.firstOrNull { it.id == currentId } else scoped.singleOrNull()
    val pending = scoped.filter { it.id.isNotBlank() && it.sourceNovelText.isNotBlank() && (progress[it.id]?.totalShots ?: 0) == 0 }
        .sortedBy { it.episodeNumber }.map { it.id }
    return ChapterAdaptationTargets(single, pending)
}
