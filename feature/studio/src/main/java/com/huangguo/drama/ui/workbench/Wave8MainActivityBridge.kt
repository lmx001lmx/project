package com.huangguo.drama.ui.workbench

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import com.huangguo.drama.domain.ComicSearchPanel
import com.huangguo.drama.data.loadComicSearchPanels
import androidx.compose.runtime.remember
import com.huangguo.drama.data.DramaRepository
import com.huangguo.drama.data.DialogueProofreader
import com.huangguo.drama.data.ShotReviewNote
import com.huangguo.drama.data.acceptRelationshipProposal
import com.huangguo.drama.data.applyChapterOpeningContinuityChoice
import com.huangguo.drama.data.applyShotContinuityOverride
import com.huangguo.drama.data.applySilentBreathingTrim
import com.huangguo.drama.data.applySingleShotRewrite
import com.huangguo.drama.data.deleteWebtoonRelationshipCard
import com.huangguo.drama.data.dismissRelationshipProposal
import com.huangguo.drama.data.expandShotToSlowMotionBeats
import com.huangguo.drama.data.formatRelationshipCardsForPrompt
import com.huangguo.drama.data.getProjectWebtoonScriptState
import com.huangguo.drama.data.resolveShotRewriteModelContext
import com.huangguo.drama.data.loadCharacterContinuityProfiles
import com.huangguo.drama.data.loadSceneSpatialAnchors
import com.huangguo.drama.data.saveCharacterContinuityProfile
import com.huangguo.drama.data.saveSceneSpatialAnchor
import com.huangguo.drama.data.updateProjectAutoLockRelationships
import com.huangguo.drama.data.updateProjectTensionArcPreset
import com.huangguo.drama.data.upsertWebtoonRelationshipCard
import com.huangguo.drama.data.batchDeleteShots
import com.huangguo.drama.data.batchSetShotsLocked
import com.huangguo.drama.data.chapterImageModes
import com.huangguo.drama.data.loadEpisodeContinuityV2
import com.huangguo.drama.data.loadForeshadowings
import com.huangguo.drama.data.proofreadEpisodeDialogue
import com.huangguo.drama.data.removeShotContinuityOverride
import com.huangguo.drama.data.saveForeshadowing
import com.huangguo.drama.data.saveShotImageSettings
import com.huangguo.drama.data.selectChapterImageMode
import com.huangguo.drama.data.autoOptimizeChapterWebtoonRhythm
import com.huangguo.drama.data.loadChapterDirectionSettings
import com.huangguo.drama.data.restoreShotKeyframeVersion
import com.huangguo.drama.data.applyWebtoonPoseTemplate
import com.huangguo.drama.data.batchApplyShotDirection
import com.huangguo.drama.data.deleteWebtoonPoseTemplate
import com.huangguo.drama.data.listWebtoonPoseTemplates
import com.huangguo.drama.data.updateWebtoonPoseTemplateMeta
import com.huangguo.drama.data.ShotImageSettings
import com.huangguo.drama.data.WebtoonTensionArcPreset
import com.huangguo.drama.domain.model.WebtoonActionBeat
import com.huangguo.drama.domain.model.WebtoonCompositeLayout
import com.huangguo.drama.domain.model.WebtoonEyeLine
import com.huangguo.drama.domain.model.WebtoonGutterTransition
import com.huangguo.drama.domain.model.WebtoonCloudSafetyTier
import com.huangguo.drama.data.WebtoonMicroExpression
import com.huangguo.drama.data.DetailInsertFocus
import com.huangguo.drama.data.TwoShotSpatialAnchor
import com.huangguo.drama.data.TwoShotHeightContrast
import com.huangguo.drama.data.WardrobeDishevelment
import com.huangguo.drama.data.ShotPovMode
import com.huangguo.drama.data.quickUpdateShotWebtoonPreview
import com.huangguo.drama.data.saveShotAsWebtoonPoseTemplate
import com.huangguo.drama.data.selectChapterLightingPreset
import com.huangguo.drama.data.selectChapterImageProfile
import com.huangguo.drama.data.selectShotDirection
import com.huangguo.drama.data.selectShotImageMode
import com.huangguo.drama.data.selectShotImageProfile
import com.huangguo.drama.data.shotImageProfileId
import com.huangguo.drama.data.shotImageSummary
import com.huangguo.drama.data.solidifyArcBaselineFromEpisode
import com.huangguo.drama.data.local.ShotImageModel
import com.huangguo.drama.data.setChapterImagePrompt
import com.huangguo.drama.data.setChapterShotsLocked
import com.huangguo.drama.data.mergeAdjacentStoryboardShots
import com.huangguo.drama.data.remote.ShotRewriteContext
import com.huangguo.drama.data.remote.ShotRewriteProposal
import com.huangguo.drama.data.remote.SingleShotAiRewriter
import com.huangguo.drama.data.reorderStoryboardShot
import com.huangguo.drama.data.splitStoryboardShot
import com.huangguo.drama.data.withScriptBilling
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.LlmModelConfig
import com.huangguo.drama.domain.model.SceneAsset
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.runCatchingCancellable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 构建 Wave-8 工作室动作桥接包。
 * 抽离为独立顶层函数，避免 `MainActivity` 字节码膨胀触发 `MethodTooLargeException`。
 */
