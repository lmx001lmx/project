package com.huangguo.drama.ui.workbench

import com.huangguo.drama.domain.model.ComicAspectRatio

import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.huangguo.drama.data.ProjectGlossaryConfig
import com.huangguo.drama.data.ProjectStyleControls
import com.huangguo.drama.data.local.EpisodeShotProgressRow
import com.huangguo.drama.data.remote.PreflightCheckItem
import com.huangguo.drama.domain.NovelFidelityReport
import com.huangguo.drama.domain.ProductionCostEstimate
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.Episode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

@Composable
internal fun ScriptAndAiSplitTab(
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
    onMoveEpisode: ((fromIndex: Int, toIndex: Int) -> Unit)? = null,
    onUpdateProjectSettings: suspend (String, String, String) -> Unit = { _, _, _ -> }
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
    val activeAspectRatio = ComicAspectRatio.fromRatio(project.aspectRatio)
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
    val exportedEpisodeCount = episodes.count { it.exportedComicPath.isNotBlank() }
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
                    val mime = context.contentResolver.getType(uri)
                        .orEmpty()
                        .substringBefore(';')
                        .trim()
                        .lowercase(Locale.US)
                    val nameHint = displayName.ifBlank { uri.lastPathSegment.orEmpty() }.lowercase(Locale.US)
                    val ext = when {
                        nameHint.endsWith(".docx") ||
                            mime == "application/vnd.openxmlformats-officedocument.wordprocessingml.document" ||
                            mime.contains("wordprocessingml.document") -> "docx"
                        nameHint.endsWith(".epub") ||
                            mime == "application/epub+zip" ||
                            mime.contains("epub") -> "epub"
                        nameHint.endsWith(".md") ||
                            nameHint.endsWith(".markdown") ||
                            mime in setOf("text/markdown", "text/x-markdown") ||
                            mime.contains("markdown") -> "md"
                        nameHint.endsWith(".txt") ||
                            mime == "text/plain" ||
                            mime.contains("text/plain") -> "txt"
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
                onAdaptChapterFaithfully = onAdaptChapterFaithfully,
                onBatchAdaptChaptersFaithfully = onBatchAdaptChaptersFaithfully,
                onEnqueueBackgroundBatchAdapt = onEnqueueBackgroundBatchAdapt,
                onImportStoryboardMarkdown = onImportStoryboardMarkdown,
                onEnqueueAutoProduceProject = onEnqueueAutoProduceProject
            )
        }

        item(key = "ai_script_split_card") {
            val hasCurrentNovelSource = currentEp != null && currentEp.sourceNovelText.isNotBlank()
            val hasAnyNovelSource = episodes.any { it.sourceNovelText.isNotBlank() }
            ScriptAiOutlineCard(
                visualStyle = project.visualStyle,
                isGenerating = isGenerating,
                isContinuingNext = isContinuingNext,
                isAdaptingFaithfully = isAdaptingFaithfully,
                isBatchAdaptingFaithfully = isBatchAdaptingFaithfully,
                isImportingNovel = isImportingNovel,
                premise = premise,
                onPremiseChange = { premise = it },
                isNovelMode = isNovelMode,
                onNovelModeChange = { isNovelMode = it },
                showNovelSplitPanel = showNovelSplitPanel,
                onToggleNovelSplitPanel = { showNovelSplitPanel = !showNovelSplitPanel },
                longNovelText = longNovelText,
                onLongNovelTextChange = { longNovelText = it },
                splitEpisodeCount = splitEpisodeCount,
                onSplitEpisodeCountChange = { splitEpisodeCount = it },
                epCount = epCount,
                onEpCountChange = { epCount = it },
                shotsPerEp = shotsPerEp,
                onShotsPerEpChange = { shotsPerEp = it },
                faithfulTargetShots = faithfulTargetShots,
                hasCurrentNovelSource = hasCurrentNovelSource,
                hasAnyNovelSource = hasAnyNovelSource,
                currentEpisodeId = currentEp?.id,
                onApplyLiveActionPreset = onApplyLiveActionPreset,
                onImportNovelSplit = onImportNovelSplit,
                onAdaptChapterFaithfully = onAdaptChapterFaithfully,
                onBatchAdaptChaptersFaithfully = onBatchAdaptChaptersFaithfully,
                onGenerate = onGenerate
            )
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

        scriptEpisodesSection(
            episodes = episodes,
            filteredEpisodes = filteredEpisodes,
            unadaptedEpisodeIds = unadaptedEpisodeIds,
            chapterFidelityFilter = chapterFidelityFilter,
            fidelityReportsByEpisode = fidelityReportsByEpisode,
            episodeProgressById = episodeProgressById,
            showBatchManageEpisodes = showBatchManageEpisodes,
            onToggleBatchManageEpisodes = {
                showBatchManageEpisodes = !showBatchManageEpisodes
                if (!showBatchManageEpisodes) selectedDeleteEpIds = emptySet()
            },
            selectedDeleteEpIds = selectedDeleteEpIds,
            onToggleSelectEpisode = { epId ->
                selectedDeleteEpIds = if (epId in selectedDeleteEpIds) {
                    selectedDeleteEpIds - epId
                } else {
                    selectedDeleteEpIds + epId
                }
            },
            onClearSelection = { selectedDeleteEpIds = emptySet() },
            isBatchDeletingEpisodes = isBatchDeletingEpisodes,
            faithfulTargetShots = faithfulTargetShots,
            onEnqueueBackgroundBatchAdapt = onEnqueueBackgroundBatchAdapt,
            onBatchDeleteEpisodes = onBatchDeleteEpisodes,
            isContinuingNext = isContinuingNext,
            isGenerating = isGenerating,
            onContinueNext = onContinueNext,
            onSelectFidelityFilter = { chapterFidelityFilter = it },
            onJumpToStoryboard = onJumpToStoryboard,
            onMoveEpisode = onMoveEpisode
        )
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
