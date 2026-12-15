package com.huangguo.drama.ui.agent

import com.huangguo.drama.comic.ComicChapter
import com.huangguo.drama.comic.ComicFormat
import com.huangguo.drama.comic.ComicMotionConflict
import com.huangguo.drama.comic.ComicPanel
import com.huangguo.drama.comic.needsVisionReview
import java.io.File
import java.util.UUID
import kotlinx.coroutines.Job

internal data class ComicUiTask(val id: UUID, val type: String, val job: Job)
internal data class MotionRequest(
    val chapter: ComicChapter,
    val conflict: ComicMotionConflict?,
    val allowStaleArtwork: Boolean = false
)

internal fun formatComicDocumentDelivery(
    label: String,
    file: File,
    saved: Result<String>
): String {
    val dest = saved.getOrNull()
    return when {
        dest == null -> "${label}已导出到应用内目录 ${file.absolutePath}（系统下载保存失败：${saved.exceptionOrNull()?.message.orEmpty()}）"
        dest.startsWith("content://") -> "${label}已保存到下载目录 Download/HuangguoComic"
        else -> "${label}已保存到 $dest"
    }
}

internal fun qualitySummary(results: List<ComicPanel>): String = results.groupingBy {
    if (it.needsVisionReview()) "待视觉补检" else it.qualityStatus.label
}.eachCount().entries.joinToString("，") { (label, count) ->
    "$label $count 格"
}

internal fun ComicChapter.shareFormats(): Map<String, List<String>> {
    if (exportedVersion != contentVersion) return emptyMap()
    return buildMap {
        if (exportedPdfPath.isNotBlank()) put("PDF", listOf(exportedPdfPath))
        if (exportedCbzPath.isNotBlank()) put("CBZ", listOf(exportedCbzPath))
        val images = renderedImagePaths()
        if (images.size > (if (exportedCoverPath.isBlank()) 0 else 1) && images.all { it.isNotBlank() })
            put(if (format == ComicFormat.WEBTOON_STRIP) "条漫长图" else "分页图", images)
    }
}
