package com.huangguo.drama.ui.workbench

import android.content.Context
import android.content.Intent
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.verticalScroll
import com.huangguo.drama.ui.components.HuangguoIcons
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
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
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import com.huangguo.drama.data.AudioVideoSyncIssue
import com.huangguo.drama.data.ReviewIssueTag
import com.huangguo.drama.data.ProjectBackupSummary
import com.huangguo.drama.data.ShotReviewNote
import com.huangguo.drama.data.local.EpisodeShotProgressRow
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.ShotStatus
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.domain.model.SubtitleStylePreset
import com.huangguo.drama.domain.model.VideoAspectRatio
import com.huangguo.drama.media.BgmMoodPreset
import com.huangguo.drama.media.EpisodeQaReport
import com.huangguo.drama.media.ExportDeliveryHelper
import com.huangguo.drama.media.ExportQualityPreset
import com.huangguo.drama.media.FilmColorGrade
import com.huangguo.drama.media.PublishPlatformPreset
import com.huangguo.drama.media.CoverAspectPreset
import com.huangguo.drama.media.ReframeMode
import com.huangguo.drama.media.SubtitleBurnInConfig
import com.huangguo.drama.media.TransitionDurationPreset
import com.huangguo.drama.media.WatermarkConfig
import com.huangguo.drama.media.WatermarkCorner
import com.huangguo.drama.ui.components.MangoGradientButton
import com.huangguo.drama.ui.theme.HuangguoColors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.math.abs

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
    onEnqueueBackgroundMergeLongFilm: () -> Unit = {},
    onBatchAssembleAndArchiveEpisodes: (List<String>) -> Unit = {},
    onUpdateEpisodeDefaultTransition: (suspend (episodeId: String, transitionType: String) -> Unit)? = null,
    onGenerateCoverPosterWithAspect: (suspend (episodeId: String, preset: CoverAspectPreset) -> Result<File>)? = null,
    onFinishingConfigChanged: ((subtitleBurnInConfig: SubtitleBurnInConfig, transitionDurationPreset: TransitionDurationPreset, watermarkConfig: WatermarkConfig, coverAspectPreset: CoverAspectPreset) -> Unit)? = null
) {
    val clipboardManager = LocalClipboardManager.current
    var activeExportJob by remember { mutableStateOf<Job?>(null) }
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
                    session.statusBanner = "正在保存长片到系统相册..."
                    try {
                        val res = galleryExporter(videoPath, displayTitle)
                        session.statusBanner = res.fold(
                            onSuccess = { saved -> "已保存长片到系统相册：$saved" },
                            onFailure = { err -> "保存长片到相册失败：${err.message ?: "未知错误"}" }
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        session.statusBanner = "保存长片到相册失败：${e.message ?: "未知错误"}"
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
                activeExportJob = scope.launch {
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
                        activeExportJob = null
                    }
                }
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
        onPreviewSequence = { clips, bgmPath, bgmVolume ->
            session.previewClips = clips
            session.previewBgmPath = bgmPath
            session.previewBgmVolume = bgmVolume
        },
        hasActiveExportJob = activeExportJob?.isActive == true,
        onCancelExport = {
            activeExportJob?.cancel()
            activeExportJob = null
            session.statusBanner = "正在取消导出任务..."
        },
        onAssemble = { epId, burnSubtitles, bgmFile, bgmVolume, includeCliffhangerEndCard, includeChapterTitleCard, filmColorGrade, watermarkText, qualityPreset, reuseCachedIfUnchanged ->
            if (!session.isAssembling && !session.isMergingLongFilm) {
                activeExportJob = scope.launch {
                    session.isAssembling = true
                    onRenderingActiveChanged?.invoke(true)
                    session.mergeProgress = 0
                    try {
                        val progressCb: (Int) -> Unit = { pct ->
                            scope.launch { session.mergeProgress = pct }
                        }
                        val res = when {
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
                            onSuccess = { "单集多轨 MP4（音画+字幕）已合成并保存到 Movies/HuangguoDrama！" },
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
                        activeExportJob = null
                    }
                }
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
                            onSuccess = { "已发布到「黄果剧场」，现在即可全屏刷剧观看！" },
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
                    session.statusBanner = "正在生成 9:16 封面海报..."
                    try {
                        val res = onGenerateCoverPoster(epId)
                        session.statusBanner = res.fold(
                            onSuccess = { file ->
                                if (selectedEpisodeId == epId) {
                                    episodeState.lastCoverPosterFile = file
                                }
                                "9:16 封面海报已生成：${file.absolutePath}"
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
        onCaptureCurrentFrameAsNextFirstFrame = wave2Actions.onExtractShotFrameAtMs?.let { extractFrame ->
            { shotId, sourceTimestampMs ->
                scope.launch {
                    try {
                        extractFrame(shotId, sourceTimestampMs, true).fold(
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
        onExportBilingualSubtitles = { epId ->
            val exporter = wave3Actions.onExportBilingualSubtitles
            if (exporter == null) {
                session.statusBanner = "当前环境暂未接入双语 SRT/VTT 导出服务"
            } else if (!session.proExportStatus.isBusy) {
                scope.launch {
                    session.proExportStatus = ProExportStatusUi(
                        isBusy = true,
                        activeAction = ProExportActionUi.BILINGUAL_SRT_VTT
                    )
                    session.statusBanner = "正在导出中英双语 SRT/VTT 字幕..."
                    try {
                        exporter(epId).fold(
                            onSuccess = { (srtFile, vttFile) ->
                                val msg = "双语字幕已导出：${srtFile.name} + ${vttFile.name}"
                                session.proExportStatus = ProExportStatusUi(
                                    isBusy = false,
                                    lastMessage = msg,
                                    lastOutputPath = srtFile.absolutePath,
                                    isError = false
                                )
                                session.statusBanner = msg
                            },
                            onFailure = { err ->
                                val msg = "导出双语字幕失败：${err.message ?: "未知错误"}"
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
                        val msg = "导出双语字幕失败：${e.message ?: "未知错误"}"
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
        onEnqueueBackgroundAssemble = onEnqueueBackgroundAssemble,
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
        onFinishingConfigChanged = onFinishingConfigChanged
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
    onPreviewSequence: (clips: List<PreviewClip>, bgmPath: String, bgmVolume: Float) -> Unit,
    lastExportedSrtFile: File?,
    lastCoverPosterFile: File?,
    lastJianyingZipFile: File?,
    onGenerateBuiltInBgm: suspend (episodeId: String, preset: BgmMoodPreset) -> Result<File>,
    onStatusMessage: (String) -> Unit,
    onAssemble: (
        episodeId: String,
        burnSubtitles: Boolean,
        bgmFile: File?,
        bgmVolume: Float,
        includeCliffhangerEndCard: Boolean,
        includeChapterTitleCard: Boolean,
        filmColorGrade: FilmColorGrade,
        watermarkText: String,
        qualityPreset: ExportQualityPreset,
        reuseCachedIfUnchanged: Boolean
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
    onCaptureCurrentFrameAsNextFirstFrame: ((shotId: String, sourceTimestampMs: Long) -> Unit)? = null,
    proExportStatus: ProExportStatusUi = ProExportStatusUi(),
    selectedPublishPlatform: PublishPlatformPreset = PublishPlatformPreset.BILIBILI_1080P,
    onSelectPublishPlatform: ((PublishPlatformPreset) -> Unit)? = null,
    isExportingStoryboardPdf: Boolean = false,
    hasActiveExportJob: Boolean = false,
    onCancelExport: () -> Unit = {},
    onExportFcpXml: (episodeId: String) -> Unit = {},
    onExportProjectFcpxml: (() -> Unit)? = null,
    onExportAssSubtitles: (episodeId: String) -> Unit = {},
    onExportBilingualSubtitles: (episodeId: String) -> Unit = {},
    onGeneratePublishPack: (episodeId: String) -> Unit = {},
    onExportStoryboardPdf: (episodeId: String) -> Unit = {},
    onOpenTheater: () -> Unit,
    onReframeEpisodeVideo: (targetAspect: String) -> Unit = {},
    onReframeEpisodeVideoWithMode: ((targetAspect: String, mode: ReframeMode) -> Unit)? = null,
    lastWave8ExportFile: File? = null,
    lastWave8ExportLabel: String = "",
    onExportFcpXmlPackageZip: () -> Unit = {},
    onEnqueueBackgroundAssemble: () -> Unit = {},
    onEnqueueBackgroundMergeLongFilm: () -> Unit = {},
    onBatchAssembleAndArchiveEpisodes: (List<String>) -> Unit = {},
    onUpdateEpisodeDefaultTransition: ((episodeId: String, transitionType: String) -> Unit)? = null,
    onGenerateCoverPosterWithAspect: ((episodeId: String, preset: CoverAspectPreset) -> Unit)? = null,
    onFinishingConfigChanged: ((subtitleBurnInConfig: SubtitleBurnInConfig, transitionDurationPreset: TransitionDurationPreset, watermarkConfig: WatermarkConfig, coverAspectPreset: CoverAspectPreset) -> Unit)? = null
) {
    val currentEp = episodes.firstOrNull { it.id == selectedEpisodeId }
    val readyClips = shots.filter { it.status == ShotStatus.COMPLETED && it.localVideoPath.isNotBlank() && File(it.localVideoPath).exists() }
    val audioReadyCount = shots.count { it.localAudioPath.isNotBlank() && File(it.localAudioPath).exists() }
    var burnSubtitles by remember(currentEp?.id) { mutableStateOf(currentEp?.burnSubtitles ?: true) }
    var enableSuspenseEndCard by remember(currentEp?.id) { mutableStateOf(true) }
    var enableChapterTitleCard by remember(currentEp?.id) { mutableStateOf(true) }
    var selectedColorGrade by remember(currentEp?.id) { mutableStateOf(FilmColorGrade.NATURAL) }
    var selectedQualityPreset by remember(currentEp?.id) { mutableStateOf(ExportQualityPreset.CINEMA_1080P) }
    var selectedReframeMode by remember(currentEp?.id) { mutableStateOf(ReframeMode.CENTER_CROP) }
    var watermarkText by remember(currentEp?.id) { mutableStateOf("") }
    var reuseCachedIfUnchanged by remember(currentEp?.id) { mutableStateOf(true) }
    var showImportSrtPanel by remember(currentEp?.id) { mutableStateOf(false) }
    var importSrtDraft by remember(currentEp?.id) { mutableStateOf("") }
    var showCustomCoverPanel by remember(projectTitle) { mutableStateOf(false) }
    var showBatchArchiveDialog by remember(projectTitle) { mutableStateOf(false) }
    var customCoverTitle by remember(projectTitle) { mutableStateOf(projectTitle) }
    var customCoverSubtitle by remember(projectTitle, episodes.size) { mutableStateOf("共 ${episodes.size} 章完整合集") }
    var customCoverBadge by remember(projectTitle) { mutableStateOf("影视级合集") }
    var selectedBgmFile by remember(currentEp?.id) { mutableStateOf<File?>(null) }
    var selectedBgmPreset by remember(currentEp?.id) { mutableStateOf<BgmMoodPreset?>(null) }
    var bgmVolume by remember(currentEp?.id) { mutableFloatStateOf(0.30f) }
    var selectedTimelineShotId by remember(currentEp?.id) { mutableStateOf(shots.firstOrNull()?.id) }
    var previewPositionMs by remember(currentEp?.id) { mutableLongStateOf(0L) }
    var inlineSeekRequest by remember(currentEp?.id) { mutableStateOf<Pair<Long, Long>?>(null) }
    var inlineSeekToken by remember(currentEp?.id) { mutableLongStateOf(0L) }
    var showFinishingControls by remember(currentEp?.id) { mutableStateOf(false) }
    var subtitleBurnInConfig by remember(currentEp?.id) { mutableStateOf(SubtitleBurnInConfig()) }
    var selectedTransitionPreset by remember(currentEp?.id) { mutableStateOf(TransitionDurationPreset.STANDARD) }
    var episodeDefaultTransition by remember(currentEp?.id) { mutableStateOf("cut") }
    var watermarkCorner by remember(currentEp?.id) { mutableStateOf(WatermarkCorner.BOTTOM_RIGHT) }
    var selectedCoverAspect by remember(currentEp?.id, projectAspectRatio) {
        mutableStateOf(CoverAspectPreset.fromRatio(projectAspectRatio))
    }
    LaunchedEffect(
        subtitleBurnInConfig,
        selectedTransitionPreset,
        watermarkText,
        watermarkCorner,
        selectedCoverAspect
    ) {
        onFinishingConfigChanged?.invoke(
            subtitleBurnInConfig.normalized(),
            selectedTransitionPreset,
            WatermarkConfig(text = watermarkText.trim(), corner = watermarkCorner),
            selectedCoverAspect
        )
    }
    LaunchedEffect(shots) {
        if (selectedTimelineShotId == null || shots.none { it.id == selectedTimelineShotId }) {
            selectedTimelineShotId = shots.firstOrNull()?.id
            previewPositionMs = 0L
        }
    }
    val resolvedCurrentShotId = remember(shots, previewPositionMs, selectedTimelineShotId) {
        resolveShotIdAtPositionMs(
            shots = shots,
            positionMs = previewPositionMs,
            fallbackShotId = selectedTimelineShotId
        )
    }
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
        selectedBgmFile = runCatching {
            path.takeIf { it.isNotBlank() }
                ?.let(::File)
                ?.takeIf { it.exists() && it.isFile && it.length() > 0L }
        }.getOrNull()
    }
    var isCopyingBgm by remember(currentEp?.id) { mutableStateOf(false) }
    var isGeneratingBgm by remember(currentEp?.id) { mutableStateOf(false) }
    val bgmPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null && !isCopyingBgm) {
            scope.launch {
                isCopyingBgm = true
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
                        val dest = File(bgmDir, "bgm_${currentEp?.id}_${System.currentTimeMillis()}.$extension")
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
                        selectedBgmFile = copied
                        selectedBgmPreset = null
                        val episodeId = currentEp?.id
                        if (!episodeId.isNullOrBlank()) {
                            try {
                                onUpdateEpisodeBgmPath(episodeId, copied.absolutePath)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                onStatusMessage("本地配乐已导入，但保存章节选择失败：${e.message}")
                            }
                        }
                        onStatusMessage("已导入本地配乐：${copied.name}（支持人声闪避）")
                    } else {
                        onStatusMessage("读取本地 BGM 失败")
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    onStatusMessage("读取本地 BGM 失败：${e.message}")
                } finally {
                    isCopyingBgm = false
                }
            }
        }
    }

    val srtFilePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            scope.launch {
                val text = withContext(Dispatchers.IO) {
                    runCatching {
                        context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
                    }.getOrNull()
                }
                if (!text.isNullOrBlank()) {
                    importSrtDraft = text
                    showImportSrtPanel = true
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
            item(key = "inline_cinema_preview_${currentEp.id}") {
                InlineCinemaPreviewPlayer(
                    videoPath = currentEp.exportedVideoPath,
                    aspectRatio = projectAspectRatio,
                    title = if (projectTitle.isNotBlank()) {
                        "$projectTitle · 第${currentEp.episodeNumber}集 ${currentEp.title}"
                    } else {
                        "第${currentEp.episodeNumber}集 ${currentEp.title}"
                    },
                    currentShotId = resolvedCurrentShotId,
                    onAddQuickReviewNote = onAddQuickReviewNote,
                    seekRequest = inlineSeekRequest,
                    onPositionChanged = { posMs ->
                        previewPositionMs = posMs
                        selectedTimelineShotId = resolveShotIdAtPositionMs(shots, posMs, selectedTimelineShotId)
                    },
                    onAddQuickReviewNoteWithTimestamp = onAddQuickReviewNoteWithTimestamp,
                    reviewNotes = reviewNotes,
                    onCaptureCurrentFrameAsNextFirstFrame = onCaptureCurrentFrameAsNextFirstFrame
                )
            }
            item(key = "long_film_and_cache_actions") {
                val exportedEpisodes = episodes
                    .filter { it.exportedVideoPath.isNotBlank() }
                    .sortedBy { it.episodeNumber }
                val exportedEpisodeIds = exportedEpisodes.map { it.id }
                var selectedMergeIdSet by remember(exportedEpisodeIds) {
                    mutableStateOf(exportedEpisodeIds.toSet())
                }
                val selectedMergeIds = exportedEpisodes
                    .map { it.id }
                    .filter { it in selectedMergeIdSet }
                val allExportedSelected = exportedEpisodes.isNotEmpty() && selectedMergeIds.size == exportedEpisodes.size
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(HuangguoColors.SurfaceCard)
                        .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(16.dp))
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "多章合片与缓存管理",
                            color = HuangguoColors.TextPrimary,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "已成片 ${exportedEpisodes.size}/${episodes.size} 章",
                            color = HuangguoColors.MangoGold,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                    if (exportedEpisodes.isNotEmpty()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            ChipButton(
                                label = "全选",
                                selected = allExportedSelected,
                                enabled = !isMergingLongFilm && !isBuildingChapterTimestamps
                            ) {
                                selectedMergeIdSet = if (allExportedSelected) {
                                    emptySet()
                                } else {
                                    exportedEpisodeIds.toSet()
                                }
                            }
                            exportedEpisodes.forEach { ep ->
                                val isChecked = ep.id in selectedMergeIdSet
                                ChipButton(
                                    label = if (isChecked) "✓ 第${ep.episodeNumber}章" else "第${ep.episodeNumber}章",
                                    selected = isChecked,
                                    enabled = !isMergingLongFilm && !isBuildingChapterTimestamps
                                ) {
                                    selectedMergeIdSet = if (isChecked) {
                                        selectedMergeIdSet - ep.id
                                    } else {
                                        selectedMergeIdSet + ep.id
                                    }
                                }
                            }
                        }
                    }
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        ChipButton(
                            label = if (isMergingLongFilm) "多章合片导出中..." else "多章合片导出长视频",
                            selected = selectedMergeIds.isNotEmpty() && !isMergingLongFilm,
                            enabled = selectedMergeIds.isNotEmpty() && !isMergingLongFilm && !isMerging
                        ) {
                            onMergeChaptersToLongFilm(selectedMergeIds)
                        }
                        ChipButton(
                            label = if (isBuildingChapterTimestamps) "生成时间码中..." else "复制章节时间码目录",
                            selected = false,
                            enabled = selectedMergeIds.isNotEmpty() && !isBuildingChapterTimestamps && !isMergingLongFilm
                        ) {
                            onBuildLongFilmChapters(selectedMergeIds)
                        }
                        ChipButton(
                            label = if (isCleaningCache) "清理缓存中..." else "清理已成片临时缓存",
                            selected = false,
                            enabled = !isCleaningCache && !isMerging && !isMergingLongFilm
                        ) {
                            onCleanupProjectCache()
                        }
                    }
                    if (isMergingLongFilm) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            LinearProgressIndicator(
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
                    if (lastLongFilmOutput != null) {
                        Text(
                            text = "已合片导出：${lastLongFilmOutput.first.name} + ${lastLongFilmOutput.second.name}",
                            color = HuangguoColors.EmeraldDone,
                            fontSize = 11.sp,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    if (!lastLongFilmPath.isNullOrBlank()) {
                        ChipButton(
                            label = if (isExportingLongFilmToGallery) "保存相册中..." else "保存长片到系统相册",
                            selected = true,
                            enabled = !isExportingLongFilmToGallery
                        ) {
                            val title = projectTitle.ifBlank { "长片合集" }
                            onExportLongFilmToGallery(lastLongFilmPath, title)
                        }
                    }
                }
            }
            if (shots.isNotEmpty()) {
                item(key = "visual_timeline_${currentEp.id}") {
                    VisualTimelineCard(
                        shots = shots,
                        selectedShotId = selectedTimelineShotId,
                        hasBgm = selectedBgmFile != null,
                        onSelectShot = { shotId ->
                            selectedTimelineShotId = shotId
                            val startMs = resolveShotStartPositionMs(shots, shotId)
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
                        onSeekToMs = { posMs ->
                            previewPositionMs = posMs
                            selectedTimelineShotId = resolveShotIdAtPositionMs(shots, posMs, selectedTimelineShotId)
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
                                selectedQualityPreset = preset
                                onStatusMessage("导出画质已切换：${preset.label}")
                            }
                        }
                    }
                    OutlinedTextField(
                        value = watermarkText,
                        onValueChange = { watermarkText = it },
                        label = { Text("角落水印文案（选填，如 @工作室名）") },
                        singleLine = true,
                        colors = studioFieldColors(),
                        modifier = Modifier.fillMaxWidth()
                    )
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(HuangguoColors.InsetSurface)
                            .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(12.dp))
                            .padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { showFinishingControls = !showFinishingControls },
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "精修交付参数（字幕微调 · 转场 · 水印角位 · 封面比例）",
                                    color = HuangguoColors.TextPrimary,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Text(
                                    text = "字号 ${String.format(Locale.US, "%.2fx", subtitleBurnInConfig.fontScale)} · ${selectedTransitionPreset.label} · 水印${watermarkCorner.label} · 封面 ${selectedCoverAspect.ratio}",
                                    color = HuangguoColors.TextMuted,
                                    fontSize = 10.5.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Text(
                                text = if (showFinishingControls) "收起" else "展开",
                                color = HuangguoColors.MangoGold,
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                        if (showFinishingControls) {
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(
                                    text = "字幕烧录微调",
                                    color = HuangguoColors.TextSecondary,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    listOf(
                                        "字号 0.85x" to 0.85f,
                                        "字号 1.0x" to 1.0f,
                                        "字号 1.15x" to 1.15f,
                                        "字号 1.30x" to 1.30f
                                    ).forEach { (label, scale) ->
                                        ChipButton(
                                            label = label,
                                            selected = abs(subtitleBurnInConfig.fontScale - scale) < 0.02f
                                        ) {
                                            subtitleBurnInConfig = subtitleBurnInConfig.copy(fontScale = scale).normalized()
                                        }
                                    }
                                    listOf(
                                        "细描边 0.7x" to 0.7f,
                                        "标准描边 1.0x" to 1.0f,
                                        "粗描边 1.4x" to 1.4f
                                    ).forEach { (label, stroke) ->
                                        ChipButton(
                                            label = label,
                                            selected = abs(subtitleBurnInConfig.strokeWidthScale - stroke) < 0.05f
                                        ) {
                                            subtitleBurnInConfig = subtitleBurnInConfig.copy(strokeWidthScale = stroke).normalized()
                                        }
                                    }
                                    listOf(
                                        "位置偏上" to -0.10f,
                                        "位置默认" to 0f,
                                        "位置偏下" to 0.10f
                                    ).forEach { (label, offset) ->
                                        ChipButton(
                                            label = label,
                                            selected = abs(subtitleBurnInConfig.verticalOffsetNdc - offset) < 0.02f
                                        ) {
                                            subtitleBurnInConfig = subtitleBurnInConfig.copy(verticalOffsetNdc = offset).normalized()
                                        }
                                    }
                                    ChipButton(
                                        label = if (subtitleBurnInConfig.respectVerticalSafeArea) "竖屏安全区：开" else "竖屏安全区：关",
                                        selected = subtitleBurnInConfig.respectVerticalSafeArea
                                    ) {
                                        subtitleBurnInConfig = subtitleBurnInConfig.copy(
                                            respectVerticalSafeArea = !subtitleBurnInConfig.respectVerticalSafeArea
                                        )
                                    }
                                    ChipButton(
                                        label = if (subtitleBurnInConfig.showSpeakerBadge) "角色名角标：开" else "角色名角标：关",
                                        selected = subtitleBurnInConfig.showSpeakerBadge
                                    ) {
                                        subtitleBurnInConfig = subtitleBurnInConfig.copy(
                                            showSpeakerBadge = !subtitleBurnInConfig.showSpeakerBadge
                                        )
                                    }
                                }
                            }
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(
                                    text = "转场时长预设与全集默认转场",
                                    color = HuangguoColors.TextSecondary,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    TransitionDurationPreset.entries.forEach { preset ->
                                        ChipButton(
                                            label = preset.label,
                                            selected = selectedTransitionPreset == preset
                                        ) {
                                            selectedTransitionPreset = preset
                                            onStatusMessage("转场节奏预设已切换：${preset.label}")
                                        }
                                    }
                                }
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    listOf(
                                        "硬切" to "cut",
                                        "闪白" to "flash_white",
                                        "黑场淡入" to "fade_black",
                                        "左推" to "slide_left",
                                        "擦除" to "wipe_left"
                                    ).forEach { (label, transId) ->
                                        ChipButton(
                                            label = "默认：$label",
                                            selected = episodeDefaultTransition == transId
                                        ) {
                                            episodeDefaultTransition = transId
                                            if (onUpdateEpisodeDefaultTransition != null) {
                                                onUpdateEpisodeDefaultTransition(currentEp.id, transId)
                                            } else {
                                                onStatusMessage("本集默认转场已设为：$label")
                                            }
                                        }
                                    }
                                }
                            }
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(
                                    text = "水印角位",
                                    color = HuangguoColors.TextSecondary,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    WatermarkCorner.entries.forEach { corner ->
                                        ChipButton(
                                            label = corner.label,
                                            selected = watermarkCorner == corner
                                        ) {
                                            watermarkCorner = corner
                                            onStatusMessage("水印角位已切换：${corner.label}")
                                        }
                                    }
                                }
                            }
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(
                                    text = "封面海报画幅",
                                    color = HuangguoColors.TextSecondary,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    CoverAspectPreset.entries.forEach { preset ->
                                        ChipButton(
                                            label = preset.ratio,
                                            selected = selectedCoverAspect == preset
                                        ) {
                                            selectedCoverAspect = preset
                                            onStatusMessage("封面海报画幅已选：${preset.ratio}（${preset.width}x${preset.height}）")
                                        }
                                    }
                                    ChipButton(
                                        label = if (isGeneratingCover) "生成海报中..." else "生成 ${selectedCoverAspect.ratio} 封面",
                                        selected = true,
                                        enabled = !isGeneratingCover
                                    ) {
                                        if (onGenerateCoverPosterWithAspect != null) {
                                            onGenerateCoverPosterWithAspect(currentEp.id, selectedCoverAspect)
                                        } else {
                                            onGenerateCoverPoster(currentEp.id)
                                        }
                                    }
                                }
                            }
                        }
                    }
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        ChipButton(
                            label = if (burnSubtitles) "烧录黄果描边字幕：开" else "烧录黄果描边字幕：关",
                            selected = burnSubtitles
                        ) { burnSubtitles = !burnSubtitles }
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
                            enableChapterTitleCard = !enableChapterTitleCard
                            onStatusMessage(
                                if (enableChapterTitleCard) "已开启章节片头卡（片头自动叠加章名标题卡）"
                                else "已关闭章节片头卡"
                            )
                        }
                        ChipButton(
                            label = if (enableSuspenseEndCard) "片尾悬念尾卡：开" else "片尾悬念尾卡：关",
                            selected = enableSuspenseEndCard
                        ) {
                            enableSuspenseEndCard = !enableSuspenseEndCard
                            onStatusMessage(
                                if (enableSuspenseEndCard) "已开启片尾悬念尾卡（成片末尾自动叠加下集悬念卡）"
                                else "已关闭片尾悬念尾卡"
                            )
                        }
                        ChipButton(
                            label = "胶片调色：${selectedColorGrade.label}",
                            selected = selectedColorGrade != FilmColorGrade.NATURAL
                        ) {
                            val grades = FilmColorGrade.entries
                            val nextIdx = (grades.indexOf(selectedColorGrade) + 1) % grades.size
                            selectedColorGrade = grades[nextIdx]
                            onStatusMessage("胶片调色已切换：${selectedColorGrade.label}")
                        }
                        ChipButton(
                            label = when {
                                isCopyingBgm -> "导入BGM中..."
                                selectedBgmFile != null -> "BGM已选✓"
                                else -> "选本地BGM"
                            },
                            selected = selectedBgmFile != null,
                            enabled = !isCopyingBgm
                        ) { bgmPicker.launch(arrayOf("audio/*")) }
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
                        val hasExportedMp4 = exportedMp4File != null && exportedMp4File.exists() && exportedMp4File.length() > 0L
                        val hasExportedSrt = lastExportedSrtFile != null && lastExportedSrtFile.exists() && lastExportedSrtFile.length() > 0L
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
                                onPreviewSequence(
                                    listOf(
                                        PreviewClip(
                                            shotId = "exported_episode",
                                            shotNumber = 0,
                                            videoPath = exportedMp4File.absolutePath
                                        )
                                    ),
                                    "",
                                    0f
                                )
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
                        val hasCoverPoster = lastCoverPosterFile != null && lastCoverPosterFile.exists() && lastCoverPosterFile.length() > 0L
                        val hasJianyingZip = lastJianyingZipFile != null && lastJianyingZipFile.exists() && lastJianyingZipFile.length() > 0L
                        ChipButton(
                            label = if (isGeneratingCover) "生成海报中..." else "生成 9:16 封面海报",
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
                                chooserTitle = "分享 9:16 封面海报",
                                missingFileMessage = "尚未生成 9:16 封面海报，请先点击「生成 9:16 封面海报」",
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
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(HuangguoColors.InsetSurface)
                                .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(12.dp))
                                .padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            if (syncIssues.isEmpty()) {
                                Text(
                                    text = "音画时长自检通过：所有分镜音画时长匹配良好",
                                    color = HuangguoColors.EmeraldDone,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                            } else {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = "发现 ${syncIssues.size} 个音画时长偏差分镜",
                                        color = HuangguoColors.WarningInk,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                    ChipButton(
                                        label = if (isCalibratingDurations) "校准中..." else "一键校准时长",
                                        selected = true,
                                        enabled = !isCalibratingDurations
                                    ) {
                                        onCalibrateShotDurations(currentEp.id)
                                    }
                                }
                                syncIssues.forEach { issue ->
                                    Text(
                                        text = "• 镜 #${issue.shotIndex}：视频 ${issue.videoDurationSec}s / 配音 ${String.format(Locale.US, "%.1f", issue.audioDurationSec)}s（偏差 ${String.format(Locale.US, "%+.1f", issue.deltaSec)}s）",
                                        color = HuangguoColors.TextSecondary,
                                        fontSize = 11.sp
                                    )
                                }
                            }
                        }
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = "全渠道交付导出快捷区",
                            color = HuangguoColors.TextSecondary,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        val targetMultiEpisodeIds = remember(episodes) {
                            val exportedIds = episodes
                                .filter { it.exportedVideoPath.isNotBlank() }
                                .sortedBy { it.episodeNumber }
                                .map { it.id }
                            exportedIds.ifEmpty { episodes.sortedBy { it.episodeNumber }.map { it.id } }
                        }
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            ChipButton(
                                label = if (isExportingAudiobook) "导出有声剧中..." else "导出有声剧 (.wav+.lrc)",
                                selected = false,
                                enabled = !isExportingAudiobook && shots.isNotEmpty()
                            ) {
                                onExportAudiobook(currentEp.id)
                            }
                            ChipButton(
                                label = if (isExportingWebVtt) "导出VTT中..." else "导出 WebVTT (.vtt)",
                                selected = false,
                                enabled = !isExportingWebVtt && shots.isNotEmpty()
                            ) {
                                onExportWebVtt(currentEp.id)
                            }
                            ChipButton(
                                label = if (showImportSrtPanel) "收起导入SRT" else "导入精修 SRT",
                                selected = showImportSrtPanel,
                                enabled = !isImportingEditedSrt
                            ) {
                                showImportSrtPanel = !showImportSrtPanel
                            }
                            ChipButton(
                                label = if (isExportingStoryboardHtml) "导出导演表中..." else "导出图文导演表 (.html)",
                                selected = false,
                                enabled = !isExportingStoryboardHtml && shots.isNotEmpty()
                            ) {
                                onExportStoryboardHtml(currentEp.id)
                            }
                            ChipButton(
                                label = if (isExportingMultiJianying) "打包多章草稿中..." else "导出多章剪映草稿 (.zip)",
                                selected = false,
                                enabled = !isExportingMultiJianying && targetMultiEpisodeIds.isNotEmpty()
                            ) {
                                onExportMultiChapterJianying(targetMultiEpisodeIds)
                            }
                            ChipButton(
                                label = if (showCustomCoverPanel) "收起合集封面" else "生成合集横屏封面",
                                selected = showCustomCoverPanel,
                                enabled = !isGeneratingCustomCover
                            ) {
                                showCustomCoverPanel = !showCustomCoverPanel
                            }
                            ChipButton(
                                label = if (isBuildingPublishKit) "生成物料包中..." else "复制发布物料包",
                                selected = false,
                                enabled = !isBuildingPublishKit && targetMultiEpisodeIds.isNotEmpty()
                            ) {
                                onBuildPublishMetadataKit(targetMultiEpisodeIds)
                            }
                        }
                        if (showImportSrtPanel) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(HuangguoColors.InsetSurface)
                                    .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(12.dp))
                                    .padding(10.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                OutlinedTextField(
                                    value = importSrtDraft,
                                    onValueChange = { importSrtDraft = it },
                                    label = { Text("粘贴精修 SRT 字幕内容") },
                                    minLines = 3,
                                    maxLines = 6,
                                    colors = studioFieldColors(),
                                    modifier = Modifier.fillMaxWidth()
                                )
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    ChipButton(
                                        label = "从文件读取 .srt",
                                        selected = false
                                    ) {
                                        srtFilePicker.launch(arrayOf("application/x-subrip", "text/plain", "*/*"))
                                    }
                                    ChipButton(
                                        label = if (isImportingEditedSrt) "导入中..." else "确认导入精修 SRT",
                                        selected = true,
                                        enabled = !isImportingEditedSrt && importSrtDraft.isNotBlank()
                                    ) {
                                        val content = importSrtDraft
                                        showImportSrtPanel = false
                                        onImportEditedSrt(currentEp.id, content)
                                    }
                                }
                            }
                        }
                        if (showCustomCoverPanel) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(HuangguoColors.InsetSurface)
                                    .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(12.dp))
                                    .padding(10.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                OutlinedTextField(
                                    value = customCoverTitle,
                                    onValueChange = { customCoverTitle = it },
                                    label = { Text("合集封面主标题") },
                                    singleLine = true,
                                    colors = studioFieldColors(),
                                    modifier = Modifier.fillMaxWidth()
                                )
                                OutlinedTextField(
                                    value = customCoverSubtitle,
                                    onValueChange = { customCoverSubtitle = it },
                                    label = { Text("合集封面副标题") },
                                    singleLine = true,
                                    colors = studioFieldColors(),
                                    modifier = Modifier.fillMaxWidth()
                                )
                                OutlinedTextField(
                                    value = customCoverBadge,
                                    onValueChange = { customCoverBadge = it },
                                    label = { Text("合集封面角标文案") },
                                    singleLine = true,
                                    colors = studioFieldColors(),
                                    modifier = Modifier.fillMaxWidth()
                                )
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.End
                                ) {
                                    ChipButton(
                                        label = if (isGeneratingCustomCover) "生成封面中..." else "确认生成合集封面",
                                        selected = true,
                                        enabled = !isGeneratingCustomCover && customCoverTitle.isNotBlank()
                                    ) {
                                        showCustomCoverPanel = false
                                        onGenerateCustomLongFilmCover(
                                            customCoverTitle.trim(),
                                            customCoverSubtitle.trim(),
                                            customCoverBadge.trim()
                                        )
                                    }
                                }
                            }
                        }
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = if (isGeneratingBgm) "内置情绪 BGM（生成中...）" else "内置情绪 BGM（免版权）",
                            color = HuangguoColors.TextSecondary,
                            fontSize = 11.sp
                        )
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            items(BgmMoodPreset.entries, key = { it.name }) { preset ->
                                ChipButton(
                                    label = preset.uiLabel(),
                                    selected = selectedBgmPreset == preset && selectedBgmFile != null,
                                    enabled = !isGeneratingBgm && !isCopyingBgm
                                ) {
                                    if (!isGeneratingBgm) {
                                        scope.launch {
                                            isGeneratingBgm = true
                                            onStatusMessage("正在生成内置情绪 BGM：${preset.uiLabel()}...")
                                            try {
                                                val res = onGenerateBuiltInBgm(currentEp.id, preset)
                                                res.fold(
                                                    onSuccess = { file ->
                                                        selectedBgmFile = file
                                                        selectedBgmPreset = preset
                                                        scope.launch {
                                                            try {
                                                                onUpdateEpisodeBgmPath(currentEp.id, file.absolutePath)
                                                            } catch (e: CancellationException) {
                                                                throw e
                                                            } catch (e: Exception) {
                                                                onStatusMessage("BGM 已选用，但保存章节选择失败：${e.message}")
                                                            }
                                                        }
                                                        onStatusMessage("已选用内置情绪 BGM：${preset.uiLabel()}（支持人声闪避）")
                                                    },
                                                    onFailure = { err ->
                                                        onStatusMessage("内置情绪 BGM 生成失败：${err.message}")
                                                    }
                                                )
                                            } catch (e: CancellationException) {
                                                throw e
                                            } catch (e: Exception) {
                                                onStatusMessage("内置情绪 BGM 生成失败：${e.message}")
                                            } finally {
                                                isGeneratingBgm = false
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = "BGM音量(人声闪避)",
                            color = HuangguoColors.TextSecondary,
                            fontSize = 11.sp
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            listOf(
                                "静音 0%" to 0.00f,
                                "轻柔 15%" to 0.15f,
                                "轻柔 20%" to 0.20f,
                                "标准 25%" to 0.25f,
                                "标准 30%" to 0.30f,
                                "浓郁 45%" to 0.45f
                            ).forEach { (label, level) ->
                                ChipButton(
                                    label = label,
                                    selected = kotlin.math.abs(bgmVolume - level) < 0.01f
                                ) { bgmVolume = level }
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
                                reuseCachedIfUnchanged = !reuseCachedIfUnchanged
                                onStatusMessage(
                                    if (reuseCachedIfUnchanged) "已开启未变更渲染缓存复用" else "已关闭渲染缓存复用，本次将强制重渲"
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
                            reuseCachedIfUnchanged = !reuseCachedIfUnchanged
                            onStatusMessage(
                                if (reuseCachedIfUnchanged) "已开启未变更渲染缓存复用" else "已关闭渲染缓存复用，本次将强制重渲"
                            )
                        }
                    }

                    MangoGradientButton(
                        text = if (isMerging) "合成导出中..." else "合成导出 MP4",
                        enabled = readyClips.isNotEmpty() && !isMerging,
                        onClick = {
                            onAssemble(
                                currentEp.id,
                                burnSubtitles,
                                selectedBgmFile,
                                bgmVolume,
                                enableSuspenseEndCard,
                                enableChapterTitleCard,
                                selectedColorGrade,
                                watermarkText.trim(),
                                selectedQualityPreset,
                                reuseCachedIfUnchanged
                            )
                        },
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
                                    readyClips.map { shot ->
                                        PreviewClip(
                                            shotId = shot.id,
                                            shotNumber = shot.shotIndex,
                                            videoPath = shot.localVideoPath,
                                            audioPath = shot.localAudioPath,
                                            dialogue = shot.dialogue,
                                            narration = shot.narration,
                                            trimStartMs = shot.trimStartMs,
                                            trimEndMs = shot.trimEndMs,
                                            durationMs = shot.durationSeconds * 1000L,
                                            audioDurationMs = shot.audioDurationMs,
                                            audioOffsetMs = shot.audioOffsetMs,
                                            transitionLabel = shot.transitionType.ifBlank { "切" },
                                            speakerName = characters.firstOrNull { it.id in shot.characterIds }?.name.orEmpty()
                                        )
                                    },
                                    selectedBgmFile?.absolutePath.orEmpty(),
                                    bgmVolume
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

                    if (currentEp.exportedVideoPath.isNotBlank() && File(currentEp.exportedVideoPath).exists()) {
                        Text(
                            text = "已导出成片：${File(currentEp.exportedVideoPath).name}",
                            color = HuangguoColors.EmeraldDone,
                            fontSize = 12.sp
                        )
                    }

                    if (qaReport != null) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(HuangguoColors.SurfaceDark)
                                .border(
                                    1.dp,
                                    if (qaReport.passed) HuangguoColors.EmeraldDone.copy(alpha = 0.5f) else Color(0xFFF59E0B).copy(alpha = 0.6f),
                                    RoundedCornerShape(12.dp)
                                )
                                .padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = if (qaReport.passed) "质检通过" else "质检警告",
                                    color = if (qaReport.passed) Color.White else Color.White,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(if (qaReport.passed) HuangguoColors.EmeraldDone else Color(0xFFF59E0B))
                                        .padding(horizontal = 8.dp, vertical = 3.dp)
                                )
                                val resText = if (qaReport.width > 0 && qaReport.height > 0) {
                                    "${qaReport.width}x${qaReport.height}"
                                } else {
                                    "未知分辨率"
                                }
                                Text(
                                    text = "时长 ${qaReport.durationMs}ms · $resText · ${formatQaFileSize(qaReport.fileSizeBytes)}",
                                    color = HuangguoColors.TextSecondary,
                                    fontSize = 11.sp
                                )
                            }
                            Text(
                                text = qaReport.summary,
                                color = HuangguoColors.TextPrimary,
                                fontSize = 12.sp
                            )
                            qaReport.issues.forEach { issue ->
                                Text(
                                    text = "• $issue",
                                    color = if (qaReport.passed) HuangguoColors.TextMuted else HuangguoColors.WarningInk,
                                    fontSize = 11.sp
                                )
                            }
                        }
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

            item(key = "wave8_advanced_export_and_queue_${currentEp.id}") {
                val oppositeAspect = remember(projectAspectRatio) {
                    resolveOppositeReframeAspect(projectAspectRatio)
                }
                val isPortraitTargetRecommended = oppositeAspect == VideoAspectRatio.PORTRAIT_9_16.ratio
                val isExportBusy = isMerging || isMergingLongFilm
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(HuangguoColors.SurfaceCard)
                        .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(16.dp))
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "高级导出与后台成片",
                            color = HuangguoColors.TextPrimary,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "当前画幅 $projectAspectRatio → 推荐 $oppositeAspect",
                            color = HuangguoColors.MangoGold,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }

                    // 16:9 <-> 9:16 智能重构图导出
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = "16:9 ↔ 9:16 智能重构图导出（免重绘跨画幅适配，自动虚化填充或居中裁剪）",
                            color = HuangguoColors.TextSecondary,
                            fontSize = 11.sp
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            listOf(
                                ReframeMode.CENTER_CROP to "居中裁剪",
                                ReframeMode.BLUR_PILLARBOX to "模糊背景",
                                ReframeMode.OFFSET_CROP to "偏移裁剪"
                            ).forEach { (mode, label) ->
                                ChipButton(
                                    label = label,
                                    selected = selectedReframeMode == mode,
                                    enabled = !isExportBusy
                                ) {
                                    selectedReframeMode = mode
                                }
                            }
                        }
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            ChipButton(
                                label = if (isPortraitTargetRecommended) {
                                    "推荐：转 9:16 竖屏成片"
                                } else {
                                    "导出 9:16 竖屏成片"
                                },
                                selected = isPortraitTargetRecommended,
                                enabled = !isExportBusy
                            ) {
                                onStatusMessage("正在启动 9:16 竖屏智能重构图导出...")
                                if (onReframeEpisodeVideoWithMode != null) {
                                    onReframeEpisodeVideoWithMode(VideoAspectRatio.PORTRAIT_9_16.ratio, selectedReframeMode)
                                } else {
                                    onReframeEpisodeVideo(VideoAspectRatio.PORTRAIT_9_16.ratio)
                                }
                            }
                            ChipButton(
                                label = if (!isPortraitTargetRecommended) {
                                    "推荐：转 16:9 横屏成片"
                                } else {
                                    "导出 16:9 横屏成片"
                                },
                                selected = !isPortraitTargetRecommended,
                                enabled = !isExportBusy
                            ) {
                                onStatusMessage("正在启动 16:9 横屏智能重构图导出...")
                                if (onReframeEpisodeVideoWithMode != null) {
                                    onReframeEpisodeVideoWithMode(VideoAspectRatio.LANDSCAPE_16_9.ratio, selectedReframeMode)
                                } else {
                                    onReframeEpisodeVideo(VideoAspectRatio.LANDSCAPE_16_9.ratio)
                                }
                            }
                        }
                    }

                    // FCPXML + 素材自包含 ZIP 包
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = "剪映 / 达芬奇 / FCPX 一键导入包（FCPXML + 相对路径 media/ 素材自包含 ZIP）",
                            color = HuangguoColors.TextSecondary,
                            fontSize = 11.sp
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            ChipButton(
                                label = "导出 FCPXML + 素材自包含 ZIP",
                                selected = false,
                                enabled = shots.isNotEmpty() && !isExportBusy
                            ) {
                                onStatusMessage("正在打包 FCPXML + 素材自包含 ZIP...")
                                onExportFcpXmlPackageZip()
                            }
                        }
                    }

                    // 后台队列与多集批量成片归档
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = "WorkManager 后台渲染队列（切后台或锁屏不中断）与多集批量归档",
                            color = HuangguoColors.TextSecondary,
                            fontSize = 11.sp
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            ChipButton(
                                label = "后台单集成片入队",
                                selected = false,
                                enabled = shots.isNotEmpty()
                            ) {
                                onStatusMessage("已提交当前集至后台 WorkManager 成片队列")
                                onEnqueueBackgroundAssemble()
                            }
                            ChipButton(
                                label = "后台长片合集入队",
                                selected = false,
                                enabled = episodes.isNotEmpty()
                            ) {
                                onStatusMessage("已提交长片合集至后台 WorkManager 合并队列")
                                onEnqueueBackgroundMergeLongFilm()
                            }
                            ChipButton(
                                label = "多集批量成片与归档导出 (${episodes.size}集)",
                                selected = showBatchArchiveDialog,
                                enabled = episodes.isNotEmpty() && !isExportBusy
                            ) {
                                showBatchArchiveDialog = true
                            }
                        }
                    }

                    val recentWave8File = lastWave8ExportFile?.takeIf { it.exists() && it.isFile }
                    if (recentWave8File != null) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(HuangguoColors.InsetSurface)
                                .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(10.dp))
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                text = "最近导出交付：${lastWave8ExportLabel.ifBlank { "Wave-8 导出文件" }} · ${recentWave8File.name}",
                                color = HuangguoColors.TextPrimary,
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                ChipButton(
                                    label = "系统分享",
                                    selected = true
                                ) {
                                    ExportDeliveryHelper.shareFile(
                                        context = context,
                                        file = recentWave8File,
                                        chooserTitle = "分享 ${recentWave8File.name}"
                                    ).onFailure { err ->
                                        onStatusMessage("系统分享失败：${err.message ?: "未知错误"}")
                                    }
                                }
                                ChipButton(
                                    label = "保存到下载",
                                    selected = false
                                ) {
                                    scope.launch {
                                        val savedResult = withContext(Dispatchers.IO) {
                                            ExportDeliveryHelper.saveFileToPublicDownloads(context, recentWave8File)
                                        }
                                        savedResult.fold(
                                            onSuccess = { onStatusMessage("已保存到系统下载目录：${recentWave8File.name}") },
                                            onFailure = { err -> onStatusMessage("保存到下载失败：${err.message ?: "未知错误"}") }
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            item(key = "wave3_pro_export_${currentEp.id}") {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.Start,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        ChipButton(
                            label = if (isExportingStoryboardPdf) "导出导演分镜 PDF 中..." else "导出导演分镜 PDF",
                            selected = false,
                            enabled = !isExportingStoryboardPdf
                        ) {
                            onExportStoryboardPdf(currentEp.id)
                        }
                    }

                    ProExportAndPublishPanel(
                        status = proExportStatus,
                        canExport = !isMerging,
                        initiallyExpanded = false,
                        onExportFcpxml = { onExportFcpXml(currentEp.id) },
                        onExportAssSubtitle = { onExportAssSubtitles(currentEp.id) },
                        onExportBilingualSubtitles = { onExportBilingualSubtitles(currentEp.id) },
                        onGeneratePublishPack = { onGeneratePublishPack(currentEp.id) },
                        selectedPlatform = selectedPublishPlatform,
                        onSelectPlatform = onSelectPublishPlatform,
                        onExportProjectFcpxml = onExportProjectFcpxml
                    )
                }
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
        val sortedEpisodes = remember(episodes) {
            episodes.sortedBy { it.episodeNumber }
        }
        val availableEpisodeIds = remember(sortedEpisodes) {
            sortedEpisodes.map { it.id }
        }
        var selectedBatchIdSet by remember(availableEpisodeIds) {
            mutableStateOf(availableEpisodeIds.toSet())
        }
        val orderedSelectedIds = sortedEpisodes
            .map { it.id }
            .filter { it in selectedBatchIdSet }
        val validation = remember(orderedSelectedIds, availableEpisodeIds) {
            validateBatchEpisodeSelection(
                selectedEpisodeIds = orderedSelectedIds,
                availableEpisodeIds = availableEpisodeIds
            )
        }
        val archivePreviewName = remember(projectTitle, validation.validEpisodeIds.size) {
            buildBatchArchiveFileName(
                projectTitle = projectTitle,
                episodeCount = validation.validEpisodeIds.size
            )
        }
        val exportedIdSet = remember(sortedEpisodes) {
            sortedEpisodes.filter { it.exportedVideoPath.isNotBlank() }.map { it.id }.toSet()
        }

        AlertDialog(
            onDismissRequest = { showBatchArchiveDialog = false },
            containerColor = HuangguoColors.SurfaceDark,
            title = {
                Text(
                    text = "多集批量成片与归档导出",
                    color = HuangguoColors.TextPrimary,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = "勾选需要批量成片并打包归档的剧集，完成后将导出归档 ZIP：",
                        color = HuangguoColors.TextSecondary,
                        fontSize = 12.sp
                    )
                    Text(
                        text = "归档文件名预览：$archivePreviewName",
                        color = HuangguoColors.MangoGold,
                        fontSize = 11.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        ChipButton(
                            label = "全选 (${sortedEpisodes.size})",
                            selected = sortedEpisodes.isNotEmpty() && selectedBatchIdSet.size == sortedEpisodes.size
                        ) {
                            selectedBatchIdSet = availableEpisodeIds.toSet()
                        }
                        if (exportedIdSet.isNotEmpty()) {
                            ChipButton(
                                label = "仅选已成片 (${exportedIdSet.size})",
                                selected = selectedBatchIdSet == exportedIdSet
                            ) {
                                selectedBatchIdSet = exportedIdSet
                            }
                        }
                        ChipButton(
                            label = "清空",
                            selected = selectedBatchIdSet.isEmpty()
                        ) {
                            selectedBatchIdSet = emptySet()
                        }
                    }
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 260.dp)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        sortedEpisodes.forEach { ep ->
                            val isChecked = ep.id in selectedBatchIdSet
                            val isExported = ep.exportedVideoPath.isNotBlank()
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(
                                        if (isChecked) HuangguoColors.SurfaceElevated else HuangguoColors.InsetSurface
                                    )
                                    .clickable {
                                        selectedBatchIdSet = if (isChecked) {
                                            selectedBatchIdSet - ep.id
                                        } else {
                                            selectedBatchIdSet + ep.id
                                        }
                                    }
                                    .padding(horizontal = 8.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Checkbox(
                                    checked = isChecked,
                                    onCheckedChange = { checked ->
                                        selectedBatchIdSet = if (checked) {
                                            selectedBatchIdSet + ep.id
                                        } else {
                                            selectedBatchIdSet - ep.id
                                        }
                                    },
                                    colors = CheckboxDefaults.colors(
                                        checkedColor = HuangguoColors.MangoGold,
                                        uncheckedColor = HuangguoColors.TextMuted,
                                        checkmarkColor = Color.Black
                                    )
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "第${ep.episodeNumber}集 · ${ep.title.ifBlank { "未命名剧集" }}",
                                        color = HuangguoColors.TextPrimary,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = if (isExported) "已成片（可直接归档或重渲）" else "待成片（将自动合成后归档）",
                                        color = if (isExported) HuangguoColors.EmeraldDone else HuangguoColors.TextMuted,
                                        fontSize = 10.5.sp
                                    )
                                }
                            }
                        }
                    }
                    val errorMsg = validation.errorMessage
                    if (errorMsg != null) {
                        Text(
                            text = errorMsg,
                            color = HuangguoColors.WarningInk,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    } else {
                        Text(
                            text = "已选 ${validation.validEpisodeIds.size} 集，确认后开始批量成片与归档导出",
                            color = HuangguoColors.EmeraldDone,
                            fontSize = 11.sp
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = validation.isValid,
                    onClick = {
                        val ids = validation.validEpisodeIds
                        showBatchArchiveDialog = false
                        onStatusMessage("已启动 ${ids.size} 集批量成片与归档导出...")
                        onBatchAssembleAndArchiveEpisodes(ids)
                    }
                ) {
                    Text(
                        text = "开始批量导出 (${validation.validEpisodeIds.size})",
                        color = if (validation.isValid) HuangguoColors.MangoGold else HuangguoColors.TextMuted,
                        fontWeight = FontWeight.Bold
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { showBatchArchiveDialog = false }) {
                    Text("取消", color = HuangguoColors.TextSecondary)
                }
            }
        )
    }
}

