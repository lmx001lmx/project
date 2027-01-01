package com.huangguo.drama.comic

import com.huangguo.drama.data.remote.isModerationRefusal
import com.huangguo.drama.media.moveFileAtomically
import android.graphics.Bitmap
import com.huangguo.drama.agent.AgentLlmBackend
import com.huangguo.drama.agent.incompleteReason
import com.huangguo.drama.agent.AgentModelProfile
import com.huangguo.drama.agent.ComicStyleExtractionDraft
import com.huangguo.drama.data.remote.ImageGenerationService
import com.huangguo.drama.data.DramaRepository
import com.huangguo.drama.data.OperationCosts
import com.huangguo.drama.data.estimateImageCallCostCny
import com.huangguo.drama.data.estimateModelRequestCny
import com.huangguo.drama.data.enrichWebtoonPanelsFromShotSettings
import com.huangguo.drama.data.readDirectorOverlayForComicPanel
import com.huangguo.drama.data.readComicScriptDirectorContext
import com.huangguo.drama.data.readWebtoonLayoutHintsForChapter
import com.huangguo.drama.data.requireProductionAllowed
import com.huangguo.drama.data.withMediaBudgetReservation
import com.huangguo.drama.data.remote.BudgetExceededException
import com.huangguo.drama.data.remote.ImageGenerationFailureGate
import com.huangguo.drama.data.remote.isDeterministicImageRejection
import com.huangguo.drama.data.remote.CloudImagePanelContext
import com.huangguo.drama.data.remote.ComfyUiPanelContext
import com.huangguo.drama.data.remote.isNaturalLanguageCloudModel
import com.huangguo.drama.domain.ProductionCostEstimator
import com.huangguo.drama.domain.model.WebtoonCloudSafetyTier
import com.huangguo.drama.data.remote.AdapterException
import com.huangguo.drama.data.remote.ModelSubmission
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import com.huangguo.drama.domain.model.ActualCostLedgerEntry
import com.huangguo.drama.domain.model.SceneTransitionType
import com.huangguo.drama.domain.model.ImageProviderType
import kotlinx.coroutines.NonCancellable
import java.util.UUID
import java.io.IOException
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.data.remote.hasReplacementOutfit
import com.huangguo.drama.domain.model.ImageModelConfig
import com.huangguo.drama.domain.model.SceneAsset
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

internal fun referenceRegionEditReport(candidate: ComicPanel, maskFile: File?): ComicRegionEditReport {
    val ratio = maskFile?.let { ComicRegionMaskCompositor.maskSelectionRatio(it) }
    return ComicRegionEditReport(
        mode = ComicRegionEditMode.REFERENCE_REDRAW,
        maskNativeSupported = false,
        compositeApplied = false,
        outsideMaskPreserved = false,
        fullFrameRefinement = ratio != null && ratio <= 0f,
        maskedPixelRatio = ratio ?: 0f,
        message = candidate.failureReason.ifBlank { "参考重绘完成" },
        succeeded = candidate.status == ComicPanelStatus.READY
    )
}

internal fun finishPipelineRegionComposite(targetFile: File, regionEdit: ComicRegionEditElement) {
    if (regionEdit.report != null) return
    val originalFile = regionEdit.originalImageFile?.takeIf { it.isFile && it.length() > 0L }
    val maskFile = regionEdit.maskFile?.takeIf { it.isFile && it.length() > 0L }
    if (originalFile == null || maskFile == null) {
        val ratio = maskFile?.let { ComicRegionMaskCompositor.maskSelectionRatio(it) }
        regionEdit.report = ComicRegionEditReport(
            mode = ComicRegionEditMode.REFERENCE_REDRAW,
            maskNativeSupported = false,
            compositeApplied = false,
            outsideMaskPreserved = false,
            fullFrameRefinement = ratio != null && ratio <= 0f,
            maskedPixelRatio = ratio ?: 0f,
            message = "参考重绘完成，但缺少原图或蒙版，未能合成选区外像素"
        )
        return
    }
    val composite = ComicRegionMaskCompositor.composite(
        originalFile = originalFile,
        generatedFile = targetFile,
        maskFile = maskFile,
        outputFile = targetFile
    )
    regionEdit.report = if (composite.fullFrameRefinement) {
        ComicRegionEditReport(
            mode = ComicRegionEditMode.REFERENCE_REDRAW,
            maskNativeSupported = false,
            compositeApplied = false,
            outsideMaskPreserved = false,
            fullFrameRefinement = true,
            maskedPixelRatio = 0f,
            message = composite.reason
        )
    } else {
        ComicRegionEditReport(
            mode = ComicRegionEditMode.REFERENCE_REDRAW,
            maskNativeSupported = false,
            compositeApplied = composite.applied,
            outsideMaskPreserved = composite.outsideMaskPreserved,
            fullFrameRefinement = false,
            maskedPixelRatio = composite.maskedPixelRatio,
            message = if (composite.applied) {
                "参考重绘模式：已按蒙版在本地合成，保留选区外像素"
            } else {
                "参考重绘完成，但${composite.reason.ifBlank { "未能保留选区外像素" }}"
            }
        )
    }
}

