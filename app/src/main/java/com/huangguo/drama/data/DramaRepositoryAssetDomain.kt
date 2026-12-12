package com.huangguo.drama.data

import com.huangguo.drama.data.local.toDomain
import com.huangguo.drama.data.local.toEntity
import kotlinx.serialization.encodeToString
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.ActualCostLedgerEntry
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.SceneAsset
import com.huangguo.drama.domain.model.StoryboardShot
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import kotlin.math.PI
import kotlin.math.min
import kotlin.math.sin

// Character portrait/turnaround/variant/voice binding, scene generation, continuity, and style controls.

internal suspend fun DramaRepository.bindCharacterVoiceReferenceImpl(
    projectId: String,
    characterId: String,
    localAudioFile: File
): Result<CharacterAsset> = runSuspendCatching {
    val sourceValid = withContext(Dispatchers.IO) {
        localAudioFile.exists() && localAudioFile.isFile && localAudioFile.length() > 0L
    }
    require(sourceValid) { "参考干声音频文件不存在或为空" }

    val character = dao.getCharacters(projectId)
        .firstOrNull { it.id == characterId }
        ?.toDomain()
        ?: error("未找到角色")

    val ext = localAudioFile.extension.lowercase().ifBlank { "wav" }
    val destFile = withContext(Dispatchers.IO) {
        if (!audioDir.exists()) audioDir.mkdirs()
        val target = File(audioDir, "voice_ref_${characterId}.$ext")
        if (localAudioFile.canonicalFile != target.canonicalFile) {
            localAudioFile.copyTo(target, overwrite = true)
        }
        target
    }

    val mime = when (ext) {
        "wav" -> "audio/wav"
        "mp3" -> "audio/mpeg"
        "m4a", "mp4", "aac" -> "audio/mp4"
        "ogg", "opus" -> "audio/ogg"
        "flac" -> "audio/flac"
        else -> "audio/wav"
    }

    var voiceReferenceUrl = ""
    val hostCfg = configStore.getImageHostConfig()
    val uploader = imageHostUploader
    if (isImageHostReady(hostCfg) && uploader != null) {
        voiceReferenceUrl = runSuspendCatching {
            uploader.uploadFile(hostCfg, destFile, mime)
        }.getOrDefault("")
    }

    val latestCharacter = dao.getCharacters(projectId)
        .firstOrNull { it.id == characterId }
        ?.toDomain()
        ?: character
    val updated = latestCharacter.copy(
        voiceReferencePath = destFile.absolutePath,
        voiceReferenceUrl = voiceReferenceUrl
    )
    dao.upsertCharacter(updated.toEntity())
    updated
}

internal suspend fun DramaRepository.bindCharacterReferenceImageImpl(
    projectId: String,
    characterId: String,
    localImageFile: File
): Result<CharacterAsset> = runSuspendCatching {
    require(projectId.isNotBlank()) { "项目 ID 不能为空" }
    require(characterId.isNotBlank()) { "角色 ID 不能为空" }
    val sourceValid = withContext(Dispatchers.IO) {
        localImageFile.exists() && localImageFile.isFile && localImageFile.length() > 0L
    }
    require(sourceValid) { "参考图片文件不存在或为空" }

    val character = dao.getCharacters(projectId)
        .firstOrNull { it.id == characterId }
        ?.toDomain()
        ?: error("未找到角色")

    val ext = localImageFile.extension.lowercase()
        .takeIf { it in setOf("png", "jpg", "jpeg", "webp") }
        ?: "png"
    val destFile = withContext(Dispatchers.IO) {
        if (!keyframesDir.exists()) keyframesDir.mkdirs()
        val target = File(keyframesDir, "char_ref_${projectId}_${characterId}_${System.currentTimeMillis()}.$ext")
        atomicCopyFile(localImageFile, target)
    }

    val latestCharacter = dao.getCharacters(projectId)
        .firstOrNull { it.id == characterId }
        ?.toDomain()
        ?: character
    val updated = latestCharacter.copy(
        referenceImageUrl = destFile.absolutePath
    )
    dao.upsertCharacter(updated.toEntity())
    updated
}

internal suspend fun DramaRepository.bindSceneReferenceImageImpl(
    projectId: String,
    sceneId: String,
    localImageFile: File
): Result<SceneAsset> = runSuspendCatching {
    require(projectId.isNotBlank()) { "项目 ID 不能为空" }
    require(sceneId.isNotBlank()) { "场景 ID 不能为空" }
    val sourceValid = withContext(Dispatchers.IO) {
        localImageFile.exists() && localImageFile.isFile && localImageFile.length() > 0L
    }
    require(sourceValid) { "参考图片文件不存在或为空" }

    val scene = dao.getScenes(projectId)
        .firstOrNull { it.id == sceneId }
        ?.toDomain()
        ?: error("未找到场景")

    val ext = localImageFile.extension.lowercase()
        .takeIf { it in setOf("png", "jpg", "jpeg", "webp") }
        ?: "png"
    val destFile = withContext(Dispatchers.IO) {
        if (!keyframesDir.exists()) keyframesDir.mkdirs()
        val target = File(keyframesDir, "scene_ref_${projectId}_${sceneId}_${System.currentTimeMillis()}.$ext")
        atomicCopyFile(localImageFile, target)
    }

    val latestScene = dao.getScenes(projectId)
        .firstOrNull { it.id == sceneId }
        ?.toDomain()
        ?: scene
    val updated = latestScene.copy(
        localImagePath = destFile.absolutePath,
        referenceImageUrl = ""
    )
    dao.upsertScene(updated.toEntity())
    updated
}

