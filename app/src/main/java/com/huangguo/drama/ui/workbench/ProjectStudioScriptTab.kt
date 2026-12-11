package com.huangguo.drama.ui.workbench

import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import com.huangguo.drama.data.remote.PreflightCheckItem
import com.huangguo.drama.data.remote.PreflightStatus
import androidx.compose.foundation.background
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.horizontalScroll
import com.huangguo.drama.ui.components.HuangguoIcons
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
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
import com.huangguo.drama.data.ProjectStyleControls
import com.huangguo.drama.data.ProjectGlossaryConfig
import com.huangguo.drama.data.local.EpisodeShotProgressRow
import com.huangguo.drama.data.remote.ScriptGenerationOutput
import com.huangguo.drama.domain.NovelFidelityReport
import com.huangguo.drama.domain.ProductionCostEstimate
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.domain.model.VideoAspectRatio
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
    onEnqueueAutoProduceProject: ((projectId: String, episodeIds: List<String>) -> Unit)? = null,
    onPreviewNarratorVoice: ((sampleText: String, voiceId: String) -> Unit)? = null,
    bookRemainingCost: ProductionCostEstimate?,
    projectActualCostCny: Double?,
    longFormReadinessItems: List<PreflightCheckItem>,
    onSplitEpisodeInHalf: (suspend (episodeId: String) -> Result<Pair<Episode, Episode>>)? = null,
    onMergeEpisodeWithNext: (suspend (episodeId: String) -> Result<Episode>)? = null,
    onEnqueueAutoProduceProjectWithBudget: ((projectId: String, episodeIds: List<String>, maxBudgetCny: Double) -> Unit)? = null,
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
    onEnqueueBackgroundBatchAdapt: ((episodeIds: List<String>, targetShotCount: Int) -> Unit)? = null,
    onAutoBindMissingCharacters: (() -> Unit)? = null,
    onRepairMissingDialogues: (() -> Unit)? = null,
    onImportStoryboardMarkdown: ((String) -> Unit)? = null,
    onMoveEpisode: ((fromIndex: Int, toIndex: Int) -> Unit)? = null
) {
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
                                    "已完成批量忠实拆解：成功拆解 $adaptedCount 个章节！"
                                } else {
                                    "所有章节均已拆解，无需重复处理"
                                }
                            },
                            onFailure = { err -> "批量忠实拆解失败：${err.message ?: "未知错误"}" }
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
                        runCatching { file.delete() }
                        session.isImportingNovelFile = false
                    }
                }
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
                            "已保存「${updated.title}」原著正文（${updated.sourceNovelText.length}字）"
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
                            onFailure = { err -> "对半拆章失败：${err.message ?: "未知错误"}" }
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
                            onFailure = { err -> "与下章合并失败：${err.message ?: "未知错误"}" }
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
            when {
                budgetEnqueuer != null -> {
                    budgetEnqueuer(project.id, emptyList(), maxBudgetCny)
                    val budgetHint = if (maxBudgetCny > 0.0) {
                        "（预算熔断上限 ¥${String.format(Locale.US, "%.0f", maxBudgetCny)}）"
                    } else {
                        "（预算不限）"
                    }
                    session.statusBanner = "已加入后台多章连制队列$budgetHint，切后台/锁屏也能持续出片！"
                }
                legacyEnqueuer != null -> {
                    legacyEnqueuer(project.id, emptyList())
                    session.statusBanner = "已加入后台多章连制队列，切后台/锁屏也能持续出片！"
                }
                else -> {
                    session.statusBanner = "当前环境暂未接入后台多章连制队列"
                }
            }
        },
        onPreviewNarratorVoice = { sampleText, voiceId ->
            val previewer = onPreviewNarratorVoice
            if (previewer != null) {
                previewer(sampleText, voiceId)
                session.statusBanner = "正在试听旁白音色（$voiceId）..."
            } else {
                onSpeakDialogue(sampleText)
                session.statusBanner = "正在使用系统朗读试听旁白..."
            }
        },
        isAnalyzingFidelity = session.isAnalyzingFidelity,
        fidelityReport = session.fidelityReportsByEpisode[selectedEpisodeId],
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
                                    session.styleControls = runCatching { loader(project.id) }.getOrDefault(session.styleControls)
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
                enqueuer(episodeIds, targetShots)
                val scopeLabel = if (episodeIds.isEmpty()) "未拆章节" else "所选 ${episodeIds.size} 章"
                session.statusBanner = "已将${scopeLabel}加入后台拆解队列（每章目标 ${targetShots} 镜），切后台/锁屏也能继续拆解！"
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
    var showMissingDialoguesPreview by remember(currentEp?.id, fidelityReport) { mutableStateOf(false) }
    var faithfulTargetShots by remember(project.id) { mutableIntStateOf(8) }
    var maxBudgetCny by remember(project.id) { mutableStateOf(0.0) }
    val activeAspectRatio = VideoAspectRatio.fromRatio(project.aspectRatio)
    val currentEp = episodes.firstOrNull { it.id == selectedEpisodeId } ?: episodes.firstOrNull()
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
                    val dest = File(context.cacheDir, "novel_import_${System.currentTimeMillis()}.$ext")
                    tempFile = dest
                    val ok = runCatching {
                        context.contentResolver.openInputStream(uri)?.use { input ->
                            dest.outputStream().use { output -> input.copyTo(output) }
                        } != null
                    }.getOrDefault(false)
                    if (ok && dest.exists() && dest.length() > 0L) dest else null
                }
                if (copied != null) {
                    handedOffToImporter = true
                    onImportNovelFile(copied)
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
                    context.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { reader ->
                        reader.readText()
                    }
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
                    val dest = File(context.cacheDir, "audio_first_${System.currentTimeMillis()}.$ext")
                    val ok = runCatching {
                        context.contentResolver.openInputStream(uri)?.use { input ->
                            dest.outputStream().use { output -> input.copyTo(output) }
                        } != null
                    }.getOrDefault(false)
                    if (ok && dest.exists() && dest.length() > 0L) {
                        dest to displayName.ifBlank { dest.name }
                    } else {
                        runCatching { dest.delete() }
                        null
                    }
                }
                if (picked != null) {
                    audioFirstFile = picked.first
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
                isCopyingAudioFirst = false
            }
        }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item(key = "book_production_progress") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(HuangguoColors.SurfaceCard)
                    .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(14.dp))
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "全书进度：共 ${episodes.size} 章 · 已成片 $exportedEpisodeCount 章",
                        color = HuangguoColors.TextPrimary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    Text(
                        text = "${(bookProgress * 100).toInt()}%",
                        color = HuangguoColors.MangoGold,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
                LinearProgressIndicator(
                    progress = { bookProgress },
                    color = HuangguoColors.MangoGold,
                    trackColor = HuangguoColors.SurfaceElevated,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(6.dp)
                        .clip(RoundedCornerShape(99.dp))
                )
                if (episodeProgressById.isNotEmpty()) {
                    val aggTotalShots = episodeProgressById.values.sumOf { it.totalShots }
                    val aggCompletedShots = episodeProgressById.values.sumOf { it.completedShots }
                    val aggFailedShots = episodeProgressById.values.sumOf { it.failedShots }
                    if (aggTotalShots > 0) {
                        val failPart = if (aggFailedShots > 0) " · 失败 $aggFailedShots" else ""
                        Text(
                            text = "全书分镜聚合：已完成 $aggCompletedShots / $aggTotalShots 镜$failPart",
                            color = HuangguoColors.TextSecondary,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium
                        )
                    }
                }
            }
        }

        if (bookRemainingCost != null || projectActualCostCny != null || longFormReadinessItems.isNotEmpty()) {
            item(key = "book_budget_and_readiness") {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(HuangguoColors.SurfaceCard)
                        .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(14.dp))
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (projectActualCostCny != null) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "本项目实际已花费（账本）",
                                color = HuangguoColors.TextPrimary,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            Text(
                                text = formatProductionCostCny(projectActualCostCny),
                                color = HuangguoColors.EmeraldDone,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                    if (bookRemainingCost != null) {
                        val formattedCost = formatProductionCostCny(bookRemainingCost.estimatedCostCny)
                        val formattedDuration = formatEstimatedDuration(bookRemainingCost.estimatedDurationSeconds)
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "全书剩余预估：剩 ${bookRemainingCost.episodeCount} 章 · ${bookRemainingCost.pendingVideoShots} 镜",
                                color = HuangguoColors.TextPrimary,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            Text(
                                text = "预计 $formattedCost · 耗时 $formattedDuration",
                                color = HuangguoColors.MangoGold,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                    if (longFormReadinessItems.isNotEmpty()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            longFormReadinessItems.forEach { checkItem ->
                                val (dotColor, bgColor, textColor) = when (checkItem.status) {
                                    PreflightStatus.READY -> Triple(
                                        HuangguoColors.EmeraldDone,
                                        HuangguoColors.SuccessSoftBg,
                                        HuangguoColors.EmeraldDone
                                    )
                                    PreflightStatus.LOCAL_FALLBACK,
                                    PreflightStatus.WARN -> Triple(
                                        HuangguoColors.FlameOrange,
                                        HuangguoColors.WarningSoftBg,
                                        HuangguoColors.WarningInk
                                    )
                                    PreflightStatus.ERROR -> Triple(
                                        HuangguoColors.CrimsonHot,
                                        HuangguoColors.ErrorSoftBg,
                                        HuangguoColors.ErrorInk
                                    )
                                }
                                Row(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(99.dp))
                                        .background(bgColor)
                                        .padding(horizontal = 8.dp, vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(6.dp)
                                            .clip(CircleShape)
                                            .background(dotColor)
                                    )
                                    Text(
                                        text = checkItem.stage,
                                        color = textColor,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        item(key = "novel_import_and_settings") {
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
                    Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                        Text(
                            text = "整本小说导入 (.txt / .md / .docx / .epub)",
                            color = HuangguoColors.TextPrimary,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "自动识别章节结构，保留原著文本用于对照出片",
                            color = HuangguoColors.TextMuted,
                            fontSize = 11.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    ChipButton(
                        label = if (isImportingNovelFile || isCopyingNovelFile) "导入中..." else "导入小说文件",
                        selected = true,
                        enabled = !isImportingNovelFile && !isCopyingNovelFile && !isImportingNovel
                    ) {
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
                    }
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "全书画幅",
                        color = HuangguoColors.TextSecondary,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    VideoAspectRatio.entries.forEach { ratio ->
                        ChipButton(
                            label = ratio.displayName,
                            selected = activeAspectRatio == ratio
                        ) {
                            onUpdateProjectSettings(ratio.ratio, project.narratorVoiceId, project.storyBibleNotes)
                            onStatusMessage("已切换全书画幅：${ratio.displayName}")
                        }
                    }
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "旁白音色",
                        color = HuangguoColors.TextSecondary,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    NARRATOR_VOICE_PRESETS.forEach { (voiceId, label) ->
                        ChipButton(
                            label = label,
                            selected = project.narratorVoiceId == voiceId
                        ) {
                            onUpdateProjectSettings(project.aspectRatio, voiceId, project.storyBibleNotes)
                            onStatusMessage("已切换旁白讲述人音色：$label")
                        }
                    }
                    ChipButton(
                        label = "试听旁白",
                        selected = false
                    ) {
                        val rawSample = currentEp?.sourceNovelText
                            ?.trim()
                            ?.split('。', '！', '？', '\n')
                            ?.firstOrNull { it.isNotBlank() }
                            ?.trim()
                            ?.take(60)
                            .orEmpty()
                            .ifBlank {
                                currentEp?.synopsis?.trim().orEmpty()
                                    .ifBlank { project.logline.trim() }
                                    .ifBlank { "夜幕低垂，属于这段故事的序章就此拉开。" }
                            }
                        onPreviewNarratorVoice(rawSample, project.narratorVoiceId)
                    }
                }
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = "原著忠实拆镜",
                        color = HuangguoColors.TextSecondary,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    listOf(8, 12, 20).forEach { targetCount ->
                        ChipButton(
                            label = "${targetCount}镜",
                            selected = faithfulTargetShots == targetCount,
                            enabled = !isAdaptingFaithfully && !isBatchAdaptingFaithfully
                        ) {
                            faithfulTargetShots = targetCount
                        }
                    }
                    ChipButton(
                        label = if (isAdaptingFaithfully) "忠实拆解中..." else "按原著忠实拆解本章",
                        selected = true,
                        enabled = currentEp != null && !isAdaptingFaithfully && !isBatchAdaptingFaithfully && !isGenerating && !isImportingNovel && !isImportingNovelFile
                    ) {
                        currentEp?.let { ep ->
                            onAdaptChapterFaithfully(ep.id, faithfulTargetShots)
                        }
                    }
                    OutlinedButton(
                        onClick = { onBatchAdaptChaptersFaithfully(faithfulTargetShots) },
                        enabled = episodes.isNotEmpty() && !isBatchAdaptingFaithfully && !isAdaptingFaithfully && !isGenerating && !isImportingNovel && !isImportingNovelFile,
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(
                            width = 1.dp,
                            color = if (episodes.isNotEmpty() && !isBatchAdaptingFaithfully && !isAdaptingFaithfully) {
                                HuangguoColors.MangoGold
                            } else {
                                HuangguoColors.BorderSubtle
                            }
                        ),
                        colors = ButtonDefaults.outlinedButtonColors(
                            containerColor = Color.White,
                            contentColor = HuangguoColors.MangoGold,
                            disabledContainerColor = HuangguoColors.SurfaceElevated,
                            disabledContentColor = HuangguoColors.TextMuted
                        ),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        modifier = Modifier.height(28.dp)
                    ) {
                        Text(
                            text = if (isBatchAdaptingFaithfully) "批量拆解中..." else "批量拆解未拆章节",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    if (onEnqueueBackgroundBatchAdapt != null) {
                        ChipButton(
                            label = "后台队列批量拆解",
                            selected = false,
                            enabled = episodes.isNotEmpty() && !isGenerating && !isImportingNovel && !isImportingNovelFile
                        ) {
                            onEnqueueBackgroundBatchAdapt(emptyList(), faithfulTargetShots)
                        }
                    }
                    if (onImportStoryboardMarkdown != null) {
                        ChipButton(
                            label = if (isReadingMarkdownFile) "读取脚本中..." else "回导分镜脚本 (.md)",
                            selected = false,
                            enabled = !isReadingMarkdownFile
                        ) {
                            markdownFileLauncher.launch(arrayOf("text/markdown", "text/plain", "*/*"))
                        }
                    }
                    ChipButton(
                        label = "后台多章连制",
                        selected = false,
                        enabled = episodes.isNotEmpty()
                    ) {
                        onEnqueueAutoProduceProject(maxBudgetCny)
                    }
                    Text(
                        text = "预算熔断",
                        color = HuangguoColors.TextSecondary,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    listOf(
                        "不限" to 0.0,
                        "¥20" to 20.0,
                        "¥50" to 50.0,
                        "¥100" to 100.0
                    ).forEach { (budgetLabel, budgetValue) ->
                        ChipButton(
                            label = budgetLabel,
                            selected = maxBudgetCny == budgetValue
                        ) {
                            maxBudgetCny = budgetValue
                        }
                    }
                }
            }
        }

        if (currentEp != null) {
            item(key = "chapter_novel_source_card_${currentEp.id}") {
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
                        Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                            Text(
                                text = "本章原著对照",
                                color = HuangguoColors.TextPrimary,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = "${currentEp.title} · ${currentEp.sourceNovelText.length}字",
                                color = HuangguoColors.TextMuted,
                                fontSize = 11.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        ChipButton(
                            label = if (isEditingNovelSource) "收起编辑" else "编辑原著",
                            selected = isEditingNovelSource,
                            enabled = !isUpdatingNovelSource
                        ) {
                            if (isEditingNovelSource) {
                                isEditingNovelSource = false
                            } else {
                                editChapterTitle = currentEp.title
                                editChapterNovelText = currentEp.sourceNovelText
                                isEditingNovelSource = true
                            }
                        }
                    }
                    if (isEditingNovelSource) {
                        OutlinedTextField(
                            value = editChapterTitle,
                            onValueChange = { editChapterTitle = it },
                            label = { Text("章节标题") },
                            singleLine = true,
                            colors = studioFieldColors(),
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            value = editChapterNovelText,
                            onValueChange = { editChapterNovelText = it },
                            label = { Text("本章原著正文") },
                            minLines = 3,
                            maxLines = 6,
                            colors = studioFieldColors(),
                            modifier = Modifier.fillMaxWidth()
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            TextButton(
                                enabled = !isUpdatingNovelSource,
                                onClick = {
                                    editChapterTitle = currentEp.title
                                    editChapterNovelText = currentEp.sourceNovelText
                                    isEditingNovelSource = false
                                }
                            ) {
                                Text("取消", color = HuangguoColors.TextSecondary, fontSize = 12.sp)
                            }
                            Spacer(modifier = Modifier.width(6.dp))
                            ChipButton(
                                label = if (isUpdatingNovelSource) "保存中..." else "保存原著",
                                selected = true,
                                enabled = !isUpdatingNovelSource && editChapterTitle.isNotBlank()
                            ) {
                                val nextTitle = editChapterTitle.trim()
                                val nextNovelText = editChapterNovelText
                                isEditingNovelSource = false
                                onUpdateEpisodeNovelSource(currentEp.id, nextTitle, nextNovelText)
                            }
                        }
                    } else {
                        Text(
                            text = currentEp.sourceNovelText.ifBlank { "暂未录入本章原著正文，点击「编辑原著」补充或校对" },
                            color = if (currentEp.sourceNovelText.isNotBlank()) HuangguoColors.TextSecondary else HuangguoColors.TextMuted,
                            fontSize = 12.sp,
                            lineHeight = 18.sp,
                            maxLines = 4,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(HuangguoColors.InsetSurface)
                                .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(10.dp))
                                .padding(10.dp)
                        )
                    }
                    val currentEpIndex = episodes.indexOfFirst { it.id == currentEp.id }
                    val hasNextEpisode = currentEpIndex >= 0 && currentEpIndex < episodes.lastIndex
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        ChipButton(
                            label = if (isSplittingEpisode) "拆章中..." else "对半拆章",
                            selected = false,
                            enabled = !isSplittingEpisode && !isMergingEpisodeWithNext && !isUpdatingNovelSource
                        ) {
                            onSplitEpisodeInHalf(currentEp.id)
                        }
                        ChipButton(
                            label = if (isMergingEpisodeWithNext) "合并中..." else "与下章合并",
                            selected = false,
                            enabled = hasNextEpisode && !isMergingEpisodeWithNext && !isSplittingEpisode && !isUpdatingNovelSource
                        ) {
                            onMergeEpisodeWithNext(currentEp.id)
                        }
                        ChipButton(
                            label = if (isAnalyzingFidelity) "核对中..." else "原著忠实度核对",
                            selected = fidelityReport != null,
                            enabled = !isAnalyzingFidelity
                        ) {
                            onAnalyzeNovelFidelity(currentEp.id)
                        }
                        ChipButton(
                            label = if (showStoryMemoryEditor) "收起跨章记忆" else "跨章连贯记忆",
                            selected = showStoryMemoryEditor || currentEp.storyMemorySummary.isNotBlank()
                        ) {
                            if (!showStoryMemoryEditor) {
                                storyMemoryDraft = currentEp.storyMemorySummary
                            }
                            showStoryMemoryEditor = !showStoryMemoryEditor
                        }
                    }
                    if (fidelityReport != null) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(HuangguoColors.InsetSurface)
                                .border(1.dp, HuangguoColors.MangoGold.copy(alpha = 0.35f), RoundedCornerShape(12.dp))
                                .padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "原著忠实度：对白覆盖率 ${fidelityReport.dialogueCoveragePercent}%",
                                    color = HuangguoColors.MangoGold,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold
                                )
                                Text(
                                    text = "总时长 ${fidelityReport.estimatedTotalDurationSec}s · ${fidelityReport.shotCount}镜",
                                    color = HuangguoColors.TextSecondary,
                                    fontSize = 11.sp
                                )
                            }
                            if (fidelityReport.missingCharacterNames.isNotEmpty()) {
                                Text(
                                    text = "漏绑角色：${fidelityReport.missingCharacterNames.joinToString("、")}",
                                    color = HuangguoColors.WarningInk,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                            } else {
                                Text(
                                    text = "角色绑定完整，无漏绑人物",
                                    color = HuangguoColors.EmeraldDone,
                                    fontSize = 11.sp
                                )
                            }
                            if (fidelityReport.summary.isNotBlank()) {
                                Text(
                                    text = fidelityReport.summary,
                                    color = HuangguoColors.TextPrimary,
                                    fontSize = 11.sp
                                )
                            }
                            fidelityReport.suggestions.forEach { tip ->
                                Text(
                                    text = "• $tip",
                                    color = HuangguoColors.TextSecondary,
                                    fontSize = 11.sp
                                )
                            }
                            if (fidelityReport.missingDialogues.isNotEmpty()) {
                                val missingCount = fidelityReport.missingDialogues.size
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(HuangguoColors.SurfaceCard)
                                        .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(8.dp))
                                        .padding(horizontal = 8.dp, vertical = 6.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clickable { showMissingDialoguesPreview = !showMissingDialoguesPreview },
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = "遗漏对白预览（共 $missingCount 条）",
                                            color = HuangguoColors.WarningInk,
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.SemiBold
                                        )
                                        Text(
                                            text = if (showMissingDialoguesPreview) "收起 ▲" else "展开 ▼",
                                            color = HuangguoColors.SkyProcessing,
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.SemiBold
                                        )
                                    }
                                    if (showMissingDialoguesPreview) {
                                        fidelityReport.missingDialogues.take(5).forEachIndexed { idx, line ->
                                            Text(
                                                text = "${idx + 1}. $line",
                                                color = HuangguoColors.TextSecondary,
                                                fontSize = 11.sp,
                                                maxLines = 2,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                        if (missingCount > 5) {
                                            Text(
                                                text = "… 另有 ${missingCount - 5} 条遗漏对白",
                                                color = HuangguoColors.TextMuted,
                                                fontSize = 10.sp
                                            )
                                        }
                                    }
                                }
                            }
                            if (onAutoBindMissingCharacters != null || onRepairMissingDialogues != null) {
                                FlowRow(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(top = 4.dp),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    if (onAutoBindMissingCharacters != null) {
                                        ChipButton(
                                            label = "一键补绑角色（免费）",
                                            selected = fidelityReport.missingCharacterNames.isNotEmpty() || fidelityReport.missingCharacterIds.isNotEmpty(),
                                            enabled = true
                                        ) {
                                            onAutoBindMissingCharacters()
                                        }
                                    }
                                    if (onRepairMissingDialogues != null) {
                                        ChipButton(
                                            label = "AI 补齐遗漏对白",
                                            selected = fidelityReport.missingDialogues.isNotEmpty(),
                                            enabled = true
                                        ) {
                                            onRepairMissingDialogues()
                                        }
                                    }
                                }
                            }
                        }
                    }
                    if (showStoryMemoryEditor) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(HuangguoColors.InsetSurface)
                                .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(12.dp))
                                .padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = "跨章连贯记忆摘要（用于下一章续写与人物状态承接）",
                                color = HuangguoColors.TextPrimary,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                            OutlinedTextField(
                                value = storyMemoryDraft,
                                onValueChange = { storyMemoryDraft = it },
                                label = { Text("本章核心剧情与人物状态记忆") },
                                minLines = 2,
                                maxLines = 5,
                                colors = studioFieldColors(),
                                modifier = Modifier.fillMaxWidth()
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.End
                            ) {
                                ChipButton(
                                    label = if (isUpdatingStoryMemory) "保存记忆中..." else "保存跨章记忆",
                                    selected = true,
                                    enabled = !isUpdatingStoryMemory
                                ) {
                                    onUpdateEpisodeStoryMemory(currentEp.id, storyMemoryDraft.trim())
                                }
                            }
                        }
                    }
                }
            }
        }

        item(key = "project_glossary_card") {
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
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { showGlossaryCard = !showGlossaryCard },
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                        Text(
                            text = "读音词典 & 全局负向词",
                            color = HuangguoColors.TextPrimary,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold
                        )
                        val ruleCount = projectGlossary?.pronunciationMap?.size ?: 0
                        Text(
                            text = "多音字纠偏（已配 $ruleCount 条）· 全局负向词 · 统一片头片尾",
                            color = HuangguoColors.TextMuted,
                            fontSize = 11.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    ChipButton(
                        label = if (showGlossaryCard) "收起配置" else "展开配置",
                        selected = showGlossaryCard
                    ) {
                        showGlossaryCard = !showGlossaryCard
                    }
                }
                if (showGlossaryCard) {
                    OutlinedTextField(
                        value = pronunciationDraft,
                        onValueChange = { pronunciationDraft = it },
                        label = { Text("读音词典（每行 词=读音，如 重楼=崇楼）") },
                        minLines = 2,
                        maxLines = 5,
                        colors = studioFieldColors(),
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = negativePromptDraft,
                        onValueChange = { negativePromptDraft = it },
                        label = { Text("全局负向词 (Negative Prompt)") },
                        minLines = 2,
                        maxLines = 4,
                        colors = studioFieldColors(),
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = introVideoPathDraft,
                        onValueChange = { introVideoPathDraft = it },
                        label = { Text("统一片头视频路径 (选填)") },
                        singleLine = true,
                        colors = studioFieldColors(),
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = outroVideoPathDraft,
                        onValueChange = { outroVideoPathDraft = it },
                        label = { Text("统一片尾视频路径 (选填)") },
                        singleLine = true,
                        colors = studioFieldColors(),
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End
                    ) {
                        ChipButton(
                            label = if (isSavingGlossary) "保存中..." else "保存词典与负向词",
                            selected = true,
                            enabled = !isSavingGlossary
                        ) {
                            val parsedMap = linkedMapOf<String, String>()
                            pronunciationDraft.lineSequence().forEach { rawLine ->
                                val line = rawLine.trim()
                                val sepIdx = line.indexOf('=').takeIf { it >= 0 } ?: line.indexOf('＝')
                                if (sepIdx > 0 && sepIdx < line.lastIndex) {
                                    val key = line.substring(0, sepIdx).trim()
                                    val value = line.substring(sepIdx + 1).trim()
                                    if (key.isNotEmpty() && value.isNotEmpty()) {
                                        parsedMap[key] = value
                                    }
                                }
                            }
                            onSaveProjectGlossary(
                                ProjectGlossaryConfig(
                                    pronunciationMap = parsedMap,
                                    customNegativePrompt = negativePromptDraft.trim(),
                                    introVideoPath = introVideoPathDraft.trim(),
                                    outroVideoPath = outroVideoPathDraft.trim()
                                )
                            )
                        }
                    }
                }
            }
        }

        item {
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
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(HuangguoColors.SurfaceDark)
                            .border(1.dp, HuangguoColors.MangoGold.copy(alpha = 0.4f), RoundedCornerShape(12.dp))
                            .padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedTextField(
                            value = longNovelText,
                            onValueChange = { longNovelText = it },
                            label = { Text("粘贴小说或长剧本正文") },
                            minLines = 4,
                            colors = studioFieldColors(),
                            modifier = Modifier.fillMaxWidth()
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("拆分集数：${splitEpisodeCount}集", color = HuangguoColors.TextSecondary, fontSize = 12.sp)
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                listOf(2, 3, 5).forEach { count ->
                                    ChipButton(
                                        label = "${count}集",
                                        selected = splitEpisodeCount == count,
                                        enabled = !isImportingNovel
                                    ) { splitEpisodeCount = count }
                                }
                            }
                        }
                        MangoGradientButton(
                            text = if (isImportingNovel) "正在拆分为多集..." else "一键拆分为多集",
                            enabled = !isImportingNovel && longNovelText.isNotBlank(),
                            onClick = { onImportNovelSplit(longNovelText, splitEpisodeCount) },
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
                if (isNovelMode) {
                    Text(
                        text = "网文拆解模式：将自动提取角色库、场景库、黄金 3 秒钩子与卡点断章，建议粘贴章节正文。",
                        color = HuangguoColors.WarningInk,
                        fontSize = 11.sp
                    )
                }
                OutlinedTextField(
                    value = premise,
                    onValueChange = { premise = it },
                    label = {
                        Text(
                            if (isNovelMode) {
                                "粘贴网文/小说章节正文（按原著忠实拆解为 16:9 影视分镜）"
                            } else {
                                "输入故事核心爽点 / 反转设定"
                            }
                        )
                    },
                    minLines = if (isNovelMode) 6 else 3,
                    colors = studioFieldColors(),
                    modifier = Modifier.fillMaxWidth()
                )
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
                MangoGradientButton(
                    text = if (isGenerating) "正在生成分镜..." else "AI 一键拆解剧本与分镜",
                    enabled = !isGenerating,
                    onClick = {
                        onGenerate(premise, epCount, shotsPerEp)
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

        item(key = "audio_first_chapter_split_card") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(HuangguoColors.SurfaceCard)
                    .border(
                        1.dp,
                        if (showAudioFirstPanel) HuangguoColors.MangoGold.copy(alpha = 0.55f) else HuangguoColors.BorderSubtle,
                        RoundedCornerShape(16.dp)
                    )
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { showAudioFirstPanel = !showAudioFirstPanel },
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                        Text(
                            text = "有声书自动切镜 (Audio-First)",
                            color = HuangguoColors.TextPrimary,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "选取音频或粘贴 SRT/LRC 字幕，自动按停顿与节奏切镜建章",
                            color = HuangguoColors.TextMuted,
                            fontSize = 11.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Text(
                        text = if (showAudioFirstPanel) "收起" else "展开",
                        color = HuangguoColors.MangoGold,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
                if (showAudioFirstPanel) {
                    OutlinedTextField(
                        value = audioFirstTitle,
                        onValueChange = { audioFirstTitle = it },
                        label = { Text("章节标题（可选）") },
                        singleLine = true,
                        colors = studioFieldColors(),
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        ChipButton(
                            label = if (isCopyingAudioFirst) "读取音频中..." else "选取本地音频",
                            selected = audioFirstFile != null,
                            enabled = !isCopyingAudioFirst && !isImportingAudioFirst
                        ) {
                            audioFirstPicker.launch("audio/*")
                        }
                        Text(
                            text = if (audioFirstFileName.isNotBlank()) "已选：$audioFirstFileName" else "未选择音频（可仅粘贴字幕）",
                            color = if (audioFirstFileName.isNotBlank()) HuangguoColors.EmeraldDone else HuangguoColors.TextMuted,
                            fontSize = 11.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        if (audioFirstFile != null) {
                            Text(
                                text = "清除",
                                color = HuangguoColors.TextMuted,
                                fontSize = 11.sp,
                                modifier = Modifier.clickable {
                                    audioFirstFile = null
                                    audioFirstFileName = ""
                                }
                            )
                        }
                    }
                    OutlinedTextField(
                        value = audioFirstSubtitleText,
                        onValueChange = { audioFirstSubtitleText = it },
                        label = { Text("SRT/LRC 字幕粘贴（可选，留空按 WAV 静音能量自动切镜）") },
                        minLines = 3,
                        maxLines = 6,
                        colors = studioFieldColors(),
                        modifier = Modifier.fillMaxWidth()
                    )
                    MangoGradientButton(
                        text = if (isImportingAudioFirst) "切镜建章中..." else "开始切镜建章",
                        enabled = !isImportingAudioFirst && !isCopyingAudioFirst && (audioFirstFile != null || audioFirstSubtitleText.isNotBlank()),
                        onClick = {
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
                                    audioFirstFile = null
                                    audioFirstFileName = ""
                                }
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        }

        item(key = "project_style_controls_card") {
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
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { showStyleControlsCard = !showStyleControlsCard },
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                        Text(
                            text = "风格情绪板 & 全局种子",
                            color = HuangguoColors.TextPrimary,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold
                        )
                        val seedLabel = styleControls.globalSeed?.toString() ?: "随机"
                        val moodLabel = if (styleControls.moodboardUrl.isNotBlank() || styleControls.moodboardLocalPath.isNotBlank()) "已配置情绪板" else "未配置情绪板"
                        Text(
                            text = "$moodLabel · 全局 Seed：$seedLabel",
                            color = HuangguoColors.TextMuted,
                            fontSize = 11.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    ChipButton(
                        label = if (showStyleControlsCard) "收起" else "展开",
                        selected = showStyleControlsCard
                    ) {
                        showStyleControlsCard = !showStyleControlsCard
                    }
                }
                if (showStyleControlsCard) {
                    OutlinedTextField(
                        value = moodboardUrlDraft,
                        onValueChange = { moodboardUrlDraft = it },
                        label = { Text("风格情绪板图片 URL (选填)") },
                        singleLine = true,
                        colors = studioFieldColors(),
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = moodboardLocalPathDraft,
                        onValueChange = { moodboardLocalPathDraft = it },
                        label = { Text("风格情绪板本地路径 (选填)") },
                        singleLine = true,
                        colors = studioFieldColors(),
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = globalSeedDraft,
                        onValueChange = { globalSeedDraft = it },
                        label = { Text("全局数字 Seed（留空表示随机）") },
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
                            enabled = !isSavingStyleControls,
                            onClick = {
                                moodboardUrlDraft = ""
                                moodboardLocalPathDraft = ""
                                globalSeedDraft = ""
                            }
                        ) {
                            Text("清空", color = HuangguoColors.TextSecondary, fontSize = 12.sp)
                        }
                        Spacer(modifier = Modifier.width(6.dp))
                        ChipButton(
                            label = if (isSavingStyleControls) "保存中..." else "保存风格锚定",
                            selected = true,
                            enabled = !isSavingStyleControls
                        ) {
                            val trimmedSeed = globalSeedDraft.trim()
                            val parsedSeed = if (trimmedSeed.isEmpty()) {
                                null
                            } else {
                                trimmedSeed.toLongOrNull()
                            }
                            if (trimmedSeed.isNotEmpty() && parsedSeed == null) {
                                onStatusMessage("全局 Seed 必须为纯数字，或留空表示随机")
                            } else {
                                onSaveStyleControls(
                                    moodboardLocalPathDraft.trim(),
                                    moodboardUrlDraft.trim(),
                                    parsedSeed
                                )
                            }
                        }
                    }
                }
            }
        }

        item(key = "project_style_template_library_entry") {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(HuangguoColors.SurfaceCard)
                    .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(14.dp))
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                    Text(
                        text = "项目风格模板库",
                        color = HuangguoColors.TextPrimary,
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = if (availableTemplates.isNotEmpty()) {
                            "共 ${availableTemplates.size} 套内置/自定义模板，可一键套用或导出当前项目配置"
                        } else {
                            "一键套用风格模板或将当前项目配置导出为复用模板"
                        },
                        color = HuangguoColors.TextMuted,
                        fontSize = 11.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                ChipButton(
                    label = when {
                        isApplyingStyleTemplate -> "套用中..."
                        isExportingStyleTemplate -> "导出中..."
                        else -> "项目风格模板库"
                    },
                    selected = true,
                    enabled = !isApplyingStyleTemplate && !isExportingStyleTemplate
                ) {
                    showStyleTemplateDialog = true
                }
            }
        }

        item {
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
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(HuangguoColors.SurfaceCard)
                        .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(14.dp))
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = "勾选需要删除的章节（已选 ${selectedDeleteEpIds.size}/${episodes.size} 章）",
                        color = HuangguoColors.TextSecondary,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        episodes.forEach { ep ->
                            val checked = ep.id in selectedDeleteEpIds
                            ChipButton(
                                label = if (checked) "✓ 第${ep.episodeNumber}章 ${ep.title}" else "第${ep.episodeNumber}章 ${ep.title}",
                                selected = checked,
                                enabled = !isBatchDeletingEpisodes
                            ) {
                                selectedDeleteEpIds = if (checked) {
                                    selectedDeleteEpIds - ep.id
                                } else {
                                    selectedDeleteEpIds + ep.id
                                }
                            }
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (onEnqueueBackgroundBatchAdapt != null) {
                            ChipButton(
                                label = "后台队列批量拆解",
                                selected = selectedDeleteEpIds.isNotEmpty(),
                                enabled = selectedDeleteEpIds.isNotEmpty() && !isBatchDeletingEpisodes
                            ) {
                                val ids = selectedDeleteEpIds.toList()
                                selectedDeleteEpIds = emptySet()
                                onEnqueueBackgroundBatchAdapt(ids, faithfulTargetShots)
                            }
                        }
                        ChipButton(
                            label = if (isBatchDeletingEpisodes) "删除中..." else "批量删除所选章节",
                            selected = selectedDeleteEpIds.isNotEmpty(),
                            enabled = selectedDeleteEpIds.isNotEmpty() && !isBatchDeletingEpisodes
                        ) {
                            val ids = selectedDeleteEpIds.toList()
                            selectedDeleteEpIds = emptySet()
                            onBatchDeleteEpisodes(ids)
                        }
                    }
                }
            }
        }

        itemsIndexed(episodes, key = { _, ep -> ep.id }) { epIndex, ep ->
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(HuangguoColors.SurfaceCard)
                    .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(14.dp))
                    .clickable { onJumpToStoryboard(ep.id) }
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = ep.title,
                        color = HuangguoColors.MangoGold,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.weight(1f)
                    )
                    if (onMoveEpisode != null && episodes.size > 1) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(end = 8.dp)
                        ) {
                            ChipButton(
                                label = "↑",
                                selected = false,
                                enabled = epIndex > 0
                            ) {
                                onMoveEpisode(epIndex, epIndex - 1)
                            }
                            ChipButton(
                                label = "↓",
                                selected = false,
                                enabled = epIndex < episodes.lastIndex
                            ) {
                                onMoveEpisode(epIndex, epIndex + 1)
                            }
                        }
                    }
                    Text(
                        text = "去生成分镜 >",
                        color = HuangguoColors.SkyProcessing,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
                Text(text = ep.synopsis, color = HuangguoColors.TextSecondary, fontSize = 12.sp)
                if (ep.hookEnding.isNotBlank()) {
                    Text(
                        text = "卡点悬念：${ep.hookEnding}",
                        color = HuangguoColors.WarningInk,
                        fontSize = 11.sp
                    )
                }
            }
        }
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

private val NARRATOR_VOICE_PRESETS = listOf(
    "zh_male_calm" to "沉稳男声",
    "zh_female_warm" to "温润女声",
    "zh_male_magnetic" to "磁性解说",
    "zh_female_dramatic" to "悬疑女声"
)