internal const val MAX_BATCH_ARCHIVE_EPISODES: Int = 50

internal data class BatchEpisodeSelectionValidation(
    val isValid: Boolean,
    val validEpisodeIds: List<String>,
    val missingEpisodeIds: List<String> = emptyList(),
    val errorMessage: String? = null
)

/**
 * 解析智能重构图的目标画幅：
 * - 竖屏画幅（如 "9:16"、"3:4"、"PORTRAIT_9_16"）返回 "16:9"；
 * - 横屏或默认画幅（如 "16:9"、"21:9"、"LANDSCAPE_16_9"、空白）返回 "9:16"。
 */
internal fun resolveOppositeReframeAspect(currentAspect: String?): String {
    val normalized = currentAspect
        ?.trim()
        ?.replace(" ", "")
        .orEmpty()
        .lowercase(Locale.US)
    if (normalized.isEmpty()) return VideoAspectRatio.PORTRAIT_9_16.ratio
    if (normalized == "9:16" ||
        normalized.contains("9:16") ||
        normalized.contains("9x16") ||
        normalized.contains("portrait") ||
        normalized.contains("vertical") ||
        normalized.contains("竖")
    ) {
        return VideoAspectRatio.LANDSCAPE_16_9.ratio
    }
    if (normalized == "16:9" ||
        normalized.contains("16:9") ||
        normalized.contains("21:9") ||
        normalized.contains("landscape") ||
        normalized.contains("horizontal") ||
        normalized.contains("横")
    ) {
        return VideoAspectRatio.PORTRAIT_9_16.ratio
    }
    val ratioParts = normalized.split(":")
    if (ratioParts.size == 2) {
        val w = ratioParts[0].toDoubleOrNull()
        val h = ratioParts[1].toDoubleOrNull()
        if (w != null && h != null && w > 0.0 && h > 0.0) {
            return if (h > w) {
                VideoAspectRatio.LANDSCAPE_16_9.ratio
            } else {
                VideoAspectRatio.PORTRAIT_9_16.ratio
            }
        }
    }
    return VideoAspectRatio.PORTRAIT_9_16.ratio
}

