package com.huangguo.drama.data

import com.huangguo.drama.comic.ComicBibleStore
import com.huangguo.drama.comic.ComicExporter
import com.huangguo.drama.comic.ComicStylePack
import com.huangguo.drama.comic.sharedAssetStyle
import com.huangguo.drama.domain.model.ImageProviderType
import com.huangguo.drama.data.local.toDomain
import com.huangguo.drama.data.local.toEntity
import com.huangguo.drama.data.local.CharacterVariantStore
import kotlinx.serialization.encodeToString
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.CharacterNameMatcher
import com.huangguo.drama.domain.model.ActualCostLedgerEntry
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.ImageModelConfig
import com.huangguo.drama.domain.model.SceneAsset
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.data.remote.BudgetExceededException
import com.huangguo.drama.data.remote.ImageFailureThresholdExceeded
import com.huangguo.drama.data.remote.ImageGenerationFailureGate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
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
        atomicCopyFile(localAudioFile, File(audioDir, "voice_ref_${characterId}_${UUID.randomUUID()}.$ext"))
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

    try {
        saveProducedMedia(destFile, "角色 $characterId 已被删除，已放弃写入音色参考") {
            val latest = dao.getCharacter(characterId)?.takeIf { it.projectId == projectId }?.toDomain()
                ?: return@saveProducedMedia null
            if (latest != character) return@saveProducedMedia null
            saveCharacter(latest)
            latest
        }
    } finally {
        // CharacterAsset no longer persists local voice reference paths; avoid leaking orphaned audio files.
        withContext(NonCancellable + Dispatchers.IO) { runCatching { destFile.delete() } }
    }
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

    saveProducedMedia(destFile, "角色 $characterId 已被删除，已放弃绑定参考图") {
        val latest = dao.getCharacter(characterId)?.takeIf { it.projectId == projectId }?.toDomain()
            ?: return@saveProducedMedia null
        if (latest != character) return@saveProducedMedia null
        val updated = latest.copy(referenceImageUrl = destFile.absolutePath)
        dao.upsertCharacter(updated.toEntity())
        updated
    }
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

    saveProducedMedia(destFile, "场景 $sceneId 已被删除，已放弃绑定参考图") {
        val latest = dao.getScene(sceneId)?.takeIf { it.projectId == projectId }?.toDomain()
            ?: return@saveProducedMedia null
        if (latest != scene) return@saveProducedMedia null
        val updated = latest.copy(localImagePath = destFile.absolutePath, referenceImageUrl = "")
        dao.upsertScene(updated.toEntity())
        updated
    }
}

private val characterRewriteMutex = Mutex()

fun DramaRepository.characterVariantStores() =
    listOf(sidecarRootDir, primarySidecarStoreDir()).distinctBy { it.canonicalPath }.map { CharacterVariantStore(it) }

private suspend fun DramaRepository.finishCharacterRewrites(projectId: String?) = withContext(Dispatchers.IO) {
    characterVariantStores().forEach { store ->
        store.recoverRewrites(projectId) { owner, source -> dao.getCharacter(source)?.projectId == owner }
    }
}

suspend fun DramaRepository.recoverCharacterRewrites() = characterRewriteMutex.withLock {
    finishCharacterRewrites(null)
}

internal suspend fun <T> DramaRepository.withCharacterVariantMutation(projectId: String, change: suspend () -> T): T =
    trashLock(projectId).withLock {
        characterRewriteMutex.withLock {
            finishCharacterRewrites(projectId)
            check(dao.getProject(projectId) != null) { "项目已删除" }
            change()
        }
    }

suspend fun DramaRepository.saveCharacterVariant(variant: com.huangguo.drama.data.local.CharacterVisualVariant) =
    withContext(Dispatchers.IO) {
        withCharacterVariantMutation(variant.projectId) {
            runInRoomTransaction {
                check(dao.getCharacter(variant.characterId)?.projectId == variant.projectId) { "角色已删除或不属于当前项目" }
                require(variant.startEpisodeIndex > 0 &&
                    (variant.endEpisodeIndex?.let { it >= variant.startEpisodeIndex } ?: true)) { "话数范围无效" }
                require(variant.boundShotIds.all { dao.getShot(it)?.projectId == variant.projectId }) { "绑定的分镜已删除或不属于当前项目" }
                val store = CharacterVariantStore(sidecarRootDir)
                val existing = store.variantsForMutation(variant.projectId).find { it.id == variant.id }
                check(existing == null || existing.characterId == variant.characterId) { "变体不属于当前角色" }
                store.upsertVariant(variant)
            }
        }
    }

suspend fun DramaRepository.deleteCharacterVariant(projectId: String, characterId: String, variantId: String) =
    withContext(Dispatchers.IO) {
        withCharacterVariantMutation(projectId) {
            check(dao.getCharacter(characterId)?.projectId == projectId) { "角色已删除或不属于当前项目" }
            val store = CharacterVariantStore(sidecarRootDir)
            val existing = store.variantsForMutation(projectId).find { it.id == variantId }
            check(existing == null || existing.characterId == characterId) { "变体不属于当前角色" }
            store.deleteVariant(projectId, variantId)
        }
    }

