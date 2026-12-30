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

typealias ComicPanelImageGenerator = suspend (
    panel: ComicPanel,
    artStyle: ComicArtStyle,
    referenceImagePaths: List<String>,
    outputFile: File
) -> Result<File>

/**
 * 支持透传固定随机种子 [seed] 的漫画分格出图器接口。
 * 保持与传统 4 参 [ComicPanelImageGenerator] 完全向后兼容。
 */
fun interface PanelImageGenerator {
    suspend fun generatePanelImage(
        panel: ComicPanel,
        artStyle: ComicArtStyle,
        referenceImagePaths: List<String>,
        outputFile: File,
        seed: Long?
    ): Result<File>
}

/**
 * 多章节合集（单行本）导出结果。
 */
data class OmnibusExportResult(
    val projectId: String,
    val omnibusTitle: String,
    val chapterIds: List<String>,
    val totalPageCount: Int,
    val exportedPdfPath: String = "",
    val exportedCbzPath: String = "",
    val sourceImagePaths: List<String> = emptyList()
)

/**
 * 生图参考上下文：圣经锁定条目之外的基础素材多角度参考与固定种子。
 * 管线自身会从磁盘重新加载圣经，因此这里只补圣经未覆盖（或未锁定）的那部分上下文。
 */
data class ComicRenderReferenceContext(
    val characterMultiAngleRefs: Map<String, List<String>> = emptyMap(),
    val sceneMultiAngleRefs: Map<String, List<String>> = emptyMap(),
    val characterSeedMap: Map<String, Long> = emptyMap(),
    val seriesSeed: Long? = null
) {
    companion object {
        val EMPTY = ComicRenderReferenceContext()

        fun from(maps: ComicCreationContextMaps): ComicRenderReferenceContext = ComicRenderReferenceContext(
            characterMultiAngleRefs = maps.characterMultiAngleRefs,
            sceneMultiAngleRefs = maps.sceneMultiAngleRefs,
            characterSeedMap = maps.characterSeedMap,
            seriesSeed = maps.seriesSeed
        )
    }
}

private class ComicRenderSeedElement(val seed: Long) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<ComicRenderSeedElement>
}

private class ComicImageRoute(val config: ImageModelConfig) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<ComicImageRoute>
}

private class ComicDirectorNegativeElement(val extraNegative: String) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<ComicDirectorNegativeElement>
}

private val BASE_WARDROBE_CLAUSE_REGEX = Regex(
    """^(?:当前造型|服装|衣装|着装|衣着|服饰|穿着|outfit|wardrobe|wearing|costume)\b|身穿|穿着|套着|西装|衬衫|外套|大衣|礼服|长裙|短裙|连衣裙|风衣|马甲|领带|牛仔裤|西裤|suit|blazer|shirt|jacket|coat|dress|skirt|hoodie|sweater""",
    RegexOption.IGNORE_CASE
)

private object ComicForceHeadOnlyRefKey : CoroutineContext.Key<ComicForceHeadOnlyRefElement>
private object ComicForceHeadOnlyRefElement : AbstractCoroutineContextElement(ComicForceHeadOnlyRefKey)

private class ComicCloudSafetyElement(val tier: WebtoonCloudSafetyTier) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<ComicCloudSafetyElement>
}

private fun Float.finiteOrDefault(default: Float): Float = if (isFinite()) this else default

internal fun comfyRenderSignature(config: com.huangguo.drama.domain.model.ComfyUiConfig): String {
    // Exclude non-render fields (poll timing, cost, display name, budget) so tweaks don't invalidate paid checkpoints.
    val normalized = config.copy(
        workflowName = "",
        cfg = config.cfg.finiteOrDefault(6.5f),
        loras = config.loras.map {
            it.copy(
                modelWeight = it.modelWeight.finiteOrDefault(0.8f),
                clipWeight = it.clipWeight.finiteOrDefault(0.8f)
            )
        },
        controlNet = config.controlNet.copy(
            strength = config.controlNet.strength.finiteOrDefault(0.65f),
            startPercent = config.controlNet.startPercent.finiteOrDefault(0f),
            endPercent = config.controlNet.endPercent.finiteOrDefault(0.8f)
        ),
        ipAdapter = config.ipAdapter.copy(
            weight = config.ipAdapter.weight.finiteOrDefault(0.7f),
            startAt = config.ipAdapter.startAt.finiteOrDefault(0f),
            endAt = config.ipAdapter.endAt.finiteOrDefault(1f),
            styleWeight = config.ipAdapter.styleWeight.finiteOrDefault(0.65f),
            styleStartAt = config.ipAdapter.styleStartAt.finiteOrDefault(0f),
            styleEndAt = config.ipAdapter.styleEndAt.finiteOrDefault(0.85f),
            identityWeight = config.ipAdapter.identityWeight.finiteOrDefault(0.75f),
            identityStartAt = config.ipAdapter.identityStartAt.finiteOrDefault(0f),
            identityEndAt = config.ipAdapter.identityEndAt.finiteOrDefault(1f)
        ),
        hiresFix = config.hiresFix.copy(
            scale = config.hiresFix.scale.finiteOrDefault(1.5f),
            denoise = config.hiresFix.denoise.finiteOrDefault(0.4f)
        ),
        pollIntervalMs = 0L,
        maxPollAttempts = 0,
        costPerCallCny = 0.0,
        referenceBudget = 0
    )
    return Json.encodeToString(normalized)
}

private fun referenceRequestKey(digests: List<String>, bindings: List<ComicImageBinding>, config: ImageModelConfig?): String {
    val content = Json.encodeToString(digests)
    val comfyWire = if (config?.providerType == ImageProviderType.COMFYUI) {
        comfyRenderSignature(config.comfyUi)
    } else ""
    // Preserve the previous no-reference checkpoint key across upgrades.
    if (bindings.isEmpty() && comfyWire.isEmpty()) return content
    val wire = when {
        config?.providerType == ImageProviderType.COMFYUI -> "comfy:$comfyWire"
        config?.usesLocalAssetUpload() == true -> "edits-direct"
        config?.providerType == ImageProviderType.OPENAI_COMPAT && config.useImageArray &&
            bindings.size > 1 -> "image-array"
        else -> "default"
    }
    return comicRequestDigest(content, Json.encodeToString(bindings.map { it.purpose }), wire)
}

/** A second uploader can collapse multiple local inputs into one URL. */
private class ComicReferenceOrder(
    val panel: ComicPanel,
    val bindings: List<ComicImageBinding>,
    val slots: List<String>
) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<ComicReferenceOrder>
    val distinct = slots.distinct()
    fun directions(uploaded: List<String>, separateMask: String? = null): List<String> {
        require(uploaded.size == distinct.size) { "参考图上传数量不符" }
        val finalUrls = distinct.zip(uploaded).toMap()
        val keep = slots.indices.filterNot { finalUrls[slots[it]] == separateMask }
        return keep.map { bindings[it] }.numberedInstructions(keep.map { finalUrls.getValue(slots[it]) })
    }
    fun annotated(uploaded: List<String>): ComicPanel = panel.copy(
        visualPrompt = (directions(uploaded) + panel.visualPrompt).joinToString(". ")
    )
}

private class ComicRegionEditElement(
    val originalImageFile: File?,
    val maskFile: File?,
    val referenceMaskFile: File?,
    val instruction: String,
    val regionSummary: String
) : AbstractCoroutineContextElement(Key) {
    @Volatile
    var report: ComicRegionEditReport? = null

    @Volatile
    var referenceUploadFailed: Boolean = false

    @Volatile
    var originalReferenceUrl: String = ""

    @Volatile
    var maskReferenceUrl: String? = null

    companion object Key : CoroutineContext.Key<ComicRegionEditElement>
}

typealias ComicBudgetCheck = suspend (projectId: String, amountCny: Double, stage: String) -> Unit
typealias ComicCostRecorder = suspend (ActualCostLedgerEntry) -> Unit

internal fun fallbackImageCallCostCny(config: ImageModelConfig): Double {
    if (config.providerType == ImageProviderType.COMFYUI) {
        return config.comfyUi.sanitizedCostPerCallCny()
    }
    return if (config.apiKey.isNotBlank()) {
        ProductionCostEstimator.imagePricePerCallCny(config)
    } else {
        ProductionCostEstimator.imagePricePerCallCny(config.providerType)
    }
}

/**
 * 分格级模型覆盖：跨模型家族（如从 gpt-image-2.6-sunburst 切到 agnes-image-2.5-flash）时，
 * 自动剥离 OpenAI 专属参数（quality / outputFormat / inputFidelity），避免跨引擎 HTTP 400 拒收。
 */
private suspend fun DramaRepository.resolvePanelImageConfig(base: ImageModelConfig, modelOverride: String): ImageModelConfig =
    runCatching { resolveImageConfigForPanelOverride(modelOverride, base) }.getOrDefault(applyPanelModelOverride(base, modelOverride))

internal fun applyPanelModelOverride(base: ImageModelConfig, modelOverride: String): ImageModelConfig {
    val ov = modelOverride.trim()
    if (ov.isEmpty() || base.providerType != ImageProviderType.OPENAI_COMPAT) return base
    val changedModel = !ov.equals(base.modelName.trim(), ignoreCase = true)
    val nextFamily = if (changedModel) com.huangguo.drama.domain.model.ImageModelFamily.AUTO else base.modelFamily
    val next = base.copy(modelName = ov, modelFamily = nextFamily)
    val leavingGptImage = base.gptImageGeneration() != null && next.gptImageGeneration() == null
    return if (leavingGptImage) {
        next.copy(quality = "", outputFormat = "", inputFidelity = "")
    } else {
        next
    }
}

data class ComicRenderOptions(
    val includeCoverPage: Boolean = false,
    val authorWatermark: String = "",
    val maxStripHeightPx: Int = 8192,
    val compressionFormat: Bitmap.CompressFormat = Bitmap.CompressFormat.PNG,
    val compressionQuality: Int = 100,
    val exportWidthPx: Int? = null,
    val panelTransitions: Map<Int, SceneTransitionType> = emptyMap(),
    val forceSrgb: Boolean = false,
    val maxSliceBytes: Long = 0L
) {
    internal fun cacheKey(): String {
        val base = "v3|$includeCoverPage|$maxStripHeightPx|${compressionFormat.name}|$compressionQuality|$exportWidthPx|$authorWatermark"
        val key = if (panelTransitions.isEmpty() && !forceSrgb && maxSliceBytes <= 0L) base else {
            val trans = panelTransitions.entries.sortedBy { it.key }.joinToString(",") { "${it.key}:${it.value.name}" }
            val bytesSuffix = if (maxSliceBytes > 0L) "|maxBytes=$maxSliceBytes" else ""
            "$base|srgb=$forceSrgb|tr=$trans$bytesSuffix"
        }
        return UUID.nameUUIDFromBytes(key.toByteArray(Charsets.UTF_8)).toString()
    }
}

/**
 * 端到端「小说生成漫画」编排管线：
 * 1. [adaptChapter]: LLM 分镜改编（失败或无 Key 自动降级到本地拆格器）并落盘。
 * 2. [renderChapterPanels]: 断点续跑 + 受控并发逐格出图、参考图上传桥接、角色外貌锚定、失败重试、质检自愈与取消回滚。
 * 3. [regenerateSinglePanel]: 单格定向重绘（递增 revision，支持 prompt 覆写并保留外貌锚定）。
 * 4. [composeAndExportChapter]: 合成条漫长图/页漫分页并按需导出 PDF / CBZ。
 * 5. [composeOmnibusExport]: 跨章节按序汇总已渲染页面/长图并导出合集 PDF / CBZ。
 */