internal fun resolveReferenceBindings(
    panel: ComicPanel,
    characterPortraitMap: Map<String, String>,
    sceneReferenceMap: Map<String, String> = emptyMap(),
    bible: ComicBibleState? = null,
    selectedCharacterNames: List<String>? = null,
    referenceContext: ComicRenderReferenceContext = ComicRenderReferenceContext()
): List<ComicImageBinding> {
    val refs = linkedSetOf<ComicImageBinding>()
    val bibleCharsByName = bible?.characters?.associateBy { it.characterName.trim().lowercase(Locale.ROOT) }.orEmpty()
    val bibleScenesByName = bible?.scenes?.associateBy { it.sceneName.trim().lowercase(Locale.ROOT) }.orEmpty()
    val allowedCharacters = normalizedCharacterSelection(selectedCharacterNames)
    val normalizedCharMultiRefs = referenceContext.characterMultiAngleRefs.entries
        .associate { (k, v) -> k.trim().lowercase(Locale.ROOT) to v }
    val normalizedSceneMultiRefs = referenceContext.sceneMultiAngleRefs.entries
        .associate { (k, v) -> k.trim().lowercase(Locale.ROOT) to v }

    if (panel.characterNames.isNotEmpty()) {
        val normalizedCharMap = characterPortraitMap.entries
            .associate { (k, v) -> k.trim().lowercase(Locale.ROOT) to v.trim() }
        for (name in panel.characterNames) {
            val lower = name.trim().lowercase(Locale.ROOT)
            if (lower.isEmpty()) continue
            if (allowedCharacters != null && lower !in allowedCharacters) continue
            val keepBaseWardrobe = panel.director?.suppressesBaseWardrobeFor(name) != true
            val bibleEntry = bibleCharsByName[lower]?.takeIf { it.locked }
            val charWardrobe = panel.director?.effectiveWardrobeStateFor(name).orEmpty()
            val loungeCtx = Regex("卧室|居家|客厅|浴室|睡衣|浴袍|床上|套房|lounge|bedroom|pajama|robe", RegexOption.IGNORE_CASE)
                .containsMatchIn("${panel.sceneName} ${panel.visualPrompt}")
            val bibleRefs = bibleEntry?.preferredReferencePaths(
                wardrobeState = charWardrobe,
                isLoungewearContext = loungeCtx
            ).orEmpty()
            if (bibleRefs.isNotEmpty()) {
                // Locked current outfit/portrait references supersede stale base asset portraits.
                bibleRefs.forEachIndexed { idx, path ->
                    refs += ComicImageBinding.character(path, name, isPrimary = idx == 0, preserveWardrobe = keepBaseWardrobe)
                }
                continue
            }
            val direct = characterPortraitMap[name]?.trim()
            val fallback = normalizedCharMap[lower]
            val resolved = (direct ?: fallback)?.takeIf { it.isNotEmpty() }
            var hasPrimaryChar = false
            if (resolved != null) {
                refs += ComicImageBinding.character(resolved, name, isPrimary = true, preserveWardrobe = keepBaseWardrobe)
                hasPrimaryChar = true
            }
            // Unlocked entries only had a single portrait; keep extra angles after the primary reference.
            normalizedCharMultiRefs[lower].orEmpty().forEach { raw ->
                raw.trim().takeIf { it.isNotEmpty() }?.let {
                    refs += ComicImageBinding.character(it, name, isPrimary = !hasPrimaryChar, preserveWardrobe = keepBaseWardrobe)
                    hasPrimaryChar = true
                }
            }
        }
    }

    val sceneName = panel.sceneName.trim()
    if (sceneName.isNotEmpty()) {
        val lowerScene = sceneName.lowercase(Locale.ROOT)
        val bibleScene = bibleScenesByName[lowerScene]?.takeIf { it.locked }
        val bibleSceneRefs = bibleScene?.allReferencePaths().orEmpty()
        if (bibleSceneRefs.isNotEmpty()) {
            bibleSceneRefs.forEachIndexed { idx, path ->
                refs += ComicImageBinding.scene(path, sceneName, isPrimary = idx == 0)
            }
        } else {
            var hasPrimaryScene = false
            if (sceneReferenceMap.isNotEmpty()) {
                val normalizedSceneMap = sceneReferenceMap.entries
                    .associate { (k, v) -> k.trim().lowercase(Locale.ROOT) to v.trim() }
                val directScene = sceneReferenceMap[panel.sceneName]?.trim()
                    ?: sceneReferenceMap[sceneName]?.trim()
                val fallbackScene = normalizedSceneMap[lowerScene]
                val resolvedScene = (directScene ?: fallbackScene)?.takeIf { it.isNotEmpty() }
                if (resolvedScene != null) {
                    refs += ComicImageBinding.scene(resolvedScene, sceneName, isPrimary = true)
                    hasPrimaryScene = true
                }
            }
            normalizedSceneMultiRefs[lowerScene].orEmpty().forEach { raw ->
                raw.trim().takeIf { it.isNotEmpty() }?.let {
                    refs += ComicImageBinding.scene(it, sceneName, isPrimary = !hasPrimaryScene)
                    hasPrimaryScene = true
                }
            }
        }
    }

    return refs.toList()
}


