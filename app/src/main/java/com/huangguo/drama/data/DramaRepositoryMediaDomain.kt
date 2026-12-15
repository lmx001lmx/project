package com.huangguo.drama.data

import com.huangguo.drama.data.local.CharacterVariantStore
import com.huangguo.drama.data.local.EpisodeEntity
import com.huangguo.drama.data.local.ShotSfxMixStore
import com.huangguo.drama.data.local.toDomain
import com.huangguo.drama.data.local.toEntity
import com.huangguo.drama.data.remote.AutoEpisodeDirector
import com.huangguo.drama.data.remote.AutoProductionProgress
import com.huangguo.drama.data.remote.AutoProductionSummary
import com.huangguo.drama.data.remote.MultiEpisodeProductionReport
import com.huangguo.drama.data.remote.PromptCompiler
import com.huangguo.drama.data.remote.BudgetExceededException
import com.huangguo.drama.data.remote.BudgetLedgerCoordinator
import com.huangguo.drama.data.remote.BudgetReservation
import com.huangguo.drama.data.remote.ModelSubmission
import com.huangguo.drama.domain.ProductionCostEstimate
import com.huangguo.drama.domain.ProductionCostEstimator
import com.huangguo.drama.domain.hasPendingRemoteTask
import com.huangguo.drama.domain.model.ActualCostLedgerEntry
import com.huangguo.drama.domain.model.ImageModelConfig
import com.huangguo.drama.domain.model.ImageProviderType
import com.huangguo.drama.domain.model.LipSyncModelConfig
import com.huangguo.drama.domain.model.ShotStatus
import com.huangguo.drama.domain.model.ShotTake
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.domain.model.SubtitleStylePreset
import com.huangguo.drama.domain.model.TaskLogEntry
import com.huangguo.drama.domain.model.TtsModelConfig
import com.huangguo.drama.domain.model.TtsProviderType
import com.huangguo.drama.domain.model.VideoAspectRatio
import com.huangguo.drama.domain.model.VideoProviderType
import com.huangguo.drama.media.BuiltInSfxSynthesizer
import com.huangguo.drama.media.FilmColorGrade
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import com.huangguo.drama.media.FrameExtractorHelper
import com.huangguo.drama.media.GainAndFadeAudioProcessor
import android.media.MediaMetadataRetriever
import com.huangguo.drama.media.EpisodeMediaComposer
import com.huangguo.drama.media.RenderFingerprintCache
import com.huangguo.drama.media.ShotRenderSegment
import com.huangguo.drama.media.SubtitleBurnInConfig
import com.huangguo.drama.media.TransitionDurationPreset
import com.huangguo.drama.media.WatermarkConfig
import com.huangguo.drama.media.StorageSpaceGuard
import com.huangguo.drama.media.VideoQualityInspector
import com.huangguo.drama.media.QaVerdict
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
import com.huangguo.drama.domain.model.LipSyncProviderType
import com.huangguo.drama.media.ExportQualityPreset
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil

// TTS audio, lip-sync, keyframes, frame extraction, video assembly/takes, and cost estimation/ledger.

