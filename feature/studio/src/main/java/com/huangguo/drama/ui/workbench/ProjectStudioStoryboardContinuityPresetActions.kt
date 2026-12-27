package com.huangguo.drama.ui.workbench

import com.huangguo.drama.domain.model.DramaProject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

internal fun storyboardWiringOnAddContinuityState(
    project: DramaProject,
    wave3Actions: ProjectStudioWave3Actions,
    scope: CoroutineScope,
    session: ProjectStudioSessionState,
    selectedEpisodeId: String,
): (ContinuityCategoryUi, String, String) -> Unit = { category, subject, description ->
            val adder = wave3Actions.onAddContinuityState
            if (adder == null) {
                session.statusBanner = "当前环境暂未接入连续性台账服务"
            } else if (selectedEpisodeId.isNotBlank()) {
                scope.launch {
                    try {
                        adder(project.id, selectedEpisodeId, category, subject, description).fold(
                            onSuccess = { session.statusBanner = "已新增连续性状态：$subject" },
                            onFailure = { err -> session.statusBanner = "新增连续性状态失败：${err.message ?: "未知错误"}" }
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        session.statusBanner = "新增连续性状态失败：${e.message ?: "未知错误"}"
                    }
                }
            }
        }

internal fun storyboardWiringOnAddContinuityStateWithEndEpisode(
    project: DramaProject,
    wave3Actions: ProjectStudioWave3Actions,
    scope: CoroutineScope,
    session: ProjectStudioSessionState,
    selectedEpisodeId: String,
): ((ContinuityCategoryUi, String, String, Int?) -> Unit)? {
    val adder = wave3Actions.onAddContinuityStateWithEndEpisode ?: return null
    return { category, subject, description, endEpisodeIndex ->
        if (selectedEpisodeId.isNotBlank()) {
            scope.launch {
                try {
                    adder(project.id, selectedEpisodeId, category, subject, description, endEpisodeIndex).fold(
                        onSuccess = { session.statusBanner = "已新增连续性状态：$subject" },
                        onFailure = { session.statusBanner = "新增连续性状态失败：${it.message ?: "未知错误"}" }
                    )
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    session.statusBanner = "新增连续性状态失败：${e.message ?: "未知错误"}"
                }
            }
        }
    }
}

internal fun storyboardWiringOnToggleContinuityStateActive(
    wave3Actions: ProjectStudioWave3Actions,
    scope: CoroutineScope,
    session: ProjectStudioSessionState,
): ((String, Boolean) -> Unit)? {
    val toggler = wave3Actions.onToggleContinuityStateActive ?: return null
    return { stateId, active ->
        scope.launch {
            try {
                toggler(stateId, active).fold(
                    onSuccess = { session.statusBanner = if (active) "已启用连续性状态" else "已停用连续性状态" },
                    onFailure = { session.statusBanner = "更新连续性状态失败：${it.message ?: "未知错误"}" }
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                session.statusBanner = "更新连续性状态失败：${e.message ?: "未知错误"}"
            }
        }
    }
}

internal fun storyboardWiringOnDeleteContinuityState(
    wave3Actions: ProjectStudioWave3Actions,
    scope: CoroutineScope,
    session: ProjectStudioSessionState,
): (String) -> Unit = { stateId ->
            val deleter = wave3Actions.onDeleteContinuityState
            if (deleter == null) {
                session.statusBanner = "当前环境暂未接入连续性台账删除服务"
            } else {
                scope.launch {
                    try {
                        deleter(stateId).fold(
                            onSuccess = { session.statusBanner = "已删除连续性状态" },
                            onFailure = { err -> session.statusBanner = "删除连续性状态失败：${err.message ?: "未知错误"}" }
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        session.statusBanner = "删除连续性状态失败：${e.message ?: "未知错误"}"
                    }
                }
            }
        }

internal fun storyboardWiringOnAutoExtractContinuity(
    project: DramaProject,
    wave3Actions: ProjectStudioWave3Actions,
    scope: CoroutineScope,
    session: ProjectStudioSessionState,
    selectedEpisodeId: String,
): () -> Unit = {
            val extractor = wave3Actions.onAutoExtractContinuity
            if (extractor == null) {
                session.statusBanner = "当前环境暂未接入连续性自动抽取服务"
            } else if (!session.isExtractingContinuity && selectedEpisodeId.isNotBlank()) {
                scope.launch {
                    session.isExtractingContinuity = true
                    session.statusBanner = "正在从章节正文抽取连续性状态..."
                    try {
                        extractor(project.id, selectedEpisodeId).fold(
                            onSuccess = { count ->
                                session.statusBanner = if (count > 0) {
                                    "已从章节自动更新 $count 条连续性状态"
                                } else {
                                    "当前章节暂无新增连续性状态"
                                }
                            },
                            onFailure = { err -> session.statusBanner = "自动抽取连续性失败：${err.message ?: "未知错误"}" }
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        session.statusBanner = "自动抽取连续性失败：${e.message ?: "未知错误"}"
                    } finally {
                        session.isExtractingContinuity = false
                    }
                }
            }
        }

internal fun storyboardWiringOnCompactContinuity(
    project: DramaProject,
    wave3Actions: ProjectStudioWave3Actions,
    scope: CoroutineScope,
    session: ProjectStudioSessionState,
): (() -> Unit)? {
    val compactor = wave3Actions.onCompactContinuity ?: return null
    return {
        if (!session.isExtractingContinuity) {
            scope.launch {
                session.isExtractingContinuity = true
                session.statusBanner = "正在整理项目连续性记录…"
                try {
                    compactor(project.id).fold(
                        onSuccess = { count ->
                            session.statusBanner = if (count > 0) {
                                "已合并或调整 $count 条连续性记录"
                            } else {
                                "没有可安全合并或调整的记录"
                            }
                        },
                        onFailure = { err -> session.statusBanner = "清理冗余连续性失败：${err.message ?: "未知错误"}" }
                    )
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    session.statusBanner = "清理冗余连续性失败：${e.message ?: "未知错误"}"
                } finally {
                    session.isExtractingContinuity = false
                }
            }
        }
    }
}

internal fun storyboardWiringOnClearAutoContinuity(
    project: DramaProject,
    wave3Actions: ProjectStudioWave3Actions,
    scope: CoroutineScope,
    session: ProjectStudioSessionState,
): (() -> Unit)? {
    val clearer = wave3Actions.onClearAutoContinuity ?: return null
    return {
        if (!session.isExtractingContinuity) {
            scope.launch {
                session.isExtractingContinuity = true
                session.statusBanner = "正在清空自动抽取的连续性记录…"
                try {
                    clearer(project.id).fold(
                        onSuccess = { count ->
                            session.statusBanner = if (count > 0) {
                                "已清空 $count 条自动抽取的连续性记录（已保留手工和旧版记录）"
                            } else {
                                "当前没有可清空的自动抽取记录"
                            }
                        },
                        onFailure = { err -> session.statusBanner = "清空自动连续性记录失败：${err.message ?: "未知错误"}" }
                    )
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    session.statusBanner = "清空自动连续性记录失败：${e.message ?: "未知错误"}"
                } finally {
                    session.isExtractingContinuity = false
                }
            }
        }
    }
}

internal fun storyboardWiringOnApplyPresetToShot(
    wave3Actions: ProjectStudioWave3Actions,
    scope: CoroutineScope,
    session: ProjectStudioSessionState,
): (shotId: String, preset: PromptPresetUiItem) -> Unit = { shotId, preset ->
            val applier = wave3Actions.onApplyPresetToShot
            if (applier == null) {
                session.statusBanner = "当前环境暂不支持单格套用画面预设"
            } else {
                scope.launch {
                    try {
                        applier(shotId, preset).fold(
                            onSuccess = { updated -> session.statusBanner = "已将「${preset.name}」套用至第 ${updated.shotIndex} 格" },
                            onFailure = { err -> session.statusBanner = "套用预设失败：${err.message ?: "未知错误"}" }
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        session.statusBanner = "套用预设失败：${e.message ?: "未知错误"}"
                    }
                }
            }
        }

internal fun storyboardWiringOnApplyPresetToEpisode(
    wave3Actions: ProjectStudioWave3Actions,
    scope: CoroutineScope,
    session: ProjectStudioSessionState,
    selectedEpisodeId: String,
): (preset: PromptPresetUiItem) -> Unit = { preset ->
            val applier = wave3Actions.onApplyPresetToEpisode
            if (applier == null) {
                session.statusBanner = "当前环境暂不支持整章套用画面预设"
            } else if (selectedEpisodeId.isNotBlank()) {
                scope.launch {
                    try {
                        applier(selectedEpisodeId, preset).fold(
                            onSuccess = { count ->
                                session.statusBanner = if (count > 0) "已将「${preset.name}」套用至本章 $count 格"
                                    else "本章没有需要更新的未锁定分镜"
                            },
                            onFailure = { err -> session.statusBanner = "批量套用预设失败：${err.message ?: "未知错误"}" }
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        session.statusBanner = "批量套用预设失败：${e.message ?: "未知错误"}"
                    }
                }
            }
        }

internal fun storyboardWiringOnSaveCustomPresetFromShot(
    project: DramaProject,
    wave3Actions: ProjectStudioWave3Actions,
    scope: CoroutineScope,
    session: ProjectStudioSessionState,
): (name: String, category: String, promptSnippet: String) -> Unit = { name, category, promptSnippet ->
            val saver = wave3Actions.onSaveCustomPresetFromShot
            if (saver == null) {
                session.statusBanner = "当前环境暂未接入自定义预设保存服务"
            } else {
                scope.launch {
                    try {
                        saver(project.id, name, category, promptSnippet).fold(
                            onSuccess = { created -> session.statusBanner = "已保存自定义预设「${created.name}」" },
                            onFailure = { err -> session.statusBanner = "保存自定义预设失败：${err.message ?: "未知错误"}" }
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        session.statusBanner = "保存自定义预设失败：${e.message ?: "未知错误"}"
                    }
                }
            }
        }

internal fun storyboardWiringOnDeleteCustomPreset(
    wave3Actions: ProjectStudioWave3Actions,
    scope: CoroutineScope,
    session: ProjectStudioSessionState,
): ((presetId: String) -> Unit)? = wave3Actions.onDeleteCustomPreset?.let { deleter ->
            { presetId ->
                scope.launch {
                    try {
                        deleter(presetId).fold(
                            onSuccess = { deleted ->
                                session.statusBanner = if (deleted) "已删除自定义预设" else "未找到可删除的自定义预设"
                            },
                            onFailure = { err ->
                                session.statusBanner = "删除自定义预设失败：${err.message ?: "未知错误"}"
                            }
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        session.statusBanner = "删除自定义预设失败：${e.message ?: "未知错误"}"
                    }
                }
            }
        }
