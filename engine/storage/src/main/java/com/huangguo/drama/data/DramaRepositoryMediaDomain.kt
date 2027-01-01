package com.huangguo.drama.data

import com.huangguo.drama.data.local.CharacterVariantStore
import com.huangguo.drama.data.local.EpisodeEntity
import com.huangguo.drama.data.local.toDomain
import com.huangguo.drama.data.local.toEntity
import com.huangguo.drama.data.remote.PromptCompiler
import com.huangguo.drama.data.remote.BudgetLedgerCoordinator
import com.huangguo.drama.data.remote.BudgetReservation
import com.huangguo.drama.data.remote.ComfyUiPanelContext
import com.huangguo.drama.data.remote.ImageGenerationResult
import com.huangguo.drama.data.remote.ModelSubmission
import com.huangguo.drama.data.remote.isNaturalLanguageCloudModel
import com.huangguo.drama.comic.ComicImageBinding
import com.huangguo.drama.domain.ProductionCostEstimate
import com.huangguo.drama.domain.ProductionCostEstimator
import com.huangguo.drama.domain.model.ActualCostLedgerEntry
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.ImageModelConfig
import com.huangguo.drama.domain.model.ImageProviderType
import com.huangguo.drama.domain.model.ShotStatus
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.domain.model.TaskLogEntry
import androidx.annotation.OptIn
import android.media.MediaMetadataRetriever
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil

internal data class PreparedShotImage(
    val project: DramaProject,
    val config: ImageModelConfig,
    val preview: CompiledPromptPreview,
    val automaticReferences: List<String>,
    val seed: Long?
)

// Preview and paid generation must compile the same keyframe, including shot-specific outfits.
internal suspend fun DramaRepository.prepareShotImage(
    shot: StoryboardShot
): PreparedShotImage = withContext(Dispatchers.IO) {
    val settings = readShotImageSettings(shot)
    val imgCfg = resolveShotImageConfig(shot, settings)
    val project = dao.getProject(shot.projectId)?.toDomain() ?: error("项目不存在")
    val chars = dao.getCharacters(project.id).map { it.toDomain() }
    val scene = shot.sceneId.takeIf { it.isNotBlank() }?.let { dao.getScene(it)?.toDomain() }
    val turnaroundCharacterIds = getTurnaroundCharacterIds(project.id)
    val styleControls = getProjectStyleControls(project.id)
    val glossary = getProjectGlossary(project.id)
    val effectiveProject = applyStyleControlsToProject(project, styleControls)
    val continuityDirectives = resolveContinuityDirectivesForShot(
        projectId = project.id,
        shot = shot,
        characters = chars,
        scene = scene
    )
    val episodeNumber = dao.getEpisode(shot.episodeId)?.episodeNumber ?: 1
    val v2Pair = runCatching {
        val summariesById = dao.getEpisodeSummaries(project.id).associateBy({ it.id }, { it.episodeNumber })
        val shotsByEp = dao.getProjectShots(project.id)
            .map { it.toDomain() }
            .groupBy { summariesById[it.episodeId] ?: 0 }
            .filterKeys { it in 1..episodeNumber }
            .mapValues { (epNo, list) ->
                list.sortedBy { it.shotIndex }.map { s ->
                    FoldShotMeta(s.episodeId, epNo, s.shotIndex, s.characterIds, s.sceneId)
                }
            }
        foldContinuityV2ForProject(project.id, effectiveProject.genre, episodeNumber, shotsByEp, chars)
    }.getOrNull()
    val v2Snapshot = v2Pair?.first
    val resolvedContinuity = v2Pair?.second?.get(episodeNumber, shot.shotIndex)
    val v2ColorScript = v2Snapshot?.colorScripts?.firstOrNull { it.id == resolvedContinuity?.colorScriptId }
    val v2CharProfiles = v2Snapshot?.characterProfiles?.associateBy { it.characterId }.orEmpty()
    val v2SceneAnchor = if (shot.sceneId.isNotBlank()) {
        v2Snapshot?.sceneSpatialAnchors?.firstOrNull { it.sceneId == shot.sceneId }
    } else null
    val resolvedVariantsByCharId = run {
        val variantStore = CharacterVariantStore(sidecarRootDir)
        shot.characterIds.mapNotNull { charId ->
            variantStore.resolveForShot(
                projectId = project.id,
                characterId = charId,
                episodeNumber = episodeNumber,
                shotId = shot.id
            )?.let { charId to it }
        }.toMap()
    }
    val prompt = PromptCompiler.compileKeyframePrompt(
        project = effectiveProject,
        shot = shot,
        characters = chars,
        scene = scene,
        turnaroundCharacterIds = turnaroundCharacterIds,
        continuityDirectives = continuityDirectives,
        resolvedCharacterVariants = resolvedVariantsByCharId,
        customNegativePrompt = glossary.customNegativePrompt,
        resolvedContinuity = resolvedContinuity,
        characterProfiles = v2CharProfiles,
        visualStandards = v2Snapshot?.visualStandards,
        colorScript = v2ColorScript,
        isImageToImage = settings.effectiveMode == ShotImageMode.IMAGE_TO_IMAGE,
        cameraAngle = settings.cameraAngle,
        panelRhythm = settings.panelRhythm,
        lightingPreset = settings.lightingPreset,
        twoShotStaging = settings.twoShotStaging,
        wardrobeState = settings.wardrobeState,
        characterWardrobeStates = settings.characterWardrobeStates,
        dominantCharacterId = settings.dominantCharacterId,
        spatialAnchor = settings.spatialAnchor,
        negativePreset = settings.negativePreset,
        povMode = settings.povMode,
        innerMonologue = settings.innerMonologue,
        microExpression = settings.microExpression,
        heightContrast = settings.heightContrast,
        detailInsertFocus = settings.detailInsertFocus,
        triadLayering = settings.triadLayering,
        compositeLayout = settings.compositeLayout,
        insetFocusPrompt = settings.insetFocusPrompt,
        sceneSpatialAnchor = v2SceneAnchor,
        sceneAnchorOverride = settings.sceneAnchorOverride,
        includeInlineNegativeClause = imgCfg.providerType != ImageProviderType.COMFYUI &&
            !isNaturalLanguageCloudModel(imgCfg.modelName, imgCfg.modelFamily),
        actionBeat = settings.actionBeat,
        eyeLine = settings.eyeLine,
        gutterTransition = settings.gutterTransition,
        preserveNoTextConstraint = true,
        compactForCloudNl = isNaturalLanguageCloudModel(imgCfg.modelName, imgCfg.modelFamily)
    )
    val sources = linkedSetOf<String>()
    fun include(raw: String?) {
        raw?.trim()?.takeIf { it.isNotEmpty() }?.let(sources::add)
    }
    fun preferred(local: String?, remote: String?): String? {
        val file = local?.let { resolveExistingLocalFile(it) }
        return if (imgCfg.usesLocalAssetUpload() && file != null) file.absolutePath
            else remote?.trim()?.takeIf(String::isNotEmpty) ?: file?.absolutePath ?: local?.trim()?.takeIf(String::isNotEmpty)
    }
    // 若开启「链式承接上一镜成图」，优先将上一镜最新本地成图置为参考底图 #1
    if (settings.chainPreviousKeyframe && shot.shotIndex > 1) {
        val prevShot = dao.getEpisodeShots(shot.episodeId)
            .map { it.toDomain() }
            .firstOrNull { it.shotIndex == shot.shotIndex - 1 }
        prevShot?.keyframeLocalPath?.let { resolveExistingLocalFile(it)?.absolutePath }?.let { include(it) }
    }
    // 优先挂接银行空镜 / 高频场景多机位预设 / 无缝衔接上章尾锚点图
    resolvedContinuity?.recommendedAnchorImagePath?.trim()?.takeIf { it.isNotEmpty() }?.let { anchor ->
        if (anchor.startsWith("https://", true) || anchor.startsWith("http://", true)) {
            include(anchor)
        } else {
            resolveExistingLocalFile(anchor)?.absolutePath?.let { include(it) }
        }
    }
    for (ch in chars.filter { it.id in shot.characterIds }) {
        val variant = resolvedVariantsByCharId[ch.id]
        include(preferred(variant?.preferredImagePath, variant?.preferredImageUrl)
            ?: ch.referenceImageUrl.takeIf(String::isNotBlank)
            ?: getCharacterTurnaroundFile(ch.id)?.takeIf { it.isFile && it.length() > 0L }?.absolutePath)
    }
    include(preferred(scene?.localImagePath, scene?.referenceImageUrl))
    include(styleControls.moodboardUrl)
    val primaryShotChars = chars.filter { it.id in shot.characterIds && it.roleTier != com.huangguo.drama.domain.model.CharacterRoleTier.MINOR }
    val antiReclothingNeg = PromptCompiler.resolveSharedAntiReclothingNegative(
        primaryCharacters = primaryShotChars,
        defaultWardrobe = settings.wardrobeState,
        characterWardrobeStates = settings.characterWardrobeStates
    )
    val automaticNegative = listOf(
        glossary.customNegativePrompt,
        settings.negativePreset.negativeTerms,
        settings.lightingPreset.antiDriftNegativeTokens,
        antiReclothingNeg
    ).filter { it.isNotBlank() }.fold("") { acc, tokens ->
        if (acc.isEmpty()) tokens else PromptCompiler.mergeNegativeTokens(acc, tokens)
    }
    val preview = CompiledPromptPreview(
        shot, settings, prompt, automaticNegative, sources.size,
        imgCfg.effectiveReferenceLimit(), imgCfg.usesLocalAssetUpload(), imgCfg.providerType, 0, imgCfg.modelName
    )
    PreparedShotImage(
        effectiveProject, imgCfg,
        preview.copy(estimatedTokens = estimatePromptTokens(preview.positivePrompt, preview.negativePrompt)),
        sources.toList(), styleControls.globalSeed
    )
}