/**
 * 构建多集批量成片与归档导出的安全 ZIP 文件名（UTC 时间戳，过滤路径非法字符）。
 */
internal fun buildBatchArchiveFileName(
    projectTitle: String?,
    episodeCount: Int,
    timestampMillis: Long = System.currentTimeMillis()
): String {
    val safeCount = episodeCount.coerceAtLeast(0)
    val sanitizedTitle = projectTitle
        ?.trim()
        ?.replace(Regex("""[\\/:*?"<>|\r\n\t\s]+"""), "_")
        ?.replace(Regex("""\.{2,}"""), "_")
        ?.replace(Regex("""_+"""), "_")
        ?.trim('_', '.')
        ?.take(40)
        ?.trim('_', '.')
        .orEmpty()
        .ifBlank { "huangguo_drama" }
    val safeTimestamp = timestampMillis.coerceAtLeast(0L)
    val formatter = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).apply {
        timeZone = TimeZone.getTimeZone("UTC")
    }
    val formattedTime = formatter.format(Date(safeTimestamp))
    return "${sanitizedTitle}_batch_${safeCount}ep_${formattedTime}.zip"
}

/**
 * 校验多集批量成片与归档导出的剧集勾选结果（去重、保序、过滤失效 ID、限制单批上限）。
 */