internal suspend fun DramaRepository.mergeCharactersImpl(
    projectId: String,
    sourceCharacterId: String,
    targetCharacterId: String
): Result<CharacterAsset> = runSuspendCatching {
    require(projectId.isNotBlank()) { "项目 ID 不能为空" }
    require(sourceCharacterId.isNotBlank()) { "源角色 ID 不能为空" }
    require(targetCharacterId.isNotBlank()) { "目标角色 ID 不能为空" }
    require(sourceCharacterId != targetCharacterId) { "源角色与目标角色不能相同" }

    val characters = dao.getCharacters(projectId).map { it.toDomain() }
    val source = characters.firstOrNull { it.id == sourceCharacterId }
        ?: error("源角色不存在或不属于当前项目")
    val target = characters.firstOrNull { it.id == targetCharacterId }
        ?: error("目标角色不存在或不属于当前项目")

    val projectShots = dao.getProjectShots(projectId).map { it.toDomain() }
    val now = System.currentTimeMillis()
    val updatedShots = projectShots.mapNotNull { shot ->
        if (sourceCharacterId !in shot.characterIds) {
            null
        } else {
            val remappedIds = shot.characterIds
                .map { id -> if (id == sourceCharacterId) targetCharacterId else id }
                .distinct()
            shot.copy(characterIds = remappedIds, updatedAt = now)
        }
    }
    if (updatedShots.isNotEmpty()) {
        dao.upsertShots(updatedShots.map { it.toEntity() })
    }

    val mergedTarget = target.copy(
        appearancePrompt = mergeNonBlankText(target.appearancePrompt, source.appearancePrompt),
        wardrobePrompt = mergeNonBlankText(target.wardrobePrompt, source.wardrobePrompt),
        outfitState = mergeNonBlankText(target.outfitState, source.outfitState),
        referenceImageUrl = target.referenceImageUrl.ifBlank { source.referenceImageUrl },
        voiceReferencePath = target.voiceReferencePath.ifBlank { source.voiceReferencePath },
        voiceReferenceUrl = target.voiceReferenceUrl.ifBlank { source.voiceReferenceUrl }
    )
    dao.upsertCharacter(mergedTarget.toEntity())
    dao.deleteCharacter(source.id)
    mergedTarget
}

internal suspend fun DramaRepository.autoAssignCharacterVoicesImpl(
    projectId: String,
    overwriteExisting: Boolean = false
): Result<Int> = runSuspendCatching {
    require(projectId.isNotBlank()) { "项目 ID 不能为空" }
    val project = dao.getProject(projectId)?.toDomain() ?: error("项目不存在")
    val characters = dao.getCharacters(projectId).map { it.toDomain() }
    if (characters.isEmpty()) return@runSuspendCatching 0

    val narratorVoice = project.narratorVoiceId.trim().ifBlank { "zh_male_calm" }
    val allVoices = listOf(
        "zh_male_boss",
        "zh_male_magnetic",
        "zh_male_calm",
        "zh_female_cold",
        "zh_female_sweet",
        "zh_female_warm",
        "zh_female_dramatic"
    ).filter { it != narratorVoice }
    val femaleVoices = listOf(
        "zh_female_cold",
        "zh_female_sweet",
        "zh_female_warm",
        "zh_female_dramatic"
    ).filter { it != narratorVoice }.ifEmpty { allVoices }
    val maleVoices = listOf(
        "zh_male_boss",
        "zh_male_magnetic",
        "zh_male_calm"
    ).filter { it != narratorVoice }.ifEmpty { allVoices }

    val usedVoices = mutableSetOf<String>()
    if (!overwriteExisting) {
        characters.forEach { character ->
            val existingVoice = character.voiceId.trim()
            if (existingVoice.isNotEmpty() && existingVoice != narratorVoice) {
                usedVoices.add(existingVoice)
            }
        }
    }
    var femaleCursor = 0
    var maleCursor = 0
    var fallbackCursor = 0

    val updatedCharacters = mutableListOf<CharacterAsset>()
    for (character in characters) {
        val existingVoice = character.voiceId.trim()
        if (!overwriteExisting && existingVoice.isNotEmpty() && existingVoice != narratorVoice) {
            continue
        }
        val identityProfile = "${character.name} ${character.roleTag} ${character.appearancePrompt}"
        val profile = "$identityProfile ${character.voiceStyle}"
        val femaleKeywords = listOf("女", "少女", "御姐", "千金", "夫人", "小姐", "姑娘", "公主", "皇后", "姐", "妹", "母", "婆", "甜", "清亮", "温柔", "温润")
        val maleKeywords = listOf("男", "少年", "少爷", "公子", "老", "爷", "叔", "伯", "总", "王", "帝", "师", "兄", "弟", "父", "哥", "沉稳", "磁性", "威严", "低沉")
        val isFemale = femaleKeywords.any { identityProfile.contains(it) } ||
            (femaleKeywords.any { character.voiceStyle.contains(it) } && maleKeywords.none { identityProfile.contains(it) })
        val isMale = !isFemale && (
            maleKeywords.any { identityProfile.contains(it) } ||
                maleKeywords.any { character.voiceStyle.contains(it) }
            )

        val preferredPool = when {
            isFemale && !isMale -> when {
                listOf("甜", "少女", "清亮", "活泼", "妹").any { profile.contains(it) } ->
                    reorderPreferred(femaleVoices, "zh_female_sweet")
                listOf("温", "母", "姐", "柔").any { profile.contains(it) } ->
                    reorderPreferred(femaleVoices, "zh_female_warm")
                listOf("反派", "悬疑", "毒", "诡").any { profile.contains(it) } ->
                    reorderPreferred(femaleVoices, "zh_female_dramatic")
                else -> reorderPreferred(femaleVoices, "zh_female_cold")
            }
            isMale -> when {
                listOf("霸", "总", "王", "帝", "反派", "威严").any { profile.contains(it) } ->
                    reorderPreferred(maleVoices, "zh_male_boss")
                listOf("老", "沉稳", "磁性", "低沉", "父", "师", "叔", "伯").any { profile.contains(it) } ->
                    reorderPreferred(maleVoices, "zh_male_magnetic")
                else -> maleVoices
            }
            else -> allVoices
        }

        val chosenVoice = preferredPool.firstOrNull { it !in usedVoices }
            ?: when {
                isFemale && !isMale -> preferredPool[femaleCursor++ % preferredPool.size]
                isMale -> preferredPool[maleCursor++ % preferredPool.size]
                else -> allVoices[fallbackCursor++ % allVoices.size]
            }

        usedVoices.add(chosenVoice)
        if (character.voiceId != chosenVoice) {
            updatedCharacters.add(character.copy(voiceId = chosenVoice))
        }
    }

    if (updatedCharacters.isNotEmpty()) {
        dao.upsertCharacters(updatedCharacters.map { it.toEntity() })
    }
    updatedCharacters.size
}