suspend fun DramaRepository.generateShotKeyframeImpl(
    shotId: String,
    expected: StoryboardShot? = null,
    expectedConfig: ImageModelConfig? = null
): Result<StoryboardShot> = withShotImageAction(shotId) {
    val svc = imageService ?: error("文生图服务未初始化")
    val shot = dao.getShot(shotId)?.toDomain() ?: error("未找到分镜")
    check(expected == null || expected == shot) { "分镜已变化，已取消关键帧生成" }
    currentCoroutineContext()[MediaGenerationPlan]?.requireOriginal(shot)
    requireShotEditable(shot)
    val prepared = prepareShotImage(shot)
    val imgCfg = prepared.config
    check(expectedConfig == null || expectedConfig == imgCfg) { "本镜绘图模型已变化，请重新确认后生成" }
    verifyMediaPlanImage(imgCfg, shotId)
    if (imgCfg.providerType != ImageProviderType.LOCAL_KEYFRAME && !imgCfg.isReadyForRemote()) {
        error("绘图模型未就绪（${imgCfg.providerType.displayName} 缺少接口地址或 API Key），请前往「模型与密钥 → 导演与模型分工」补全绘图槽位配置")
    }
    val project = prepared.project
    val preview = prepared.preview
    val resolvedRefs = resolveShotReferencesWithHeadCrop(
        project = project,
        shot = shot,
        settings = preview.settings,
        imgCfg = imgCfg,
        automaticReferences = prepared.automaticReferences,
        referenceLimit = preview.referenceLimit
    )
    val refUrls = resolvedRefs.refUrls
    val estImageCost = estimateImageCallCostCny(imgCfg)
    val generated = try {
        val effectiveImgCfg = preview.settings.applyComfyOverrides(imgCfg)
        val controlNetPath = preview.settings.controlNetOverride?.referenceImagePath?.trim()?.takeIf(String::isNotEmpty)
        val effectiveSeed = preview.settings.seed ?: prepared.seed
        val effectiveAspectRatio = preview.settings.effectiveAspectRatio(project.aspectRatio)
        val checkShotReady: suspend () -> Unit = {
            check(dao.getShot(shotId)?.toDomain() == shot && !isShotLocked(shotId)) {
                "分镜已变化或锁定，已取消关键帧生成"
            }
        }
        val runKeyframeWithConfig: suspend (
            ImageModelConfig,
            ResolvedShotReferences
        ) -> ImageGenerationResult = { cfg, refs ->
            val requestKeyframe: suspend () -> ImageGenerationResult = {
                svc.generateKeyframe(
                    config = cfg,
                    prompt = preview.positivePrompt,
                    shotLabel = "镜#${shot.shotIndex} · ${shot.scale.label}",
                    outputName = "kf_${shot.id}_${System.currentTimeMillis()}",
                    accentColor = project.coverColorStart,
                    secondaryColor = project.coverColorEnd,
                    referenceImageUrls = refs.refUrls,
                    aspectRatio = effectiveAspectRatio,
                    seed = effectiveSeed,
                    negativePrompt = preview.negativePrompt,
                    strictReferences = preview.mode == ShotImageMode.IMAGE_TO_IMAGE,
                    denoise = preview.settings.denoiseStrength?.toDouble(),
                    controlNetImagePath = controlNetPath
                )
            }
            if (cfg.providerType == ImageProviderType.COMFYUI) {
                val (baseStructuredPos, baseStructuredNeg) = preview.settings.extractComfyStructuredTags(
                    shotCharacterCount = shot.characterIds.size.coerceAtLeast(1)
                )
                val allProjectChars = withContext(Dispatchers.IO) { dao.getCharacters(project.id).map { it.toDomain() } }
                val shotChars = shot.characterIds.mapNotNull { cid -> allProjectChars.firstOrNull { it.id == cid } }
                val (extraAnatomyPos, extraAnatomyNeg) = fullUndressStructuredTags(
                    preview.settings, shotChars, preview.settings.wardrobeState
                )
                val structuredPos = baseStructuredPos + extraAnatomyPos
                val structuredNeg = baseStructuredNeg + extraAnatomyNeg
                val isDual = shotChars.size >= 2
                val regMode = if (isDual) {
                    if (preview.settings.spatialAnchor == TwoShotSpatialAnchor.DOMINANT_TOP_RECEPTIVE_BOTTOM ||
                        preview.settings.twoShotStaging == TwoShotStaging.OVER_DOMINANT
                    ) com.huangguo.drama.domain.model.ComfyUiRegionalMode.TOP_BOTTOM
                    else com.huangguo.drama.domain.model.ComfyUiRegionalMode.LEFT_RIGHT
                } else null
                val swapOrder = isDual && (
                    preview.settings.spatialAnchor == TwoShotSpatialAnchor.DOMINANT_RIGHT_RECEPTIVE_LEFT ||
                        (preview.settings.spatialAnchor == TwoShotSpatialAnchor.DOMINANT_LEFT_RECEPTIVE_RIGHT &&
                            preview.settings.dominantCharacterId == shotChars[1].id)
                    )
                val charA = if (swapOrder) shotChars.getOrNull(1) else shotChars.getOrNull(0)
                val charB = if (swapOrder) shotChars.getOrNull(0) else shotChars.getOrNull(1)
                val wsA = charA?.let { preview.settings.characterWardrobeStates[it.name] ?: preview.settings.characterWardrobeStates[it.id] }
                    ?: preview.settings.wardrobeState
                val wsB = charB?.let { preview.settings.characterWardrobeStates[it.name] ?: preview.settings.characterWardrobeStates[it.id] }
                    ?: preview.settings.wardrobeState
                withContext(
                    ComfyUiPanelContext(
                        panelIndex = (shot.shotIndex - 1).coerceAtLeast(0),
                        characterNames = shotChars.map { it.name },
                        filenamePrefix = "huangguo_shot",
                        regionalSubjectAPrompt = if (isDual && charA != null) {
                            listOf(
                                charA.appearancePrompt.ifBlank { charA.name },
                                wsA.name.takeIf { it != "NEAT" }.orEmpty(),
                                wsA.name.takeIf { it == WardrobeDishevelment.FULLY_UNDRESSED.name }
                                    ?.let { com.huangguo.drama.data.remote.ComfyDanbooruTagCompiler.fullUndressRegionalTags(characterCueText(charA)) }.orEmpty()
                            ).filter { it.isNotBlank() }.joinToString(", ")
                        } else "",
                        regionalSubjectBPrompt = if (isDual && charB != null) {
                            listOf(
                                charB.appearancePrompt.ifBlank { charB.name },
                                wsB.name.takeIf { it != "NEAT" }.orEmpty(),
                                wsB.name.takeIf { it == WardrobeDishevelment.FULLY_UNDRESSED.name }
                                    ?.let { com.huangguo.drama.data.remote.ComfyDanbooruTagCompiler.fullUndressRegionalTags(characterCueText(charB)) }.orEmpty()
                            ).filter { it.isNotBlank() }.joinToString(", ")
                        } else "",
                        regionalModeOverride = regMode,
                        regionalCharacterAImagePath = if (isDual) charA?.referenceImageUrl?.trim()?.takeIf(String::isNotEmpty) else null,
                        regionalCharacterBImagePath = if (isDual) charB?.referenceImageUrl?.trim()?.takeIf(String::isNotEmpty) else null,
                        structuredDirectorTags = structuredPos,
                        structuredDirectorNegatives = structuredNeg,
                        wardrobeState = preview.settings.wardrobeState.name
                    )
                ) { requestKeyframe() }
            } else {
                withShotCloudContext(project, shot, preview.settings, cfg, refs.bindings) { requestKeyframe() }
            }
        }
        executeWithShotModerationFallback(
            context = ShotFallbackContext(
                primaryConfig = imgCfg,
                project = project,
                shot = shot,
                stageLabel = "分镜关键帧生图(${imgCfg.providerType.displayName})",
                action = "IMAGE_KEYFRAME"
            ),
            beforeFallbackDispatch = checkShotReady,
            primaryBlock = {
                withMediaBudgetReservation(
                    projectId = project.id,
                    estimatedCostCny = estImageCost,
                    stageLabel = "分镜关键帧生图(${imgCfg.providerType.displayName})",
                    beforeDispatch = {
                        verifyMediaPlanImage(imgCfg, shotId)
                        check(readShotImageSettings(shot) == preview.settings &&
                            resolveShotImageConfig(shot, preview.settings).sameBillingRoute(imgCfg)) {
                            "绘图模型已变化，请重新确认后生成"
                        }
                        checkShotReady()
                    }
                ) { charge ->
                    val result = runKeyframeWithConfig(effectiveImgCfg, resolvedRefs)
                    if (result.usedRemote && estImageCost > 0.0) {
                        charge(
                            ActualCostLedgerEntry(
                                id = UUID.randomUUID().toString(),
                                timestamp = System.currentTimeMillis(),
                                shotId = shot.id,
                                providerId = imgCfg.providerType.id,
                                providerName = imgCfg.providerType.displayName,
                                modelName = imgCfg.modelName,
                                action = "IMAGE_KEYFRAME",
                                durationSeconds = 0,
                                amountCny = estImageCost,
                                outcome = "SUCCEEDED",
                                costBasis = "provider_rate_estimate",
                                stage = "IMAGE",
                                projectId = project.id,
                                episodeId = shot.episodeId,
                                quantity = 1.0,
                                unit = "image"
                            )
                        )
                    }
                    result
                }
            },
            fallbackBlock = { fbCfg ->
                val fbRefs = resolveShotReferencesWithHeadCrop(
                    project = project,
                    shot = shot,
                    settings = preview.settings,
                    imgCfg = fbCfg,
                    automaticReferences = prepared.automaticReferences,
                    referenceLimit = fbCfg.effectiveReferenceLimit()
                )
                runKeyframeWithConfig(fbCfg, fbRefs)
            }
        )
    } catch (ce: CancellationException) {
        throw ce
    } catch (err: Throwable) {
        withContext(NonCancellable) {
            runCatching {
                val latest = dao.getShot(shotId)?.takeIf { it.projectId == shot.projectId }?.toDomain()
                if (latest != null && latest == shot && !isShotLocked(shotId) && !latest.hasActiveShotWork()) {
                    dao.upsertShot(
                        latest.copy(
                            status = ShotStatus.FAILED,
                            progressPercent = 0,
                            errorMessage = err.message.orEmpty().ifBlank { "分镜生图失败" }.take(240),
                            updatedAt = System.currentTimeMillis()
                        ).toEntity()
                    )
                }
            }
        }
        throw err
    }
    saveProducedMedia(generated.localFile, "分镜 $shotId 已删除或变更，已放弃写入关键帧结果") {
        val latest = dao.getShot(shotId)?.takeIf { it.projectId == shot.projectId }?.toDomain()
            ?: return@saveProducedMedia null
        if (latest != shot || isShotLocked(shotId) || latest.hasActiveShotWork()) return@saveProducedMedia null
        val previousKeyframe = latest.keyframeLocalPath.trim()
        if (previousKeyframe.isNotEmpty() && previousKeyframe != generated.localFile.absolutePath && resolveExistingLocalFile(previousKeyframe) != null) {
            runCatching {
                val curSettings = readShotImageSettings(latest)
                val nextHistory = ShotImageSettings.appendKeyframeHistory(curSettings.keyframeHistory, previousKeyframe)
                if (nextHistory != curSettings.keyframeHistory) {
                    writeShotImageSettings(latest, curSettings.copy(keyframeHistory = nextHistory))
                }
            }
        }
        val updated = latest.copy(
            modelName = generated.modelName,
            keyframeLocalPath = generated.localFile.absolutePath,
            status = ShotStatus.COMPLETED,
            progressPercent = 100,
            errorMessage = "",
            updatedAt = System.currentTimeMillis()
        ).invalidateChangedMedia(latest)
        dao.invalidateEpisodeExport(latest.episodeId)
        dao.upsertShot(updated.toEntity())
        updated
    }
}

