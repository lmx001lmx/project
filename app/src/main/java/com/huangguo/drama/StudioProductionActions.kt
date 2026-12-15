package com.huangguo.drama

import android.content.Context
import android.widget.Toast
import com.huangguo.drama.data.ContinuityCategory
import com.huangguo.drama.data.ContinuityEntry
import com.huangguo.drama.data.ContinuityStateStore
import com.huangguo.drama.data.DramaRepository
import com.huangguo.drama.data.PresetCategory
import com.huangguo.drama.data.ProjectTemplateManager
import com.huangguo.drama.data.PromptPreset
import com.huangguo.drama.data.StoryboardUndoRedoManager
import com.huangguo.drama.data.UndoRedoState
import com.huangguo.drama.data.analyzeEpisodePacing
import com.huangguo.drama.data.applyProjectStyleTemplate
import com.huangguo.drama.data.applyPromptPresetToEpisodeShots
import com.huangguo.drama.data.autoCastProjectVoices
import com.huangguo.drama.data.autoOptimizeEpisodePacing
import com.huangguo.drama.data.autoSanitizeEpisodePrompts
import com.huangguo.drama.data.buildProjectPublishPackage
import com.huangguo.drama.data.cleanupObsoleteShotTakes
import com.huangguo.drama.data.continuityStore
import com.huangguo.drama.data.exportCurrentProjectAsTemplate
import com.huangguo.drama.data.exportEpisodeAssSubtitles
import com.huangguo.drama.data.exportEpisodeFcpXmlBundle
import com.huangguo.drama.data.exportEpisodeStoryboardPdfBundle
import com.huangguo.drama.data.exportProjectFcpXmlBundle
import com.huangguo.drama.data.lintEpisodePrompts
import com.huangguo.drama.data.listShotTakeCandidates
import com.huangguo.drama.data.local.toDomain
import com.huangguo.drama.data.presetStore
import com.huangguo.drama.data.selectPublishSubtitles
import com.huangguo.drama.data.selectShotFinalTake
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.media.AssStyleConfig
import com.huangguo.drama.media.CoverAspectPreset
import com.huangguo.drama.media.PublishPlatformPreset
import com.huangguo.drama.media.SubtitleBurnInConfig
import com.huangguo.drama.ui.workbench.ContinuityCategoryUi
import com.huangguo.drama.ui.workbench.ContinuityStateUiItem
import com.huangguo.drama.ui.workbench.ProjectStudioWave3Actions
import com.huangguo.drama.ui.workbench.PromptPresetUiItem
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

