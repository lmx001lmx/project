package com.huangguo.drama.ui.workbench

import android.os.Build
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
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
import com.huangguo.drama.copyBounded
import com.huangguo.drama.data.AudioVideoSyncIssue
import com.huangguo.drama.data.ProjectBackupSummary
import com.huangguo.drama.data.ReviewIssueTag
import com.huangguo.drama.data.FilmPlayback
import com.huangguo.drama.data.ShotReviewNote
import com.huangguo.drama.data.local.EpisodeShotProgressRow
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.ShotStatus
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.domain.model.SubtitleStylePreset
import com.huangguo.drama.domain.model.VideoAspectRatio
import com.huangguo.drama.data.EpisodeAssemblyOptions
import com.huangguo.drama.data.EpisodeFinishingOptions
import com.huangguo.drama.media.BgmMoodPreset
import com.huangguo.drama.media.CoverAspectPreset
import com.huangguo.drama.media.EpisodeQaReport
import com.huangguo.drama.media.ExportQualityPreset
import com.huangguo.drama.media.FilmColorGrade
import com.huangguo.drama.media.PublishPlatformPreset
import com.huangguo.drama.media.ReframeMode
import com.huangguo.drama.media.SubtitleBurnInConfig
import com.huangguo.drama.media.TransitionDurationPreset
import com.huangguo.drama.media.WatermarkConfig
import com.huangguo.drama.media.WatermarkCorner
import com.huangguo.drama.ui.components.HuangguoIcons
import com.huangguo.drama.ui.components.MangoGradientButton
import com.huangguo.drama.ui.components.DirectorDisclosureCard
import com.huangguo.drama.ui.theme.HuangguoColors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.Reader

private const val MAX_ASSEMBLE_BGM_BYTES = 256L * 1024 * 1024

// 草稿还会进入 rememberSaveable；读取与粘贴共用上限，禁止截断后回填半份时间轴。
internal const val MAX_ASSEMBLE_SRT_CHARS = 128 * 1024
private const val SRT_TOO_LARGE = "SRT 超过 $MAX_ASSEMBLE_SRT_CHARS 字符，请按集拆分后导入"

internal fun readAssembleSrt(reader: Reader): String {
    val text = StringBuilder()
    val buffer = CharArray(4096)
    while (true) {
        val read = reader.read(buffer, 0, minOf(buffer.size, MAX_ASSEMBLE_SRT_CHARS + 1 - text.length))
        if (read == -1) break
        require(read > 0) { "读取 SRT 文件失败" }
        require(text.length + read <= MAX_ASSEMBLE_SRT_CHARS) { SRT_TOO_LARGE }
        text.append(buffer, 0, read)
    }
    return text.toString().removePrefix("\uFEFF")
}

private enum class AssemblyRequest { EXPORT, BACKGROUND }

private fun readableClip(path: String): Boolean = File(path).let { it.isFile && it.canRead() && it.length() > 0L }

internal fun missingVoiceoverIndexes(shots: List<StoryboardShot>): List<Int> = shots.mapNotNull { shot ->
    if ((shot.dialogue.isNotBlank() || shot.narration.isNotBlank()) &&
        (shot.localAudioPath.isBlank() || !readableClip(shot.localAudioPath))
    ) shot.shotIndex else null
}

internal data class AssembleMediaReadinessSnapshot(
    val readyClipShotIds: Set<String> = emptySet(),
    val audioReadyCount: Int = 0
)

internal data class AssembleExportArtifactsSnapshot(
    val hasExportedMp4: Boolean = false,
    val hasExportedSrt: Boolean = false,
    val hasCoverPoster: Boolean = false,
    val hasJianyingZip: Boolean = false
)

internal fun computeAssembleMediaReadiness(
    shots: List<StoryboardShot>,
    fileExists: (String) -> Boolean = ::readableClip
): AssembleMediaReadinessSnapshot {
    val readyIds = LinkedHashSet<String>()
    var audioCount = 0
    for (shot in shots) {
        if (shot.status == ShotStatus.COMPLETED &&
            ((shot.lipSyncedVideoPath.isNotBlank() && fileExists(shot.lipSyncedVideoPath)) ||
                (shot.localVideoPath.isNotBlank() && fileExists(shot.localVideoPath)))
        ) {
            readyIds.add(shot.id)
        }
        if (shot.localAudioPath.isNotBlank() && fileExists(shot.localAudioPath)) {
            audioCount++
        }
    }
    return AssembleMediaReadinessSnapshot(
        readyClipShotIds = readyIds,
        audioReadyCount = audioCount
    )
}

internal fun computeAssembleExportArtifactsSnapshot(
    exportedVideoPath: String,
    lastExportedSrtFile: File?,
    lastCoverPosterFile: File?,
    lastJianyingZipFile: File?,
    fileNonEmptyExists: (File) -> Boolean = { f -> f.exists() && f.length() > 0L }
): AssembleExportArtifactsSnapshot {
    val exportedMp4 = exportedVideoPath.takeIf { it.isNotBlank() }?.let { File(it) }
    return AssembleExportArtifactsSnapshot(
        hasExportedMp4 = exportedMp4 != null && fileNonEmptyExists(exportedMp4),
        hasExportedSrt = lastExportedSrtFile != null && fileNonEmptyExists(lastExportedSrtFile),
        hasCoverPoster = lastCoverPosterFile != null && fileNonEmptyExists(lastCoverPosterFile),
        hasJianyingZip = lastJianyingZipFile != null && fileNonEmptyExists(lastJianyingZipFile)
    )
}