internal fun validateBatchEpisodeSelection(
    selectedEpisodeIds: List<String>,
    availableEpisodeIds: List<String>,
    maxBatchSize: Int = MAX_BATCH_ARCHIVE_EPISODES
): BatchEpisodeSelectionValidation {
    val availableSet = availableEpisodeIds
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .toSet()
    if (availableSet.isEmpty()) {
        return BatchEpisodeSelectionValidation(
            isValid = false,
            validEpisodeIds = emptyList(),
            missingEpisodeIds = selectedEpisodeIds.map { it.trim() }.filter { it.isNotEmpty() }.distinct(),
            errorMessage = "当前项目暂无可批量导出的剧集"
        )
    }
    val cleanedSelected = selectedEpisodeIds
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .distinct()
    if (cleanedSelected.isEmpty()) {
        return BatchEpisodeSelectionValidation(
            isValid = false,
            validEpisodeIds = emptyList(),
            missingEpisodeIds = emptyList(),
            errorMessage = "请至少选择 1 集进行批量成片与归档"
        )
    }
    val validIds = cleanedSelected.filter { it in availableSet }
    val missingIds = cleanedSelected.filter { it !in availableSet }
    if (validIds.isEmpty()) {
        return BatchEpisodeSelectionValidation(
            isValid = false,
            validEpisodeIds = emptyList(),
            missingEpisodeIds = missingIds,
            errorMessage = "所选剧集均不存在或已失效，请重新勾选"
        )
    }
    if (maxBatchSize > 0 && validIds.size > maxBatchSize) {
        return BatchEpisodeSelectionValidation(
            isValid = false,
            validEpisodeIds = validIds,
            missingEpisodeIds = missingIds,
            errorMessage = "单次批量归档最多支持 $maxBatchSize 集（当前已选 ${validIds.size} 集）"
        )
    }
    return BatchEpisodeSelectionValidation(
        isValid = true,
        validEpisodeIds = validIds,
        missingEpisodeIds = missingIds,
        errorMessage = null
    )
}

