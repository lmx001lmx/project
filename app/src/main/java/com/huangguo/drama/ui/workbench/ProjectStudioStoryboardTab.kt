package com.huangguo.drama.ui.workbench

import android.media.MediaPlayer
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.layout.ContentScale
import coil.compose.AsyncImage
import com.huangguo.drama.data.remote.AutoEpisodeDirector
import com.huangguo.drama.data.remote.AutoProductionProgress
import com.huangguo.drama.data.remote.AutoProductionSummary
import com.huangguo.drama.data.remote.MultiEpisodeProductionReport
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.horizontalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import com.huangguo.drama.ui.components.HuangguoIcons
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.huangguo.drama.data.BatchReplaceFieldScope
import com.huangguo.drama.data.BatchReplacePreview
import com.huangguo.drama.data.EpisodeSnapshot
import com.huangguo.drama.data.ReviewIssueTag
import com.huangguo.drama.data.ShotReviewNote
import com.huangguo.drama.data.CompiledPromptPreview
import com.huangguo.drama.data.ShotTakeRecord
import com.huangguo.drama.data.TakeCandidateInfo
import com.huangguo.drama.data.TakeCleanupReport
import com.huangguo.drama.data.TakeStorageCleaner
import com.huangguo.drama.data.local.EpisodeShotProgressRow
import com.huangguo.drama.domain.ProductionCostEstimate
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.SceneAsset
import com.huangguo.drama.domain.model.ShotTake
import com.huangguo.drama.domain.model.ShotStatus
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.domain.model.VideoModelConfig
import com.huangguo.drama.domain.model.VideoProviderType
import com.huangguo.drama.media.SfxCueType
import com.huangguo.drama.media.ShotTransitionType
import com.huangguo.drama.ui.components.MangoGradientButton
import com.huangguo.drama.ui.components.ShotStatusBadge
import com.huangguo.drama.ui.theme.HuangguoColors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

