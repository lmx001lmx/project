package com.huangguo.drama.ui.workbench

import com.huangguo.drama.data.ReviewIssueTag
import com.huangguo.drama.data.FilmPlayback
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.media.CoverAspectPreset
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import java.io.File

internal fun assembleWiringOnAddQuickReviewNote(
    project: DramaProject,
    wave2Actions: ProjectStudioWave2Actions,
    scope: CoroutineScope,
    session: ProjectStudioSessionState,
    episodeState: ProjectStudioEpisodeState,
    selectedEpisodeId: String,
): ((shotId: String, tag: ReviewIssueTag, comment: String) -> Unit)? = wave2Actions.onAddShotReviewNote?.let { addReviewNote ->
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
        }

internal fun assembleWiringOnAddQuickReviewNoteWithTimestamp(
    project: DramaProject,
    wave2Actions: ProjectStudioWave2Actions,
    scope: CoroutineScope,
    session: ProjectStudioSessionState,
    episodeState: ProjectStudioEpisodeState,
    selectedEpisodeId: String,
): ((shotId: String, tag: ReviewIssueTag, comment: String, timestampMs: Long) -> Unit)? = wave2Actions.onAddShotReviewNoteWithTimestamp?.let { addReviewNoteWithTs ->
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
        }

internal fun assembleWiringCaptureFilmFrame(
    wave2Actions: ProjectStudioWave2Actions,
    scope: CoroutineScope,
    session: ProjectStudioSessionState,
): ((FilmPlayback, String, Long) -> Unit)? = wave2Actions.captureFilmFrame?.let { extractFrame ->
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
        }

internal fun assembleWiringOnExportFcpXml(
    wave3Actions: ProjectStudioWave3Actions,
    scope: CoroutineScope,
    session: ProjectStudioSessionState,
): (episodeId: String) -> Unit = { epId ->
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
        }

internal fun assembleWiringOnExportProjectFcpxml(
    project: DramaProject,
    wave3Actions: ProjectStudioWave3Actions,
    scope: CoroutineScope,
    session: ProjectStudioSessionState,
): (() -> Unit)? = wave3Actions.onExportProjectFcpXml?.let { exporter ->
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
        }

internal fun assembleWiringOnExportAssSubtitles(
    wave3Actions: ProjectStudioWave3Actions,
    scope: CoroutineScope,
    session: ProjectStudioSessionState,
): (episodeId: String) -> Unit = { epId ->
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
        }

internal fun assembleWiringOnGeneratePublishPack(
    project: DramaProject,
    wave3Actions: ProjectStudioWave3Actions,
    scope: CoroutineScope,
    session: ProjectStudioSessionState,
): (episodeId: String) -> Unit = { epId ->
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
        }

internal fun assembleWiringOnExportStoryboardPdf(
    wave3Actions: ProjectStudioWave3Actions,
    scope: CoroutineScope,
    session: ProjectStudioSessionState,
): (episodeId: String) -> Unit = { epId ->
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
        }

internal fun assembleWiringOnUpdateEpisodeDefaultTransition(
    scope: CoroutineScope,
    session: ProjectStudioSessionState,
    onUpdateEpisodeDefaultTransition: (suspend (episodeId: String, transitionType: String) -> Unit)?,
): ((episodeId: String, transitionType: String) -> Unit)? = onUpdateEpisodeDefaultTransition?.let { updater ->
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
        }

internal fun assembleWiringOnGenerateCoverPosterWithAspect(
    scope: CoroutineScope,
    session: ProjectStudioSessionState,
    episodeState: ProjectStudioEpisodeState,
    onGenerateCoverPosterWithAspect: (suspend (episodeId: String, preset: CoverAspectPreset) -> Result<File>)?,
): ((episodeId: String, preset: CoverAspectPreset) -> Unit)? = onGenerateCoverPosterWithAspect?.let { generator ->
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
        }