private fun BgmMoodPreset.uiLabel(): String = when (this) {
    BgmMoodPreset.TENSE_SUSPENSE -> "悬疑紧张"
    BgmMoodPreset.EPIC_REVENGE -> "战神燃向"
    BgmMoodPreset.SWEET_ROMANCE -> "甜宠钢琴"
    BgmMoodPreset.CYBER_PULSE -> "赛博脉冲"
}

private fun shareFileWithSystem(
    context: Context,
    file: File?,
    mimeType: String,
    chooserTitle: String,
    missingFileMessage: String,
    onStatusMessage: (String) -> Unit
) {
    if (file == null || !file.exists() || file.length() <= 0L) {
        onStatusMessage(missingFileMessage)
        return
    }
    runCatching {
        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            file
        )
        val sendIntent = Intent(Intent.ACTION_SEND).apply {
            type = mimeType
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val chooser = Intent.createChooser(sendIntent, chooserTitle).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(chooser)
    }.onFailure { err ->
        onStatusMessage("系统分享失败或暂无可用分享目标：${err.message ?: "未知错误"}")
    }
}

private fun formatQaFileSize(bytes: Long): String = when {
    bytes >= 1024L * 1024L -> String.format(Locale.US, "%.2f MB", bytes / (1024.0 * 1024.0))
    bytes >= 1024L -> String.format(Locale.US, "%.1f KB", bytes / 1024.0)
    else -> "$bytes B"
}

private fun resolveShotEffectiveDurationMs(shot: StoryboardShot): Long =
    effectiveShotDurationMs(shot)

private fun resolveShotStartPositionMs(shots: List<StoryboardShot>, targetShotId: String): Long {
    var cumulativeMs = 0L
    for (shot in shots) {
        if (shot.id == targetShotId) return cumulativeMs
        cumulativeMs += resolveShotEffectiveDurationMs(shot)
    }
    return 0L
}

private fun resolveShotIdAtPositionMs(
    shots: List<StoryboardShot>,
    positionMs: Long,
    fallbackShotId: String? = null
): String {
    if (shots.isEmpty()) return fallbackShotId.orEmpty()
    val clampedPosMs = positionMs.coerceAtLeast(0L)
    var cumulativeMs = 0L
    for (shot in shots) {
        val nextCumulativeMs = cumulativeMs + resolveShotEffectiveDurationMs(shot)
        if (clampedPosMs < nextCumulativeMs) {
            return shot.id
        }
        cumulativeMs = nextCumulativeMs
    }
    return fallbackShotId?.takeIf { id -> shots.any { it.id == id } } ?: shots.last().id
}