internal fun applyAppearanceAnchors(
    panel: ComicPanel,
    characterAppearanceAnchors: Map<String, String>,
    bible: ComicBibleState? = null,
    selectedCharacterNames: List<String>? = null,
    sceneConsistencyAnchors: Map<String, String> = emptyMap()
): ComicPanel {
    val filteredPanel = filterPanelCharacters(panel, selectedCharacterNames)
    val normalizedAnchors = characterAppearanceAnchors.entries
        .associate { (k, v) -> k.trim().lowercase(Locale.ROOT) to v.trim() }
    val normalizedSceneAnchors = sceneConsistencyAnchors.entries
        .associate { (k, v) -> k.trim().lowercase(Locale.ROOT) to v.trim() }
    val bibleCharsByName = bible?.characters?.associateBy { it.characterName.trim().lowercase(Locale.ROOT) }.orEmpty()
    val bibleScenesByName = bible?.scenes?.associateBy { it.sceneName.trim().lowercase(Locale.ROOT) }.orEmpty()
    val basePrompt = filteredPanel.visualPrompt.trim()
    val baseLower = basePrompt.lowercase(Locale.ROOT)

    val suppressedByDirector = filteredPanel.director?.suppressedCharacterNames(filteredPanel.characterNames).orEmpty()
    fun stripBaseWardrobeClauses(anchor: String): String {
        return anchor.split(Regex("[，,；;]"))
            .map { it.trim() }
            .filter { part ->
                part.isNotEmpty() && !BASE_WARDROBE_CLAUSE_REGEX.containsMatchIn(part)
            }.joinToString("，")
    }
    val matchedEntries = mutableListOf<String>()
    val seenNames = HashSet<String>()
    for (rawName in filteredPanel.characterNames) {
        val cleanName = rawName.trim()
        if (cleanName.isEmpty()) continue
        val lowerName = cleanName.lowercase(Locale.ROOT)
        if (!seenNames.add(lowerName)) continue
        val suppressWardrobe = filteredPanel.director?.suppressesBaseWardrobeFor(cleanName) == true ||
            suppressedByDirector.any { it.equals(cleanName, ignoreCase = true) }
        val baseAnchorRaw = (characterAppearanceAnchors[rawName]?.trim()
            ?: characterAppearanceAnchors[cleanName]?.trim()
            ?: normalizedAnchors[lowerName])
            ?.takeIf { it.isNotEmpty() }
        val baseAnchor = baseAnchorRaw?.let { if (suppressWardrobe) stripBaseWardrobeClauses(it) else it }
            ?.takeIf { it.isNotEmpty() }
        // A locked bible entry overrides stale base wardrobe/outfit descriptions;
        // when wardrobeState suppresses base wardrobe, omit outfit so cloud models don't reclothe.
        val bibleAnchor = bibleCharsByName[lowerName]?.takeIf { it.locked }
            ?.buildConsistencyAnchor(includeWardrobe = !suppressWardrobe)?.takeIf { it.isNotEmpty() }
        val combinedAnchor = bibleAnchor ?: baseAnchor ?: continue
        if (!baseLower.contains(combinedAnchor.lowercase(Locale.ROOT))) {
            matchedEntries += "$cleanName ($combinedAnchor)"
        }
    }

    val sceneClause = filteredPanel.sceneName.trim().takeIf { it.isNotEmpty() }?.let { sName ->
        val lowerScene = sName.lowercase(Locale.ROOT)
        val baseSceneAnchor = (sceneConsistencyAnchors[sName]?.trim()
            ?: normalizedSceneAnchors[lowerScene])
            ?.takeIf { it.isNotEmpty() }
        val bibleSceneAnchor = bibleScenesByName[lowerScene]?.takeIf { it.locked }
            ?.buildSceneAnchor()?.takeIf { it.isNotEmpty() }
        val combinedSceneAnchor = bibleSceneAnchor ?: baseSceneAnchor
        combinedSceneAnchor?.takeIf { !baseLower.contains(it.lowercase(Locale.ROOT)) }
            ?.let { "$sName ($it)" }
    }

    if (matchedEntries.isEmpty() && sceneClause == null) {
        return filteredPanel
    }

    val clauses = buildList {
        if (basePrompt.isNotEmpty()) add(basePrompt)
        if (matchedEntries.isNotEmpty()) add("Character appearance lock: ${matchedEntries.joinToString("; ")}")
        if (sceneClause != null) add("Scene lock: $sceneClause")
    }
    return filteredPanel.copy(visualPrompt = clauses.joinToString(". "))
}

internal fun sanitizeFileToken(raw: String): String =
    raw.trim()
        .replace(Regex("""[/\\:*?"<>|\s]+"""), "_")
        .replace("..", "_")
        .trim('_')
        .ifBlank { "comic_chapter" }

internal class ReferenceUploadSession(
    private val uploader: (suspend (File) -> String?)?
) {
    private val uploadedUrlCache = ConcurrentHashMap<String, String>()
    private val pathLocks = ConcurrentHashMap<String, Mutex>()

    // Keep one result per binding. Deduplicate only when constructing the final request.
    suspend fun resolveAll(rawPaths: List<String>, expectedDigests: List<String>? = null,
                           verifyTarget: () -> Unit = {}): List<String> {
        if (rawPaths.isEmpty()) return emptyList()
        return rawPaths.mapIndexed { index, raw ->
            currentCoroutineContext().ensureActive()
            resolveSingle(raw, expectedDigests?.get(index), verifyTarget).also {
                check(it.isNotBlank()) { "参考图地址为空" }
            }
        }
    }

    private suspend fun resolveSingle(rawPath: String, expectedDigest: String?, verifyTarget: () -> Unit): String {
        val trimmed = rawPath.trim()
        if (trimmed.isEmpty()) return ""
        if (ComicPipelineMediaHelpers.isRemoteHttpUrl(trimmed) || (uploader == null && expectedDigest == null)) return trimmed

        val file = File(trimmed)
        if (!file.exists() || !file.isFile || file.length() <= 0L) {
            throw IOException("参考图不存在：${file.name}")
        }
        val digest = withContext(Dispatchers.IO) { ComicPublishManifest.sha256Hex(file) }
        check(expectedDigest == null || expectedDigest == digest) { "候选参考图已变更，请重新确认" }
        if (uploader == null) return trimmed
        val pathKey = runCatching { file.canonicalPath }.getOrElse { file.absolutePath }
        val contentKey = "$pathKey#$digest"
        uploadedUrlCache[contentKey]?.let { return it }

        val fileMutex = pathLocks.computeIfAbsent(pathKey) { Mutex() }
        return fileMutex.withLock {
            uploadedUrlCache[contentKey]?.let { return@withLock it }
            currentCoroutineContext().ensureActive()
            verifyTarget()
            val uploadedUrl = uploader.invoke(file)?.trim()
            currentCoroutineContext().ensureActive()
            if (!uploadedUrl.isNullOrBlank() && ComicPipelineMediaHelpers.isRemoteHttpUrl(uploadedUrl)) {
                uploadedUrlCache[contentKey] = uploadedUrl
                uploadedUrl
            } else {
                throw IOException("参考图上传失败：${file.name}，请检查图床配置")
            }
        }
    }
}

internal class ConfiguredGenerator(
    val config: ImageModelConfig, private val generate: PanelImageGenerator
) : ComicPanelImageGenerator, PanelImageGenerator by generate {
    override suspend fun invoke(panel: ComicPanel, artStyle: ComicArtStyle, referenceImagePaths: List<String>,
                                outputFile: File): Result<File> = generate.generatePanelImage(panel, artStyle,
        referenceImagePaths, outputFile, currentCoroutineContext()[ComicRenderSeedElement]?.seed)
}