internal suspend fun DramaRepository.generateCharacterPortraitImpl(characterId: String): Result<CharacterAsset> = runSuspendCatching {
    require(characterId.isNotBlank()) { "角色 ID 不能为空" }
    withContext(Dispatchers.IO) {
        val svc = imageService ?: error("文生图服务未初始化")
        val character = dao.getCharacter(characterId)?.toDomain() ?: error("未找到角色")
        val project = dao.getProject(character.projectId)?.toDomain() ?: error("项目不存在")
        val imgCfg = resolveImageConfigForProject(project.id)
        val estImageCost = estimateImageCallCostCny(imgCfg)
        if (estImageCost > 0.0) {
            assertWithinBudget(
                projectId = project.id,
                estimatedNextCostCny = estImageCost,
                stageLabel = "角色定妆生图(${imgCfg.providerType.displayName})"
            )
        }
        val styleControls = getProjectStyleControls(project.id)
        val glossary = getProjectGlossary(project.id)
        val res = svc.generateCharacterPortrait(
            config = imgCfg,
            character = character,
            project = project,
            outputFileName = "char_${character.id}_${System.currentTimeMillis()}",
            seed = styleControls.globalSeed,
            customNegativePrompt = glossary.customNegativePrompt
        )
        if (res.usedRemote && estImageCost > 0.0) {
            actualCostLedger.append(
                ActualCostLedgerEntry(
                    id = UUID.randomUUID().toString(),
                    timestamp = System.currentTimeMillis(),
                    shotId = character.id,
                    providerId = imgCfg.providerType.id,
                    providerName = imgCfg.providerType.displayName,
                    modelName = imgCfg.modelName,
                    action = "IMAGE_PORTRAIT",
                    durationSeconds = 0,
                    amountCny = estImageCost,
                    outcome = "SUCCEEDED",
                    costBasis = "provider_rate_estimate",
                    stage = "IMAGE",
                    projectId = project.id,
                    episodeId = "",
                    quantity = 1.0,
                    unit = "image"
                )
            )
        }
        var publicUrl = res.remoteUrl
        if (publicUrl.isBlank()) {
            val hostCfg = configStore.getImageHostConfig()
            val uploader = imageHostUploader
            if (isImageHostReady(hostCfg) && uploader != null) {
                publicUrl = runSuspendCatching { uploader.uploadImage(hostCfg, res.localFile) }.getOrDefault("")
            }
        }
        val resolvedRefUrl = publicUrl.ifBlank { res.localFile.absolutePath }
        val latestCharacter = dao.getCharacters(project.id)
            .firstOrNull { it.id == characterId }
            ?.toDomain()
            ?: character
        val updated = latestCharacter.copy(referenceImageUrl = resolvedRefUrl)
        dao.upsertCharacter(updated.toEntity())
        updated
    }
}

internal suspend fun DramaRepository.generateSceneConceptArtImpl(sceneId: String): Result<SceneAsset> = runSuspendCatching {
    withContext(Dispatchers.IO) {
        val svc = imageService ?: error("文生图服务未初始化")
        val scene = dao.getScene(sceneId)?.toDomain() ?: error("未找到场景")
        val project = dao.getProject(scene.projectId)?.toDomain() ?: error("项目不存在")
        val imgCfg = resolveImageConfigForProject(project.id)
        val estImageCost = estimateImageCallCostCny(imgCfg)
        if (estImageCost > 0.0) {
            assertWithinBudget(
                projectId = project.id,
                estimatedNextCostCny = estImageCost,
                stageLabel = "场景概念生图(${imgCfg.providerType.displayName})"
            )
        }
        val styleControls = getProjectStyleControls(project.id)
        val glossary = getProjectGlossary(project.id)
        val res = svc.generateSceneConceptArt(
            config = imgCfg,
            scene = scene,
            project = project,
            outputFileName = "scene_${scene.id}_${System.currentTimeMillis()}",
            seed = styleControls.globalSeed,
            customNegativePrompt = glossary.customNegativePrompt
        )
        if (res.usedRemote && estImageCost > 0.0) {
            actualCostLedger.append(
                ActualCostLedgerEntry(
                    id = UUID.randomUUID().toString(),
                    timestamp = System.currentTimeMillis(),
                    shotId = scene.id,
                    providerId = imgCfg.providerType.id,
                    providerName = imgCfg.providerType.displayName,
                    modelName = imgCfg.modelName,
                    action = "IMAGE_SCENE",
                    durationSeconds = 0,
                    amountCny = estImageCost,
                    outcome = "SUCCEEDED",
                    costBasis = "provider_rate_estimate",
                    stage = "IMAGE",
                    projectId = project.id,
                    episodeId = "",
                    quantity = 1.0,
                    unit = "image"
                )
            )
        }
        var publicUrl = res.remoteUrl
        if (publicUrl.isBlank()) {
            val hostCfg = configStore.getImageHostConfig()
            val uploader = imageHostUploader
            if (isImageHostReady(hostCfg) && uploader != null) {
                publicUrl = runSuspendCatching { uploader.uploadImage(hostCfg, res.localFile) }.getOrDefault("")
            }
        }
        val latestScene = dao.getScene(sceneId)?.toDomain() ?: scene
        val updated = latestScene.copy(
            localImagePath = res.localFile.absolutePath,
            referenceImageUrl = publicUrl.ifBlank { latestScene.referenceImageUrl }
        )
        dao.upsertScene(updated.toEntity())
        updated
    }
}