@Composable
internal fun ProjectStudioStoryboardTabHost(
    project: DramaProject,
    characters: List<CharacterAsset>,
    episodes: List<Episode>,
    allShots: List<StoryboardShot>,
    videoConfigs: List<VideoModelConfig>,
    onSaveShot: (StoryboardShot) -> Unit,
    onDeleteShot: (String) -> Unit,
    onGenerateShotVideo: suspend (String) -> Result<StoryboardShot>,
    onBatchGenerateEpisode: suspend (String) -> Pair<Int, Int>,
    onSpeakDialogue: (String) -> Unit,
    scenes: List<SceneAsset>,
    takes: List<ShotTake>,
    onGenerateKeyframe: suspend (String) -> Result<StoryboardShot> = { Result.failure(UnsupportedOperationException()) },
    onExtractPrevTailFrame: suspend (shotId: String) -> Result<StoryboardShot> = { Result.failure(UnsupportedOperationException("未配置尾帧提取")) },
    onGenerateShotAudio: suspend (String) -> Result<StoryboardShot> = { Result.failure(UnsupportedOperationException()) },
    onApplyLipSync: suspend (String) -> Result<StoryboardShot> = { Result.failure(UnsupportedOperationException()) },
    onUploadLocalImage: suspend (File) -> Result<String> = { Result.failure(UnsupportedOperationException()) },
    onAutoProduceEpisode: suspend (episodeId: String, onProgress: (AutoProductionProgress) -> Unit) -> Result<AutoProductionSummary> = { _, _ -> Result.failure(UnsupportedOperationException()) },
    onSelectShotTake: (String, ShotTake) -> Unit = { _, _ -> },
    onEnqueueBackgroundBatch: (String) -> Unit = {},
    onAutoProduceEpisodeWithOptions: (suspend (episodeId: String, enableAutoLipSync: Boolean, onProgress: (AutoProductionProgress) -> Unit) -> Result<AutoProductionSummary>)? = null,
    onReorderShot: suspend (episodeId: String, shotId: String, moveUp: Boolean) -> Boolean = { _, _, _ -> false },
    onUpdateShotSfxTransition: suspend (shotId: String, sfxCue: String, transitionType: String) -> Unit = { _, _, _ -> },
    onUpdateShotTimeline: suspend (shotId: String, trimStartMs: Long, trimEndMs: Long, audioOffsetMs: Long) -> Unit = { _, _, _, _ -> },
    onAutoProduceAllEpisodes: suspend (projectId: String, burnSubtitles: Boolean, enableAutoLipSync: Boolean, onProgress: (AutoProductionProgress) -> Unit) -> Result<MultiEpisodeProductionReport> = { _, _, _, _ -> Result.failure(UnsupportedOperationException("未配置全剧多集连产")) },
    onUpdateShotLastFrame: suspend (shotId: String, lastFrameUrl: String) -> Unit = { _, _ -> },
    onEnqueueBackgroundProduction: (episodeId: String) -> String = { "" },
    onEstimateEpisodeCost: (suspend (episodeId: String) -> ProductionCostEstimate)? = null,
    onRetryFailedShots: (suspend (episodeId: String) -> Result<Int>)? = null,
    onInsertStoryboardShot: (suspend (episodeId: String, afterShotNumber: Int?, narration: String, dialogue: String, visualPrompt: String) -> Result<StoryboardShot>)? = null,
    onUpdateShotAssetBindings: (suspend (shotId: String, characterIds: List<String>, sceneId: String) -> StoryboardShot?)? = null,
    lockedShotIds: Set<String>,
    onToggleShotLocked: (suspend (shotId: String) -> Boolean)? = null,
    onDuplicateShot: (suspend (shotId: String) -> Result<StoryboardShot>)? = null,
    onBindLocalShotVideo: (suspend (shotId: String, videoFile: File) -> Result<StoryboardShot>)? = null,
    onApplyPrevShotLastFrame: (suspend (shotId: String) -> Result<StoryboardShot>)? = null,
    onListShotTakes: ((shotId: String) -> List<ShotTakeRecord>)? = null,
    onRestoreShotTake: (suspend (shotId: String, takePath: String) -> Result<StoryboardShot>)? = null,
    onPreviewCompiledPrompt: (suspend (projectId: String, shotId: String) -> Result<CompiledPromptPreview>)? = null,
    episodeProgressById: Map<String, EpisodeShotProgressRow>,
    wave2Actions: ProjectStudioWave2Actions,
    wave3Actions: ProjectStudioWave3Actions = ProjectStudioWave3Actions(),
    scope: CoroutineScope,
    session: ProjectStudioSessionState,
    episodeState: ProjectStudioEpisodeState,
    selectedEpisodeId: String,
    selectEpisode: (String) -> Unit,
    wave8Actions: StudioWave8Actions = StudioWave8Actions.noop(),
    highlightShotId: String? = null,
    onConsumedHighlightShot: () -> Unit = {}
) {
    StoryboardPipelineTab(
        project = project,
        episodes = episodes,
        selectedEpisodeId = selectedEpisodeId,
        onSelectEpisode = selectEpisode,
        episodeProgressById = episodeProgressById,
        shots = allShots.filter { it.episodeId == selectedEpisodeId }.sortedBy { it.shotIndex },
        characters = characters,
        videoConfigs = videoConfigs,
        busyShotActions = session.busyShotActions,
        onSaveShot = onSaveShot,
        onDeleteShot = onDeleteShot,
        onGenerateShot = { shotId ->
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
        },
        isBatchGenerating = session.isBatchGenerating,
        onBatchGenerate = { epId ->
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
        },
        takes = takes,
        onGenerateKeyframe = { shotId ->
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
        },
        onExtractPrevTailFrame = { shotId ->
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
        },
        onGenerateShotAudio = { shotId ->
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
        },
        onSelectTake = onSelectShotTake,
        scenes = scenes,
        onApplyLipSync = { shotId ->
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
        },
        onUploadLocalImage = onUploadLocalImage,
        onAutoProduceEpisode = { epId, enableAutoLipSync ->
            if (!session.isBatchGenerating) {
                scope.launch {
                    session.isBatchGenerating = true
                    try {
                        val progressCb: (AutoProductionProgress) -> Unit = { prog ->
                            scope.launch {
                                session.statusBanner = "[${prog.currentStep}/${prog.totalSteps}] ${prog.stage}"
                            }
                        }
                        val res = if (onAutoProduceEpisodeWithOptions != null) {
                            onAutoProduceEpisodeWithOptions(epId, enableAutoLipSync, progressCb)
                        } else {
                            onAutoProduceEpisode(epId, progressCb)
                        }
                        session.statusBanner = res.fold(
                            onSuccess = { s ->
                                "一键全自动制片完成：成片 ${s.videosSucceeded}/${s.totalShots} 镜，配音 ${s.audioGenerated} 镜" +
                                    if (!s.exportedVideoPath.isNullOrBlank()) "，已导出单集MP4！" else ""
                            },
                            onFailure = { "全自动制片失败：${it.message}" }
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        session.statusBanner = "全自动制片失败：${e.message}"
                    } finally {
                        session.isBatchGenerating = false
                    }
                }
            }
        },
        onEnqueueBackgroundBatch = { epId ->
            onEnqueueBackgroundBatch(epId)
            session.statusBanner = "已加入 WorkManager 后台队列，切后台/锁屏也能继续出片！"
        },
        onEnqueueBackgroundProduction = { epId ->
            val workId = onEnqueueBackgroundProduction(epId)
            session.statusBanner = if (workId.isNotBlank()) {
                "已加入后台制片队列（任务ID：$workId），切后台/锁屏不中断！"
            } else {
                "已加入后台制片队列，切后台/锁屏不中断！"
            }
        },
        onUpdateShotLastFrame = { shotId, lastFrameUrl ->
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
        },
        isReorderingShots = session.isReorderingShots,
        onReorderShot = { epId, shotId, moveUp ->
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
        },
        onUpdateShotTimeline = { shotId, trimStartMs, trimEndMs, audioOffsetMs ->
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
        },
        onUpdateShotSfxTransition = { shotId, sfxCue, transitionType ->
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
        },
        isEstimatingCost = session.isEstimatingCost,
        productionCostEstimate = session.productionCostByEpisode[selectedEpisodeId],
        onRetryFailed = { epId ->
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
        },
        onEstimateEpisodeCost = { epId ->
            val estimator = onEstimateEpisodeCost
            if (estimator == null) {
                session.statusBanner = "未配置出片成本预估服务"
            } else if (!session.isEstimatingCost) {
                scope.launch {
                    session.isEstimatingCost = true
                    session.statusBanner = "正在核算本集出片成本与预计耗时..."
                    try {
                        val estimate = estimator(epId)
                        session.productionCostByEpisode = session.productionCostByEpisode + (epId to estimate)
                        val costLabel = formatProductionCostCny(estimate.estimatedCostCny)
                        val durationLabel = formatEstimatedDuration(estimate.estimatedDurationSeconds)
                        session.statusBanner = "出片成本预估完成（${estimate.providerLabel}）：$costLabel · 预计 $durationLabel"
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        session.statusBanner = "出片成本预估失败：${e.message}"
                    } finally {
                        session.isEstimatingCost = false
                    }
                }
            }
        },
        isAutoProducingAll = session.isAutoProducingAll,
        onAutoProduceAllEpisodes = {
            if (!session.isBatchGenerating && !session.isAutoProducingAll) {
                scope.launch {
                    session.isAutoProducingAll = true
                    session.statusBanner = "正在启动全剧多集连产..."
                    try {
                        val progressCb: (AutoProductionProgress) -> Unit = { prog ->
                            scope.launch {
                                session.statusBanner = "[${prog.currentStep}/${prog.totalSteps}] ${prog.stage}"
                            }
                        }
                        val res = onAutoProduceAllEpisodes(project.id, true, false, progressCb)
                        session.statusBanner = res.fold(
                            onSuccess = { report ->
                                "全剧多集连产完成：成功 ${report.succeededEpisodes}/${report.totalEpisodes} 集，成片 ${report.totalShotsSucceeded} 镜"
                            },
                            onFailure = { "全剧多集连产失败：${it.message}" }
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        session.statusBanner = "全剧多集连产失败：${e.message}"
                    } finally {
                        session.isAutoProducingAll = false
                    }
                }
            }
        },
        isInsertingShot = session.isInsertingShot,
        onInsertStoryboardShot = { epId, afterShotNumber, narration, dialogue, visualPrompt ->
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
        },
        onUpdateShotAssetBindings = { shotId, characterIds, sceneId ->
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
        },
        lockedShotIds = lockedShotIds,
        onToggleShotLocked = { shotId ->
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
        },
        onDuplicateShot = { shotId ->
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
        },
        onBindLocalShotVideo = { shotId, videoFile ->
            val binder = onBindLocalShotVideo
            if (binder == null) {
                runCatching { videoFile.delete() }
                session.statusBanner = "当前环境暂未接入本地视频导入服务"
            } else {
                val lockKey = "local_video:$shotId"
                if (lockKey !in session.busyShotActions) {
                    scope.launch {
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
        },
        onApplyPrevShotLastFrame = { shotId ->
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
        },
        onListShotTakes = { shotId -> onListShotTakes?.invoke(shotId) ?: emptyList() },
        onRestoreShotTake = { shotId, takePath ->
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
        },
        compiledPromptsByShot = session.compiledPromptsByShot,
        onPreviewCompiledPrompt = { shotId ->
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
        },
        episodeReviewNotes = episodeState.episodeReviewNotes,
        onAddReviewNote = { shotId, tag, comment ->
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
        },
        onToggleReviewNoteResolved = { noteId, resolved ->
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
        },
        onDeleteReviewNote = { noteId ->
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
        },
        episodeSnapshots = episodeState.episodeSnapshots,
        isSavingSnapshot = session.isSavingSnapshot,
        isRestoringSnapshot = session.isRestoringSnapshot,
        onSaveSnapshot = { label ->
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
        },
        onRestoreSnapshot = { snapshotId ->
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
        },
        onDeleteSnapshot = { snapshotId ->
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
        },
        isBatchReplacing = session.isBatchReplacing,
        batchReplacePreview = episodeState.batchReplacePreview,
        onPreviewBatchReplace = { epIdOrNull, findText, replaceText, fieldScope ->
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
        },
        onApplyBatchReplace = { epIdOrNull, findText, replaceText, fieldScope ->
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
        },
        onExtractShotFrameAtMs = { shotId, timestampMs, setAsNextFirst ->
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
        },
        onStatusMessage = { msg -> session.statusBanner = msg },
        onPreviewShot = { shotId, shotNumber, path ->
            session.previewClips = listOf(
                PreviewClip(
                    shotId = shotId,
                    shotNumber = shotNumber,
                    videoPath = path
                )
            )
            session.previewBgmPath = ""
            session.previewBgmVolume = 0f
        },
        continuityStates = wave3Actions.continuityStates,
        continuityWarningsCount = wave3Actions.continuityWarningsCount,
        continuityWarningSummary = wave3Actions.continuityWarningSummary,
        isExtractingContinuity = session.isExtractingContinuity,
        onAddContinuityState = { category, subject, description ->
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
        },
        onDeleteContinuityState = { stateId ->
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
        },
        onAutoExtractContinuity = {
            val extractor = wave3Actions.onAutoExtractContinuity
            if (extractor == null) {
                session.statusBanner = "当前环境暂未接入连续性自动抽取服务"
            } else if (!session.isExtractingContinuity && selectedEpisodeId.isNotBlank()) {
                scope.launch {
                    session.isExtractingContinuity = true
                    session.statusBanner = "正在从章节正文抽取连续性状态..."
                    try {
                        extractor(project.id, selectedEpisodeId).fold(
                            onSuccess = { count -> session.statusBanner = "已从章节自动抽取 $count 条连续性状态" },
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
        },
        promptPresets = wave3Actions.promptPresets,
        onApplyPresetToShot = { shotId, preset ->
            val applier = wave3Actions.onApplyPresetToShot
            if (applier == null) {
                session.statusBanner = "当前环境暂未接入光影预设套用服务"
            } else {
                scope.launch {
                    try {
                        applier(shotId, preset).fold(
                            onSuccess = { updated -> session.statusBanner = "已将「${preset.name}」套用至镜 #${updated.shotIndex}" },
                            onFailure = { err -> session.statusBanner = "套用预设失败：${err.message ?: "未知错误"}" }
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        session.statusBanner = "套用预设失败：${e.message ?: "未知错误"}"
                    }
                }
            }
        },
        onApplyPresetToEpisode = { preset ->
            val applier = wave3Actions.onApplyPresetToEpisode
            if (applier == null) {
                session.statusBanner = "当前环境暂未接入全集光影预设套用服务"
            } else if (selectedEpisodeId.isNotBlank()) {
                scope.launch {
                    try {
                        applier(selectedEpisodeId, preset).fold(
                            onSuccess = { count -> session.statusBanner = "已将「${preset.name}」批量套用至 $count 个未锁定镜头" },
                            onFailure = { err -> session.statusBanner = "批量套用预设失败：${err.message ?: "未知错误"}" }
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        session.statusBanner = "批量套用预设失败：${e.message ?: "未知错误"}"
                    }
                }
            }
        },
        onSaveCustomPresetFromShot = { name, category, promptSnippet ->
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
        },
        onDeleteCustomPreset = wave3Actions.onDeleteCustomPreset?.let { deleter ->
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
        },
        onLoadShotTakes = wave3Actions.onLoadShotTakes,
        onSelectFinalTake = wave3Actions.onSelectFinalTake,
        onCleanupObsoleteTakes = wave3Actions.onCleanupObsoleteTakes,
        canUndo = wave3Actions.canUndo,
        canRedo = wave3Actions.canRedo,
        undoCount = wave3Actions.undoCount,
        redoCount = wave3Actions.redoCount,
        nextUndoLabel = wave3Actions.nextUndoLabel,
        nextRedoLabel = wave3Actions.nextRedoLabel,
        onUndoShotEdit = {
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
        },
        onRedoShotEdit = {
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
        },
        promptLintSummary = wave3Actions.promptLintSummary,
        promptRiskyShotCount = wave3Actions.promptRiskyShotCount,
        promptHighRiskCount = wave3Actions.promptHighRiskCount,
        pacingScore = wave3Actions.pacingScore,
        pacingSummary = wave3Actions.pacingSummary,
        onRunPromptLint = {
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
        },
        onAutoSanitizePrompts = {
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
        },
        onAnalyzePacing = {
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
        },
        onAutoOptimizePacing = {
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
        },
        onSpeakDialogue = onSpeakDialogue,
        wave8Actions = wave8Actions,
        highlightShotId = highlightShotId,
        onConsumedHighlightShot = onConsumedHighlightShot
    )

}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun StoryboardPipelineTab(
    project: DramaProject,
    episodes: List<Episode>,
    selectedEpisodeId: String,
    onSelectEpisode: (String) -> Unit,
    episodeProgressById: Map<String, EpisodeShotProgressRow> = emptyMap(),
    shots: List<StoryboardShot>,
    characters: List<CharacterAsset>,
    videoConfigs: List<VideoModelConfig>,
    busyShotActions: Set<String>,
    onSaveShot: (StoryboardShot) -> Unit,
    onDeleteShot: (String) -> Unit,
    onGenerateShot: (String) -> Unit,
    isBatchGenerating: Boolean,
    onBatchGenerate: (String) -> Unit,
    takes: List<ShotTake>,
    scenes: List<SceneAsset>,
    onGenerateKeyframe: (String) -> Unit,
    onExtractPrevTailFrame: (String) -> Unit,
    onGenerateShotAudio: (String) -> Unit,
    onApplyLipSync: (String) -> Unit,
    onUploadLocalImage: suspend (File) -> Result<String>,
    onAutoProduceEpisode: (String, Boolean) -> Unit,
    onSelectTake: (String, ShotTake) -> Unit,
    onEnqueueBackgroundBatch: (String) -> Unit,
    onEnqueueBackgroundProduction: (String) -> Unit = {},
    onUpdateShotLastFrame: (shotId: String, lastFrameUrl: String) -> Unit = { _, _ -> },
    isReorderingShots: Boolean,
    onReorderShot: (episodeId: String, shotId: String, moveUp: Boolean) -> Unit,
    onUpdateShotTimeline: (shotId: String, trimStartMs: Long, trimEndMs: Long, audioOffsetMs: Long) -> Unit = { _, _, _, _ -> },
    onUpdateShotSfxTransition: (shotId: String, sfxCue: String, transitionType: String) -> Unit,
    isOptimizingPacing: Boolean = false,
    isEstimatingCost: Boolean = false,
    productionCostEstimate: ProductionCostEstimate? = null,
    onRetryFailed: (episodeId: String) -> Unit = {},
    onEstimateEpisodeCost: (episodeId: String) -> Unit = {},
    isAutoProducingAll: Boolean = false,
    onAutoProduceAllEpisodes: () -> Unit = {},
    isInsertingShot: Boolean = false,
    onInsertStoryboardShot: (episodeId: String, afterShotNumber: Int?, narration: String, dialogue: String, visualPrompt: String) -> Unit = { _, _, _, _, _ -> },
    onUpdateShotAssetBindings: (shotId: String, characterIds: List<String>, sceneId: String) -> Unit = { _, _, _ -> },
    lockedShotIds: Set<String> = emptySet(),
    onToggleShotLocked: (shotId: String) -> Unit = {},
    onDuplicateShot: (shotId: String) -> Unit = {},
    onBindLocalShotVideo: (shotId: String, videoFile: File) -> Unit = { _, _ -> },
    onApplyPrevShotLastFrame: (shotId: String) -> Unit = {},
    onListShotTakes: (shotId: String) -> List<ShotTakeRecord> = { emptyList() },
    onRestoreShotTake: (shotId: String, takePath: String) -> Unit = { _, _ -> },
    compiledPromptsByShot: Map<String, CompiledPromptPreview> = emptyMap(),
    onPreviewCompiledPrompt: (shotId: String) -> Unit = {},
    episodeReviewNotes: List<ShotReviewNote> = emptyList(),
    onAddReviewNote: (shotId: String, tag: ReviewIssueTag, comment: String) -> Unit = { _, _, _ -> },
    onToggleReviewNoteResolved: (noteId: String, resolved: Boolean) -> Unit = { _, _ -> },
    onDeleteReviewNote: (noteId: String) -> Unit = {},
    episodeSnapshots: List<EpisodeSnapshot> = emptyList(),
    isSavingSnapshot: Boolean = false,
    isRestoringSnapshot: Boolean = false,
    onSaveSnapshot: (label: String) -> Unit = {},
    onRestoreSnapshot: (snapshotId: String) -> Unit = {},
    onDeleteSnapshot: (snapshotId: String) -> Unit = {},
    isBatchReplacing: Boolean = false,
    batchReplacePreview: BatchReplacePreview? = null,
    onPreviewBatchReplace: (episodeIdOrNull: String?, findText: String, replaceText: String, fieldScope: BatchReplaceFieldScope) -> Unit = { _, _, _, _ -> },
    onApplyBatchReplace: (episodeIdOrNull: String?, findText: String, replaceText: String, fieldScope: BatchReplaceFieldScope) -> Unit = { _, _, _, _ -> },
    onExtractShotFrameAtMs: (shotId: String, timestampMs: Long, setAsNextShotFirstFrame: Boolean) -> Unit = { _, _, _ -> },
    continuityStates: List<ContinuityStateUiItem> = emptyList(),
    continuityWarningsCount: Int = 0,
    continuityWarningSummary: String = "",
    isExtractingContinuity: Boolean = false,
    onAddContinuityState: (ContinuityCategoryUi, String, String) -> Unit = { _, _, _ -> },
    onDeleteContinuityState: (String) -> Unit = {},
    onAutoExtractContinuity: () -> Unit = {},
    promptPresets: List<PromptPresetUiItem> = emptyList(),
    onApplyPresetToShot: (shotId: String, preset: PromptPresetUiItem) -> Unit = { _, _ -> },
    onApplyPresetToEpisode: (preset: PromptPresetUiItem) -> Unit = {},
    onSaveCustomPresetFromShot: (name: String, category: String, promptSnippet: String) -> Unit = { _, _, _ -> },
    onDeleteCustomPreset: ((presetId: String) -> Unit)? = null,
    onLoadShotTakes: (suspend (shotId: String) -> List<TakeCandidateInfo>)? = null,
    onSelectFinalTake: (suspend (shotId: String, takeId: String) -> Result<Unit>)? = null,
    onCleanupObsoleteTakes: (suspend (shotId: String, keepTakeId: String) -> Result<TakeCleanupReport>)? = null,
    canUndo: Boolean = false,
    canRedo: Boolean = false,
    undoCount: Int = 0,
    redoCount: Int = 0,
    nextUndoLabel: String = "",
    nextRedoLabel: String? = null,
    onUndoShotEdit: () -> Unit = {},
    onRedoShotEdit: () -> Unit = {},
    promptLintSummary: String = "",
    promptRiskyShotCount: Int = 0,
    promptHighRiskCount: Int = 0,
    pacingScore: Int? = null,
    pacingSummary: String = "",
    onRunPromptLint: () -> Unit = {},
    onAutoSanitizePrompts: () -> Unit = {},
    onAnalyzePacing: () -> Unit = {},
    onAutoOptimizePacing: () -> Unit = {},
    onStatusMessage: (String) -> Unit = {},
    onPreviewShot: (shotId: String, shotNumber: Int, videoPath: String) -> Unit,
    onSpeakDialogue: (String) -> Unit,
    wave8Actions: StudioWave8Actions = StudioWave8Actions.noop(),
    highlightShotId: String? = null,
    onConsumedHighlightShot: () -> Unit = {}
) {
    val currentEp = episodes.firstOrNull { it.id == selectedEpisodeId }
    var showSourceNovelText by remember(selectedEpisodeId) { mutableStateOf(false) }
    var editingShot by remember { mutableStateOf<StoryboardShot?>(null) }
    var editingLastFrameShotId by remember { mutableStateOf<String?>(null) }
    var lastFrameUrlDraft by remember { mutableStateOf("") }
    var enableAutoLipSync by remember(selectedEpisodeId) { mutableStateOf(false) }
    var showInsertShotPanel by remember(selectedEpisodeId) { mutableStateOf(false) }
    var newShotVisualPrompt by remember(selectedEpisodeId) { mutableStateOf("") }
    var newShotNarration by remember(selectedEpisodeId) { mutableStateOf("") }
    var newShotDialogue by remember(selectedEpisodeId) { mutableStateOf("") }
    var shotStatusFilter by remember(selectedEpisodeId) { mutableStateOf("ALL") }
    var wave8MultiSelectMode by remember(selectedEpisodeId) { mutableStateOf(false) }
    var wave8Selection by remember(selectedEpisodeId) { mutableStateOf(Wave8StoryboardSelectionState()) }
    var wave8Busy by remember(selectedEpisodeId) { mutableStateOf(false) }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()
    var highlightedShotId by remember(selectedEpisodeId) { mutableStateOf<String?>(null) }
    var pendingAudioShotId by remember(selectedEpisodeId) { mutableStateOf<String?>(null) }
    val shotAudioPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        val targetShotId = pendingAudioShotId
        pendingAudioShotId = null
        if (uri != null && !targetShotId.isNullOrBlank()) {
            scope.launch {
                wave8Busy = true
                var tempFile: File? = null
                try {
                    val copiedFile = withContext(Dispatchers.IO) {
                        val ext = inferAudioExtensionFromMimeType(context.contentResolver.getType(uri))
                        val out = File(context.cacheDir, "shot_audio_${System.currentTimeMillis()}$ext")
                        tempFile = out
                        context.contentResolver.openInputStream(uri)?.use { input ->
                            out.outputStream().use { output -> input.copyTo(output) }
                        }
                        out
                    }
                    wave8Actions.onImportShotAudio(targetShotId, copiedFile)
                        .onSuccess { onStatusMessage("已为该分镜导入自定义音频") }
                        .onFailure { onStatusMessage("导入音频失败：${it.message ?: "未知错误"}") }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    onStatusMessage("导入音频失败：${e.message ?: "未知错误"}")
                } finally {
                    runCatching { tempFile?.delete() }
                    wave8Busy = false
                }
            }
        }
    }
    var expandedTakesShotId by remember(selectedEpisodeId) { mutableStateOf<String?>(null) }
    var expandedPromptShotId by remember(selectedEpisodeId) { mutableStateOf<String?>(null) }
    var showSnapshotsPanel by remember(selectedEpisodeId) { mutableStateOf(false) }
    var snapshotLabelDraft by remember(selectedEpisodeId) { mutableStateOf("") }
    var showBatchReplacePanel by remember(selectedEpisodeId) { mutableStateOf(false) }
    var batchFindText by remember(selectedEpisodeId) { mutableStateOf("") }
    var batchReplaceText by remember(selectedEpisodeId) { mutableStateOf("") }
    var batchReplaceScope by remember(selectedEpisodeId) { mutableStateOf(BatchReplaceFieldScope.ALL) }
    var batchReplaceWholeBook by remember(selectedEpisodeId) { mutableStateOf(false) }
    var expandedReviewShotId by remember(selectedEpisodeId) { mutableStateOf<String?>(null) }
    var reviewNoteTagDraft by remember(selectedEpisodeId) { mutableStateOf(ReviewIssueTag.entries.first()) }
    var reviewNoteCommentDraft by remember(selectedEpisodeId) { mutableStateOf("") }
    var expandedExtractFrameShotId by remember(selectedEpisodeId) { mutableStateOf<String?>(null) }
    var extractFrameMsDraft by remember(selectedEpisodeId) { mutableStateOf("1500") }
    var playingAudioShotId by remember { mutableStateOf<String?>(null) }
    var shotAudioPlayer by remember { mutableStateOf<MediaPlayer?>(null) }
    var pendingVideoShotId by remember { mutableStateOf<String?>(null) }
    var isCopyingShotVideo by remember { mutableStateOf(false) }
    var abCompareShot by remember(selectedEpisodeId) { mutableStateOf<StoryboardShot?>(null) }
    var abCompareCandidates by remember(selectedEpisodeId) { mutableStateOf<List<TakeCandidateInfo>>(emptyList()) }
    var isLoadingAbTakes by remember(selectedEpisodeId) { mutableStateOf(false) }
    var selectedPresetShotId by remember(selectedEpisodeId) { mutableStateOf(shots.firstOrNull()?.id) }
    val clipboardManager = LocalClipboardManager.current

    fun stopShotAudioPlayback() {
        runCatching {
            shotAudioPlayer?.stop()
            shotAudioPlayer?.release()
        }
        shotAudioPlayer = null
        playingAudioShotId = null
    }

    DisposableEffect(Unit) {
        onDispose {
            runCatching { shotAudioPlayer?.release() }
            shotAudioPlayer = null
            playingAudioShotId = null
        }
    }

    val shotVideoPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        val targetShotId = pendingVideoShotId
        pendingVideoShotId = null
        if (uri != null && targetShotId != null && !isCopyingShotVideo) {
            scope.launch {
                isCopyingShotVideo = true
                try {
                    val copied = withContext(Dispatchers.IO) {
                        val dest = File(context.cacheDir, "local_shot_${targetShotId}_${System.currentTimeMillis()}.mp4")
                        val ok = runCatching {
                            context.contentResolver.openInputStream(uri)?.use { input ->
                                dest.outputStream().use { out -> input.copyTo(out) }
                            } != null
                        }.getOrDefault(false)
                        if (ok && dest.exists() && dest.length() > 0L) {
                            dest
                        } else {
                            runCatching { dest.delete() }
                            null
                        }
                    }
                    if (copied != null) {
                        onBindLocalShotVideo(targetShotId, copied)
                    } else {
                        onStatusMessage("读取本地视频文件失败")
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    onStatusMessage("读取本地视频文件失败：${e.message ?: "未知错误"}")
                } finally {
                    isCopyingShotVideo = false
                }
            }
        }
    }

    val unresolvedReviewShotIds = remember(episodeReviewNotes) {
        episodeReviewNotes.filter { !it.resolved }.map { it.shotId }.toSet()
    }
    val filteredShots = remember(shots, shotStatusFilter, lockedShotIds, unresolvedReviewShotIds) {
        when (shotStatusFilter) {
            "PENDING" -> shots.filter { it.status != ShotStatus.COMPLETED }
            "FAILED" -> shots.filter { it.status == ShotStatus.FAILED }
            "LOCKED" -> shots.filter { it.id in lockedShotIds }
            "NEEDS_REVIEW" -> shots.filter { it.id in unresolvedReviewShotIds }
            else -> shots
        }
    }

    LaunchedEffect(highlightedShotId) {
        val activeId = highlightedShotId ?: return@LaunchedEffect
        delay(2500L)
        if (highlightedShotId == activeId) {
            highlightedShotId = null
        }
    }

    LaunchedEffect(highlightShotId, shots) {
        val targetId = highlightShotId ?: return@LaunchedEffect
        if (shots.none { it.id == targetId }) return@LaunchedEffect

        val wasFilteredOut = filteredShots.none { it.id == targetId }
        val effectiveShots = if (wasFilteredOut) {
            shotStatusFilter = "ALL"
            shots
        } else {
            filteredShots
        }
        val shotPos = effectiveShots.indexOfFirst { it.id == targetId }
        if (shotPos >= 0) {
            var headerCount = 0
            if (episodes.isNotEmpty()) {
                headerCount += 2
                if (showSnapshotsPanel) headerCount += 1
                if (showBatchReplacePanel) headerCount += 1
            }
            if (currentEp != null) headerCount += 1
            if (currentEp != null && currentEp.sourceNovelText.isNotBlank()) headerCount += 1
            if (selectedEpisodeId.isNotBlank()) headerCount += 1
            if (shots.isNotEmpty()) headerCount += 1

            highlightedShotId = targetId
            if (wasFilteredOut) {
                delay(50L)
            }
            runCatching {
                listState.animateScrollToItem(headerCount + shotPos)
            }
            onConsumedHighlightShot()
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Episode Picker Strip + Quick Search + Jump to First Unexported
        if (episodes.isNotEmpty()) {
            item(key = "episode_quick_nav_sb") {
                EpisodeQuickNavigatorBar(
                    episodes = episodes,
                    selectedEpisodeId = selectedEpisodeId,
                    onSelectEpisode = onSelectEpisode,
                    onStatusMessage = onStatusMessage,
                    episodeProgressById = episodeProgressById
                )
            }
            item(key = "shot_status_filter_row") {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    listOf(
                        "ALL" to "全部",
                        "PENDING" to "待出片",
                        "FAILED" to "失败",
                        "LOCKED" to "已锁定",
                        "NEEDS_REVIEW" to "仅看待返修 (${unresolvedReviewShotIds.size})"
                    ).forEach { (filterKey, filterLabel) ->
                        ChipButton(
                            label = filterLabel,
                            selected = shotStatusFilter == filterKey
                        ) {
                            shotStatusFilter = filterKey
                        }
                    }
                    ChipButton(
                        label = "历史快照",
                        selected = showSnapshotsPanel
                    ) {
                        showSnapshotsPanel = !showSnapshotsPanel
                    }
                    ChipButton(
                        label = "批量替换",
                        selected = showBatchReplacePanel
                    ) {
                        showBatchReplacePanel = !showBatchReplacePanel
                    }
                }
            }
            if (showSnapshotsPanel) {
                item(key = "episode_snapshots_panel") {
                    EpisodeSnapshotsPanel(
                        selectedEpisodeId = selectedEpisodeId,
                        episodeSnapshots = episodeSnapshots,
                        snapshotLabelDraft = snapshotLabelDraft,
                        onSnapshotLabelDraftChange = { snapshotLabelDraft = it },
                        isSavingSnapshot = isSavingSnapshot,
                        isRestoringSnapshot = isRestoringSnapshot,
                        onSaveSnapshot = onSaveSnapshot,
                        onRestoreSnapshot = onRestoreSnapshot,
                        onDeleteSnapshot = onDeleteSnapshot
                    )
                }
            }
            if (showBatchReplacePanel) {
                item(key = "batch_replace_panel") {
                    BatchReplacePanel(
                        selectedEpisodeId = selectedEpisodeId,
                        batchFindText = batchFindText,
                        onBatchFindTextChange = { batchFindText = it },
                        batchReplaceText = batchReplaceText,
                        onBatchReplaceTextChange = { batchReplaceText = it },
                        batchReplaceScope = batchReplaceScope,
                        onBatchReplaceScopeChange = { batchReplaceScope = it },
                        batchReplaceWholeBook = batchReplaceWholeBook,
                        onBatchReplaceWholeBookChange = { batchReplaceWholeBook = it },
                        isBatchReplacing = isBatchReplacing,
                        batchReplacePreview = batchReplacePreview,
                        onPreviewBatchReplace = onPreviewBatchReplace,
                        onApplyBatchReplace = onApplyBatchReplace
                    )
                }
            }
        }

        if (currentEp != null) {
            item(key = "wave5_undo_redo_bar_${currentEp.id}") {
                StoryboardUndoRedoBar(
                    canUndo = canUndo,
                    canRedo = canRedo,
                    undoCount = undoCount,
                    redoCount = redoCount,
                    nextUndoLabel = nextUndoLabel,
                    nextRedoLabel = nextRedoLabel,
                    onUndo = onUndoShotEdit,
                    onRedo = onRedoShotEdit
                )
            }
        }

        if (currentEp != null && currentEp.sourceNovelText.isNotBlank()) {
            item(key = "source_novel_preview_${currentEp.id}") {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(HuangguoColors.SurfaceCard)
                        .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(14.dp))
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { showSourceNovelText = !showSourceNovelText },
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "原著原文对照（${currentEp.sourceNovelText.length}字）",
                            color = HuangguoColors.TextPrimary,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = if (showSourceNovelText) "收起原文" else "展开对照",
                            color = HuangguoColors.MangoGold,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                    if (showSourceNovelText) {
                        Text(
                            text = currentEp.sourceNovelText,
                            color = HuangguoColors.TextSecondary,
                            fontSize = 12.sp,
                            lineHeight = 18.sp,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(HuangguoColors.InsetSurface)
                                .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(10.dp))
                                .padding(10.dp)
                        )
                    }
                }
            }
        }

        // Batch Actions
        if (selectedEpisodeId.isNotBlank()) {
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    val epProgress = episodeProgressById[selectedEpisodeId]
                    val displayTotalShots = epProgress?.totalShots ?: shots.size
                    MangoGradientButton(
                        text = if (isBatchGenerating) "批量生成中..." else "一键生成本集 (${displayTotalShots}镜)",
                        enabled = !isBatchGenerating && displayTotalShots > 0,
                        onClick = { onBatchGenerate(selectedEpisodeId) },
                        icon = {
                            Icon(
                                imageVector = HuangguoIcons.AutoAwesome,
                                contentDescription = null,
                                tint = Color.White,
                                modifier = Modifier.size(17.dp)
                            )
                        },
                        modifier = Modifier.weight(1f)
                    )
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(14.dp))
                            .background(HuangguoColors.SurfaceCard)
                            .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(14.dp))
                            .clickable {
                                val nextIndex = (shots.maxOfOrNull { it.shotIndex } ?: 0) + 1
                                editingShot = StoryboardShot(
                                    id = "shot_${UUID.randomUUID().toString().take(8)}",
                                    episodeId = selectedEpisodeId,
                                    projectId = project.id,
                                    shotIndex = nextIndex,
                                    visualPrompt = "",
                                    dialogue = "",
                                    providerId = project.defaultProviderId
                                )
                            }
                            .padding(horizontal = 14.dp, vertical = 11.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(Icons.Rounded.Add, contentDescription = null, tint = HuangguoColors.MangoGold, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("加镜头", color = HuangguoColors.TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
                Spacer(modifier = Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    ChipButton(
                        label = if (showInsertShotPanel) "收起新增分镜" else "+ 新增分镜",
                        selected = showInsertShotPanel,
                        enabled = !isInsertingShot
                    ) {
                        showInsertShotPanel = !showInsertShotPanel
                    }
                    val failedShotCountInline = episodeProgressById[selectedEpisodeId]?.failedShots ?: shots.count { it.status == ShotStatus.FAILED }
                    if (failedShotCountInline > 0) {
                        ChipButton(
                            label = if (isBatchGenerating) "重试中..." else "重试失败分镜 ($failedShotCountInline)",
                            selected = true,
                            enabled = !isBatchGenerating
                        ) { onRetryFailed(selectedEpisodeId) }
                    }
                }
                if (showInsertShotPanel) {
                    Spacer(modifier = Modifier.height(8.dp))
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(HuangguoColors.SurfaceCard)
                            .border(1.dp, HuangguoColors.MangoGold.copy(alpha = 0.45f), RoundedCornerShape(12.dp))
                            .padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = "快速新增分镜（追加至本集末尾）",
                            color = HuangguoColors.TextPrimary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold
                        )
                        OutlinedTextField(
                            value = newShotVisualPrompt,
                            onValueChange = { newShotVisualPrompt = it },
                            label = { Text("画面提示词 (Visual Prompt)") },
                            minLines = 2,
                            colors = studioFieldColors(),
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            value = newShotNarration,
                            onValueChange = { newShotNarration = it },
                            label = { Text("旁白 (选填)") },
                            singleLine = true,
                            colors = studioFieldColors(),
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            value = newShotDialogue,
                            onValueChange = { newShotDialogue = it },
                            label = { Text("角色对白 (选填)") },
                            singleLine = true,
                            colors = studioFieldColors(),
                            modifier = Modifier.fillMaxWidth()
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            TextButton(
                                enabled = !isInsertingShot,
                                onClick = { showInsertShotPanel = false }
                            ) {
                                Text("取消", color = HuangguoColors.TextSecondary, fontSize = 12.sp)
                            }
                            Spacer(modifier = Modifier.width(6.dp))
                            ChipButton(
                                label = if (isInsertingShot) "新增中..." else "确认新增分镜",
                                selected = true,
                                enabled = !isInsertingShot
                            ) {
                                val afterShot = shots.maxOfOrNull { it.shotIndex }
                                val promptText = newShotVisualPrompt.trim().ifBlank { "16:9 电影级实拍中景镜头，自然光影" }
                                val narrationText = newShotNarration.trim()
                                val dialogueText = newShotDialogue.trim()
                                newShotVisualPrompt = ""
                                newShotNarration = ""
                                newShotDialogue = ""
                                showInsertShotPanel = false
                                onInsertStoryboardShot(
                                    selectedEpisodeId,
                                    afterShot,
                                    narrationText,
                                    dialogueText,
                                    promptText
                                )
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(8.dp))
                val defaultProvider = remember(project.defaultProviderId) {
                    VideoProviderType.entries.firstOrNull { it.id == project.defaultProviderId }
                        ?: VideoProviderType.LOCAL_DEMO
                }
                val costEstimate = remember(shots, project.defaultProviderId, enableAutoLipSync) {
                    AutoEpisodeDirector.estimateEpisodeCost(
                        shots = shots,
                        videoProvider = defaultProvider,
                        enableLipSync = enableAutoLipSync
                    )
                }
                if (currentEp != null && (shots.isNotEmpty() || productionCostEstimate != null)) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(HuangguoColors.InsetSurface)
                            .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(10.dp))
                            .padding(horizontal = 12.dp, vertical = 7.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                Text(
                                    text = "预算预估：${costEstimate.shotCount}镜 / ${costEstimate.totalDurationSeconds}s · 约 ¥${String.format(Locale.US, "%.2f", costEstimate.estimatedCostCny)} · 预计 ${costEstimate.estimatedMinutes} 分钟",
                                    color = HuangguoColors.WarningInk,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                                if (productionCostEstimate == null && costEstimate.breakdown.isNotBlank()) {
                                    Text(
                                        text = costEstimate.breakdown,
                                        color = HuangguoColors.TextMuted,
                                        fontSize = 10.sp,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                            ChipButton(
                                label = if (isEstimatingCost) "预估中..." else "预估出片成本",
                                selected = productionCostEstimate != null,
                                enabled = !isEstimatingCost
                            ) {
                                onEstimateEpisodeCost(currentEp.id)
                            }
                        }
                        if (productionCostEstimate != null) {
                            val formattedCost = formatProductionCostCny(productionCostEstimate.estimatedCostCny)
                            val formattedDuration = formatEstimatedDuration(productionCostEstimate.estimatedDurationSeconds)
                            Text(
                                text = "${productionCostEstimate.providerLabel} · 预估费用 $formattedCost · 预计耗时 $formattedDuration",
                                color = HuangguoColors.MangoGold,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold
                            )
                            val lipSyncSuffix = if (productionCostEstimate.estimatedLipSyncShots > 0) {
                                " · 对口型 ${productionCostEstimate.estimatedLipSyncShots} 镜"
                            } else {
                                ""
                            }
                            Text(
                                text = "待生成 ${productionCostEstimate.pendingVideoShots}/${productionCostEstimate.shotCount} 镜 (${productionCostEstimate.totalVideoSeconds}s) · 生图 ${productionCostEstimate.estimatedImageCalls} 次 · 配音 ${productionCostEstimate.estimatedTtsChars} 字$lipSyncSuffix",
                                color = HuangguoColors.TextSecondary,
                                fontSize = 10.sp
                            )
                            productionCostEstimate.breakdown.forEach { detailLine ->
                                Text(
                                    text = "• $detailLine",
                                    color = HuangguoColors.TextMuted,
                                    fontSize = 10.sp
                                )
                            }
                        }
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                }
Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(10.dp))
                            .background(HuangguoColors.AccentSoftBg)
                            .border(1.dp, HuangguoColors.MangoGold.copy(alpha = 0.55f), RoundedCornerShape(10.dp))
                            .clickable(enabled = !isBatchGenerating && shots.isNotEmpty()) {
                                onAutoProduceEpisode(selectedEpisodeId, enableAutoLipSync)
                            }
                            .padding(horizontal = 12.dp, vertical = 9.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = if (isBatchGenerating) "全自动导演制片中..." else "一键全自动拍完本集 (配音→首尾帧→出片→质检→成片)",
                            color = HuangguoColors.MangoGold,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.ExtraBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    ChipButton(
                        label = if (isAutoProducingAll) "全剧连产中..." else "全剧多集连产",
                        selected = !isAutoProducingAll,
                        enabled = !isBatchGenerating && !isAutoProducingAll && episodes.isNotEmpty()
                    ) {
                        onAutoProduceAllEpisodes()
                    }
                    ChipButton(
                        label = "后台挂起制片",
                        selected = false,
                        enabled = currentEp != null
                    ) {
                        currentEp?.let { ep -> onEnqueueBackgroundProduction(ep.id) }
                    }
                }
                Spacer(modifier = Modifier.height(6.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    ChipButton(
                        label = if (enableAutoLipSync) "自动对口型：开" else "自动对口型：关",
                        selected = enableAutoLipSync,
                        enabled = !isBatchGenerating
                    ) { enableAutoLipSync = !enableAutoLipSync }
                    if (enableAutoLipSync) {
                        Text(
                            text = "自动为近景/特写台词镜触发口型同步",
                            color = HuangguoColors.WarningInk,
                            fontSize = 11.sp,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
                Spacer(modifier = Modifier.height(6.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(if (shots.isNotEmpty()) HuangguoColors.InfoSoftBg else HuangguoColors.SurfaceElevated)
                        .clickable(enabled = shots.isNotEmpty()) { onEnqueueBackgroundBatch(selectedEpisodeId) }
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "后台持久化队列出片 (WorkManager · 切后台/锁屏不中断)",
                        color = HuangguoColors.SkyProcessing,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }

        if (episodes.isEmpty()) {
            item(key = "empty_episodes_sb") {
                Text(
                    text = "暂无剧集，请先前往「剧本拆解」生成分集与分镜",
                    color = HuangguoColors.TextMuted,
                    fontSize = 13.sp,
                    modifier = Modifier.padding(vertical = 24.dp)
                )
            }
        } else if (shots.isEmpty()) {
            item(key = "empty_shots_sb") {
                Text(
                    text = "本集暂无分镜，点击上方「加镜头」添加分镜脚本",
                    color = HuangguoColors.TextMuted,
                    fontSize = 13.sp,
                    modifier = Modifier.padding(vertical = 24.dp)
                )
            }
        } else if (filteredShots.isEmpty()) {
            item(key = "empty_filtered_shots_sb") {
                Text(
                    text = "当前筛选条件下暂无分镜",
                    color = HuangguoColors.TextMuted,
                    fontSize = 13.sp,
                    modifier = Modifier.padding(vertical = 16.dp)
                )
            }
        }

        if (shots.isNotEmpty()) {
            item(key = "wave8_batch_controls_bar") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        ChipButton(
                            label = if (wave8MultiSelectMode) "退出批量多选" else "批量多选管理",
                            selected = wave8MultiSelectMode
                        ) {
                            val nextMode = !wave8MultiSelectMode
                            wave8MultiSelectMode = nextMode
                            wave8Selection = if (nextMode) {
                                wave8Selection.enterSelectionMode()
                            } else {
                                wave8Selection.exitSelectionMode()
                            }
                        }
                        if (wave8MultiSelectMode) {
                            Text(
                                text = "已选 ${wave8Selection.selectionCount}/${shots.size} 镜",
                                color = HuangguoColors.TextMuted,
                                fontSize = 11.sp
                            )
                        }
                    }
                    if (wave8MultiSelectMode) {
                        Wave8StoryboardBatchBar(
                            selectionState = wave8Selection,
                            allShotIds = filteredShots.map { it.id },
                            onSelectAll = { wave8Selection = wave8Selection.selectAll(filteredShots.map { it.id }) },
                            onClearSelection = { wave8Selection = wave8Selection.clear() },
                            onBatchLock = { ids, locked ->
                                scope.launch {
                                    wave8Busy = true
                                    try {
                                        wave8Actions.onBatchLockShots(ids, locked)
                                            .onSuccess { n -> onStatusMessage(if (locked) "已批量锁定 $n 个分镜" else "已批量解锁 $n 个分镜") }
                                            .onFailure { onStatusMessage("批量锁定失败：${it.message ?: "未知错误"}") }
                                    } finally { wave8Busy = false }
                                }
                            },
                            onBatchChangeProvider = { ids, providerId ->
                                scope.launch {
                                    wave8Busy = true
                                    try {
                                        val modelName = videoConfigs.firstOrNull { it.providerType.id == providerId }?.modelName.orEmpty()
                                        wave8Actions.onBatchChangeProvider(selectedEpisodeId, ids, providerId, modelName)
                                            .onSuccess { n -> onStatusMessage("已将 $n 个分镜切换至 $providerId") }
                                            .onFailure { onStatusMessage("批量切换厂商失败：${it.message ?: "未知错误"}") }
                                    } finally { wave8Busy = false }
                                }
                            },
                            onBatchChangeDuration = { ids, durationSec ->
                                scope.launch {
                                    wave8Busy = true
                                    try {
                                        wave8Actions.onBatchChangeDuration(selectedEpisodeId, ids, durationSec)
                                            .onSuccess { n -> onStatusMessage("已将 $n 个分镜时长设为 ${durationSec}s") }
                                            .onFailure { onStatusMessage("批量改时长失败：${it.message ?: "未知错误"}") }
                                    } finally { wave8Busy = false }
                                }
                            },
                            onBatchDelete = { ids ->
                                scope.launch {
                                    wave8Busy = true
                                    try {
                                        wave8Actions.onBatchDeleteShots(selectedEpisodeId, ids)
                                            .onSuccess { n ->
                                                wave8Selection = wave8Selection.clear()
                                                onStatusMessage("已批量删除 $n 个分镜")
                                            }
                                            .onFailure { onStatusMessage("批量删除失败：${it.message ?: "未知错误"}") }
                                    } finally { wave8Busy = false }
                                }
                            },
                            lockedShotIds = lockedShotIds,
                            isBusy = wave8Busy,
                            onExitSelectionMode = {
                                wave8MultiSelectMode = false
                                wave8Selection = wave8Selection.exitSelectionMode()
                            }
                        )
                    }
                }
            }
        }

                itemsIndexed(filteredShots, key = { _, it -> it.id }) { _, shot ->
            val fullIndex = shots.indexOfFirst { it.id == shot.id }
            val providerCfg = videoConfigs.firstOrNull { it.providerType.id == shot.providerId }
            val providerBadge = providerCfg?.providerType?.shortBadge ?: shot.providerId
            val isBusy = shot.status in listOf(ShotStatus.SUBMITTING, ShotStatus.POLLING, ShotStatus.DOWNLOADING) ||
                "video:${shot.id}" in busyShotActions
            val canMoveUp = fullIndex > 0
            val canMoveDown = fullIndex in 0 until shots.lastIndex

            val isHighlighted = highlightedShotId == shot.id
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(HuangguoColors.SurfaceCard)
                    .border(
                        width = if (isHighlighted) 2.dp else 1.dp,
                        color = if (isHighlighted) HuangguoColors.MangoGold else HuangguoColors.BorderSubtle,
                        shape = RoundedCornerShape(16.dp)
                    )
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        modifier = Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = "镜 #${shot.shotIndex}",
                            color = HuangguoColors.MangoGold,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.ExtraBold
                        )
                        Text(
                            text = "${shot.scale.label} · ${shot.cameraMovement.label} · ${shot.durationSeconds}s",
                            color = HuangguoColors.TextSecondary,
                            fontSize = 11.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        ChipButton(
                            label = "上移",
                            selected = false,
                            enabled = canMoveUp && !isReorderingShots
                        ) {
                            onReorderShot(selectedEpisodeId, shot.id, true)
                        }
                        ChipButton(
                            label = "下移",
                            selected = false,
                            enabled = canMoveDown && !isReorderingShots
                        ) {
                            onReorderShot(selectedEpisodeId, shot.id, false)
                        }
                        ShotStatusBadge(status = shot.status, progressPercent = shot.progressPercent)
                    }
                }

                val isShotLocked = shot.id in lockedShotIds
                val isLockBusy = "lock:${shot.id}" in busyShotActions
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    ChipButton(
                        label = if (isShotLocked) "已定稿锁定" else "锁定定稿",
                        selected = isShotLocked,
                        enabled = !isLockBusy
                    ) {
                        onToggleShotLocked(shot.id)
                    }
                    if (isShotLocked) {
                        Text(
                            text = "已保护，批量重生成时跳过",
                            color = HuangguoColors.MangoGold,
                            fontSize = 10.sp
                        )
                    }
                }
                val shotReviewNotes = episodeReviewNotes.filter { it.shotId == shot.id }
                val unresolvedShotNotes = shotReviewNotes.filter { !it.resolved }
                if (unresolvedShotNotes.isNotEmpty()) {
                    val primaryNote = unresolvedShotNotes.first()
                    val countSuffix = if (unresolvedShotNotes.size > 1) " 等${unresolvedShotNotes.size}条" else ""
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(HuangguoColors.ErrorSoftBg)
                            .border(1.dp, HuangguoColors.CrimsonHot.copy(alpha = 0.28f), RoundedCornerShape(8.dp))
                            .clickable {
                                expandedReviewShotId = if (expandedReviewShotId == shot.id) null else shot.id
                            }
                            .padding(horizontal = 8.dp, vertical = 5.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "待返修 · ${primaryNote.tag.label}$countSuffix：${primaryNote.comment}",
                            color = HuangguoColors.ErrorInk,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }

                if (isBusy) {
                    LinearProgressIndicator(
                        progress = { (shot.progressPercent / 100f).coerceIn(0.05f, 1f) },
                        color = HuangguoColors.MangoGold,
                        trackColor = HuangguoColors.SurfaceElevated,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(4.dp)
                            .clip(RoundedCornerShape(2.dp))
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.Top
                ) {
                    val kfExists = shot.keyframeLocalPath.isNotBlank() && File(shot.keyframeLocalPath).exists()
                    if (kfExists) {
                        AsyncImage(
                            model = File(shot.keyframeLocalPath),
                            contentDescription = "首帧图预览",
                            contentScale = ContentScale.Crop,
                            modifier = Modifier
                                .width(56.dp)
                                .height(96.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .border(1.dp, HuangguoColors.MangoGold.copy(alpha = 0.4f), RoundedCornerShape(8.dp))
                        )
                    }
                    Text(
                        text = shot.visualPrompt,
                        color = HuangguoColors.TextPrimary,
                        fontSize = 13.sp,
                        lineHeight = 18.sp,
                        modifier = Modifier.weight(1f)
                    )
                }
                if (shot.narration.isNotBlank()) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(HuangguoColors.InsetSurface)
                            .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(8.dp))
                            .padding(horizontal = 10.dp, vertical = 6.dp)
                    ) {
                        Text(
                            text = "旁白",
                            color = HuangguoColors.SkyProcessing,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier
                                .clip(RoundedCornerShape(5.dp))
                                .background(HuangguoColors.InfoSoftBg)
                                .padding(horizontal = 5.dp, vertical = 2.dp)
                        )
                        Text(
                            text = shot.narration,
                            color = HuangguoColors.TextSecondary,
                            fontSize = 12.sp,
                            lineHeight = 17.sp,
                            modifier = Modifier.weight(1f)
                        )
                        IconButton(
                            onClick = { onSpeakDialogue(shot.narration) }
                        ) {
                            Icon(
                                imageVector = HuangguoIcons.RecordVoiceOver,
                                contentDescription = "试听旁白",
                                tint = HuangguoColors.SkyProcessing,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }
                if (shot.dialogue.isNotBlank()) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(HuangguoColors.SurfaceDark)
                            .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(8.dp))
                            .padding(horizontal = 10.dp, vertical = 6.dp)
                    ) {
                        Text(
                            text = "台词",
                            color = HuangguoColors.WarningInk,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier
                                .clip(RoundedCornerShape(5.dp))
                                .background(HuangguoColors.WarningSoftBg)
                                .padding(horizontal = 5.dp, vertical = 2.dp)
                        )
                        Text(
                            text = shot.dialogue,
                            color = HuangguoColors.WarningInk,
                            fontSize = 12.sp,
                            modifier = Modifier.weight(1f)
                        )
                        IconButton(
                            onClick = { onSpeakDialogue(shot.dialogue) }
                        ) {
                            Icon(
                                imageVector = HuangguoIcons.RecordVoiceOver,
                                contentDescription = "试听台词",
                                tint = HuangguoColors.MangoGold,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }

                // Inline provider selector row
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(VideoProviderType.entries, key = { it.id }) { p ->
                        val active = shot.providerId == p.id
                        val cfg = videoConfigs.firstOrNull { it.providerType == p }
                        val ready = cfg?.isReadyForRemote() == true
                        Text(
                            text = if (ready) p.shortBadge else "${p.shortBadge}(未配Key)",
                            color = when {
                                active -> Color.White
                                ready -> HuangguoColors.TextSecondary
                                else -> HuangguoColors.TextMuted
                            },
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .background(if (active) HuangguoColors.MangoGold else HuangguoColors.SurfaceElevated)
                                .clickable { onSaveShot(shot.copy(providerId = p.id)) }
                                .padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                    }
                }

                if (shot.errorMessage.isNotBlank()) {
                    Text(
                        text = "提示：${shot.errorMessage}",
                        color = HuangguoColors.ErrorInk,
                        fontSize = 11.sp
                    )
                }

                // Two-stage T2I Keyframe + Tail-frame continuity + Voiceover Audio pipeline row
                val hasKeyframe = shot.keyframeLocalPath.isNotBlank() && File(shot.keyframeLocalPath).exists()
                val hasAudio = shot.localAudioPath.isNotBlank() && File(shot.localAudioPath).exists()
                val kfBusy = "keyframe:${shot.id}" in busyShotActions
                val tailBusy = "tail:${shot.id}" in busyShotActions
                val audioBusy = "audio:${shot.id}" in busyShotActions
                val lipBusy = "lipsync:${shot.id}" in busyShotActions
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    item {
                        ChipButton(
                            label = when {
                                kfBusy -> "生图中..."
                                hasKeyframe -> "首帧图✓(重绘)"
                                else -> "1.出首帧图"
                            },
                            selected = hasKeyframe,
                            enabled = !kfBusy
                        ) { onGenerateKeyframe(shot.id) }
                    }
                    if (shot.shotIndex > 1) {
                        item {
                            ChipButton(
                                label = if (tailBusy) "提取中..." else "衔接上一镜尾帧",
                                selected = false,
                                enabled = !tailBusy
                            ) {
                                onExtractPrevTailFrame(shot.id)
                            }
                        }
                    }
                    item {
                        val lastFrameLocked = shot.lastFrameUrl.isNotBlank()
                        val lastFrameBusy = "lastframe:${shot.id}" in busyShotActions
                        ChipButton(
                            label = when {
                                lastFrameBusy -> "保存尾帧中..."
                                lastFrameLocked -> "已锁尾帧"
                                else -> "锁定尾帧"
                            },
                            selected = lastFrameLocked || editingLastFrameShotId == shot.id,
                            enabled = !lastFrameBusy
                        ) {
                            if (editingLastFrameShotId == shot.id) {
                                editingLastFrameShotId = null
                            } else {
                                editingLastFrameShotId = shot.id
                                lastFrameUrlDraft = shot.lastFrameUrl
                            }
                        }
                    }
                    if (shot.dialogue.isNotBlank() || shot.narration.isNotBlank()) {
                        item {
                            ChipButton(
                                label = when {
                                    audioBusy -> "配音中..."
                                    hasAudio -> "配音✓(${shot.audioDurationMs / 1000}s)"
                                    else -> "2.生成配音"
                                },
                                selected = hasAudio,
                                enabled = !audioBusy
                            ) { onGenerateShotAudio(shot.id) }
                        }
                    }
                    if (hasAudio && shot.remoteVideoUrl.isNotBlank()) {
                        item {
                            ChipButton(
                                label = when {
                                    lipBusy -> "对口型中..."
                                    shot.lipSyncedVideoPath.isNotBlank() -> "口型✓"
                                    else -> "3.对口型"
                                },
                                selected = shot.lipSyncedVideoPath.isNotBlank(),
                                enabled = !lipBusy
                            ) { onApplyLipSync(shot.id) }
                        }
                    }
                }

                if (editingLastFrameShotId == shot.id) {
                    val lastFrameBusy = "lastframe:${shot.id}" in busyShotActions
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(HuangguoColors.SurfaceDark)
                            .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(10.dp))
                            .padding(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        OutlinedTextField(
                            value = lastFrameUrlDraft,
                            onValueChange = { lastFrameUrlDraft = it },
                            label = { Text("尾帧参考图 URL") },
                            singleLine = true,
                            colors = studioFieldColors(),
                            modifier = Modifier.fillMaxWidth()
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            TextButton(onClick = { editingLastFrameShotId = null }) {
                                Text("取消", color = HuangguoColors.TextSecondary, fontSize = 12.sp)
                            }
                            TextButton(
                                enabled = !lastFrameBusy,
                                onClick = {
                                    val url = lastFrameUrlDraft.trim()
                                    editingLastFrameShotId = null
                                    onUpdateShotLastFrame(shot.id, url)
                                }
                            ) {
                                Text("保存尾帧", color = HuangguoColors.MangoGold, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }

                // SFX & Transition quick toggle row
                val currentSfxLabel = if (shot.sfxCue.isBlank()) "自动" else SfxCueType.fromId(shot.sfxCue).label
                val currentTransitionLabel = ShotTransitionType.fromId(shot.transitionType).label
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    ChipButton(
                        label = "音效：$currentSfxLabel",
                        selected = shot.sfxCue.isNotBlank() && shot.sfxCue != "none"
                    ) {
                        val curIdx = SFX_CUE_CYCLE.indexOf(shot.sfxCue.lowercase(Locale.US))
                        val nextSfx = SFX_CUE_CYCLE[(curIdx + 1) % SFX_CUE_CYCLE.size]
                        onUpdateShotSfxTransition(shot.id, nextSfx, shot.transitionType)
                    }
                    ChipButton(
                        label = "转场：$currentTransitionLabel",
                        selected = shot.transitionType.lowercase(Locale.US) != "cut"
                    ) {
                        val curIdx = TRANSITION_TYPE_CYCLE.indexOf(shot.transitionType.lowercase(Locale.US))
                        val nextTrans = TRANSITION_TYPE_CYCLE[(curIdx + 1) % TRANSITION_TYPE_CYCLE.size]
                        onUpdateShotSfxTransition(shot.id, shot.sfxCue, nextTrans)
                    }
                    val trimLabel = if (shot.trimStartMs > 0L) "入点：+${shot.trimStartMs}ms" else "入点：0ms"
                    ChipButton(
                        label = trimLabel,
                        selected = shot.trimStartMs > 0L
                    ) {
                        val trimCycle = listOf(0L, 300L, 600L, 1000L)
                        val idx = trimCycle.indexOf(shot.trimStartMs)
                        val nextTrim = trimCycle[(idx + 1) % trimCycle.size]
                        onUpdateShotTimeline(shot.id, nextTrim, shot.trimEndMs, shot.audioOffsetMs)
                    }
                    val offsetLabel = when {
                        shot.audioOffsetMs > 0L -> "口型：+${shot.audioOffsetMs}ms"
                        shot.audioOffsetMs < 0L -> "口型：${shot.audioOffsetMs}ms"
                        else -> "口型：0ms"
                    }
                    ChipButton(
                        label = offsetLabel,
                        selected = shot.audioOffsetMs != 0L
                    ) {
                        val offsetCycle = listOf(0L, 150L, 300L, -150L, -300L)
                        val idx = offsetCycle.indexOf(shot.audioOffsetMs)
                        val nextOffset = offsetCycle[(idx + 1) % offsetCycle.size]
                        onUpdateShotTimeline(shot.id, shot.trimStartMs, shot.trimEndMs, nextOffset)
                    }
                    if (shot.characterIds.size >= 2) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .background(HuangguoColors.MangoGold.copy(alpha = 0.16f))
                                .padding(horizontal = 8.dp, vertical = 4.dp)
                        ) {
                            Text(
                                text = "多角色锁定(${shot.characterIds.size}人)",
                                color = HuangguoColors.MangoGold,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                }

                if (characters.isNotEmpty() || scenes.isNotEmpty()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "资产绑定",
                            color = HuangguoColors.TextMuted,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        characters.forEach { ch ->
                            val isBound = ch.id in shot.characterIds
                            ChipButton(
                                label = if (isBound) "✓ ${ch.name}" else ch.name,
                                selected = isBound
                            ) {
                                val nextCharIds = if (isBound) {
                                    shot.characterIds.filterNot { it == ch.id }
                                } else {
                                    shot.characterIds + ch.id
                                }
                                onUpdateShotAssetBindings(shot.id, nextCharIds, shot.sceneId)
                            }
                        }
                        if (scenes.isNotEmpty()) {
                            val boundScene = scenes.firstOrNull { it.id == shot.sceneId }
                            ChipButton(
                                label = if (boundScene != null) "场景：${boundScene.name}" else "场景：未绑定",
                                selected = boundScene != null
                            ) {
                                val sceneCycle = listOf("") + scenes.map { it.id }
                                val curIdx = sceneCycle.indexOf(shot.sceneId)
                                val nextSceneId = sceneCycle[(curIdx + 1) % sceneCycle.size]
                                onUpdateShotAssetBindings(shot.id, shot.characterIds, nextSceneId)
                            }
                        }
                    }
                }

                // Advanced Shot Actions Row: Audio Preview, Clone, Import Video, Prev Last Frame, Takes, Prompt Preview
                val dupBusy = "dup:${shot.id}" in busyShotActions
                val localVideoBusy = "local_video:${shot.id}" in busyShotActions
                val prevLastFrameBusy = "prev_last_frame:${shot.id}" in busyShotActions
                val promptPreviewBusy = "prompt_preview:${shot.id}" in busyShotActions
                val isPlayingThisShotAudio = playingAudioShotId == shot.id
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    if (shot.localAudioPath.isNotBlank()) {
                        ChipButton(
                            label = if (isPlayingThisShotAudio) "停止" else "试听配音",
                            selected = isPlayingThisShotAudio
                        ) {
                            if (isPlayingThisShotAudio) {
                                stopShotAudioPlayback()
                            } else {
                                stopShotAudioPlayback()
                                val audioFile = File(shot.localAudioPath)
                                if (!audioFile.exists()) {
                                    onStatusMessage("配音文件不存在：${audioFile.name}")
                                } else {
                                    runCatching {
                                        val player = MediaPlayer().apply {
                                            setDataSource(audioFile.absolutePath)
                                            setOnCompletionListener { mp ->
                                                runCatching { mp.release() }
                                                if (shotAudioPlayer === mp) {
                                                    shotAudioPlayer = null
                                                    playingAudioShotId = null
                                                }
                                            }
                                            prepare()
                                            start()
                                        }
                                        shotAudioPlayer = player
                                        playingAudioShotId = shot.id
                                    }.onFailure { err ->
                                        stopShotAudioPlayback()
                                        onStatusMessage("播放配音失败：${err.message ?: "未知错误"}")
                                    }
                                }
                            }
                        }
                    }
                    if (wave8MultiSelectMode) {
                        ChipButton(
                            label = if (wave8Selection.isSelected(shot.id)) "已选中" else "勾选",
                            selected = wave8Selection.isSelected(shot.id)
                        ) {
                            wave8Selection = wave8Selection.toggle(shot.id)
                        }
                    }
                    ChipButton(
                        label = if (dupBusy) "克隆中..." else "克隆分镜",
                        selected = false,
                        enabled = !dupBusy
                    ) {
                        onDuplicateShot(shot.id)
                    }
                    Wave8ShotCardActionRow(
                        shotId = shot.id,
                        canSplit = shot.id !in lockedShotIds,
                        canMergeNext = fullIndex in 0 until shots.lastIndex &&
                            shot.id !in lockedShotIds &&
                            shots[fullIndex + 1].id !in lockedShotIds,
                        canMoveUp = canMoveUp,
                        canMoveDown = canMoveDown,
                        hasPreLipSyncBackup = hasPreLipSyncBackupForShot(shot, takes),
                        onSplitShot = { id ->
                            scope.launch {
                                wave8Busy = true
                                try {
                                    wave8Actions.onSplitShot(id)
                                        .onSuccess { onStatusMessage("分镜已拆分为 2 个镜头") }
                                        .onFailure { onStatusMessage("拆分失败：${it.message ?: "未知错误"}") }
                                } finally { wave8Busy = false }
                            }
                        },
                        onMergeWithNext = { id ->
                            val nextShot = shots.getOrNull(fullIndex + 1)
                            if (nextShot != null) {
                                scope.launch {
                                    wave8Busy = true
                                    try {
                                        wave8Actions.onMergeWithNextShot(id, nextShot.id)
                                            .onSuccess { onStatusMessage("已与下一分镜合并") }
                                            .onFailure { onStatusMessage("合并失败：${it.message ?: "未知错误"}") }
                                    } finally { wave8Busy = false }
                                }
                            }
                        },
                        onMoveUp = {
                            if (canMoveUp) {
                                scope.launch {
                                    wave8Actions.onMoveShot(selectedEpisodeId, shot.id, fullIndex - 1)
                                        .onFailure { onStatusMessage("上移失败：${it.message ?: "未知错误"}") }
                                }
                            }
                        },
                        onMoveDown = {
                            if (canMoveDown) {
                                scope.launch {
                                    wave8Actions.onMoveShot(selectedEpisodeId, shot.id, fullIndex + 1)
                                        .onFailure { onStatusMessage("下移失败：${it.message ?: "未知错误"}") }
                                }
                            }
                        },
                        onOpenAiRewrite = { id -> wave8Actions.onOpenSingleShotRewrite(id) },
                        onImportCustomAudio = { id ->
                            pendingAudioShotId = id
                            shotAudioPicker.launch("audio/*")
                        },
                        onRollbackLipSync = { id ->
                            scope.launch {
                                wave8Busy = true
                                try {
                                    wave8Actions.onRollbackLipSync(id)
                                        .onSuccess { onStatusMessage("已回滚到口型同步前原片") }
                                        .onFailure { onStatusMessage("回滚失败：${it.message ?: "未知错误"}") }
                                } finally { wave8Busy = false }
                            }
                        },
                        isBusy = wave8Busy
                    )
                    ChipButton(
                        label = if (localVideoBusy || isCopyingShotVideo) "导入中..." else "导入本地视频",
                        selected = false,
                        enabled = !localVideoBusy && !isCopyingShotVideo
                    ) {
                        pendingVideoShotId = shot.id
                        shotVideoPicker.launch("video/*")
                    }
                    if (shot.shotIndex > 1) {
                        ChipButton(
                            label = if (prevLastFrameBusy) "承接中..." else "承接上镜尾帧",
                            selected = false,
                            enabled = !prevLastFrameBusy
                        ) {
                            onApplyPrevShotLastFrame(shot.id)
                        }
                    }
                    ChipButton(
                        label = if (expandedTakesShotId == shot.id) "收起历史版本" else "历史版本 (Take)",
                        selected = expandedTakesShotId == shot.id
                    ) {
                        expandedTakesShotId = if (expandedTakesShotId == shot.id) null else shot.id
                    }
                    ChipButton(
                        label = if (isLoadingAbTakes && abCompareShot?.id == shot.id) "加载Take..." else "A/B 对比",
                        selected = abCompareShot?.id == shot.id,
                        enabled = !isLoadingAbTakes
                    ) {
                        selectedPresetShotId = shot.id
                        val loader = onLoadShotTakes
                        if (loader == null) {
                            onStatusMessage("当前环境暂未接入 Take A/B 对比服务")
                        } else {
                            scope.launch {
                                isLoadingAbTakes = true
                                try {
                                    val list = loader(shot.id)
                                    abCompareShot = shot
                                    abCompareCandidates = list
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: Exception) {
                                    onStatusMessage("加载候选 Take 失败：${e.message ?: "未知错误"}")
                                } finally {
                                    isLoadingAbTakes = false
                                }
                            }
                        }
                    }
                    ChipButton(
                        label = if (promptPreviewBusy) "编译中..." else "查看最终提示词",
                        selected = expandedPromptShotId == shot.id,
                        enabled = !promptPreviewBusy
                    ) {
                        if (expandedPromptShotId == shot.id) {
                            expandedPromptShotId = null
                        } else {
                            expandedPromptShotId = shot.id
                            onPreviewCompiledPrompt(shot.id)
                        }
                    }
                    ChipButton(
                        label = when {
                            expandedReviewShotId == shot.id -> "收起批注"
                            shotReviewNotes.isNotEmpty() -> "批注 (${shotReviewNotes.size})"
                            else -> "批注"
                        },
                        selected = expandedReviewShotId == shot.id || unresolvedShotNotes.isNotEmpty()
                    ) {
                        expandedReviewShotId = if (expandedReviewShotId == shot.id) null else shot.id
                    }
                    val extractFrameBusy = "extract_frame:${shot.id}" in busyShotActions
                    if (shot.localVideoPath.isNotBlank() || shot.status == ShotStatus.COMPLETED) {
                        ChipButton(
                            label = if (extractFrameBusy) "抽帧中..." else "精准抽帧",
                            selected = expandedExtractFrameShotId == shot.id,
                            enabled = !extractFrameBusy
                        ) {
                            expandedExtractFrameShotId = if (expandedExtractFrameShotId == shot.id) null else shot.id
                        }
                    }
                }

                if (expandedReviewShotId == shot.id) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(HuangguoColors.InsetSurface)
                            .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(10.dp))
                            .padding(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = "导演审片批注（${shotReviewNotes.size} 条）",
                            color = HuangguoColors.TextPrimary,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.Bold
                        )
                        shotReviewNotes.forEach { note ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(HuangguoColors.SurfaceCard)
                                    .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(8.dp))
                                    .padding(horizontal = 8.dp, vertical = 6.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f).padding(end = 6.dp)) {
                                    Text(
                                        text = "${note.tag.label}${if (note.resolved) " · 已解决" else " · 待返修"}",
                                        color = if (note.resolved) HuangguoColors.EmeraldDone else HuangguoColors.ErrorInk,
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                    Text(
                                        text = note.comment,
                                        color = HuangguoColors.TextPrimary,
                                        fontSize = 11.sp
                                    )
                                }
                                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                    ChipButton(
                                        label = if (note.resolved) "重开" else "已解决",
                                        selected = note.resolved
                                    ) {
                                        onToggleReviewNoteResolved(note.id, !note.resolved)
                                    }
                                    ChipButton(
                                        label = "删除",
                                        selected = false
                                    ) {
                                        onDeleteReviewNote(note.id)
                                    }
                                }
                            }
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            ReviewIssueTag.entries.forEach { tag ->
                                ChipButton(
                                    label = tag.label,
                                    selected = reviewNoteTagDraft == tag
                                ) {
                                    reviewNoteTagDraft = tag
                                }
                            }
                        }
                        OutlinedTextField(
                            value = reviewNoteCommentDraft,
                            onValueChange = { reviewNoteCommentDraft = it },
                            label = { Text("批注意见") },
                            singleLine = true,
                            colors = studioFieldColors(),
                            modifier = Modifier.fillMaxWidth()
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End
                        ) {
                            ChipButton(
                                label = "保存批注",
                                selected = true
                            ) {
                                val body = reviewNoteCommentDraft.trim().ifBlank { reviewNoteTagDraft.label }
                                onAddReviewNote(shot.id, reviewNoteTagDraft, body)
                                reviewNoteCommentDraft = ""
                            }
                        }
                    }
                }

                if (expandedExtractFrameShotId == shot.id) {
                    val extractFrameBusy = "extract_frame:${shot.id}" in busyShotActions
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(HuangguoColors.InsetSurface)
                            .border(1.dp, HuangguoColors.MangoGold.copy(alpha = 0.35f), RoundedCornerShape(10.dp))
                            .padding(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = "精准毫秒级抽帧（抽取并承接至下一镜首帧）",
                            color = HuangguoColors.TextPrimary,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            listOf(500L to "0.5s", 1500L to "1.5s", 3000L to "3.0s").forEach { (msVal, lbl) ->
                                ChipButton(
                                    label = lbl,
                                    selected = extractFrameMsDraft.trim() == msVal.toString()
                                ) {
                                    extractFrameMsDraft = msVal.toString()
                                }
                            }
                        }
                        OutlinedTextField(
                            value = extractFrameMsDraft,
                            onValueChange = { extractFrameMsDraft = it },
                            label = { Text("抽帧时间戳 (毫秒)") },
                            singleLine = true,
                            colors = studioFieldColors(),
                            modifier = Modifier.fillMaxWidth()
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End
                        ) {
                            ChipButton(
                                label = if (extractFrameBusy) "抽帧中..." else "抽取并设为下镜首帧",
                                selected = true,
                                enabled = !extractFrameBusy
                            ) {
                                val parsedMs = extractFrameMsDraft.trim().toLongOrNull()?.coerceAtLeast(0L) ?: 1500L
                                onExtractShotFrameAtMs(shot.id, parsedMs, true)
                                expandedExtractFrameShotId = null
                            }
                        }
                    }
                }

                if (expandedTakesShotId == shot.id) {
                    val takeRecords = onListShotTakes(shot.id)
                    val restoreBusy = "restore_take:${shot.id}" in busyShotActions
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(HuangguoColors.InsetSurface)
                            .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(10.dp))
                            .padding(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = "历史版本记录 (${takeRecords.size})",
                            color = HuangguoColors.TextPrimary,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold
                        )
                        if (takeRecords.isEmpty()) {
                            Text(
                                text = "暂无历史版本记录",
                                color = HuangguoColors.TextMuted,
                                fontSize = 11.sp
                            )
                        } else {
                            takeRecords.forEach { record ->
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                                        Text(
                                            text = record.label.ifBlank { File(record.filePath).name },
                                            color = HuangguoColors.TextPrimary,
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = File(record.filePath).name,
                                            color = HuangguoColors.TextMuted,
                                            fontSize = 10.sp,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    ChipButton(
                                        label = if (restoreBusy) "恢复中..." else "恢复此版",
                                        selected = false,
                                        enabled = !restoreBusy
                                    ) {
                                        onRestoreShotTake(shot.id, record.filePath)
                                    }
                                }
                            }
                        }
                    }
                }

                if (expandedPromptShotId == shot.id) {
                    val compiled = compiledPromptsByShot[shot.id]
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(HuangguoColors.InsetSurface)
                            .border(1.dp, HuangguoColors.MangoGold.copy(alpha = 0.35f), RoundedCornerShape(10.dp))
                            .padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        if (compiled == null) {
                            Text(
                                text = "正在编译最终提示词...",
                                color = HuangguoColors.TextMuted,
                                fontSize = 11.sp
                            )
                        } else {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "最终编译提示词 · 约 ${compiled.estimatedTokens} tokens",
                                    color = HuangguoColors.MangoGold,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold
                                )
                                ChipButton(
                                    label = "一键复制",
                                    selected = true
                                ) {
                                    val combined = buildString {
                                        append(compiled.positivePrompt)
                                        if (compiled.negativePrompt.isNotBlank()) {
                                            append("\n\nNegative: ")
                                            append(compiled.negativePrompt)
                                        }
                                    }
                                    clipboardManager.setText(AnnotatedString(combined))
                                    onStatusMessage("已复制镜 #${shot.shotIndex} 最终提示词到剪贴板")
                                }
                            }
                            Text(
                                text = "正向：${compiled.positivePrompt}",
                                color = HuangguoColors.TextPrimary,
                                fontSize = 11.sp,
                                lineHeight = 16.sp
                            )
                            if (compiled.negativePrompt.isNotBlank()) {
                                Text(
                                    text = "负向：${compiled.negativePrompt}",
                                    color = HuangguoColors.TextSecondary,
                                    fontSize = 11.sp,
                                    lineHeight = 16.sp
                                )
                            }
                        }
                    }
                }

                // Multi-version Gacha Takes Pool
                val shotTakes = takes.filter { it.shotId == shot.id }
                if (shotTakes.size > 1) {
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(shotTakes.withIndex().toList(), key = { it.value.id }) { (idx, take) ->
                            ChipButton(
                                label = "版本#${shotTakes.size - idx}" + if (take.isSelected) "✓" else "",
                                selected = take.isSelected
                            ) { onSelectTake(shot.id, take) }
                        }
                    }
                }

                // Action Row
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    val hasVideo = shot.localVideoPath.isNotBlank() && File(shot.localVideoPath).exists()
                    if (hasVideo) {
                        Row(
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .background(HuangguoColors.SuccessSoftBg)
                                .clickable { onPreviewShot(shot.id, shot.shotIndex, shot.localVideoPath) }
                                .padding(horizontal = 10.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(Icons.Rounded.PlayArrow, contentDescription = null, tint = HuangguoColors.EmeraldDone, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(3.dp))
                            Text("预览", color = HuangguoColors.EmeraldDone, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        }
                    }

                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(10.dp))
                            .background(if (isBusy) HuangguoColors.SurfaceElevated else HuangguoColors.AccentSoftBg)
                            .border(1.dp, HuangguoColors.MangoGold.copy(alpha = 0.5f), RoundedCornerShape(10.dp))
                            .clickable(enabled = !isBusy) { onGenerateShot(shot.id) }
                            .padding(horizontal = 10.dp, vertical = 7.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (isBusy) {
                            CircularProgressIndicator(color = HuangguoColors.MangoGold, strokeWidth = 2.dp, modifier = Modifier.size(14.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("生成中...", color = HuangguoColors.MangoGold, fontSize = 12.sp)
                        } else {
                            Icon(Icons.Rounded.Refresh, contentDescription = null, tint = HuangguoColors.MangoGold, modifier = Modifier.size(15.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(
                                text = if (hasVideo) "用 $providerBadge 重绘" else "用 $providerBadge 生成",
                                color = HuangguoColors.MangoGold,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }

                    Text(
                        text = "编辑",
                        color = HuangguoColors.TextSecondary,
                        fontSize = 12.sp,
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .background(HuangguoColors.SurfaceElevated)
                            .clickable { editingShot = shot }
                            .padding(horizontal = 10.dp, vertical = 7.dp)
                    )
                    IconButton(onClick = { onDeleteShot(shot.id) }) {
                        Icon(Icons.Rounded.Delete, contentDescription = "删除分镜", tint = HuangguoColors.TextMuted, modifier = Modifier.size(18.dp))
                    }
                }
            }
        }

        if (currentEp != null) {
            item(key = "wave3_continuity_tracker_${currentEp.id}") {
                ContinuityTrackerPanel(
                    currentEpisodeIndex = currentEp.episodeNumber,
                    activeStates = continuityStates,
                    warningCount = continuityWarningsCount,
                    warningSummary = continuityWarningSummary,
                    isExtracting = isExtractingContinuity,
                    initiallyExpanded = false,
                    onAddState = onAddContinuityState,
                    onDeleteState = onDeleteContinuityState,
                    onAutoExtractFromChapter = onAutoExtractContinuity
                )
            }
            item(key = "wave3_prompt_presets_${currentEp.id}") {
                val targetPresetShot = shots.firstOrNull { it.id == selectedPresetShotId } ?: shots.firstOrNull()
                val unlockedCount = shots.count { it.id !in lockedShotIds }
                PromptPresetLibraryPanel(
                    presets = promptPresets,
                    selectedShotLabel = targetPresetShot?.let { "镜 #${it.shotIndex}" },
                    unlockedShotCount = unlockedCount,
                    initiallyExpanded = false,
                    onApplyToSelectedShot = { preset ->
                        if (targetPresetShot != null) {
                            onApplyPresetToShot(targetPresetShot.id, preset)
                        } else {
                            onStatusMessage("当前集暂无可套用的分镜")
                        }
                    },
                    onApplyToUnlockedShots = { preset ->
                        onApplyPresetToEpisode(preset)
                    },
                    onSaveCustomPreset = { name, category, promptSnippet ->
                        onSaveCustomPresetFromShot(name, category, promptSnippet)
                    },
                    onDeleteCustomPreset = onDeleteCustomPreset
                )
            }
            item(key = "wave5_safety_pacing_${currentEp.id}") {
                PromptSafetyAndPacingPanel(
                    riskyShotCount = promptRiskyShotCount,
                    highRiskCount = promptHighRiskCount,
                    lintSummary = promptLintSummary,
                    pacingScore = pacingScore,
                    pacingSummary = pacingSummary,
                    initiallyExpanded = false,
                    onRunPromptLint = onRunPromptLint,
                    onAutoSanitizePrompts = onAutoSanitizePrompts,
                    onAnalyzePacing = onAnalyzePacing,
                    onAutoOptimizePacing = onAutoOptimizePacing
                )
            }
        }
    }

    abCompareShot?.let { targetShot ->
        ShotTakeComparisonDialog(
            shotTitle = "镜 #${targetShot.shotIndex}",
            candidates = abCompareCandidates,
            onDismiss = {
                abCompareShot = null
                abCompareCandidates = emptyList()
            },
            onSelectFinalTake = { takeId ->
                val selector = onSelectFinalTake
                if (selector == null) {
                    onStatusMessage("当前环境暂未接入定稿 Take 切换服务")
                } else {
                    scope.launch {
                        try {
                            selector(targetShot.id, takeId).fold(
                                onSuccess = {
                                    onStatusMessage("已将所选 Take 设为镜 #${targetShot.shotIndex} 定稿")
                                    onLoadShotTakes?.let { loader ->
                                        abCompareCandidates = runCatching { loader(targetShot.id) }.getOrElse { abCompareCandidates }
                                    }
                                },
                                onFailure = { err ->
                                    onStatusMessage("设置定稿失败：${err.message ?: "未知错误"}")
                                }
                            )
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            onStatusMessage("设置定稿失败：${e.message ?: "未知错误"}")
                        }
                    }
                }
            },
            onCleanupObsoleteTakes = { keepTakeId ->
                val cleaner = onCleanupObsoleteTakes
                if (cleaner == null) {
                    onStatusMessage("当前环境暂未接入废弃 Take 清理服务")
                } else {
                    scope.launch {
                        try {
                            cleaner(targetShot.id, keepTakeId).fold(
                                onSuccess = { report ->
                                    val freed = TakeStorageCleaner.formatMegabytes(report.reclaimedBytes)
                                    onStatusMessage("已清理 ${report.deletedCount} 个废弃 Take，释放 $freed")
                                    onLoadShotTakes?.let { loader ->
                                        abCompareCandidates = runCatching { loader(targetShot.id) }.getOrElse { abCompareCandidates }
                                    }
                                },
                                onFailure = { err ->
                                    onStatusMessage("清理废弃 Take 失败：${err.message ?: "未知错误"}")
                                }
                            )
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            onStatusMessage("清理废弃 Take 失败：${e.message ?: "未知错误"}")
                        }
                    }
                }
            }
        )
    }

    editingShot?.let { target ->
        EditShotDialog(
            shot = target,
            characters = characters,
            scenes = scenes,
            onUploadLocalImage = onUploadLocalImage,
            onDismiss = { editingShot = null },
            onSave = { updated ->
                onSaveShot(updated)
                editingShot = null
            }
        )
    }
    }
}

@Composable
private fun EpisodeSnapshotsPanel(
    selectedEpisodeId: String,
    episodeSnapshots: List<EpisodeSnapshot>,
    snapshotLabelDraft: String,
    onSnapshotLabelDraftChange: (String) -> Unit,
    isSavingSnapshot: Boolean,
    isRestoringSnapshot: Boolean,
    onSaveSnapshot: (label: String) -> Unit,
    onRestoreSnapshot: (snapshotId: String) -> Unit,
    onDeleteSnapshot: (snapshotId: String) -> Unit
) {
    val snapDateFmt = remember { SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()) }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(HuangguoColors.SurfaceCard)
            .border(1.dp, HuangguoColors.MangoGold.copy(alpha = 0.35f), RoundedCornerShape(14.dp))
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "分镜历史快照（最多保留 5 条）",
                color = HuangguoColors.TextPrimary,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold
            )
            ChipButton(
                label = if (isSavingSnapshot) "保存中..." else "保存当前快照",
                selected = true,
                enabled = !isSavingSnapshot && selectedEpisodeId.isNotBlank()
            ) {
                val lbl = snapshotLabelDraft.trim().ifBlank {
                    "快照 ${snapDateFmt.format(Date())}"
                }
                onSnapshotLabelDraftChange("")
                onSaveSnapshot(lbl)
            }
        }
        OutlinedTextField(
            value = snapshotLabelDraft,
            onValueChange = onSnapshotLabelDraftChange,
            label = { Text("快照备注（选填）") },
            singleLine = true,
            colors = studioFieldColors(),
            modifier = Modifier.fillMaxWidth()
        )
        if (episodeSnapshots.isEmpty()) {
            Text(
                text = "暂无历史快照，点击「保存当前快照」留存当前分镜版本",
                color = HuangguoColors.TextMuted,
                fontSize = 11.5.sp
            )
        } else {
            episodeSnapshots.take(5).forEach { snap ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(HuangguoColors.InsetSurface)
                        .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(10.dp))
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                        Text(
                            text = snap.label.ifBlank { "版本快照" },
                            color = HuangguoColors.TextPrimary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "${snapDateFmt.format(Date(snap.createdAt))} · ${snap.shotCount}镜 · ${snap.totalDurationSeconds}s",
                            color = HuangguoColors.TextMuted,
                            fontSize = 10.5.sp
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        ChipButton(
                            label = if (isRestoringSnapshot) "回滚中..." else "一键回滚",
                            selected = true,
                            enabled = !isRestoringSnapshot
                        ) {
                            onRestoreSnapshot(snap.id)
                        }
                        ChipButton(
                            label = "删除",
                            selected = false,
                            enabled = !isRestoringSnapshot
                        ) {
                            onDeleteSnapshot(snap.id)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun BatchReplacePanel(
    selectedEpisodeId: String,
    batchFindText: String,
    onBatchFindTextChange: (String) -> Unit,
    batchReplaceText: String,
    onBatchReplaceTextChange: (String) -> Unit,
    batchReplaceScope: BatchReplaceFieldScope,
    onBatchReplaceScopeChange: (BatchReplaceFieldScope) -> Unit,
    batchReplaceWholeBook: Boolean,
    onBatchReplaceWholeBookChange: (Boolean) -> Unit,
    isBatchReplacing: Boolean,
    batchReplacePreview: BatchReplacePreview?,
    onPreviewBatchReplace: (episodeId: String?, findText: String, replaceText: String, scope: BatchReplaceFieldScope) -> Unit,
    onApplyBatchReplace: (episodeId: String?, findText: String, replaceText: String, scope: BatchReplaceFieldScope) -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(HuangguoColors.SurfaceCard)
            .border(1.dp, HuangguoColors.MangoGold.copy(alpha = 0.35f), RoundedCornerShape(14.dp))
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "分镜文本批量查找替换",
                color = HuangguoColors.TextPrimary,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold
            )
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                ChipButton(
                    label = "本集",
                    selected = !batchReplaceWholeBook
                ) { onBatchReplaceWholeBookChange(false) }
                ChipButton(
                    label = "全书",
                    selected = batchReplaceWholeBook
                ) { onBatchReplaceWholeBookChange(true) }
            }
        }
        OutlinedTextField(
            value = batchFindText,
            onValueChange = onBatchFindTextChange,
            label = { Text("查找词") },
            singleLine = true,
            colors = studioFieldColors(),
            modifier = Modifier.fillMaxWidth()
        )
        OutlinedTextField(
            value = batchReplaceText,
            onValueChange = onBatchReplaceTextChange,
            label = { Text("替换为") },
            singleLine = true,
            colors = studioFieldColors(),
            modifier = Modifier.fillMaxWidth()
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            BatchReplaceFieldScope.entries.forEach { scopeOption ->
                ChipButton(
                    label = scopeOption.label,
                    selected = batchReplaceScope == scopeOption
                ) {
                    onBatchReplaceScopeChange(scopeOption)
                }
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            ChipButton(
                label = if (isBatchReplacing) "处理中..." else "预览命中",
                selected = false,
                enabled = !isBatchReplacing && batchFindText.isNotEmpty()
            ) {
                val targetEpId = if (batchReplaceWholeBook) null else selectedEpisodeId.takeIf { it.isNotBlank() }
                onPreviewBatchReplace(targetEpId, batchFindText, batchReplaceText, batchReplaceScope)
            }
            ChipButton(
                label = if (isBatchReplacing) "替换中..." else "执行替换",
                selected = true,
                enabled = !isBatchReplacing && batchFindText.isNotEmpty()
            ) {
                val targetEpId = if (batchReplaceWholeBook) null else selectedEpisodeId.takeIf { it.isNotBlank() }
                onApplyBatchReplace(targetEpId, batchFindText, batchReplaceText, batchReplaceScope)
            }
        }
        batchReplacePreview?.let { preview ->
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(HuangguoColors.InsetSurface)
                    .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(10.dp))
                    .padding(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = "命中 ${preview.matchedShotCount} 镜（共 ${preview.totalOccurrences} 处）· 跳过已锁定 ${preview.skippedLockedShotCount} 镜",
                    color = HuangguoColors.MangoGold,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.SemiBold
                )
                preview.samplePreviews.take(3).forEach { sample ->
                    Text(
                        text = "• $sample",
                        color = HuangguoColors.TextSecondary,
                        fontSize = 10.5.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

private val SFX_CUE_CYCLE = listOf("", "slap", "boom", "heartbeat", "shatter", "whoosh", "rain", "thunder", "sword", "footsteps", "door", "wind", "none")

private val TRANSITION_TYPE_CYCLE = listOf("cut", "flash_white", "fade_black")

internal fun inferAudioExtensionFromMimeType(mimeType: String?): String {
    val normalized = mimeType?.trim()?.lowercase(Locale.US).orEmpty()
    return when {
        normalized.contains("mpeg") || normalized.contains("mp3") -> ".mp3"
        normalized.contains("mp4") || normalized.contains("m4a") || normalized.contains("aac") -> ".m4a"
        normalized.contains("ogg") || normalized.contains("opus") || normalized.contains("vorbis") -> ".ogg"
        normalized.contains("wav") || normalized.contains("wave") || normalized.contains("x-wav") -> ".wav"
        else -> ".wav"
    }
}
