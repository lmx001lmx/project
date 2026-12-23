package com.huangguo.drama.data.remote

import com.huangguo.drama.comic.ComicImageBinding
import com.huangguo.drama.comic.ComicRegionEditMode
import com.huangguo.drama.comic.comfyRenderSignature
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.ComfyUiConditionSource
import com.huangguo.drama.domain.model.ComfyUiConfig
import com.huangguo.drama.domain.model.ComfyUiControlNetConfig
import com.huangguo.drama.domain.model.ComfyUiControlNetPreprocessor
import com.huangguo.drama.domain.model.ComfyUiHiresFixConfig
import com.huangguo.drama.domain.model.ComfyUiIpAdapterConfig
import com.huangguo.drama.domain.model.ComfyUiLoraEntry
import com.huangguo.drama.domain.model.ComfyUiSeedMode
import com.huangguo.drama.domain.model.DramaGenre
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.ImageModelConfig
import com.huangguo.drama.domain.model.ImageProviderType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import java.util.zip.CRC32
import java.util.zip.Deflater
import java.util.zip.Inflater

class ComfyUiWorkflowAndClientTest {

    private val minimalPngBytes = byteArrayOf(
        0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
        0x00, 0x00, 0x00, 0x0D, 0x49, 0x48, 0x44, 0x52,
        0x00, 0x00, 0x00, 0x01, 0x00, 0x00, 0x00, 0x01,
        0x08, 0x06, 0x00, 0x00, 0x00, 0x1F, 0x15, 0xC4.toByte(),
        0x89.toByte(), 0x00, 0x00, 0x00, 0x0A, 0x49, 0x44, 0x41,
        0x54, 0x78, 0x9C.toByte(), 0x63, 0x00, 0x01, 0x00, 0x00,
        0x05, 0x00, 0x01, 0x0D, 0x0A, 0x2D, 0xB4.toByte(), 0x00,
        0x00, 0x00, 0x00, 0x49, 0x45, 0x4E, 0x44, 0xAE.toByte(),
        0x42, 0x60, 0x82.toByte()
    )

    @Test
    fun inspectWorkflowRejectsUiExportFormatAndInvalidNodes() {
        val uiFormat = """{"last_node_id":5,"nodes":[{"id":1,"type":"KSampler"}],"links":[[1,1,0,2,0,"MODEL"]]}"""
        val uiResult = ComfyUiWorkflowBuilder.inspectWorkflow(uiFormat)
        assertTrue(uiResult.isFailure)
        assertTrue(uiResult.exceptionOrNull()?.message.orEmpty().contains("API Format"))

        assertTrue(ComfyUiWorkflowBuilder.inspectWorkflow("{}").isFailure)
        assertTrue(ComfyUiWorkflowBuilder.inspectWorkflow("""{"1":{"inputs":{}}}""").isFailure)
        assertTrue(ComfyUiWorkflowBuilder.inspectWorkflow("""{"1":{"class_type":"KSampler"}}""").isFailure)
    }

    @Test
    fun compileInjectsLorasSeedControlNetIpAdapterAndHiresFix() {
        val cfg = ComfyUiConfig(
            checkpointName = "animagineXL_v31.safetensors",
            steps = 28,
            cfg = 7.0f,
            samplerName = "dpmpp_2m",
            scheduler = "karras",
            seedMode = ComfyUiSeedMode.INCREMENT,
            loras = listOf(
                ComfyUiLoraEntry(name = "style_ink.safetensors", modelWeight = 0.7f, clipWeight = 0.6f),
                ComfyUiLoraEntry(name = "char_linmo.safetensors", modelWeight = 0.9f, clipWeight = 0.8f, characterName = "林墨"),
                ComfyUiLoraEntry(name = "char_other.safetensors", modelWeight = 0.9f, clipWeight = 0.8f, characterName = "苏璃"),
                ComfyUiLoraEntry(name = "disabled.safetensors", enabled = false)
            ),
            controlNet = ComfyUiControlNetConfig(
                enabled = true,
                modelName = "controlnet-lineart-sdxl.safetensors",
                strength = 0.65f,
                source = ComfyUiConditionSource.AUTO
            ),
            ipAdapter = ComfyUiIpAdapterConfig(enabled = true, weight = 0.75f, maxImages = 3),
            hiresFix = ComfyUiHiresFixConfig(
                enabled = true,
                scale = 1.5f,
                steps = 12,
                denoise = 0.4f,
                upscalerModel = "4x-AnimeSharp.pth"
            )
        )

        val compiled = ComfyUiWorkflowBuilder.compile(
            ComfyUiPromptRequest(
                config = cfg,
                modelName = "ignored.safetensors",
                positivePrompt = "rainy rooftop sword duel",
                negativePrompt = "blurry, watermark",
                size = "770x1022",
                seed = 100L,
                panelIndex = 3,
                characterNames = listOf("林墨"),
                filenamePrefix = "ep1_p4",
                controlNetImageName = "huangguo/prev.png",
                ipAdapterImageNames = listOf("huangguo/style.png", "huangguo/linmo.png")
            )
        )

        // 8-pixel alignment and INCREMENT seed mode
        assertEquals(768, compiled.width)
        assertEquals(1024, compiled.height)
        assertEquals(103L, compiled.seed)

        val graph = compiled.promptGraph
        val loraNames = graph.values
            .map { it.jsonObject }
            .filter { it["class_type"]?.jsonPrimitive?.content == "LoraLoader" }
            .map { it.getValue("inputs").jsonObject.getValue("lora_name").jsonPrimitive.content }
        assertEquals(listOf("style_ink.safetensors", "char_linmo.safetensors"), loraNames)

        val classes = graph.values.map { it.jsonObject.getValue("class_type").jsonPrimitive.content }.toSet()
        assertTrue("ControlNetApplyAdvanced" in classes)
        assertTrue("ControlNetLoader" in classes)
        assertTrue("IPAdapterUnifiedLoader" in classes)
        assertTrue("IPAdapterAdvanced" in classes)
        assertTrue("ImageBatch" in classes)
        assertTrue("UpscaleModelLoader" in classes)
        assertTrue("ImageUpscaleWithModel" in classes)
        assertTrue("VAEEncode" in classes)

        val ckpt = graph.values
            .map { it.jsonObject }
            .first { it["class_type"]?.jsonPrimitive?.content == "CheckpointLoaderSimple" }
            .getValue("inputs").jsonObject.getValue("ckpt_name").jsonPrimitive.content
        assertEquals("animagineXL_v31.safetensors", ckpt)

        val positiveTexts = graph.values
            .map { it.jsonObject }
            .filter { it["class_type"]?.jsonPrimitive?.content == "CLIPTextEncode" }
            .map { it.getValue("inputs").jsonObject.getValue("text").jsonPrimitive.content }
        assertTrue("rainy rooftop sword duel" in positiveTexts)
        assertTrue("blurry, watermark" in positiveTexts)

        // Locked & Random seed helper behavior
        assertEquals(42L, ComfyUiWorkflowBuilder.resolveSeed(cfg.copy(seedMode = ComfyUiSeedMode.LOCKED), 42L, 5))
        val r1 = ComfyUiWorkflowBuilder.resolveSeed(cfg.copy(seedMode = ComfyUiSeedMode.RANDOM), 42L, 1)
        assertTrue(r1 > 0L)
        assertNotEquals(0L, r1)
    }

