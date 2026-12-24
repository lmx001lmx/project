package com.huangguo.drama.ui.workbench

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

internal fun storyboardWiringOnRetryFailed(
    onRetryFailedShots: (suspend (episodeId: String) -> Result<Int>)?,
    scope: CoroutineScope,
    session: ProjectStudioSessionState,
): (episodeId: String) -> Unit = { epId ->
            val retrier = onRetryFailedShots
            if (retrier != null && epId !in session.batchGeneratingEpisodeIds) {
                scope.launch {
                    session.batchGeneratingEpisodeIds = session.batchGeneratingEpisodeIds + epId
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
                        session.batchGeneratingEpisodeIds = session.batchGeneratingEpisodeIds - epId
                    }
                }
            }
        }