private data class LedgerCacheKey(
    val canonicalPath: String,
    val lastModified: Long,
    val length: Long,
    val ledgerVersion: Long,
    val strict: Boolean
)

private data class CachedLedgerSnapshot(
    val key: LedgerCacheKey,
    val entries: List<ActualCostLedgerEntry>
)

private val actualCostLedgerCache = java.util.concurrent.ConcurrentHashMap<String, CachedLedgerSnapshot>()

suspend fun DramaRepository.readActualCostLedgerEntriesImpl(strict: Boolean = false): List<ActualCostLedgerEntry> =
    readBudgetEntries(strict).filterNot { it.action == BUDGET_CARRY }

suspend fun DramaRepository.readBudgetEntries(strict: Boolean = true): List<ActualCostLedgerEntry> =
    BudgetLedgerCoordinator.withLedgerLock {
        if (strict) mergePendingPortableLedgers()
        withContext(Dispatchers.IO) {
            try {
                val path = BudgetLedgerCoordinator.ledgerKey(costLedgerFile)
                if (java.nio.file.Files.notExists(costLedgerFile.toPath())) {
                    actualCostLedgerCache.remove(path)
                    return@withContext emptyList()
                }
                val key = LedgerCacheKey(
                    canonicalPath = path,
                    lastModified = costLedgerFile.lastModified(),
                    length = costLedgerFile.length(),
                    ledgerVersion = BudgetLedgerCoordinator.currentLedgerVersion(costLedgerFile),
                    strict = strict
                )
                actualCostLedgerCache[path]?.takeIf { it.key == key }?.let { cached ->
                    return@withContext cached.entries
                }
                val parsed = ActualCostLedgerAnalyzer.parseLines(costLedgerFile.readLines(Charsets.UTF_8), strict)
                actualCostLedgerCache[path] = CachedLedgerSnapshot(key = key, entries = parsed)
                parsed
            } catch (e: CancellationException) {
                throw e
            } catch (error: Exception) {
                if (strict) throw error
                emptyList()
            }
        }
    }