internal suspend fun DramaRepository.removeDeletedShotVariantBindings(projectId: String, shotIds: Set<String>) = characterRewriteMutex.withLock {
    finishCharacterRewrites(projectId)
    characterVariantStores().forEach { it.removeShotBindings(projectId, shotIds) }
}

internal suspend fun DramaRepository.purgeDeletedCharacterVariants(projectId: String) = characterRewriteMutex.withLock {
    characterVariantStores().forEach { it.deleteProjectVariants(projectId) }
}

internal suspend fun <T> DramaRepository.withCharacterRemoval(
    projectId: String, source: String, target: String?, change: suspend () -> T
): T = characterRewriteMutex.withLock {
    finishCharacterRewrites(projectId)
    try {
        requireRoomTransaction {
            val result = change()
            withContext(Dispatchers.IO) {
                characterVariantStores().forEach { it.stageCharacterRewrite(projectId, source, target) }
            }
            result
        }
    } finally {
        withContext(NonCancellable) { finishCharacterRewrites(projectId) }
    }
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

    val merged = withCharacterRemoval(projectId, sourceCharacterId, targetCharacterId) {
        val source = dao.getCharacter(sourceCharacterId)?.takeIf { it.projectId == projectId }?.toDomain()
            ?: error("源角色不存在或不属于当前项目")
        val target = dao.getCharacter(targetCharacterId)?.takeIf { it.projectId == projectId }?.toDomain()
            ?: error("目标角色不存在或不属于当前项目")
        val mergedAliases = CharacterNameMatcher.normalizeAliases(
            canonicalName = target.name,
            rawAliases = target.aliases + listOf(source.name) + source.aliases
        )
        val mergedTier = if (source.roleTier.priority > target.roleTier.priority) source.roleTier else target.roleTier
        val mergedRoleTag = if (target.roleTag.isBlank() || target.roleTag == "待确认") {
            source.roleTag.ifBlank { target.roleTag }
        } else {
            target.roleTag
        }
        val mergedTarget = target.copy(
            roleTag = mergedRoleTag,
            appearancePrompt = mergeNonBlankText(target.appearancePrompt, source.appearancePrompt),
            wardrobePrompt = mergeNonBlankText(target.wardrobePrompt, source.wardrobePrompt),
            outfitState = mergeNonBlankText(target.outfitState, source.outfitState),
            referenceImageUrl = target.referenceImageUrl.ifBlank { source.referenceImageUrl },
            aliases = mergedAliases,
            roleTier = mergedTier
        )
        rewriteCharacterBindings(projectId, source.id, target.id)
            saveCharacter(mergedTarget)
        dao.deleteCharacter(source.id)
        mergedTarget
    }
    deleteCharacterVoiceSpeed(sourceCharacterId)
    merged
}

/** Called inside the same transaction that removes the source character. */
internal suspend fun DramaRepository.rewriteCharacterBindings(projectId: String, source: String, target: String?) {
    val now = System.currentTimeMillis()
    val changed = dao.getProjectShots(projectId).mapNotNull { entity ->
        val shot = entity.toDomain()
        if (source !in shot.characterIds) return@mapNotNull null
        requireShotEditable(shot)
        val ids = shot.characterIds.mapNotNull { if (it == source) target else it }.distinct()
        shot.copy(characterIds = ids, updatedAt = now).invalidateChangedMedia(shot).toEntity()
    }
    if (changed.isNotEmpty()) dao.upsertShots(changed)
    changed.map { it.episodeId }.distinct().forEach { dao.invalidateEpisodeExport(it) }
}

private data class AssetDrawingInputs(
    val style: String,
    val subjectUrl: String,
    val styleUrls: List<String>
)

private fun combineNegativePrompts(vararg parts: String?): String = parts
    .mapNotNull { it?.trim()?.takeIf(String::isNotEmpty) }
    .distinct()
    .joinToString(", ")

private suspend fun DramaRepository.sharedStyle(projectId: String): ComicStylePack? = withContext(Dispatchers.IO) {
    ComicBibleStore(comicBookStore.rootFilesDir).loadBible(projectId).sharedAssetStyle()
}