internal object ComicPipelineMediaHelpers {
    fun buildCreationContextMaps(
        characters: List<CharacterAsset>,
        scenes: List<SceneAsset>,
        selectedCharacterNames: List<String>? = null,
        bible: ComicBibleState? = null
    ): ComicCreationContextMaps {
        val selectedChars = ComicDependencyChainPlanner.filterCharactersForComic(characters, selectedCharacterNames)
        val portraits = linkedMapOf<String, String>()
        val anchors = linkedMapOf<String, String>()
        selectedChars.forEach { character ->
            val cleanName = character.name.trim()
            if (cleanName.isEmpty()) return@forEach
            val refPath = character.referenceImageUrl.trim()
            if (refPath.isNotEmpty()) {
                portraits[cleanName] = refPath
            }
            val anchorParts = listOf(
                character.appearancePrompt.trim(),
                character.wardrobePrompt.trim().takeUnless { character.hasReplacementOutfit() }.orEmpty(),
                character.outfitState.trim()
            ).filter { it.isNotEmpty() }.distinct()
            if (anchorParts.isNotEmpty()) {
                anchors[cleanName] = anchorParts.joinToString("，")
            }
        }
        val sceneRefs = linkedMapOf<String, String>()
        val sceneAnchors = linkedMapOf<String, String>()
        scenes.forEach { scene ->
            val cleanName = scene.name.trim()
            val concept = scene.localImagePath.trim().ifBlank { scene.referenceImageUrl.trim() }
            if (cleanName.isNotEmpty() && concept.isNotEmpty()) {
                sceneRefs[cleanName] = concept
            }
            val sceneAnchorParts = listOf(
                scene.environmentPrompt.trim(),
                scene.lightingStyle.trim()
            ).filter { it.isNotEmpty() }
            if (cleanName.isNotEmpty() && sceneAnchorParts.isNotEmpty()) {
                sceneAnchors[cleanName] = sceneAnchorParts.joinToString("，")
            }
        }
        val base = ComicCreationContextMaps(
            characterPortraitMap = portraits,
            sceneReferenceMap = sceneRefs,
            characterAppearanceAnchors = anchors,
            sceneConsistencyAnchors = sceneAnchors
        )
        return ComicBibleStore.mergeCreationContext(base, bible, selectedCharacterNames)
    }


    fun buildCloudDualCharacterSpatialBinding(
        panel: ComicPanel,
        bindings: List<ComicImageBinding>
    ): String {
        if (panel.characterNames.size < 2 || bindings.isEmpty()) return ""
        val dir = panel.director
        val charA = panel.characterNames[0].trim()
        val charB = panel.characterNames[1].trim()
        val dom = dir?.dominantCharacterName.orEmpty().trim()
        val dominantMatchesB = dom.isNotEmpty() && dom.equals(charB, ignoreCase = true)
        val swapOrder = when (dir?.spatialAnchor) {
            // DOMINANT_RIGHT_RECEPTIVE_LEFT places dominant on the right (secondName).
            "DOMINANT_RIGHT_RECEPTIVE_LEFT" -> !dominantMatchesB
            "DOMINANT_LEFT_RECEPTIVE_RIGHT", "DOMINANT_TOP_RECEPTIVE_BOTTOM" -> dominantMatchesB
            else -> false
        }
        val firstName = if (swapOrder) charB else charA
        val secondName = if (swapOrder) charA else charB
        val thirdName = panel.characterNames.getOrNull(2)?.trim().orEmpty()
        val isVertical = dir?.spatialAnchor == "DOMINANT_TOP_RECEPTIVE_BOTTOM" || dir?.twoShotStaging == "OVER_DOMINANT"
        val posA = if (isVertical) "upper subject" else "left subject"
        val posB = if (isVertical) "lower subject" else "right subject"
        val uniqueBindings = bindings.distinctBy { it.path.trim() }
        fun slotFor(name: String, excluded: Set<Int>): Int? {
            if (name.isEmpty()) return null
            uniqueBindings.forEachIndexed { idx, b ->
                if (idx !in excluded && b.kind == ComicReferenceKind.CHARACTER &&
                    (b.subject.equals(name, ignoreCase = true) || b.purpose.contains(name, ignoreCase = true))) {
                    return idx
                }
            }
            return null
        }
        val used = mutableSetOf<Int>()
        val idxA = slotFor(firstName, used)?.also { used += it }
        val idxB = slotFor(secondName, used)?.also { used += it }
        val idxC = if (thirdName.isNotEmpty()) slotFor(thirdName, used)?.also { used += it } else null
        fun wardrobeHint(name: String): String {
            val st = dir?.effectiveWardrobeStateFor(name).orEmpty().ifBlank { dir?.wardrobeState.orEmpty() }
            return st.takeIf { it.isNotBlank() && it != "NEAT" }?.let { " (wardrobe state: $it)" }.orEmpty()
        }
        val parts = buildList {
            if (idxA != null) add("image ${idxA + 1} -> $posA $firstName${wardrobeHint(firstName)}")
            if (idxB != null) add("image ${idxB + 1} -> $posB $secondName${wardrobeHint(secondName)}")
            if (idxC != null) add("image ${idxC + 1} -> background/third subject $thirdName${wardrobeHint(thirdName)}")
        }
        if (parts.isEmpty()) return ""
        return "Spatial identity lock: ${parts.joinToString("; ")}, keep faces, hair colors, and wardrobe states strictly separate"
    }

    /** 按圣经与生图后端上限执行参考图去重、优先级排序与预算裁剪，并在裁掉场景/道具或角色辅图时记录告警。 */
    internal fun applyPipelineReferenceBudget(
        rawBindings: List<ComicImageBinding>,
        bible: ComicBibleState?,
        config: ImageModelConfig?
    ): List<ComicImageBinding> {
        val result = rawBindings.applyReferenceBudget(pipelineReferenceLimit(bible, config))
        val droppedContext = result.droppedBindings.filter {
            it.kind == ComicReferenceKind.SCENE ||
                it.kind == ComicReferenceKind.PROP ||
                it.kind == ComicReferenceKind.CHARACTER
        }
        if (droppedContext.isNotEmpty()) {
            val labels = droppedContext.joinToString(", ") { "${it.kind.name}:${it.subject.ifBlank { it.path.substringAfterLast('/') }}" }
            java.util.logging.Logger.getLogger("ComicGenerationPipeline")
                .warning("参考图预算上限 ${result.limit} 张，已裁掉参考图：$labels")
        }
        return result.bindings
    }