internal suspend fun DramaRepository.buildLedgerShotContext(strict: Boolean = false): Map<String, LedgerShotContext> =
    buildLedgerContext(strict, emptyList()).shots

private data class LedgerContext(val shots: Map<String, LedgerShotContext>, val chapters: List<LedgerShotContext>)

private suspend fun DramaRepository.buildLedgerContext(strict: Boolean, entries: List<ActualCostLedgerEntry>): LedgerContext {
    val projects = try {
        dao.observeProjects().first()
    } catch (ce: CancellationException) {
        throw ce
    } catch (e: Exception) {
        if (strict) throw e
        emptyList()
    }
    val requested = entries.filter { it.projectId.isNotBlank() && !it.historicalCopy }
        .groupBy({ it.projectId.trim() }, { it.episodeId.trim() })
    val chapterLabels = mutableListOf<LedgerShotContext>()
    val context = HashMap<String, LedgerShotContext>()
    for (project in projects) {
        val projectLabel = project.title.ifBlank { "未命名项目" }
        val episodes = try {
            dao.getEpisodeSummaries(project.id)
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            if (strict) throw e
            emptyList()
        }
        val episodeLabels = episodes.associate { ep ->
            ep.id to chapterDisplayLabel(ep.episodeNumber, ep.title)
        }
        val shots = try {
            dao.getShotProjectRefsByProject(project.id)
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            if (strict) throw e
            emptyList()
        }
        for (shot in shots) {
            context[shot.id] = LedgerShotContext(
                episodeId = shot.episodeId,
                episodeLabel = episodeLabels[shot.episodeId].orEmpty(),
                projectId = project.id,
                projectLabel = projectLabel
            )
        }
        val ids = requested[project.id]?.toSet() ?: continue
        chapterLabels += LedgerShotContext(projectId = project.id, projectLabel = projectLabel)
        if (ids.none { it.isNotEmpty() }) continue
        val chapters = try {
            withContext(Dispatchers.IO) { comicBookStore.listChapters(project.id) }
        } catch (_: java.io.IOException) {
            continue
        }
        for (chapter in chapters) {
            if (chapter.id in ids) chapterLabels += LedgerShotContext(
                chapter.id, chapterDisplayLabel(chapter.chapterNumber, chapter.title), project.id, projectLabel
            )
        }
    }
    return LedgerContext(context, chapterLabels)
}

internal suspend fun DramaRepository.summarizeActualCostLedgerImpl(recentLimit: Int): ActualCostLedgerSummary {
    val entries = readBudgetEntries(strict = false).filter { it.isVisibleCostDetail }
    if (entries.isEmpty()) return ActualCostLedgerSummary.EMPTY
    val context = buildLedgerContext(false, entries)
    return ActualCostLedgerAnalyzer.summarize(entries, context.shots, recentLimit, context.chapters)
}

internal suspend fun DramaRepository.getProjectActualCostCnyImpl(projectId: String, strict: Boolean = false): Double {
    val cleanId = projectId.trim()
    if (cleanId.isEmpty()) return 0.0
    val entries = readBudgetEntries(strict)
    if (entries.isEmpty()) return 0.0
    val needsShotContext = entries.any { entry ->
        entry.projectId.isBlank() &&
            entry.shotId.isNotBlank() &&
            entry.amountCny.isFinite() &&
            entry.amountCny > 0.0
    }
    val context = if (needsShotContext) buildLedgerShotContext(strict) else emptyMap()
    return ActualCostLedgerAnalyzer.projectTotals(entries, cleanId) { shotId ->
        context[shotId]?.projectId == cleanId
    }.amountCny
}


fun DramaRepository.estimateImageCallCostCny(config: ImageModelConfig): Double =
    ProductionCostEstimator.imagePricePerCallCny(config)



