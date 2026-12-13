package com.huangguo.drama.data

import com.huangguo.drama.data.local.CharacterVariantStore
import com.huangguo.drama.data.local.toDomain
import com.huangguo.drama.data.local.toEntity
import com.huangguo.drama.data.remote.AutoEpisodeDirector
import com.huangguo.drama.data.remote.AutoProductionProgress
import com.huangguo.drama.data.remote.AutoProductionSummary
import com.huangguo.drama.data.remote.MultiEpisodeProductionReport
import com.huangguo.drama.data.remote.PromptCompiler
import com.huangguo.drama.data.remote.BudgetExceededException
import com.huangguo.drama.data.remote.BudgetHardStopBypass
import com.huangguo.drama.data.remote.BudgetLedgerCoordinator
import com.huangguo.drama.data.remote.BudgetReservation
import com.huangguo.drama.domain.ProductionCostEstimate
import com.huangguo.drama.domain.ProductionCostEstimator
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

internal suspend fun DramaRepository.generateShotKeyframeImpl(shotId: String): Result<StoryboardShot> = runSuspendCatching {
    val svc = imageService ?: error("文生图服务未初始化")
    val shot = dao.getShot(shotId)?.toDomain() ?: error("未找到分镜")
    val project = dao.getProject(shot.projectId)?.toDomain() ?: error("项目不存在")
    val chars = dao.getCharacters(project.id).map { it.toDomain() }
    val scene = shot.sceneId.takeIf { it.isNotBlank() }?.let { dao.getScene(it)?.toDomain() }
    val imgCfg = resolveImageConfigForProject(project.id)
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
        stageLabel = "分镜关键帧生图(${imgCfg.providerType.displayName})"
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
    saveProducedMedia(generated.localFile, "分镜 $shotId 已被删除，已放弃写入关键帧结果") {
        val latest = dao.getShot(shotId)?.takeIf { it.projectId == shot.projectId }?.toDomain()
            ?: return@saveProducedMedia null
        val updated = latest.copy(
            keyframeLocalPath = generated.localFile.absolutePath,
            firstFrameUrl = publicUrl.ifBlank { latest.firstFrameUrl },
            updatedAt = System.currentTimeMillis()
        )
        dao.upsertShot(updated.toEntity())
        updated
    }
}

internal suspend fun DramaRepository.extractPreviousTailFrameToShotImpl(shotId: String): Result<StoryboardShot> = runSuspendCatching {
    val shot = dao.getShot(shotId)?.toDomain() ?: error("未找到分镜")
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
    saveProducedMedia(extracted, "分镜 $shotId 已被删除，已放弃写入尾帧结果") {
        val latest = dao.getShot(shotId)?.takeIf { it.projectId == shot.projectId }?.toDomain()
            ?: return@saveProducedMedia null
        val updated = latest.copy(
            keyframeLocalPath = extracted.absolutePath,
            firstFrameUrl = publicUrl.ifBlank { latest.firstFrameUrl },
            updatedAt = System.currentTimeMillis()
        )
        dao.upsertShot(updated.toEntity())
        updated
    }
}

