package com.huangguo.drama.ui.workbench

import androidx.compose.foundation.layout.Row
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

/** Receives the repository's progress messages, not a separate request per chapter. */
typealias ForegroundChapterBatch = suspend (String, List<String>, Int, Int, (Int, Int, String) -> Unit) -> Result<Int>

internal fun ProjectStudioSessionState.canAdaptEpisode(id: String): Boolean =
    id.isNotBlank() && canAdapt && foregroundBatch?.episodeIds?.contains(id) != true

internal class ForegroundBatch(val episodeIds: Set<String>, private val job: Job) {
    var message by mutableStateOf("正在准备拆解 ${episodeIds.size} 章…")
        private set
    var cancelling by mutableStateOf(false)
        private set
    private var lastIndex = 0

    fun progress(index: Int, text: String) {
        if (!job.isActive || index < lastIndex) return
        lastIndex = index
        message = text
    }

    fun cancel() {
        cancelling = true
        job.cancel()
    }
}

@Composable
internal fun ForegroundBatchControls(session: ProjectStudioSessionState) {
    val batch = session.foregroundBatch ?: return
    Row {
        Text(batch.message, modifier = Modifier.weight(1f), maxLines = 2)
        TextButton(enabled = !batch.cancelling, onClick = batch::cancel) {
            Text(if (batch.cancelling) "正在取消…" else "取消拆解")
        }
    }
}

internal fun CoroutineScope.startForegroundBatch(
    session: ProjectStudioSessionState,
    adapter: ForegroundChapterBatch,
    projectId: String,
    ids: List<String>,
    target: Int,
    concurrency: Int
) {
    val selection = ids.filter(String::isNotBlank).toSet()
    if (session.isBatchAdaptingFaithfully || !session.canAdapt || selection.isEmpty()) return
    // Claim the selection before another click can enqueue the same billable work.
    launch(start = CoroutineStart.UNDISPATCHED) {
        val batch = ForegroundBatch(selection, checkNotNull(coroutineContext[Job]))
        session.foregroundBatch = batch
        session.batchDetails = null
        try {
            ensureActive()
            val result = com.huangguo.drama.runCatchingCancellable {
                adapter(projectId, selection.toList(), target, concurrency) { index, _, text ->
                    launch { batch.progress(index, text) }
                }.getOrThrow()
            }
            ensureActive()
            session.statusBanner = result.fold(
                onSuccess = { count ->
                    if (count > 0) "批量忠实拆解完成：本次新增拆解 $count 章" else "本次范围内没有待拆解的章节"
                },
                onFailure = { failure ->
                    session.batchDetails = failure.message ?: "未知错误"
                    "批量忠实拆解未全部完成，续跑会跳过已有分镜的章节。"
                }
            )
        } catch (cancelled: CancellationException) {
            session.statusBanner = "已取消批量拆解，已保存的分镜会保留，续跑时自动跳过。"
            throw cancelled
        } finally {
            session.foregroundBatch = null
        }
    }
}