/** 预留用于并发记账和对账。缓存命中或明确拒单时释放，传输中断和写入失败时保留。 */
suspend fun <T> DramaRepository.withMediaBudgetReservation(
    projectId: String,
    estimatedCostCny: Double,
    stageLabel: String,
    beforeReserve: suspend () -> Unit = {},
    beforeDispatch: suspend () -> Unit = {},
    reserveOnFirstPost: Boolean = false,
    block: suspend (charge: suspend (ActualCostLedgerEntry) -> Unit) -> T
): T {
    val safeCost = estimatedCostCny.takeIf { it.isFinite() && it >= 0.0 } ?: run {
        java.util.logging.Logger.getLogger("BudgetLedger").warning("调用估价不可用，仅记录实际费用（$stageLabel）")
        0.0
    }
    suspend fun reserve(): BudgetReservation? = if (safeCost > 0.0) {
        BudgetLedgerCoordinator.reserveBudget(
            ledgerFile = costLedgerFile,
            projectId = projectId,
            estimatedCostCny = safeCost,
            label = stageLabel
        ) {
            assertWithinBudget(
                projectId = projectId,
                estimatedNextCostCny = safeCost,
                stageLabel = stageLabel
            )
            beforeReserve()
        }
    } else {
        beforeReserve()
        null
    }

    val deferred = reserveOnFirstPost && safeCost > 0.0
    var reservation = if (deferred) null else reserve()
    var chargeAttempted = false
    var appendFailed = false
    val charge: suspend (ActualCostLedgerEntry) -> Unit = { entry ->
        chargeAttempted = true
        withContext(NonCancellable) {
            val linkedEntry = entry.copy(
                imageRequest = currentCoroutineContext()[ModelSubmission]?.imageRequest ?: entry.imageRequest,
                reservationId = reservation?.id.orEmpty(),
                operationId = currentCoroutineContext()[OperationCosts]?.id ?: entry.operationId,
                batchOperationId = currentCoroutineContext()[BatchCostContext]?.operationId
                    ?: entry.batchOperationId
            )
            if (!actualCostLedger.appendWithStatus(linkedEntry)) appendFailed = true
        }
    }

    val submission = ModelSubmission(beforeBackoff = {
        reservation?.let { BudgetLedgerCoordinator.markRejected(it) }
    }) { retry ->
        if (deferred && !retry) reservation = reserve()
        beforeDispatch()
        requireProductionAllowed(projectId)
        reservation?.let { BudgetLedgerCoordinator.beginDispatch(it) }
    }
    try {
        beforeDispatch()
        requireProductionAllowed(projectId)
        return withContext(submission) { block(charge) }
    } finally {
        val toRelease = reservation
        if (toRelease != null) {
            withContext(NonCancellable) {
                // Only the submission response can release a rejected charge. A later GET cannot.
                if (appendFailed || (submission.unresolved && !chargeAttempted)) {
                    BudgetLedgerCoordinator.markAwaitingReconciliation(toRelease)
                    // 写入失败时保留预留以便对账。
                    runCatching {
                        dao.insertTaskLog(
                            TaskLogEntry(
                                id = UUID.randomUUID().toString(),
                                timestamp = System.currentTimeMillis(),
                                providerName = stageLabel,
                                shotId = "",
                                action = if (appendFailed) "LEDGER_WRITE_FAILED" else "BUDGET_RECONCILE",
                                httpCode = 0,
                                success = false,
                                message = "请求费用待核实，预估 ¥${String.format(Locale.US, "%.2f", toRelease.amountCny)}（$stageLabel，${toRelease.id}）"
                            ).toEntity()
                        )
                    }
                } else {
                    BudgetLedgerCoordinator.releaseReservation(toRelease)
                }
            }
        }
    }
}

internal suspend fun DramaRepository.assertWithinBudgetImpl(
    projectId: String,
    estimatedNextCostCny: Double,
    stageLabel: String
) {
    requireProductionAllowed(projectId)
    if (estimatedNextCostCny == 0.0) return
    try {
        BudgetLedgerCoordinator.withLedgerLock { mergePendingPortableLedgers() }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        java.util.logging.Logger.getLogger("BudgetLedger").log(
            java.util.logging.Level.WARNING, "导入费用暂未合并，稍后重试（$stageLabel）", e
        )
    }
}

internal suspend fun DramaRepository.exportActualCostLedgerCsvImpl(): Result<File> = runSuspendCatching {
    val entries = readBudgetEntries(strict = false).filter { it.isVisibleCostDetail }
    require(entries.isNotEmpty()) { "账本暂无记录，无需导出" }
    val context = buildLedgerContext(false, entries)
    val csv = ActualCostLedgerAnalyzer.toCsv(entries, context.shots, context.chapters)
    withContext(Dispatchers.IO) {
        if (!exportsDir.exists()) exportsDir.mkdirs()
        val outFile = File(exportsDir, "actual_cost_ledger_${System.currentTimeMillis()}.csv")
        val tmp = File(exportsDir, ".${outFile.name}.tmp")
        tmp.writeText(csv, Charsets.UTF_8)
        if (!tmp.renameTo(outFile)) {
            tmp.copyTo(outFile, overwrite = true)
            runCatching { tmp.delete() }
        }
        outFile
    }
}

internal suspend fun DramaRepository.clearActualCostLedgerImpl(): Int =
    BudgetLedgerCoordinator.withLedgerLock {
        check(BudgetLedgerCoordinator.pendingReservations(costLedgerFile).isEmpty()) {
            "存在执行中或待核销的费用预留，请结算后再清空账本"
        }
        val entries = readBudgetEntries()
        val removed = entries.count { it.action != BUDGET_CARRY }
        if (removed == 0) return@withLedgerLock 0
        // One atomic replacement: an interrupted clear can neither lose nor double the spend.
        // Keep original timestamps (local month boundaries), operation IDs and copy semantics.
        val context = if (entries.any { it.projectId.isBlank() && it.shotId.isNotBlank() && it.amountCny > 0 })
            buildLedgerShotContext(strict = true) else emptyMap()
        withContext(Dispatchers.IO) {
            val path = BudgetLedgerCoordinator.ledgerKey(costLedgerFile)
            val carry = buildString {
                entries.filter { it.amountCny > 0 }.forEach { entry ->
                    val project = entry.projectId.ifBlank { context[entry.shotId]?.projectId.orEmpty() }
                    val row = ActualCostLedgerEntry(
                        id = entry.id, timestamp = entry.timestamp, projectId = project,
                        shotId = if (project.isBlank()) entry.shotId else "", providerId = "", providerName = "",
                        modelName = "", action = BUDGET_CARRY, durationSeconds = 0, amountCny = entry.amountCny,
                        operationId = entry.operationId, batchOperationId = entry.batchOperationId,
                        historicalCopy = entry.historicalCopy
                    )
                    appendLine(kotlinx.serialization.json.Json.encodeToString(ActualCostLedgerEntry.serializer(), row))
                }
            }
            atomicWriteText(costLedgerFile, carry)
            actualCostLedgerCache.remove(path)
            BudgetLedgerCoordinator.bumpLedgerVersion(costLedgerFile)
            removed
        }
    }