    @Test
    fun compileSupportsCustomApiTemplateWithPlaceholders() {
        val customTemplate = """
            {
              "1": {"class_type": "CheckpointLoaderSimple", "inputs": {"ckpt_name": "{{checkpoint}}"}},
              "2": {"class_type": "CLIPTextEncode", "inputs": {"text": "{{positive_prompt}}", "clip": ["1", 1]}},
              "3": {"class_type": "CLIPTextEncode", "inputs": {"text": "{{negative_prompt}}", "clip": ["1", 1]}},
              "4": {"class_type": "EmptyLatentImage", "inputs": {"width": "{{width}}", "height": "{{height}}", "batch_size": 1}},
              "5": {"class_type": "KSampler", "inputs": {"seed": "{{seed}}", "steps": "{{steps}}", "cfg": "{{cfg}}", "sampler_name": "euler", "scheduler": "normal", "denoise": 1.0, "model": ["1", 0], "positive": ["2", 0], "negative": ["3", 0], "latent_image": ["4", 0]}},
              "6": {"class_type": "VAEDecode", "inputs": {"samples": ["5", 0], "vae": ["1", 2]}},
              "7": {"class_type": "SaveImage", "inputs": {"filename_prefix": "{{filename_prefix}}", "images": ["6", 0]}}
            }
        """.trimIndent()

        val summary = ComfyUiWorkflowBuilder.inspectWorkflow(customTemplate).getOrThrow()
        assertEquals(7, summary.nodeCount)
        assertEquals("7", summary.saveImageNodeId)
        assertTrue("positive_prompt" in summary.placeholders)

        val compiled = ComfyUiWorkflowBuilder.compile(
            ComfyUiPromptRequest(
                config = ComfyUiConfig(workflowJson = customTemplate, steps = 20, cfg = 5.5f),
                modelName = "custom_model.safetensors",
                positivePrompt = "ink samurai",
                negativePrompt = "lowres",
                size = "832x1216",
                seed = 777L,
                filenamePrefix = "comic_custom"
            )
        )
        assertEquals("custom_model.safetensors", compiled.promptGraph.getValue("1").jsonObject.getValue("inputs").jsonObject.getValue("ckpt_name").jsonPrimitive.content)
        assertEquals("ink samurai", compiled.promptGraph.getValue("2").jsonObject.getValue("inputs").jsonObject.getValue("text").jsonPrimitive.content)
        assertEquals(832, compiled.promptGraph.getValue("4").jsonObject.getValue("inputs").jsonObject.getValue("width").jsonPrimitive.int)
        assertEquals(1216, compiled.promptGraph.getValue("4").jsonObject.getValue("inputs").jsonObject.getValue("height").jsonPrimitive.int)
        assertEquals(777L, compiled.promptGraph.getValue("5").jsonObject.getValue("inputs").jsonObject.getValue("seed").jsonPrimitive.long)
    }

    @Test
    fun compileConditionAndIpAdapterSelectionPrioritizesCorrectBindings() {
        val bindings = listOf(
            ComicImageBinding.scene("/tmp/scene.png", "竹林"),
            ComicImageBinding.style("/tmp/style_extra.png", isPrimary = false),
            ComicImageBinding.character("/tmp/hero.png", "林墨", isPrimary = true),
            ComicImageBinding.style("/tmp/style_main.png", isPrimary = true),
            ComicImageBinding.crossChapter("/tmp/ch1_tail.png", 1),
            ComicImageBinding.character("/tmp/hero.png", "林墨", isPrimary = true).copy(mandatory = true)
        )
        assertEquals(
            "/tmp/ch1_tail.png",
            ComfyUiWorkflowBuilder.selectControlNetReferencePath(bindings, ComfyUiConditionSource.AUTO)
        )
        assertEquals(
            "/tmp/scene.png",
            ComfyUiWorkflowBuilder.selectControlNetReferencePath(bindings, ComfyUiConditionSource.SCENE_REF)
        )
        val ipSelected = ComfyUiWorkflowBuilder.selectIpAdapterReferencePaths(bindings, maxImages = 3)
        assertEquals(listOf("/tmp/style_main.png", "/tmp/hero.png", "/tmp/ch1_tail.png"), ipSelected)

        val (stylePaths, identityPaths) = ComfyUiWorkflowBuilder.splitIpAdapterReferencePaths(bindings, maxImages = 3)
        assertEquals(listOf("/tmp/style_main.png"), stylePaths)
        assertEquals(listOf("/tmp/hero.png", "/tmp/ch1_tail.png"), identityPaths)
    }

    @Test
    fun compileSupportsSplitIpAdapterStyleLoraAndControlNetPreprocessor() {
        val cfg = ComfyUiConfig(
            checkpointName = "sdxl.safetensors",
            loras = listOf(ComfyUiLoraEntry("existing_style.safetensors", 0.7f, 0.7f)),
            controlNet = ComfyUiControlNetConfig(
                enabled = true,
                modelName = "controlnet-lineart.safetensors",
                strength = 0.65f,
                preprocessor = ComfyUiControlNetPreprocessor.LINEART_ANIME
            ),
            ipAdapter = ComfyUiIpAdapterConfig(
                enabled = true,
                splitStyleAndIdentity = true,
                styleWeight = 0.6f,
                styleWeightType = "style transfer",
                styleStartAt = 0f,
                styleEndAt = 0.8f,
                identityWeight = 0.85f,
                identityWeightType = "linear",
                identityStartAt = 0.05f,
                identityEndAt = 0.95f
            )
        )
        val compiled = ComfyUiWorkflowBuilder.compile(
            ComfyUiPromptRequest(
                config = cfg,
                modelName = "sdxl.safetensors",
                positivePrompt = "grayscale spot color comic",
                negativePrompt = "lowres",
                size = "768x1024",
                seed = 7L,
                controlNetImageName = "cond.png",
                ipAdapterStyleImageNames = listOf("style.png"),
                ipAdapterIdentityImageNames = listOf("hero.png"),
                styleLoraName = "ink_pack.safetensors",
                styleLoraWeight = 0.55f,
                styleIpAdapterWeightOverride = 0.72f
            )
        )
        val graph = compiled.promptGraph
        val loraNames = graph.values
            .map { it.jsonObject }
            .filter { it["class_type"]?.jsonPrimitive?.content == "LoraLoader" }
            .map { it.getValue("inputs").jsonObject.getValue("lora_name").jsonPrimitive.content }
        assertEquals(listOf("existing_style.safetensors", "ink_pack.safetensors"), loraNames)

        val preprocNodes = graph.values
            .map { it.jsonObject }
            .filter { it["class_type"]?.jsonPrimitive?.content == "AnimeLineArtPreprocessor" }
        assertEquals(1, preprocNodes.size)
        assertTrue(compiled.appliedFeatures.any { it.contains("AnimeLineArtPreprocessor") })

        val ipNodes = graph.values
            .map { it.jsonObject }
            .filter { it["class_type"]?.jsonPrimitive?.content == "IPAdapterAdvanced" }
        assertEquals(2, ipNodes.size)
        val styleNode = ipNodes.first {
            it.getValue("inputs").jsonObject["weight_type"]?.jsonPrimitive?.content == "style transfer"
        }.getValue("inputs").jsonObject
        val idNode = ipNodes.first {
            it.getValue("inputs").jsonObject["weight_type"]?.jsonPrimitive?.content == "linear"
        }.getValue("inputs").jsonObject
        assertEquals(0.72, styleNode.getValue("weight").jsonPrimitive.double, 0.001)
        assertEquals(0.8, styleNode.getValue("end_at").jsonPrimitive.double, 0.001)
        assertEquals(0.85, idNode.getValue("weight").jsonPrimitive.double, 0.001)
        assertEquals(0.05, idNode.getValue("start_at").jsonPrimitive.double, 0.001)
        assertEquals(0.95, idNode.getValue("end_at").jsonPrimitive.double, 0.001)
    }