internal suspend fun DramaRepository.generateAllProjectCharacterPortraitsAndScenesImpl(
    projectId: String,
    onProgress: (String) -> Unit = {}
): Result<Pair<Int, Int>> = runSuspendCatching {
    dao.getProject(projectId)?.toDomain() ?: error("项目不存在")
    val missingCharacters = dao.getCharacters(projectId)
        .map { it.toDomain() }
        .filter { it.referenceImageUrl.isBlank() }
    val missingScenes = dao.getScenes(projectId)
        .map { it.toDomain() }
        .filter { it.referenceImageUrl.isBlank() && it.localImagePath.isBlank() }

    val total = missingCharacters.size + missingScenes.size
    if (total == 0) {
        onProgress("所有角色定妆与场景概念图已就绪")
        return@runSuspendCatching 0 to 0
    }

    var completedSteps = 0
    var charSuccessCount = 0
    var sceneSuccessCount = 0

    for (character in missingCharacters) {
        currentCoroutineContext().ensureActive()
        completedSteps++
        val label = character.name.trim().ifBlank { character.id }
        onProgress("正在生成角色定妆（$completedSteps/$total）：$label")
        val res = generateCharacterPortrait(character.id)
        if (res.isSuccess) {
            charSuccessCount++
        }
    }

    for (scene in missingScenes) {
        currentCoroutineContext().ensureActive()
        completedSteps++
        val label = scene.name.trim().ifBlank { scene.id }
        onProgress("正在生成场景概念（$completedSteps/$total）：$label")
        val res = generateSceneConceptArt(scene.id)
        if (res.isSuccess) {
            sceneSuccessCount++
        }
    }

    charSuccessCount to sceneSuccessCount
}

internal suspend fun DramaRepository.batchGenerateProjectVisualAssetsImpl(
    projectId: String,
    onProgress: (Int, Int, String) -> Unit = { _, _, _ -> }
): Result<Pair<Int, Int>> = runSuspendCatching {
    require(projectId.isNotBlank()) { "项目 ID 不能为空" }
    dao.getProject(projectId)?.toDomain() ?: error("项目不存在")
    val allCharacters = dao.getCharacters(projectId).map { it.toDomain() }
    val allScenes = dao.getScenes(projectId).map { it.toDomain() }

    val (missingCharacters, missingScenes) = withContext(Dispatchers.IO) {
        val chars = allCharacters.filter { resolveExistingLocalFile(it.referenceImageUrl) == null }
        val scenes = allScenes.filter {
            resolveExistingLocalFile(it.localImagePath) == null &&
                resolveExistingLocalFile(it.referenceImageUrl) == null
        }
        chars to scenes
    }

    val total = missingCharacters.size + missingScenes.size
    if (total == 0) {
        onProgress(0, 0, "所有角色定妆与场景概念图已就绪")
        return@runSuspendCatching 0 to 0
    }

    var completedSteps = 0
    var charSuccessCount = 0
    var sceneSuccessCount = 0

    for (character in missingCharacters) {
        currentCoroutineContext().ensureActive()
        completedSteps++
        val label = character.name.trim().ifBlank { character.id }
        onProgress(completedSteps, total, "正在生成角色定妆（$completedSteps/$total）：$label")
        val res = generateCharacterPortrait(character.id)
        val err = res.exceptionOrNull()
        if (err is CancellationException) throw err
        if (res.isSuccess) {
            charSuccessCount++
        }
    }

    for (scene in missingScenes) {
        currentCoroutineContext().ensureActive()
        completedSteps++
        val label = scene.name.trim().ifBlank { scene.id }
        onProgress(completedSteps, total, "正在生成场景概念（$completedSteps/$total）：$label")
        val res = generateSceneConceptArt(scene.id)
        val err = res.exceptionOrNull()
        if (err is CancellationException) throw err
        if (res.isSuccess) {
            sceneSuccessCount++
        }
    }

    charSuccessCount to sceneSuccessCount
}

