package com.huangguo.drama.ui.workbench

import android.media.MediaPlayer
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.huangguo.drama.data.BatchReplaceFieldScope
import com.huangguo.drama.data.BatchReplacePreview
import com.huangguo.drama.data.CompiledPromptPreview
import com.huangguo.drama.data.EpisodeSnapshot
import com.huangguo.drama.data.ReviewIssueTag
import com.huangguo.drama.data.ShotReviewNote
import com.huangguo.drama.data.ShotTakeRecord
import com.huangguo.drama.data.TakeCandidateInfo
import com.huangguo.drama.data.TakeCleanupReport
import com.huangguo.drama.data.local.EpisodeShotProgressRow
import com.huangguo.drama.data.remote.AutoProductionProgress
import com.huangguo.drama.data.remote.AutoProductionSummary
import com.huangguo.drama.data.remote.MultiEpisodeProductionReport
import com.huangguo.drama.domain.ProductionCostEstimate
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.SceneAsset
import com.huangguo.drama.domain.model.ShotStatus
import com.huangguo.drama.domain.model.ShotTake
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.domain.model.VideoModelConfig
import com.huangguo.drama.ui.components.HuangguoIcons
import com.huangguo.drama.ui.components.MangoGradientButton
import com.huangguo.drama.ui.components.DirectorDisclosureCard
import com.huangguo.drama.ui.theme.HuangguoColors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import java.util.UUID
import com.huangguo.drama.media.SfxCueType
import com.huangguo.drama.media.ShotTransitionType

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
    onEnqueueBackgroundBatch: suspend (String) -> Unit = {},
    onAutoProduceEpisodeWithOptions: (suspend (episodeId: String, enableAutoLipSync: Boolean, onProgress: (AutoProductionProgress) -> Unit) -> Result<AutoProductionSummary>)? = null,
    onReorderShot: suspend (episodeId: String, shotId: String, moveUp: Boolean) -> Boolean = { _, _, _ -> false },
    onUpdateShotSfxTransition: suspend (shotId: String, sfxCue: String, transitionType: String) -> Unit = { _, _, _ -> },
    onUpdateShotTimeline: suspend (shotId: String, trimStartMs: Long, trimEndMs: Long, audioOffsetMs: Long) -> Unit = { _, _, _, _ -> },
    onAutoProduceAllEpisodes: suspend (projectId: String, burnSubtitles: Boolean, enableAutoLipSync: Boolean, onProgress: (AutoProductionProgress) -> Unit) -> Result<MultiEpisodeProductionReport> = { _, _, _, _ -> Result.failure(UnsupportedOperationException("未配置全剧多集连产")) },
    onUpdateShotLastFrame: suspend (shotId: String, lastFrameUrl: String) -> Unit = { _, _ -> },
    onEnqueueBackgroundProduction: suspend (episodeId: String) -> String = { "" },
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
    onConsumedHighlightShot: () -> Unit = {},
    onCreateShot: (suspend (StoryboardShot) -> Result<StoryboardShot>)? = null,
    onEstimateEpisodeWithOptions: (suspend (String, Boolean) -> ProductionCostEstimate)? = null,
    onEnqueueProductionWithOptions: (suspend (String, Boolean) -> String)? = null,
    estimateConfigKey: Any = Unit,
    projectVideoOverride: String = "",
    projectModelOverride: String = "",
    autoLipSync: Boolean = false,
    onAutoLipSyncChange: ((Boolean) -> Unit)? = null,
    onSaveEditedShot: (suspend (StoryboardShot, StoryboardShot) -> Result<StoryboardShot>)? = null
) {
    var localLipSync by remember(project.id) { mutableStateOf(autoLipSync) }
    var lipSyncDetails by remember(project.id) { mutableStateOf(emptyList<String>()) }
    if (lipSyncDetails.isNotEmpty()) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { lipSyncDetails = emptyList() },
            title = { Text("自动对口型结果") },
            text = {
                LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(lipSyncDetails.size) { Text(lipSyncDetails[it]) }
                }
            },
            confirmButton = {
                androidx.compose.material3.TextButton(onClick = { lipSyncDetails = emptyList() }) { Text("知道了") }
            }
        )
    }
    val enableAutoLipSync = if (onAutoLipSyncChange == null) localLipSync else autoLipSync
    val episodeShots = remember(allShots, selectedEpisodeId) {
        allShots.filter { it.episodeId == selectedEpisodeId }.sortedBy { it.shotIndex }
    }
    val estimateInputs = remember(episodeShots, selectedEpisodeId, enableAutoLipSync, estimateConfigKey, videoConfigs) { Any() }
    var estimate by remember(estimateInputs) { mutableStateOf<ProductionCostEstimate?>(null) }
    var estimating by remember(estimateInputs) { mutableStateOf(false) }
    LaunchedEffect(estimateInputs, estimating) {
        if (!estimating) return@LaunchedEffect
        try {
            val result = onEstimateEpisodeWithOptions?.invoke(selectedEpisodeId, enableAutoLipSync)
                ?: checkNotNull(onEstimateEpisodeCost)(selectedEpisodeId)
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            estimate = result
            val costLabel = formatProductionCostCny(result.estimatedCostCny)
            val durationLabel = formatEstimatedDuration(result.estimatedDurationSeconds)
            session.statusBanner = "出片成本预估完成（${result.providerLabel}）：$costLabel · 预计 $durationLabel"
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            session.statusBanner = "出片成本预估失败：${e.message}"
        } finally {
            estimating = false
        }
    }
    StoryboardPipelineTab(
        enableAutoLipSync = enableAutoLipSync,
        onToggleAutoLipSync = {
            if (onAutoLipSyncChange == null) localLipSync = !localLipSync else onAutoLipSyncChange(!enableAutoLipSync)
        },
        onSaveEditedShot = onSaveEditedShot,
        onCreateShot = onCreateShot,
        projectVideoOverride = projectVideoOverride,
        projectModelOverride = projectModelOverride,
        project = project,
        episodes = episodes,
        selectedEpisodeId = selectedEpisodeId,
        onSelectEpisode = selectEpisode,
        episodeProgressById = episodeProgressById,
        shots = episodeShots,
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
                                lipSyncDetails = s.lipSyncDetails()
                                val progress = "视频 ${s.videosSucceeded}/${s.totalShots} 镜，配音 ${s.audioGenerated} 镜"
                                val budgetPauseReason = s.budgetPauseReason
                                if (budgetPauseReason != null) {
                                    "制片因预算暂停：$budgetPauseReason。已保留素材，恢复后可继续制作。"
                                } else if (s.totalShots > 0 && s.videosSucceeded == s.totalShots && s.videosFailed == 0 &&
                                    !s.exportedVideoPath.isNullOrBlank()) {
                                    "一键全自动制片完成：$progress，已导出单集 MP4" + s.lipSyncSummary()
                                } else {
                                    "制片尚未完成：$progress，失败 ${s.videosFailed} 镜，未交付完整 MP4" +
                                        s.notes.lastOrNull()?.let { "。$it" }.orEmpty()
                                }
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
            scope.enqueueStudioWork(session) {
                onEnqueueBackgroundBatch(epId)
                "已加入后台分镜生成队列"
            }
        },
        onEnqueueBackgroundProduction = { epId ->
            scope.enqueueStudioWork(session) {
                val workId = onEnqueueProductionWithOptions?.invoke(epId, enableAutoLipSync) ?: onEnqueueBackgroundProduction(epId)
                if (workId.isNotBlank()) "已加入后台制片队列（任务ID：$workId）" else "未配置后台制片队列"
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
        isEstimatingCost = estimating,
        productionCostEstimate = estimate,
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
        onEstimateEpisodeCost = {
            if (onEstimateEpisodeCost == null && onEstimateEpisodeWithOptions == null) {
                session.statusBanner = "未配置出片成本预估服务"
            } else {
                estimating = true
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
                        val res = onAutoProduceAllEpisodes(project.id, true, enableAutoLipSync, progressCb)
                        session.statusBanner = res.fold(
                            onSuccess = { report ->
                                lipSyncDetails = report.episodeResults.flatMap { result ->
                                    val title = episodes.firstOrNull { it.id == result.episodeId }?.title ?: result.episodeId
                                    result.summary?.lipSyncDetails().orEmpty().map { "$title · $it" }
                                }
                                if (report.totalEpisodes > 0 && report.succeededEpisodes == report.totalEpisodes &&
                                    report.failedEpisodes == 0 && report.totalVideosFailed == 0) {
                                    "全剧多集连产完成：成功 ${report.succeededEpisodes}/${report.totalEpisodes} 集，成片 ${report.totalShotsSucceeded} 镜" +
                                        report.episodeResults.mapNotNull { it.summary }.sumOf { it.lipSyncFailures.size }
                                            .takeIf { it > 0 }?.let { "，$it 镜口型失败，已使用原片" }.orEmpty()
                                } else {
                                    "全剧连产尚未完成：已交付 ${report.succeededEpisodes}/${report.totalEpisodes} 集" +
                                        report.notes.lastOrNull()?.let { "。$it" }.orEmpty()
                                }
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
            episodeState.preview = StudioPreview(listOf(PreviewClip(shotId, shotNumber, path)))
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

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun StoryboardPipelineTab(
    enableAutoLipSync: Boolean,
    onToggleAutoLipSync: () -> Unit,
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
    onBindLocalShotVideo: suspend (shotId: String, videoFile: File) -> Unit = { _, _ -> },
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
    onConsumedHighlightShot: () -> Unit = {},
    onCreateShot: (suspend (StoryboardShot) -> Result<StoryboardShot>)? = null,
    onSaveEditedShot: (suspend (StoryboardShot, StoryboardShot) -> Result<StoryboardShot>)? = null,
    projectVideoOverride: String = "",
    projectModelOverride: String = ""
) {
    val currentEp = episodes.firstOrNull { it.id == selectedEpisodeId }
    var showSourceNovelText by remember(selectedEpisodeId) { mutableStateOf(false) }
    var editingShot by remember(selectedEpisodeId) { mutableStateOf<StoryboardShot?>(null) }
    var dialogError by remember(editingShot) { mutableStateOf<String?>(null) }
    var newShotId by remember(selectedEpisodeId) { mutableStateOf<String?>(null) }
    var creatingShot by remember(selectedEpisodeId) { mutableStateOf(false) }
    var editingLastFrameShotId by remember(selectedEpisodeId) { mutableStateOf<String?>(null) }
    var lastFrameUrlDraft by remember(selectedEpisodeId) { mutableStateOf("") }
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
                try {
                    val ext = withContext(Dispatchers.IO) {
                        inferAudioExtensionFromMimeType(context.contentResolver.getType(uri))
                    }
                    cacheStudioMedia(context, uri, "shot_audio_", ext, StudioMediaLimit.AUDIO).useStagedMedia { copied ->
                        wave8Actions.onImportShotAudio(targetShotId, copied)
                            .onSuccess { onStatusMessage("已为该分镜导入自定义音频") }
                            .onFailure { onStatusMessage("导入音频失败：${it.message ?: "未知错误"}") }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    onStatusMessage("导入音频失败：${e.message ?: "未知错误"}")
                } finally {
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
    var showAdvancedDirectorTools by remember(selectedEpisodeId) { mutableStateOf(false) }
    var expandedReviewShotId by remember(selectedEpisodeId) { mutableStateOf<String?>(null) }
    var reviewNoteTagDraft by remember(selectedEpisodeId) { mutableStateOf(ReviewIssueTag.entries.first()) }
    var reviewNoteCommentDraft by remember(selectedEpisodeId) { mutableStateOf("") }
    var expandedExtractFrameShotId by remember(selectedEpisodeId) { mutableStateOf<String?>(null) }
    var extractFrameMsDraft by remember(selectedEpisodeId) { mutableStateOf("1500") }
    var playingAudioShotId by remember { mutableStateOf<String?>(null) }
    var shotAudioPlayer by remember { mutableStateOf<MediaPlayer?>(null) }
    var audioPlaybackGeneration by remember { mutableLongStateOf(0L) }
    var pendingVideoShotId by remember(selectedEpisodeId) { mutableStateOf<String?>(null) }
    var isCopyingShotVideo by remember(selectedEpisodeId) { mutableStateOf(false) }
    var abCompareShot by remember(selectedEpisodeId) { mutableStateOf<StoryboardShot?>(null) }
    var abCompareCandidates by remember(selectedEpisodeId) { mutableStateOf<List<TakeCandidateInfo>>(emptyList()) }
    var isLoadingAbTakes by remember(selectedEpisodeId) { mutableStateOf(false) }
    var selectedPresetShotId by remember(selectedEpisodeId) { mutableStateOf(shots.firstOrNull()?.id) }
    val clipboardManager = LocalClipboardManager.current

    fun stopShotAudioPlayback() {
        val existing = shotAudioPlayer
        shotAudioPlayer = null
        playingAudioShotId = null
        if (existing != null) {
            runCatching { existing.setOnPreparedListener(null) }
            runCatching { existing.setOnCompletionListener(null) }
            runCatching { existing.setOnErrorListener(null) }
            runCatching {
                if (existing.isPlaying) {
                    existing.stop()
                }
            }
            runCatching { existing.reset() }
            runCatching { existing.release() }
        }
    }

    fun toggleShotAudioPlayback(shot: StoryboardShot) {
        if (playingAudioShotId == shot.id) {
            audioPlaybackGeneration++
            stopShotAudioPlayback()
            return
        }
        val requestGen = ++audioPlaybackGeneration
        stopShotAudioPlayback()
        val audioPath = shot.localAudioPath
        scope.launch {
            val audioFile = withContext(Dispatchers.IO) {
                audioPath.takeIf { it.isNotBlank() }?.let { File(it) }?.takeIf { it.exists() && it.isFile }
            }
            if (audioPlaybackGeneration != requestGen) return@launch
            if (audioFile == null) {
                val displayName = audioPath.substringAfterLast('/').ifBlank { "未知文件" }
                onStatusMessage("配音文件不存在：$displayName")
                return@launch
            }
            var createdPlayer: MediaPlayer? = null
            try {
                val player = MediaPlayer()
                createdPlayer = player
                shotAudioPlayer = player
                playingAudioShotId = shot.id
                player.setDataSource(audioFile.absolutePath)
                player.setOnPreparedListener { mp ->
                    if (shotAudioPlayer !== mp || audioPlaybackGeneration != requestGen) {
                        runCatching { mp.release() }
                        return@setOnPreparedListener
                    }
                    runCatching { mp.start() }.onFailure { err ->
                        runCatching { mp.release() }
                        if (shotAudioPlayer === mp) {
                            shotAudioPlayer = null
                            playingAudioShotId = null
                        }
                        onStatusMessage("播放配音失败：${err.message ?: "未知错误"}")
                    }
                }
                player.setOnCompletionListener { mp ->
                    if (shotAudioPlayer !== mp || audioPlaybackGeneration != requestGen) {
                        runCatching { mp.release() }
                        return@setOnCompletionListener
                    }
                    runCatching { mp.release() }
                    shotAudioPlayer = null
                    playingAudioShotId = null
                }
                player.setOnErrorListener { mp, what, extra ->
                    if (shotAudioPlayer !== mp || audioPlaybackGeneration != requestGen) {
                        runCatching { mp.release() }
                        return@setOnErrorListener true
                    }
                    runCatching { mp.release() }
                    shotAudioPlayer = null
                    playingAudioShotId = null
                    onStatusMessage("播放配音失败（错误码：$what/$extra）")
                    true
                }
                player.prepareAsync()
            } catch (e: CancellationException) {
                runCatching { createdPlayer?.release() }
                if (shotAudioPlayer === createdPlayer) {
                    shotAudioPlayer = null
                    playingAudioShotId = null
                }
                throw e
            } catch (err: Exception) {
                runCatching { createdPlayer?.release() }
                if (shotAudioPlayer === createdPlayer) {
                    shotAudioPlayer = null
                    playingAudioShotId = null
                }
                onStatusMessage("播放配音失败：${err.message ?: "未知错误"}")
            }
        }
    }

    DisposableEffect(selectedEpisodeId) {
        onDispose {
            audioPlaybackGeneration++
            stopShotAudioPlayback()
        }
    }

    val shotVideoPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        val targetShotId = pendingVideoShotId
        pendingVideoShotId = null
        if (uri != null && targetShotId != null && !isCopyingShotVideo) {
            scope.launch {
                isCopyingShotVideo = true
                try {
                    cacheStudioMedia(context, uri, "local_shot_", ".mp4", StudioMediaLimit.VIDEO).useStagedMedia {
                        onBindLocalShotVideo(targetShotId, it)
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
            if (currentEp != null && currentEp.sourceNovelText.isNotBlank()) headerCount += 1
            if (selectedEpisodeId.isNotBlank()) headerCount += 1
            if (currentEp != null || selectedEpisodeId.isNotBlank()) headerCount += 1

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

            if (currentEp != null && currentEp.sourceNovelText.isNotBlank()) {
                item(key = "source_novel_preview_${currentEp.id}") {
                    SourceNovelPreviewCard(
                        sourceNovelText = currentEp.sourceNovelText,
                        expanded = showSourceNovelText,
                        onToggleExpanded = { showSourceNovelText = !showSourceNovelText }
                    )
                }
            }

            // Primary Batch & Director Actions
            if (selectedEpisodeId.isNotBlank()) {
                item(key = "batch_actions_header") {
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
                                        id = "shot_${UUID.randomUUID()}",
                                        episodeId = selectedEpisodeId,
                                        projectId = project.id,
                                        shotIndex = nextIndex,
                                        visualPrompt = "",
                                        dialogue = "",
                                        providerId = project.defaultProviderId
                                    )
                                    newShotId = editingShot?.id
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
                        val failedShotCountInline = episodeProgressById[selectedEpisodeId]?.failedShots
                            ?: shots.count { it.status == ShotStatus.FAILED }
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
                        QuickInsertShotPanel(
                            visualPrompt = newShotVisualPrompt,
                            onVisualPromptChange = { newShotVisualPrompt = it },
                            narration = newShotNarration,
                            onNarrationChange = { newShotNarration = it },
                            dialogue = newShotDialogue,
                            onDialogueChange = { newShotDialogue = it },
                            isInsertingShot = isInsertingShot,
                            onCancel = { showInsertShotPanel = false },
                            onConfirm = {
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
                        )
                    }

                    Spacer(modifier = Modifier.height(8.dp))
                    if (currentEp != null && (shots.isNotEmpty() || productionCostEstimate != null)) {
                        EpisodeCostEstimateCard(
                            episodeId = currentEp.id,
                            shots = shots,
                            enableAutoLipSync = enableAutoLipSync,
                            isEstimatingCost = isEstimatingCost,
                            productionCostEstimate = productionCostEstimate,
                            onEstimateEpisodeCost = onEstimateEpisodeCost
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                    }
                    DirectorDisclosureCard(
                        title = "自动制片与后台任务",
                        summary = "自动对口型${if (enableAutoLipSync) "已开" else "已关"} · 本集制作、全剧连产与后台执行"
                    ) {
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
                                    text = if (isBatchGenerating) "全自动导演制片中..." else "自动制作本集 · 从配音到成片",
                                    color = HuangguoColors.MangoGold,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.ExtraBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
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
                            ) { onToggleAutoLipSync() }
                            if (enableAutoLipSync) {
                                Text(
                                    text = "自动为近景/特写台词镜触发口型同步",
                                    color = HuangguoColors.WarningInk,
                                    fontSize = 11.sp,
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        }
                    }
                }
            }

            // P2 Progressive Disclosure: Collapsible Advanced Director Tools
            if (currentEp != null || selectedEpisodeId.isNotBlank()) {
                item(key = "advanced_director_tools_${selectedEpisodeId}") {
                    AdvancedDirectorToolsDisclosureCard(
                        expanded = showAdvancedDirectorTools,
                        onToggleExpanded = { showAdvancedDirectorTools = !showAdvancedDirectorTools },
                        currentEp = currentEp,
                        selectedEpisodeId = selectedEpisodeId,
                        shots = shots,
                        filteredShots = filteredShots,
                        videoConfigs = videoConfigs,
                        projectVideoOverride = projectVideoOverride,
                        projectModelOverride = projectModelOverride,
                        lockedShotIds = lockedShotIds,
                        selectedPresetShotId = selectedPresetShotId,
                        canUndo = canUndo,
                        canRedo = canRedo,
                        undoCount = undoCount,
                        redoCount = redoCount,
                        nextUndoLabel = nextUndoLabel,
                        nextRedoLabel = nextRedoLabel,
                        onUndoShotEdit = onUndoShotEdit,
                        onRedoShotEdit = onRedoShotEdit,
                        wave8MultiSelectMode = wave8MultiSelectMode,
                        onToggleWave8MultiSelectMode = { wave8MultiSelectMode = it },
                        wave8Selection = wave8Selection,
                        onWave8SelectionChange = { wave8Selection = it },
                        wave8Busy = wave8Busy,
                        onWave8BusyChange = { wave8Busy = it },
                        wave8Actions = wave8Actions,
                        onEnqueueBackgroundBatch = onEnqueueBackgroundBatch,
                        continuityStates = continuityStates,
                        continuityWarningsCount = continuityWarningsCount,
                        continuityWarningSummary = continuityWarningSummary,
                        isExtractingContinuity = isExtractingContinuity,
                        onAddContinuityState = onAddContinuityState,
                        onDeleteContinuityState = onDeleteContinuityState,
                        onAutoExtractContinuity = onAutoExtractContinuity,
                        promptPresets = promptPresets,
                        onApplyPresetToShot = onApplyPresetToShot,
                        onApplyPresetToEpisode = onApplyPresetToEpisode,
                        onSaveCustomPresetFromShot = onSaveCustomPresetFromShot,
                        onDeleteCustomPreset = onDeleteCustomPreset,
                        promptLintSummary = promptLintSummary,
                        promptRiskyShotCount = promptRiskyShotCount,
                        promptHighRiskCount = promptHighRiskCount,
                        pacingScore = pacingScore,
                        pacingSummary = pacingSummary,
                        onRunPromptLint = onRunPromptLint,
                        onAutoSanitizePrompts = onAutoSanitizePrompts,
                        onAnalyzePacing = onAnalyzePacing,
                        onAutoOptimizePacing = onAutoOptimizePacing,
                        onStatusMessage = onStatusMessage,
                        scope = scope
                    )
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

            itemsIndexed(filteredShots, key = { _, it -> it.id }) { _, shot ->
                val fullIndex = shots.indexOfFirst { it.id == shot.id }
                StoryboardShotCard(
                    projectVideoOverride = projectVideoOverride,
                    projectModelOverride = projectModelOverride,
                    shot = shot,
                    shots = shots,
                    fullIndex = fullIndex,
                    selectedEpisodeId = selectedEpisodeId,
                    characters = characters,
                    scenes = scenes,
                    videoConfigs = videoConfigs,
                    takes = takes,
                    busyShotActions = busyShotActions,
                    lockedShotIds = lockedShotIds,
                    episodeReviewNotes = episodeReviewNotes,
                    compiledPromptsByShot = compiledPromptsByShot,
                    isHighlighted = highlightedShotId == shot.id,
                    isReorderingShots = isReorderingShots,
                    editingLastFrameShotId = editingLastFrameShotId,
                    lastFrameUrlDraft = lastFrameUrlDraft,
                    onEditingLastFrameShotIdChange = { editingLastFrameShotId = it },
                    onLastFrameUrlDraftChange = { lastFrameUrlDraft = it },
                    expandedTakesShotId = expandedTakesShotId,
                    onToggleExpandedTakes = { id ->
                        expandedTakesShotId = if (expandedTakesShotId == id) null else id
                    },
                    expandedPromptShotId = expandedPromptShotId,
                    onToggleExpandedPrompt = { id ->
                        if (expandedPromptShotId == id) {
                            expandedPromptShotId = null
                        } else {
                            expandedPromptShotId = id
                            onPreviewCompiledPrompt(id)
                        }
                    },
                    expandedReviewShotId = expandedReviewShotId,
                    onToggleExpandedReview = { id ->
                        expandedReviewShotId = if (expandedReviewShotId == id) null else id
                    },
                    reviewNoteTagDraft = reviewNoteTagDraft,
                    onReviewNoteTagDraftChange = { reviewNoteTagDraft = it },
                    reviewNoteCommentDraft = reviewNoteCommentDraft,
                    onReviewNoteCommentDraftChange = { reviewNoteCommentDraft = it },
                    expandedExtractFrameShotId = expandedExtractFrameShotId,
                    onToggleExpandedExtractFrame = { id ->
                        expandedExtractFrameShotId = if (expandedExtractFrameShotId == id) null else id
                    },
                    extractFrameMsDraft = extractFrameMsDraft,
                    onExtractFrameMsDraftChange = { extractFrameMsDraft = it },
                    playingAudioShotId = playingAudioShotId,
                    onTogglePlayShotAudio = ::toggleShotAudioPlayback,
                    wave8MultiSelectMode = wave8MultiSelectMode,
                    wave8Selection = wave8Selection,
                    onToggleWave8SelectShot = { id -> wave8Selection = wave8Selection.toggle(id) },
                    wave8Busy = wave8Busy,
                    onWave8BusyChange = { wave8Busy = it },
                    wave8Actions = wave8Actions,
                    isCopyingShotVideo = isCopyingShotVideo,
                    isLoadingAbTakes = isLoadingAbTakes,
                    abCompareShotId = abCompareShot?.id,
                    onRequestAbCompare = { target ->
                        selectedPresetShotId = target.id
                        val loader = onLoadShotTakes
                        if (loader == null) {
                            onStatusMessage("当前环境暂未接入 Take A/B 对比服务")
                        } else {
                            scope.launch {
                                isLoadingAbTakes = true
                                try {
                                    val list = loader(target.id)
                                    abCompareShot = target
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
                    },
                    onRequestImportCustomAudio = { id ->
                        pendingAudioShotId = id
                        shotAudioPicker.launch("audio/*")
                    },
                    onRequestImportLocalVideo = { id ->
                        pendingVideoShotId = id
                        shotVideoPicker.launch("video/*")
                    },
                    onSaveShot = onSaveShot,
                    onDeleteShot = onDeleteShot,
                    onGenerateShot = onGenerateShot,
                    onEditShot = { newShotId = null; editingShot = it },
                    onGenerateKeyframe = onGenerateKeyframe,
                    onExtractPrevTailFrame = onExtractPrevTailFrame,
                    onGenerateShotAudio = onGenerateShotAudio,
                    onApplyLipSync = onApplyLipSync,
                    onUpdateShotLastFrame = onUpdateShotLastFrame,
                    onReorderShot = onReorderShot,
                    onUpdateShotTimeline = onUpdateShotTimeline,
                    onUpdateShotSfxTransition = onUpdateShotSfxTransition,
                    onUpdateShotAssetBindings = onUpdateShotAssetBindings,
                    onToggleShotLocked = onToggleShotLocked,
                    onDuplicateShot = onDuplicateShot,
                    onApplyPrevShotLastFrame = onApplyPrevShotLastFrame,
                    onListShotTakes = onListShotTakes,
                    onRestoreShotTake = onRestoreShotTake,
                    onAddReviewNote = onAddReviewNote,
                    onToggleReviewNoteResolved = onToggleReviewNoteResolved,
                    onDeleteReviewNote = onDeleteReviewNote,
                    onExtractShotFrameAtMs = onExtractShotFrameAtMs,
                    onSelectTake = onSelectTake,
                    onPreviewShot = onPreviewShot,
                    onSpeakDialogue = onSpeakDialogue,
                    onCopyCompiledPrompt = { text, msg ->
                        clipboardManager.setText(text)
                        onStatusMessage(msg)
                    },
                    onStatusMessage = onStatusMessage,
                    scope = scope
                )
            }
        }

        abCompareShot?.let { targetShot ->
            StoryboardAbCompareDialogHost(
                targetShot = targetShot,
                candidates = abCompareCandidates,
                onCandidatesUpdated = { abCompareCandidates = it },
                onDismiss = {
                    abCompareShot = null
                    abCompareCandidates = emptyList()
                },
                onLoadShotTakes = onLoadShotTakes,
                onSelectFinalTake = onSelectFinalTake,
                onCleanupObsoleteTakes = onCleanupObsoleteTakes,
                onStatusMessage = onStatusMessage,
                scope = scope
            )
        }

        editingShot?.let { target ->
            EditShotDialog(
                shot = target,
                errorMessage = dialogError,
                saving = creatingShot,
                characters = characters,
                scenes = scenes,
                onUploadLocalImage = onUploadLocalImage,
                onDismiss = { if (!creatingShot) editingShot = null },
                onSave = { updated ->
                    if (newShotId != target.id && onSaveEditedShot != null) {
                        if (!creatingShot) scope.launch {
                            creatingShot = true
                            try {
                                onSaveEditedShot(target, updated).fold(
                                    onSuccess = { editingShot = null },
                                    onFailure = { dialogError = "保存失败：${it.message}" }
                                )
                            } finally {
                                creatingShot = false
                            }
                        }
                    } else if (newShotId != target.id || onCreateShot == null) {
                        onSaveShot(updated)
                        editingShot = null
                    } else if (!creatingShot) {
                        creatingShot = true
                        scope.launch {
                            try {
                                onCreateShot(updated).fold(
                                    onSuccess = {
                                        editingShot = null
                                        onStatusMessage("已新增分镜 #${it.shotIndex}")
                                    },
                                    onFailure = { onStatusMessage("新增失败：${it.message}") }
                                )
                            } finally {
                                creatingShot = false
                            }
                        }
                    }
                }
            )
        }
    }
}

fun inferAudioExtensionFromMimeType(mimeType: String?): String {
    val normalized = mimeType?.trim()?.lowercase(Locale.US).orEmpty()
    return when {
        normalized.contains("mpeg") || normalized.contains("mp3") -> ".mp3"
        normalized.contains("mp4") || normalized.contains("m4a") || normalized.contains("aac") -> ".m4a"
        normalized.contains("ogg") || normalized.contains("opus") || normalized.contains("vorbis") -> ".ogg"
        normalized.contains("wav") || normalized.contains("wave") || normalized.contains("x-wav") -> ".wav"
        else -> ".wav"
    }
}