private suspend fun DramaRepository.assetDrawingInputs(
    project: DramaProject, config: ImageModelConfig, subject: String, controls: ProjectStyleControls, pack: ComicStylePack?
): AssetDrawingInputs = withContext(Dispatchers.IO) {
    val style = pack?.prompt?.trim()?.ifBlank { "沿用画风参考图的笔触、明暗和配色" } ?: project.visualStyle
    val remote = config.providerType != ImageProviderType.LOCAL_KEYFRAME && config.isReadyForRemote()
    val keepLocal = config.usesLocalAssetUpload()
    val uploads = mutableMapOf<String, String>()
    suspend fun resolve(raw: String): String {
        val path = raw.trim()
        if (path.isEmpty() || !remote || path.startsWith("https://", true) || path.startsWith("http://", true)) return path
        val file = resolveExistingLocalFile(path) ?: error("素材参考图不存在，请重新绑定")
        val key = file.canonicalPath
        uploads[key]?.let { return it }
        require(ComicExporter.isDecodableImage(file)) { "素材参考图无法解码，请重新绑定" }
        if (keepLocal) {
            uploads[key] = file.absolutePath
            return file.absolutePath
        }
        val url = uploadLocalImageToHost(file).getOrThrow().trim()
        check(url.startsWith("https://", true) || url.startsWith("http://", true)) { "图床未返回有效参考图地址" }
        uploads[key] = url
        return url
    }
    val styles = pack?.images.orEmpty().map(String::trim).filter(String::isNotEmpty).distinct()
    val selected = (listOf(subject.trim()) + styles).filter(String::isNotEmpty).distinct()
        .take(config.effectiveReferenceLimit()).toSet()
    val subjectUrl = if (subject.trim() in selected) resolve(subject) else ""
    val images = if (remote) styles.filter { it in selected }.map { resolve(it) }.distinct() else emptyList()
    AssetDrawingInputs(buildEffectiveVisualStyle(style, controls), subjectUrl, images)
}

private suspend fun DramaRepository.verifyAssetInputs(project: DramaProject, pack: ComicStylePack?) {
    check(sharedStyle(project.id) == pack && dao.getProject(project.id)?.toDomain() == project) {
        "项目或全书画风已修改，请重新生成素材"
    }
}

suspend fun DramaRepository.generateCharacterPortraitImpl(
    characterId: String, expected: CharacterAsset? = null, appearanceOverride: String? = null
): Result<CharacterAsset> = runSuspendCatching {
    require(characterId.isNotBlank()) { "角色 ID 不能为空" }
    withContext(Dispatchers.IO) {
        val svc = imageService ?: error("文生图服务未初始化")
        val character = dao.getCharacter(characterId)?.toDomain() ?: error("未找到角色")
        check(expected == null || expected == character) { "角色已变化，请重新核对生成任务" }
        val requested = appearanceOverride?.let { character.copy(appearancePrompt = it) } ?: character
        val project = dao.getProject(character.projectId)?.toDomain() ?: error("项目不存在")
        val imgCfg = resolveImageConfigForProject(project.id)
        if (imgCfg.providerType != ImageProviderType.LOCAL_KEYFRAME && !imgCfg.isReadyForRemote()) {
            error("绘图模型未就绪（${imgCfg.providerType.displayName} 缺少接口地址或 API Key），请前往「模型与密钥 → 导演与模型分工」补全绘图槽位配置")
        }
        val styleControls = getProjectStyleControls(project.id)
        val glossary = getProjectGlossary(project.id)
        val pack = sharedStyle(project.id)
        val res = withImageBudgetReservation(
            project.id, character.id, imgCfg, "角色定妆生图", "IMAGE_PORTRAIT", { it.usedRemote },
            beforeReserve = {
                check(dao.getCharacter(characterId)?.toDomain() == character) { "角色已变化，已取消定妆" }
                verifyAssetInputs(project, pack)
            }
        ) {
            val inputs = assetDrawingInputs(project, imgCfg, requested.referenceImageUrl, styleControls, pack)
            verifyAssetInputs(project, pack)
            svc.generateCharacterPortrait(
                config = imgCfg,
                character = requested.copy(referenceImageUrl = inputs.subjectUrl),
                project = project.copy(visualStyle = inputs.style),
                styleImageUrls = inputs.styleUrls,
                outputFileName = "char_${character.id}_${System.currentTimeMillis()}",
                seed = styleControls.globalSeed,
                customNegativePrompt = combineNegativePrompts(glossary.customNegativePrompt, pack?.negativePrompt)
            )
        }
        // Generated CDN URLs can expire. Bind the durable file, upload only when the next route needs a URL.
        val resolvedRefUrl = res.localFile.absolutePath
        saveProducedMedia(res.localFile, "角色或画风已更改，已放弃写入参考图结果") {
            val latest = dao.getCharacter(characterId)?.takeIf { it.projectId == project.id }?.toDomain()
                ?: return@saveProducedMedia null
            if (latest != character || sharedStyle(project.id) != pack) return@saveProducedMedia null
            val updated = requested.copy(referenceImageUrl = resolvedRefUrl)
            dao.upsertCharacter(updated.toEntity())
            updated
        }
    }
}

