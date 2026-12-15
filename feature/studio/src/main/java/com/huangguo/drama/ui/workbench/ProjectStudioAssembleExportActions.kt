package com.huangguo.drama.ui.workbench

import android.os.Build
import androidx.compose.ui.text.AnnotatedString
import com.huangguo.drama.data.ProjectBackupSummary
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.domain.model.SubtitleStylePreset
import com.huangguo.drama.data.EpisodeAssemblyOptions
import com.huangguo.drama.media.EpisodeQaReport
import com.huangguo.drama.media.ExportQualityPreset
import com.huangguo.drama.media.FilmColorGrade
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.io.File

internal fun assembleWiringOnExportLongFilmToGallery(
    onExportLongFilmToGallery: (suspend (videoPath: String, displayTitle: String) -> Result<String>)?,
    scope: CoroutineScope,
    session: ProjectStudioSessionState,
): (videoPath: String, displayTitle: String) -> Unit = { videoPath, displayTitle ->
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
        }

internal fun assembleWiringOnExportStoryboardMarkdown(
    project: DramaProject,
    onExportStoryboardMarkdown: (suspend (projectId: String, episodeId: String?) -> Result<File>)?,
    scope: CoroutineScope,
    session: ProjectStudioSessionState,
): (episodeId: String) -> Unit = { epId ->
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
        }

internal fun assembleWiringOnMergeChaptersToLongFilm(
    project: DramaProject,
    onMergeChaptersToLongFilm: (suspend (projectId: String, episodeIds: List<String>) -> Result<Pair<File, File>>)?,
    onRenderingActiveChanged: ((Boolean) -> Unit)?,
    scope: CoroutineScope,
    session: ProjectStudioSessionState,
): (List<String>) -> Unit = { episodeIds ->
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
        }

internal fun assembleWiringOnBuildLongFilmChapters(
    project: DramaProject,
    onBuildLongFilmChapters: (suspend (projectId: String, episodeIds: List<String>) -> Result<String>)?,
    scope: CoroutineScope,
    session: ProjectStudioSessionState,
    clipboardManager: androidx.compose.ui.platform.ClipboardManager,
): (List<String>) -> Unit = { episodeIds ->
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
        }

internal fun assembleWiringOnCleanupProjectCache(
    project: DramaProject,
    onCleanupProjectCache: (suspend (projectId: String) -> Result<Long>)?,
    scope: CoroutineScope,
    session: ProjectStudioSessionState,
): () -> Unit = {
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
        }

internal fun assembleWiringOnCancelExport(
    session: ProjectStudioSessionState,
): () -> Unit = {
            session.exportJobTracker.cancelActive()
            session.statusBanner = "正在取消导出任务..."
        }

internal fun assembleWiringOnAssemble(
    onAssembleEpisode: suspend (episodeId: String, burnSubtitles: Boolean, bgmFile: File?, onProgress: (Int) -> Unit) -> Result<String>,
    onAssembleEpisodeWithBgmVolume: (suspend (episodeId: String, burnSubtitles: Boolean, bgmFile: File?, bgmVolume: Float, onProgress: (Int) -> Unit) -> Result<String>)?,
    onAssembleEpisodeWithOptions: (suspend (episodeId: String, burnSubtitles: Boolean, bgmFile: File?, bgmVolume: Float, includeCliffhangerEndCard: Boolean, filmColorGrade: FilmColorGrade) -> Result<String>)?,
    onAssembleEpisodeFull: (suspend (episodeId: String, burnSubtitles: Boolean, bgmFile: File?, bgmVolume: Float, includeCliffhangerEndCard: Boolean, includeChapterTitleCard: Boolean, filmColorGrade: FilmColorGrade, onProgress: (Int) -> Unit) -> Result<String>)?,
    onAssembleEpisodePro: (suspend (episodeId: String, burnSubtitles: Boolean, bgmFile: File?, bgmVolume: Float, includeCliffhangerEndCard: Boolean, includeChapterTitleCard: Boolean, filmColorGrade: FilmColorGrade, watermarkText: String, qualityPreset: ExportQualityPreset, onProgress: (Int) -> Unit) -> Result<String>)?,
    onRenderingActiveChanged: ((Boolean) -> Unit)?,
    onAssembleEpisodeWithCache: (suspend (episodeId: String, burnSubtitles: Boolean, bgmFile: File?, bgmVolume: Float, includeCliffhangerEndCard: Boolean, includeChapterTitleCard: Boolean, filmColorGrade: FilmColorGrade, watermarkText: String, qualityPreset: ExportQualityPreset, reuseCachedIfUnchanged: Boolean, onProgress: (Int) -> Unit) -> Result<String>)?,
    scope: CoroutineScope,
    session: ProjectStudioSessionState,
    onRenderEpisode: (suspend (String, Boolean, EpisodeAssemblyOptions, File?, (Int) -> Unit) -> Result<String>)?,
): ( episodeId: String, burnSubtitles: Boolean, bgmFile: File?, options: EpisodeAssemblyOptions ) -> Unit = { epId, burnSubtitles, bgmFile, options ->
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
        }

