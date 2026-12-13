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
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import java.io.File
import java.util.Locale

typealias ComicPanelImageGenerator = suspend (
    panel: ComicPanel,
    artStyle: ComicArtStyle,
    referenceImagePaths: List<String>,
    outputFile: File
) -> Result<File>

/**
 * 端到端「小说生成漫画」编排管线：
 * 1. [adaptChapter]: LLM 分镜改编（失败或无 Key 自动降级到本地拆格器）并落盘。
 * 2. [renderChapterPanels]: 断点续跑 + 受控并发逐格出图并实时更新状态与路径。
 * 3. [regenerateSinglePanel]: 单格定向重绘（递增 revision，支持 prompt 覆写）。
 * 4. [composeAndExportChapter]: 合成条漫长图/页漫分页并按需导出 PDF / CBZ。
 */
class ComicGenerationPipeline(
    private val comicStore: ComicBookStore,
    private val llmBackend: AgentLlmBackend? = null,
    private val panelImageGenerator: ComicPanelImageGenerator,
    private val pageRenderer: ComicPageRenderer = ComicPageRenderer()
) {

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
     */
    suspend fun renderChapterPanels(
        projectId: String,
        chapterId: String,
        characterPortraitMap: Map<String, String> = emptyMap(),
        onProgress: (completed: Int, total: Int, panel: ComicPanel) -> Unit = { _, _, _ -> },
        maxConcurrency: Int = DEFAULT_MAX_CONCURRENCY
    ): ComicChapter {
        currentCoroutineContext().ensureActive()

        val initialChapter = comicStore.loadChapter(projectId, chapterId)
            ?: throw IllegalStateException("找不到待渲染漫画章节: projectId=$projectId, chapterId=$chapterId")

        val total = initialChapter.panels.size
        if (total == 0) return initialChapter

        val semaphore = Semaphore(maxConcurrency.coerceAtLeast(1))
        val stateMutex = Mutex()
        val updatedPanels = initialChapter.panels.toMutableList()
        var completedCount = 0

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

                        val refPaths = resolveReferencePaths(renderingPanel, characterPortraitMap)
                        val targetFile = comicStore.panelImageFile(
                            projectId = projectId,
                            chapterId = chapterId,
                            panelId = renderingPanel.id,
                            revision = renderingPanel.revision
                        )
                        targetFile.parentFile?.mkdirs()

                        val finalPanel = try {
                            val result = panelImageGenerator(
                                renderingPanel,
                                initialChapter.artStyle,
                                refPaths,
                                targetFile
                            )
                            val error = result.exceptionOrNull()
                            if (error is CancellationException) {
                                throw error
                            }
                            val generatedFile = result.getOrNull()
                            if (result.isSuccess && generatedFile != null && generatedFile.exists() && generatedFile.length() > 0L) {
                                renderingPanel.copy(
                                    status = ComicPanelStatus.READY,
                                    imagePath = generatedFile.absolutePath,
                                    errorMessage = ""
                                )
                            } else {
                                renderingPanel.copy(
                                    status = ComicPanelStatus.FAILED,
                                    errorMessage = error?.message?.takeIf { it.isNotBlank() } ?: "分格图片生成失败"
                                )
                            }
                        } catch (ce: CancellationException) {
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

        val latestChapter = comicStore.loadChapter(projectId, chapterId) ?: initialChapter
        val renderedById = updatedPanels.associateBy { it.id }
        val mergedPanels = latestChapter.panels.map { existing ->
            val rendered = renderedById[existing.id] ?: return@map existing
            existing.copy(
                imagePath = rendered.imagePath,
                status = rendered.status,
                errorMessage = rendered.errorMessage,
                revision = rendered.revision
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
     */
    suspend fun regenerateSinglePanel(
        projectId: String,
        chapterId: String,
        panelId: String,
        promptOverride: String? = null,
        characterPortraitMap: Map<String, String> = emptyMap()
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

        val refPaths = resolveReferencePaths(renderingPanel, characterPortraitMap)
        val targetFile = comicStore.panelImageFile(
            projectId = projectId,
            chapterId = chapterId,
            panelId = renderingPanel.id,
            revision = renderingPanel.revision
        )
        targetFile.parentFile?.mkdirs()

        val updatedPanel = try {
            val result = panelImageGenerator(
                renderingPanel,
                chapter.artStyle,
                refPaths,
                targetFile
            )
            val error = result.exceptionOrNull()
            if (error is CancellationException) {
                throw error
            }
            val generatedFile = result.getOrNull()
            if (result.isSuccess && generatedFile != null && generatedFile.exists() && generatedFile.length() > 0L) {
                renderingPanel.copy(
                    status = ComicPanelStatus.READY,
                    imagePath = generatedFile.absolutePath,
                    errorMessage = ""
                )
            } else {
                renderingPanel.copy(
                    status = ComicPanelStatus.FAILED,
                    errorMessage = error?.message?.takeIf { it.isNotBlank() } ?: "单格重绘失败"
                )
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (err: Throwable) {
            renderingPanel.copy(
                status = ComicPanelStatus.FAILED,
                errorMessage = err.message?.takeIf { it.isNotBlank() } ?: "单格重绘异常"
            )
        }

        val latestChapter = comicStore.loadChapter(projectId, chapterId) ?: chapter
        val mergedPanels = latestChapter.panels.map { existing ->
            if (existing.id == panelId) {
                existing.copy(
                    visualPrompt = updatedPanel.visualPrompt,
                    imagePath = updatedPanel.imagePath,
                    status = updatedPanel.status,
                    errorMessage = updatedPanel.errorMessage,
                    revision = updatedPanel.revision
                )
            } else {
                existing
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
                ComicExporter.exportImagesToPdf(renderedFiles, pdfFile)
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

    private fun isPanelAlreadyRendered(panel: ComicPanel): Boolean {
        if (panel.status != ComicPanelStatus.READY) return false
        val path = panel.imagePath.trim()
        if (path.isEmpty()) return false
        val file = File(path)
        return file.exists() && file.isFile && file.length() > 0L
    }

    private fun resolveReferencePaths(
        panel: ComicPanel,
        characterPortraitMap: Map<String, String>
    ): List<String> {
        if (characterPortraitMap.isEmpty() || panel.characterNames.isEmpty()) return emptyList()
        val normalizedMap = characterPortraitMap.entries
            .associate { (k, v) -> k.trim().lowercase(Locale.ROOT) to v.trim() }
        return panel.characterNames
            .asSequence()
            .mapNotNull { name ->
                val direct = characterPortraitMap[name]?.trim()
                val fallback = normalizedMap[name.trim().lowercase(Locale.ROOT)]
                (direct ?: fallback)?.takeIf { it.isNotEmpty() }
            }
            .distinct()
            .toList()
    }

    private fun sanitizeFileToken(raw: String): String =
        raw.trim()
            .replace(Regex("""[/\\:*?"<>|\s]+"""), "_")
            .replace("..", "_")
            .trim('_')
            .ifBlank { "comic_chapter" }

    companion object {
        private const val DEFAULT_MAX_CONCURRENCY = 2

        /**
         * 将项目现有的 [ImageGenerationService] 适配为 [ComicPanelImageGenerator]，
         * 方便生产环境一键注入，同时保持管线核心逻辑与网络层解耦。
         */
        fun createImageServicePanelGenerator(
            imageGenerationService: ImageGenerationService,
            imageConfig: ImageModelConfig
        ): ComicPanelImageGenerator = { panel, artStyle, referenceImagePaths, outputFile ->
            try {
                val compiledPrompt = artStyle.compilePanelPrompt(panel)
                val aspectRatio = mapPanelAspectToRatio(panel.aspect)
                val generated = imageGenerationService.generateKeyframe(
                    config = imageConfig,
                    prompt = compiledPrompt,
                    shotLabel = "漫画格 #${panel.panelIndex + 1}",
                    outputName = outputFile.nameWithoutExtension,
                    referenceImageUrls = referenceImagePaths,
                    aspectRatio = aspectRatio,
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
            ComicPanelAspect.STANDARD_4_3 -> "16:9"
            ComicPanelAspect.SQUARE_1_1 -> "1:1"
            ComicPanelAspect.PORTRAIT_3_4 -> "9:16"
            ComicPanelAspect.TALL_9_16 -> "9:16"
        }
    }
}