/**
 * 分镜局部修图（修手 / 修脸 / 改微表情 / 清理噪点）：基于当前成图引导重绘，保留整体构图与光影。
 */
internal suspend fun DramaRepository.repairShotRegionImpl(
    shotId: String,
    instruction: String,
    denoiseStrength: Float? = null,
    maskLocalPath: String? = null,
    wardrobeEdit: WardrobeDishevelment? = null
): Result<StoryboardShot> = withShotImageAction(shotId) {
    val baseInstruction = instruction.trim()
    require(baseInstruction.isNotEmpty()) { "局部修图指令不能为空" }
    val effectiveWardrobe = wardrobeEdit ?: WardrobeDishevelment.NEAT
    val cleanInstructionBase = if (effectiveWardrobe.promptDirective.isNotBlank()) {
        "$baseInstruction。服装调整要求：${effectiveWardrobe.promptDirective}（原提示词中“保持服装不变”仅适用于未被本次指定的部位，本次指定的服装变化优先执行）"
    } else {
        baseInstruction
    }
    val svc = imageService ?: error("文生图服务未初始化")
    val shot = dao.getShot(shotId)?.toDomain() ?: error("未找到分镜")
    val repairShotCharsEarly = withContext(Dispatchers.IO) { dao.getCharacters(shot.projectId).map { it.toDomain() } }
        .filter { it.id in shot.characterIds }
    val cleanInstruction = if (effectiveWardrobe == WardrobeDishevelment.FULLY_UNDRESSED && repairShotCharsEarly.isNotEmpty()) {
        val genderClauses = repairShotCharsEarly.joinToString("；") { ch ->
            "${ch.name}：" + com.huangguo.drama.data.remote.ComfyDanbooruTagCompiler.fullUndressCharacterPhrase(characterCueText(ch))
        }
        "$cleanInstructionBase（本次按角色分别执行：$genderClauses）"
    } else {
        cleanInstructionBase
    }
    requireShotEditable(shot)
    val localOriginal = resolveExistingLocalFile(shot.keyframeLocalPath)
        ?: error("本镜尚无本地成图，请先生成或导入图片后再局部修图")
    val prepared = prepareShotImage(shot)
    val imgCfg = prepared.config
    if (imgCfg.providerType != ImageProviderType.LOCAL_KEYFRAME && !imgCfg.isReadyForRemote()) {
        error("绘图模型未就绪（${imgCfg.providerType.displayName} 缺少接口地址或 API Key）")
    }
    val originalRef = if (imgCfg.usesLocalAssetUpload()) {
        localOriginal.absolutePath
    } else {
        uploadLocalImageToHost(localOriginal).getOrThrow().trim().also {
            require(it.startsWith("https://", true) || it.startsWith("http://", true)) {
                "原图上传图床失败，无法提交局部修图"
            }
        }
    }
    val localMask = maskLocalPath?.trim()?.takeIf(String::isNotEmpty)?.let {
        resolveExistingLocalFile(it) ?: error("蒙版文件不存在，已取消局部修图")
    }
    val effectiveImgCfg = prepared.preview.settings.applyComfyOverrides(imgCfg)
    val estImageCost = estimateImageCallCostCny(imgCfg)
    val effectiveDenoise = (denoiseStrength ?: prepared.preview.settings.denoiseStrength ?: 0.55f)
        .coerceIn(0.15f, 0.95f)
        .toDouble()
    val baseRepairNegative = prepared.preview.settings.activeNegativeOverride(prepared.preview.mode)
        ?: prepared.preview.automaticNegativePrompt
    val repairNegativePrompt = if (effectiveWardrobe.suppressesBaseWardrobe) {
        PromptCompiler.mergeNegativeTokens(
            baseRepairNegative,
            effectiveWardrobe.antiReclothingNegativeTokens
        )
    } else {
        baseRepairNegative
    }
    val repairCloudSettings = if (wardrobeEdit != null && wardrobeEdit != WardrobeDishevelment.NEAT) {
        prepared.preview.settings.copy(wardrobeState = wardrobeEdit, characterWardrobeStates = emptyMap())
    } else {
        prepared.preview.settings
    }
    val generated = try {
        val maskRefUrl = localMask?.let { uploadFileForShotConfig(it, imgCfg, "蒙版上传失败，已取消局部修图") }
        val effectiveSeed = prepared.preview.settings.seed ?: prepared.seed
        val effectiveAspectRatio = prepared.preview.settings.effectiveAspectRatio(prepared.project.aspectRatio)
        val checkShotReady: suspend () -> Unit = {
            check(dao.getShot(shotId)?.toDomain() == shot && !isShotLocked(shotId)) {
                "分镜已变化或锁定，已取消局部修图"
            }
        }
        val runRepair: suspend (ImageModelConfig, String, String?) -> ImageGenerationResult = { cfg, origRef, maskRef ->
            val repairCall: suspend () -> ImageGenerationResult = {
                svc.editPanelRegion(
                    config = cfg,
                    originalReferenceUrl = origRef,
                    maskReferenceUrl = maskRef,
                    editInstruction = cleanInstruction,
                    outputName = "kf_repair_${shot.id}_${System.currentTimeMillis()}",
                    aspectRatio = effectiveAspectRatio,
                    seed = effectiveSeed,
                    negativePrompt = repairNegativePrompt,
                    originalImageFile = localOriginal,
                    maskImageFile = localMask,
                    denoise = effectiveDenoise
                )
            }
            if (cfg.providerType == ImageProviderType.COMFYUI) {
                val (basePosTags, baseNegTags) = repairCloudSettings.extractComfyStructuredTags(
                    shotCharacterCount = shot.characterIds.size.coerceAtLeast(1)
                )
                val (anatomyTags, anatomyNegs) = fullUndressStructuredTags(
                    repairCloudSettings, repairShotCharsEarly, repairCloudSettings.wardrobeState
                )
                withContext(
                    ComfyUiPanelContext(
                        panelIndex = (shot.shotIndex - 1).coerceAtLeast(0),
                        filenamePrefix = "huangguo_shot",
                        structuredDirectorTags = (basePosTags + anatomyTags).distinct(),
                        structuredDirectorNegatives = (baseNegTags + anatomyNegs).distinct(),
                        wardrobeState = repairCloudSettings.wardrobeState.name
                    )
                ) { repairCall() }
            } else {
                withShotCloudContext(prepared.project, shot, repairCloudSettings, cfg, emptyList()) { repairCall() }
            }
        }
        executeWithShotModerationFallback(
            context = ShotFallbackContext(
                primaryConfig = imgCfg,
                project = prepared.project,
                shot = shot,
                stageLabel = "分镜局部修图(${imgCfg.providerType.displayName})",
                action = "IMAGE_KEYFRAME_REPAIR"
            ),
            beforeFallbackDispatch = checkShotReady,
            primaryBlock = {
                withMediaBudgetReservation(
                    projectId = prepared.project.id,
                    estimatedCostCny = estImageCost,
                    stageLabel = "分镜局部修图(${imgCfg.providerType.displayName})",
                    beforeDispatch = {
                        checkShotReady()
                        verifyMediaPlanImage(imgCfg, shotId)
                        check(readShotImageSettings(shot) == prepared.preview.settings &&
                            resolveShotImageConfig(shot, prepared.preview.settings).sameBillingRoute(imgCfg)) {
                            "绘图模型或分镜设置已变化，请重新确认"
                        }
                    }
                ) { charge ->
                    val result = runRepair(effectiveImgCfg, originalRef, maskRefUrl)
                    if (result.usedRemote && estImageCost > 0.0) {
                        charge(
                            ActualCostLedgerEntry(
                                id = UUID.randomUUID().toString(),
                                timestamp = System.currentTimeMillis(),
                                shotId = shot.id,
                                providerId = imgCfg.providerType.id,
                                providerName = imgCfg.providerType.displayName,
                                modelName = imgCfg.modelName,
                                action = "IMAGE_KEYFRAME_REPAIR",
                                durationSeconds = 0,
                                amountCny = estImageCost,
                                outcome = "SUCCEEDED",
                                costBasis = "provider_rate_estimate",
                                stage = "IMAGE",
                                projectId = prepared.project.id,
                                episodeId = shot.episodeId,
                                quantity = 1.0,
                                unit = "image"
                            )
                        )
                    }
                    result
                }
            },
            fallbackBlock = { fbCfg ->
                val fbOrigRef = uploadFileForShotConfig(localOriginal, fbCfg, "原图上传图床失败，无法提交兜底局部修图")
                val fbMaskRef = localMask?.let { m ->
                    uploadFileForShotConfig(m, fbCfg, "蒙版上传图床失败，已取消局部修图")
                }
                runRepair(fbCfg, fbOrigRef, fbMaskRef)
            }
        )
    } finally {
        if (localMask != null && localMask.name.startsWith("shot_mask_")) {
            runCatching { localMask.delete() }
        }
    }
    val now = System.currentTimeMillis()
    val updated = lockedShotsMutex.withLock {
        runInRoomTransaction {
            val latest = dao.getShot(shotId)?.toDomain() ?: error("分镜已删除")
            check(latest == shot && !isShotLocked(shotId) && !latest.hasActiveShotWork()) {
                "局部修复期间分镜已修改、锁定或生成中，已放弃覆盖"
            }
            val nextShot = latest.copy(
                modelName = generated.modelName,
                keyframeLocalPath = generated.localFile.absolutePath,
                status = ShotStatus.COMPLETED,
                progressPercent = 100,
                errorMessage = "",
                updatedAt = now
            )
            dao.invalidateEpisodeExport(latest.episodeId)
            dao.upsertShots(listOf(nextShot.toEntity()))
            nextShot
        }
    }
    val previousKeyframe = shot.keyframeLocalPath.trim()
    if (previousKeyframe.isNotEmpty() && previousKeyframe != generated.localFile.absolutePath && resolveExistingLocalFile(previousKeyframe) != null) {
        runCatching {
            val curSettings = readShotImageSettings(updated)
            val nextHistory = ShotImageSettings.appendKeyframeHistory(curSettings.keyframeHistory, previousKeyframe)
            if (nextHistory != curSettings.keyframeHistory) {
                writeShotImageSettings(updated, curSettings.copy(keyframeHistory = nextHistory))
            }
        }
    }
    updated
}
/**
 * 单镜一键连抽多张候选图（自动递增 Seed），结果全部存入 keyframeHistory 供并排对比挑选。
 */