internal suspend fun DramaRepository.auditionCharacterVoiceImpl(
    characterId: String,
    sampleLine: String): Result<File> = runSuspendCatching {
    require(characterId.isNotBlank()) { "角色 ID 不能为空" }
    val character = dao.getCharacter(characterId)?.toDomain() ?: error("未找到角色")
    val line = sampleLine.trim().ifBlank {
        "我是${character.name.ifBlank { "主角" }}，这一局，该由我来改写规则了。"
    }
    val ttsCfg = resolveTtsConfigForProject(character.projectId)
    val charSpeed = getCharacterVoiceSpeed(character.id)
    val effectiveTtsCfg = ttsCfg.copy(speed = charSpeed)
    val voiceId = character.voiceId.takeIf { it.isNotBlank() } ?: effectiveTtsCfg.defaultVoiceId
    val outputBaseName = "audition_${character.id}_${System.currentTimeMillis()}"

    val audioFile = if (cloudTtsService != null) {
        val estTtsCost = estimateTtsCallCostCny(effectiveTtsCfg, line)
        if (estTtsCost > 0.0) {
            assertWithinBudget(
                projectId = character.projectId,
                estimatedNextCostCny = estTtsCost,
                stageLabel = "角色试听配音(${effectiveTtsCfg.providerType.displayName})"
            )
        }
        val ttsResult = cloudTtsService.synthesizeDialogue(
            config = effectiveTtsCfg,
            text = line,
            voiceId = voiceId,
            outputBaseName = outputBaseName,
            referenceAudioPath = character.voiceReferencePath,
            referenceAudioUrl = character.voiceReferenceUrl
        )
        if (ttsResult.usedRemote && !ttsResult.cacheHit && estTtsCost > 0.0) {
            actualCostLedger.append(
                ActualCostLedgerEntry(
                    id = UUID.randomUUID().toString(),
                    timestamp = System.currentTimeMillis(),
                    shotId = character.id,
                    providerId = effectiveTtsCfg.providerType.id,
                    providerName = effectiveTtsCfg.providerType.displayName,
                    modelName = effectiveTtsCfg.modelName,
                    action = "TTS_AUDITION",
                    durationSeconds = ((ttsResult.durationMs + 999L) / 1000L).toInt().coerceAtLeast(0),
                    amountCny = estTtsCost,
                    outcome = "SUCCEEDED",
                    costBasis = "provider_rate_estimate",
                    stage = "TTS",
                    projectId = character.projectId,
                    episodeId = "",
                    quantity = line.trim().length.toDouble(),
                    unit = "chars"
                )
            )
        }
        ttsResult.audioFile
    } else {
        synthesizeLocalAuditionWav(line, outputBaseName)
    }

    val valid = withContext(Dispatchers.IO) {
        audioFile.exists() && audioFile.isFile && audioFile.length() > 0L
    }
    require(valid) { "角色声纹试听音频生成失败：文件不存在或为空" }
    audioFile
}

internal suspend fun DramaRepository.synthesizeLocalAuditionWav(
    cleanedText: String,
    outputBaseName: String
): File = withContext(Dispatchers.IO) {
    if (!audioDir.exists()) {
        audioDir.mkdirs()
    }
    val safeBaseName = outputBaseName.trim()
        .replace(Regex("[/\\:*?\"<>|]"), "_")
        .ifBlank { "audition_${System.currentTimeMillis()}" }
    val outFile = File(audioDir, "$safeBaseName.wav")
    val durationMs = (cleanedText.length * 260L).coerceIn(1800L, 9000L)
    val sampleRate = 16_000
    val channels = 1
    val bitsPerSample = 16
    val bytesPerSample = bitsPerSample / 8
    val numSamples = ((sampleRate * durationMs) / 1000L).toInt().coerceAtLeast(1)
    val dataSize = numSamples * channels * bytesPerSample
    val byteRate = sampleRate * channels * bytesPerSample
    val blockAlign = channels * bytesPerSample

    val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
        put("RIFF".toByteArray(Charsets.US_ASCII))
        putInt(36 + dataSize)
        put("WAVE".toByteArray(Charsets.US_ASCII))
        put("fmt ".toByteArray(Charsets.US_ASCII))
        putInt(16)
        putShort(1.toShort())
        putShort(channels.toShort())
        putInt(sampleRate)
        putInt(byteRate)
        putShort(blockAlign.toShort())
        putShort(bitsPerSample.toShort())
        put("data".toByteArray(Charsets.US_ASCII))
        putInt(dataSize)
    }.array()

    val pcmBytes = ByteArray(dataSize)
    val pcmBuffer = ByteBuffer.wrap(pcmBytes).order(ByteOrder.LITTLE_ENDIAN)
    val fadeSamples = min(numSamples / 10, 800).coerceAtLeast(1)
    val baseAmplitude = 180.0
    val freqHz = 220.0

    for (i in 0 until numSamples) {
        val env = when {
            i < fadeSamples -> i.toDouble() / fadeSamples
            i > numSamples - fadeSamples -> (numSamples - i).toDouble() / fadeSamples
            else -> 1.0
        }
        val sample = (sin(2.0 * PI * freqHz * i / sampleRate) * baseAmplitude * env)
            .toInt()
            .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
            .toShort()
        pcmBuffer.putShort(sample)
    }

    FileOutputStream(outFile).use { fos ->
        fos.write(header)
        fos.write(pcmBytes)
    }
    outFile
}

