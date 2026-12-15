package com.huangguo.drama.ui.workbench

import com.huangguo.drama.data.CompiledPromptPreview
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.StoryboardShot
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import java.io.File
import java.util.UUID
import com.huangguo.drama.media.SfxCueType
import com.huangguo.drama.media.ShotTransitionType

internal fun storyboardWiringOnGenerateShot(
    onGenerateShotVideo: suspend (String) -> Result<StoryboardShot>,
    scope: CoroutineScope,
    session: ProjectStudioSessionState,
): (String) -> Unit = { shotId ->
            val lockKey = "video:$shotId"
            if (lockKey !in session.busyShotActions) {
                scope.launch {
                    session.busyShotActions = session.busyShotActions + lockKey
                    try {
                        val res = onGenerateShotVideo(shotId)
                        session.statusBanner = res.fold(
                            onSuccess = { "镜 #${it.shotIndex} 视频生成成功！" },
                            onFailure = { "生成失败：${it.message}" }
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        session.statusBanner = "生成失败：${e.message}"
                    } finally {
                        session.busyShotActions = session.busyShotActions - lockKey
                    }
                }
            }
        }

internal fun storyboardWiringOnBatchGenerate(
    onBatchGenerateEpisode: suspend (String) -> Pair<Int, Int>,
    scope: CoroutineScope,
    session: ProjectStudioSessionState,
): (String) -> Unit = { epId ->
            if (!session.isBatchGenerating) {
                scope.launch {
                    session.isBatchGenerating = true
                    session.statusBanner = "正在批量调度本集分镜视频任务..."
                    try {
                        val (ok, fail) = onBatchGenerateEpisode(epId)
                        session.statusBanner = "批量生成结束：成功 $ok 镜，失败 $fail 镜"
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        session.statusBanner = "批量生成失败：${e.message}"
                    } finally {
                        session.isBatchGenerating = false
                    }
                }
            }
        }

internal fun storyboardWiringOnGenerateKeyframe(
    onGenerateKeyframe: suspend (String) -> Result<StoryboardShot>,
    scope: CoroutineScope,
    session: ProjectStudioSessionState,
): (String) -> Unit = { shotId ->
            val lockKey = "keyframe:$shotId"
            if (lockKey !in session.busyShotActions) {
                scope.launch {
                    session.busyShotActions = session.busyShotActions + lockKey
                    session.statusBanner = "正在生成分镜关键帧首图..."
                    try {
                        val res = onGenerateKeyframe(shotId)
                        session.statusBanner = res.fold(
                            onSuccess = { "镜 #${it.shotIndex} 首帧图已就绪！" },
                            onFailure = { "生图失败：${it.message}" }
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        session.statusBanner = "生图失败：${e.message}"
                    } finally {
                        session.busyShotActions = session.busyShotActions - lockKey
                    }
                }
            }
        }

internal fun storyboardWiringOnExtractPrevTailFrame(
    onExtractPrevTailFrame: suspend (shotId: String) -> Result<StoryboardShot>,
    scope: CoroutineScope,
    session: ProjectStudioSessionState,
): (String) -> Unit = { shotId ->
            val lockKey = "tail:$shotId"
            if (lockKey !in session.busyShotActions) {
                scope.launch {
                    session.busyShotActions = session.busyShotActions + lockKey
                    try {
                        val res = onExtractPrevTailFrame(shotId)
                        session.statusBanner = res.fold(
                            onSuccess = { "已提取上一镜尾帧作为镜 #${it.shotIndex} 首帧！" },
                            onFailure = { "尾帧提取失败：${it.message}" }
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        session.statusBanner = "尾帧提取失败：${e.message}"
                    } finally {
                        session.busyShotActions = session.busyShotActions - lockKey
                    }
                }
            }
        }

internal fun storyboardWiringOnGenerateShotAudio(
    onGenerateShotAudio: suspend (String) -> Result<StoryboardShot>,
    scope: CoroutineScope,
    session: ProjectStudioSessionState,
): (String) -> Unit = { shotId ->
            val lockKey = "audio:$shotId"
            if (lockKey !in session.busyShotActions) {
                scope.launch {
                    session.busyShotActions = session.busyShotActions + lockKey
                    session.statusBanner = "正在合成角色情感配音..."
                    try {
                        val res = onGenerateShotAudio(shotId)
                        session.statusBanner = res.fold(
                            onSuccess = { "镜 #${it.shotIndex} 配音已生成 (${it.audioDurationMs}ms)！" },
                            onFailure = { "配音失败：${it.message}" }
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        session.statusBanner = "配音失败：${e.message}"
                    } finally {
                        session.busyShotActions = session.busyShotActions - lockKey
                    }
                }
            }
        }

internal fun storyboardWiringOnApplyLipSync(
    onApplyLipSync: suspend (String) -> Result<StoryboardShot>,
    scope: CoroutineScope,
    session: ProjectStudioSessionState,
): (String) -> Unit = { shotId ->
            val lockKey = "lipsync:$shotId"
            if (lockKey !in session.busyShotActions) {
                scope.launch {
                    session.busyShotActions = session.busyShotActions + lockKey
                    session.statusBanner = "正在提交对口型任务 (Lip-Sync)..."
                    try {
                        val res = onApplyLipSync(shotId)
                        session.statusBanner = res.fold(
                            onSuccess = { "镜 #${it.shotIndex} 对口型视频已生成！" },
                            onFailure = { "对口型失败：${it.message}" }
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        session.statusBanner = "对口型失败：${e.message}"
                    } finally {
                        session.busyShotActions = session.busyShotActions - lockKey
                    }
                }
            }
        }

internal fun storyboardWiringOnUpdateShotLastFrame(
    onUpdateShotLastFrame: suspend (shotId: String, lastFrameUrl: String) -> Unit,
    scope: CoroutineScope,
    session: ProjectStudioSessionState,
): (shotId: String, lastFrameUrl: String) -> Unit = { shotId, lastFrameUrl ->
            val lockKey = "lastframe:$shotId"
            if (lockKey !in session.busyShotActions) {
                scope.launch {
                    session.busyShotActions = session.busyShotActions + lockKey
                    try {
                        onUpdateShotLastFrame(shotId, lastFrameUrl)
                        session.statusBanner = if (lastFrameUrl.isNotBlank()) {
                            "已锁定分镜尾帧参考图"
                        } else {
                            "已清除分镜尾帧锁定"
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        session.statusBanner = "锁定尾帧失败：${e.message}"
                    } finally {
                        session.busyShotActions = session.busyShotActions - lockKey
                    }
                }
            }
        }

internal fun storyboardWiringOnReorderShot(
    onReorderShot: suspend (episodeId: String, shotId: String, moveUp: Boolean) -> Boolean,
    scope: CoroutineScope,
    session: ProjectStudioSessionState,
): (episodeId: String, shotId: String, moveUp: Boolean) -> Unit = { epId, shotId, moveUp ->
            if (!session.isReorderingShots) {
                scope.launch {
                    session.isReorderingShots = true
                    try {
                        val moved = onReorderShot(epId, shotId, moveUp)
                        if (moved) {
                            session.statusBanner = if (moveUp) "已上移分镜顺序" else "已下移分镜顺序"
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        session.statusBanner = "调整分镜顺序失败：${e.message}"
                    } finally {
                        session.isReorderingShots = false
                    }
                }
            }
        }

internal fun storyboardWiringOnUpdateShotTimeline(
    onUpdateShotTimeline: suspend (shotId: String, trimStartMs: Long, trimEndMs: Long, audioOffsetMs: Long) -> Unit,
    scope: CoroutineScope,
    session: ProjectStudioSessionState,
): (shotId: String, trimStartMs: Long, trimEndMs: Long, audioOffsetMs: Long) -> Unit = { shotId, trimStartMs, trimEndMs, audioOffsetMs ->
            scope.launch {
                try {
                    onUpdateShotTimeline(shotId, trimStartMs, trimEndMs, audioOffsetMs)
                    val offsetStr = if (audioOffsetMs >= 0L) "+${audioOffsetMs}ms" else "${audioOffsetMs}ms"
                    session.statusBanner = "已更新分镜时间轴：入点 ${trimStartMs}ms · 口型偏移 $offsetStr"
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    session.statusBanner = "更新时间轴失败：${e.message}"
                }
            }
        }

internal fun storyboardWiringOnUpdateShotSfxTransition(
    onUpdateShotSfxTransition: suspend (shotId: String, sfxCue: String, transitionType: String) -> Unit,
    scope: CoroutineScope,
    session: ProjectStudioSessionState,
): (shotId: String, sfxCue: String, transitionType: String) -> Unit = { shotId, sfxCue, transitionType ->
            scope.launch {
                try {
                    onUpdateShotSfxTransition(shotId, sfxCue, transitionType)
                    val sfxLabel = if (sfxCue.isBlank()) "自动" else SfxCueType.fromId(sfxCue).label
                    val transLabel = ShotTransitionType.fromId(transitionType).label
                    session.statusBanner = "已更新分镜音效($sfxLabel)与转场($transLabel)"
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    session.statusBanner = "更新音效/转场失败：${e.message}"
                }
            }
        }

internal fun storyboardWiringOnInsertStoryboardShot(
    project: DramaProject,
    allShots: List<StoryboardShot>,
    onSaveShot: (StoryboardShot) -> Unit,
    onInsertStoryboardShot: (suspend (episodeId: String, afterShotNumber: Int?, narration: String, dialogue: String, visualPrompt: String) -> Result<StoryboardShot>)?,
    scope: CoroutineScope,
    session: ProjectStudioSessionState,
): (episodeId: String, afterShotNumber: Int?, narration: String, dialogue: String, visualPrompt: String) -> Unit = { epId, afterShotNumber, narration, dialogue, visualPrompt ->
            val inserter = onInsertStoryboardShot
            if (inserter == null) {
                val nextIndex = (afterShotNumber ?: allShots.filter { it.episodeId == epId }.maxOfOrNull { it.shotIndex } ?: 0) + 1
                onSaveShot(
                    StoryboardShot(
                        id = "shot_${UUID.randomUUID().toString().take(8)}",
                        episodeId = epId,
                        projectId = project.id,
                        shotIndex = nextIndex,
                        visualPrompt = visualPrompt,
                        dialogue = dialogue,
                        narration = narration,
                        providerId = project.defaultProviderId
                    )
                )
                session.statusBanner = "已新增分镜 #$nextIndex"
            } else if (!session.isInsertingShot) {
                scope.launch {
                    session.isInsertingShot = true
                    session.statusBanner = "正在新增分镜..."
                    try {
                        val res = inserter(epId, afterShotNumber, narration, dialogue, visualPrompt)
                        session.statusBanner = res.fold(
                            onSuccess = { created -> "已新增分镜 #${created.shotIndex}" },
                            onFailure = { err -> "新增分镜失败：${err.message ?: "未知错误"}" }
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        session.statusBanner = "新增分镜失败：${e.message ?: "未知错误"}"
                    } finally {
                        session.isInsertingShot = false
                    }
                }
            }
        }

internal fun storyboardWiringOnUpdateShotAssetBindings(
    allShots: List<StoryboardShot>,
    onSaveShot: (StoryboardShot) -> Unit,
    onUpdateShotAssetBindings: (suspend (shotId: String, characterIds: List<String>, sceneId: String) -> StoryboardShot?)?,
    scope: CoroutineScope,
    session: ProjectStudioSessionState,
): (shotId: String, characterIds: List<String>, sceneId: String) -> Unit = { shotId, characterIds, sceneId ->
            val updater = onUpdateShotAssetBindings
            if (updater != null) {
                scope.launch {
                    try {
                        val updated = updater(shotId, characterIds, sceneId)
                        if (updated != null) {
                            session.statusBanner = "已更新镜 #${updated.shotIndex} 角色与场景绑定"
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        session.statusBanner = "更新分镜资产绑定失败：${e.message ?: "未知错误"}"
                    }
                }
            } else {
                allShots.firstOrNull { it.id == shotId }?.let { target ->
                    onSaveShot(target.copy(characterIds = characterIds, sceneId = sceneId))
                    session.statusBanner = "已更新镜 #${target.shotIndex} 角色与场景绑定"
                }
            }
        }

internal fun storyboardWiringOnToggleShotLocked(
    onToggleShotLocked: (suspend (shotId: String) -> Boolean)?,
    scope: CoroutineScope,
    session: ProjectStudioSessionState,
): (shotId: String) -> Unit = { shotId ->
            val toggler = onToggleShotLocked
            if (toggler == null) {
                session.statusBanner = "当前环境暂未接入分镜定稿锁定服务"
            } else {
                val lockKey = "lock:$shotId"
                if (lockKey !in session.busyShotActions) {
                    scope.launch {
                        session.busyShotActions = session.busyShotActions + lockKey
                        try {
                            val locked = toggler(shotId)
                            session.statusBanner = if (locked) "已锁定分镜定稿，防误覆盖" else "已解除分镜定稿锁定"
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            session.statusBanner = "切换分镜锁定失败：${e.message ?: "未知错误"}"
                        } finally {
                            session.busyShotActions = session.busyShotActions - lockKey
                        }
                    }
                }
            }
        }

internal fun storyboardWiringOnDuplicateShot(
    onDuplicateShot: (suspend (shotId: String) -> Result<StoryboardShot>)?,
    scope: CoroutineScope,
    session: ProjectStudioSessionState,
): (shotId: String) -> Unit = { shotId ->
            val duplicator = onDuplicateShot
            if (duplicator == null) {
                session.statusBanner = "当前环境暂未接入克隆分镜服务"
            } else {
                val lockKey = "dup:$shotId"
                if (lockKey !in session.busyShotActions) {
                    scope.launch {
                        session.busyShotActions = session.busyShotActions + lockKey
                        session.statusBanner = "正在克隆分镜..."
                        try {
                            val res = duplicator(shotId)
                            session.statusBanner = res.fold(
                                onSuccess = { dup -> "已克隆生成分镜 #${dup.shotIndex}！" },
                                onFailure = { err -> "克隆分镜失败：${err.message ?: "未知错误"}" }
                            )
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            session.statusBanner = "克隆分镜失败：${e.message ?: "未知错误"}"
                        } finally {
                            session.busyShotActions = session.busyShotActions - lockKey
                        }
                    }
                }
            }
        }

internal fun storyboardWiringOnBindLocalShotVideo(
    onBindLocalShotVideo: (suspend (shotId: String, videoFile: File) -> Result<StoryboardShot>)?,
    session: ProjectStudioSessionState,
): suspend (shotId: String, videoFile: File) -> Unit = { shotId, videoFile ->
            val binder = onBindLocalShotVideo
            if (binder == null) {
                session.statusBanner = "当前环境暂未接入本地视频导入服务"
            } else {
                val lockKey = "local_video:$shotId"
                if (lockKey !in session.busyShotActions) {
                        session.busyShotActions = session.busyShotActions + lockKey
                        session.statusBanner = "正在导入本地视频到分镜..."
                        try {
                            val res = binder(shotId, videoFile)
                            session.statusBanner = res.fold(
                                onSuccess = { updated -> "已为镜 #${updated.shotIndex} 绑定本地视频！" },
                                onFailure = { err -> "导入本地视频失败：${err.message ?: "未知错误"}" }
                            )
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            session.statusBanner = "导入本地视频失败：${e.message ?: "未知错误"}"
                        } finally {
                            session.busyShotActions = session.busyShotActions - lockKey
                        }
                }
            }
        }

internal fun storyboardWiringOnApplyPrevShotLastFrame(
    onExtractPrevTailFrame: suspend (shotId: String) -> Result<StoryboardShot>,
    onApplyPrevShotLastFrame: (suspend (shotId: String) -> Result<StoryboardShot>)?,
    scope: CoroutineScope,
    session: ProjectStudioSessionState,
): (shotId: String) -> Unit = { shotId ->
            val lockKey = "prev_last_frame:$shotId"
            if (lockKey !in session.busyShotActions) {
                scope.launch {
                    session.busyShotActions = session.busyShotActions + lockKey
                    session.statusBanner = "正在承接上一镜尾帧..."
                    try {
                        val res = if (onApplyPrevShotLastFrame != null) {
                            onApplyPrevShotLastFrame(shotId)
                        } else {
                            onExtractPrevTailFrame(shotId)
                        }
                        session.statusBanner = res.fold(
                            onSuccess = { updated -> "已为镜 #${updated.shotIndex} 承接上一镜尾帧！" },
                            onFailure = { err -> "承接上镜尾帧失败：${err.message ?: "未知错误"}" }
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        session.statusBanner = "承接上镜尾帧失败：${e.message ?: "未知错误"}"
                    } finally {
                        session.busyShotActions = session.busyShotActions - lockKey
                    }
                }
            }
        }

internal fun storyboardWiringOnRestoreShotTake(
    onRestoreShotTake: (suspend (shotId: String, takePath: String) -> Result<StoryboardShot>)?,
    scope: CoroutineScope,
    session: ProjectStudioSessionState,
): (shotId: String, takePath: String) -> Unit = { shotId, takePath ->
            val restorer = onRestoreShotTake
            if (restorer == null) {
                session.statusBanner = "当前环境暂未接入历史版本恢复服务"
            } else {
                val lockKey = "restore_take:$shotId"
                if (lockKey !in session.busyShotActions) {
                    scope.launch {
                        session.busyShotActions = session.busyShotActions + lockKey
                        session.statusBanner = "正在恢复历史版本..."
                        try {
                            val res = restorer(shotId, takePath)
                            session.statusBanner = res.fold(
                                onSuccess = { updated -> "已恢复镜 #${updated.shotIndex} 历史版本！" },
                                onFailure = { err -> "恢复历史版本失败：${err.message ?: "未知错误"}" }
                            )
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            session.statusBanner = "恢复历史版本失败：${e.message ?: "未知错误"}"
                        } finally {
                            session.busyShotActions = session.busyShotActions - lockKey
                        }
                    }
                }
            }
        }

internal fun storyboardWiringOnPreviewCompiledPrompt(
    project: DramaProject,
    onPreviewCompiledPrompt: (suspend (projectId: String, shotId: String) -> Result<CompiledPromptPreview>)?,
    scope: CoroutineScope,
    session: ProjectStudioSessionState,
): (shotId: String) -> Unit = { shotId ->
            val previewer = onPreviewCompiledPrompt
            if (previewer == null) {
                session.statusBanner = "当前环境暂未接入提示词编译预览服务"
            } else {
                val lockKey = "prompt_preview:$shotId"
                if (lockKey !in session.busyShotActions) {
                    scope.launch {
                        session.busyShotActions = session.busyShotActions + lockKey
                        try {
                            val res = previewer(project.id, shotId)
                            res.fold(
                                onSuccess = { preview ->
                                    session.compiledPromptsByShot = session.compiledPromptsByShot + (shotId to preview)
                                },
                                onFailure = { err ->
                                    session.statusBanner = "获取最终提示词失败：${err.message ?: "未知错误"}"
                                }
                            )
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            session.statusBanner = "获取最终提示词失败：${e.message ?: "未知错误"}"
                        } finally {
                            session.busyShotActions = session.busyShotActions - lockKey
                        }
                    }
                }
            }
        }

internal fun storyboardWiringOnExtractShotFrameAtMs(
    wave2Actions: ProjectStudioWave2Actions,
    scope: CoroutineScope,
    session: ProjectStudioSessionState,
): (shotId: String, timestampMs: Long, setAsNextShotFirstFrame: Boolean) -> Unit = { shotId, timestampMs, setAsNextFirst ->
            val extractor = wave2Actions.onExtractShotFrameAtMs
            if (extractor == null) {
                session.statusBanner = "当前环境暂未接入精准抽帧服务"
            } else {
                val lockKey = "extract_frame:$shotId"
                if (lockKey !in session.busyShotActions) {
                    scope.launch {
                        session.busyShotActions = session.busyShotActions + lockKey
                        session.statusBanner = "正在精准抽取 ${timestampMs}ms 视频帧..."
                        try {
                            val res = extractor(shotId, timestampMs, setAsNextFirst)
                            session.statusBanner = res.fold(
                                onSuccess = { frameFile ->
                                    if (setAsNextFirst) {
                                        "已抽取帧（${frameFile.name}）并设为下镜首帧！"
                                    } else {
                                        "已精准抽取视频帧：${frameFile.name}"
                                    }
                                },
                                onFailure = { err -> "精准抽帧失败：${err.message ?: "未知错误"}" }
                            )
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            session.statusBanner = "精准抽帧失败：${e.message ?: "未知错误"}"
                        } finally {
                            session.busyShotActions = session.busyShotActions - lockKey
                        }
                    }
                }
            }
        }

internal fun storyboardWiringOnPreviewShot(
    episodeState: ProjectStudioEpisodeState,
): (shotId: String, shotNumber: Int, videoPath: String) -> Unit = { shotId, shotNumber, path ->
            episodeState.preview = StudioPreview(listOf(PreviewClip(shotId, shotNumber, path)))
        }