internal suspend fun DramaRepository.generateShotKeyframeCandidatesImpl(
    shotId: String,
    count: Int
): Result<Int> = withShotImageAction(shotId) {
    val drawCount = count.coerceIn(2, 4)
    val svc = imageService ?: error("文生图服务未初始化")
    val shot = dao.getShot(shotId)?.toDomain() ?: error("未找到分镜")
    requireShotEditable(shot)
    val prepared = prepareShotImage(shot)
    val imgCfg = prepared.config
    if (imgCfg.providerType != ImageProviderType.LOCAL_KEYFRAME && !imgCfg.isReadyForRemote()) {
        error("绘图模型未就绪（${imgCfg.providerType.displayName} 缺少接口地址或 API Key）")
    }
    val project = prepared.project
    val preview = prepared.preview
    val resolvedRefs = resolveShotReferencesWithHeadCrop(
        project = project,
        shot = shot,
        settings = preview.settings,
        imgCfg = imgCfg,
        automaticReferences = prepared.automaticReferences,
        referenceLimit = preview.referenceLimit,
        uploadErrorMessage = "分镜参考图上传失败，未提交连抽"
    )
    val effectiveImgCfg = preview.settings.applyComfyOverrides(imgCfg)
    val controlNetPath = preview.settings.controlNetOverride?.referenceImagePath?.trim()?.takeIf(String::isNotEmpty)
    val effectiveAspectRatio = preview.settings.effectiveAspectRatio(project.aspectRatio)
    val baseSeed = preview.settings.seed ?: prepared.seed ?: (kotlin.math.abs(System.nanoTime() % 2_000_000_000L).coerceAtLeast(1L))
    val estSingleCost = estimateImageCallCostCny(imgCfg)
    val checkShotReady: suspend () -> Unit = {
        check(dao.getShot(shotId)?.toDomain() == shot && !isShotLocked(shotId)) {
            "分镜已变化或锁定，已取消后续连抽"
        }
    }

    val producedPaths = mutableListOf<String>()
    var activeModel = ""
    var cachedFallbackRefs: Pair<String, ResolvedShotReferences>? = null
    try {
        for (idx in 0 until drawCount) {
            val drawSeed = baseSeed + idx
            val generated = executeWithShotModerationFallback(
                context = ShotFallbackContext(
                    primaryConfig = imgCfg,
                    project = project,
                    shot = shot,
                    stageLabel = "分镜连抽 ${idx + 1}/$drawCount(${imgCfg.providerType.displayName})",
                    action = "IMAGE_KEYFRAME_CANDIDATE"
                ),
                beforeFallbackDispatch = checkShotReady,
                primaryBlock = {
                    withMediaBudgetReservation(
                        projectId = project.id,
                        estimatedCostCny = estSingleCost,
                        stageLabel = "分镜连抽 ${idx + 1}/$drawCount(${imgCfg.providerType.displayName})",
                        beforeDispatch = {
                            checkShotReady()
                            verifyMediaPlanImage(imgCfg, shotId)
                            check(readShotImageSettings(shot) == preview.settings &&
                                resolveShotImageConfig(shot, preview.settings).sameBillingRoute(imgCfg)) {
                                "绘图模型或分镜设置已变化，请重新确认"
                            }
                        }
                    ) { charge ->
                        val result = withShotCloudContext(project, shot, preview.settings, effectiveImgCfg, resolvedRefs.bindings) {
                            svc.generateKeyframe(
                                config = effectiveImgCfg,
                                prompt = preview.positivePrompt,
                                shotLabel = "镜#${shot.shotIndex} · 候选${idx + 1}",
                                outputName = "kf_${shot.id}_c${idx + 1}_${System.currentTimeMillis()}",
                                accentColor = project.coverColorStart,
                                secondaryColor = project.coverColorEnd,
                                referenceImageUrls = resolvedRefs.refUrls,
                                aspectRatio = effectiveAspectRatio,
                                seed = drawSeed,
                                negativePrompt = preview.negativePrompt,
                                strictReferences = preview.mode == ShotImageMode.IMAGE_TO_IMAGE,
                                denoise = preview.settings.denoiseStrength?.toDouble(),
                                controlNetImagePath = controlNetPath
                            )
                        }
                        if (result.usedRemote && estSingleCost > 0.0) {
                            charge(
                                ActualCostLedgerEntry(
                                    id = UUID.randomUUID().toString(),
                                    timestamp = System.currentTimeMillis(),
                                    shotId = shot.id,
                                    providerId = imgCfg.providerType.id,
                                    providerName = imgCfg.providerType.displayName,
                                    modelName = imgCfg.modelName,
                                    action = "IMAGE_KEYFRAME_CANDIDATE",
                                    durationSeconds = 0,
                                    amountCny = estSingleCost,
                                    outcome = "SUCCEEDED",
                                    costBasis = "provider_rate_estimate",
                                    stage = "IMAGE",
                                    projectId = project.id,
                                    episodeId = shot.episodeId,
                                    quantity = 1.0,
                                    unit = "image"
                                )
                            )
                        }
                        result
                    }
                },
                fallbackBlock = { fbCfg ->
                    val cacheKey = "${fbCfg.modelName}|${fbCfg.usesLocalAssetUpload()}|${fbCfg.effectiveReferenceLimit()}"
                    val fbRefs = cachedFallbackRefs?.takeIf { it.first == cacheKey }?.second
                        ?: resolveShotReferencesWithHeadCrop(
                            project = project,
                            shot = shot,
                            settings = preview.settings,
                            imgCfg = fbCfg,
                            automaticReferences = prepared.automaticReferences,
                            referenceLimit = fbCfg.effectiveReferenceLimit(),
                            uploadErrorMessage = "分镜参考图上传失败，未提交兜底连抽"
                        ).also { cachedFallbackRefs = cacheKey to it }
                    withShotCloudContext(project, shot, preview.settings, fbCfg, fbRefs.bindings) {
                        svc.generateKeyframe(
                            config = fbCfg,
                            prompt = preview.positivePrompt,
                            shotLabel = "镜#${shot.shotIndex} · 候选${idx + 1}",
                            outputName = "kf_${shot.id}_c${idx + 1}_${System.currentTimeMillis()}",
                            accentColor = project.coverColorStart,
                            secondaryColor = project.coverColorEnd,
                            referenceImageUrls = fbRefs.refUrls,
                            aspectRatio = effectiveAspectRatio,
                            seed = drawSeed,
                            negativePrompt = preview.negativePrompt,
                            strictReferences = preview.mode == ShotImageMode.IMAGE_TO_IMAGE,
                            denoise = preview.settings.denoiseStrength?.toDouble(),
                            controlNetImagePath = controlNetPath
                        )
                    }
                }
            )
            if (producedPaths.isEmpty()) activeModel = generated.modelName
            producedPaths += generated.localFile.absolutePath
        }
    } catch (err: Throwable) {
        if (producedPaths.isNotEmpty()) {
            withContext(NonCancellable + Dispatchers.IO) {
                runCatching {
                    val existing = dao.getShot(shotId)?.toDomain() ?: return@runCatching
                    val curSettings = readShotImageSettings(existing)
                    var savedHistory = curSettings.keyframeHistory
                    for (candidate in producedPaths.asReversed()) {
                        savedHistory = ShotImageSettings.appendKeyframeHistory(savedHistory, candidate)
                    }
                    if (savedHistory != curSettings.keyframeHistory) {
                        writeShotImageSettings(existing, curSettings.copy(keyframeHistory = savedHistory))
                    }
                }
            }
        }
        throw err
    }

    val newActive = producedPaths.first()
    val committedShot = lockedShotsMutex.withLock {
        runInRoomTransaction {
            val latest = dao.getShot(shotId)?.toDomain() ?: error("分镜已删除")
            check(latest == shot && !isShotLocked(shotId) && !latest.hasActiveShotWork()) {
                "连抽期间分镜已变化、锁定或生成中，已放弃覆盖"
            }
            val updatedShot = latest.copy(
                modelName = activeModel,
                keyframeLocalPath = newActive,
                status = ShotStatus.COMPLETED,
                progressPercent = 100,
                errorMessage = "",
                updatedAt = System.currentTimeMillis()
            )
            dao.invalidateEpisodeExport(latest.episodeId)
            dao.upsertShot(updatedShot.toEntity())
            updatedShot
        }
    }
    val previousActive = shot.keyframeLocalPath.trim()
    val curSettings = readShotImageSettings(committedShot)
    var updatedHistory = curSettings.keyframeHistory
    if (previousActive.isNotEmpty() && previousActive != newActive && resolveExistingLocalFile(previousActive) != null) {
        updatedHistory = ShotImageSettings.appendKeyframeHistory(updatedHistory, previousActive)
    }
    for (candidate in producedPaths.drop(1).asReversed()) {
        updatedHistory = ShotImageSettings.appendKeyframeHistory(updatedHistory, candidate)
    }
    writeShotImageSettings(committedShot, curSettings.copy(keyframeHistory = updatedHistory))
    producedPaths.size
}

