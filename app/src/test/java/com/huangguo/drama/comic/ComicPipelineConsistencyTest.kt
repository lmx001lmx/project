package com.huangguo.drama.comic

import com.huangguo.drama.agent.AgentLlmBackend
import com.huangguo.drama.agent.AgentLlmMessage
import com.huangguo.drama.agent.AgentLlmTurnResult
import com.huangguo.drama.agent.AgentModelProfile
import com.huangguo.drama.agent.AgentProviderKind
import com.huangguo.drama.agent.AgentToolSpec
import com.huangguo.drama.agent.VisionInspectionResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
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

class ComicPipelineConsistencyTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun writeValidPng(file: File, markerByte: Int = 1): File {
        file.parentFile?.mkdirs()
        val payload = ByteArray(2048) { idx ->
            when (idx) {
                0 -> 0x89.toByte()
                1 -> 0x50
                2 -> 0x4E
                3 -> 0x47
                4 -> markerByte.toByte()
                else -> ((idx + markerByte) % 251).toByte()
            }
        }
        file.writeBytes(payload)
        return file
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
            seed = 20261214L,
            maxConcurrency = 1
        )

        val p1Prompt = receivedPrompts["p1_r1"].orEmpty()
        assertTrue("p1 应包含沈砚外貌锚定", p1Prompt.contains("ink-blue embroidered robe"))
        assertFalse("p1 不应混入未出场角色林晚锚定", p1Prompt.contains("silver hairpin"))
        assertEquals(20261214L, receivedSeeds["p1_r1"])
        assertEquals(listOf("https://cdn.example.invalid/gate.png"), receivedRefs["p1_r1"])

        val p2Prompt = receivedPrompts["p2_r1"].orEmpty()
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
            seed = 998877L
        )

        val p1RegenPrompt = receivedPrompts["p1_r2"].orEmpty()
        assertTrue("重绘应包含覆写提示词", p1RegenPrompt.contains("暴雨中特写转身拔剑"))
        assertTrue("提示词覆写后外貌锚定仍需保留", p1RegenPrompt.contains("ink-blue embroidered robe"))
        assertEquals(998877L, receivedSeeds["p1_r2"])
        assertEquals(
            "落盘 visualPrompt 保持干净覆写文本，避免多次叠加重复锚定",
            "暴雨中特写转身拔剑",
            regenerated.panels.first { it.id == "p1" }.visualPrompt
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
        val pipeline = ComicGenerationPipeline(
            comicStore = store,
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
        assertEquals(2, panel.revision)
        assertEquals(91, panel.qualityScore)
        assertEquals(ComicPanelStatus.READY, panel.status)
        assertTrue("自愈重绘提示词应携带 suggestedPromptFix", genPrompts[1].contains("Quality fix:"))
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
                exportedStripPaths = listOf(ch1Page1.absolutePath, ch1Page2.absolutePath)
            )
        )
        store.saveChapter(
            ComicChapter(
                id = "ch_02",
                projectId = projectId,
                chapterNumber = 2,
                title = "第二章 决战",
                format = ComicFormat.MANGA_PAGE,
                pages = listOf(
                    ComicPage(
                        pageIndex = 0,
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
            pdfExporter = { files, outputPdf ->
                pdfReceivedFiles += files
                outputPdf.parentFile?.mkdirs()
                outputPdf.writeText("%PDF-1.4\n%test-omnibus\n")
                outputPdf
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
            assertEquals("第 1 页应对应 ch_01 第 1 张长图", 101.toByte(), entry1Bytes[4])
            assertEquals("第 3 页应对应 ch_02 第 1 页", 201.toByte(), entry3Bytes[4])

            val comicInfoXml = zip.getInputStream(zip.getEntry("ComicInfo.xml")).bufferedReader().readText()
            assertTrue("ComicInfo.xml 应包含合集标题", comicInfoXml.contains("风雪长安_第一卷"))
            assertTrue("ComicInfo.xml 应包含总页数 3", comicInfoXml.contains("<PageCount>3</PageCount>"))
        }
    }
}