fun buildStudioWave8Actions(
    repo: DramaRepository,
    allShotsProvider: () -> List<StoryboardShot>,
    onOpenGlobalSearch: () -> Unit,
    onOpenSingleShotRewrite: (String) -> Unit,
    onOpenProjectModelRouting: (String) -> Unit = {},
    onLocksChanged: (Set<String>) -> Unit = {},
    shotModels: List<ShotImageModel> = emptyList(),
    onOpenModelHub: () -> Unit = {},
): StudioWave8Actions = StudioWave8Actions(
    onSplitShot = { shotId ->
        withContext(Dispatchers.IO) { repo.splitStoryboardShot(shotId) }
    },
    onMergeWithNextShot = { firstShotId, secondShotId ->
        withContext(Dispatchers.IO) { repo.mergeAdjacentStoryboardShots(firstShotId, secondShotId) }
    },
    onMoveShot = { episodeId, shotId, targetIndex ->
        withContext(Dispatchers.IO) {
            val episodeShots = allShotsProvider()
                .filter { it.episodeId == episodeId }
                .sortedBy { it.shotIndex }
            val fromIndex = episodeShots.indexOfFirst { it.id == shotId }
            if (fromIndex < 0) {
                Result.failure(IllegalArgumentException("未找到分镜：$shotId"))
            } else {
                repo.reorderStoryboardShot(episodeId, fromIndex, targetIndex).map { Unit }
            }
        }
    },
    onBatchLockShots = { shotIds, locked ->
        withContext(Dispatchers.IO) {
            runCatchingCancellable {
                val count = repo.batchSetShotsLocked(shotIds, locked)
                count to repo.getLockedShotIds()
            }
        }.onSuccess { (_, lockedIds) -> onLocksChanged(lockedIds) }.map { it.first }
    },
    shotModels = ShotModelActions(
        models = shotModels,
        load = { shot -> withContext(Dispatchers.IO) { runCatchingCancellable { repo.shotImageProfileId(shot) } } },
        select = { shot, id -> withContext(Dispatchers.IO) { runCatchingCancellable { repo.selectShotImageProfile(shot, id).getOrThrow() } } },
        openModelHub = onOpenModelHub,
        selectChapter = { episodeId, ids, locked, profileId -> withContext(Dispatchers.IO) { runCatchingCancellable { repo.selectChapterImageProfile(episodeId, ids, locked, profileId).getOrThrow() } } },
        loadSummary = { shot -> withContext(Dispatchers.IO) { runCatchingCancellable { repo.shotImageSummary(shot) } } },
        selectMode = { shot, mode -> withContext(Dispatchers.IO) { runCatchingCancellable { repo.selectShotImageMode(shot, mode).getOrThrow() } } },
        selectChapterMode = { episodeId, ids, locked, mode -> withContext(Dispatchers.IO) { runCatchingCancellable { repo.selectChapterImageMode(episodeId, ids, locked, mode).getOrThrow() } } },
        loadChapterModes = { episodeId -> withContext(Dispatchers.IO) { runCatchingCancellable { repo.chapterImageModes(episodeId) } } },
        selectDirection = { shot, angle, rhythm, lighting, staging, wardrobe, bubble ->
            withContext(Dispatchers.IO) {
                runCatchingCancellable {
                    repo.selectShotDirection(shot, angle, rhythm, lighting, staging, wardrobe, bubble).getOrThrow()
                }
            }
        },
        selectChapterLighting = { episodeId, ids, locked, preset ->
            withContext(Dispatchers.IO) {
                runCatchingCancellable { repo.selectChapterLightingPreset(episodeId, ids, locked, preset).getOrThrow() }
            }
        },
        loadChapterDirections = { episodeId ->
            withContext(Dispatchers.IO) {
                runCatchingCancellable { repo.loadChapterDirectionSettings(episodeId) }
            }
        },
        autoOptimizeRhythm = { episodeId, ids, locked ->
            withContext(Dispatchers.IO) {
                runCatchingCancellable { repo.autoOptimizeChapterWebtoonRhythm(episodeId, ids, locked).getOrThrow() }
            }
        }
    ),
    onSetChapterImagePrompt = { episodeId, ids, locked, prompt, source, targetMode ->
        withContext(Dispatchers.IO) { runCatchingCancellable { repo.setChapterImagePrompt(episodeId, ids, locked, prompt, source, targetMode).getOrThrow() } }
    },
    onSaveShotImage = { preview, edited ->
        withContext(Dispatchers.IO) { runCatchingCancellable { repo.saveShotImageSettings(preview, edited).getOrThrow() } }
    },
    onSetChapterLocked = { episodeId, expectedIds, locked ->
        withContext(Dispatchers.IO) {
            runCatchingCancellable {
                val count = repo.setChapterShotsLocked(episodeId, expectedIds, locked)
                count to repo.getLockedShotIds()
            }
        }.onSuccess { (_, lockedIds) -> onLocksChanged(lockedIds) }.map { it.first }
    },
    onBatchDeleteShots = { episodeId, shotIds ->
        withContext(Dispatchers.IO) {
            runCatchingCancellable { repo.batchDeleteShots(episodeId, shotIds) }
        }
    },
    onOpenGlobalSearch = onOpenGlobalSearch,
    onOpenSingleShotRewrite = onOpenSingleShotRewrite,
    onOpenProjectModelRouting = onOpenProjectModelRouting,
    continuityV2 = ContinuityV2UiActions(
        loadEpisodeBundle = { projectId, episodeId ->
            withContext(Dispatchers.IO) { runCatchingCancellable { repo.loadEpisodeContinuityV2(projectId, episodeId) } }
        },
        onApplyOverride = { override ->
            withContext(Dispatchers.IO) { runCatchingCancellable { repo.applyShotContinuityOverride(override).getOrThrow() } }
        },
        onRemoveOverride = { projectId, overrideId ->
            withContext(Dispatchers.IO) { runCatchingCancellable { repo.removeShotContinuityOverride(projectId, overrideId).getOrThrow() } }
        },
        onApplyOpeningChoice = { projectId, episodeId, choice ->
            withContext(Dispatchers.IO) { runCatchingCancellable { repo.applyChapterOpeningContinuityChoice(projectId, episodeId, choice).getOrThrow() } }
        },
        onSolidifyBaseline = { projectId, episodeId, label ->
            withContext(Dispatchers.IO) { runCatchingCancellable { repo.solidifyArcBaselineFromEpisode(projectId, episodeId, label).getOrThrow() } }
        },
        loadForeshadowings = { projectId ->
            withContext(Dispatchers.IO) { runCatchingCancellable { repo.loadForeshadowings(projectId) } }
        },
        onSaveForeshadowing = { projectId, entry ->
            withContext(Dispatchers.IO) { runCatchingCancellable { repo.saveForeshadowing(projectId, entry).getOrThrow() } }
        },
        onProofreadDialogue = { projectId, episodeId ->
            withContext(Dispatchers.IO) { runCatchingCancellable { repo.proofreadEpisodeDialogue(projectId, episodeId) } }
        },
        loadSceneSpatialAnchors = { projectId ->
            withContext(Dispatchers.IO) { runCatchingCancellable { repo.loadSceneSpatialAnchors(projectId) } }
        },
        onSaveSceneSpatialAnchor = { projectId, anchor ->
            withContext(Dispatchers.IO) { runCatchingCancellable { repo.saveSceneSpatialAnchor(projectId, anchor).getOrThrow() } }
        },
        loadCharacterProfiles = { projectId ->
            withContext(Dispatchers.IO) { runCatchingCancellable { repo.loadCharacterContinuityProfiles(projectId) } }
        },
        onSaveCharacterProfile = { projectId, profile ->
            withContext(Dispatchers.IO) { runCatchingCancellable { repo.saveCharacterContinuityProfile(projectId, profile).getOrThrow() } }
        }
    ),
    onRepairShotRegion = { shotId, instruction, denoise, maskLocalPath ->
        withContext(Dispatchers.IO) { repo.repairShotRegion(shotId, instruction, denoise, maskLocalPath) }
    },
    onRestoreKeyframeVersion = { shotId, historyPath ->
        withContext(Dispatchers.IO) { repo.restoreShotKeyframeVersion(shotId, historyPath) }
    },
    onGenerateShotCandidates = { shotId, count ->
        withContext(Dispatchers.IO) { repo.generateShotKeyframeCandidates(shotId, count) }
    },
    onRefineShotFace = { shotId ->
        withContext(Dispatchers.IO) { repo.refineShotFaceDetail(shotId) }
    },
    onQuickUpdateWebtoonPreview = { shot, rhythm, placement ->
        withContext(Dispatchers.IO) { repo.quickUpdateShotWebtoonPreview(shot, rhythm, placement) }
    },
    onBatchApplySceneDirection = { episodeId, shotIds, copyFromShotId, lightingPreset, aspectRatioOverride, chainPrev, applyProgression ->
        withContext(Dispatchers.IO) {
            repo.batchApplyShotDirection(
                episodeId = episodeId,
                shotIds = shotIds,
                copyFromShotId = copyFromShotId,
                lightingPreset = lightingPreset,
                aspectRatioOverride = aspectRatioOverride,
                chainPreviousKeyframe = chainPrev,
                applyWardrobeProgression = applyProgression
            )
        }
    },
    onBatchApplySceneDirectionWithUndress = { episodeId, shotIds, copyFromShotId, lightingPreset, aspectRatioOverride, chainPrev, applyProgression, includeUndressing ->
        withContext(Dispatchers.IO) {
            repo.batchApplyShotDirection(
                episodeId = episodeId,
                shotIds = shotIds,
                copyFromShotId = copyFromShotId,
                lightingPreset = lightingPreset,
                aspectRatioOverride = aspectRatioOverride,
                chainPreviousKeyframe = chainPrev,
                applyWardrobeProgression = applyProgression,
                includeUndressingStages = includeUndressing
            )
        }
    },
    onLoadPoseTemplates = {
        withContext(Dispatchers.IO) {
            runCatchingCancellable {
                val activeProjectId = allShotsProvider().firstOrNull()?.projectId.orEmpty()
                repo.listWebtoonPoseTemplates(activeProjectId)
            }
        }
    },
    onSavePoseTemplate = { shotId, name, tag ->
        withContext(Dispatchers.IO) { repo.saveShotAsWebtoonPoseTemplate(shotId, name, tag) }
    },
    onApplyPoseTemplate = { shotId, templateId ->
        withContext(Dispatchers.IO) { repo.applyWebtoonPoseTemplate(shotId, templateId) }
    },
    onApplyPoseTemplateWithPreprocessor = { shotId, templateId, preprocessor ->
        withContext(Dispatchers.IO) { repo.applyWebtoonPoseTemplate(shotId, templateId, preprocessor) }
    },
    onApplyPoseTemplateWithOptions = { shotId, templateId, preprocessor, poseImageOnly ->
        withContext(Dispatchers.IO) { repo.applyWebtoonPoseTemplate(shotId, templateId, preprocessor, poseImageOnly) }
    },
    onRenamePoseTemplate = { templateId, newName, newCategoryTag ->
        withContext(Dispatchers.IO) {
            val activeProjectId = allShotsProvider().firstOrNull()?.projectId.orEmpty()
            repo.updateWebtoonPoseTemplateMeta(templateId, newName, newCategoryTag, activeProjectId)
        }
    },
    onDeletePoseTemplate = { templateId ->
        withContext(Dispatchers.IO) {
            val activeProjectId = allShotsProvider().firstOrNull()?.projectId.orEmpty()
            repo.deleteWebtoonPoseTemplate(templateId, activeProjectId)
        }
    },
    onBatchRefineShotFaces = { shotIds ->
        withContext(Dispatchers.IO) { repo.batchRefineShotFaceDetails(shotIds) }
    },
    onInsertEmotionBeatAfter = { afterShotId ->
        withContext(Dispatchers.IO) { repo.insertWebtoonEmotionInsertAfter(afterShotId) }
    },
    onExpandShotToSlowMotion = { shotId, beatCount ->
        withContext(Dispatchers.IO) { repo.expandShotToSlowMotionBeats(shotId, beatCount) }
    },
    onLoadWebtoonScriptState = { projectId ->
        runCatchingCancellable { repo.getProjectWebtoonScriptState(projectId) }
    },
    onUpdateTensionArcPreset = { projectId, preset ->
        runCatchingCancellable { repo.updateProjectTensionArcPreset(projectId, preset) }
    },
    onUpdateAutoLockRelationships = { projectId, enabled ->
        runCatchingCancellable { repo.updateProjectAutoLockRelationships(projectId, enabled) }
    },
    onUpsertRelationshipCard = { projectId, card ->
        runCatchingCancellable { repo.upsertWebtoonRelationshipCard(projectId, card) }
    },
    onDeleteRelationshipCard = { projectId, cardId ->
        runCatchingCancellable { repo.deleteWebtoonRelationshipCard(projectId, cardId) }
    },
    onAcceptRelationshipProposal = { projectId, proposalId ->
        runCatchingCancellable { repo.acceptRelationshipProposal(projectId, proposalId) }
    },
    onDismissRelationshipProposal = { projectId, proposalId ->
        runCatchingCancellable { repo.dismissRelationshipProposal(projectId, proposalId) }
    },
    onRefineShotByPreset = { shotId, preset, maskLocalPath ->
        withContext(Dispatchers.IO) { repo.refineShotBySemanticPreset(shotId, preset, maskLocalPath) }
    },
    onApplySilentBreathingTrim = { episodeId, candidateShotIds ->
        withContext(Dispatchers.IO) { repo.applySilentBreathingTrim(episodeId, candidateShotIds) }
    },
)