suspend fun DramaRepository.generateSceneConceptArtImpl(
    sceneId: String, expected: SceneAsset? = null
): Result<SceneAsset> = runSuspendCatching {
    withContext(Dispatchers.IO) {
        val svc = imageService ?: error("文生图服务未初始化")
        val scene = dao.getScene(sceneId)?.toDomain() ?: error("未找到场景")
        check(expected == null || expected == scene) { "场景已变化，请重新核对生成任务" }
        val project = dao.getProject(scene.projectId)?.toDomain() ?: error("项目不存在")
        val imgCfg = resolveImageConfigForProject(project.id)
        if (imgCfg.providerType != ImageProviderType.LOCAL_KEYFRAME && !imgCfg.isReadyForRemote()) {
            error("绘图模型未就绪（${imgCfg.providerType.displayName} 缺少接口地址或 API Key），请前往「模型与密钥 → 导演与模型分工」补全绘图槽位配置")
        }
        val styleControls = getProjectStyleControls(project.id)
        val glossary = getProjectGlossary(project.id)
        val pack = sharedStyle(project.id)
        val res = withImageBudgetReservation(
            project.id, scene.id, imgCfg, "场景概念生图", "IMAGE_SCENE", { it.usedRemote },
            beforeReserve = {
                check(dao.getScene(sceneId)?.toDomain() == scene) { "场景已变化，已取消概念图生成" }
                verifyAssetInputs(project, pack)
            }
        ) {
            val sceneRef = resolveExistingLocalFile(scene.localImagePath)?.absolutePath ?: scene.referenceImageUrl
            val inputs = assetDrawingInputs(project, imgCfg, sceneRef, styleControls, pack)
            verifyAssetInputs(project, pack)
            svc.generateSceneConceptArt(
                config = imgCfg,
                scene = scene.copy(referenceImageUrl = inputs.subjectUrl),
                project = project.copy(visualStyle = inputs.style),
                styleImageUrls = inputs.styleUrls,
                outputFileName = "scene_${scene.id}_${System.currentTimeMillis()}",
                seed = styleControls.globalSeed,
                customNegativePrompt = combineNegativePrompts(glossary.customNegativePrompt, pack?.negativePrompt)
            )
        }
        var publicUrl = if (imgCfg.usesLocalAssetUpload()) "" else res.remoteUrl
        if (publicUrl.isBlank() && !imgCfg.usesLocalAssetUpload()) {
            val hostCfg = configStore.getImageHostConfig()
            val uploader = imageHostUploader
            if (isImageHostReady(hostCfg) && uploader != null) {
                publicUrl = runSuspendCatching { uploader.uploadImage(hostCfg, res.localFile) }.getOrDefault("")
            }
        }
        saveProducedMedia(res.localFile, "场景或画风已更改，已放弃写入概念图结果") {
            val latest = dao.getScene(sceneId)?.takeIf { it.projectId == project.id }?.toDomain()
                ?: return@saveProducedMedia null
            if (latest != scene || sharedStyle(project.id) != pack) return@saveProducedMedia null
            val updated = latest.copy(
                localImagePath = res.localFile.absolutePath,
                referenceImageUrl = publicUrl
            )
            dao.upsertScene(updated.toEntity())
            updated
        }
    }
}

data class BatchShotGenerationResult(
    val successCount: Int,
    val failureCount: Int,
    val lastError: Throwable? = null,
    val stoppedAfterConsecutiveFailures: Boolean = false,
    val failureThreshold: Int = ImageModelConfig.DEFAULT_MAX_CONSECUTIVE_FAILURES,
    val skippedCount: Int = 0
) {
    // failureCount includes queued work for compatibility with existing batch callers.
    fun requireNotInterrupted() {
        val reason = when {
            lastError is BudgetExceededException -> lastError.message?.takeIf { it.isNotBlank() } ?: "费用核验中断"
            stoppedAfterConsecutiveFailures -> "连续生图失败达到 $failureThreshold 次" +
                lastError?.message?.takeIf { it.isNotBlank() }?.let { "，最近错误：$it" }.orEmpty()
            else -> return
        }
        throw IllegalStateException(
            "$reason，已停止后续请求：成功 $successCount 镜，失败 ${failureCount - skippedCount} 镜，跳过 $skippedCount 镜",
            lastError
        )
    }
}