private fun characterCueText(ch: com.huangguo.drama.domain.model.CharacterAsset): String =
    "${ch.roleTag} ${ch.name} ${ch.appearancePrompt}"

/**
 * 计算全褪镜头需要额外注入的英文 ComfyUI 正/负标签：
 * 女性维持原解剖标签，男性下身改为白光圣光标签；只对处于全褪状态的角色统计性别线索。
 */
internal fun fullUndressStructuredTags(
    settings: ShotImageSettings,
    shotChars: List<com.huangguo.drama.domain.model.CharacterAsset>,
    globalWardrobe: WardrobeDishevelment
): Pair<List<String>, List<String>> {
    val undressedChars = shotChars.filter { ch ->
        val st = settings.characterWardrobeStates[ch.id]
            ?: settings.characterWardrobeStates[ch.name]
            ?: globalWardrobe
        st == WardrobeDishevelment.FULLY_UNDRESSED
    }
    if (globalWardrobe != WardrobeDishevelment.FULLY_UNDRESSED && undressedChars.isEmpty()) {
        return emptyList<String>() to emptyList()
    }
    val compiler = com.huangguo.drama.data.remote.ComfyDanbooruTagCompiler
    val genderSource = undressedChars.joinToString(" ") { characterCueText(it) }
    val pos = compiler.fullUndressAnatomyTags(genderSource)
    val neg = if (undressedChars.isNotEmpty()) compiler.fullUndressAnatomyNegatives(genderSource) else emptyList()
    return pos to neg
}