/**
 * 统一承载 Wave-8 工作室三大弹窗：全剧全局搜索、单镜 AI 精修、单项目级模型路由覆写。
 */
@Composable
fun Wave8StudioModalHost(
    repo: DramaRepository,
    rewriter: SingleShotAiRewriter?,
    scope: CoroutineScope,
    project: DramaProject,
    episodes: List<Episode>,
    allShots: List<StoryboardShot>,
    characters: List<CharacterAsset>,
    scenes: List<SceneAsset>,
    llmConfig: LlmModelConfig,
    showGlobalSearch: Boolean,
    onDismissGlobalSearch: () -> Unit,
    onJumpToComic: (String, String) -> Unit,
    onJumpToEpisodeShot: (episodeId: String, shotId: String) -> Unit,
    rewriteTargetShotId: String?,
    onDismissSingleShotRewrite: () -> Unit,
    reviewNotesByShotId: Map<String, List<ShotReviewNote>> = emptyMap(),
    onRewriteApplied: () -> Unit = {},
    onMessage: (String) -> Unit = {}
) {
    if (showGlobalSearch) {
        val comicPanels = remember(project.id) { mutableStateOf(emptyList<ComicSearchPanel>()) }
        val loading = remember(project.id) { mutableStateOf(true) }
        val error = remember(project.id) { mutableStateOf<String?>(null) }
        val retry = remember(project.id) { mutableStateOf(0) }
        LaunchedEffect(project.id, retry.value) {
            loading.value = true
            error.value = null
            try {
                comicPanels.value = repo.loadComicSearchPanels(project.id)
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                error.value = "漫画检索数据读取失败：${failure.message.orEmpty()}"
            } finally {
                loading.value = false
            }
        }
        val shotsByEp = allShots.groupBy { it.episodeId }
        val charNames = characters.associate { it.id to it.name }
        val sceneNames = scenes.associate { it.id to it.name }
        val reviewNoteTextByShotId = reviewNotesByShotId
            .mapValues { (_, notes) ->
                notes.mapNotNull { note ->
                    val comment = note.comment.trim()
                    if (comment.isEmpty()) null else comment
                }.joinToString("；")
            }
            .filterValues { it.isNotEmpty() }
        ProjectGlobalSearchDialog(
            comicPanels = comicPanels.value,
            isLoading = loading.value,
            loadError = error.value,
            onRetry = { retry.value++ },
            onSelectComic = { chapterId, panelId ->
                onDismissGlobalSearch()
                onJumpToComic(chapterId, panelId)
            },
            episodes = episodes,
            shotsByEpisodeId = shotsByEp,
            reviewNotesByShotId = reviewNoteTextByShotId,
            characterNamesById = charNames,
            sceneNamesById = sceneNames,
            onDismiss = onDismissGlobalSearch,
            onSelectHit = { epId, shotId ->
                onDismissGlobalSearch()
                onJumpToEpisodeShot(epId, shotId)
            }
        )
    }

    val targetShot = rewriteTargetShotId?.let { id -> allShots.firstOrNull { it.id == id } }
    val activeRewriter = rewriter
    if (targetShot != null && activeRewriter != null) {
        val ep = episodes.firstOrNull { it.id == targetShot.episodeId }
        val epShots = allShots.filter { it.episodeId == targetShot.episodeId }.sortedBy { it.shotIndex }
        val idx = epShots.indexOfFirst { it.id == targetShot.id }
        val relationshipContextState = remember(project.id, targetShot.id) { mutableStateOf("") }
        val voiceContextState = remember(project.id, targetShot.id) { mutableStateOf("") }
        val sceneAnchorState = remember(project.id, targetShot.id) { mutableStateOf("") }
        val shotSettingsState = remember(project.id, targetShot.id) { mutableStateOf<ShotImageSettings?>(null) }
        val tensionArcGuidanceState = remember(project.id, targetShot.id) { mutableStateOf("") }
        val rewriteModelContext = remember(project.id, targetShot.id) { mutableStateOf("" to null as WebtoonCloudSafetyTier?) }
        LaunchedEffect(project.id, targetShot.id) {
            val loaded = withContext(Dispatchers.IO) {
                val scriptState = runCatchingCancellable { repo.getProjectWebtoonScriptState(project.id) }.getOrNull()
                val relCtx = scriptState?.relationships?.let { formatRelationshipCardsForPrompt(it) }.orEmpty()
                val arcCtx = scriptState?.tensionArcPreset
                    ?.takeIf { it != WebtoonTensionArcPreset.AUTO }
                    ?.let { "${it.label}：${it.promptGuidance}" }
                    .orEmpty()
                val shotSettings = runCatchingCancellable {
                    repo.loadChapterDirectionSettings(targetShot.episodeId)[targetShot.id]
                }.getOrNull()
                val voiceCtx = runCatchingCancellable {
                    val profiles = repo.loadCharacterContinuityProfiles(project.id).associateBy { it.characterId }
                    DialogueProofreader.formatCharacterVoiceFingerprintsForPrompt(
                        characters.filter { it.id in targetShot.characterIds },
                        profiles
                    )
                }.getOrDefault("")
                val sceneHint = runCatchingCancellable {
                    repo.loadSceneSpatialAnchors(project.id)
                        .firstOrNull { it.sceneId == targetShot.sceneId }
                        ?.formatPromptHint()
                        .orEmpty()
                }.getOrDefault("")
                val modelCtx = runCatchingCancellable {
                    repo.resolveShotRewriteModelContext(targetShot.id)
                }.getOrDefault("" to null)
                listOf(relCtx, arcCtx, shotSettings, voiceCtx, sceneHint, modelCtx)
            }
            relationshipContextState.value = loaded[0] as String
            tensionArcGuidanceState.value = loaded[1] as String
            shotSettingsState.value = loaded[2] as ShotImageSettings?
            voiceContextState.value = loaded[3] as String
            sceneAnchorState.value = loaded[4] as String
            @Suppress("UNCHECKED_CAST")
            rewriteModelContext.value = loaded[5] as Pair<String, WebtoonCloudSafetyTier?>
        }
        val curSettings = shotSettingsState.value
        val rewriteContext = ShotRewriteContext(
            projectTitle = project.title,
            aspectRatio = project.aspectRatio,
            visualStyle = project.visualStyle,
            episodeTitle = ep?.title.orEmpty(),
            previousShot = epShots.getOrNull(idx - 1),
            currentShot = targetShot,
            nextShot = epShots.getOrNull(idx + 1),
            characterNotes = characters.filter { it.id in targetShot.characterIds }.joinToString("；") { "${it.name}：${it.appearancePrompt}" },
            relationshipContext = relationshipContextState.value,
            characterVoiceContext = voiceContextState.value,
            sceneAnchorHint = sceneAnchorState.value,
            actionBeat = curSettings?.actionBeat ?: WebtoonActionBeat.NONE,
            eyeLine = curSettings?.eyeLine ?: WebtoonEyeLine.NONE,
            poseTemplateTag = curSettings?.poseTemplateTag.orEmpty(),
            compositeLayout = curSettings?.compositeLayout ?: WebtoonCompositeLayout.NONE,
            gutterTransition = curSettings?.gutterTransition ?: WebtoonGutterTransition.DEFAULT,
            tensionArcGuidance = tensionArcGuidanceState.value,
            microExpression = curSettings?.microExpression ?: WebtoonMicroExpression.NONE,
            detailInsertFocus = curSettings?.detailInsertFocus ?: DetailInsertFocus.NONE,
            spatialAnchor = curSettings?.spatialAnchor ?: TwoShotSpatialAnchor.AUTO,
            heightContrast = curSettings?.heightContrast ?: TwoShotHeightContrast.AUTO,
            wardrobeState = curSettings?.wardrobeState ?: WardrobeDishevelment.NEAT,
            povMode = curSettings?.povMode ?: ShotPovMode.NONE
        )
        // Key on stable identity so async context hydration never destroys active rewrite state.
        androidx.compose.runtime.key(project.id, targetShot.id, llmConfig) {
            val applyingRewrite = remember(project.id, targetShot.id) { mutableStateOf(false) }
            val dialogActive = remember(project.id, targetShot.id) { mutableStateOf(true) }
            DisposableEffect(project.id, targetShot.id) {
                dialogActive.value = true
                onDispose { dialogActive.value = false }
            }
            SingleShotRewriteDialog(
                context = rewriteContext,
                onGenerateProposal = { preset, instruction ->
                    repo.withScriptBilling(project.id) {
                        val resolved = repo.resolveLlmConfigForProject(project.id)
                        activeRewriter.rewriteShot(
                            config = resolved,
                            context = rewriteContext,
                            preset = preset,
                            customInstruction = instruction,
                            targetModelName = rewriteModelContext.value.first,
                            cloudSafetyTier = rewriteModelContext.value.second,
                            budgetGate = { amount, label ->
                                repo.assertWithinBudget(project.id, amount, label)
                            }
                        )
                    }
                },
                onApplyProposal = { proposal: ShotRewriteProposal ->
                    if (!applyingRewrite.value && dialogActive.value) {
                        applyingRewrite.value = true
                        scope.launch {
                            try {
                                val result = withContext(Dispatchers.IO) {
                                    runCatchingCancellable {
                                        repo.applySingleShotRewrite(
                                            shotId = targetShot.id,
                                            visualPrompt = proposal.visualPrompt,
                                            dialogue = proposal.dialogue,
                                            expectedShot = targetShot,
                                            narration = proposal.narration,
                                            innerMonologue = proposal.innerMonologue,
                                            sfxText = proposal.sfxText,
                                            extraBubbles = proposal.extraBubbles,
                                            proposal = proposal
                                        ).getOrThrow()
                                    }
                                }
                                if (!dialogActive.value) return@launch
                                result.onSuccess {
                                    onRewriteApplied()
                                    onDismissSingleShotRewrite()
                                    onMessage("已应用第 ${targetShot.shotIndex} 镜 AI 改写")
                                }.onFailure { error ->
                                    onMessage(error.message?.takeIf { it.isNotBlank() } ?: "应用分镜改写失败")
                                }
                            } finally {
                                applyingRewrite.value = false
                            }
                        }
                    }
                },
                onDismiss = onDismissSingleShotRewrite
            )
        }
    }


}
