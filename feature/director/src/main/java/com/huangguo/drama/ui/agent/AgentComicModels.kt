package com.huangguo.drama.ui.agent

import androidx.work.WorkInfo
import com.huangguo.drama.agent.AgentChatMessage
import com.huangguo.drama.agent.AgentToolInvocation
import com.huangguo.drama.agent.NovelAgentComicTools
import com.huangguo.drama.agent.ToolCallStatus
import com.huangguo.drama.comic.ComicChapter
import com.huangguo.drama.comic.ComicFormat
import com.huangguo.drama.comic.ComicMotionConflict
import com.huangguo.drama.comic.ComicPanel
import com.huangguo.drama.comic.needsVisionReview
import com.huangguo.drama.ui.comic.ComicChatCardModel
import com.huangguo.drama.ui.comic.parseComicCardSummaryFromToolPayload
import com.huangguo.drama.work.BackgroundJobSpec
import com.huangguo.drama.work.BatchGenerationWorker
import java.io.File
import java.util.UUID
import kotlinx.coroutines.Job

fun latestComicResultCard(invocations: List<AgentToolInvocation>): ComicChatCardModel? =
    invocations.asReversed().firstNotNullOfOrNull { invocation ->
        val failedRender = invocation.status == ToolCallStatus.FAILED &&
            invocation.toolName == NovelAgentComicTools.TOOL_RENDER_COMIC_PANELS
        if (invocation.status != ToolCallStatus.SUCCEEDED && !failedRender) return@firstNotNullOfOrNull null
        parseComicCardSummaryFromToolPayload(invocation.toolName, invocation.payloadJson, invocation.artifactPaths)
            ?.takeIf { !failedRender || it.previewImagePaths.isNotEmpty() || it.pendingReviewCount > 0 }
    }

fun latestComicToolResultKey(messages: List<AgentChatMessage>): String? =
    messages.asReversed().firstNotNullOfOrNull { message ->
        message.toolInvocations.lastOrNull { invocation ->
            (invocation.status == ToolCallStatus.SUCCEEDED || invocation.status == ToolCallStatus.FAILED) &&
                invocation.toolName in NovelAgentComicTools.TOOL_NAMES
        }?.let { "${message.id}:${it.id}:${it.status}:${it.finishedAtMs}" }
    }

fun finishedComicBatchIds(projectId: String, jobs: List<WorkInfo>): Set<UUID> = jobs.mapNotNullTo(mutableSetOf()) { job ->
    job.id.takeIf {
        job.state.isFinished && "${BackgroundJobSpec.TAG_PREFIX_PROJECT}$projectId" in job.tags &&
            "${BackgroundJobSpec.TAG_PREFIX_MODE}${BatchGenerationWorker.MODE_BATCH_COMIC}" in job.tags
    }
}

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
