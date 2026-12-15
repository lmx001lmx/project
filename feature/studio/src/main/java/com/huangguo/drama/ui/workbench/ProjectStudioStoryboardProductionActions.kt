package com.huangguo.drama.ui.workbench

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

internal fun storyboardWiringOnEnqueueBackgroundBatch(
    onEnqueueBackgroundBatch: suspend (String) -> Unit,
    scope: CoroutineScope,
    session: ProjectStudioSessionState,
): (String) -> Unit = { epId ->
            scope.enqueueStudioWork(session) {
                onEnqueueBackgroundBatch(epId)
                "已加入后台分镜生成队列"
            }
        }

internal fun storyboardWiringOnEnqueueBackgroundProduction(
    onEnqueueBackgroundProduction: suspend (episodeId: String) -> String,
    scope: CoroutineScope,
    session: ProjectStudioSessionState,
    onEnqueueProductionWithOptions: (suspend (String, Boolean) -> String)?,
    enableAutoLipSync: Boolean,
): (String) -> Unit = { epId ->
            scope.enqueueStudioWork(session) {
                val workId = onEnqueueProductionWithOptions?.invoke(epId, enableAutoLipSync) ?: onEnqueueBackgroundProduction(epId)
                if (workId.isNotBlank()) "已加入后台制片队列（任务ID：$workId）" else "未配置后台制片队列"
            }
        }

internal fun storyboardWiringOnRetryFailed(
    onRetryFailedShots: (suspend (episodeId: String) -> Result<Int>)?,
    scope: CoroutineScope,
    session: ProjectStudioSessionState,
): (episodeId: String) -> Unit = { epId ->
            val retrier = onRetryFailedShots
            if (retrier != null && !session.isBatchGenerating) {
                scope.launch {
                    session.isBatchGenerating = true
                    session.statusBanner = "正在重试本集失败分镜..."
                    try {
                        retrier(epId).fold(
                            onSuccess = { count ->
                                session.statusBanner = if (count > 0) "已重试 $count 个失败分镜" else "本集暂无需要重试的失败分镜"
                            },
                            onFailure = { err ->
                                session.statusBanner = "重试失败分镜异常：${err.message ?: "未知错误"}"
                            }
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        session.statusBanner = "重试失败分镜异常：${e.message ?: "未知错误"}"
                    } finally {
                        session.isBatchGenerating = false
                    }
                }
            }
        }