    internal fun pipelineReferenceLimit(bible: ComicBibleState?, config: ImageModelConfig?): Int {
        val bibleLimit = bible?.effectiveMaxReferenceImages() ?: ComicBibleState.DEFAULT_MAX_REFERENCE_IMAGES
        val base = if (config != null && config.providerType != ImageProviderType.LOCAL_KEYFRAME) {
            minOf(bibleLimit, config.effectiveReferenceLimit())
        } else bibleLimit
        return if (config != null) modelAwareReferenceLimit(base, config.modelName, config.modelFamily) else base
    }

    internal fun checkRemoteProvider(config: ImageModelConfig) {
        check(config.providerType != ImageProviderType.LOCAL_KEYFRAME && config.isReadyForRemote()) {
            if (config.providerType == ImageProviderType.COMFYUI) {
                "ComfyUI 地址无效，请在模型中心填写 http:// 或 https:// 服务地址"
            } else {
                "请配置远程生图模型和密钥，本地占位图无法作为漫画成品"
            }
        }
    }

    fun isRemoteHttpUrl(value: String): Boolean =
        value.startsWith("https://", ignoreCase = true) ||
            value.startsWith("http://", ignoreCase = true)

    /**
     * 将项目现有的 [ImageGenerationService] 适配为 [ComicPanelImageGenerator]，
     * 方便生产环境一键注入，同时保持管线核心逻辑与网络层解耦。
     */
    fun createImageServicePanelGenerator(
        imageGenerationService: ImageGenerationService,
        imageConfig: ImageModelConfig,
        referenceImageUploader: (suspend (File) -> String?)? = null,
        seed: Long? = null
    ): ComicPanelImageGenerator {
        val uploadSession = ReferenceUploadSession(referenceImageUploader)
        return ConfiguredGenerator(imageConfig, PanelImageGenerator { panel, artStyle, referenceImagePaths, outputFile, requested ->
            val effectiveSeed = requested ?: seed ?: panel.seed
            generateViaImageService(
                imageGenerationService = imageGenerationService,
                imageConfig = imageConfig,
                uploadSession = uploadSession,
                panel = panel,
                artStyle = artStyle,
                referenceImagePaths = referenceImagePaths,
                outputFile = outputFile,
                seed = effectiveSeed
            )
        })
    }

    /**
     * 将 [ImageGenerationService] 适配为显式支持 [seed] 参数的 [PanelImageGenerator]。
     */
    fun createSeededImageServicePanelGenerator(
        imageGenerationService: ImageGenerationService,
        imageConfig: ImageModelConfig,
        referenceImageUploader: (suspend (File) -> String?)? = null
    ): PanelImageGenerator {
        val uploadSession = ReferenceUploadSession(referenceImageUploader)
        return ConfiguredGenerator(imageConfig, PanelImageGenerator { panel, artStyle, referenceImagePaths, outputFile, seed ->
            val effectiveSeed = seed ?: currentCoroutineContext()[ComicRenderSeedElement]?.seed ?: panel.seed
            generateViaImageService(
                imageGenerationService = imageGenerationService,
                imageConfig = imageConfig,
                uploadSession = uploadSession,
                panel = panel,
                artStyle = artStyle,
                referenceImagePaths = referenceImagePaths,
                outputFile = outputFile,
                seed = effectiveSeed
            )
        })
    }