suspend fun runBoundedShotKeyframes(
    shotIds: List<String>,
    maxConcurrency: Int,
    maxConsecutiveFailures: Int = ImageModelConfig.DEFAULT_MAX_CONSECUTIVE_FAILURES,
    generate: suspend (String) -> Result<*>
): BatchShotGenerationResult {
    if (shotIds.isEmpty()) return BatchShotGenerationResult(0, 0)
    val semaphore = Semaphore(maxConcurrency.coerceIn(1, ImageModelConfig.MAX_CONCURRENCY_LIMIT))
    val failureGate = ImageGenerationFailureGate(maxConsecutiveFailures)
    val ok = AtomicInteger()
    val fail = AtomicInteger()
    val skipped = AtomicInteger()
    val lastError = AtomicReference<Throwable?>(null)
    val budgetStop = AtomicReference<BudgetExceededException?>(null)
    coroutineScope {
        shotIds.map { shotId ->
            async {
                semaphore.withPermit {
                    currentCoroutineContext().ensureActive()
                    val stop = budgetStop.get()
                    if (stop != null || failureGate.isTripped()) {
                        skipped.incrementAndGet()
                        fail.incrementAndGet()
                        lastError.compareAndSet(null, stop ?: lastError.get())
                        return@withPermit
                    }
                    val res = try {
                        generate(shotId)
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (err: Exception) {
                        Result.failure<Any>(err)
                    }
                    val err = res.exceptionOrNull()
                    if (err is CancellationException) throw err
                    if (res.isSuccess) {
                        ok.incrementAndGet()
                        failureGate.recordSuccess()
                    } else {
                        fail.incrementAndGet()
                        if (err != null) {
                            if (err is BudgetExceededException) {
                                budgetStop.compareAndSet(null, err)
                                lastError.set(err)
                            } else if (com.huangguo.drama.data.remote.isModerationRefusalMessage(err.message.orEmpty())) {
                                if (budgetStop.get() == null) {
                                    lastError.set(err)
                                }
                            } else {
                                if (budgetStop.get() == null) {
                                    lastError.set(err)
                                }
                                failureGate.recordFailure()
                            }
                        } else {
                            failureGate.recordFailure()
                        }
                    }
                }
            }
        }.awaitAll()
    }
    return BatchShotGenerationResult(
        successCount = ok.get(),
        failureCount = fail.get(),
        skippedCount = skipped.get(),
        lastError = budgetStop.get() ?: lastError.get(),
        stoppedAfterConsecutiveFailures = failureGate.isTripped(),
        failureThreshold = maxConsecutiveFailures.coerceIn(1, ImageModelConfig.MAX_CONSECUTIVE_FAILURES_LIMIT)
    )
}

internal suspend fun DramaRepository.batchGenerateShotKeyframesImpl(
    shotIds: List<String>,
    useFallbackModel: Boolean = false
): BatchShotGenerationResult {
    if (shotIds.isEmpty()) return BatchShotGenerationResult(0, 0)
    // Freeze the selected routes while queued. A broken binding fails only its own shot.
    var hasChainedShot = false
    val routes = withContext(Dispatchers.IO) {
        shotIds.associateWith { id ->
            runSuspendCatching {
                val shot = dao.getShot(id)?.toDomain() ?: error("未找到分镜")
                val settings = readShotImageSettings(shot)
                if (settings.chainPreviousKeyframe) hasChainedShot = true
                if (useFallbackModel) {
                    val primary = resolveImageConfigForProject(shot.projectId)
                    checkNotNull(configStore.resolveFallbackImageConfig(primary)?.takeUnless { it.sameBillingRoute(primary) }) {
                        "绘图兜底档案不可用或与主模型相同，请检查配置"
                    }
                } else resolveShotImageConfig(shot, settings)
            }
        }
    }
    val configs = routes.values.mapNotNull { it.getOrNull() }
    val baseConcurrency = configs.minOfOrNull { it.effectiveMaxConcurrency() } ?: 1
    // When any shot chains the previous shot's keyframe, run serially in order so shot N finishes before shot N+1 reads it.
    val maxConcurrency = if (hasChainedShot) 1 else baseConcurrency
    val maxConsecutiveFailures = configs.minOfOrNull { it.effectiveMaxConsecutiveFailures() }
        ?: ImageModelConfig.DEFAULT_MAX_CONSECUTIVE_FAILURES
    return runBoundedShotKeyframes(shotIds, maxConcurrency, maxConsecutiveFailures) { shotId ->
        val routeCfg = routes.getValue(shotId).getOrThrow()
        if (useFallbackModel) {
            val verifyRoute: suspend () -> Unit = {
                val shot = dao.getShot(shotId)?.toDomain() ?: error("未找到分镜")
                val primary = resolveImageConfigForProject(shot.projectId)
                check(routeCfg.sameBillingRoute(configStore.resolveFallbackImageConfig(primary))) {
                    "绘图兜底档案已变化，请重新确认"
                }
            }
            kotlinx.coroutines.withContext(ShotImageOverrideConfig(routeCfg, verifyRoute)) {
                generateShotKeyframeImpl(shotId, expectedConfig = routeCfg)
            }
        } else {
            generateShotKeyframeImpl(shotId, expectedConfig = routeCfg)
        }
    }
}

suspend fun generateProjectAssetsConcurrently(
    characterTargets: List<Pair<String, String>>,
    sceneTargets: List<Pair<String, String>>,
    maxConcurrency: Int,
    onProgress: (completedStep: Int, total: Int, message: String) -> Unit = { _, _, _ -> },
    generateCharacter: suspend (String) -> Result<*>,
    generateScene: suspend (String) -> Result<*>,
    maxConsecutiveFailures: Int = ImageModelConfig.DEFAULT_MAX_CONSECUTIVE_FAILURES
): Pair<Int, Int> {
    val total = characterTargets.size + sceneTargets.size
    if (total == 0) {
        onProgress(0, 0, "所有角色定妆与场景概念图已就绪")
        return 0 to 0
    }

    val semaphore = Semaphore(maxConcurrency.coerceIn(1, ImageModelConfig.MAX_CONCURRENCY_LIMIT))
    val progressLock = Mutex()
    val completedSteps = AtomicInteger()
    val charSuccessCount = AtomicInteger()
    val sceneSuccessCount = AtomicInteger()
    val failedCount = AtomicInteger()
    val lastFailure = AtomicReference<Throwable?>(null)
    val budgetStop = AtomicReference<BudgetExceededException?>(null)
    val clampedFailureThreshold = maxConsecutiveFailures.coerceIn(1, ImageModelConfig.MAX_CONSECUTIVE_FAILURES_LIMIT)
    val failureGate = ImageGenerationFailureGate(clampedFailureThreshold)

    suspend fun runAsset(isCharacter: Boolean, id: String, label: String) {
        semaphore.withPermit {
            currentCoroutineContext().ensureActive()
            if (budgetStop.get() != null || failureGate.isTripped()) return@withPermit
            val step = completedSteps.incrementAndGet()
            val kind = if (isCharacter) "角色定妆" else "场景概念"
            progressLock.withLock {
                currentCoroutineContext().ensureActive()
                onProgress(step, total, "正在生成$kind（$step/$total）：$label")
            }
            val res = try {
                if (isCharacter) generateCharacter(id) else generateScene(id)
            } catch (ce: CancellationException) {
                throw ce
            } catch (err: Exception) {
                Result.failure<Any>(err)
            }
            val err = res.exceptionOrNull()
            if (err is CancellationException) throw err
            if (res.isSuccess) {
                if (isCharacter) charSuccessCount.incrementAndGet() else sceneSuccessCount.incrementAndGet()
                failureGate.recordSuccess()
            } else {
                failedCount.incrementAndGet()
                if (err is BudgetExceededException) {
                    budgetStop.compareAndSet(null, err)
                } else {
                    lastFailure.set(err)
                    failureGate.recordFailure()
                }
            }
        }
    }

    coroutineScope {
        val jobs = buildList {
            for ((id, label) in characterTargets) {
                add(async { runAsset(isCharacter = true, id = id, label = label) })
            }
            for ((id, label) in sceneTargets) {
                add(async { runAsset(isCharacter = false, id = id, label = label) })
            }
        }
        jobs.awaitAll()
    }

    budgetStop.get()?.let { throw it }
    if (failureGate.isTripped()) {
        throw ImageFailureThresholdExceeded(
            threshold = clampedFailureThreshold,
            completedCount = charSuccessCount.get() + sceneSuccessCount.get(),
            failedCount = failedCount.get(),
            lastError = lastFailure.get()
        )
    }
    return charSuccessCount.get() to sceneSuccessCount.get()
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

    val maxConcurrency = resolveImageGenerationConcurrency()
    val maxConsecutiveFailures = resolveImageGenerationFailureThreshold()
    generateProjectAssetsConcurrently(
        characterTargets = missingCharacters.map { it.id to it.name.trim().ifBlank { it.id } },
        sceneTargets = missingScenes.map { it.id to it.name.trim().ifBlank { it.id } },
        maxConcurrency = maxConcurrency,
        onProgress = { _, _, message -> onProgress(message) },
        generateCharacter = { generateCharacterPortrait(it) },
        generateScene = { generateSceneConceptArt(it) },
        maxConsecutiveFailures = maxConsecutiveFailures
    )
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

    val maxConcurrency = resolveImageGenerationConcurrency()
    val maxConsecutiveFailures = resolveImageGenerationFailureThreshold()
    generateProjectAssetsConcurrently(
        characterTargets = missingCharacters.map { it.id to it.name.trim().ifBlank { it.id } },
        sceneTargets = missingScenes.map { it.id to it.name.trim().ifBlank { it.id } },
        maxConcurrency = maxConcurrency,
        onProgress = onProgress,
        generateCharacter = { generateCharacterPortrait(it) },
        generateScene = { generateSceneConceptArt(it) },
        maxConsecutiveFailures = maxConsecutiveFailures
    )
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
    val characters = dao.getCharacters(projectId).map { it.toDomain() }
    val scenes = dao.getScenes(projectId)
    val usedCharIds = mutableSetOf<String>()
    val usedSceneIds = mutableSetOf<String>()
    fun recordBindings(shot: StoryboardShot) {
        shot.characterIds.mapTo(usedCharIds) { it.trim() }
        usedSceneIds.add(shot.sceneId.trim())
        DramaRepository.parseDialogueTurns(shot.dialogue, characters, shot.characterIds)
            .mapNotNullTo(usedCharIds) { it.speaker?.id }
    }
    dao.getProjectShots(projectId).forEach { recordBindings(it.toDomain()) }
    undoRedoManager.referencedShots().filter { it.projectId == projectId }.forEach(::recordBindings)
    withContext(Dispatchers.IO) {
        characterVariantStores().forEach { store -> store.variantsForMutation(projectId).mapTo(usedCharIds) { it.characterId } }
    }
    for (episode in dao.getProjectEpisodes(projectId)) {
        for (snapshot in episodeSnapshotStore.snapshotsForReferences(projectId, episode.id)) {
            snapshot.shots.forEach { recordBindings(it.toStoryboardShot()) }
        }
    }

    val unusedCharIds = characters.map { it.id }.filter { it !in usedCharIds }
    val unusedSceneIds = scenes.map { it.id }.filter { it !in usedSceneIds }
    return UnusedProjectAssets(
        unusedCharacterIds = unusedCharIds,
        unusedSceneIds = unusedSceneIds,
        projectId = projectId
    )
}

internal suspend fun DramaRepository.cleanupUnusedProjectAssetsImpl(
    projectId: String, preview: UnusedProjectAssets
): Result<Int> = runSuspendCatching {
    require(projectId.isNotBlank() && preview.projectId == projectId) { "待清理资产预览不属于当前项目，请刷新" }
    val confirmedCharacters = preview.unusedCharacterIds.toSet()
    val confirmedScenes = preview.unusedSceneIds.toSet()
    val (characters, scenes) = trashLock(projectId).withLock {
        characterRewriteMutex.withLock {
            finishCharacterRewrites(projectId)
            try {
                runInRoomTransaction {
                    checkNotNull(dao.getProject(projectId)) { "项目不存在" }
                    val unused = findUnusedProjectAssetsImpl(projectId)
                    val characters = unused.unusedCharacterIds.filter { it in confirmedCharacters }.mapNotNull { dao.getCharacter(it) }
                    val scenes = unused.unusedSceneIds.filter { it in confirmedScenes }.mapNotNull { dao.getScene(it) }
                    characters.forEach { dao.deleteCharacter(it.id) }
                    scenes.forEach { dao.deleteScene(it.id) }
                    if (characters.isNotEmpty()) {
                        withContext(Dispatchers.IO) {
                            val stores = characterVariantStores()
                            characters.forEach { character ->
                                stores.forEach { it.stageCharacterRewrite(projectId, character.id, null) }
                            }
                        }
                    }
                    characters to scenes
                }
            } finally {
                withContext(NonCancellable) { finishCharacterRewrites(projectId) }
            }
        }
    }
    val retained = collectAllReferencedCanonicalPathsWave7()
    characters.forEach { cleanupDeletedCharacter(it.toDomain(), retained) }
    withContext(Dispatchers.IO) {
        scenes.map { it.localImagePath.trim().removePrefix("file://") }
            .filter { it.startsWith("/") && canonicalOrAbsolute(it) !in retained }
            .forEach { File(it).delete() }
    }
    characters.size + scenes.size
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
            ch.aliases.forEach { alias -> alias.trim().takeIf { it.isNotEmpty() }?.let { add(it) } }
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

fun DramaRepository.continuityCandidateDirs(): List<File> = buildList {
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
        ?: error("未找到角色")
    val imgCfg = resolveImageConfigForProject(projectId)
    if (imgCfg.providerType != ImageProviderType.LOCAL_KEYFRAME && !imgCfg.isReadyForRemote()) {
        error("绘图模型未就绪（${imgCfg.providerType.displayName} 缺少接口地址或 API Key），请前往「模型与密钥 → 导演与模型分工」补全绘图槽位配置")
    }
    val glossary = getProjectGlossary(projectId)
    val styleControls = getProjectStyleControls(projectId)
    val pack = sharedStyle(project.id)
    val targetFile = withContext(Dispatchers.IO) {
        if (!characterTurnaroundsDir.exists()) characterTurnaroundsDir.mkdirs()
        turnaroundFileFor(character.id)
    }
    val staged = File(characterTurnaroundsDir, ".tmp_${UUID.randomUUID()}.png")
    val originalVersion = targetFile.lastModified() to targetFile.length()
    try {
        withImageBudgetReservation(projectId, character.id, imgCfg, "角色四视图生图", "IMAGE_TURNAROUND",
            beforeReserve = {
                verifyAssetInputs(project, pack)
                check(dao.getCharacter(characterId)?.toDomain() == character) { "角色已变化，已取消四视图生成" }
            }) {
            val inputs = assetDrawingInputs(project, imgCfg, character.referenceImageUrl, styleControls, pack)
            verifyAssetInputs(project, pack)
            svc.generateCharacterTurnaroundSheet(
                config = imgCfg,
                character = character.copy(referenceImageUrl = inputs.subjectUrl),
                projectStyle = inputs.style,
                styleImageUrls = inputs.styleUrls,
                outputFile = staged,
                storyBibleNotes = project.storyBibleNotes,
                customNegativePrompt = glossary.customNegativePrompt,
                seed = styleControls.globalSeed
            ).getOrThrow()
        }
        verifyAssetInputs(project, pack)
        runInRoomTransaction {
            check(dao.getCharacter(characterId)?.toDomain() == character &&
                dao.getProject(projectId)?.toDomain() == project &&
                (targetFile.lastModified() to targetFile.length()) == originalVersion) {
                "生成四视图期间角色或项目已修改或已被删除，已放弃写入"
            }
            check(staged.isFile && staged.length() > 0L) { "四视图生成结果为空" }
            if (character.referenceImageUrl.isBlank()) {
                dao.upsertCharacter(character.copy(referenceImageUrl = targetFile.absolutePath).toEntity())
            }
        }
        replaceFileAtomically(staged, targetFile)
        targetFile
    } finally {
        withContext(NonCancellable + Dispatchers.IO) { staged.delete() }
    }
}

private suspend fun <T> DramaRepository.withImageBudgetReservation(
    projectId: String,
    assetId: String,
    config: ImageModelConfig,
    label: String,
    action: String,
    usedRemote: (T) -> Boolean = { true },
    beforeReserve: suspend () -> Unit = {},
    generate: suspend () -> T
): T {
    val cost = estimateImageCallCostCny(config)
    return withMediaBudgetReservation(projectId, cost, "$label(${config.providerType.displayName})", beforeDispatch = {
        verifyMediaPlanImage(config)
        beforeReserve()
    }) { charge ->
        val result = generate()
        if (cost > 0.0 && usedRemote(result)) {
            charge(ActualCostLedgerEntry(
                id = UUID.randomUUID().toString(),
                timestamp = System.currentTimeMillis(),
                shotId = assetId,
                providerId = config.providerType.id,
                providerName = config.providerType.displayName,
                modelName = config.modelName,
                action = action,
                durationSeconds = 0,
                amountCny = cost,
                outcome = "SUCCEEDED",
                costBasis = "provider_rate_estimate",
                stage = "IMAGE",
                projectId = projectId,
                quantity = 1.0,
                unit = "image"
            ))
        }
        result
    }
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

fun DramaRepository.turnaroundFileFor(characterId: String): File {
    val trimmed = characterId.trim()
    val sanitized = trimmed
        .replace(Regex("[^a-zA-Z0-9_-]"), "_")
        .ifBlank { "character" }
    val safeCharId = if (sanitized == trimmed && trimmed.isNotEmpty()) {
        sanitized
    } else {
        val digest = java.security.MessageDigest.getInstance("SHA-256")
            .digest(trimmed.toByteArray(Charsets.UTF_8))
            .take(6)
            .joinToString("") { "%02x".format(it) }
        "${sanitized.take(48)}_$digest"
    }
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
            val map = readProjectStyleControlsMapCheckedLocked().toMutableMap()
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
            val map = runCatching { readProjectStyleControlsMapCheckedLocked().toMutableMap() }
                .getOrElse { return@withContext }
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

internal fun DramaRepository.readProjectStyleControlsMapCheckedLocked(): Map<String, ProjectStyleControls> {
    if (!projectStyleControlsFile.exists() || !projectStyleControlsFile.isFile) return emptyMap()
    val raw = projectStyleControlsFile.readText(Charsets.UTF_8).trim()
    if (raw.isEmpty()) return emptyMap()
    return repoJson.decodeFromString<Map<String, ProjectStyleControls>>(raw)
}

internal fun DramaRepository.readProjectStyleControlsMapLocked(): Map<String, ProjectStyleControls> {
    return try {
        readProjectStyleControlsMapCheckedLocked()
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

/** Called in the same Room transaction as a voice edit, using the TTS speaker resolver. */
internal suspend fun DramaRepository.updateCharacterVoiceSpeedImpl(
    characterId: String, speed: Float, restoring: Boolean = false
): Float {
    require(speed.isFinite()) { "语速必须是有限数值" }
    val clamped = speed.coerceIn(0.75f, 1.35f)
    val cleanId = characterId.trim()
    if (cleanId.isEmpty()) return clamped
    return characterVoiceSpeedsMutex.withLock {
        runInRoomTransaction {
            dao.getCharacter(cleanId) ?: error("角色已删除，未保存语速")
            withContext(Dispatchers.IO) {
                val map = readCharacterVoiceSpeedsMapCheckedLocked().toMutableMap()
                map[cleanId] = clamped
                atomicWriteText(characterVoiceSpeedsFile, repoJson.encodeToString(map))
            }
            clamped
        }
    }
}

internal suspend fun DramaRepository.deleteCharacterVoiceSpeed(characterId: String) {
    val cleanId = characterId.trim()
    if (cleanId.isEmpty()) return
    characterVoiceSpeedsMutex.withLock {
        withContext(Dispatchers.IO) {
            val map = runCatching { readCharacterVoiceSpeedsMapCheckedLocked().toMutableMap() }
                .getOrElse { return@withContext }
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

internal fun DramaRepository.readCharacterVoiceSpeedsMapCheckedLocked(): Map<String, Float> {
    if (!characterVoiceSpeedsFile.exists() || !characterVoiceSpeedsFile.isFile) return emptyMap()
    val raw = characterVoiceSpeedsFile.readText(Charsets.UTF_8).trim()
    if (raw.isEmpty()) return emptyMap()
    return repoJson.decodeFromString<Map<String, Float>>(raw)
        .mapValues { (_, v) -> v.coerceIn(0.75f, 1.35f) }
}

internal fun DramaRepository.readCharacterVoiceSpeedsMapLocked(): Map<String, Float> {
    return try {
        readCharacterVoiceSpeedsMapCheckedLocked()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        emptyMap()
    }
}