internal suspend fun DramaRepository.generateShotKeyframeImpl(
    shotId: String,
    expected: StoryboardShot? = null
): Result<StoryboardShot> = runSuspendCatching {
    val svc = imageService ?: error("文生图服务未初始化")
    val shot = dao.getShot(shotId)?.toDomain() ?: error("未找到分镜")
    check(expected == null || expected == shot) { "分镜已变化，已取消关键帧生成" }
    currentCoroutineContext()[MediaGenerationPlan]?.requireOriginal(shot)
    requireShotEditable(shot)
    val project = dao.getProject(shot.projectId)?.toDomain() ?: error("项目不存在")
    val chars = dao.getCharacters(project.id).map { it.toDomain() }
    val scene = shot.sceneId.takeIf { it.isNotBlank() }?.let { dao.getScene(it)?.toDomain() }
    val imgCfg = resolveImageConfigForProject(project.id)
    verifyMediaPlanImage(imgCfg)
    val turnaroundCharacterIds = getTurnaroundCharacterIds(project.id)
    val styleControls = getProjectStyleControls(project.id)
    val glossary = withContext(Dispatchers.IO) { getProjectGlossary(project.id) }
    val effectiveProject = applyStyleControlsToProject(project, styleControls)
    val continuityDirectives = resolveContinuityDirectivesForShot(
        projectId = project.id,
        shot = shot,
        characters = chars,
        scene = scene
    )
    val episodeNumber = dao.getEpisode(shot.episodeId)?.episodeNumber ?: 1
    val resolvedVariantsByCharId = withContext(Dispatchers.IO) {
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
    val effectiveChars = chars.map { ch ->
        val variant = resolvedVariantsByCharId[ch.id] ?: return@map ch
        val mergedAppearance = listOf(ch.appearancePrompt, variant.appearanceDelta)
            .filter { it.isNotBlank() }
            .joinToString("，")
        val mergedWardrobe = variant.wardrobeOverride.ifBlank { ch.wardrobePrompt }
        ch.copy(
            appearancePrompt = mergedAppearance,
            wardrobePrompt = mergedWardrobe
        )
    }
    val prompt = PromptCompiler.compileKeyframePrompt(
        project = effectiveProject,
        shot = shot,
        characters = effectiveChars,
        scene = scene,
        turnaroundCharacterIds = turnaroundCharacterIds,
        continuityDirectives = continuityDirectives,
        resolvedCharacterVariants = resolvedVariantsByCharId,
        customNegativePrompt = glossary.customNegativePrompt
    )
    val hostCfg = configStore.getImageHostConfig()
    val activeUploader = imageHostUploader?.takeIf { isImageHostReady(hostCfg) }
    val refUrls = buildList {
        for (ch in chars.filter { it.id in shot.characterIds }) {
            val variant = resolvedVariantsByCharId[ch.id]
            val variantRemoteUrl = variant?.preferredImageUrl?.trim().orEmpty()
            val variantLocalFile = variant?.preferredImagePath?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?.let(::File)
                ?.takeIf { it.exists() && it.isFile && it.length() > 0L }
            val resolvedRef = when {
                variantRemoteUrl.isNotBlank() -> variantRemoteUrl
                variantLocalFile != null -> {
                    if (activeUploader != null) {
                        runSuspendCatching { activeUploader.uploadImage(hostCfg, variantLocalFile) }
                            .getOrDefault("")
                            .ifBlank { variantLocalFile.absolutePath }
                    } else {
                        variantLocalFile.absolutePath
                    }
                }
                ch.referenceImageUrl.isNotBlank() -> ch.referenceImageUrl
                else -> {
                    val turnaroundFile = withContext(Dispatchers.IO) {
                        getCharacterTurnaroundFile(ch.id)
                            ?.takeIf { it.exists() && it.isFile && it.length() > 0L }
                    }
                    when {
                        turnaroundFile == null -> ""
                        activeUploader != null -> {
                            runSuspendCatching { activeUploader.uploadImage(hostCfg, turnaroundFile) }
                                .getOrDefault("")
                                .ifBlank { turnaroundFile.absolutePath }
                        }
                        else -> turnaroundFile.absolutePath
                    }
                }
            }
            if (resolvedRef.isNotBlank()) {
                add(resolvedRef)
            }
        }
        scene?.referenceImageUrl?.takeIf { it.isNotBlank() }?.let { add(it) }
        styleControls.moodboardUrl.trim().takeIf {
            it.startsWith("http://", ignoreCase = true) || it.startsWith("https://", ignoreCase = true)
        }?.let { add(it) }
    }.distinct()
    val estImageCost = estimateImageCallCostCny(imgCfg)
    val generated = withMediaBudgetReservation(
        projectId = project.id,
        estimatedCostCny = estImageCost,
        stageLabel = "分镜关键帧生图(${imgCfg.providerType.displayName})",
        beforeDispatch = {
            verifyMediaPlanImage(imgCfg)
            check(dao.getShot(shotId)?.toDomain() == shot && !isShotLocked(shotId) && !isVideoGenerating(shotId)) {
                "分镜已变化或锁定，已取消关键帧生成"
            }
        }
    ) { charge ->
        val result = svc.generateKeyframe(
            config = imgCfg,
            prompt = prompt,
            shotLabel = "镜#${shot.shotIndex} · ${shot.scale.label}",
            outputName = "kf_${shot.id}_${System.currentTimeMillis()}",
            accentColor = project.coverColorStart,
            secondaryColor = project.coverColorEnd,
            referenceImageUrls = refUrls,
            aspectRatio = effectiveProject.aspectRatio,
            seed = styleControls.globalSeed,
            negativePrompt = glossary.customNegativePrompt
        )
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
    var publicUrl = generated.remoteUrl
    if (publicUrl.isBlank()) {
        val hostCfg = configStore.getImageHostConfig()
        val uploader = imageHostUploader
        if (isImageHostReady(hostCfg) && uploader != null) {
            publicUrl = runSuspendCatching { uploader.uploadImage(hostCfg, generated.localFile) }.getOrDefault("")
        }
    }
    saveProducedMedia(generated.localFile, "分镜 $shotId 已删除或变更，已放弃写入关键帧结果") {
        val latest = dao.getShot(shotId)?.takeIf { it.projectId == shot.projectId }?.toDomain()
            ?: return@saveProducedMedia null
        if (latest != shot || isShotLocked(shotId) || latest.hasActiveVideoWork() || isVideoGenerating(shotId)) return@saveProducedMedia null
        val updated = latest.copy(
            keyframeLocalPath = generated.localFile.absolutePath,
            firstFrameUrl = publicUrl,
            updatedAt = System.currentTimeMillis()
        ).invalidateChangedMedia(latest)
        dao.invalidateEpisodeExport(latest.episodeId)
        dao.upsertShot(updated.toEntity())
        updated
    }
}

internal suspend fun DramaRepository.extractPreviousTailFrameToShotImpl(
    shotId: String, expected: StoryboardShot? = null
): Result<StoryboardShot> = runSuspendCatching {
    val shot = dao.getShot(shotId)?.toDomain() ?: error("未找到分镜")
    check(expected == null || expected == shot) { "分镜已变化，跳过自动尾帧衔接" }
    requireShotEditable(shot)
    val episodeShots = dao.getEpisodeShots(shot.episodeId).map { it.toDomain() }.sortedBy { it.shotIndex }
    val inEpisodePrev = withContext(Dispatchers.IO) {
        episodeShots
            .filter { it.shotIndex < shot.shotIndex }
            .mapNotNull { candidate ->
                resolveShotVideoFile(candidate)?.let { candidate to it }
            }
            .lastOrNull()
    }
    val (prevShot, prevVideoFile) = inEpisodePrev ?: run {
        val currentEpisode = dao.getEpisode(shot.episodeId)?.toDomain()
        val prevEpisodes = if (currentEpisode != null) {
            dao.getProjectEpisodes(shot.projectId)
                .map { it.toDomain() }
                .filter { it.episodeNumber < currentEpisode.episodeNumber }
                .sortedByDescending { it.episodeNumber }
        } else {
            emptyList()
        }
        var crossChapterMatch: Pair<StoryboardShot, File>? = null
        for (prevEp in prevEpisodes) {
            val prevEpShots = dao.getEpisodeShots(prevEp.id)
                .map { it.toDomain() }
                .sortedBy { it.shotIndex }
            val matched = withContext(Dispatchers.IO) {
                prevEpShots.mapNotNull { candidate ->
                    resolveShotVideoFile(candidate)?.let { candidate to it }
                }.lastOrNull()
            }
            if (matched != null) {
                crossChapterMatch = matched
                break
            }
        }
        crossChapterMatch
    } ?: error("前序分镜尚未生成可用视频，无法抽取尾帧")

    val extracted = withContext(Dispatchers.IO) {
        if (!keyframesDir.exists()) keyframesDir.mkdirs()
        val tailFile = File(keyframesDir, "tail_${prevShot.id}_to_${shot.id}_${System.currentTimeMillis()}.jpg")
        FrameExtractorHelper.extractLastFrame(prevVideoFile, tailFile)
    } ?: error("尾帧提取失败")

    var publicUrl = ""
    val hostCfg = configStore.getImageHostConfig()
    val uploader = imageHostUploader
    if (isImageHostReady(hostCfg) && uploader != null) {
        publicUrl = runSuspendCatching { uploader.uploadImage(hostCfg, extracted) }.getOrDefault("")
    }
    saveProducedMedia(extracted, "分镜 $shotId 已删除或变更，已放弃写入尾帧结果") {
        val latest = dao.getShot(shotId)?.takeIf { it.projectId == shot.projectId }?.toDomain()
            ?: return@saveProducedMedia null
        if (latest != shot || isShotLocked(shotId) || isVideoGenerating(shotId) || dao.getShot(prevShot.id)?.toDomain() != prevShot) return@saveProducedMedia null
        val updated = latest.copy(
            keyframeLocalPath = extracted.absolutePath,
            firstFrameUrl = publicUrl,
            updatedAt = System.currentTimeMillis()
        ).invalidateChangedMedia(latest)
        dao.invalidateEpisodeExport(latest.episodeId)
        dao.upsertShot(updated.toEntity())
        updated
    }
}

private data class PlannedSpeechSegment(
    val config: TtsModelConfig,
    val text: String,
    val voiceId: String,
    val emotion: String = "neutral",
    val referenceAudioPath: String = "",
    val referenceAudioUrl: String = ""
)

/** Build the actual utterances, including pronunciation replacements and per-speaker settings. */
private suspend fun DramaRepository.speechSegments(shot: StoryboardShot, ttsCfg: TtsModelConfig): List<PlannedSpeechSegment> {
    val hasNarration = shot.narration.isNotBlank()
    val hasDialogue = shot.dialogue.isNotBlank()
    require(hasNarration || hasDialogue) { "当前分镜没有台词或旁白，无法生成配音" }
    val glossary = withContext(Dispatchers.IO) { getProjectGlossary(shot.projectId) }
    val spokenNarration = applyPronunciationGlossary(shot.narration, glossary.pronunciationMap)
    val chars = if (hasDialogue) dao.getCharacters(shot.projectId).map { it.toDomain() } else emptyList()
    val dialogueTurns = if (hasDialogue) {
        DramaRepository.parseDialogueTurns(shot.dialogue, chars, shot.characterIds)
            .map { turn ->
                turn.copy(text = applyPronunciationGlossary(turn.text, glossary.pronunciationMap))
            }
            .filter { it.text.isNotBlank() }
    } else {
        emptyList()
    }
    val speeds = if (hasDialogue) getCharacterVoiceSpeedMap() else emptyMap()
    return buildList {
        if (hasNarration && spokenNarration.isNotBlank()) {
            val project = dao.getProject(shot.projectId)?.toDomain()
            val narratorVoiceId = project?.narratorVoiceId?.trim()
                ?.takeIf { it.isNotBlank() }
                ?: ttsCfg.defaultVoiceId
            add(
                PlannedSpeechSegment(
                    config = ttsCfg,
                    text = spokenNarration,
                    voiceId = narratorVoiceId,
                    emotion = "neutral"
                )
            )
        }
        dialogueTurns.forEach { turn ->
            val speaker = turn.speaker
            val voiceId = speaker?.voiceId?.takeIf { it.isNotBlank() } ?: ttsCfg.defaultVoiceId
            val speakerSpeed = speaker?.id?.let { (speeds[it] ?: 1.0f).coerceIn(0.75f, 1.35f) } ?: ttsCfg.speed
            add(
                PlannedSpeechSegment(
                    config = ttsCfg.copy(speed = speakerSpeed),
                    text = turn.text,
                    voiceId = voiceId,
                    emotion = shot.emotionMood,
                    referenceAudioPath = speaker?.voiceReferencePath.orEmpty(),
                    referenceAudioUrl = speaker?.voiceReferenceUrl.orEmpty()
                )
            )
        }
    }
}

internal suspend fun DramaRepository.estimateShotSpeechCostCny(shot: StoryboardShot, config: TtsModelConfig): Double =
    speechSegments(shot, config).sumOf { estimateTtsCallCostCny(it.config, it.text) }

@OptIn(UnstableApi::class)
internal suspend fun DramaRepository.generateShotAudioImpl(shotId: String, expected: StoryboardShot? = null): Result<StoryboardShot> = runSuspendCatching {
    val tts = cloudTtsService ?: error("配音服务未初始化")
    val shot = dao.getShot(shotId)?.toDomain() ?: error("未找到分镜")
    check(expected == null || expected == shot) { "分镜已变化，已取消配音生成" }
    currentCoroutineContext()[MediaGenerationPlan]?.requireOriginal(shot)
    requireShotEditable(shot)
    val ttsCfg = resolveTtsConfigForProject(shot.projectId)
    verifyMediaPlanTts(ttsCfg)
    val plannedSegments = speechSegments(shot, ttsCfg)
    require(plannedSegments.isNotEmpty()) { "当前分镜没有台词或旁白，无法生成配音" }
    val outputId = UUID.randomUUID().toString()
    suspend fun speechStillCurrent() = resolveTtsConfigForProject(shot.projectId) == ttsCfg &&
        speechSegments(shot, ttsCfg) == plannedSegments

    // Reserve one segment at a time: a later edit or rejection must not leave unsent lines as debt.
    suspend fun synthesize(seg: PlannedSpeechSegment, index: Int = 0) = withMediaBudgetReservation(
        projectId = shot.projectId,
        estimatedCostCny = estimateTtsCallCostCny(seg.config, seg.text),
        stageLabel = "配音合成(${ttsCfg.providerType.displayName})",
        reserveOnFirstPost = true,
        beforeDispatch = {
            check(speechStillCurrent()) { "配音文本、音色、语速或模型已变化，请重新核价" }
            verifyMediaPlanTts(ttsCfg)
            check(dao.getShot(shotId)?.toDomain() == shot && !isShotLocked(shotId) && !isVideoGenerating(shotId)) {
                "分镜已变化或锁定，已取消配音生成"
            }
        }
    ) { charge ->
        val result = tts.synthesizeDialogue(
            config = seg.config,
            text = seg.text,
            voiceId = seg.voiceId,
            outputBaseName = "tts_${shot.id}_${index}_$outputId",
            emotion = seg.emotion,
            referenceAudioPath = seg.referenceAudioPath,
            referenceAudioUrl = seg.referenceAudioUrl
        )
        if (result.usedRemote && !result.cacheHit) {
            val segCost = estimateTtsCallCostCny(seg.config, seg.text)
            if (segCost > 0.0) {
                charge(
                    ActualCostLedgerEntry(
                        id = UUID.randomUUID().toString(),
                        timestamp = System.currentTimeMillis(),
                        shotId = shot.id,
                        providerId = seg.config.providerType.id,
                        providerName = seg.config.providerType.displayName,
                        modelName = seg.config.modelName,
                        action = "TTS_SYNTHESIS",
                        durationSeconds = ((result.durationMs + 999L) / 1000L).toInt().coerceAtLeast(0),
                        amountCny = segCost,
                        outcome = "SUCCEEDED",
                        costBasis = "provider_rate_estimate",
                        stage = "TTS",
                        projectId = shot.projectId,
                        episodeId = shot.episodeId,
                        quantity = seg.text.trim().length.toDouble(),
                        unit = "chars"
                    )
                )
            }
        }
        result
    }
    val (finalAudioFile, finalDurationMs) = if (plannedSegments.size == 1) {
        val result = synthesize(plannedSegments.first())
        val durationMs = result.durationMs.takeIf { it > 0L }
            ?: withContext(Dispatchers.IO) {
                GainAndFadeAudioProcessor.readWavDurationMs(result.audioFile)
            }
        result.audioFile to durationMs
    } else {
        val tempTurnFiles = mutableListOf<File>()
        var mergedFile: File? = null
        var fallbackDurationSumMs = 0L
        try {
            for ((index, seg) in plannedSegments.withIndex()) {
                val segResult = synthesize(seg, index)
                tempTurnFiles.add(segResult.audioFile)
                fallbackDurationSumMs += segResult.durationMs
            }
            val silenceGapMs = 280
            val targetFile = withContext(Dispatchers.IO) {
                if (!audioDir.exists()) audioDir.mkdirs()
                val out = File(audioDir, "tts_${shot.id}_multi_$outputId.wav")
                val context = currentCoroutineContext()
                GainAndFadeAudioProcessor.concatenateWavFilesWithSilence(
                    wavFiles = tempTurnFiles,
                    silenceGapMs = silenceGapMs,
                    outputFile = out,
                    requireAllSegments = true,
                    embedSpeechTiming = true,
                    checkCancelled = { context.ensureActive() }
                )
            }
            mergedFile = targetFile
            val durationMs = withContext(Dispatchers.IO) {
                GainAndFadeAudioProcessor.readWavDurationMs(targetFile)
                    .takeIf { it > 0L }
                    ?: (fallbackDurationSumMs + silenceGapMs.toLong() * (tempTurnFiles.size - 1).coerceAtLeast(0))
            }
            targetFile to durationMs
        } finally {
            withContext(Dispatchers.IO + NonCancellable) {
                val protectedCanonical = runCatching { mergedFile?.canonicalFile }.getOrNull()
                tempTurnFiles.forEach { tempFile ->
                    runCatching {
                        val tempCanonical = runCatching { tempFile.canonicalFile }.getOrNull()
                        if (tempFile.exists() && (protectedCanonical == null || tempCanonical != protectedCanonical)) {
                            tempFile.delete()
                        }
                    }
                }
            }
        }
    }

    saveProducedMedia(finalAudioFile, "分镜 $shotId 已删除或配音输入已变更，已放弃写入配音结果") {
        val latestShot = dao.getShot(shotId)?.takeIf { it.projectId == shot.projectId }?.toDomain()
            ?: return@saveProducedMedia null
        if (latestShot.episodeId != shot.episodeId || latestShot.dialogue != shot.dialogue ||
            latestShot.narration != shot.narration || latestShot.emotionMood != shot.emotionMood ||
            latestShot.characterIds != shot.characterIds || latestShot.localAudioPath != shot.localAudioPath ||
            latestShot.hasActiveVideoWork() || isVideoGenerating(shotId) || isShotLocked(shotId) || !speechStillCurrent()
        ) return@saveProducedMedia null
        persistReplacementVoice(latestShot, finalAudioFile, finalDurationMs)
    }
}

/** Called in the media commit transaction for generated and imported voice tracks. */
internal suspend fun DramaRepository.persistReplacementVoice(
    shot: StoryboardShot, finalAudioFile: File, finalDurationMs: Long
): StoryboardShot = persistVoiceAndResetLipSync(shot, finalAudioFile.absolutePath, finalDurationMs)

/** Called in the editing transaction for voice replacement, casting changes and manual rollback. */
internal suspend fun DramaRepository.persistVoiceAndResetLipSync(
    shot: StoryboardShot, audioPath: String, durationMs: Long, requireOriginal: Boolean = false
): StoryboardShot {
    val synced = shot.lipSyncedVideoPath.trim()
    val needsBackup = synced.isNotEmpty() && (validateExistingMediaPath(shot.localVideoPath).isEmpty() ||
        canonicalOrAbsolute(synced) == canonicalOrAbsolute(shot.localVideoPath))
    val original = if (needsBackup) originalBeforeLipSync(shot, dao.getShotTakes(shot.id).map { it.toDomain() }) else null
    val lostVideo = needsBackup && original == null
    check(!requireOriginal || !lostVideo) { "未找到对应的原片备份，请从历史版本手动选片" }
    val updated = shot.copy(
        localAudioPath = audioPath, audioDurationMs = durationMs, lipSyncedVideoPath = "",
        localVideoPath = if (needsBackup) original?.localVideoPath.orEmpty() else shot.localVideoPath,
        remoteVideoUrl = if (needsBackup) original?.remoteVideoUrl.orEmpty() else shot.remoteVideoUrl,
        providerId = original?.providerId ?: shot.providerId,
        modelName = original?.modelName ?: shot.modelName,
        remoteTaskId = if (needsBackup) "" else shot.remoteTaskId,
        remotePollEndpoint = if (needsBackup) "" else shot.remotePollEndpoint,
        status = if (lostVideo) ShotStatus.DRAFT else shot.status,
        progressPercent = if (lostVideo) 0 else shot.progressPercent,
        updatedAt = System.currentTimeMillis()
    )
    if (synced.isNotEmpty()) dao.clearSelectedTakes(shot.id)
    if (original != null) dao.markTakeSelected(original.id)
    dao.upsertShot(updated.toEntity())
    dao.invalidateEpisodeExport(shot.episodeId)
    return updated
}

internal suspend fun DramaRepository.applyLipSyncToShotImpl(shotId: String, audioPublicUrl: String): Result<StoryboardShot> = runSuspendCatching {
    val svc = lipSyncService ?: error("对口型服务未初始化")
    val shot = dao.getShot(shotId)?.toDomain() ?: error("未找到分镜")
    requireShotEditable(shot)
    require(shot.dialogue.isNotBlank() || shot.narration.isBlank()) { "当前分镜为纯旁白镜头，无需进行人物对口型" }
    require(shot.narration.isBlank()) { "当前分镜包含旁白与对白混轨，为避免旁白期间人物错误张口，已跳过对口型" }
    require(shot.remoteVideoUrl.isNotBlank()) { "请先使用云端视频模型生成带公网地址的视频" }
    val cfg = resolveLipSyncConfigForProject(shot.projectId)
    var resolvedAudioUrl = audioPublicUrl.trim()
    if (resolvedAudioUrl.isBlank() && shot.localAudioPath.isNotBlank()) {
        val audioFile = File(shot.localAudioPath)
        withContext(Dispatchers.IO) {
            svc.validateAudioFile(audioFile).getOrThrow()
        }
        val uploader = imageHostUploader
        if (uploader != null) {
            val audioHostCfg = configStore.getAudioHostConfig().takeIf {
                it.enabled && (it.uploadUrl.isNotBlank() || it.publicUrlOverride.isNotBlank())
            }
            val imageHostCfg = configStore.getImageHostConfig()
            if (audioHostCfg != null) {
                resolvedAudioUrl = if (isImageHostReady(imageHostCfg)) {
                    runSuspendCatching { uploader.uploadAudio(audioHostCfg, audioFile) }.getOrDefault("")
                } else {
                    uploader.uploadAudio(audioHostCfg, audioFile)
                }
            }
            if (resolvedAudioUrl.isBlank() && isImageHostReady(imageHostCfg)) {
                resolvedAudioUrl = uploader.uploadFile(
                    config = imageHostCfg,
                    file = audioFile,
                    mimeType = if (shot.localAudioPath.endsWith(".wav", true)) "audio/wav" else "audio/mpeg"
                )
            }
        }
    }
    require(resolvedAudioUrl.isNotBlank()) { "请先配置音频托管或图床/文件上传网关，将本地配音上传为公网音频 URL" }
    val estLipSyncCost = estimateLipSyncCallCostCny(cfg)
    val audioDurationSeconds = ((shot.audioDurationMs + 999L) / 1000L).toInt().coerceAtLeast(1)
    val syncedFile = withMediaBudgetReservation(
        projectId = shot.projectId,
        estimatedCostCny = estLipSyncCost,
        stageLabel = "对口型(${cfg.providerType.displayName})",
        beforeDispatch = {
            check(dao.getShot(shotId)?.toDomain() == shot && !isShotLocked(shotId) && !isVideoGenerating(shotId) &&
                cfg == resolveLipSyncConfigForProject(shot.projectId)) { "分镜或模型配置已变化，已取消对口型" }
        }
    ) { charge ->
        val file = withLipSyncInputIdentity(shot, audioPublicUrl) {
            svc.applyLipSync(
                config = cfg,
                videoUrl = shot.remoteVideoUrl,
                audioUrl = resolvedAudioUrl,
                shotId = shot.id,
                audioDurationSeconds = audioDurationSeconds
            )
        }
        if (estLipSyncCost > 0.0) {
            charge(
                ActualCostLedgerEntry(
                    id = UUID.randomUUID().toString(),
                    timestamp = System.currentTimeMillis(),
                    shotId = shot.id,
                    providerId = cfg.providerType.id,
                    providerName = cfg.providerType.displayName,
                    modelName = cfg.providerType.id,
                    action = "LIP_SYNC",
                    durationSeconds = audioDurationSeconds,
                    amountCny = estLipSyncCost,
                    outcome = "SUCCEEDED",
                    costBasis = "provider_rate_estimate",
                    stage = "LIP_SYNC",
                    projectId = shot.projectId,
                    episodeId = shot.episodeId,
                    quantity = 1.0,
                    unit = "shot"
                )
            )
        }
        // Do not select a failed Take: the director must be able to assemble the original clip.
        val qa = withContext(Dispatchers.IO) { VideoQualityInspector.inspect(file) }
        require(qa.verdict != QaVerdict.FAILED) { "对口型视频质检失败，保留原片。${qa.reason}" }
        file
    }
    saveProducedMedia(syncedFile, "分镜 $shotId 已被删除，已放弃写入对口型结果") {
        val latestShot = dao.getShot(shotId)?.takeIf { it.projectId == shot.projectId }?.toDomain()
            ?: return@saveProducedMedia null
        if (latestShot != shot || isShotLocked(shotId) || latestShot.hasActiveVideoWork() || isVideoGenerating(shotId)) return@saveProducedMedia null
        val originalVideoPath = latestShot.localVideoPath.trim()
        if (originalVideoPath.isNotBlank() &&
            originalVideoPath != syncedFile.absolutePath &&
            originalVideoPath != latestShot.lipSyncedVideoPath.trim()
        ) {
            val existingTakes = dao.getShotTakes(latestShot.id)
            val alreadyBackedUp = existingTakes.any { it.id.startsWith("take_pre_lipsync_") &&
                it.localVideoPath.trim() == originalVideoPath && it.remoteVideoUrl == latestShot.remoteVideoUrl }
            if (!alreadyBackedUp) {
                withContext(Dispatchers.IO) {
                    archiveCurrentShotVideoIfNeeded(latestShot)
                }
                dao.upsertShotTake(
                    ShotTake(
                        id = "take_pre_lipsync_${UUID.randomUUID().toString().replace("-", "").take(10)}",
                        shotId = latestShot.id,
                        projectId = latestShot.projectId,
                        providerId = latestShot.providerId,
                        modelName = latestShot.modelName,
                        remoteVideoUrl = latestShot.remoteVideoUrl,
                        localVideoPath = originalVideoPath,
                        isSelected = false,
                        createdAt = System.currentTimeMillis(),
                        note = "对口型前原视频备份"
                    ).toEntity()
                )
            }
        }
        val now = System.currentTimeMillis()
        val lipSyncTake = ShotTake(
            id = "take_lipsync_${UUID.randomUUID().toString().replace("-", "").take(10)}",
            shotId = latestShot.id,
            projectId = latestShot.projectId,
            providerId = latestShot.providerId,
            modelName = cfg.providerType.id.ifBlank { latestShot.modelName },
            remoteVideoUrl = latestShot.remoteVideoUrl,
            localVideoPath = syncedFile.absolutePath,
            isSelected = true,
            createdAt = now,
            note = "对口型成片"
        )
        val updated = latestShot.copy(
            lipSyncedVideoPath = syncedFile.absolutePath,
            localVideoPath = syncedFile.absolutePath,
            audioOffsetMs = 0L,
            updatedAt = now
        )
        dao.upsertShotTake(lipSyncTake.toEntity())
        dao.selectShotTakeAtomic(latestShot.id, lipSyncTake.id, updated.toEntity())
        dao.invalidateEpisodeExport(latestShot.episodeId)
        updated
    }
}

private fun videoRoutes(shots: List<StoryboardShot>, overrideId: String) = shots.associate { shot ->
    val resuming = shot.hasPendingRemoteTask()
    val id = if (resuming) shot.providerId else overrideId.ifBlank { shot.providerId }
    shot.id to (VideoProviderType.entries.firstOrNull { it.id == id.trim() } ?: VideoProviderType.LOCAL_DEMO)
}

internal suspend fun DramaRepository.estimateEpisodeProductionCostImpl(
    episodeId: String,
    enableAutoLipSync: Boolean): ProductionCostEstimate {
    val shots = dao.getEpisodeShots(episodeId).map { it.toDomain() }.sortedBy { it.shotIndex }
    val projectId = shots.firstOrNull { it.projectId.isNotBlank() }?.projectId
        ?: dao.getEpisode(episodeId)?.projectId.orEmpty()
    val routing = if (projectId.isNotBlank()) {
        withContext(Dispatchers.IO) { projectModelRoutingStore.getEffectiveRouting(projectId) }
    } else {
        null
    }
    val routedVideoProviderId = routing?.videoProviderId?.trim().orEmpty()
    val activeProviderId = configStore.activeProviderIdFlow.first()
    val resolvedProviderId = when {
        routedVideoProviderId.isNotBlank() -> routedVideoProviderId
        activeProviderId != VideoProviderType.LOCAL_DEMO.id -> activeProviderId
        else -> shots.firstOrNull { it.providerId.isNotBlank() }?.providerId ?: activeProviderId
    }
    val videoProvider = VideoProviderType.entries.firstOrNull { it.id == resolvedProviderId }
        ?: VideoProviderType.LOCAL_DEMO
    val imgCfg = if (projectId.isNotBlank()) resolveImageConfigForProject(projectId) else configStore.getImageConfig()
    val ttsCfg = if (projectId.isNotBlank()) estimateTtsConfigForProject(projectId) else configStore.getTtsConfig()
    val lipSyncCfg = if (projectId.isNotBlank()) estimateLipSyncConfigForProject(projectId) else configStore.getLipSyncConfig()
    return ProductionCostEstimator.estimateEpisode(
        shots = shots,
        videoProvider = videoProvider,
        imageProvider = imgCfg.providerType,
        ttsProvider = ttsCfg.providerType,
        lipSyncProvider = lipSyncCfg.providerType,
        includeLipSync = enableAutoLipSync,
        providerByShotId = videoRoutes(shots, routedVideoProviderId),
        lockedShotIds = getLockedShotIds()
    )
}

internal suspend fun DramaRepository.estimateBookRemainingCostImpl(
    projectId: String,
    targetShotsPerUnadaptedChapter: Int,
    enableAutoLipSync: Boolean): ProductionCostEstimate {
    require(projectId.isNotBlank()) { "项目 ID 不能为空" }
    val project = dao.getProject(projectId)?.toDomain() ?: error("项目不存在")
    val episodes = dao.getProjectEpisodes(projectId)
        .map { it.toDomain() }
        .sortedBy { it.episodeNumber }
    val existingShots = dao.getProjectShots(projectId).map { it.toDomain() }
    val routing = withContext(Dispatchers.IO) { projectModelRoutingStore.getEffectiveRouting(projectId) }
    val routedVideoProviderId = routing.videoProviderId.trim()
    val activeProviderId = configStore.activeProviderIdFlow.first()
    val resolvedProviderId = when {
        routedVideoProviderId.isNotBlank() -> routedVideoProviderId
        activeProviderId != VideoProviderType.LOCAL_DEMO.id -> activeProviderId
        else -> project.defaultProviderId.ifBlank { activeProviderId }
    }
    val baseVideoConfig = configStore.getProviderConfig(resolvedProviderId)
    val videoConfig = baseVideoConfig.copy(
        modelName = routing.videoModelName.trim().ifBlank { baseVideoConfig.modelName },
        defaultResolution = routing.videoResolution.trim().ifBlank { baseVideoConfig.defaultResolution }
    )
    val imageConfig = resolveImageConfigForProject(projectId)
    val ttsConfig = estimateTtsConfigForProject(projectId)
    val lipSyncConfig = estimateLipSyncConfigForProject(projectId)
    return ProductionCostEstimator.estimateBookRemainingCost(
        project = project,
        episodes = episodes,
        existingShots = existingShots,
        targetShotsPerUnadaptedChapter = targetShotsPerUnadaptedChapter,
        videoConfig = videoConfig,
        imageConfig = imageConfig,
        ttsConfig = ttsConfig,
        lipSyncConfig = lipSyncConfig,
        providerByShotId = videoRoutes(existingShots, routedVideoProviderId),
        includeLipSync = enableAutoLipSync,
        lockedShotIds = getLockedShotIds()
    )
}

// Only the reservation immediately before a paid request can tell a cache hit or
// a resumed task from a new charge. Whole-episode estimates are for display.
private fun DramaRepository.episodeDirector() = AutoEpisodeDirector { rejected ->
    generateShotVideo(rejected.id, forceNewSubmit = true, expected = rejected)
}

internal suspend fun DramaRepository.produceEpisodeAutoImpl(
    episodeId: String,
    burnSubtitles: Boolean,
    bgmFile: File?,
    enableAutoLipSync: Boolean,
    onProgress: (AutoProductionProgress) -> Unit = {}
): Result<AutoProductionSummary> = runSuspendCatching {
    val episode = dao.getEpisode(episodeId)?.toDomain() ?: error("剧集不存在")
    val initialShots = dao.getEpisodeShots(episodeId).map { it.toDomain() }.sortedBy { it.shotIndex }
    if (initialShots.isEmpty() && episode.sourceNovelText.isBlank() && episode.synopsis.isBlank()) {
        require(false) { "当前剧集暂无分镜，请先拆解剧本" }
    }
    val summary = episodeDirector().produceEpisodeEndToEnd(
        episodeId = episodeId,
        burnSubtitles = burnSubtitles,
        bgmFile = bgmFile,
        enableAutoLipSync = enableAutoLipSync,
        loadShots = { epId ->
            dao.getEpisodeShots(epId).map { it.toDomain() }.sortedBy { it.shotIndex }
        },
        generateAudio = { id -> generateShotAudio(id) },
        generateKeyframe = { id -> generateShotKeyframe(id) },
        extractPrevTailFrame = { id -> extractPreviousTailFrameToShot(id) },
        generateVideo = { id, forceNewSubmit -> generateShotVideo(id, forceNewSubmit = forceNewSubmit) },
        applyLipSync = { shotId -> applyLipSyncToShot(shotId) },
        updateShotDuration = { shotId, sec ->
            alignShotToAudio(shotId, sec)
        },
        assembleEpisode = { epId, burnSub, bgm, progressCb ->
            assembleEpisodeVideo(
                episodeId = epId,
                exportToGallery = true,
                burnSubtitles = burnSub,
                bgmFile = bgm,
                requireVoiceover = true,
                onProgress = progressCb
            )
        },
        videoQualityChecker = { file ->
            val report = VideoQualityInspector.inspect(file)
            (report.verdict != QaVerdict.FAILED) to report.reason
        },
        onProgress = onProgress,
        adaptChapterFaithfully = { epId -> adaptChapterIfEmpty(epId) },
        episodeSourceNovelText = episode.sourceNovelText,
        lockedShotIds = getLockedShotIds()
    )
    require(summary.totalShots > 0) { "当前剧集暂无分镜，请先拆解剧本" }
    summary
}

internal suspend fun DramaRepository.autoProduceAllEpisodesImpl(
    projectId: String,
    burnSubtitles: Boolean,
    enableAutoLipSync: Boolean,
    maxBudgetCny: Double,
    onProgress: (AutoProductionProgress) -> Unit = {}
): Result<MultiEpisodeProductionReport> = runSuspendCatching {
    dao.getProject(projectId) ?: error("项目不存在")
    val episodes = dao.getProjectEpisodes(projectId)
        .map { it.toDomain() }
        .sortedBy { it.episodeNumber }
    require(episodes.isNotEmpty()) { "当前项目暂无剧集，请先生成剧本" }
    val episodeById = episodes.associateBy { it.id }
    val lockedShotIds = getLockedShotIds()
    require(maxBudgetCny.isFinite() && maxBudgetCny >= 0.0) { "批次预算无效" }
    val costs = currentCoroutineContext()[OperationCosts] ?: OperationCosts()
    val inherited = currentCoroutineContext()[BatchCostLimit]
    val limit = if (inherited != null && (maxBudgetCny == 0.0 || (inherited.cap > 0.0 && inherited.cap <= maxBudgetCny))) {
        inherited
    } else BatchCostLimit(costs.id, maxBudgetCny, inherited?.carriedCost ?: 0.0)
    withContext(costs + limit) {
        episodeDirector().produceMultipleEpisodesEndToEnd(
        episodeIds = episodes.map { it.id },
        burnSubtitles = burnSubtitles,
        bgmFile = null,
        enableAutoLipSync = enableAutoLipSync,
        loadShots = { epId ->
            dao.getEpisodeShots(epId).map { it.toDomain() }.sortedBy { it.shotIndex }
        },
        generateAudio = { id ->
            if (id in lockedShotIds) {
                dao.getShot(id)?.toDomain()?.let { Result.success(it) } ?: generateShotAudio(id)
            } else {
                generateShotAudio(id)
            }
        },
        generateKeyframe = { id ->
            if (id in lockedShotIds) {
                dao.getShot(id)?.toDomain()?.let { Result.success(it) } ?: generateShotKeyframe(id)
            } else {
                generateShotKeyframe(id)
            }
        },
        extractPrevTailFrame = { id ->
            if (id in lockedShotIds) {
                dao.getShot(id)?.toDomain()?.let { Result.success(it) } ?: extractPreviousTailFrameToShot(id)
            } else {
                extractPreviousTailFrameToShot(id)
            }
        },
        generateVideo = { id, forceNewSubmit ->
            if (id in lockedShotIds) {
                dao.getShot(id)?.toDomain()?.let { Result.success(it) }
                    ?: Result.failure(IllegalStateException("锁定分镜不存在"))
            } else {
                generateShotVideo(id, forceNewSubmit = forceNewSubmit)
            }
        },
        applyLipSync = { shotId ->
            if (shotId in lockedShotIds) {
                dao.getShot(shotId)?.toDomain()?.let { Result.success(it) } ?: applyLipSyncToShot(shotId)
            } else {
                applyLipSyncToShot(shotId)
            }
        },
        updateShotDuration = { shotId, sec ->
            if (shotId !in lockedShotIds) {
                alignShotToAudio(shotId, sec)
            }
        },
        assembleEpisode = { epId, burnSub, bgm, progressCb ->
            assembleEpisodeVideo(
                episodeId = epId,
                exportToGallery = true,
                burnSubtitles = burnSub,
                bgmFile = bgm,
                requireVoiceover = true,
                onProgress = progressCb
            )
        },
        videoQualityChecker = { file ->
            val report = VideoQualityInspector.inspect(file)
            (report.verdict != QaVerdict.FAILED) to report.reason
        },
        onProgress = { episodeId, progress ->
            val epLabel = episodeById[episodeId]?.let { "第${it.episodeNumber}集" } ?: episodeId
            onProgress(
                AutoProductionProgress(
                    stage = "$epLabel · ${progress.stage}",
                    currentStep = progress.currentStep,
                    totalSteps = progress.totalSteps
                )
            )
        },
        adaptChapterFaithfully = { epId -> adaptChapterIfEmpty(epId) },
        lockedShotIds = lockedShotIds
        )
    }
}

private suspend fun DramaRepository.alignShotToAudio(shotId: String, seconds: Int) = lockedShotsMutex.withLock {
    runInRoomTransaction {
        val current = checkNotNull(dao.getShot(shotId)).toDomain()
        check(!isShotLocked(shotId) && !current.hasActiveVideoWork() && current.audioDurationMs > 0L &&
            ceil(current.audioDurationMs / 1000.0).toInt().coerceIn(5, 15) == seconds) { "配音或锁定状态已变化，请重试" }
        if (current.durationSeconds < seconds) checkNotNull(saveShotEditableFields(current.copy(durationSeconds = seconds)))
    }
}

internal suspend fun DramaRepository.generateAllShotsInEpisodeImpl(
    episodeId: String,
    enableTailFrameChaining: Boolean,
    onFailure: (Throwable) -> Unit = {}
): Pair<Int, Int> {
    if (episodeId.isBlank()) return 0 to 0
    val shots = dao.getEpisodeShots(episodeId)
        .map { it.toDomain() }
        .sortedBy { it.shotIndex }
    val plan = currentCoroutineContext()[MediaGenerationPlan]
    if (plan != null) {
        check(plan.shots == shots) { "本章分镜已变化，请重新核价" }
        plan.verifyInputs()
    }
    var ok = 0
    var fail = 0
    for ((index, planned) in shots.withIndex()) {
        currentCoroutineContext().ensureActive()
        val shot = dao.getShot(planned.id)?.takeIf { it.episodeId == episodeId }?.toDomain()
        if (shot == null) {
            fail++
            onFailure(IllegalArgumentException("分镜已删除或移至其他章节，请重新核对分镜计划"))
            continue
        }
        val alreadyCompleted = shot.status == ShotStatus.COMPLETED && withContext(Dispatchers.IO) {
            resolveShotVideoFile(shot)?.let { it.isFile && it.canRead() && it.length() >= AutoEpisodeDirector.MIN_VALID_VIDEO_BYTES } == true
        }
        if (alreadyCompleted) {
            ok++
            continue
        }
        if (isShotLocked(shot.id)) {
            fail++
            onFailure(IllegalArgumentException("第 ${shot.shotIndex} 镜已锁定且缺少有效视频"))
            continue
        }
        plan?.requireOriginal(shot)
        var expected = shot
        if (enableTailFrameChaining && index > 0 && !shot.hasActiveVideoWork() &&
            shot.keyframeLocalPath.isBlank() && shot.firstFrameUrl.isBlank()
        ) {
            val tailRes = extractPreviousTailFrameToShotImpl(shot.id, expected = shot)
            val tailErr = tailRes.exceptionOrNull()
            if (tailErr is CancellationException) throw tailErr
            expected = tailRes.getOrNull() ?: shot
        }
        val res = withCommittedShot(shot, expected) { generateShotVideo(shot.id, expected = expected) }
        val err = res.exceptionOrNull()
        if (err is CancellationException) throw err
        if (err != null) onFailure(err)
        if (res.isSuccess) ok++ else fail++
    }
    return ok to fail
}

internal suspend fun DramaRepository.retryFailedShotsInEpisodeImpl(episodeId: String): Result<Int> = runSuspendCatching {
    require(episodeId.isNotBlank()) { "剧集 ID 不能为空" }
    dao.getEpisode(episodeId) ?: error("剧集不存在")
    val failedShots = dao.getEpisodeShots(episodeId)
        .map { it.toDomain() }
        .sortedBy { it.shotIndex }
        .filter { it.status == ShotStatus.FAILED }
    if (failedShots.isEmpty()) {
        return@runSuspendCatching 0
    }
    var recoveredCount = 0
    val failures = mutableListOf<String>()
    for (shot in failedShots) {
        currentCoroutineContext().ensureActive()
        if (isShotLocked(shot.id)) {
            failures += "第 ${shot.shotIndex} 镜已锁定"
            continue
        }
        val res = generateShotVideo(shot.id, expected = shot)
        val err = res.exceptionOrNull()
        if (err is CancellationException) throw err
        if (res.isSuccess) {
            recoveredCount++
        } else {
            failures += "第 ${shot.shotIndex} 镜：${err?.message.orEmpty().ifBlank { "生成失败" }}"
        }
    }
    check(failures.isEmpty()) { "已恢复 $recoveredCount 镜，仍有 ${failures.size} 镜失败。${failures.first()}" }
    recoveredCount
}

@kotlinx.serialization.Serializable
data class EpisodeFinishingOptions(
    val subtitles: SubtitleBurnInConfig = SubtitleBurnInConfig(),
    val transition: TransitionDurationPreset = TransitionDurationPreset.STANDARD,
    val watermark: WatermarkConfig = WatermarkConfig()
)

/** Snapshot the user's export choices before switching dispatchers or queuing work. */
@kotlinx.serialization.Serializable
data class EpisodeAssemblyOptions(
    val finishing: EpisodeFinishingOptions = EpisodeFinishingOptions(),
    val bgmVolume: Float = 0.22f,
    val includeCliffhangerEndCard: Boolean = false,
    val includeChapterTitleCard: Boolean = false,
    val filmColorGrade: FilmColorGrade = FilmColorGrade.NATURAL,
    val qualityPreset: ExportQualityPreset = ExportQualityPreset.CINEMA_1080P,
    val reuseCachedIfUnchanged: Boolean = false,
    val requireVoiceover: Boolean = false,
    // null: legacy request using the current binding; empty: explicitly no music.
    val expectedBgmPath: String? = null
)

internal suspend fun DramaRepository.renderEpisode(
    episodeId: String, burnSubtitles: Boolean, options: EpisodeAssemblyOptions,
    bgmFile: File? = null, onProgress: (Int) -> Unit
): Result<String> = assembleEpisodeVideo(
    episodeId = episodeId, burnSubtitles = burnSubtitles, bgmFile = bgmFile,
    bgmVolume = options.bgmVolume, includeCliffhangerEndCard = options.includeCliffhangerEndCard,
    includeChapterTitleCard = options.includeChapterTitleCard, filmColorGrade = options.filmColorGrade,
    qualityPreset = options.qualityPreset, reuseCachedIfUnchanged = options.reuseCachedIfUnchanged,
    finishing = options.finishing, requireVoiceover = options.requireVoiceover,
    expectedBgmPath = options.expectedBgmPath, onProgress = onProgress
)

internal suspend fun DramaRepository.assembleEpisodeVideoImpl(
    episodeId: String,
    exportToGallery: Boolean,
    burnSubtitles: Boolean,
    requestedBgmFile: File?,
    bgmVolume: Float,
    includeCliffhangerEndCard: Boolean,
    filmColorGrade: FilmColorGrade,
    includeChapterTitleCard: Boolean,
    watermarkText: String,
    qualityPreset: ExportQualityPreset,
    reuseCachedIfUnchanged: Boolean,
    finishing: EpisodeFinishingOptions,
    requireVoiceover: Boolean,
    expectedBgmPath: String?,
    onProgress: (Int) -> Unit = {}
): Result<String> = runSuspendCatching {
    require(episodeId.isNotBlank()) { "剧集 ID 不能为空" }
    val safeBgmVolume = if (bgmVolume.isNaN()) 0.22f else bgmVolume.coerceIn(0f, 1f)
    val episodeEntityAtStart = dao.getEpisode(episodeId) ?: error("剧集不存在")
    val savedBgmAtStart = getEpisodeBgmPath(episodeId)
    check(expectedBgmPath == null || expectedBgmPath == savedBgmAtStart) {
        "章节配乐已变更或文件缺失，请重新确认后合成"
    }
    val bgmFile = requestedBgmFile ?: savedBgmAtStart.takeIf { it.isNotEmpty() }?.let { File(it) }
    val episode = episodeEntityAtStart.toDomain()
    val projectAtStart = dao.getProject(episode.projectId) ?: error("项目不存在")
    val project = projectAtStart.toDomain()
    val episodeBadgeText = "${project?.title.orEmpty().ifBlank { "黄果短剧" }} · 第${episode.episodeNumber}集"
    val shotEntitiesAtStart = dao.getEpisodeShots(episodeId).sortedBy { it.shotIndex }
    val shots = shotEntitiesAtStart.map { it.toDomain() }
    val charactersById = dao.getCharacters(episode.projectId)
        .map { it.toDomain() }
        .associateBy { it.id }
    val readyPairs = withContext(Dispatchers.IO) {
        shots.mapNotNull { shot ->
            if (shot.status != ShotStatus.COMPLETED) return@mapNotNull null
            resolveShotVideoFile(shot)?.let { videoFile -> shot to videoFile }
        }
    }
    require(readyPairs.isNotEmpty()) { "当前剧集尚未生成任何可用分镜视频" }
    require(readyPairs.size == shots.size) { "仍有 ${shots.size - readyPairs.size} 个分镜未完成或视频缺失，无法导出完整剧集" }

    val speakerColorByName = charactersById.values
        .mapNotNull { ch ->
            val cleanName = ch.name.trim()
            if (cleanName.isNotEmpty() && ch.accentColor != 0L) cleanName to ch.accentColor else null
        }
        .toMap()
    val shotIds = shots.mapTo(hashSetOf()) { it.id }
    val sfxMixSpecs = withContext(Dispatchers.IO) { loadShotSfxMixSpecs(shotIds) }
    val segments = withContext(Dispatchers.IO) {
        readyPairs.map { (shot, videoFile) ->
            val leadChar = shot.characterIds.firstOrNull()?.let { charactersById[it] }
            shot.toRenderSegment(videoFile).copy(
                sfxOffsetMs = sfxMixSpecs[shot.id]?.sfxOffsetMs ?: 0L,
                sfxGain = sfxMixSpecs[shot.id]?.sfxGain ?: 0.85f,
                speakerName = leadChar?.name.orEmpty(),
                speakerColorHex = leadChar?.accentColor ?: 0L,
                speakerColorByName = speakerColorByName
            )
        }
    }
    if (requireVoiceover) {
        val missing = shots.indices.filter { index ->
            val shot = shots[index]
            (shot.dialogue.isNotBlank() || shot.narration.isNotBlank()) && segments[index].audioFile == null
        }
        require(missing.isEmpty()) {
            "分镜 ${missing.joinToString { shots[it].shotIndex.toString() }} 缺少必要配音，无法导出完整成片"
        }
    }
    val glossary = withContext(Dispatchers.IO) { getProjectGlossary(episode.projectId) }
    val (introVideoFile, outroVideoFile) = withContext(Dispatchers.IO) {
        resolveExistingLocalFile(glossary.introVideoPath) to
            resolveExistingLocalFile(glossary.outroVideoPath)
    }
    val resolvedSubtitleStyle = SubtitleStylePreset.fromId(episode.subtitleStyleId)
    val resolvedAspectRatio = project?.aspectRatio?.ifBlank { VideoAspectRatio.LANDSCAPE_16_9.ratio }
        ?: VideoAspectRatio.LANDSCAPE_16_9.ratio
    val subtitles = finishing.subtitles.normalized()
    val resolvedRespectVerticalSafeArea = resolvedAspectRatio == VideoAspectRatio.PORTRAIT_9_16.ratio &&
        subtitles.respectVerticalSafeArea
    val resolvedHookBanner = if (includeCliffhangerEndCard) episode.hookEnding.trim() else ""
    val resolvedColdOpenTitle = if (includeChapterTitleCard) {
        val epTitle = episode.title.trim().ifBlank { "第${episode.episodeNumber}章" }
        val projTitle = project?.title?.trim().orEmpty()
        if (projTitle.isNotBlank() && !epTitle.contains(projTitle)) {
            "$projTitle · $epTitle"
        } else {
            epTitle
        }
    } else {
        ""
    }
    val resolvedWatermark = watermarkText.trim().ifBlank { finishing.watermark.text.trim() }
    val watermark = finishing.watermark.copy(text = resolvedWatermark)
    val watermarkSignature = EpisodeMediaComposer.buildWatermarkSignature(
        watermarkText = resolvedWatermark, corner = watermark.corner, opacity = watermark.opacity
    )
    val chapterCardSignature = EpisodeMediaComposer.buildChapterCardSignature(
        titleText = resolvedColdOpenTitle
    )

    suspend fun inputFingerprint() = withContext(Dispatchers.IO) {
            RenderFingerprintCache.computeFingerprint(
                segments = segments,
                burnSubtitles = burnSubtitles,
                bgmFile = bgmFile,
                bgmVolume = safeBgmVolume,
                episodeBadgeText = episodeBadgeText,
                normalizeResolution = true,
                hookBannerText = resolvedHookBanner,
                subtitleStyle = resolvedSubtitleStyle,
                respectVerticalSafeArea = resolvedRespectVerticalSafeArea,
                coldOpenTitleText = resolvedColdOpenTitle,
                includeCliffhangerEndCard = includeCliffhangerEndCard,
                filmColorGrade = filmColorGrade,
                aspectRatio = resolvedAspectRatio,
                watermarkText = resolvedWatermark,
                qualityPreset = qualityPreset,
                introVideoFile = introVideoFile,
                outroVideoFile = outroVideoFile,
                subtitleBurnInConfig = subtitles,
                transitionDurationPresetId = finishing.transition.id,
                watermarkSignature = watermarkSignature,
                chapterCardSignature = chapterCardSignature
            )
    }
    val fingerprint = inputFingerprint()
    suspend fun commitIfCurrent(file: File): Boolean {
        if (withContext(Dispatchers.IO) { loadShotSfxMixSpecs(shotIds) } != sfxMixSpecs || inputFingerprint() != fingerprint) return false
        val existing = if (episode.exportedVideoPath == file.absolutePath) loadFilmPlayback(episode.id, episode.exportedAt) else null
        val exportTime = existing?.exportedAt ?: persistFilmTimeline(episode.id, file, shots, glossary, sfxMixSpecs)
        if (withContext(Dispatchers.IO) { loadShotSfxMixSpecs(shotIds) } != sfxMixSpecs || inputFingerprint() != fingerprint) return false
        return runInRoomTransaction {
            val currentGlossary = withContext(Dispatchers.IO) { getProjectGlossary(episode.projectId) }
            if (currentGlossary.introVideoPath != glossary.introVideoPath ||
                currentGlossary.outroVideoPath != glossary.outroVideoPath ||
                getEpisodeBgmPath(episodeId) != savedBgmAtStart) return@runInRoomTransaction false
            val currentCharacters = dao.getCharacters(episode.projectId).map { it.toDomain() }.associateBy { it.id }
            if (currentCharacters != charactersById) return@runInRoomTransaction false
            dao.commitEpisodeExportIfUnchanged(
                episodeId = episode.id,
                projectId = episode.projectId,
                expectedEpisode = episodeEntityAtStart,
                expectedProject = projectAtStart,
                expectedShots = shotEntitiesAtStart,
                path = file.absolutePath,
                exportedAt = exportTime,
                burnSubtitles = burnSubtitles
            )
        }
    }
    if (reuseCachedIfUnchanged) {
        val reusableFile = withContext(Dispatchers.IO) {
            RenderFingerprintCache.findReusableOutputByFingerprint(exportsDir, fingerprint)
        }
        if (reusableFile != null && withContext(Dispatchers.IO) { reusableFile.exists() && reusableFile.length() > 0L }) {
            onProgress(100)
            val committed = commitIfCurrent(reusableFile)
            if (!committed) error("合成期间章节或分镜已修改/删除，未覆盖当前章节成片状态")
            _readyVideoUris.update { it + reusableFile.absolutePath }
            if (exportToGallery) {
                episodeAssembler.saveToPublicMovies(reusableFile, "Huangguo_${episode.id}")
            }
            return@runSuspendCatching reusableFile.absolutePath
        }
    }

    val outFile = withContext(Dispatchers.IO) {
        if (!exportsDir.exists()) exportsDir.mkdirs()
        val inputFiles = buildList {
            readyPairs.forEach { add(it.second) }
            segments.mapNotNull { it.audioFile }.forEach { add(it) }
            bgmFile?.let { add(it) }
            introVideoFile?.let { add(it) }
            outroVideoFile?.let { add(it) }
        }
        val estimatedBytes = estimateRequiredExportBytes(inputFiles)
        StorageSpaceGuard.requireAvailableBytes(
            targetDir = exportsDir,
            requiredBytes = estimatedBytes
        ).getOrThrow()
        File(exportsDir, "episode_${episode.id}_${UUID.randomUUID()}.mp4")
    }

    try {
        val composer = mediaComposer
        if (composer != null) {
            composer.composeEpisode(
                segments = segments,
                outputFile = outFile,
                burnSubtitles = burnSubtitles,
                bgmFile = bgmFile,
                bgmVolume = safeBgmVolume,
                episodeBadgeText = episodeBadgeText,
                normalizeResolution = true,
                hookBannerText = resolvedHookBanner,
                subtitleStyle = resolvedSubtitleStyle,
                respectVerticalSafeArea = resolvedRespectVerticalSafeArea,
                coldOpenTitleText = resolvedColdOpenTitle,
                includeCliffhangerEndCard = includeCliffhangerEndCard,
                filmColorGrade = filmColorGrade,
                aspectRatio = resolvedAspectRatio,
                watermarkText = resolvedWatermark,
                qualityPreset = qualityPreset,
                introVideoFile = introVideoFile,
                outroVideoFile = outroVideoFile,
                subtitleBurnInConfig = subtitles,
                transitionDurationPreset = finishing.transition,
                watermarkConfig = watermark,
                reuseCachedIfUnchanged = reuseCachedIfUnchanged,
                onProgress = onProgress
            )
        } else {
            val clipFiles = readyPairs.map { it.second }
            episodeAssembler.mergeShotsToEpisodeMp4(clipFiles, outFile, onProgress)
        }

        val outputValid = withContext(Dispatchers.IO) { outFile.exists() && outFile.length() > 0L }
        if (!outputValid) {
            error("成片导出失败：输出视频文件为空")
        }
    } catch (t: Throwable) {
        withContext(Dispatchers.IO + NonCancellable) {
            runCatching { if (outFile.exists()) outFile.delete() }
        }
        throw t
    }

    val committed = try {
        commitIfCurrent(outFile)
    } catch (t: Throwable) {
        withContext(Dispatchers.IO + NonCancellable) { runCatching { outFile.delete() } }
        throw t
    }
    if (!committed) {
        withContext(Dispatchers.IO + NonCancellable) { runCatching { outFile.delete() } }
        error("合成期间章节或分镜已修改/删除，未覆盖当前章节成片状态")
    }
    _readyVideoUris.update { it + outFile.absolutePath }

    if (exportToGallery) {
        episodeAssembler.saveToPublicMovies(outFile, "Huangguo_${episode.id}")
    }
    outFile.absolutePath
}

internal fun StoryboardShot.toRenderSegment(videoFile: File): ShotRenderSegment = ShotRenderSegment(
    videoFile = videoFile,
    audioFile = localAudioPath.takeIf { it.isNotBlank() }?.let(::File)
        ?.takeIf { it.isFile && it.canRead() && it.length() > 0L },
    dialogue = dialogue,
    durationMs = audioDurationMs.takeIf { it > 0L } ?: (durationSeconds.coerceAtLeast(1) * 1000L),
    sfxCue = sfxCue.ifBlank { BuiltInSfxSynthesizer.inferSfxCue(visualPrompt, dialogue).id },
    transitionType = transitionType.ifBlank { "cut" },
    trimStartMs = trimStartMs,
    trimEndMs = trimEndMs,
    audioOffsetMs = audioOffsetMs,
    narration = narration,
    audioDurationMs = audioDurationMs
)

internal suspend fun DramaRepository.updateEpisodeTransitions(projectId: String, episodeId: String, transition: String) {
    val value = transition.trim().ifBlank { "cut" }
    requireRoomTransaction {
        check(dao.getEpisode(episodeId)?.projectId == projectId) { "章节已删除或归属已变化" }
        val changed = dao.getEpisodeShots(episodeId).filter { it.transitionType != value }
        if (changed.isEmpty()) return@requireRoomTransaction
        changed.forEach { requireShotEditable(it.toDomain()) }
        check(dao.setEpisodeTransitions(episodeId, value, System.currentTimeMillis()) == changed.size)
        dao.invalidateEpisodeExport(episodeId)
    }
}

internal suspend fun DramaRepository.bindLocalShotVideoImpl(
    shotId: String,
    localVideoFile: File
): Result<StoryboardShot> = runSuspendCatching {
    require(shotId.isNotBlank()) { "分镜 ID 不能为空" }
    val sourceValid = withContext(Dispatchers.IO) {
        localVideoFile.exists() && localVideoFile.isFile && localVideoFile.length() > 0L
    }
    require(sourceValid) { "本地视频文件不存在或为空" }
    val shot = dao.getShot(shotId)?.toDomain() ?: error("未找到分镜")
    requireShotEditable(shot)

    val destFile = withContext(Dispatchers.IO) {
        archiveCurrentShotVideoIfNeeded(shot)
        if (!shotsDir.exists()) shotsDir.mkdirs()
        val ext = localVideoFile.extension.lowercase()
            .takeIf { it in setOf("mp4", "mov", "mkv", "webm") }
            ?: "mp4"
        val target = File(shotsDir, "shot_${sanitizeToken(shot.id, "shot")}_local_${UUID.randomUUID()}.$ext")
        atomicCopyFile(localVideoFile, target)
    }

    val updated = saveProducedMedia(destFile, "分镜已变更、锁定或正在生成，未绑定本地视频") {
        val latest = dao.getShot(shotId)?.takeIf { it.projectId == shot.projectId }?.toDomain()
            ?: return@saveProducedMedia null
        if (latest != shot || latest.hasActiveVideoWork() || isVideoGenerating(shotId) || isShotLocked(shotId)) return@saveProducedMedia null
        dao.clearSelectedTakes(shot.id)
        dao.invalidateEpisodeExport(shot.episodeId)
        val row = latest.copy(
            localVideoPath = destFile.absolutePath,
            remoteVideoUrl = "", remoteTaskId = "", remotePollEndpoint = "",
            lipSyncedVideoPath = "",
            status = ShotStatus.COMPLETED,
            progressPercent = 100,
            errorMessage = "",
            updatedAt = System.currentTimeMillis()
        )
        dao.upsertShot(row.toEntity())
        row
    }
    _readyVideoUris.update { it + destFile.absolutePath }
    updated
}

internal suspend fun DramaRepository.applyPreviousShotLastFrameAsStartFrameImpl(shotId: String): Result<StoryboardShot> =
    extractPreviousTailFrameToShot(shotId)

internal fun DramaRepository.listShotTakesImpl(shotId: String): List<ShotTakeRecord> {
    val cleanId = shotId.trim()
    if (cleanId.isEmpty()) return emptyList()
    val dir = shotTakesDir(cleanId)
    if (!dir.exists() || !dir.isDirectory) return emptyList()
    val files = dir.listFiles()
        ?.filter { it.isFile && it.length() > 0L && !isOrphanedTempFile(it) }
        ?.sortedByDescending { parseTakeTimestamp(it) }
        .orEmpty()
    val total = files.size
    val formatter = SimpleDateFormat("MM-dd HH:mm:ss", Locale.getDefault())
    return files.mapIndexed { idx, file ->
        val ts = parseTakeTimestamp(file)
        ShotTakeRecord(
            filePath = file.absolutePath,
            createdAtEpochMs = ts,
            label = "Take #${total - idx} · ${formatter.format(Date(ts))}"
        )
    }
}

internal suspend fun DramaRepository.restoreShotTakeImpl(shotId: String, takeFilePath: String): Result<StoryboardShot> =
    runSuspendCatching {
        require(shotId.isNotBlank()) { "分镜 ID 不能为空" }
        require(takeFilePath.isNotBlank()) { "Take 文件路径不能为空" }
        val takeFile = File(takeFilePath.trim())
        val valid = withContext(Dispatchers.IO) {
            takeFile.exists() && takeFile.isFile && takeFile.length() > 0L
        }
        require(valid) { "历史 Take 文件不存在或为空" }
        val shot = dao.getShot(shotId)?.toDomain() ?: error("未找到分镜")
        requireShotEditable(shot)

        val restoredFile = withContext(Dispatchers.IO) {
            archiveCurrentShotVideoIfNeeded(shot)
            if (!shotsDir.exists()) shotsDir.mkdirs()
            val ext = takeFile.extension.lowercase().ifBlank { "mp4" }
            val target = File(shotsDir, "shot_${sanitizeToken(shot.id, "shot")}_restored_${UUID.randomUUID()}.$ext")
            atomicCopyFile(takeFile, target)
        }

        val updated = saveProducedMedia(restoredFile, "分镜已变更、锁定或正在生成，未恢复历史 Take") {
            val latest = dao.getShot(shotId)?.takeIf { it.projectId == shot.projectId }?.toDomain()
                ?: return@saveProducedMedia null
            if (latest != shot || latest.hasActiveVideoWork() || isVideoGenerating(shotId) || isShotLocked(shotId)) return@saveProducedMedia null
            dao.clearSelectedTakes(shot.id)
            dao.invalidateEpisodeExport(shot.episodeId)
            val row = latest.copy(
                localVideoPath = restoredFile.absolutePath,
                remoteVideoUrl = "", remoteTaskId = "", remotePollEndpoint = "",
                lipSyncedVideoPath = "",
                status = ShotStatus.COMPLETED,
                progressPercent = 100,
                errorMessage = "",
                updatedAt = System.currentTimeMillis()
            )
            dao.upsertShot(row.toEntity())
            row
        }
        _readyVideoUris.update { it + restoredFile.absolutePath }
        updated
    }

@OptIn(UnstableApi::class)
internal suspend fun DramaRepository.inspectAudioVideoDurationSyncImpl(episodeId: String): List<AudioVideoSyncIssue> {
    if (episodeId.isBlank()) return emptyList()
    val shots = dao.getEpisodeShots(episodeId).map { it.toDomain() }.sortedBy { it.shotIndex }
    return withContext(Dispatchers.IO) {
        shots.mapNotNull { shot ->
            if (isShotLocked(shot.id)) return@mapNotNull null
            val audioMs = resolveActualShotAudioDurationMs(shot)
            if (audioMs <= 0L) return@mapNotNull null
            val audioSec = audioMs / 1000.0
            val videoSec = shot.durationSeconds.coerceAtLeast(1)
            val deltaSec = audioSec - videoSec.toDouble()
            if (abs(deltaSec) > 0.5) {
                AudioVideoSyncIssue(
                    shotId = shot.id,
                    shotIndex = shot.shotIndex,
                    videoDurationSec = videoSec,
                    audioDurationSec = audioSec,
                    deltaSec = deltaSec
                )
            } else {
                null
            }
        }
    }
}

@OptIn(UnstableApi::class)
internal suspend fun DramaRepository.calibrateShotDurationsToAudioImpl(episodeId: String): Result<Int> = runSuspendCatching {
    require(episodeId.isNotBlank()) { "剧集 ID 不能为空" }
    dao.getEpisode(episodeId)?.toDomain() ?: error("剧集不存在")
    val shots = dao.getEpisodeShots(episodeId).map { it.toDomain() }.sortedBy { it.shotIndex }
    val now = System.currentTimeMillis()
    val updatedShots = withContext(Dispatchers.IO) {
        shots.mapNotNull { shot ->
            if (isShotLocked(shot.id) || shot.hasActiveVideoWork() || isVideoGenerating(shot.id)) return@mapNotNull null
            val audioMs = resolveActualShotAudioDurationMs(shot)
            if (audioMs <= 0L) return@mapNotNull null
            val targetSec = ceil(audioMs / 1000.0).toInt().coerceIn(1, 30)
            if (targetSec != shot.durationSeconds) {
                shot.copy(durationSeconds = targetSec, updatedAt = now)
            } else {
                null
            }
        }
    }
    if (updatedShots.isNotEmpty()) {
        runInRoomTransaction {
            check(dao.getEpisodeShots(episodeId).map { it.toDomain() } == shots) { "校准期间分镜已修改，请重试" }
            updatedShots.forEach { checkNotNull(saveShotEditableFields(it)) }
        }
    }
    updatedShots.size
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

private val actualCostLedgerCache = ConcurrentHashMap<String, CachedLedgerSnapshot>()
private const val BUDGET_CARRY = "BUDGET_CARRY"

internal suspend fun DramaRepository.readActualCostLedgerEntriesImpl(strict: Boolean = false): List<ActualCostLedgerEntry> =
    readBudgetEntries(strict).filterNot { it.action == BUDGET_CARRY }

internal suspend fun DramaRepository.readBudgetEntries(strict: Boolean = true): List<ActualCostLedgerEntry> =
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

internal suspend fun DramaRepository.buildLedgerShotContext(strict: Boolean = false): Map<String, LedgerShotContext> {
    val projects = try {
        dao.observeProjects().first()
    } catch (ce: CancellationException) {
        throw ce
    } catch (e: Exception) {
        if (strict) throw e
        emptyList()
    }
    val context = HashMap<String, LedgerShotContext>()
    for (project in projects) {
        val projectLabel = project.title.ifBlank { "未命名项目" }
        val episodes = try {
            dao.getProjectEpisodes(project.id)
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            if (strict) throw e
            emptyList()
        }
        val episodeLabels = episodes.associate { ep ->
            ep.id to "第${ep.episodeNumber}集 ${ep.title}".trim()
        }
        val shots = try {
            dao.getProjectShots(project.id)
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
    }
    return context
}

internal suspend fun DramaRepository.summarizeActualCostLedgerImpl(recentLimit: Int): ActualCostLedgerSummary {
    val entries = readActualCostLedgerEntries()
    if (entries.isEmpty()) return ActualCostLedgerSummary.EMPTY
    val context = buildLedgerShotContext()
    return ActualCostLedgerAnalyzer.summarize(entries.filterNot { it.historicalCopy }, context, recentLimit)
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
    return entries.sumOf { entry ->
        val belongs = entry.projectId.trim().ifBlank { context[entry.shotId]?.projectId.orEmpty() } == cleanId
        if (belongs && entry.amountCny.isFinite() && entry.amountCny > 0.0) entry.amountCny else 0.0
    }
}

internal fun DramaRepository.estimateVideoShotCostCny(providerType: VideoProviderType, durationSeconds: Int): Double {
    val perSec = when (providerType) {
        VideoProviderType.LOCAL_DEMO -> 0.0
        VideoProviderType.WANX -> 0.24
        VideoProviderType.CUSTOM_REST -> 0.30
        VideoProviderType.SEEDANCE -> 0.36
        VideoProviderType.HAILUO -> 0.40
        VideoProviderType.KLING -> 0.48
        VideoProviderType.RUNWAY -> 0.56
    }
    return perSec * ProductionCostEstimator.billableVideoSeconds(providerType, durationSeconds)
}

internal fun DramaRepository.estimateImageCallCostCny(config: ImageModelConfig): Double {
    if (config.providerType == ImageProviderType.LOCAL_KEYFRAME || config.apiKey.isBlank()) return 0.0
    return when (config.providerType) {
        ImageProviderType.LOCAL_KEYFRAME -> 0.0
        ImageProviderType.DASHSCOPE_WANX_IMG -> 0.12
        ImageProviderType.OPENAI_COMPAT -> 0.15
    }
}

internal fun DramaRepository.estimateTtsCallCostCny(config: TtsModelConfig, text: String): Double {
    if (config.providerType == TtsProviderType.LOCAL_SYNTH_TTS || config.apiKey.isBlank()) return 0.0
    val charCount = text.trim().length
    if (charCount <= 0) return 0.0
    val perThousand = when (config.providerType) {
        TtsProviderType.LOCAL_SYNTH_TTS -> 0.0
        TtsProviderType.DASHSCOPE_COSYVOICE -> 0.10
        TtsProviderType.OPENAI_COMPAT_TTS -> 0.12
        TtsProviderType.FISH_SPEECH -> 0.15
        TtsProviderType.MINIMAX_TTS -> 0.18
    }
    return (charCount / 1000.0) * perThousand
}

internal fun DramaRepository.estimateLipSyncCallCostCny(config: LipSyncModelConfig): Double {
    if (config.providerType == LipSyncProviderType.DISABLED || config.apiKey.isBlank()) return 0.0
    return when (config.providerType) {
        LipSyncProviderType.DISABLED -> 0.0
        LipSyncProviderType.MUSETALK_COMPAT -> 0.15
        LipSyncProviderType.FAL_LATENTSYNC -> 0.65
        LipSyncProviderType.KLING_LIPSYNC -> 0.80
    }
}

/**
 * 为一次可能产生费用的远端调用做原子“校验 + 在途预留”。
 *
 * 仅做预算校验存在 TOCTOU 竞态：并发调用会同时通过校验，随后一起超额消费。
 * 这里在账本锁内完成校验并登记预留，预留期间并发调用会把这笔金额计入硬预算。
 *
 * 结束时：
 * - 本地合成、缓存命中或明确拒单：释放预留；传输中断时保留待核对金额；
 * - 产生费用且账本落账成功：释放预留（费用已入账）；
 * - 产生费用但账本写入失败：保留预留作为待结算负债，禁止按零费用继续放行。
 *
 * @param reserveOnFirstPost 仅用于所有远端调用均经过 HttpAdapterSupport 的配音服务，缓存命中无需预留。
 */
internal suspend fun <T> DramaRepository.withMediaBudgetReservation(
    projectId: String,
    estimatedCostCny: Double,
    stageLabel: String,
    beforeReserve: suspend () -> Unit = {},
    beforeDispatch: suspend () -> Unit = {},
    reserveOnFirstPost: Boolean = false,
    block: suspend (charge: suspend (ActualCostLedgerEntry) -> Unit) -> T
): T {
    require(estimatedCostCny.isFinite() && estimatedCostCny >= 0.0) { "调用估价无效（$stageLabel）" }
    val safeCost = estimatedCostCny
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
                reservationId = reservation?.id.orEmpty(),
                operationId = currentCoroutineContext()[OperationCosts]?.id ?: entry.operationId,
                batchOperationId = currentCoroutineContext()[BatchCostLimit]?.operationId?.takeIf { it.isNotBlank() }
                    ?: entry.batchOperationId
            )
            if (!actualCostLedger.appendWithStatus(linkedEntry)) appendFailed = true
        }
    }

    val submission = ModelSubmission(beforeBackoff = {
        reservation?.let { BudgetLedgerCoordinator.markRejected(it) }
    }) { retry ->
        if (deferred && !retry) reservation = reserve()
        if (retry || deferred) beforeDispatch()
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
                    // 费用已发生但账本没写进去：保留预留，避免硬预算把这笔消费当作零。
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
                                message = "请求费用待核实，已保留 ¥${String.format(Locale.US, "%.2f", toRelease.amountCny)} 预留（$stageLabel，${toRelease.id}）"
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
    if (!estimatedNextCostCny.isFinite() || estimatedNextCostCny < 0.0) {
        throw BudgetExceededException("无法核实请求费用，已暂停远端调用（$stageLabel）")
    }
    if (estimatedNextCostCny > 0.0) {
        try {
            BudgetLedgerCoordinator.withLedgerLock { mergePendingPortableLedgers() }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            throw BudgetExceededException("导入费用账本尚未恢复，已暂停远端调用（$stageLabel）")
        }
        currentCoroutineContext()[BatchCostLimit]?.checkNext(this, estimatedNextCostCny, stageLabel)
        val operation = currentCoroutineContext()[OperationCosts]
        if (operation != null && operation.maxCostCny != null &&
            batchCostCny(operation.id) + estimatedNextCostCny > operation.maxCostCny + 1e-9) {
            throw BudgetExceededException("已超出本次智能体操作的费用上限，请重新核价（$stageLabel）")
        }
        // Another entry point may have used project funds since the tool was priced.
        if (operation?.projectCapCny != null &&
            projectBudgetUsageCny(projectId) + estimatedNextCostCny > operation.projectCapCny + 1e-9) {
            throw BudgetExceededException("项目可用预算已变化，请重新核价（$stageLabel）")
        }
    }
    val governance = if (estimatedNextCostCny > 0.0) configStore.requireCostGovernanceConfig().sanitized()
        else configStore.getCostGovernanceConfig().sanitized()
    // Agent 审批只影响会话策略，不能豁免用户单独配置的任一硬限额。
    if (!governance.hardStopEnabled) return
    val hasMonthlyCap = governance.monthlyBudgetCapCny > 0.0
    val hasProjectCap = governance.projectBudgetCapCny > 0.0
    if (!hasMonthlyCap && !hasProjectCap) return

    val nextCost = estimatedNextCostCny
    BudgetLedgerCoordinator.withLedgerLock {
        val (entries, reservations) = try {
            readBudgetEntries() to BudgetLedgerCoordinator.pendingReservations(costLedgerFile)
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            throw BudgetExceededException("无法核实费用账本或预算预留，已暂停远端调用（$stageLabel）")
        }
        val pending = reservations.outstandingAfter(entries)
        val nowMs = System.currentTimeMillis()
        val monthStartMs = Calendar.getInstance().apply {
            timeInMillis = nowMs
            set(Calendar.DAY_OF_MONTH, 1)
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis

        if (hasMonthlyCap) {
            val monthlySpent = entries.sumOf { entry ->
                val amount = if (entry.amountCny.isFinite() && entry.amountCny > 0.0) entry.amountCny else 0.0
                if (!entry.historicalCopy && entry.timestamp >= monthStartMs) amount else 0.0
            }
            val inFlightMonthly = pending.filter { it.createdAtMs >= monthStartMs }.sumOf { it.amountCny }
            val effectiveMonthlySpent = monthlySpent + inFlightMonthly
            if (effectiveMonthlySpent + nextCost > governance.monthlyBudgetCapCny + 1e-9) {
                throw BudgetExceededException(
                    "已触发月度预算硬熔断（$stageLabel）：本月累计 ¥${String.format(Locale.US, "%.2f", effectiveMonthlySpent)} + 预计 ¥${String.format(Locale.US, "%.2f", nextCost)} 超过月度上限 ¥${String.format(Locale.US, "%.2f", governance.monthlyBudgetCapCny)}"
                )
            }
        }

        val cleanProjectId = projectId.trim()
        if (hasProjectCap && cleanProjectId.isNotEmpty()) {
            val needsShotContext = entries.any { entry ->
                entry.projectId.isBlank() &&
                    entry.shotId.isNotBlank() &&
                    entry.amountCny.isFinite() &&
                    entry.amountCny > 0.0
            }
            val context = if (needsShotContext) buildLedgerShotContext(strict = true) else emptyMap()
            val projectSpent = entries.sumOf { entry ->
                val amount = if (entry.amountCny.isFinite() && entry.amountCny > 0.0) entry.amountCny else 0.0
                val belongs = entry.projectId.trim().ifBlank { context[entry.shotId]?.projectId.orEmpty() } == cleanProjectId
                if (belongs) amount else 0.0
            }
            val inFlightProject = pending.filter { it.projectId == cleanProjectId }.sumOf { it.amountCny }
            val effectiveProjectSpent = projectSpent + inFlightProject
            if (effectiveProjectSpent + nextCost > governance.projectBudgetCapCny + 1e-9) {
                throw BudgetExceededException(
                    "已触发项目预算硬熔断（$stageLabel）：该项目累计 ¥${String.format(Locale.US, "%.2f", effectiveProjectSpent)} + 预计 ¥${String.format(Locale.US, "%.2f", nextCost)} 超过项目上限 ¥${String.format(Locale.US, "%.2f", governance.projectBudgetCapCny)}"
                )
            }
        }
    }
}

internal suspend fun DramaRepository.exportActualCostLedgerCsvImpl(): Result<File> = runSuspendCatching {
    val entries = readActualCostLedgerEntries()
    require(entries.isNotEmpty()) { "账本暂无记录，无需导出" }
    val context = buildLedgerShotContext()
    val csv = ActualCostLedgerAnalyzer.toCsv(entries.filterNot { it.historicalCopy }, context)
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

internal fun DramaRepository.shotTakesDir(shotId: String): File =
    File(shotTakesRootDir, sanitizeToken(shotId, "shot"))

internal fun DramaRepository.archiveCurrentShotVideoIfNeeded(shot: StoryboardShot) {
    val currentFile = resolveShotVideoFile(shot) ?: return
    if (!currentFile.exists() || !currentFile.isFile || currentFile.length() <= 0L) return
    val dir = shotTakesDir(shot.id)
    if (!dir.exists()) dir.mkdirs()
    val ext = currentFile.extension.lowercase().ifBlank { "mp4" }
    val ts = System.currentTimeMillis()
    val takeFile = File(dir, "take_${ts}_${UUID.randomUUID().toString().take(4)}.$ext")
    runCatching { atomicCopyFile(currentFile, takeFile) }

    // Archive files can be referenced by snapshots and JSON backups that are not
    // available to this synchronous helper. Keep old files until a reference-aware
    // cleanup can prove they are unused.
}

internal fun DramaRepository.parseTakeTimestamp(file: File): Long {
    val match = Regex("^take_(\\d+)_").find(file.name)
    return match?.groupValues?.getOrNull(1)?.toLongOrNull() ?: file.lastModified()
}

@OptIn(UnstableApi::class)
internal fun DramaRepository.resolveActualShotAudioDurationMs(shot: StoryboardShot): Long {
    if (shot.audioDurationMs > 0L) return shot.audioDurationMs
    val audioFile = resolveExistingLocalFile(shot.localAudioPath) ?: return 0L
    return runCatching { GainAndFadeAudioProcessor.readWavDurationMs(audioFile) }
        .getOrDefault(0L)
}

@OptIn(UnstableApi::class)
internal fun DramaRepository.resolveShotAudioOrFallbackDurationMs(shot: StoryboardShot): Long {
    val actual = resolveActualShotAudioDurationMs(shot)
    return if (actual > 0L) actual else shot.durationSeconds.coerceAtLeast(1) * 1000L
}

internal fun DramaRepository.resolveShotSubtitleDurationMs(shot: StoryboardShot): Long {
    val fallbackMs = shot.audioDurationMs.takeIf { it > 0L }
        ?: (shot.durationSeconds.coerceAtLeast(1) * 1000L)
    val videoFile = resolveShotVideoFile(shot) ?: return fallbackMs
    return runCatching {
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(videoFile.absolutePath)
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull()
                ?.takeIf { it > 0L }
                ?: fallbackMs
        } finally {
            runCatching { retriever.release() }
        }
    }.getOrDefault(fallbackMs)
}

internal fun DramaRepository.resolveVideoDurationMs(videoFile: File, shots: List<StoryboardShot>): Long {
    val fallbackMs = shots.sumOf { shot ->
        shot.audioDurationMs.takeIf { it > 0L }
            ?: (shot.durationSeconds.coerceAtLeast(1) * 1000L)
    }.coerceAtLeast(1000L)
    return runCatching {
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(videoFile.absolutePath)
            retriever
                .extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull()
                ?.takeIf { it > 0L }
                ?: fallbackMs
        } finally {
            runCatching { retriever.release() }
        }
    }.getOrDefault(fallbackMs)
}

internal suspend fun DramaRepository.extractShotFrameAtMsImpl(
    shotId: String,
    timestampMs: Long,
    setAsNextShotFirstFrame: Boolean,
    film: FilmPlayback? = null): Result<File> = runSuspendCatching {
    require(shotId.isNotBlank()) { "分镜 ID 不能为空" }
    val shot = dao.getShot(shotId)?.toDomain() ?: error("未找到分镜")
    val position = film?.locate(timestampMs)
    suspend fun matchesFilm(): Boolean = film == null || (position?.shotId == shotId &&
        film.episodeId == shot.episodeId && loadFilmPlayback(shot.episodeId, film.exportedAt)?.plan == film.plan)
    require(matchesFilm()) { "成片已变更或当前位置不属于分镜，请重新打开成片" }
    val videoPath = if (film == null) shot.localVideoPath.trim() else withContext(Dispatchers.IO) {
        resolveShotVideoFile(shot)?.absolutePath.orEmpty()
    }
    require(videoPath.isNotBlank()) { "当前分镜尚未生成本地视频，无法精准抽帧" }
    val videoFile = File(videoPath)
    val videoValid = withContext(Dispatchers.IO) {
        videoFile.exists() && videoFile.isFile && videoFile.length() > 0L
    }
    require(videoValid) { "分镜视频文件不存在或为空：${videoFile.absolutePath}" }

    suspend fun nextShot() = if (setAsNextShotFirstFrame) {
        dao.getEpisodeShots(shot.episodeId).filter { it.shotIndex > shot.shotIndex }.minByOrNull { it.shotIndex }?.toDomain()
    } else null
    val next = nextShot()
    require(film == null || !setAsNextShotFirstFrame || (next != null && next.id == position?.nextId)) { "下一镜不存在或顺序已改变" }
    require(!isShotLocked(shotId) && (next == null || !isShotLocked(next.id))) { "请先解锁要修改的分镜" }
    requireNoVideoWork(shot)
    next?.let { requireNoVideoWork(it) }
    val safeTimestampMs = position?.sourceMs ?: timestampMs.coerceAtLeast(0L)
    val frameFile = withContext(Dispatchers.IO) {
        if (!keyframesDir.exists()) keyframesDir.mkdirs()
        val outFile = File(
            keyframesDir,
            "frame_${sanitizeToken(shot.id, "shot")}_${safeTimestampMs}_${UUID.randomUUID()}.png"
        )
        FrameExtractorHelper.extractFrameAtMs(
            videoFile = videoFile,
            timestampMs = safeTimestampMs,
            outputFile = outFile
        )
    }.getOrThrow()

    var publicUrl = ""
    val hostCfg = configStore.getImageHostConfig()
    val uploader = imageHostUploader
    if (isImageHostReady(hostCfg) && uploader != null) {
        publicUrl = runSuspendCatching { uploader.uploadImage(hostCfg, frameFile) }.getOrDefault("")
    }
    val resolvedFrameRef = publicUrl.ifBlank { frameFile.absolutePath }
    val now = System.currentTimeMillis()
    saveProducedMedia(frameFile, "抽帧期间源镜头或下一镜已变更，已放弃写入") {
        if (!matchesFilm()) return@saveProducedMedia null
        if (dao.getShot(shotId)?.toDomain() != shot || nextShot() != next || isShotLocked(shotId) ||
            isVideoGenerating(shotId) || (next != null && (isShotLocked(next.id) || isVideoGenerating(next.id)))) return@saveProducedMedia null
        // The tail is derived from the source video. Only the next clip's input changed.
        dao.upsertShot(shot.copy(lastFrameUrl = resolvedFrameRef, updatedAt = now).toEntity())
        if (next != null) {
            dao.upsertShot(next.copy(firstFrameUrl = resolvedFrameRef, keyframeLocalPath = frameFile.absolutePath,
                updatedAt = now).invalidateChangedMedia(next).toEntity())
        }
        dao.invalidateEpisodeExport(shot.episodeId)
        frameFile
    }
}