    private suspend fun generateViaImageService(
        imageGenerationService: ImageGenerationService,
        imageConfig: ImageModelConfig,
        uploadSession: ReferenceUploadSession,
        panel: ComicPanel,
        artStyle: ComicArtStyle,
        referenceImagePaths: List<String>,
        outputFile: File,
        seed: Long?
    ): Result<File> {
        val dir = outputFile.absoluteFile.parentFile!!
        val temp = File(dir, "comic_${UUID.randomUUID()}.png")
        return try {
            val effective = currentCoroutineContext()[ComicImageRoute]?.config ?: imageConfig
            checkRemoteProvider(effective)
            val useLocalAssets = effective.usesLocalAssetUpload()
            val isComfyUi = effective.providerType == ImageProviderType.COMFYUI
            val regionEdit = currentCoroutineContext()[ComicRegionEditElement]
            val order = currentCoroutineContext()[ComicReferenceOrder]
            val extraDirectorNeg = currentCoroutineContext()[ComicDirectorNegativeElement]?.extraNegative.orEmpty()
            val baseNegative = artStyle.effectiveNegativePrompt(panel)
            val negative = if (extraDirectorNeg.isBlank()) baseNegative
                else com.huangguo.drama.data.remote.PromptCompiler.mergeNegativeTokens(baseNegative, extraDirectorNeg)
            val aspectRatio = mapPanelAspectToRatio(panel.aspect)
            val stagingService = imageGenerationService.forComicStaging(dir)
            val comfyContext = if (isComfyUi) {
                val dirSnap = panel.director
                val charBindings = order?.bindings.orEmpty().filter { it.kind == com.huangguo.drama.comic.ComicReferenceKind.CHARACTER }
                val isDualChars = panel.characterNames.size >= 2
                val regMode = if (isDualChars) {
                    when (dirSnap?.spatialAnchor) {
                        "DOMINANT_TOP_RECEPTIVE_BOTTOM" -> com.huangguo.drama.domain.model.ComfyUiRegionalMode.TOP_BOTTOM
                        else -> if (dirSnap?.twoShotStaging == "OVER_DOMINANT") {
                            com.huangguo.drama.domain.model.ComfyUiRegionalMode.TOP_BOTTOM
                        } else {
                            com.huangguo.drama.domain.model.ComfyUiRegionalMode.LEFT_RIGHT
                        }
                    }
                } else null
                val charANameRaw = panel.characterNames.getOrNull(0).orEmpty()
                val charBNameRaw = panel.characterNames.getOrNull(1).orEmpty()
                val swapDominantOrder = isDualChars && (
                    dirSnap?.spatialAnchor == "DOMINANT_RIGHT_RECEPTIVE_LEFT" ||
                        (dirSnap?.spatialAnchor == "DOMINANT_LEFT_RECEPTIVE_RIGHT" &&
                            dirSnap.dominantCharacterName.isNotBlank() &&
                            dirSnap.dominantCharacterName.equals(charBNameRaw, ignoreCase = true))
                )
                val charAName = if (swapDominantOrder) charBNameRaw else charANameRaw
                val charBName = if (swapDominantOrder) charANameRaw else charBNameRaw
                fun resolveCharBindingPath(name: String, exclude: String?, fallbackIdx: Int): String? {
                    if (name.isNotBlank()) {
                        charBindings.firstOrNull {
                            it.path != exclude && it.purpose.contains(name, ignoreCase = true)
                        }?.let { return it.path }
                    }
                    return charBindings.filter { it.path != exclude }.getOrNull(fallbackIdx)?.path
                }
                val regImgA = if (isDualChars) resolveCharBindingPath(charAName, null, 0) else null
                val regImgB = if (isDualChars) resolveCharBindingPath(charBName, regImgA, 0) else null
                val charAWardrobe = dirSnap?.characterWardrobeStates?.get(charAName).orEmpty().ifBlank { dirSnap?.wardrobeState.orEmpty() }
                val charBWardrobe = dirSnap?.characterWardrobeStates?.get(charBName).orEmpty().ifBlank { dirSnap?.wardrobeState.orEmpty() }
                val microHint = dirSnap?.microExpression?.takeIf { it.isNotBlank() && it != "NONE" }?.lowercase()?.replace('_', ' ').orEmpty()
                val posALabel = if (regMode == com.huangguo.drama.domain.model.ComfyUiRegionalMode.TOP_BOTTOM) "upper subject" else "left subject"
                val posBLabel = if (regMode == com.huangguo.drama.domain.model.ComfyUiRegionalMode.TOP_BOTTOM) "lower subject" else "right subject"
                val regAPrompt = if (isDualChars) {
                    listOf(
                        charAName,
                        charAWardrobe.takeIf { it.isNotBlank() && it != "NEAT" }?.lowercase()?.replace('_', ' ').orEmpty(),
                        microHint,
                        posALabel
                    ).filter { it.isNotBlank() }.joinToString(", ")
                } else ""
                val regBPrompt = if (isDualChars) {
                    listOf(
                        charBName,
                        charBWardrobe.takeIf { it.isNotBlank() && it != "NEAT" }?.lowercase()?.replace('_', ' ').orEmpty(),
                        panel.eyeLine.danbooruTags,
                        posBLabel
                    ).filter { it.isNotBlank() }.joinToString(", ")
                } else ""
                val structuredPos = buildList {
                    panel.actionBeat.danbooruTags.takeIf(String::isNotBlank)?.let(::add)
                    panel.eyeLine.danbooruTags.takeIf(String::isNotBlank)?.let(::add)
                    dirSnap?.twoShotStaging?.takeIf { it.isNotBlank() && it != "NONE" }?.let { st ->
                        when (st) {
                            "OVER_DOMINANT" -> add("leaning over, pinning down")
                            "WALL_PIN" -> add("kabedon, against wall")
                            "BACK_HUG" -> add("hug from behind")
                            "FACE_TO_FACE_CLOSE" -> add("close faces, intense eye contact")
                        }
                    }
                    val isDetailInsert = dirSnap?.shotAngle?.equals("DETAIL_INSERT", ignoreCase = true) == true ||
                        (dirSnap?.detailInsertFocus?.isNotBlank() == true && dirSnap.detailInsertFocus != "NONE")
                    if (!isDetailInsert) dirSnap?.wardrobeState?.takeIf { it.isNotBlank() && it != "NEAT" }?.let { ws ->
                        when (ws) {
                            "SLIGHTLY_LOOSE" -> add("open collar, slightly disheveled clothes")
                            "DISHEVELED_FLUSHED" -> add("disheveled clothes, blush, messy hair")
                            "HEAVY_TENSION" -> add("messy damp hair, sweat, heavy breathing")
                            "OUTERWEAR_REMOVED" -> add("jacket removed, inner shirt only")
                            "INNERWEAR_HALF_OFF" -> add("partially undressed, strap slip, bare shoulders")
                            "FULLY_UNDRESSED_DRAPED" -> add("undressed, covered by blanket, bare shoulders")
                            "FULLY_UNDRESSED" -> add("nude, nipples, undressed, bare shoulders, natural skin texture")
                        }
                    }
                    if (!com.huangguo.drama.data.remote.PromptCompiler.hasExplicitExpressionCue(panel.visualPrompt)) dirSnap?.microExpression?.takeIf { it.isNotBlank() && it != "NONE" }?.let { me ->
                        when (me) {
                            "RESTRAINED_BLUSH" -> add("blush, parted lips")
                            "WATERY_UNFOCUSED" -> add("watery eyes, half-closed eyes")
                            "BITING_LIP_TENSE" -> add("biting own lip, tense expression")
                            "SWEAT_FLUSHED_BREATH" -> add("sweat, flushed face, heavy breathing")
                            "AFTERGLOW_SOFT" -> add("afterglow, soft smile, relaxed posture")
                        }
                    }
                }
                val structuredNeg = buildList {
                    val isDetailInsertNeg = dirSnap?.shotAngle?.equals("DETAIL_INSERT", ignoreCase = true) == true ||
                        (dirSnap?.detailInsertFocus?.isNotBlank() == true && dirSnap.detailInsertFocus != "NONE")
                    if (!isDetailInsertNeg && dirSnap?.wardrobeState in setOf("INNERWEAR_HALF_OFF", "FULLY_UNDRESSED_DRAPED", "FULLY_UNDRESSED")) {
                        add("fully clothed")
                        add("suit jacket")
                        add("buttoned shirt")
                    } else if (dirSnap?.wardrobeState == "OUTERWEAR_REMOVED") {
                        add("suit jacket")
                        add("overcoat")
                    }
                    if (isDualChars) {
                        add("face swap")
                        add("swapped hair color")
                    }
                }
                ComfyUiPanelContext(
                    panelIndex = panel.panelIndex,
                    characterNames = panel.characterNames,
                    bindings = order?.bindings.orEmpty(),
                    filenamePrefix = "huangguo_${panel.id.replace(Regex("[^A-Za-z0-9._-]"), "_").trim('_').ifBlank { "panel" }.take(24)}",
                    styleSnapshot = panel.drawnStyle,
                    regionalSubjectAPrompt = regAPrompt,
                    regionalSubjectBPrompt = regBPrompt,
                    regionalModeOverride = regMode,
                    regionalCharacterAImagePath = regImgA,
                    regionalCharacterBImagePath = regImgB,
                    structuredDirectorTags = structuredPos,
                    structuredDirectorNegatives = structuredNeg,
                    wardrobeState = dirSnap?.wardrobeState.orEmpty()
                )
            } else null
            val generated = if (regionEdit != null) {
                val originalFile = regionEdit.originalImageFile?.takeIf { it.isFile && it.length() > 0L }
                val maskFile = regionEdit.maskFile?.takeIf { it.isFile && it.length() > 0L }
                val uploadsBlocked = regionEdit.referenceUploadFailed
                val originalRefUrl = if (useLocalAssets) {
                    originalFile?.absolutePath.orEmpty()
                } else {
                    regionEdit.originalReferenceUrl.takeIf(::isRemoteHttpUrl)
                        ?: if (uploadsBlocked) "" else originalFile?.let { file ->
                            try {
                                uploadSession.resolveAll(listOf(file.absolutePath)).firstOrNull { isRemoteHttpUrl(it) }
                            } catch (error: Exception) {
                                error.rethrowComicStop()
                                null
                            }
                        }.orEmpty()
                }
                val maskRefUrl = if (useLocalAssets) {
                    regionEdit.referenceMaskFile?.absolutePath
                } else {
                    regionEdit.maskReferenceUrl?.takeIf(::isRemoteHttpUrl)
                        ?: if (uploadsBlocked) null else regionEdit.referenceMaskFile?.let { file ->
                            try {
                                uploadSession.resolveAll(listOf(file.absolutePath)).firstOrNull { isRemoteHttpUrl(it) }
                            } catch (error: Exception) {
                                error.rethrowComicStop()
                                null
                            }
                        }
                }
                // Native mask editing uses local files directly; reference URLs are only needed for fallback redraw.
                val resolvedRefs = if (useLocalAssets) {
                    referenceImagePaths
                } else try {
                    if (uploadsBlocked) emptyList()
                    else uploadSession.resolveAll(referenceImagePaths).filter(::isRemoteHttpUrl)
                } catch (error: Exception) {
                    error.rethrowComicStop()
                    emptyList()
                }
                suspend fun runEdit() = stagingService.editPanelRegion(
                    config = effective,
                    originalReferenceUrl = originalRefUrl,
                    maskReferenceUrl = maskRefUrl,
                    editInstruction = regionEdit.instruction,
                    outputName = temp.name,
                    aspectRatio = aspectRatio,
                    seed = seed,
                    negativePrompt = negative,
                    originalImageFile = originalFile,
                    maskImageFile = maskFile,
                    referenceImageUrls = resolvedRefs,
                    referenceInstructions = if (!isComfyUi && resolvedRefs.size == referenceImagePaths.size)
                        order?.directions(resolvedRefs, maskRefUrl.takeIf {
                            useLocalAssets && !effective.usesReferenceMask() && maskFile != null
                        }).orEmpty() else emptyList(),
                    referenceFallbackBlockedReason = if (!useLocalAssets && (regionEdit.referenceUploadFailed ||
                        resolvedRefs.size != referenceImagePaths.size ||
                        (regionEdit.referenceMaskFile != null && (maskRefUrl == null || maskRefUrl == originalRefUrl)))) {
                        "参考图上传失败，未执行参考重绘，请检查图床配置"
                    } else null
                )
                val safetyTierEdit = currentCoroutineContext()[ComicCloudSafetyElement]?.tier
                val forceHeadEdit = currentCoroutineContext()[ComicForceHeadOnlyRefKey] != null
                val cloudEditCtx = if (effective.providerType == ImageProviderType.OPENAI_COMPAT) {
                    CloudImagePanelContext(
                        wardrobeState = panel.director?.wardrobeState.orEmpty(),
                        characterWardrobeStates = panel.director?.characterWardrobeStates.orEmpty(),
                        bindings = order?.bindings.orEmpty(),
                        cloudSafetyTier = safetyTierEdit,
                        compactPromptForNl = isNaturalLanguageCloudModel(effective.modelName, effective.modelFamily),
                        modelFamily = effective.modelFamily,
                        forceHeadOnlyRef = forceHeadEdit,
                        headOnlyCharacterNames = SceneStateTracker.resolveHeadOnlyCharacters(panel)
                    )
                } else null
                val mergedEditCtx: kotlin.coroutines.CoroutineContext = when {
                    comfyContext != null && cloudEditCtx != null -> comfyContext + cloudEditCtx
                    comfyContext != null -> comfyContext
                    cloudEditCtx != null -> cloudEditCtx
                    else -> kotlin.coroutines.EmptyCoroutineContext
                }
                val regionResult = if (mergedEditCtx !== kotlin.coroutines.EmptyCoroutineContext) withContext(mergedEditCtx) { runEdit() } else runEdit()
                val mode = if (regionResult.editMode.equals(ComicRegionEditMode.MASK_NATIVE.name, ignoreCase = true)) {
                    ComicRegionEditMode.MASK_NATIVE
                } else {
                    ComicRegionEditMode.REFERENCE_REDRAW
                }
                val ratio = maskFile?.let { ComicRegionMaskCompositor.maskSelectionRatio(it) } ?: 0f
                val fallbackMessage = when {
                    regionResult.fullFrameRefinement -> "未检测到有效涂抹选区，已按整图重绘处理"
                    mode == ComicRegionEditMode.MASK_NATIVE && regionResult.compositeApplied ->
                        "蒙版原生编辑完成，已按蒙版在本地保留选区外像素"
                    mode == ComicRegionEditMode.MASK_NATIVE -> "蒙版原生编辑完成，但未保留选区外像素"
                    regionResult.compositeApplied -> "参考重绘完成，已按蒙版在本地合成保留选区外像素"
                    else -> "参考重绘完成，但未保留选区外像素"
                }
                regionEdit.report = ComicRegionEditReport(
                    mode = mode,
                    maskNativeSupported = mode == ComicRegionEditMode.MASK_NATIVE && regionResult.maskApplied,
                    compositeApplied = regionResult.compositeApplied,
                    outsideMaskPreserved = regionResult.outsideMaskPreserved,
                    fullFrameRefinement = regionResult.fullFrameRefinement,
                    maskedPixelRatio = ratio,
                    message = regionResult.editNotice.ifBlank { fallbackMessage },
                    succeeded = true
                )
                regionResult
            } else {
                val resolvedRefs = if (useLocalAssets) {
                    referenceImagePaths
                } else {
                    uploadSession.resolveAll(referenceImagePaths).also { uploaded ->
                        check(uploaded.all(::isRemoteHttpUrl)) { "参考图未上传，请检查图床配置" }
                    }
                }
                // 从未编号的底稿按最终槽位生成一次指令，包含 ComfyUI 本地参考图。
                val basePromptPanel = order?.annotated(resolvedRefs) ?: panel
                val alignedBindings = order?.let { refOrder ->
                    if (resolvedRefs.size == refOrder.distinct.size && refOrder.bindings.size == refOrder.slots.size) {
                        val slotToFinal = refOrder.distinct.zip(resolvedRefs).toMap()
                        refOrder.bindings.mapIndexed { idx, binding ->
                            val mapped = slotToFinal[refOrder.slots[idx]]?.trim().orEmpty()
                            if (mapped.isNotEmpty()) binding.copy(path = mapped) else binding
                        }
                    } else refOrder.bindings
                }.orEmpty()
                val dualCloudLock = if (!isComfyUi && effective.providerType == ImageProviderType.OPENAI_COMPAT) {
                    buildCloudDualCharacterSpatialBinding(basePromptPanel, alignedBindings)
                } else ""
                val promptPanel = if (dualCloudLock.isNotEmpty()) {
                    basePromptPanel.copy(visualPrompt = "${basePromptPanel.visualPrompt}. $dualCloudLock")
                } else {
                    basePromptPanel
                }
                val suppressComposite = promptPanel.compositeLayout != null &&
                    promptPanel.compositeLayout != com.huangguo.drama.domain.model.WebtoonCompositeLayout.NONE &&
                    promptPanel.secondaryImagePath.isBlank()
                val safetyTier = currentCoroutineContext()[ComicCloudSafetyElement]?.tier
                val forceHead = currentCoroutineContext()[ComicForceHeadOnlyRefKey] != null
                val cloudContext = if (effective.providerType == ImageProviderType.OPENAI_COMPAT) {
                    CloudImagePanelContext(
                        wardrobeState = promptPanel.director?.wardrobeState.orEmpty(),
                        characterWardrobeStates = promptPanel.director?.characterWardrobeStates.orEmpty(),
                        bindings = order?.bindings.orEmpty(),
                        cloudSafetyTier = safetyTier,
                        compactPromptForNl = isNaturalLanguageCloudModel(effective.modelName, effective.modelFamily),
                        modelFamily = effective.modelFamily,
                        forceHeadOnlyRef = forceHead,
                        headOnlyCharacterNames = SceneStateTracker.resolveHeadOnlyCharacters(promptPanel)
                    )
                } else null
                val mergedCtx: kotlin.coroutines.CoroutineContext = when {
                    comfyContext != null && cloudContext != null -> comfyContext + cloudContext
                    comfyContext != null -> comfyContext
                    cloudContext != null -> cloudContext
                    else -> kotlin.coroutines.EmptyCoroutineContext
                }
                suspend fun runGen() = stagingService.generateKeyframe(
                    config = effective,
                    prompt = artStyle.compilePanelPrompt(promptPanel, suppressCompositeDirective = suppressComposite),
                    shotLabel = "漫画格 #${panel.panelIndex + 1}",
                    outputName = temp.name,
                    referenceImageUrls = resolvedRefs,
                    aspectRatio = aspectRatio,
                    seed = seed,
                    negativePrompt = negative
                )
                if (mergedCtx !== kotlin.coroutines.EmptyCoroutineContext) withContext(mergedCtx) { runGen() } else runGen()
            }
            check(generated.usedRemote && generated.localFile == temp) { "本地占位图不可作为漫画成品" }
            moveFileAtomically(temp, outputFile)
            Result.success(outputFile)
        } catch (t: Exception) {
            t.rethrowComicStop()
            Result.failure(t)
        } finally {
            temp.delete()
        }
    }

    fun mapPanelAspectToRatio(aspect: ComicPanelAspect): String = when (aspect) {
        ComicPanelAspect.WIDE_16_9 -> "16:9"
        ComicPanelAspect.ULTRAWIDE_21_9 -> "21:9"
        ComicPanelAspect.STANDARD_4_3 -> "4:3"
        ComicPanelAspect.SQUARE_1_1 -> "1:1"
        ComicPanelAspect.PORTRAIT_3_4 -> "3:4"
        ComicPanelAspect.PORTRAIT_4_5 -> "4:5"
        ComicPanelAspect.TALL_9_16 -> "9:16"
        ComicPanelAspect.TALL_1_2 -> "1:2"
        ComicPanelAspect.TALL_9_21 -> "9:21"
        ComicPanelAspect.PORTRAIT_2_3 -> "2:3"
    }
}
