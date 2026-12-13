package com.huangguo.drama.comic

import com.huangguo.drama.agent.AgentLlmBackend
import com.huangguo.drama.agent.AgentModelProfile
import com.huangguo.drama.data.remote.ImageGenerationService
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
        seed: Long? = null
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
    private val pdfExporter: (List<File>, File) -> File = ComicExporter::exportImagesToPdf
) {

    constructor(
        comicStore: ComicBookStore,
        llmBackend: AgentLlmBackend? = null,
        seededGenerator: PanelImageGenerator,
        pageRenderer: ComicPageRenderer = ComicPageRenderer(),
        referenceImageUploader: (suspend (File) -> String?)? = null,
        pdfExporter: (List<File>, File) -> File = ComicExporter::exportImagesToPdf
    ) : this(
        comicStore = comicStore,
        llmBackend = llmBackend,
        panelImageGenerator = { panel, artStyle, refs, out ->
            seededGenerator.generatePanelImage(panel, artStyle, refs, out, null)
        },
        pageRenderer = pageRenderer,
        referenceImageUploader = referenceImageUploader,
        seededPanelImageGenerator = seededGenerator,
        pdfExporter = pdfExporter
    )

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
        chapterNumber: Int = 1
    ): ComicChapter {
        currentCoroutineContext().ensureActive()

        val canCallLlm = llmBackend != null &&
            llmProfile != null &&
            (!llmProfile.requiresApiKey || apiKey.isNotBlank())

        val chapter = if (canCallLlm) {
            try {
                val messages = ComicScriptAdapter.buildComicScriptMessages(
                    chapterTitle = chapterTitle,
                    chapterText = chapterText,
                    artStyle = artStyle,
                    format = format,
                    characters = characters,
                    scenes = scenes
                )
                val turn = llmBackend!!.completeWithTools(
                    profile = llmProfile!!,
                    apiKey = apiKey,
                    messages = messages,
                    tools = emptyList()
                )
                ComicScriptAdapter.parseComicChapterFromLlmJson(
                    rawText = turn.content,
                    projectId = projectId,
                    chapterId = chapterId,
                    chapterTitle = chapterTitle,
                    format = format,
                    artStyle = artStyle,
                    chapterNumber = chapterNumber
                )
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                ComicScriptAdapter.buildFallbackComicChapter(
                    projectId = projectId,
                    chapterId = chapterId,
                    chapterTitle = chapterTitle,
                    chapterText = chapterText,
                    format = format,
                    artStyle = artStyle,
                    characters = characters,
                    scenes = scenes,
                    chapterNumber = chapterNumber
                )
            }
        } else {
            ComicScriptAdapter.buildFallbackComicChapter(
                projectId = projectId,
                chapterId = chapterId,
                chapterTitle = chapterTitle,
                chapterText = chapterText,
                format = format,
                artStyle = artStyle,
                characters = characters,
                scenes = scenes,
                chapterNumber = chapterNumber
            )
        }

        comicStore.saveChapter(chapter)
        return chapter
    }

    /**
     * 渲染章节所有分格图片。
     * - 支持断点续跑：若某格已为 [ComicPanelStatus.READY] 且对应本地文件存在且非空，自动跳过。
     * - 通过 [maxConcurrency] 控制并发度，使用互斥锁保护落盘与进度回调。
     * - 支持角色立绘 + 场景概念图参考、本地参考图自动上传桥接、角色外貌/服装锚定、固定种子、失败重试、
     *   质检评分与定向自愈，以及取消时将 [ComicPanelStatus.RENDERING] 回滚为 [ComicPanelStatus.PENDING]。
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
        autoHealFailedPanels: Boolean = false
    ): ComicChapter {
        currentCoroutineContext().ensureActive()

        val initialChapter = comicStore.loadChapter(projectId, chapterId)
            ?: throw IllegalStateException("找不到待渲染漫画章节: projectId=$projectId, chapterId=$chapterId")

        val total = initialChapter.panels.size
        if (total == 0) return initialChapter

        val semaphore = Semaphore(maxConcurrency.coerceAtLeast(1))
        val stateMutex = Mutex()
        val updatedPanels = initialChapter.panels.toMutableList()
        val uploadSession = ReferenceUploadSession(referenceImageUploader)
        var completedCount = 0

        try {
            coroutineScope {
                val jobs = initialChapter.panels.mapIndexed { idx, originalPanel ->
                    async {
                        currentCoroutineContext().ensureActive()

                        if (isPanelAlreadyRendered(originalPanel)) {
                            stateMutex.withLock {
                                completedCount++
                                onProgress(completedCount, total, originalPanel)
                            }
                            return@async
                        }

                        semaphore.withPermit {
                            currentCoroutineContext().ensureActive()

                            val renderingPanel = originalPanel.copy(
                                status = ComicPanelStatus.RENDERING,
                                errorMessage = ""
                            )
                            stateMutex.withLock {
                                updatedPanels[idx] = renderingPanel
                                comicStore.updatePanel(projectId, chapterId, renderingPanel.id) { renderingPanel }
                            }

                            val finalPanel = try {
                                val rawRefPaths = resolveReferencePaths(
                                    panel = renderingPanel,
                                    characterPortraitMap = characterPortraitMap,
                                    sceneReferenceMap = sceneReferenceMap
                                )
                                val resolvedRefs = uploadSession.resolveAll(rawRefPaths)
                                val panelForGen = applyAppearanceAnchors(renderingPanel, characterAppearanceAnchors)
                                val targetFile = comicStore.panelImageFile(
                                    projectId = projectId,
                                    chapterId = chapterId,
                                    panelId = renderingPanel.id,
                                    revision = renderingPanel.revision
                                )
                                targetFile.parentFile?.mkdirs()

                                val result = invokeGeneratorWithRetries(
                                    panel = panelForGen,
                                    artStyle = initialChapter.artStyle,
                                    referenceImagePaths = resolvedRefs,
                                    targetFile = targetFile,
                                    seed = seed,
                                    maxRetries = maxRetriesPerPanel,
                                    defaultFailureMessage = "分格图片生成失败"
                                )
                                val generatedFile = result.getOrNull()
                                val renderedPanel = if (result.isSuccess && generatedFile != null) {
                                    renderingPanel.copy(
                                        status = ComicPanelStatus.READY,
                                        imagePath = generatedFile.absolutePath,
                                        errorMessage = ""
                                    )
                                } else {
                                    renderingPanel.copy(
                                        status = ComicPanelStatus.FAILED,
                                        errorMessage = result.exceptionOrNull()?.message?.takeIf { it.isNotBlank() }
                                            ?: "分格图片生成失败"
                                    )
                                }

                                evaluateAndOptionallyHealPanel(
                                    projectId = projectId,
                                    chapterId = chapterId,
                                    panel = renderedPanel,
                                    artStyle = initialChapter.artStyle,
                                    referenceImagePaths = resolvedRefs,
                                    characterAppearanceAnchors = characterAppearanceAnchors,
                                    seed = seed,
                                    maxRetries = maxRetriesPerPanel,
                                    qualityGate = qualityGate,
                                    qualityLlmProfile = qualityLlmProfile,
                                    qualityApiKey = qualityApiKey,
                                    autoHealFailedPanels = autoHealFailedPanels
                                )
                            } catch (ce: CancellationException) {
                                rollbackRenderingPanel(projectId, chapterId, renderingPanel.id)
                                throw ce
                            } catch (err: Throwable) {
                                renderingPanel.copy(
                                    status = ComicPanelStatus.FAILED,
                                    errorMessage = err.message?.takeIf { it.isNotBlank() } ?: "分格图片生成异常"
                                )
                            }

                            stateMutex.withLock {
                                updatedPanels[idx] = finalPanel
                                comicStore.updatePanel(projectId, chapterId, finalPanel.id) { finalPanel }
                                completedCount++
                                onProgress(completedCount, total, finalPanel)
                            }
                        }
                    }
                }
                jobs.awaitAll()
            }
        } catch (ce: CancellationException) {
            rollbackAllRenderingPanels(projectId, chapterId)
            throw ce
        }

        val latestChapter = comicStore.loadChapter(projectId, chapterId) ?: initialChapter
        val renderedById = updatedPanels.associateBy { it.id }
        val mergedPanels = latestChapter.panels.map { existing ->
            val rendered = renderedById[existing.id] ?: return@map existing
            existing.copy(
                imagePath = rendered.imagePath,
                status = rendered.status,
                errorMessage = rendered.errorMessage,
                revision = rendered.revision,
                qualityScore = rendered.qualityScore
            )
        }
        val finalChapter = latestChapter.copy(
            panels = mergedPanels,
            updatedAtMs = System.currentTimeMillis()
        )
        comicStore.saveChapter(finalChapter)
        return finalChapter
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
        autoHealFailedPanels: Boolean = false
    ): ComicChapter {
        currentCoroutineContext().ensureActive()

        val chapter = comicStore.loadChapter(projectId, chapterId)
            ?: throw IllegalStateException("找不到漫画章节: projectId=$projectId, chapterId=$chapterId")

        val targetIdx = chapter.panels.indexOfFirst { it.id == panelId }
        if (targetIdx < 0) {
            throw IllegalArgumentException("章节 $chapterId 中不存在分格: $panelId")
        }

        val existing = chapter.panels[targetIdx]
        val nextRevision = existing.revision + 1
        val effectivePrompt = promptOverride?.trim()?.takeIf { it.isNotEmpty() } ?: existing.visualPrompt

        val renderingPanel = existing.copy(
            visualPrompt = effectivePrompt,
            revision = nextRevision,
            status = ComicPanelStatus.RENDERING,
            errorMessage = ""
        )
        comicStore.updatePanel(projectId, chapterId, panelId) { renderingPanel }

        val uploadSession = ReferenceUploadSession(referenceImageUploader)

        val updatedPanel = try {
            val rawRefPaths = resolveReferencePaths(
                panel = renderingPanel,
                characterPortraitMap = characterPortraitMap,
                sceneReferenceMap = sceneReferenceMap
            )
            val resolvedRefs = uploadSession.resolveAll(rawRefPaths)
            val panelForGen = applyAppearanceAnchors(renderingPanel, characterAppearanceAnchors)
            val targetFile = comicStore.panelImageFile(
                projectId = projectId,
                chapterId = chapterId,
                panelId = renderingPanel.id,
                revision = renderingPanel.revision
            )
            targetFile.parentFile?.mkdirs()

            val result = invokeGeneratorWithRetries(
                panel = panelForGen,
                artStyle = chapter.artStyle,
                referenceImagePaths = resolvedRefs,
                targetFile = targetFile,
                seed = seed,
                maxRetries = maxRetriesPerPanel,
                defaultFailureMessage = "单格重绘失败"
            )
            val generatedFile = result.getOrNull()
            val renderedPanel = if (result.isSuccess && generatedFile != null) {
                renderingPanel.copy(
                    status = ComicPanelStatus.READY,
                    imagePath = generatedFile.absolutePath,
                    errorMessage = ""
                )
            } else {
                renderingPanel.copy(
                    status = ComicPanelStatus.FAILED,
                    errorMessage = result.exceptionOrNull()?.message?.takeIf { it.isNotBlank() } ?: "单格重绘失败"
                )
            }

            evaluateAndOptionallyHealPanel(
                projectId = projectId,
                chapterId = chapterId,
                panel = renderedPanel,
                artStyle = chapter.artStyle,
                referenceImagePaths = resolvedRefs,
                characterAppearanceAnchors = characterAppearanceAnchors,
                seed = seed,
                maxRetries = maxRetriesPerPanel,
                qualityGate = qualityGate,
                qualityLlmProfile = qualityLlmProfile,
                qualityApiKey = qualityApiKey,
                autoHealFailedPanels = autoHealFailedPanels
            )
        } catch (ce: CancellationException) {
            rollbackRenderingPanel(projectId, chapterId, panelId)
            throw ce
        } catch (err: Throwable) {
            renderingPanel.copy(
                status = ComicPanelStatus.FAILED,
                errorMessage = err.message?.takeIf { it.isNotBlank() } ?: "单格重绘异常"
            )
        }

        val latestChapter = comicStore.loadChapter(projectId, chapterId) ?: chapter
        val mergedPanels = latestChapter.panels.map { current ->
            if (current.id == panelId) {
                current.copy(
                    visualPrompt = updatedPanel.visualPrompt,
                    imagePath = updatedPanel.imagePath,
                    status = updatedPanel.status,
                    errorMessage = updatedPanel.errorMessage,
                    revision = updatedPanel.revision,
                    qualityScore = updatedPanel.qualityScore
                )
            } else {
                current
            }
        }
        val updatedChapter = latestChapter.copy(
            panels = mergedPanels,
            updatedAtMs = System.currentTimeMillis()
        )
        comicStore.saveChapter(updatedChapter)
        return updatedChapter
    }

    /**
     * 合成条漫长图或页漫分页，并按需导出 PDF / CBZ，写回 [ComicChapter]。
     */
    suspend fun composeAndExportChapter(
        projectId: String,
        chapterId: String,
        exportPdf: Boolean = false,
        exportCbz: Boolean = false
    ): ComicChapter {
        currentCoroutineContext().ensureActive()

        val chapter = comicStore.loadChapter(projectId, chapterId)
            ?: throw IllegalStateException("找不到待导出漫画章节: projectId=$projectId, chapterId=$chapterId")

        val exportsDir = comicStore.exportsDir(projectId, chapterId).apply { mkdirs() }

        val renderedFiles = try {
            when (chapter.format) {
                ComicFormat.WEBTOON_STRIP -> pageRenderer.renderWebtoonStrips(chapter, exportsDir)
                ComicFormat.MANGA_PAGE -> pageRenderer.renderMangaPages(chapter, exportsDir)
            }
        } catch (ce: CancellationException) {
            throw ce
        }

        val basePages = if (chapter.pages.isEmpty()) {
            ComicScriptAdapter.autoAssignPages(chapter.panels, chapter.format)
        } else {
            chapter.pages
        }

        val updatedPages = if (chapter.format == ComicFormat.MANGA_PAGE) {
            basePages.mapIndexed { idx, page ->
                val filePath = renderedFiles.getOrNull(idx)?.absolutePath.orEmpty()
                if (filePath.isNotEmpty()) {
                    page.copy(renderedPagePath = filePath)
                } else {
                    page
                }
            }
        } else {
            basePages
        }

        val exportedStripPaths = if (chapter.format == ComicFormat.WEBTOON_STRIP) {
            renderedFiles.map { it.absolutePath }
        } else {
            chapter.exportedStripPaths
        }

        var exportedPdfPath = chapter.exportedPdfPath
        var exportedCbzPath = chapter.exportedCbzPath

        if (exportPdf && renderedFiles.isNotEmpty()) {
            try {
                val pdfFile = File(exportsDir, "${sanitizeFileToken(chapterId)}.pdf")
                pdfExporter(renderedFiles, pdfFile)
                exportedPdfPath = pdfFile.absolutePath
            } catch (ce: CancellationException) {
                throw ce
            }
        }

        if (exportCbz && renderedFiles.isNotEmpty()) {
            try {
                val cbzFile = File(exportsDir, "${sanitizeFileToken(chapterId)}.cbz")
                ComicExporter.exportImagesToCbz(chapter, renderedFiles, cbzFile)
                exportedCbzPath = cbzFile.absolutePath
            } catch (ce: CancellationException) {
                throw ce
            }
        }

        val latestChapter = comicStore.loadChapter(projectId, chapterId) ?: chapter
        val updatedChapter = latestChapter.copy(
            pages = if (latestChapter.format == chapter.format) updatedPages else latestChapter.pages,
            exportedStripPaths = exportedStripPaths,
            exportedPdfPath = exportedPdfPath,
            exportedCbzPath = exportedCbzPath,
            updatedAtMs = System.currentTimeMillis()
        )
        comicStore.saveChapter(updatedChapter)
        return updatedChapter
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
    ): OmnibusExportResult {
        currentCoroutineContext().ensureActive()
        require(chapterIds.isNotEmpty()) { "合集导出的 chapterIds 不能为空" }

        val collectedFiles = mutableListOf<File>()
        var firstChapter: ComicChapter? = null

        for (chapterId in chapterIds) {
            currentCoroutineContext().ensureActive()
            val loaded = comicStore.loadChapter(projectId, chapterId)
                ?: throw IllegalStateException("找不到待合集导出的漫画章节: projectId=$projectId, chapterId=$chapterId")
            if (firstChapter == null) {
                firstChapter = loaded
            }

            var chapterFiles = collectExistingChapterRenderFiles(loaded)
            if (chapterFiles.isEmpty()) {
                val composed = composeAndExportChapter(
                    projectId = projectId,
                    chapterId = chapterId,
                    exportPdf = false,
                    exportCbz = false
                )
                chapterFiles = collectExistingChapterRenderFiles(composed)
            }
            collectedFiles += chapterFiles
        }

        if (collectedFiles.isEmpty()) {
            throw IllegalStateException("合集导出失败：所选章节均无可用已渲染页面或长图")
        }

        val firstExportsDir = comicStore.exportsDir(projectId, chapterIds.first())
        val projectDir = firstExportsDir.parentFile?.parentFile
            ?: throw IllegalStateException("无法解析项目漫画根目录: projectId=$projectId")
        val omnibusDir = File(projectDir, OMNIBUS_DIR_NAME).apply { mkdirs() }

        val safeBaseName = sanitizeFileToken(omnibusTitle).ifBlank { OMNIBUS_DIR_NAME }
        val resolvedTitle = omnibusTitle.trim().ifBlank { safeBaseName }

        var exportedPdfPath = ""
        var exportedCbzPath = ""

        if (exportPdf) {
            currentCoroutineContext().ensureActive()
            val pdfFile = File(omnibusDir, "$safeBaseName.pdf")
            pdfExporter(collectedFiles, pdfFile)
            exportedPdfPath = pdfFile.absolutePath
        }

        if (exportCbz) {
            currentCoroutineContext().ensureActive()
            val cbzFile = File(omnibusDir, "$safeBaseName.cbz")
            val referenceChapter = firstChapter!!
            val omnibusMetaChapter = ComicChapter(
                id = safeBaseName,
                projectId = projectId,
                chapterNumber = 1,
                title = resolvedTitle,
                format = referenceChapter.format,
                artStyle = referenceChapter.artStyle
            )
            ComicExporter.exportImagesToCbz(omnibusMetaChapter, collectedFiles, cbzFile)
            exportedCbzPath = cbzFile.absolutePath
        }

        return OmnibusExportResult(
            projectId = projectId,
            omnibusTitle = resolvedTitle,
            chapterIds = chapterIds.toList(),
            totalPageCount = collectedFiles.size,
            exportedPdfPath = exportedPdfPath,
            exportedCbzPath = exportedCbzPath,
            sourceImagePaths = collectedFiles.map { it.absolutePath }
        )
    }

    private suspend fun invokeGeneratorWithRetries(
        panel: ComicPanel,
        artStyle: ComicArtStyle,
        referenceImagePaths: List<String>,
        targetFile: File,
        seed: Long?,
        maxRetries: Int,
        defaultFailureMessage: String
    ): Result<File> {
        val totalAttempts = 1 + maxRetries.coerceAtLeast(0)
        var lastError: Throwable? = null

        for (attempt in 0 until totalAttempts) {
            currentCoroutineContext().ensureActive()
            val attemptResult = try {
                val rawResult = invokePanelGenerator(
                    panel = panel,
                    artStyle = artStyle,
                    referenceImagePaths = referenceImagePaths,
                    targetFile = targetFile,
                    seed = seed
                )
                val err = rawResult.exceptionOrNull()
                if (err is CancellationException) {
                    throw err
                }
                val file = rawResult.getOrNull()
                if (rawResult.isSuccess && file != null && file.exists() && file.length() > 0L) {
                    return Result.success(file)
                }
                Result.failure<File>(err ?: IllegalStateException(defaultFailureMessage))
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                Result.failure(t)
            }

            lastError = attemptResult.exceptionOrNull()
            if (attempt < totalAttempts - 1) {
                delay(RETRY_BACKOFF_BASE_MS * (attempt + 1))
            }
        }

        return Result.failure(lastError ?: IllegalStateException(defaultFailureMessage))
    }

    private suspend fun invokePanelGenerator(
        panel: ComicPanel,
        artStyle: ComicArtStyle,
        referenceImagePaths: List<String>,
        targetFile: File,
        seed: Long?
    ): Result<File> {
        val seeded = seededPanelImageGenerator
        return if (seeded != null) {
            if (seed != null) {
                withContext(ComicRenderSeedElement(seed)) {
                    seeded.generatePanelImage(panel, artStyle, referenceImagePaths, targetFile, seed)
                }
            } else {
                seeded.generatePanelImage(panel, artStyle, referenceImagePaths, targetFile, null)
            }
        } else if (seed != null) {
            withContext(ComicRenderSeedElement(seed)) {
                panelImageGenerator(panel, artStyle, referenceImagePaths, targetFile)
            }
        } else {
            panelImageGenerator(panel, artStyle, referenceImagePaths, targetFile)
        }
    }

    private suspend fun evaluateAndOptionallyHealPanel(
        projectId: String,
        chapterId: String,
        panel: ComicPanel,
        artStyle: ComicArtStyle,
        referenceImagePaths: List<String>,
        characterAppearanceAnchors: Map<String, String>,
        seed: Long?,
        maxRetries: Int,
        qualityGate: ComicQualityGate?,
        qualityLlmProfile: AgentModelProfile?,
        qualityApiKey: String,
        autoHealFailedPanels: Boolean
    ): ComicPanel {
        if (qualityGate == null || panel.status != ComicPanelStatus.READY) {
            return panel
        }

        currentCoroutineContext().ensureActive()
        val initialReport = qualityGate.inspectPanel(
            panel = panel,
            artStyle = artStyle,
            visionProfile = qualityLlmProfile,
            apiKey = qualityApiKey
        )
        val evaluated = panel.copy(qualityScore = initialReport.score)

        if (!autoHealFailedPanels || initialReport.passed || initialReport.suggestedPromptFix.isBlank()) {
            return evaluated
        }

        currentCoroutineContext().ensureActive()
        val healRevision = evaluated.revision + 1
        val healedPrompt = buildAutoHealPrompt(evaluated.visualPrompt, initialReport.suggestedPromptFix)
        val healPanelForGen = applyAppearanceAnchors(
            panel = evaluated.copy(
                visualPrompt = healedPrompt,
                revision = healRevision
            ),
            characterAppearanceAnchors = characterAppearanceAnchors
        )
        val healTargetFile = comicStore.panelImageFile(
            projectId = projectId,
            chapterId = chapterId,
            panelId = evaluated.id,
            revision = healRevision
        )
        healTargetFile.parentFile?.mkdirs()

        val healResult = invokeGeneratorWithRetries(
            panel = healPanelForGen,
            artStyle = artStyle,
            referenceImagePaths = referenceImagePaths,
            targetFile = healTargetFile,
            seed = seed,
            maxRetries = maxRetries,
            defaultFailureMessage = "质检自愈重绘失败"
        )
        val healedFile = healResult.getOrNull() ?: return evaluated

        val healedReady = evaluated.copy(
            revision = healRevision,
            imagePath = healedFile.absolutePath,
            status = ComicPanelStatus.READY,
            errorMessage = ""
        )
        val healedReport = qualityGate.inspectPanel(
            panel = healedReady,
            artStyle = artStyle,
            visionProfile = qualityLlmProfile,
            apiKey = qualityApiKey
        )
        return healedReady.copy(qualityScore = healedReport.score)
    }

    private fun rollbackRenderingPanel(
        projectId: String,
        chapterId: String,
        panelId: String
    ) {
        runCatching {
            comicStore.updatePanel(projectId, chapterId, panelId) { current ->
                if (current.status == ComicPanelStatus.RENDERING) {
                    current.copy(
                        status = ComicPanelStatus.PENDING,
                        errorMessage = ""
                    )
                } else {
                    current
                }
            }
        }
    }

    private fun rollbackAllRenderingPanels(
        projectId: String,
        chapterId: String
    ) {
        runCatching {
            val current = comicStore.loadChapter(projectId, chapterId) ?: return
            if (current.panels.none { it.status == ComicPanelStatus.RENDERING }) return
            val rolledBack = current.copy(
                panels = current.panels.map { panel ->
                    if (panel.status == ComicPanelStatus.RENDERING) {
                        panel.copy(status = ComicPanelStatus.PENDING, errorMessage = "")
                    } else {
                        panel
                    }
                },
                updatedAtMs = System.currentTimeMillis()
            )
            comicStore.saveChapter(rolledBack)
        }
    }

    private fun collectExistingChapterRenderFiles(chapter: ComicChapter): List<File> {
        val rawPaths = when (chapter.format) {
            ComicFormat.WEBTOON_STRIP -> chapter.exportedStripPaths
            ComicFormat.MANGA_PAGE -> chapter.pages
                .sortedBy { it.pageIndex }
                .map { it.renderedPagePath }
        }
        return rawPaths
            .asSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .map { File(it) }
            .filter { it.exists() && it.isFile && it.length() > 0L }
            .toList()
    }

    private fun isPanelAlreadyRendered(panel: ComicPanel): Boolean {
        if (panel.status != ComicPanelStatus.READY) return false
        val path = panel.imagePath.trim()
        if (path.isEmpty()) return false
        val file = File(path)
        return file.exists() && file.isFile && file.length() > 0L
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

        suspend fun resolveAll(rawPaths: List<String>): List<String> {
            if (rawPaths.isEmpty()) return emptyList()
            val result = LinkedHashSet<String>()
            for (raw in rawPaths) {
                currentCoroutineContext().ensureActive()
                val resolved = resolveSingle(raw)
                if (resolved.isNotEmpty()) {
                    result += resolved
                }
            }
            return result.toList()
        }

        private suspend fun resolveSingle(rawPath: String): String {
            val trimmed = rawPath.trim()
            if (trimmed.isEmpty()) return ""
            if (isRemoteHttpUrl(trimmed) || uploader == null) {
                return trimmed
            }

            val file = File(trimmed)
            if (!file.exists() || !file.isFile || file.length() <= 0L) {
                return trimmed
            }

            val cacheKey = runCatching { file.canonicalPath }.getOrElse { file.absolutePath }
            uploadedUrlCache[cacheKey]?.let { return it }

            val fileMutex = pathLocks.computeIfAbsent(cacheKey) { Mutex() }
            return fileMutex.withLock {
                uploadedUrlCache[cacheKey]?.let { return@withLock it }
                currentCoroutineContext().ensureActive()
                val uploadedUrl = try {
                    uploader.invoke(file)?.trim()
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Throwable) {
                    null
                }
                if (!uploadedUrl.isNullOrBlank() && isRemoteHttpUrl(uploadedUrl)) {
                    uploadedUrlCache[cacheKey] = uploadedUrl
                    uploadedUrl
                } else {
                    trimmed
                }
            }
        }
    }

    companion object {
        private const val DEFAULT_MAX_CONCURRENCY = 2
        private const val DEFAULT_MAX_RETRIES_PER_PANEL = 1
        private const val RETRY_BACKOFF_BASE_MS = 100L
        private const val OMNIBUS_DIR_NAME = "omnibus"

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
            return { panel, artStyle, referenceImagePaths, outputFile ->
                val effectiveSeed = seed ?: currentCoroutineContext()[ComicRenderSeedElement]?.seed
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
            }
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
            return PanelImageGenerator { panel, artStyle, referenceImagePaths, outputFile, seed ->
                val effectiveSeed = seed ?: currentCoroutineContext()[ComicRenderSeedElement]?.seed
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
            }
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
            return try {
                val compiledPrompt = artStyle.compilePanelPrompt(panel)
                val aspectRatio = mapPanelAspectToRatio(panel.aspect)
                val resolvedRefs = uploadSession.resolveAll(referenceImagePaths)
                val generated = imageGenerationService.generateKeyframe(
                    config = imageConfig,
                    prompt = compiledPrompt,
                    shotLabel = "漫画格 #${panel.panelIndex + 1}",
                    outputName = outputFile.nameWithoutExtension,
                    referenceImageUrls = resolvedRefs,
                    aspectRatio = aspectRatio,
                    seed = seed,
                    negativePrompt = artStyle.negativePrompt
                )
                val sourceFile = generated.localFile
                if (sourceFile.absolutePath != outputFile.absolutePath) {
                    outputFile.parentFile?.mkdirs()
                    sourceFile.copyTo(outputFile, overwrite = true)
                }
                Result.success(outputFile)
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                Result.failure(t)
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