internal suspend fun DramaRepository.deriveSceneVariantImpl(
    projectId: String,
    sceneId: String,
    variantLabel: String
): Result<SceneAsset> = runSuspendCatching {
    require(projectId.isNotBlank()) { "项目 ID 不能为空" }
    require(sceneId.isNotBlank()) { "源场景 ID 不能为空" }
    val cleanLabel = variantLabel.trim()
    require(cleanLabel.isNotEmpty()) { "场景变体标签不能为空" }
    val source = dao.getScenes(projectId)
        .firstOrNull { it.id == sceneId }
        ?.toDomain()
        ?: error("未找到源场景")

    val newLighting = when {
        cleanLabel.contains("雨夜") -> "暴雨潮湿地面倒影、冷青霓虹与室内暖灯强对比雨夜布光"
        cleanLabel.contains("夜") -> "深蓝冷调夜空月光与局部暖色点光源交织的高对比夜景布光"
        cleanLabel.contains("黄昏") || cleanLabel.contains("夕阳") -> "落日琥珀暖橘侧逆光与拉长戏剧投影的黄昏光影"
        cleanLabel.contains("清晨") || cleanLabel.contains("黎明") -> "柔和淡金晨光、薄雾丁达尔通透自然晨光"
        cleanLabel.contains("雪") -> "清冷高调雪地漫反射与冷蓝氛围电影光影"
        else -> "${cleanLabel}戏剧氛围电影级布光"
    }
    val baseEnv = source.environmentPrompt.trim().ifBlank { source.name }
    val variantEnv = "$baseEnv，严格保留原建筑结构与空间布局锚点，切换为「$cleanLabel」时间与天气氛围"
    val variant = SceneAsset(
        id = "scene_${UUID.randomUUID().toString().take(8)}",
        projectId = projectId,
        name = "${source.name}（$cleanLabel）",
        environmentPrompt = variantEnv,
        lightingStyle = newLighting,
        referenceImageUrl = "",
        localImagePath = ""
    )
    dao.upsertScene(variant.toEntity())
    variant
}

internal suspend fun DramaRepository.buildCharacterAppearanceIndexImpl(projectId: String): Map<String, Pair<List<Int>, Int>> {
    if (projectId.isBlank()) return emptyMap()
    val episodeNumberById = dao.getProjectEpisodes(projectId)
        .associate { it.id to it.episodeNumber }
    val shots = dao.getProjectShots(projectId).map { it.toDomain() }

    val chaptersByChar = linkedMapOf<String, MutableSet<Int>>()
    val shotCountByChar = linkedMapOf<String, Int>()
    for (shot in shots) {
        val epNum = episodeNumberById[shot.episodeId]
        shot.characterIds.map { it.trim() }.filter { it.isNotEmpty() }.distinct().forEach { charId ->
            shotCountByChar[charId] = (shotCountByChar[charId] ?: 0) + 1
            val set = chaptersByChar.getOrPut(charId) { mutableSetOf() }
            if (epNum != null) set.add(epNum)
        }
    }
    return shotCountByChar.mapValues { (charId, count) ->
        chaptersByChar[charId].orEmpty().sorted() to count
    }
}

internal suspend fun DramaRepository.findUnusedProjectAssetsImpl(projectId: String): UnusedProjectAssets {
    if (projectId.isBlank()) return UnusedProjectAssets(emptyList(), emptyList())
    val characters = dao.getCharacters(projectId)
    val scenes = dao.getScenes(projectId)
    val shots = dao.getProjectShots(projectId).map { it.toDomain() }
    val usedCharIds = shots.flatMap { it.characterIds }.map { it.trim() }.filter { it.isNotEmpty() }.toSet()
    val usedSceneIds = shots.map { it.sceneId.trim() }.filter { it.isNotEmpty() }.toSet()

    val unusedCharIds = characters.map { it.id }.filter { it !in usedCharIds }
    val unusedSceneIds = scenes.map { it.id }.filter { it !in usedSceneIds }
    return UnusedProjectAssets(
        unusedCharacterIds = unusedCharIds,
        unusedSceneIds = unusedSceneIds
    )
}

internal suspend fun DramaRepository.cleanupUnusedProjectAssetsImpl(projectId: String): Result<Int> = runSuspendCatching {
    require(projectId.isNotBlank()) { "项目 ID 不能为空" }
    dao.getProject(projectId)?.toDomain() ?: error("项目不存在")
    val unused = findUnusedProjectAssets(projectId)
    unused.unusedCharacterIds.forEach { cid -> deleteCharacter(cid) }
    unused.unusedSceneIds.forEach { sid -> deleteScene(sid) }
    unused.unusedCharacterIds.size + unused.unusedSceneIds.size
}

internal suspend fun DramaRepository.resolveContinuityDirectivesForShotImpl(
    projectId: String,
    shot: StoryboardShot,
    characters: List<CharacterAsset>,
    scene: SceneAsset?): String {
    val baseDirs = continuityCandidateDirs()
    val episodeNumber = dao.getEpisode(shot.episodeId)?.episodeNumber ?: 1
    val resolvedScene = scene ?: shot.sceneId.trim().takeIf { it.isNotEmpty() }?.let {
        dao.getScene(it)?.toDomain()
    }
    val involvedSubjects = buildSet {
        val shotCharIds = shot.characterIds.toSet()
        characters.filter { it.id in shotCharIds }.forEach { ch ->
            ch.name.trim().takeIf { it.isNotEmpty() }?.let { add(it) }
        }
        shot.dialogue.substringBefore("：", "").substringBefore(":", "").trim().takeIf { it.length in 1..12 && !it.contains(" ") }?.let { add(it) }
        resolvedScene?.name?.trim()?.takeIf { it.isNotEmpty() }?.let { rawSceneName ->
            add(rawSceneName)
            val strippedSceneName = rawSceneName
                .replace(Regex("[（(][^）)]*[）)]"), "")
                .trim()
            if (strippedSceneName.isNotEmpty()) {
                add(strippedSceneName)
            }
        }
    }

    val mergedEntries = LinkedHashMap<String, ContinuityEntry>()
    for (dir in baseDirs) {
        val store = ContinuityStateStore.shared(dir)
        val resolved = runCatching {
            store.resolveActiveForEpisode(
                projectId = projectId,
                episodeIndex = episodeNumber,
                involvedSubjects = involvedSubjects
            )
        }.getOrDefault(emptyList())
        for (entry in resolved) {
            mergedEntries.putIfAbsent(entry.id, entry)
        }
    }
    if (mergedEntries.isEmpty()) return ""
    return ContinuityStateStore.shared(baseDirs.first()).formatPromptDirectives(mergedEntries.values.toList())
}

