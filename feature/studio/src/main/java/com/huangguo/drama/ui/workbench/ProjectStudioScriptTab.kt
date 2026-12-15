package com.huangguo.drama.ui.workbench

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.huangguo.drama.data.ChapterCutRequired
import com.huangguo.drama.data.ChapterMusicRequired
import com.huangguo.drama.data.ProjectGlossaryConfig
import com.huangguo.drama.data.local.EpisodeShotProgressRow
import com.huangguo.drama.data.remote.PreflightCheckItem
import com.huangguo.drama.data.remote.ScriptGenerationOutput
import com.huangguo.drama.domain.NovelFidelityReport
import com.huangguo.drama.domain.ProductionCostEstimate
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.runCatchingCancellable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import java.io.File
import java.util.Locale

@Composable
internal fun ProjectStudioScriptTabHost(
    project: DramaProject,
    episodes: List<Episode>,
    onGenerateScript: suspend (premise: String, epCount: Int, shotsPerEp: Int) -> ScriptGenerationOutput,
    onSpeakDialogue: (String) -> Unit,
    onGenerateNextEpisode: suspend (projectId: String) -> Result<Episode> = { Result.failure(UnsupportedOperationException("未配置连续剧续写")) },
    onApplyLiveActionPreset: suspend (projectId: String) -> Unit = {},
    onImportNovelSplitEpisodes: suspend (projectId: String, novelText: String, episodeCount: Int) -> Result<List<Episode>> = { _, _, _ -> Result.failure(UnsupportedOperationException("未配置小说拆集")) },
    onImportNovelFile: (suspend (projectId: String, file: File) -> Result<String>)? = null,
    onUpdateProjectSettings: ((projectId: String, aspectRatio: String, narratorVoiceId: String, storyBibleNotes: String) -> Unit)? = null,
    onAdaptChapterFaithfully: (suspend (episodeId: String, targetShotCount: Int) -> Result<List<StoryboardShot>>)? = null,
    onBatchAdaptChaptersFaithfully: (suspend (projectId: String, episodeIds: List<String>, targetShotCount: Int) -> Result<Int>)? = null,
    onUpdateEpisodeNovelSource: (suspend (episodeId: String, title: String, sourceNovelText: String) -> Episode?)? = null,
    onEnqueueAutoProduceProject: (suspend (projectId: String, episodeIds: List<String>) -> Unit)? = null,
    onPreviewNarratorVoice: ((sampleText: String, voiceId: String) -> Unit)? = null,
    bookRemainingCost: ProductionCostEstimate?,
    projectActualCostCny: Double?,
    longFormReadinessItems: List<PreflightCheckItem>,
    onSplitEpisodeInHalf: (suspend (episodeId: String) -> Result<Pair<Episode, Episode>>)? = null,
    onMergeEpisodeWithNext: (suspend (episodeId: String) -> Result<Episode>)? = null,
    onEnqueueAutoProduceProjectWithBudget: (suspend (projectId: String, episodeIds: List<String>, maxBudgetCny: Double) -> Unit)? = null,
    onAnalyzeNovelFidelity: (suspend (episodeId: String) -> Result<NovelFidelityReport>)? = null,
    onUpdateEpisodeStoryMemory: (suspend (episodeId: String, summary: String) -> Result<Episode>)? = null,
    onBatchDeleteEpisodes: (suspend (projectId: String, episodeIds: List<String>) -> Result<Int>)? = null,
    projectGlossary: ProjectGlossaryConfig?,
    onSaveProjectGlossary: (suspend (projectId: String, config: ProjectGlossaryConfig) -> Unit)? = null,
    episodeProgressById: Map<String, EpisodeShotProgressRow>,
    onImportAudioFirstChapter: suspend (title: String, audioFile: File?, subtitleText: String?, subtitleFormat: String?) -> Result<Episode> = { _, _, _, _ -> Result.failure(UnsupportedOperationException("未配置有声书自动切镜")) },
    wave2Actions: ProjectStudioWave2Actions,
    wave3Actions: ProjectStudioWave3Actions = ProjectStudioWave3Actions(),
    scope: CoroutineScope,
    session: ProjectStudioSessionState,
    selectedEpisodeId: String,
    selectEpisode: (String) -> Unit,
    onSelectTab: (Int) -> Unit,
    onEnqueueBackgroundBatchAdapt: (suspend (episodeIds: List<String>, targetShotCount: Int) -> Unit)? = null,
    onAutoBindMissingCharacters: (() -> Unit)? = null,
    onRepairMissingDialogues: (() -> Unit)? = null,
    onImportStoryboardMarkdown: ((String) -> Unit)? = null,
    onMoveEpisode: ((fromIndex: Int, toIndex: Int) -> Unit)? = null
) {
    var cutRequest by remember(project.id, selectedEpisodeId) { mutableStateOf<ChapterCutRequired?>(null) }
    var musicRequest by remember(project.id, selectedEpisodeId) { mutableStateOf<ChapterMusicRequired?>(null) }
    musicRequest?.let { request ->
        ChapterMusicMergeDialog(
            request = request,
            onDismiss = { musicRequest = null },
            onMerge = { useNext ->
                musicRequest = null
                scope.launch {
                    session.isMergingEpisodeWithNext = true
                    try {
                        session.statusBanner = request.confirm(useNext).fold({ merged ->
                            selectEpisode(merged.id)
                            "已合章为「${merged.title}」"
                        }, { "合章失败：${it.message}" })
                    } finally {
                        session.isMergingEpisodeWithNext = false
                    }
                }
            }
        )
    }
    var batchDetails by remember(project.id) { mutableStateOf<String?>(null) }
    batchDetails?.let { details ->
        BatchSplitDetailsDialog(
            details = details,
            onDismiss = { batchDetails = null }
        )
    }
    cutRequest?.let { request ->
        ChapterCutRequiredDialog(
            request = request,
            onDismiss = { cutRequest = null },
            onConfirm = { cut ->
                cutRequest = null
                scope.launch {
                    session.isSplittingEpisode = true
                    try {
                        session.statusBanner = request.confirm(cut).fold({ (first, second) ->
                            selectEpisode(first.id)
                            "已拆章：「${first.title}」与「${second.title}」"
                        }, { "拆章失败：${it.message}" })
                    } finally {
                        session.isSplittingEpisode = false
                    }
                }
            }
        )
    }
    ScriptAndAiSplitTab(
        project = project,
        episodes = episodes,
        selectedEpisodeId = selectedEpisodeId,
        isGenerating = session.isGeneratingScript,
        isImportingNovel = session.isImportingNovel,
        isImportingNovelFile = session.isImportingNovelFile,
        isAdaptingFaithfully = session.isAdaptingFaithfully,
        isBatchAdaptingFaithfully = session.isBatchAdaptingFaithfully,
        isContinuingNext = session.isContinuingNextEpisode,
        onAdaptChapterFaithfully = { epId, targetShots ->
            val adapter = onAdaptChapterFaithfully
            if (adapter == null) {
                session.statusBanner = "当前环境暂未接入原著忠实拆解服务"
            } else if (!session.isAdaptingFaithfully && !session.isBatchAdaptingFaithfully && !session.isGeneratingScript && !session.isImportingNovel && !session.isImportingNovelFile) {
                scope.launch {
                    session.isAdaptingFaithfully = true
                    session.statusBanner = "正在按原著忠实拆解本章分镜（目标 ${targetShots} 镜）..."
                    try {
                        val res = adapter(epId, targetShots)
                        session.statusBanner = res.fold(
                            onSuccess = { generatedShots ->
                                selectEpisode(epId)
                                "已按原著忠实拆解生成 ${generatedShots.size} 个分镜！"
                            },
                            onFailure = { err -> "原著忠实拆解失败：${err.message ?: "未知错误"}" }
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        session.statusBanner = "原著忠实拆解失败：${e.message ?: "未知错误"}"
                    } finally {
                        session.isAdaptingFaithfully = false
                    }
                }
            }
        },
        onBatchAdaptChaptersFaithfully = { targetShots ->
            val batchAdapter = onBatchAdaptChaptersFaithfully
            if (batchAdapter == null) {
                session.statusBanner = "当前环境暂未接入批量原著忠实拆解服务"
            } else if (!session.isBatchAdaptingFaithfully && !session.isAdaptingFaithfully && !session.isGeneratingScript && !session.isImportingNovel && !session.isImportingNovelFile) {
                scope.launch {
                    session.isBatchAdaptingFaithfully = true
                    session.statusBanner = "正在批量忠实拆解未拆章节（每章目标 ${targetShots} 镜）..."
                    try {
                        val res = batchAdapter(project.id, emptyList(), targetShots)
                        session.statusBanner = res.fold(
                            onSuccess = { adaptedCount ->
                                if (adaptedCount > 0) {
                                    "批量忠实拆解：成功 $adaptedCount 章，跳过 ${(episodes.size - adaptedCount).coerceAtLeast(0)} 章（已有分镜）"
                                } else {
                                    "所有章节均已拆解，无需重复处理"
                                }
                            },
                            onFailure = { err ->
                                batchDetails = err.message ?: "未知错误"
                                "批量忠实拆解未全部完成，续跑会跳过已有分镜的章节。"
                            }
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        session.statusBanner = "批量忠实拆解失败：${e.message ?: "未知错误"}"
                    } finally {
                        session.isBatchAdaptingFaithfully = false
                    }
                }
            }
        },
        onImportNovelFile = { file ->
            val importer = onImportNovelFile
            if (importer == null) {
                runCatching { file.delete() }
                session.statusBanner = "当前环境暂未接入整本小说文件导入服务"
            } else if (!session.isImportingNovelFile && !session.isImportingNovel && !session.isGeneratingScript) {
                scope.launch {
                    session.isImportingNovelFile = true
                    session.statusBanner = "正在解析并导入整本小说..."
                    try {
                        val res = importer(project.id, file)
                        session.statusBanner = res.fold(
                            onSuccess = { summary -> summary },
                            onFailure = { err -> "导入小说文件失败：${err.message ?: "格式不支持"}" }
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        session.statusBanner = "导入小说文件失败：${e.message ?: "未知错误"}"
                    } finally {
                        session.isImportingNovelFile = false
                    }
                }.invokeOnCompletion { runCatching { file.delete() } }
            } else {
                runCatching { file.delete() }
            }
        },
        onUpdateProjectSettings = { aspectRatio, narratorVoiceId, storyBibleNotes ->
            val updater = onUpdateProjectSettings
            if (updater != null) {
                updater(project.id, aspectRatio, narratorVoiceId, storyBibleNotes)
            }
        },
        onStatusMessage = { msg -> session.statusBanner = msg },
        onApplyLiveActionPreset = {
            scope.launch {
                try {
                    onApplyLiveActionPreset(project.id)
                    session.statusBanner = "已切换为真人影视级写实画风预设"
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    session.statusBanner = "切换画风失败：${e.message}"
                }
            }
        },
        onContinueNext = {
            if (!session.isContinuingNextEpisode && !session.isGeneratingScript) {
                scope.launch {
                    session.isContinuingNextEpisode = true
                    session.statusBanner = "正在基于前情记忆续写下一集..."
                    try {
                        val res = onGenerateNextEpisode(project.id)
                        session.statusBanner = res.fold(
                            onSuccess = { ep ->
                                selectEpisode(ep.id)
                                "已续写生成 ${ep.title}！"
                            },
                            onFailure = { "续写下一集失败：${it.message}" }
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        session.statusBanner = "续写下一集失败：${e.message}"
                    } finally {
                        session.isContinuingNextEpisode = false
                    }
                }
            }
        },
        onGenerate = { premise, epCount, shotsPerEp ->
            if (!session.isGeneratingScript) {
                scope.launch {
                    session.isGeneratingScript = true
                    try {
                        val out = onGenerateScript(premise, epCount, shotsPerEp)
                        session.statusBanner = out.note
                        out.episodes.firstOrNull()?.let { selectEpisode(it.id) }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        session.statusBanner = "剧本生成失败：${e.message}"
                    } finally {
                        session.isGeneratingScript = false
                    }
                }
            }
        },
        onImportNovelSplit = { novelText, count ->
            if (!session.isImportingNovel && !session.isGeneratingScript && !session.isContinuingNextEpisode) {
                scope.launch {
                    session.isImportingNovel = true
                    session.statusBanner = "正在拆解长小说为多集分镜..."
                    try {
                        val res = onImportNovelSplitEpisodes(project.id, novelText, count)
                        session.statusBanner = res.fold(
                            onSuccess = { eps ->
                                eps.firstOrNull()?.let { selectEpisode(it.id) }
                                "已从长小说拆出 ${eps.size} 集剧本与分镜！"
                            },
                            onFailure = { "长小说拆集失败：${it.message}" }
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        session.statusBanner = "长小说拆集失败：${e.message}"
                    } finally {
                        session.isImportingNovel = false
                    }
                }
            }
        },
        isUpdatingNovelSource = session.isUpdatingNovelSource,
        onUpdateEpisodeNovelSource = { epId, title, sourceText ->
            val updater = onUpdateEpisodeNovelSource
            if (updater == null) {
                session.statusBanner = "当前环境暂未接入原著正文编辑保存服务"
            } else if (!session.isUpdatingNovelSource) {
                scope.launch {
                    session.isUpdatingNovelSource = true
                    session.statusBanner = "正在保存本章原著正文..."
                    try {
                        val updated = updater(epId, title, sourceText)
                        session.statusBanner = if (updated != null) {
                            "已保存「${updated.title}」原著正文（${updated.sourceNovelText.length}字），请复核已有剧本和分镜后重新合片"
                        } else {
                            "保存原著正文失败：未找到对应章节"
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        session.statusBanner = "保存原著正文失败：${e.message ?: "未知错误"}"
                    } finally {
                        session.isUpdatingNovelSource = false
                    }
                }
            }
        },
        bookRemainingCost = bookRemainingCost,
        projectActualCostCny = projectActualCostCny,
        longFormReadinessItems = longFormReadinessItems,
        isSplittingEpisode = session.isSplittingEpisode,
        isMergingEpisodeWithNext = session.isMergingEpisodeWithNext,
        onSplitEpisodeInHalf = { epId ->
            val splitter = onSplitEpisodeInHalf
            if (splitter == null) {
                session.statusBanner = "当前环境暂未接入对半拆章服务"
            } else if (!session.isSplittingEpisode && !session.isMergingEpisodeWithNext) {
                scope.launch {
                    session.isSplittingEpisode = true
                    session.statusBanner = "正在将本章对半拆分为两章..."
                    try {
                        val res = splitter(epId)
                        session.statusBanner = res.fold(
                            onSuccess = { (firstEp, secondEp) ->
                                selectEpisode(firstEp.id)
                                "已对半拆章：「${firstEp.title}」与「${secondEp.title}」"
                            },
                            onFailure = { err ->
                                cutRequest = err as? ChapterCutRequired
                                "对半拆章失败：${err.message ?: "未知错误"}"
                            }
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        session.statusBanner = "对半拆章失败：${e.message ?: "未知错误"}"
                    } finally {
                        session.isSplittingEpisode = false
                    }
                }
            }
        },
        onMergeEpisodeWithNext = { epId ->
            val merger = onMergeEpisodeWithNext
            if (merger == null) {
                session.statusBanner = "当前环境暂未接入与下章合并服务"
            } else if (!session.isMergingEpisodeWithNext && !session.isSplittingEpisode) {
                scope.launch {
                    session.isMergingEpisodeWithNext = true
                    session.statusBanner = "正在将本章与下一章合并..."
                    try {
                        val res = merger(epId)
                        session.statusBanner = res.fold(
                            onSuccess = { mergedEp ->
                                selectEpisode(mergedEp.id)
                                "已与下章合并为「${mergedEp.title}」"
                            },
                            onFailure = { err ->
                                musicRequest = err as? ChapterMusicRequired
                                "与下章合并失败：${err.message ?: "未知错误"}"
                            }
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        session.statusBanner = "与下章合并失败：${e.message ?: "未知错误"}"
                    } finally {
                        session.isMergingEpisodeWithNext = false
                    }
                }
            }
        },
        onEnqueueAutoProduceProject = { maxBudgetCny ->
            val budgetEnqueuer = onEnqueueAutoProduceProjectWithBudget
            val legacyEnqueuer = onEnqueueAutoProduceProject
            val targetEpisodeIds = episodes.map { it.id }
            scope.enqueueStudioWork(session) {
                require(targetEpisodeIds.isNotEmpty()) { "当前没有可制作的章节" }
                if (budgetEnqueuer != null) {
                    budgetEnqueuer(project.id, targetEpisodeIds, maxBudgetCny)
                    val budgetHint = if (maxBudgetCny > 0.0) {
                        "（预算熔断上限 ¥${String.format(Locale.US, "%.2f", maxBudgetCny)}）"
                    } else {
                        "（预算不限）"
                    }
                    "已加入后台多章连制队列$budgetHint"
                } else if (legacyEnqueuer != null && maxBudgetCny == 0.0) {
                    legacyEnqueuer(project.id, targetEpisodeIds)
                    "已加入后台多章连制队列"
                } else {
                    "当前环境不支持此后台多章连制任务"
                }
            }
        },
        onPreviewNarratorVoice = { sampleText, voiceId ->
            val previewer = onPreviewNarratorVoice
            if (previewer != null) {
                previewer(sampleText, voiceId)
                session.statusBanner = "系统朗读预览，非云端配音；实际使用音色见提示"
            } else {
                onSpeakDialogue(sampleText)
                session.statusBanner = "正在使用系统朗读试听旁白..."
            }
        },
        isAnalyzingFidelity = session.isAnalyzingFidelity,
        fidelityReport = session.fidelityReportsByEpisode[selectedEpisodeId],
        fidelityReportsByEpisode = session.fidelityReportsByEpisode,
        onAnalyzeNovelFidelity = { epId ->
            val analyzer = onAnalyzeNovelFidelity
            if (analyzer == null) {
                session.statusBanner = "当前环境暂未接入原著忠实度核对服务"
            } else if (!session.isAnalyzingFidelity) {
                scope.launch {
                    session.isAnalyzingFidelity = true
                    session.statusBanner = "正在核对本章分镜与原著忠实度..."
                    try {
                        val res = analyzer(epId)
                        session.statusBanner = res.fold(
                            onSuccess = { report ->
                                session.fidelityReportsByEpisode = session.fidelityReportsByEpisode + (epId to report)
                                "原著忠实度核对完成：对白覆盖率 ${report.dialogueCoveragePercent}%"
                            },
                            onFailure = { err -> "原著忠实度核对失败：${err.message ?: "未知错误"}" }
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        session.statusBanner = "原著忠实度核对失败：${e.message ?: "未知错误"}"
                    } finally {
                        session.isAnalyzingFidelity = false
                    }
                }
            }
        },
        isUpdatingStoryMemory = session.isUpdatingStoryMemory,
        onUpdateEpisodeStoryMemory = { epId, summary ->
            val updater = onUpdateEpisodeStoryMemory
            if (updater == null) {
                session.statusBanner = "当前环境暂未接入跨章记忆保存服务"
            } else if (!session.isUpdatingStoryMemory) {
                scope.launch {
                    session.isUpdatingStoryMemory = true
                    session.statusBanner = "正在保存跨章连贯记忆..."
                    try {
                        val res = updater(epId, summary)
                        session.statusBanner = res.fold(
                            onSuccess = { ep -> "已更新「${ep.title}」跨章连贯记忆" },
                            onFailure = { err -> "保存跨章记忆失败：${err.message ?: "未知错误"}" }
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        session.statusBanner = "保存跨章记忆失败：${e.message ?: "未知错误"}"
                    } finally {
                        session.isUpdatingStoryMemory = false
                    }
                }
            }
        },
        isBatchDeletingEpisodes = session.isBatchDeletingEpisodes,
        onBatchDeleteEpisodes = { episodeIds ->
            val deleter = onBatchDeleteEpisodes
            if (deleter == null) {
                session.statusBanner = "当前环境暂未接入批量删除章节服务"
            } else if (episodeIds.isNotEmpty() && !session.isBatchDeletingEpisodes) {
                scope.launch {
                    session.isBatchDeletingEpisodes = true
                    session.statusBanner = "正在批量删除 ${episodeIds.size} 个章节..."
                    try {
                        val res = deleter(project.id, episodeIds)
                        session.statusBanner = res.fold(
                            onSuccess = { count -> "已批量删除 $count 个章节" },
                            onFailure = { err -> "批量删除章节失败：${err.message ?: "未知错误"}" }
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        session.statusBanner = "批量删除章节失败：${e.message ?: "未知错误"}"
                    } finally {
                        session.isBatchDeletingEpisodes = false
                    }
                }
            }
        },
        projectGlossary = projectGlossary,
        isSavingGlossary = session.isSavingGlossary,
        onSaveProjectGlossary = { config ->
            val saver = onSaveProjectGlossary
            if (saver == null) {
                session.statusBanner = "当前环境暂未接入读音词典保存服务"
            } else if (!session.isSavingGlossary) {
                scope.launch {
                    session.isSavingGlossary = true
                    session.statusBanner = "正在保存读音词典与全局负向词..."
                    try {
                        saver(project.id, config)
                        session.statusBanner = "已保存读音词典（${config.pronunciationMap.size} 条）与全局负向词配置"
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        session.statusBanner = "保存读音词典失败：${e.message ?: "未知错误"}"
                    } finally {
                        session.isSavingGlossary = false
                    }
                }
            }
        },
        episodeProgressById = episodeProgressById,
        isImportingAudioFirst = session.isImportingAudioFirst,
        onImportAudioFirstChapter = { title, audioFile, subtitleText, subtitleFormat ->
            if (session.isImportingAudioFirst) {
                Result.failure(IllegalStateException("正在执行有声书自动切镜，请稍候"))
            } else {
                session.isImportingAudioFirst = true
                session.statusBanner = "正在按有声书节奏自动切镜建章..."
                try {
                    val res = onImportAudioFirstChapter(title, audioFile, subtitleText, subtitleFormat)
                    res.onSuccess { ep ->
                        selectEpisode(ep.id)
                        session.statusBanner = "已通过有声书自动切镜新建章节：${ep.title}"
                    }.onFailure { err ->
                        session.statusBanner = "有声书自动切镜失败：${err.message ?: "未知错误"}"
                    }
                    res
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    session.statusBanner = "有声书自动切镜失败：${e.message ?: "未知错误"}"
                    Result.failure(e)
                } finally {
                    session.isImportingAudioFirst = false
                }
            }
        },
        styleControls = session.styleControls,
        isSavingStyleControls = session.isSavingStyleControls,
        onSaveStyleControls = { moodboardLocalPath, moodboardUrl, globalSeed ->
            val updater = wave2Actions.onUpdateStyleControls
            if (updater == null) {
                session.statusBanner = "当前环境暂未接入风格锚定保存服务"
            } else if (!session.isSavingStyleControls) {
                scope.launch {
                    session.isSavingStyleControls = true
                    try {
                        val updated = updater(project.id, moodboardLocalPath, moodboardUrl, globalSeed)
                        session.styleControls = updated
                        session.statusBanner = "已保存风格情绪板与全局种子锚定"
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        session.statusBanner = "保存风格锚定失败：${e.message ?: "未知错误"}"
                    } finally {
                        session.isSavingStyleControls = false
                    }
                }
            }
        },
        availableTemplates = wave3Actions.availableTemplates,
        isApplyingStyleTemplate = session.isApplyingStyleTemplate,
        isExportingStyleTemplate = session.isExportingStyleTemplate,
        onApplyStyleTemplate = { templateId, templateName ->
            val applier = wave3Actions.onApplyStyleTemplate
            if (applier == null) {
                session.statusBanner = "当前环境暂未接入项目风格模板套用服务"
            } else if (!session.isApplyingStyleTemplate) {
                scope.launch {
                    session.isApplyingStyleTemplate = true
                    session.statusBanner = "正在套用风格模板「$templateName」..."
                    try {
                        applier(project.id, templateId).fold(
                            onSuccess = { msg ->
                                wave2Actions.onLoadStyleControls?.let { loader ->
                                    session.styleControls = runCatchingCancellable { loader(project.id) }.getOrDefault(session.styleControls)
                                }
                                session.statusBanner = msg.ifBlank { "已套用风格模板「$templateName」" }
                            },
                            onFailure = { err ->
                                session.statusBanner = "套用风格模板失败：${err.message ?: "未知错误"}"
                            }
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        session.statusBanner = "套用风格模板失败：${e.message ?: "未知错误"}"
                    } finally {
                        session.isApplyingStyleTemplate = false
                    }
                }
            }
        },
        onExportCurrentTemplate = wave3Actions.onExportCurrentTemplate?.let { exporter ->
            { templateName ->
                if (!session.isExportingStyleTemplate) {
                    scope.launch {
                        session.isExportingStyleTemplate = true
                        session.statusBanner = "正在导出当前项目风格模板「$templateName」..."
                        try {
                            exporter(project.id, templateName).fold(
                                onSuccess = { file ->
                                    session.statusBanner = "项目风格模板已导出：${file.name}"
                                },
                                onFailure = { err ->
                                    session.statusBanner = "导出风格模板失败：${err.message ?: "未知错误"}"
                                }
                            )
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            session.statusBanner = "导出风格模板失败：${e.message ?: "未知错误"}"
                        } finally {
                            session.isExportingStyleTemplate = false
                        }
                    }
                }
            }
        },
        onJumpToStoryboard = { epId ->
            selectEpisode(epId)
            onSelectTab(2)
        },
        onEnqueueBackgroundBatchAdapt = onEnqueueBackgroundBatchAdapt?.let { enqueuer ->
            { episodeIds, targetShots ->
                scope.enqueueStudioWork(session) {
                    require(episodeIds.isNotEmpty()) { "请选择待拆解的章节" }
                    enqueuer(episodeIds, targetShots)
                    "已将所选 ${episodeIds.size} 章加入后台拆解队列（每章目标 ${targetShots} 镜）"
                }
            }
        },
        onAutoBindMissingCharacters = onAutoBindMissingCharacters,
        onRepairMissingDialogues = onRepairMissingDialogues,
        onImportStoryboardMarkdown = onImportStoryboardMarkdown,
        onMoveEpisode = onMoveEpisode
    )
}
