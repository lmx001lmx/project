package com.huangguo.drama.ui.workbench

import androidx.compose.ui.text.AnnotatedString
import com.huangguo.drama.data.AudioVideoSyncIssue
import com.huangguo.drama.domain.model.DramaProject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import java.io.File

internal fun assembleWiringOnInspectAudioVideoSync(
    onInspectAudioVideoSync: (suspend (episodeId: String) -> List<AudioVideoSyncIssue>)?,
    scope: CoroutineScope,
    session: ProjectStudioSessionState,
): (episodeId: String) -> Unit = { epId ->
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
        }

internal fun assembleWiringOnCalibrateShotDurations(
    onCalibrateShotDurations: (suspend (episodeId: String) -> Result<Int>)?,
    scope: CoroutineScope,
    session: ProjectStudioSessionState,
): (episodeId: String) -> Unit = { epId ->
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
        }

internal fun assembleWiringOnExportAudiobook(
    onExportAudiobook: (suspend (episodeId: String) -> Result<Pair<File, File>>)?,
    scope: CoroutineScope,
    session: ProjectStudioSessionState,
): (episodeId: String) -> Unit = { epId ->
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
        }

internal fun assembleWiringOnExportWebVtt(
    onExportWebVtt: (suspend (episodeId: String) -> Result<File>)?,
    scope: CoroutineScope,
    session: ProjectStudioSessionState,
): (episodeId: String) -> Unit = { epId ->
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
        }

internal fun assembleWiringOnImportEditedSrt(
    onImportEditedSrt: (suspend (episodeId: String, srtContent: String) -> Result<Int>)?,
    scope: CoroutineScope,
    session: ProjectStudioSessionState,
): (episodeId: String, srtContent: String) -> Unit = { epId, srtContent ->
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
        }

internal fun assembleWiringOnExportStoryboardHtml(
    onExportStoryboardHtml: (suspend (episodeId: String) -> Result<File>)?,
    scope: CoroutineScope,
    session: ProjectStudioSessionState,
): (episodeId: String) -> Unit = { epId ->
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
        }

internal fun assembleWiringOnExportMultiChapterJianying(
    project: DramaProject,
    onExportMultiChapterJianying: (suspend (projectId: String, episodeIds: List<String>) -> Result<File>)?,
    scope: CoroutineScope,
    session: ProjectStudioSessionState,
): (episodeIds: List<String>) -> Unit = { episodeIds ->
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
        }

internal fun assembleWiringOnGenerateCustomLongFilmCover(
    project: DramaProject,
    onGenerateCustomLongFilmCover: (suspend (projectId: String, customTitle: String, customSubtitle: String, badgeText: String) -> Result<File>)?,
    scope: CoroutineScope,
    session: ProjectStudioSessionState,
): (customTitle: String, customSubtitle: String, badgeText: String) -> Unit = { customTitle, customSubtitle, badgeText ->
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
        }

internal fun assembleWiringOnBuildPublishMetadataKit(
    project: DramaProject,
    onBuildPublishMetadataKit: (suspend (projectId: String, episodeIds: List<String>) -> Result<String>)?,
    scope: CoroutineScope,
    session: ProjectStudioSessionState,
    clipboardManager: androidx.compose.ui.platform.ClipboardManager,
): (episodeIds: List<String>) -> Unit = { episodeIds ->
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
        }