internal fun DramaRepository.continuityCandidateDirs(): List<File> = buildList {
    appContext?.filesDir?.let { filesDir ->
        add(File(filesDir, ContinuityStateStore.DEFAULT_SUBDIR))
    }
    add(File(sidecarRootDir, ContinuityStateStore.DEFAULT_SUBDIR))
}.distinctBy { it.absolutePath }

internal suspend fun DramaRepository.generateCharacterTurnaroundSheetImpl(
    projectId: String,
    characterId: String
): Result<File> = runSuspendCatching {
    require(projectId.isNotBlank()) { "项目 ID 不能为空" }
    require(characterId.isNotBlank()) { "角色 ID 不能为空" }
    val svc = imageService ?: error("文生图服务未初始化")
    val project = dao.getProject(projectId)?.toDomain() ?: error("项目不存在")
    val character = dao.getCharacters(projectId)
        .firstOrNull { it.id == characterId }
        ?.toDomain()
        ?: dao.getCharacter(characterId)?.toDomain()
        ?: error("未找到角色")
    val imgCfg = resolveImageConfigForProject(projectId)
    val estImageCost = estimateImageCallCostCny(imgCfg)
    if (estImageCost > 0.0) {
        assertWithinBudget(
            projectId = projectId,
            estimatedNextCostCny = estImageCost,
            stageLabel = "角色三视图生图(${imgCfg.providerType.displayName})"
        )
    }
    val glossary = getProjectGlossary(projectId)
    val styleControls = getProjectStyleControls(projectId)
    val effectiveStyle = buildEffectiveVisualStyle(project.visualStyle, styleControls)
    val targetFile = withContext(Dispatchers.IO) {
        if (!characterTurnaroundsDir.exists()) characterTurnaroundsDir.mkdirs()
        turnaroundFileFor(character.id)
    }
    val turnaroundFile = svc.generateCharacterTurnaroundSheet(
        config = imgCfg,
        character = character,
        projectStyle = effectiveStyle,
        outputFile = targetFile,
        storyBibleNotes = project.storyBibleNotes,
        customNegativePrompt = glossary.customNegativePrompt,
        seed = styleControls.globalSeed
    ).getOrThrow()
    if (estImageCost > 0.0) {
        actualCostLedger.append(
            ActualCostLedgerEntry(
                id = UUID.randomUUID().toString(),
                timestamp = System.currentTimeMillis(),
                shotId = character.id,
                providerId = imgCfg.providerType.id,
                providerName = imgCfg.providerType.displayName,
                modelName = imgCfg.modelName,
                action = "IMAGE_TURNAROUND",
                durationSeconds = 0,
                amountCny = estImageCost,
                outcome = "SUCCEEDED",
                costBasis = "provider_rate_estimate",
                stage = "IMAGE",
                projectId = projectId,
                episodeId = "",
                quantity = 1.0,
                unit = "image"
            )
        )
    }
    val latestCharacter = dao.getCharacters(projectId)
        .firstOrNull { it.id == characterId }
        ?.toDomain()
        ?: dao.getCharacter(characterId)?.toDomain()
        ?: character
    if (latestCharacter.referenceImageUrl.isBlank()) {
        dao.upsertCharacter(latestCharacter.copy(referenceImageUrl = turnaroundFile.absolutePath).toEntity())
    }
    turnaroundFile
}

internal fun DramaRepository.resolveCharacterTurnaroundPath(characterId: String): String? =
    getCharacterTurnaroundFileImpl(characterId)?.absolutePath

internal fun DramaRepository.getCharacterTurnaroundFileImpl(characterId: String): File? {
    if (characterId.isBlank()) return null
    val file = turnaroundFileFor(characterId)
    return file.takeIf { it.exists() && it.isFile && it.length() > 0L }
}

internal suspend fun DramaRepository.getTurnaroundCharacterIdsImpl(projectId: String): Set<String> {
    if (projectId.isBlank()) return emptySet()
    val characters = dao.getCharacters(projectId)
    return withContext(Dispatchers.IO) {
        characters.mapNotNull { char ->
            val file = turnaroundFileFor(char.id)
            char.id.takeIf { file.exists() && file.isFile && file.length() > 0L }
        }.toSet()
    }
}

internal fun DramaRepository.turnaroundFileFor(characterId: String): File {
    val safeCharId = characterId.trim()
        .replace(Regex("[^a-zA-Z0-9_-]"), "_")
        .ifBlank { "character" }
    return File(characterTurnaroundsDir, "$safeCharId.png")
}