    @Test
    fun compileDeduplicatesMatchingStyleLoraCaseInsensitively() {
        val cfg = ComfyUiConfig(
            checkpointName = "sdxl.safetensors",
            loras = listOf(ComfyUiLoraEntry("Ink_Pack.safetensors", 0.8f, 0.8f))
        )
        val compiled = ComfyUiWorkflowBuilder.compile(
            ComfyUiPromptRequest(
                config = cfg,
                modelName = "sdxl.safetensors",
                positivePrompt = "panel",
                negativePrompt = "",
                size = "768x1024",
                seed = 1L,
                styleLoraName = "ink_pack.safetensors",
                styleLoraWeight = 0.5f
            )
        )
        val loras = compiled.promptGraph.values
            .map { it.jsonObject }
            .filter { it["class_type"]?.jsonPrimitive?.content == "LoraLoader" }
        assertEquals(1, loras.size)
    }

    @Test
    fun clientProbeUploadSubmitPollRetryAndDownloadEndToEnd() = runBlocking {
        val dir = Files.createTempDirectory("comfy-client-test").toFile()
        try {
            val localRef = File(dir, "ref.png").apply { writeBytes(minimalPngBytes) }
            val outFile = File(dir, "panel_out.png")
            MockWebServer().use { server ->
                val baseUrl = server.url("").toString().trimEnd('/')
                val support = HttpAdapterSupport(OkHttpClient())
                val client = ComfyUiImageClient(support)
                val cfg = ImageModelConfig(
                    providerType = ImageProviderType.COMFYUI,
                    baseUrl = baseUrl,
                    modelName = "sd_xl_base_1.0.safetensors",
                    apiKey = "secret-bearer-token-xyz",
                    size = "768x1024",
                    comfyUi = ComfyUiConfig(
                        pollIntervalMs = 200L,
                        maxPollAttempts = 10,
                        ipAdapter = ComfyUiIpAdapterConfig(enabled = true, maxImages = 2)
                    )
                )

                // 1. /system_stats probe
                server.enqueue(MockResponse().setResponseCode(200).setBody("""{"system":{"os":"linux"}}"""))
                val probe = client.probe(cfg)
                assertTrue(probe.success)
                val probeReq = server.takeRequest(5, TimeUnit.SECONDS)!!
                assertEquals("/system_stats", probeReq.path)
                assertEquals("Bearer secret-bearer-token-xyz", probeReq.getHeader("Authorization"))

                // 2. ImageGenerationService dispatch: /upload/image -> /prompt -> /history (503 retry, pending, ready) -> /view
                server.enqueue(MockResponse().setResponseCode(200).setBody("""{"name":"ref.png","subfolder":"huangguo","type":"input"}"""))
                server.enqueue(MockResponse().setResponseCode(200).setBody("""{"prompt_id":"job-123","node_errors":{}}"""))
                server.enqueue(MockResponse().setResponseCode(503).setBody("temporary overload"))
                server.enqueue(MockResponse().setResponseCode(200).setBody("""{}"""))
                server.enqueue(
                    MockResponse().setResponseCode(200).setBody(
                        """{"job-123":{"status":{"completed":true,"status_str":"success"},"outputs":{"9":{"images":[{"filename":"out_001.png","subfolder":"comics","type":"output"}]}}}}"""
                    )
                )
                server.enqueue(MockResponse().setResponseCode(200).setBody(Buffer().write(minimalPngBytes)))

                val service = ImageGenerationService(support, dir)
                val generated = kotlinx.coroutines.withContext(
                    ComfyUiPanelContext(
                        panelIndex = 0,
                        characterNames = listOf("林墨"),
                        bindings = listOf(ComicImageBinding.style(localRef.absolutePath, isPrimary = true)),
                        filenamePrefix = "ch1_p0"
                    )
                ) {
                    service.generateKeyframe(
                        config = cfg,
                        prompt = "night alley sword",
                        shotLabel = "panel 1",
                        outputName = "panel_out",
                        referenceImageUrls = listOf(localRef.absolutePath),
                        aspectRatio = "3:4",
                        seed = 99L
                    )
                }

                assertTrue(generated.usedRemote)
                assertTrue(outFile.isFile)
                assertEquals(minimalPngBytes.size, outFile.readBytes().size)

                val uploadReq = server.takeRequest(5, TimeUnit.SECONDS)!!
                assertEquals("/upload/image", uploadReq.path)
                assertTrue(uploadReq.body.readUtf8().contains("huangguo"))

                val promptReq = server.takeRequest(5, TimeUnit.SECONDS)!!
                assertEquals("/prompt", promptReq.path)
                val promptJson = Json.parseToJsonElement(promptReq.body.readUtf8()).jsonObject
                val graph = promptJson.getValue("prompt").jsonObject
                assertTrue(graph.values.any { it.jsonObject["class_type"]?.jsonPrimitive?.content == "IPAdapterAdvanced" })

                assertEquals("/history/job-123", server.takeRequest(5, TimeUnit.SECONDS)!!.path)
                assertEquals("/history/job-123", server.takeRequest(5, TimeUnit.SECONDS)!!.path)
                assertEquals("/history/job-123", server.takeRequest(5, TimeUnit.SECONDS)!!.path)
                val viewReq = server.takeRequest(5, TimeUnit.SECONDS)!!
                assertTrue(viewReq.path!!.startsWith("/view?"))
                assertTrue(viewReq.path!!.contains("filename=out_001.png"))
                assertTrue(viewReq.path!!.contains("subfolder=comics"))
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun clientRedactsBearerTokenInErrorsAndInterruptsOnCancel() = runBlocking {
        val dir = Files.createTempDirectory("comfy-cancel-test").toFile()
        try {
            MockWebServer().use { server ->
                val baseUrl = server.url("").toString().trimEnd('/')
                val support = HttpAdapterSupport(OkHttpClient())
                val client = ComfyUiImageClient(support)
                val secret = "sk-super-secret-comfy-token"
                val cfg = ImageModelConfig(
                    providerType = ImageProviderType.COMFYUI,
                    baseUrl = baseUrl,
                    modelName = "sd_xl_base_1.0.safetensors",
                    apiKey = secret,
                    comfyUi = ComfyUiConfig(pollIntervalMs = 500L, maxPollAttempts = 20)
                )
                val compiled = ComfyUiWorkflowBuilder.compile(
                    ComfyUiPromptRequest(cfg.comfyUi, cfg.modelName, "test", "", "768x1024", seed = 1L)
                )

                // Error redaction check
                server.enqueue(MockResponse().setResponseCode(401).setBody("invalid token $secret"))
                val err = runCatching { client.generate(cfg, compiled, File(dir, "fail.png")) }.exceptionOrNull()
                assertTrue(err is AdapterException)
                assertFalse(err!!.message.orEmpty().contains(secret))
                assertEquals("/prompt", server.takeRequest(5, TimeUnit.SECONDS)!!.path)

                // Cancellation -> POST /interrupt
                server.enqueue(MockResponse().setResponseCode(200).setBody("""{"prompt_id":"job-cancel"}"""))
                server.enqueue(MockResponse().setResponseCode(200).setBody("""{}"""))
                server.enqueue(MockResponse().setResponseCode(200).setBody("""{}"""))
                server.enqueue(MockResponse().setResponseCode(200).setBody("""{}"""))

                var caughtCancel = false
                val job = launch(Dispatchers.IO) {
                    try {
                        client.generate(cfg, compiled, File(dir, "cancel.png"))
                    } catch (_: CancellationException) {
                        caughtCancel = true
                    }
                }
                val submit = server.takeRequest(5, TimeUnit.SECONDS)!!
                assertEquals("/prompt", submit.path)
                val firstPoll = server.takeRequest(5, TimeUnit.SECONDS)!!
                assertEquals("/history/job-cancel", firstPoll.path)
                job.cancel()
                job.join()
                assertTrue(caughtCancel)

                val paths = mutableListOf<String>()
                while (true) {
                    val req = server.takeRequest(2, TimeUnit.SECONDS) ?: break
                    paths += req.path.orEmpty()
                }
                assertTrue("Expected /interrupt on cancel, got: $paths", "/interrupt" in paths)
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun compileHandlesNonFiniteValuesSeedOverflowSafePrefixAndPlaceholders() {
        val cfg = ComfyUiConfig(
            checkpointName = "sdxl.safetensors",
            cfg = Float.NaN,
            seedMode = ComfyUiSeedMode.INCREMENT,
            loras = listOf(
                ComfyUiLoraEntry(name = "s.safetensors", modelWeight = Float.POSITIVE_INFINITY, clipWeight = Float.NaN)
            ),
            controlNet = ComfyUiControlNetConfig(
                enabled = true,
                modelName = "cn.safetensors",
                strength = Float.NaN,
                startPercent = 0.9f,
                endPercent = 0.2f
            ),
            ipAdapter = ComfyUiIpAdapterConfig(
                enabled = true,
                weight = Float.NEGATIVE_INFINITY,
                maxImages = 2,
                startAt = 0.8f,
                endAt = 0.1f
            ),
            hiresFix = ComfyUiHiresFixConfig(
                enabled = true,
                scale = Float.NaN,
                denoise = Float.POSITIVE_INFINITY
            )
        )

        assertEquals(Long.MAX_VALUE, ComfyUiWorkflowBuilder.resolveSeed(cfg, Long.MAX_VALUE, panelIndex = 3))

        val compiled = ComfyUiWorkflowBuilder.compile(
            ComfyUiPromptRequest(
                config = cfg,
                modelName = "",
                positivePrompt = "ink duel",
                negativePrompt = "bad",
                size = "768x1024",
                seed = Long.MAX_VALUE,
                panelIndex = 2,
                filenamePrefix = """..\\bad/dir:name/panel*1""",
                controlNetImageName = "huangguo/cn.png",
                ipAdapterImageNames = listOf("huangguo/ip1.png", "huangguo/ip2.png")
            )
        )
        assertEquals(Long.MAX_VALUE, compiled.seed)
        assertFalse(compiled.appliedFeatures.any { it.startsWith("Hires") })
        assertTrue(compiled.notices.any { it.contains("高清修复倍率无效") })

        val nodes = compiled.promptGraph.values.map { it.jsonObject }
        val sampler = nodes.first { it["class_type"]?.jsonPrimitive?.content == "KSampler" }.getValue("inputs").jsonObject
        assertEquals(6.5, sampler.getValue("cfg").jsonPrimitive.double, 0.001)
        val lora = nodes.first { it["class_type"]?.jsonPrimitive?.content == "LoraLoader" }.getValue("inputs").jsonObject
        assertEquals(0.8, lora.getValue("strength_model").jsonPrimitive.double, 0.001)
        assertEquals(0.8, lora.getValue("strength_clip").jsonPrimitive.double, 0.001)
        val cn = nodes.first { it["class_type"]?.jsonPrimitive?.content == "ControlNetApplyAdvanced" }.getValue("inputs").jsonObject
        assertEquals(0.65, cn.getValue("strength").jsonPrimitive.double, 0.001)
        assertEquals(0.2, cn.getValue("start_percent").jsonPrimitive.double, 0.001)
        assertEquals(0.9, cn.getValue("end_percent").jsonPrimitive.double, 0.001)
        val ipa = nodes.first { it["class_type"]?.jsonPrimitive?.content == "IPAdapterAdvanced" }.getValue("inputs").jsonObject
        assertEquals(0.7, ipa.getValue("weight").jsonPrimitive.double, 0.001)
        assertEquals(0.1, ipa.getValue("start_at").jsonPrimitive.double, 0.001)
        assertEquals(0.8, ipa.getValue("end_at").jsonPrimitive.double, 0.001)
        val save = nodes.first { it["class_type"]?.jsonPrimitive?.content == "SaveImage" }.getValue("inputs").jsonObject
        assertEquals("bad/dir_name/panel_1", save.getValue("filename_prefix").jsonPrimitive.content)

        // Custom workflow with existing ControlNet + IP-Adapter nodes using explicit placeholders
        val placeholderTemplate = """
            {
              "1": {"class_type": "CheckpointLoaderSimple", "inputs": {"ckpt_name": "m.safetensors"}},
              "2": {"class_type": "CLIPTextEncode", "inputs": {"text": "{{positive_prompt}}", "clip": ["1", 1]}},
              "3": {"class_type": "CLIPTextEncode", "inputs": {"text": "neg", "clip": ["1", 1]}},
              "4": {"class_type": "EmptyLatentImage", "inputs": {"width": 768, "height": 1024, "batch_size": 1}},
              "10": {"class_type": "CustomCond", "inputs": {"image": "{{controlnet_image}}"}},
              "11": {"class_type": "ControlNetApplyAdvanced", "inputs": {"positive": ["2", 0], "negative": ["3", 0], "control_net": ["10", 0], "image": ["10", 0], "strength": 0.5}},
              "12": {"class_type": "CustomIpBatch", "inputs": {"a": "{{ipadapter_image_1}}", "b": "{{ipadapter_image_2}}"}},
              "13": {"class_type": "IPAdapterAdvanced", "inputs": {"model": ["1", 0], "image": ["12", 0], "weight": 0.6}},
              "5": {"class_type": "KSampler", "inputs": {"seed": 1, "steps": 12, "cfg": 6.0, "sampler_name": "euler", "scheduler": "normal", "denoise": 1.0, "model": ["13", 0], "positive": ["11", 0], "negative": ["11", 1], "latent_image": ["4", 0]}},
              "6": {"class_type": "VAEDecode", "inputs": {"samples": ["5", 0], "vae": ["1", 2]}},
              "7": {"class_type": "SaveImage", "inputs": {"filename_prefix": "orig", "images": ["6", 0]}}
            }
        """.trimIndent()
        val customCompiled = ComfyUiWorkflowBuilder.compile(
            ComfyUiPromptRequest(
                config = ComfyUiConfig(
                    workflowJson = placeholderTemplate,
                    controlNet = ComfyUiControlNetConfig(enabled = true),
                    ipAdapter = ComfyUiIpAdapterConfig(enabled = true, maxImages = 2)
                ),
                modelName = "",
                positivePrompt = "rooftop",
                negativePrompt = "blurry",
                size = "768x1024",
                seed = 7L,
                filenamePrefix = "safe_out",
                controlNetImageName = "huangguo/cn_x.png",
                ipAdapterImageNames = listOf("huangguo/i1.png", "huangguo/i2.png")
            )
        )
        assertTrue("ControlNet" in customCompiled.appliedFeatures)
        assertTrue("IP-Adapter(2)" in customCompiled.appliedFeatures)
        assertFalse(customCompiled.notices.any { it.contains("未找到上游 LoadImage") || it.contains("仅替换首张") })
        assertEquals(
            "safe_out",
            customCompiled.promptGraph.getValue("7").jsonObject.getValue("inputs").jsonObject.getValue("filename_prefix").jsonPrimitive.content
        )
    }

    @Test
    fun compileSkipsPrerequisitesSafelyBudgetFloorAndRenderSignature() {
        // UNETLoader without VAELoader skips Inpaint and pixel Hires, and uses LoraLoaderModelOnly
        val unetNoVae = """
            {
              "1": {"class_type": "UNETLoader", "inputs": {"unet_name": "flux.safetensors"}},
              "2": {"class_type": "CLIPTextEncode", "inputs": {"text": "pos"}},
              "3": {"class_type": "CLIPTextEncode", "inputs": {"text": "neg"}},
              "4": {"class_type": "EmptyLatentImage", "inputs": {"width": 768, "height": 1024, "batch_size": 1}},
              "5": {"class_type": "KSampler", "inputs": {"seed": 1, "steps": 12, "cfg": 1.0, "sampler_name": "euler", "scheduler": "simple", "denoise": 1.0, "model": ["1", 0], "positive": ["2", 0], "negative": ["3", 0], "latent_image": ["4", 0]}},
              "6": {"class_type": "VAEDecode", "inputs": {"samples": ["5", 0]}},
              "7": {"class_type": "SaveImage", "inputs": {"filename_prefix": "out", "images": ["6", 0]}}
            }
        """.trimIndent()
        val unetCompiled = ComfyUiWorkflowBuilder.compile(
            ComfyUiPromptRequest(
                config = ComfyUiConfig(
                    workflowJson = unetNoVae,
                    loras = listOf(ComfyUiLoraEntry(name = "flux_style.safetensors")),
                    controlNet = ComfyUiControlNetConfig(enabled = true, modelName = ""),
                    ipAdapter = ComfyUiIpAdapterConfig(enabled = true, maxImages = 0),
                    hiresFix = ComfyUiHiresFixConfig(enabled = true, scale = 1.5f, upscalerModel = "4x-AnimeSharp.pth")
                ),
                modelName = "",
                positivePrompt = "city",
                negativePrompt = "",
                size = "768x1024",
                seed = 5L,
                controlNetImageName = "huangguo/cn.png",
                ipAdapterImageNames = listOf("huangguo/ip.png"),
                originalImageName = "huangguo/orig.png",
                maskImageName = "huangguo/mask.png"
            )
        )
        val unetClasses = unetCompiled.promptGraph.values.map { it.jsonObject.getValue("class_type").jsonPrimitive.content }
        assertTrue("LoraLoaderModelOnly" in unetClasses)
        assertFalse("Inpaint" in unetCompiled.appliedFeatures)
        assertFalse("ControlNet" in unetCompiled.appliedFeatures)
        assertFalse(unetCompiled.appliedFeatures.any { it.startsWith("IP-Adapter") })
        assertFalse(unetCompiled.appliedFeatures.any { it.startsWith("Hires") })
        assertTrue(unetCompiled.notices.any { it.contains("VAE") })
        assertTrue(unetCompiled.notices.any { it.contains("未填写模型文件名") })
        assertTrue(unetCompiled.notices.any { it.contains("上限为 0") })

        // UNETLoader WITH VAELoader allows Inpaint
        val unetWithVae = unetNoVae.replace(
            """"6": {"class_type": "VAEDecode", "inputs": {"samples": ["5", 0]}},""",
            """"8": {"class_type": "VAELoader", "inputs": {"vae_name": "ae.safetensors"}}, "6": {"class_type": "VAEDecode", "inputs": {"samples": ["5", 0], "vae": ["8", 0]}},"""
        )
        val inpaintOk = ComfyUiWorkflowBuilder.compile(
            ComfyUiPromptRequest(
                config = ComfyUiConfig(workflowJson = unetWithVae),
                modelName = "",
                positivePrompt = "repair",
                negativePrompt = "",
                size = "768x1024",
                seed = 5L,
                originalImageName = "huangguo/orig.png",
                maskImageName = "huangguo/mask.png"
            )
        )
        assertTrue("Inpaint" in inpaintOk.appliedFeatures)

        // LoRA without checkpoint/UNETLoader node emits notice
        val noCkpt = """
            {
              "5": {"class_type": "KSampler", "inputs": {"seed": 1, "steps": 10, "cfg": 5.0}},
              "7": {"class_type": "SaveImage", "inputs": {"filename_prefix": "out"}}
            }
        """.trimIndent()
        val noCkptCompiled = ComfyUiWorkflowBuilder.compile(
            ComfyUiPromptRequest(
                config = ComfyUiConfig(workflowJson = noCkpt, loras = listOf(ComfyUiLoraEntry(name = "l.safetensors"))),
                modelName = "",
                positivePrompt = "p",
                negativePrompt = "",
                size = "768x1024",
                seed = 1L
            )
        )
        assertFalse(noCkptCompiled.appliedFeatures.any { it.startsWith("LoRA") })
        assertTrue(noCkptCompiled.notices.any { it.contains("未识别到底模加载节点") })

        // effectiveReferenceBudget() keeps at least 1 when ControlNet is enabled
        assertEquals(
            1,
            ComfyUiConfig(
                controlNet = ComfyUiControlNetConfig(enabled = true),
                ipAdapter = ComfyUiIpAdapterConfig(enabled = true, maxImages = 0)
            ).effectiveReferenceBudget()
        )
        assertEquals(
            1,
            ComfyUiConfig(
                controlNet = ComfyUiControlNetConfig(enabled = true),
                ipAdapter = ComfyUiIpAdapterConfig(enabled = false),
                referenceBudget = 0
            ).effectiveReferenceBudget()
        )

        // comfyRenderSignature ignores non-render fields and normalizes non-finite floats
        val sigA = comfyRenderSignature(
            ComfyUiConfig(
                workflowName = "A",
                cfg = Float.NaN,
                pollIntervalMs = 500L,
                maxPollAttempts = 20,
                costPerCallCny = 0.2,
                referenceBudget = 2
            )
        )
        val sigB = comfyRenderSignature(
            ComfyUiConfig(
                workflowName = "B",
                cfg = 6.5f,
                pollIntervalMs = 2000L,
                maxPollAttempts = 120,
                costPerCallCny = 1.5,
                referenceBudget = 6
            )
        )
        assertEquals(sigA, sigB)
    }

    @Test
    fun clientHandlesMalformedJsonTransientResetOutputPriorityAndBadImageBytes() = runBlocking {
        val dir = Files.createTempDirectory("comfy-edge-test").toFile()
        try {
            val localRef = File(dir, "ref.png").apply { writeBytes(minimalPngBytes) }
            MockWebServer().use { server ->
                val baseUrl = server.url("").toString().trimEnd('/')
                val support = HttpAdapterSupport(OkHttpClient())
                val client = ComfyUiImageClient(support)
                val cfg = ImageModelConfig(
                    providerType = ImageProviderType.COMFYUI,
                    baseUrl = baseUrl,
                    modelName = "m.safetensors",
                    comfyUi = ComfyUiConfig(pollIntervalMs = 200L, maxPollAttempts = 20)
                )
                val compiled = ComfyUiWorkflowBuilder.compile(
                    ComfyUiPromptRequest(cfg.comfyUi, cfg.modelName, "p", "", "768x1024", seed = 1L)
                ).copy(saveImageNodeId = "1")

                // 1. uploadImage rejects non-primitive name safely as AdapterException
                server.enqueue(MockResponse().setResponseCode(200).setBody("""{"name":["bad"]}"""))
                val uploadErr = runCatching { client.uploadImage(cfg, localRef) }.exceptionOrNull()
                assertTrue(uploadErr is AdapterException)
                server.takeRequest(5, TimeUnit.SECONDS)

                // 2. extractComfyError handles object/array/primitive/invalid error payloads
                server.enqueue(MockResponse().setResponseCode(400).setBody("""{"error":{"message":"node boom"}}"""))
                val objErr = runCatching { client.generate(cfg, compiled, File(dir, "e1.png")) }.exceptionOrNull()
                assertTrue(objErr is AdapterException && objErr.message.orEmpty().contains("node boom"))
                server.takeRequest(5, TimeUnit.SECONDS)

                server.enqueue(MockResponse().setResponseCode(400).setBody("""{"error":["arr_err"]}"""))
                val arrErr = runCatching { client.generate(cfg, compiled, File(dir, "e2.png")) }.exceptionOrNull()
                assertTrue(arrErr is AdapterException)
                server.takeRequest(5, TimeUnit.SECONDS)

                server.enqueue(MockResponse().setResponseCode(400).setBody("""{"error":"flat_err"}"""))
                val flatErr = runCatching { client.generate(cfg, compiled, File(dir, "e3.png")) }.exceptionOrNull()
                assertTrue(flatErr is AdapterException && flatErr.message.orEmpty().contains("flat_err"))
                server.takeRequest(5, TimeUnit.SECONDS)

                server.enqueue(MockResponse().setResponseCode(500).setBody("not-json"))
                val badJsonErr = runCatching { client.generate(cfg, compiled, File(dir, "e4.png")) }.exceptionOrNull()
                assertTrue(badJsonErr is AdapterException)
                server.takeRequest(5, TimeUnit.SECONDS)

                // 3. /prompt with non-primitive prompt_id fails with AdapterException
                server.enqueue(MockResponse().setResponseCode(200).setBody("""{"prompt_id":{"nested":1}}"""))
                val pidErr = runCatching { client.generate(cfg, compiled, File(dir, "e5.png")) }.exceptionOrNull()
                assertTrue(pidErr is AdapterException)
                server.takeRequest(5, TimeUnit.SECONDS)

                // 4. transientErrors resets after HTTP 200; prefers type=="output" across nodes; never picks temp before completed
                server.enqueue(MockResponse().setResponseCode(200).setBody("""{"prompt_id":"job-rst"}"""))
                repeat(4) { server.enqueue(MockResponse().setResponseCode(503).setBody("busy")) }
                server.enqueue(MockResponse().setResponseCode(200).setBody("""{}"""))
                repeat(4) { server.enqueue(MockResponse().setResponseCode(503).setBody("busy")) }
                server.enqueue(
                    MockResponse().setResponseCode(200).setBody(
                        """{"job-rst":{"status":{"completed":false},"outputs":{"1":{"images":[{"filename":"preview.png","type":"temp"}]}}}}"""
                    )
                )
                server.enqueue(
                    MockResponse().setResponseCode(200).setBody(
                        """{"job-rst":{"status":{"completed":false},"outputs":{"1":{"images":[{"filename":"preview.png","type":"temp"}]},"9":{"images":[{"filename":"final.png","type":"output"}]}}}}"""
                    )
                )
                server.enqueue(MockResponse().setResponseCode(200).setBody(Buffer().write(minimalPngBytes)))

                val outGood = File(dir, "good.png")
                client.generate(cfg, compiled, outGood)
                assertTrue(outGood.isFile)
                val paths = mutableListOf<String>()
                while (true) {
                    val req = server.takeRequest(500, TimeUnit.MILLISECONDS) ?: break
                    paths += req.path.orEmpty()
                }
                val viewPath = paths.last()
                assertTrue("Expected final.png output over temp preview, got: $viewPath", viewPath.contains("filename=final.png"))
                assertTrue(viewPath.contains("type=output"))

                // 5. completed=true with only temp image falls back cleanly; invalid bytes rejected
                server.enqueue(MockResponse().setResponseCode(200).setBody("""{"prompt_id":"job-tmp"}"""))
                server.enqueue(
                    MockResponse().setResponseCode(200).setBody(
                        """{"job-tmp":{"status":{"completed":true},"outputs":{"1":{"images":[{"filename":"only_temp.png","type":"temp"}]}}}}"""
                    )
                )
                server.enqueue(MockResponse().setResponseCode(200).setBody("not-an-image"))
                val badImgErr = runCatching { client.generate(cfg, compiled, File(dir, "bad.png")) }.exceptionOrNull()
                assertTrue(badImgErr is AdapterException && badImgErr.message.orEmpty().contains("PNG/JPG/WEBP"))
                assertFalse(File(dir, "bad.png").exists())
                val reqs = buildList {
                    while (true) {
                        val r = server.takeRequest(500, TimeUnit.MILLISECONDS) ?: break
                        add(r.path.orEmpty())
                    }
                }
                assertTrue(reqs.last().contains("filename=only_temp.png"))
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun serviceHandlesInpaintFallbackNormalizedMaskCharacterLorasAndBadRemoteRef() = runBlocking {
        val dir = Files.createTempDirectory("comfy-svc-test").toFile()
        try {
            val origFile = File(dir, "orig.png").apply {
                writeBytes(encodeRgbaPng(4, 4) { _, _ -> 0xFF224466.toInt() })
            }
            val maskFile = File(dir, "mask.png").apply {
                // Top-left pixel selected (opaque red brush); others transparent
                writeBytes(encodeRgbaPng(2, 2) { x, y -> if (x == 0 && y == 0) 0xFFFF0000.toInt() else 0x00000000 })
            }

            MockWebServer().use { server ->
                val baseUrl = server.url("").toString().trimEnd('/')
                val support = HttpAdapterSupport(OkHttpClient())
                val service = ImageGenerationService(support, dir)

                // 1. Default workflow editPanelRegion -> MASK_NATIVE with opaque red-channel PNG mask
                val defaultCfg = ImageModelConfig(
                    providerType = ImageProviderType.COMFYUI,
                    baseUrl = baseUrl,
                    modelName = "sdxl.safetensors",
                    size = "768x1024",
                    comfyUi = ComfyUiConfig(pollIntervalMs = 200L, maxPollAttempts = 10)
                )
                server.enqueue(MockResponse().setResponseCode(200).setBody("""{"name":"orig.png","subfolder":"huangguo","type":"input"}"""))
                server.enqueue(MockResponse().setResponseCode(200).setBody("""{"name":"mask.png","subfolder":"huangguo","type":"input"}"""))
                server.enqueue(MockResponse().setResponseCode(200).setBody("""{"prompt_id":"inp-1"}"""))
                server.enqueue(
                    MockResponse().setResponseCode(200).setBody(
                        """{"inp-1":{"status":{"completed":true},"outputs":{"9":{"images":[{"filename":"inp.png","type":"output"}]}}}}"""
                    )
                )
                server.enqueue(MockResponse().setResponseCode(200).setBody(Buffer().write(minimalPngBytes)))

                val inpaintRes = service.editPanelRegion(
                    config = defaultCfg,
                    originalReferenceUrl = origFile.absolutePath,
                    maskReferenceUrl = maskFile.absolutePath,
                    editInstruction = "fix collar",
                    outputName = "inpaint_ok",
                    originalImageFile = origFile,
                    maskImageFile = maskFile
                )
                assertEquals(ComicRegionEditMode.MASK_NATIVE.name, inpaintRes.editMode)
                assertTrue(inpaintRes.maskApplied)

                server.takeRequest(5, TimeUnit.SECONDS) // orig upload
                val maskUploadBytes = server.takeRequest(5, TimeUnit.SECONDS)!!.body.readByteArray()
                val pngBytes = extractEmbeddedPng(maskUploadBytes)
                val (mw, mh, pixels) = decodeRgbaPng(pngBytes)
                assertEquals(4, mw)
                assertEquals(4, mh)
                assertEquals(0xFFFFFFFF.toInt(), pixels[0])
                assertEquals(0xFF000000.toInt(), pixels[mh * mw - 1])
                val promptBody = Json.parseToJsonElement(server.takeRequest(5, TimeUnit.SECONDS)!!.body.readUtf8()).jsonObject
                val promptNodes = promptBody.getValue("prompt").jsonObject.values.map { it.jsonObject }
                assertTrue(promptNodes.any { it["class_type"]?.jsonPrimitive?.content == "VAEEncodeForInpaint" })
                assertTrue(
                    promptNodes.any {
                        it["class_type"]?.jsonPrimitive?.content == "ImageToMask" &&
                            it.getValue("inputs").jsonObject.getValue("channel").jsonPrimitive.content == "red"
                    }
                )
                server.takeRequest(5, TimeUnit.SECONDS) // history
                server.takeRequest(5, TimeUnit.SECONDS) // view

                // 2. UNETLoader without VAELoader -> MaskEditUnsupportedException fallback to REFERENCE_REDRAW
                val unetNoVae = """
                    {
                      "1": {"class_type": "UNETLoader", "inputs": {"unet_name": "flux.safetensors"}},
                      "2": {"class_type": "CLIPTextEncode", "inputs": {"text": "pos"}},
                      "3": {"class_type": "CLIPTextEncode", "inputs": {"text": "neg"}},
                      "4": {"class_type": "EmptyLatentImage", "inputs": {"width": 768, "height": 1024, "batch_size": 1}},
                      "5": {"class_type": "KSampler", "inputs": {"seed": 1, "steps": 8, "cfg": 1.0, "sampler_name": "euler", "scheduler": "simple", "denoise": 1.0, "model": ["1", 0], "positive": ["2", 0], "negative": ["3", 0], "latent_image": ["4", 0]}},
                      "6": {"class_type": "VAEDecode", "inputs": {"samples": ["5", 0]}},
                      "7": {"class_type": "SaveImage", "inputs": {"filename_prefix": "out", "images": ["6", 0]}}
                    }
                """.trimIndent()
                val unetCfg = defaultCfg.copy(comfyUi = defaultCfg.comfyUi.copy(workflowJson = unetNoVae))
                server.enqueue(MockResponse().setResponseCode(200).setBody("""{"name":"orig.png","subfolder":"huangguo","type":"input"}"""))
                server.enqueue(MockResponse().setResponseCode(200).setBody("""{"name":"mask.png","subfolder":"huangguo","type":"input"}"""))
                server.enqueue(MockResponse().setResponseCode(200).setBody("""{"prompt_id":"fb-1"}"""))
                server.enqueue(
                    MockResponse().setResponseCode(200).setBody(
                        """{"fb-1":{"status":{"completed":true},"outputs":{"7":{"images":[{"filename":"fb.png","type":"output"}]}}}}"""
                    )
                )
                server.enqueue(MockResponse().setResponseCode(200).setBody(Buffer().write(minimalPngBytes)))

                val fbRes = service.editPanelRegion(
                    config = unetCfg,
                    originalReferenceUrl = origFile.absolutePath,
                    maskReferenceUrl = maskFile.absolutePath,
                    editInstruction = "fix hair",
                    outputName = "inpaint_fb",
                    originalImageFile = origFile,
                    maskImageFile = maskFile
                )
                assertEquals(ComicRegionEditMode.REFERENCE_REDRAW.name, fbRes.editMode)
                assertFalse(fbRes.maskApplied)
                while (server.takeRequest(200, TimeUnit.MILLISECONDS) != null) {}

                // 3. generateCharacterPortrait (no refs) & generateCharacterTurnaroundSheet trigger character LoRA
                val loraCfg = defaultCfg.copy(
                    comfyUi = defaultCfg.comfyUi.copy(
                        loras = listOf(ComfyUiLoraEntry(name = "linmo.safetensors", characterName = "林墨"))
                    )
                )
                val project = DramaProject(id = "p1", title = "test", genre = DramaGenre.AI_COMIC, logline = "log")
                val character = CharacterAsset(
                    id = "c1",
                    projectId = "p1",
                    name = "林墨",
                    roleTag = "男主",
                    appearancePrompt = "black hair",
                    wardrobePrompt = "coat"
                )
                repeat(2) { idx ->
                    server.enqueue(MockResponse().setResponseCode(200).setBody("""{"prompt_id":"char-$idx"}"""))
                    server.enqueue(
                        MockResponse().setResponseCode(200).setBody(
                            """{"char-$idx":{"status":{"completed":true},"outputs":{"9":{"images":[{"filename":"c$idx.png","type":"output"}]}}}}"""
                        )
                    )
                    server.enqueue(MockResponse().setResponseCode(200).setBody(Buffer().write(minimalPngBytes)))
                }
                service.generateCharacterPortrait(loraCfg, character, project, "portrait_lora")
                val portraitGraph = Json.parseToJsonElement(server.takeRequest(5, TimeUnit.SECONDS)!!.body.readUtf8())
                    .jsonObject.getValue("prompt").jsonObject
                assertTrue(
                    portraitGraph.values.any {
                        it.jsonObject["class_type"]?.jsonPrimitive?.content == "LoraLoader" &&
                            it.jsonObject.getValue("inputs").jsonObject.getValue("lora_name").jsonPrimitive.content == "linmo.safetensors"
                    }
                )
                server.takeRequest(5, TimeUnit.SECONDS) // history
                server.takeRequest(5, TimeUnit.SECONDS) // view

                val turnRes = service.generateCharacterTurnaroundSheet(loraCfg, character, project.visualStyle, File(dir, "turn.png"))
                assertTrue(turnRes.isSuccess)
                val turnGraph = Json.parseToJsonElement(server.takeRequest(5, TimeUnit.SECONDS)!!.body.readUtf8())
                    .jsonObject.getValue("prompt").jsonObject
                assertTrue(
                    turnGraph.values.any {
                        it.jsonObject["class_type"]?.jsonPrimitive?.content == "LoraLoader" &&
                            it.jsonObject.getValue("inputs").jsonObject.getValue("lora_name").jsonPrimitive.content == "linmo.safetensors"
                    }
                )
                server.takeRequest(5, TimeUnit.SECONDS) // history
                server.takeRequest(5, TimeUnit.SECONDS) // view

                // 4. downloadComfyTempReference rejects invalid non-image bytes
                val badRefCfg = defaultCfg.copy(
                    comfyUi = defaultCfg.comfyUi.copy(ipAdapter = ComfyUiIpAdapterConfig(enabled = true, maxImages = 1))
                )
                server.enqueue(MockResponse().setResponseCode(200).setBody("not-an-image"))
                val refErr = runCatching {
                    service.generateKeyframe(
                        config = badRefCfg,
                        prompt = "test",
                        shotLabel = "p",
                        outputName = "bad_ref_out",
                        referenceImageUrls = listOf("$baseUrl/bad_ref.png")
                    )
                }.exceptionOrNull()
                assertTrue(refErr is AdapterException && refErr.message.orEmpty().contains("PNG/JPG/WEBP"))
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    private fun encodeRgbaPng(width: Int, height: Int, pixelAt: (Int, Int) -> Int): ByteArray {
        val raw = ByteArrayOutputStream()
        for (y in 0 until height) {
            raw.write(0)
            for (x in 0 until width) {
                val argb = pixelAt(x, y)
                raw.write((argb ushr 16) and 0xFF)
                raw.write((argb ushr 8) and 0xFF)
                raw.write(argb and 0xFF)
                raw.write((argb ushr 24) and 0xFF)
            }
        }
        val deflater = Deflater()
        deflater.setInput(raw.toByteArray())
        deflater.finish()
        val idat = ByteArrayOutputStream()
        val buf = ByteArray(1024)
        while (!deflater.finished()) idat.write(buf, 0, deflater.deflate(buf))
        deflater.end()

        val out = ByteArrayOutputStream()
        val dos = DataOutputStream(out)
        dos.write(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A))
        fun chunk(type: String, data: ByteArray) {
            val typeBytes = type.toByteArray(Charsets.US_ASCII)
            dos.writeInt(data.size)
            dos.write(typeBytes)
            dos.write(data)
            val crc = CRC32().apply { update(typeBytes); update(data) }
            dos.writeInt(crc.value.toInt())
        }
        val ihdr = ByteBuffer.allocate(13).putInt(width).putInt(height).put(8).put(6).put(0).put(0).put(0).array()
        chunk("IHDR", ihdr)
        chunk("IDAT", idat.toByteArray())
        chunk("IEND", ByteArray(0))
        return out.toByteArray()
    }

    private fun decodeRgbaPng(bytes: ByteArray): Triple<Int, Int, IntArray> {
        val buf = ByteBuffer.wrap(bytes)
        buf.position(8)
        var width = 0
        var height = 0
        val idat = ByteArrayOutputStream()
        while (buf.remaining() >= 12) {
            val len = buf.int
            val type = ByteArray(4).also { buf.get(it) }.toString(Charsets.US_ASCII)
            val data = ByteArray(len).also { buf.get(it) }
            buf.int // crc
            when (type) {
                "IHDR" -> {
                    val ihdr = ByteBuffer.wrap(data)
                    width = ihdr.int
                    height = ihdr.int
                }
                "IDAT" -> idat.write(data)
                "IEND" -> break
            }
        }
        val inflater = Inflater().apply { setInput(idat.toByteArray()) }
        val raw = ByteArray(height * (1 + width * 4))
        var offset = 0
        while (offset < raw.size && !inflater.finished()) {
            val read = inflater.inflate(raw, offset, raw.size - offset)
            if (read == 0) break
            offset += read
        }
        inflater.end()
        val pixels = IntArray(width * height)
        for (y in 0 until height) {
            val rowStart = y * (1 + width * 4)
            assertEquals("Expected PNG filter 0", 0, raw[rowStart].toInt() and 0xFF)
            for (x in 0 until width) {
                val p = rowStart + 1 + x * 4
                val r = raw[p].toInt() and 0xFF
                val g = raw[p + 1].toInt() and 0xFF
                val b = raw[p + 2].toInt() and 0xFF
                val a = raw[p + 3].toInt() and 0xFF
                pixels[y * width + x] = (a shl 24) or (r shl 16) or (g shl 8) or b
            }
        }
        return Triple(width, height, pixels)
    }

    private fun extractEmbeddedPng(multipart: ByteArray): ByteArray {
        val header = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
        val footer = byteArrayOf(0x49, 0x45, 0x4E, 0x44, 0xAE.toByte(), 0x42, 0x60, 0x82.toByte())
        val start = indexOf(multipart, header)
        val end = indexOf(multipart, footer, start.coerceAtLeast(0))
        assertTrue("Embedded PNG not found in multipart upload", start >= 0 && end > start)
        return multipart.copyOfRange(start, end + footer.size)
    }

    private fun indexOf(haystack: ByteArray, needle: ByteArray, from: Int = 0): Int {
        outer@ for (i in from..(haystack.size - needle.size)) {
            for (j in needle.indices) {
                if (haystack[i + j] != needle[j]) continue@outer
            }
            return i
        }
        return -1
    }
}
