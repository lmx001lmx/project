package com.huangguo.drama.ui.workbench

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

internal fun storyboardWiringOnUndoShotEdit(
    wave3Actions: ProjectStudioWave3Actions,
    scope: CoroutineScope,
    session: ProjectStudioSessionState,
    selectedEpisodeId: String,
): () -> Unit = {
            val undoer = wave3Actions.onUndoShotEdit
            if (undoer == null) {
                session.statusBanner = "当前环境暂未接入分镜撤销服务"
            } else if (!session.isUndoingOrRedoingShot && selectedEpisodeId.isNotBlank()) {
                scope.launch {
                    session.isUndoingOrRedoingShot = true
                    try {
                        undoer(selectedEpisodeId).fold(
                            onSuccess = { msg -> session.statusBanner = msg.ifBlank { "已撤销上一步分镜操作" } },
                            onFailure = { err -> session.statusBanner = "撤销失败：${err.message ?: "未知错误"}" }
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        session.statusBanner = "撤销失败：${e.message ?: "未知错误"}"
                    } finally {
                        session.isUndoingOrRedoingShot = false
                    }
                }
            }
        }

internal fun storyboardWiringOnRedoShotEdit(
    wave3Actions: ProjectStudioWave3Actions,
    scope: CoroutineScope,
    session: ProjectStudioSessionState,
    selectedEpisodeId: String,
): () -> Unit = {
            val redoer = wave3Actions.onRedoShotEdit
            if (redoer == null) {
                session.statusBanner = "当前环境暂未接入分镜重做服务"
            } else if (!session.isUndoingOrRedoingShot && selectedEpisodeId.isNotBlank()) {
                scope.launch {
                    session.isUndoingOrRedoingShot = true
                    try {
                        redoer(selectedEpisodeId).fold(
                            onSuccess = { msg -> session.statusBanner = msg.ifBlank { "已重做分镜操作" } },
                            onFailure = { err -> session.statusBanner = "重做失败：${err.message ?: "未知错误"}" }
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        session.statusBanner = "重做失败：${e.message ?: "未知错误"}"
                    } finally {
                        session.isUndoingOrRedoingShot = false
                    }
                }
            }
        }

internal fun storyboardWiringOnRunPromptLint(
    wave3Actions: ProjectStudioWave3Actions,
    scope: CoroutineScope,
    session: ProjectStudioSessionState,
    selectedEpisodeId: String,
): () -> Unit = {
            val linter = wave3Actions.onRunPromptLint
            if (linter == null) {
                session.statusBanner = "当前环境暂未接入提示词风控自检服务"
            } else if (!session.isRunningPromptLint && selectedEpisodeId.isNotBlank()) {
                scope.launch {
                    session.isRunningPromptLint = true
                    session.statusBanner = "正在扫描本集分镜提示词合规风险..."
                    try {
                        linter(selectedEpisodeId).fold(
                            onSuccess = { msg -> session.statusBanner = msg.ifBlank { "提示词风控自检完成" } },
                            onFailure = { err -> session.statusBanner = "提示词自检失败：${err.message ?: "未知错误"}" }
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        session.statusBanner = "提示词自检失败：${e.message ?: "未知错误"}"
                    } finally {
                        session.isRunningPromptLint = false
                    }
                }
            }
        }

internal fun storyboardWiringOnAutoSanitizePrompts(
    wave3Actions: ProjectStudioWave3Actions,
    scope: CoroutineScope,
    session: ProjectStudioSessionState,
    selectedEpisodeId: String,
): () -> Unit = {
            val sanitizer = wave3Actions.onAutoSanitizePrompts
            if (sanitizer == null) {
                session.statusBanner = "当前环境暂未接入提示词自动脱敏服务"
            } else if (!session.isRunningPromptLint && selectedEpisodeId.isNotBlank()) {
                scope.launch {
                    session.isRunningPromptLint = true
                    session.statusBanner = "正在一键安全改写高风险提示词..."
                    try {
                        sanitizer(selectedEpisodeId).fold(
                            onSuccess = { count -> session.statusBanner = "已完成提示词安全改写（共处理 $count 镜）" },
                            onFailure = { err -> session.statusBanner = "提示词安全改写失败：${err.message ?: "未知错误"}" }
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        session.statusBanner = "提示词安全改写失败：${e.message ?: "未知错误"}"
                    } finally {
                        session.isRunningPromptLint = false
                    }
                }
            }
        }

internal fun storyboardWiringOnAnalyzePacing(
    wave3Actions: ProjectStudioWave3Actions,
    scope: CoroutineScope,
    session: ProjectStudioSessionState,
    selectedEpisodeId: String,
): () -> Unit = {
            val analyzer = wave3Actions.onAnalyzePacing
            if (analyzer == null) {
                session.statusBanner = "当前环境暂未接入分镜节奏诊断服务"
            } else if (!session.isAnalyzingPacing && selectedEpisodeId.isNotBlank()) {
                scope.launch {
                    session.isAnalyzingPacing = true
                    session.statusBanner = "正在分析本集分镜剪辑节奏..."
                    try {
                        analyzer(selectedEpisodeId).fold(
                            onSuccess = { msg -> session.statusBanner = msg.ifBlank { "分镜节奏诊断完成" } },
                            onFailure = { err -> session.statusBanner = "分镜节奏诊断失败：${err.message ?: "未知错误"}" }
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        session.statusBanner = "分镜节奏诊断失败：${e.message ?: "未知错误"}"
                    } finally {
                        session.isAnalyzingPacing = false
                    }
                }
            }
        }

internal fun storyboardWiringOnAutoOptimizePacing(
    wave3Actions: ProjectStudioWave3Actions,
    scope: CoroutineScope,
    session: ProjectStudioSessionState,
    selectedEpisodeId: String,
): () -> Unit = {
            val optimizer = wave3Actions.onAutoOptimizePacing
            if (optimizer == null) {
                session.statusBanner = "当前环境暂未接入分镜节奏自动优化服务"
            } else if (!session.isAnalyzingPacing && selectedEpisodeId.isNotBlank()) {
                scope.launch {
                    session.isAnalyzingPacing = true
                    session.statusBanner = "正在一键优化本集分镜节奏..."
                    try {
                        optimizer(selectedEpisodeId).fold(
                            onSuccess = { count -> session.statusBanner = "已完成分镜节奏优化（调整 $count 镜）" },
                            onFailure = { err -> session.statusBanner = "分镜节奏优化失败：${err.message ?: "未知错误"}" }
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        session.statusBanner = "分镜节奏优化失败：${e.message ?: "未知错误"}"
                    } finally {
                        session.isAnalyzingPacing = false
                    }
                }
            }
        }