internal suspend fun DramaRepository.deleteCharacterTurnaroundFileQuietly(characterId: String) {
    if (characterId.isBlank()) return
    withContext(Dispatchers.IO) {
        try {
            val file = turnaroundFileFor(characterId)
            if (file.exists() && file.isFile) {
                file.delete()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
        }
    }
}

internal suspend fun DramaRepository.getProjectStyleControlsImpl(projectId: String): ProjectStyleControls {
    val cleanId = projectId.trim()
    if (cleanId.isEmpty()) return ProjectStyleControls()
    return projectStyleControlsMutex.withLock {
        withContext(Dispatchers.IO) {
            readProjectStyleControlsMapLocked()[cleanId] ?: ProjectStyleControls()
        }
    }
}

internal suspend fun DramaRepository.updateProjectStyleControlsImpl(
    projectId: String,
    moodboardLocalPath: String,
    moodboardUrl: String,
    globalSeed: Long?): ProjectStyleControls {
    val cleanId = projectId.trim()
    val updated = ProjectStyleControls(
        moodboardLocalPath = moodboardLocalPath.trim(),
        moodboardUrl = moodboardUrl.trim(),
        globalSeed = globalSeed
    )
    if (cleanId.isEmpty()) return updated
    return projectStyleControlsMutex.withLock {
        withContext(Dispatchers.IO) {
            val map = readProjectStyleControlsMapLocked().toMutableMap()
            map[cleanId] = updated
            atomicWriteText(projectStyleControlsFile, repoJson.encodeToString(map))
            updated
        }
    }
}

internal suspend fun DramaRepository.deleteProjectStyleControls(projectId: String) {
    val cleanId = projectId.trim()
    if (cleanId.isEmpty()) return
    projectStyleControlsMutex.withLock {
        withContext(Dispatchers.IO) {
            val map = readProjectStyleControlsMapLocked().toMutableMap()
            if (map.remove(cleanId) != null) {
                try {
                    atomicWriteText(projectStyleControlsFile, repoJson.encodeToString(map))
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                }
            }
        }
    }
}

internal fun DramaRepository.readProjectStyleControlsMapLocked(): Map<String, ProjectStyleControls> {
    if (!projectStyleControlsFile.exists() || !projectStyleControlsFile.isFile) return emptyMap()
    return try {
        val raw = projectStyleControlsFile.readText(Charsets.UTF_8).trim()
        if (raw.isEmpty()) emptyMap()
        else repoJson.decodeFromString<Map<String, ProjectStyleControls>>(raw)
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        emptyMap()
    }
}

internal fun DramaRepository.buildEffectiveVisualStyle(
    baseVisualStyle: String,
    controls: ProjectStyleControls
): String {
    val extras = mutableListOf<String>()
    if (controls.moodboardUrl.isNotBlank() || controls.moodboardLocalPath.isNotBlank()) {
        extras.add("全书风格情绪板视觉锁定（统一色彩影调与材质基调）")
    }
    if (controls.globalSeed != null) {
        extras.add("[Style Anchor Seed: ${controls.globalSeed}]")
    }
    if (extras.isEmpty()) return baseVisualStyle
    val suffix = extras.joinToString("，")
    val trimmedBase = baseVisualStyle.trim()
    return if (trimmedBase.isEmpty()) suffix else "$trimmedBase；$suffix"
}

internal fun DramaRepository.applyStyleControlsToProject(
    project: DramaProject,
    controls: ProjectStyleControls
): DramaProject {
    val effectiveStyle = buildEffectiveVisualStyle(project.visualStyle, controls)
    return if (effectiveStyle == project.visualStyle) project else project.copy(visualStyle = effectiveStyle)
}

internal suspend fun DramaRepository.getCharacterVoiceSpeedMapImpl(): Map<String, Float> =
    characterVoiceSpeedsMutex.withLock {
        withContext(Dispatchers.IO) {
            readCharacterVoiceSpeedsMapLocked()
        }
    }

internal suspend fun DramaRepository.getCharacterVoiceSpeedImpl(characterId: String): Float {
    val cleanId = characterId.trim()
    if (cleanId.isEmpty()) return 1.0f
    return characterVoiceSpeedsMutex.withLock {
        withContext(Dispatchers.IO) {
            (readCharacterVoiceSpeedsMapLocked()[cleanId] ?: 1.0f).coerceIn(0.75f, 1.35f)
        }
    }
}

internal suspend fun DramaRepository.updateCharacterVoiceSpeedImpl(characterId: String, speed: Float): Float {
    val clamped = speed.coerceIn(0.75f, 1.35f)
    val cleanId = characterId.trim()
    if (cleanId.isEmpty()) return clamped
    return characterVoiceSpeedsMutex.withLock {
        withContext(Dispatchers.IO) {
            val map = readCharacterVoiceSpeedsMapLocked().toMutableMap()
            map[cleanId] = clamped
            atomicWriteText(characterVoiceSpeedsFile, repoJson.encodeToString(map))
            clamped
        }
    }
}

internal suspend fun DramaRepository.deleteCharacterVoiceSpeed(characterId: String) {
    val cleanId = characterId.trim()
    if (cleanId.isEmpty()) return
    characterVoiceSpeedsMutex.withLock {
        withContext(Dispatchers.IO) {
            val map = readCharacterVoiceSpeedsMapLocked().toMutableMap()
            if (map.remove(cleanId) != null) {
                try {
                    atomicWriteText(characterVoiceSpeedsFile, repoJson.encodeToString(map))
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                }
            }
        }
    }
}

internal fun DramaRepository.readCharacterVoiceSpeedsMapLocked(): Map<String, Float> {
    if (!characterVoiceSpeedsFile.exists() || !characterVoiceSpeedsFile.isFile) return emptyMap()
    return try {
        val raw = characterVoiceSpeedsFile.readText(Charsets.UTF_8).trim()
        if (raw.isEmpty()) emptyMap()
        else repoJson.decodeFromString<Map<String, Float>>(raw)
            .mapValues { (_, v) -> v.coerceIn(0.75f, 1.35f) }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        emptyMap()
    }
}
