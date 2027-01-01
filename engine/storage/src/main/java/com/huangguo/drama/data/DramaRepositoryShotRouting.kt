package com.huangguo.drama.data

import com.huangguo.drama.comic.ComicBibleStore
import com.huangguo.drama.comic.ComicBubblePlacement
import com.huangguo.drama.comic.ComicImageBinding
import com.huangguo.drama.data.local.CharacterVariantStore
import com.huangguo.drama.data.local.toDomain
import com.huangguo.drama.data.remote.CloudImagePanelContext
import com.huangguo.drama.data.remote.ImageGenerationResult
import com.huangguo.drama.data.remote.isModerationRefusal
import com.huangguo.drama.data.remote.isNaturalLanguageCloudModel
import com.huangguo.drama.domain.model.ActualCostLedgerEntry
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.ImageModelConfig
import com.huangguo.drama.domain.model.ImageProviderType
import com.huangguo.drama.domain.model.StoryboardShot
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/**
 * 仅在当前分镜生图协程内覆盖绘图配置（例如批次切换兜底模型或审核拒图回退），
 * 避免修改 Detekt 基线锁定的方法签名。
 */
internal class ShotImageOverrideConfig(
    val config: ImageModelConfig,
    val verifyRoute: suspend () -> Unit = {}
) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<ShotImageOverrideConfig>
}

internal data class ResolvedShotReferences(
    val refUrls: List<String>,
    val bindings: List<ComicImageBinding>
)

internal fun hasUndressedShotLock(settings: ShotImageSettings): Boolean =
    settings.wardrobeState.suppressesBaseWardrobe ||
        settings.characterWardrobeStates.values.any { it.suppressesBaseWardrobe }

suspend fun DramaRepository.resolveShotImageConfig(
    shot: StoryboardShot,
    settings: ShotImageSettings = readShotImageSettings(shot)
): ImageModelConfig {
    currentCoroutineContext()[ShotImageOverrideConfig]?.let {
        it.verifyRoute()
        return it.config
    }
    val base = if (settings.profileId.isNotBlank()) configStore.imageConfigForShot(settings.profileId)
        else resolveImageConfigForProject(shot.projectId)
    if (settings.profileId.isNotBlank() || !hasUndressedShotLock(settings)) return base
    val fallback = configStore.resolveFallbackImageConfig(base) ?: return base
    return if (fallback.isAgnesImage() && !fallback.sameBillingRoute(base)) fallback else base
}

internal suspend fun DramaRepository.resolveModerationFallbackForShot(
    current: ImageModelConfig
): ImageModelConfig? {
    if (currentCoroutineContext()[ShotImageOverrideConfig] != null) return null
    return configStore.resolveFallbackImageConfig(current)
        ?.takeIf { it.providerType != ImageProviderType.LOCAL_KEYFRAME && !it.sameBillingRoute(current) }
}

private fun DramaRepository.buildLocalPathToCharacterMap(
    shot: StoryboardShot,
    shotChars: List<CharacterAsset>,
    episodeNumber: Int
): Map<String, CharacterAsset> {
    val variantStore = CharacterVariantStore(sidecarRootDir)
    val map = mutableMapOf<String, CharacterAsset>()
    fun record(raw: String?, ch: CharacterAsset) {
        val clean = raw?.trim().orEmpty()
        if (clean.isEmpty()) return
        map[clean] = ch
        resolveExistingLocalFile(clean)?.let { f ->
            map[f.absolutePath] = ch
            runCatching { f.canonicalPath }.getOrNull()?.let { map[it] = ch }
        }
    }
    for (ch in shotChars) {
        record(ch.referenceImageUrl, ch)
        getCharacterTurnaroundFile(ch.id)?.takeIf { it.isFile && it.length() > 0L }?.let { record(it.absolutePath, ch) }
        runCatching {
            variantStore.resolveForShot(shot.projectId, ch.id, episodeNumber, shot.id)
        }.getOrNull()?.let { variant ->
            record(variant.preferredImagePath, ch)
            record(variant.preferredImageUrl, ch)
        }
    }
    return map
}

private fun effectiveWardrobeForChar(
    settings: ShotImageSettings,
    ch: CharacterAsset
): WardrobeDishevelment =
    settings.characterWardrobeStates[ch.name]
        ?: settings.characterWardrobeStates[ch.id]
        ?: settings.wardrobeState

