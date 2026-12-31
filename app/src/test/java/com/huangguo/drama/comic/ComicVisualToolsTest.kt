package com.huangguo.drama.comic

import com.huangguo.drama.comic.ComicLayoutEngine.PanelRectF
import com.huangguo.drama.agent.AgentLlmBackend
import com.huangguo.drama.agent.AgentLlmMessage
import com.huangguo.drama.agent.AgentLlmTurnResult
import com.huangguo.drama.agent.AgentModelProfile
import com.huangguo.drama.agent.AgentProviderKind
import com.huangguo.drama.agent.AgentToolSpec
import com.huangguo.drama.agent.VisionInspectionResult
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import com.huangguo.drama.data.remote.ModelSubmission
import com.huangguo.drama.data.remote.ProviderCircuitBreaker
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import com.huangguo.drama.data.remote.HttpAdapterSupport
import com.huangguo.drama.data.remote.ImageGenerationService
import com.huangguo.drama.domain.model.ComfyUiConfig
import com.huangguo.drama.domain.model.ComfyUiIpAdapterConfig
import com.huangguo.drama.domain.model.ImageModelConfig
import com.huangguo.drama.domain.model.ImageProviderType
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import java.util.Base64
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class ComicVisualToolsTest {
    @get:Rule val tmp = TemporaryFolder()
    private val panels = List(3) { ComicPanel("p$it", it, visualPrompt = "行走", characterNames = listOf("甲")) }
    private val chapter = ComicChapter("ch", "project", 201, "上篇", panels = panels, parentChapterNumber = 2)

    @Test fun dashScopeDoesNotRestartThePaidBudgetAfterSubmissionFails() = runTest {
        val store = ComicBookStore(tmp.root)
        store.saveChapter(chapter.copy(panels = panels.take(1)))
        MockWebServer().use { server ->
            val config = ImageModelConfig(ImageProviderType.DASHSCOPE_WANX_IMG, server.url("/").toString(),
                "wanx2.1-t2i-turbo", "mock", maxRetries = 0)
            val service = ImageGenerationService(HttpAdapterSupport(OkHttpClient()), tmp.root, ProviderCircuitBreaker())
            val generator = ComicGenerationPipeline.createImageServicePanelGenerator(service, config)
            repeat(3) { server.enqueue(MockResponse().setResponseCode(503).setBody("busy")) }
            val result = ComicGenerationPipeline(store, panelImageGenerator = generator)
                .renderChapterPanels("project", "ch", maxRetriesPerPanel = 2)
            assertEquals(ComicPanelStatus.FAILED, result.panels.single().status)
            assertEquals(1, server.requestCount)
        }
    }

    @Test fun magpiePanelRetriesAreBoundedByOneModelBudget() = runTest {
        for (limit in listOf(0, 3)) {
            val dir = tmp.newFolder("retry_$limit")
            val store = ComicBookStore(dir)
            store.saveChapter(ComicChapter("c", "p", 1, "开篇",
                panels = listOf(ComicPanel("pan", 0, visualPrompt = "渡口")), mixedAspectRequested = true))
            MockWebServer().use { server ->
                val config = ImageModelConfig(ImageProviderType.OPENAI_COMPAT, server.url("/v1").toString(),
                    "remote/openai/gpt-image-2", "mock", magpieMode = true, maxRetries = limit)
                val service = ImageGenerationService(HttpAdapterSupport(OkHttpClient()), dir, ProviderCircuitBreaker())
                val pipe = ComicGenerationPipeline(store, panelImageGenerator =
                    ComicGenerationPipeline.createImageServicePanelGenerator(service, config))
                repeat(8) { server.enqueue(MockResponse().setResponseCode(503).setHeader("Retry-After", "0").setBody("busy")) }
                var posts = 0
                val chapter = withContext(ModelSubmission { posts++ }) { pipe.renderChapterPanels("p", "c") }
                assertEquals(server.requestCount, posts)
                assertEquals(ComicPanelStatus.FAILED, chapter.panels.single().status)
                assertEquals(limit + 1, server.requestCount)
            }
        }
    }

    @Test fun styleAndComparisonUseVisionBudgetAndExplicitRecheckOnly() = runTest {
        val store = ComicBookStore(tmp.root)
        val library = ComicBibleStore(tmp.root)
        val pack = ComicStylePack("线稿", "细线", listOf("https://image.invalid/style"))
        val actor = "https://image.invalid/actor"
        val bible = ComicBibleState("project", stylePacks = listOf(pack), compareVisionReferences = true,
            characters = listOf(ComicCharacterBibleEntry("甲", frontPortraitPath = actor)))
        library.saveBible(bible)
        store.saveChapter(chapter.copy(panels = panels.take(1)))
        val vision = AgentModelProfile("vision", "vision", AgentProviderKind.OPENAI_COMPATIBLE,
            "https://vision.invalid", "model", "alias")
        var comparisons = 0
        var drawings = 0
        val charges = mutableListOf<String>()
        val backend = object : AgentLlmBackend {
            override suspend fun completeWithTools(profile: AgentModelProfile, apiKey: String,
                messages: List<AgentLlmMessage>, tools: List<AgentToolSpec>): AgentLlmTurnResult = error("unexpected script")
            override suspend fun inspectImageWithVision(profile: AgentModelProfile, apiKey: String,
                imageFile: File, expectedDescription: String): VisionInspectionResult = error("unexpected single-image check")
            override suspend fun compareComicImages(profile: AgentModelProfile, apiKey: String, imagePath: String,
                expectedDescription: String, referencePaths: List<String>): VisionInspectionResult {
                assertTrue(File(imagePath).isFile)
                assertEquals(pack.images + actor, referencePaths)
                assertTrue(expectedDescription.contains("第2张图用于画风参考"))
                assertTrue(expectedDescription.contains("第3张图用于角色「甲」"))
                comparisons++
                return VisionInspectionResult(true, 91, "一致")
            }
            override suspend fun extractComicStyle(profile: AgentModelProfile, apiKey: String, images: List<String>): String {
                assertEquals(pack.images, images)
                return "线稿柔和"
            }
        }
        val pipeline = ComicGenerationPipeline(store, backend, panelImageGenerator = { _, _, _, output ->
            drawings++
            Result.success(writeComicTestPng(output))
        }, actualCostRecorder = { charges += it.action })
        assertEquals("线稿柔和", pipeline.extractStyle("project", pack.images, vision, "test"))
        assertEquals(listOf("COMIC_STYLE_EXTRACTION"), charges)
        val gate = ComicQualityGate(backend)
        suspend fun render(recheck: Boolean) = pipeline.renderChapterPanels("project", "ch", qualityGate = gate,
            qualityLlmProfile = vision, qualityApiKey = "test", inspectExistingOnly = recheck, recheckWithReferences = recheck)
        val first = render(false).panels.single()
        assertEquals(ComicQualityStatus.VISION_PASSED, first.qualityStatus)
        render(false)
        assertEquals(1, comparisons)
        val again = render(true).panels.single()
        assertEquals(first.imagePath, again.imagePath)
        assertEquals(2, comparisons)
        assertEquals(1, drawings)
        assertTrue(again.recheckResult!!.summary.contains("对照 2 张"))
        assertTrue(pipeline.reviewImages(chapter, first, bible.copy(compareVisionReferences = false), ComicCreationContextMaps()).isEmpty())
        val updated = bible.copy(stylePacks = listOf(pack.copy(prompt = "浓墨")))
        assertEquals(listOf(actor), pipeline.reviewImages(chapter, first, updated, ComicCreationContextMaps()).map { it.path })
    }

    @Test fun reviewSetIsBoundedAndChangesInvalidateOnlyTheReviewDigest() {
        val one = writeComicTestPng(tmp.newFile("ref.png"), 1)
        val inputs = listOf(ComicImageBinding.scene("scene", "桥"), ComicImageBinding.style(one.path),
            ComicImageBinding.character("a", "甲"), ComicImageBinding.character("b", "甲"),
            ComicImageBinding.character("c", "乙"), ComicImageBinding("prev", "上一格", ComicReferenceKind.PREVIOUS),
            ComicImageBinding.character("target", "丙"))
        val refs = inputs.reviewReferences("target")
        assertEquals(listOf(one.path, "a", "c", "prev"), refs.map { it.path })
        val profile = AgentModelProfile("v", "v", AgentProviderKind.OPENAI_COMPATIBLE, "https://vision.invalid", "m", "alias")
        val gate = ComicQualityGate()
        fun digest() = gate.reviewDigest(panels.first(), chapter.artStyle, profile, "key", refs)
        val before = digest()
        writeComicTestPng(one, 2)
        assertNotEquals(before, digest())
        assertFalse(Json.decodeFromString<ComicBibleState>("""{"projectId":"old"}""").compareVisionReferences)
    }

    @Test fun candidatesKeepSceneInstructionsWhenNoImageReferencesFit() = runTest {
        val store = ComicBookStore(tmp.root)
        val panel = panels.first().copy(sceneName = "山门")
        store.saveChapter(chapter.copy(panels = listOf(panel)))
        ComicBibleStore(tmp.root).saveBible(ComicBibleState("project", maxReferenceImages = 0))
        val drafts = mutableListOf<String>()
        val pipeline = ComicGenerationPipeline(store, panelImageGenerator = { draft, _, refs, file ->
            assertTrue(refs.isEmpty())
            drafts += draft.visualPrompt
            Result.success(writeComicTestPng(file))
        })
        val result = pipeline.generatePanelCandidates("project", "ch", panel.id, candidateCount = 2,
            sceneReferenceMap = mapOf("山门" to "https://img/gate"), maxConcurrency = 1)
        assertEquals(2, drafts.size)
        assertTrue(drafts.all { "场景锁定[山门]" in it && "https://" !in it })
        assertEquals(panel.visualPrompt, result.panels.single().visualPrompt)
    }

    @Test fun zeroReferenceBudgetAllowsConcurrentMissingPanelsOnly() = kotlinx.coroutines.runBlocking {
        val store = ComicBookStore(tmp.root)
        val ready = panels.first().copy(status = ComicPanelStatus.READY, usedRemote = true,
            imagePath = writeComicTestPng(tmp.newFile("existing.png")).absolutePath)
        store.saveChapter(chapter.copy(panels = listOf(ready) + panels.drop(1)))
        ComicBibleStore(tmp.root).saveBible(ComicBibleState("project", usePreviousPanel = true, maxReferenceImages = 0))
        val started = java.util.concurrent.atomic.AtomicInteger()
        val bothStarted = kotlinx.coroutines.CompletableDeferred<Unit>()
        val steps = mutableListOf<Pair<Int, Int>>()
        val pipeline = ComicGenerationPipeline(comicStore = store, panelImageGenerator = { panel, _, refs, file ->
            assertTrue(refs.isEmpty())
            assertNotEquals(ready.id, panel.id)
            if (started.incrementAndGet() == 2) bothStarted.complete(Unit)
            kotlinx.coroutines.withTimeout(5000) { bothStarted.await() }
            Result.success(writeComicTestPng(file, panel.panelIndex + 1))
        })
        val rendered = pipeline.renderChapterPanels("project", "ch", maxConcurrency = 2,
            panelIds = setOf("p1", "p2"), onProgress = { done, total, _ -> steps += done to total })
        assertEquals(2, started.get())
        assertEquals(listOf(1 to 2, 2 to 2), steps)
        assertEquals(ready.imagePath, rendered.panels.first().imagePath)
        assertTrue(rendered.panels.all { it.hasReadableImage() })
    }

    @Test fun scopedVariantsStylePropsAndPreviousAreResolvedAtDrawTime() = runTest {
        val store = ComicBookStore(tmp.root)
        store.saveChapter(chapter)
        val base = ComicCharacterOutfit("a", "少年", referenceImagePath = "https://example.org/a")
        val injured = ComicCharacterOutfit("b", "负伤", referenceImagePath = "https://example.org/b", scope = "2-3")
        val disguise = ComicCharacterOutfit("c", "易容", referenceImagePath = "https://example.org/c", scope = "2:2")
        val bible = ComicBibleState("project", usePreviousPanel = true, characters = listOf(
            ComicCharacterBibleEntry("甲", outfits = listOf(base, injured, disguise), activeOutfitId = "c",
                frontPortraitPath = base.referenceImagePath)
        ), props = listOf(ComicProp("剑", "青铜", "https://example.org/prop", "2:2-3")),
            stylePacks = listOf(ComicStylePack("全书", "水彩"),
                ComicStylePack("上卷", "重墨", listOf("https://example.org/style"), "1-2")))
        ComicBibleStore(tmp.root).saveBible(bible)
        val seen = mutableListOf<Pair<ComicPanel, List<String>>>()
        val pipeline = ComicGenerationPipeline(comicStore = store, panelImageGenerator = { panel, _, refs, file ->
            seen += panel to refs
            Result.success(writeComicTestPng(file, panel.panelIndex + 1))
        })
        val result = pipeline.renderChapterPanels("project", "ch", maxConcurrency = 3)
        assertEquals(listOf(0, 1, 2), seen.map { it.first.panelIndex })
        val style = "https://example.org/style"
        val prop = "https://example.org/prop"
        assertEquals(listOf(style, injured.referenceImagePath), seen[0].second)
        assertEquals(listOf(style, prop, result.panels[0].imagePath, disguise.referenceImagePath), seen[1].second)
        assertEquals(listOf(style, prop, result.panels[1].imagePath, injured.referenceImagePath), seen[2].second)
        assertTrue(seen[1].first.visualPrompt.contains("第1张图用于画风参考"))
        assertTrue(seen[1].first.visualPrompt.contains("第2张图用于道具「剑」"))
        assertTrue(seen[1].first.visualPrompt.contains("第3张图用于上一格衔接"))
        assertTrue(seen[1].first.visualPrompt.contains("第4张图用于角色「甲」"))
        assertTrue(seen[1].first.visualPrompt.contains("易容"))
        assertTrue(seen[1].first.visualPrompt.contains("青铜"))
        assertTrue(seen.all { it.first.visualPrompt.contains("重墨") && !it.first.visualPrompt.contains("水彩") })
        val prompt = chapter.artStyle.compilePanelPrompt(seen.first().first)
        assertFalse(prompt.contains(chapter.artStyle.promptPrefix))
        assertTrue(prompt.contains(ComicArtStyle.MANDATORY_NO_TEXT_CONSTRAINT))
        assertTrue(result.panels.all { it.visualPrompt == "行走" })
        assertTrue(result.panels.all { it.drawnStyle == ComicStyleSnapshot("上卷", "重墨") })
        val later = bible.referencesFor(chapter.copy(parentChapterNumber = 4), panels[0])
        assertEquals(base, later.bible!!.characters.single().activeOutfit())
        assertTrue(later.instructions.single().contains("水彩"))
    }

    @Test fun globalAndScopedStylesAndMergedUploadPositions() = runTest {
        val store = ComicBookStore(tmp.root)
        val chars = listOf("甲", "乙", "丙")
        val panel = panels.first().copy(characterNames = chars, sceneName = "山门")
        store.saveChapter(chapter.copy(panels = listOf(panel), selectedCharacterNames = chars.take(2)))
        val scoped = ComicStylePack("卷二", "细线", listOf("https://img/style"), "2")
        val shared = ComicStylePack("全书", "水彩")
        val bible = ComicBibleState("project", stylePacks = listOf(scoped, shared.copy(name = "已停用", enabled = false), shared))
        assertEquals(shared, bible.sharedAssetStyle())
        assertNull(bible.copy(stylePacks = listOf(scoped)).sharedAssetStyle())
        ComicBibleStore(tmp.root).saveBible(bible)
        val files = listOf("front", "side", "second").map { writeComicTestPng(tmp.newFile("$it.png")) }
        val seen = mutableListOf<Pair<String, List<String>>>()
        val pipeline = ComicGenerationPipeline(store, panelImageGenerator = { draft, _, refs, file ->
            seen += draft.visualPrompt to refs
            Result.success(writeComicTestPng(file))
        }, referenceImageUploader = { file -> if (file == files.last()) "https://img/b" else "https://img/a" })
        val result = pipeline.renderChapterPanels("project", "ch",
            characterPortraitMap = mapOf("甲" to files[0].path, "乙" to files[2].path, "丙" to "https://img/c"),
            sceneReferenceMap = mapOf("山门" to "https://img/gate"),
            referenceContext = ComicRenderReferenceContext(characterMultiAngleRefs = mapOf("甲" to listOf(files[1].path))))
        val (prompt, refs) = seen.single()
        assertEquals(listOf("https://img/style", "https://img/a", "https://img/b", "https://img/gate"), refs)
        assertTrue(prompt.contains("第1张图用于画风参考"))
        assertTrue(prompt.contains("第2张图用于角色「甲」"))
        assertTrue(prompt.contains("第3张图用于角色「乙」"))
        assertTrue(prompt.contains("第4张图用于场景「山门」"))
        assertFalse(prompt.contains("丙") || prompt.contains("第5张图") || prompt.contains("https://"))
        assertEquals(panel.visualPrompt, result.panels.single().visualPrompt)
        assertEquals("细线", result.panels.single().drawnStyle?.prompt)
    }
    @Test fun comfyUiWorkflowContainsOnlyOneReferenceInstruction() = kotlinx.coroutines.runBlocking {
        val store = ComicBookStore(tmp.root)
        val actor = writeComicTestPng(tmp.newFile("actor.png"))
        store.saveChapter(chapter.copy(panels = panels.take(1)))
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("""{"name":"actor.png","type":"input","subfolder":""}"""))
            server.enqueue(MockResponse().setBody("""{"prompt_id":"gen"}"""))
            server.enqueue(MockResponse().setBody(
                """{"gen":{"status":{"completed":true},"outputs":{"9":{"images":[{"filename":"img.png","type":"output"}]}}}}"""))
            server.enqueue(MockResponse().setBody(okio.Buffer().write(actor.readBytes())))
            val cfg = ImageModelConfig(ImageProviderType.COMFYUI, server.url("/").toString(), "sdxl.safetensors",
                comfyUi = ComfyUiConfig(pollIntervalMs = 200L, maxPollAttempts = 2,
                    ipAdapter = ComfyUiIpAdapterConfig(enabled = true, maxImages = 1)))
            val service = ImageGenerationService(HttpAdapterSupport(OkHttpClient()), tmp.root)
            val generator = ComicGenerationPipeline.createImageServicePanelGenerator(service, cfg)
            val result = ComicGenerationPipeline(store, panelImageGenerator = generator).renderChapterPanels(
                "project", "ch", characterPortraitMap = mapOf("甲" to actor.path), maxRetriesPerPanel = 0)
            val rendered = result.panels.single()
            assertEquals(rendered.errorMessage, ComicPanelStatus.READY, rendered.status)
            assertEquals(4, server.requestCount)
            assertTrue(server.takeRequest().path.orEmpty().contains("upload"))
            val graph = Json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject.getValue("prompt").toString()
            assertEquals(1, graph.split("第1张图用于角色「甲」").size - 1)
            assertFalse(graph.contains("reference 1:") || graph.contains(tmp.root.path))
        }
    }

    @Test fun generatorUploadDeduplicatesAfterResolvingAndKeepsPromptInWireOrder() = kotlinx.coroutines.runBlocking {
        val store = ComicBookStore(tmp.root)
        val actor = writeComicTestPng(tmp.newFile("actor.png"))
        val angle = writeComicTestPng(tmp.newFile("angle.png"))
        val scene = writeComicTestPng(tmp.newFile("gate.png"))
        val panel = panels.first().copy(sceneName = "山门")
        store.saveChapter(chapter.copy(panels = listOf(panel)))
        MockWebServer().use { server ->
            val encoded = Base64.getEncoder().encodeToString(actor.readBytes())
            server.enqueue(MockResponse().setBody("""{"data":[{"b64_json":"$encoded"}]}"""))
            val cfg = ImageModelConfig(ImageProviderType.OPENAI_COMPAT, server.url("/v1").toString(),
                "doubao-seedream-5-5-261028", "test", useImageArray = true)
            val service = ImageGenerationService(HttpAdapterSupport(OkHttpClient()), tmp.root)
            val generator = ComicGenerationPipeline.createImageServicePanelGenerator(service, cfg,
                referenceImageUploader = { file -> if (file == scene) "https://img/gate" else "https://img/a" })
            val result = ComicGenerationPipeline(store, panelImageGenerator = generator).renderChapterPanels(
                "project", "ch", characterPortraitMap = mapOf("甲" to actor.path),
                sceneReferenceMap = mapOf("山门" to scene.path), maxRetriesPerPanel = 0,
                referenceContext = ComicRenderReferenceContext(characterMultiAngleRefs = mapOf("甲" to listOf(angle.path))))
            assertEquals(ComicPanelStatus.READY, result.panels.single().status)
            assertEquals(1, server.requestCount)
            val body = Json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject
            assertEquals(listOf("https://img/a", "https://img/gate"), body.getValue("image").jsonArray.map { it.jsonPrimitive.content })
            val prompt = body.getValue("prompt").jsonPrimitive.content
            assertTrue(prompt.contains("第1张图用于角色「甲」"))
            assertTrue(prompt.contains("第2张图用于场景「山门」"))
            assertFalse(prompt.contains("第3张图") || prompt.contains(tmp.root.path))
        }
    }
    @Test fun legacyDefaultsInvalidScopesAndUnavailablePreviousPanels() {
        val bible = Json.decodeFromString<ComicBibleState>("""{"projectId":"project"}""")
        assertFalse(bible.usePreviousPanel)
        assertTrue(bible.copy(usePreviousPanel = true).referencesFor(chapter, panels[1]).paths.isEmpty())
        assertTrue(validVisualScope("1-5，8：1-3"))
        listOf("0", "1:0", "1-", "3-2", "1:2:3", "A").forEach { assertFalse(validVisualScope(it)) }
        assertThrows(IllegalArgumentException::class.java) { ComicStylePack("风格", images = List(4) { "$it" }) }
        val props = bible.copy(props = listOf(ComicProp("项链", "银色", "necklace")))
        assertTrue(props.referencesFor(chapter, panels[0]).paths.isEmpty())
        assertEquals(listOf("necklace"), props.referencesFor(chapter, panels[0].copy(visualPrompt = "戴上项链")).paths)
    }

    @Test fun faceAvoidancePreservesLetteringAndCanUndoOnlyAgainstMatchingVersion() {
        val face = PanelRectF(0f, 0f, 0.58f, 0.55f)
        val text = ComicSpeechBubble("speech", text = "你好", tailTowardX = 0.3f, tailTowardY = 0.5f)
        val sfx = ComicSpeechBubble("sfx", text = "砰", type = ComicBubbleType.SFX, anchor = ComicBubbleAnchor.BOTTOM_RIGHT,
            sfxStyle = ComicSfxStyle(ComicSfxFont.HEAVY, 30f, 1.8f))
        val bubbles = listOf(text, sfx)
        val placed = ComicBubblePlacement.place(bubbles, 1000f, 1000f, listOf(face))
        val rects = ComicLayoutEngine.resolveBubbleRects(placed, 1000f, 1000f)
        assertFalse(rects.first().overlaps(PanelRectF(0f, 0f, 580f, 550f)))
        assertFalse(rects.first().overlaps(rects.last()))
        assertEquals(text.tailTowardX, placed.first().tailTowardX)
        assertEquals(sfx, placed.last())
        val panel = panels.first().copy(bubbles = bubbles)
        val edited = panel.mergeEditorDraft(panel, panel.copy(effects = ComicPanelEffects(true, true, true)))
        assertFalse(edited.needsRedraw)
        val store = ComicBookStore(tmp.root)
        val saved = store.saveChapter(chapter.copy(panels = listOf(edited)))
        val plan = mapOf(panel.id to placed)
        val updated = store.applyBubblePlacement(saved, plan)
        assertEquals(placed, updated.panels.single().bubbles)
        assertThrows(IllegalStateException::class.java) { store.applyBubblePlacement(saved, plan) }
        assertEquals(edited, store.undoChapter("project", "ch", updated)!!.panels.single())
    }

    @Test fun visualMediaRoundTripsThroughEditableArchive() {
        val store = ComicBookStore(tmp.root)
        store.saveChapter(chapter)
        fun asset(n: Int) = writeComicTestPng(File(tmp.root, "asset$n.png"), n).absolutePath
        val bible = ComicBibleState("project", props = listOf(ComicProp("剑", referenceImagePath = asset(1))),
            stylePacks = listOf(ComicStylePack("卷一", images = listOf(asset(2), asset(3), asset(4)), scope = "1-5")),
            usePreviousPanel = true)
        ComicBibleStore(tmp.root).saveBible(bible)
        val zip = ComicPublishExporter.exportEditableProjectBundle("project", store, File(tmp.root, "bundle.zip"))
        val target = tmp.newFolder("other")
        ComicPublishExporter.importEditableProjectBundle(zip, "restored", ComicBookStore(target))
        val restored = ComicBibleStore(target).loadBible("restored")!!
        assertTrue(restored.usePreviousPanel)
        assertEquals(4, restored.allMediaPaths().size)
        assertTrue(restored.allMediaPaths().all { File(it).isFile && File(it).toPath().startsWith(target.toPath()) })
    }
}
