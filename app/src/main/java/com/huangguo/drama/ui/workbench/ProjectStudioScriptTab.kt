package com.huangguo.drama.ui.workbench

import com.huangguo.drama.runCatchingCancellable
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.TextButton
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.huangguo.drama.data.ProjectGlossaryConfig
import com.huangguo.drama.data.ChapterCutRequired
import com.huangguo.drama.data.ChapterMusicRequired
import com.huangguo.drama.data.ProjectStyleControls
import com.huangguo.drama.data.local.EpisodeShotProgressRow
import com.huangguo.drama.data.remote.PreflightCheckItem
import com.huangguo.drama.data.remote.ScriptGenerationOutput
import com.huangguo.drama.domain.NovelFidelityReport
import com.huangguo.drama.domain.ProductionCostEstimate
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.domain.model.VideoAspectRatio
import com.huangguo.drama.ui.components.HuangguoIcons
import com.huangguo.drama.ui.components.MangoGradientButton
import com.huangguo.drama.ui.theme.HuangguoColors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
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
        fun merge(useNext: Boolean) {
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
        AlertDialog(onDismissRequest = { musicRequest = null }, title = { Text("选择合章后保留的配乐") },
            text = { Column {
                TextButton(onClick = { merge(false) }) { Text("本章：${request.first}") }
                TextButton(onClick = { merge(true) }) { Text("下章：${request.second}") }
            } }, confirmButton = { TextButton(onClick = { musicRequest = null }) { Text("取消") } })
    }
    var batchDetails by remember(project.id) { mutableStateOf<String?>(null) }
    batchDetails?.let { details ->
        AlertDialog(onDismissRequest = { batchDetails = null }, title = { Text("批量拆解未全部完成") },
            text = { Text(details, Modifier.verticalScroll(rememberScrollState())) },
            confirmButton = { TextButton(onClick = { batchDetails = null }) { Text("知道了") } })
    }
    cutRequest?.let { request ->
        var count by remember(request) { mutableStateOf("") }
        val cut = count.toIntOrNull()?.takeIf { it in 0..request.shots.size }
        fun preview(index: Int): String = request.shots.getOrNull(index)?.let {
            "#${it.shotIndex} " + it.dialogue.ifBlank { it.narration }.ifBlank { it.visualPrompt }.take(60)
        } ?: "无"
        AlertDialog(onDismissRequest = { cutRequest = null }, title = { Text("确认分镜切点") }, text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(request.boundary)
                OutlinedTextField(value = count, onValueChange = { count = it }, singleLine = true,
                    label = { Text("上章保留的镜头数（0 至 ${request.shots.size}）") })
                if (cut != null) Text("上章末镜：${preview(cut - 1)}\n下章首镜：${preview(cut)}")
                Text("若单镜跨越正文切点，请取消并先拆分该镜头。")
            }
        }, confirmButton = {
            TextButton(enabled = cut != null, onClick = {
                if (cut != null) {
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
            }) { Text("确认拆章") }
        }, dismissButton = { TextButton(onClick = { cutRequest = null }) { Text("取消") } })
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ScriptAndAiSplitTab(
    project: DramaProject,
    episodes: List<Episode>,
    selectedEpisodeId: String = episodes.firstOrNull()?.id.orEmpty(),
    isGenerating: Boolean,
    isImportingNovel: Boolean,
    isImportingNovelFile: Boolean = false,
    isAdaptingFaithfully: Boolean = false,
    isBatchAdaptingFaithfully: Boolean = false,
    isContinuingNext: Boolean,
    onAdaptChapterFaithfully: (episodeId: String, targetShotCount: Int) -> Unit = { _, _ -> },
    onBatchAdaptChaptersFaithfully: (targetShotCount: Int) -> Unit = {},
    onImportNovelFile: (File) -> Unit = {},
    onUpdateProjectSettings: (aspectRatio: String, narratorVoiceId: String, storyBibleNotes: String) -> Unit = { _, _, _ -> },
    onStatusMessage: (String) -> Unit = {},
    onApplyLiveActionPreset: () -> Unit,
    onContinueNext: () -> Unit,
    onGenerate: (String, Int, Int) -> Unit,
    onImportNovelSplit: (novelText: String, episodeCount: Int) -> Unit,
    bookRemainingCost: ProductionCostEstimate? = null,
    projectActualCostCny: Double? = null,
    longFormReadinessItems: List<PreflightCheckItem> = emptyList(),
    isUpdatingNovelSource: Boolean = false,
    onUpdateEpisodeNovelSource: (episodeId: String, title: String, sourceNovelText: String) -> Unit = { _, _, _ -> },
    isSplittingEpisode: Boolean = false,
    isMergingEpisodeWithNext: Boolean = false,
    onSplitEpisodeInHalf: (episodeId: String) -> Unit = {},
    onMergeEpisodeWithNext: (episodeId: String) -> Unit = {},
    onEnqueueAutoProduceProject: (maxBudgetCny: Double) -> Unit = {},
    onPreviewNarratorVoice: (sampleText: String, voiceId: String) -> Unit = { _, _ -> },
    isAnalyzingFidelity: Boolean = false,
    fidelityReport: NovelFidelityReport? = null,
    fidelityReportsByEpisode: Map<String, NovelFidelityReport> = emptyMap(),
    onAnalyzeNovelFidelity: (episodeId: String) -> Unit = {},
    isUpdatingStoryMemory: Boolean = false,
    onUpdateEpisodeStoryMemory: (episodeId: String, summary: String) -> Unit = { _, _ -> },
    isBatchDeletingEpisodes: Boolean = false,
    onBatchDeleteEpisodes: (episodeIds: List<String>) -> Unit = {},
    projectGlossary: ProjectGlossaryConfig? = null,
    isSavingGlossary: Boolean = false,
    onSaveProjectGlossary: (ProjectGlossaryConfig) -> Unit = {},
    episodeProgressById: Map<String, EpisodeShotProgressRow> = emptyMap(),
    isImportingAudioFirst: Boolean = false,
    onImportAudioFirstChapter: suspend (title: String, audioFile: File?, subtitleText: String?, subtitleFormat: String?) -> Result<Episode> = { _, _, _, _ -> Result.failure(UnsupportedOperationException("未配置有声书自动切镜")) },
    styleControls: ProjectStyleControls = ProjectStyleControls(),
    isSavingStyleControls: Boolean = false,
    onSaveStyleControls: (moodboardLocalPath: String, moodboardUrl: String, globalSeed: Long?) -> Unit = { _, _, _ -> },
    availableTemplates: List<Pair<String, String>> = emptyList(),
    isApplyingStyleTemplate: Boolean = false,
    isExportingStyleTemplate: Boolean = false,
    onApplyStyleTemplate: (templateId: String, templateName: String) -> Unit = { _, _ -> },
    onExportCurrentTemplate: ((templateName: String) -> Unit)? = null,
    onJumpToStoryboard: (String) -> Unit,
    onEnqueueBackgroundBatchAdapt: ((episodeIds: List<String>, targetShotCount: Int) -> Unit)? = null,
    onAutoBindMissingCharacters: (() -> Unit)? = null,
    onRepairMissingDialogues: (() -> Unit)? = null,
    onImportStoryboardMarkdown: ((String) -> Unit)? = null,
    onMoveEpisode: ((fromIndex: Int, toIndex: Int) -> Unit)? = null
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var premise by remember(project.id) { mutableStateOf(project.logline) }
    var isNovelMode by remember(project.id) { mutableStateOf(false) }
    var showNovelSplitPanel by remember(project.id) { mutableStateOf(false) }
    var longNovelText by remember(project.id) { mutableStateOf("") }
    var splitEpisodeCount by remember(project.id) { mutableIntStateOf(3) }
    var epCount by remember { mutableIntStateOf(2) }
    var shotsPerEp by remember { mutableIntStateOf(4) }
    var isCopyingNovelFile by remember(project.id) { mutableStateOf(false) }
    var isReadingMarkdownFile by remember(project.id) { mutableStateOf(false) }
    var faithfulTargetShots by remember(project.id) { mutableIntStateOf(8) }
    var maxBudgetCny by remember(project.id) { mutableStateOf(0.0) }
    val activeAspectRatio = VideoAspectRatio.fromRatio(project.aspectRatio)
    val currentEp = episodes.firstOrNull { it.id == selectedEpisodeId } ?: episodes.firstOrNull()
    var showMissingDialoguesPreview by remember(currentEp?.id, fidelityReport) { mutableStateOf(false) }
    var isEditingNovelSource by remember(currentEp?.id) { mutableStateOf(false) }
    var editChapterTitle by remember(currentEp?.id, currentEp?.title) { mutableStateOf(currentEp?.title.orEmpty()) }
    var editChapterNovelText by remember(currentEp?.id, currentEp?.sourceNovelText) {
        mutableStateOf(currentEp?.sourceNovelText.orEmpty())
    }
    var showStoryMemoryEditor by remember(currentEp?.id) { mutableStateOf(false) }
    var storyMemoryDraft by remember(currentEp?.id, currentEp?.storyMemorySummary) {
        mutableStateOf(currentEp?.storyMemorySummary.orEmpty())
    }
    var showBatchManageEpisodes by remember(project.id) { mutableStateOf(false) }
    var selectedDeleteEpIds by remember(project.id, episodes) { mutableStateOf<Set<String>>(emptySet()) }
    var chapterFidelityFilter by remember(project.id) { mutableStateOf(ChapterFidelityFilter.ALL) }
    var showOriginalNovelDialog by remember(currentEp?.id) { mutableStateOf(false) }
    var showAdvancedScriptTools by rememberSaveable(project.id) { mutableStateOf(false) }
    var showGlossaryCard by remember(project.id) { mutableStateOf(false) }
    var showStyleControlsCard by remember(project.id) { mutableStateOf(false) }
    var showStyleTemplateDialog by remember(project.id) { mutableStateOf(false) }
    var moodboardUrlDraft by remember(project.id, styleControls.moodboardUrl) { mutableStateOf(styleControls.moodboardUrl) }
    var moodboardLocalPathDraft by remember(project.id, styleControls.moodboardLocalPath) { mutableStateOf(styleControls.moodboardLocalPath) }
    var globalSeedDraft by remember(project.id, styleControls.globalSeed) { mutableStateOf(styleControls.globalSeed?.toString().orEmpty()) }
    var showAudioFirstPanel by remember(project.id) { mutableStateOf(false) }
    var audioFirstTitle by remember(project.id) { mutableStateOf("") }
    var audioFirstSubtitleText by remember(project.id) { mutableStateOf("") }
    var audioFirstFile by remember(project.id) { mutableStateOf<File?>(null) }
    DisposableEffect(project.id) {
        onDispose { runCatching { audioFirstFile?.delete() } }
    }
    var audioFirstFileName by remember(project.id) { mutableStateOf("") }
    var isCopyingAudioFirst by remember(project.id) { mutableStateOf(false) }
    var pronunciationDraft by remember(project.id, projectGlossary) {
        mutableStateOf(
            projectGlossary?.pronunciationMap?.entries
                ?.joinToString("\n") { "${it.key}=${it.value}" }
                .orEmpty()
        )
    }
    var negativePromptDraft by remember(project.id, projectGlossary) {
        mutableStateOf(projectGlossary?.customNegativePrompt.orEmpty())
    }
    var introVideoPathDraft by remember(project.id, projectGlossary) {
        mutableStateOf(projectGlossary?.introVideoPath.orEmpty())
    }
    var outroVideoPathDraft by remember(project.id, projectGlossary) {
        mutableStateOf(projectGlossary?.outroVideoPath.orEmpty())
    }
    val exportedEpisodeCount = episodes.count { it.exportedVideoPath.isNotBlank() }
    val bookProgress = if (episodes.isNotEmpty()) {
        (exportedEpisodeCount.toFloat() / episodes.size.toFloat()).coerceIn(0f, 1f)
    } else {
        0f
    }

    val novelFileLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null || isCopyingNovelFile || isImportingNovelFile) return@rememberLauncherForActivityResult
        scope.launch {
            isCopyingNovelFile = true
            var tempFile: File? = null
            var handedOffToImporter = false
            try {
                val copied = withContext(Dispatchers.IO) {
                    val displayName = runCatching {
                        context.contentResolver.query(
                            uri,
                            arrayOf(OpenableColumns.DISPLAY_NAME),
                            null,
                            null,
                            null
                        )?.use { cursor ->
                            val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                            if (idx >= 0 && cursor.moveToFirst()) cursor.getString(idx) else null
                        }
                    }.getOrNull()?.trim().orEmpty()
                    val mime = context.contentResolver.getType(uri).orEmpty().lowercase(Locale.US)
                    val nameHint = displayName.ifBlank { uri.lastPathSegment.orEmpty() }.lowercase(Locale.US)
                    val ext = when {
                        nameHint.endsWith(".docx") || mime.contains("wordprocessingml.document") -> "docx"
                        nameHint.endsWith(".epub") || mime.contains("epub+zip") || mime.contains("epub") -> "epub"
                        nameHint.endsWith(".md") || nameHint.endsWith(".markdown") || mime.contains("markdown") -> "md"
                        nameHint.endsWith(".txt") || mime.contains("text/plain") -> "txt"
                        else -> "txt"
                    }
                    val dest = File.createTempFile("novel_import_", ".$ext", context.cacheDir)
                    tempFile = dest
                    context.contentResolver.openInputStream(uri)?.use { input ->
                        input.stageWorkbenchImport(dest, ext)
                        dest
                    }
                }
                if (copied != null) {
                    onImportNovelFile(copied)
                    handedOffToImporter = true
                } else {
                    onStatusMessage("导入失败：无法读取所选小说文件")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                onStatusMessage("读取小说文件异常：${e.message ?: "未知错误"}")
            } finally {
                if (!handedOffToImporter) {
                    runCatching { tempFile?.delete() }
                }
                isCopyingNovelFile = false
            }
        }
    }

    val markdownFileLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null || isReadingMarkdownFile) return@rememberLauncherForActivityResult
        scope.launch {
            isReadingMarkdownFile = true
            try {
                val markdownText = withContext(Dispatchers.IO) {
                    context.contentResolver.openInputStream(uri)?.use { it.readWorkbenchText() }
                }
                if (!markdownText.isNullOrBlank()) {
                    onImportStoryboardMarkdown?.invoke(markdownText)
                } else {
                    onStatusMessage("回导失败：所选分镜脚本 (.md) 内容为空或无法读取")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                onStatusMessage("读取分镜脚本 (.md) 失败：${e.message ?: "未知错误"}")
            } finally {
                isReadingMarkdownFile = false
            }
        }
    }

    val audioFirstPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent()
    ) { uri ->
        if (uri == null || isCopyingAudioFirst) return@rememberLauncherForActivityResult
        scope.launch {
            isCopyingAudioFirst = true
            var pendingAudio: File? = null
            try {
                val picked = withContext(Dispatchers.IO) {
                    val displayName = runCatching {
                        context.contentResolver.query(
                            uri,
                            arrayOf(OpenableColumns.DISPLAY_NAME),
                            null,
                            null,
                            null
                        )?.use { cursor ->
                            val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                            if (idx >= 0 && cursor.moveToFirst()) cursor.getString(idx) else null
                        }
                    }.getOrNull()?.trim().orEmpty()
                    val ext = resolveBgmExtension(displayName, context.contentResolver.getType(uri))
                    val dest = File.createTempFile("audio_first_", ".$ext", context.cacheDir)
                    pendingAudio = dest
                    context.contentResolver.openInputStream(uri)?.use { input ->
                        input.stageWorkbenchImport(dest, "audio")
                        dest to displayName.ifBlank { dest.name }
                    }
                }
                if (picked != null) {
                    runCatching { audioFirstFile?.delete() }
                    audioFirstFile = picked.first
                    pendingAudio = null
                    audioFirstFileName = picked.second
                    onStatusMessage("已选择音频文件：${picked.second}")
                } else {
                    onStatusMessage("读取本地音频文件失败")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                onStatusMessage("读取本地音频异常：${e.message ?: "未知错误"}")
            } finally {
                runCatching { pendingAudio?.delete() }
                isCopyingAudioFirst = false
            }
        }
    }

    val unadaptedEpisodeIds = remember(episodes, episodeProgressById) {
        episodes.filter { (episodeProgressById[it.id]?.totalShots ?: 0) == 0 }.map { it.id }
    }
    val filteredEpisodes = remember(episodes, chapterFidelityFilter, fidelityReportsByEpisode, episodeProgressById) {
        filterEpisodesByFidelity(
            episodes = episodes,
            filter = chapterFidelityFilter,
            fidelityReportsByEpisode = fidelityReportsByEpisode,
            episodeProgressById = episodeProgressById
        )
    }

    Box(modifier = Modifier.fillMaxSize()) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, top = 16.dp, end = 16.dp, bottom = 72.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item(key = "book_production_progress") {
            BookProductionProgressCard(
                episodes = episodes,
                exportedEpisodeCount = exportedEpisodeCount,
                bookProgress = bookProgress,
                episodeProgressById = episodeProgressById
            )
        }

        if (bookRemainingCost != null || projectActualCostCny != null || longFormReadinessItems.isNotEmpty()) {
            item(key = "book_budget_and_readiness") {
                BookBudgetAndReadinessCard(
                    bookRemainingCost = bookRemainingCost,
                    projectActualCostCny = projectActualCostCny,
                    longFormReadinessItems = longFormReadinessItems
                )
            }
        }

        item(key = "novel_import_and_settings") {
            NovelImportAndSettingsCard(
                project = project,
                episodes = episodes,
                unadaptedEpisodeIds = unadaptedEpisodeIds,
                currentEp = currentEp,
                activeAspectRatio = activeAspectRatio,
                isGenerating = isGenerating,
                isImportingNovel = isImportingNovel,
                isImportingNovelFile = isImportingNovelFile,
                isCopyingNovelFile = isCopyingNovelFile,
                isReadingMarkdownFile = isReadingMarkdownFile,
                isAdaptingFaithfully = isAdaptingFaithfully,
                isBatchAdaptingFaithfully = isBatchAdaptingFaithfully,
                faithfulTargetShots = faithfulTargetShots,
                onFaithfulTargetShotsChange = { faithfulTargetShots = it },
                maxBudgetCny = maxBudgetCny,
                onMaxBudgetCnyChange = { maxBudgetCny = it },
                onLaunchNovelFilePicker = {
                    novelFileLauncher.launch(
                        arrayOf(
                            "text/plain",
                            "text/markdown",
                            "text/x-markdown",
                            "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
                            "application/epub+zip",
                            "*/*"
                        )
                    )
                },
                onLaunchMarkdownFilePicker = {
                    markdownFileLauncher.launch(arrayOf("text/markdown", "text/plain", "*/*"))
                },
                onUpdateProjectSettings = onUpdateProjectSettings,
                onStatusMessage = onStatusMessage,
                onPreviewNarratorVoice = onPreviewNarratorVoice,
                onAdaptChapterFaithfully = onAdaptChapterFaithfully,
                onBatchAdaptChaptersFaithfully = onBatchAdaptChaptersFaithfully,
                onEnqueueBackgroundBatchAdapt = onEnqueueBackgroundBatchAdapt,
                onImportStoryboardMarkdown = onImportStoryboardMarkdown,
                onEnqueueAutoProduceProject = onEnqueueAutoProduceProject
            )
        }

        item(key = "ai_script_split_card") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(HuangguoColors.SurfaceCard)
                    .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(16.dp))
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "AI 剧本大纲与自动分镜拆解",
                    color = HuangguoColors.TextPrimary,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "当前画风：${project.visualStyle}",
                        color = HuangguoColors.TextMuted,
                        fontSize = 11.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .weight(1f)
                            .padding(end = 8.dp)
                    )
                    ChipButton(
                        label = "切换真人影视画风",
                        selected = project.visualStyle.contains("ARRI"),
                        enabled = !isGenerating && !isContinuingNext
                    ) {
                        onApplyLiveActionPreset()
                    }
                }
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    ChipButton(
                        label = "一句话创意",
                        selected = !isNovelMode
                    ) { isNovelMode = false }
                    ChipButton(
                        label = "网文/小说章节拆解",
                        selected = isNovelMode
                    ) { isNovelMode = true }
                    ChipButton(
                        label = "导入长小说拆集",
                        selected = showNovelSplitPanel,
                        enabled = !isImportingNovel
                    ) { showNovelSplitPanel = !showNovelSplitPanel }
                }
                if (showNovelSplitPanel) {
                    LongNovelSplitSubPanel(
                        longNovelText = longNovelText,
                        onLongNovelTextChange = { longNovelText = it },
                        splitEpisodeCount = splitEpisodeCount,
                        onSplitEpisodeCountChange = { splitEpisodeCount = it },
                        isImportingNovel = isImportingNovel,
                        onImportNovelSplit = onImportNovelSplit
                    )
                }
                val hasCurrentNovelSource = currentEp != null && currentEp.sourceNovelText.isNotBlank()
                val hasAnyNovelSource = episodes.any { it.sourceNovelText.isNotBlank() }
                if (isNovelMode || hasCurrentNovelSource) {
                    Text(
                        text = "原著忠实模式：已检测到原著章节正文，将严格按原著提取角色库、场景库并逐段忠实拆解为影视分镜。",
                        color = HuangguoColors.WarningInk,
                        fontSize = 11.sp
                    )
                }
                OutlinedTextField(
                    value = premise,
                    onValueChange = { premise = it },
                    label = {
                        Text(
                            if (isNovelMode || hasCurrentNovelSource) {
                                "粘贴小说章节正文（按原著忠实拆解为 16:9 影视分镜）"
                            } else {
                                "输入故事梗概 / 章节核心剧情"
                            }
                        )
                    },
                    minLines = if (isNovelMode) 6 else 3,
                    colors = studioFieldColors(),
                    modifier = Modifier.fillMaxWidth()
                )
                if (!hasCurrentNovelSource && !hasAnyNovelSource) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("生成集数：$epCount 集", color = HuangguoColors.TextSecondary, fontSize = 12.sp)
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            listOf(1, 2, 3, 4).forEach { n ->
                                ChipButton(label = "${n}集", selected = epCount == n) { epCount = n }
                            }
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("每集分镜：$shotsPerEp 镜", color = HuangguoColors.TextSecondary, fontSize = 12.sp)
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            listOf(3, 4, 5, 6).forEach { n ->
                                ChipButton(label = "${n}镜", selected = shotsPerEp == n) { shotsPerEp = n }
                            }
                        }
                    }
                }
                MangoGradientButton(
                    text = if (isGenerating || isAdaptingFaithfully || isBatchAdaptingFaithfully) {
                        "正在按原著拆解分镜..."
                    } else {
                        "按原著忠实拆解分镜"
                    },
                    enabled = !isGenerating && !isAdaptingFaithfully && !isBatchAdaptingFaithfully,
                    onClick = {
                        when {
                            hasCurrentNovelSource -> {
                                onAdaptChapterFaithfully(currentEp.id, faithfulTargetShots)
                            }
                            hasAnyNovelSource -> {
                                onBatchAdaptChaptersFaithfully(faithfulTargetShots)
                            }
                            else -> {
                                onGenerate(premise, epCount, shotsPerEp)
                            }
                        }
                    },
                    icon = {
                        Icon(
                            imageVector = HuangguoIcons.AutoAwesome,
                            contentDescription = null,
                            tint = Color.White,
                            modifier = Modifier.size(18.dp)
                        )
                    },
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }

        if (currentEp != null) {
            item(key = "chapter_novel_source_card_${currentEp.id}") {
                ChapterNovelSourceAndFidelityCard(
                    currentEp = currentEp,
                    episodes = episodes,
                    isEditingNovelSource = isEditingNovelSource,
                    onToggleEditNovelSource = {
                        if (isEditingNovelSource) {
                            isEditingNovelSource = false
                        } else {
                            editChapterTitle = currentEp.title
                            editChapterNovelText = currentEp.sourceNovelText
                            isEditingNovelSource = true
                        }
                    },
                    editChapterTitle = editChapterTitle,
                    onEditChapterTitleChange = { editChapterTitle = it },
                    editChapterNovelText = editChapterNovelText,
                    onEditChapterNovelTextChange = { editChapterNovelText = it },
                    isUpdatingNovelSource = isUpdatingNovelSource,
                    onCancelEditNovelSource = {
                        editChapterTitle = currentEp.title
                        editChapterNovelText = currentEp.sourceNovelText
                        isEditingNovelSource = false
                    },
                    onSaveNovelSource = {
                        val nextTitle = editChapterTitle.trim()
                        val nextNovelText = editChapterNovelText
                        isEditingNovelSource = false
                        onUpdateEpisodeNovelSource(currentEp.id, nextTitle, nextNovelText)
                    },
                    isSplittingEpisode = isSplittingEpisode,
                    isMergingEpisodeWithNext = isMergingEpisodeWithNext,
                    onSplitEpisodeInHalf = onSplitEpisodeInHalf,
                    onMergeEpisodeWithNext = onMergeEpisodeWithNext,
                    isAnalyzingFidelity = isAnalyzingFidelity,
                    fidelityReport = fidelityReport,
                    onAnalyzeNovelFidelity = onAnalyzeNovelFidelity,
                    showMissingDialoguesPreview = showMissingDialoguesPreview,
                    onToggleMissingDialoguesPreview = { showMissingDialoguesPreview = !showMissingDialoguesPreview },
                    onAutoBindMissingCharacters = onAutoBindMissingCharacters,
                    onRepairMissingDialogues = onRepairMissingDialogues,
                    showStoryMemoryEditor = showStoryMemoryEditor,
                    onToggleStoryMemoryEditor = {
                        if (!showStoryMemoryEditor) {
                            storyMemoryDraft = currentEp.storyMemorySummary
                        }
                        showStoryMemoryEditor = !showStoryMemoryEditor
                    },
                    storyMemoryDraft = storyMemoryDraft,
                    onStoryMemoryDraftChange = { storyMemoryDraft = it },
                    isUpdatingStoryMemory = isUpdatingStoryMemory,
                    onSaveStoryMemory = {
                        onUpdateEpisodeStoryMemory(currentEp.id, storyMemoryDraft.trim())
                    }
                )
            }
        }

        item(key = "advanced_script_tools_disclosure") {
            AdvancedScriptToolsDisclosureHeader(
                expanded = showAdvancedScriptTools,
                glossaryRuleCount = projectGlossary?.pronunciationMap?.size ?: 0,
                templateCount = availableTemplates.size,
                onToggle = { showAdvancedScriptTools = !showAdvancedScriptTools }
            )
        }

        if (showAdvancedScriptTools) {
            item(key = "project_glossary_card") {
                ProjectGlossaryConfigCard(
                    projectGlossary = projectGlossary,
                    showGlossaryCard = showGlossaryCard,
                    onToggleGlossaryCard = { showGlossaryCard = !showGlossaryCard },
                    pronunciationDraft = pronunciationDraft,
                    onPronunciationDraftChange = { pronunciationDraft = it },
                    negativePromptDraft = negativePromptDraft,
                    onNegativePromptDraftChange = { negativePromptDraft = it },
                    introVideoPathDraft = introVideoPathDraft,
                    onIntroVideoPathDraftChange = { introVideoPathDraft = it },
                    outroVideoPathDraft = outroVideoPathDraft,
                    onOutroVideoPathDraftChange = { outroVideoPathDraft = it },
                    isSavingGlossary = isSavingGlossary,
                    onSaveProjectGlossary = onSaveProjectGlossary
                )
            }

            item(key = "audio_first_chapter_split_card") {
                AudioFirstChapterSplitCard(
                    showAudioFirstPanel = showAudioFirstPanel,
                    onToggleAudioFirstPanel = { showAudioFirstPanel = !showAudioFirstPanel },
                    audioFirstTitle = audioFirstTitle,
                    onAudioFirstTitleChange = { audioFirstTitle = it },
                    audioFirstFile = audioFirstFile,
                    audioFirstFileName = audioFirstFileName,
                    onPickAudioFirstFile = { audioFirstPicker.launch("audio/*") },
                    onClearAudioFirstFile = {
                        runCatching { audioFirstFile?.delete() }
                        audioFirstFile = null
                        audioFirstFileName = ""
                    },
                    audioFirstSubtitleText = audioFirstSubtitleText,
                    onAudioFirstSubtitleTextChange = { audioFirstSubtitleText = it },
                    isCopyingAudioFirst = isCopyingAudioFirst,
                    isImportingAudioFirst = isImportingAudioFirst,
                    onSubmitAudioFirst = {
                        scope.launch {
                            val res = onImportAudioFirstChapter(
                                audioFirstTitle.trim(),
                                audioFirstFile,
                                audioFirstSubtitleText.ifBlank { null },
                                null
                            )
                            if (res.isSuccess) {
                                showAudioFirstPanel = false
                                audioFirstTitle = ""
                                audioFirstSubtitleText = ""
                                runCatching { audioFirstFile?.delete() }
                                audioFirstFile = null
                                audioFirstFileName = ""
                            }
                        }
                    }
                )
            }

            item(key = "project_style_controls_card") {
                ProjectStyleControlsCard(
                    styleControls = styleControls,
                    showStyleControlsCard = showStyleControlsCard,
                    onToggleStyleControlsCard = { showStyleControlsCard = !showStyleControlsCard },
                    moodboardUrlDraft = moodboardUrlDraft,
                    onMoodboardUrlDraftChange = { moodboardUrlDraft = it },
                    moodboardLocalPathDraft = moodboardLocalPathDraft,
                    onMoodboardLocalPathDraftChange = { moodboardLocalPathDraft = it },
                    globalSeedDraft = globalSeedDraft,
                    onGlobalSeedDraftChange = { globalSeedDraft = it },
                    isSavingStyleControls = isSavingStyleControls,
                    onClearDrafts = {
                        moodboardUrlDraft = ""
                        moodboardLocalPathDraft = ""
                        globalSeedDraft = ""
                    },
                    onSaveStyleControls = onSaveStyleControls,
                    onStatusMessage = onStatusMessage
                )
            }

            item(key = "project_style_template_library_entry") {
                ProjectStyleTemplateEntryCard(
                    availableTemplates = availableTemplates,
                    isApplyingStyleTemplate = isApplyingStyleTemplate,
                    isExportingStyleTemplate = isExportingStyleTemplate,
                    onOpenTemplateDialog = { showStyleTemplateDialog = true }
                )
            }
        }

        item(key = "episodes_section_header") {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "已生成剧集 (${episodes.size})",
                    color = HuangguoColors.TextPrimary,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold
                )
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    ChipButton(
                        label = if (showBatchManageEpisodes) "收起批量管理" else "批量管理章节",
                        selected = showBatchManageEpisodes,
                        enabled = episodes.isNotEmpty()
                    ) {
                        showBatchManageEpisodes = !showBatchManageEpisodes
                        if (!showBatchManageEpisodes) selectedDeleteEpIds = emptySet()
                    }
                    ChipButton(
                        label = if (isContinuingNext) "续写中..." else "续写下一集",
                        selected = episodes.isNotEmpty(),
                        enabled = episodes.isNotEmpty() && !isContinuingNext && !isGenerating
                    ) {
                        onContinueNext()
                    }
                }
            }
            if (showBatchManageEpisodes && episodes.isNotEmpty()) {
                Spacer(modifier = Modifier.height(8.dp))
                EpisodeBatchManagePanel(
                    episodes = episodes,
                    unadaptedEpisodeIds = unadaptedEpisodeIds,
                    selectedDeleteEpIds = selectedDeleteEpIds,
                    onToggleSelectEpisode = { epId ->
                        selectedDeleteEpIds = if (epId in selectedDeleteEpIds) {
                            selectedDeleteEpIds - epId
                        } else {
                            selectedDeleteEpIds + epId
                        }
                    },
                    isBatchDeletingEpisodes = isBatchDeletingEpisodes,
                    faithfulTargetShots = faithfulTargetShots,
                    onEnqueueBackgroundBatchAdapt = onEnqueueBackgroundBatchAdapt,
                    onBatchDeleteEpisodes = onBatchDeleteEpisodes,
                    onClearSelection = { selectedDeleteEpIds = emptySet() }
                )
            }
        }

        if (episodes.isNotEmpty()) {
            item(key = "chapter_fidelity_filter_bar") {
                ChapterFidelityFilterBar(
                    episodes = episodes,
                    selectedFilter = chapterFidelityFilter,
                    onSelectFilter = { chapterFidelityFilter = it },
                    fidelityReportsByEpisode = fidelityReportsByEpisode,
                    episodeProgressById = episodeProgressById
                )
            }
        }

        if (filteredEpisodes.isEmpty() && episodes.isNotEmpty()) {
            item(key = "chapter_fidelity_filter_empty") {
                Text(
                    text = "当前筛选「${chapterFidelityFilter.label}」暂无匹配章节，可切换回「全部章节」查看。",
                    color = HuangguoColors.TextMuted,
                    fontSize = 12.sp,
                    modifier = Modifier.padding(vertical = 8.dp)
                )
            }
        } else {
            itemsIndexed(filteredEpisodes, key = { _, ep -> ep.id }) { epIndex, ep ->
                val actualIndex = episodes.indexOfFirst { it.id == ep.id }.takeIf { it >= 0 } ?: epIndex
                EpisodeListItemCard(
                    epIndex = actualIndex,
                    ep = ep,
                    totalEpisodes = episodes.size,
                    onJumpToStoryboard = onJumpToStoryboard,
                    onMoveEpisode = if (chapterFidelityFilter == ChapterFidelityFilter.ALL) onMoveEpisode else null
                )
            }
        }
    }

        if (currentEp != null && currentEp.sourceNovelText.isNotBlank()) {
            OriginalNovelQuickToggleButton(
                charCount = currentEp.sourceNovelText.length,
                onClick = { showOriginalNovelDialog = true },
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(end = 16.dp, bottom = 14.dp)
            )
        }
    }

    if (showOriginalNovelDialog && currentEp != null) {
        OriginalNovelTextDialog(
            episode = currentEp,
            onDismiss = { showOriginalNovelDialog = false }
        )
    }

    if (showStyleTemplateDialog) {
        ProjectStyleTemplateDialog(
            templates = availableTemplates,
            currentProjectTitle = project.title,
            onApplyTemplate = { templateId, templateName ->
                showStyleTemplateDialog = false
                onApplyStyleTemplate(templateId, templateName)
            },
            onExportCurrentTemplate = onExportCurrentTemplate?.let { exporter ->
                { templateName ->
                    showStyleTemplateDialog = false
                    exporter(templateName)
                }
            },
            onDismiss = { showStyleTemplateDialog = false }
        )
    }
}