internal fun buildStudioWave3Actions(
    projectId: String,
    repository: DramaRepository,
    context: Context,
    eps: List<Episode>,
    chars: List<CharacterAsset>,
    shots: List<StoryboardShot>,
    undoRedoManager: StoryboardUndoRedoManager,
    undoRedoState: UndoRedoState,
    wave3ContinuityItems: List<ContinuityStateUiItem>,
    wave3ContinuityWarningCount: Int,
    wave3ContinuityWarningSummary: String,
    wave3PromptPresets: List<PromptPresetUiItem>,
    wave3CharAnalyticsSummary: String,
    availableStyleTemplates: List<Pair<String, String>>,
    selectedPublishPlatform: PublishPlatformPreset,
    onSelectPublishPlatform: (PublishPlatformPreset) -> Unit,
    onWave3Refresh: () -> Unit,
    onTemplateRefresh: () -> Unit,
    onUndoStateBump: () -> Unit,
    wave5PromptLintSummary: String,
    wave5PromptRiskyCount: Int,
    wave5PromptHighRiskCount: Int,
    wave5PacingScore: Int?,
    wave5PacingSummary: String,
    onUpdatePromptLint: (String, Int, Int) -> Unit,
    onUpdatePacing: (Int?, String) -> Unit,
    finishingSubtitleConfig: SubtitleBurnInConfig = SubtitleBurnInConfig(),
    preferredCoverAspect: CoverAspectPreset? = null,
    beginAnalysis: (String, String) -> (() -> Unit) = { _, _ -> {} }
): ProjectStudioWave3Actions {
    return ProjectStudioWave3Actions(
        continuityStates = wave3ContinuityItems,
        continuityWarningsCount = wave3ContinuityWarningCount,
        continuityWarningSummary = wave3ContinuityWarningSummary,
        onAddContinuityState = { projId, epId, catUi, subject, desc ->
            try {
                val epIdx = eps.firstOrNull { it.id == epId }?.episodeNumber ?: error("章节不存在")
                val mappedCat = mapContinuityCategoryFromUi(catUi)
                withContext(Dispatchers.IO) {
                    repository.continuityStore(File(context.filesDir, ContinuityStateStore.DEFAULT_SUBDIR)).upsertEntry(
                        ContinuityEntry(
                            id = "cont_${java.util.UUID.randomUUID()}",
                            projectId = projId,
                            category = mappedCat,
                            subjectName = subject.trim(),
                            description = desc.trim(),
                            startEpisodeIndex = epIdx
                        )
                    )
                }
                onWave3Refresh()
                Result.success(Unit)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
        },
        onDeleteContinuityState = { stateId ->
            try {
                withContext(Dispatchers.IO) {
                    repository.continuityStore(File(context.filesDir, ContinuityStateStore.DEFAULT_SUBDIR)).deleteEntry(projectId, stateId)
                }
                onWave3Refresh()
                Result.success(Unit)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
        },
        onAutoExtractContinuity = { projId, epId ->
            try {
                val ep = eps.firstOrNull { it.id == epId } ?: error("章节不存在")
                val count = withContext(Dispatchers.IO) {
                    val cStore = repository.continuityStore(File(context.filesDir, ContinuityStateStore.DEFAULT_SUBDIR))
                    val candidates = cStore.extractRuleBasedCandidates(
                        projectId = projId,
                        episodeIndex = ep.episodeNumber,
                        chapterText = ep.sourceNovelText.ifBlank { ep.synopsis },
                        characterNames = chars.map { it.name }
                    )
                    cStore.upsertEntriesBatch(candidates)
                    candidates.size
                }
                onWave3Refresh()
                Result.success(count)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
        },
        promptPresets = wave3PromptPresets,
        onApplyPresetToShot = { shotId, presetUi ->
            try {
                val shot = shots.firstOrNull { it.id == shotId }
                    ?: error("未找到指定分镜")
                val pStore = repository.presetStore(context.filesDir)
                val preset = withContext(Dispatchers.IO) { pStore.getPresetById(presetUi.id) } ?: PromptPreset(
                    id = presetUi.id,
                    name = presetUi.name,
                    category = PresetCategory.CUSTOM,
                    lensSpec = presetUi.cameraSpec,
                    lightingSpec = "",
                    colorGradeSpec = "",
                    promptSuffix = presetUi.promptSnippet
                )
                val isLocked = repository.isShotLocked(shotId)
                if (isLocked) {
                    error("该分镜已定稿锁定，请先解锁后再套用预设")
                }
                val updated = pStore.applyPresetToShot(shot, preset, isLocked = false)
                val (beforeShots, saved, afterShots) = repository.captureShotEdit(shot.episodeId) {
                    check(repository.dao.getShot(shot.id)?.toDomain() == shot) { "分镜已变化，请刷新后再套用预设" }
                    repository.saveShotEditableFields(updated) ?: error("分镜已删除，无法保存预设")
                }
                if (beforeShots != afterShots) {
                    undoRedoManager.recordEdit(
                        episodeId = shot.episodeId,
                        label = "套用预设「${preset.name}」",
                        beforeShots = beforeShots,
                        afterShots = afterShots
                    )
                    onUndoStateBump()
                }
                Result.success(saved)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
        },
        onApplyPresetToEpisode = { epId, presetUi ->
            try {
                val pStore = repository.presetStore(context.filesDir)
                val preset = withContext(Dispatchers.IO) { pStore.getPresetById(presetUi.id) } ?: PromptPreset(
                    id = presetUi.id,
                    name = presetUi.name,
                    category = PresetCategory.CUSTOM,
                    lensSpec = presetUi.cameraSpec,
                    lightingSpec = "",
                    colorGradeSpec = "",
                    promptSuffix = presetUi.promptSnippet
                )
                val count = repository.applyPromptPresetToEpisodeShots(projectId, epId, preset) { step ->
                    undoRedoManager.recordEdit(step)
                    onUndoStateBump()
                }
                Result.success(count)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
        },
        onSaveCustomPresetFromShot = { _, name, _, snippet ->
            try {
                val preset = PromptPreset(
                        id = "custom_${java.util.UUID.randomUUID()}",
                        name = name.trim(),
                        category = PresetCategory.CUSTOM,
                        lensSpec = "自定义",
                        lightingSpec = "",
                        colorGradeSpec = "",
                        promptSuffix = snippet.trim(),
                        isBuiltIn = false
                    )
                val saved = withContext(Dispatchers.IO) { repository.presetStore(context.filesDir).saveCustomPreset(preset) }
                onWave3Refresh()
                Result.success(
                    PromptPresetUiItem(
                        id = saved.id,
                        name = saved.name,
                        category = saved.category.label,
                        promptSnippet = saved.promptSuffix,
                        cameraSpec = saved.lensSpec,
                        isBuiltIn = false
                    )
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
        },
        onDeleteCustomPreset = { presetId ->
            try {
                val deleted = withContext(Dispatchers.IO) { repository.presetStore(context.filesDir).deleteCustomPreset(presetId) }
                if (deleted) onWave3Refresh()
                Result.success(deleted)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
        },
        onLoadShotTakes = { shotId ->
            repository.listShotTakeCandidates(shotId)
        },
        onSelectFinalTake = { shotId, takeId ->
            try {
                check(repository.selectShotFinalTake(shotId, takeId)) { "未能切换定稿 Take" }
                Result.success(Unit)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
        },
        onCleanupObsoleteTakes = { shotId, keepTakeId ->
            try {
                Result.success(repository.cleanupObsoleteShotTakes(shotId, keepTakeId))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
        },
        onExportFcpXml = { epId ->
            try {
                val exportDir = File(context.filesDir, "exports").apply { mkdirs() }
                val out = File(exportDir, "fcpxml_${epId}.fcpxml")
                Result.success(repository.exportEpisodeFcpXmlBundle(projectId, epId, out).xmlFile)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
        },
        onExportProjectFcpXml = { projId ->
            try {
                val exportDir = File(context.filesDir, "exports").apply { mkdirs() }
                val out = File(exportDir, "fcpxml_project_${projId}.fcpxml")
                val res = repository.exportProjectFcpXmlBundle(projId, out)
                Result.success(res.xmlFile.absolutePath)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
        },
        onExportAssSubtitles = { epId ->
            try {
                val exportDir = File(context.filesDir, "exports").apply { mkdirs() }
                val out = File(exportDir, "subtitles_${epId}.ass")
                val assConfig = AssStyleConfig.fromBurnInConfig(AssStyleConfig(), finishingSubtitleConfig)
                Result.success(repository.exportEpisodeAssSubtitles(projectId, epId, out, config = assConfig))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
        },
        onGeneratePublishPack = { projId, epId ->
            runCatchingCancellable { withContext(Dispatchers.IO) {
                val exportDir = File(context.filesDir, "exports/publish_${epId}").apply { mkdirs() }
                val ep = eps.firstOrNull { it.id == epId }
                val videoFile = ep?.exportedVideoPath?.takeIf { it.isNotBlank() }?.let { File(it) }?.takeIf { it.exists() }
                val ratios = selectedPublishPlatform.coverAspectRatio.split('/').map { it.trim() }
                val candidates = CoverAspectPreset.entries.map { it.ratio }
                val supported = if ("ORIGINAL" in ratios) candidates else ratios.filter { it in candidates }
                val coverFile = supported.sortedByDescending { it == preferredCoverAspect?.ratio }.firstNotNullOfOrNull { ratio ->
                    com.huangguo.drama.data.episodeCoverFile(repository.exportsDir, projId, epId, ratio)
                        .takeIf { it.isFile && it.canRead() && it.length() > 0L }
                } ?: error("请先生成本集 ${supported.joinToString(" 或 ")} 封面")
                val (subtitleFiles, skipped) = selectPublishSubtitles(
                    repository.findEpisodeSubtitleFiles(projId, epId), requireNotNull(ep) { "剧集不存在" }.exportedAt
                )
                if (skipped.isNotEmpty()) withContext(Dispatchers.Main) {
                    Toast.makeText(context, "已跳过过期字幕，需随包交付请重新导出：${skipped.joinToString { it.name }}", Toast.LENGTH_LONG).show()
                }
                val res = repository.buildProjectPublishPackage(
                    projectId = projId,
                    platform = selectedPublishPlatform,
                    videoFile = videoFile,
                    coverFile = coverFile,
                    subtitleFiles = subtitleFiles,
                    outputRootDir = exportDir,
                    episodeId = epId
                )
                res.zipFile ?: res.packageDir
            } }
        },
        onExportStoryboardPdf = { epId ->
            try {
                val exportDir = File(context.filesDir, "exports").apply { mkdirs() }
                val out = File(exportDir, "storyboard_${epId}.pdf")
                Result.success(repository.exportEpisodeStoryboardPdfBundle(projectId, epId, out).pdfFile)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
        },
        onAutoCastVoices = { projId ->
            try {
                Result.success(repository.autoCastProjectVoices(projId).assignedCount)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
        },
        characterAnalyticsSummary = wave3CharAnalyticsSummary,
        availableTemplates = availableStyleTemplates,
        onApplyStyleTemplate = { projId, templateId ->
            try {
                val templatesDir = File(context.filesDir, "templates")
                val allTemplates = ProjectTemplateManager.builtInTemplates() +
                    ProjectTemplateManager.listSavedTemplates(templatesDir)
                val matched = allTemplates.firstOrNull { it.templateId == templateId }
                    ?: error("未找到指定风格模板: $templateId")
                val applied = repository.applyProjectStyleTemplate(
                    projectId = projId,
                    template = matched,
                    baseDir = context.filesDir
                )
                check(applied) { "套用风格模板失败" }
                onWave3Refresh()
                Result.success("已套用风格模板「${matched.name}」")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
        },
        onExportCurrentTemplate = { projId, templateName ->
            try {
                val templatesDir = File(context.filesDir, "templates").apply { mkdirs() }
                val outFile = repository.exportCurrentProjectAsTemplate(
                    projectId = projId,
                    templateName = templateName,
                    templatesDir = templatesDir,
                    baseDir = context.filesDir
                )
                onTemplateRefresh()
                Result.success(outFile)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
        },
        selectedPublishPlatform = selectedPublishPlatform,
        onSelectPublishPlatform = { preset ->
            onSelectPublishPlatform(preset)
        },
        canUndo = undoRedoState.canUndo,
        canRedo = undoRedoState.canRedo,
        undoCount = undoRedoState.undoCount,
        redoCount = undoRedoState.redoCount,
        nextUndoLabel = undoRedoState.nextUndoLabel,
        nextRedoLabel = undoRedoState.nextRedoLabel,
        onUndoShotEdit = { epId ->
            try {
                val step = undoRedoManager.peekUndo(epId)
                if (step == null) {
                    Result.failure(IllegalStateException("当前无可撤销的分镜编辑"))
                } else {
                    val current = repository.observeEpisodeShots(epId).first().sortedBy { it.shotIndex }
                    if (current != step.afterShots) {
                        undoRedoManager.clearEpisode(epId)
                        Result.failure(IllegalStateException("章节或分镜已发生其他变化，旧撤销记录已清除"))
                    } else {
                        repository.replaceEpisodeShotsAtomically(epId, step.beforeShots, expectedShots = step.afterShots)
                        val saved = repository.observeEpisodeShots(epId).first().sortedBy { it.shotIndex }
                        if (saved != step.beforeShots || undoRedoManager.commitUndo(epId, step) == null) {
                            undoRedoManager.clearEpisode(epId)
                            Result.failure(IllegalStateException("撤销结果与数据库保存内容不一致，旧历史已清除"))
                        } else {
                            onUndoStateBump()
                            Result.success("已撤销：${step.label}")
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
        },
        onRedoShotEdit = { epId ->
            try {
                val step = undoRedoManager.peekRedo(epId)
                if (step == null) {
                    Result.failure(IllegalStateException("当前无可重做的分镜编辑"))
                } else {
                    val current = repository.observeEpisodeShots(epId).first().sortedBy { it.shotIndex }
                    if (current != step.beforeShots) {
                        undoRedoManager.clearEpisode(epId)
                        Result.failure(IllegalStateException("章节或分镜已发生其他变化，旧重做记录已清除"))
                    } else {
                        repository.replaceEpisodeShotsAtomically(epId, step.afterShots, expectedShots = step.beforeShots)
                        val saved = repository.observeEpisodeShots(epId).first().sortedBy { it.shotIndex }
                        if (saved != step.afterShots || undoRedoManager.commitRedo(epId, step) == null) {
                            undoRedoManager.clearEpisode(epId)
                            Result.failure(IllegalStateException("重做结果与数据库保存内容不一致，旧历史已清除"))
                        } else {
                            onUndoStateBump()
                            Result.success("已重做：${step.label}")
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
        },
        promptLintSummary = wave5PromptLintSummary,
        promptRiskyShotCount = wave5PromptRiskyCount,
        promptHighRiskCount = wave5PromptHighRiskCount,
        pacingScore = wave5PacingScore,
        pacingSummary = wave5PacingSummary,
        onRunPromptLint = { epId ->
            try {
                val validate = beginAnalysis("lint", epId)
                val summary = repository.lintEpisodePrompts(epId)
                validate()
                onUpdatePromptLint(summary.summaryText, summary.riskyShotCount, summary.highRiskCount)
                Result.success(summary.summaryText)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
        },
        onAutoSanitizePrompts = { epId ->
            try {
                val validate = beginAnalysis("lint", epId)
                val count = repository.autoSanitizeEpisodePrompts(projectId, epId) { step ->
                    undoRedoManager.recordEdit(step)
                    onUndoStateBump()
                }
                val updatedSummary = repository.lintEpisodePrompts(epId)
                validate()
                onUpdatePromptLint(updatedSummary.summaryText, updatedSummary.riskyShotCount, updatedSummary.highRiskCount)
                Result.success(count)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
        },
        onAnalyzePacing = { epId ->
            try {
                val validate = beginAnalysis("pacing", epId)
                val report = repository.analyzeEpisodePacing(epId)
                validate()
                onUpdatePacing(report.rhythmScore, report.summaryText)
                Result.success(report.summaryText)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
        },
        onAutoOptimizePacing = { epId ->
            try {
                val validate = beginAnalysis("pacing", epId)
                val opt = repository.autoOptimizeEpisodePacing(projectId, epId) { step ->
                    undoRedoManager.recordEdit(step)
                    onUndoStateBump()
                }
                val updatedReport = repository.analyzeEpisodePacing(epId)
                validate()
                onUpdatePacing(updatedReport.rhythmScore, updatedReport.summaryText)
                Result.success(opt.modifiedCount)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
        }
    )
}

internal fun mapContinuityCategoryToUi(category: ContinuityCategory): ContinuityCategoryUi = when (category) {
    ContinuityCategory.COSTUME -> ContinuityCategoryUi.COSTUME
    ContinuityCategory.INJURY_MAKEUP -> ContinuityCategoryUi.INJURY
    ContinuityCategory.PROP -> ContinuityCategoryUi.PROP
    ContinuityCategory.WEATHER_TIME -> ContinuityCategoryUi.WEATHER
    ContinuityCategory.LOCATION_STATE,
    ContinuityCategory.AGE_STAGE -> ContinuityCategoryUi.OTHER
}

internal fun mapContinuityCategoryFromUi(categoryUi: ContinuityCategoryUi): ContinuityCategory = when (categoryUi) {
    ContinuityCategoryUi.COSTUME -> ContinuityCategory.COSTUME
    ContinuityCategoryUi.INJURY -> ContinuityCategory.INJURY_MAKEUP
    ContinuityCategoryUi.PROP -> ContinuityCategory.PROP
    ContinuityCategoryUi.WEATHER -> ContinuityCategory.WEATHER_TIME
    ContinuityCategoryUi.OTHER -> ContinuityCategory.LOCATION_STATE
}

internal fun formatPromptPresetCameraSpec(
    lensSpec: String,
    lightingSpec: String
): String = listOf(lensSpec.trim(), lightingSpec.trim())
    .filter { it.isNotBlank() }
    .joinToString(" · ")