class ComicGenerationPipeline(
    private val comicStore: ComicBookStore,
    private val llmBackend: AgentLlmBackend? = null,
    private val panelImageGenerator: ComicPanelImageGenerator,
    private val pageRenderer: ComicPageRenderer = ComicPageRenderer(),
    private val referenceImageUploader: (suspend (File) -> String?)? = null,
    private val seededPanelImageGenerator: PanelImageGenerator? = null,
    private val pdfExporter: (List<File>, File, Boolean) -> File = ComicExporter::exportImagesToPdf,
    private val budgetCheck: ComicBudgetCheck? = null,
    private val actualCostRecorder: ComicCostRecorder? = null,
    private val projectActiveCheck: (suspend (String) -> Unit)? = null,
    private val budgetRepository: DramaRepository? = null
) {

    constructor(
        comicStore: ComicBookStore,
        llmBackend: AgentLlmBackend? = null,
        seededGenerator: PanelImageGenerator,
        pageRenderer: ComicPageRenderer = ComicPageRenderer(),
        referenceImageUploader: (suspend (File) -> String?)? = null,
        pdfExporter: (List<File>, File, Boolean) -> File = ComicExporter::exportImagesToPdf,
        budgetCheck: ComicBudgetCheck? = null,
        actualCostRecorder: ComicCostRecorder? = null,
        projectActiveCheck: (suspend (String) -> Unit)? = null,
        budgetRepository: DramaRepository? = null
    ) : this(
        comicStore = comicStore,
        llmBackend = llmBackend,
        panelImageGenerator = { panel, artStyle, refs, out ->
            seededGenerator.generatePanelImage(panel, artStyle, refs, out, null)
        },
        pageRenderer = pageRenderer,
        referenceImageUploader = referenceImageUploader,
        seededPanelImageGenerator = seededGenerator,
        pdfExporter = pdfExporter, budgetCheck = budgetCheck, actualCostRecorder = actualCostRecorder,
        projectActiveCheck = projectActiveCheck, budgetRepository = budgetRepository
    )

    private suspend fun checkProject(projectId: String) {
        currentCoroutineContext().ensureActive()
        try {
            projectActiveCheck?.invoke(projectId)
            budgetRepository?.requireProductionAllowed(projectId)
        } catch (error: Exception) {
            error.rethrowComicStop()
            throw BudgetExceededException(error.message ?: "项目不可生产")
        }
    }

    /** A reservation wraps one attempt, including the provider's submission and reconciliation context. */
    private suspend fun <T> remoteCall(
        projectId: String, chapterId: String, stage: String, model: String, amount: Double,
        panelId: String = "", attempt: Int = 1, config: ImageModelConfig? = null,
        action: String = "COMIC_$stage", verifyTarget: () -> Unit = {},
        panelModelOverride: String = "", allowFallbackRoute: Boolean = false, request: suspend () -> T
    ): T {
        val operation = currentCoroutineContext()[OperationCosts]
        val repository = budgetRepository
        var requestError: Throwable? = null
        suspend fun verify() {
            checkProject(projectId)
            if (config != null && repository != null) {
                val live = try { repository.resolveImageConfigForProject(projectId) } catch (error: Exception) {
                    error.rethrowComicStop()
                    throw BudgetExceededException("无法核实当前生图模型")
                }
                val expectedLive = when {
                    allowFallbackRoute -> repository.resolveFallbackImageConfig(live) ?: live
                    panelModelOverride.isBlank() -> live
                    else -> repository.resolvePanelImageConfig(live, panelModelOverride)
                }
                if (!expectedLive.sameBillingRoute(config)) throw BudgetExceededException("生图模型已变化，请重新核对模型")
            }
            verifyTarget()
        }
        suspend fun dispatch(charge: ComicCostRecorder?): T {
            val submission = currentCoroutineContext()[ModelSubmission]
            verifyTarget()
            val response = try { request() } catch (error: Throwable) {
                error.rethrowComicStop()
                if (charge != null && submission?.unresolved == true) {
                    val reason = (error as? AdapterException)?.message?.take(240)?.let { "$it。" }.orEmpty()
                    throw BudgetExceededException("${reason}漫画请求结果待核实，已保留费用预留并停止重试")
                }
                requestError = error
                throw error
            }
            // Local vision validation can reject an image before submitting any HTTP request.
            if (charge != null && submission?.unresolved != true) return response
            val entry = ActualCostLedgerEntry(
                id = UUID.randomUUID().toString(), timestamp = System.currentTimeMillis(), projectId = projectId,
                episodeId = chapterId, shotId = panelId, providerId = config?.providerType?.id ?: stage.lowercase(),
                providerName = config?.providerType?.displayName ?: stage, modelName = model, stage = stage,
                action = action, durationSeconds = 0, amountCny = amount, quantity = 1.0, imageRequest = submission?.imageRequest,
                unit = "request", attempt = attempt, operationId = operation?.id.orEmpty(),
                costBasis = if (stage == "IMAGE") "provider_rate_estimate" else "payload_size_estimate")
            withContext(NonCancellable) {
                if (charge != null) charge(entry) else operation?.record(amount)
                actualCostRecorder?.invoke(entry)
            }
            return response
        }
        try {
            checkProject(projectId)
            if (repository != null) return repository.withMediaBudgetReservation(projectId, amount,
                if (stage == "IMAGE") "漫画生图" else stage,
                beforeReserve = {
                    try { budgetCheck?.invoke(projectId, amount, stage) } catch (error: Exception) {
                        error.rethrowComicStop()
                        throw BudgetExceededException(error.message ?: "漫画请求校验失败")
                    }
                }, beforeDispatch = { verify() }, reserveOnFirstPost = true
            ) { charge -> dispatch(charge) }
            suspend fun checkedDispatch(): T {
                budgetCheck?.invoke(projectId, amount, stage)
                verify()
                return dispatch(null)
            }
            return if (operation == null && budgetCheck == null) checkedDispatch()
                else fallbackBudgetMutex.withLock { checkedDispatch() }
        } catch (error: Exception) {
            error.rethrowComicStop()
            if (requestError === error) throw error
            throw BudgetExceededException(error.message ?: "漫画费用账本核验失败")
        }
    }

    suspend fun extractStyle(projectId: String, paths: List<String>, profile: AgentModelProfile, key: String): String =
        extractStyleProfile(projectId, paths, profile, key).prompt

    suspend fun extractStyleProfile(
        projectId: String,
        paths: List<String>,
        profile: AgentModelProfile,
        key: String
    ): ComicStyleExtractionDraft {
        val images = paths.map(String::trim).distinct()
        require(images.size in 1..3 && images.none(String::isBlank)) { "请先绑定 1–3 张画风参考图" }
        require(profile.requiresApiKey && key.isNotBlank()) { "请先配置支持图片的视觉质检模型与密钥" }
        val backend = checkNotNull(llmBackend) { "视觉服务不可用" }
        return remoteCall(projectId, "", "VISION", profile.modelName, estimateStyleCost(images.size),
            action = "COMIC_STYLE_EXTRACTION") { backend.extractComicStyleProfile(profile, key, images) }
    }

    fun reviewImages(chapter: ComicChapter, panel: ComicPanel, bible: ComicBibleState?,
                     context: ComicCreationContextMaps): List<ComicImageBinding> {
        if (bible?.compareVisionReferences != true) return emptyList()
        val previousChapter = resolvePreviousChapter(
            comicStore, chapter.projectId, chapter.parentChapterNumber ?: chapter.chapterNumber, chapter.subEpisodeIndex
        )
        val visual = bible.referencesFor(chapter, panel, previousChapter)
        val sceneAndCast = resolveReferenceBindings(panel, context.characterPortraitMap, context.sceneReferenceMap,
            visual.bible, chapter.selectedCharacterNames, ComicRenderReferenceContext.from(context))
        // The pack may have changed since this drawing. Keep its saved description authoritative.
        return (visual.bindings + sceneAndCast).filterNot {
            it.kind == ComicReferenceKind.STYLE && panel.drawnStyle != visual.styleSnapshot
        }.reviewReferences(panel.imagePath)
    }

    fun visionCall(projectId: String, chapterId: String, verifyTarget: () -> Unit = {}): ComicVisionCall = { profile, description, request ->
        verifyTarget()
        if (!profile.requiresApiKey && !isRemoteHttpUrl(profile.baseUrl.trim())) request()
        else remoteCall(projectId, chapterId, "VISION", profile.modelName,
            estimateModelRequestCny(description.length), verifyTarget = verifyTarget, request = request)
    }

    /**
     * 将小说章节改编为漫画分镜脚本并落盘。
     * 优先调用 [llmBackend]；当无后端、无可用模型配置、缺少必填 Key，或 LLM 调用/解析异常时，
     * 优雅降级到 [ComicScriptAdapter.buildFallbackComicChapter]。
     */
    suspend fun adaptChapter(
        projectId: String,
        chapterId: String,
        chapterTitle: String,
        chapterText: String,
        artStyle: ComicArtStyle = ComicArtStyle.MANHWA_PAINTED,
        format: ComicFormat = ComicFormat.WEBTOON_STRIP,
        characters: List<CharacterAsset> = emptyList(),
        scenes: List<SceneAsset> = emptyList(),
        llmProfile: AgentModelProfile? = null,
        apiKey: String = "",
        chapterNumber: Int = 1,
        targetPanelCount: Int = 0,
        readingDirection: ComicReadingDirection = ComicReadingDirection.LTR,
        previousChapterContext: String = "",
        enableQualityGate: Boolean = false,
        selectedCharacterNames: List<String>? = null,
        seed: Long? = null,
        aspectOverride: ComicPanelAspect? = null,
        sourceCharRangeLabel: String = "",
        parentChapterNumber: Int? = null,
        subEpisodeIndex: Int? = null,
        subEpisodeTotal: Int? = null,
        groupId: String = "",
        editionLabel: String = "",
        verifyInitial: (ComicChapter?) -> Unit = {}
    ): ComicChapter = coroutineScope {
        checkProject(projectId)
        val task = comicStore.beginTask(projectId, chapterId, create = true, job = coroutineContext[Job],
            batch = coroutineContext[ComicBatchGuard], verifyInitial = verifyInitial)
        try {
            val effectiveChars = filterCharactersForComic(characters, selectedCharacterNames)
            val baseContinuity = previousChapterContext.trim()
                .ifBlank { resolvePreviousChapterContinuity(comicStore, projectId, parentChapterNumber ?: chapterNumber, subEpisodeIndex) }
            val paidScript = llmBackend != null && billableScript(llmProfile, apiKey)
            val safetyTierForScript = runCatching {
                ComicBibleStore(comicStore.rootFilesDir).loadBible(projectId)?.cloudSafetyTier
            }.getOrNull()
            val commercialPlan = if (
                format == ComicFormat.WEBTOON_STRIP &&
                targetPanelCount > com.huangguo.drama.domain.model.ToptoonScriptRules.COMMERCIAL_CHUNK_MAX_PANELS
            ) {
                ComicScriptAdapter.planCommercialLongChapterChunks(chapterText, targetPanelCount)
            } else emptyList()
            val chunks = if (commercialPlan.isNotEmpty()) commercialPlan.map { it.first } else ComicScriptAdapter.completeChunks(chapterText)
            val chunkRanges = ComicSourceMap.locateParts(chapterText, chunks)
            val counts: List<Int?> = if (commercialPlan.isNotEmpty()) commercialPlan.map { it.second } else ComicScriptAdapter.panelTargets(chunks, targetPanelCount)
            // Earlier automatic multi-part jobs used a fixed total. Accept only an exact old
            // request AND per-part prompt match; all new calls use the current plan.
            val legacyCounts = if (chunks.size > 1 && targetPanelCount <= 0)
                ComicScriptAdapter.panelTargets(chunks, 16) else counts
            val resumeFile = if (paidScript) {
                withComicCheckpoint("漫画改编") { comicStore.adaptationResumeFile(projectId, chapterId) }
            } else null
            fun digestFor(plan: List<Int?>) = comicRequestDigest(
                projectId, chapterId, chapterNumber.toString(), chapterTitle, chapterText, sourceCharRangeLabel,
                parentChapterNumber?.toString(), subEpisodeIndex?.toString(), subEpisodeTotal?.toString(),
                artStyle.name, format.name, readingDirection.name, aspectOverride?.name, Json.encodeToString(plan),
                Json.encodeToString(selectedCharacterNames), baseContinuity, safetyTierForScript?.name.orEmpty(), llmProfile?.providerKind?.name,
                llmProfile?.baseUrl, llmProfile?.modelName, llmProfile?.temperature?.toString(),
                llmProfile?.maxTokens?.toString(), llmProfile?.thinkingEnabled?.toString(), llmProfile?.thinkingEffort?.name
            )
            val requestDigest = digestFor(counts)
            val savedParts = withContext(Dispatchers.IO) {
                withComicCheckpoint("漫画改编") {
                    val current = resumeFile?.loadAdaptationParts(requestDigest, projectId, chapterId, counts) ?: mutableMapOf()
                    if (current.isEmpty() && resumeFile != null && legacyCounts != counts)
                        resumeFile.loadAdaptationParts(digestFor(legacyCounts), projectId, chapterId, legacyCounts)
                    else current
                }
            }
            val (tensionGuidance, relationshipBlock, voiceBlock) = budgetRepository?.let { repo ->
                runCatching { repo.readComicScriptDirectorContext(projectId, effectiveChars) }.getOrNull()
            } ?: Triple("", "", "")
            val parts = mutableListOf<ComicChapter>()
            for ((index, text) in chunks.withIndex()) {
                currentCoroutineContext().ensureActive()
                val count = counts[index]
                val chunkContinuity = if (index == 0) baseContinuity else ComicScriptAdapter.summarizePreviousChapterContinuity(parts.lastOrNull())
                fun scriptMessages(
                    target: Int? = count,
                    legacyFraming: Boolean = false,
                    withToptoon: Boolean = (format == ComicFormat.WEBTOON_STRIP),
                    lastChunk: Boolean = (index == chunks.lastIndex)
                ) = ComicScriptAdapter.buildComicScriptMessages(
                    chapterTitle, text, artStyle, format, effectiveChars, scenes, targetPanelCount = target,
                    chunkAllocation = true, previousChapterContext = chunkContinuity, legacyFraming = legacyFraming,
                    enableToptoonRules = withToptoon,
                    tensionArcGuidance = if (withToptoon) tensionGuidance else "",
                    relationshipContext = if (withToptoon) relationshipBlock else "",
                    characterVoiceContext = if (withToptoon) voiceBlock else "",
                    cloudSafetyTier = if (withToptoon) safetyTierForScript else null,
                    episodeNumber = parentChapterNumber ?: chapterNumber,
                    isLastChunk = lastChunk
                )
                val messages = if (llmBackend == null || llmProfile == null || (llmProfile.requiresApiKey && apiKey.isBlank())) {
                    emptyList()
                } else scriptMessages()
                // Preserve paid parts across framing and Toptoon rule upgrades when an old prompt still matches.
                val promptDigest = comicRequestDigest(*messages.map { it.content }.toTypedArray())
                val cachedPart = savedParts[index]
                if (cachedPart != null && messages.isNotEmpty() && listOf(count, legacyCounts[index]).distinct().any { target ->
                    fun matches(legacy: Boolean, withToptoon: Boolean, lastChunk: Boolean = (index == chunks.lastIndex)) =
                        cachedPart.promptDigest == comicRequestDigest(
                            *scriptMessages(target, legacy, withToptoon, lastChunk).map { it.content }.toTypedArray())
                    matches(false, format == ComicFormat.WEBTOON_STRIP) ||
                        matches(false, format == ComicFormat.WEBTOON_STRIP, lastChunk = false) ||
                        matches(false, false) ||
                        (format != ComicFormat.ILLUSTRATION_PAGE && (matches(true, false) || matches(true, format == ComicFormat.WEBTOON_STRIP)))
                }) {
                    parts += cachedPart.chapter
                    continue
                }
                val chunkRange = chunkRanges[index]
                val original = chunkRange?.excerpt(chapterText) ?: text
                fun offline() = ComicScriptAdapter.buildFallbackComicChapter(projectId, chapterId, chapterTitle,
                    original, format, artStyle, effectiveChars, scenes, chapterNumber, count ?: 6, count ?: 12,
                    readingDirection = readingDirection, previousChapterContext = chunkContinuity)
                val modelPart = if (llmBackend == null || llmProfile == null || messages.isEmpty()) {
                    null
                } else {
                    val turn = if (llmProfile.requiresApiKey || isRemoteHttpUrl(llmProfile.baseUrl.trim())) remoteCall(projectId, chapterId, "SCRIPT",
                        llmProfile.modelName, estimateModelRequestCny(messages.sumOf { it.content.orEmpty().length })) {
                        llmBackend.completeWithTools(llmProfile, apiKey, messages, emptyList())
                    } else llmBackend.completeWithTools(llmProfile, apiKey, messages, emptyList())
                    turn.incompleteReason()?.let { throw IllegalArgumentException("漫画分格未完成：$it") }
                    require(turn.toolCalls.isEmpty()) { "漫画分格返回了未执行的工具请求" }
                    ComicScriptAdapter.parseComicChapterFromLlmJson(
                        turn.content, projectId, chapterId,
                        chapterTitle, format, artStyle, chapterNumber, readingDirection,
                        strictMaxPanels = ComicScriptAdapter.MAX_LLM_PANELS
                    )
                }
                val part = modelPart ?: offline()
                val offset = chunkRange?.start ?: 0
                val mappedPart = part.copy(panels = ComicSourceMap.assign(original, part.panels).map { panel ->
                    val range = panel.sourceRange
                    panel.copy(sourceRange = if (chunkRange == null || range == null) null else
                        range.copy(start = range.start + offset, endExclusive = range.endExclusive + offset))
                })
                parts += mappedPart
                if (modelPart != null && resumeFile != null) {
                    savedParts[index] = PaidComicPart(promptDigest, mappedPart)
                    withContext(NonCancellable + Dispatchers.IO) {
                        withComicCheckpoint("漫画改编") {
                            val record = AdaptResumeCheckpoint(requestDigest, chunks.size, savedParts.toMap())
                            comicStore.withCheckpointOwner(task) {
                                resumeFile.writePaidCheckpoint(Json.encodeToString(record))
                            }
                        }
                    }
                }
            }
            val merged = ComicScriptAdapter.mergeChunkedChapters(parts.first(), parts)
            val resolvedAspect = aspectOverride ?: if (format == ComicFormat.ILLUSTRATION_PAGE)
                ComicPanelAspect.PORTRAIT_2_3 else ComicPanelAspect.WIDE_16_9
            val styledPanels = if (aspectOverride == null) {
                merged.panels
            } else {
                merged.panels.map { it.copy(aspect = aspectOverride) }
            }
            val normalizedNames = selectedCharacterNames
                ?.map { it.trim() }
                ?.filter { it.isNotEmpty() }
                ?.distinct()
            val chapter = merged.copy(
                panels = ComicSourceMap.assign(chapterText, styledPanels),
                readingDirection = readingDirection,
                seed = seed,
                enableQualityGate = enableQualityGate,
                selectedCharacterNames = normalizedNames,
                sourceNovelText = chapterText,
                sourceCharRangeLabel = sourceCharRangeLabel,
                parentChapterNumber = parentChapterNumber,
                subEpisodeIndex = subEpisodeIndex,
                subEpisodeTotal = subEpisodeTotal,
                groupId = groupId,
                editionLabel = editionLabel,
                isPrimaryEdition = task.initial?.isPrimaryEdition ?: merged.isPrimaryEdition,
                continuityNotes = task.initial?.continuityNotes.orEmpty(),
                authorName = task.initial?.authorName.orEmpty(),
                includeCoverPage = task.initial?.includeCoverPage ?: false,
                defaultAspect = resolvedAspect,
                productionRequestRecorded = true,
                mixedAspectRequested = aspectOverride == null,
                requestedPanelCount = targetPanelCount.takeIf { it > 0 }?.coerceIn(4, ComicScriptAdapter.MAX_LLM_PANELS),
                fidelityReport = ComicScriptAdapter.evaluateDialogueCoverage(chapterText, merged),
                processedChars = chapterText.length,
                truncated = false
            )
            checkProject(projectId)
            comicStore.commitAdaptation(task, chapter).also {
                resumeFile?.let { file ->
                    withContext(NonCancellable + Dispatchers.IO) {
                        runCatching { comicStore.withCheckpointOwner(task) { file.delete() } }
                    }
                }
            }
        } finally {
            comicStore.finishTask(task)
        }
    }

    /**
     * 渲染章节所有分格图片。
     * - 支持断点续跑：若某格已为 [ComicPanelStatus.READY] 且对应本地文件存在且非空，自动跳过。
     * - 通过 [maxConcurrency] 控制并发度，使用互斥锁保护落盘与进度回调。
     * - 支持角色立绘 + 场景概念图参考、本地参考图自动上传桥接、角色外貌/服装锚定、固定种子、失败重试、
     *   质检评分与定向自愈。生成中的候选仅存在于任务暂存目录。
     */
    suspend fun renderChapterPanels(
        projectId: String,
        chapterId: String,
        characterPortraitMap: Map<String, String> = emptyMap(),
        onProgress: (completed: Int, total: Int, panel: ComicPanel) -> Unit = { _, _, _ -> },
        maxConcurrency: Int = DEFAULT_MAX_CONCURRENCY,
        sceneReferenceMap: Map<String, String> = emptyMap(),
        characterAppearanceAnchors: Map<String, String> = emptyMap(),
        seed: Long? = null,
        maxRetriesPerPanel: Int = DEFAULT_MAX_RETRIES_PER_PANEL,
        qualityGate: ComicQualityGate? = null,
        qualityLlmProfile: AgentModelProfile? = null,
        qualityApiKey: String = "",
        autoHealFailedPanels: Boolean = false,
        inspectExistingOnly: Boolean = false,
        panelIds: Set<String>? = null,
        expectedChapter: ComicChapter? = null,
        sceneConsistencyAnchors: Map<String, String> = emptyMap(),
        referenceContext: ComicRenderReferenceContext = ComicRenderReferenceContext(),
        recheckWithReferences: Boolean = false
    ): ComicChapter {
        return generate(projectId, chapterId, null, null, characterPortraitMap, sceneReferenceMap,
            characterAppearanceAnchors, seed, maxRetriesPerPanel, qualityGate, qualityLlmProfile,
            qualityApiKey, autoHealFailedPanels, maxConcurrency, inspectExistingOnly, null, panelIds, expectedChapter,
            sceneConsistencyAnchors, referenceContext, recheckWithReferences, onProgress)
    }

    /**
     * 共享单章批处理执行内核：适配 -> 补检已存在图片 -> 绘制待画/待重绘分格 -> 强校验质检与解码 -> 排版合成。
     * 前台导演批处理与后台 WorkManager 共用此入口，避免逻辑分叉。
     */
    suspend fun executeBatchChapterLifecycle(
        projectId: String,
        input: ComicBatchChapterInput,
        meta: ComicBatchJobMetadata,
        characters: List<CharacterAsset>,
        scenes: List<SceneAsset>,
        creationCtx: ComicCreationContextMaps,
        scriptSlot: Pair<AgentModelProfile, String>?,
        visionSlot: Pair<AgentModelProfile, String>?,
        gate: ComicQualityGate?,
        imageCostCny: Double,
        modelDisplayLabel: String,
        previousContinuity: String,
        reportStage: suspend (String) -> Unit,
        onRenderProgress: ((done: Int, total: Int) -> Unit)? = null,
        onChapterUpdated: suspend (ComicChapter) -> Unit = {},
        onRenderedPanel: (String, ComicPanel, Boolean) -> Unit = { _, _, _ -> },
        imageMaxConcurrency: Int = DEFAULT_MAX_CONCURRENCY,
        runPaidChapterStep: suspend (
            tool: String,
            label: String,
            estimateCny: Double,
            expected: ComicChapter?,
            block: suspend () -> ComicChapter
        ) -> ComicChapter
    ): ComicChapter {
        val chapterId = input.chapterId.ifBlank { "comic_ch_${input.chapterNumber}_${UUID.randomUUID()}" }
        val selectedChars = filterCharactersForComic(characters, meta.selectedCharacterNames)
        val existing = comicStore.loadChapter(projectId, chapterId)?.also {
            if (!ComicBookPlanner.isExistingReusable(it, meta.productionSettings()) ||
                (it.parentChapterNumber ?: it.chapterNumber) != (input.parentChapterNumber ?: input.chapterNumber) ||
                (it.sourceNovelText.isNotBlank() && ComicBookPlanner.normalizeSourceText(it.sourceNovelText) != ComicBookPlanner.normalizeSourceText(input.text)) ||
                it.subEpisodeIndex != input.subEpisodeIndex || it.subEpisodeTotal != input.subEpisodeTotal) {
                throw ComicResumeConflict()
            }
        }
        val adapted = if (existing != null) {
            onChapterUpdated(existing)
            existing
        } else {
            val chunks = ComicScriptAdapter.completeChunks(input.text)
            reportStage("正在编排第 ${input.chapterNumber} 话漫画分镜…")
            // The previous queued item may be several chapters behind the last completed slot.
            val continuity = resolvePreviousChapterContinuity(comicStore, projectId,
                input.parentChapterNumber ?: input.chapterNumber, input.subEpisodeIndex).ifBlank { previousContinuity }
            val scriptBillable = billableScript(scriptSlot?.first, scriptSlot?.second.orEmpty())
            val scriptCost = if (scriptBillable) {
                estimateAdaptationCost(chunks, ComicScriptAdapter.panelTargets(chunks, meta.targetPanelCount),
                    input.title, meta, selectedChars, scenes, continuity)
            } else 0.0
            runPaidChapterStep(
                "adapt_comic_chapter",
                "第 ${input.chapterNumber} 话《${input.title}》分镜改编",
                scriptCost,
                null
            ) {
                adaptChapter(
                    projectId = projectId,
                    chapterId = chapterId,
                    chapterTitle = input.title,
                    chapterText = input.text,
                    artStyle = meta.artStyle,
                    format = meta.format,
                    characters = characters,
                    scenes = scenes,
                    llmProfile = scriptSlot?.first,
                    apiKey = scriptSlot?.second.orEmpty(),
                    chapterNumber = input.chapterNumber,
                    targetPanelCount = meta.targetPanelCount ?: 0,
                    readingDirection = meta.readingDirection,
                    previousChapterContext = continuity,
                    enableQualityGate = meta.enableQualityGate,
                    selectedCharacterNames = meta.selectedCharacterNames,
                    seed = meta.seed,
                    aspectOverride = meta.aspectOverride,
                    sourceCharRangeLabel = input.sourceCharRangeLabel,
                    parentChapterNumber = input.parentChapterNumber,
                    subEpisodeIndex = input.subEpisodeIndex,
                    subEpisodeTotal = input.subEpisodeTotal
                )
            }.also { onChapterUpdated(it) }
        }
        if (meta.draftOnly) {
            return adapted
        }
        check(!meta.enableQualityGate || gate != null) { "本批次要求质检，请恢复质检配置后续作" }
        check(!adapted.truncated) { "本话改编不完整，请重新分话后再绘制" }
        fun visionEstimate(panels: List<ComicPanel>): Double =
            panels.sumOf { estimateVisionCheckCny(it, visionSlot) }
        val unchecked = adapted.panels.filter {
            gate != null && it.hasReadableImage() && !it.needsRedraw &&
                !gate.accepts(it, visionSlot?.first) &&
                (visionSlot != null || !it.needsVisionReview()) &&
                it.qualityStatus != ComicQualityStatus.VISION_FAILED
        }
        val checked = if (unchecked.isEmpty()) adapted else {
            val label = "第 ${input.chapterNumber} 话补检 ${unchecked.size} 格已有图片"
            reportStage(label)
            runPaidChapterStep("inspect_comic_quality", label, visionEstimate(unchecked), adapted) {
                renderChapterPanels(
                    projectId = projectId,
                    chapterId = adapted.id,
                    characterPortraitMap = creationCtx.characterPortraitMap,
                    sceneReferenceMap = creationCtx.sceneReferenceMap,
                    referenceContext = ComicRenderReferenceContext.from(creationCtx),
                    qualityGate = gate,
                    qualityLlmProfile = visionSlot?.first,
                    qualityApiKey = visionSlot?.second.orEmpty(),
                    inspectExistingOnly = true,
                    maxConcurrency = imageMaxConcurrency,
                    expectedChapter = adapted,
                    panelIds = unchecked.mapTo(mutableSetOf()) { it.id }
                )
            }.also { onChapterUpdated(it) }
        }
        check(checked.panels.none { !it.needsRedraw && it.hasReadableImage() && it.needsVisionReview() }) {
            "视觉审核异常，请核实模型配置并重试补检"
        }
        val pendingPanels = checked.panels.filter { it.needsRedraw || !it.meetsQuality(gate, visionSlot?.first) }
        val rendered = if (pendingPanels.isEmpty()) {
            checked
        } else {
            reportStage("$modelDisplayLabel · 正在绘制第 ${input.chapterNumber} 话…")
            val ceiling = estimateChapterRenderAndRepairCostCny(
                panels = pendingPanels,
                imageCostCny = imageCostCny,
                enableQualityGate = meta.enableQualityGate,
                visionProfile = visionSlot?.first,
                visionApiKey = visionSlot?.second.orEmpty()
            )
            runPaidChapterStep(
                "render_comic_panels",
                "$modelDisplayLabel · 第 ${input.chapterNumber} 话《${adapted.title}》待绘制 ${pendingPanels.size} 格（含重试及返修上限）",
                ceiling,
                checked
            ) {
                renderChapterPanels(
                    projectId = projectId,
                    chapterId = adapted.id,
                    characterPortraitMap = creationCtx.characterPortraitMap,
                    sceneReferenceMap = creationCtx.sceneReferenceMap,
                    characterAppearanceAnchors = creationCtx.characterAppearanceAnchors,
                    sceneConsistencyAnchors = creationCtx.sceneConsistencyAnchors,
                    seed = adapted.seed ?: meta.seed,
                    qualityGate = gate,
                    qualityLlmProfile = visionSlot?.first,
                    qualityApiKey = visionSlot?.second.orEmpty(),
                    autoHealFailedPanels = meta.enableQualityGate,
                    maxConcurrency = imageMaxConcurrency,
                    expectedChapter = checked,
                    panelIds = pendingPanels.mapTo(mutableSetOf()) { it.id },
                    referenceContext = ComicRenderReferenceContext.from(creationCtx),
                    onProgress = { done, total, panel ->
                        onRenderedPanel(adapted.id, panel, done == total)
                        onRenderProgress?.invoke(done, total)
                    }
                )
            }.also { onChapterUpdated(it) }
        }
        val failed = rendered.panels.count { it.needsRedraw || !it.meetsQuality(gate, visionSlot?.first) }
        check(failed == 0) {
            val summary = rendered.panels.groupingBy { if (it.needsVisionReview()) "待视觉补检" else it.qualityStatus.label }
                .eachCount().entries.joinToString("，") { "${it.key} ${it.value}" }
            "$failed 格未完成。$summary"
        }
        val needsCompose = collectExistingChapterRenderFiles(rendered).isEmpty()
        val composed = if (!needsCompose) rendered else {
            reportStage("正在合成第 ${input.chapterNumber} 话页面…")
            composeAndExportChapter(projectId, rendered.id, exportPdf = false, exportCbz = false,
                requireVision = visionSlot != null, expectedChapter = rendered)
                .also { onChapterUpdated(it) }
        }
        check(collectExistingChapterRenderFiles(composed).isNotEmpty()) {
            "第 ${input.chapterNumber} 话合成成图不完整"
        }
        return composed
    }

    /**
     * 单格重绘：递增 [ComicPanel.revision]，可选覆写 [ComicPanel.visualPrompt]，重新出图并持久化。
     * 外貌锚定 [characterAppearanceAnchors] 会在提示词覆写后依然自动注入，避免人物漂移。
     */
    suspend fun regenerateSinglePanel(
        projectId: String,
        chapterId: String,
        panelId: String,
        promptOverride: String? = null,
        characterPortraitMap: Map<String, String> = emptyMap(),
        sceneReferenceMap: Map<String, String> = emptyMap(),
        characterAppearanceAnchors: Map<String, String> = emptyMap(),
        seed: Long? = null,
        maxRetriesPerPanel: Int = DEFAULT_MAX_RETRIES_PER_PANEL,
        qualityGate: ComicQualityGate? = null,
        qualityLlmProfile: AgentModelProfile? = null,
        qualityApiKey: String = "",
        autoHealFailedPanels: Boolean = false,
        repairOf: ComicPanel? = null,
        expectedChapter: ComicChapter? = null,
        sceneConsistencyAnchors: Map<String, String> = emptyMap(),
        referenceContext: ComicRenderReferenceContext = ComicRenderReferenceContext()
    ): ComicChapter {
        return generate(projectId, chapterId, panelId, promptOverride, characterPortraitMap, sceneReferenceMap,
            characterAppearanceAnchors, seed, maxRetriesPerPanel, qualityGate, qualityLlmProfile,
            qualityApiKey, autoHealFailedPanels, 1, false, repairOf, null, expectedChapter,
            sceneConsistencyAnchors, referenceContext) { _, _, _ -> }
    }

    /**
     * 一键生成 2~4 张多方案候选图，自动执行画质评分（如启用）并写入 [ComicPanel.candidates]，不破坏原成图。
     */
    suspend fun generatePanelCandidates(
        projectId: String,
        chapterId: String,
        panelId: String,
        candidateCount: Int = 3,
        promptOverride: String? = null,
        characterPortraitMap: Map<String, String> = emptyMap(),
        sceneReferenceMap: Map<String, String> = emptyMap(),
        characterAppearanceAnchors: Map<String, String> = emptyMap(),
        baseSeed: Long? = null,
        qualityGate: ComicQualityGate? = null,
        qualityLlmProfile: AgentModelProfile? = null,
        qualityApiKey: String = "",
        expectedChapter: ComicChapter? = null,
        sceneConsistencyAnchors: Map<String, String> = emptyMap(),
        referenceContext: ComicRenderReferenceContext = ComicRenderReferenceContext(),
        maxConcurrency: Int = ImageModelConfig.DEFAULT_MAX_CONCURRENCY,
        earlyStopScore: Int? = null
    ): ComicChapter = coroutineScope {
        checkProject(projectId)
        val count = candidateCount.coerceIn(2, 4)
        val task = comicStore.beginTask(projectId, chapterId, job = coroutineContext[Job],
            batch = coroutineContext[ComicBatchGuard], expectedChapter = expectedChapter)
        var staging: File? = null
        try {
            val chapter = checkNotNull(task.initial)
            check(!chapter.truncated) { "本话改编不完整，请重新分话后再生成候选图" }
            val original = chapter.panels.singleOrNull { it.id == panelId }
                ?: throw IllegalArgumentException("找不到漫画分格 $panelId")
            comicStore.verifyPanel(task, original)
            val dir = comicStore.stagingDir(task).also { staging = it }
            val bible = ComicBibleStore(comicStore.rootFilesDir).loadBible(projectId)
            val config = budgetRepository?.resolveImageConfigForProject(projectId)
                ?: (panelImageGenerator as? ConfiguredGenerator)?.config
                ?: (seededPanelImageGenerator as? ConfiguredGenerator)?.config
            if (config != null) checkRemoteProvider(config)
            val uploads = ReferenceUploadSession(referenceImageUploader)
            val effectivePrompt = promptOverride?.trim()?.ifBlank { null } ?: original.visualPrompt
            val explicitRootSeed = resolveEffectiveSeed(baseSeed, original, chapter, bible, fallbackToNow = false,
                referenceContext = referenceContext)
            val resumeDir = withComicCheckpoint("漫画候选图") { comicStore.candidateResumeDir(projectId, chapterId, panelId) }
            val resumeManifestFile = File(resumeDir, "manifest.json")
            val previousChapter = resolvePreviousChapter(
                comicStore, projectId, chapter.parentChapterNumber ?: chapter.chapterNumber, chapter.subEpisodeIndex
            )
            val requestPanel = original.copy(visualPrompt = effectivePrompt)
            val visual = bible.referencesFor(chapter, requestPanel, previousChapter)
            val template = visual.annotate(applyAppearanceAnchors(requestPanel,
                characterAppearanceAnchors, visual.bible, chapter.selectedCharacterNames, sceneConsistencyAnchors))
            val rawBindings = visual.bindings + resolveReferenceBindings(template, characterPortraitMap, sceneReferenceMap,
                visual.bible, chapter.selectedCharacterNames, referenceContext)
            val effectiveCandConfigGlobal = config?.let { budgetRepository?.resolvePanelImageConfig(it, template.modelOverride) ?: applyPanelModelOverride(it, template.modelOverride) }
            val bindings = applyPipelineReferenceBudget(rawBindings, bible, effectiveCandConfigGlobal)
            val references = bindings.map { it.path }
            val useLocalAssets = effectiveCandConfigGlobal?.usesLocalAssetUpload() == true
            val referenceDigests = withContext(Dispatchers.IO) {
                references.map { if (isRemoteHttpUrl(it)) it else ComicPublishManifest.sha256Hex(File(it)) }
            }
            val safeEarlyStopScore = earlyStopScore?.coerceIn(1, 100)
            val candRequestDigest = comicRequestDigest(
                projectId, chapterId, panelId, chapter.createdAtMs.toString(), original.revision.toString(),
                count.toString(), explicitRootSeed?.toString(), chapter.artStyle.name, template.aspect.name,
                chapter.artStyle.compilePanelPrompt(template), referenceRequestKey(referenceDigests, bindings, effectiveCandConfigGlobal),
                effectiveCandConfigGlobal?.providerType?.id, effectiveCandConfigGlobal?.modelName, effectiveCandConfigGlobal?.baseUrl, effectiveCandConfigGlobal?.size,
                effectiveCandConfigGlobal?.quality.orEmpty(), effectiveCandConfigGlobal?.outputFormat.orEmpty(), effectiveCandConfigGlobal?.inputFidelity.orEmpty(),
                safeEarlyStopScore?.let { "earlyStop=$it" }
            )
            val comparison = if (bible?.compareVisionReferences == true && qualityLlmProfile != null)
                bindings.reviewReferences("") else emptyList()
            val reviewDigest = withContext(Dispatchers.IO) {
                qualityGate?.reviewDigest(template, chapter.artStyle, qualityLlmProfile, qualityApiKey, comparison)
                    ?: "disabled"
            }
            val priorCheckpoint = withContext(Dispatchers.IO) {
                withComicCheckpoint("漫画候选图") { resumeManifestFile.loadCandidateCheckpoint(candRequestDigest, count) }
            }
            val rootSeed = priorCheckpoint?.rootSeed ?: explicitRootSeed ?: System.currentTimeMillis()
            // Changing the reviewer invalidates scores, not the separately paid images.
            val savedByIndex = priorCheckpoint?.completed.orEmpty().mapValues { (_, entry) ->
                if (priorCheckpoint?.reviewDigest == reviewDigest) entry else entry.copy(candidate = entry.candidate.copy(
                    qualityScore = 0, qualityStatus = ComicQualityStatus.NOT_CHECKED,
                    summary = if (qualityGate == null) "未评分（未启用质量检查）" else "待质检"))
            }.toMutableMap()
            val results = mutableListOf<ComicPanelCandidate>()
            val checkpointMutex = Mutex()
            suspend fun checkpoint(index: Int, candidate: ComicPanelCandidate, source: File? = null) =
                checkpointMutex.withLock {
                    withContext(NonCancellable + Dispatchers.IO) {
                        withComicCheckpoint("漫画候选图") {
                            val digest = source?.let { ComicPublishManifest.sha256Hex(it) }
                                ?: savedByIndex.getValue(index).imageDigest
                            savedByIndex[index] = PaidCandidate(candidate, digest)
                            val manifest = CandidateResumeCheckpoint(
                                candRequestDigest, reviewDigest, rootSeed, savedByIndex.toMap()
                            )
                            comicStore.withCheckpointOwner(task) {
                                if (source != null) ComicExporter.writeFileAtomically(File(candidate.imagePath)) { sink ->
                                    source.inputStream().use { it.copyTo(sink) }
                                }
                                resumeManifestFile.writePaidCheckpoint(Json.encodeToString(manifest))
                            }
                        }
                    }
                }
            val cachedByIndex = savedByIndex.mapValues { (_, entry) ->
                entry.candidate.copy(drawnStyle = template.drawnStyle)
            }
            val hasUncachedCandidates = (0 until count).any { cachedByIndex[it] == null }
            val candidateReferences = if (!hasUncachedCandidates || useLocalAssets) references else
                uploads.resolveAll(references, expectedDigests = referenceDigests) {
                    comicStore.verifyPanel(task, original)
                }
            val generationLimit = minOf(
                maxConcurrency.coerceIn(1, ImageModelConfig.MAX_CONCURRENCY_LIMIT),
                config?.effectiveMaxConcurrency() ?: ImageModelConfig.MAX_CONCURRENCY_LIMIT
            )
            val generationSemaphore = Semaphore(generationLimit)
            val failureLimit = config?.effectiveMaxConsecutiveFailures()
                ?: ImageModelConfig.DEFAULT_MAX_CONSECUTIVE_FAILURES
            val failureGate = ImageGenerationFailureGate(failureLimit)
            suspend fun generateOne(index: Int): ComicPanelCandidate? {
                currentCoroutineContext().ensureActive()
                comicStore.verifyPanel(task, original)
                val cached = cachedByIndex[index]
                if (cached != null) return cached
                return generationSemaphore.withPermit {
                    if (failureGate.isTripped()) return@withPermit null
                    val candSeed = rootSeed + (index + 1) * 97L
                    val draftPanel = template.copy(seed = candSeed)
                    try {
                        val id = "${System.currentTimeMillis()}_${UUID.randomUUID().toString().take(8)}_${index + 1}"
                        val target = File(dir, "cand_${candRequestDigest}_$id.png")
                        val effectiveCandConfig = effectiveCandConfigGlobal
                        val amount = if (effectiveCandConfig == null) 0.15 else budgetRepository?.estimateImageCallCostCny(effectiveCandConfig)
                            ?: fallbackImageCallCostCny(effectiveCandConfig)
                        val generated = remoteCall(
                            projectId, chapterId, "IMAGE", effectiveCandConfig?.modelName ?: "comic",
                            amount, panelId, index + 1, effectiveCandConfig, action = "COMIC_CANDIDATE",
                            verifyTarget = { comicStore.verifyPanel(task, original) },
                            panelModelOverride = template.modelOverride
                        ) {
                            suspend fun invoke() = invokePanelGenerator(
                                draftPanel, chapter.artStyle, candidateReferences, bindings, target, candSeed
                            )
                            if (effectiveCandConfig == null) invoke() else withContext(ComicImageRoute(effectiveCandConfig)) { invoke() }
                        }
                        check(ComicExporter.isDecodableImage(generated)) {
                            "第 ${index + 1} 张候选图无法解码"
                        }
                        ComicPanelCandidate(
                            id, File(resumeDir, target.name).absolutePath, seed = candSeed,
                            drawnStyle = template.drawnStyle,
                            summary = if (qualityGate == null) "未评分（未启用质量检查）" else "待质检"
                        ).also { candidate ->
                            checkpoint(index, candidate, generated)
                            failureGate.recordSuccess()
                        }
                    } catch (stop: CancellationException) {
                        throw stop
                    } catch (stop: BudgetExceededException) {
                        throw stop
                    } catch (error: Exception) {
                        error.rethrowComicStop()
                        failureGate.recordFailure()
                        null
                    }
                }
            }
            suspend fun inspectOne(index: Int, candidate: ComicPanelCandidate): ComicPanelCandidate {
                val gate = qualityGate ?: return candidate
                if (candidate.qualityStatus != ComicQualityStatus.VISION_ERROR &&
                    candidate.qualityStatus != ComicQualityStatus.NOT_CHECKED) {
                    return candidate
                }
                val draftPanel = template.copy(seed = rootSeed + (index + 1) * 97L)
                val candidatePanel = draftPanel.copy(
                    imagePath = candidate.imagePath, status = ComicPanelStatus.READY,
                    usedRemote = true, isPlaceholder = false
                )
                val report = gate.inspectPanel(
                    candidatePanel,
                    chapter.artStyle, qualityLlmProfile, qualityApiKey,
                    visionCall(projectId, chapterId) { comicStore.verifyPanel(task, original) }, comparison,
                    hardAnchors = resolveHardAnchorsForPanel(chapter, candidatePanel)
                )
                return candidate.copy(
                    qualityScore = report.score, qualityStatus = report.status,
                    summary = report.summary.ifBlank { candidateStatusSummary(report.status) }
                ).also { checkpoint(index, it) }
            }
            var earlyStopped = false
            if (safeEarlyStopScore != null && qualityGate != null) {
                for (i in 0 until count) {
                    currentCoroutineContext().ensureActive()
                    comicStore.verifyPanel(task, original)
                    val generated = generateOne(i) ?: continue
                    val reviewed = inspectOne(i, generated)
                    results += reviewed
                    val scorePassed = reviewed.qualityStatus == ComicQualityStatus.VISION_PASSED ||
                        (qualityLlmProfile == null && reviewed.qualityStatus == ComicQualityStatus.LOCAL_ONLY)
                    if (scorePassed && reviewed.qualityScore >= safeEarlyStopScore) {
                        earlyStopped = true
                        break
                    }
                }
            } else {
                val candidateByIndex = coroutineScope {
                    (0 until count).map { index ->
                        async { index to generateOne(index) }
                    }.awaitAll().filter { it.second != null }.associate { (index, candidate) ->
                        index to checkNotNull(candidate)
                    }
                }
                for (i in 0 until count) {
                    currentCoroutineContext().ensureActive()
                    comicStore.verifyPanel(task, original)
                    val candidate = candidateByIndex[i] ?: continue
                    results += inspectOne(i, candidate)
                }
            }
            checkProject(projectId)
            // Only an overflow can evict files. A failed reference scan must skip cleanup,
            // not lose the newly paid results or assume that the old files are unused.
            val protected = if (original.candidates.size + results.size > ComicBookStore.MAX_PANEL_CANDIDATES) {
                try { budgetRepository?.comicDeletionProtectedPaths() ?: emptySet() }
                catch (error: Exception) { error.rethrowComicStop(); null }
            } else emptySet()
            comicStore.commitPanelCandidates(task, original, results, protected).also {
                if (results.size == count || earlyStopped) {
                    withContext(NonCancellable + Dispatchers.IO) {
                        runCatching { comicStore.withCheckpointOwner(task) { resumeDir.deleteRecursively() } }
                    }
                }
            }
        } finally {
            comicStore.finishTask(task)
            staging?.deleteRecursively()
        }
    }

    /**
     * 局部区域重绘（Inpainting / 局部涂抹修改）：基于现有分格画面与用户涂抹区域提示执行局部定向生图，保留历史图。
     */
    suspend fun generatePanelRegionEdit(
        projectId: String,
        chapterId: String,
        panelId: String,
        editInstruction: String,
        maskPngFile: File? = null,
        maskCoverageDescription: String = "selected masked region",
        characterPortraitMap: Map<String, String> = emptyMap(),
        sceneReferenceMap: Map<String, String> = emptyMap(),
        characterAppearanceAnchors: Map<String, String> = emptyMap(),
        seed: Long? = null,
        qualityGate: ComicQualityGate? = null,
        qualityLlmProfile: AgentModelProfile? = null,
        qualityApiKey: String = "",
        expectedChapter: ComicChapter? = null,
        sceneConsistencyAnchors: Map<String, String> = emptyMap(),
        referenceContext: ComicRenderReferenceContext = ComicRenderReferenceContext(),
        onRegionEditResolved: ((ComicRegionEditReport) -> Unit)? = null
    ): ComicChapter = coroutineScope {
        val cleanInstruction = editInstruction.trim()
        require(cleanInstruction.isNotEmpty()) { "局部修改指令不能为空" }
        checkProject(projectId)
        val task = comicStore.beginTask(projectId, chapterId, job = coroutineContext[Job],
            batch = coroutineContext[ComicBatchGuard], expectedChapter = expectedChapter)
        var staging: File? = null
        try {
            val chapter = checkNotNull(task.initial)
            check(!chapter.truncated) { "本话改编不完整，请重新分话后再局部重绘" }
            qualityGate?.requireAvailableForDrawing(qualityLlmProfile, qualityApiKey)
            val original = chapter.panels.singleOrNull { it.id == panelId }
                ?: throw IllegalArgumentException("找不到漫画分格 $panelId")
            val dir = comicStore.stagingDir(task).also { staging = it }
            val bible = ComicBibleStore(comicStore.rootFilesDir).loadBible(projectId)
            val config = budgetRepository?.resolveImageConfigForProject(projectId)
                ?: (panelImageGenerator as? ConfiguredGenerator)?.config
                ?: (seededPanelImageGenerator as? ConfiguredGenerator)?.config
            if (config != null) checkRemoteProvider(config)
            val uploads = ReferenceUploadSession(referenceImageUploader)
            val originalImageFile = original.imagePath.trim()
                .takeIf { it.isNotEmpty() }
                ?.let(::File)
                ?.takeIf { it.isFile && it.length() > 0L }
            require(originalImageFile != null && original.hasReadableImage()) { "原图缺失或损坏，无法执行局部重绘" }
            val originalImagePath = original.imagePath.trim()
            val localMaskFile = maskPngFile
            val selectedRatio = localMaskFile?.let {
                requireNotNull(ComicRegionMaskCompositor.maskSelectionRatio(it)) { "蒙版缺失或损坏，请重新涂抹" }
            } ?: 0f
            val effectiveRegionConfig = config?.let { budgetRepository?.resolvePanelImageConfig(it, original.modelOverride) ?: applyPanelModelOverride(it, original.modelOverride) }
            val useLocalAssets = effectiveRegionConfig?.usesLocalAssetUpload() == true
            val nativeMaskPotential = (
                (effectiveRegionConfig?.providerType == ImageProviderType.OPENAI_COMPAT &&
                    !effectiveRegionConfig.usesReferenceMask() &&
                    effectiveRegionConfig.apiKey.isNotBlank()) ||
                    (effectiveRegionConfig?.providerType == ImageProviderType.COMFYUI &&
                        effectiveRegionConfig.isReadyForRemote())
                ) && selectedRatio > 0f
            val referenceMask = localMaskFile?.takeIf { selectedRatio > 0f }?.let { mask ->
                ComicRegionMaskCompositor.prepareReferenceMask(
                    originalImageFile, mask, File(dir, "reference_mask_${UUID.randomUUID()}.png")
                )
            }
            val maskImagePath = referenceMask?.absolutePath
            val previousChapter = resolvePreviousChapter(
                comicStore, projectId, chapter.parentChapterNumber ?: chapter.chapterNumber, chapter.subEpisodeIndex
            )
            val visual = bible.referencesFor(chapter, original, previousChapter)
            val contextRefs = visual.bindings + resolveReferenceBindings(original, characterPortraitMap, sceneReferenceMap,
                visual.bible, chapter.selectedCharacterNames, referenceContext)
            var referenceUploadFailed = selectedRatio > 0f && referenceMask == null
            check(!referenceUploadFailed || nativeMaskPotential) { "无法对齐参考蒙版，请重新涂抹" }
            val rawBindings = buildList {
                add(ComicImageBinding.mandatory(originalImagePath, "局部重绘原图"))
                maskImagePath?.let { add(ComicImageBinding.mandatory(it, "蒙版，白色区域允许修改")) }
                addAll(contextRefs)
            }
            // A native mask is a separate form field. Keep it for recovery, without displacing an input image.
            val separateMask = nativeMaskPotential && useLocalAssets &&
                effectiveRegionConfig?.providerType == ImageProviderType.OPENAI_COMPAT && maskImagePath != null
            val limit = pipelineReferenceLimit(bible, effectiveRegionConfig)
            if (effectiveRegionConfig?.providerType == ImageProviderType.OPENAI_COMPAT) {
                val required = if (selectedRatio > 0f && !nativeMaskPotential) 2 else 1
                require(limit >= required) { "局部重绘至少需要 $required 张输入图，请提高模型和漫画参考图上限" }
            }
            val bindings = rawBindings.applyReferenceBudget(if (separateMask) limit + 1 else limit).bindings
            val combinedRefs = bindings.map { it.path }
            val uploadedRefs = if (useLocalAssets || referenceUploadFailed) combinedRefs else if (nativeMaskPotential) {
                try {
                    uploads.resolveAll(combinedRefs) { comicStore.verifyPanel(task, original) }
                } catch (err: Exception) {
                    err.rethrowComicStop()
                    // Mask-native editing uploads local original/mask directly, so missing image hosting
                    // must not block it; reference fallback will be blocked honestly if needed.
                    referenceUploadFailed = true
                    combinedRefs
                }
            } else {
                uploads.resolveAll(combinedRefs) { comicStore.verifyPanel(task, original) }
            }
            suspend fun captureRemoteRef(path: String?): String {
                val clean = path?.trim().orEmpty()
                if (clean.isEmpty()) return ""
                if (useLocalAssets) return clean
                if (isRemoteHttpUrl(clean)) return clean
                if (referenceUploadFailed) return ""
                return try {
                    uploads.resolveAll(listOf(clean)).firstOrNull { isRemoteHttpUrl(it) }.orEmpty()
                } catch (err: Exception) {
                    err.rethrowComicStop()
                    ""
                }
            }
            val resolvedOriginalRef = captureRemoteRef(originalImagePath)
            val resolvedMaskRef = captureRemoteRef(maskImagePath).takeIf { it.isNotEmpty() }
            val cleanBasePrompt = original.visualPrompt.trim()
                .substringBefore(". Targeted regional inpaint (")
                .trim()
            val targetedPrompt = buildString {
                if (cleanBasePrompt.isNotEmpty()) {
                    append(cleanBasePrompt)
                    append(". ")
                }
                append("Targeted regional inpaint ($maskCoverageDescription): $cleanInstruction")
                append(". Preserve surrounding composition, framing, lighting and characters outside masked area")
            }
            val effectiveSeed = resolveEffectiveSeed(seed, original, chapter, bible, fallbackToNow = false,
                referenceContext = referenceContext)
            val pending = original.copy(
                visualPrompt = targetedPrompt,
                revision = original.revision + 1,
                seed = effectiveSeed,
                status = ComicPanelStatus.RENDERING,
                // commitPanel retains published history. Only fresh staged images may be published again.
                imagePath = "",
                historyImagePaths = emptyList(), historyStyles = emptyList(),
                isPlaceholder = false,
                needsRedraw = false,
                errorMessage = "",
                failureReason = "",
                qualityScore = 0,
                qualityStatus = ComicQualityStatus.NOT_CHECKED,
                originalScore = null,
                recheckResult = null
            )
            // Native edits send the instruction separately from the panel prompt.
            val anchoredInstruction = applyAppearanceAnchors(original.copy(visualPrompt = cleanInstruction),
                characterAppearanceAnchors, visual.bible, chapter.selectedCharacterNames, sceneConsistencyAnchors).visualPrompt
            val regionEdit = ComicRegionEditElement(
                originalImageFile = originalImageFile,
                maskFile = localMaskFile,
                referenceMaskFile = referenceMask,
                instruction = (listOf(anchoredInstruction) + visual.instructions +
                    listOfNotNull(
                        chapter.artStyle.promptPrefix.takeIf { !visual.customStyleApplied },
                        original.drawnStyle?.prompt?.takeIf { visual.customStyleApplied && it.isNotBlank() && visual.instructions.none { inst -> inst.contains(it) } }
                    ))
                    .joinToString(". "),
                regionSummary = maskCoverageDescription
            ).apply {
                this.referenceUploadFailed = referenceUploadFailed
                this.originalReferenceUrl = resolvedOriginalRef
                this.maskReferenceUrl = resolvedMaskRef
            }
            val paidCheckpoints = mutableListOf<File>()
            val referenceDigests = withContext(Dispatchers.IO) {
                combinedRefs.map { if (isRemoteHttpUrl(it)) it else ComicPublishManifest.sha256Hex(File(it)) }
            }
            val candidate = try {
                generateCandidate(
                    task = task,
                    dir = dir,
                    original = original,
                    initial = pending,
                    config = config,
                    refs = uploadedRefs, bindings = bindings,
                    anchors = characterAppearanceAnchors,
                    retries = 1,
                    gate = qualityGate,
                    profile = qualityLlmProfile,
                    key = qualityApiKey,
                    heal = false,
                    repairAttempt = false,
                    visual = visual,
                    regionEdit = regionEdit,
                    sceneConsistencyAnchors = sceneConsistencyAnchors,
                    referenceDigests = referenceDigests,
                    paidCheckpoints = paidCheckpoints
                )
            } catch (err: Exception) {
                err.rethrowComicStop()
                pending.failed(err.message ?: "局部重绘失败")
            }
            checkProject(projectId)
            val safeCandidate = if (candidate.status == ComicPanelStatus.READY && selectedRatio > 0f &&
                regionEdit.report?.outsideMaskPreserved != true) {
                pending.failed("无法保留选区外像素，已保留原图")
            } else candidate
            val committedCandidate = safeCandidate.copy(
                visualPrompt = original.visualPrompt,
                candidates = original.candidates
            )
            comicStore.commitPanel(task, original, committedCandidate, recordUndo = true, undoLabel = "局部重绘")
            if (safeCandidate.status == ComicPanelStatus.READY &&
                safeCandidate.qualityStatus != ComicQualityStatus.VISION_ERROR) {
                clearPaidPanelCheckpoints(task, paidCheckpoints)
            }
            val latest = comicStore.current(task)
            val baseReport = regionEdit.report ?: referenceRegionEditReport(safeCandidate, localMaskFile)
            val resolvedReport = if (safeCandidate.status == ComicPanelStatus.READY) {
                baseReport
            } else {
                baseReport.copy(
                    succeeded = false,
                    message = safeCandidate.failureReason.ifBlank {
                        safeCandidate.errorMessage.ifBlank { "局部重绘失败" }
                    }
                )
            }
            onRegionEditResolved?.invoke(resolvedReport)
            latest
        } finally {
            comicStore.finishTask(task)
            staging?.deleteRecursively()
        }
    }

    private suspend fun generate(
        projectId: String, chapterId: String, redrawId: String?, promptOverride: String?,
        portraits: Map<String, String>, scenes: Map<String, String>, anchors: Map<String, String>,
        seed: Long?, retries: Int, gate: ComicQualityGate?, profile: AgentModelProfile?, key: String,
        heal: Boolean, concurrency: Int, inspectExistingOnly: Boolean, repairOf: ComicPanel?,
        panelIds: Set<String>?, expectedChapter: ComicChapter?,
        sceneAnchors: Map<String, String> = emptyMap(),
        referenceContext: ComicRenderReferenceContext = ComicRenderReferenceContext(),
        recheckWithReferences: Boolean = false,
        progress: (Int, Int, ComicPanel) -> Unit
    ): ComicChapter = coroutineScope {
        checkProject(projectId)
        val task = comicStore.beginTask(projectId, chapterId, job = coroutineContext[Job],
            batch = coroutineContext[ComicBatchGuard], expectedChapter = expectedChapter)
        val chapter = checkNotNull(task.initial)
        var staging: File? = null
        try {
            check(!chapter.truncated || inspectExistingOnly) { "本话改编不完整，请重新分话后再绘制" }
            val panels = chapter.panels.filter {
                (redrawId == null || it.id == redrawId) && (panelIds == null || it.id in panelIds)
            }
            require(panelIds == null || (panelIds.isNotEmpty() && panels.size == panelIds.size)) { "所选分格已变化，请重新选择" }
            require(redrawId == null || panels.size == 1) { "找不到漫画分格 $redrawId" }
            check(repairOf == null || (gate != null && panels.single() == repairOf)) { "返修前分格已变更，请重新质检" }
            val dir = comicStore.stagingDir(task).also { staging = it }
            val bible = ComicBibleStore(comicStore.rootFilesDir).loadBible(projectId)
            val config = budgetRepository?.resolveImageConfigForProject(projectId)
                ?: (panelImageGenerator as? ConfiguredGenerator)?.config
                ?: (seededPanelImageGenerator as? ConfiguredGenerator)?.config
            val failureLimit = config?.effectiveMaxConsecutiveFailures()
                ?: ImageModelConfig.DEFAULT_MAX_CONSECUTIVE_FAILURES
            val failureGate = ImageGenerationFailureGate(failureLimit)
            val uploads = ReferenceUploadSession(referenceImageUploader)
            val useLocalAssets = config?.usesLocalAssetUpload() == true
            val previousChapter = resolvePreviousChapter(
                comicStore, projectId, chapter.parentChapterNumber ?: chapter.chapterNumber, chapter.subEpisodeIndex
            )
            val safeConcurrency = concurrency.coerceAtLeast(1)
            val outerSemaphore = Semaphore(safeConcurrency)
            val sunburstSemaphore = Semaphore(minOf(safeConcurrency, 2))
            val flashSemaphore = Semaphore(safeConcurrency)
            val progressLock = Mutex()
            var completed = 0
            // With a zero reference budget or all-broken smart triggers, panels can render in parallel
            // unless same-scene tone harmonization needs earlier panels in the same scene to finish first.
            val hasSameSceneToneDep = bible?.harmonizeSameSceneTone == true &&
                chapter.panels.map { it.sceneName.trim().lowercase() }
                    .filter { it.isNotEmpty() }
                    .let { names -> names.size != names.toSet().size }
            val sequential = !inspectExistingOnly && (
                (bible?.usePreviousPanel == true &&
                    pipelineReferenceLimit(bible, config) > 0 &&
                    hasAnySmartPreviousPanelDependency(chapter)) ||
                    hasSameSceneToneDep
                )
            suspend fun render(source: ComicPanel) {
                val panelEffectiveCfg = config?.let {
                    budgetRepository?.resolvePanelImageConfig(it, source.modelOverride) ?: applyPanelModelOverride(it, source.modelOverride)
                }
                val panelModelLower = (panelEffectiveCfg?.modelName ?: source.modelOverride).trim().lowercase(Locale.ROOT)
                val isSunburst = panelEffectiveCfg?.gptImageGeneration() != null ||
                    panelModelLower.contains("sunburst") || panelModelLower.contains("gpt-image")
                val panelSemaphore = if (isSunburst) {
                    sunburstSemaphore
                } else {
                    flashSemaphore
                }
                panelSemaphore.withPermit {
                outerSemaphore.withPermit {
                    currentCoroutineContext().ensureActive()
                    comicStore.verifyPanel(task, source)
                    if (!inspectExistingOnly && failureGate.isTripped()) {
                        val stopped = if (source.hasReadableImage() && !source.needsRedraw) {
                            source
                        } else {
                            source.failed("连续生图失败达到 ${failureLimit} 次，已停止提交后续分格")
                        }
                        val committed = if (stopped == source) source else comicStore.commitPanel(task, source, stopped)
                        progressLock.withLock {
                            currentCoroutineContext().ensureActive()
                            comicStore.current(task)
                            progress(++completed, panels.size, committed)
                        }
                        return@withPermit
                    }
                    var original = source
                    var fix = promptOverride
                    var repair = repairOf != null
                    val readable = redrawId == null && source.hasReadableImage() && !source.needsRedraw
                    val pendingReview = readable && gate != null && !gate.accepts(source, profile) &&
                        source.qualityStatus != ComicQualityStatus.VISION_FAILED && (profile != null || !source.needsVisionReview())
                    val explicitReview = readable && inspectExistingOnly && recheckWithReferences && profile != null
                    val comparison = if ((pendingReview || explicitReview) && profile != null && bible?.compareVisionReferences == true)
                        reviewImages(if (sequential) comicStore.current(task) else chapter, source, bible,
                            ComicCreationContextMaps(characterPortraitMap = portraits, sceneReferenceMap = scenes,
                                characterMultiAngleRefs = referenceContext.characterMultiAngleRefs,
                                sceneMultiAngleRefs = referenceContext.sceneMultiAngleRefs)) else emptyList()
                    if (gate != null && (pendingReview || (explicitReview && comparison.isNotEmpty()))) {
                        val liveForMetrics = if (sequential) comicStore.current(task) else chapter
                        val prevMetrics = liveForMetrics.panels
                            .filter { it.panelIndex < source.panelIndex && it.status == ComicPanelStatus.READY }
                            .maxByOrNull { it.panelIndex }
                            ?.recheckResult?.localMetrics
                        val report = gate.inspectPanel(
                            source, chapter.artStyle, profile, key,
                            visionCall(projectId, chapterId) { comicStore.verifyPanel(task, source) }, comparison,
                            chapterPostProcess = chapter.tonePostProcess,
                            fullPage = chapter.isFullPage(source),
                            previousMetrics = prevMetrics,
                            hardAnchors = resolveHardAnchorsForPanel(chapter, source)
                        )
                        checkProject(projectId)
                        original = comicStore.commitPanel(task, source, source.copy(qualityStatus = report.status,
                            qualityScore = report.score, originalScore = report.score, recheckResult = report,
                            failureReason = if (report.passed) "" else report.summary))
                    }
                    if (readable && gate != null && heal && original.qualityStatus == ComicQualityStatus.VISION_FAILED) {
                        repair = true
                        fix = original.recheckResult?.let { ComicRepair.prompt(original, it) } ?: original.visualPrompt
                    }
                    val result = if (inspectExistingOnly || (readable && !repair &&
                        (gate != null || original.isUsable() || original.needsVisionReview()))) original else {
                        gate?.requireAvailableForDrawing(profile, key)
                        val pending = original.copy(
                            visualPrompt = fix?.trim()?.ifEmpty { null } ?: original.visualPrompt,
                            needsRedraw = false,
                            revision = original.revision + if (redrawId == null && !readable) 0 else 1,
                            seed = seed ?: original.seed, status = ComicPanelStatus.RENDERING,
                            errorMessage = "", failureReason = "", qualityScore = 0, imagePath = "",
                            repairPrompt = "", originalScore = null, recheckResult = null, historyImagePaths = emptyList(), historyStyles = emptyList(),
                            qualityStatus = ComicQualityStatus.NOT_CHECKED, isPlaceholder = false, usedRemote = null)
                        val effectiveSeed = resolveEffectiveSeed(seed, original, chapter, bible, fallbackToNow = false,
                            referenceContext = referenceContext)
                        val seededPending = pending.copy(seed = effectiveSeed)
                        val paidCheckpoints = mutableListOf<File>()
                        val candidate = try {
                            if (config != null) checkRemoteProvider(config)
                            checkProject(projectId)
                            val liveChapter = if (sequential) comicStore.current(task) else chapter
                            val visual = bible.referencesFor(liveChapter, seededPending, previousChapter)
                            val rawBindings = visual.bindings + resolveReferenceBindings(seededPending, portraits, scenes,
                                visual.bible, chapter.selectedCharacterNames, referenceContext)
                            val effectivePanelConfig = config?.let { budgetRepository?.resolvePanelImageConfig(it, seededPending.modelOverride) ?: applyPanelModelOverride(it, seededPending.modelOverride) }
                            val bindings = applyPipelineReferenceBudget(rawBindings, bible, effectivePanelConfig)
                            val references = bindings.map { it.path }
                            // 非直传路径（图床 URL）同样在半褪/全褪镜头预先裁切角色纯头部肖像再上传，防止全身穿衣照压过提示词。
                            val headCropTemps = mutableListOf<File>()
                            val uploadPaths = if (useLocalAssets) references else withContext(Dispatchers.IO) {
                                bindings.map { b ->
                                    val needsCrop = b.kind == ComicReferenceKind.CHARACTER &&
                                        (original.recheckResult?.recommendedRepairAction == ComicRepairAction.REDRAW_HEAD_ONLY_REF ||
                                            seededPending.director?.effectiveWardrobeStateFor(b.subject) in
                                            setOf("INNERWEAR_HALF_OFF", "FULLY_UNDRESSED_DRAPED")) &&
                                        !isRemoteHttpUrl(b.path)
                                    if (needsCrop) {
                                        val srcFile = File(b.path.removePrefix("file://"))
                                        ComicBubblePlacement.cropCharacterHeadPortrait(srcFile, dir)
                                            ?.also { headCropTemps += it }?.absolutePath ?: b.path
                                    } else {
                                        b.path
                                    }
                                }
                            }
                            val referenceDigests = withContext(Dispatchers.IO) {
                                uploadPaths.map { if (isRemoteHttpUrl(it)) it else ComicPublishManifest.sha256Hex(File(it)) }
                            }
                            val refs = try {
                                if (useLocalAssets) references else uploads.resolveAll(uploadPaths, expectedDigests = referenceDigests) {
                                    comicStore.verifyPanel(task, original)
                                }
                            } finally {
                                headCropTemps.forEach { runCatching { it.delete() } }
                            }
                            val primaryCandidate = generateCandidate(task, dir, original, seededPending, config, refs, bindings, anchors, retries, gate,
                                profile, key, heal, repair, visual, sceneConsistencyAnchors = sceneAnchors,
                                referenceDigests = referenceDigests, paidCheckpoints = paidCheckpoints, uploads = uploads)
                            val primaryRefused = primaryCandidate.status == ComicPanelStatus.FAILED &&
                                com.huangguo.drama.data.remote.isModerationRefusalMessage(
                                    primaryCandidate.failureReason.ifBlank { primaryCandidate.errorMessage }
                                )
                            val fallbackCfg = if (primaryRefused && config != null) {
                                budgetRepository?.resolveFallbackImageConfig(config)
                            } else null
                            if (primaryRefused && fallbackCfg != null && effectivePanelConfig != null &&
                                !fallbackCfg.sameBillingRoute(effectivePanelConfig)
                            ) {
                                val latestChapter = comicStore.current(task)
                                val fallbackModelLower = fallbackCfg.modelName.trim().lowercase(Locale.ROOT)
                                val styleAnchorPanel = if (fallbackCfg.isAgnesImage()) {
                                    val sameSceneReady = latestChapter.panels
                                        .filter {
                                            it.id != seededPending.id &&
                                                it.status == ComicPanelStatus.READY &&
                                                !it.isPlaceholder &&
                                                it.hasReadableImage() &&
                                                (seededPending.sceneName.isBlank() || it.sceneName.equals(seededPending.sceneName, ignoreCase = true))
                                        }
                                    sameSceneReady
                                        .filterNot {
                                            val ov = it.modelOverride.trim().lowercase(Locale.ROOT)
                                            ov == fallbackModelLower || ov.contains("agnes-image") || ov.contains("flash")
                                        }
                                        .maxByOrNull { it.panelIndex }
                                        ?: sameSceneReady.maxByOrNull { it.panelIndex }
                                } else null
                                val fallbackRawBindings = if (styleAnchorPanel != null) {
                                    listOf(
                                        ComicImageBinding(
                                            path = styleAnchorPanel.imagePath,
                                            kind = ComicReferenceKind.STYLE,
                                            subject = "primary_style_anchor",
                                            purpose = "保持与主模型一致的韩漫网漫上色与线条画风",
                                            isPrimary = true,
                                            mandatory = false
                                        )
                                    ) + rawBindings.filterNot { it.kind == ComicReferenceKind.STYLE && it.isPrimary }
                                } else rawBindings
                                val fallbackBindings = applyPipelineReferenceBudget(fallbackRawBindings, bible, fallbackCfg)
                                val fallbackRawPaths = fallbackBindings.map { it.path }
                                val fallbackCropTemps = mutableListOf<File>()
                                val fallbackUploadPaths = if (fallbackCfg.usesLocalAssetUpload()) fallbackRawPaths else withContext(Dispatchers.IO) {
                                    fallbackBindings.map { b ->
                                        val needsCrop = b.kind == ComicReferenceKind.CHARACTER &&
                                            (original.recheckResult?.recommendedRepairAction == ComicRepairAction.REDRAW_HEAD_ONLY_REF ||
                                                seededPending.director?.effectiveWardrobeStateFor(b.subject) in
                                                setOf("INNERWEAR_HALF_OFF", "FULLY_UNDRESSED_DRAPED")) &&
                                            !isRemoteHttpUrl(b.path)
                                        if (needsCrop) {
                                            val srcFile = File(b.path.removePrefix("file://"))
                                            ComicBubblePlacement.cropCharacterHeadPortrait(srcFile, dir)
                                                ?.also { fallbackCropTemps += it }?.absolutePath ?: b.path
                                        } else {
                                            b.path
                                        }
                                    }
                                }
                                val fallbackDigests = withContext(Dispatchers.IO) {
                                    fallbackUploadPaths.map { if (isRemoteHttpUrl(it)) it else ComicPublishManifest.sha256Hex(File(it)) }
                                }
                                val fallbackRefs = try {
                                    if (fallbackCfg.usesLocalAssetUpload()) fallbackRawPaths else uploads.resolveAll(
                                        fallbackUploadPaths,
                                        expectedDigests = fallbackDigests
                                    ) { comicStore.verifyPanel(task, original) }
                                } finally {
                                    fallbackCropTemps.forEach { runCatching { it.delete() } }
                                }
                                generateCandidate(
                                    task, dir, original, seededPending.copy(modelOverride = ""), fallbackCfg,
                                    fallbackRefs, fallbackBindings, anchors, retries, gate, profile, key,
                                    heal, repair, visual, sceneConsistencyAnchors = sceneAnchors,
                                    referenceDigests = fallbackDigests, paidCheckpoints = paidCheckpoints,
                                    uploads = uploads, allowFallbackRoute = true
                                )
                            } else {
                                primaryCandidate
                            }
                        } catch (error: Exception) {
                            error.rethrowComicStop()
                            seededPending.failed(error.message ?: "漫画生图失败")
                        }
                        checkProject(projectId)
                        comicStore.commitPanel(task, original, candidate).also {
                            if (candidate.status == ComicPanelStatus.READY &&
                                candidate.qualityStatus != ComicQualityStatus.VISION_ERROR) {
                                clearPaidPanelCheckpoints(task, paidCheckpoints)
                            }
                        }
                    }
                    if (!inspectExistingOnly) {
                        val isModerationSkip = result.status == ComicPanelStatus.FAILED &&
                            com.huangguo.drama.data.remote.isModerationRefusalMessage(
                                result.failureReason.ifBlank { result.errorMessage }
                            )
                        if (result.status == ComicPanelStatus.FAILED && !isModerationSkip) {
                            failureGate.recordFailure()
                        } else if (result.status == ComicPanelStatus.READY) {
                            failureGate.recordSuccess()
                        }
                    }
                    progressLock.withLock {
                        currentCoroutineContext().ensureActive()
                        comicStore.current(task)
                        progress(++completed, panels.size, result)
                    }
                }
                }
            }
            if (sequential) {
                // Group panels linked by previous-panel references or shared scene when tone harmonization is enabled.
                val chains = buildDependencyChains(panels, harmonizeSameSceneTone = bible?.harmonizeSameSceneTone == true)
                coroutineScope {
                    chains.map { chain ->
                        async { chain.forEach { render(it) } }
                    }.awaitAll()
                }
            } else coroutineScope {
                panels.map { source -> async { render(source) } }.awaitAll()
            }
            val latest = comicStore.current(task)
            if (!inspectExistingOnly && latest.panels.maxByOrNull { it.panelIndex }?.let { !it.needsRedraw && it.isUsable() } == true) {
                val snapshot = ComicContinuity.buildChapterEndSnapshot(
                    chapter = latest,
                    bible = bible,
                    previousSnapshot = ComicContinuity.currentSnapshot(previousChapter),
                    existing = latest.endSnapshot
                )
                comicStore.recordAutoEndSnapshot(task, snapshot)
            } else {
                latest
            }
        } finally {
            comicStore.finishTask(task)
            staging?.deleteRecursively()
        }
    }

    private suspend fun clearPaidPanelCheckpoints(task: ComicBookStore.Task, directories: List<File>) {
        withContext(NonCancellable + Dispatchers.IO) {
            runCatching {
                comicStore.withCheckpointOwner(task) { directories.distinct().forEach { it.deleteRecursively() } }
            }
        }
    }

    private fun ComicPanel.failed(reason: String) = copy(status = ComicPanelStatus.FAILED,
        failureReason = reason.ifBlank { "漫画质检未通过" }, errorMessage = reason.ifBlank { "漫画质检未通过" })

    private fun resolveHardAnchorsForPanel(chapter: ComicChapter, panel: ComicPanel): List<String> {
        val prevChapter = resolvePreviousChapter(
            comicStore,
            chapter.projectId,
            chapter.parentChapterNumber ?: chapter.chapterNumber,
            chapter.subEpisodeIndex
        )
        val prevSnapshot = ComicContinuity.currentSnapshot(prevChapter)
        return ComicContinuity.snapshotInstructionsForPanel(
            panel = panel,
            previousSnapshot = prevSnapshot,
            isOpeningPanel = panel.panelIndex == 0,
            previousContinuityNotes = prevChapter?.continuityNotes.orEmpty()
        ).map { it.trim() }.filter { it.isNotEmpty() }.distinct().take(ComicQualityGate.MAX_PD_HARD_ANCHORS)
    }

    private suspend fun generateCandidate(
        task: ComicBookStore.Task, dir: File, original: ComicPanel, initial: ComicPanel, config: ImageModelConfig?, refs: List<String>,
        bindings: List<ComicImageBinding>, anchors: Map<String, String>, retries: Int, gate: ComicQualityGate?, profile: AgentModelProfile?,
        key: String, heal: Boolean, repairAttempt: Boolean, visual: ComicPanelReferences,
        regionEdit: ComicRegionEditElement? = null,
        sceneConsistencyAnchors: Map<String, String> = emptyMap(),
        referenceDigests: List<String>,
        paidCheckpoints: MutableList<File>,
        uploads: ReferenceUploadSession? = null,
        allowFallbackRoute: Boolean = false
    ): ComicPanel {
        val chapter = checkNotNull(task.initial)
        val projectId = chapter.projectId
        val reviewFiles = mutableMapOf<String, File>()
        suspend fun draw(
            panel: ComicPanel,
            redraw: Boolean,
            regionEditOverride: ComicRegionEditElement? = null,
            forceHeadOnlyRef: Boolean = false
        ): ComicPanel {
            val activeRegionEdit = regionEditOverride ?: regionEdit
            val suppressCompositeInMain = panel.compositeLayout != null &&
                panel.compositeLayout != com.huangguo.drama.domain.model.WebtoonCompositeLayout.NONE &&
                panel.secondaryImagePath.isBlank()
            val baseInput = visual.annotate(applyAppearanceAnchors(panel, anchors, visual.bible, chapter.selectedCharacterNames, sceneConsistencyAnchors))
            val directorOverlay = budgetRepository?.let { repo ->
                runCatching {
                    repo.readDirectorOverlayForComicPanel(
                        chapter = chapter,
                        panel = baseInput,
                        suppressCompositeDirective = suppressCompositeInMain
                    )
                }.getOrNull()
            }
            val input = if (directorOverlay != null && directorOverlay.first.isNotBlank()) {
                baseInput.copy(
                    visualPrompt = listOf(baseInput.visualPrompt.trim(), directorOverlay.first.trim())
                        .filter { it.isNotEmpty() }.joinToString("；")
                )
            } else {
                baseInput
            }
            val extraDirectorNegative = directorOverlay?.second.orEmpty()
            val effectiveConfig = config?.let { budgetRepository?.resolvePanelImageConfig(it, panel.modelOverride) ?: applyPanelModelOverride(it, panel.modelOverride) }
            val requestDigest = withContext(Dispatchers.IO) {
                comicRequestDigest(projectId, chapter.id, panel.id, chapter.createdAtMs.toString(),
                    original.revision.toString(), original.imagePath.takeIf { File(it).isFile }?.let {
                        ComicPublishManifest.sha256Hex(File(it))
                    }, chapter.artStyle.name,
                    chapter.artStyle.compilePanelPrompt(input, suppressCompositeDirective = suppressCompositeInMain),
                    input.aspect.name,
                    listOf(chapter.artStyle.effectiveNegativePrompt(input), extraDirectorNegative)
                        .filter { it.isNotBlank() }.joinToString(", "),
                    input.drawnStyle?.loraName.orEmpty(),
                    input.drawnStyle?.loraWeight?.toString().orEmpty(),
                    input.drawnStyle?.styleWeight?.toString().orEmpty(),
                    panel.revision.toString(), panel.seed?.toString(),
                    visual.bible?.cloudSafetyTier?.name.orEmpty(),
                    referenceRequestKey(referenceDigests, bindings, effectiveConfig),
                    effectiveConfig?.providerType?.id, effectiveConfig?.modelName, effectiveConfig?.baseUrl, effectiveConfig?.size,
                    effectiveConfig?.quality.orEmpty(), effectiveConfig?.outputFormat.orEmpty(), effectiveConfig?.inputFidelity.orEmpty(),
                    forceHeadOnlyRef.toString(),
                    activeRegionEdit?.instruction, activeRegionEdit?.regionSummary,
                    activeRegionEdit?.maskFile?.let { ComicPublishManifest.sha256Hex(it) })
            }
            val manifest = withComicCheckpoint("漫画重绘") {
                File(comicStore.candidateResumeDir(projectId, chapter.id, panel.id), "draws/$requestDigest/manifest.json")
            }
            paidCheckpoints += checkNotNull(manifest.parentFile)
            val cached = withContext(Dispatchers.IO) {
                withComicCheckpoint("漫画重绘") { manifest.loadPaidPanelImage(requestDigest) }
            }
            if (cached != null) {
                val target = File(dir, "resume_${UUID.randomUUID()}.png")
                withContext(Dispatchers.IO) {
                    withComicCheckpoint("漫画重绘") { cached.file.copyTo(target) }
                }
                if (activeRegionEdit != null) {
                    activeRegionEdit.report = cached.regionReport
                    finishPipelineRegionComposite(target, activeRegionEdit)
                }
                reviewFiles[target.absolutePath] = File(manifest.parentFile, "review.json")
                return panel.copy(status = ComicPanelStatus.READY, imagePath = target.absolutePath, usedRemote = true, drawnStyle = input.drawnStyle)
            }
            // The configured image service owns POST retries. A fresh call here would also replay
            // successful submissions whose download or local validation failed.
            val attempts = if (effectiveConfig?.providerType == ImageProviderType.OPENAI_COMPAT) 1
                else retries.coerceIn(0, 10) + 1
            var paidImageSaved = false
            for (attempt in 1..attempts) {
                currentCoroutineContext().ensureActive()
                comicStore.verifyPanel(task, original)
                val prefix = listOf(projectId, chapter.id, panel.id).joinToString("_") { sanitizeFileToken(it).take(24) }
                val target = File(dir, "${prefix}_${task.id}_${UUID.randomUUID()}.png")
                try {
                    activeRegionEdit?.report = null
                    val amount = if (effectiveConfig == null) 0.15 else budgetRepository?.estimateImageCallCostCny(effectiveConfig)
                        ?: fallbackImageCallCostCny(effectiveConfig)
                    suspend fun preserve(generated: File) {
                        withContext(NonCancellable + Dispatchers.IO) {
                            withComicCheckpoint("漫画重绘") {
                                comicStore.withCheckpointOwner(task) {
                                    if (generated.canonicalFile != target.canonicalFile) generated.copyTo(target)
                                    check(ComicExporter.isDecodableImage(target)) { "漫画分格图片无法解码" }
                                    manifest.savePaidPanelImage(requestDigest, target, activeRegionEdit?.report)
                                    paidImageSaved = true
                                }
                            }
                        }
                    }
                    remoteCall(projectId, chapter.id, "IMAGE", effectiveConfig?.modelName ?: "comic",
                        amount, panel.id, attempt, effectiveConfig,
                        action = when {
                            activeRegionEdit != null -> "COMIC_INPAINT"
                            redraw -> "COMIC_REDRAW"
                            else -> "COMIC_IMAGE"
                        }, verifyTarget = { comicStore.verifyPanel(task, original) },
                        panelModelOverride = panel.modelOverride,
                        allowFallbackRoute = allowFallbackRoute) {
                        suspend fun invoke(): File {
                            val headCropTemps = mutableListOf<File>()
                            val invokeRefs = if (forceHeadOnlyRef && effectiveConfig?.usesLocalAssetUpload() == false && uploads != null) {
                                val croppedPaths = withContext(Dispatchers.IO) {
                                    bindings.mapIndexed { idx, b ->
                                        val rawLocal = if (b.kind == ComicReferenceKind.CHARACTER && !isRemoteHttpUrl(b.path)) {
                                            File(b.path.removePrefix("file://")).takeIf { it.isFile && it.length() > 0L }
                                        } else null
                                        if (rawLocal != null) {
                                            ComicBubblePlacement.cropCharacterHeadPortrait(rawLocal, dir)
                                                ?.also { headCropTemps += it }?.absolutePath ?: refs.getOrElse(idx) { b.path }
                                        } else {
                                            refs.getOrElse(idx) { b.path }
                                        }
                                    }
                                }
                                if (headCropTemps.isEmpty()) refs else try {
                                    val croppedDigests = withContext(Dispatchers.IO) {
                                        croppedPaths.map { if (isRemoteHttpUrl(it)) it else ComicPublishManifest.sha256Hex(File(it)) }
                                    }
                                    uploads.resolveAll(croppedPaths, expectedDigests = croppedDigests) {
                                        comicStore.verifyPanel(task, original)
                                    }
                                } finally {
                                    headCropTemps.forEach { runCatching { it.delete() } }
                                }
                            } else {
                                refs
                            }
                            return invokePanelGenerator(input, chapter.artStyle, invokeRefs, bindings, target, panel.seed,
                                activeRegionEdit, onGenerated = { preserve(it) })
                        }
                        val safetyTier = visual.bible?.cloudSafetyTier
                        val routeCtx: kotlin.coroutines.CoroutineContext = listOfNotNull(
                            effectiveConfig?.let { ComicImageRoute(it) },
                            extraDirectorNegative.takeIf { it.isNotBlank() }?.let { ComicDirectorNegativeElement(it) },
                            safetyTier?.let { ComicCloudSafetyElement(it) },
                            if (forceHeadOnlyRef) ComicForceHeadOnlyRefElement else null
                        ).fold(kotlin.coroutines.EmptyCoroutineContext as kotlin.coroutines.CoroutineContext) { acc, el -> acc + el }
                        try {
                            if (routeCtx === kotlin.coroutines.EmptyCoroutineContext) invoke() else withContext(routeCtx) { invoke() }
                        } catch (error: Exception) {
                            if (!paidImageSaved) {
                                withContext(NonCancellable + Dispatchers.IO) {
                                    if (ComicExporter.isDecodableImage(target)) preserve(target)
                                }
                            }
                            throw error
                        }
                    }
                    if (activeRegionEdit != null) finishPipelineRegionComposite(target, activeRegionEdit)
                    reviewFiles[target.absolutePath] = File(manifest.parentFile, "review.json")
                    return panel.copy(status = ComicPanelStatus.READY, imagePath = target.absolutePath, usedRemote = true, drawnStyle = input.drawnStyle)
                } catch (error: Exception) {
                    error.rethrowComicStop()
                    if (paidImageSaved) throw error
                    if (error.isDeterministicImageRejection()) {
                        return panel.failed(error.message ?: "生图请求被拒绝")
                    }
                    if (attempt == attempts) return panel.failed(error.message ?: "生图失败")
                    delay(RETRY_BACKOFF_BASE_MS * attempt)
                }
            }
            error("无效的生图重试次数")
        }
        suspend fun harmonizeToneIfEnabled(panel: ComicPanel): ComicPanel {
            if (panel.status != ComicPanelStatus.READY || visual.bible?.harmonizeSameSceneTone != true) return panel
            val candidates = comicStore.current(task).panels
                .sortedBy { it.panelIndex }
                .filter {
                    it.panelIndex < panel.panelIndex &&
                        it.hasReadableImage() &&
                        ComicToneHarmonizer.canHarmonizePair(it, panel)
                }
            val aliasFamilyMap = buildMap<String, com.huangguo.drama.domain.model.ImageModelFamily> {
                config?.let { cfg ->
                    val key = cfg.modelName.trim().lowercase(Locale.ROOT)
                    if (key.isNotEmpty()) put(key, cfg.modelFamily)
                }
                config?.let { cfg ->
                    budgetRepository?.resolveFallbackImageConfig(cfg)?.let { fb ->
                        val fbKey = fb.modelName.trim().lowercase(Locale.ROOT)
                        if (fbKey.isNotEmpty()) put(fbKey, fb.modelFamily)
                    }
                }
            }
            val sceneRefPanel = candidates.getOrNull(
                ComicToneHarmonizer.selectBestReferencePanelIndex(
                    candidates,
                    fallbackIndex = candidates.lastIndex,
                    modelFamilyByOverride = aliasFamilyMap
                )
            )
            val harmonizedFile = sceneRefPanel?.let { ref ->
                runCatching {
                    withContext(Dispatchers.IO) {
                        ComicToneHarmonizer.harmonizeFileToReferenceCopy(
                            targetFile = File(panel.imagePath),
                            referenceFile = File(ref.imagePath)
                        )
                    }
                }.getOrNull()
            }
            return if (harmonizedFile != null) {
                reviewFiles[panel.imagePath]?.let { rf -> reviewFiles[harmonizedFile.absolutePath] = rf }
                panel.copy(imagePath = harmonizedFile.absolutePath)
            } else panel
        }
        val firstBaseRaw = draw(initial, redraw = repairAttempt || original.imagePath.isNotBlank())
        val firstBase = harmonizeToneIfEnabled(firstBaseRaw)
        val first = if (
            firstBase.status == ComicPanelStatus.READY &&
            firstBase.compositeLayout != null &&
            firstBase.compositeLayout != com.huangguo.drama.domain.model.WebtoonCompositeLayout.NONE &&
            firstBase.secondaryImagePath.isBlank()
        ) {
            try {
                val layout = firstBase.compositeLayout!!
                val focusText = firstBase.insetFocusPrompt.trim().ifBlank {
                    when (layout) {
                        com.huangguo.drama.domain.model.WebtoonCompositeLayout.INSET_BOTTOM_RIGHT,
                        com.huangguo.drama.domain.model.WebtoonCompositeLayout.INSET_BOTTOM_LEFT ->
                            "局部特写插格，聚焦眼神微动、咬唇或紧攥手指，浅景深柔光，纯画面无文字"
                        com.huangguo.drama.domain.model.WebtoonCompositeLayout.SPLIT_VERTICAL_LR,
                        com.huangguo.drama.domain.model.WebtoonCompositeLayout.DIAGONAL_SPLIT_LR ->
                            "对峙另一侧角色近景反应特写，强烈情绪张力与光影呼应，纯画面无文字"
                        com.huangguo.drama.domain.model.WebtoonCompositeLayout.NONE -> ""
                    }
                }
                val secondaryAspect = when (layout) {
                    com.huangguo.drama.domain.model.WebtoonCompositeLayout.INSET_BOTTOM_RIGHT,
                    com.huangguo.drama.domain.model.WebtoonCompositeLayout.INSET_BOTTOM_LEFT -> ComicPanelAspect.SQUARE_1_1
                    com.huangguo.drama.domain.model.WebtoonCompositeLayout.SPLIT_VERTICAL_LR -> ComicPanelAspect.PORTRAIT_2_3
                    com.huangguo.drama.domain.model.WebtoonCompositeLayout.DIAGONAL_SPLIT_LR -> firstBase.aspect
                    com.huangguo.drama.domain.model.WebtoonCompositeLayout.NONE -> firstBase.aspect
                }
                val secTarget = File(dir, "secondary_${sanitizeFileToken(firstBase.id).take(24)}_${UUID.randomUUID()}.png")
                val secInput = firstBase.copy(
                    aspect = secondaryAspect,
                    compositeLayout = com.huangguo.drama.domain.model.WebtoonCompositeLayout.NONE,
                    visualPrompt = "$focusText；呼应主图场景：${firstBase.visualPrompt.take(120)}"
                )
                val effectiveSecConfig = config?.let { budgetRepository?.resolvePanelImageConfig(it, secInput.modelOverride) ?: applyPanelModelOverride(it, secInput.modelOverride) }
                val secAmount = if (effectiveSecConfig == null) 0.15
                else budgetRepository?.estimateImageCallCostCny(effectiveSecConfig)
                    ?: fallbackImageCallCostCny(effectiveSecConfig)
                val safetyTierSec = visual.bible?.cloudSafetyTier
                val secDirectorOverlay = budgetRepository?.let { repo ->
                    runCatching {
                        repo.readDirectorOverlayForComicPanel(
                            chapter = chapter,
                            panel = secInput,
                            suppressCompositeDirective = true
                        )
                    }.getOrNull()
                }
                val secDirectorNeg = secDirectorOverlay?.second.orEmpty()
                val secRouteCtx: kotlin.coroutines.CoroutineContext = listOfNotNull(
                    effectiveSecConfig?.let { ComicImageRoute(it) },
                    secDirectorNeg.takeIf { it.isNotBlank() }?.let { ComicDirectorNegativeElement(it) },
                    safetyTierSec?.let { ComicCloudSafetyElement(it) }
                ).fold(kotlin.coroutines.EmptyCoroutineContext as kotlin.coroutines.CoroutineContext) { acc, el -> acc + el }
                val invokeSec: suspend (List<String>, List<ComicImageBinding>) -> File = { targetRefs, targetBindings ->
                    invokePanelGenerator(
                        secInput, chapter.artStyle, targetRefs, targetBindings, secTarget, firstBase.seed?.plus(17L),
                        regionEdit = null, onGenerated = { generated ->
                            if (generated.canonicalFile != secTarget.canonicalFile) generated.copyTo(secTarget, overwrite = true)
                        }
                    )
                }
                try {
                    remoteCall(
                        projectId, chapter.id, "IMAGE", effectiveSecConfig?.modelName ?: "comic",
                        secAmount, secInput.id, 1, effectiveSecConfig,
                        action = "COMIC_COMPOSITE_SECONDARY",
                        verifyTarget = { comicStore.verifyPanel(task, original) },
                        panelModelOverride = secInput.modelOverride,
                        allowFallbackRoute = allowFallbackRoute
                    ) {
                        if (secRouteCtx === kotlin.coroutines.EmptyCoroutineContext) invokeSec(refs, bindings) else withContext(secRouteCtx) { invokeSec(refs, bindings) }
                    }
                } catch (secErr: Exception) {
                    secErr.rethrowComicStop()
                    val secRefused = secErr.isModerationRefusal()
                    val secFallbackCfg = if (secRefused && !allowFallbackRoute && config != null) {
                        budgetRepository?.resolveFallbackImageConfig(config)
                    } else null
                    if (secRefused && secFallbackCfg != null && effectiveSecConfig != null &&
                        !secFallbackCfg.sameBillingRoute(effectiveSecConfig)
                    ) {
                        val fbSecAmount = budgetRepository?.estimateImageCallCostCny(secFallbackCfg)
                            ?: fallbackImageCallCostCny(secFallbackCfg)
                        val fbSecBindings = applyPipelineReferenceBudget(bindings, visual.bible, secFallbackCfg)
                        val fbSecRefs = fbSecBindings.mapNotNull { it.path.trim().takeIf(String::isNotEmpty) }.distinct()
                            .ifEmpty { refs.take(secFallbackCfg.effectiveReferenceLimit()) }
                        val fbSecCtx: kotlin.coroutines.CoroutineContext = listOfNotNull(
                            ComicImageRoute(secFallbackCfg),
                            secDirectorNeg.takeIf { it.isNotBlank() }?.let { ComicDirectorNegativeElement(it) },
                            safetyTierSec?.let { ComicCloudSafetyElement(it) }
                        ).fold(kotlin.coroutines.EmptyCoroutineContext as kotlin.coroutines.CoroutineContext) { acc, el -> acc + el }
                        remoteCall(
                            projectId, chapter.id, "IMAGE", secFallbackCfg.modelName,
                            fbSecAmount, secInput.id, 2, secFallbackCfg,
                            action = "COMIC_COMPOSITE_SECONDARY",
                            verifyTarget = { comicStore.verifyPanel(task, original) },
                            panelModelOverride = "",
                            allowFallbackRoute = true
                        ) {
                            withContext(fbSecCtx) { invokeSec(fbSecRefs, fbSecBindings) }
                        }
                    } else {
                        throw secErr
                    }
                }
                if (secTarget.isFile && ComicExporter.isDecodableImage(secTarget)) {
                    val harmonizedSec = if (visual.bible?.harmonizeSameSceneTone == true && firstBase.hasReadableImage()) {
                        runCatching {
                            withContext(Dispatchers.IO) {
                                ComicToneHarmonizer.harmonizeFileToReferenceCopy(
                                    targetFile = secTarget,
                                    referenceFile = File(firstBase.imagePath)
                                )
                            }
                        }.getOrNull()
                    } else null
                    firstBase.copy(secondaryImagePath = (harmonizedSec ?: secTarget).absolutePath)
                } else {
                    runCatching { secTarget.delete() }
                    firstBase
                }
            } catch (err: Exception) {
                err.rethrowComicStop()
                java.util.logging.Logger.getLogger("ComicGenerationPipeline")
                    .warning("复合分镜副格图生成失败（panel=${firstBase.id}），保留主图：${err.message}")
                firstBase
            }
        } else {
            firstBase
        }
        if (gate == null || first.status != ComicPanelStatus.READY) return first
        val comparison = if (visual.bible?.compareVisionReferences == true && profile != null)
            bindings.reviewReferences(first.imagePath) else emptyList()
        suspend fun inspect(panel: ComicPanel): ComicPanelQualityReport {
            comicStore.verifyPanel(task, original)
            val reviewFile = checkNotNull(reviewFiles[panel.imagePath])
            val panelHardAnchors = withContext(Dispatchers.IO) { resolveHardAnchorsForPanel(chapter, panel) }
            val reviewDigest = withContext(Dispatchers.IO) {
                comicRequestDigest(gate.reviewDigest(panel, chapter.artStyle, profile, key, comparison, hardAnchors = panelHardAnchors),
                    ComicPublishManifest.sha256Hex(File(panel.imagePath)))
            }
            val cached = withContext(Dispatchers.IO) {
                withComicCheckpoint("漫画审核") { reviewFile.loadPaidPanelReview(reviewDigest) }
            }
            if (cached != null) return cached
            return try {
                val liveForMetrics = comicStore.current(task)
                val prevMetrics = liveForMetrics.panels
                    .filter { it.panelIndex < panel.panelIndex && it.status == ComicPanelStatus.READY }
                    .maxByOrNull { it.panelIndex }
                    ?.recheckResult?.localMetrics
                gate.inspectPanel(
                    panel, chapter.artStyle, profile, key,
                    visionCall(projectId, chapter.id) { comicStore.verifyPanel(task, original) }, comparison,
                    chapterPostProcess = chapter.tonePostProcess,
                    fullPage = chapter.isFullPage(panel),
                    previousMetrics = prevMetrics,
                    hardAnchors = panelHardAnchors
                ).also { report ->
                    withContext(NonCancellable + Dispatchers.IO) {
                        withComicCheckpoint("漫画审核") {
                            comicStore.withCheckpointOwner(task) { reviewFile.savePaidPanelReview(reviewDigest, report) }
                        }
                    }
                }
            } catch (stop: BudgetExceededException) {
                // Preserve the billed drawing when only the review was interrupted.
                if (!original.hasReadableImage()) {
                    checkProject(projectId)
                    comicStore.commitPanel(task, original, panel.copy(qualityStatus = ComicQualityStatus.VISION_ERROR,
                        qualityScore = 0, failureReason = "视觉审核中断，请核实费用后补检"))
                }
                throw stop
            }
        }
        val report = inspect(first)
        val evaluated = first.copy(qualityScore = report.score, qualityStatus = report.status, originalScore = report.score, recheckResult = report)
        // A review outage is not an image failure. Keep a first drawing for inspection-only resume,
        // but never replace existing artwork with an unchecked redraw or a failed edit.
        if (report.status == ComicQualityStatus.VISION_ERROR && !original.hasReadableImage()) {
            return evaluated.copy(failureReason = report.summary, recheckResult = report)
        }
        if (repairAttempt) {
            val checked = evaluated.copy(originalScore = original.qualityScore, repairPrompt = first.visualPrompt, recheckResult = report)
            return if (report.passed) checked else checked.failed(report.summary)
        }
        if (report.passed) return evaluated
        if (!heal || report.status == ComicQualityStatus.VISION_ERROR) return evaluated.failed(report.summary)
        val repair = ComicRepair.prompt(first, report)
        val firstFile = File(first.imagePath)
        val autoRegionEdit = if (regionEdit == null &&
            first.imagePath.isNotBlank() &&
            ComicRepair.isLocalizedDefect(report) &&
            ComicExporter.isDecodableImage(firstFile) &&
            (config == null || (config.providerType != ImageProviderType.LOCAL_KEYFRAME && config.effectiveReferenceLimit() > 0))
        ) {
            ComicRegionEditElement(
                originalImageFile = firstFile,
                maskFile = null,
                referenceMaskFile = null,
                // Without a mask file, never use mask-scoped wording ("遮罩区域/遮罩外不动") that confuses cloud edits.
                instruction = repair,
                regionSummary = "PD质检整图参考精修（保留构图与轴线）"
            )
        } else {
            null
        }
        val forceHeadOnly = report.recommendedRepairAction == ComicRepairAction.REDRAW_HEAD_ONLY_REF
        val repairedRaw = draw(
            evaluated.copy(visualPrompt = repair, repairPrompt = repair, revision = first.revision + 1),
            redraw = true,
            regionEditOverride = autoRegionEdit,
            forceHeadOnlyRef = forceHeadOnly
        )
        val repaired = harmonizeToneIfEnabled(repairedRaw)
        if (repaired.status != ComicPanelStatus.READY) {
            return evaluated.failed(repaired.errorMessage.ifBlank { report.summary }).copy(repairPrompt = repair)
        }
        val recheck = inspect(repaired.copy(historyImagePaths = listOf(first.imagePath)))
        val result = repaired.copy(qualityScore = recheck.score, qualityStatus = recheck.status, recheckResult = recheck)
        if (recheck.status == ComicQualityStatus.VISION_ERROR && !original.hasReadableImage()) {
            return result.copy(historyImagePaths = listOf(first.imagePath), failureReason = recheck.summary)
        }
        return chooseRepairedOrKeepOriginal(evaluated, report, result, recheck, repair)
    }

    /**
     * 合成条漫长图或页漫分页，并按需导出 PDF / CBZ，写回 [ComicChapter]。
     */
    suspend fun composeAndExportChapter(
        projectId: String,
        chapterId: String,
        exportPdf: Boolean = false,
        exportCbz: Boolean = false,
        options: ComicRenderOptions? = null,
        allowOldImages: Boolean = false,
        requireVision: Boolean = false,
        expectedChapter: ComicChapter? = null
    ): ComicChapter = composeChapterArtifacts(projectId, chapterId, exportPdf, exportCbz, options,
        allowOldImages, requireVision, expectedChapter).chapter

    internal data class ChapterArtifacts(val chapter: ComicChapter, val alternateImages: List<String>)

    internal suspend fun composeChapterArtifacts(
        projectId: String,
        chapterId: String,
        exportPdf: Boolean,
        exportCbz: Boolean,
        options: ComicRenderOptions? = null,
        allowOldImages: Boolean,
        requireVision: Boolean,
        expectedChapter: ComicChapter?,
        includeAlternateLayout: Boolean = false
    ): ChapterArtifacts = coroutineScope {
        checkProject(projectId)
        val task = comicStore.beginTask(projectId, chapterId, job = coroutineContext[Job],
            batch = coroutineContext[ComicBatchGuard], expectedChapter = expectedChapter)
        var staging: File? = null
        try {
            val chapter = checkNotNull(task.initial)
            val renderOptions = options ?: ComicRenderOptions(
                includeCoverPage = chapter.includeCoverPage, authorWatermark = chapter.authorName)
            ComicPublishPreflightChecker.requireReady(listOf(chapter), allowOldImages, requireVision, completeSelection = false)
            val dir = comicStore.stagingDir(task).also { staging = it }
            val (rhythmGutterScales, fullBleedPanels) = budgetRepository?.let { repo ->
                runCatching { repo.readWebtoonLayoutHintsForChapter(chapter) }.getOrNull()
            } ?: (emptyMap<Int, Float>() to emptySet<Int>())
            val enrichedChapter = if (chapter.format == ComicFormat.WEBTOON_STRIP) {
                budgetRepository?.let { repo ->
                    runCatching { repo.enrichWebtoonPanelsFromShotSettings(chapter) }.getOrNull()
                } ?: chapter
            } else chapter
            withComicCancellation {
                fun render(source: ComicChapter, cover: Boolean): List<File> = when (source.format) {
                    ComicFormat.WEBTOON_STRIP -> pageRenderer.renderWebtoonStrips(source, dir,
                        stripWidth = (renderOptions.exportWidthPx ?: 1080).coerceIn(480, 2160),
                        includeCoverPage = cover, authorWatermark = renderOptions.authorWatermark,
                        maxStripHeightPx = renderOptions.maxStripHeightPx, compressionFormat = renderOptions.compressionFormat,
                        compressionQuality = renderOptions.compressionQuality, verticalText = chapter.rightToLeft,
                        panelTransitions = renderOptions.panelTransitions, forceSrgb = renderOptions.forceSrgb,
                        panelRhythmGutterScale = rhythmGutterScales, fullBleedPanelIndices = fullBleedPanels,
                        maxSliceBytes = renderOptions.maxSliceBytes.coerceAtLeast(0L))
                    ComicFormat.MANGA_PAGE, ComicFormat.ILLUSTRATION_PAGE -> {
                        val defaultWidth = if (source.format == ComicFormat.ILLUSTRATION_PAGE) 1448 else 1440
                        val pageW = (renderOptions.exportWidthPx ?: defaultWidth).coerceIn(720, 4096)
                        val pageH = ((pageW * 2048f) / 1440f).toInt().coerceIn(960, 4096)
                        pageRenderer.renderMangaPages(source, dir,
                            pageWidth = pageW, pageHeight = pageH,
                            rightToLeft = chapter.rightToLeft, verticalText = chapter.rightToLeft,
                            includeCoverPage = cover, authorWatermark = renderOptions.authorWatermark,
                            compressionFormat = renderOptions.compressionFormat, compressionQuality = renderOptions.compressionQuality)
                    }
                }
                val images = render(enrichedChapter, renderOptions.includeCoverPage)
                val alternate = if (includeAlternateLayout) {
                    val format = if (chapter.format.isPaged) ComicFormat.WEBTOON_STRIP else ComicFormat.MANGA_PAGE
                    render(enrichedChapter.copy(format = format, pages = emptyList()), false).also {
                        check(it.isNotEmpty()) { "未能生成另一版式的图片" }
                    }
                } else emptyList()
                val outputs = images + alternate
                check(images.isNotEmpty() && outputs.distinct().size == outputs.size &&
                    outputs.all { ComicExporter.isDecodableImage(it) }) { "漫画合成缺页或损坏" }
                val name = sanitizeFileToken(chapterId)
                val pdf = if (exportPdf) pdfExporter(images, File(dir, "$name.pdf"), chapter.rightToLeft) else null
                val cbz = if (exportCbz) ComicExporter.exportImagesToCbz(chapter, images, File(dir, "$name.cbz")) else null
                checkProject(projectId)
                val cover = if (renderOptions.includeCoverPage) images.first() else null
                val protected = try { budgetRepository?.comicDeletionProtectedPaths() ?: emptySet() }
                    catch (error: Exception) { error.rethrowComicStop(); null }
                val optionsKey = renderOptions.cacheKey()
                val saved = comicStore.commitExport(task, dir, if (cover == null) images else images.drop(1), pdf, cbz, cover,
                    optionsKey, protected)
                val destination = File(saved.renderedImagePaths().first()).parentFile
                ChapterArtifacts(saved, alternate.map { File(destination, it.name).absolutePath })
            }
        } finally {
            comicStore.finishTask(task)
            staging?.deleteRecursively()
        }
    }

    /**
     * 多章节单行本（合集）导出：按 [chapterIds] 顺序收集各章已渲染页面/条漫长图
     * （若某章尚未排版渲染则自动触发合成），合并导出 PDF 和/或 CBZ 至
     * `comicsRootDir/<projectId>/omnibus/`。
     */
    suspend fun composeOmnibusExport(
        projectId: String,
        chapterIds: List<String>,
        omnibusTitle: String,
        exportPdf: Boolean = true,
        exportCbz: Boolean = true,
        includeCoverAndToc: Boolean = false,
        authorWatermark: String = "",
        publishConfig: ComicBookPublishConfig? = null,
        allowOldImages: Boolean = publishConfig?.allowOldImages == true,
        requireVision: Boolean = false,
        expectedChapters: List<ComicChapter>? = null,
        allPrimaries: Boolean = false
    ): OmnibusExportResult = withComicCancellation {
        checkProject(projectId)
        require(chapterIds.isNotEmpty()) { "合集导出的 chapterIds 不能为空" }
        require(chapterIds.distinct().size == chapterIds.size) { "合集不能重复选择同一话次" }
        require(exportPdf || exportCbz) { "请至少选择一种合集格式" }

        val collectedFiles = mutableListOf<File>()
        val sources = mutableListOf<ComicChapter>()
        val chapterPageCounts = mutableListOf<Int>()

        val wholeBook = if (allPrimaries) ComicPublicationSelection(requireNotNull(expectedChapters), allPrimaries = true) else null
        val selected = if (wholeBook != null) {
            val current = wholeBook.reload(comicStore, projectId).associateBy { it.id }
            check(current.keys == chapterIds.toSet()) { "全书主稿已变化，请重新选择" }
            chapterIds.map { current.getValue(it) }
        } else chapterIds.map { chapterId ->
            currentCoroutineContext().ensureActive()
            comicStore.loadChapter(projectId, chapterId)
                ?: throw IllegalStateException("找不到待合集导出的漫画章节: projectId=$projectId, chapterId=$chapterId")
        }
        check(allPrimaries || expectedChapters == null || ComicPublishManifest.sourceSnapshots(expectedChapters) ==
            ComicPublishManifest.sourceSnapshots(selected)) { "待发行稿件已变化，请重新确认" }
        val coverPath = publishConfig?.customCoverPath.orEmpty()
        ComicPublishPreflightChecker.requireReady(
            selected, allowOldImages, requireVision,
            customCoverPath = if (includeCoverAndToc) coverPath else "",
            requireUniformReadingDirection = true
        )
        require(selected.all { it.readingDirection == selected.first().readingDirection }) { "合集各话阅读方向必须一致" }
        val baseConfigOptions = publishConfig?.let { cfg ->
            val minWidth = if (selected.any { it.format != ComicFormat.WEBTOON_STRIP }) 720 else 480
            val maxWidth = if (selected.any { it.format == ComicFormat.WEBTOON_STRIP }) 2160 else 4096
            ComicRenderOptions(
                includeCoverPage = false,
                authorWatermark = authorWatermark.ifBlank { cfg.authorName },
                maxStripHeightPx = cfg.maxStripHeightPx.coerceIn(2048, 8192),
                compressionFormat = ComicPublishExporter.compressFormatFor(cfg.exportFormat),
                compressionQuality = cfg.compressionQuality.coerceIn(50, 100),
                exportWidthPx = cfg.exportWidthPx.coerceIn(minWidth, maxWidth),
                maxSliceBytes = cfg.maxSliceBytes.coerceAtLeast(0L)
            )
        }
        for (loaded in selected) {
            currentCoroutineContext().ensureActive()
            val chapterId = loaded.id
            val chapterOptions = baseConfigOptions?.copy(
                includeCoverPage = loaded.includeCoverPage,
                authorWatermark = baseConfigOptions.authorWatermark.ifBlank { loaded.authorName }
            )
            val expectedOptionsKey = chapterOptions?.cacheKey()
            var chapterFiles = collectExistingChapterRenderFiles(loaded)
                .takeIf { expectedOptionsKey == null || loaded.exportOptionsKey == expectedOptionsKey }
                .orEmpty()
            if (chapterFiles.isEmpty()) {
                val composed = composeAndExportChapter(
                    projectId = projectId,
                    chapterId = chapterId,
                    exportPdf = false,
                    exportCbz = false,
                    options = chapterOptions,
                    allowOldImages = allowOldImages,
                    requireVision = requireVision,
                    expectedChapter = loaded
                )
                check(composed.createdAtMs == loaded.createdAtMs && composed.contentVersion == loaded.contentVersion) {
                    "合集排版期间章节已变更：$chapterId"
                }
                sources += composed
                chapterFiles = collectExistingChapterRenderFiles(composed)
            } else sources += loaded
            check(chapterFiles.isNotEmpty()) { "章节 $chapterId 缺页" }
            collectedFiles += chapterFiles
            chapterPageCounts += chapterFiles.size
        }

        val firstChapter = sources.first()
        val safeBaseName = sanitizeFileToken(omnibusTitle).take(50).dropLastWhile { it.isHighSurrogate() } + "_" + UUID.randomUUID()
        val resolvedTitle = omnibusTitle.trim().ifBlank { safeBaseName }
        val staging = comicStore.createOmnibusStaging()
        var totalExportCount = collectedFiles.size
        val published = try {
            val frontMatter = if (includeCoverAndToc) {
                val isStrip = sources.all { it.format == ComicFormat.WEBTOON_STRIP }
                val frontDir = File(staging, "front_matter").apply { mkdirs() }
                val resolvedW = baseConfigOptions?.exportWidthPx ?: if (isStrip) 1080 else 1440
                val resolvedH = ((resolvedW * 2048f) / 1440f).toInt().coerceIn(960, 4096)
                val resolvedFmt = publishConfig?.let { ComicPublishExporter.compressFormatFor(it.exportFormat) }
                    ?: Bitmap.CompressFormat.PNG
                val resolvedQuality = publishConfig?.compressionQuality?.coerceIn(50, 100) ?: 100
                pageRenderer.renderOmnibusFrontMatter(
                    omnibusTitle = resolvedTitle,
                    chapters = sources,
                    chapterPageCounts = chapterPageCounts,
                    outputDir = frontDir,
                    authorWatermark = authorWatermark,
                    pageWidth = resolvedW,
                    pageHeight = resolvedH,
                    rightToLeft = firstChapter.rightToLeft,
                    compressionFormat = resolvedFmt,
                    compressionQuality = resolvedQuality,
                    customCoverPath = coverPath,
                    publisher = publishConfig?.publisher.orEmpty(),
                    synopsis = publishConfig?.synopsis.orEmpty(),
                    volumeNumber = publishConfig?.volumeNumber ?: 1,
                    copyrightNotice = publishConfig?.copyrightNotice.orEmpty()
                )
            } else {
                emptyList()
            }
            val exportImages = frontMatter + collectedFiles
            totalExportCount = exportImages.size
            val files = mutableListOf<File>()
            if (exportPdf) {
                currentCoroutineContext().ensureActive()
                val pdf = File(staging, "$safeBaseName.pdf")
                pdfExporter(exportImages, pdf, firstChapter.rightToLeft)
                files += pdf
            }
            if (exportCbz) {
                currentCoroutineContext().ensureActive()
                val meta = firstChapter.copy(id = safeBaseName, chapterNumber = 1, title = resolvedTitle)
                files += ComicExporter.exportImagesToCbz(meta, exportImages, File(staging, "$safeBaseName.cbz"),
                    writer = authorWatermark, publishConfig = publishConfig)
            }
            checkProject(projectId)
            comicStore.publishOmnibus(
                projectId = projectId,
                chapters = sources,
                files = files,
                job = currentCoroutineContext()[Job],
                frontMatterPageCount = frontMatter.size,
                wholeBook = wholeBook
            )
        } finally {
            staging.deleteRecursively()
        }
        OmnibusExportResult(
            projectId = projectId,
            omnibusTitle = resolvedTitle,
            chapterIds = chapterIds.toList(),
            totalPageCount = totalExportCount,
            exportedPdfPath = published.singleOrNull { it.extension == "pdf" }?.absolutePath.orEmpty(),
            exportedCbzPath = published.singleOrNull { it.extension == "cbz" }?.absolutePath.orEmpty(),
            sourceImagePaths = collectedFiles.map { it.absolutePath }
        )
    }

    private suspend fun invokePanelGenerator(
        panel: ComicPanel,
        artStyle: ComicArtStyle,
        referenceImagePaths: List<String>,
        bindings: List<ComicImageBinding>,
        targetFile: File,
        seed: Long?,
        regionEdit: ComicRegionEditElement? = null,
        onGenerated: suspend (File) -> Unit = {}
    ): File {
        val seeded = seededPanelImageGenerator
        val order = ComicReferenceOrder(panel, bindings, referenceImagePaths)
        val annotated = if (regionEdit?.referenceUploadFailed == true) panel else order.annotated(order.distinct)
        suspend fun generateFile(): File {
            // Kotlin 2.0's suspend SAM bridge can box Result again on an immediate return.
            val result: Result<*> = if (seeded != null) {
                seeded.generatePanelImage(annotated, artStyle, order.distinct, targetFile, seed)
            } else {
                panelImageGenerator(annotated, artStyle, order.distinct, targetFile)
            }
            val value = result.getOrThrow()
            val file = (if (value is Result<*>) value.getOrThrow() else value) as File
            onGenerated(file)
            return file
        }
        var combinedContext: CoroutineContext = order
        if (seed != null) combinedContext += ComicRenderSeedElement(seed)
        if (regionEdit != null) combinedContext += regionEdit
        return withContext(combinedContext) {
            generateFile()
        }
    }

    private fun normalizedCharacterSelection(selectedCharacterNames: List<String>?): Set<String>? =
        selectedCharacterNames
            ?.map { it.trim().lowercase(Locale.ROOT) }
            ?.filter { it.isNotEmpty() }
            ?.toSet()

    private fun resolveCharacterPinnedSeed(
        panel: ComicPanel,
        bible: ComicBibleState?,
        selectedCharacterNames: List<String>?
    ): Long? {
        val bibleCharacters = bible?.characters.orEmpty()
        if (bibleCharacters.isEmpty()) return null
        val allowed = normalizedCharacterSelection(selectedCharacterNames)
        val byName = bibleCharacters.associateBy { it.characterName.trim().lowercase(Locale.ROOT) }
        return panel.characterNames.firstNotNullOfOrNull { rawName ->
            val lower = rawName.trim().lowercase(Locale.ROOT)
            if (lower.isEmpty() || (allowed != null && lower !in allowed)) return@firstNotNullOfOrNull null
            val entry = byName[lower] ?: return@firstNotNullOfOrNull null
            if (entry.locked) entry.pinnedSeed else null
        }
    }

    private fun resolveContextCharacterSeed(
        panel: ComicPanel,
        characterSeedMap: Map<String, Long>,
        selectedCharacterNames: List<String>?
    ): Long? {
        if (characterSeedMap.isEmpty()) return null
        val allowed = normalizedCharacterSelection(selectedCharacterNames)
        val byName = characterSeedMap.entries.associate { (k, v) -> k.trim().lowercase(Locale.ROOT) to v }
        return panel.characterNames.firstNotNullOfOrNull { rawName ->
            val lower = rawName.trim().lowercase(Locale.ROOT)
            if (lower.isEmpty() || (allowed != null && lower !in allowed)) return@firstNotNullOfOrNull null
            byName[lower]
        }
    }

    private fun resolveEffectiveSeed(
        explicitSeed: Long?,
        panel: ComicPanel,
        chapter: ComicChapter,
        bible: ComicBibleState?,
        fallbackToNow: Boolean,
        referenceContext: ComicRenderReferenceContext = ComicRenderReferenceContext()
    ): Long? = explicitSeed
        ?: panel.seed
        ?: resolveCharacterPinnedSeed(panel, bible, chapter.selectedCharacterNames)
        ?: resolveContextCharacterSeed(panel, referenceContext.characterSeedMap, chapter.selectedCharacterNames)
        ?: chapter.seed
        ?: bible?.seriesSeed
        ?: referenceContext.seriesSeed
        ?: if (fallbackToNow) System.currentTimeMillis() else null

    private fun candidateStatusSummary(status: ComicQualityStatus): String = when (status) {
        ComicQualityStatus.VISION_PASSED -> "视觉模型质检通过"
        ComicQualityStatus.VISION_FAILED -> "视觉模型质检未通过"
        ComicQualityStatus.LOCAL_ONLY -> "仅本地基础检查，未启用视觉模型抽检"
        ComicQualityStatus.VISION_ERROR -> "视觉质检调用异常，未评分"
        ComicQualityStatus.NOT_CHECKED -> "未评分（未启用质量检查）"
    }

    private fun referenceRegionEditReport(candidate: ComicPanel, maskFile: File?): ComicRegionEditReport {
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

    private fun finishPipelineRegionComposite(targetFile: File, regionEdit: ComicRegionEditElement) {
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

    private fun resolveReferenceBindings(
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

    private fun filterPanelCharacters(panel: ComicPanel, selectedCharacterNames: List<String>?): ComicPanel {
        val allowed = normalizedCharacterSelection(selectedCharacterNames) ?: return panel
        if (panel.characterNames.isEmpty()) return panel
        val filtered = panel.characterNames.filter { it.trim().lowercase(Locale.ROOT) in allowed }
        return if (filtered == panel.characterNames) panel else panel.copy(characterNames = filtered)
    }

    private fun applyAppearanceAnchors(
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

    private fun sanitizeFileToken(raw: String): String =
        raw.trim()
            .replace(Regex("""[/\\:*?"<>|\s]+"""), "_")
            .replace("..", "_")
            .trim('_')
            .ifBlank { "comic_chapter" }

    private class ReferenceUploadSession(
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
            if (isRemoteHttpUrl(trimmed) || (uploader == null && expectedDigest == null)) return trimmed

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
                if (!uploadedUrl.isNullOrBlank() && isRemoteHttpUrl(uploadedUrl)) {
                    uploadedUrlCache[contentKey] = uploadedUrl
                    uploadedUrl
                } else {
                    throw IOException("参考图上传失败：${file.name}，请检查图床配置")
                }
            }
        }
    }

    private class ConfiguredGenerator(
        val config: ImageModelConfig, private val generate: PanelImageGenerator
    ) : ComicPanelImageGenerator, PanelImageGenerator by generate {
        override suspend fun invoke(panel: ComicPanel, artStyle: ComicArtStyle, referenceImagePaths: List<String>,
                                    outputFile: File): Result<File> = generate.generatePanelImage(panel, artStyle,
            referenceImagePaths, outputFile, currentCoroutineContext()[ComicRenderSeedElement]?.seed)
    }

    companion object {
        private val fallbackBudgetMutex = Mutex()

        /** 根据分格质检反馈或既有返修提示词组装一键修复重绘 Prompt。 */
        fun suggestedRepairPromptFor(panel: ComicPanel): String? {
            if (panel.needsVisionReview()) return null
            panel.recheckResult?.takeIf { !it.passed && it.status != ComicQualityStatus.VISION_ERROR }?.let {
                return ComicRepair.prompt(panel, it)
            }
            return panel.repairPrompt.trim().takeIf { it.isNotEmpty() }
        }

        fun filterCharactersForComic(
            characters: List<CharacterAsset>,
            selectedCharacterNames: List<String>?
        ): List<CharacterAsset> {
            if (selectedCharacterNames == null) return characters
            val allowedNames = selectedCharacterNames
                .map { it.trim().lowercase(Locale.ROOT) }
                .filter { it.isNotEmpty() }
                .toSet()
            return if (allowedNames.isEmpty()) emptyList() else characters.filter {
                it.name.trim().lowercase(Locale.ROOT) in allowedNames
            }
        }

        /** 为生图、重绘与补全构建统一的角色立绘、场景概念与外貌服饰锚定上下文。 */
        fun buildCreationContextMaps(
            characters: List<CharacterAsset>,
            scenes: List<SceneAsset>,
            selectedCharacterNames: List<String>? = null,
            bible: ComicBibleState? = null
        ): ComicCreationContextMaps {
            val selectedChars = filterCharactersForComic(characters, selectedCharacterNames)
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

        private fun collectExistingChapterRenderFiles(chapter: ComicChapter): List<File> {
            if (chapter.exportedVersion != chapter.contentVersion || !chapter.hasCompleteLayout()) return emptyList()
            val hasCover = chapter.exportedCoverPath.isNotBlank()
            if (hasCover != chapter.includeCoverPage) return emptyList()
            val files = chapter.renderedImagePaths().map { File(it) }
            val bodyCount = files.size - if (hasCover) 1 else 0
            if (bodyCount <= 0) return emptyList()
            if (files.distinctBy { it.absoluteFile.normalize() }.size != files.size) return emptyList()
            return files.takeIf { it.all(ComicExporter::isDecodableImage) }.orEmpty()
        }

        fun isBatchChapterComplete(
            chapter: ComicChapter?,
            meta: ComicBatchJobMetadata,
            gate: ComicQualityGate?,
            visionProfile: AgentModelProfile?
        ): Boolean {
            if (chapter == null || !ComicBookPlanner.isExistingReusable(chapter, meta.productionSettings())) return false
            if (meta.draftOnly) return true
            return chapter.panels.all { panel ->
                !panel.needsRedraw && panel.isUsable() && (!meta.enableQualityGate ||
                    (gate?.accepts(panel, visionProfile) ?: panel.hasPassingScore(visionProfile != null)))
            } &&
                collectExistingChapterRenderFiles(chapter).isNotEmpty()
        }

        fun estimateStyleCost(imageCount: Int): Double = estimateModelRequestCny(1024 + 1024 * imageCount.coerceIn(1, 3))

        fun estimateVisionCheckCny(panel: ComicPanel, vision: Pair<AgentModelProfile, String>?,
                                            prompt: String = panel.visualPrompt): Double {
            if (vision == null || !billableScript(vision.first, vision.second)) return 0.0
            return estimateModelRequestCny(prompt.length + panel.cameraAngle.length + panel.sceneName.length +
                panel.characterNames.sumOf { it.length + 1 } + (panel.drawnStyle?.let { it.name.length + it.prompt.length } ?: 0) + 1024)
        }

        fun estimateChapterRenderAndRepairCostCny(
            panels: List<ComicPanel>,
            imageCostCny: Double,
            enableQualityGate: Boolean,
            visionProfile: AgentModelProfile?,
            visionApiKey: String
        ): Double = estimateChapterRenderAndRepair(
            panels, imageCostCny, enableQualityGate, visionProfile, visionApiKey
        ).costCny

        internal data class RenderEstimate(val imageCalls: Int, val costCny: Double)

        internal fun estimateChapterRenderAndRepair(
            panels: List<ComicPanel>,
            imageCostCny: Double,
            enableQualityGate: Boolean,
            visionProfile: AgentModelProfile?,
            visionApiKey: String
        ): RenderEstimate {
            val vision = if (enableQualityGate && visionProfile != null) visionProfile to visionApiKey else null
            var calls = 0
            var inspectionCost = 0.0
            for (panel in panels) {
                val inspection = estimateVisionCheckCny(panel, vision)
                val draws = when {
                    panel.needsRedraw || !panel.hasReadableImage() -> if (vision == null) 1 else 2
                    panel.needsVisionReview() && vision == null -> 0
                    !enableQualityGate -> if (panel.isUsable()) 0 else 1
                    panel.qualityStatus == ComicQualityStatus.VISION_FAILED -> 1
                    vision == null || panel.hasPassingScore(requireVision = true) -> 0
                    else -> {
                        inspectionCost += inspection
                        1
                    }
                }
                calls += draws * 2
                inspectionCost += draws * inspection
            }
            return RenderEstimate(calls, (calls * imageCostCny + inspectionCost).coerceAtLeast(0.0))
        }

        internal fun billableScript(profile: AgentModelProfile?, key: String): Boolean =
            profile != null && if (profile.requiresApiKey) key.isNotBlank() else isRemoteHttpUrl(profile.baseUrl.trim())

        private fun estimateAdaptationCost(
            chunks: List<String>, targets: List<Int?>, title: String, meta: ComicBatchJobMetadata,
            characters: List<CharacterAsset>, scenes: List<SceneAsset>, previous: String = ""
        ): Double = chunks.indices.sumOf { i ->
            val messages = ComicScriptAdapter.buildComicScriptMessages(
                title, chunks[i], meta.artStyle, meta.format, characters, scenes,
                targetPanelCount = targets[i], chunkAllocation = true, previousChapterContext = previous,
                isLastChunk = (i == chunks.lastIndex)
            )
            estimateModelRequestCny(messages.sumOf { it.content.orEmpty().length } + 448)
        }

        fun estimateBatchComicCostCny(
            chapters: List<ComicBatchChapterInput>,
            meta: ComicBatchJobMetadata,
            characters: List<CharacterAsset>,
            scenes: List<SceneAsset>,
            scriptProfile: AgentModelProfile?,
            scriptApiKey: String,
            imageCostCny: Double,
            visionProfile: AgentModelProfile?,
            visionApiKey: String,
            existingChapters: Map<String, ComicChapter> = emptyMap()
        ): Double {
            val selectedChars = filterCharactersForComic(characters, meta.selectedCharacterNames)
            val scriptBillable = billableScript(scriptProfile, scriptApiKey)
            val useVision = meta.enableQualityGate && visionProfile != null &&
                (!visionProfile.requiresApiKey || visionApiKey.isNotBlank())
            return chapters.sumOf { input ->
                val existing = existingChapters[input.chapterId]
                val chunks = if (existing?.panels.isNullOrEmpty()) ComicScriptAdapter.completeChunks(input.text) else emptyList()
                val targets = ComicScriptAdapter.panelTargets(chunks, meta.targetPanelCount)
                val scriptCost = if (scriptBillable) estimateAdaptationCost(chunks, targets, input.title,
                    meta, selectedChars, scenes) else 0.0
                val renderCost = if (meta.draftOnly) {
                    0.0
                } else if (existing != null && existing.panels.isNotEmpty()) {
                    estimateChapterRenderAndRepairCostCny(
                        existing.panels, imageCostCny, meta.enableQualityGate, visionProfile, visionApiKey
                    )
                } else {
                    val drawMultiplier = if (useVision) 4 else 2
                    val visionPerPanel = if (useVision) estimateModelRequestCny(1280) * 2 else 0.0
                    val maximumPanels = targets.sumOf { it ?: if (scriptProfile != null) ComicScriptAdapter.MAX_LLM_PANELS else 12 }
                    maximumPanels * (imageCostCny * drawMultiplier + visionPerPanel)
                }
                scriptCost + renderCost
            }.coerceAtLeast(0.0)
        }

        /** 自动读取同一项目上一话收尾上下文，确保跨话剧情、服装与场景延续。 */
        fun resolvePreviousChapterContinuity(
            store: ComicBookStore,
            projectId: String,
            chapterNumber: Int,
            subEpisodeIndex: Int? = null
        ): String {
            val targetParent = chapterNumber
            val candidates = store.listChapters(projectId)
                .filter { it.projectId == projectId && it.panels.isNotEmpty() }
                .filter { chapter ->
                    val parent = chapter.parentChapterNumber ?: chapter.chapterNumber
                    when {
                        parent < targetParent -> true
                        parent > targetParent -> false
                        subEpisodeIndex != null -> {
                            val sub = chapter.subEpisodeIndex ?: 0
                            sub in 1 until subEpisodeIndex
                        }
                        else -> false
                    }
                }
                .sortedWith(Comparator<ComicChapter> { left, right ->
                    val leftSlot = (left.parentChapterNumber ?: left.chapterNumber) to (left.subEpisodeIndex ?: 0)
                    val rightSlot = (right.parentChapterNumber ?: right.chapterNumber) to (right.subEpisodeIndex ?: 0)
                    val slotOrder = rightSlot.first.compareTo(leftSlot.first)
                        .takeIf { it != 0 } ?: rightSlot.second.compareTo(leftSlot.second)
                    if (slotOrder != 0) slotOrder else comicReadingOrder.compare(left, right)
                })
            for (chapter in candidates) {
                val summary = ComicScriptAdapter.summarizePreviousChapterContinuity(chapter)
                if (summary.isNotBlank()) return summary
            }
            return ""
        }
        /** 查找同一项目内距离当前 `(chapterNumber, subEpisodeIndex)` 最近的上一话章节。 */
        fun resolvePreviousChapter(
            store: ComicBookStore,
            projectId: String,
            chapterNumber: Int,
            subEpisodeIndex: Int? = null
        ): ComicChapter? = ComicContinuity.previousChapter(
            chapters = store.listChapters(projectId),
            projectId = projectId,
            targetParentChapterNumber = chapterNumber,
            targetSubEpisodeIndex = subEpisodeIndex
        )

        /** 将存在相邻「上一格参考」依赖（或启用同场色调统一时的同场景）分格聚合成链；链内保序串行，链间并发执行。 */
        internal fun buildDependencyChains(
            panels: List<ComicPanel>,
            harmonizeSameSceneTone: Boolean = false
        ): List<List<ComicPanel>> {
            val ordered = panels.sortedBy { it.panelIndex }
            if (ordered.isEmpty()) return emptyList()
            val chains = mutableListOf<MutableList<ComicPanel>>()
            val sceneChainByKey = mutableMapOf<String, MutableList<ComicPanel>>()
            ordered.forEach { panel ->
                val sceneKey = panel.sceneName.trim().lowercase(Locale.ROOT)
                val currentChain = chains.lastOrNull()
                val prev = currentChain?.last()
                val existingSceneChain = if (harmonizeSameSceneTone && sceneKey.isNotEmpty()) {
                    sceneChainByKey[sceneKey]
                } else null
                val targetChain = when {
                    existingSceneChain != null -> existingSceneChain
                    prev != null && com.huangguo.drama.comic.shouldCarryPreviousPanelReference(prev, panel) -> currentChain
                    else -> mutableListOf<ComicPanel>().also { chains += it }
                }
                targetChain += panel
                if (harmonizeSameSceneTone && sceneKey.isNotEmpty() && sceneKey !in sceneChainByKey) {
                    sceneChainByKey[sceneKey] = targetChain
                }
            }
            return chains
        }

        /** 返修后若分数低于初稿且仍未通过，保留更高分初稿，避免越修越差（同分保持既有恢复语义）。 */
        internal fun chooseRepairedOrKeepOriginal(
            evaluated: ComicPanel,
            firstReport: ComicPanelQualityReport,
            repairedResult: ComicPanel,
            recheck: ComicPanelQualityReport,
            repairPrompt: String
        ): ComicPanel = when {
            recheck.passed -> repairedResult.copy(historyImagePaths = listOf(evaluated.imagePath))
            recheck.status != ComicQualityStatus.VISION_ERROR && recheck.score < firstReport.score ->
                evaluated.copy(
                    status = ComicPanelStatus.FAILED,
                    failureReason = "返修后分数下降（${firstReport.score}→${recheck.score}），已保留初稿：${firstReport.summary}",
                    errorMessage = "返修后分数下降（${firstReport.score}→${recheck.score}），已保留初稿",
                    repairPrompt = repairPrompt,
                    historyImagePaths = listOf(repairedResult.imagePath)
                )
            else -> repairedResult.copy(
                status = ComicPanelStatus.FAILED,
                failureReason = recheck.summary.ifBlank { "漫画质检未通过" },
                errorMessage = recheck.summary.ifBlank { "漫画质检未通过" },
                historyImagePaths = listOf(evaluated.imagePath)
            )
        }

        /** 为云端多模态双人/三人镜头显式绑定去重后的参考图槽位、站位与各自着装状态，降低串脸与衣物互串。 */
        internal fun buildCloudDualCharacterSpatialBinding(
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

        private fun pipelineReferenceLimit(bible: ComicBibleState?, config: ImageModelConfig?): Int {
            val bibleLimit = bible?.effectiveMaxReferenceImages() ?: ComicBibleState.DEFAULT_MAX_REFERENCE_IMAGES
            val base = if (config != null && config.providerType != ImageProviderType.LOCAL_KEYFRAME) {
                minOf(bibleLimit, config.effectiveReferenceLimit())
            } else bibleLimit
            return if (config != null) modelAwareReferenceLimit(base, config.modelName, config.modelFamily) else base
        }

        private fun checkRemoteProvider(config: ImageModelConfig) {
            check(config.providerType != ImageProviderType.LOCAL_KEYFRAME && config.isReadyForRemote()) {
                if (config.providerType == ImageProviderType.COMFYUI) {
                    "ComfyUI 地址无效，请在模型中心填写 http:// 或 https:// 服务地址"
                } else {
                    "请配置远程生图模型和密钥，本地占位图无法作为漫画成品"
                }
            }
        }
        private const val DEFAULT_MAX_CONCURRENCY = 2
        private const val DEFAULT_MAX_RETRIES_PER_PANEL = 1
        private const val RETRY_BACKOFF_BASE_MS = 100L

        private fun isRemoteHttpUrl(value: String): Boolean =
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
                    val regAPrompt = if (isDualChars) {
                        listOf(
                            charAName,
                            charAWardrobe.takeIf { it.isNotBlank() && it != "NEAT" }?.lowercase()?.replace('_', ' ').orEmpty(),
                            microHint,
                            "left subject"
                        ).filter { it.isNotBlank() }.joinToString(", ")
                    } else ""
                    val regBPrompt = if (isDualChars) {
                        listOf(
                            charBName,
                            charBWardrobe.takeIf { it.isNotBlank() && it != "NEAT" }?.lowercase()?.replace('_', ' ').orEmpty(),
                            panel.eyeLine.danbooruTags,
                            "right subject"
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
                        dirSnap?.wardrobeState?.takeIf { it.isNotBlank() && it != "NEAT" }?.let { ws ->
                            when (ws) {
                                "SLIGHTLY_LOOSE" -> add("open collar, slightly disheveled clothes")
                                "DISHEVELED_FLUSHED" -> add("disheveled clothes, blush, messy hair")
                                "HEAVY_TENSION" -> add("messy damp hair, sweat, heavy breathing")
                                "OUTERWEAR_REMOVED" -> add("jacket removed, inner shirt only")
                                "INNERWEAR_HALF_OFF" -> add("partially undressed, strap slip, bare shoulders")
                                "FULLY_UNDRESSED_DRAPED" -> add("undressed, covered by blanket, bare shoulders")
                            }
                        }
                        dirSnap?.microExpression?.takeIf { it.isNotBlank() && it != "NONE" }?.let { me ->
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
                        if (dirSnap?.wardrobeState in setOf("INNERWEAR_HALF_OFF", "FULLY_UNDRESSED_DRAPED")) {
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
                            forceHeadOnlyRef = forceHeadEdit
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
                    val dualCloudLock = if (!isComfyUi && effective.providerType == ImageProviderType.OPENAI_COMPAT) {
                        buildCloudDualCharacterSpatialBinding(basePromptPanel, order?.bindings.orEmpty())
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
                            forceHeadOnlyRef = forceHead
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
}