internal fun assembleWiringOnExportSrt(
    onExportEpisodeSrt: suspend (String) -> Result<File>,
    scope: CoroutineScope,
    session: ProjectStudioSessionState,
    episodeState: ProjectStudioEpisodeState,
    selectedEpisodeId: String,
): (episodeId: String) -> Unit = { epId ->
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
        }

internal fun assembleWiringOnExportJianying(
    onExportJianyingDraft: suspend (String) -> Result<String>,
    scope: CoroutineScope,
    session: ProjectStudioSessionState,
): (episodeId: String) -> Unit = { epId ->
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
        }

internal fun assembleWiringOnPublish(
    onPublishToTheater: suspend (episodeId: String) -> Result<Unit>,
    scope: CoroutineScope,
    session: ProjectStudioSessionState,
): (episodeId: String) -> Unit = { epId ->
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
        }

internal fun assembleWiringOnGenerateCoverPoster(
    project: DramaProject,
    onGenerateCoverPoster: suspend (episodeId: String) -> Result<File>,
    scope: CoroutineScope,
    session: ProjectStudioSessionState,
    episodeState: ProjectStudioEpisodeState,
    selectedEpisodeId: String,
): (episodeId: String) -> Unit = { epId ->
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
        }

internal fun assembleWiringOnUpdateSubtitleStyle(
    onUpdateEpisodeSubtitleStyle: suspend (episodeId: String, subtitleStyleId: String) -> Unit,
    scope: CoroutineScope,
    session: ProjectStudioSessionState,
): (episodeId: String, subtitleStyleId: String) -> Unit = { epId, styleId ->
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
        }

internal fun assembleWiringOnExportJianyingZip(
    onExportJianyingZip: suspend (episodeId: String, bgmFile: File?) -> Result<File>,
    scope: CoroutineScope,
    session: ProjectStudioSessionState,
    episodeState: ProjectStudioEpisodeState,
    selectedEpisodeId: String,
): (episodeId: String, bgmFile: File?) -> Unit = { epId, bgmFile ->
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
        }

internal fun assembleWiringOnUpdateShotTimeline(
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

internal fun assembleWiringOnReorderShots(
    allShots: List<StoryboardShot>,
    onReorderShot: suspend (episodeId: String, shotId: String, moveUp: Boolean) -> Boolean,
    scope: CoroutineScope,
    session: ProjectStudioSessionState,
): (episodeId: String, fromIndex: Int, toIndex: Int) -> Unit = { epId, fromIndex, toIndex ->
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
        }

internal fun assembleWiringOnExportPortableZip(
    project: DramaProject,
    onExportPortableZip: (suspend (projectId: String) -> Result<File>)?,
    scope: CoroutineScope,
    session: ProjectStudioSessionState,
): () -> Unit = {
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
        }

internal fun assembleWiringOnExportProjectBackup(
    project: DramaProject,
    onExportProjectBackup: (suspend (projectId: String) -> Result<ProjectBackupSummary>)?,
    scope: CoroutineScope,
    session: ProjectStudioSessionState,
): () -> Unit = {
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
        }

internal fun assembleWiringOnInspectQa(
    onInspectExportedEpisode: suspend (episodeId: String) -> Result<EpisodeQaReport>,
    scope: CoroutineScope,
    session: ProjectStudioSessionState,
): (episodeId: String) -> Unit = { epId ->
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
        }
