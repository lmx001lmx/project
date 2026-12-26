package com.huangguo.drama.comic

import com.huangguo.drama.agent.AgentLlmBackend
import com.huangguo.drama.agent.AgentLlmMessage
import com.huangguo.drama.agent.AgentLlmTurnResult
import com.huangguo.drama.agent.AgentModelProfile
import com.huangguo.drama.agent.AgentProviderKind
import com.huangguo.drama.agent.AgentToolSpec
import com.huangguo.drama.agent.VisionInspectionResult
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.SceneAsset
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.withContext
import com.huangguo.drama.data.OperationCosts
import com.huangguo.drama.data.remote.BudgetExceededException
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.ZipFile

internal class ComicTestImage(
    val width: Int,
    val height: Int,
    private val pixels: IntArray
) {
    fun getRGB(x: Int, y: Int): Int = pixels[y * width + x]
}

internal fun readComicTestImage(file: File): ComicTestImage {
    val imageIoCls = Class.forName("javax.imageio.ImageIO")
    val img = checkNotNull(imageIoCls.getMethod("read", File::class.java).invoke(null, file)) {
        "ImageIO failed to decode ${file.absolutePath}"
    }
    val w = img.javaClass.getMethod("getWidth").invoke(img) as Int
    val h = img.javaClass.getMethod("getHeight").invoke(img) as Int
    val getRgb = img.javaClass.getMethod(
        "getRGB",
        Int::class.javaPrimitiveType,
        Int::class.javaPrimitiveType,
        Int::class.javaPrimitiveType,
        Int::class.javaPrimitiveType,
        IntArray::class.java,
        Int::class.javaPrimitiveType,
        Int::class.javaPrimitiveType
    )
    val pixels = IntArray(w * h)
    getRgb.invoke(img, 0, 0, w, h, pixels, 0, w)
    return ComicTestImage(w, h, pixels)
}

internal fun writeComicTestPng(file: File, marker: Int = 1): File = writeTestImage(file, 64, 48, marker)

internal fun writeBlankComicPng(file: File, width: Int, height: Int): File = writeTestImage(file, width, height, null)

private fun writeTestImage(file: File, width: Int, height: Int, marker: Int?): File {
    file.parentFile?.mkdirs()
    val bufImgCls = Class.forName("java.awt.image.BufferedImage")
    val imageType = bufImgCls.getField(if (marker == null) "TYPE_BYTE_BINARY" else "TYPE_INT_RGB").getInt(null)
    val image = bufImgCls.getConstructor(
        Int::class.javaPrimitiveType,
        Int::class.javaPrimitiveType,
        Int::class.javaPrimitiveType
    ).newInstance(width, height, imageType)
    if (marker != null) {
        val setRgb = bufImgCls.getMethod(
            "setRGB",
            Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType
        )
        for (y in 0 until height) for (x in 0 until width) {
            setRgb.invoke(image, x, y, (marker shl 16) or (x shl 8) or y)
        }
    }
    val imageIoCls = Class.forName("javax.imageio.ImageIO")
    val renderedImgCls = Class.forName("java.awt.image.RenderedImage")
    val writeMethod = imageIoCls.getMethod("write", renderedImgCls, String::class.java, File::class.java)
    check(writeMethod.invoke(null, image, "png", file) == true)
    return file
}

class ComicPipelineConsistencyTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun writeValidPng(file: File, markerByte: Int = 1): File {
        return writeComicTestPng(file, markerByte)
    }

    private fun testVisionProfile(): AgentModelProfile = AgentModelProfile(
        id = "vision_test",
        name = "Vision Test",
        providerKind = AgentProviderKind.OPENAI_COMPATIBLE,
        baseUrl = "https://api.example.invalid/v1",
        modelName = "gpt-4o-mini",
        apiKeyAlias = "vision_key"
    )

    private fun createChapterWithPanels(
        store: ComicBookStore,
        projectId: String = "proj_consistency",
        chapterId: String = "ch_1",
        chapterNumber: Int = 1,
        format: ComicFormat = ComicFormat.WEBTOON_STRIP,
        panels: List<ComicPanel>
    ): ComicChapter {
        val chapter = ComicChapter(
            id = chapterId,
            projectId = projectId,
            chapterNumber = chapterNumber,
            title = "第${chapterNumber}话",
            format = format,
            artStyle = ComicArtStyle.MANHWA_PAINTED,
            panels = panels
        )
        return store.saveChapter(chapter)
    }

    // -------------------------------------------------------------------------
    // 1. Aspect Ratio Mapping
    // -------------------------------------------------------------------------

    @Test
    fun mapPanelAspectToRatio_mapsAllFiveAspectsAccurately() {
        assertEquals("4:3", ComicGenerationPipeline.mapPanelAspectToRatio(ComicPanelAspect.STANDARD_4_3))
        assertEquals("3:4", ComicGenerationPipeline.mapPanelAspectToRatio(ComicPanelAspect.PORTRAIT_3_4))
        assertEquals("16:9", ComicGenerationPipeline.mapPanelAspectToRatio(ComicPanelAspect.WIDE_16_9))
        assertEquals("9:16", ComicGenerationPipeline.mapPanelAspectToRatio(ComicPanelAspect.TALL_9_16))
        assertEquals("1:1", ComicGenerationPipeline.mapPanelAspectToRatio(ComicPanelAspect.SQUARE_1_1))
        for (aspect in ComicPanelAspect.entries) {
            val size = checkNotNull(com.huangguo.drama.data.remote.comicImageSize(aspect.ratioLabel))
            val (w, h) = size.split('x').map { it.toFloat() }
            assertEquals(aspect.aspectRatio, w / h, 0.001f)
        }
    }

    // -------------------------------------------------------------------------
    // 2. Local Reference Image Upload Bridge + Per-Run Caching
    // -------------------------------------------------------------------------

    @Test
    fun renderChapterPanels_uploadsLocalPortraitAndSceneFilesOncePerRun() = runTest {
        val store = ComicBookStore(tempFolder.root)
        val shenPortrait = writeValidPng(File(tempFolder.root, "portraits/shen.png"), 11)
        val linPortrait = writeValidPng(File(tempFolder.root, "portraits/lin.png"), 12)
        val templeScene = writeValidPng(File(tempFolder.root, "scenes/temple.png"), 13)

        createChapterWithPanels(
            store = store,
            panels = listOf(
                ComicPanel(
                    id = "p1",
                    panelIndex = 0,
                    visualPrompt = "沈砚独行雪夜",
                    characterNames = listOf("沈砚"),
                    sceneName = "古寺雪庭"
                ),
                ComicPanel(
                    id = "p2",
                    panelIndex = 1,
                    visualPrompt = "沈砚与林晚在古寺对峙",
                    characterNames = listOf("沈砚", "林晚"),
                    sceneName = "古寺雪庭"
                )
            )
        )

        val uploadCounts = ConcurrentHashMap<String, AtomicInteger>()
        val receivedRefsByPanel = ConcurrentHashMap<String, List<String>>()

        val pipeline = ComicGenerationPipeline(
            comicStore = store,
            panelImageGenerator = { panel, _, refs, out ->
                receivedRefsByPanel[panel.id] = refs
                Result.success(writeValidPng(out, panel.panelIndex + 1))
            },
            referenceImageUploader = { file ->
                uploadCounts.computeIfAbsent(file.name) { AtomicInteger(0) }.incrementAndGet()
                "https://cdn.example.invalid/uploaded/${file.name}"
            }
        )

        val rendered = pipeline.renderChapterPanels(
            projectId = "proj_consistency",
            chapterId = "ch_1",
            characterPortraitMap = mapOf(
                "沈砚" to shenPortrait.absolutePath,
                "林晚" to linPortrait.absolutePath
            ),
            sceneReferenceMap = mapOf(
                "古寺雪庭" to templeScene.absolutePath
            ),
            maxConcurrency = 2
        )

        assertTrue(rendered.panels.all { it.status == ComicPanelStatus.READY })
        assertEquals(
            listOf(
                "https://cdn.example.invalid/uploaded/shen.png",
                "https://cdn.example.invalid/uploaded/temple.png"
            ),
            receivedRefsByPanel["p1"]
        )
        assertEquals(
            listOf(
                "https://cdn.example.invalid/uploaded/shen.png",
                "https://cdn.example.invalid/uploaded/lin.png",
                "https://cdn.example.invalid/uploaded/temple.png"
            ),
            receivedRefsByPanel["p2"]
        )
        assertEquals("同一立绘在单次渲染中仅上传一次", 1, uploadCounts["shen.png"]?.get())
        assertEquals("同一场景图在单次渲染中仅上传一次", 1, uploadCounts["temple.png"]?.get())
        assertEquals(1, uploadCounts["lin.png"]?.get())
    }

    @Test
    fun renderChapterPanels_preservesAlreadyRemoteUrlsWithoutUploading() = runTest {
        val store = ComicBookStore(tempFolder.root)
        createChapterWithPanels(
            store = store,
            panels = listOf(
                ComicPanel(
                    id = "p1",
                    panelIndex = 0,
                    visualPrompt = "远景山门",
                    characterNames = listOf("沈砚"),
                    sceneName = "山门"
                )
            )
        )

        val uploadCalls = AtomicInteger(0)
        var capturedRefs: List<String> = emptyList()

        val pipeline = ComicGenerationPipeline(
            comicStore = store,
            panelImageGenerator = { _, _, refs, out ->
                capturedRefs = refs
                Result.success(writeValidPng(out, 2))
            },
            referenceImageUploader = {
                uploadCalls.incrementAndGet()
                "https://cdn.example.invalid/should_not_be_called.png"
            }
        )

        pipeline.renderChapterPanels(
            projectId = "proj_consistency",
            chapterId = "ch_1",
            characterPortraitMap = mapOf("沈砚" to "https://assets.example.invalid/shen.png"),
            sceneReferenceMap = mapOf("山门" to "https://assets.example.invalid/gate.png")
        )

        assertEquals(0, uploadCalls.get())
        assertEquals(
            listOf(
                "https://assets.example.invalid/shen.png",
                "https://assets.example.invalid/gate.png"
            ),
            capturedRefs
        )
    }

    // -------------------------------------------------------------------------
    // 3. Appearance/Wardrobe Anchor Lock + Seed Forwarding + Prompt Override
    // -------------------------------------------------------------------------

    @Test
    fun renderAndRegenerate_injectAppearanceAnchorsAndForwardSeed() = runTest {
        val store = ComicBookStore(tempFolder.root)
        createChapterWithPanels(
            store = store,
            panels = listOf(
                ComicPanel(
                    id = "p1",
                    panelIndex = 0,
                    visualPrompt = "沈砚推开朱红大门",
                    characterNames = listOf("沈砚"),
                    sceneName = "朱门"
                ),
                ComicPanel(
                    id = "p2",
                    panelIndex = 1,
                    visualPrompt = "林晚回眸一笑",
                    characterNames = listOf("林晚"),
                    sceneName = "廊桥"
                )
            )
        )

        val receivedPrompts = ConcurrentHashMap<String, String>()
        val receivedSeeds = ConcurrentHashMap<String, Long?>()
        val receivedRefs = ConcurrentHashMap<String, List<String>>()

        val seededGenerator = PanelImageGenerator { panel, _, refs, out, seed ->
            receivedPrompts["${panel.id}_r${panel.revision}"] = panel.visualPrompt
            receivedSeeds["${panel.id}_r${panel.revision}"] = seed
            receivedRefs["${panel.id}_r${panel.revision}"] = refs
            Result.success(writeValidPng(out, panel.revision))
        }

        val pipeline = ComicGenerationPipeline(
            comicStore = store,
            seededGenerator = seededGenerator
        )

        val anchors = mapOf(
            "沈砚" to "short jet-black hair, ink-blue embroidered robe, jade pendant",
            "林晚" to "long braided hair, pale-cyan silk dress, silver hairpin"
        )
        val sceneRefs = mapOf(
            "朱门" to "https://cdn.example.invalid/gate.png",
            "廊桥" to "https://cdn.example.invalid/bridge.png"
        )

        pipeline.renderChapterPanels(
            projectId = "proj_consistency",
            chapterId = "ch_1",
            sceneReferenceMap = sceneRefs,
            characterAppearanceAnchors = anchors,
            sceneConsistencyAnchors = mapOf("朱门" to "铸铜门环，紫色顶光"),
            seed = 20261214L,
            maxConcurrency = 1
        )

        val p1Prompt = receivedPrompts["p1_r1"].orEmpty()
        assertTrue(p1Prompt.contains("铸铜门环，紫色顶光"))
        assertTrue("p1 应包含沈砚外貌锚定", p1Prompt.contains("ink-blue embroidered robe"))
        assertFalse("p1 不应混入未出场角色林晚锚定", p1Prompt.contains("silver hairpin"))
        assertEquals(20261214L, receivedSeeds["p1_r1"])
        assertEquals(listOf("https://cdn.example.invalid/gate.png"), receivedRefs["p1_r1"])

        val p2Prompt = receivedPrompts["p2_r1"].orEmpty()
        assertFalse(p2Prompt.contains("紫色顶光"))
        assertTrue("p2 应包含林晚外貌锚定", p2Prompt.contains("silver hairpin"))
        assertFalse("p2 不应混入未出场角色沈砚锚定", p2Prompt.contains("jade pendant"))
        assertEquals(20261214L, receivedSeeds["p2_r1"])

        // 单格重绘带 promptOverride 时，外貌锚定依然保留且 seed 透传
        val regenerated = pipeline.regenerateSinglePanel(
            projectId = "proj_consistency",
            chapterId = "ch_1",
            panelId = "p1",
            promptOverride = "暴雨中特写转身拔剑",
            sceneReferenceMap = sceneRefs,
            characterAppearanceAnchors = anchors,
            sceneConsistencyAnchors = mapOf("朱门" to "铸铜门环，紫色顶光"),
            seed = 998877L
        )

        val p1RegenPrompt = receivedPrompts["p1_r2"].orEmpty()
        assertTrue(p1RegenPrompt.contains("铸铜门环，紫色顶光"))
        assertTrue("重绘应包含覆写提示词", p1RegenPrompt.contains("暴雨中特写转身拔剑"))
        assertTrue("提示词覆写后外貌锚定仍需保留", p1RegenPrompt.contains("ink-blue embroidered robe"))
        assertEquals(998877L, receivedSeeds["p1_r2"])
        val redrawn = regenerated.panels.first { it.id == "p1" }
        assertTrue(redrawn.failureReason, redrawn.isUsable() && redrawn.revision == 2)
        assertEquals(
            "落盘 visualPrompt 保持干净覆写文本，避免多次叠加重复锚定",
            "暴雨中特写转身拔剑",
            redrawn.visualPrompt
        )
    }

    // -------------------------------------------------------------------------
    // 4. Retry on Transient Failure + Cancellation Rollback
    // -------------------------------------------------------------------------

    @Test
    fun renderChapterPanels_retriesTransientFailureOnceAndSucceeds() = runTest {
        val store = ComicBookStore(tempFolder.root)
        createChapterWithPanels(
            store = store,
            panels = listOf(
                ComicPanel(id = "p_retry", panelIndex = 0, visualPrompt = "雷鸣电闪的古塔")
            )
        )

        val attempts = AtomicInteger(0)
        val pipeline = ComicGenerationPipeline(
            comicStore = store,
            panelImageGenerator = { _, _, _, out ->
                val attempt = attempts.incrementAndGet()
                if (attempt == 1) {
                    Result.failure(RuntimeException("HTTP 503 temporary overload"))
                } else {
                    Result.success(writeValidPng(out, attempt))
                }
            }
        )

        val result = pipeline.renderChapterPanels(
            projectId = "proj_consistency",
            chapterId = "ch_1",
            maxRetriesPerPanel = 1
        )

        assertEquals(2, attempts.get())
        assertEquals(ComicPanelStatus.READY, result.panels.first().status)
        assertTrue(File(result.panels.first().imagePath).exists())
    }

    @Test
    fun renderChapterPanels_cancellationRollsBackRenderingPanelToPending() = runTest {
        val store = ComicBookStore(tempFolder.root)
        createChapterWithPanels(
            store = store,
            panels = listOf(
                ComicPanel(id = "p_cancel", panelIndex = 0, visualPrompt = "雨夜追逐")
            )
        )

        val attempts = AtomicInteger(0)
        val pipeline = ComicGenerationPipeline(
            comicStore = store,
            panelImageGenerator = { _, _, _, _ ->
                attempts.incrementAndGet()
                throw CancellationException("user cancelled render")
            }
        )

        try {
            pipeline.renderChapterPanels(
                projectId = "proj_consistency",
                chapterId = "ch_1",
                maxRetriesPerPanel = 2
            )
            fail("Expected CancellationException to propagate")
        } catch (_: CancellationException) {
            // expected
        }

        assertEquals("CancellationException 不应触发重试", 1, attempts.get())
        val persisted = store.loadChapter("proj_consistency", "ch_1")!!
        assertEquals(
            "取消后 RENDERING 面板必须回滚为 PENDING",
            ComicPanelStatus.PENDING,
            persisted.panels.first().status
        )
    }

    @Test
    fun regenerateSinglePanel_cancellationRollsBackRenderingPanelToPending() = runTest {
        val store = ComicBookStore(tempFolder.root)
        createChapterWithPanels(
            store = store,
            panels = listOf(
                ComicPanel(id = "p_regen_cancel", panelIndex = 0, visualPrompt = "旧分镜")
            )
        )

        val pipeline = ComicGenerationPipeline(
            comicStore = store,
            panelImageGenerator = { _, _, _, _ ->
                throw CancellationException("cancelled single panel regen")
            }
        )

        try {
            pipeline.regenerateSinglePanel(
                projectId = "proj_consistency",
                chapterId = "ch_1",
                panelId = "p_regen_cancel",
                promptOverride = "新分镜"
            )
            fail("Expected CancellationException to propagate")
        } catch (_: CancellationException) {
            // expected
        }

        val persisted = store.loadChapter("proj_consistency", "ch_1")!!
        assertEquals(
            "单格重绘取消后 RENDERING 必须回滚为 PENDING",
            ComicPanelStatus.PENDING,
            persisted.panels.first().status
        )
    }

    // -------------------------------------------------------------------------
    // 5. Quality Gate Inspection + Targeted Auto-Heal
    // -------------------------------------------------------------------------

    @Test
    fun visionOutageRetainsTheFirstDrawingAndResumesWithInspectionOnly() = runTest {
        val store = ComicBookStore(tempFolder.root)
        val chapter = createChapterWithPanels(store, panels = listOf(ComicPanel("p", 0, visualPrompt = "雨夜")))
        var draws = 0
        var reviews = 0
        val gate = ComicQualityGate(object : AgentLlmBackend {
            override suspend fun completeWithTools(profile: AgentModelProfile, apiKey: String,
                messages: List<AgentLlmMessage>, tools: List<AgentToolSpec>): AgentLlmTurnResult = error("unexpected planning")
            override suspend fun inspectImageWithVision(profile: AgentModelProfile, apiKey: String,
                imageFile: File, expectedDescription: String): VisionInspectionResult {
                if (++reviews == 1) error("审核服务暂不可用")
                return VisionInspectionResult(true, 89, "通过")
            }
        })
        val pipeline = ComicGenerationPipeline(store, panelImageGenerator = { _, _, _, file ->
            Result.success(writeValidPng(file, ++draws))
        })
        suspend fun render(key: String, vision: AgentModelProfile? = testVisionProfile()) =
            pipeline.renderChapterPanels(chapter.projectId, chapter.id, qualityGate = gate,
                qualityLlmProfile = vision, qualityApiKey = key, autoHealFailedPanels = true).panels.single()
        assertTrue(runCatching { render("") }.isFailure)
        assertEquals(0, draws)
        val pending = render("test")
        assertEquals(ComicQualityStatus.VISION_ERROR, pending.qualityStatus)
        assertEquals(ComicRetryCategory.PENDING_REVIEW, pending.retryCategory())
        assertTrue(pending.hasReadableImage())
        assertFalse(pending.isProductionReady(true, true))
        assertEquals(pending, render("", null))
        val reviewed = render("test")
        assertEquals(pending.imagePath, reviewed.imagePath)
        assertTrue(reviewed.isProductionReady(true, true))
        assertTrue(reviewed.failureReason.isEmpty())
        assertEquals(1, draws)
        assertEquals(2, reviews)
    }

    @Test
    fun budgetStopDuringFirstOrRepairInspectionKeepsPublishedImagesForReviewOnly() = runTest {
        val store = ComicBookStore(tempFolder.root)
        for (stopAt in 1..2) {
            val chapter = createChapterWithPanels(store, chapterId = "stop_$stopAt",
                panels = listOf(ComicPanel("p", 0, visualPrompt = "深夜的桥")))
            var draws = 0
            var reviews = 0
            val gate = ComicQualityGate(object : AgentLlmBackend {
                override suspend fun completeWithTools(profile: AgentModelProfile, apiKey: String,
                    messages: List<AgentLlmMessage>, tools: List<AgentToolSpec>): AgentLlmTurnResult = error("不应调用编剧")
                override suspend fun inspectImageWithVision(profile: AgentModelProfile, apiKey: String,
                    imageFile: File, expectedDescription: String): VisionInspectionResult {
                    if (++reviews == stopAt) throw BudgetExceededException("检查暂停")
                    if (reviews < stopAt) return VisionInspectionResult(false, 30, "有水印")
                    if (reviews > stopAt + 1) error("重绘检查失败")
                    return VisionInspectionResult(true, 92, "通过")
                }
            })
            val pipeline = ComicGenerationPipeline(store, panelImageGenerator = { _, _, _, file ->
                Result.success(writeValidPng(file, ++draws))
            })
            suspend fun render() = pipeline.renderChapterPanels(chapter.projectId, chapter.id, qualityGate = gate,
                qualityLlmProfile = testVisionProfile(), qualityApiKey = "test", autoHealFailedPanels = true).panels.single()
            assertTrue(runCatching { render() }.exceptionOrNull() is BudgetExceededException)
            val pending = checkNotNull(ComicBookStore(tempFolder.root).loadChapter(chapter.projectId, chapter.id)).panels.single()
            assertTrue(pending.hasReadableImage())
            assertEquals(ComicRetryCategory.PENDING_REVIEW, pending.retryCategory())
            assertEquals(stopAt - 1, pending.historyImagePaths.size)
            assertTrue(pending.historyImagePaths.all { it != pending.imagePath && ComicExporter.isDecodableImage(File(it)) })
            val approved = render()
            assertEquals(stopAt, draws)
            assertEquals(stopAt + 1, reviews)
            assertEquals(pending.imagePath, approved.imagePath)
            assertEquals(pending.historyImagePaths, approved.historyImagePaths)
            assertTrue(approved.isProductionReady(true, true))
            val failed = pipeline.regenerateSinglePanel(chapter.projectId, chapter.id, approved.id,
                promptOverride = "新的画面", qualityGate = gate, qualityLlmProfile = testVisionProfile(),
                qualityApiKey = "test").panels.single()
            assertEquals(approved.imagePath, failed.imagePath)
            assertEquals(approved.visualPrompt, failed.visualPrompt)
            assertEquals(approved.revision, failed.revision)
            assertEquals(approved.qualityScore, failed.qualityScore)
            assertTrue(failed.isProductionReady(true, true))
            assertTrue(failed.failureReason.contains("重绘检查失败"))
        }
    }

    @Test
    fun gateUpgradeInspectsExistingImagesOnceAndStoppedRepairNeverPublishesItsCandidate() = runTest {
        val store = ComicBookStore(tempFolder.root)
        val old = writeValidPng(tempFolder.newFile("existing.png"), 3)
        val chapter = createChapterWithPanels(store, panels = listOf(ComicPanel("a", 0, visualPrompt = "原稿",
            status = ComicPanelStatus.READY, imagePath = old.path)))
        var draws = 0
        var inspections = 0
        val pipeline = ComicGenerationPipeline(comicStore = store, panelImageGenerator = { _, _, _, file ->
            draws++
            Result.success(writeValidPng(file, 4))
        })
        val gate = ComicQualityGate(object : AgentLlmBackend {
            override suspend fun completeWithTools(profile: AgentModelProfile, apiKey: String,
                messages: List<AgentLlmMessage>, tools: List<AgentToolSpec>): AgentLlmTurnResult = error("unexpected planning")
            override suspend fun inspectImageWithVision(profile: AgentModelProfile, apiKey: String,
                imageFile: File, expectedDescription: String): VisionInspectionResult = when (++inspections) {
                1 -> VisionInspectionResult(false, 40, "有水印")
                2 -> throw BudgetExceededException("待核账")
                3 -> throw CancellationException("取消复检")
                else -> VisionInspectionResult(true, 92, "通过")
            }
        })
        suspend fun render(inspectOnly: Boolean) = pipeline.renderChapterPanels(chapter.projectId, chapter.id,
            qualityGate = gate, qualityLlmProfile = testVisionProfile(), qualityApiKey = "test",
            inspectExistingOnly = inspectOnly, autoHealFailedPanels = true)
        val checked = render(true)
        assertEquals(ComicQualityStatus.VISION_FAILED, checked.panels.single().qualityStatus)
        assertEquals(checked, render(true))
        assertEquals(1, inspections)
        assertEquals(0, draws)
        assertTrue(runCatching { render(false) }.exceptionOrNull() is BudgetExceededException)
        assertEquals(checked, store.loadChapter(chapter.projectId, chapter.id))
        assertTrue(runCatching { render(false) }.exceptionOrNull() is CancellationException)
        assertEquals(checked, store.loadChapter(chapter.projectId, chapter.id))
        assertEquals(1, draws)
        assertTrue(old.isFile)
        assertFalse(File(tempFolder.root, "agent_comics/.staging").walkTopDown().any { it.isFile })
        val recovered = render(false).panels.single()
        assertTrue(recovered.isProductionReady(true, true))
        assertEquals(1, draws)
        assertEquals(4, inspections)
        assertTrue(old.path in recovered.historyImagePaths)
        assertFalse(store.candidateResumeDir(chapter.projectId, chapter.id, recovered.id)
            .walkTopDown().any { it.name == "image.png" })
    }

    @Test
    fun interruptedAutoHealOfRedrawReusesBothPaidImagesAndFirstReview() = runTest {
        val store = ComicBookStore(tempFolder.root)
        val old = writeValidPng(tempFolder.newFile("before_redraw.png"), 3)
        val chapter = createChapterWithPanels(store, panels = listOf(ComicPanel("a", 0, visualPrompt = "原稿",
            status = ComicPanelStatus.READY, imagePath = old.path)))
        var draws = 0
        var reviews = 0
        val pipeline = ComicGenerationPipeline(store, panelImageGenerator = { _, _, _, file ->
            Result.success(writeValidPng(file, ++draws))
        })
        val gate = ComicQualityGate(object : AgentLlmBackend {
            override suspend fun completeWithTools(profile: AgentModelProfile, apiKey: String,
                messages: List<AgentLlmMessage>, tools: List<AgentToolSpec>): AgentLlmTurnResult = error("unexpected")
            override suspend fun inspectImageWithVision(profile: AgentModelProfile, apiKey: String,
                imageFile: File, expectedDescription: String): VisionInspectionResult = when (++reviews) {
                1 -> VisionInspectionResult(false, 30, "有水印")
                2 -> throw BudgetExceededException("审核暂停")
                else -> VisionInspectionResult(true, 93, "通过")
            }
        })
        suspend fun redraw() = pipeline.regenerateSinglePanel(chapter.projectId, chapter.id, "a",
            promptOverride = "新的画面", qualityGate = gate, qualityLlmProfile = testVisionProfile(),
            qualityApiKey = "test", autoHealFailedPanels = true)
        assertTrue(runCatching { redraw() }.exceptionOrNull() is BudgetExceededException)
        assertEquals(chapter, store.loadChapter(chapter.projectId, chapter.id))
        assertEquals(2, draws)
        val result = redraw().panels.single()
        assertEquals(2, draws)
        assertEquals(3, reviews)
        assertTrue(result.isProductionReady(true, true))
        assertEquals(2, result.historyImagePaths.size)
        assertTrue(result.historyImagePaths.all { ComicExporter.isDecodableImage(File(it)) })
        assertTrue(old.path in result.historyImagePaths)
    }

    @Test
    fun deletedPanelNeverReachesTheGeneratorAfterWaitingForPermit() = runTest {
        val store = ComicBookStore(tempFolder.root)
        val chapter = createChapterWithPanels(store, panels = listOf(ComicPanel("a", 0, visualPrompt = "第一格"),
            ComicPanel("b", 1, visualPrompt = "排队格")))
        val calls = mutableListOf<String>()
        val pipeline = ComicGenerationPipeline(comicStore = store, panelImageGenerator = { panel, _, _, file ->
            calls += panel.id
            ComicBookStore(tempFolder.root).deletePanel(chapter.projectId, chapter.id, "b")
            Result.success(writeValidPng(file))
        })
        val stopped = runCatching { pipeline.renderChapterPanels(chapter.projectId, chapter.id, maxConcurrency = 1) }
        assertTrue(stopped.exceptionOrNull() is CancellationException)
        assertEquals(listOf("a"), calls)
        assertEquals("a", store.loadChapter(chapter.projectId, chapter.id)!!.panels.single().id)
    }

    @Test
    fun renderChapterPanels_qualityGateRecordsScoreAndAutoHealsFailedPanelOnce() = runTest {
        val store = ComicBookStore(tempFolder.root)
        createChapterWithPanels(
            store = store,
            panels = listOf(
                ComicPanel(
                    id = "p_heal",
                    panelIndex = 0,
                    visualPrompt = "沈砚执剑而立",
                    characterNames = listOf("沈砚")
                )
            )
        )

        val genPrompts = mutableListOf<String>()
        val genCalls = AtomicInteger(0)
        val inspectCalls = AtomicInteger(0)

        val fakeVisionBackend = object : AgentLlmBackend {
            override suspend fun completeWithTools(
                profile: AgentModelProfile,
                apiKey: String,
                messages: List<AgentLlmMessage>,
                tools: List<AgentToolSpec>
            ): AgentLlmTurnResult = throw UnsupportedOperationException()

            override suspend fun inspectImageWithVision(
                profile: AgentModelProfile,
                apiKey: String,
                imageFile: File,
                expectedDescription: String
            ): VisionInspectionResult = inspectImage(profile, apiKey, imageFile.absolutePath, expectedDescription)

            override suspend fun inspectImage(
                profile: AgentModelProfile,
                apiKey: String,
                imagePath: String,
                expectedDescription: String
            ): VisionInspectionResult {
                val call = inspectCalls.incrementAndGet()
                return if (call == 1) {
                    VisionInspectionResult(
                        passed = false,
                        score = 45,
                        summary = "画面出现多余乱码文字且角色服饰偏移",
                        issues = listOf("存在乱码文字", "角色服饰漂移")
                    )
                } else {
                    VisionInspectionResult(
                        passed = true,
                        score = 91,
                        summary = "自愈重绘后画面干净且服饰一致",
                        issues = emptyList()
                    )
                }
            }
        }

        val qualityGate = ComicQualityGate(llmBackend = fakeVisionBackend, passThreshold = 75)
        val reserved = mutableListOf<String>()
        val charged = mutableListOf<String>()
        val pipeline = ComicGenerationPipeline(
            comicStore = store,
            budgetCheck = { _, _, stage -> reserved += stage },
            actualCostRecorder = { charged += it.stage },
            panelImageGenerator = { panel, _, _, out ->
                genCalls.incrementAndGet()
                genPrompts += panel.visualPrompt
                Result.success(writeValidPng(out, panel.revision))
            }
        )

        val rendered = pipeline.renderChapterPanels(
            projectId = "proj_consistency",
            chapterId = "ch_1",
            characterAppearanceAnchors = mapOf("沈砚" to "dark indigo robe, jade sword"),
            qualityGate = qualityGate,
            qualityLlmProfile = testVisionProfile(),
            qualityApiKey = "sk-vision-test",
            autoHealFailedPanels = true
        )

        val panel = rendered.panels.first()
        assertEquals("应触发首次出图 + 1 次定向自愈重绘", 2, genCalls.get())
        assertEquals("质检应覆盖初版与自愈版", 2, inspectCalls.get())
        assertEquals(listOf("IMAGE", "VISION", "IMAGE", "VISION"), reserved)
        assertEquals(reserved, charged)
        assertEquals(2, panel.revision)
        assertEquals(91, panel.qualityScore)
        assertEquals(ComicQualityStatus.VISION_PASSED, panel.recheckResult?.status)
        assertTrue(ComicExporter.isDecodableImage(File(panel.historyImagePaths.single())))
        assertEquals(panel.visualPrompt, panel.repairPrompt)
        assertFalse(panel.repairPrompt.contains("Quality fix:"))
        assertEquals(ComicPanelStatus.READY, panel.status)
        assertTrue(genPrompts[1].contains("纯净画面") && genPrompts[1].contains("服饰款式"))
        assertFalse(genPrompts[1].contains("提示词"))
        assertTrue("自愈重绘仍应保留角色外貌锚定", genPrompts[1].contains("dark indigo robe, jade sword"))

        // 确认 qualityScore 已落盘持久化
        val reloaded = store.loadChapter("proj_consistency", "ch_1")!!
        assertEquals(91, reloaded.panels.first().qualityScore)
    }

    @Test
    fun renderChapterPanels_qualityGateWithoutAutoHealOnlyRecordsScore() = runTest {
        val store = ComicBookStore(tempFolder.root)
        createChapterWithPanels(
            store = store,
            panels = listOf(ComicPanel(id = "p_score_only", panelIndex = 0, visualPrompt = "雪夜茶馆"))
        )

        val genCalls = AtomicInteger(0)
        val fakeVisionBackend = object : AgentLlmBackend {
            override suspend fun completeWithTools(
                profile: AgentModelProfile,
                apiKey: String,
                messages: List<AgentLlmMessage>,
                tools: List<AgentToolSpec>
            ): AgentLlmTurnResult = throw UnsupportedOperationException()

            override suspend fun inspectImageWithVision(
                profile: AgentModelProfile,
                apiKey: String,
                imageFile: File,
                expectedDescription: String
            ): VisionInspectionResult = VisionInspectionResult(
                passed = false,
                score = 52,
                summary = "存在水印",
                issues = listOf("水印")
            )
        }

        val pipeline = ComicGenerationPipeline(
            comicStore = store,
            panelImageGenerator = { panel, _, _, out ->
                genCalls.incrementAndGet()
                Result.success(writeValidPng(out, panel.revision))
            }
        )

        val rendered = pipeline.renderChapterPanels(
            projectId = "proj_consistency",
            chapterId = "ch_1",
            qualityGate = ComicQualityGate(llmBackend = fakeVisionBackend, passThreshold = 75),
            qualityLlmProfile = testVisionProfile(),
            qualityApiKey = "sk-vision-test",
            autoHealFailedPanels = false
        )

        assertEquals(1, genCalls.get())
        assertEquals(52, rendered.panels.first().qualityScore)
        assertEquals(ComicPanelStatus.FAILED, rendered.panels.single().status)
        assertEquals(1, rendered.panels.first().revision)
    }

    // -------------------------------------------------------------------------
    // 6. Multi-Chapter Omnibus Export (PDF + CBZ)
    // -------------------------------------------------------------------------

    @Test
    fun composeOmnibusExport_collectsChaptersInOrderAndExportsPdfAndCbz() = runTest {
        val store = ComicBookStore(tempFolder.root)
        val projectId = "proj_omnibus"

        val ch1Page1 = writeValidPng(File(store.exportsDir(projectId, "ch_01"), "strip_01.png"), 101)
        val ch1Page2 = writeValidPng(File(store.exportsDir(projectId, "ch_01"), "strip_02.png"), 102)
        val ch2Page1 = writeValidPng(File(store.exportsDir(projectId, "ch_02"), "page_01.png"), 201)

        store.saveChapter(
            ComicChapter(
                id = "ch_01",
                projectId = projectId,
                chapterNumber = 1,
                title = "第一章 初雪",
                format = ComicFormat.WEBTOON_STRIP,
                exportedStripPaths = listOf(ch1Page1.absolutePath, ch1Page2.absolutePath), exportedVersion = 0,
                readingDirection = ComicReadingDirection.RTL,
                panels = listOf(ComicPanel("p1", 0, visualPrompt = "snow", imagePath = ch1Page1.path, status = ComicPanelStatus.READY))
            )
        )
        store.saveChapter(
            ComicChapter(
                id = "ch_02",
                projectId = projectId,
                chapterNumber = 2,
                title = "第二章 决战",
                format = ComicFormat.MANGA_PAGE,
                readingDirection = ComicReadingDirection.RTL, exportedVersion = 0,
                panels = listOf(ComicPanel("p2", 0, visualPrompt = "rain", imagePath = ch2Page1.path, status = ComicPanelStatus.READY)),
                pages = listOf(
                    ComicPage(
                        pageIndex = 0,
                        panelIds = listOf("p2"),
                        layoutTemplate = ComicPageLayoutTemplate.GRID_2X2,
                        renderedPagePath = ch2Page1.absolutePath
                    )
                )
            )
        )

        val pdfReceivedFiles = mutableListOf<File>()
        val pipeline = ComicGenerationPipeline(
            comicStore = store,
            panelImageGenerator = { _, _, _, out -> Result.success(writeValidPng(out)) },
            pdfExporter = { files, outputPdf, rightToLeft ->
                pdfReceivedFiles += files
                ComicExporter.exportImagesToPdf(files, outputPdf, rightToLeft)
            }
        )

        val omnibus = pipeline.composeOmnibusExport(
            projectId = projectId,
            chapterIds = listOf("ch_01", "ch_02"),
            omnibusTitle = "风雪长安_第一卷",
            exportPdf = true,
            exportCbz = true
        )

        assertEquals(projectId, omnibus.projectId)
        assertEquals("风雪长安_第一卷", omnibus.omnibusTitle)
        assertEquals(listOf("ch_01", "ch_02"), omnibus.chapterIds)
        assertEquals(3, omnibus.totalPageCount)
        assertEquals(
            listOf(ch1Page1.absolutePath, ch1Page2.absolutePath, ch2Page1.absolutePath),
            omnibus.sourceImagePaths
        )
        assertEquals(
            listOf(ch1Page1.absolutePath, ch1Page2.absolutePath, ch2Page1.absolutePath),
            pdfReceivedFiles.map { it.absolutePath }
        )

        val pdfFile = File(omnibus.exportedPdfPath)
        val cbzFile = File(omnibus.exportedCbzPath)
        assertTrue("PDF 应导出到 <projectId>/omnibus/", pdfFile.exists() && pdfFile.parentFile?.name == "omnibus")
        assertTrue("CBZ 应导出到 <projectId>/omnibus/", cbzFile.exists() && cbzFile.parentFile?.name == "omnibus")

        ZipFile(cbzFile).use { zip ->
            val names = zip.entries().toList().map { it.name }
            assertTrue("CBZ 应包含 001.png", names.contains("001.png"))
            assertTrue("CBZ 应包含 002.png", names.contains("002.png"))
            assertTrue("CBZ 应包含 003.png", names.contains("003.png"))
            assertTrue("CBZ 应包含 ComicInfo.xml", names.contains("ComicInfo.xml"))

            val entry1Bytes = zip.getInputStream(zip.getEntry("001.png")).readBytes()
            val entry3Bytes = zip.getInputStream(zip.getEntry("003.png")).readBytes()
            assertTrue(entry1Bytes.contentEquals(ch1Page1.readBytes()))
            assertTrue(entry3Bytes.contentEquals(ch2Page1.readBytes()))

            val comicInfoXml = zip.getInputStream(zip.getEntry("ComicInfo.xml")).bufferedReader().readText()
            assertTrue("ComicInfo.xml 应包含合集标题", comicInfoXml.contains("风雪长安_第一卷"))
            assertTrue("ComicInfo.xml 应包含总页数 3", comicInfoXml.contains("<PageCount>3</PageCount>"))
            assertTrue(comicInfoXml.contains("YesAndRightToLeft"))
        }
        assertTrue(pdfFile.readText(Charsets.ISO_8859_1).contains("/Direction /R2L"))
        val interrupted = ComicGenerationPipeline(store, panelImageGenerator = { _, _, _, _ -> error("unexpected") },
            pdfExporter = { files, output, rightToLeft ->
                ComicExporter.exportImagesToPdf(files, output, rightToLeft).also { store.renameChapter(projectId, "ch_01", "edited") }
            })
        assertTrue(runCatching { interrupted.composeOmnibusExport(projectId, omnibus.chapterIds, "new") }.isFailure)
        val manifest = File(pdfFile.parentFile, "${pdfFile.nameWithoutExtension}.json")
        assertTrue(manifest.isFile)
        assertEquals(setOf(pdfFile, cbzFile, manifest), pdfFile.parentFile?.listFiles()?.toSet())
    }

    @Test
    fun samePanelAndRevisionInConcurrentProjectsNeverShareStagingOrPixels() = runTest {
        val store = ComicBookStore(tempFolder.root)
        val arrived = CompletableDeferred<Unit>()
        val paths = mutableSetOf<File>()
        val jobs = (1..2).map { marker ->
            val chapter = createChapterWithPanels(store, projectId = "proj_$marker",
                panels = listOf(ComicPanel("panel", 0, visualPrompt = "rain")))
            val pipeline = ComicGenerationPipeline(store, panelImageGenerator = { _, _, _, out ->
                paths += out
                writeValidPng(out, marker)
                if (paths.size == 2) arrived.complete(Unit)
                arrived.await()
                Result.success(out)
            })
            async { pipeline.renderChapterPanels(chapter.projectId, chapter.id) }
        }
        jobs.forEachIndexed { index, job ->
            val image = File(job.await().panels.single().imagePath)
            assertEquals(index + 1, (readComicTestImage(image).getRGB(0, 0) shr 16) and 255)
        }
        assertEquals(2, paths.map { it.parent }.distinct().size)
        assertTrue(paths.none { it.parentFile?.exists() == true })
    }

    @Test
    fun concurrentSuccessfulAttemptsBothCountTowardsOperationCost() = runTest {
        val store = ComicBookStore(tempFolder.root)
        val chapter = createChapterWithPanels(store, panels = List(2) { ComicPanel("p$it", it, visualPrompt = "rain") })
        val operation = OperationCosts()
        val calls = mutableListOf<String>()
        val pipeline = ComicGenerationPipeline(store, panelImageGenerator = { panel, _, _, out ->
            calls += panel.id
            kotlinx.coroutines.yield()
            Result.success(writeValidPng(out))
        })
        withContext(operation) {
            pipeline.renderChapterPanels(chapter.projectId, chapter.id, maxConcurrency = 2)
        }
        assertEquals(2, calls.size)
        assertEquals(0.30, operation.amountCny(), 0.00001)
    }

    @Test
    fun failedAttemptIsExcludedAndSubsequentCallsAreRecorded() = runTest {
        val store = ComicBookStore(tempFolder.root)
        val chapter = createChapterWithPanels(store, panels = List(2) { ComicPanel("p$it", it, visualPrompt = "scene") })
        var attempts = 0
        val receipts = mutableListOf<Double>()
        val pipeline = ComicGenerationPipeline(store, panelImageGenerator = { _, _, _, out ->
            attempts++
            if (attempts == 1) Result.failure(java.io.IOException("retry")) else Result.success(writeValidPng(out))
        }, actualCostRecorder = { receipts.add(it.amountCny) })
        val operation = OperationCosts()
        withContext(operation) { pipeline.renderChapterPanels(chapter.projectId, chapter.id, maxConcurrency = 1) }
        assertEquals(3, attempts)
        assertEquals(listOf(0.15, 0.15), receipts)
        assertEquals(0.30, operation.amountCny(), 0.00001)
    }

    @Test
    fun concurrentBubbleEditAndDeletionSurviveRedrawAndCancelledCandidate() = runTest {
        val store = ComicBookStore(tempFolder.root)
        val other = ComicBookStore(tempFolder.root)
        val old = writeValidPng(tempFolder.newFile("old.png"))
        val chapter = createChapterWithPanels(store, panels = listOf(ComicPanel("a", 0, visualPrompt = "old",
            seed = 41, status = ComicPanelStatus.READY, imagePath = old.path)))
        val edited = listOf(ComicSpeechBubble("b", text = "新对白"))
        var phase = 0
        val pipeline = ComicGenerationPipeline(store, seededGenerator = PanelImageGenerator { _, _, _, out, seed ->
            assertEquals(41L, seed)
            when (++phase) {
                1 -> other.updatePanelBubbles(chapter.projectId, chapter.id, "a", edited)
                2 -> throw CancellationException("cancelled")
                3 -> other.deleteChapter(chapter.projectId, chapter.id)
            }
            Result.success(writeValidPng(out))
        })
        val result = pipeline.regenerateSinglePanel(chapter.projectId, chapter.id, "a", "new")
        assertEquals(edited, result.panels.single().bubbles)
        assertEquals(listOf(old.path), result.panels.single().historyImagePaths)
        repeat(2) { index ->
            try {
                pipeline.regenerateSinglePanel(chapter.projectId, chapter.id, "a", "candidate")
                fail("candidate should not commit")
            } catch (_: CancellationException) { }
            assertEquals(if (index == 0) result else null, store.loadChapter(chapter.projectId, chapter.id))
        }
        assertFalse(File(tempFolder.root, "agent_comics/${chapter.projectId}/${chapter.id}").exists())
    }

    @Test
    fun adaptChapterInjectsPreviousChapterContinuityAndPersistsQualityFlags() = runTest {
        val store = ComicBookStore(tempFolder.root)
        val capturedPrompts = mutableListOf<String>()
        val backend = object : AgentLlmBackend {
            override suspend fun completeWithTools(
                profile: AgentModelProfile,
                apiKey: String,
                messages: List<AgentLlmMessage>,
                tools: List<AgentToolSpec>
            ): AgentLlmTurnResult {
                capturedPrompts += messages.joinToString("\n") { it.content.orEmpty() }
                return AgentLlmTurnResult(
                    content = """{"chapter_title":"第二话","panels":[{"aspect":"WIDE_16_9","camera_angle":"中景","visual_prompt":"雨夜废墟走廊主角持刀前进","safe_zone_hint":"顶部留白","characters":["主角"],"scene":"古城废墟","bubbles":[]}]}"""
                )
            }

            override suspend fun inspectImageWithVision(
                profile: AgentModelProfile,
                apiKey: String,
                imageFile: File,
                expectedDescription: String
            ): VisionInspectionResult = VisionInspectionResult(passed = true, score = 90, summary = "ok")
        }
        val pipeline = ComicGenerationPipeline(store, llmBackend = backend, panelImageGenerator = { _, _, _, out ->
            Result.success(writeValidPng(out))
        })

        store.saveChapter(
            ComicChapter(
                id = "ch1",
                projectId = "proj_cont",
                chapterNumber = 1,
                title = "初入废墟",
                panels = listOf(
                    ComicPanel(
                        id = "p1",
                        panelIndex = 0,
                        visualPrompt = "风雪停歇，黑袍染血的少年站在残破石门前",
                        sceneName = "古城废墟",
                        characterNames = listOf("主角"),
                        cameraAngle = "远景仰拍"
                    )
                )
            )
        )

        val ch2 = pipeline.adaptChapter(
            projectId = "proj_cont",
            chapterId = "ch2",
            chapterTitle = "第二话",
            chapterText = "「我们继续往前走。」主角低声说道。",
            llmProfile = testVisionProfile().copy(providerKind = AgentProviderKind.LOCAL_BUILTIN, baseUrl = ""),
            chapterNumber = 2,
            targetPanelCount = 4,
            enableQualityGate = true,
            selectedCharacterNames = listOf("主角", "女主")
        )

        assertTrue(capturedPrompts.isNotEmpty())
        val prompt = capturedPrompts.first()
        assertTrue("提示词应注入上一话承接上下文", prompt.contains("【上一话视觉与剧情承接"))
        assertTrue("应包含上一话章节标题与场景", prompt.contains("初入废墟") && prompt.contains("古城废墟"))
        assertTrue(ch2.enableQualityGate)
        assertEquals(listOf("主角", "女主"), ch2.selectedCharacterNames)
        assertEquals("雨夜废墟走廊主角持刀前进", ch2.panels.single().visualPrompt)

        // A queue containing only chapters one and three must not skip an already finished
        // chapter two. If no prior chapter survives, use the queue's cached context instead.
        store.updateContinuity(ch2, "城门已闭，改走水路")
        suspend fun batchPrompt(project: String): String {
            capturedPrompts.clear()
            val slot = testVisionProfile().copy(providerKind = AgentProviderKind.LOCAL_BUILTIN, baseUrl = "") to ""
            pipeline.executeBatchChapterLifecycle(project, ComicBatchChapterInput(3, "清晨", "少年走向渡口。", "ch3"),
                ComicBatchJobMetadata(projectId = project, draftOnly = true), emptyList(), emptyList(),
                ComicCreationContextMaps(), scriptSlot = slot, visionSlot = null, gate = null, imageCostCny = 0.0,
                modelDisplayLabel = "mock", previousContinuity = "批次缓存：石门前", reportStage = {}) { _, _, _, _, block ->
                block()
            }
            return capturedPrompts.single()
        }
        val saved = batchPrompt("proj_cont")
        assertTrue(saved.contains("城门已闭，改走水路"))
        assertFalse(saved.contains("批次缓存：石门前"))
        val fallback = batchPrompt("other_project")
        assertTrue(fallback.contains("批次缓存：石门前"))
        assertFalse(fallback.contains("城门已闭，改走水路"))
    }

    @Test
    fun adaptationCheckpointRetainsValidResultDespiteTargetCountDifference() {
        val file = tempFolder.newFile("adapt_resume.json")
        val chapter = ComicChapter(
            id = "ch1", projectId = "proj", chapterNumber = 1, title = "第一话",
            panels = listOf(ComicPanel(id = "p1", panelIndex = 0, visualPrompt = "雨夜街道"))
        )
        val part = PaidComicPart("prompt_digest", chapter)
        file.writePaidCheckpoint(Json.encodeToString(AdaptResumeCheckpoint("request_digest", 1, mapOf(0 to part))))

        assertEquals(mapOf(0 to part), file.loadAdaptationParts("request_digest", "proj", "ch1", listOf(4)))
        assertTrue(file.loadAdaptationParts("other_request", "proj", "ch1", listOf(4)).isEmpty())
        try {
            file.loadAdaptationParts("request_digest", "other_project", "ch1", listOf(4))
            fail("应拒绝其他项目的断点")
        } catch (_: IllegalStateException) { }
    }

    @Test
    fun buildCreationContextMapsAndSuggestedRepairPromptInheritCreationSettings() {
        val chars = listOf(
            CharacterAsset(
                id = "c1",
                projectId = "p",
                name = "沈砚",
                roleTag = "男主",
                appearancePrompt = "黑发冷峻右眉疤",
                wardrobePrompt = "玄色风衣",
                referenceImageUrl = "/tmp/char_1.png",
                outfitState = "左臂缠绷带"
            ),
            CharacterAsset(
                id = "c2",
                projectId = "p",
                name = "路人",
                roleTag = "配角",
                appearancePrompt = "灰色短发",
                wardrobePrompt = "西装",
                referenceImageUrl = "/tmp/char_2.png"
            )
        )
        val scenes = listOf(
            SceneAsset(
                id = "s1",
                projectId = "p",
                name = "雨夜天台",
                environmentPrompt = "积水天台与霓虹灯牌",
                localImagePath = "/tmp/scene_local.png",
                referenceImageUrl = "https://example.com/scene.png"
            )
        )

        val ctx = ComicGenerationPipeline.buildCreationContextMaps(chars, scenes, listOf("沈砚"))
        assertEquals(mapOf("沈砚" to "/tmp/char_1.png"), ctx.characterPortraitMap)
        assertEquals(mapOf("雨夜天台" to "/tmp/scene_local.png"), ctx.sceneReferenceMap)
        assertEquals(mapOf("沈砚" to "黑发冷峻右眉疤，玄色风衣，左臂缠绷带"), ctx.characterAppearanceAnchors)

        val panelFromRecheck = ComicPanel(
            id = "p1",
            panelIndex = 0,
            visualPrompt = "雨夜持伞站立",
            recheckResult = ComicPanelQualityReport("p1", 0, false, 45, "人物衣着走样", suggestedPromptFix = "强调玄色风衣与右眉疤")
        )
        val suggestion = ComicGenerationPipeline.suggestedRepairPromptFor(panelFromRecheck)
        assertTrue(suggestion != null && suggestion.contains("雨夜持伞站立") && suggestion.contains("服饰款式"))
        assertFalse(suggestion.orEmpty().contains("强调"))

        val panelFromRepair = ComicPanel(id = "p2", panelIndex = 1, visualPrompt = "旧描述", repairPrompt = "手工修复Prompt")
        assertEquals("手工修复Prompt", ComicGenerationPipeline.suggestedRepairPromptFor(panelFromRepair))
    }
}
