package com.huangguo.drama.comic

import android.graphics.Bitmap
import com.huangguo.drama.agent.AgentLlmBackend
import com.huangguo.drama.agent.AgentModelProfile
import com.huangguo.drama.data.remote.ImageGenerationService
import com.huangguo.drama.data.DramaRepository
import com.huangguo.drama.data.OperationCosts
import com.huangguo.drama.data.estimateImageCallCostCny
import com.huangguo.drama.data.estimateModelRequestCny
import com.huangguo.drama.data.requireProductionAllowed
import com.huangguo.drama.data.withMediaBudgetReservation
import com.huangguo.drama.data.remote.BudgetExceededException
import com.huangguo.drama.data.remote.ModelSubmission
import kotlinx.coroutines.Job
import com.huangguo.drama.domain.model.ActualCostLedgerEntry
import com.huangguo.drama.domain.model.ImageProviderType
import kotlinx.coroutines.NonCancellable
import java.util.UUID
import java.io.IOException
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.ImageModelConfig
import com.huangguo.drama.domain.model.SceneAsset
import kotlinx.coroutines.CancellationException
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

private class ComicRenderSeedElement(val seed: Long) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<ComicRenderSeedElement>
}

private class ComicImageRoute(val config: ImageModelConfig) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<ComicImageRoute>
}

typealias ComicBudgetCheck = suspend (projectId: String, amountCny: Double, stage: String) -> Unit
typealias ComicCostRecorder = suspend (ActualCostLedgerEntry) -> Unit

data class ComicRenderOptions(
    val includeCoverPage: Boolean = false,
    val authorWatermark: String = "",
    val maxStripHeightPx: Int = 8192,
    val compressionFormat: Bitmap.CompressFormat = Bitmap.CompressFormat.PNG,
    val compressionQuality: Int = 100
)