@OptIn(UnstableApi::class)
internal suspend fun DramaRepository.generateShotAudioImpl(shotId: String): Result<StoryboardShot> = runSuspendCatching {
    val tts = cloudTtsService ?: error("配音服务未初始化")
    val shot = dao.getShot(shotId)?.toDomain() ?: error("未找到分镜")
    val hasNarration = shot.narration.isNotBlank()
    val hasDialogue = shot.dialogue.isNotBlank()
    require(hasNarration || hasDialogue) { "当前分镜没有台词或旁白，无法生成配音" }

    val ttsCfg = resolveTtsConfigForProject(shot.projectId)
    val glossary = getProjectGlossary(shot.projectId)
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
    val timestamp = System.currentTimeMillis()

    data class PlannedSpeechSegment(
        val config: TtsModelConfig,
        val text: String,
        val voiceId: String,
        val outputBaseName: String,
        val emotion: String = "neutral",
        val referenceAudioPath: String = "",
        val referenceAudioUrl: String = ""
    )

    val plannedSegments = buildList {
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
                    outputBaseName = "tts_${shot.id}_narration_$timestamp",
                    emotion = "neutral"
                )
            )
        }
        dialogueTurns.forEachIndexed { index, turn ->
            val speaker = turn.speaker
            val voiceId = speaker?.voiceId?.takeIf { it.isNotBlank() } ?: ttsCfg.defaultVoiceId
            val speakerSpeed = speaker?.id?.let { getCharacterVoiceSpeed(it) } ?: ttsCfg.speed
            val baseName = if (!hasNarration && dialogueTurns.size == 1) {
                "tts_${shot.id}_$timestamp"
            } else {
                "tts_${shot.id}_turn_${index}_$timestamp"
            }
            add(
                PlannedSpeechSegment(
                    config = ttsCfg.copy(speed = speakerSpeed),
                    text = turn.text,
                    voiceId = voiceId,
                    outputBaseName = baseName,
                    emotion = shot.emotionMood,
                    referenceAudioPath = speaker?.voiceReferencePath.orEmpty(),
                    referenceAudioUrl = speaker?.voiceReferenceUrl.orEmpty()
                )
            )
        }
    }
    require(plannedSegments.isNotEmpty()) { "当前分镜没有台词或旁白，无法生成配音" }

    val estTotalTtsCost = plannedSegments.sumOf { seg ->
        estimateTtsCallCostCny(seg.config, seg.text)
    }

    val (finalAudioFile, finalDurationMs) = withMediaBudgetReservation(
        projectId = shot.projectId,
        estimatedCostCny = estTotalTtsCost,
        stageLabel = "配音合成(${ttsCfg.providerType.displayName})"
    ) { charge ->
    if (plannedSegments.size == 1) {
        val seg = plannedSegments.first()
        val result = tts.synthesizeDialogue(
            config = seg.config,
            text = seg.text,
            voiceId = seg.voiceId,
            outputBaseName = seg.outputBaseName,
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
            for (seg in plannedSegments) {
                val segResult = tts.synthesizeDialogue(
                    config = seg.config,
                    text = seg.text,
                    voiceId = seg.voiceId,
                    outputBaseName = seg.outputBaseName,
                    emotion = seg.emotion,
                    referenceAudioPath = seg.referenceAudioPath,
                    referenceAudioUrl = seg.referenceAudioUrl
                )
                tempTurnFiles.add(segResult.audioFile)
                fallbackDurationSumMs += segResult.durationMs
                if (segResult.usedRemote && !segResult.cacheHit) {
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
                                durationSeconds = ((segResult.durationMs + 999L) / 1000L).toInt().coerceAtLeast(0),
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
            }
            val silenceGapMs = 280
            val targetFile = withContext(Dispatchers.IO) {
                if (!audioDir.exists()) audioDir.mkdirs()
                val out = File(audioDir, "tts_${shot.id}_multi_$timestamp.wav")
                GainAndFadeAudioProcessor.concatenateWavFilesWithSilence(
                    wavFiles = tempTurnFiles,
                    silenceGapMs = silenceGapMs,
                    outputFile = out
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
    }

    saveProducedMedia(finalAudioFile, "分镜 $shotId 已被删除，已放弃写入配音结果") {
        val latestShot = dao.getShot(shotId)?.takeIf { it.projectId == shot.projectId }?.toDomain()
            ?: return@saveProducedMedia null
        val hadLipSync = latestShot.lipSyncedVideoPath.isNotBlank()
        var rolledBackVideoPath = latestShot.localVideoPath
        var restoredTakeId: String? = null
        val lipPath = latestShot.lipSyncedVideoPath.trim()
        if (hadLipSync && latestShot.localVideoPath.trim() == lipPath) {
            val existingTakes = dao.getShotTakes(latestShot.id).map { it.toDomain() }
            val nonLipSyncTakes = existingTakes.filter { take ->
                val path = take.localVideoPath.trim()
                path.isNotEmpty() && path != lipPath && !isLipSyncTake(take, latestShot)
            }
            val bestOriginalTake = withContext(Dispatchers.IO) {
                nonLipSyncTakes.firstOrNull { take ->
                    val f = File(take.localVideoPath.trim())
                    f.exists() && f.isFile && f.length() > 0L
                }
            } ?: nonLipSyncTakes.firstOrNull()

            if (bestOriginalTake != null) {
                rolledBackVideoPath = bestOriginalTake.localVideoPath
                restoredTakeId = bestOriginalTake.id
            } else {
                val diskFallback = withContext(Dispatchers.IO) {
                    listShotTakes(latestShot.id).firstOrNull { record ->
                        val path = record.filePath.trim()
                        path.isNotEmpty() && path != lipPath && File(path).let { it.exists() && it.length() > 0L }
                    }?.filePath
                }
                rolledBackVideoPath = diskFallback.orEmpty()
            }
        }
        val updated = latestShot.copy(
            localAudioPath = finalAudioFile.absolutePath,
            audioDurationMs = finalDurationMs,
            localVideoPath = rolledBackVideoPath,
            lipSyncedVideoPath = if (hadLipSync) "" else latestShot.lipSyncedVideoPath,
            updatedAt = System.currentTimeMillis()
        )
        if (restoredTakeId != null) {
            dao.selectShotTakeAtomic(latestShot.id, restoredTakeId, updated.toEntity())
        } else {
            dao.upsertShot(updated.toEntity())
        }
        updated
    }
}

internal suspend fun DramaRepository.applyLipSyncToShotImpl(shotId: String, audioPublicUrl: String): Result<StoryboardShot> = runSuspendCatching {
    val svc = lipSyncService ?: error("对口型服务未初始化")
    val shot = dao.getShot(shotId)?.toDomain() ?: error("未找到分镜")
    require(shot.dialogue.isNotBlank() || shot.narration.isBlank()) { "当前分镜为纯旁白镜头，无需进行人物对口型" }
    require(shot.narration.isBlank()) { "当前分镜包含旁白与对白混轨，为避免旁白期间人物错误张口，已跳过对口型" }
    require(shot.remoteVideoUrl.isNotBlank()) { "请先使用云端视频模型生成带公网地址的视频" }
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
    val cfg = resolveLipSyncConfigForProject(shot.projectId)
    val estLipSyncCost = estimateLipSyncCallCostCny(cfg)
    val audioDurationSeconds = ((shot.audioDurationMs + 999L) / 1000L).toInt().coerceAtLeast(1)
    val syncedFile = withMediaBudgetReservation(
        projectId = shot.projectId,
        estimatedCostCny = estLipSyncCost,
        stageLabel = "对口型(${cfg.providerType.displayName})"
    ) { charge ->
        val file = svc.applyLipSync(
            config = cfg,
            videoUrl = shot.remoteVideoUrl,
            audioUrl = resolvedAudioUrl,
            shotId = shot.id,
            audioDurationSeconds = audioDurationSeconds
        )
        val syncedValid = withContext(Dispatchers.IO) { file.exists() && file.length() > 0L }
        require(syncedValid) { "对口型生成的视频文件无效" }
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
        file
    }
    saveProducedMedia(syncedFile, "分镜 $shotId 已被删除，已放弃写入对口型结果") {
        val latestShot = dao.getShot(shotId)?.takeIf { it.projectId == shot.projectId }?.toDomain()
            ?: return@saveProducedMedia null
        val originalVideoPath = latestShot.localVideoPath.trim()
        if (originalVideoPath.isNotBlank() &&
            originalVideoPath != syncedFile.absolutePath &&
            originalVideoPath != latestShot.lipSyncedVideoPath.trim()
        ) {
            val existingTakes = dao.getShotTakes(latestShot.id)
            val alreadyBackedUp = existingTakes.any { it.localVideoPath.trim() == originalVideoPath }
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
        updated
    }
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
    val ttsCfg = if (projectId.isNotBlank()) resolveTtsConfigForProject(projectId) else configStore.getTtsConfig()
    val lipSyncCfg = if (projectId.isNotBlank()) resolveLipSyncConfigForProject(projectId) else configStore.getLipSyncConfig()
    return ProductionCostEstimator.estimateEpisode(
        shots = shots,
        videoProvider = videoProvider,
        imageProvider = imgCfg.providerType,
        ttsProvider = ttsCfg.providerType,
        lipSyncProvider = lipSyncCfg.providerType,
        includeLipSync = enableAutoLipSync
    )
}

internal suspend fun DramaRepository.estimateBookRemainingCostImpl(
    projectId: String,
    targetShotsPerUnadaptedChapter: Int): ProductionCostEstimate {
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
    val ttsConfig = resolveTtsConfigForProject(projectId)
    val lipSyncConfig = resolveLipSyncConfigForProject(projectId)
    return ProductionCostEstimator.estimateBookRemainingCost(
        project = project,
        episodes = episodes,
        existingShots = existingShots,
        targetShotsPerUnadaptedChapter = targetShotsPerUnadaptedChapter,
        videoConfig = videoConfig,
        imageConfig = imageConfig,
        ttsConfig = ttsConfig,
        lipSyncConfig = lipSyncConfig
    )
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
    val summary = AutoEpisodeDirector().produceEpisodeEndToEnd(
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
            dao.getShot(shotId)?.let {
                dao.upsertShot(it.copy(durationSeconds = sec, updatedAt = System.currentTimeMillis()))
            }
        },
        assembleEpisode = { epId, burnSub, bgm, progressCb ->
            assembleEpisodeVideo(
                episodeId = epId,
                exportToGallery = true,
                burnSubtitles = burnSub,
                bgmFile = bgm,
                onProgress = progressCb
            )
        },
        videoQualityChecker = { file ->
            val report = VideoQualityInspector.inspect(file)
            (report.verdict != QaVerdict.FAILED) to report.reason
        },
        onProgress = onProgress,
        adaptChapterFaithfully = { epId -> adaptImportedChapterFaithfully(epId) },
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
    val estimatedCostPerEpisodeCny = if (maxBudgetCny > 0.0) {
        val remainingEstimate = estimateBookRemainingCost(projectId)
        if (remainingEstimate.episodeCount > 0) {
            remainingEstimate.estimatedCostCny / remainingEstimate.episodeCount
        } else {
            0.0
        }
    } else {
        0.0
    }

    AutoEpisodeDirector().produceMultipleEpisodesEndToEnd(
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
                dao.getShot(shotId)?.let {
                    dao.upsertShot(it.copy(durationSeconds = sec, updatedAt = System.currentTimeMillis()))
                }
            }
        },
        assembleEpisode = { epId, burnSub, bgm, progressCb ->
            assembleEpisodeVideo(
                episodeId = epId,
                exportToGallery = true,
                burnSubtitles = burnSub,
                bgmFile = bgm,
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
        adaptChapterFaithfully = { epId -> adaptImportedChapterFaithfully(epId) },
        maxBudgetCny = maxBudgetCny.coerceAtLeast(0.0),
        estimatedCostPerEpisodeCny = estimatedCostPerEpisodeCny,
        lockedShotIds = lockedShotIds
    )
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
    val lockedShotIds = getLockedShotIds()
    var ok = 0
    var fail = 0
    for ((index, shot) in shots.withIndex()) {
        currentCoroutineContext().ensureActive()
        if (shot.id in lockedShotIds) {
            if (shot.status == ShotStatus.COMPLETED &&
                withContext(Dispatchers.IO) { resolveShotVideoFile(shot) != null }
            ) {
                ok++
            }
            continue
        }
        val alreadyCompleted = shot.status == ShotStatus.COMPLETED &&
            withContext(Dispatchers.IO) { resolveShotVideoFile(shot) != null }
        if (alreadyCompleted) {
            ok++
            continue
        }
        if (enableTailFrameChaining && index > 0 &&
            shot.keyframeLocalPath.isBlank() && shot.firstFrameUrl.isBlank()
        ) {
            val tailRes = extractPreviousTailFrameToShot(shot.id)
            val tailErr = tailRes.exceptionOrNull()
            if (tailErr is CancellationException) throw tailErr
        }
        val res = generateShotVideo(shot.id)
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
    for (shot in failedShots) {
        currentCoroutineContext().ensureActive()
        if (isShotLocked(shot.id)) continue
        val res = generateShotVideo(shot.id, forceNewSubmit = true)
        val err = res.exceptionOrNull()
        if (err is CancellationException) throw err
        if (res.isSuccess) {
            recoveredCount++
        }
    }
    recoveredCount
}

internal suspend fun DramaRepository.assembleEpisodeVideoImpl(
    episodeId: String,
    exportToGallery: Boolean,
    burnSubtitles: Boolean,
    bgmFile: File?,
    bgmVolume: Float,
    includeCliffhangerEndCard: Boolean,
    filmColorGrade: FilmColorGrade,
    includeChapterTitleCard: Boolean,
    watermarkText: String,
    qualityPreset: ExportQualityPreset,
    reuseCachedIfUnchanged: Boolean,
    onProgress: (Int) -> Unit = {}
): Result<String> = runSuspendCatching {
    require(episodeId.isNotBlank()) { "剧集 ID 不能为空" }
    val safeBgmVolume = if (bgmVolume.isNaN()) 0.22f else bgmVolume.coerceIn(0f, 1f)
    val episode = dao.getEpisode(episodeId)?.toDomain() ?: error("剧集不存在")
    val project = dao.getProject(episode.projectId)?.toDomain()
    val episodeBadgeText = "${project?.title.orEmpty().ifBlank { "黄果短剧" }} · 第${episode.episodeNumber}集"
    val shots = dao.getEpisodeShots(episodeId).map { it.toDomain() }
        .sortedBy { it.shotIndex }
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

    val speakerColorByName = charactersById.values
        .mapNotNull { ch ->
            val cleanName = ch.name.trim()
            if (cleanName.isNotEmpty() && ch.accentColor != 0L) cleanName to ch.accentColor else null
        }
        .toMap()
    val segments = withContext(Dispatchers.IO) {
        readyPairs.map { (shot, videoFile) ->
            val leadChar = shot.characterIds.firstOrNull()?.let { charactersById[it] }
            shot.toRenderSegment(videoFile).copy(
                speakerName = leadChar?.name.orEmpty(),
                speakerColorHex = leadChar?.accentColor ?: 0L,
                speakerColorByName = speakerColorByName
            )
        }
    }
    val glossary = getProjectGlossary(episode.projectId)
    val (introVideoFile, outroVideoFile) = withContext(Dispatchers.IO) {
        resolveExistingLocalFile(glossary.introVideoPath) to
            resolveExistingLocalFile(glossary.outroVideoPath)
    }
    val resolvedSubtitleStyle = SubtitleStylePreset.fromId(episode.subtitleStyleId)
    val resolvedAspectRatio = project?.aspectRatio?.ifBlank { VideoAspectRatio.LANDSCAPE_16_9.ratio }
        ?: VideoAspectRatio.LANDSCAPE_16_9.ratio
    val resolvedRespectVerticalSafeArea = resolvedAspectRatio == VideoAspectRatio.PORTRAIT_9_16.ratio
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
    val resolvedWatermark = watermarkText.trim()
    val watermarkSignature = EpisodeMediaComposer.buildWatermarkSignature(
        watermarkText = resolvedWatermark
    )
    val chapterCardSignature = EpisodeMediaComposer.buildChapterCardSignature(
        titleText = resolvedColdOpenTitle
    )

    if (reuseCachedIfUnchanged) {
        val reusableFile = withContext(Dispatchers.IO) {
            val fingerprint = RenderFingerprintCache.computeFingerprint(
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
                watermarkSignature = watermarkSignature,
                chapterCardSignature = chapterCardSignature
            )
            RenderFingerprintCache.findReusableOutputByFingerprint(exportsDir, fingerprint)
        }
        if (reusableFile != null && withContext(Dispatchers.IO) { reusableFile.exists() && reusableFile.length() > 0L }) {
            onProgress(100)
            val cachedEp = episode.copy(
                exportedVideoPath = reusableFile.absolutePath,
                exportedAt = System.currentTimeMillis(),
                burnSubtitles = burnSubtitles
            )
            dao.upsertEpisode(cachedEp.toEntity())
            _readyVideoUris.update { it + reusableFile.absolutePath }
            if (exportToGallery) {
                runSuspendCatching {
                    episodeAssembler.saveToPublicMovies(reusableFile, "Huangguo_${episode.id}")
                }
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
        File(exportsDir, "episode_${episode.id}_${System.currentTimeMillis()}.mp4")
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

    val updatedEp = episode.copy(
        exportedVideoPath = outFile.absolutePath,
        exportedAt = System.currentTimeMillis(),
        burnSubtitles = burnSubtitles
    )
    dao.upsertEpisode(updatedEp.toEntity())
    _readyVideoUris.update { it + outFile.absolutePath }

    if (exportToGallery) {
        runSuspendCatching {
            episodeAssembler.saveToPublicMovies(outFile, "Huangguo_${episode.id}")
        }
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

    val destFile = withContext(Dispatchers.IO) {
        archiveCurrentShotVideoIfNeeded(shot)
        if (!shotsDir.exists()) shotsDir.mkdirs()
        val ext = localVideoFile.extension.lowercase()
            .takeIf { it in setOf("mp4", "mov", "mkv", "webm") }
            ?: "mp4"
        val target = File(shotsDir, "shot_${sanitizeToken(shot.id, "shot")}_local_${System.currentTimeMillis()}.$ext")
        atomicCopyFile(localVideoFile, target)
    }

    val updated = saveProducedMedia(destFile, "分镜 $shotId 已被删除，已放弃绑定本地视频") {
        val latest = dao.getShot(shotId)?.takeIf { it.projectId == shot.projectId }?.toDomain()
            ?: return@saveProducedMedia null
        val row = latest.copy(
            localVideoPath = destFile.absolutePath,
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

        val restoredFile = withContext(Dispatchers.IO) {
            archiveCurrentShotVideoIfNeeded(shot)
            if (!shotsDir.exists()) shotsDir.mkdirs()
            val ext = takeFile.extension.lowercase().ifBlank { "mp4" }
            val target = File(shotsDir, "shot_${sanitizeToken(shot.id, "shot")}_restored_${System.currentTimeMillis()}.$ext")
            atomicCopyFile(takeFile, target)
        }

        val updated = saveProducedMedia(restoredFile, "分镜 $shotId 已被删除，已放弃恢复历史 Take") {
            val latest = dao.getShot(shotId)?.takeIf { it.projectId == shot.projectId }?.toDomain()
                ?: return@saveProducedMedia null
            val row = latest.copy(
                localVideoPath = restoredFile.absolutePath,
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
        dao.upsertShots(updatedShots.map { it.toEntity() })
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

internal suspend fun DramaRepository.readActualCostLedgerEntriesImpl(strict: Boolean = false): List<ActualCostLedgerEntry> =
    BudgetLedgerCoordinator.withLedgerLock {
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

internal suspend fun DramaRepository.buildLedgerShotContext(): Map<String, LedgerShotContext> {
    val projects = try {
        dao.observeProjects().first()
    } catch (ce: CancellationException) {
        throw ce
    } catch (_: Exception) {
        emptyList()
    }
    val context = HashMap<String, LedgerShotContext>()
    for (project in projects) {
        val projectLabel = project.title.ifBlank { "未命名项目" }
        val episodes = try {
            dao.getProjectEpisodes(project.id)
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            emptyList()
        }
        val episodeLabels = episodes.associate { ep ->
            ep.id to "第${ep.episodeNumber}集 ${ep.title}".trim()
        }
        val shots = try {
            dao.getProjectShots(project.id)
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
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
    return ActualCostLedgerAnalyzer.summarize(entries, context, recentLimit)
}

internal suspend fun DramaRepository.getProjectActualCostCnyImpl(projectId: String): Double {
    val cleanId = projectId.trim()
    if (cleanId.isEmpty()) return 0.0
    val entries = readActualCostLedgerEntries()
    if (entries.isEmpty()) return 0.0
    val needsShotContext = entries.any { entry ->
        entry.projectId.isBlank() &&
            entry.shotId.isNotBlank() &&
            entry.amountCny.isFinite() &&
            entry.amountCny > 0.0
    }
    val context = if (needsShotContext) buildLedgerShotContext() else emptyMap()
    return entries.sumOf { entry ->
        val belongs = entry.projectId.trim() == cleanId || context[entry.shotId]?.projectId == cleanId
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
    return perSec * durationSeconds.coerceAtLeast(1)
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
 * - 未产生费用（本地合成/缓存命中/远端调用抛错）：释放预留；
 * - 产生费用且账本落账成功：释放预留（费用已入账）；
 * - 产生费用但账本写入失败：保留预留作为待结算负债，禁止按零费用继续放行。
 *
 * @param charge 真正发生费用时调用，用于写入账本条目；可调用多次（如多段配音）。
 */
internal suspend fun <T> DramaRepository.withMediaBudgetReservation(
    projectId: String,
    estimatedCostCny: Double,
    stageLabel: String,
    block: suspend (charge: suspend (ActualCostLedgerEntry) -> Unit) -> T
): T {
    val safeCost = if (estimatedCostCny.isFinite() && estimatedCostCny > 0.0) estimatedCostCny else 0.0
    val reservation: BudgetReservation? = if (safeCost > 0.0) {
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
        }
    } else {
        null
    }

    var chargeAttempted = false
    var appendFailed = false
    val charge: suspend (ActualCostLedgerEntry) -> Unit = { entry ->
        chargeAttempted = true
        withContext(NonCancellable) {
            val linkedEntry = entry.copy(reservationId = reservation?.id.orEmpty())
            if (!actualCostLedger.appendWithStatus(linkedEntry)) appendFailed = true
        }
    }

    try {
        return block(charge)
    } finally {
        val toRelease = reservation
        if (toRelease != null) {
            withContext(NonCancellable) {
                if (chargeAttempted && appendFailed) {
                    // 费用已发生但账本没写进去：保留预留，避免硬预算把这笔消费当作零。
                    runCatching {
                        dao.insertTaskLog(
                            TaskLogEntry(
                                id = UUID.randomUUID().toString(),
                                timestamp = System.currentTimeMillis(),
                                providerName = stageLabel,
                                shotId = "",
                                action = "LEDGER_WRITE_FAILED",
                                httpCode = 0,
                                success = false,
                                message = "账本写入失败，已保留 ¥${String.format(Locale.US, "%.2f", toRelease.amountCny)} 预留作为待结算负债（$stageLabel）"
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
    val governance = configStore.getCostGovernanceConfig().sanitized()
    // 用户刚批准的一次性超预算操作：豁免只绑定当前调用上下文，
    // 不改写共享的持久化硬停开关，其他项目与后台 Worker 仍然受硬熔断保护。
    if (currentCoroutineContext()[BudgetHardStopBypass] != null) return
    if (!governance.hardStopEnabled) return
    val hasMonthlyCap = governance.monthlyBudgetCapCny > 0.0
    val hasProjectCap = governance.projectBudgetCapCny > 0.0
    if (!hasMonthlyCap && !hasProjectCap) return

    val nextCost = if (estimatedNextCostCny.isFinite() && estimatedNextCostCny > 0.0) {
        estimatedNextCostCny
    } else {
        0.0
    }
    BudgetLedgerCoordinator.withLedgerLock {
        val (entries, reservations) = try {
            readActualCostLedgerEntriesImpl(strict = true) to BudgetLedgerCoordinator.pendingReservations(costLedgerFile)
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            throw BudgetExceededException("无法核实费用账本或预算预留，已暂停远端调用（$stageLabel）")
        }
        val settledByReservation = entries.filter { it.reservationId.isNotBlank() }
            .groupingBy { it.reservationId }
            .fold(0.0) { total, entry -> total + entry.amountCny }
        val pending = reservations.map { reservation ->
            val settled = settledByReservation[reservation.id] ?: 0.0
            reservation.copy(amountCny = (reservation.amountCny - settled).coerceAtLeast(0.0))
        }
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
                if (entry.timestamp >= monthStartMs) amount else 0.0
            }
            val inFlightMonthly = pending.filter { it.createdAtMs >= monthStartMs }.sumOf { it.amountCny }
            val effectiveMonthlySpent = monthlySpent + inFlightMonthly
            if (effectiveMonthlySpent + nextCost > governance.monthlyBudgetCapCny) {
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
            val context = if (needsShotContext) buildLedgerShotContext() else emptyMap()
            val projectSpent = entries.sumOf { entry ->
                val amount = if (entry.amountCny.isFinite() && entry.amountCny > 0.0) entry.amountCny else 0.0
                val belongs = entry.projectId.trim() == cleanProjectId ||
                    context[entry.shotId]?.projectId == cleanProjectId
                if (belongs) amount else 0.0
            }
            val inFlightProject = pending.filter { it.projectId == cleanProjectId }.sumOf { it.amountCny }
            val effectiveProjectSpent = projectSpent + inFlightProject
            if (effectiveProjectSpent + nextCost > governance.projectBudgetCapCny) {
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
    val csv = ActualCostLedgerAnalyzer.toCsv(entries, context)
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
        withContext(Dispatchers.IO) {
            val path = BudgetLedgerCoordinator.ledgerKey(costLedgerFile)
            val entries = try {
                if (costLedgerFile.exists() && costLedgerFile.isFile) {
                    ActualCostLedgerAnalyzer.parseLines(costLedgerFile.readLines(Charsets.UTF_8))
                } else {
                    emptyList()
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Exception) {
                emptyList()
            }
            val removed = entries.size
            runCatching { if (costLedgerFile.exists()) costLedgerFile.delete() }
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

    val allTakes = dir.listFiles()
        ?.filter { it.isFile && !isOrphanedTempFile(it) }
        ?.sortedByDescending { parseTakeTimestamp(it) }
        .orEmpty()
    if (allTakes.size > DramaRepository.MAX_SHOT_TAKE_HISTORY) {
        allTakes.drop(DramaRepository.MAX_SHOT_TAKE_HISTORY).forEach { stale ->
            runCatching { stale.delete() }
        }
    }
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
    setAsNextShotFirstFrame: Boolean): Result<File> = runSuspendCatching {
    require(shotId.isNotBlank()) { "分镜 ID 不能为空" }
    val shot = dao.getShot(shotId)?.toDomain() ?: error("未找到分镜")
    val videoPath = shot.localVideoPath.trim()
    require(videoPath.isNotBlank()) { "当前分镜尚未生成本地视频，无法精准抽帧" }
    val videoFile = File(videoPath)
    val videoValid = withContext(Dispatchers.IO) {
        videoFile.exists() && videoFile.isFile && videoFile.length() > 0L
    }
    require(videoValid) { "分镜视频文件不存在或为空：${videoFile.absolutePath}" }

    val safeTimestampMs = timestampMs.coerceAtLeast(0L)
    val frameFile = withContext(Dispatchers.IO) {
        if (!keyframesDir.exists()) keyframesDir.mkdirs()
        val outFile = File(
            keyframesDir,
            "frame_${sanitizeToken(shot.id, "shot")}_${safeTimestampMs}_${System.currentTimeMillis()}.png"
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
    val latestShot = dao.getShot(shotId)?.toDomain()
    if (latestShot == null) {
        withContext(Dispatchers.IO + NonCancellable) { runCatching { frameFile.delete() } }
        error("分镜 $shotId 已被删除，已放弃写入尾帧引用")
    }
    dao.upsertShot(
        latestShot.copy(
            lastFrameUrl = resolvedFrameRef,
            updatedAt = now
        ).toEntity()
    )

    if (setAsNextShotFirstFrame) {
        val episodeShots = dao.getEpisodeShots(latestShot.episodeId)
            .map { it.toDomain() }
            .sortedBy { it.shotIndex }
        val nextShot = episodeShots.firstOrNull { it.shotIndex > latestShot.shotIndex }
        if (nextShot != null) {
            dao.upsertShot(
                nextShot.copy(
                    firstFrameUrl = resolvedFrameRef,
                    keyframeLocalPath = frameFile.absolutePath,
                    updatedAt = now
                ).toEntity()
            )
        }
    }
    frameFile
}
