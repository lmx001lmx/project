package com.huangguo.drama.ui.workbench

import com.huangguo.drama.data.BatchReplaceFieldScope
import com.huangguo.drama.data.ReviewIssueTag
import com.huangguo.drama.domain.model.DramaProject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

internal fun storyboardWiringOnAddReviewNote(
    project: DramaProject,
    wave2Actions: ProjectStudioWave2Actions,
    scope: CoroutineScope,
    session: ProjectStudioSessionState,
    episodeState: ProjectStudioEpisodeState,
    selectedEpisodeId: String,
): (shotId: String, tag: ReviewIssueTag, comment: String) -> Unit = { shotId, tag, comment ->
            val adder = wave2Actions.onAddShotReviewNote
            if (adder == null) {
                session.statusBanner = "当前环境暂未接入审片批注服务"
            } else if (selectedEpisodeId.isNotBlank()) {
                scope.launch {
                    try {
                        val created = adder(project.id, selectedEpisodeId, shotId, tag, comment)
                        episodeState.episodeReviewNotes = listOf(created) + episodeState.episodeReviewNotes.filterNot { it.id == created.id }
                        session.statusBanner = "已添加审片批注（${tag.label}）"
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        session.statusBanner = "添加批注失败：${e.message ?: "未知错误"}"
                    }
                }
            }
        }

internal fun storyboardWiringOnToggleReviewNoteResolved(
    wave2Actions: ProjectStudioWave2Actions,
    scope: CoroutineScope,
    session: ProjectStudioSessionState,
    episodeState: ProjectStudioEpisodeState,
): (noteId: String, resolved: Boolean) -> Unit = { noteId, resolved ->
            val toggler = wave2Actions.onToggleShotReviewNoteResolved
            if (toggler != null) {
                scope.launch {
                    try {
                        val updated = toggler(noteId, resolved)
                        if (updated != null) {
                            episodeState.episodeReviewNotes = episodeState.episodeReviewNotes.map { if (it.id == noteId) updated else it }
                        }
                        session.statusBanner = if (resolved) "批注已标记为已解决" else "批注已重新打开"
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        session.statusBanner = "更新批注状态失败：${e.message ?: "未知错误"}"
                    }
                }
            }
        }