internal fun Throwable.rethrowComicStop() {
    if (this is BudgetExceededException || this is CancellationException || this is ComicResumeConflict || this is Error) throw this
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
    private val pdfExporter: (List<File>, File) -> File = ComicExporter::exportImagesToPdf,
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
        pdfExporter: (List<File>, File) -> File = ComicExporter::exportImagesToPdf,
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
        verifyTarget: () -> Unit = {}, request: suspend () -> T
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
                if (live != config) throw BudgetExceededException("生图模型已变化，请重新核价")
            }
            verifyTarget()
        }
        suspend fun dispatch(charge: ComicCostRecorder?): T {
            val submission = currentCoroutineContext()[ModelSubmission]
            verifyTarget()
            val response = try { request() } catch (error: Throwable) {
                error.rethrowComicStop()
                if (charge != null && submission?.unresolved == true) {
                    throw BudgetExceededException("漫画请求结果待核实，已保留费用预留并停止重试")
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
                action = "COMIC_$stage", durationSeconds = 0, amountCny = amount, quantity = 1.0,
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
                        throw BudgetExceededException(error.message ?: "漫画预算检查失败")
                    }
                }, beforeDispatch = { verify() }, reserveOnFirstPost = true
            ) { charge -> dispatch(charge) }
            suspend fun checkedDispatch(): T {
                val limit = listOfNotNull(operation?.maxCostCny, operation?.projectCapCny).minOrNull()
                if (limit != null && (operation?.amountCny() ?: 0.0) + amount > limit + 1e-9) {
                    throw BudgetExceededException("漫画生产超出可用预算")
                }
                budgetCheck?.invoke(projectId, amount, stage)
                verify()
                return dispatch(null)
            }
            return if (operation == null && budgetCheck == null) checkedDispatch()
                else fallbackBudgetMutex.withLock { checkedDispatch() }
        } catch (error: Exception) {
            error.rethrowComicStop()
            if (requestError === error) throw error
            throw BudgetExceededException(error.message ?: "漫画预算或费用账本核验失败")
        }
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
        readingDirection: ComicReadingDirection = ComicReadingDirection.LTR
    ): ComicChapter = coroutineScope {
        checkProject(projectId)
        val task = comicStore.beginTask(projectId, chapterId, create = true, job = coroutineContext[Job], batch = coroutineContext[ComicBatchGuard])
        try {
            val chunks = ComicScriptAdapter.splitLongChapterText(chapterText).ifEmpty { listOf("") }
            val total = targetPanelCount.takeIf { it > 0 }?.coerceIn(4, 36) ?: if (chunks.size > 1) 16 else null
            val parts = chunks.mapIndexed { index, text ->
                currentCoroutineContext().ensureActive()
                val count = total?.let { it / chunks.size + if (index < it % chunks.size) 1 else 0 }
                fun offline() = ComicScriptAdapter.buildFallbackComicChapter(projectId, chapterId, chapterTitle,
                    text, format, artStyle, characters, scenes, chapterNumber, count ?: 6, count ?: 12, readingDirection = readingDirection)
                if (llmBackend == null || llmProfile == null || (llmProfile.requiresApiKey && apiKey.isBlank())) {
                    offline()
                } else try {
                    val messages = ComicScriptAdapter.buildComicScriptMessages(chapterTitle, text, artStyle,
                        format, characters, scenes, targetPanelCount = count, chunkAllocation = true)
                    val turn = if (llmProfile.requiresApiKey || isRemoteHttpUrl(llmProfile.baseUrl.trim())) remoteCall(projectId, chapterId, "SCRIPT",
                        llmProfile.modelName, estimateModelRequestCny(messages.sumOf { it.content.orEmpty().length })) {
                        llmBackend.completeWithTools(llmProfile, apiKey, messages, emptyList())
                    } else llmBackend.completeWithTools(llmProfile, apiKey, messages, emptyList())
                    val parsed = ComicScriptAdapter.parseComicChapterFromLlmJson(turn.content, projectId, chapterId,
                        chapterTitle, format, artStyle, chapterNumber, readingDirection)
                    if (count == null || parsed.panels.size == count) parsed else offline()
                } catch (error: Exception) {
                    error.rethrowComicStop()
                    offline()
                }
            }
            val merged = ComicScriptAdapter.mergeChunkedChapters(parts.first(), parts)
            val processed = chunks.sumOf { chunk -> chunk.count { !it.isWhitespace() } }
            val truncated = processed < chapterText.count { !it.isWhitespace() }
            val chapter = merged.copy(readingDirection = readingDirection,
                fidelityReport = ComicScriptAdapter.evaluateDialogueCoverage(chapterText, merged),
                processedChars = if (truncated) chunks.sumOf { it.length } else chapterText.length, truncated = truncated)
            checkProject(projectId)
            comicStore.commitAdaptation(task, chapter)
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
        inspectExistingOnly: Boolean = false
    ): ComicChapter {
        return generate(projectId, chapterId, null, null, characterPortraitMap, sceneReferenceMap,
            characterAppearanceAnchors, seed, maxRetriesPerPanel, qualityGate, qualityLlmProfile,
            qualityApiKey, autoHealFailedPanels, maxConcurrency, inspectExistingOnly, null, onProgress)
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
        repairOf: ComicPanel? = null
    ): ComicChapter {
        return generate(projectId, chapterId, panelId, promptOverride, characterPortraitMap, sceneReferenceMap,
            characterAppearanceAnchors, seed, maxRetriesPerPanel, qualityGate, qualityLlmProfile,
            qualityApiKey, autoHealFailedPanels, 1, false, repairOf) { _, _, _ -> }
    }

    private suspend fun generate(
        projectId: String, chapterId: String, redrawId: String?, promptOverride: String?,
        portraits: Map<String, String>, scenes: Map<String, String>, anchors: Map<String, String>,
        seed: Long?, retries: Int, gate: ComicQualityGate?, profile: AgentModelProfile?, key: String,
        heal: Boolean, concurrency: Int, inspectExistingOnly: Boolean, repairOf: ComicPanel?,
        progress: (Int, Int, ComicPanel) -> Unit
    ): ComicChapter = coroutineScope {
        checkProject(projectId)
        val task = comicStore.beginTask(projectId, chapterId, job = coroutineContext[Job], batch = coroutineContext[ComicBatchGuard])
        val chapter = checkNotNull(task.initial)
        var staging: File? = null
        try {
            val panels = chapter.panels.filter { redrawId == null || it.id == redrawId }
            require(redrawId == null || panels.size == 1) { "找不到漫画分格 $redrawId" }
            check(repairOf == null || (gate != null && panels.single() == repairOf)) { "返修前分格已变更，请重新质检" }
            val dir = comicStore.stagingDir(task).also { staging = it }
            val config = budgetRepository?.resolveImageConfigForProject(projectId)
                ?: (panelImageGenerator as? ConfiguredGenerator)?.config
                ?: (seededPanelImageGenerator as? ConfiguredGenerator)?.config
            val uploads = ReferenceUploadSession(referenceImageUploader)
            val semaphore = Semaphore(concurrency.coerceAtLeast(1))
            val progressLock = Mutex()
            var completed = 0
            coroutineScope {
                panels.map { source -> async {
                    semaphore.withPermit {
                        currentCoroutineContext().ensureActive()
                        comicStore.verifyPanel(task, source)
                        var original = source
                        var fix = promptOverride
                        var repair = repairOf != null
                        val readable = redrawId == null && source.hasReadableImage()
                        if (readable && gate != null && !gate.accepts(source, profile) &&
                            source.qualityStatus != ComicQualityStatus.VISION_FAILED &&
                            (profile != null || source.qualityStatus != ComicQualityStatus.VISION_ERROR)) {
                            val report = gate.inspectPanel(source, chapter.artStyle, profile, key,
                                visionCall(projectId, chapterId) { comicStore.verifyPanel(task, source) })
                            checkProject(projectId)
                            original = comicStore.commitPanel(task, source, source.copy(qualityStatus = report.status,
                                qualityScore = report.score, originalScore = report.score, recheckResult = report,
                                failureReason = if (report.passed) "" else report.summary))
                        }
                        if (readable && gate != null && heal && profile != null && original.qualityStatus == ComicQualityStatus.VISION_FAILED) {
                            repair = true
                            fix = buildAutoHealPrompt(original.visualPrompt, original.recheckResult?.suggestedPromptFix.orEmpty())
                        }
                        val result = if (inspectExistingOnly || (readable && !repair && (gate != null || original.isUsable()))) original else {
                            val pending = original.copy(
                                visualPrompt = fix?.trim()?.ifEmpty { null } ?: original.visualPrompt,
                                revision = original.revision + if (redrawId == null && !readable) 0 else 1,
                                seed = seed ?: original.seed ?: chapter.seed, status = ComicPanelStatus.RENDERING,
                                errorMessage = "", failureReason = "", qualityScore = 0, imagePath = "",
                                repairPrompt = "", originalScore = null, recheckResult = null, historyImagePaths = emptyList(),
                                qualityStatus = ComicQualityStatus.NOT_CHECKED, isPlaceholder = false, usedRemote = null)
                            val candidate = try {
                                if (config != null) checkRemoteProvider(config)
                                checkProject(projectId)
                                val refs = uploads.resolveAll(resolveReferencePaths(pending, portraits, scenes)) { comicStore.verifyPanel(task, original) }
                                generateCandidate(task, dir, original, pending, config, refs, anchors, retries, gate, profile, key, heal, repair)
                            } catch (error: Exception) {
                                error.rethrowComicStop()
                                pending.failed(error.message ?: "漫画生图失败")
                            }
                            checkProject(projectId)
                            comicStore.commitPanel(task, original, candidate)
                        }
                        progressLock.withLock {
                            currentCoroutineContext().ensureActive()
                            comicStore.current(task)
                            progress(++completed, panels.size, result)
                        }
                    }
                } }.awaitAll()
            }
            comicStore.current(task)
        } finally {
            comicStore.finishTask(task)
            staging?.deleteRecursively()
        }
    }

    private fun ComicPanel.failed(reason: String) = copy(status = ComicPanelStatus.FAILED,
        failureReason = reason.ifBlank { "漫画质检未通过" }, errorMessage = reason.ifBlank { "漫画质检未通过" })

    private suspend fun generateCandidate(
        task: ComicBookStore.Task, dir: File, original: ComicPanel, initial: ComicPanel, config: ImageModelConfig?, refs: List<String>,
        anchors: Map<String, String>, retries: Int, gate: ComicQualityGate?, profile: AgentModelProfile?,
        key: String, heal: Boolean, repairAttempt: Boolean
    ): ComicPanel {
        val chapter = checkNotNull(task.initial)
        val projectId = chapter.projectId
        suspend fun draw(panel: ComicPanel): ComicPanel {
            val input = applyAppearanceAnchors(panel, anchors)
            val attempts = retries.coerceIn(0, 10) + 1
            for (attempt in 1..attempts) {
                currentCoroutineContext().ensureActive()
                comicStore.verifyPanel(task, original)
                val prefix = listOf(projectId, chapter.id, panel.id).joinToString("_") { sanitizeFileToken(it).take(24) }
                val target = File(dir, "${prefix}_${task.id}_${UUID.randomUUID()}.png")
                try {
                    val amount = if (config == null) 0.15 else budgetRepository?.estimateImageCallCostCny(config)
                        ?: if (config.providerType == ImageProviderType.DASHSCOPE_WANX_IMG) 0.12 else 0.15
                    val generated = remoteCall(projectId, chapter.id, "IMAGE", config?.modelName ?: "comic",
                        amount, panel.id, attempt, config, verifyTarget = { comicStore.verifyPanel(task, original) }) {
                        suspend fun invoke() = invokePanelGenerator(input, chapter.artStyle, refs, target, panel.seed)
                        if (config == null) invoke() else withContext(ComicImageRoute(config)) { invoke() }
                    }
                    if (generated.canonicalFile != target.canonicalFile) generated.copyTo(target)
                    if (!ComicExporter.isDecodableImage(target)) throw IOException("漫画分格图片无法解码")
                    return panel.copy(status = ComicPanelStatus.READY, imagePath = target.absolutePath, usedRemote = true)
                } catch (error: Exception) {
                    error.rethrowComicStop()
                    if (attempt == attempts) return panel.failed(error.message ?: "生图失败")
                    delay(RETRY_BACKOFF_BASE_MS * attempt)
                }
            }
            error("无效的生图重试次数")
        }
        val first = draw(initial)
        if (gate == null || first.status != ComicPanelStatus.READY) return first
        suspend fun inspect(panel: ComicPanel): ComicPanelQualityReport {
            comicStore.verifyPanel(task, original)
            return gate.inspectPanel(panel, chapter.artStyle, profile, key,
                visionCall(projectId, chapter.id) { comicStore.verifyPanel(task, original) })
        }
        val report = inspect(first)
        val evaluated = first.copy(qualityScore = report.score, qualityStatus = report.status, originalScore = report.score)
        if (repairAttempt) {
            val checked = evaluated.copy(originalScore = original.qualityScore, repairPrompt = first.visualPrompt, recheckResult = report)
            return if (report.passed) checked else checked.failed(report.summary)
        }
        if (report.passed) return evaluated
        if (!heal || report.status == ComicQualityStatus.VISION_ERROR || report.suggestedPromptFix.isBlank()) return evaluated.failed(report.summary)
        val repair = buildAutoHealPrompt(first.visualPrompt, report.suggestedPromptFix)
        val repaired = draw(evaluated.copy(visualPrompt = repair, repairPrompt = repair, revision = first.revision + 1))
        if (repaired.status != ComicPanelStatus.READY) return repaired
        val recheck = inspect(repaired)
        val result = repaired.copy(qualityScore = recheck.score, qualityStatus = recheck.status, recheckResult = recheck)
        return if (recheck.passed) result.copy(historyImagePaths = listOf(first.imagePath)) else result.failed(recheck.summary)
    }

    /**
     * 合成条漫长图或页漫分页，并按需导出 PDF / CBZ，写回 [ComicChapter]。
     */
    suspend fun composeAndExportChapter(
        projectId: String,
        chapterId: String,
        exportPdf: Boolean = false,
        exportCbz: Boolean = false,
        options: ComicRenderOptions = ComicRenderOptions()
    ): ComicChapter = coroutineScope {
        checkProject(projectId)
        val task = comicStore.beginTask(projectId, chapterId, job = coroutineContext[Job], batch = coroutineContext[ComicBatchGuard])
        var staging: File? = null
        try {
            val chapter = checkNotNull(task.initial)
            if (chapter.panels.isEmpty()) return@coroutineScope comicStore.commitEmpty(task)
            requireReady(chapter)
            val dir = comicStore.stagingDir(task).also { staging = it }
            withComicCancellation(chapter.rightToLeft) {
                val images = when (chapter.format) {
                    ComicFormat.WEBTOON_STRIP -> pageRenderer.renderWebtoonStrips(chapter, dir,
                        includeCoverPage = options.includeCoverPage, authorWatermark = options.authorWatermark,
                        maxStripHeightPx = options.maxStripHeightPx, compressionFormat = options.compressionFormat,
                        compressionQuality = options.compressionQuality, verticalText = chapter.rightToLeft)
                    ComicFormat.MANGA_PAGE -> pageRenderer.renderMangaPages(chapter, dir,
                        rightToLeft = chapter.rightToLeft, verticalText = chapter.rightToLeft,
                        includeCoverPage = options.includeCoverPage, authorWatermark = options.authorWatermark,
                        compressionFormat = options.compressionFormat, compressionQuality = options.compressionQuality)
                }
                check(images.isNotEmpty() && images.all { ComicExporter.isDecodableImage(it) }) { "漫画合成缺页或损坏" }
                val name = sanitizeFileToken(chapterId)
                val pdf = if (exportPdf) pdfExporter(images, File(dir, "$name.pdf")) else null
                val cbz = if (exportCbz) ComicExporter.exportImagesToCbz(chapter, images, File(dir, "$name.cbz")) else null
                checkProject(projectId)
                val cover = if (options.includeCoverPage) images.first() else null
                val protected = try { budgetRepository?.comicDeletionProtectedPaths() ?: emptySet() }
                    catch (error: Exception) { error.rethrowComicStop(); null }
                val optionsKey = UUID.nameUUIDFromBytes(options.toString().toByteArray()).toString()
                comicStore.commitExport(task, dir, if (cover == null) images else images.drop(1), pdf, cbz, cover,
                    optionsKey, protected)
            }
        } finally {
            comicStore.finishTask(task)
            staging?.deleteRecursively()
        }
    }

    private suspend fun requireReady(chapter: ComicChapter) {
        check(chapter.panels.isNotEmpty()) { "漫画章节为空" }
        if (chapter.format == ComicFormat.MANGA_PAGE) chapter.checkedPages()
        val invalid = chapter.panels.filter {
            currentCoroutineContext().ensureActive()
            !it.isUsable()
        }
        check(invalid.isEmpty()) { "漫画存在未完成或损坏的分格：${invalid.joinToString { it.id }}" }
    }

    private fun collectExistingChapterRenderFiles(chapter: ComicChapter): List<File> {
        if (chapter.exportedVersion != chapter.contentVersion) return emptyList()
        val paths = chapter.renderedImagePaths()
        if (paths.size <= (if (chapter.exportedCoverPath.isBlank()) 0 else 1)) return emptyList()
        val files = paths.map { File(it) }
        return if (paths.distinct().size == paths.size && files.all { ComicExporter.isDecodableImage(it) }) files else emptyList()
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
        exportCbz: Boolean = true
    ): OmnibusExportResult = withComicCancellation {
        checkProject(projectId)
        require(chapterIds.isNotEmpty()) { "合集导出的 chapterIds 不能为空" }
        require(exportPdf || exportCbz) { "请至少选择一种合集格式" }

        val collectedFiles = mutableListOf<File>()
        val sources = mutableListOf<ComicChapter>()

        for (chapterId in chapterIds) {
            currentCoroutineContext().ensureActive()
            val loaded = comicStore.loadChapter(projectId, chapterId)
                ?: throw IllegalStateException("找不到待合集导出的漫画章节: projectId=$projectId, chapterId=$chapterId")
            require(sources.isEmpty() || loaded.readingDirection == sources.first().readingDirection) { "合集各话阅读方向必须一致" }
            requireReady(loaded)

            var chapterFiles = collectExistingChapterRenderFiles(loaded)
            if (chapterFiles.isEmpty()) {
                val composed = composeAndExportChapter(
                    projectId = projectId,
                    chapterId = chapterId,
                    exportPdf = false,
                    exportCbz = false
                )
                check(composed.createdAtMs == loaded.createdAtMs && composed.contentVersion == loaded.contentVersion) {
                    "合集排版期间章节已变更：$chapterId"
                }
                sources += composed
                chapterFiles = collectExistingChapterRenderFiles(composed)
            } else sources += loaded
            check(chapterFiles.isNotEmpty()) { "章节 $chapterId 缺页" }
            collectedFiles += chapterFiles
        }

        val firstChapter = sources.first()
        val safeBaseName = sanitizeFileToken(omnibusTitle).take(50).dropLastWhile { it.isHighSurrogate() } + "_" + UUID.randomUUID()
        val resolvedTitle = omnibusTitle.trim().ifBlank { safeBaseName }
        val staging = comicStore.createOmnibusStaging()
        val published = try {
            val files = mutableListOf<File>()
            if (exportPdf) {
                currentCoroutineContext().ensureActive()
                val pdf = File(staging, "$safeBaseName.pdf")
                withComicCancellation(firstChapter.rightToLeft) { pdfExporter(collectedFiles, pdf) }
                files += pdf
            }
            if (exportCbz) {
                currentCoroutineContext().ensureActive()
                val meta = firstChapter.copy(id = safeBaseName, chapterNumber = 1, title = resolvedTitle)
                files += ComicExporter.exportImagesToCbz(meta, collectedFiles, File(staging, "$safeBaseName.cbz"))
            }
            checkProject(projectId)
            comicStore.publishOmnibus(projectId, sources, files, currentCoroutineContext()[Job])
        } finally {
            staging.deleteRecursively()
        }
        OmnibusExportResult(
            projectId = projectId,
            omnibusTitle = resolvedTitle,
            chapterIds = chapterIds.toList(),
            totalPageCount = collectedFiles.size,
            exportedPdfPath = published.singleOrNull { it.extension == "pdf" }?.absolutePath.orEmpty(),
            exportedCbzPath = published.singleOrNull { it.extension == "cbz" }?.absolutePath.orEmpty(),
            sourceImagePaths = collectedFiles.map { it.absolutePath }
        )
    }

    private suspend fun invokePanelGenerator(
        panel: ComicPanel,
        artStyle: ComicArtStyle,
        referenceImagePaths: List<String>,
        targetFile: File,
        seed: Long?
    ): File {
        val seeded = seededPanelImageGenerator
        suspend fun generateFile(): File {
            // Kotlin 2.0's suspend SAM bridge can box Result again on an immediate return.
            val result: Result<*> = if (seeded != null) {
                seeded.generatePanelImage(panel, artStyle, referenceImagePaths, targetFile, seed)
            } else {
                panelImageGenerator(panel, artStyle, referenceImagePaths, targetFile)
            }
            val value = result.getOrThrow()
            return (if (value is Result<*>) value.getOrThrow() else value) as File
        }
        return if (seed == null) generateFile() else withContext(ComicRenderSeedElement(seed)) { generateFile() }
    }

    private fun resolveReferencePaths(
        panel: ComicPanel,
        characterPortraitMap: Map<String, String>,
        sceneReferenceMap: Map<String, String> = emptyMap()
    ): List<String> {
        val refs = LinkedHashSet<String>()

        if (characterPortraitMap.isNotEmpty() && panel.characterNames.isNotEmpty()) {
            val normalizedCharMap = characterPortraitMap.entries
                .associate { (k, v) -> k.trim().lowercase(Locale.ROOT) to v.trim() }
            for (name in panel.characterNames) {
                val direct = characterPortraitMap[name]?.trim()
                val fallback = normalizedCharMap[name.trim().lowercase(Locale.ROOT)]
                val resolved = (direct ?: fallback)?.takeIf { it.isNotEmpty() }
                if (resolved != null) {
                    refs += resolved
                }
            }
        }

        val sceneName = panel.sceneName.trim()
        if (sceneReferenceMap.isNotEmpty() && sceneName.isNotEmpty()) {
            val normalizedSceneMap = sceneReferenceMap.entries
                .associate { (k, v) -> k.trim().lowercase(Locale.ROOT) to v.trim() }
            val directScene = sceneReferenceMap[panel.sceneName]?.trim()
                ?: sceneReferenceMap[sceneName]?.trim()
            val fallbackScene = normalizedSceneMap[sceneName.lowercase(Locale.ROOT)]
            val resolvedScene = (directScene ?: fallbackScene)?.takeIf { it.isNotEmpty() }
            if (resolvedScene != null) {
                refs += resolvedScene
            }
        }

        return refs.toList()
    }

    private fun applyAppearanceAnchors(
        panel: ComicPanel,
        characterAppearanceAnchors: Map<String, String>
    ): ComicPanel {
        if (characterAppearanceAnchors.isEmpty() || panel.characterNames.isEmpty()) {
            return panel
        }
        val normalizedAnchors = characterAppearanceAnchors.entries
            .associate { (k, v) -> k.trim().lowercase(Locale.ROOT) to v.trim() }
        val basePrompt = panel.visualPrompt.trim()
        val baseLower = basePrompt.lowercase(Locale.ROOT)

        val matchedEntries = mutableListOf<String>()
        val seenNames = HashSet<String>()
        for (rawName in panel.characterNames) {
            val cleanName = rawName.trim()
            if (cleanName.isEmpty()) continue
            val lowerName = cleanName.lowercase(Locale.ROOT)
            if (!seenNames.add(lowerName)) continue

            val anchor = (characterAppearanceAnchors[rawName]?.trim()
                ?: characterAppearanceAnchors[cleanName]?.trim()
                ?: normalizedAnchors[lowerName])
                ?.takeIf { it.isNotEmpty() }
                ?: continue

            if (!baseLower.contains(anchor.lowercase(Locale.ROOT))) {
                matchedEntries += "$cleanName ($anchor)"
            }
        }

        if (matchedEntries.isEmpty()) {
            return panel
        }

        val anchorClause = "Character appearance lock: ${matchedEntries.joinToString("; ")}"
        val combinedPrompt = if (basePrompt.isEmpty()) {
            anchorClause
        } else {
            "$basePrompt. $anchorClause"
        }
        return panel.copy(visualPrompt = combinedPrompt)
    }

    private fun buildAutoHealPrompt(basePrompt: String, suggestedFix: String): String {
        val cleanBase = basePrompt.trim()
        val cleanFix = suggestedFix.trim()
        if (cleanFix.isEmpty()) return cleanBase
        if (cleanBase.isEmpty()) return cleanFix
        return "$cleanBase. Quality fix: $cleanFix"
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

        suspend fun resolveAll(rawPaths: List<String>, verifyTarget: () -> Unit = {}): List<String> {
            if (rawPaths.isEmpty()) return emptyList()
            val result = LinkedHashSet<String>()
            for (raw in rawPaths) {
                currentCoroutineContext().ensureActive()
                val resolved = resolveSingle(raw, verifyTarget)
                if (resolved.isNotEmpty()) {
                    result += resolved
                }
            }
            return result.toList()
        }

        private suspend fun resolveSingle(rawPath: String, verifyTarget: () -> Unit): String {
            val trimmed = rawPath.trim()
            if (trimmed.isEmpty()) return ""
            if (isRemoteHttpUrl(trimmed) || uploader == null) {
                return trimmed
            }

            val file = File(trimmed)
            if (!file.exists() || !file.isFile || file.length() <= 0L) {
                throw IOException("参考图不存在：${file.name}")
            }

            val cacheKey = runCatching { file.canonicalPath }.getOrElse { file.absolutePath }
            uploadedUrlCache[cacheKey]?.let { return it }

            val fileMutex = pathLocks.computeIfAbsent(cacheKey) { Mutex() }
            return fileMutex.withLock {
                uploadedUrlCache[cacheKey]?.let { return@withLock it }
                currentCoroutineContext().ensureActive()
                verifyTarget()
                val uploadedUrl = uploader.invoke(file)?.trim()
                currentCoroutineContext().ensureActive()
                if (!uploadedUrl.isNullOrBlank() && isRemoteHttpUrl(uploadedUrl)) {
                    uploadedUrlCache[cacheKey] = uploadedUrl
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
        private fun checkRemoteProvider(config: ImageModelConfig) {
            check(config.providerType != ImageProviderType.LOCAL_KEYFRAME && config.apiKey.isNotBlank()) {
                "请配置远程生图模型和密钥，本地占位图无法作为漫画成品"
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
                val compiledPrompt = artStyle.compilePanelPrompt(panel)
                val aspectRatio = mapPanelAspectToRatio(panel.aspect)
                val resolvedRefs = uploadSession.resolveAll(referenceImagePaths)
                check(resolvedRefs.all(::isRemoteHttpUrl)) { "参考图未上传，请检查图床配置" }
                val generated = imageGenerationService.forComicStaging(dir).generateKeyframe(
                    config = effective,
                    prompt = compiledPrompt,
                    shotLabel = "漫画格 #${panel.panelIndex + 1}",
                    outputName = temp.name,
                    referenceImageUrls = resolvedRefs,
                    aspectRatio = aspectRatio,
                    seed = seed,
                    negativePrompt = artStyle.negativePrompt
                )
                check(generated.usedRemote && generated.localFile == temp) { "本地占位图不可作为漫画成品" }
                java.nio.file.Files.move(temp.toPath(), outputFile.toPath(), java.nio.file.StandardCopyOption.ATOMIC_MOVE)
                Result.success(outputFile)
            } catch (t: Exception) {
                t.rethrowComicStop()
                Result.failure(t)
            } finally {
                temp.delete()
            }
        }

        internal fun mapPanelAspectToRatio(aspect: ComicPanelAspect): String = when (aspect) {
            ComicPanelAspect.WIDE_16_9 -> "16:9"
            ComicPanelAspect.STANDARD_4_3 -> "4:3"
            ComicPanelAspect.SQUARE_1_1 -> "1:1"
            ComicPanelAspect.PORTRAIT_3_4 -> "3:4"
            ComicPanelAspect.TALL_9_16 -> "9:16"
        }
    }
}