@Composable
internal fun ProjectStudioAssembleTabHost(
    project: DramaProject,
    characters: List<CharacterAsset>,
    episodes: List<Episode>,
    allShots: List<StoryboardShot>,
    onAssembleEpisode: suspend (episodeId: String, burnSubtitles: Boolean, bgmFile: File?, onProgress: (Int) -> Unit) -> Result<String>,
    onPublishToTheater: suspend (episodeId: String) -> Result<Unit>,
    onOpenTheater: () -> Unit,
    onExportJianyingDraft: suspend (String) -> Result<String> = { Result.failure(UnsupportedOperationException()) },
    onExportEpisodeSrt: suspend (String) -> Result<File> = { Result.failure(UnsupportedOperationException("未配置SRT导出")) },
    onAssembleEpisodeWithBgmVolume: (suspend (episodeId: String, burnSubtitles: Boolean, bgmFile: File?, bgmVolume: Float, onProgress: (Int) -> Unit) -> Result<String>)? = null,
    onAssembleEpisodeWithOptions: (suspend (episodeId: String, burnSubtitles: Boolean, bgmFile: File?, bgmVolume: Float, includeCliffhangerEndCard: Boolean, filmColorGrade: FilmColorGrade) -> Result<String>)? = null,
    onReorderShot: suspend (episodeId: String, shotId: String, moveUp: Boolean) -> Boolean = { _, _, _ -> false },
    onGenerateBuiltInBgm: suspend (episodeId: String, preset: BgmMoodPreset) -> Result<File> = { _, _ -> Result.failure(UnsupportedOperationException("未配置内置情绪BGM")) },
    onGenerateCoverPoster: suspend (episodeId: String) -> Result<File> = { Result.failure(UnsupportedOperationException("未配置封面海报生成")) },
    onExportJianyingZip: suspend (episodeId: String, bgmFile: File?) -> Result<File> = { _, _ -> Result.failure(UnsupportedOperationException("未配置剪映草稿打包")) },
    onUpdateShotTimeline: suspend (shotId: String, trimStartMs: Long, trimEndMs: Long, audioOffsetMs: Long) -> Unit = { _, _, _, _ -> },
    onUpdateEpisodeSubtitleStyle: suspend (episodeId: String, subtitleStyleId: String) -> Unit = { _, _ -> },
    onUpdateEpisodeBgmPath: suspend (episodeId: String, bgmPath: String) -> Unit = { _, _ -> },
    onLoadEpisodeBgmPath: suspend (episodeId: String) -> String = { "" },
    onInspectExportedEpisode: suspend (episodeId: String) -> Result<EpisodeQaReport> = { Result.failure(UnsupportedOperationException("未配置成片质检")) },
    onExportProjectBackup: (suspend (projectId: String) -> Result<ProjectBackupSummary>)? = null,
    onMergeChaptersToLongFilm: (suspend (projectId: String, episodeIds: List<String>) -> Result<Pair<File, File>>)? = null,
    onCleanupProjectCache: (suspend (projectId: String) -> Result<Long>)? = null,
    onBuildLongFilmChapters: (suspend (projectId: String, episodeIds: List<String>) -> Result<String>)? = null,
    onExportStoryboardMarkdown: (suspend (projectId: String, episodeId: String?) -> Result<File>)? = null,
    onExportLongFilmToGallery: (suspend (videoPath: String, displayTitle: String) -> Result<String>)? = null,
    onAssembleEpisodeFull: (suspend (episodeId: String, burnSubtitles: Boolean, bgmFile: File?, bgmVolume: Float, includeCliffhangerEndCard: Boolean, includeChapterTitleCard: Boolean, filmColorGrade: FilmColorGrade, onProgress: (Int) -> Unit) -> Result<String>)? = null,
    lockedShotIds: Set<String>,
    onExportPortableZip: (suspend (projectId: String) -> Result<File>)? = null,
    onInspectAudioVideoSync: (suspend (episodeId: String) -> List<AudioVideoSyncIssue>)? = null,
    onCalibrateShotDurations: (suspend (episodeId: String) -> Result<Int>)? = null,
    onExportAudiobook: (suspend (episodeId: String) -> Result<Pair<File, File>>)? = null,
    onExportWebVtt: (suspend (episodeId: String) -> Result<File>)? = null,
    onImportEditedSrt: (suspend (episodeId: String, srtContent: String) -> Result<Int>)? = null,
    onExportStoryboardHtml: (suspend (episodeId: String) -> Result<File>)? = null,
    onExportMultiChapterJianying: (suspend (projectId: String, episodeIds: List<String>) -> Result<File>)? = null,
    onGenerateCustomLongFilmCover: (suspend (projectId: String, customTitle: String, customSubtitle: String, badgeText: String) -> Result<File>)? = null,
    onBuildPublishMetadataKit: (suspend (projectId: String, episodeIds: List<String>) -> Result<String>)? = null,
    onAssembleEpisodePro: (suspend (episodeId: String, burnSubtitles: Boolean, bgmFile: File?, bgmVolume: Float, includeCliffhangerEndCard: Boolean, includeChapterTitleCard: Boolean, filmColorGrade: FilmColorGrade, watermarkText: String, qualityPreset: ExportQualityPreset, onProgress: (Int) -> Unit) -> Result<String>)? = null,
    onRenderingActiveChanged: ((Boolean) -> Unit)? = null,
    episodeProgressById: Map<String, EpisodeShotProgressRow>,
    onAssembleEpisodeWithCache: (suspend (episodeId: String, burnSubtitles: Boolean, bgmFile: File?, bgmVolume: Float, includeCliffhangerEndCard: Boolean, includeChapterTitleCard: Boolean, filmColorGrade: FilmColorGrade, watermarkText: String, qualityPreset: ExportQualityPreset, reuseCachedIfUnchanged: Boolean, onProgress: (Int) -> Unit) -> Result<String>)? = null,
    wave2Actions: ProjectStudioWave2Actions,
    wave3Actions: ProjectStudioWave3Actions = ProjectStudioWave3Actions(),
    scope: CoroutineScope,
    session: ProjectStudioSessionState,
    episodeState: ProjectStudioEpisodeState,
    selectedEpisodeId: String,
    selectEpisode: (String) -> Unit,
    onReframeEpisodeVideo: (targetAspect: String) -> Unit = {},
    onReframeEpisodeVideoWithMode: ((targetAspect: String, mode: ReframeMode) -> Unit)? = null,
    onExportFcpXmlPackageZip: () -> Unit = {},
    onEnqueueBackgroundAssemble: () -> Unit = {},
    onEnqueueBackgroundMergeLongFilm: (List<String>) -> Unit = {},
    onBatchAssembleAndArchiveEpisodes: (List<String>) -> Unit = {},
    onUpdateEpisodeDefaultTransition: (suspend (episodeId: String, transitionType: String) -> Unit)? = null,
    onGenerateCoverPosterWithAspect: (suspend (episodeId: String, preset: CoverAspectPreset) -> Result<File>)? = null,
    onFinishingConfigChanged: ((subtitleBurnInConfig: SubtitleBurnInConfig, transitionDurationPreset: TransitionDurationPreset, watermarkConfig: WatermarkConfig, coverAspectPreset: CoverAspectPreset) -> Unit)? = null,
    finishingState: AssembleFinishingUiState? = null,
    onRenderEpisode: (suspend (String, Boolean, EpisodeAssemblyOptions, File?, (Int) -> Unit) -> Result<String>)? = null,
    onQueueEpisodeRender: ((String, Boolean, EpisodeAssemblyOptions) -> Unit)? = null,
    onFinishingStateChange: ((AssembleFinishingUiState) -> Unit)? = null
) {
    val clipboardManager = LocalClipboardManager.current
    val effectiveFinishingState: AssembleFinishingUiState
    val updateFinishingState: (AssembleFinishingUiState) -> Unit
    if (finishingState != null) {
        effectiveFinishingState = finishingState
        updateFinishingState = onFinishingStateChange ?: {}
    } else {
        val currentEpForDefaults = episodes.firstOrNull { it.id == selectedEpisodeId }
        var localFinishingState by rememberSaveable(
            project.id,
            selectedEpisodeId,
            stateSaver = AssembleFinishingUiStateSaver
        ) {
            mutableStateOf(
                AssembleFinishingUiState.defaultFor(
                    projectTitle = project.title,
                    projectAspectRatio = project.aspectRatio,
                    episodeCount = episodes.size,
                    episodeBurnSubtitles = currentEpForDefaults?.burnSubtitles ?: true
                )
            )
        }
        var syncedDefaultCoverSubtitle by remember(project.id, selectedEpisodeId) {
            mutableStateOf("共 ${episodes.size} 章完整合集")
        }
        var syncedEpisodeBurnSubtitles by remember(project.id, selectedEpisodeId) {
            mutableStateOf(currentEpForDefaults?.burnSubtitles)
        }
        LaunchedEffect(project.id, selectedEpisodeId, episodes.size, currentEpForDefaults?.burnSubtitles) {
            val targetSubtitle = "共 ${episodes.size} 章完整合集"
            val currentState = localFinishingState
            var updated = currentState
            if (episodes.isNotEmpty() &&
                (currentState.customCoverSubtitle == syncedDefaultCoverSubtitle ||
                    currentState.customCoverSubtitle == "共 0 章完整合集" ||
                    currentState.customCoverSubtitle.isBlank()) &&
                currentState.customCoverSubtitle != targetSubtitle
            ) {
                updated = updated.copy(customCoverSubtitle = targetSubtitle)
            }
            if (episodes.isNotEmpty()) {
                syncedDefaultCoverSubtitle = targetSubtitle
            }
            val epBurn = currentEpForDefaults?.burnSubtitles
            if (epBurn != null) {
                val prevSynced = syncedEpisodeBurnSubtitles
                val isUneditedBurn = (prevSynced == null && currentState.burnSubtitles) ||
                    (prevSynced != null && currentState.burnSubtitles == prevSynced)
                if (isUneditedBurn && currentState.burnSubtitles != epBurn) {
                    updated = updated.copy(burnSubtitles = epBurn)
                }
                syncedEpisodeBurnSubtitles = epBurn
            }
            if (updated != currentState) {
                localFinishingState = updated
            }
        }
        effectiveFinishingState = localFinishingState
        updateFinishingState = { updated ->
            if (onFinishingStateChange != null) {
                onFinishingStateChange(updated)
            } else {
                localFinishingState = updated
            }
        }
    }
    AssembleAndPublishTab(
        projectTitle = project.title,
        projectAspectRatio = project.aspectRatio,
        characters = characters,
        episodes = episodes,
        selectedEpisodeId = selectedEpisodeId,
        isMergingLongFilm = session.isMergingLongFilm,
        lastLongFilmOutput = session.lastLongFilmOutput,
        lastLongFilmPath = session.lastLongFilmPath,
        isExportingLongFilmToGallery = session.isExportingLongFilmToGallery,
        onExportLongFilmToGallery = { videoPath, displayTitle ->
            val galleryExporter = onExportLongFilmToGallery
            if (galleryExporter == null) {
                session.statusBanner = "当前环境暂未接入相册导出服务"
            } else if (!session.isExportingLongFilmToGallery) {
                scope.launch {
                    session.isExportingLongFilmToGallery = true
                    session.statusBanner = "正在保存长片..."
                    try {
                        val res = galleryExporter(videoPath, displayTitle)
                        session.statusBanner = res.fold(
                            onSuccess = { saved ->
                                if (saved.startsWith("content://")) "长片已保存到系统相册"
                                else "长片已保存至 $saved"
                            },
                            onFailure = { err -> "保存长片失败：${err.message ?: "未知错误"}" }
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        session.statusBanner = "保存长片失败：${e.message ?: "未知错误"}"
                    } finally {
                        session.isExportingLongFilmToGallery = false
                    }
                }
            }
        },
        isExportingMarkdown = session.isExportingMarkdown,
        onExportStoryboardMarkdown = { epId ->
            val mdExporter = onExportStoryboardMarkdown
            if (mdExporter == null) {
                session.statusBanner = "当前环境暂未接入分镜脚本导出服务"
            } else if (!session.isExportingMarkdown) {
                scope.launch {
                    session.isExportingMarkdown = true
                    session.statusBanner = "正在导出分镜脚本 (.md)..."
                    try {
                        val res = mdExporter(project.id, epId)
                        session.statusBanner = res.fold(
                            onSuccess = { file -> "分镜脚本已导出：${file.name}" },
                            onFailure = { err -> "导出分镜脚本失败：${err.message ?: "未知错误"}" }
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        session.statusBanner = "导出分镜脚本失败：${e.message ?: "未知错误"}"
                    } finally {
                        session.isExportingMarkdown = false
                    }
                }
            }
        },
        onMergeChaptersToLongFilm = { episodeIds ->
            val merger = onMergeChaptersToLongFilm
            if (merger == null) {
                session.statusBanner = "当前环境暂未接入多章合片导出服务"
            } else if (episodeIds.isEmpty()) {
                session.statusBanner = "暂无已成片章节可供合片导出"
            } else if (!session.isMergingLongFilm && !session.isAssembling) {
                val exportJob = scope.launch {
                    session.isMergingLongFilm = true
                    onRenderingActiveChanged?.invoke(true)
                    session.statusBanner = "正在合并 ${episodeIds.size} 个已成片章节为完整长视频..."
                    try {
                        val res = merger(project.id, episodeIds)
                        session.statusBanner = res.fold(
                            onSuccess = { pair ->
                                session.lastLongFilmOutput = pair
                                session.lastLongFilmPath = pair.first.absolutePath
                                "多章合片完成：${pair.first.name} + ${pair.second.name}"
                            },
                            onFailure = { err -> "多章合片失败：${err.message ?: "未知错误"}" }
                        )
                    } catch (e: CancellationException) {
                        session.statusBanner = "已取消多章合片导出"
                        throw e
                    } catch (e: Exception) {
                        session.statusBanner = "多章合片失败：${e.message ?: "未知错误"}"
                    } finally {
                        session.isMergingLongFilm = false
                        onRenderingActiveChanged?.invoke(false)
                        session.exportJobTracker.clearIfSame(coroutineContext[Job])
                    }
                }
                session.exportJobTracker.track(exportJob)
            }
        },
        isBuildingChapterTimestamps = session.isBuildingChapterTimestamps,
        onBuildLongFilmChapters = { episodeIds ->
            val builder = onBuildLongFilmChapters
            if (builder == null) {
                session.statusBanner = "当前环境暂未接入章节时间码目录服务"
            } else if (episodeIds.isEmpty()) {
                session.statusBanner = "请先勾选至少一个已成片章节"
            } else if (!session.isBuildingChapterTimestamps) {
                scope.launch {
                    session.isBuildingChapterTimestamps = true
                    session.statusBanner = "正在生成 ${episodeIds.size} 个章节的时间码目录..."
                    try {
                        val res = builder(project.id, episodeIds)
                        session.statusBanner = res.fold(
                            onSuccess = { timestamps ->
                                val trimmed = timestamps.trim()
                                if (trimmed.isBlank()) {
                                    "未能生成有效的章节时间码目录"
                                } else {
                                    clipboardManager.setText(AnnotatedString(trimmed))
                                    val preview = trimmed.lineSequence()
                                        .take(2)
                                        .joinToString(" / ")
                                        .let { if (it.length > 60) "${it.take(60)}..." else it }
                                    "已复制章节时间码目录到剪贴板：$preview"
                                }
                            },
                            onFailure = { err -> "生成章节时间码失败：${err.message ?: "未知错误"}" }
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        session.statusBanner = "生成章节时间码失败：${e.message ?: "未知错误"}"
                    } finally {
                        session.isBuildingChapterTimestamps = false
                    }
                }
            }
        },
        isCleaningCache = session.isCleaningCache,
        onCleanupProjectCache = {
            val cleaner = onCleanupProjectCache
            if (cleaner == null) {
                session.statusBanner = "当前环境暂未接入临时缓存清理服务"
            } else if (!session.isCleaningCache && !session.isAssembling && !session.isMergingLongFilm) {
                scope.launch {
                    session.isCleaningCache = true
                    session.statusBanner = "正在清理已成片章节临时缓存..."
                    try {
                        val res = cleaner(project.id)
                        session.statusBanner = res.fold(
                            onSuccess = { freedBytes ->
                                "已清理临时缓存，释放空间 ${formatQaFileSize(freedBytes)}"
                            },
                            onFailure = { err -> "清理临时缓存失败：${err.message ?: "未知错误"}" }
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        session.statusBanner = "清理临时缓存失败：${e.message ?: "未知错误"}"
                    } finally {
                        session.isCleaningCache = false
                    }
                }
            }
        },
        onSelectEpisode = selectEpisode,
        episodeProgressById = episodeProgressById,
        shots = allShots.filter { it.episodeId == selectedEpisodeId }.sortedBy { it.shotIndex },
        lockedShotIds = lockedShotIds,
        isMerging = session.isAssembling,
        isExportingJianying = session.isExportingJianying,
        isExportingSrt = session.isExportingSrt,
        isGeneratingCover = session.isGeneratingCover,
        isExportingZip = session.isExportingZip,
        isPublishing = session.isPublishing,
        mergeProgress = session.mergeProgress,
        onPreviewSequence = { episodeState.preview = it },
        hasActiveExportJob = session.exportJobTracker.hasActiveJob,
        onCancelExport = {
            session.exportJobTracker.cancelActive()
            session.statusBanner = "正在取消导出任务..."
        },
        onAssemble = { epId, burnSubtitles, bgmFile, options ->
            if (!session.isAssembling && !session.isMergingLongFilm) {
                val bgmVolume = options.bgmVolume
                val includeCliffhangerEndCard = options.includeCliffhangerEndCard
                val includeChapterTitleCard = options.includeChapterTitleCard
                val filmColorGrade = options.filmColorGrade
                val watermarkText = options.finishing.watermark.text
                val qualityPreset = options.qualityPreset
                val reuseCachedIfUnchanged = options.reuseCachedIfUnchanged
                val exportJob = scope.launch {
                    session.isAssembling = true
                    onRenderingActiveChanged?.invoke(true)
                    session.mergeProgress = 0
                    try {
                        val progressCb: (Int) -> Unit = { pct ->
                            scope.launch { session.mergeProgress = pct }
                        }
                        val res = when {
                            onRenderEpisode != null -> onRenderEpisode(epId, burnSubtitles, options, bgmFile, progressCb)
                            onAssembleEpisodeWithCache != null -> {
                                onAssembleEpisodeWithCache(
                                    epId,
                                    burnSubtitles,
                                    bgmFile,
                                    bgmVolume,
                                    includeCliffhangerEndCard,
                                    includeChapterTitleCard,
                                    filmColorGrade,
                                    watermarkText.trim(),
                                    qualityPreset,
                                    reuseCachedIfUnchanged,
                                    progressCb
                                )
                            }
                            onAssembleEpisodePro != null -> {
                                onAssembleEpisodePro(
                                    epId,
                                    burnSubtitles,
                                    bgmFile,
                                    bgmVolume,
                                    includeCliffhangerEndCard,
                                    includeChapterTitleCard,
                                    filmColorGrade,
                                    watermarkText.trim(),
                                    qualityPreset,
                                    progressCb
                                )
                            }
                            onAssembleEpisodeFull != null -> {
                                onAssembleEpisodeFull(
                                    epId,
                                    burnSubtitles,
                                    bgmFile,
                                    bgmVolume,
                                    includeCliffhangerEndCard,
                                    includeChapterTitleCard,
                                    filmColorGrade,
                                    progressCb
                                )
                            }
                            onAssembleEpisodeWithOptions != null -> {
                                onAssembleEpisodeWithOptions(
                                    epId,
                                    burnSubtitles,
                                    bgmFile,
                                    bgmVolume,
                                    includeCliffhangerEndCard,
                                    filmColorGrade
                                )
                            }
                            onAssembleEpisodeWithBgmVolume != null -> {
                                onAssembleEpisodeWithBgmVolume(epId, burnSubtitles, bgmFile, bgmVolume, progressCb)
                            }
                            else -> {
                                onAssembleEpisode(epId, burnSubtitles, bgmFile, progressCb)
                            }
                        }
                        session.statusBanner = res.fold(
                            onSuccess = {
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) "单集多轨 MP4 已合成并保存到系统相册"
                                else "单集多轨 MP4 已合成并保存到应用专属影片目录"
                            },
                            onFailure = { "合成失败：${it.message}" }
                        )
                    } catch (e: CancellationException) {
                        session.statusBanner = "已取消单集视频导出"
                        throw e
                    } catch (e: Exception) {
                        session.statusBanner = "合成失败：${e.message}"
                    } finally {
                        session.isAssembling = false
                        onRenderingActiveChanged?.invoke(false)
                        session.mergeProgress = 0
                        session.exportJobTracker.clearIfSame(coroutineContext[Job])
                    }
                }
                session.exportJobTracker.track(exportJob)
            }
        },
        lastExportedSrtFile = episodeState.lastExportedSrtFile,
        lastCoverPosterFile = episodeState.lastCoverPosterFile,
        lastJianyingZipFile = episodeState.lastJianyingZipFile,
        onGenerateBuiltInBgm = onGenerateBuiltInBgm,
        onStatusMessage = { msg -> session.statusBanner = msg },
        onExportSrt = { epId ->
            if (!session.isExportingSrt) {
                scope.launch {
                    session.isExportingSrt = true
                    session.statusBanner = "正在导出 SRT 字幕文件..."
                    try {
                        val res = onExportEpisodeSrt(epId)
                        session.statusBanner = res.fold(
                            onSuccess = { file ->
                                if (selectedEpisodeId == epId) {
                                    episodeState.lastExportedSrtFile = file
                                }
                                "SRT 字幕已导出：${file.name}"
                            },
                            onFailure = { "SRT 导出失败：${it.message}" }
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        session.statusBanner = "SRT 导出失败：${e.message}"
                    } finally {
                        session.isExportingSrt = false
                    }
                }
            }
        },
        onExportJianying = { epId ->
            if (!session.isExportingJianying) {
                scope.launch {
                    session.isExportingJianying = true
                    session.statusBanner = "正在导出剪映草稿包..."
                    try {
                        val res = onExportJianyingDraft(epId)
                        session.statusBanner = res.fold(
                            onSuccess = { "剪映草稿包已导出：$it" },
                            onFailure = { "草稿导出失败：${it.message}" }
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        session.statusBanner = "草稿导出失败：${e.message}"
                    } finally {
                        session.isExportingJianying = false
                    }
                }
            }
        },
        onPublish = { epId ->
            if (!session.isPublishing) {
                scope.launch {
                    session.isPublishing = true
                    try {
                        val res = onPublishToTheater(epId)
                        session.statusBanner = res.fold(
                            onSuccess = { "已发布到本机影视剧场，可在本项目中查看" },
                            onFailure = { "发布失败：${it.message}" }
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        session.statusBanner = "发布失败：${e.message}"
                    } finally {
                        session.isPublishing = false
                    }
                }
            }
        },
        onGenerateCoverPoster = { epId ->
            if (!session.isGeneratingCover) {
                scope.launch {
                    session.isGeneratingCover = true
                    session.statusBanner = "正在生成 ${project.aspectRatio} 封面海报..."
                    try {
                        val res = onGenerateCoverPoster(epId)
                        session.statusBanner = res.fold(
                            onSuccess = { file ->
                                if (selectedEpisodeId == epId) {
                                    episodeState.lastCoverPosterFile = file
                                }
                                "${project.aspectRatio} 封面海报已生成：${file.absolutePath}"
                            },
                            onFailure = { "封面海报生成失败：${it.message}" }
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        session.statusBanner = "封面海报生成失败：${e.message}"
                    } finally {
                        session.isGeneratingCover = false
                    }
                }
            }
        },
        onUpdateSubtitleStyle = { epId, styleId ->
            scope.launch {
                try {
                    onUpdateEpisodeSubtitleStyle(epId, styleId)
                    session.statusBanner = "字幕模板已切换：${SubtitleStylePreset.fromId(styleId).label}"
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    session.statusBanner = "切换字幕模板失败：${e.message}"
                }
            }
        },
        onUpdateEpisodeBgmPath = onUpdateEpisodeBgmPath,
        onLoadEpisodeBgmPath = onLoadEpisodeBgmPath,
        onExportJianyingZip = { epId, bgmFile ->
            if (!session.isExportingZip) {
                scope.launch {
                    session.isExportingZip = true
                    session.statusBanner = "正在打包剪映草稿 ZIP..."
                    try {
                        val res = onExportJianyingZip(epId, bgmFile)
                        session.statusBanner = res.fold(
                            onSuccess = { file ->
                                if (selectedEpisodeId == epId) {
                                    episodeState.lastJianyingZipFile = file
                                }
                                "剪映草稿 ZIP 已打包：${file.name}"
                            },
                            onFailure = { "剪映草稿 ZIP 打包失败：${it.message}" }
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        session.statusBanner = "剪映草稿 ZIP 打包失败：${e.message}"
                    } finally {
                        session.isExportingZip = false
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
        onReorderShots = { epId, fromIndex, toIndex ->
            val epShots = allShots.filter { it.episodeId == epId }.sortedBy { it.shotIndex }
            if (!session.isReorderingShots && fromIndex in epShots.indices && toIndex in epShots.indices && fromIndex != toIndex) {
                val movingShotId = epShots[fromIndex].id
                val moveUp = toIndex < fromIndex
                val steps = kotlin.math.abs(toIndex - fromIndex)
                scope.launch {
                    session.isReorderingShots = true
                    try {
                        var movedAny = false
                        repeat(steps) {
                            if (onReorderShot(epId, movingShotId, moveUp)) {
                                movedAny = true
                            }
                        }
                        if (movedAny) {
                            session.statusBanner = if (moveUp) "已在时间轴上移分镜顺序" else "已在时间轴下移分镜顺序"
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
        isExportingPortableZip = session.isExportingPortableZip,
        lastPortableZipFile = session.lastPortableZipFile,
        onExportPortableZip = {
            val exporter = onExportPortableZip
            if (exporter == null) {
                session.statusBanner = "当前环境暂未接入跨设备工程包导出服务"
            } else if (!session.isExportingPortableZip) {
                scope.launch {
                    session.isExportingPortableZip = true
                    session.statusBanner = "正在打包跨设备工程包 (.zip)..."
                    try {
                        val res = exporter(project.id)
                        session.statusBanner = res.fold(
                            onSuccess = { zipFile ->
                                session.lastPortableZipFile = zipFile
                                "跨设备工程包已导出：${zipFile.name}"
                            },
                            onFailure = { err -> "导出跨设备工程包失败：${err.message ?: "未知错误"}" }
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        session.statusBanner = "导出跨设备工程包失败：${e.message ?: "未知错误"}"
                    } finally {
                        session.isExportingPortableZip = false
                    }
                }
            }
        },
        isExportingBackup = session.isExportingBackup,
        lastProjectBackup = session.lastProjectBackup,
        onExportProjectBackup = {
            val exporter = onExportProjectBackup
            if (exporter == null) {
                session.statusBanner = "未配置项目工程备份导出服务"
            } else if (!session.isExportingBackup) {
                scope.launch {
                    session.isExportingBackup = true
                    session.statusBanner = "正在导出项目工程备份 (.json)..."
                    try {
                        val res = exporter(project.id)
                        session.statusBanner = res.fold(
                            onSuccess = { summary ->
                                session.lastProjectBackup = summary
                                "项目工程备份已导出：${summary.filePath}（${summary.episodeCount}集 · ${summary.characterCount}角色 · ${summary.sceneCount}场景 · ${summary.shotCount}镜）"
                            },
                            onFailure = { "项目工程备份导出失败：${it.message}" }
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        session.statusBanner = "项目工程备份导出失败：${e.message}"
                    } finally {
                        session.isExportingBackup = false
                    }
                }
            }
        },
        isInspectingQa = session.isInspectingQa,
        qaReport = session.qaReportsByEpisode[selectedEpisodeId],
        onInspectQa = { epId ->
            if (!session.isInspectingQa) {
                scope.launch {
                    session.isInspectingQa = true
                    session.statusBanner = "正在执行成片发布前质检验收..."
                    try {
                        val res = onInspectExportedEpisode(epId)
                        session.statusBanner = res.fold(
                            onSuccess = { report ->
                                session.qaReportsByEpisode = session.qaReportsByEpisode + (epId to report)
                                report.summary
                            },
                            onFailure = { "成片质检失败：${it.message}" }
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        session.statusBanner = "成片质检失败：${e.message}"
                    } finally {
                        session.isInspectingQa = false
                    }
                }
            }
        },
        isInspectingSync = session.isInspectingSync,
        isCalibratingDurations = session.isCalibratingDurations,
        syncIssues = session.syncIssuesByEpisode[selectedEpisodeId],
        onInspectAudioVideoSync = { epId ->
            val inspector = onInspectAudioVideoSync
            if (inspector == null) {
                session.statusBanner = "当前环境暂未接入音画时长自检服务"
            } else if (!session.isInspectingSync) {
                scope.launch {
                    session.isInspectingSync = true
                    session.statusBanner = "正在执行本集音画时长自检..."
                    try {
                        val issues = inspector(epId)
                        session.syncIssuesByEpisode = session.syncIssuesByEpisode + (epId to issues)
                        session.statusBanner = if (issues.isEmpty()) {
                            "音画时长自检通过，暂无偏差分镜"
                        } else {
                            "发现 ${issues.size} 个分镜存在音画时长偏差，可一键校准"
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        session.statusBanner = "音画时长自检失败：${e.message ?: "未知错误"}"
                    } finally {
                        session.isInspectingSync = false
                    }
                }
            }
        },
        onCalibrateShotDurations = { epId ->
            val calibrator = onCalibrateShotDurations
            if (calibrator == null) {
                session.statusBanner = "当前环境暂未接入一键校准时长服务"
            } else if (!session.isCalibratingDurations) {
                scope.launch {
                    session.isCalibratingDurations = true
                    session.statusBanner = "正在按配音时长校准分镜..."
                    try {
                        val res = calibrator(epId)
                        session.statusBanner = res.fold(
                            onSuccess = { count ->
                                session.syncIssuesByEpisode = session.syncIssuesByEpisode + (epId to emptyList())
                                "已校准 $count 个分镜时长！"
                            },
                            onFailure = { err -> "校准分镜时长失败：${err.message ?: "未知错误"}" }
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        session.statusBanner = "校准分镜时长失败：${e.message ?: "未知错误"}"
                    } finally {
                        session.isCalibratingDurations = false
                    }
                }
            }
        },
        isExportingAudiobook = session.isExportingAudiobook,
        onExportAudiobook = { epId ->
            val exporter = onExportAudiobook
            if (exporter == null) {
                session.statusBanner = "当前环境暂未接入有声剧导出服务"
            } else if (!session.isExportingAudiobook) {
                scope.launch {
                    session.isExportingAudiobook = true
                    session.statusBanner = "正在导出有声剧 (.wav + .lrc)..."
                    try {
                        val res = exporter(epId)
                        session.statusBanner = res.fold(
                            onSuccess = { (wavFile, lrcFile) ->
                                "有声剧已导出：${wavFile.name} + ${lrcFile.name}"
                            },
                            onFailure = { err -> "导出有声剧失败：${err.message ?: "未知错误"}" }
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        session.statusBanner = "导出有声剧失败：${e.message ?: "未知错误"}"
                    } finally {
                        session.isExportingAudiobook = false
                    }
                }
            }
        },
        isExportingWebVtt = session.isExportingWebVtt,
        onExportWebVtt = { epId ->
            val exporter = onExportWebVtt
            if (exporter == null) {
                session.statusBanner = "当前环境暂未接入 WebVTT 导出服务"
            } else if (!session.isExportingWebVtt) {
                scope.launch {
                    session.isExportingWebVtt = true
                    session.statusBanner = "正在导出 WebVTT (.vtt)..."
                    try {
                        val res = exporter(epId)
                        session.statusBanner = res.fold(
                            onSuccess = { file -> "WebVTT 字幕已导出：${file.name}" },
                            onFailure = { err -> "导出 WebVTT 失败：${err.message ?: "未知错误"}" }
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        session.statusBanner = "导出 WebVTT 失败：${e.message ?: "未知错误"}"
                    } finally {
                        session.isExportingWebVtt = false
                    }
                }
            }
        },
        isImportingEditedSrt = session.isImportingEditedSrt,
        onImportEditedSrt = { epId, srtContent ->
            val importer = onImportEditedSrt
            if (importer == null) {
                session.statusBanner = "当前环境暂未接入精修 SRT 导入服务"
            } else if (!session.isImportingEditedSrt) {
                scope.launch {
                    session.isImportingEditedSrt = true
                    session.statusBanner = "正在回填精修 SRT 字幕..."
                    try {
                        val res = importer(epId, srtContent)
                        session.statusBanner = res.fold(
                            onSuccess = { count -> "已导入精修 SRT，回填更新 $count 个分镜字幕！" },
                            onFailure = { err -> "导入精修 SRT 失败：${err.message ?: "未知错误"}" }
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        session.statusBanner = "导入精修 SRT 失败：${e.message ?: "未知错误"}"
                    } finally {
                        session.isImportingEditedSrt = false
                    }
                }
            }
        },
        isExportingStoryboardHtml = session.isExportingStoryboardHtml,
        onExportStoryboardHtml = { epId ->
            val exporter = onExportStoryboardHtml
            if (exporter == null) {
                session.statusBanner = "当前环境暂未接入图文导演表导出服务"
            } else if (!session.isExportingStoryboardHtml) {
                scope.launch {
                    session.isExportingStoryboardHtml = true
                    session.statusBanner = "正在导出图文导演表 (.html)..."
                    try {
                        val res = exporter(epId)
                        session.statusBanner = res.fold(
                            onSuccess = { file -> "图文导演表已导出：${file.name}" },
                            onFailure = { err -> "导出图文导演表失败：${err.message ?: "未知错误"}" }
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        session.statusBanner = "导出图文导演表失败：${e.message ?: "未知错误"}"
                    } finally {
                        session.isExportingStoryboardHtml = false
                    }
                }
            }
        },
        isExportingMultiJianying = session.isExportingMultiJianying,
        onExportMultiChapterJianying = { episodeIds ->
            val exporter = onExportMultiChapterJianying
            if (exporter == null) {
                session.statusBanner = "当前环境暂未接入多章剪映草稿导出服务"
            } else if (episodeIds.isEmpty()) {
                session.statusBanner = "请先选择至少一个章节"
            } else if (!session.isExportingMultiJianying) {
                scope.launch {
                    session.isExportingMultiJianying = true
                    session.statusBanner = "正在打包 ${episodeIds.size} 章剪映草稿 (.zip)..."
                    try {
                        val res = exporter(project.id, episodeIds)
                        session.statusBanner = res.fold(
                            onSuccess = { file -> "多章剪映草稿已导出：${file.name}" },
                            onFailure = { err -> "导出多章剪映草稿失败：${err.message ?: "未知错误"}" }
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        session.statusBanner = "导出多章剪映草稿失败：${e.message ?: "未知错误"}"
                    } finally {
                        session.isExportingMultiJianying = false
                    }
                }
            }
        },
        isGeneratingCustomCover = session.isGeneratingCustomCover,
        onGenerateCustomLongFilmCover = { customTitle, customSubtitle, badgeText ->
            val generator = onGenerateCustomLongFilmCover
            if (generator == null) {
                session.statusBanner = "当前环境暂未接入合集横屏封面生成服务"
            } else if (!session.isGeneratingCustomCover) {
                scope.launch {
                    session.isGeneratingCustomCover = true
                    session.statusBanner = "正在生成合集横屏封面..."
                    try {
                        val res = generator(project.id, customTitle, customSubtitle, badgeText)
                        session.statusBanner = res.fold(
                            onSuccess = { file -> "合集横屏封面已生成：${file.name}" },
                            onFailure = { err -> "生成合集横屏封面失败：${err.message ?: "未知错误"}" }
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        session.statusBanner = "生成合集横屏封面失败：${e.message ?: "未知错误"}"
                    } finally {
                        session.isGeneratingCustomCover = false
                    }
                }
            }
        },
        isBuildingPublishKit = session.isBuildingPublishKit,
        onBuildPublishMetadataKit = { episodeIds ->
            val builder = onBuildPublishMetadataKit
            if (builder == null) {
                session.statusBanner = "当前环境暂未接入发布物料包生成服务"
            } else if (episodeIds.isEmpty()) {
                session.statusBanner = "请先选择至少一个章节"
            } else if (!session.isBuildingPublishKit) {
                scope.launch {
                    session.isBuildingPublishKit = true
                    session.statusBanner = "正在生成发布物料包..."
                    try {
                        val res = builder(project.id, episodeIds)
                        session.statusBanner = res.fold(
                            onSuccess = { kitText ->
                                val trimmed = kitText.trim()
                                if (trimmed.isNotBlank()) {
                                    clipboardManager.setText(AnnotatedString(trimmed))
                                    "已复制发布物料包到剪贴板（${trimmed.length} 字）"
                                } else {
                                    "未能生成有效的发布物料包"
                                }
                            },
                            onFailure = { err -> "生成发布物料包失败：${err.message ?: "未知错误"}" }
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        session.statusBanner = "生成发布物料包失败：${e.message ?: "未知错误"}"
                    } finally {
                        session.isBuildingPublishKit = false
                    }
                }
            }
        },
        onAddQuickReviewNote = wave2Actions.onAddShotReviewNote?.let { addReviewNote ->
            { shotId, tag, comment ->
                if (selectedEpisodeId.isNotBlank()) {
                    scope.launch {
                        try {
                            val created = addReviewNote(project.id, selectedEpisodeId, shotId, tag, comment)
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
        },
        reviewNotes = episodeState.episodeReviewNotes,
        onAddQuickReviewNoteWithTimestamp = wave2Actions.onAddShotReviewNoteWithTimestamp?.let { addReviewNoteWithTs ->
            { shotId, tag, comment, timestampMs ->
                if (selectedEpisodeId.isNotBlank()) {
                    scope.launch {
                        try {
                            val created = addReviewNoteWithTs(project.id, selectedEpisodeId, shotId, tag, comment, timestampMs)
                            episodeState.episodeReviewNotes = listOf(created) + episodeState.episodeReviewNotes.filterNot { it.id == created.id }
                            session.statusBanner = "已添加审片批注（${tag.label} · ${timestampMs}ms）"
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            session.statusBanner = "添加批注失败：${e.message ?: "未知错误"}"
                        }
                    }
                }
            }
        },
        loadFilmPlayback = wave2Actions.loadFilmPlayback,
        captureFilmFrame = wave2Actions.captureFilmFrame?.let { extractFrame ->
            { film, shotId, filmMs ->
                scope.launch {
                    try {
                        extractFrame(film, shotId, filmMs).fold(
                            onSuccess = { file ->
                                session.statusBanner = "已截取当前帧设为下一镜首帧：${file.name}"
                            },
                            onFailure = { err ->
                                session.statusBanner = "截帧设为下一镜首帧失败：${err.message ?: "未知错误"}"
                            }
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        session.statusBanner = "截帧设为下一镜首帧失败：${e.message ?: "未知错误"}"
                    }
                }
            }
        },
        proExportStatus = session.proExportStatus,
        selectedPublishPlatform = wave3Actions.selectedPublishPlatform,
        onSelectPublishPlatform = wave3Actions.onSelectPublishPlatform,
        isExportingStoryboardPdf = session.isExportingStoryboardPdf,
        onExportFcpXml = { epId ->
            val exporter = wave3Actions.onExportFcpXml
            if (exporter == null) {
                session.statusBanner = "当前环境暂未接入 FCPXML 1.10 导出服务"
            } else if (!session.proExportStatus.isBusy) {
                scope.launch {
                    session.proExportStatus = ProExportStatusUi(
                        isBusy = true,
                        activeAction = ProExportActionUi.FCPXML_1_10
                    )
                    session.statusBanner = "正在导出 FCPXML 1.10 工程文件..."
                    try {
                        exporter(epId).fold(
                            onSuccess = { file ->
                                val msg = "FCPXML 1.10 已导出：${file.name}"
                                session.proExportStatus = ProExportStatusUi(
                                    isBusy = false,
                                    lastMessage = msg,
                                    lastOutputPath = file.absolutePath,
                                    isError = false
                                )
                                session.statusBanner = msg
                            },
                            onFailure = { err ->
                                val msg = "导出 FCPXML 失败：${err.message ?: "未知错误"}"
                                session.proExportStatus = ProExportStatusUi(
                                    isBusy = false,
                                    lastMessage = msg,
                                    isError = true
                                )
                                session.statusBanner = msg
                            }
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        val msg = "导出 FCPXML 失败：${e.message ?: "未知错误"}"
                        session.proExportStatus = ProExportStatusUi(
                            isBusy = false,
                            lastMessage = msg,
                            isError = true
                        )
                        session.statusBanner = msg
                    }
                }
            }
        },
        onExportProjectFcpxml = wave3Actions.onExportProjectFcpXml?.let { exporter ->
            {
                if (!session.proExportStatus.isBusy) {
                    scope.launch {
                        session.proExportStatus = ProExportStatusUi(
                            isBusy = true,
                            activeAction = ProExportActionUi.FCPXML_MULTI_CHAPTER
                        )
                        session.statusBanner = "正在导出全项目多章 FCPXML 1.10 工程文件..."
                        try {
                            exporter(project.id).fold(
                                onSuccess = { outputPath ->
                                    val fileName = File(outputPath).name.ifBlank { outputPath }
                                    val msg = "全项目多章 FCPXML 1.10 已导出：$fileName"
                                    session.proExportStatus = ProExportStatusUi(
                                        isBusy = false,
                                        lastMessage = msg,
                                        lastOutputPath = outputPath,
                                        isError = false
                                    )
                                    session.statusBanner = msg
                                },
                                onFailure = { err ->
                                    val msg = "导出全项目 FCPXML 失败：${err.message ?: "未知错误"}"
                                    session.proExportStatus = ProExportStatusUi(
                                        isBusy = false,
                                        lastMessage = msg,
                                        isError = true
                                    )
                                    session.statusBanner = msg
                                }
                            )
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            val msg = "导出全项目 FCPXML 失败：${e.message ?: "未知错误"}"
                            session.proExportStatus = ProExportStatusUi(
                                isBusy = false,
                                lastMessage = msg,
                                isError = true
                            )
                            session.statusBanner = msg
                        }
                    }
                }
            }
        },
        onExportAssSubtitles = { epId ->
            val exporter = wave3Actions.onExportAssSubtitles
            if (exporter == null) {
                session.statusBanner = "当前环境暂未接入 ASS 样式字幕导出服务"
            } else if (!session.proExportStatus.isBusy) {
                scope.launch {
                    session.proExportStatus = ProExportStatusUi(
                        isBusy = true,
                        activeAction = ProExportActionUi.ASS_SUBTITLE
                    )
                    session.statusBanner = "正在导出 ASS 样式字幕..."
                    try {
                        exporter(epId).fold(
                            onSuccess = { file ->
                                val msg = "ASS 样式字幕已导出：${file.name}"
                                session.proExportStatus = ProExportStatusUi(
                                    isBusy = false,
                                    lastMessage = msg,
                                    lastOutputPath = file.absolutePath,
                                    isError = false
                                )
                                session.statusBanner = msg
                            },
                            onFailure = { err ->
                                val msg = "导出 ASS 字幕失败：${err.message ?: "未知错误"}"
                                session.proExportStatus = ProExportStatusUi(
                                    isBusy = false,
                                    lastMessage = msg,
                                    isError = true
                                )
                                session.statusBanner = msg
                            }
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        val msg = "导出 ASS 字幕失败：${e.message ?: "未知错误"}"
                        session.proExportStatus = ProExportStatusUi(
                            isBusy = false,
                            lastMessage = msg,
                            isError = true
                        )
                        session.statusBanner = msg
                    }
                }
            }
        },
        onGeneratePublishPack = { epId ->
            val generator = wave3Actions.onGeneratePublishPack
            if (generator == null) {
                session.statusBanner = "当前环境暂未接入多平台发行包生成服务"
            } else if (!session.proExportStatus.isBusy) {
                scope.launch {
                    session.proExportStatus = ProExportStatusUi(
                        isBusy = true,
                        activeAction = ProExportActionUi.MULTI_PLATFORM_PUBLISH_PACK
                    )
                    session.statusBanner = "正在生成多平台发行包..."
                    try {
                        generator(project.id, epId).fold(
                            onSuccess = { file ->
                                val msg = "多平台发行包已生成：${file.name}"
                                session.proExportStatus = ProExportStatusUi(
                                    isBusy = false,
                                    lastMessage = msg,
                                    lastOutputPath = file.absolutePath,
                                    isError = false
                                )
                                session.statusBanner = msg
                            },
                            onFailure = { err ->
                                val msg = "生成多平台发行包失败：${err.message ?: "未知错误"}"
                                session.proExportStatus = ProExportStatusUi(
                                    isBusy = false,
                                    lastMessage = msg,
                                    isError = true
                                )
                                session.statusBanner = msg
                            }
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        val msg = "生成多平台发行包失败：${e.message ?: "未知错误"}"
                        session.proExportStatus = ProExportStatusUi(
                            isBusy = false,
                            lastMessage = msg,
                            isError = true
                        )
                        session.statusBanner = msg
                    }
                }
            }
        },
        onExportStoryboardPdf = { epId ->
            val exporter = wave3Actions.onExportStoryboardPdf
            if (exporter == null) {
                session.statusBanner = "当前环境暂未接入导演分镜 PDF 导出服务"
            } else if (!session.isExportingStoryboardPdf) {
                scope.launch {
                    session.isExportingStoryboardPdf = true
                    session.statusBanner = "正在导出导演分镜 PDF..."
                    try {
                        exporter(epId).fold(
                            onSuccess = { file -> session.statusBanner = "导演分镜 PDF 已导出：${file.name}" },
                            onFailure = { err -> session.statusBanner = "导出导演分镜 PDF 失败：${err.message ?: "未知错误"}" }
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        session.statusBanner = "导出导演分镜 PDF 失败：${e.message ?: "未知错误"}"
                    } finally {
                        session.isExportingStoryboardPdf = false
                    }
                }
            }
        },
        onOpenTheater = onOpenTheater,
        onReframeEpisodeVideo = onReframeEpisodeVideo,
        onReframeEpisodeVideoWithMode = onReframeEpisodeVideoWithMode,
        lastWave8ExportFile = session.lastWave8ExportFile,
        lastWave8ExportLabel = session.lastWave8ExportLabel,
        onExportFcpXmlPackageZip = onExportFcpXmlPackageZip,
        onEnqueueBackgroundAssemble = onQueueEpisodeRender ?: { _, _, _ -> onEnqueueBackgroundAssemble() },
        onEnqueueBackgroundMergeLongFilm = onEnqueueBackgroundMergeLongFilm,
        onBatchAssembleAndArchiveEpisodes = onBatchAssembleAndArchiveEpisodes,
        onUpdateEpisodeDefaultTransition = onUpdateEpisodeDefaultTransition?.let { updater ->
            { epId, transitionType ->
                scope.launch {
                    try {
                        updater(epId, transitionType)
                        session.statusBanner = "已应用全集默认转场：$transitionType"
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        session.statusBanner = "更新全集默认转场失败：${e.message ?: "未知错误"}"
                    }
                }
            }
        },
        onGenerateCoverPosterWithAspect = onGenerateCoverPosterWithAspect?.let { generator ->
            { epId, preset ->
                if (!session.isGeneratingCover) {
                    scope.launch {
                        session.isGeneratingCover = true
                        session.statusBanner = "正在生成 ${preset.ratio} 封面海报..."
                        try {
                            generator(epId, preset).fold(
                                onSuccess = { file ->
                                    episodeState.lastCoverPosterFile = file
                                    session.statusBanner = "${preset.ratio} 封面海报已生成：${file.name}"
                                },
                                onFailure = { err ->
                                    session.statusBanner = "生成 ${preset.ratio} 封面海报失败：${err.message ?: "未知错误"}"
                                }
                            )
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            session.statusBanner = "生成 ${preset.ratio} 封面海报失败：${e.message ?: "未知错误"}"
                        } finally {
                            session.isGeneratingCover = false
                        }
                    }
                }
            }
        },
        onFinishingConfigChanged = onFinishingConfigChanged,
        finishingState = effectiveFinishingState,
        onFinishingStateChange = updateFinishingState
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AssembleAndPublishTab(
    projectTitle: String = "",
    projectAspectRatio: String = VideoAspectRatio.LANDSCAPE_16_9.ratio,
    characters: List<CharacterAsset> = emptyList(),
    episodes: List<Episode>,
    selectedEpisodeId: String,
    isMergingLongFilm: Boolean = false,
    lastLongFilmOutput: Pair<File, File>? = null,
    lastLongFilmPath: String? = null,
    isExportingLongFilmToGallery: Boolean = false,
    onExportLongFilmToGallery: (videoPath: String, displayTitle: String) -> Unit = { _, _ -> },
    isExportingMarkdown: Boolean = false,
    onExportStoryboardMarkdown: (episodeId: String) -> Unit = {},
    onMergeChaptersToLongFilm: (List<String>) -> Unit = {},
    isBuildingChapterTimestamps: Boolean = false,
    onBuildLongFilmChapters: (List<String>) -> Unit = {},
    isCleaningCache: Boolean = false,
    onCleanupProjectCache: () -> Unit = {},
    onSelectEpisode: (String) -> Unit,
    episodeProgressById: Map<String, EpisodeShotProgressRow> = emptyMap(),
    shots: List<StoryboardShot>,
    lockedShotIds: Set<String> = emptySet(),
    isMerging: Boolean,
    isExportingJianying: Boolean,
    isExportingSrt: Boolean,
    isGeneratingCover: Boolean,
    isExportingZip: Boolean,
    isPublishing: Boolean,
    mergeProgress: Int,
    onPreviewSequence: (StudioPreview) -> Unit,
    lastExportedSrtFile: File?,
    lastCoverPosterFile: File?,
    lastJianyingZipFile: File?,
    onGenerateBuiltInBgm: suspend (episodeId: String, preset: BgmMoodPreset) -> Result<File>,
    onStatusMessage: (String) -> Unit,
    onAssemble: (
        episodeId: String,
        burnSubtitles: Boolean,
        bgmFile: File?,
        options: EpisodeAssemblyOptions
    ) -> Unit,
    onExportSrt: (episodeId: String) -> Unit,
    onExportJianying: (episodeId: String) -> Unit,
    onPublish: (episodeId: String) -> Unit,
    onGenerateCoverPoster: (episodeId: String) -> Unit,
    onUpdateSubtitleStyle: (episodeId: String, subtitleStyleId: String) -> Unit = { _, _ -> },
    onUpdateEpisodeBgmPath: suspend (episodeId: String, bgmPath: String) -> Unit = { _, _ -> },
    onLoadEpisodeBgmPath: suspend (episodeId: String) -> String = { "" },
    onExportJianyingZip: (episodeId: String, bgmFile: File?) -> Unit,
    onUpdateShotTimeline: (shotId: String, trimStartMs: Long, trimEndMs: Long, audioOffsetMs: Long) -> Unit = { _, _, _, _ -> },
    onReorderShots: (episodeId: String, fromIndex: Int, toIndex: Int) -> Unit = { _, _, _ -> },
    isExportingPortableZip: Boolean = false,
    lastPortableZipFile: File? = null,
    onExportPortableZip: () -> Unit = {},
    isExportingBackup: Boolean = false,
    lastProjectBackup: ProjectBackupSummary? = null,
    onExportProjectBackup: () -> Unit = {},
    isInspectingQa: Boolean = false,
    qaReport: EpisodeQaReport? = null,
    onInspectQa: (episodeId: String) -> Unit = {},
    isInspectingSync: Boolean = false,
    isCalibratingDurations: Boolean = false,
    syncIssues: List<AudioVideoSyncIssue>? = null,
    onInspectAudioVideoSync: (episodeId: String) -> Unit = {},
    onCalibrateShotDurations: (episodeId: String) -> Unit = {},
    isExportingAudiobook: Boolean = false,
    onExportAudiobook: (episodeId: String) -> Unit = {},
    isExportingWebVtt: Boolean = false,
    onExportWebVtt: (episodeId: String) -> Unit = {},
    isImportingEditedSrt: Boolean = false,
    onImportEditedSrt: (episodeId: String, srtContent: String) -> Unit = { _, _ -> },
    isExportingStoryboardHtml: Boolean = false,
    onExportStoryboardHtml: (episodeId: String) -> Unit = {},
    isExportingMultiJianying: Boolean = false,
    onExportMultiChapterJianying: (episodeIds: List<String>) -> Unit = {},
    isGeneratingCustomCover: Boolean = false,
    onGenerateCustomLongFilmCover: (customTitle: String, customSubtitle: String, badgeText: String) -> Unit = { _, _, _ -> },
    isBuildingPublishKit: Boolean = false,
    onBuildPublishMetadataKit: (episodeIds: List<String>) -> Unit = {},
    onAddQuickReviewNote: ((shotId: String, tag: ReviewIssueTag, comment: String) -> Unit)? = null,
    reviewNotes: List<ShotReviewNote> = emptyList(),
    onAddQuickReviewNoteWithTimestamp: ((shotId: String, tag: ReviewIssueTag, comment: String, timestampMs: Long) -> Unit)? = null,
    loadFilmPlayback: (suspend (String, Long) -> FilmPlayback?)? = null,
    captureFilmFrame: ((FilmPlayback, String, Long) -> Unit)? = null,
    proExportStatus: ProExportStatusUi = ProExportStatusUi(),
    selectedPublishPlatform: PublishPlatformPreset = PublishPlatformPreset.BILIBILI_1080P,
    onSelectPublishPlatform: ((PublishPlatformPreset) -> Unit)? = null,
    isExportingStoryboardPdf: Boolean = false,
    hasActiveExportJob: Boolean = false,
    onCancelExport: () -> Unit = {},
    onExportFcpXml: (episodeId: String) -> Unit = {},
    onExportProjectFcpxml: (() -> Unit)? = null,
    onExportAssSubtitles: (episodeId: String) -> Unit = {},
    onGeneratePublishPack: (episodeId: String) -> Unit = {},
    onExportStoryboardPdf: (episodeId: String) -> Unit = {},
    onOpenTheater: () -> Unit,
    onReframeEpisodeVideo: (targetAspect: String) -> Unit = {},
    onReframeEpisodeVideoWithMode: ((targetAspect: String, mode: ReframeMode) -> Unit)? = null,
    lastWave8ExportFile: File? = null,
    lastWave8ExportLabel: String = "",
    onExportFcpXmlPackageZip: () -> Unit = {},
    onEnqueueBackgroundAssemble: (String, Boolean, EpisodeAssemblyOptions) -> Unit,
    onEnqueueBackgroundMergeLongFilm: (List<String>) -> Unit = {},
    onBatchAssembleAndArchiveEpisodes: (List<String>) -> Unit = {},
    onUpdateEpisodeDefaultTransition: ((episodeId: String, transitionType: String) -> Unit)? = null,
    onGenerateCoverPosterWithAspect: ((episodeId: String, preset: CoverAspectPreset) -> Unit)? = null,
    onFinishingConfigChanged: ((subtitleBurnInConfig: SubtitleBurnInConfig, transitionDurationPreset: TransitionDurationPreset, watermarkConfig: WatermarkConfig, coverAspectPreset: CoverAspectPreset) -> Unit)? = null,
    finishingState: AssembleFinishingUiState = AssembleFinishingUiState.defaultFor(
        projectTitle = projectTitle,
        projectAspectRatio = projectAspectRatio,
        episodeCount = episodes.size,
        episodeBurnSubtitles = episodes.firstOrNull { it.id == selectedEpisodeId }?.burnSubtitles ?: true
    ),
    onFinishingStateChange: (AssembleFinishingUiState) -> Unit = {}
) {
    val currentEp = episodes.firstOrNull { it.id == selectedEpisodeId }
    var playback by remember(currentEp?.id, currentEp?.exportedAt, currentEp?.exportedVideoPath, shots) {
        mutableStateOf<FilmPlayback?>(null)
    }
    LaunchedEffect(currentEp?.id, currentEp?.exportedAt, currentEp?.exportedVideoPath, shots) {
        if (currentEp != null && currentEp.exportedVideoPath.isNotBlank()) {
            playback = loadFilmPlayback?.invoke(currentEp.id, currentEp.exportedAt)
        }
    }
    val film = playback
    val capture: ((String, Long) -> Unit)? = if (film != null && captureFilmFrame != null) {
        { shotId, filmMs -> captureFilmFrame(film, shotId, filmMs) }
    } else null
    val exportedEpisodes = episodes.filter { it.exportedVideoPath.isNotBlank() }.sortedBy { it.episodeNumber }
    val exportedEpisodeIds = exportedEpisodes.map { it.id }
    var excludedMergeIds by remember(projectTitle) { mutableStateOf(emptySet<String>()) }
    val selectedMergeIds = exportedEpisodeIds.filterNot { it in excludedMergeIds }
    var mediaReadiness by remember(currentEp?.id, shots) { mutableStateOf(AssembleMediaReadinessSnapshot()) }
    LaunchedEffect(currentEp?.id, shots) {
        mediaReadiness = withContext(Dispatchers.IO) {
            computeAssembleMediaReadiness(shots)
        }
    }
    val previewClips = remember(shots, characters) { buildStudioPreviewClips(shots, characters) }
    val readyClips = remember(previewClips, mediaReadiness.readyClipShotIds) {
        previewClips.filter { it.shotId in mediaReadiness.readyClipShotIds }
    }
    val audioReadyCount = mediaReadiness.audioReadyCount
    var exportArtifacts by remember(currentEp?.id) { mutableStateOf(AssembleExportArtifactsSnapshot()) }
    LaunchedEffect(
        currentEp?.id,
        currentEp?.exportedVideoPath,
        lastExportedSrtFile?.absolutePath,
        lastCoverPosterFile?.absolutePath,
        lastJianyingZipFile?.absolutePath,
        isMerging,
        isExportingSrt,
        isGeneratingCover,
        isExportingZip
    ) {
        exportArtifacts = withContext(Dispatchers.IO) {
            computeAssembleExportArtifactsSnapshot(
                exportedVideoPath = currentEp?.exportedVideoPath.orEmpty(),
                lastExportedSrtFile = lastExportedSrtFile,
                lastCoverPosterFile = lastCoverPosterFile,
                lastJianyingZipFile = lastJianyingZipFile
            )
        }
    }
    val burnSubtitles = finishingState.burnSubtitles
    val enableSuspenseEndCard = finishingState.enableSuspenseEndCard
    val enableChapterTitleCard = finishingState.enableChapterTitleCard
    val selectedColorGrade = finishingState.selectedColorGrade
    val selectedQualityPreset = finishingState.selectedQualityPreset
    val selectedReframeMode = finishingState.selectedReframeMode
    val watermarkText = finishingState.watermarkText
    val reuseCachedIfUnchanged = finishingState.reuseCachedIfUnchanged
    val showImportSrtPanel = finishingState.showImportSrtPanel
    val importSrtDraft = finishingState.importSrtDraft
    val showCustomCoverPanel = finishingState.showCustomCoverPanel
    val showBatchArchiveDialog = finishingState.showBatchArchiveDialog
    val customCoverTitle = finishingState.customCoverTitle
    val customCoverSubtitle = finishingState.customCoverSubtitle
    val customCoverBadge = finishingState.customCoverBadge
    var selectedBgmFile by remember(currentEp?.id) { mutableStateOf<File?>(null) }
    var loadingBgm by remember(currentEp?.id) { mutableStateOf(true) }
    var isCopyingBgm by remember(currentEp?.id) { mutableStateOf(false) }
    var isGeneratingBgm by remember(currentEp?.id) { mutableStateOf(false) }
    val bgmBusy = loadingBgm || isCopyingBgm || isGeneratingBgm
    val selectedBgmPreset = finishingState.selectedBgmPreset
    val bgmVolume = finishingState.bgmVolume
    var selectedTimelineShotId by remember(currentEp?.id) { mutableStateOf(shots.firstOrNull()?.id) }
    var previewPositionMs by remember(currentEp?.id) { mutableLongStateOf(0L) }
    var inlineSeekRequest by remember(currentEp?.id) { mutableStateOf<Pair<Long, Long>?>(null) }
    var inlineSeekToken by remember(currentEp?.id) { mutableLongStateOf(0L) }
    val showFinishingControls = finishingState.showFinishingControls
    val subtitleBurnInConfig = finishingState.subtitleBurnInConfig
    val selectedTransitionPreset = finishingState.selectedTransitionPreset
    val episodeDefaultTransition = finishingState.episodeDefaultTransition
    val watermarkCorner = finishingState.watermarkCorner
    val selectedCoverAspect = finishingState.selectedCoverAspect
    var assemblyRequest by remember(currentEp?.id, shots) { mutableStateOf<AssemblyRequest?>(null) }
    var missingVoiceovers by remember(currentEp?.id, shots) { mutableStateOf(emptyList<Int>()) }
    fun startAssembly(request: AssemblyRequest, allowOriginal: Boolean = false) {
        assemblyRequest = null
        missingVoiceovers = emptyList()
        if (currentEp == null) return
        val options = EpisodeAssemblyOptions(
            finishing = EpisodeFinishingOptions(subtitleBurnInConfig.normalized(), selectedTransitionPreset,
                WatermarkConfig(watermarkText.trim(), watermarkCorner, finishingState.watermarkOpacity)),
            bgmVolume = bgmVolume, includeCliffhangerEndCard = enableSuspenseEndCard,
            includeChapterTitleCard = enableChapterTitleCard, filmColorGrade = selectedColorGrade,
            qualityPreset = selectedQualityPreset, reuseCachedIfUnchanged = reuseCachedIfUnchanged,
            requireVoiceover = !allowOriginal, expectedBgmPath = selectedBgmFile?.absolutePath.orEmpty()
        )
        when (request) {
            AssemblyRequest.BACKGROUND -> onEnqueueBackgroundAssemble(currentEp.id, burnSubtitles, options)
            AssemblyRequest.EXPORT -> onAssemble(currentEp.id, burnSubtitles, selectedBgmFile, options)
        }
    }
    // 点击时重新检查文件，避免预览加载后配音已被删除；切集或分镜变化会取消此次请求。
    LaunchedEffect(currentEp?.id, shots, assemblyRequest) {
        val request = assemblyRequest ?: return@LaunchedEffect
        val missing = withContext(Dispatchers.IO) { missingVoiceoverIndexes(shots) }
        if (missing.isEmpty()) startAssembly(request) else missingVoiceovers = missing
    }
    val pendingRequest = assemblyRequest
    if (pendingRequest != null && missingVoiceovers.isNotEmpty()) {
        MissingVoiceoverDialog(
            indexes = missingVoiceovers,
            onDismiss = { assemblyRequest = null; missingVoiceovers = emptyList() },
            onKeepOriginal = { startAssembly(pendingRequest, allowOriginal = true) }
        )
    }
    LaunchedEffect(
        subtitleBurnInConfig,
        selectedTransitionPreset,
        watermarkText,
        watermarkCorner,
        finishingState.watermarkOpacity,
        selectedCoverAspect
    ) {
        onFinishingConfigChanged?.invoke(
            subtitleBurnInConfig.normalized(),
            selectedTransitionPreset,
            WatermarkConfig(text = watermarkText.trim(), corner = watermarkCorner, opacity = finishingState.watermarkOpacity),
            selectedCoverAspect
        )
    }
    LaunchedEffect(shots) {
        if (selectedTimelineShotId == null || shots.none { it.id == selectedTimelineShotId }) {
            selectedTimelineShotId = shots.firstOrNull()?.id
            previewPositionMs = 0L
        }
    }
    fun editingShotAt(positionMs: Long): String? = if (film != null) {
        film.locate(positionMs)?.shotId ?: selectedTimelineShotId
    } else resolveShotIdAtPositionMs(shots, positionMs, selectedTimelineShotId)
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    LaunchedEffect(currentEp?.id) {
        val episodeId = currentEp?.id
        val path = if (episodeId.isNullOrBlank()) {
            ""
        } else {
            try {
                onLoadEpisodeBgmPath(episodeId)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                ""
            }
        }
        selectedBgmFile = withContext(Dispatchers.IO) {
            runCatching {
                path.takeIf { it.isNotBlank() }
                    ?.let(::File)
                    ?.takeIf { it.exists() && it.isFile && it.length() > 0L }
            }.getOrNull()
        }
        loadingBgm = false
    }
    val latestFinishingState by rememberUpdatedState(finishingState)
    val latestEpisodeId by rememberUpdatedState(currentEp?.id)
    val bgmPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null && !bgmBusy && currentEp != null) {
            val episodeId = currentEp.id
            scope.launch {
                isCopyingBgm = true
                var unclaimed: File? = null
                try {
                    val copied = withContext(Dispatchers.IO) {
                        val bgmDir = File(context.filesDir, "episode_bgm")
                        if (!bgmDir.exists()) bgmDir.mkdirs()
                        val displayName = runCatching {
                            context.contentResolver.query(
                                uri,
                                arrayOf(OpenableColumns.DISPLAY_NAME),
                                null,
                                null,
                                null
                            )?.use { cursor ->
                                val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                                if (index >= 0 && cursor.moveToFirst()) cursor.getString(index) else null
                            }
                        }.getOrNull()
                        val extension = resolveBgmExtension(displayName, context.contentResolver.getType(uri))
                        val safeId = episodeId.trim().replace(Regex("[^a-zA-Z0-9_-]"), "_")
                        val dest = File.createTempFile("bgm_${safeId}_", ".$extension", bgmDir)
                        unclaimed = dest
                        context.contentResolver.openInputStream(uri)?.use { input ->
                            dest.outputStream().use { out -> copyBounded(input, out, MAX_ASSEMBLE_BGM_BYTES) }
                        } ?: error("无法打开配乐文件")
                        dest
                    }
                    if (episodeId != latestEpisodeId) return@launch
                    onUpdateEpisodeBgmPath(episodeId, copied.absolutePath)
                    unclaimed = null
                    if (episodeId == latestEpisodeId) {
                        selectedBgmFile = copied
                        onFinishingStateChange(latestFinishingState.copy(selectedBgmPreset = null))
                        onStatusMessage("已导入本地配乐：${copied.name}（支持人声闪避）")
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    onStatusMessage("读取本地 BGM 失败：${e.message}")
                } finally {
                    unclaimed?.let { file ->
                        withContext(NonCancellable + Dispatchers.IO) { runCatching { file.delete() } }
                    }
                    isCopyingBgm = false
                }
            }
        }
    }

    val srtFilePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            val episodeId = currentEp?.id
            scope.launch {
                val text = try {
                    withContext(Dispatchers.IO) {
                        context.contentResolver.openInputStream(uri)?.bufferedReader()?.use(::readAssembleSrt)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    onStatusMessage(e.message ?: "读取 SRT 文件失败")
                    return@launch
                }
                if (episodeId != latestEpisodeId) return@launch
                if (!text.isNullOrBlank()) {
                    onFinishingStateChange(latestFinishingState.copy(importSrtDraft = text, showImportSrtPanel = true))
                    onStatusMessage("已读取 SRT 文件（${text.length} 字符），点击「确认导入精修 SRT」回填分镜")
                } else {
                    onStatusMessage("读取 SRT 文件失败或内容为空")
                }
            }
        }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        if (episodes.isNotEmpty()) {
            item(key = "episode_quick_nav_assemble") {
                EpisodeQuickNavigatorBar(
                    episodes = episodes,
                    selectedEpisodeId = selectedEpisodeId,
                    onSelectEpisode = onSelectEpisode,
                    onStatusMessage = onStatusMessage,
                    episodeProgressById = episodeProgressById
                )
            }
        }

        if (currentEp != null) {
            item(key = "inline_cinema_preview_${currentEp.id}_${currentEp.exportedAt}") {
                InlineCinemaPreviewPlayer(
                    videoPath = currentEp.exportedVideoPath,
                    film = film,
                    aspectRatio = projectAspectRatio,
                    title = if (projectTitle.isNotBlank()) {
                        "$projectTitle · 第${currentEp.episodeNumber}集 ${currentEp.title}"
                    } else {
                        "第${currentEp.episodeNumber}集 ${currentEp.title}"
                    },
                    currentShotId = film?.locate(previewPositionMs)?.shotId.orEmpty(),
                    clips = previewClips,
                    onAddQuickReviewNote = onAddQuickReviewNote,
                    seekRequest = inlineSeekRequest,
                    onPositionChanged = { posMs ->
                        previewPositionMs = posMs
                        selectedTimelineShotId = editingShotAt(posMs)
                    },
                    onAddQuickReviewNoteWithTimestamp = onAddQuickReviewNoteWithTimestamp,
                    reviewNotes = reviewNotes,
                    onCaptureFilmFrame = capture
                )
            }
            item(key = "long_film_and_cache_actions") {
                AssembleLongFilmAndCacheCard(
                    projectTitle = projectTitle,
                    episodes = episodes,
                    exportedEpisodes = exportedEpisodes,
                    selectedMergeIds = selectedMergeIds,
                    onMergeSelectionChange = { selected ->
                        excludedMergeIds = exportedEpisodeIds.toSet() - selected
                    },
                    isMerging = isMerging,
                    isMergingLongFilm = isMergingLongFilm,
                    isBuildingChapterTimestamps = isBuildingChapterTimestamps,
                    isCleaningCache = isCleaningCache,
                    hasActiveExportJob = hasActiveExportJob,
                    lastLongFilmOutput = lastLongFilmOutput,
                    lastLongFilmPath = lastLongFilmPath,
                    isExportingLongFilmToGallery = isExportingLongFilmToGallery,
                    onMergeChaptersToLongFilm = onMergeChaptersToLongFilm,
                    onEnqueueBackgroundMergeLongFilm = onEnqueueBackgroundMergeLongFilm,
                    onBuildLongFilmChapters = onBuildLongFilmChapters,
                    onCleanupProjectCache = onCleanupProjectCache,
                    onCancelExport = onCancelExport,
                    onExportLongFilmToGallery = onExportLongFilmToGallery
                )
            }
            if (shots.isNotEmpty()) {
                item(key = "visual_timeline_${currentEp.id}") {
                    VisualTimelineCard(
                        shots = shots,
                        selectedShotId = selectedTimelineShotId,
                        hasBgm = selectedBgmFile != null,
                        onSelectShot = { shotId ->
                            selectedTimelineShotId = shotId
                            val startMs = film?.plan?.shots?.find { it.id == shotId }?.startMs ?: resolveShotStartPositionMs(shots, shotId)
                            previewPositionMs = startMs
                            inlineSeekToken += 1L
                            inlineSeekRequest = startMs to inlineSeekToken
                        },
                        onUpdateTrimAndOffset = { shotId, trimStartMs, trimEndMs, audioOffsetMs ->
                            onUpdateShotTimeline(shotId, trimStartMs, trimEndMs, audioOffsetMs)
                        },
                        onMoveShot = { fromIndex, toIndex ->
                            onReorderShots(currentEp.id, fromIndex, toIndex)
                        },
                        lockedShotIds = lockedShotIds,
                        currentPositionMs = previewPositionMs,
                        film = film,
                        onSeekToMs = { posMs ->
                            previewPositionMs = posMs
                            selectedTimelineShotId = editingShotAt(posMs)
                            inlineSeekToken += 1L
                            inlineSeekRequest = posMs to inlineSeekToken
                        },
                        bgmFile = selectedBgmFile,
                        bgmVolume = bgmVolume
                    )
                }
            }
            item(key = "assemble_delivery_${currentEp.id}") {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(HuangguoColors.SurfaceCard)
                        .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(16.dp))
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(currentEp.title, color = HuangguoColors.TextPrimary, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                        Text(
                            text = "成片导出与工程交付",
                            color = HuangguoColors.MangoGold,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    Text(
                        text = "已就绪分镜：${readyClips.size} / ${shots.size} 镜 · 已配音：$audioReadyCount 镜（多轨音画+字幕混剪）",
                        color = HuangguoColors.TextSecondary,
                        fontSize = 12.sp
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "画质档位",
                            color = HuangguoColors.TextSecondary,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        ExportQualityPreset.entries.forEach { preset ->
                            ChipButton(
                                label = preset.label,
                                selected = selectedQualityPreset == preset
                            ) {
                                onFinishingStateChange(finishingState.copy(selectedQualityPreset = preset))
                                onStatusMessage("导出画质已切换：${preset.label}")
                            }
                        }
                    }
                }
            }
            item(key = "assemble_actions_${currentEp.id}") {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(HuangguoColors.SurfaceCard)
                        .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(16.dp))
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    if (isMerging || mergeProgress in 1..99) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            LinearProgressIndicator(
                                progress = { (mergeProgress / 100f).coerceIn(0f, 1f) },
                                color = HuangguoColors.MangoGold,
                                trackColor = HuangguoColors.SurfaceElevated,
                                modifier = Modifier.weight(1f)
                            )
                            if (hasActiveExportJob) {
                                ChipButton(
                                    label = "取消导出",
                                    selected = false,
                                    enabled = true
                                ) {
                                    onCancelExport()
                                }
                            }
                        }
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(HuangguoColors.InsetSurface)
                            .border(
                                1.dp,
                                if (reuseCachedIfUnchanged) HuangguoColors.MangoGold.copy(alpha = 0.4f) else HuangguoColors.BorderSubtle,
                                RoundedCornerShape(12.dp)
                            )
                            .clickable {
                                val next = !reuseCachedIfUnchanged
                                onFinishingStateChange(finishingState.copy(reuseCachedIfUnchanged = next))
                                onStatusMessage(
                                    if (next) "已开启未变更渲染缓存复用" else "已关闭渲染缓存复用，本次将强制重渲"
                                )
                            }
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                            Text(
                                text = "复用未变更渲染缓存",
                                color = HuangguoColors.TextPrimary,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = "输入未变时秒级复用上次成片",
                                color = HuangguoColors.TextMuted,
                                fontSize = 10.5.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        ChipButton(
                            label = if (reuseCachedIfUnchanged) "已开启" else "已关闭",
                            selected = reuseCachedIfUnchanged
                        ) {
                            val next = !reuseCachedIfUnchanged
                            onFinishingStateChange(finishingState.copy(reuseCachedIfUnchanged = next))
                            onStatusMessage(
                                if (next) "已开启未变更渲染缓存复用" else "已关闭渲染缓存复用，本次将强制重渲"
                            )
                        }
                    }

                    MangoGradientButton(
                        text = if (isMerging) "合成导出中..." else "合成导出 MP4",
                        enabled = readyClips.isNotEmpty() && !isMerging && !bgmBusy && assemblyRequest == null,
                        onClick = { assemblyRequest = AssemblyRequest.EXPORT },
                        icon = {
                            Icon(HuangguoIcons.MovieCreation, contentDescription = null, tint = Color.White, modifier = Modifier.size(18.dp))
                        },
                        modifier = Modifier.fillMaxWidth()
                    )

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(HuangguoColors.SurfaceElevated)
                            .clickable(enabled = readyClips.isNotEmpty()) {
                                onPreviewSequence(
                                    StudioPreview(readyClips, selectedBgmFile?.absolutePath.orEmpty(), bgmVolume)
                                )
                            }
                            .padding(vertical = 10.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(HuangguoIcons.VideoLibrary, contentDescription = null, tint = HuangguoColors.MangoGold, modifier = Modifier.size(17.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("时间轴连播预演", color = HuangguoColors.TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    }

                    if (exportArtifacts.hasExportedMp4 && currentEp.exportedVideoPath.isNotBlank()) {
                        Text(
                            text = "已导出成片：${File(currentEp.exportedVideoPath).name}",
                            color = HuangguoColors.EmeraldDone,
                            fontSize = 12.sp
                        )
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ChipButton(
                            label = if (isPublishing) "发布中…" else "发布到本机剧场",
                            selected = false,
                            enabled = !isPublishing && !isMerging && exportArtifacts.hasExportedMp4
                        ) { onPublish(currentEp.id) }
                        ChipButton(label = "打开影视剧场", selected = false) { onOpenTheater() }
                    }
                    if (qaReport != null) {
                        AssembleQaReportCard(qaReport = qaReport)
                    }

                    if (lastProjectBackup != null) {
                        Text(
                            text = "最近工程备份：${lastProjectBackup.filePath}（${lastProjectBackup.episodeCount}集 · ${lastProjectBackup.shotCount}镜）",
                            color = HuangguoColors.EmeraldDone,
                            fontSize = 11.sp
                        )
                    }
                }
            }

            item(key = "appearance_${currentEp.id}") {
                DirectorDisclosureCard(
                    title = "画面、字幕与配乐",
                    summary = "${selectedColorGrade.label} · ${if (burnSubtitles) "烧录字幕" else "无烧录字幕"} · " +
                        "${if (watermarkText.isBlank()) "无水印" else "已加水印"} · ${if (selectedBgmFile == null) "无配乐" else "已选配乐"}"
                ) {
                    OutlinedTextField(
                        value = watermarkText,
                        onValueChange = { onFinishingStateChange(finishingState.copy(watermarkText = it)) },
                        label = { Text("角落水印文案（选填，如 @工作室名）") },
                        singleLine = true,
                        colors = studioFieldColors(),
                        modifier = Modifier.fillMaxWidth()
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        ChipButton(
                            label = if (burnSubtitles) "烧录影视字幕：开" else "烧录影视字幕：关",
                            selected = burnSubtitles
                        ) { onFinishingStateChange(finishingState.copy(burnSubtitles = !burnSubtitles)) }
                        val activeSubtitlePreset = SubtitleStylePreset.fromId(currentEp.subtitleStyleId)
                        SubtitleStylePreset.entries.forEach { preset ->
                            ChipButton(
                                label = "字幕：${preset.label}",
                                selected = activeSubtitlePreset == preset
                            ) {
                                onUpdateSubtitleStyle(currentEp.id, preset.id)
                            }
                        }
                        ChipButton(
                            label = if (enableChapterTitleCard) "章节片头卡：开" else "章节片头卡：关",
                            selected = enableChapterTitleCard
                        ) {
                            val next = !enableChapterTitleCard
                            onFinishingStateChange(finishingState.copy(enableChapterTitleCard = next))
                            onStatusMessage(
                                if (next) "已开启章节片头卡（片头自动叠加章名标题卡）"
                                else "已关闭章节片头卡"
                            )
                        }
                        ChipButton(
                            label = if (enableSuspenseEndCard) "片尾悬念尾卡：开" else "片尾悬念尾卡：关",
                            selected = enableSuspenseEndCard
                        ) {
                            val next = !enableSuspenseEndCard
                            onFinishingStateChange(finishingState.copy(enableSuspenseEndCard = next))
                            onStatusMessage(
                                if (next) "已开启片尾悬念尾卡（成片末尾自动叠加下集悬念卡）"
                                else "已关闭片尾悬念尾卡"
                            )
                        }
                        ChipButton(
                            label = "胶片调色：${selectedColorGrade.label}",
                            selected = selectedColorGrade != FilmColorGrade.NATURAL
                        ) {
                            val grades = FilmColorGrade.entries
                            val nextIdx = (grades.indexOf(selectedColorGrade) + 1) % grades.size
                            val nextGrade = grades[nextIdx]
                            onFinishingStateChange(finishingState.copy(selectedColorGrade = nextGrade))
                            onStatusMessage("胶片调色已切换：${nextGrade.label}")
                        }
                        ChipButton(
                            label = when {
                                isCopyingBgm -> "导入BGM中..."
                                selectedBgmFile != null -> "BGM已选✓"
                                else -> "选本地BGM"
                            },
                            selected = selectedBgmFile != null,
                            enabled = !bgmBusy && assemblyRequest == null
                        ) { bgmPicker.launch(arrayOf("audio/*")) }
                    }
                    AssembleBgmAndVolumePanel(
                        episodeId = currentEp.id,
                        scope = scope,
                        selectedBgmFile = selectedBgmFile,
                        selectedBgmPreset = selectedBgmPreset,
                        bgmVolume = bgmVolume,
                        isCopyingBgm = isCopyingBgm || loadingBgm || assemblyRequest != null,
                        isGeneratingBgm = isGeneratingBgm,
                        onGeneratingBgmChange = { isGeneratingBgm = it },
                        onBgmSelected = { file, preset ->
                            if (currentEp.id == latestEpisodeId) {
                                selectedBgmFile = file
                                onFinishingStateChange(latestFinishingState.copy(selectedBgmPreset = preset))
                            }
                        },
                        onBgmVolumeChange = { onFinishingStateChange(finishingState.copy(bgmVolume = it)) },
                        onGenerateBuiltInBgm = onGenerateBuiltInBgm,
                        onUpdateEpisodeBgmPath = onUpdateEpisodeBgmPath,
                        onStatusMessage = onStatusMessage
                    )
                }
            }
            item(key = "delivery_tools_${currentEp.id}") {
                DirectorDisclosureCard(
                    title = "交付、质检与工程备份",
                    summary = "分享成片、字幕文件、封面、剪映草稿与跨设备工程包"
                ) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        ChipButton(
                            label = if (isExportingSrt) "导出SRT中..." else "导出 SRT 字幕",
                            selected = false,
                            enabled = shots.isNotEmpty() && !isExportingSrt
                        ) { onExportSrt(currentEp.id) }
                        ChipButton(
                            label = if (isExportingJianying) "导出中..." else "导出剪映草稿包",
                            selected = false,
                            enabled = shots.isNotEmpty() && !isExportingJianying
                        ) { onExportJianying(currentEp.id) }
                        val exportedMp4File = currentEp.exportedVideoPath
                            .takeIf { it.isNotBlank() }
                            ?.let { File(it) }
                        val hasExportedMp4 = exportArtifacts.hasExportedMp4
                        val hasExportedSrt = exportArtifacts.hasExportedSrt
                        ChipButton(
                            label = "分享成片 MP4",
                            selected = hasExportedMp4
                        ) {
                            shareFileWithSystem(
                                context = context,
                                file = exportedMp4File,
                                mimeType = "video/mp4",
                                chooserTitle = "分享成片 MP4",
                                missingFileMessage = "尚未生成可分享的成片 MP4，请先点击「合成导出 MP4」",
                                onStatusMessage = onStatusMessage
                            )
                        }
                        if (hasExportedMp4 && exportedMp4File != null) {
                            ChipButton(
                                label = "预览成片 MP4",
                                selected = true
                            ) {
                                onPreviewSequence(StudioPreview(previewClips, renderedVideoPath = exportedMp4File.absolutePath,
                                    film = film, captureFilmFrame = capture))
                            }
                        }
                        ChipButton(
                            label = "分享 SRT 字幕",
                            selected = hasExportedSrt
                        ) {
                            shareFileWithSystem(
                                context = context,
                                file = lastExportedSrtFile,
                                mimeType = "application/x-subrip",
                                chooserTitle = "分享 SRT 字幕",
                                missingFileMessage = "尚未导出 SRT 字幕，请先点击「导出 SRT 字幕」",
                                onStatusMessage = onStatusMessage
                            )
                        }
                        val hasCoverPoster = exportArtifacts.hasCoverPoster
                        val hasJianyingZip = exportArtifacts.hasJianyingZip
                        ChipButton(
                            label = if (isGeneratingCover) "生成海报中..." else "生成 $projectAspectRatio 封面海报",
                            selected = false,
                            enabled = !isGeneratingCover
                        ) { onGenerateCoverPoster(currentEp.id) }
                        ChipButton(
                            label = "分享封面海报",
                            selected = hasCoverPoster
                        ) {
                            shareFileWithSystem(
                                context = context,
                                file = lastCoverPosterFile,
                                mimeType = "image/png",
                                chooserTitle = "分享 $projectAspectRatio 封面海报",
                                missingFileMessage = "尚未生成 $projectAspectRatio 封面海报，请先点击「生成 $projectAspectRatio 封面海报」",
                                onStatusMessage = onStatusMessage
                            )
                        }
                        ChipButton(
                            label = if (isExportingZip) "打包ZIP中..." else "打包剪映草稿 ZIP",
                            selected = false,
                            enabled = shots.isNotEmpty() && !isExportingZip
                        ) { onExportJianyingZip(currentEp.id, selectedBgmFile) }
                        ChipButton(
                            label = "分享草稿 ZIP",
                            selected = hasJianyingZip
                        ) {
                            shareFileWithSystem(
                                context = context,
                                file = lastJianyingZipFile,
                                mimeType = "application/zip",
                                chooserTitle = "分享剪映草稿 ZIP",
                                missingFileMessage = "尚未打包剪映草稿 ZIP，请先点击「打包剪映草稿 ZIP」",
                                onStatusMessage = onStatusMessage
                            )
                        }
                        ChipButton(
                            label = if (isInspectingQa) "质检验收中..." else "成片质检验收",
                            selected = qaReport?.passed == true,
                            enabled = !isInspectingQa
                        ) {
                            onInspectQa(currentEp.id)
                        }
                        ChipButton(
                            label = if (isExportingMarkdown) "导出脚本中..." else "导出分镜脚本 (.md)",
                            selected = false,
                            enabled = !isExportingMarkdown
                        ) {
                            onExportStoryboardMarkdown(currentEp.id)
                        }
                        ChipButton(
                            label = if (isExportingBackup) "导出备份中..." else "导出项目工程备份 (.json)",
                            selected = lastProjectBackup != null,
                            enabled = !isExportingBackup
                        ) {
                            onExportProjectBackup()
                        }
                        ChipButton(
                            label = if (isExportingPortableZip) "导出工程包中..." else "导出跨设备工程包 (.zip)",
                            selected = lastPortableZipFile != null,
                            enabled = !isExportingPortableZip
                        ) {
                            onExportPortableZip()
                        }
                        ChipButton(
                            label = if (isInspectingSync) "音画自检中..." else "音画时长自检与校准",
                            selected = syncIssues != null,
                            enabled = !isInspectingSync && shots.isNotEmpty()
                        ) {
                            onInspectAudioVideoSync(currentEp.id)
                        }
                    }
                    if (syncIssues != null) {
                        AssembleAudioVideoSyncDiagnosticsCard(
                            episodeId = currentEp.id,
                            syncIssues = syncIssues,
                            isCalibratingDurations = isCalibratingDurations,
                            onCalibrateShotDurations = onCalibrateShotDurations
                        )
                    }
                    AssembleOmnichannelDeliveryPanel(
                        currentEp = currentEp,
                        episodes = episodes,
                        shots = shots,
                        isExportingAudiobook = isExportingAudiobook,
                        onExportAudiobook = onExportAudiobook,
                        isExportingWebVtt = isExportingWebVtt,
                        onExportWebVtt = onExportWebVtt,
                        showImportSrtPanel = showImportSrtPanel,
                        onToggleImportSrtPanel = { onFinishingStateChange(finishingState.copy(showImportSrtPanel = !showImportSrtPanel)) },
                        importSrtDraft = importSrtDraft,
                        onImportSrtDraftChange = { text ->
                            if (text.length > MAX_ASSEMBLE_SRT_CHARS) onStatusMessage(SRT_TOO_LARGE)
                            else onFinishingStateChange(finishingState.copy(importSrtDraft = text))
                        },
                        isImportingEditedSrt = isImportingEditedSrt,
                        onPickSrtFile = { srtFilePicker.launch(arrayOf("application/x-subrip", "text/plain", "*/*")) },
                        onConfirmImportSrt = { epId, content ->
                            onFinishingStateChange(finishingState.copy(showImportSrtPanel = false))
                            onImportEditedSrt(epId, content)
                        },
                        isExportingStoryboardHtml = isExportingStoryboardHtml,
                        onExportStoryboardHtml = onExportStoryboardHtml,
                        isExportingMultiJianying = isExportingMultiJianying,
                        onExportMultiChapterJianying = onExportMultiChapterJianying,
                        showCustomCoverPanel = showCustomCoverPanel,
                        onToggleCustomCoverPanel = { onFinishingStateChange(finishingState.copy(showCustomCoverPanel = !showCustomCoverPanel)) },
                        customCoverTitle = customCoverTitle,
                        onCustomCoverTitleChange = { onFinishingStateChange(finishingState.copy(customCoverTitle = it)) },
                        customCoverSubtitle = customCoverSubtitle,
                        onCustomCoverSubtitleChange = { onFinishingStateChange(finishingState.copy(customCoverSubtitle = it)) },
                        customCoverBadge = customCoverBadge,
                        onCustomCoverBadgeChange = { onFinishingStateChange(finishingState.copy(customCoverBadge = it)) },
                        isGeneratingCustomCover = isGeneratingCustomCover,
                        onConfirmGenerateCustomCover = { title, subtitle, badge ->
                            onFinishingStateChange(finishingState.copy(showCustomCoverPanel = false))
                            onGenerateCustomLongFilmCover(title, subtitle, badge)
                        },
                        isBuildingPublishKit = isBuildingPublishKit,
                        onBuildPublishMetadataKit = onBuildPublishMetadataKit
                    )
                }
            }
            item(key = "advanced_post_production_disclosure_${currentEp.id}") {
                AssembleAdvancedPostProductionDisclosureCard(
                    expanded = showFinishingControls,
                    onToggleExpanded = { onFinishingStateChange(finishingState.copy(showFinishingControls = !showFinishingControls)) },
                    currentEp = currentEp,
                    projectAspectRatio = projectAspectRatio,
                    episodes = episodes,
                    shots = shots,
                    context = context,
                    scope = scope,
                    isMerging = isMerging,
                    isMergingLongFilm = isMergingLongFilm,
                    isGeneratingCover = isGeneratingCover,
                    subtitleBurnInConfig = subtitleBurnInConfig,
                    onSubtitleBurnInConfigChange = { onFinishingStateChange(finishingState.copy(subtitleBurnInConfig = it)) },
                    selectedTransitionPreset = selectedTransitionPreset,
                    onTransitionPresetChange = { onFinishingStateChange(finishingState.copy(selectedTransitionPreset = it)) },
                    episodeDefaultTransition = episodeDefaultTransition,
                    onEpisodeDefaultTransitionChange = { onFinishingStateChange(finishingState.copy(episodeDefaultTransition = it)) },
                    onUpdateEpisodeDefaultTransition = onUpdateEpisodeDefaultTransition,
                    watermarkCorner = watermarkCorner,
                    onWatermarkCornerChange = { onFinishingStateChange(finishingState.copy(watermarkCorner = it)) },
                    watermarkOpacity = finishingState.watermarkOpacity,
                    onWatermarkOpacityChange = { onFinishingStateChange(finishingState.copy(watermarkOpacity = it)) },
                    selectedCoverAspect = selectedCoverAspect,
                    onCoverAspectChange = { onFinishingStateChange(finishingState.copy(selectedCoverAspect = it)) },
                    onGenerateCoverPosterWithAspect = onGenerateCoverPosterWithAspect,
                    onGenerateCoverPoster = onGenerateCoverPoster,
                    selectedReframeMode = selectedReframeMode,
                    onReframeModeChange = { onFinishingStateChange(finishingState.copy(selectedReframeMode = it)) },
                    onReframeEpisodeVideo = onReframeEpisodeVideo,
                    onReframeEpisodeVideoWithMode = onReframeEpisodeVideoWithMode,
                    lastWave8ExportFile = lastWave8ExportFile,
                    lastWave8ExportLabel = lastWave8ExportLabel,
                    onExportFcpXmlPackageZip = onExportFcpXmlPackageZip,
                    onEnqueueBackgroundAssemble = {
                        if (bgmBusy) onStatusMessage("配乐正在加载或保存，请稍后再试")
                        else if (assemblyRequest == null) assemblyRequest = AssemblyRequest.BACKGROUND
                    },
                    selectedMergeIds = selectedMergeIds,
                    onEnqueueBackgroundMergeLongFilm = onEnqueueBackgroundMergeLongFilm,
                    showBatchArchiveDialog = showBatchArchiveDialog,
                    onOpenBatchArchiveDialog = { onFinishingStateChange(finishingState.copy(showBatchArchiveDialog = true)) },
                    isExportingStoryboardPdf = isExportingStoryboardPdf,
                    onExportStoryboardPdf = onExportStoryboardPdf,
                    proExportStatus = proExportStatus,
                    selectedPublishPlatform = selectedPublishPlatform,
                    onSelectPublishPlatform = onSelectPublishPlatform,
                    onExportFcpXml = onExportFcpXml,
                    onExportProjectFcpxml = onExportProjectFcpxml,
                    onExportAssSubtitles = onExportAssSubtitles,
                    onGeneratePublishPack = onGeneratePublishPack,
                    onStatusMessage = onStatusMessage
                )
            }
        } else {
            item(key = "empty_assemble_ep") {
                Text(
                    text = "暂无可合成剧集，请先在「剧本拆解」生成分集并出片",
                    color = HuangguoColors.TextMuted,
                    fontSize = 13.sp,
                    modifier = Modifier.padding(vertical = 24.dp)
                )
            }
        }
    }

    if (showBatchArchiveDialog) {
        AssembleBatchArchiveDialog(
            projectTitle = projectTitle,
            episodes = episodes,
            onDismiss = { onFinishingStateChange(finishingState.copy(showBatchArchiveDialog = false)) },
            onConfirmBatchArchive = onBatchAssembleAndArchiveEpisodes,
            onStatusMessage = onStatusMessage
        )
    }
}