private suspend fun DramaRepository.uploadOrKeepShotRef(
    clean: String,
    existingFile: File?,
    imgCfg: ImageModelConfig,
    suppressWardrobe: Boolean,
    uploadErrorMessage: String,
    tempCropFiles: MutableList<File>
): String {
    if (imgCfg.usesLocalAssetUpload() || (existingFile == null && clean.startsWith("http", true))) {
        return clean
    }
    val file = existingFile ?: error("分镜参考图缺失，请重新绑定")
    val uploadTarget = if (suppressWardrobe) {
        ComicBubblePlacement.cropCharacterHeadPortrait(file, File(sidecarRootDir, "head_crops").apply { mkdirs() })
            ?.also { tempCropFiles += it } ?: file
    } else {
        file
    }
    return uploadFileForShotConfig(uploadTarget, imgCfg, uploadErrorMessage)
}

internal suspend fun DramaRepository.resolveShotReferencesWithHeadCrop(
    project: DramaProject,
    shot: StoryboardShot,
    settings: ShotImageSettings,
    imgCfg: ImageModelConfig,
    automaticReferences: List<String>,
    referenceLimit: Int,
    uploadErrorMessage: String = "分镜参考图上传失败，未提交生图"
): ResolvedShotReferences = withContext(Dispatchers.IO) {
    val sources = settings.selectReferences(automaticReferences, referenceLimit)
    val allProjectChars = dao.getCharacters(project.id).map { it.toDomain() }
    val shotChars = shot.characterIds.mapNotNull { cid -> allProjectChars.firstOrNull { it.id == cid } }
    val episodeNumber = dao.getEpisode(shot.episodeId)?.episodeNumber ?: 1
    val ownerByPath = buildLocalPathToCharacterMap(shot, shotChars, episodeNumber)
    val tempCropFiles = mutableListOf<File>()
    val urlList = mutableListOf<String>()
    val bindingsByUrl = linkedMapOf<String, ComicImageBinding>()
    try {
        for (rawPath in sources) {
            val clean = rawPath.trim()
            if (clean.isEmpty()) continue
            val isRemote = clean.startsWith("https://", true) || clean.startsWith("http://", true)
            val existingFile = if (isRemote) null else resolveExistingLocalFile(clean)
            val owner = ownerByPath[clean]
                ?: existingFile?.let { f -> ownerByPath[f.absolutePath] ?: runCatching { ownerByPath[f.canonicalPath] }.getOrNull() }
                ?: shotChars.firstOrNull { ch -> ch.referenceImageUrl.trim().let { it.isNotEmpty() && it == clean } }
            val suppressWardrobe = owner != null && effectiveWardrobeForChar(settings, owner).suppressesBaseWardrobe
            val resolvedUrl = uploadOrKeepShotRef(clean, existingFile, imgCfg, suppressWardrobe, uploadErrorMessage, tempCropFiles)
            if (resolvedUrl !in urlList) urlList += resolvedUrl
            if (owner != null && resolvedUrl !in bindingsByUrl) {
                bindingsByUrl[resolvedUrl] = ComicImageBinding.character(
                    path = resolvedUrl,
                    name = owner.name,
                    preserveWardrobe = !suppressWardrobe
                )
            }
        }
    } finally {
        tempCropFiles.forEach { runCatching { it.delete() } }
    }
    ResolvedShotReferences(refUrls = urlList, bindings = bindingsByUrl.values.toList())
}