internal fun storyboardWiringOnDeleteReviewNote(
    wave2Actions: ProjectStudioWave2Actions,
    scope: CoroutineScope,
    session: ProjectStudioSessionState,
    episodeState: ProjectStudioEpisodeState,
): (noteId: String) -> Unit = { noteId ->
            val deleter = wave2Actions.onDeleteShotReviewNote
            if (deleter != null) {
                scope.launch {
                    try {
                        if (deleter(noteId)) {
                            episodeState.episodeReviewNotes = episodeState.episodeReviewNotes.filterNot { it.id == noteId }
                            session.statusBanner = "已删除审片批注"
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        session.statusBanner = "删除批注失败：${e.message ?: "未知错误"}"
                    }
                }
            }
        }

internal fun storyboardWiringOnSaveSnapshot(
    project: DramaProject,
    wave2Actions: ProjectStudioWave2Actions,
    scope: CoroutineScope,
    session: ProjectStudioSessionState,
    episodeState: ProjectStudioEpisodeState,
    selectedEpisodeId: String,
): (label: String) -> Unit = { label ->
            val saver = wave2Actions.onSaveEpisodeSnapshot
            if (saver == null) {
                session.statusBanner = "当前环境暂未接入历史快照服务"
            } else if (!session.isSavingSnapshot && selectedEpisodeId.isNotBlank()) {
                scope.launch {
                    session.isSavingSnapshot = true
                    try {
                        val res = saver(project.id, selectedEpisodeId, label)
                        res.fold(
                            onSuccess = { snap ->
                                episodeState.episodeSnapshots = (listOf(snap) + episodeState.episodeSnapshots.filterNot { it.id == snap.id }).take(5)
                                session.statusBanner = "已保存历史快照「${snap.label}」（${snap.shotCount}镜）"
                            },
                            onFailure = { err ->
                                session.statusBanner = "保存历史快照失败：${err.message ?: "未知错误"}"
                            }
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        session.statusBanner = "保存历史快照失败：${e.message ?: "未知错误"}"
                    } finally {
                        session.isSavingSnapshot = false
                    }
                }
            }
        }

internal fun storyboardWiringOnRestoreSnapshot(
    wave2Actions: ProjectStudioWave2Actions,
    scope: CoroutineScope,
    session: ProjectStudioSessionState,
    selectedEpisodeId: String,
): (snapshotId: String) -> Unit = { snapshotId ->
            val restorer = wave2Actions.onRestoreEpisodeSnapshot
            if (restorer == null) {
                session.statusBanner = "当前环境暂未接入历史快照回滚服务"
            } else if (!session.isRestoringSnapshot && selectedEpisodeId.isNotBlank()) {
                scope.launch {
                    session.isRestoringSnapshot = true
                    try {
                        val res = restorer(selectedEpisodeId, snapshotId)
                        session.statusBanner = res.fold(
                            onSuccess = { restored -> "已一键回滚至历史快照（共 ${restored.size} 镜）" },
                            onFailure = { err -> "回滚快照失败：${err.message ?: "未知错误"}" }
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        session.statusBanner = "回滚快照失败：${e.message ?: "未知错误"}"
                    } finally {
                        session.isRestoringSnapshot = false
                    }
                }
            }
        }

internal fun storyboardWiringOnDeleteSnapshot(
    wave2Actions: ProjectStudioWave2Actions,
    scope: CoroutineScope,
    session: ProjectStudioSessionState,
    episodeState: ProjectStudioEpisodeState,
    selectedEpisodeId: String,
): (snapshotId: String) -> Unit = { snapshotId ->
            val deleter = wave2Actions.onDeleteEpisodeSnapshot
            if (deleter != null && selectedEpisodeId.isNotBlank()) {
                scope.launch {
                    try {
                        if (deleter(selectedEpisodeId, snapshotId)) {
                            episodeState.episodeSnapshots = episodeState.episodeSnapshots.filterNot { it.id == snapshotId }
                            session.statusBanner = "已删除该历史快照"
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        session.statusBanner = "删除快照失败：${e.message ?: "未知错误"}"
                    }
                }
            }
        }

internal fun storyboardWiringOnPreviewBatchReplace(
    project: DramaProject,
    wave2Actions: ProjectStudioWave2Actions,
    scope: CoroutineScope,
    session: ProjectStudioSessionState,
    episodeState: ProjectStudioEpisodeState,
): (episodeIdOrNull: String?, findText: String, replaceText: String, fieldScope: BatchReplaceFieldScope) -> Unit = { epIdOrNull, findText, replaceText, fieldScope ->
            val previewer = wave2Actions.onPreviewBatchReplace
            if (previewer == null) {
                session.statusBanner = "当前环境暂未接入批量替换预览服务"
            } else if (findText.isEmpty()) {
                session.statusBanner = "请输入要查找的文本"
            } else if (!session.isBatchReplacing) {
                scope.launch {
                    session.isBatchReplacing = true
                    try {
                        val preview = previewer(project.id, epIdOrNull, findText, replaceText, fieldScope, false)
                        episodeState.batchReplacePreview = preview
                        session.statusBanner = "预览命中 ${preview.matchedShotCount} 镜（${preview.totalOccurrences} 处），跳过锁定 ${preview.skippedLockedShotCount} 镜"
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        session.statusBanner = "预览批量替换失败：${e.message ?: "未知错误"}"
                    } finally {
                        session.isBatchReplacing = false
                    }
                }
            }
        }

internal fun storyboardWiringOnApplyBatchReplace(
    project: DramaProject,
    wave2Actions: ProjectStudioWave2Actions,
    scope: CoroutineScope,
    session: ProjectStudioSessionState,
    episodeState: ProjectStudioEpisodeState,
): (episodeIdOrNull: String?, findText: String, replaceText: String, fieldScope: BatchReplaceFieldScope) -> Unit = { epIdOrNull, findText, replaceText, fieldScope ->
            val applier = wave2Actions.onApplyBatchReplace
            if (applier == null) {
                session.statusBanner = "当前环境暂未接入批量替换执行服务"
            } else if (findText.isEmpty()) {
                session.statusBanner = "请输入要查找的文本"
            } else if (!session.isBatchReplacing) {
                scope.launch {
                    session.isBatchReplacing = true
                    try {
                        val res = applier(project.id, epIdOrNull, findText, replaceText, fieldScope, false)
                        res.fold(
                            onSuccess = { result ->
                                episodeState.batchReplacePreview = result
                                session.statusBanner = "批量替换完成：更新 ${result.matchedShotCount} 镜（${result.totalOccurrences} 处），跳过锁定 ${result.skippedLockedShotCount} 镜"
                            },
                            onFailure = { err ->
                                session.statusBanner = "执行批量替换失败：${err.message ?: "未知错误"}"
                            }
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        session.statusBanner = "执行批量替换失败：${e.message ?: "未知错误"}"
                    } finally {
                        session.isBatchReplacing = false
                    }
                }
            }
        }
