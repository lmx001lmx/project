package com.huangguo.drama.ui.workbench

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

internal fun storyboardWiringOnRetryFailed(
    onRetryFailedShots: (suspend (episodeId: String) -> Result<Int>)?,
    scope: CoroutineScope,
    session: ProjectStudioSessionState,
    useFallbackLabel: Boolean = false
): (episodeId: String) -> Unit = { epId ->
            val retrier = onRetryFailedShots
            val modePrefix = if (useFallbackLabel) "用备用模型重绘" else "重试"
            if (retrier != null && epId !in session.batchGeneratingEpisodeIds) {
                session.batchGeneratingEpisodeIds = session.batchGeneratingEpisodeIds + epId
                session.statusBanner = "正在${modePrefix}本集失败分镜..."
                scope.launch {
                    try {
                        retrier(epId).fold(
                            onSuccess = { count ->
                                session.statusBanner = if (count > 0) "已${modePrefix} $count 个失败分镜" else "本集暂无需要${modePrefix}的失败分镜"
                            },
                            onFailure = { err ->
                                session.statusBanner = "${modePrefix}失败分镜异常：${err.message ?: "未知错误"}"
                            }
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        session.statusBanner = "${modePrefix}失败分镜异常：${e.message ?: "未知错误"}"
                    } finally {
                        session.batchGeneratingEpisodeIds = session.batchGeneratingEpisodeIds - epId
                    }
                }
            }
        }