internal suspend fun <T> DramaRepository.withShotCloudContext(
    project: DramaProject,
    shot: StoryboardShot,
    settings: ShotImageSettings,
    imgCfg: ImageModelConfig,
    bindings: List<ComicImageBinding>,
    block: suspend () -> T
): T {
    if (imgCfg.providerType != ImageProviderType.OPENAI_COMPAT) return block()
    val shotChars = withContext(Dispatchers.IO) {
        val allProjectChars = dao.getCharacters(project.id).map { it.toDomain() }
        shot.characterIds.mapNotNull { cid -> allProjectChars.firstOrNull { it.id == cid } }
    }
    val wardrobeByName = buildMap {
        settings.characterWardrobeStates.forEach { (k, st) ->
            put(k, st.name)
            shotChars.firstOrNull { it.id == k }?.let { ch -> put(ch.name, st.name) }
        }
    }
    val safetyTier = if (imgCfg.isAgnesImage() || settings.wardrobeState == WardrobeDishevelment.FULLY_UNDRESSED) {
        null
    } else {
        withContext(Dispatchers.IO) {
            runCatching { ComicBibleStore(sidecarRootDir).loadBible(project.id)?.cloudSafetyTier }.getOrNull()
        }
    }
    return withContext(
        CloudImagePanelContext(
            wardrobeState = settings.wardrobeState.name,
            characterWardrobeStates = wardrobeByName,
            bindings = bindings,
            cloudSafetyTier = safetyTier,
            compactPromptForNl = isNaturalLanguageCloudModel(imgCfg.modelName, imgCfg.modelFamily),
            modelFamily = imgCfg.modelFamily
        )
    ) { block() }
}

internal data class ShotFallbackContext(
    val primaryConfig: ImageModelConfig,
    val project: DramaProject,
    val shot: StoryboardShot,
    val stageLabel: String,
    val action: String
)

internal data class RoutedShotImage(val localFile: File, val modelName: String)

internal suspend fun DramaRepository.executeWithShotModerationFallback(
    context: ShotFallbackContext,
    beforeFallbackDispatch: suspend () -> Unit,
    primaryBlock: suspend () -> ImageGenerationResult,
    fallbackBlock: suspend (fallbackCfg: ImageModelConfig) -> ImageGenerationResult
): RoutedShotImage {
    val primaryAttempt = runCatching { primaryBlock() }
    primaryAttempt.getOrNull()?.let { return RoutedShotImage(it.localFile, context.primaryConfig.modelName) }
    val primaryError = primaryAttempt.exceptionOrNull()!!
    if (primaryError is CancellationException || !primaryError.isModerationRefusal()) throw primaryError
    val fallbackCfg = resolveModerationFallbackForShot(context.primaryConfig) ?: throw primaryError
    val fallbackSettings = readShotImageSettings(context.shot)
    val effectiveFallback = fallbackSettings.applyComfyOverrides(fallbackCfg)
    val fallbackCost = estimateImageCallCostCny(fallbackCfg)
    return withMediaBudgetReservation(
        projectId = context.project.id,
        estimatedCostCny = fallbackCost,
        stageLabel = "${context.stageLabel}(兜底:${fallbackCfg.modelName})",
        beforeDispatch = {
            beforeFallbackDispatch()
            check(readShotImageSettings(context.shot) == fallbackSettings) { "分镜生图设置已变化，请重新确认" }
            val live = configStore.resolveFallbackImageConfig(context.primaryConfig)
                ?.let { fallbackSettings.applyComfyOverrides(it) }
            check(effectiveFallback.sameBillingRoute(live)) { "兜底绘图档案已变化，请重新确认" }
        }
    ) { charge ->
        val result = withContext(ShotImageOverrideConfig(effectiveFallback)) {
            fallbackBlock(effectiveFallback)
        }
        if (result.usedRemote && fallbackCost > 0.0) {
            charge(
                ActualCostLedgerEntry(
                    id = UUID.randomUUID().toString(),
                    timestamp = System.currentTimeMillis(),
                    shotId = context.shot.id,
                    providerId = fallbackCfg.providerType.id,
                    providerName = fallbackCfg.providerType.displayName,
                    modelName = fallbackCfg.modelName,
                    action = context.action,
                    durationSeconds = 0,
                    amountCny = fallbackCost,
                    outcome = "SUCCEEDED",
                    costBasis = "provider_rate_estimate",
                    stage = "IMAGE",
                    projectId = context.project.id,
                    episodeId = context.shot.episodeId,
                    quantity = 1.0,
                    unit = "image"
                )
            )
        }
        RoutedShotImage(result.localFile, effectiveFallback.modelName)
    }
}

internal suspend fun DramaRepository.uploadFileForShotConfig(
    file: File,
    config: ImageModelConfig,
    errorMessage: String
): String {
    if (config.usesLocalAssetUpload()) return file.absolutePath
    return uploadLocalImageToHost(file).getOrThrow().trim().also {
        require(it.startsWith("https://", true) || it.startsWith("http://", true)) { errorMessage }
    }
}
